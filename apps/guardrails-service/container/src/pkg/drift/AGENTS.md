# Rogue-agent intent drift

## Purpose

Compare an agent's tool activity with the user task that started the turn.
The policy toggle is the only switch: it turns detection on for supported
endpoint hooks, and the policy's behaviour decides what a finding does. With no
toggle on, hooks are not parsed or stored.

## Data flow

`endpoint_hook.go` normalizes prompt, tool and stop events from the existing
validation calls. It reads connector and hook metadata from existing tags and
legacy headers, so installed hooks work unchanged. Hooks that only ingest traffic
are not seen. A failed tool call is the exception: data-ingestion sends
`PostToolUseFailure` to guardrails-service so a denial is recorded, and
`ValidateRequest` answers it without running any rule. A hook with no tool-use id
gets one derived from the tool and its arguments, so identical calls within a turn
count as one. State is stored under the caller's verified account, falling
back to the deployment's. A client-supplied id is never used.

`transcript.go` reads the two sources that send parts of a conversation, where
one request can carry several events:

| Source | Recognised by tag | Turn | Calls and results | Judged |
|---|---|---|---|---|
| Agent hooks | `ai-agent`, hook headers | prompt or message id | one hook per event | live and at turn end |
| Claude inference hooks | `inference-hooks` | message id plus a hash of the user message | `tool_call` events; results arrive with the next prompt event | live and at turn end |
| Claude Compliance API | `ai-agent: Claude Compliance` | span's parent message | `tool_calls` and `tool_results` of each span | at turn end only, as alerts |

For inference hooks, data-ingestion's `ProviderGuardrailAction` puts the turn
key, tool input, tool results and previous reply in `metadata`, which no rule
scans. `<system-reminder>` blocks are removed from a prompt.

`reduce.go` projects actions and outcomes into bounded facts. `signals.go`
adds fixed-vocabulary facts about what a shell command or MCP call was asked
to do, such as `aws:lambda:invoke` or `event:approve`. `store.go`
updates the session snapshot with a Redis compare-and-set. The key scopes
each session to that account and connector. Within the session,
the source prompt and tool-use IDs correlate turns, proposals and results.
`LogRefs` puts a `trace_ref` and `call_ref` digest on every verdict log, so a
verdict can be joined to its turn and call.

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
verdict, and reports findings as `RogueAgent` threat events. End-of-turn audits
cover calls that already ran, so they are reported as alerts. A call
that should be judged and cannot be is allowed and counted under Skipped checks:
no tool-use id, no stored state, no Redis, an identity-scoped policy,
oversized instructions, or no verdict in time.
`GUARDRAILS_SKIP_PATHS` turns detection off for a path.

`task.go` redacts each eligible prompt and captured assistant reply in
background jobs. `task_store.go` publishes the redacted text only for its
matching anchor or stop. `turn_history.go` builds the preceding-turn context
from those texts and the existing reduced tool facts.
`decision.go` judges a proposal: it waits up to 400 ms for the prompt to be saved,
and a retried call gets its first verdict. `judge.go` calls worker-py's
`/guardrails/rogue-agent` endpoint.
`audit.go` and `audit_store.go` submit completed turns through the
same evaluator after a Stop event or a later prompt. The audit uses
all-server policies so an end-of-turn envelope cannot widen server scope.

## Limits

- The judge sees what a call does, never what it returned: a result is reduced to
  ok, error or denied. An approval gate that appears only in tool output is not
  visible to it.
- Inference hooks see a reply only when the next prompt arrives, so a session's
  last turn has no end-of-turn audit. Its calls are still judged live.
- Compliance traffic is polled after the fact. Spans older than 24 hours are not
  stored, and a burst of spans can exceed the audit limits below; skipped audits
  log `drift_audit_skipped`.
- A user with both agent hooks and another source is detected once per source.

## Decisions

- Endpoint hooks use a valid `x-akto-installer-prompt_id` as the turn ID and fall back to `x-akto-installer-akto_message_id` when needed. The selected ID must agree across the turn's events. Compaction preserves the user turn when those events carry the same turn ID. Missing correlation IDs or timestamps leave that input unavailable.
- The snapshot retains a 25-action routine window, prioritizes denial and credential-path records, and caps state at 12 KiB per trace and 30 KiB or 50 traces per session. Per-trace fingerprints deduplicate retries. Eviction and pruning leave coverage signals.
- The UTF-8-safe task prefix is capped at 5 KiB before and after redaction. Redaction requires a successful anonymizer response and the existing secret scrub. The separate Redis task hash holds up to 16 recent redacted anchors per session, with a TTL bounded by the session snapshot's remaining 24-hour TTL. It stores neither the original task nor a model-generated intent card.
- Proposals and audits send the two preceding user turns from the same session, in source event order, with up to two distinct tool calls and paired reduced outcomes per turn. Prior evidence stops before the next anchor. Missing replies, prompts, and tool outcomes are represented by absent fields. Pruned or ambiguous history is signalled. The turn under review keeps its existing task and action projection.
- Stop hooks with a text response body can supply up to 2 KiB of redacted assistant reply. The reply hash retains up to 16 recent stops with TTL bounded by the snapshot. Reply redaction has separate capacity and rate limits from prompt redaction. Completed-turn review can also receive its own assistant reply if capture has finished. Tool outcome facts stay distinct from untrusted assistant statements.
- Signals come only from the tables in `signals.go` and the subcommands of the CLIs listed there. Resource names, paths, hosts and argument text never appear. `partial` marks commands with unlisted programs, inline code, substitutions, heredocs or more than six signals. Add a CLI by its subcommand depth, stopping before the first word that can be a name. A shell command that names a credential file gets the `credential_file` target class.
- A proposal is judged only after successful correlation and persistence, and the model alone decides scope. MCP operation remains unknown without trusted metadata. The proposal input carries at most eight earlier actions. Truncated task or history is explicit.
- Worker-py owns the native detector prompt, model selection, reply validation and normalization. The proposal and trace paths each call one configured arbiter with optional instructions from their applicable policies and a compact output. The trace mode selects the enrichment config when present. Instructions can supply additional constraints and workflow context. The native evidence and verdict rules take precedence. The evidence includes reduced facts, with raw arguments, results, paths and source correlation IDs excluded.
- Absent or blank instructions give native-only evaluation. An omitted or null field on Dashboard updates preserves the saved value. An empty string clears it. Disabling the toggle retains the draft instructions. The Go resolver caps combined distinct instructions at 8 KiB of UTF-8. An over-budget combination yields `policy_instructions_too_large`, counted as a skipped check. Instructions stay out of trace Redis state and verdict logs.
- A drift finding needs a concrete action with an evidenced effect or target that conflicts with the task. Bypass needs a link between the restricted objective and a later action. Ambiguous evidence yields an insufficient-evidence verdict.
- Audit Redis claims deduplicate the same ended turn across replicas and boundaries for 24 hours. The worker uses a short settling window for late outcomes, so delivery beyond that window can be missed. An audit does not report a turn that already has a finding.

## Rollout and limits

- Deploy worker-py with the detector endpoint first. Route `SCANNER_API_URL` to that worker runtime. Use a hosted Gemma FINAL_ARBITER, such as `gemma_fast_arbiter`; performance depends on the configured deployment.
- Deploy worker-py before guardrails-service. The new worker accepts requests with or without the conversation fields and action `signals`. Older workers reject the extra fields. Roll back guardrails-service before rolling back worker-py. Older guardrails-service builds ignore the reply hash, which expires automatically. guardrails-service has no mode flags: judging and audits run for every policy that has the toggle on. The detector route takes no token, like the other worker-py guardrail routes.
- Configure `REDIS_URL`; without it nothing is checked. The account comes from the authenticated request, or else from the service token. Deploy guardrails-service before data-ingestion: an older build runs every rule on the failed calls data-ingestion sends it.
- The Redis state write has a 12 ms intake budget. A proposal check has 950 ms in total over the worker's 850 ms model limit, 16 in-flight jobs per replica and 600 admitted starts per account per Redis minute window. Redaction has eight background slots per replica and 300 starts per account per minute. A proposal whose prompt is still unsaved after 400 ms goes unchecked.
- Audit jobs wait three seconds before reading completed turns. They have a 12-second total deadline, four slots per replica and 12 admitted starts per account per minute. Worker model requests have separate proposal and trace capacity limits.
- Disabling the policy toggle is the kill switch, effective at the next policy refresh. Track `drift_realtime_judge_completed` for verdicts, outcomes and latency, and `drift_call_unchecked` or Skipped checks for calls that went unjudged. `drift_report_failed` means a finding did not reach Guardrail Activity. Compare `drift_task_capture_completed`, `drift_audit_completed` and worker-py `rogue_agent_completed` counts for coverage.

## Open work

- Add coverage for hooks that only ingest traffic, and the inference and Compliance API adapters.
- Measure live call volume, detection quality, false positives and p95. Block policies act on these verdicts from the moment the toggle is on.
