"""Cloud-agnostic scan routing shared by the Cloudflare Worker and FastAPI app."""

import json
import logging
import time
from collections.abc import Callable, Coroutine
from typing import Any

import account_model
import alerts
import cascade_backpressure
import metrics_push
import scan_diag
from constants import (
    CASCADE_SCANNERS,
    GEMMA_ONLY_SCANNERS,
    LOCAL_SCANNERS,
    REMOTE_SCANNERS,
    SINGLE_MODEL_SCANNERS,
    SUPPORTED_SCANNERS,
    apply_scanner_response_format,
    canonical_scanner,
    get_default_config,
    get_enrichment_config,
    single_model_config,
    strip_qwen_tier,
)
from llm_scanner import _clean_json, scan_with_model_map
from model_map import build_arbiter
from prompts import build_reason_prompt
from remote_scanner import scan_anonymize
from scanners import scan_local
from settings import settings

ScheduleFn = Callable[[Coroutine[Any, Any, None]], None]


def _noop_schedule(_: Coroutine[Any, Any, None]) -> None:
    pass


def shape_response(
    scanner_name: str,
    is_valid: bool,
    risk_score: float,
    sanitized_text: str,
    details: dict[str, Any],
) -> dict:
    return {
        "scanner_name": scanner_name,
        "is_valid": is_valid,
        "risk_score": risk_score,
        "sanitized_text": sanitized_text,
        "details": details,
    }


def scanners_metadata() -> dict:
    return {
        "supported": sorted(SUPPORTED_SCANNERS),
        "cascade": sorted(CASCADE_SCANNERS),
        "local": sorted(LOCAL_SCANNERS),
    }


async def _generate_reason(payload: dict) -> dict:
    """Explain an already-decided block: one call to the FINAL_ARBITER entry, asking
    only for the reason — not a fresh verdict. Every scanner shares this one prompt.
    ENRICHMENT_MODEL_CONFIG_JSON, when set, wins over the policy's modelConfigs so the
    core model is kept for verdicts; unset, the policy's (else the default) config is used."""
    scanner_name = canonical_scanner(payload.get("scanner_name", ""))
    text = payload.get("text", "")
    model_configs = (get_enrichment_config() or {}).get("modelConfigs")
    if not model_configs:
        model_configs = (payload.get("config") or {}).get("modelConfigs")
    if not model_configs:
        model_configs = get_default_config(settings.DEFAULT_MODEL_CONFIG_JSON)["modelConfigs"]
    provider = build_arbiter(account_model.strip_api_keys(model_configs))
    if provider is None:
        return shape_response(scanner_name, True, 0.0, text, {"reason": ""})
    reason = ""
    try:
        raw = await provider.complete(build_reason_prompt(scanner_name, text))
        reason = json.loads(_clean_json(raw)).get("reason", "")
    except Exception as exc:
        logging.getLogger(__name__).warning(f"[_generate_reason] LLM call failed: {exc}")
    return shape_response(scanner_name, True, 0.0, text, {"reason": reason})


async def scan_enrichment(payload: dict, env=None) -> dict:
    """Dispatch a post-verdict enrichment call. Extension point for future async needs."""
    kind = payload.get("enrichment")
    if kind == "reason":
        return await _generate_reason(payload)
    return {"error": f"unknown enrichment: {kind}"}


async def scan_payload(
    payload: dict,
    env=None,
    schedule_fn: ScheduleFn | None = None,
    account_token: str = "",
) -> dict:
    """Run one scan and return the ScanResponse-shaped dict; account_token's account model rechecks a block."""
    if payload.get("enrichment"):
        return await scan_enrichment(payload, env)
    started = time.perf_counter()
    schedule = schedule_fn or _noop_schedule
    scanner_name = canonical_scanner(payload.get("scanner_name", ""))
    scanner_type = payload.get("scanner_type", "prompt")
    text = payload.get("text", "")
    config = payload.get("config") or {}

    def _elapsed_ms() -> float:
        return (time.perf_counter() - started) * 1000.0

    def _record(status: str) -> None:
        elapsed_ms = _elapsed_ms()
        metrics_push.COUNTS["scan"].increment(f"{scanner_name}:{status}")
        metrics_push.SAMPLES["scan"].record(scanner_name, elapsed_ms)

    if scanner_name not in SUPPORTED_SCANNERS:
        scan_diag.log_scan_outcome(
            "unsupported_scanner",
            scanner_name,
            _elapsed_ms(),
            always=True,
        )
        _record("error")
        return shape_response(scanner_name, True, 0.0, text, {"error": f"unsupported scanner: {scanner_name}"})

    if scanner_name in REMOTE_SCANNERS:
        if scanner_name == "Anonymize":
            r = await scan_anonymize(text, config, env)
            _record("success" if r["is_valid"] else "blocked")
            return shape_response(scanner_name, r["is_valid"], r["risk_score"], r["sanitized_text"], r["details"])

    if scanner_name in CASCADE_SCANNERS:
        if not config.get("modelConfigs"):
            default_cfg = get_default_config(settings.DEFAULT_MODEL_CONFIG_JSON)
            config = {**default_cfg, **config, "modelConfigs": default_cfg["modelConfigs"]}
        if scanner_name in SINGLE_MODEL_SCANNERS:
            config = {**config, "modelConfigs": single_model_config()}
        elif scanner_name in GEMMA_ONLY_SCANNERS:
            config = {**config, "modelConfigs": strip_qwen_tier(config.get("modelConfigs"))}
        config = {**config, "modelConfigs": apply_scanner_response_format(config.get("modelConfigs"))}
        store_fn = None
        if config.get("storeAllResults"):
            store_fn = lambda completed, name: schedule(alerts.store_results(completed, name))

        # Backpressure fail-open to avoid paying for the slow cascade while
        # Vertex latency is elevated.
        if cascade_backpressure.should_skip_cascade():
            scan_diag.log_backpressure_skip(scanner_name)
            metrics_push.COUNTS["backpressure_trips"].increment("cascade")
            _record("skipped")
            return shape_response(
                scanner_name,
                True,
                0.0,
                text,
                {**cascade_backpressure.cascade_skip_details(), "scanner_type": scanner_type},
            )
        scan_diag.log_backpressure_proceeding(scanner_name)
        config = {**config, "modelConfigs": account_model.strip_api_keys(config["modelConfigs"])}
        try:
            result = await scan_with_model_map(
                scanner_name,
                scanner_type,
                text,
                config,
                store_fn=store_fn,
                schedule_fn=schedule_fn,
                agent_host=payload.get("agent_host") or "",
                context=payload.get("context"),
            )
            elapsed = result.get("execution_time_ms")
            if isinstance(elapsed, (int, float)) and elapsed > 0:
                cascade_backpressure.record_cascade_latency(float(elapsed))
            if not result["is_valid"] and account_token and scanner_name not in SINGLE_MODEL_SCANNERS:
                override = await account_model.lookup(account_token)
                if override:
                    result = await account_model.recheck_block(
                        result, scanner_name, scanner_type, text, config, override
                    )
            recheck = (result.get("details") or {}).get("recheck") or {}
            if recheck.get("status") != "overturned":
                schedule(alerts.post_slack(scanner_name, scanner_type, text, result))
            if alerts.has_pending_fallback_alerts():
                schedule(alerts.flush_fallback_alerts())
            scan_diag.log_scan_outcome(
                "cascade_run",
                scanner_name,
                _elapsed_ms(),
                extra={
                    "is_valid": result.get("is_valid"),
                    "cascade_ms": elapsed,
                },
            )
            _record("success" if result["is_valid"] else "blocked")
            return shape_response(
                scanner_name,
                result["is_valid"],
                result["risk_score"],
                text,
                result.get("details", {}),
            )
        except Exception as exc:
            providers_in_play = [entry.get("provider") for entry in config.get("modelConfigs", [])]
            scan_diag.log_scan_outcome(
                "cascade_error",
                scanner_name,
                _elapsed_ms(),
                extra={
                    "error_type": type(exc).__name__,
                    "error": str(exc),
                    "providers": providers_in_play,
                },
                always=True,
                level=logging.ERROR,
            )
            _record("error")
            error_result = shape_response(
                scanner_name,
                True,
                0.0,
                text,
                {"scanner_type": scanner_type, "error": f"cascade failed: {exc}"},
            )
            # Unlike the graceful _error_result path (arbiter unreachable),
            # a hard exception here previously had NO visibility outside raw
            # container logs — post_slack was only ever scheduled on the
            # success path above. Schedule it here too so a broken cascade
            # (bad config, unexpected bug, not just "arbiter timed out") shows
            # up in the same channel people actually watch, not just logs.
            schedule(alerts.post_slack(scanner_name, scanner_type, text, error_result))
            if alerts.has_pending_fallback_alerts():
                schedule(alerts.flush_fallback_alerts())
            return error_result

    if scanner_name in LOCAL_SCANNERS:
        try:
            r = scan_local(scanner_name, scanner_type, text, config)
            scan_diag.log_scan_outcome(
                "local_scan",
                scanner_name,
                _elapsed_ms(),
                extra={"is_valid": r["is_valid"]},
            )
            _record("success" if r["is_valid"] else "blocked")
            return shape_response(scanner_name, r["is_valid"], r["risk_score"], r["sanitized_text"], r["details"])
        except ValueError:
            _record("not_implemented")
            return shape_response(
                scanner_name,
                True,
                0.0,
                text,
                {
                    "scanner_type": scanner_type,
                    "status": "not_implemented",
                    "would_route_to": "local",
                },
            )

    _record("error")
    return shape_response(scanner_name, True, 0.0, text, {"error": "unroutable"})
