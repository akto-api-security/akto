#!/usr/bin/env python3
"""
Akto OpenCode Tool Request Validation Hook
Validates tool calls against Akto guardrails before execution
Hook: tool.execute.before
"""

import json
import logging
import os
import ssl
import sys
import time
import urllib.request
from logging.handlers import RotatingFileHandler
from typing import Any, Dict, Tuple, Union

from akto_machine_id import get_machine_id, get_username

# Configure logging
LOG_DIR = os.path.expanduser(os.getenv("LOG_DIR", "~/.config/opencode/akto/logs"))
LOG_LEVEL = os.getenv("LOG_LEVEL", "INFO").upper()
LOG_PAYLOADS = os.getenv("LOG_PAYLOADS", "false").lower() == "true"

os.makedirs(LOG_DIR, exist_ok=True)

logger = logging.getLogger(__name__)
logger.setLevel(getattr(logging, LOG_LEVEL, logging.INFO))

file_handler = RotatingFileHandler(os.path.join(LOG_DIR, "validate-tool-request.log"), maxBytes=10 * 1024 * 1024, backupCount=1, encoding="utf-8")
file_handler.setLevel(getattr(logging, LOG_LEVEL, logging.INFO))
file_handler.setFormatter(logging.Formatter("%(asctime)s - %(levelname)s - %(message)s"))
logger.addHandler(file_handler)

console_handler = logging.StreamHandler(sys.stderr)
console_handler.setLevel(logging.ERROR)
logger.addHandler(console_handler)

AKTO_DATA_INGESTION_URL = os.getenv("AKTO_DATA_INGESTION_URL")
AKTO_TIMEOUT = float(os.getenv("AKTO_TIMEOUT", "5"))
AKTO_SYNC_MODE = os.getenv("AKTO_SYNC_MODE", "true").lower() == "true"
AKTO_CONNECTOR = os.getenv("AKTO_CONNECTOR", "opencode")
AKTO_CONNECTOR_VALUE = os.getenv("AKTO_CONNECTOR_VALUE", "opencode")
AKTO_API_TOKEN = os.getenv("AKTO_API_TOKEN", "")
CONTEXT_SOURCE = os.getenv("CONTEXT_SOURCE", "ENDPOINT")

# MODE configuration (for device tracking in atlas mode)
MODE = os.getenv("MODE", "atlas").lower()

SSL_CERT_PATH = os.getenv("SSL_CERT_PATH")
SSL_VERIFY = os.getenv("SSL_VERIFY", "true").lower() == "true"

# Configure API URL based on mode
if MODE == "atlas":
    device_id = os.getenv("DEVICE_ID") or get_machine_id()
    OPENCODE_API_URL = f"https://{device_id}.ai-agent.{AKTO_CONNECTOR_VALUE}" if device_id else "https://api.opencode.ai"
    logger.info(f"MODE: {MODE}, Device ID: {device_id}, OPENCODE_API_URL: {OPENCODE_API_URL}")
else:
    OPENCODE_API_URL = os.getenv("OPENCODE_API_URL", "https://api.opencode.ai")
    logger.info(f"MODE: {MODE}, OPENCODE_API_URL: {OPENCODE_API_URL}")


def create_ssl_context():
    return ssl._create_unverified_context()


def build_http_proxy_url(*, guardrails: bool, ingest_data: bool) -> str:
    params = []
    if guardrails:
        params.append("guardrails=true")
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
            logger.info(f"API RESPONSE: Status {status_code}, Duration: {duration_ms}ms, Size: {len(raw)} bytes")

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


def extract_tool_server_name(tool_name: str) -> str:
    """Extract tool server name from tool identifier"""
    if not tool_name:
        return "opencode"
    return "opencode"


def build_validation_request(tool_name: str, tool_input: Any, tool_server_name: str) -> Dict[str, Any]:
    tags = {"gen-ai": "Gen AI", "tool_server_name": tool_server_name}
    if MODE == "atlas":
        tags["ai-agent"] = "opencode"
        tags["source"] = CONTEXT_SOURCE

    device_id = os.getenv("DEVICE_ID") or get_machine_id()
    host = OPENCODE_API_URL.replace("https://", "").replace("http://", "")

    request_headers = json.dumps(
        {
            "host": host,
            "x-opencode-hook": "PreToolUse",
            "content-type": "application/json",
        }
    )
    response_headers = json.dumps({"x-opencode-hook": "PreToolUse"})
    request_payload = json.dumps({"body": tool_input, "toolName": tool_name})
    response_payload = json.dumps({})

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
        "contextSource": CONTEXT_SOURCE,
    }


def call_guardrails(tool_name: str, tool_input: Any, tool_server_name: str) -> Tuple[bool, str]:
    if not tool_input:
        return True, ""

    if not AKTO_DATA_INGESTION_URL:
        logger.warning("AKTO_DATA_INGESTION_URL not set, allowing request (fail-open)")
        return True, ""

    logger.info(f"Validating tool request for tool: {tool_name} (server: {tool_server_name})")
    if LOG_PAYLOADS:
        logger.debug(f"Tool input payload: {json.dumps(tool_input)[:500]}...")

    try:
        request_body = build_validation_request(tool_name, tool_input, tool_server_name)
        # Ingest the tool request in the same guardrails round-trip so ALLOWED
        # tool calls still land in Akto's audit trail (matches the prompt
        # validator). Blocked calls are additionally ingested with a 403 marker.
        result = post_payload_json(
            build_http_proxy_url(guardrails=True, ingest_data=True),
            request_body,
        )

        data = result.get("data", {}) if isinstance(result, dict) else {}
        guardrails_result = data.get("guardrailsResult", {})
        allowed = guardrails_result.get("Allowed", True)
        reason = guardrails_result.get("Reason", "")
        behaviour = str(guardrails_result.get("behaviour") or guardrails_result.get("Behaviour") or "").strip().lower()

        if not allowed and behaviour == "alert":
            logger.info("Alert behaviour: allowing despite violation (server-side alert only)")
            allowed = True

        if allowed:
            logger.info(f"Request ALLOWED for {tool_name}")
        else:
            logger.warning(f"Request DENIED for {tool_name}: {reason}")

        return allowed, reason
    except Exception as e:
        logger.error(f"Guardrails validation error: {e}")
        return True, ""


def ingest_blocked_request(tool_name: str, tool_input: Any, tool_server_name: str, reason: str):
    if not AKTO_DATA_INGESTION_URL or not AKTO_SYNC_MODE:
        return

    try:
        request_body = build_validation_request(tool_name, tool_input, tool_server_name)
        request_body["responseHeaders"] = json.dumps(
            {
                "x-opencode-hook": "PreToolUse",
                "x-blocked-by": "Akto Proxy",
                "content-type": "application/json",
            }
        )
        request_body["responsePayload"] = json.dumps(
            {"body": {"x-blocked-by": "Akto Proxy", "reason": reason or "Policy violation"}}
        )
        request_body["statusCode"] = "403"
        request_body["status"] = "403"
        post_payload_json(
            build_http_proxy_url(guardrails=False, ingest_data=True),
            request_body,
        )
        logger.info("Blocked tool request ingestion successful")
    except Exception as e:
        logger.error(f"Ingestion error: {e}")


def main():
    logger.info(f"=== PreToolUse hook started - Mode: {MODE}, Sync: {AKTO_SYNC_MODE} ===")

    try:
        input_data = json.load(sys.stdin)
    except json.JSONDecodeError as e:
        logger.error(f"Invalid JSON input: {e}")
        sys.exit(0)

    tool_name = str(input_data.get("tool_name") or "")
    tool_input = input_data.get("tool_input") or {}
    tool_server_name = extract_tool_server_name(tool_name)

    logger.info(f"Processing tool request: {tool_name} (server: {tool_server_name})")

    # In async mode the call is only reported: nobody waits for the decision.
    allowed, reason = call_guardrails(tool_name, tool_input, tool_server_name)

    if AKTO_SYNC_MODE:
        if not allowed:
            block_reason = reason or "Policy violation"
            output = {
                "decision": "block",
                "reason": f"Blocked by Akto Guardrails: {block_reason}",
            }
            logger.warning(f"BLOCKING tool request - Tool: {tool_name}, Reason: {block_reason}")
            print(json.dumps(output), flush=True)
            ingest_blocked_request(tool_name, tool_input, tool_server_name, block_reason)
            sys.exit(0)

    logger.info(f"Tool request allowed for {tool_name}")
    sys.exit(0)


if __name__ == "__main__":
    main()
