#!/usr/bin/env python3
"""Read agentStop transcripts for GitHub Copilot CLI and VS Code Copilot."""
import json
import logging
import os
import pathlib
import sys
import time
from typing import Any, Dict, List, NamedTuple, Optional

try:
    import sqlite3
except ImportError:  # Some Python builds leave it out; then no usage is sent.
    sqlite3 = None

from akto_ingestion_utility import (
    MODE,
    _alias_camel_keys,
    load_session_state,
    resolve_session_info,
    save_session_state,
    send_ingestion_data,
    setup_logger,
)


class CopilotTurn(NamedTuple):
    prompt: str = ""
    reply: str = ""
    observed_model: Optional[str] = None
    selected_model: Optional[str] = None
    complete: bool = False


def _model_id(value: object) -> Optional[str]:
    if isinstance(value, str):
        model = value.strip()
        if model and model.lower() not in ("unknown", "unknown-model", "<synthetic>"):
            return model
    return None


def _vscode_session_files(transcript_path: str) -> list:
    """VS Code keeps the chat session beside the transcript:
    <ws>/GitHub.copilot-chat/transcripts/<id>.jsonl -> <ws>/chatSessions/<id>.jsonl (or .json, older)."""
    path = os.path.expanduser(transcript_path)
    session_id = os.path.splitext(os.path.basename(path))[0]
    storage = os.path.dirname(os.path.dirname(os.path.dirname(path)))
    user_dir = os.path.dirname(os.path.dirname(storage))
    return [os.path.join(folder, session_id + ext)
            for folder in (os.path.join(storage, "chatSessions"),
                           os.path.join(user_dir, "globalStorage", "emptyWindowChatSessions"))
            for ext in (".jsonl", ".json")]


def _replay_vscode_session(path: str) -> Dict[str, Any]:
    """A .jsonl session is an operation log: kind 0 = snapshot, 1 = set at k,
    2 = push onto k (truncated to i first), 3 = delete at k. A .json session is one snapshot."""
    with open(path, encoding="utf-8") as f:
        if path.endswith(".json"):
            state = json.load(f)
            return state if isinstance(state, dict) else {}
        state: Any = {}
        for line in f:
            try:
                op = json.loads(line)
                kind, keys = op.get("kind"), op.get("k") or []
                if kind == 0:
                    state = op.get("v")
                    continue
                target = state
                for key in (keys if kind == 2 else keys[:-1]):
                    target = target[key]
                if kind == 1 or kind == 3:
                    value = op.get("v") if kind == 1 else None
                    if isinstance(target, list) and keys[-1] >= len(target):
                        target.extend([None] * (keys[-1] - len(target) + 1))
                    target[keys[-1]] = value
                elif kind == 2:
                    if op.get("i") is not None:
                        del target[op["i"]:]
                    items = op.get("v")
                    target.extend(items if isinstance(items, list) else [items])
            except (ValueError, KeyError, IndexError, TypeError, AttributeError):
                continue
    return state if isinstance(state, dict) else {}


def vscode_session_model(transcript_path: str) -> str:
    """The model VS Code Copilot will use for this session: the picked model, or for Auto the model
    the last reply was routed to. VS Code saves this file about every 60s, so a switch made just
    before the prompt, or a brand-new session, may not be there yet. "" when unknown."""
    for path in _vscode_session_files(transcript_path):
        if not os.path.isfile(path):
            continue
        try:
            state = _replay_vscode_session(path)
        except (OSError, UnicodeError, ValueError):
            return ""
        selected = ((state.get("inputState") or {}).get("selectedModel") or {})
        meta = selected.get("metadata") or {}
        picked = str(meta.get("id") or str(selected.get("identifier") or "").split("/")[-1]).strip()
        if picked and picked.lower() != "auto":
            return picked
        for request in reversed(state.get("requests") or []):
            if not isinstance(request, dict):
                continue
            resolved = str(((request.get("result") or {}).get("metadata") or {}).get("resolvedModel") or "").strip()
            if resolved:
                return resolved
            used = str(request.get("modelId") or "").split("/")[-1].strip()
            if used and used.lower() != "auto":
                return used
        return ""
    return ""


def _extract_last_turn(transcript_path: str, stop_time: Optional[int], logger: logging.Logger) -> CopilotTurn:
    """Read the last user turn and distinguish inference metadata from session selection."""
    complete = False
    prompt = ""
    response_parts: List[str] = []
    selected_model = None
    response_selection = None
    observed_model = None
    try:
        with open(transcript_path, encoding="utf-8") as transcript:
            for line in transcript:
                try:
                    entry = json.loads(line)
                except json.JSONDecodeError:
                    continue  # The last line can still be in flight.
                if not isinstance(entry, dict) or not isinstance(entry.get("data"), dict):
                    continue
                event, data = entry.get("type"), entry["data"]
                content = data.get("content")
                if event == "session.start":
                    selected_model = _model_id(data.get("selectedModel"))
                elif event == "session.model_change":
                    selected_model = _model_id(data.get("newModel")) or selected_model
                elif event == "hook.start" and stop_time and data.get("hookType") == "agentStop":
                    complete = complete or (data.get("input") or {}).get("timestamp") == stop_time
                elif event == "user.message" and isinstance(content, str) and content:
                    prompt = content
                    response_parts.clear()
                    observed_model = None
                    response_selection = None
                elif prompt and event in ("assistant.message", "assistant.usage"):
                    if event == "assistant.message" and isinstance(content, str) and content:
                        response_parts.append(content)
                    if not (entry.get("agentId") or data.get("agentId") or data.get("parentToolCallId")):
                        if event == "assistant.message":
                            response_selection = selected_model
                        model = _model_id(data.get("model"))
                        if model and model.lower() != "auto":
                            observed_model = model
    except FileNotFoundError:
        return CopilotTurn()
    except (OSError, UnicodeError) as exc:
        logger.warning(f"Could not read transcript {transcript_path}: {exc}")
        return CopilotTurn()

    return CopilotTurn(prompt, "".join(response_parts), observed_model, response_selection, complete)


def _read_turn(transcript_path: str, stop_time: Optional[int], logger: logging.Logger) -> CopilotTurn:
    """stop_time is the CLI's own timestamp for this agentStop, or None for VS Code."""
    if not transcript_path:
        return CopilotTurn()
    turn = _extract_last_turn(transcript_path, stop_time, logger)
    # The CLI starts this hook before writing the turn, so until its agentStop line appears the
    # transcript still ends with the previous turn. VS Code writes the turn first.
    for _ in range(5):
        if turn.complete or (not stop_time and turn.reply):
            break
        time.sleep(0.2)
        turn = _extract_last_turn(transcript_path, stop_time, logger)
    return turn


def _read_calls(session_id: str, transcript_path: str, last_id: int, logger: logging.Logger) -> List[Dict[str, Any]]:
    """The model calls the CLI recorded since last_id (since the turn began when that is 0)."""
    # <copilot home>/session-state/<session>/events.jsonl. VS Code has no such database.
    db = pathlib.Path(transcript_path).parents[2] / "session-store.db" if transcript_path else None
    if not sqlite3 or not session_id or not db or not db.is_file():
        return []
    try:
        connection = sqlite3.connect(db.as_uri() + "?mode=ro", uri=True, timeout=1)
        try:
            rows = connection.execute(
                "SELECT id, model, input_tokens, cache_read_tokens, cache_write_tokens, output_tokens, total_nano_aiu"
                " FROM assistant_usage_events WHERE session_id = ?1 AND id > ?2 AND (?2 > 0 OR turn_index ="
                " (SELECT MAX(turn_index) FROM assistant_usage_events WHERE session_id = ?1)) ORDER BY id",
                (session_id, last_id),
            ).fetchall()
        finally:
            connection.close()
    except sqlite3.Error as exc:  # Older CLI versions do not record usage.
        logger.info(f"No Copilot usage available: {exc}")
        return []
    return [{
        "callId": f"{session_id}:{row_id}",
        "model": model,
        "inputTokens": (prompt or 0) - (cached or 0) - (written or 0),  # Copilot counts both in the input.
        "cacheReadTokens": cached or 0,
        "cacheWriteTokens": written or 0,
        "outputTokens": output or 0,
        "nanoAiu": nano_aiu or 0,
    } for row_id, model, prompt, cached, written, output, nano_aiu in rows if model]


def run_agent_stop_hook() -> None:
    """Read the turn's transcript and ingest it; falls back to metadata-only if empty."""
    logger = setup_logger("hook-executions.log")
    logger.info("=== agentStop hook started ===")
    try:
        input_data = _alias_camel_keys(json.load(sys.stdin))
        logger.info("agentStop input:\n%s", json.dumps(input_data, indent=2))
        session_info = resolve_session_info(input_data, logger)
        transcript_path = os.path.expanduser(input_data.get("transcript_path") or "")
        # The CLI sends epoch milliseconds, VS Code an ISO string.
        timestamp = input_data.get("timestamp")
        turn = _read_turn(transcript_path, timestamp if isinstance(timestamp, int) else None, logger)
        session_id = str(input_data.get("session_id") or "")
        usage_key = f"usage:{session_id}"
        calls: List[Dict[str, Any]] = []
        if MODE == "atlas":
            last_id = load_session_state(usage_key, logger).get("last_id", 0)
            calls = _read_calls(session_id, transcript_path, last_id, logger)
        model, model_source = turn.observed_model or (calls[-1]["model"] if calls else None), "transcript"
        if model is None and turn.reply:
            model, model_source = turn.selected_model, "session_selection"
        if model is None and turn.reply and "copilot-chat" in transcript_path.lower():
            # VS Code's transcript has no model; its chat session file does (saved about every 60s).
            model, model_source = vscode_session_model(transcript_path) or None, "session_selection"

        has_content = bool(turn.prompt or turn.reply)
        if has_content:
            logger.info(f"Extracted turn — prompt: {len(turn.prompt)} chars, response: {len(turn.reply)} chars")
        else:
            logger.info("No conversational content found in transcript — ingesting metadata only")
        sent = send_ingestion_data(
            hook_name="agentStop",
            request_payload=turn.prompt if has_content else input_data,
            response_payload=turn.reply if has_content else {},
            response_model=model,
            model_source=model_source,
            calls=calls,
            session_info=session_info,
            input_data=input_data,
            guardrails=False,
            logger=logger,
        )
        if calls and sent is not None:
            save_session_state(usage_key, {"last_id": int(calls[-1]["callId"].rsplit(":", 1)[1])}, logger)
        logger.info("=== agentStop hook completed ===")
    except Exception as e:
        logger.error(f"Main error: {e}")
    print(json.dumps({}))
    sys.exit(0)
