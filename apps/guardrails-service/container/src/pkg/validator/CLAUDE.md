# Guardrail validation: skipped checks and exceptions

## Purpose
How this package behaves when a check can't run, and where policy exceptions apply. Rule execution itself lives in the
`akto-gateway` repo (`mcp-endpoint-shield/mcp`), pinned in `apps/guardrails-service/container/src/go.mod`.

## Data flow
- Live: `/api/validate/request` and `/api/validate/response` -> `ValidateRequest` / `ValidateResponse`.
- Batch: `/api/ingestData` and the Kafka consumer -> `ValidateBatch`.
- Policies with `behaviour=alert` run detached from the answer, unless `ValidationContext.InlineAlerts` is set.

## Skipped checks (fail open)
A check that can't run allows the request. Causes: scanner error, latency breaker, in-flight cap, deadline, LLM error.
With `GUARDRAILS_SKIP_REPORTING_ENABLED=true` (off by default), the gateway library records each one and
`pkg/skipreport` sends hourly running totals to the threat backend every minute, with an empty send when there are
none. It posts directly, not through the threat Kafka topic. Counts not yet sent are lost when the process stops, and
those unsent for 3 hours are dropped. Unset, checks are only logged.

Store (`apps/threat-detection-backend`, collection `guardrail_skipped_checks`, `GuardrailSkippedCheckService`):
- `POST /api/threat_detection/record_skipped_checks` takes hourly running totals per sender and keeps the highest, so
  a resend changes nothing. An empty batch only updates the last-report time. Rows expire after 90 days.
- `POST /api/dashboard/get_guardrail_skipped_checks` returns counts per policy, rule and reason, plus the last-report
  time (0 means no sender has ever reported). Rows have no host, so host-scoped reads are refused.

Dashboard: a "Skipped checks" tab (`apps/dashboard/web/polaris_web/web/src/apps/dashboard/pages/guardrails/components/SkippedChecksTable.jsx`)
on the Violations and Guardrail Activity pages, read through `GuardrailOverviewAction.fetchGuardrailSkippedChecks`.
It needs the `GUARDRAIL_SKIPPED_CHECKS` account feature, checked in the action and the UI. Argus users limited to
specific collections are told it is unavailable. The old layout of the Violations page has no tab.

`ValidationResult.Incomplete` marks allows on which a check did not run. With reporting off it is not set when a
password, LLM-validated PII, custom LLM or custom URL rule fails, or when the scanner answers 200 with `details.error`
or `cascade_skipped`. Detached alert policies never report it to the caller, but their skips are still recorded.

## Exceptions (ignore phrases)
- Applied by `ValidateRequest`, `ValidateResponse` and `ValidateRequestWithPolicy`. **Not applied by `ValidateBatch`.**
- One policy's phrase is removed from the text every policy on that request sees.
- Payloads are usually JSON, where a newline is the two characters `\n`. A regex that needs a real newline won't match.

## Decisions
- Failing open is deliberate: a scanner outage must not stop customer traffic.
- Shell tool calls skip only the prompt-injection rule (`skip_prompt_injection.go`). Copy that shape for any new
  single-rule skip. `GUARDRAILS_SKIP_PATHS` turns off every rule for a path.

## Open work
- Apply exceptions in `ValidateBatch`.
