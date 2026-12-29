#!/usr/bin/env python3
import hashlib
import json
import logging
import os
import ssl
import sys
import time
import urllib.request
from typing import Any, Dict, Set, Tuple, Union

from akto_machine_id import get_machine_id, get_username
from akto_ingestion_utility import (installer_headers, invoked_by_claude_code, learn_model_alias,
                                    remember_session_model, resolve_session_info)

# Configure logging
LOG_DIR = os.path.expanduser(os.getenv("LOG_DIR", "~/.claude/akto/logs"))
LOG_LEVEL = os.getenv("LOG_LEVEL", "INFO").upper()
LOG_PAYLOADS = os.getenv("LOG_PAYLOADS", "false").lower() == "true"

# Create log directory if it doesn't exist
os.makedirs(LOG_DIR, exist_ok=True)

# Setup logging with both file and console handlers
logger = logging.getLogger(__name__)
logger.setLevel(getattr(logging, LOG_LEVEL, logging.INFO))

# File handler
file_handler = logging.FileHandler(os.path.join(LOG_DIR, "validate-response.log"))
file_handler.setLevel(getattr(logging, LOG_LEVEL, logging.INFO))
file_formatter = logging.Formatter('%(asctime)s - %(levelname)s - %(message)s')
file_handler.setFormatter(file_formatter)
logger.addHandler(file_handler)

# Console handler
console_handler = logging.StreamHandler(sys.stderr)
console_handler.setLevel(logging.ERROR)  # Only show errors in console
logger.addHandler(console_handler)

MODE = os.getenv("MODE", "argus").lower()
AKTO_DATA_INGESTION_URL = (os.getenv("AKTO_DATA_INGESTION_URL") or "").rstrip("/")
AKTO_TIMEOUT = float(os.getenv("AKTO_TIMEOUT", "5"))
AKTO_SYNC_MODE = os.getenv("AKTO_SYNC_MODE", "true").lower() == "true"
AKTO_CONNECTOR = os.getenv("AKTO_CONNECTOR", "claude_code_cli")
AKTO_CONNECTOR_VALUE = os.getenv("AKTO_CONNECTOR_VALUE", "claudecli")
AKTO_API_TOKEN = os.getenv("AKTO_API_TOKEN", "")
CONTEXT_SOURCE = os.getenv("CONTEXT_SOURCE", "ENDPOINT")
WARN_STATE_PATH = os.path.join(LOG_DIR, "akto_response_warn_pending.json")
USAGE_AGENT_PATH = os.path.expanduser("~/.akto-endpoint-shield/usage.json")

# SSL Configuration
SSL_CERT_PATH = os.getenv("SSL_CERT_PATH")
SSL_VERIFY = os.getenv("SSL_VERIFY", "true").lower() == "true"

# Configure CLAUDE_API_URL based on mode
if MODE == "atlas":
    device_id = os.getenv("DEVICE_ID") or get_machine_id()
    CLAUDE_API_URL = f"https://{device_id}.ai-agent.{AKTO_CONNECTOR_VALUE}" if device_id else "https://api.anthropic.com"
    logger.info(f"MODE: {MODE}, Device ID: {device_id}, CLAUDE_API_URL: {CLAUDE_API_URL}")
else:
    CLAUDE_API_URL = os.getenv("CLAUDE_API_URL", "https://api.anthropic.com")
    logger.info(f"MODE: {MODE}, CLAUDE_API_URL: {CLAUDE_API_URL}")


def create_ssl_context():
    return ssl._create_unverified_context()


def build_http_proxy_url(
    *,
    guardrails: bool = False,
    response_guardrails: bool = False,
    ingest_data: bool = False,
) -> str:
    params = []
    if guardrails:
        params.append("guardrails=true")
    if response_guardrails:
        params.append("response_guardrails=true")
    params.append(f"akto_connector={AKTO_CONNECTOR}")
    if ingest_data:
        params.append("ingest_data=true")
    return f"{AKTO_DATA_INGESTION_URL}/api/http-proxy?{'&'.join(params)}"


def post_payload_json(url: str, payload: Dict[str, Any]) -> Union[Dict[str, Any], str]:
    logger.info(f"API CALL: POST {url}")
    if LOG_PAYLOADS:
        logger.debug(f"Request payload: {json.dumps(payload)}")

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
            status_code = response.getcode()
            raw = response.read().decode("utf-8")

            logger.info(f"API RESPONSE: Status {status_code}, Duration: {duration_ms}ms, Size: {len(raw)} bytes")

            if LOG_PAYLOADS:
                logger.debug(f"Response body: {raw}")

            try:
                return json.loads(raw)
            except json.JSONDecodeError:
                return raw
    except Exception as e:
        duration_ms = int((time.time() - start_time) * 1000)
        logger.error(f"API CALL FAILED after {duration_ms}ms: {e}")
        raise


def build_ingestion_payload(
    user_prompt: str, response_text: str, session_info: dict = None,
    model: str = "",
) -> Dict[str, Any]:
    tags = {"gen-ai": "Gen AI"}
    if MODE == "atlas":
        tags["ai-agent"] = AKTO_CONNECTOR_VALUE
        tags["source"] = CONTEXT_SOURCE

    device_id = os.getenv("DEVICE_ID") or get_machine_id()

    host = CLAUDE_API_URL.replace("https://", "").replace("http://", "")

    req_headers = {
        "host": host,
        "x-claude-hook": "Stop",
        "content-type": "application/json",
    }
    if session_info:
        req_headers.update(installer_headers(session_info))
    request_headers = json.dumps(req_headers)

    response_headers = json.dumps({
        "x-claude-hook": "Stop",
        "content-type": "application/json"
    })

    request_payload = json.dumps({
        "body": user_prompt
    })

    response = {"body": response_text}
    if MODE == "atlas" and model:
        response["model"] = model
    response_payload = json.dumps(response)

    return {
        "path": "/v1/messages",
        "requestHeaders": request_headers,
        "responseHeaders": response_headers,
        "method": "POST",
        "requestPayload": request_payload,
        "responsePayload": response_payload,
        "ip": get_username(),
        "destIp": "127.0.0.1",
        "time": str(int(time.time() * 1000)),
        "statusCode": "200",
        "type": "HTTP/1.1",
        "status": "200",
        "akto_account_id": "1000000",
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
        "contextSource": CONTEXT_SOURCE
    }


def _guardrails_behaviour_value(behaviour: Any) -> str:
    return str(behaviour or "").strip().lower()


def _is_warn_behaviour(behaviour: Any) -> bool:
    return _guardrails_behaviour_value(behaviour) == "warn"


def _is_alert_behaviour(behaviour: Any) -> bool:
    return _guardrails_behaviour_value(behaviour) == "alert"


def call_guardrails(
    user_prompt: str, response_text: str, session_info: dict = None
) -> Tuple[bool, str, str]:
    if not response_text.strip():
        return True, "", ""
    if not AKTO_DATA_INGESTION_URL:
        logger.warning("AKTO_DATA_INGESTION_URL not set, allowing response (fail-open)")
        return True, "", ""

    logger.info("Validating assistant response against guardrails")
    if LOG_PAYLOADS:
        logger.debug(f"Response: {response_text}")
    else:
        logger.info(f"Response preview: {response_text[:100]}...")

    try:
        request_body = build_ingestion_payload(
            user_prompt, response_text, session_info
        )
        result = post_payload_json(
            build_http_proxy_url(
                guardrails=False,
                response_guardrails=True,
                ingest_data=False,
            ),
            request_body,
        )

        data = result.get("data", {}) if isinstance(result, dict) else {}
        guardrails_result = data.get("guardrailsResult", {})
        allowed = guardrails_result.get("Allowed", True)
        reason = guardrails_result.get("Reason", "")
        behaviour = guardrails_result.get("behaviour", "") or guardrails_result.get(
            "Behaviour", ""
        )

        if allowed:
            logger.info("Response ALLOWED by guardrails")
        else:
            logger.warning(f"Response DENIED by guardrails: {reason}")

        return allowed, reason, behaviour

    except Exception as e:
        logger.error(f"Guardrails validation error: {e}")
        return True, "", ""


def response_fingerprint(user_prompt: str, response_text: str) -> str:
    canonical = json.dumps(
        {"p": user_prompt, "r": response_text}, sort_keys=True, ensure_ascii=False
    )
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


def load_warn_pending() -> Set[str]:
    if not os.path.exists(WARN_STATE_PATH):
        return set()
    try:
        with open(WARN_STATE_PATH, encoding="utf-8") as f:
            data = json.load(f)
        return set(data.get("warn_pending", []))
    except (json.JSONDecodeError, OSError) as e:
        logger.warning(f"Could not read warn-pending map: {e}")
        return set()


def save_warn_pending(hashes: Set[str]) -> None:
    tmp_path = WARN_STATE_PATH + ".tmp"
    try:
        with open(tmp_path, "w", encoding="utf-8") as f:
            json.dump({"warn_pending": sorted(hashes)}, f, indent=0)
            f.write("\n")
        os.replace(tmp_path, WARN_STATE_PATH)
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
) -> Tuple[bool, str]:
    if gr_allowed:
        return True, ""

    if _is_alert_behaviour(behaviour):
        logger.info(
            "Alert behaviour: allowing despite violation (server-side alert only)"
        )
        return True, ""

    if not _is_warn_behaviour(behaviour):
        return False, reason

    pending = load_warn_pending()
    if fingerprint in pending:
        pending.discard(fingerprint)
        save_warn_pending(pending)
        logger.info("Warn flow: allowing resubmit; removed fingerprint from map")
        return True, ""

    pending.add(fingerprint)
    save_warn_pending(pending)
    return False, reason


def ingest_blocked_response(
    user_prompt: str,
    response_text: str,
    reason: str,
    session_info: dict = None,
):
    if not AKTO_DATA_INGESTION_URL or not AKTO_SYNC_MODE:
        return

    logger.info("Ingesting blocked request data")
    try:
        request_body = build_ingestion_payload(
            user_prompt, response_text, session_info
        )
        request_body["responseHeaders"] = json.dumps(
            {
                "x-claude-hook": "Stop",
                "x-blocked-by": "Akto Proxy",
                "content-type": "application/json",
            }
        )
        request_body["responsePayload"] = json.dumps(
            {
                "body": json.dumps(
                    {
                        "x-blocked-by": "Akto Proxy",
                        "reason": reason or "Policy violation",
                    }
                )
            }
        )
        request_body["statusCode"] = "403"
        request_body["status"] = "403"
        post_payload_json(
            build_http_proxy_url(guardrails=False, ingest_data=True),
            request_body,
        )
        logger.info("Blocked request ingestion successful")
    except Exception as e:
        logger.error(f"Ingestion error: {e}")


def extract_text_from_entry(entry: Dict[str, Any]) -> str:
    content = entry.get("message", {}).get("content", "")
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        parts = []
        for block in content:
            if isinstance(block, dict) and block.get("type") == "text":
                text = block.get("text", "")
                if isinstance(text, str) and text:
                    parts.append(text)
        return "".join(parts).strip()
    return ""


def read_current_turn(transcript_path: str, cursor=None) -> Tuple[str, str]:
    last_user = ""
    model = ""
    try:
        with open(transcript_path, "rb") as transcript:
            offset = 0
            for line in transcript:
                start = offset
                offset += len(line)
                try:
                    entry = json.loads(line)
                except (json.JSONDecodeError, UnicodeError):
                    continue
                if not isinstance(entry, dict):
                    continue
                message = entry.get("message")
                if not isinstance(message, dict):
                    continue
                if MODE == "atlas" and (entry.get("isSidechain") or entry.get("isMeta")):
                    continue
                if entry.get("type") == "user":
                    text = extract_text_from_entry(entry)
                    if text:
                        if cursor is not None:
                            cursor["start"] = start
                        last_user = text
                        model = ""
                elif MODE == "atlas" and last_user and entry.get("type") == "assistant":
                    candidate = message.get("model")
                    if isinstance(candidate, str) and candidate.strip().lower() not in ("", "unknown", "unknown-model", "<synthetic>"):
                        model = candidate.strip()
    except FileNotFoundError:
        return "", ""
    except (OSError, UnicodeError) as exc:
        logger.error(f"Error reading transcript: {exc}")
        return "", ""
    return last_user, model


def send_ingestion_data(
    user_prompt: str, response_text: str, session_info: dict = None,
    model: str = "",
):
    if not AKTO_DATA_INGESTION_URL:
        logger.info("AKTO_DATA_INGESTION_URL not set, skipping ingestion")
        return

    if not user_prompt.strip() or not response_text.strip():
        return

    logger.info("Ingesting conversation data")
    if LOG_PAYLOADS:
        logger.debug(f"Prompt: {user_prompt}")
        logger.debug(f"Response: {response_text}")
    else:
        logger.info(f"Prompt preview: {user_prompt[:100]}...")
        logger.info(f"Response preview: {response_text[:100]}...")

    try:
        request_body = build_ingestion_payload(
            user_prompt, response_text, session_info, model
        )
        post_payload_json(
            build_http_proxy_url(
                guardrails=False,
                response_guardrails=not AKTO_SYNC_MODE,
                ingest_data=True,
            ),
            request_body,
        )
        logger.info("Conversation ingestion successful")

    except Exception as e:
        logger.error(f"Ingestion error: {e}")


def usage_id(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:32]


def notify_usage_agent(
    input_data: Dict[str, Any], transcript_path: str, start: int, response_text: str, session_info: dict
):
    """Ask the local gateway agent to send this turn's token usage. Claude may write the
    final usage only after this hook exits, so it cannot be read here."""
    if MODE != "atlas":
        return
    try:
        with open(USAGE_AGENT_PATH, encoding="utf-8") as f:
            agent = json.load(f)
        event = build_ingestion_payload("", "", session_info)
        headers = json.loads(event["requestHeaders"])
        headers["x-claude-hook"] = "TranscriptUsage"
        event["requestHeaders"] = json.dumps(headers)
        request = urllib.request.Request(
            f"http://127.0.0.1:{agent['port']}/usage",
            data=json.dumps({
                "transcriptPath": transcript_path,
                "startOffset": start,
                "promptId": input_data.get("prompt_id") or "",
                "answerHash": hashlib.sha256(response_text.encode("utf-8")).hexdigest(),
                "event": event,
            }).encode("utf-8"),
            headers={"X-Akto-Secret": agent["secret"]},
        )
        # No proxy: this call must stay on the machine.
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        opener.open(request, timeout=0.2).close()
    except Exception as e:
        logger.warning(f"Usage agent not notified: {e}")


def main():
    logger.info(f"=== Hook execution started - Mode: {MODE}, Sync: {AKTO_SYNC_MODE} ===")
    if not invoked_by_claude_code():
        logger.info("Not launched by Claude Code (e.g. Cursor running Claude hooks), skipping")
        sys.exit(0)

    try:
        input_data = json.load(sys.stdin)
    except json.JSONDecodeError as e:
        logger.error(f"Invalid JSON input: {e}")
        sys.exit(0)

    session_info = resolve_session_info(input_data, logger)

    try:
        transcript_path = input_data.get("transcript_path")

        if not transcript_path:
            logger.info("No transcript path provided")
            sys.exit(0)

        transcript_path = os.path.expanduser(transcript_path)
        logger.info(f"Reading transcript from: {transcript_path}")

        response_text = input_data.get("last_assistant_message", "").strip()
        stop_hook_active = bool(input_data.get("stop_hook_active"))

        cursor = {}
        user_prompt, model = read_current_turn(transcript_path, cursor)
        model = input_data.get("model") or model
        # The next prompt and tool hooks send this; their own input has no model.
        remember_session_model(input_data, model, logger)
        if model:
            learn_model_alias(session_info.get("model_alias"), model, logger)
            session_info["model"] = model

        if not user_prompt or not response_text:
            logger.info("No complete interaction found in transcript")
            sys.exit(0)

        # Shared by this trace and its usage event, so the backend can join them.
        turn = f"{input_data.get('session_id')}|{input_data.get('prompt_id')}|{cursor['start']}"
        usage_info = {**session_info, "usage_id": usage_id(turn)}
        # A reply after a block is a second trace of the same turn. The usage stays on the first.
        session_info = {**session_info, "usage_id": usage_id(turn + response_text)} if stop_hook_active else usage_info

        logger.info(
            f"Extracted interaction - Prompt: {len(user_prompt)} chars, "
            f"Response: {len(response_text)} chars"
        )

        if stop_hook_active:
            logger.info(
                "stop_hook_active=true: skipping guardrails block to avoid Stop hook loops"
            )

        if AKTO_SYNC_MODE and not stop_hook_active:
            gr_allowed, gr_reason, behaviour = call_guardrails(
                user_prompt, response_text, session_info
            )
            fingerprint = response_fingerprint(user_prompt, response_text)
            allowed, _ = apply_warn_resubmit_flow(
                gr_allowed, gr_reason, behaviour, fingerprint
            )

            if not allowed:
                if _is_warn_behaviour(behaviour):
                    block_reason = (
                        "Warning!!, response blocked, please review it. Send again to bypass. "
                        f"Reason for blocking: {gr_reason}"
                    )
                else:
                    block_reason = f"Response blocked: {gr_reason}"

                output = {
                    "decision": "block",
                    "reason": block_reason,
                }
                logger.warning(f"BLOCKING Stop - Reason: {gr_reason}")
                print(json.dumps(output))
                ingest_blocked_response(
                    user_prompt, response_text, gr_reason, session_info
                )
                notify_usage_agent(input_data, transcript_path, cursor["start"], response_text, usage_info)
                sys.exit(0)

        send_ingestion_data(user_prompt, response_text, session_info, model)
        notify_usage_agent(input_data, transcript_path, cursor["start"], response_text, usage_info)

    except Exception as e:
        logger.error(f"Main error: {e}")
        sys.exit(0)

    logger.info("Hook execution completed")
    sys.exit(0)


if __name__ == "__main__":
    main()
