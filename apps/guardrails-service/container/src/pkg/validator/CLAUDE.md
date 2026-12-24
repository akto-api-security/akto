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
The validator only logs these. Nothing records them yet, so the store below is empty until a sender exists.

Store (`apps/threat-detection-backend`, collection `guardrail_skipped_checks`, `GuardrailSkippedCheckService`):
- `POST /api/threat_detection/record_skipped_checks` takes hourly running totals per sender and keeps the highest, so
  a resend changes nothing. An empty batch only updates the last-report time. Rows expire after 90 days.
- `POST /api/dashboard/get_guardrail_skipped_checks` returns counts per policy, rule and reason, plus the last-report
  time (0 means no sender has ever reported). Rows have no host, so host-scoped reads are refused.

`ValidationResult.Incomplete` marks some of these allows, but it is not a reliable "everything ran" signal:
- It is not set when a password, LLM-validated PII or custom LLM rule fails.
- It is not set when the scanner answers 200 with `details.error` or `cascade_skipped`.
- Detached alert policies never report it to the caller.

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
- Record skipped checks with policy and reason, and show them in the dashboard.
