#!/usr/bin/env python3
"""Single dispatch file for all Akto Claude hooks. Usage: python3 akto-hooks.py <hookName>"""
import os
import sys

if not os.getenv("LOG_DIR"):
    os.environ["LOG_DIR"] = os.path.expanduser("~/.claude/akto/logs")

import json

from akto_ingestion_utility import (AKTO_DATA_INGESTION_URL, AKTO_SYNC_MODE, build_http_proxy_url,
                                    build_ingestion_payload, invoked_by_claude_code, post_payload_json,
                                    remember_session_model, resolve_session_info, run_observability_hook,
                                    setup_logger)

# Switch sources that are not the user's choice: an automatic fallback is never blocked here,
# the next prompt is checked against the new model instead (guardrails still record it).
NON_BLOCKING_SWITCH_SOURCES = {"auto"}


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
        else:
            run_observability_hook(hook)
    print(json.dumps(output))
    sys.exit(0)
