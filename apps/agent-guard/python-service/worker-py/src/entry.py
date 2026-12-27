"""Akto Agent Guard — Cloudflare Python Worker entrypoint."""

import json
import logging
from urllib.parse import urlparse

from pyodide.ffi import create_proxy
from workers import Response, waitUntil

from account_model import ACCOUNT_TOKEN_HEADER
from ocr import handle_ocr
from rogue_agent import MAX_BODY_BYTES as MAX_ROGUE_AGENT_BODY_BYTES
from rogue_agent import authorized as rogue_agent_authorized
from rogue_agent import evaluate_rogue_agent
from scan_diag import quiet_http_client_logs
from scan_handler import scan_payload, scanners_metadata
from settings import settings
from token_usage import collect_usage

logging.basicConfig(level=logging.INFO)
quiet_http_client_logs()
logger = logging.getLogger(__name__)


def _json(obj, status: int = 200, headers=None) -> Response:
    return Response(json.dumps(obj), status=status, headers={"content-type": "application/json", **(headers or {})})


def _schedule(coro) -> None:
    """Fire-and-forget a coroutine that outlives the response.

    waitUntil (from `cloudflare:workers`) is the raw JS function and needs a
    JS-thenable, so we wrap the coroutine in a create_proxy PyProxy (awaitable
    in JS, and not auto-destroyed at the end of this call). The proxy destroys
    itself once the coroutine settles. waitUntil keeps the isolate alive until
    then (up to 30s after the response).
    """

    async def _run_and_cleanup(c, proxy_box):
        try:
            await c
        finally:
            proxy_box[0].destroy()

    box = [None]
    box[0] = create_proxy(_run_and_cleanup(coro, box))
    try:
        waitUntil(box[0])
    except Exception as exc:  # pragma: no cover - runtime-specific
        logger.warning(f"[alerts] waitUntil unavailable: {exc}")


def _account_token(request) -> str:
    return request.headers.get(ACCOUNT_TOKEN_HEADER) or ""


async def on_fetch(request, env, ctx):
    settings.init(env)
    path = urlparse(request.url).path

    if path == "/health":
        return _json({"status": "healthy", "service": "agent-guard-worker"})

    if path == "/scanners":
        return _json(scanners_metadata())

    if path == "/scan" and request.method == "POST":
        payload = json.loads(await request.text())
        with collect_usage() as usage:
            result = await scan_payload(payload, env=env, schedule_fn=_schedule, account_token=_account_token(request))
            return _json(result, headers=usage.headers())

    if path == "/scan/batch" and request.method == "POST":
        payloads = json.loads(await request.text())
        token = _account_token(request)
        with collect_usage() as usage:
            results = [await scan_payload(p, env=env, schedule_fn=_schedule, account_token=token) for p in payloads]
            return _json(results, headers=usage.headers())

    if path == "/ocr" and request.method == "POST":
        status, result = await handle_ocr(request.headers.get("content-length"), request.text)
        return _json(result, status=status)

    if path == "/guardrails/rogue-agent" and request.method == "POST":
        if not rogue_agent_authorized(
            request.headers.get("authorization") or "", getattr(env, "INTENT_DRIFT_WORKER_TOKEN", None) or ""
        ):
            return _json({"verdict": "unavailable", "outcome": "unauthorized"}, status=401)
        length = request.headers.get("content-length")
        if length is None or not length.isascii() or not length.isdecimal() or len(length) > 8:
            return _json({"verdict": "unavailable", "outcome": "invalid_content_length"}, status=411)
        if int(length) > MAX_ROGUE_AGENT_BODY_BYTES:
            return _json({"verdict": "unavailable", "outcome": "payload_too_large"}, status=413)
        status, result = await evaluate_rogue_agent((await request.text()).encode("utf-8"))
        return _json(result, status=status)

    return _json({"error": "not found", "path": path}, status=404)
