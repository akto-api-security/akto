"""Standalone FastAPI entrypoint for Docker, Kubernetes, and VM deployments."""

import asyncio
import logging
import os
import time
from contextlib import asynccontextmanager
from typing import Annotated, Any

from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

import account_model
import cascade_backpressure
import metrics_push
import providers
import reachback
import scan_diag
from constants import get_default_config, get_enrichment_config
from model_map import build_arbiter
from ocr import handle_ocr
from rogue_agent import MAX_BODY_BYTES as MAX_ROGUE_AGENT_BODY_BYTES
from rogue_agent import authorized as rogue_agent_authorized
from rogue_agent import evaluate_rogue_agent
from scan_handler import scan_payload, scanners_metadata
from settings import is_on, settings
from token_usage import collect_usage

logger = logging.getLogger(__name__)

_scan_inflight = 0

# guardrails-service's database-abstractor token; its account model rechecks blocks (account_model)
AccountToken = Annotated[str, Header(alias=account_model.ACCOUNT_TOKEN_HEADER)]


def _startup_self_check_enabled() -> bool:
    return is_on(os.environ.get("AGW_STARTUP_SELF_CHECK", "true"))


class ScanRequest(BaseModel):
    scanner_name: str
    scanner_type: str = "prompt"
    text: str = ""
    config: dict[str, Any] = Field(default_factory=dict)
    agent_host: str = ""
    context: Any = None  # optional shadow metadata, validated independently of the primary scan
    # Optional separate system prompt. When given, the intent prefilter uses it
    # only to build/retrieve a cached per-agent capability profile — it is
    # never part of the instruction/data split run over `text` (the user
    # prompt). Omitted requests fall back to segmenting `text` alone.
    system_prompt: str = ""
    enrichment: str = ""
    # Caller's Akto account, sent by guardrails-service; only logged.
    account_id: str = ""


def _log_scan_account(body: ScanRequest) -> None:
    logger.info(
        "[scan] account=%s scanner=%s enrichment=%s",
        body.account_id or "-",
        body.scanner_name,
        body.enrichment or "-",
    )


class GuardrailsLLMRequest(BaseModel):
    prompt: str
    model: str = ""
    # Caller's Akto account, sent by guardrails-service; only logged.
    account_id: str = ""


@asynccontextmanager
async def lifespan(_: FastAPI):
    scan_diag.configure_process_logging()
    settings.init_from_env()
    cascade_backpressure.configure_from_env()
    scan_diag.log_startup_banner()
    push_task = asyncio.create_task(metrics_push.run_forever())
    # Non-blocking: readiness/health checks aren't held up by a slow endpoint,
    # and one bad model can't stall the whole process from booting. Set
    # AGW_STARTUP_SELF_CHECK=false to disable (e.g. if this gets noisy/costly
    # across many uvicorn workers restarting).
    check_task = asyncio.create_task(providers.startup_self_check()) if _startup_self_check_enabled() else None
    try:
        yield
    finally:
        push_task.cancel()
        if check_task is not None:
            check_task.cancel()


app = FastAPI(title="Akto Agent Guard Executor", version="1.0.0", lifespan=lifespan)


@app.middleware("http")
async def model_usage_middleware(request: Request, call_next):
    with collect_usage() as usage:
        response = await call_next(request)
        response.headers.update(usage.headers())
        return response


@app.middleware("http")
async def scan_inflight_middleware(request: Request, call_next):
    """Track concurrent /scan handlers per uvicorn worker (queue saturation signal)."""
    global _scan_inflight
    if request.url.path not in ("/scan", "/scan/batch"):
        return await call_next(request)

    wall_start = time.perf_counter()
    _scan_inflight += 1
    inflight = _scan_inflight
    metrics_push.set_queue_size(inflight)
    scan_diag.log_inflight(inflight, entering=True)
    try:
        response = await call_next(request)
        wall_ms = (time.perf_counter() - wall_start) * 1000.0
        if scan_diag.enabled() or inflight >= 6 or wall_ms >= 500:
            logger.info(
                "[scan-diag] wall_complete path=%s inflight_at_enter=%s wall_ms=%.2f pid=%s",
                request.url.path,
                inflight,
                wall_ms,
                os.getpid(),
            )
        return response
    finally:
        _scan_inflight -= 1
        metrics_push.set_queue_size(_scan_inflight)
        scan_diag.log_inflight(_scan_inflight, entering=False)


def _schedule_background(coro) -> None:
    asyncio.create_task(coro)


def _response_path(details: dict[str, Any]) -> str:
    if details.get("cascade_skipped"):
        return "cascade_backpressure_skip"
    if details.get("error"):
        return "error"
    if "scan_time_ms" in details or "execution_time_ms" in details:
        return "cascade_run"
    return "other"


@app.get("/health")
def health():
    body: dict[str, Any] = {
        "status": "healthy",
        "service": "agent-guard-executor",
        "pid": os.getpid(),
        "scan_diagnostics": scan_diag.enabled(),
        "log_level": logging.getLevelName(scan_diag.resolve_log_level()),
    }
    if scan_diag.enabled():
        body["backpressure"] = cascade_backpressure.status_snapshot()
    return body


@app.get("/scanners")
def scanners():
    return scanners_metadata()


@app.post("/scan")
async def scan(body: ScanRequest, account_token: AccountToken = ""):
    _log_scan_account(body)
    started = time.perf_counter()
    result = await scan_payload(body.model_dump(), schedule_fn=_schedule_background, account_token=account_token)
    total_ms = (time.perf_counter() - started) * 1000.0
    details = result.get("details") or {}
    path = _response_path(details)
    if path == "cascade_backpressure_skip" or scan_diag.enabled() or total_ms >= 3000:
        logger.info(
            "[scan-diag] http_complete scanner=%s path=%s total_ms=%.2f pid=%s",
            body.scanner_name,
            path,
            total_ms,
            os.getpid(),
        )
    return result


@app.post("/scan/batch")
async def scan_batch(body: list[ScanRequest], account_token: AccountToken = ""):
    for item in body:
        _log_scan_account(item)
    return [
        await scan_payload(item.model_dump(), schedule_fn=_schedule_background, account_token=account_token)
        for item in body
    ]


@app.post("/guardrails/llm")
async def guardrails_llm(body: GuardrailsLLMRequest):
    """Single-provider prompt-in/text-out passthrough for the gateway's PII/custom-guardrail
    block+redact decisions — bypasses ModelMapScanner's cascade entirely, one provider call.
    Primary = the FINAL_ARBITER entry of the model config (DEFAULT_MODEL_CONFIG_JSON, else the built-in default).
    Backup = its FINAL_ARBITER_BACKUP entry, tried when the primary fails; no such entry = no backup.
    """
    return await _run_guardrails_llm(body, "/guardrails/llm", relaxed=False)


@app.post("/guardrails/llm/async")
async def guardrails_llm_async(body: GuardrailsLLMRequest):
    """Same as /guardrails/llm for the enrichment calls that run after the block has been returned
    (reason, evidence, remediation): a larger reply ceiling, since nobody is waiting on them. Runs on
    ENRICHMENT_MODEL_CONFIG_JSON when set, so this load stays off the core guardrails model; unset,
    it uses the core model exactly as /guardrails/llm does."""
    return await _run_guardrails_llm(body, "/guardrails/llm/async", relaxed=True, enrichment=True)


@app.post("/guardrails/llm/session")
async def guardrails_llm_session(body: GuardrailsLLMRequest):
    """The session risk summary. Also runs after the turn, so it gets the larger reply ceiling, but
    the summary feeds the next turn's verdict, so it always stays on the core model."""
    return await _run_guardrails_llm(body, "/guardrails/llm/session", relaxed=True)


@app.post("/guardrails/rogue-agent")
async def rogue_agent(request: Request):
    if not rogue_agent_authorized(request.headers.get("authorization", ""), os.getenv("INTENT_DRIFT_WORKER_TOKEN", "")):
        return JSONResponse(status_code=401, content={"verdict": "unavailable", "outcome": "unauthorized"})
    raw = bytearray()
    async for chunk in request.stream():
        if len(raw) + len(chunk) > MAX_ROGUE_AGENT_BODY_BYTES:
            return JSONResponse(status_code=413, content={"verdict": "unavailable", "outcome": "payload_too_large"})
        raw.extend(chunk)
    status, result = await evaluate_rogue_agent(bytes(raw))
    return JSONResponse(status_code=status, content=result)


@app.post("/guardrails/llm/verify")
async def guardrails_llm_verify(body: GuardrailsLLMRequest, account_token: AccountToken = ""):
    """Rechecks a flagged LLM-rule prompt on the token's account model: 404 if it has none, 502 if the call fails."""
    start = time.perf_counter()
    account = body.account_id or "-"
    override = await account_model.lookup(account_token)
    provider = providers.build_provider_from_config(override) if override else None
    if provider is None:
        raise HTTPException(status_code=404, detail="no Guardrails Validation model for this account")
    try:
        with providers.relaxed_limits():  # a thinking model needs more than the 256-token verdict cap
            content = await asyncio.wait_for(provider.complete(body.prompt), account_model.RECHECK_TIMEOUT_S)
    except Exception as exc:
        failed_ms = (time.perf_counter() - start) * 1000
        metrics_push.COUNTS["recheck"].increment("failed")
        logger.warning(f"[GuardrailsLLM] verify failed: account={account} {exc!r} ms={failed_ms:.0f}")
        raise HTTPException(status_code=502, detail=f"guardrails LLM verify failed: {exc!r}") from exc
    elapsed_ms = (time.perf_counter() - start) * 1000
    logger.info(
        f"[GuardrailsLLM] route=/guardrails/llm/verify account={account} provider={provider.name} source=account "
        f"prompt_len={len(body.prompt)} response_len={len(content)} ms={elapsed_ms:.0f}"
    )
    return {"content": content}


@app.post("/ocr")
async def ocr(request: Request):
    """Text from an image ({"image_b64": ...}) via the providers in OCR_MODEL_CONFIG_JSON, in order (see ocr.py).
    Takes the raw request so an oversized body is refused before it is read, the same as on the worker."""
    status, result = await handle_ocr(request.headers.get("content-length"), request.body)
    return JSONResponse(status_code=status, content=result)


@app.post("/reachback/test")
async def reachback_test(body: dict[str, Any]):
    """Demo: forward an OpenAI chat-completions body as-is to a model behind the reach-back
    gateway (Azure AD token + mTLS) and return the gateway's JSON reply under "response".
    Failures return 502 with the stage that failed: token / connect / http."""
    missing = reachback.missing_settings()
    if missing:
        raise HTTPException(status_code=503, detail=f"reach-back not configured; missing {missing}")
    try:
        return await reachback.chat(body)
    except reachback.ReachbackError as exc:
        return JSONResponse(status_code=502, content=exc.as_dict())


async def _run_guardrails_llm(body: GuardrailsLLMRequest, route: str, relaxed: bool, enrichment: bool = False):
    start = time.perf_counter()
    account = body.account_id or "-"
    logger.debug(f"[GuardrailsLLM] request received: model={body.model!r} prompt_len={len(body.prompt)}")
    config = get_enrichment_config() if enrichment else None
    source = "enrichment" if config else "default"
    config = config or get_default_config(settings.DEFAULT_MODEL_CONFIG_JSON)
    provider = build_arbiter(config["modelConfigs"], body.model)
    if provider is None:
        logger.warning(f"[GuardrailsLLM] not configured (no usable FINAL_ARBITER entry in the {source} model config)")
        raise HTTPException(
            status_code=503,
            detail="guardrails LLM not configured (no usable FINAL_ARBITER entry in the model config)",
        )
    try:
        with providers.relaxed_limits(relaxed):
            content = await provider.complete(body.prompt)
    except Exception as exc:
        failed_ms = (time.perf_counter() - start) * 1000
        logger.warning(f"[GuardrailsLLM] call failed: route={route} account={account} {exc!r} ms={failed_ms:.0f}")
        raise HTTPException(status_code=502, detail=f"guardrails LLM call failed: {exc!r}") from exc
    elapsed_ms = (time.perf_counter() - start) * 1000
    logger.debug(f"[GuardrailsLLM] response: {content!r}")
    logger.info(
        f"[GuardrailsLLM] route={route} account={account} provider={provider.name} source={source} "
        f"prompt_len={len(body.prompt)} relaxed={relaxed} response_len={len(content)} ms={elapsed_ms:.0f}"
    )
    return {"content": content}
