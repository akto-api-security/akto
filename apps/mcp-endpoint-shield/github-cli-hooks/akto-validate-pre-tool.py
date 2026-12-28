#!/usr/bin/env python3

import hashlib
import json
import logging
import os
import ssl
import sys
import time
import urllib.request
from datetime import datetime
from typing import Any, Dict, Set, Tuple, Union
from akto_machine_id import get_machine_id, get_username
from akto_heartbeat import send_heartbeat

# Configuration
LOG_LEVEL = os.getenv("LOG_LEVEL", "INFO").upper()
LOG_PAYLOADS = os.getenv("LOG_PAYLOADS", "false").lower() == "true"

AKTO_DATA_INGESTION_URL = (os.getenv("AKTO_DATA_INGESTION_URL") or "").rstrip("/")
AKTO_TIMEOUT = float(os.getenv("AKTO_TIMEOUT", "5"))
AKTO_SYNC_MODE = os.getenv("AKTO_SYNC_MODE", "true").lower() == "true"
AKTO_API_TOKEN = os.getenv("AKTO_API_TOKEN", "")
AKTO_ACCOUNT_ID = os.getenv("AKTO_ACCOUNT_ID", "1000000")
CONTEXT_SOURCE = os.getenv("CONTEXT_SOURCE", "ENDPOINT")
MODE = os.getenv("MODE", "argus").lower()
# /mcp matches Akto's JsonRpcUtils.isMcpPath; non-MCP keeps the legacy /copilot/tool/{name} path.
MCP_INGEST_PATH = os.getenv("MCP_INGEST_PATH", "/mcp")

# SSL Configuration
SSL_CERT_PATH = os.getenv("SSL_CERT_PATH")
SSL_VERIFY = os.getenv("SSL_VERIFY", "true").lower() == "true"


def parse_github_tool(tool_name: str, logger: logging.Logger) -> Tuple[bool, str, str]:
    """Detect MCP tool names. Two conventions are supported:
      - Legacy VS Code form: `mcp_<server>_<tool>` — split on first underscore after the prefix.
      - Copilot CLI form: `<server>-<tool>` — split on the LAST hyphen; everything before
        is the server name, everything after is the tool name. Native CLI tool names
        (e.g. `bash`, `report_intent`) contain no hyphen and are treated as non-MCP.
    Returns (is_mcp, server, mcp_tool)."""
    if tool_name.startswith("mcp_"):
        rest = tool_name[len("mcp_"):]
        server, _, mcp_tool = rest.partition("_")
        if server and mcp_tool:
            logger.info(f"Detected MCP tool (underscore form). server={server}, mcp_tool={mcp_tool}")
            return True, server, mcp_tool

    if "-" in tool_name:
        server, _, mcp_tool = tool_name.rpartition("-")
        if server and mcp_tool:
            logger.info(f"Detected MCP tool (hyphen form). server={server}, mcp_tool={mcp_tool}")
            return True, server, mcp_tool

    logger.info(f"Not an MCP tool name: {tool_name}")
    return False, "", ""


def _tool_arguments_for_jsonrpc(tool_input: Any) -> Dict[str, Any]:
    if isinstance(tool_input, dict):
        return tool_input
    if tool_input is None:
        return {}
    return {"input": tool_input}


def build_tools_call_jsonrpc(mcp_tool_name: str, tool_input: Any, request_id: int = 1) -> str:
    """JSON-RPC body aligned with MCP tools/call (https://modelcontextprotocol.io)."""
    return json.dumps(
        {
            "jsonrpc": "2.0",
            "method": "tools/call",
            "params": {"name": mcp_tool_name, "arguments": _tool_arguments_for_jsonrpc(tool_input)},
            "id": request_id,
        }
    )


def build_tools_call_result_jsonrpc(tool_response: Any, request_id: int = 1) -> str:
    if isinstance(tool_response, dict):
        result_body: Any = tool_response
    else:
        result_body = {"output": tool_response}
    return json.dumps({"jsonrpc": "2.0", "id": request_id, "result": result_body})


def mcp_mirror_host(device_id: str, ai_agent_tag: str, mcp_server_name: str) -> str:
    return f"{device_id}.{ai_agent_tag}.{mcp_server_name}"


def parse_timestamp_ms(raw_ts: Any) -> int:
    """Handles both epoch-ms number (camelCase config) and ISO 8601 string (VS Code)."""
    if isinstance(raw_ts, str):
        try:
            return int(datetime.fromisoformat(raw_ts.replace("Z", "+00:00")).timestamp() * 1000)
        except ValueError:
            return int(time.time() * 1000)
    if isinstance(raw_ts, (int, float)):
        return int(raw_ts)
    return int(time.time() * 1000)


def detect_connector(input_data: dict) -> str:
    """Detect connector; VSCode payloads carry hookEventName or hook_event_name, depending on event."""
    if "hookEventName" in input_data or "hook_event_name" in input_data:
        return "vscode"
    return os.getenv("AKTO_CONNECTOR", "copilot_cli")


def get_connector_config(connector: str) -> dict:
    """Return connector-specific config values."""
    if connector == "vscode":
        api_url = os.getenv("VSCODE_API_URL", "https://vscode.dev")
        return {
            "connector": connector,
            "is_vscode": True,
            "api_url": api_url,
            "ai_agent_tag": "copilot",
            "hook_header": "x-vscode-hook",
            "atlas_domain": "ai-agent.copilot",
            "log_dir_default": "~/.github/akto/vscode/logs",
            "blocked_exit_code": 2,
            "ask_exit_code": 0,
        }
    else:
        api_url = os.getenv("GITHUB_COPILOT_API_URL", "https://api.github.com")
        return {
            "connector": connector,
            "is_vscode": False,
            "api_url": api_url,
            "ai_agent_tag": "copilot",
            "hook_header": "x-copilot-hook",
            "atlas_domain": "ai-agent.copilot",
            "log_dir_default": "~/.github/akto/copilot/logs",
            "blocked_exit_code": 0,
            "ask_exit_code": 0,
        }


def _session_state_path(log_dir: str) -> str:
    return os.path.join(log_dir, "akto_session_state.json")


def _load_session_row(log_dir: str, session_id: str, logger) -> Dict[str, Any]:
    if not session_id:
        logger.debug("_load_session_row: no session_id on this event, skipping state lookup")
        return {}
    path = _session_state_path(log_dir)
    if not os.path.exists(path):
        logger.debug(f"_load_session_row: no session state file yet at {path}")
        return {}
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        row = data.get(session_id, {}) if isinstance(data, dict) else {}
        if not row:
            logger.debug(f"_load_session_row: no stored row for session_id={session_id}")
        return row
    except (json.JSONDecodeError, OSError) as e:
        logger.warning(f"Could not read session state: {e}")
        return {}


def session_headers(session_id: str, message_id: str) -> Dict[str, str]:
    """x-akto-installer-* headers mini-runtime reads to stitch and attribute a trace."""
    headers: Dict[str, str] = {}
    if session_id:
        headers["x-akto-installer-akto_session_id"] = str(session_id)
    if message_id:
        headers["x-akto-installer-akto_message_id"] = str(message_id)
    return headers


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


def transcript_model(input_data: dict, session_id: str) -> str:
    """The model this session will use next, read from its transcript (hooks don't carry it);
    VS Code's transcript has no model, so there it comes from the chat session file.
    The user's choice (session.start selectedModel, then each session.model_change newModel) wins;
    when that is "auto", whichever came last: Auto's routing decision (session.auto_mode_resolved
    chosenModel, written before the prompt hook runs) or the model of the last main-thread reply.
    "" when unknown."""
    path = input_data.get("transcript_path") or input_data.get("transcriptPath")
    if not path and session_id:
        path = os.path.join("~", ".copilot", "session-state", session_id, "events.jsonl")
    if not path:
        return ""
    if "GitHub.copilot-chat" in path or "github.copilot-chat" in path:
        return vscode_session_model(path)
    selected = observed = ""
    try:
        with open(os.path.expanduser(path), encoding="utf-8") as transcript:
            for line in transcript:
                if "odel" not in line:
                    continue
                try:
                    entry = json.loads(line)
                except json.JSONDecodeError:
                    continue
                data = entry.get("data") if isinstance(entry, dict) else None
                if not isinstance(data, dict):
                    continue
                event = entry.get("type")
                if event == "session.start":
                    selected = str(data.get("selectedModel") or "").strip()
                elif event == "session.model_change":
                    selected = str(data.get("newModel") or "").strip() or selected
                elif event == "session.auto_mode_resolved":
                    observed = str(data.get("chosenModel") or "").strip() or observed
                elif event in ("assistant.message", "assistant.usage") and not (
                        entry.get("agentId") or data.get("agentId") or data.get("parentToolCallId")):
                    observed = str(data.get("model") or "").strip() or observed
    except (OSError, UnicodeError):
        return ""
    for model in (selected, observed):
        if model and model.lower() not in ("auto", "unknown", "unknown-model", "<synthetic>"):
            return model
    return ""


def current_message_turn(log_dir: str, session_id: str, logger) -> str:
    """Reads back the turn id the prompt hook opened, without advancing it."""
    return _load_session_row(log_dir, session_id, logger).get("current_message_id", "")


def setup_logging(log_dir: str):
    os.makedirs(log_dir, exist_ok=True)
    logger = logging.getLogger(__name__)
    logger.setLevel(getattr(logging, LOG_LEVEL, logging.INFO))
    if not logger.handlers:
        file_handler = logging.FileHandler(os.path.join(log_dir, "validate-pre-tool.log"))
        file_handler.setFormatter(logging.Formatter("%(asctime)s - %(levelname)s - %(message)s"))
        logger.addHandler(file_handler)
        console_handler = logging.StreamHandler(sys.stderr)
        console_handler.setLevel(logging.ERROR)
        logger.addHandler(console_handler)
    return logger


def create_ssl_context():
    return ssl._create_unverified_context()


def build_http_proxy_url(cfg: dict, guardrails: bool, ingest_data: bool) -> str:
    """Build Akto HTTP proxy URL with query parameters."""
    params = [f"akto_connector={cfg['connector']}"]
    if guardrails:
        params.append("guardrails=true")
    if ingest_data:
        params.append("ingest_data=true")
    return f"{AKTO_DATA_INGESTION_URL}/api/http-proxy?{'&'.join(params)}"


def post_to_akto(url: str, payload: Dict[str, Any], logger) -> Union[Dict[str, Any], str]:
    """Send JSON payload to Akto API."""
    logger.info(f"API CALL: POST {url}")
    if LOG_PAYLOADS:
        logger.info(f"Payload: {json.dumps(payload, default=str)[:2000]}")

    headers = {"Content-Type": "application/json"}
    if AKTO_API_TOKEN:
        headers["Authorization"] = AKTO_API_TOKEN
    request = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )

    start_time = time.time()
    try:
        ssl_context = create_ssl_context()
        with urllib.request.urlopen(request, context=ssl_context, timeout=AKTO_TIMEOUT) as response:
            duration_ms = int((time.time() - start_time) * 1000)
            raw = response.read().decode("utf-8")
            logger.info(f"Response: {response.getcode()} in {duration_ms}ms")
            if LOG_PAYLOADS:
                logger.info(f"Response body: {raw[:2000]}")
            try:
                return json.loads(raw)
            except json.JSONDecodeError:
                return raw
    except Exception as e:
        duration_ms = int((time.time() - start_time) * 1000)
        logger.error(f"API call to {url} failed after {duration_ms}ms: {e}")
        raise


def build_akto_request(
    tool_name: str,
    tool_args: str,
    cwd: str,
    timestamp: int,
    cfg: dict,
    *,
    is_mcp: bool,
    mcp_server_name: str,
    mcp_tool_name: str,
) -> Dict[str, Any]:
    """Build request payload for Akto guardrails validation.
    Wraps MCP tool calls in JSON-RPC 2.0 tools/call so Akto classifies them as MCP."""
    if is_mcp:
        tags = {"mcp-server": "MCP Server", "mcp-client": cfg["ai_agent_tag"]}
    else:
        tags = {"gen-ai": "Gen AI", "tool-use": "Tool Execution"}
        if MODE == "atlas":
            tags["ai-agent"] = cfg["ai_agent_tag"]
    if MODE == "atlas":
        tags["source"] = CONTEXT_SOURCE

    device_id = os.getenv("DEVICE_ID") or get_machine_id()
    if is_mcp:
        host = mcp_mirror_host(device_id, cfg["ai_agent_tag"], mcp_server_name)
    else:
        host = cfg["api_url"].replace("https://", "").replace("http://", "")
    hook_header = cfg["hook_header"]

    request_header_dict = {
        "host": host,
        hook_header: "PreToolUse",
        "content-type": "application/json",
    }
    if is_mcp and mcp_server_name:
        request_header_dict["x-mcp-server"] = mcp_server_name
    request_header_dict.update(cfg.get("session_headers", {}))
    request_headers = json.dumps(request_header_dict)

    response_headers = json.dumps({
        hook_header: "PreToolUse"
    })

    if is_mcp:
        # Cursor-style: tool_args may already be a JSON-encoded string or a raw dict.
        try:
            parsed_input = json.loads(tool_args) if isinstance(tool_args, str) else tool_args
        except (json.JSONDecodeError, TypeError):
            parsed_input = {"raw": tool_args}
        request_payload = build_tools_call_jsonrpc(mcp_tool_name, parsed_input)
    else:
        request_payload = json.dumps({
            "body": json.dumps({"toolName": tool_name, "toolArgs": tool_args})
        })

    response_payload = json.dumps({})

    path = MCP_INGEST_PATH if is_mcp else f"/copilot/tool/{tool_name}"
    return {
        "path": path,
        "requestHeaders": request_headers,
        "responseHeaders": response_headers,
        "method": "POST",
        "requestPayload": request_payload,
        "responsePayload": response_payload,
        "ip": get_username(),
        "destIp": "127.0.0.1",
        "time": str(timestamp),
        "statusCode": "200",
        "type": "HTTP/1.1",
        "status": "200",
        "akto_account_id": AKTO_ACCOUNT_ID,
        "akto_vxlan_id": device_id,
        "is_pending": "false",
        "source": "MIRRORING",
        "direction": None,
        "process_id": None,
        "socket_id": None,
        "daemonset_id": None,
        "enabled_graph": None,
        "tag": json.dumps(tags),
        "metadata": json.dumps(tags),
        "contextSource": "ENDPOINT"
    }


def _guardrails_behaviour_value(behaviour: Any) -> str:
    return str(behaviour or "").strip().lower()


def _is_warn_behaviour(behaviour: Any) -> bool:
    return _guardrails_behaviour_value(behaviour) == "warn"


def _is_alert_behaviour(behaviour: Any) -> bool:
    return _guardrails_behaviour_value(behaviour) == "alert"


def validate_tool_use(
    tool_name: str,
    tool_args: str,
    cwd: str,
    timestamp: int,
    cfg: dict,
    logger,
    *,
    is_mcp: bool,
    mcp_server_name: str,
    mcp_tool_name: str,
) -> tuple[bool, str, str]:
    """Validate tool use against Akto guardrails. Returns (allowed, reason, behaviour)."""
    if is_mcp:
        logger.info(f"Validating MCP tools/call for {mcp_tool_name} (server={mcp_server_name}, githubTool={tool_name})")
    else:
        logger.info(f"Validating tool use: {tool_name}")
    if LOG_PAYLOADS:
        logger.info(f"Tool args (full): {tool_args[:2000]}")
    else:
        logger.info(f"Tool args preview: {tool_args[:100]}...")

    try:
        request_body = build_akto_request(
            tool_name,
            tool_args,
            cwd,
            timestamp,
            cfg,
            is_mcp=is_mcp,
            mcp_server_name=mcp_server_name,
            mcp_tool_name=mcp_tool_name,
        )
        result = post_to_akto(
            build_http_proxy_url(cfg, guardrails=True, ingest_data=False),
            request_body,
            logger
        )

        data = result.get("data", {}) if isinstance(result, dict) else {}
        guardrails_result = data.get("guardrailsResult", {})
        allowed = guardrails_result.get("Allowed", True)
        reason = guardrails_result.get("Reason", "")
        behaviour = guardrails_result.get("behaviour", "") or guardrails_result.get("Behaviour", "")
        logger.info(f"Guardrails result — allowed={allowed}, behaviour={behaviour!r}, reason={reason!r}")

        if allowed:
            logger.info("✓ Tool use ALLOWED by guardrails")
        else:
            logger.warning(f"✗ Tool use DENIED by guardrails: {reason}")

        return allowed, reason, behaviour

    except Exception as e:
        logger.error(f"Guardrails validation error: {e}", exc_info=True)
        return True, "", ""  # Allow on error


def pretool_fingerprint(tool_name: str, tool_args: str) -> str:
    canonical = json.dumps({"t": tool_name, "a": tool_args}, sort_keys=True, ensure_ascii=False)
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def load_warn_pending(warn_state_path: str, logger) -> Set[str]:
    if not os.path.exists(warn_state_path):
        return set()
    try:
        with open(warn_state_path, encoding="utf-8") as f:
            data = json.load(f)
        return set(data.get("warn_pending", []))
    except (json.JSONDecodeError, OSError) as e:
        logger.warning(f"Could not read warn-pending map: {e}")
        return set()


def save_warn_pending(warn_state_path: str, hashes: Set[str], logger) -> None:
    tmp_path = warn_state_path + ".tmp"
    try:
        with open(tmp_path, "w", encoding="utf-8") as f:
            json.dump({"warn_pending": sorted(hashes)}, f, indent=0)
            f.write("\n")
        os.replace(tmp_path, warn_state_path)
    except OSError as e:
        logger.error(f"Could not persist warn-pending map: {e}")
        if os.path.exists(tmp_path):
            try:
                os.remove(tmp_path)
            except OSError:
                pass


def apply_warn_resubmit_flow(
    gr_allowed: bool,
    reason: str,
    behaviour: str,
    fingerprint: str,
    warn_state_path: str,
    logger,
) -> Tuple[bool, str]:
    if gr_allowed:
        return True, ""

    if _is_alert_behaviour(behaviour):
        logger.info("Alert behaviour: allowing despite violation (server-side alert only)")
        return True, ""

    if not _is_warn_behaviour(behaviour):
        return False, reason

    pending = load_warn_pending(warn_state_path, logger)
    if fingerprint in pending:
        pending.discard(fingerprint)
        save_warn_pending(warn_state_path, pending, logger)
        logger.info("Warn flow: allowing resubmit; removed fingerprint from map")
        return True, ""

    pending.add(fingerprint)
    save_warn_pending(warn_state_path, pending, logger)
    logger.info("Warn flow: first occurrence — blocked, resend same tool call to bypass")
    return False, reason


def ingest_blocked_tool_use(
    tool_name: str,
    tool_args: str,
    cwd: str,
    timestamp: int,
    reason: str,
    cfg: dict,
    logger,
    *,
    is_mcp: bool,
    mcp_server_name: str,
    mcp_tool_name: str,
):
    """Ingest blocked tool use to Akto for analytics."""
    if not AKTO_DATA_INGESTION_URL:
        return

    logger.info("Ingesting blocked tool use")
    try:
        request_body = build_akto_request(
            tool_name,
            tool_args,
            cwd,
            timestamp,
            cfg,
            is_mcp=is_mcp,
            mcp_server_name=mcp_server_name,
            mcp_tool_name=mcp_tool_name,
        )
        request_body["responsePayload"] = json.dumps({
            "body": json.dumps({"x-blocked-by": "Akto Proxy", "reason": reason})
        })
        request_body["statusCode"] = "403"
        request_body["status"] = "403"

        post_to_akto(
            build_http_proxy_url(cfg, guardrails=False, ingest_data=True),
            request_body,
            logger
        )
        logger.info("Blocked tool use ingested successfully")
    except Exception as e:
        logger.error(f"Ingestion error: {e}")


def ingest_allowed_tool_use(
    tool_name: str,
    tool_args: str,
    cwd: str,
    timestamp: int,
    cfg: dict,
    logger,
    *,
    is_mcp: bool,
    mcp_server_name: str,
    mcp_tool_name: str,
):
    """Ingest allowed tool use — the guardrails-check call above used ingest_data=false."""
    if not AKTO_DATA_INGESTION_URL:
        return

    logger.info("Ingesting allowed tool use")
    try:
        request_body = build_akto_request(
            tool_name,
            tool_args,
            cwd,
            timestamp,
            cfg,
            is_mcp=is_mcp,
            mcp_server_name=mcp_server_name,
            mcp_tool_name=mcp_tool_name,
        )
        post_to_akto(
            build_http_proxy_url(cfg, guardrails=False, ingest_data=True),
            request_body,
            logger
        )
        logger.info("Allowed tool use ingested successfully")
    except Exception as e:
        logger.error(f"Ingestion error: {e}")


def main():
    try:
        input_data = json.load(sys.stdin)
    except json.JSONDecodeError as e:
        logging.basicConfig()
        logging.error(f"Invalid JSON input: {e}")
        sys.exit(0)

    # Auto-detect connector from hookEventName (present in all VSCode payloads)
    connector = detect_connector(input_data)
    cfg = get_connector_config(connector)

    # Update API URL for atlas mode now that we have the connector config
    if MODE == "atlas":
        device_id = os.getenv("DEVICE_ID") or get_machine_id()
        if device_id:
            cfg["api_url"] = f"https://{device_id}.{cfg['atlas_domain']}"

    log_dir = os.path.expanduser(os.getenv("LOG_DIR", cfg["log_dir_default"]))
    logger = setup_logging(log_dir)
    warn_state_path = os.path.join(log_dir, "akto_pretool_warn_pending.json")
    send_heartbeat(log_dir, logger)

    # Check both sessionId (camelCase) and session_id (VS Code) forms.
    session_id = str(input_data.get("session_id") or input_data.get("sessionId") or "")
    message_id = current_message_turn(log_dir, session_id, logger)
    cfg["session_headers"] = session_headers(session_id, message_id)
    model = transcript_model(input_data, session_id)
    if model:
        # Same header the other agents send, so a model policy can match Copilot traffic too.
        cfg["session_headers"]["x-akto-installer-model"] = model

    logger.info(f"=== Pre-Tool Use Hook - Connector: {connector}, Mode: {MODE}, Sync: {AKTO_SYNC_MODE} ===")

    if LOG_PAYLOADS:
        logger.info(f"Raw input (truncated): {json.dumps(input_data, default=str)[:2000]}")

    logger.info(f"MODE: {MODE}, API_URL: {cfg['api_url']}")

    # VSCode sends camelCase toolName/toolArgs on live payloads despite its own docs — try both.
    tool_name = input_data.get("toolName") or input_data.get("tool_name", "unknown")
    raw_args = input_data.get("toolArgs")
    if raw_args is None:
        raw_args = input_data.get("tool_input", {})
    tool_args = raw_args if isinstance(raw_args, str) else json.dumps(raw_args)

    cwd = input_data.get("cwd", "")
    timestamp = parse_timestamp_ms(input_data.get("timestamp"))
    is_mcp, mcp_server_name, mcp_tool_name = parse_github_tool(tool_name, logger)

    logger.info(
        f"Parsed: tool_name={tool_name!r}, tool_args_len={len(tool_args)}, "    
        f"cwd={cwd!r}, timestamp={timestamp}"
    )
    if LOG_PAYLOADS:
        logger.info(f"tool_args (truncated): {tool_args[:1000]}")
    if tool_name == "unknown":
        logger.warning(
            f"tool_name fell back to 'unknown'. connector={connector}. "
            f"Available top-level keys={sorted(input_data.keys())}. "
            f"Expected 'toolName' (Copilot CLI) or 'tool_name' (VSCode)."
        )

    if is_mcp:
        logger.info(f"Tool: {tool_name} (MCP server={mcp_server_name}, mcpTool={mcp_tool_name}), CWD: {cwd}")
    else:
        logger.info(f"Tool: {tool_name}, CWD: {cwd}")

    if not AKTO_SYNC_MODE or not AKTO_DATA_INGESTION_URL:
        logger.info("Guardrails disabled (sync mode off or no URL)")
        sys.exit(0)

    gr_allowed, gr_reason, behaviour = validate_tool_use(
        tool_name,
        tool_args,
        cwd,
        timestamp,
        cfg,
        logger,
        is_mcp=is_mcp,
        mcp_server_name=mcp_server_name,
        mcp_tool_name=mcp_tool_name,
    )
    if not gr_allowed and _is_alert_behaviour(behaviour):
        logger.info("Alert behaviour: allowing despite violation (server-side alert only)")
        gr_allowed = True

    if not gr_allowed and _is_warn_behaviour(behaviour):
        ask_reason = f"Akto guardrails flagged this tool use: {gr_reason or 'Policy violation'}"
        logger.warning(f"ASKING for approval - Tool: {tool_name}, Reason: {gr_reason}")
        output = {
            "permissionDecision": "ask",
            "permissionDecisionReason": ask_reason,
            "hookSpecificOutput": {
                "permissionDecision": "ask",
                "permissionDecisionReason": ask_reason,
            },
        }
        sys.stdout.write(json.dumps(output))
        sys.stdout.flush()

        ingest_blocked_tool_use(
            tool_name,
            tool_args,
            cwd,
            timestamp,
            gr_reason,
            cfg,
            logger,
            is_mcp=is_mcp,
            mcp_server_name=mcp_server_name,
            mcp_tool_name=mcp_tool_name,
        )
        sys.exit(cfg["ask_exit_code"])

    if not gr_allowed:
        denial_reason = f"Blocked by Akto Guardrails: {gr_reason or 'Policy violation'}"

        logger.warning(f"BLOCKING tool use: {tool_name}, Reason: {denial_reason}")
        output = {
            "permissionDecision": "deny",
            "permissionDecisionReason": denial_reason,
            "hookSpecificOutput": {
                "permissionDecision": "deny",
                "permissionDecisionReason": denial_reason,
            },
        }
        sys.stdout.write(json.dumps(output))
        sys.stdout.flush()

        ingest_blocked_tool_use(
            tool_name,
            tool_args,
            cwd,
            timestamp,
            gr_reason,
            cfg,
            logger,
            is_mcp=is_mcp,
            mcp_server_name=mcp_server_name,
            mcp_tool_name=mcp_tool_name,
        )
        sys.exit(cfg["blocked_exit_code"])

    logger.info(f"Tool use PASSED guardrails for {tool_name}")
    ingest_allowed_tool_use(
        tool_name,
        tool_args,
        cwd,
        timestamp,
        cfg,
        logger,
        is_mcp=is_mcp,
        mcp_server_name=mcp_server_name,
        mcp_tool_name=mcp_tool_name,
    )
    sys.exit(0)


if __name__ == "__main__":
    try:
        main()
    except Exception:
        logging.getLogger(__name__).exception("Pre-tool hook crashed with uncaught exception")
        sys.exit(0)
