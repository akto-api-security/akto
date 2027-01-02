#!/usr/bin/env python3
import hashlib
import json
import logging
import os
import ssl
import sys
import time
import urllib.request
from typing import Any, Dict, List, Optional, Set, Tuple, Union

from akto_machine_id import get_machine_id, get_username
from akto_ingestion_utility import installer_headers, resolve_session_info

# Configure logging
LOG_DIR = os.path.expanduser(os.getenv("LOG_DIR", "~/.codex/akto/logs"))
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
file_formatter = logging.Formatter("%(asctime)s - %(levelname)s - %(message)s")
file_handler.setFormatter(file_formatter)
logger.addHandler(file_handler)

# Console handler
console_handler = logging.StreamHandler(sys.stderr)
console_handler.setLevel(logging.ERROR)
logger.addHandler(console_handler)

MODE = os.getenv("MODE", "argus").lower()
AKTO_DATA_INGESTION_URL = (os.getenv("AKTO_DATA_INGESTION_URL") or "").rstrip("/")
AKTO_TIMEOUT = float(os.getenv("AKTO_TIMEOUT", "5"))
AKTO_SYNC_MODE = os.getenv("AKTO_SYNC_MODE", "true").lower() == "true"
AKTO_CONNECTOR = os.getenv("AKTO_CONNECTOR", "codex_cli")
AKTO_API_TOKEN = os.getenv("AKTO_API_TOKEN", "")
CONTEXT_SOURCE = os.getenv("CONTEXT_SOURCE", "ENDPOINT")
WARN_STATE_PATH = os.path.join(LOG_DIR, "akto_response_warn_pending.json")

# SSL Configuration
SSL_CERT_PATH = os.getenv("SSL_CERT_PATH")
SSL_VERIFY = os.getenv("SSL_VERIFY", "true").lower() == "true"


def _detect_codex_api():
    base_url = os.getenv("OPENAI_BASE_URL")
    if base_url:
        return base_url.rstrip("/"), "/v1/responses"
    if os.getenv("OPENAI_API_KEY"):
        return "https://api.openai.com", "/v1/responses"
    return "https://chatgpt.com", "/backend-api/codex/responses"


_detected_host, CODEX_API_PATH = _detect_codex_api()
if MODE == "atlas":
    device_id = os.getenv("DEVICE_ID") or get_machine_id()
    CODEX_API_HOST = f"https://{device_id}.ai-agent.codexcli" if device_id else _detected_host
    logger.info(
        f"MODE: {MODE}, Device ID: {device_id}, CODEX_API_HOST: {CODEX_API_HOST}, "
        f"CODEX_API_PATH: {CODEX_API_PATH}"
    )
else:
    CODEX_API_HOST = _detected_host
    logger.info(f"MODE: {MODE}, CODEX_API_HOST: {CODEX_API_HOST}, CODEX_API_PATH: {CODEX_API_PATH}")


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
        logger.debug(f"Request payload: {json.dumps(payload)[:1000]}...")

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

            logger.info(
                f"API RESPONSE: Status {status_code}, Duration: {duration_ms}ms, Size: {len(raw)} bytes"
            )

            if LOG_PAYLOADS:
                logger.debug(f"Response body: {raw[:1000]}...")

            try:
                return json.loads(raw)
            except json.JSONDecodeError:
                return raw
    except Exception as e:
        duration_ms = int((time.time() - start_time) * 1000)
        logger.error(f"API CALL FAILED after {duration_ms}ms: {e}")
        raise


def build_ingestion_payload(
    user_prompt: str, response_text: str, session_info: dict = None, *, model: Optional[str] = None,
    calls: Optional[List[Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    tags = {"gen-ai": "Gen AI"}
    if MODE == "atlas":
        tags["ai-agent"] = "codexcli"
        tags["source"] = CONTEXT_SOURCE

    host = CODEX_API_HOST.replace("https://", "").replace("http://", "")

    req_headers = {
        "host": host,
        "x-codex-hook": "Stop",
        "content-type": "application/json",
    }
    if session_info:
        req_headers.update(installer_headers(session_info))
    request_headers = json.dumps(req_headers)

    response_headers = json.dumps(
        {"x-codex-hook": "Stop", "content-type": "application/json"}
    )

    request_payload = json.dumps({"body": user_prompt})

    response = {"body": response_text}
    if MODE == "atlas" and isinstance(model, str):
        model = model.strip()
        if model and model.lower() not in ("unknown", "unknown-model", "<synthetic>"):
            response["model"] = model
    if MODE == "atlas" and calls:
        response["calls"] = calls
    response_payload = json.dumps(response)

    return {
        "path": CODEX_API_PATH,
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
        "akto_vxlan_id": 0,
        "is_pending": "false",
        "source": "MIRRORING",
        "direction": None,
        "process_id": None,
        "socket_id": None,
        "daemonset_id": None,
        "enabled_graph": None,
        "tag": json.dumps(tags),
        "metadata": json.dumps(tags),
        "contextSource": CONTEXT_SOURCE,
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
        logger.debug(f"Response: {response_text[:200]}...")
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
    reason: str,
    session_info: dict = None,
    *,
    model: Optional[str] = None,
    calls: Optional[List[Dict[str, Any]]] = None,
):
    if not AKTO_DATA_INGESTION_URL or not AKTO_SYNC_MODE:
        return

    logger.info("Ingesting blocked request data")
    try:
        blocked_body = json.dumps({
            "x-blocked-by": "Akto Proxy",
            "reason": reason or "Policy violation",
        })
        request_body = build_ingestion_payload(user_prompt, blocked_body, session_info, model=model, calls=calls)
        request_body["responseHeaders"] = json.dumps(
            {
                "x-codex-hook": "Stop",
                "x-blocked-by": "Akto Proxy",
                "content-type": "application/json",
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


def extract_text_from_content(content) -> str:
    """Extract text from Codex transcript content blocks."""
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        parts = []
        for block in content:
            if isinstance(block, dict) and block.get("type") in (
                "input_text",
                "output_text",
                "text",
            ):
                text = block.get("text", "")
                if isinstance(text, str) and text:
                    parts.append(text)
        return "".join(parts).strip()
    return ""


def get_last_user_prompt(transcript_path: str) -> str:
    if not os.path.exists(transcript_path):
        return ""

    try:
        last_user = ""
        with open(transcript_path, "r") as f:
            for line in f:
                try:
                    entry = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if entry.get("type") != "response_item":
                    continue
                payload = entry.get("payload", {})
                if payload.get("type") == "message" and payload.get("role") == "user":
                    text = extract_text_from_content(payload.get("content", []))
                    if text:
                        last_user = text
        return last_user
    except Exception as e:
        logger.error(f"Error reading transcript: {e}")
        return ""


def get_turn_calls(transcript_path: str, turn_id: Optional[str]) -> List[Dict[str, Any]]:
    """Model calls of this reply. Codex writes one token_usage_record per call, before Stop runs."""
    calls: List[Dict[str, Any]] = []
    speed = "standard"
    try:
        with open(transcript_path, "r", encoding="utf-8") as f:
            for line in f:
                if not any(k in line for k in ("token_usage_record", "thread_settings_applied", "<hook_prompt")):
                    continue
                try:
                    entry = json.loads(line)
                except json.JSONDecodeError:
                    continue
                payload = entry.get("payload") or {}
                if payload.get("type") == "thread_settings_applied":
                    tier = (payload.get("thread_settings") or {}).get("service_tier")
                    speed = "fast" if tier in ("fast", "priority") else "standard"
                elif payload.get("role") == "user":
                    # A Stop hook blocked the reply: earlier calls are already on that reply's trace.
                    text = extract_text_from_content(payload.get("content"))
                    if text.startswith('<hook_prompt hook_run_id="stop:'):
                        calls = []
                elif entry.get("type") == "token_usage_record" and turn_id and payload.get("turn_id") == turn_id:
                    usage = payload["usage"]
                    cached = usage.get("cached_input_tokens") or 0
                    written = usage.get("cache_write_input_tokens") or 0
                    calls.append({
                        "callId": payload["response_id"],
                        "model": payload["model"],
                        "speed": speed,
                        # Codex counts cached tokens inside input_tokens.
                        "inputTokens": usage["input_tokens"] - cached - written,
                        "cacheReadTokens": cached,
                        "cacheWriteTokens": written,
                        "outputTokens": usage["output_tokens"],
                    })
    except Exception as e:
        logger.error(f"Error reading usage: {e}")
        return []
    return calls


def send_ingestion_data(
    user_prompt: str, response_text: str, session_info: dict = None, *, model: Optional[str] = None,
    calls: Optional[List[Dict[str, Any]]] = None,
):
    if not AKTO_DATA_INGESTION_URL:
        logger.info("AKTO_DATA_INGESTION_URL not set, skipping ingestion")
        return

    if not user_prompt.strip() or not response_text.strip():
        return

    logger.info("Ingesting conversation data")
    if LOG_PAYLOADS:
        logger.debug(f"Prompt: {user_prompt[:200]}...")
        logger.debug(f"Response: {response_text[:200]}...")
    else:
        logger.info(f"Prompt preview: {user_prompt[:100]}...")
        logger.info(f"Response preview: {response_text[:100]}...")

    try:
        request_body = build_ingestion_payload(user_prompt, response_text, session_info, model=model, calls=calls)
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


def main():
    logger.info(f"=== Hook execution started - Mode: {MODE}, Sync: {AKTO_SYNC_MODE} ===")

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
        model = input_data.get("model")
        stop_hook_active = bool(input_data.get("stop_hook_active"))

        user_prompt = get_last_user_prompt(transcript_path)

        if not user_prompt or not response_text:
            logger.info("No complete interaction found in transcript")
            sys.exit(0)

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

                # Codex Stop: `decision: "block"` means continue with `reason` as a
                # synthetic continuation prompt (see OpenAI Codex hooks docs). For
                # strict denies we must use `continue: false` to end the turn.
                if _is_warn_behaviour(behaviour):
                    output = {"decision": "block", "reason": block_reason}
                else:
                    output = {
                        "continue": False,
                        "stopReason": gr_reason or "Policy violation",
                        "systemMessage": block_reason,
                    }
                logger.warning(f"BLOCKING Stop - Reason: {gr_reason}")
                print(json.dumps(output))
                ingest_blocked_response(
                    user_prompt, gr_reason, session_info, model=model,
                    calls=get_turn_calls(transcript_path, input_data.get("turn_id")),
                )
                sys.exit(0)

        send_ingestion_data(
            user_prompt, response_text, session_info, model=model,
            calls=get_turn_calls(transcript_path, input_data.get("turn_id")),
        )

    except Exception as e:
        logger.error(f"Main error: {e}")
        sys.exit(0)

    logger.info("Hook execution completed")
    sys.exit(0)


if __name__ == "__main__":
    main()
