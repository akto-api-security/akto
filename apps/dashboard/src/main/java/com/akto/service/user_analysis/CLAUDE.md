# Trace summaries, user summaries and Recent activity

## Purpose

`UserAnalysisCron` already classifies agent query spans into topics. This feature adds, on top of that:

- an LLM **title + summary per trace**, shown in the SessionFlyout Traces table and the trace detail;
- **per-app user summaries** that cite the traces they are based on (PeopleFlyout, Overview tab);
- a **Recent activity** tab in PeopleFlyout: a timestamped, day-grouped history of conversations.

Clicking a cited trace or an activity item opens `SessionFlyout` over `PeopleFlyout`, on that trace.

## Data flow

```mermaid
flowchart LR
  ES[(ES agent query index)] -->|scrollQueryData| CRON[UserAnalysisCron]
  CRON --> TSS[TraceSummaryStage] -->|bulk upsert by traceId| TSM[(trace_summaries)]
  TSS --> USS[UserSummaryStage] -->|upsertAggregates + summaryRefs| UAD[(user_analysis_data)]
  ES -->|fetchMessages| ACT[LLMObservabilityAction]
  TSM -->|join, $in on _id| ACT
  UAD -->|fetchUserSummaries| PF[PeopleFlyout]
  TSM -->|fetchUserActivity| PF
```

## Decisions

- **Storage:** a per-account `trace_summaries` collection, `_id = traceId`. The ingestion-owned ES index is never written to, and ADX works unchanged.
- **Retention:** 90 days, through a TTL index on `expiresAt`, which must be a BSON Date (a long epoch never expires).
- **Read path:** `fetchLLMMessages` joins summaries in on the server with one indexed `$in` on `_id` (`TraceSummaryService.attach`). A failed join marks the rows `unavailable`; the request still succeeds. `fetchLLMTraceDetail` is not joined: the trace view takes the summary from the row it was opened from.
- **APIs:** `api/fetchUserSummaries` (per-app summaries, `AI_AGENTS` read, not gated on the feature so the legacy summary still shows) and `api/fetchUserActivity` (`LOGS` read plus the `AGENT_TRAFFIC_LOGS` usage interceptor, `@Audit`, 30-day window, page of at most 50, opaque cursor). A read failure is a 422, never an empty page.
- **User summary:** optional `summaryRefs` (newest 20) and `summaryUpdatedAt` on `UserAnalysisData`, written by one atomic `$push $each $sort $slice` inside `upsertAggregates`.
- **Rollup:** one LLM call per (app, device) pair with new activity. The model cites trace labels `R1..Rn`; the server maps labels to ids and drops unknown labels.
- **Authz:** prompt-derived text (title, summary) is admin-only, like `searchPrompts`. Non-admins get time, app, topics and ids.
- **Kill switch:** the cron stages run only when `AGENT_TRAFFIC_LOGS` access is granted for the account. The UI gate mirrors the Traces nav item and is cosmetic.
- **Budget:** per account per tick, at most 200 traces, 50 rollup pairs and a 3-minute wall budget. Work that does not fit is counted and refreshed on the next activity.

## Gotchas

- Spans without a `traceId` never get a summary.
- **Person matching:** the People list names a hook-only person by a display name or handle, while traffic (and so `trace_summaries` and `user_analysis_data`) carries the email. `fetchUserSummaries` and `fetchUserActivity` first resolve the People username to the traffic usernames it stands for (`TrafficUserNames`): same key as `AtlasPeopleService.personKey` (before "@", lower-cased, letters and digits only), over the distinct `user_analysis_data.userName` values (index-only; one read per request, no cache; a failed read is an API error, not "no match"). If two different traffic users share a key, only names equal to the caller's own (ignoring case) are used, so one person never sees another's activity. At most 10 variants. `trace_summaries` is then read with `userNameLower $in`.
- Refs are deduplicated by traceId when written (an older ref of the same trace is pulled before the push, in a second, idempotent update) and again when read. They are the newest cited traces, not necessarily the ones the current summary text cites.
- `getFeatureAccessSaas` returns no access on non-metered deployments.
- Failed summaries are not retried: records are already marked `topicProcessed` by the topic pass.
- The legacy one-line `aiSummary` keeps its old visibility, and the rollup is written into the same field, so the rollup text has that visibility too. Only the cited traces' titles and summaries are admin-only.
- With the kill switch on, only the cited rollup may replace `aiSummary`; the per-record classifier sentence is ignored.
- A trace is skipped without an LLM call when its stored summary already covers its latest span.
- If the stored summaries cannot be read, the trace stage skips all work (counted as `skippedPriorLookup`): a summary of only this tick's turns would replace a fuller one.
- Only records classified this tick are summarised; an unclassified record comes back next tick and is summarised then.
- Only traces whose write landed are handed to the user rollup (`WriteOutcome.notWrittenIds`).
- `/api/getUserAnalysis` excludes `summaryRefs`; prompt-derived ref text is released only by `fetchUserSummaries`, to admins.
- Prompt text from traffic is collapsed to one line per turn, so a payload cannot forge another trace's block in a batched call.
- **Indexes:** `DaoInit.createIndices` does not run for every account in every deployment, so the cron calls `TraceSummaryDao.ensureIndexesAsync` when summaries are enabled (`AsyncIndexEnsurer`). It returns at once and builds the TTL and timeline indexes on one shared background thread. A failure is logged with the account id and retried no sooner than 5 minutes later; a full queue is retried on the next call. It is idempotent, so two pods racing is safe. Only the cron triggers it. The `user_analysis_data` indexes pre-date this feature and are not covered.
- **Guardrail flag:** `trace_summaries.guardrailViolated` and `guardrailPolicies` come from the gateway's `guardrailViolated` on any fetched span, tool spans included (`GuardrailFlags`, `TraceSummaryDao.markGuardrail`). It is written apart from the summary, after the summary stages, only when the kill switch is on, so a trace whose summary failed or is stale is still flagged. It is only ever set, never cleared. A span with no verdict was not evaluated, which is not clean, and is never flagged. A flagged trace with no summary has a row with no title or summary; readers treat it as having no summary, and a later summary of any point fills it. Rows from before the field read as not flagged. The UI shows only the hit ("Guardrail hit"), never a "clean" label.

## Open work

- Backfill of past traces: out of scope here; to be run once per customer later.
- Filtering token-less spans out of the ES scroll, which needs measured volumes first.
- Person matching covers the two new APIs only. Legacy `fetchUserAnalysis` (DeviceFlyout) still looks up by exact username. A traffic user with no `user_analysis_data` row cannot be resolved, and a People user with no traffic resolves to nothing.
- The guardrail tag shows in Recent activity only, not in the SessionFlyout Traces table.
- Argus (agentic) traces in the activity view.
- A per-session LLM title (today the newest trace's title is used).
