# Datadog LLM Observability trace import (Argus connector)

Imports finished traces from Datadog LLM Observability into Argus (Agentic Security). It is modelled on the
New Relic import (`NewRelicSpanImport`) but publishes through `/api/http-proxy` with guardrails on, instead
of `/api/ingestData`.

## Data flow

```
Argus > Connectors > Datadog (DataDogConnector.jsx)
  -> api/initiateAIAgentConnectorImport (AIAgentConnectorImportAction.applyDatadogConfig)
       checks the keys with a 1-span search, then inserts a RECURRING AccountJob
       (jobType AI_AGENT_CONNECTOR, subType DATADOG, every 300s, cursor = now)
  -> account-job-executor: AIAgentConnectorExecutor -> DatadogSpanImport.run()
       DatadogLlmObsClient.search  (libs/utils, POST /api/v2/llm-obs/v1/spans/events/search)
       DatadogTraceRecord.build    (one record per trace, envelope key "datadogTrace")
       HttpProxyPublisher          (POST <ingestion>/api/http-proxy?guardrails=true&response_guardrails=true
                                    &ingest_data=true&akto_connector=datadog)
  -> data-ingestion-service: DatadogVerdictView narrows what guardrails judge, Gateway runs request and
     response guardrails, records the verdict, publishes to Kafka (tag mode=observe)
  -> mini-runtime: HttpCallParser.storeImportedTrace -> DatadogTraceParser -> cyborg upsertNewRelicTrace
     (the name is historical; cyborg must accept `datadog-` trace ids, which older builds reject with a 422)
     -> traces, spans, service graph, agent query records
```

The mini-runtime half lives in the `akto-mini-services` repo on `feature/mini-runtime-release`
(`libs/utils/.../tracing/datadog/DatadogTraceParser.java`, `tracing/ImportedTraceSources.java`,
`apps/mini-runtime/.../hybrid_parsers/HttpCallParser.java`). The rest is on master.

## How a trace is picked up

- A trace is imported once, when its **root span** (`parent_id` empty or `undefined`) starts inside a window
  that is at least `LAG_MS` (10 min) old. The root ends last, so its children are there by then.
- A run works for at most `RUN_BUDGET_NS` (240 s); the executor then waits the job's `recurringIntervalSeconds`
  (the job config, not the code, sets how soon the next run starts: keep it short while there is a backlog).
  The ingestion service must tolerate `DATADOG_PARALLELISM` (default 4, 1-8; set 1 to turn parallelism off without a
  deploy) traces published at once.
- Windows are `WINDOW_MS` (5 min) wide, at most `MAX_WINDOWS_PER_RUN` per run. A window with more than
  `MAX_TRACES_PER_WINDOW` traces, or more than `MAX_DISCOVERY_PAGES` pages of spans, is halved and retried.
- For each root the whole trace is fetched by `trace_id` (spans of other traces are dropped client-side). The
  traces of a window are fetched and published in parallel, but their results are applied strictly in order, so the
  checkpoint below behaves as if they were sent one by one.
- Roots of a window are published oldest first (start, then trace id). After each published trace the job
  saves `DATADOG_CURSOR_MS` = that root's start and `DATADOG_DONE_TRACE_IDS` = ids already published at that exact
  millisecond, so a run that dies mid-window (429/5xx, crash) resumes after them. When the window is done the
  cursor is the window end and the ids are cleared. Checkpointing stops at the first failed trace of a window, so
  that trace is retried and counted again. A failed checkpoint save (`CyborgApiClient.updateJob` swallows errors)
  only means those traces are re-sent; trace and span ids are deterministic, so storage upserts.
- Old executors ignore `DATADOG_DONE_TRACE_IDS` and treat a mid-window cursor as a plain cursor; at worst the
  traces at that exact millisecond are re-sent.
- **New data only.** There is no backfill: the dashboard seeds the cursor with "now".
- **Lag.** Every finished run logs `lagMs`: how far the cursor is behind now (about `LAG_MS` when caught up). A
  `lagMs` that keeps growing means arrivals exceed the import rate (raise the interval/parallelism).

## Decisions and why

- **http-proxy, not ingestData.** `/api/ingestData` forces observe mode and never runs guardrails.
- **`datadog` is in `OBSERVE_MODE_CONNECTORS`.** Without it the tag becomes `inline`; imported (past) traces
  must never be blockable.
- **Guardrails judge the prompt and final answer only** (`DatadogVerdictView`). The full trace stays in the
  ingested payload. Without this the agent's own system prompts trip every policy.
- **Span fields are read from the top level or `meta`.** Datadog's docs show `span_kind`, `input`, `output`,
  `model_name` and `metrics` in both places, so `DatadogTraceRecord.hoistMeta` copies them up (top level wins).
  Without it a trace that only has them under `meta` would import every span as an unknown kind. Real OTLP-sourced
  spans returned by the search API had them at the top level, so the copy-up is a safety net.
- **Sessions group on Datadog's session id, else the Agent Registry thread.** `DatadogTraceRecord.sessionId` takes
  `session_id` (field or `session_id:` tag, root first), else a UUID `agent_registry_thread_id` found in a span, capped
  at the 200 characters cyborg accepts. The runtime parser makes it every span's `sessionIdentifier`; a trace with
  neither is its own session. The `thread_id` tag is not used: it is different on every trace.
- **Prompts are stored as chat messages** (`DatadogMessages` and `DatadogTraceParser` in akto-mini-services), because
  the dashboard only picks the user's text out of a `messages` list. A structured record shows its text field
  (`UserQuery`, `body`, `content`, `order_prompt_data.content`, ...) and keeps the record under `raw`; one without
  such a field shows as is. A root with no input takes the first prompt below it (`promptFromSpanId`).
  When the last user message is data or a context line, `displayPrompt` names the instruction before it and the
  dashboard's `parsePromptText` shows that; the messages keep their order and roles.
- **Executor fixes the time units.** Spans carry `startMs`/`durationMs`; the runtime never guesses.
  `DatadogTraceRecord.toEpochMillis` picks ns/us/ms/s by magnitude because Datadog's docs disagree on `start_ns`.
- **Per-trace failures do not block the cursor** (a poison trace would stall the import forever). They are
  counted, logged with the trace id, and the run ends as FAILED so the connector page shows the error. A fetch or
  publish that times out (OkHttp reports `InterruptedIOException: timeout`) is tried `MAX_TRACE_ATTEMPTS` times and then
  counted as failed like any other; before this a timeout aborted the whole run and the same trace could block it.
- **A trace too big for the ingest path is shrunk, not dropped.** `DatadogTraceRecord.build` retries with every text
  field cut to 16k, 4k, 1k, then 250 characters (ids, times, session id and structure are kept) and logs
  `Datadog trace shrunk to fit`. Only a trace that still exceeds `MAX_PAYLOAD_BYTES` at 250 characters is refused.
- **Service id and display name are the ML app, as is.** `DatadogTraceRecord.build` uses the root span's `ml_app`,
  else its `name`, else `datadog-agent`, for the host (`<value>.dd-<account>.<site>`), the `agent`/`bot-name` tags and
  `agentName`. Nothing is slugged or cut. Stored trace ids keep their old seed (ml app + root span name), so
  re-importing a trace updates its docs in place. Two services with the same ML app are one asset.
- **Retryable** = Datadog 429/5xx and ingestion 429/5xx (`RetryableJobException`, rescheduled in 5 minutes by
  `AccountJobExecutor`, which has no attempt cap). A bad key (401/403) fails the job, no retry loop on one trace.
- **Auth** is `DD-API-KEY` + `DD-APPLICATION-KEY`, as the old Datadog client used.
- **Datadog site is an allow-list** (`DatadogLlmObsClient.SITES`); it is the only caller-supplied part of the URL.
- **One job per account.** The action refuses a second Datadog job; change keys by removing and re-adding.
- **No feature flag.** The connector is always listed. The routes are protected by `roleAccessInterceptor`
  (INTEGRATIONS). Deploy the data ingestion service and mini-runtime that know source `DATADOG` before the dashboard.
- The old `saveDataDogConfigs` route now refuses. Jobs and `DataDogConfig` saved earlier keep running.

## Gotchas

- Old customer mini-runtimes do not know `source=DATADOG`: they treat the record as ordinary traffic and create
  a junk collection holding the trace JSON. Deploy order is data-ingestion-service, mini-runtime, then enable the flag.
- `CyborgApiClient.updateJob` swallows failures, so a failed checkpoint save re-sends the traces since the last
  saved one (idempotent storage, but guardrails run again and may raise duplicate threat events).
- http-proxy does not pass `skipThreat`, so a violating trace raises a threat event even in observe mode.
- Guardrails fail open after the guardrails client timeout; the stored verdict then looks clean. Shared
  behaviour, not specific to this connector.
- Job config holds the API key, application key and job JWT in plain text, like every connector. They are listed
  as private in `AIAgentConnectorConfigMap`, so Job Info never shows them. Never log them.
- A trace whose root span never reaches Datadog, or arrives later than `LAG_MS`, is not imported.
- Datadog rate limits and the maximum time window are not documented anywhere we found; the per-run request cap
  (`MAX_REQUESTS`) is the only guard.

## Observability

Each run logs `Datadog import started|finished|failed: accountId=… jobId=… windows= traces= published= failed=
malformedEvents= requests= durationMs=`. A skipped trace logs `Datadog trace skipped: … traceId= reason=`.
Broken in prod looks like: the connector page shows "Last run failed", or `published=0` while `traces>0`, or
`failed>0`. A healthy idle account shows `traces=0`, which is also what a wrong ML app filter looks like.

## Tests

`DatadogTraceRecordTest`, `DatadogSpanImportTest` (account-job-executor), `DatadogLlmObsClientTest` (libs/utils),
`DatadogVerdictViewTest` and `HttpProxyActionDatadogModeTest` (data-ingestion-service),
`AIAgentConnectorImportActionTest` (dashboard). Each guard was mutation-checked once.

## Trying it without a real agent

Claude Code's own OTel traces use mostly custom `claude_code.*` attributes, so whether Datadog turns its tool
spans into LLM Observability spans has to be checked with a real export. Synthetic traces need the OTel GenAI
conventions (`gen_ai.operation.name` = `invoke_agent`, `chat`, `execute_tool`) and the headers `dd-api-key`,
`dd-otlp-source=llmobs`, `DD-LLMObs-Enabled=true`.

## Open work

- MCP and skill discovery from tool spans (as `ai-agent-framework-shield/pkg/claude` does for Claude sessions) is
  not built: the tool names a customer's instrumentation produces are unknown until a real trace arrives.

- Unverified against a real Datadog account: auth headers, the `start_ns` unit, `from`/`to` as epoch-millis
  strings, cursor paging, `ml_app` and `trace_id` filters, rate limits. First run on a real account should be
  watched via the log line above.
- The user-facing page is `akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/datadog.md`
  (Documentation repo, `agentic_security` branch). Its claims about the application key's permission are not verified.
- Argus treats NEW_RELIC and DATADOG alike through `AgenticAssetGrouping.isImportedTraceSource` (Java) and
  `TRACE_IMPORT_SOURCES` in `AgenticAssetFlyout.jsx`; a third trace-importing connector must be added to both.
- ArgusDiscoveryService.PLATFORM_NAMES has no entry for NEW_RELIC or DATADOG, so the platform chart shows the raw source.
