#!/usr/bin/env python3
"""
Heartbeat publisher for the Akto pi extension hooks.

Sends agent registration info (device ID, username, module type) to the
Akto cyborg service (/api/updateModuleInfoForHeartbeat), mirroring the
Go AgentInfoPublisher in mcp-endpoint-shield.

Disabled by default: set AKTO_HEARTBEAT_ENABLED=true to register the device.

Since hooks are short-lived processes (not long-running), a file-based
timestamp cache is used to rate-limit sends to once every 30 seconds.
"""
import json
import os
import ssl
import time
import urllib.request

from akto_machine_id import get_machine_id, get_username

MODULE_TYPE = "MCP_ENDPOINT_SHIELD"
VERSION = "1.0.0"
HEARTBEAT_INTERVAL_S = 30

_DB_ABSTRACTOR_URL = os.getenv(
    "DATABASE_ABSTRACTOR_SERVICE_URL", "https://cyborg.akto.io"
).rstrip("/")
# The abstractor authenticates with DATABASE_ABSTRACTOR_SERVICE_TOKEN, which is a
# DIFFERENT credential from the guardrails/ingestion token. Falling back to
# AKTO_API_TOKEN keeps SaaS installs working, but on a deployment that rejects it
# the device never registers and traces stay empty — hence the status logging in
# _post_heartbeat, so that failure is visible instead of silent.
_AKTO_API_TOKEN = (
    os.getenv("DATABASE_ABSTRACTOR_SERVICE_TOKEN")
    or os.getenv("AKTO_API_TOKEN", "")
)
_HEARTBEAT_TIMEOUT = 3.0  # short timeout — must not block the hook

# Heartbeat is opt-in. Device registration is a separate concern from guardrails —
# an install that only wants prompt/tool validation should not announce itself to
# the abstractor — so this stays off unless AKTO_HEARTBEAT_ENABLED is set to true.
# Without it mini-runtime cannot resolve the device to a user, so any deployment
# that needs traces or LLM observability must turn it on.
_HEARTBEAT_ENABLED = os.getenv("AKTO_HEARTBEAT_ENABLED", "false").strip().lower() == "true"


def _agent_id_file(log_dir: str) -> str:
    return os.path.join(log_dir, "agent_id")


def _get_or_create_agent_id(log_dir: str) -> str:
    """Return a persistent nanosecond-timestamp agent ID, mirroring Go's time.Now().UnixNano()."""
    path = _agent_id_file(log_dir)
    try:
        with open(path, "r", encoding="utf-8") as f:
            agent_id = f.read().strip()
            if agent_id:
                return agent_id
    except Exception:
        pass
    agent_id = str(time.time_ns())
    try:
        with open(path, "w", encoding="utf-8") as f:
            f.write(agent_id)
    except Exception:
        pass
    return agent_id


def _heartbeat_ts_file(log_dir: str) -> str:
    return os.path.join(log_dir, "last_heartbeat")


def _should_send(log_dir: str) -> bool:
    """Return True if more than HEARTBEAT_INTERVAL_S seconds have passed since last send."""
    path = _heartbeat_ts_file(log_dir)
    try:
        with open(path, "r", encoding="utf-8") as f:
            last_ts = float(f.read().strip())
        if time.time() - last_ts < HEARTBEAT_INTERVAL_S:
            return False
    except Exception:
        pass
    return True


def _record_send(log_dir: str) -> None:
    path = _heartbeat_ts_file(log_dir)
    try:
        with open(path, "w", encoding="utf-8") as f:
            f.write(str(time.time()))
    except Exception:
        pass


def _post_heartbeat(payload: dict) -> tuple:
    """POST the heartbeat. Returns (status_code, registered)."""
    url = f"{_DB_ABSTRACTOR_URL}/api/updateModuleInfoForHeartbeat"
    data = json.dumps(payload).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    if _AKTO_API_TOKEN:
        headers["Authorization"] = _AKTO_API_TOKEN

    req = urllib.request.Request(url, data=data, headers=headers, method="POST")
    ssl_ctx = ssl._create_unverified_context()
    with urllib.request.urlopen(req, context=ssl_ctx, timeout=_HEARTBEAT_TIMEOUT) as resp:
        resp.read()
        # Status code is the only reliable signal, matching ClientActor.updateModuleInfo:
        # a bad or missing token is rejected with 401, and the 200 body is a generic
        # action payload whose fields (including accountId) say nothing about the outcome.
        return resp.getcode()


def send_heartbeat(log_dir: str, logger=None) -> None:
    """
    Send a heartbeat to Akto cyborg if the rate-limit window has passed.
    Errors are swallowed — heartbeat failure must never affect hook behaviour.

    Args:
        log_dir: Resolved (expanded) log directory path used by the hook.
        logger:  Optional logger for debug output.
    """
    if not _HEARTBEAT_ENABLED:
        if logger:
            logger.debug("Heartbeat disabled (AKTO_HEARTBEAT_ENABLED is not true)")
        return

    try:
        os.makedirs(log_dir, exist_ok=True)

        if not _should_send(log_dir):
            if logger:
                logger.debug("Heartbeat skipped (within rate-limit window)")
            return

        device_id = os.getenv("DEVICE_ID") or get_machine_id()
        username = get_username()
        agent_id = _get_or_create_agent_id(log_dir)
        now_s = int(time.time())

        payload = {
            "moduleInfo": {
                "id": agent_id,
                "name": device_id,
                "moduleType": MODULE_TYPE,
                "currentVersion": VERSION,
                "startedTs": now_s,
                "lastHeartbeatReceived": now_s,
                "additionalData": {
                    "username": username,
                    "mcpServers": {},
                },
            }
        }

        status = _post_heartbeat(payload)
        _record_send(log_dir)

        if logger:
            if 200 <= status < 300:
                logger.info(
                    f"Heartbeat sent (HTTP {status}): agentId={agent_id}, "
                    f"deviceId={device_id}, username={username}"
                )
            else:
                logger.error(
                    f"Heartbeat rejected (HTTP {status}) at {_DB_ABSTRACTOR_URL} — "
                    f"check DATABASE_ABSTRACTOR_SERVICE_URL and the token"
                )
    except Exception as e:
        if logger:
            logger.debug(f"Heartbeat skipped: {e}")
