# Rogue-agent intent drift

## Purpose

Correlate an agent's observed tool actions with the user message that started the trace.

## Data flow

`event.go` defines the transient event model and the compact tool action record.
`reduce.go` projects tool calls and outcomes into bounded facts.
`endpoint_hook.go` normalizes endpoint prompt, tool, and stop events from the
forwarded validation envelope. It reads the existing `tag` JSON
(`ai-agent`, `mcp-client`, and `hook`) and legacy hook markers. With
`INTENT_DRIFT_MODE=shadow`, the validation handler emits `drift_event`
entries with bounded categories and intake status.

`POST /api/drift/observe` accepts copies of ingestion-only endpoint envelopes.
It requires the JWT account identity from the guardrails authentication middleware.
The receiver logs intake status and acknowledges the observation independently
of the policy validation routes.

## Decisions

- The source prompt ID identifies the user turn. The existing Akto message ID is kept separately because some connectors use it for a generation inside a turn. The source tool-use ID joins proposals and outcomes. Trace storage must scope IDs to the authenticated account, connector, and session.
- Prompt, compaction, and stop events represent trace boundaries or lifecycle changes. Compaction preserves the active user turn.
- The reducer emits path classes and outcome categories. Raw prompts, arguments, and results belong to the transient event.

## Gotchas

- Missing or oversized result data produces an unknown outcome. MCP action records retain the protocol, tool and available server identity, and credential-path signals. Their operation stays unknown until a trusted classifier understands their effects.
- A failure's denial category is a text-derived signal. It requires corroborating trace evidence before a policy decision.
- Absent optional correlation fields and empty fields carry the same meaning. A missing event time stays unavailable.
- Only the request pass observes prompt and tool proposal events. Only the response pass observes tool result and stop events. Some hook deployments send events to ingestion without validation.
- Logs contain intake status and action categories. Use the source and kind to count events, and status to count unavailable or rejected inputs.
- Deploy the observation reader before enabling a sender. Set `AKTO_GR_AUTHENTICATE=true` and configure `RSA_PUBLIC_KEY` for the receiver. Set `INTENT_DRIFT_MODE=off` to disable shadow observation.
- Some endpoint envelopes omit correlation IDs. Gemini model callbacks can repeat during a user turn. They cannot establish a new anchor from model input alone.

## Open work

- Wire the gateway sender for ingestion-only lifecycle events. Add Claude inference and Compliance API adapters.
- Trace storage, judges, and policy configuration.
- Validate the latency and quality budgets against the configured model deployment before enforcement.
