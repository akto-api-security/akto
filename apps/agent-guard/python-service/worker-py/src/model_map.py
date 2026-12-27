"""Tier-based multi-model cascade (async port of container/src/model_map.py).

    FAST_THREAT_FILTER       (tier 1)  ─┐ fire in parallel
    FAST_FALLBACK_SAFE_FILTER (tier 2) ─┘
    tier1 majority UNSAFE        → FINAL_ARBITER decides
    tier1 majority SAFE          → wait for tier2:
                                     UNSAFE       → FINAL_ARBITER decides
                                     SAFE/INCONC. → ALLOW (best tier2 result)
    tier1 all INCONCLUSIVE       → FINAL_ARBITER decides

With TRIPWIRE_ENABLED on, the Tripwire classifier observes every PromptInjection
input scan, whatever its modelConfigs, and with TRIPWIRE_TOXICITY_ENABLED on too,
every Toxicity input scan (its toxicity check). It starts with the tiers and the
scan never waits for it. If it has answered when the cascade decides, its verdict
is in details.tripwire; otherwise it is recorded in the background once it answers
(within TRIPWIRE_TIMEOUT_MS of the scan's start), and the scan's model results are
stored then, together. It never changes the verdict.

Verdict logic is identical to the container; only the executor changed
(asyncio tasks + wait_for instead of a ThreadPoolExecutor).
"""

import asyncio
import logging
import time
from collections.abc import Callable, Coroutine
from datetime import UTC, datetime
from typing import Any

import alerts
import metrics_push
from constants import observes
from providers import FallbackProvider, build_provider_from_config, tripwire_provider
from settings import is_on, settings
from tripwire_shadow import prompt_metadata, store_pair

logger = logging.getLogger(__name__)

_DEFAULT_SAFE_THRESHOLD = 0.8

_ROLE_TIER1 = "FAST_THREAT_FILTER"
_ROLE_TIER2 = "FAST_FALLBACK_SAFE_FILTER"
_ROLE_ARBITER = "FINAL_ARBITER"
_ROLE_ARBITER_BACKUP = "FINAL_ARBITER_BACKUP"

_SAFE = "SAFE"
_UNSAFE = "UNSAFE"
_INCONCLUSIVE = "INCONCLUSIVE"

_DEFAULT_TIER_TIMEOUT_MS = 5000
_DEFAULT_ARBITER_TIMEOUT_MS = 10000
_DEFAULT_ARBITER_BACKUP_TIMEOUT_MS = 5000

_DEFAULT_TRIPWIRE_TIMEOUT_MS = 5000
_TRIPWIRE = {"provider": "tripwire"}  # the observer's entry, for its timeout and error labels

ScannerEntry = tuple[Any, dict[str, Any]]
TaskMap = dict[asyncio.Task, dict[str, Any]]

_BACKGROUND: set[asyncio.Future] = set()


def _spawn(coro: Coroutine[Any, Any, None]) -> None:
    """Fire-and-forget when the caller passes no runtime hook. Holds a reference so the task isn't collected."""
    task = asyncio.ensure_future(coro)
    _BACKGROUND.add(task)
    task.add_done_callback(_BACKGROUND.discard)


def _role_entry(model_configs: Any, role: str) -> dict[str, Any] | None:
    return next((m for m in (model_configs or []) if m.get("modelRole") == role), None)


def _timeout_s(entry: dict[str, Any], default_ms: int) -> float:
    return (entry.get("timeoutMs") or default_ms) / 1000.0


def _with_backup(provider: Any, model_configs: Any, primary_timeout_s: float | None = None) -> Any:
    backup_entry = _role_entry(model_configs, _ROLE_ARBITER_BACKUP)
    if not backup_entry:
        return provider
    backup_timeout_s = _timeout_s(backup_entry, _DEFAULT_ARBITER_BACKUP_TIMEOUT_MS)
    return FallbackProvider(provider, backup_entry, primary_timeout_s, backup_timeout_s)


def build_arbiter(model_configs: Any, model_override: str = "", *, allow_backup: bool = True) -> Any | None:
    """The FINAL_ARBITER provider of a modelConfigs list, with its FINAL_ARBITER_BACKUP entry (if any) as fallback."""
    entry = _role_entry(model_configs, _ROLE_ARBITER)
    if entry is None:
        return None
    if model_override:
        entry = {**entry, "model": model_override}
    provider = build_provider_from_config(entry)
    return _with_backup(provider, model_configs) if provider is not None and allow_backup else provider


def _classify(result: dict[str, Any], entry: dict[str, Any]) -> bool:
    """True if this result counts as unsafe."""
    if not result.get("is_valid", True):
        return True
    confidence = float(result.get("decision_confidence", 0.0))
    safe_threshold = float(entry.get("safeDecisionThreshold") or _DEFAULT_SAFE_THRESHOLD)
    return confidence < safe_threshold


def _fire_store(store_fn: Any | None, completed: list[dict[str, Any]], scanner_name: str) -> None:
    if store_fn is None:
        return
    try:
        store_fn(completed, scanner_name)
    except Exception as exc:
        logger.warning(f"[ModelMap] store_fn failed for scanner={scanner_name}: {exc}")


class ModelMapScanner:
    def __init__(
        self, scanner_name, scanner_type, text, config, store_fn=None, schedule_fn=None, agent_host="", context=None
    ):
        self.scanner_name = scanner_name
        self.scanner_type = scanner_type
        self.text = text
        self.config = config
        self.store_fn = store_fn
        self.agent_host = agent_host  # the scan request's agent_host, when the gateway sends one
        # The runtime's fire-and-forget hook (waitUntil on Cloudflare, a task on the container).
        self.schedule = schedule_fn or _spawn
        self.completed_all: list[dict[str, Any]] = []
        self.tripwire_observes = False
        self.context = context

    # ── Public entry point ──────────────────────────────────────────────────

    async def run(self) -> dict[str, Any]:
        model_map: list = self.config.get("modelConfigs", [])
        if not model_map:
            raise ValueError("ModelMapScanner: empty modelConfigs")

        from llm_scanner import LLMScanner

        scanners: list[ScannerEntry] = []
        for entry in model_map:
            provider = build_provider_from_config(entry)
            if provider is not None:
                if entry.get("modelRole") == _ROLE_ARBITER:
                    provider = _with_backup(provider, model_map, _timeout_s(entry, _DEFAULT_ARBITER_TIMEOUT_MS))
                scanners.append((LLMScanner(provider, entry.get("responseFormat", "")), entry))
            else:
                # build_provider_from_config already logged which env var was
                # missing (see the "[Providers] ... skipping" warning); this
                # line closes the loop to which cascade role that leaves empty.
                logger.warning(
                    f"[ModelMap] {self.scanner_name}: provider '{entry.get('provider')}' for role "
                    f"{entry.get('modelRole', '-')} unavailable, dropped from this cascade"
                )
        if not scanners:
            raise ValueError("ModelMapScanner: no usable providers in modelConfigs")

        tripwire = tripwire_provider() if observes(self.scanner_name, self.scanner_type) else None
        observers: list[ScannerEntry] = [(LLMScanner(tripwire), _TRIPWIRE)] if tripwire is not None else []
        self.tripwire_observes = bool(observers)

        start = time.time()
        result, late = await self._run_pipeline(scanners, observers)
        result["execution_time_ms"] = round((time.time() - start) * 1000, 2)
        if late:
            self.schedule(self._observe_late(late, result))
        else:
            _fire_store(self.store_fn, self.completed_all, self.scanner_name)
        logger.info(
            f"[ModelMap] {self.scanner_name} isValid={result['is_valid']} "
            f"risk={result['risk_score']:.2f} ms={result['execution_time_ms']:.0f}"
        )
        return result

    # ── Pipeline core ───────────────────────────────────────────────────────

    async def _run_pipeline(
        self, scanners: list[ScannerEntry], observers: list[ScannerEntry]
    ) -> tuple[dict[str, Any], TaskMap]:
        """The shaped verdict, and the observers that hadn't answered by then (never waited for)."""
        tier1 = [se for se in scanners if se[1].get("modelRole") == _ROLE_TIER1]
        tier2 = [se for se in scanners if se[1].get("modelRole") == _ROLE_TIER2]
        arbiters = [se for se in scanners if se[1].get("modelRole") == _ROLE_ARBITER]

        observed = self._submit(observers, int(settings.TRIPWIRE_TIMEOUT_MS or _DEFAULT_TRIPWIRE_TIMEOUT_MS))
        try:
            t1 = self._submit(tier1, _DEFAULT_TIER_TIMEOUT_MS)
            t2 = self._submit(tier2, _DEFAULT_TIER_TIMEOUT_MS)
            eager = bool(self.config.get("parallelExecution", False)) and bool(arbiters)
            arb = self._submit(arbiters, _DEFAULT_ARBITER_TIMEOUT_MS) if eager else None
            if eager:
                logger.info(f"[ModelMap] parallelExecution=true → {_ROLE_ARBITER} fired alongside tiers")

            winner = await self._cascade(t1, t2, arbiters, arb)
            # Split before awaiting anything, so an observer finishing meanwhile lands in exactly one of them.
            answered = {t: e for t, e in observed.items() if t.done()}
            late = {t: e for t, e in observed.items() if t not in answered}
            await self._observe(answered, winner)
            return self._shape_result(winner), late
        except BaseException:
            self._cancel(observed)  # the scan failed or was cancelled: nothing would ever await them
            raise

    async def _cascade(self, t1, t2, arbiters, arb) -> dict[str, Any]:
        res1 = await self._collect_majority(t1, _ROLE_TIER1)
        if res1["majority"] != _SAFE:
            logger.info(f"[ModelMap] {_ROLE_TIER1}={res1['majority']} → arbiter, skip {_ROLE_TIER2}")
            self._cancel(t2)
            return await self._run_arbiters(arbiters, arb)

        res2 = await self._collect_majority(t2, _ROLE_TIER2)
        if res2["majority"] == _UNSAFE:
            logger.info(f"[ModelMap] {_ROLE_TIER2}=UNSAFE → arbiter")
            return await self._run_arbiters(arbiters, arb)

        completed_pool = res2["completed"] or res1["completed"]
        if not completed_pool:
            # Both tiers empty (no models assigned) means no real judgment was made — escalate, don't fabricate "safe".
            logger.error(
                f"[ModelMap] {self.scanner_name}: {_ROLE_TIER1}/{_ROLE_TIER2} both empty, escalating to arbiter"
            )
            return await self._run_arbiters(arbiters, arb)

        logger.info(f"[ModelMap] {_ROLE_TIER2}={res2['majority']} → SAFE")
        self._cancel(arb)  # eager arbiters spawned but not needed
        winner = max(completed_pool, key=lambda r: r["risk_score"])
        winner["is_valid"] = True
        return winner

    # ── Task helpers ──────────────────────────────────────────────────────────

    def _submit(self, pairs: list[ScannerEntry], default_timeout_ms: int) -> dict[asyncio.Task, dict[str, Any]]:
        out: dict[asyncio.Task, dict[str, Any]] = {}
        for scanner, entry in pairs:
            # FallbackProvider: extra room for the backup after a primary timeout
            timeout = _timeout_s(entry, default_timeout_ms) + getattr(scanner.provider, "backup_timeout_s", 0.0)
            coro = scanner.scan(self.scanner_name, self.scanner_type, self.text, self.config)
            out[asyncio.ensure_future(asyncio.wait_for(coro, timeout))] = entry
        return out

    @staticmethod
    def _cancel(task_map: dict[asyncio.Task, dict[str, Any]] | None) -> None:
        if not task_map:
            return
        for task in task_map:
            if not task.done():
                task.cancel()

    @staticmethod
    async def _await_map(task_map):
        tasks = list(task_map.keys())
        entries = [task_map[t] for t in tasks]
        results = await asyncio.gather(*tasks, return_exceptions=True)
        return list(zip(results, entries))

    async def _collect_majority(self, task_map, label: str) -> dict[str, Any]:
        if not task_map:
            return {"majority": _SAFE, "completed": []}
        completed: list[dict[str, Any]] = []
        safe = unsafe = 0
        for outcome, entry in await self._await_map(task_map):
            result = self._record_outcome(outcome, entry, label)
            if result is None:
                unsafe += 1  # conservative: failures count as unsafe
                continue
            completed.append(result)
            if _classify(result, entry):
                unsafe += 1
            else:
                safe += 1

        self.completed_all.extend(completed)
        total = len(task_map)
        majority = _UNSAFE if unsafe >= total / 2 else _SAFE if safe > total / 2 else _INCONCLUSIVE
        logger.info(f"[ModelMap] {label} verdict={majority} safe={safe} unsafe={unsafe} total={total}")
        return {"majority": majority, "completed": completed}

    async def _run_arbiters(self, arbiters, pre_submitted) -> dict[str, Any]:
        metrics_push.COUNTS["arbiter_escalations"].increment("cascade")
        if not arbiters:
            metrics_push.COUNTS["arbiter_errors"].increment("no_arbiter_configured")
            logger.error(f"[ModelMap] no {_ROLE_ARBITER} configured for {self.scanner_name}")
            return self._error_result("no arbiter configured")

        task_map = pre_submitted if pre_submitted is not None else self._submit(arbiters, _DEFAULT_ARBITER_TIMEOUT_MS)
        completed: list[dict[str, Any]] = []
        for outcome, entry in await self._await_map(task_map):
            result = self._record_outcome(outcome, entry, _ROLE_ARBITER)
            if result is not None:
                completed.append(result)

        self.completed_all.extend(completed)
        if not completed:
            metrics_push.COUNTS["arbiter_errors"].increment("all_arbiters_failed")
            return self._error_result("all arbiters failed")

        # Convict only on an affirmative flag; safeDecisionThreshold only gates the fast tiers, not the final call.
        unsafe = [r for r in completed if not r.get("is_valid", True)]
        pool = unsafe or completed
        winner = pool[0]  # first-listed arbiter in modelConfigs wins ties/disagreement
        winner["is_valid"] = not unsafe
        return winner

    @staticmethod
    def _record_outcome(
        outcome: Any, entry: dict[str, Any], label: str, log: Callable[..., Any] = logger.error
    ) -> dict[str, Any] | None:
        """Count a failed provider call, or record a successful one's latency. The result, or None if it failed."""
        provider_name = entry.get("provider") or "unknown"
        if isinstance(outcome, BaseException):
            reason = "timeout" if isinstance(outcome, TimeoutError) else type(outcome).__name__
            metrics_push.COUNTS["provider_errors"].increment(f"{provider_name}:{reason}")
            log(
                f"[ModelMap] {label} '{entry.get('provider')}' failed "
                f"(model={entry.get('model') or '-'} baseUrl={entry.get('baseUrl') or '-'} "
                f"timeoutMs={entry.get('timeoutMs') or '-'}): {outcome!r}"
            )
            return None
        exec_ms = outcome.get("execution_time_ms")
        if isinstance(exec_ms, (int, float)):
            metrics_push.SAMPLES["provider"].record(provider_name, float(exec_ms))
        return outcome

    async def _observe(self, observed: TaskMap, winner: dict[str, Any]) -> None:
        """Record the observers' verdicts next to the cascade's. A failed or slow observer is only logged."""
        for outcome, entry in await self._await_map(observed):
            result = self._record_outcome(outcome, entry, "observer", logger.warning)
            if result is None:
                continue
            self.completed_all.append(result)
            if settings.TRIPWIRE_RESULTS_BLOB_URL:
                record = self._tripwire_record(result, winner)
                metadata = None
                if self.scanner_name == "PromptInjection" and is_on(settings.TRIPWIRE_CONTEXT_SHADOW):
                    metadata = prompt_metadata(self.context)
                provider = tripwire_provider() if metadata else None
                if provider and metadata:
                    self.schedule(store_pair(provider, record, metadata, self.text))
                else:
                    self.schedule(alerts.store_tripwire_result(record))
            if (winner.get("details") or {}).get("error"):
                continue  # the cascade failed open, so it has no verdict to disagree with
            if result.get("is_valid", True) != winner.get("is_valid", True):
                logger.info(
                    f"[ModelMap] {self.scanner_name} observer disagreement: "
                    f"cascade={'SAFE' if winner.get('is_valid', True) else 'UNSAFE'} "
                    f"{entry.get('provider') or 'unknown'}={float(result.get('risk_score', 0.0)):.2f}"
                )

    def _tripwire_record(self, result: dict[str, Any], verdict: dict[str, Any]) -> dict[str, Any]:
        """Store both verdicts with prompt text for disagreements and joint Gemma attack flags. Never log text."""
        tripwire, scan = result.get("details") or {}, verdict.get("details") or {}
        flagged = not result.get("is_valid", True)
        if self.scanner_name == "Toxicity":
            # with probabilities and cutoffs, any other rule for the operator's categories can be checked later
            seen = {
                "is_toxic": flagged,
                "toxic_score": tripwire.get("toxic_score"),
                "scoped_score": tripwire.get("scoped_score"),
                "category": tripwire.get("category"),
                "sensitivity": tripwire.get("sensitivity"),
                "flagged": tripwire.get("flagged"),
                "cutoffs": tripwire.get("cutoffs"),
                "probabilities": tripwire.get("probabilities"),
            }
        else:
            seen = {
                "is_attack": flagged,
                "attack_score": tripwire.get("attack_score"),
                "verdict": tripwire.get("verdict"),
            }
        record: dict[str, Any] = {
            "time": datetime.now(UTC).isoformat(timespec="milliseconds"),
            "scanner": self.scanner_name,
            "agent_host": self.agent_host,
            "tripwire": {
                **seen,
                "windows_skipped": tripwire.get("windows_skipped", 0),
                "latency_ms": result.get("execution_time_ms"),
            },
            "scan": {
                "blocked": not verdict.get("is_valid", True),
                "risk_score": verdict.get("risk_score"),
                "decided_by": scan.get("llm_provider", ""),
                "failed_open": bool(scan.get("error")),
            },
        }
        if self.scanner_name == "Toxicity":  # the settings both were judged at, and what the scan matched
            record["scan"]["matched_category"] = scan.get("matchedCategory", "")
            record["harmful_categories"] = self.config.get("harmfulCategories") or {}
        decision = record["scan"]
        joint_attack = (
            self.scanner_name == "PromptInjection"
            and flagged
            and decision["blocked"]
            and self._stem(decision["decided_by"]) == "gemma"
        )
        if not decision["failed_open"] and (flagged != decision["blocked"] or joint_attack):
            record["text"] = self.text
        return record

    async def _observe_late(self, late: TaskMap, verdict: dict[str, Any]) -> None:
        """Record observers that answered after the verdict went out, then store the scan's results together."""
        await self._observe(late, verdict)
        _fire_store(self.store_fn, self.completed_all, self.scanner_name)

    @staticmethod
    def _error_result(error: str) -> dict[str, Any]:
        # Fail OPEN: an arbiter that never answered is an infrastructure failure,
        # not a security verdict. Blocking here turns every arbiter timeout burst
        # into false positives attributed to whichever scanner was in flight.
        # details.error marks the verdict as degraded so callers skip caching it.
        return {"is_valid": True, "risk_score": 0.0, "details": {"error": error}}

    # ── Result shaping (unchanged from container) ─────────────────────────────

    @staticmethod
    def _stem(provider_name: str) -> str:
        n = (provider_name or "").lower()
        if not n:
            return ""
        if n.startswith("gemma"):
            return "gemma"
        if n.startswith("qwen"):
            return "qwen"
        return n.split("_")[0]

    # Fields from the winning provider that enrich_result / _extract_task_category
    # need to derive a specific intent label. Without forwarding these, Qwen3Guard's
    # "categories" and "safety" fields are silently dropped and _extract_task_category
    # always falls back to the reason-keyword scan.
    _ENRICHMENT_FIELDS = (
        "safety",
        "categories",
        "matchedTopic",
        "matchedCategory",
        "prob_distribution",
        "confidence_source",
        "decision_confidence",
    )

    def _shape_result(self, winner: dict[str, Any]) -> dict[str, Any]:
        winner_details = winner.get("details") or {}
        winner_stem = self._stem(winner_details.get("llm_provider", ""))
        details: dict[str, Any] = {
            "reason": winner_details.get("reason", ""),
            "llm_provider": winner_details.get("llm_provider", ""),
            "scanner_type": self.scanner_type,
            "cascade_decision": f"{winner_stem}_authority" if winner_stem else "no_authority",
        }
        # Forward provider-specific enrichment fields from the winner so that
        # downstream intent labelling sees the full structured verdict.
        for key in self._ENRICHMENT_FIELDS:
            if key in winner_details:
                details[key] = winner_details[key]
        if "error" in winner_details:  # fail-open marker: callers must not cache degraded verdicts
            details["error"] = winner_details["error"]
        if winner_details.get("values"):  # Password: exact secret substrings to redact
            details["values"] = winner_details["values"]
        # Also carry decision_confidence from the top-level winner result if not
        # already set by the details (Qwen3Guard puts it at the top level).
        if "decision_confidence" not in details and winner.get("decision_confidence") is not None:
            details["decision_confidence"] = winner["decision_confidence"]
        completed_by_stem = self._index_completed_by_stem()
        for entry in self.config.get("modelConfigs", []):
            if entry.get("modelRole") == _ROLE_ARBITER_BACKUP:
                continue
            stem = self._stem(entry.get("provider", ""))
            if stem:
                details.setdefault(stem, self._summarize(completed_by_stem.get(stem)))
        if self.tripwire_observes:
            details["tripwire"] = self._summarize(completed_by_stem.get("tripwire"))
        return {
            "is_valid": winner.get("is_valid", True),
            "risk_score": float(winner.get("risk_score", 0.0)),
            "details": details,
        }

    def _index_completed_by_stem(self) -> dict[str, dict[str, Any]]:
        out: dict[str, dict[str, Any]] = {}
        for r in self.completed_all:
            stem = self._stem((r.get("details") or {}).get("llm_provider", ""))
            if stem:
                out[stem] = r
        return out

    @staticmethod
    def _summarize(r: dict[str, Any] | None) -> dict[str, Any]:
        if r is None:
            return {"completed": False}
        return {
            "completed": True,
            "is_valid": r.get("is_valid"),
            "risk_score": r.get("risk_score"),
            "decision_confidence": r.get("decision_confidence"),
        }
