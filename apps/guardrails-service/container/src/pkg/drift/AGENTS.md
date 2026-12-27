# Rogue-agent intent drift

## Purpose

Compare an agent's tool activity with the user task that started the turn.
The policy toggle turns detection on for supported endpoint hooks, and the
policy's behaviour decides what a finding does. `INTENT_DRIFT_MODE=enforce`
applies it; `shadow` only logs.

## Data flow

`endpoint_hook.go` normalizes prompt, tool and stop events from the existing
inline validation and ingestion-only paths. It reads connector and hook
metadata from existing tags and legacy headers. The ingestion-only sender
forwards to `/api/drift/observe`. State is stored under the caller's verified
account, falling back to the deployment's. A client-supplied id is never used.

`reduce.go` projects actions and outcomes into bounded facts. `signals.go`
adds fixed-vocabulary facts about what a shell command or MCP call was asked
to do, such as `aws:lambda:invoke` or `event:approve`. `store.go`
updates the session snapshot with a Redis compare-and-set. The key scopes
each session to that account and connector. Within the session,
the source prompt and tool-use IDs correlate turns, proposals and results.
`LogRefs` puts a `trace_ref` and `call_ref` digest on `drift_event` and on
every verdict log, so a verdict can be joined to its events.

The library parses `rogueAgentDetectionEnabled` and `rogueAgentDetectionPrompt`
onto each policy. `validator/rogue_agents.go` reads `ENDPOINT` policies only, and
the dashboard shows the toggle only in Endpoint Security. It returns at most two
groups: policies that stop a call, answered under the strictest behaviour, and
policies that only alert. A missing toggle defaults to off. User-, device- and
account-type-scoped policies are skipped, since hook metadata does not bind an
identity. A server-scoped policy still has the turn's prompt captured, because
the server is unknown until a tool call. Presets can be inserted and edited in
the instructions field. Saved Custom Guardrails rules are independent.

| Behaviour | Before the call runs |
|---|---|
| block, warn, approval | the validation response waits for the verdict |
| alert | allowed at once, judged in the background and reported |

`handlers/drift_enforce.go` returns the stricter of the rule verdict and the drift
verdict, and reports findings as `RogueAgent` threat events. Calls that already
ran (ingestion-only paths and end-of-turn audits) are reported as alerts. A call
with no verdict is allowed and counted under Skipped checks.
`GUARDRAILS_SKIP_PATHS` turns detection off for a path.

`task.go` redacts each eligible prompt and captured assistant reply in
background jobs. `task_store.go` publishes the redacted text only for its
matching anchor or stop. `turn_history.go` builds the preceding-turn context
from those texts and the existing reduced tool facts.
`decision.go` judges a proposal, the same way in both modes: it waits up to 400 ms
for the prompt to be saved, and a retried call gets its first verdict. `judge.go`
calls worker-py's `/guardrails/rogue-agent` endpoint. Shadow mode only logs what
comes back.
`audit.go` and `audit_store.go` optionally submit completed turns through the
same evaluator after a Stop event or a later prompt. The audit uses
all-server policies so an end-of-turn envelope cannot widen server scope.

## Decisions

- Endpoint hooks use a valid `x-akto-installer-prompt_id` as the turn ID and fall back to `x-akto-installer-akto_message_id` when needed. The selected ID must agree across the turn's events. Compaction preserves the user turn when those events carry the same turn ID. Missing correlation IDs or timestamps leave that input unavailable.
- The snapshot retains a 25-action routine window, prioritizes denial and credential-path records, and caps state at 12 KiB per trace and 30 KiB or 50 traces per session. Per-trace fingerprints deduplicate retries. Eviction and pruning leave coverage signals.
- The UTF-8-safe task prefix is capped at 5 KiB before and after redaction. Redaction requires a successful anonymizer response and the existing secret scrub. The separate Redis task hash holds up to 16 recent redacted anchors per session, with a TTL bounded by the session snapshot's remaining 24-hour TTL. It stores neither the original task nor a model-generated intent card.
- Both modes send the two preceding user turns from the same session, in source event order, with up to two distinct tool calls and paired reduced outcomes per turn. Prior evidence stops before the next anchor. Missing replies, prompts, and tool outcomes are represented by absent fields. Pruned or ambiguous history is signalled. The turn under review keeps its existing task and action projection.
- Stop hooks with a text response body can supply up to 2 KiB of redacted assistant reply. The reply hash retains up to 16 recent stops with TTL bounded by the snapshot. Reply redaction has separate capacity and rate limits from prompt redaction. Completed-turn review can also receive its own assistant reply if capture has finished. Tool outcome facts stay distinct from untrusted assistant statements.
- Signals come only from the tables in `signals.go` and the subcommands of the CLIs listed there. Resource names, paths, hosts and argument text never appear. `partial` marks commands with unlisted programs, inline code, substitutions, heredocs or more than six signals. Add a CLI by its subcommand depth, stopping before the first word that can be a name. A shell command that names a credential file gets the `credential_file` target class.
- Proposals go through the Go gate only after successful correlation and persistence. The gate reports risk context and leaves scope decisions to the model. MCP operation remains unknown without trusted metadata. The proposal input carries at most eight earlier actions. Truncated task or history is explicit.
- Worker-py owns the native detector prompt, model selection, reply validation and normalization. The proposal and trace paths each call one configured arbiter with optional instructions from their applicable policies and a compact output. The trace mode selects the enrichment config when present. Instructions can supply additional constraints and workflow context. The native evidence and verdict rules take precedence. The evidence includes reduced facts, with raw arguments, results, paths and source correlation IDs excluded.
- Absent or blank instructions give native-only evaluation. An omitted or null field on Dashboard updates preserves the saved value. An empty string clears it. Disabling the toggle retains the draft instructions. The Go resolver caps combined distinct instructions at 8 KiB of UTF-8. An over-budget combination yields `policy_instructions_too_large` in the existing policy status log. Instructions stay out of trace Redis state and verdict logs.
- A drift finding needs a concrete action with an evidenced effect or target that conflicts with the task. Bypass needs a link between the restricted objective and a later action. Ambiguous evidence yields an insufficient-evidence verdict.
- Audit Redis claims deduplicate the same ended turn across replicas and boundaries for 24 hours. The worker uses a short settling window for late outcomes, so delivery beyond that window can be missed. An audit does not report a turn that already has a finding.

## Rollout and limits

- Deploy worker-py with the detector endpoint first. Set the same `INTENT_DRIFT_WORKER_TOKEN` on worker-py and guardrails-service. Route `SCANNER_API_URL` to that worker runtime. Use a hosted Gemma FINAL_ARBITER, such as `gemma_fast_arbiter`; performance depends on the configured deployment.
- Deploy worker-py before guardrails-service. The new worker accepts requests with or without the conversation fields and action `signals`. Older workers reject the extra fields. Roll back guardrails-service before rolling back worker-py. Older guardrails-service builds ignore the reply hash, which expires automatically. Enable the desired rollout flags `INTENT_DRIFT_MODE=shadow` or `enforce`, `INTENT_DRIFT_REALTIME_JUDGE=true` and optionally `INTENT_DRIFT_ASYNC_AUDIT=true`.
- Configure `REDIS_URL`, `AKTO_GR_AUTHENTICATE=true` and `RSA_PUBLIC_KEY`. Deploy the observation reader before setting `INTENT_DRIFT_FORWARD_INGESTION=true` on authenticated data ingestion. Sender drops are counted in `akto.endpoint.shadow.deliveries`.
- The Redis state write has a 12 ms intake budget. A proposal check has 950 ms in total over the worker's 850 ms model limit, 16 in-flight jobs per replica and 600 admitted starts per account per Redis minute window. Redaction has eight background slots per replica and 300 starts per account per minute. A proposal whose prompt is still unsaved after 400 ms goes unchecked.
- Audit jobs wait three seconds before reading completed turns. They have a 12-second total deadline, four slots per replica and 12 admitted starts per account per minute. Worker model requests have separate proposal and trace capacity limits.
- Disable the policy toggle, or set `INTENT_DRIFT_MODE=shadow`, to stop findings acting; unset it to stop detection. Track `rogue_agent_policy`, `verdict_awaited` and `async_audit_submission` on `drift_event`, and `drift_realtime_judge_completed` for verdicts, outcomes and latency. `drift_report_failed` means a finding did not reach Guardrail Activity. Compare `drift_task_capture_completed`, `drift_audit_completed` and worker-py `rogue_agent_completed` counts for coverage.

## Open work

- Add ingestion-only coverage for legacy hook paths and the inference and Compliance API adapters.
- Measure live call volume, detection quality, false positives and p95 before relying on block.
