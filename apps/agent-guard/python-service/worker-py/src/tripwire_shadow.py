"""Optional paired evaluation. No session lookups, verdict writes or queued backlog."""

import asyncio
import re
import time
from typing import Any

import alerts
from providers import TripwireProvider, parse_tripwire_result
from settings import settings

_slots = asyncio.Semaphore(2)
_identifier = re.compile(r"[A-Za-z0-9_.-]{1,128}")


def prompt_metadata(context: Any) -> dict[str, str] | None:
    """Only recognized input events may accompany a prompt scan. Never trust a supplied content field."""
    if not isinstance(context, dict):
        return None
    integration = context.get("integration")
    if not isinstance(integration, str) or not _identifier.fullmatch(integration):
        return None
    event = context.get("event_type")
    source = context.get("source")
    if not isinstance(event, str) or not isinstance(source, str):
        return None
    if (event, source) not in (("user_prompt", "user"), ("tool_call", "agent_message")):
        return None
    metadata = {"integration": integration, "source": source, "event_type": event}
    if event == "tool_call":
        for key in ("tool_name", "mcp_server"):
            value = context.get(key)
            if isinstance(value, str) and _identifier.fullmatch(value):
                metadata[key] = value
    return metadata


async def store_pair(provider: TripwireProvider, record: dict, metadata: dict, text: str) -> None:
    """Store the original record even when extra inference is skipped or fails."""
    # Keep connector attribution in the result, outside the model input.
    shadow = {**metadata, "status": "busy"}
    record["context_shadow"] = shadow
    if not _slots.locked():
        async with _slots:
            started = time.perf_counter()
            try:
                async with asyncio.timeout(int(settings.TRIPWIRE_TIMEOUT_MS or 5000) / 1000):
                    state = {k: v for k, v in metadata.items() if k != "integration"}
                    body = await provider.detect(text, context=state)
                result = parse_tripwire_result(body)
                shadow.update(
                    status="ok",
                    attack_score=result["risk_score"],
                    is_attack=not result["is_valid"],
                    verdict=result["details"]["verdict"],
                    windows_skipped=result["details"].get("windows_skipped", 0),
                )
            except TimeoutError:
                shadow["status"] = "timeout"
            except Exception:
                shadow["status"] = "error"
            shadow["latency_ms"] = round((time.perf_counter() - started) * 1000, 2)
    await alerts.store_tripwire_result(record)
