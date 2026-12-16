"""The account's own FINAL_ARBITER model ("Guardrails Validation"), fetched with its token and cached per token."""

import asyncio
import hashlib
import logging
import time
from typing import Any

import httpx

import http_client
import metrics_push
from settings import settings

logger = logging.getLogger(__name__)

ACCOUNT_TOKEN_HEADER = "x-akto-account-token"

_MODEL_NAME = "guardrails-validation"
_ARBITER_ROLE = "FINAL_ARBITER"
# agent_models type -> modelConfigs provider; add one once build_provider_from_config takes its apiKey.
_PROVIDER_BY_TYPE = {"ANTHROPIC": "anthropic"}
_TTL_S = 300.0
_RETRY_S = 30.0
_FETCH_TIMEOUT_S = 5.0
_REJECTED = (401, 403)
_MAX_ENTRIES = 10_000
_METRIC = "account_model"

# sha256(token) -> (monotonic expiry, override or None)
_cache: dict[str, tuple[float, dict[str, str] | None]] = {}
_inflight: dict[str, asyncio.Task] = {}


async def arbiter_override(token: str) -> dict[str, str] | None:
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


def with_arbiter_override(model_configs: list[dict[str, Any]], override: dict[str, str] | None) -> list[dict[str, Any]]:
    """modelConfigs without inbound apiKeys, FINAL_ARBITER on the account's model if any; the backup stays Akto's."""
    entries = [{k: v for k, v in entry.items() if k != "apiKey"} for entry in model_configs or []]
    if not override:
        return entries
    return [
        {**{k: v for k, v in entry.items() if k not in ("baseUrl", "deployment")}, **override}
        if entry.get("modelRole") == _ARBITER_ROLE
        else entry
        for entry in entries
    ]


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
