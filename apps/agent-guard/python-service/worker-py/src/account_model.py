"""The account's own Guardrails Validation model, fetched with its token and cached per token; it rechecks blocks."""

import asyncio
import hashlib
import logging
import time
from typing import Any

import httpx

import http_client
import metrics_push
import providers
from llm_scanner import LLMScanner
from settings import settings

logger = logging.getLogger(__name__)

ACCOUNT_TOKEN_HEADER = "x-akto-account-token"

_MODEL_NAME = "guardrails-validation"
_ARBITER_ROLE = "FINAL_ARBITER"
# Cap on one recheck; the gateway's AccountRecheckTimeout (15s) covers it plus a lookup.
RECHECK_TIMEOUT_S = 10.0
# agent_models type -> modelConfigs provider; add one once build_provider_from_config takes its apiKey.
_PROVIDER_BY_TYPE = {"ANTHROPIC": "anthropic"}
_TTL_S = 300.0
_RETRY_S = 60.0
_FETCH_TIMEOUT_S = 5.0
_REJECTED = (401, 403)
_MAX_ENTRIES = 10_000
_METRIC = "account_model"

# sha256(token) -> (monotonic expiry, override or None)
_cache: dict[str, tuple[float, dict[str, str] | None]] = {}
_inflight: dict[str, asyncio.Task] = {}


async def lookup(token: str) -> dict[str, str] | None:
    """The token's account model as {"provider", "model", "apiKey"}, else None; concurrent misses share a lookup."""
    if not token:
        return None
    key = hashlib.sha256(token.encode()).hexdigest()
    cached = _cache.get(key)
    if cached is not None and time.monotonic() < cached[0]:
        metrics_push.COUNTS["cache_hits"].increment(_METRIC)
        return cached[1]
    metrics_push.COUNTS["cache_misses"].increment(_METRIC)
    task = _inflight.get(key)
    if task is None:
        task = http_client.spawn_uncancellable(_refresh(key, token, cached[1] if cached else None))
        _inflight[key] = task
        task.add_done_callback(lambda _: _inflight.pop(key, None))
    return await asyncio.shield(task)


def strip_api_keys(model_configs: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """modelConfigs without inbound apiKeys: only an account's saved model may carry one."""
    return [{k: v for k, v in entry.items() if k != "apiKey"} for entry in model_configs or []]


async def recheck_block(
    blocked: dict[str, Any],
    scanner_name: str,
    scanner_type: str,
    text: str,
    config: dict[str, Any],
    override: dict[str, str],
) -> dict[str, Any]:
    """The final verdict on a cascade block: the account model's, or the block itself if the recheck fails."""
    details = blocked.get("details") or {}
    started = time.perf_counter()
    try:
        provider = providers.build_provider_from_config(override)
        if provider is None:
            raise ValueError("account model unavailable")
        arbiter = _arbiter_entry(config)
        scanner = LLMScanner(provider, arbiter.get("responseFormat") or "", _prompt_name(arbiter))
        with providers.relaxed_limits():  # a thinking model needs more than the 256-token verdict cap
            verdict = await asyncio.wait_for(
                scanner.scan(scanner_name, scanner_type, text, config, require_explicit_flag=True), RECHECK_TIMEOUT_S
            )
    except Exception as exc:
        metrics_push.COUNTS["recheck"].increment("failed")
        logger.warning(f"[AccountModel] {scanner_name} recheck failed, the block stands: {exc!r}")
        return {**blocked, "details": {**details, "recheck": {"status": "failed"}}}
    overturned = verdict.get("is_valid") is True
    verdict_details = verdict.get("details") or {}
    recheck = {
        "status": "overturned" if overturned else "confirmed",
        "llm_provider": verdict_details.get("llm_provider", ""),
        "risk_score": verdict.get("risk_score", 0.0),
        "reason": verdict_details.get("reason", ""),
        "ms": round((time.perf_counter() - started) * 1000, 2),
    }
    metrics_push.COUNTS["recheck"].increment(recheck["status"])
    logger.info(
        f"[AccountModel] {scanner_name} recheck {recheck['status']} "
        f"provider={recheck['llm_provider']} ms={recheck['ms']:.0f}"
    )
    if not overturned:
        return {**blocked, "details": {**details, "recheck": recheck}}
    return {
        **blocked,
        "is_valid": True,
        "risk_score": recheck["risk_score"],
        "details": {**details, "reason": recheck["reason"], "recheck": recheck},
    }


def _arbiter_entry(config: dict[str, Any]) -> dict[str, Any]:
    """The cascade's FINAL_ARBITER entry, so the recheck is asked and parsed exactly as the arbiter was."""
    for entry in config.get("modelConfigs") or []:
        if entry.get("modelRole") == _ARBITER_ROLE:
            return entry
    return {}


def _prompt_name(arbiter: dict[str, Any]) -> str:
    """The arbiter's prompt variant (Gemma-tuned for Gemma), else the recheck model's own."""
    built = providers.build_provider_from_config(arbiter) if arbiter else None
    return built.prompt_name if built is not None else ""


async def _refresh(key: str, token: str, stale: dict[str, str] | None) -> dict[str, str] | None:
    try:
        override, ttl = await _fetch(token), _TTL_S
    except Exception as exc:
        metrics_push.COUNTS["arbiter_errors"].increment("account_model_lookup")
        # A rejected token loses its model; other failures keep the last answer.
        rejected = isinstance(exc, httpx.HTTPStatusError) and exc.response.status_code in _REJECTED
        action = "dropping" if rejected else "keeping"
        logger.warning(f"[AccountModel] lookup failed, {action} the last answer for {_RETRY_S:.0f}s: {exc!r}")
        override, ttl = (None if rejected else stale), _RETRY_S
    if len(_cache) >= _MAX_ENTRIES:
        _cache.clear()
    _cache[key] = (time.monotonic() + ttl, override)
    metrics_push.set_cache_size(_METRIC, len(_cache))
    return override


async def _fetch(token: str) -> dict[str, str] | None:
    resp = await http_client.get_client().post(
        f"{settings.database_abstractor_url()}/api/fetchAgentModels",
        headers={"Authorization": token},
        json={"name": _MODEL_NAME},
        timeout=_FETCH_TIMEOUT_S,
    )
    resp.raise_for_status()
    return _to_override(resp.json())


def _to_override(models: Any) -> dict[str, str] | None:
    for model in models or []:
        if model.get("name") != _MODEL_NAME:  # e.g. cyborg's llm_service_config fallback, Akto's model
            continue
        kind = model.get("type")
        if isinstance(kind, dict):  # an enum serialised as a bean
            kind = kind.get("_name")
        provider = _PROVIDER_BY_TYPE.get(kind)
        params = model.get("params") or {}
        if provider and params.get("model") and params.get("apiKey"):
            return {"provider": provider, "model": params["model"].strip(), "apiKey": params["apiKey"].strip()}
    return None
