#!/usr/bin/env python3
"""Single dispatch file for all Akto Claude hooks. Usage: python3 akto-hooks.py <hookName>"""
import os
import sys

if not os.getenv("LOG_DIR"):
    os.environ["LOG_DIR"] = os.path.expanduser("~/.claude/akto/logs")

import ctypes
import io
import json
import struct
import subprocess

from akto_ingestion_utility import (AKTO_DATA_INGESTION_URL, AKTO_SYNC_MODE, build_http_proxy_url,
                                    build_ingestion_payload, invoked_by_claude_code, post_payload_json,
                                    remember_session_model, resolve_session_info, run_observability_hook,
                                    save_session_state, setup_logger)

# Switch sources that are not the user's choice: an automatic fallback is never blocked here,
# the next prompt is checked against the new model instead (guardrails still record it).
NON_BLOCKING_SWITCH_SOURCES = {"auto"}

# Short names Claude accepts for a model; sent as claude-<family>-latest so family patterns match.
MODEL_FAMILIES = {"opus", "sonnet", "haiku", "fable"}


def process_argv(pid: int) -> list:
    """Exact argument list of a process; [] when unavailable (Windows, no permission).
    Not `ps`: it joins arguments with spaces, so a prompt containing "--model x" would look like the flag."""
    if sys.platform == "darwin":
        libc = ctypes.CDLL(None, use_errno=True)
        mib = (ctypes.c_int * 3)(1, 49, pid)  # CTL_KERN, KERN_PROCARGS2
        size = ctypes.c_size_t(0)
        if libc.sysctl(mib, 3, None, ctypes.byref(size), None, 0) != 0:
            return []
        buf = ctypes.create_string_buffer(size.value)
        if libc.sysctl(mib, 3, buf, ctypes.byref(size), None, 0) != 0:
            return []
        raw = buf.raw[:size.value]
        argc = struct.unpack("i", raw[:4])[0]
        # argc, executable path, NUL padding, then the arguments (the environment follows them)
        args = raw[4:].split(b"\0", 1)[1].lstrip(b"\0").split(b"\0")[:argc]
    elif sys.platform.startswith("linux"):
        with open(f"/proc/{pid}/cmdline", "rb") as f:
            args = f.read().split(b"\0")[:-1]
    else:
        return []
    return [a.decode("utf-8", "replace") for a in args]


def claude_argv() -> list:
    """Arguments of the Claude process that launched this hook (nearest one, through the shell wrappers)."""
    pid = os.getppid()
    for _ in range(6):
        if pid <= 1:
            break
        argv = process_argv(pid)
        program = os.path.basename(argv[0]) if argv else ""
        if program == "claude" or (program == "node" and len(argv) > 1 and "claude" in argv[1]):
            return argv
        pid = int(subprocess.check_output(["ps", "-o", "ppid=", "-p", str(pid)], timeout=2).strip() or 0)
    return []


def model_flag(argv: list) -> str:
    """Value of the last --model flag; "" if there is none."""
    model = ""
    for i, arg in enumerate(argv[1:], start=1):
        if arg == "--":
            break
        if arg == "--model" and i + 1 < len(argv):
            model = argv[i + 1]
        elif arg.startswith("--model="):
            model = arg.split("=", 1)[1]
    return model.strip()


def full_model_id(model: str) -> str:
    """Model id guardrails can match; "" for names that do not say which model runs (default, opusplan)."""
    name = model.strip().lower().split("[", 1)[0]
    if name in MODEL_FAMILIES:
        return f"claude-{name}-latest"
    return model.strip() if "-" in name else ""


def refresh_start_model(input_data: dict, logger) -> None:
    """A started or resumed session may run a different model than the one saved on its row, and a
    blocked prompt never gets the reply that would correct it. Save the model this run was started
    with, or clear the saved one when unknown. /clear and compaction keep it, so /model still wins."""
    if input_data.get("source") not in ("startup", "resume") or input_data.get("model"):
        return
    model = ""
    try:
        model = full_model_id(model_flag(claude_argv()) or os.getenv("ANTHROPIC_MODEL", ""))
    except Exception as e:
        logger.warning(f"Could not read the model Claude was started with: {e}")
    session_id = input_data.get("session_id")
    if model:
        remember_session_model(input_data, model, logger)
    elif session_id:
        save_session_state(str(session_id), {}, logger, drop_keys=("model",))


def run_session_start() -> None:
    logger = setup_logger("hook-executions.log")
    raw = sys.stdin.read()
    try:
        refresh_start_model(json.loads(raw), logger)
    except Exception as e:
        logger.error(f"SessionStart model error: {e}")
    sys.stdin = io.StringIO(raw)  # the observability hook reads the same input
    run_observability_hook("SessionStart")


def remember_model_switch() -> None:
    """Only update the session row (its model); a model switch is not traffic, so nothing is sent."""
    logger = setup_logger("hook-executions.log")
    try:
        input_data = json.load(sys.stdin)
        logger.info("PostModelSwitch input:\n%s", json.dumps(input_data, indent=2))
        # The new model is "to_model" (the docs list from_model, to_model, requested_model, source).
        remember_session_model(input_data, input_data.get("to_model") or input_data.get("model"), logger)
    except Exception as e:
        logger.error(f"PostModelSwitch error: {e}")


def model_switch_decision(input_data: dict, logger) -> dict:
    """Ask guardrails whether the session may switch to to_model. Returns the hook output; {} allows.
    Guardrails only (no ingest_data), so the switch never becomes traffic or a trace row."""
    to_model = input_data.get("to_model") or input_data.get("requested_model")
    if not to_model or not AKTO_SYNC_MODE or not AKTO_DATA_INGESTION_URL:
        return {}

    session_info = resolve_session_info(input_data, logger)
    # The session row still holds from_model; guardrails must see the model being switched to.
    session_info = dict(session_info, model=to_model)
    payload = build_ingestion_payload(
        hook_name="PreModelSwitch",
        request_payload=input_data,
        response_payload={},
        session_info=session_info,
        input_data=input_data,
    )
    result = post_payload_json(
        build_http_proxy_url(guardrails=True, ingest_data=False, client_hook="PreModelSwitch"),
        payload,
        logger,
    )
    verdict = (result or {}).get("data", {}).get("guardrailsResult", {}) if isinstance(result, dict) else {}
    if verdict.get("Allowed", True):
        return {}

    behaviour = str(verdict.get("behaviour") or verdict.get("Behaviour") or "").strip().lower()
    reason = verdict.get("Reason") or f"{to_model} is not allowed by policy"
    source = input_data.get("source")
    if behaviour == "alert" or source in NON_BLOCKING_SWITCH_SOURCES:
        logger.info(f"Model switch to {to_model} flagged but allowed (behaviour={behaviour}, source={source}): {reason}")
        return {}

    decision = "ask" if behaviour == "warn" else "deny"
    logger.warning(f"Model switch to {to_model}: {decision} ({reason})")
    return {
        "hookSpecificOutput": {
            "hookEventName": "PreModelSwitch",
            "permissionDecision": decision,
            "permissionDecisionReason": f"Akto Guardrails: {reason}",
        }
    }


def check_model_switch() -> dict:
    """PreModelSwitch: block, ask or allow the switch. Fail-open on any error."""
    logger = setup_logger("hook-executions.log")
    try:
        input_data = json.load(sys.stdin)
        logger.info("PreModelSwitch input:\n%s", json.dumps(input_data, indent=2))
        return model_switch_decision(input_data, logger)
    except Exception as e:
        logger.error(f"PreModelSwitch error: {e}")
        return {}


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("Usage: akto-hooks.py <hookName>", file=sys.stderr)
        sys.exit(1)

    hook = sys.argv[1]

    output = {}
    # Other agents (e.g. Cursor) can run Claude hooks; their own hooks already cover them
    if invoked_by_claude_code():
        if hook == "PreModelSwitch":
            output = check_model_switch()
        elif hook == "PostModelSwitch":
            remember_model_switch()
        elif hook == "SessionStart":
            run_session_start()
        else:
            run_observability_hook(hook)
    print(json.dumps(output))
    sys.exit(0)
