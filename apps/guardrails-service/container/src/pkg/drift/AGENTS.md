# Rogue-agent intent drift

## Purpose

Correlate an agent's observed tool actions with the user message that started the trace.

## Data flow

`event.go` defines the transient event model and the compact tool action record.
`reduce.go` projects tool calls and outcomes into bounded facts.
`state.go` applies ordered trace updates to a session snapshot using the source
prompt ID, tool-use ID, and event time.
`endpoint_hook.go` normalizes endpoint prompt, tool, and stop events from the
forwarded validation envelope. It reads the existing `tag` JSON
(`ai-agent`, `mcp-client`, and `hook`) and legacy hook markers. With
`INTENT_DRIFT_MODE=shadow`, the validation handler emits `drift_event`
entries with bounded categories and intake status.

`POST /api/drift/observe` accepts copies of ingestion-only endpoint envelopes.
It requires the JWT account identity from the guardrails authentication middleware.
The receiver logs intake status and acknowledges the observation independently
of the policy validation routes.
`store.go` uses the shared `REDIS_URL` client to update the snapshot. It hashes
the account, connector, and session into a versioned key, then uses a Lua
compare-and-set to guard the snapshot that was reduced. Successful writes
refresh a 24-hour TTL.

With shadow mode and `INTENT_DRIFT_INTENT_CARDS=true`, a newly persisted user
anchor starts best-effort intent extraction in `intent.go`. The worker redacts
the prompt, calls the existing agent-guard async route, then redacts and
validates the card before publication. `intent_store.go` publishes cards only
for anchors that are still present in the snapshot.
`gate.go` evaluates newly recorded tool proposals in shadow. It loads the
anchor-specific card with relevant trace status in one Redis operation.
`judge.go` can start a shadow evaluation immediately after that gate requests
review. It submits only a redacted intent card and reduced tool facts to the
existing agent-guard `/guardrails/llm` endpoint. The hook returns independently
of the evaluation.

The HTTP proxy forwards shared `/v1/hooks/` events from the ingestion-only
path on a bounded background queue. It forwards hook and correlation headers
with the existing connector tags. Payloads are omitted for stop and compaction
events. Drops, expiry, and receiver acknowledgements are counted
in `akto.endpoint.shadow.deliveries`.

## Decisions

- The source prompt ID identifies the user turn. The existing Akto message ID is kept separately because some connectors use it for a generation inside a turn. The source tool-use ID joins proposals and outcomes. Trace storage must scope IDs to the authenticated account, connector, and session.
- Prompt, compaction, and stop events represent trace boundaries or lifecycle changes. Compaction preserves the active user turn.
- The reducer emits path classes and outcome categories. Raw prompts, arguments, and results belong to the transient event.
- The snapshot keeps a 25-action routine window, prioritizes denial and credential-path records, and caps serialized state at 12 KiB per trace and 30 KiB or 50 traces per session. Per-trace fingerprints survive action pruning. Further events beyond the fingerprint budget are marked as incomplete.
- An explicitly correlated tool action may arrive before its anchor. Source message IDs and arrival order alone cannot establish a user turn. Pruned actions and evicted trace history have explicit coverage markers.
- Intent cards describe the stated task, requested operations, and constraints. They carry no authorization. Only a reduced card of at most 600 JSON bytes is persisted. Its separate versioned Redis hash keeps no more than 50 cards per session and expires within the snapshot's remaining TTL at publication.
- The anchor uses a UTF-8-safe 5 KiB prefix. Clipped input is marked in the stored card and needs review. There is no semantic card lookup or reuse across traces.
- A shadow skip candidate requires a grounded read, exact system scope, no explicit constraints, and complete input and retained history. Credential reads, writes, shell calls, uncertain scope, and contextual denials make the gate request review. The current reducer leaves MCP operation semantics unknown.
- The real-time judge uses at most eight strictly earlier actions from the same user turn, plus a denial signal across retained earlier or same-time records from other calls. The model receives no session IDs, correlation IDs, raw prompt, paths, arguments, or outputs. Missing cards leave the judge unavailable. Partial input can yield a potential finding or insufficient evidence.

## Gotchas

- Missing or oversized result data produces an unknown outcome. MCP action records retain the protocol, tool and available server identity, and credential-path signals. Their operation stays unknown until a trusted classifier understands their effects.
- A failure's denial category is a text-derived signal. It requires corroborating trace evidence before a policy decision.
- Absent optional correlation fields and empty fields carry the same meaning. A missing event time stays unavailable.
- Only the request pass observes prompt and tool proposal events. Only the response pass observes tool result and stop events. Some hook deployments send events to ingestion without validation.
- Logs contain intake status and action categories. Use the source and kind to count events, and status to count unavailable or rejected inputs.
- Deploy the observation reader before enabling the gateway sender. The receiver requires `AKTO_GR_AUTHENTICATE=true` and `RSA_PUBLIC_KEY`. Enable the sender with `INTENT_DRIFT_FORWARD_INGESTION=true` on a data-ingestion deployment with `AKTO_DI_AUTHENTICATE=true` and a deployment token for the same account. Disable forwarding by turning off the sender flag.
- Shadow transport is best-effort. Queue drops and expired events create coverage gaps, and concurrent delivery can reorder observations. A receiver acknowledgement may report incomplete correlation.
- Set `REDIS_URL` to enable persistence in shadow mode. Inline storage requires the same verified JWT account as the observation route. Storage outcomes appear as `state_status` in the receiver acknowledgement and `drift_event` logs. Track Redis errors, timeouts, and contention separately from missing IDs and unconfigured storage.
- Redis reads and compare-and-set retries share a 12 ms deadline measured from the start of intake. Persistence accepts source events up to 24 hours old and up to five minutes ahead of the receiver clock. Duplicate deliveries leave the snapshot and TTL untouched.
- Older builds ignore these keys. Future changes to the snapshot format must preserve fields across mixed-version writes or use a new key version. Turning off shadow mode stops writes and existing keys expire.
- Intent generation admits up to two concurrent jobs per replica and 30 starts per account per Redis minute window. The total job deadline is eight seconds. Busy replicas and unavailable redaction leave the card absent. A repeated anchor delivery does not retry a dropped job.
- Enable cards only on a shadow deployment with Redis and a working anonymizer. Anonymizer responses that report a fallback or omit confirmation cannot reach the model or the card store. The worker checks anonymization before applying the existing display secret scrub to the sanitized text. Configure agent-guard's enrichment model to isolate async calls from the core model. Watch `intent_card_submission` in `drift_event` and `drift_intent_card_completed` outcomes for gaps.
- The shadow gate shares the 12 ms budget with the trace write. Intake logs `intent_gate_decision`, `intent_gate_reason`, and `intent_card_status` when it runs. Gate decisions have no effect on existing validation.
- Enable the real-time judge with `INTENT_DRIFT_REALTIME_JUDGE=true` alongside shadow mode and intent cards. Disable the flag to stop new judge calls. Older builds ignore it. The existing agent-guard endpoint is selected by `SCANNER_API_URL` or the usual scanner default. It uses the configured core model, which may share capacity with existing checks.
- The judge has an 800 ms deadline from guardrails intake, two in-flight jobs per replica and 60 admitted jobs per verified account per Redis minute window. It has no queue, retries, or persisted verdict. `realtime_judge_submission` records skipped attempts. Count `drift_realtime_judge_started` and `drift_realtime_judge_completed` by account, outcome and connector. Compare submission gaps, timeouts, rate limits and duration with the observed proposal count.
- Some endpoint envelopes omit correlation IDs. Gemini model callbacks can repeat during a user turn. They cannot establish a new anchor from model input alone.

## Open work

- Extend shadow delivery to ingestion-only legacy hook paths that do not use the shared envelope. Add Claude inference and Compliance API adapters.
- Add trusted tool scope and operation metadata, the end-of-trace async judge, and policy configuration. Verify Redis latency and contention under representative hook traffic.
- Validate the latency and quality budgets against the configured model deployment before enforcement.
