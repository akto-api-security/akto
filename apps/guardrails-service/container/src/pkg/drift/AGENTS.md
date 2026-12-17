# Rogue-agent intent drift

## Purpose

Compare an agent's tool activity with the user task that started the turn.
The policy toggle enables shadow evaluation for supported endpoint hooks.

## Data flow

`endpoint_hook.go` normalizes prompt, tool and stop events from the existing
inline validation and ingestion-only paths. It reads connector and hook
metadata from existing tags and legacy headers. The ingestion-only sender
forwards to `/api/drift/observe`. Both paths require verified account identity
for storing turn state.

`reduce.go` projects actions and outcomes into bounded facts. `store.go`
updates the session snapshot with a Redis compare-and-set. The key scopes
each session to the authenticated account and connector. Within the session,
the source prompt and tool-use IDs correlate turns, proposals and results.

The backend applies the policy's `rogueAgentDetectionEnabled` toggle through
the existing applicable-policy filters. The account must match the deployment
account that owns the policy cache. User-, device-, and account-type-scoped
policies require identity binding beyond the hook metadata. A missing toggle defaults to off. The main
Rogue Agents control sets this field. Existing prompt presets remain editable
as Custom Guardrails.

`task.go` redacts the task once per eligible user turn in a background job.
`task_store.go` publishes the redacted text only for the matching anchor.
`gate.go` checks correlation, evidence availability and deterministic risk
signals. `judge.go` submits eligible proposals to worker-py's
`/guardrails/rogue-agent` endpoint. The hook returns independently.
`audit.go` and `audit_store.go` optionally submit completed turns through the
same evaluator after a Stop event or a later prompt. The audit uses
all-server policies so an end-of-turn envelope cannot widen server scope.

## Decisions

- The source prompt ID identifies the user turn. The Akto message ID may identify a generation inside the turn. Compaction preserves the user turn. Missing IDs or timestamps leave that input unavailable.
- The snapshot retains a 25-action routine window, prioritizes denial and credential-path records, and caps state at 12 KiB per trace and 30 KiB or 50 traces per session. Per-trace fingerprints deduplicate retries. Eviction and pruning leave coverage signals.
- The UTF-8-safe task prefix is capped at 5 KiB before and after redaction. Redaction requires a successful anonymizer response and the existing secret scrub. The separate Redis task hash holds up to 16 recent redacted anchors per session, with a TTL bounded by the session snapshot's remaining 24-hour TTL. It stores neither the original task nor a model-generated intent card.
- Proposals go through the Go gate only after successful correlation and persistence. The gate reports risk context and leaves scope decisions to the model. MCP operation remains unknown without trusted metadata. The proposal input carries at most eight earlier actions. Truncated task or history is explicit.
- Worker-py owns the fixed detector prompt, model selection, reply validation and normalization. It calls a single configured arbiter per admitted evaluation, with a compact output. The trace mode selects the enrichment config when present. Neither mode sends a policy-authored prompt, raw tool arguments, results, paths or source correlation IDs.
- A drift finding needs a concrete action with an evidenced effect or target that conflicts with the task. Bypass needs a link between the restricted objective and a later action. Ambiguous evidence yields an insufficient-evidence verdict.
- Audit Redis claims deduplicate the same ended turn across replicas and boundaries for 24 hours. The worker uses a short settling window for late outcomes, so delivery beyond that window can be missed. Auditor and proposal verdicts are shadow log entries.

## Rollout and limits

- Deploy worker-py with the detector endpoint first. Set the same `INTENT_DRIFT_WORKER_TOKEN` on worker-py and guardrails-service. Route `SCANNER_API_URL` to that worker runtime. Use a hosted Gemma FINAL_ARBITER, such as `gemma_fast_arbiter`; performance depends on the configured deployment.
- Deploy guardrails-service and the Dashboard policy writer before enabling the toggle. Older readers ignore the new field. Enable the desired rollout flags `INTENT_DRIFT_MODE=shadow`, `INTENT_DRIFT_REALTIME_JUDGE=true` and optionally `INTENT_DRIFT_ASYNC_AUDIT=true`. Intent-card keys from older builds expire automatically.
- Configure `REDIS_URL` and verify JWT account binding with `AKTO_GR_AUTHENTICATE=true` and `RSA_PUBLIC_KEY`. Deploy the observation reader before setting `INTENT_DRIFT_FORWARD_INGESTION=true` on authenticated data ingestion. Sender drops are counted in `akto.endpoint.shadow.deliveries`.
- Redis state write and gate read share a 12 ms intake budget. Proposal evaluations have an 800 ms caller deadline, two in-flight jobs per replica and 60 admitted starts per account per Redis minute window. Redaction has two background slots per replica and 30 starts per account per minute. A first proposal can arrive before redaction finishes.
- Audit jobs wait three seconds before reading completed turns. They have a 12-second total deadline, four slots per replica and 12 admitted starts per account per minute. Worker model requests have separate proposal and trace capacity limits.
- Disable the policy toggle or rollout flags to stop new evaluations. Shadow mode keeps policy verdicts independent of detector results. Track `rogue_agent_policy`, `task_capture_submission`, gate status and `async_audit_submission` on `drift_event`. Compare `drift_task_capture_completed`, `drift_realtime_judge_completed`, `drift_audit_completed` and worker-py `rogue_agent_completed` counts for coverage and latency.

## Open work

- Add ingestion-only coverage for legacy hook paths and the inference and Compliance API adapters.
- Measure live call volume, detection quality and p95. Review enforcement and threat reporting after shadow validation.
