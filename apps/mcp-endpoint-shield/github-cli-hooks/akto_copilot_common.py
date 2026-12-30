#!/usr/bin/env python3
"""Read agentStop transcripts for GitHub Copilot CLI and VS Code Copilot, and the model VS Code Copilot runs."""
import glob
import json
import logging
import os
import pathlib
import re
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
    turn_id: str = ""


def _model_id(value: object) -> Optional[str]:
    if isinstance(value, str):
        model = value.strip()
        if model and model.lower() not in ("unknown", "unknown-model", "<synthetic>"):
            return model
    return None


def _extract_last_turn(transcript_path: str, stop_time: Optional[int], logger: logging.Logger) -> CopilotTurn:
    """Read the last user turn and distinguish inference metadata from session selection."""
    complete = False
    prompt = turn_id = ""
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
                elif event == "session.resume":
                    selected_model = _model_id(data.get("selectedModel")) or selected_model
                elif event == "session.model_change":
                    selected_model = _model_id(data.get("newModel")) or selected_model
                elif event == "hook.start" and stop_time and data.get("hookType") == "agentStop":
                    complete = complete or (data.get("input") or {}).get("timestamp") == stop_time
                elif event == "user.message" and isinstance(content, str) and content:
                    prompt = content
                    turn_id = str(entry.get("id") or "")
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

    return CopilotTurn(prompt, "".join(response_parts), observed_model, response_selection, complete, turn_id)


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


def _vscode_user_dir() -> str:
    """User data folder of the VS Code (stable or Insiders) that saved its settings last; "" when there is none."""
    if sys.platform == "win32":
        base = os.getenv("APPDATA") or os.path.expanduser("~/AppData/Roaming")
    elif sys.platform == "darwin":
        base = os.path.expanduser("~/Library/Application Support")
    else:
        base = os.getenv("XDG_CONFIG_HOME") or os.path.expanduser("~/.config")
    found = []
    for name in ("Code", "Code - Insiders"):
        user_dir = os.path.join(base, name, "User")
        try:
            found.append((os.path.getmtime(os.path.join(user_dir, "globalStorage", "state.vscdb")), user_dir))
        except OSError:
            continue
    return max(found)[1] if found else ""


VSCODE_PICKER_KEY = "chat.currentLanguageModel.panel"
# VS Code's agent chats run on the Copilot CLI runtime and keep their picker under a key of their own,
# saved as "agent-host-copilotcli:<model>": "agent-host-copilotcli:auto", "agent-host-copilotcli:ollama/Ollama/qwen2.5:0.5b".
AGENT_HOST_PICKER_KEY = "chat.currentLanguageModel.panel.agent-host-copilotcli"
AGENT_HOST_PICKER_PREFIX = "agent-host-copilotcli:"


def _vscode_picker(user_dir: str, logger: logging.Logger, key: str = VSCODE_PICKER_KEY) -> str:
    """The model picked last in any VS Code window, as VS Code saves it: "copilot/auto", "copilot/gpt-6-luna"."""
    if not user_dir or sqlite3 is None:
        return ""
    uri = pathlib.Path(user_dir, "globalStorage", "state.vscdb").as_uri() + "?mode=ro"
    try:
        db = sqlite3.connect(uri, uri=True, timeout=0.5)
        try:
            row = db.execute("SELECT value FROM ItemTable WHERE key = ?", (key,)).fetchone()
        finally:
            db.close()
    except sqlite3.Error as e:
        logger.warning(f"Could not read the VS Code model setting: {e}")
        return ""
    value = row[0] if row else ""
    return value.decode("utf-8", "replace") if isinstance(value, bytes) else str(value or "")


def _vscode_answered_model(user_dir: str, session_id: str) -> str:
    """The model that gave this chat's last saved reply; on Auto nothing names it earlier."""
    if not user_dir or not session_id:
        return ""
    name = glob.escape(session_id) + ".jsonl"
    root = glob.escape(user_dir)
    for path in (glob.glob(os.path.join(root, "globalStorage", "emptyWindowChatSessions", name))
                 + glob.glob(os.path.join(root, "workspaceStorage", "*", "chatSessions", name))):
        try:
            with open(path, encoding="utf-8", errors="replace") as chat:
                models = re.findall(r'"resolvedModel":"([^"]+)"', chat.read())
        except OSError:
            continue
        if models:
            return models[-1]
    return ""


def vscode_model(session_id: str, logger: logging.Logger, new_prompt: bool = False) -> str:
    """The model a VS Code chat runs, "" when unknown. Its hooks name the model only when the chat starts.

    The model picker is shared by all windows, so it counts only once it changes after this chat's previous
    prompt; until then the chat keeps the model it started with. new_prompt: this is the prompt hook, which
    remembers the picker for the next one."""
    try:
        saved = str(load_session_state(session_id, logger).get("model") or "") if session_id else ""
        user_dir = _vscode_user_dir()
        picker = _vscode_picker(user_dir, logger)
        picked = picker.rsplit("/", 1)[-1]
        picker_key = f"vscode_picker:{session_id}"  # a row of its own: the session's row is sent as headers
        model = saved or picked
        if new_prompt and session_id and picker:
            before = load_session_state(picker_key, logger).get("model")
            if before and before != picker:
                model = picked
            save_session_state(picker_key, {"model": picker}, logger)
            save_session_state(session_id, {"model": model}, logger)
        if model.lower() == "auto":
            model = _vscode_answered_model(user_dir, session_id)
        return _model_id(model) or ""
    except Exception as e:  # Without a model the prompt is still checked, only not by model.
        logger.warning(f"Could not find the VS Code model: {e}")
        return ""


def _is_vscode_agent_chat(session_id: str) -> bool:
    """True when VS Code's agent chat, not the Copilot CLI, started this session (its workspace.yaml says so)."""
    path = os.path.join(os.path.expanduser(os.getenv("COPILOT_HOME") or "~/.copilot"),
                        "session-state", session_id, "workspace.yaml")
    try:
        with open(path, encoding="utf-8", errors="replace") as workspace:
            return any(line.split(":", 1)[-1].strip() == "vscode-agent-host"
                       for line in workspace if line.startswith("client_name:"))
    except OSError:
        return False


def vscode_agent_chat_model(session_id: str, prompt_id: str, logger: logging.Logger) -> str:
    """For the prompt hook of a VS Code agent chat: the model just picked in VS Code, "" to use the transcript.

    VS Code hands a picker change to the runtime only when the prompt is sent, and the runtime writes it to the
    transcript about 0.1 s later, which can be after this hook reads it. VS Code saves the picker as soon as it
    is picked. The picker is shared by every chat, so it counts only for the first prompt sent from any VS Code
    agent chat after it changed; otherwise the transcript, written by then, names this chat's model.
    prompt_id (the hook input's timestamp) lets a second run of the hook for the same prompt agree."""
    try:
        if not session_id or not _is_vscode_agent_chat(session_id):
            return ""
        picker = _vscode_picker(_vscode_user_dir(), logger, AGENT_HOST_PICKER_KEY)
        if not picker:
            return ""
        last_key = "vscode_agent_picker"  # a row of its own: a session's row is sent as headers
        last = load_session_state(last_key, logger)
        if picker == last.get("model"):
            if (last.get("session"), last.get("prompt")) != (session_id, prompt_id):
                return ""
        else:
            save_session_state(last_key, {"model": picker, "session": session_id, "prompt": prompt_id}, logger)
        model = picker[len(AGENT_HOST_PICKER_PREFIX):] if picker.startswith(AGENT_HOST_PICKER_PREFIX) else picker
        return "" if model.strip().lower() == "auto" else (_model_id(model) or "")
    except Exception as e:  # Without it the transcript still names the model.
        logger.warning(f"Could not read the VS Code agent chat model: {e}")
        return ""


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
        saved = load_session_state(usage_key, logger)
        if isinstance(timestamp, int) and not turn.complete and turn.turn_id and turn.turn_id == saved.get("last_turn"):
            turn = CopilotTurn()  # Still the previous turn, already recorded: send only this turn's usage.
        calls: List[Dict[str, Any]] = []
        if MODE == "atlas":
            calls = _read_calls(session_id, transcript_path, saved.get("last_id", 0), logger)
        model, model_source = turn.observed_model or (calls[-1]["model"] if calls else None), "transcript"
        if model is None and turn.reply:
            model, model_source = turn.selected_model, "session_selection"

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
        if sent is not None:
            save_session_state(usage_key, {
                "last_id": int(calls[-1]["callId"].rsplit(":", 1)[1]) if calls else None,
                "last_turn": turn.turn_id or None,
            }, logger)
        logger.info("=== agentStop hook completed ===")
    except Exception as e:
        logger.error(f"Main error: {e}")
    print(json.dumps({}))
    sys.exit(0)
