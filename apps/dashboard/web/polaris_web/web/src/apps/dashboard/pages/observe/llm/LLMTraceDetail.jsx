import { useEffect, useMemo, useState } from "react";
import { Box, Divider, HorizontalStack, Icon, Scrollable, Spinner, Text, Tooltip, VerticalStack } from "@shopify/polaris";
import { LockMinor } from "@shopify/polaris-icons";
import DetailGrid from "../agentic/DetailGrid";
import SpanSection from "./LLMSpanSection";
import api from "./api";
import { enrichRow, traceSummaryState } from "./utils";
import { SUMMARY_STATE_TEXT } from "./LLMCellRenderers";
import { formatDurationMs, truncate, tokenTooltip } from "./constants";
import { TraceGuardrailEventsLink, withEventVerdicts } from "./GuardrailVerdict";
import { fetchTraceGuardrailEvents } from "../agentic/agenticObserveApi";
import { isEndpointSecurityCategory } from "../../../../main/labelHelper";

// Shared with the SpanSection list below the waterfall — a bar and its detail card for the
// same span must resolve to the same id so a bar click can scroll straight to it.
function spanSectionId(span, index) {
    return `span-detail-${span.spanId || index}`;
}

// ─── Trace summary ────────────────────────────────────────────────────────────
// The LLM title and summary arrive on the trace row the view was opened from. A trace opened
// without a row (no traceSummaryStatus) shows nothing rather than a misleading "no summary".

function TraceSummaryBlock({ trace }) {
    const state = traceSummaryState(trace);
    if (state.kind === "absent") return null;
    return (
        <VerticalStack gap="1">
            <Text variant="headingXs" color="subdued">Summary</Text>
            {state.kind === "ready" ? (
                <>
                    <Text variant="headingSm" as="p">{state.title}</Text>
                    <Text variant="bodyMd" as="p">{state.summary}</Text>
                </>
            ) : state.kind === "restricted" ? (
                <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                    <Icon source={LockMinor} color="subdued" />
                    <Text variant="bodySm" color="subdued">Only admins can see trace summaries.</Text>
                </HorizontalStack>
            ) : (
                <Text variant="bodySm" color="subdued">{SUMMARY_STATE_TEXT[state.kind]}</Text>
            )}
        </VerticalStack>
    );
}

// ─── Waterfall ────────────────────────────────────────────────────────────────

const WATERFALL_COLORS = { green: "#50B83C", yellow: "#EEC200", red: "#D72C0D" };

function spanBarColor(durationMs, totalDuration) {
    if (!totalDuration || !durationMs) return WATERFALL_COLORS.green;
    const pct = durationMs / totalDuration;
    if (pct < 0.2) return WATERFALL_COLORS.green;
    if (pct < 0.5) return WATERFALL_COLORS.yellow;
    return WATERFALL_COLORS.red;
}

function spanWaterfallLabel(span, index) {
    if (span.responsePayload) {
        try {
            const resp = JSON.parse(span.responsePayload);
            // OpenAI nests tool calls under choices[0].message; agent/MCP spans put them at the root.
            const toolCalls = resp.choices?.[0]?.message?.tool_calls || resp.tool_calls;
            if (toolCalls?.length) {
                const names = toolCalls.map(tc => tc.function?.name || tc.name).filter(Boolean);
                if (names.length) return names.join(", ");
            }
        } catch (_) {}
    }
    return span._promptText || `Span ${index + 1}`;
}

// Derives durationMs for each span when the field is absent: uses gap between
// consecutive span timestamps (same approach as the original TraceFlyout on master).
// The last span never has a "next" timestamp, so it gets the average of the others.
function resolveSpanDurations(spans) {
    const hasDurations = spans.some(s => (s.durationMs || 0) > 0);
    if (hasDurations) return spans;

    const times = spans.map(s => Number(s.timestamp) || 0);
    const validTimes = times.filter(Boolean);
    if (!validTimes.length) return spans;

    const resolved = spans.map((s, i) => {
        const t    = times[i] || validTimes[0];
        const next = times[i + 1] || 0;
        return { ...s, durationMs: next > t ? next - t : 0 };
    });

    // Last span has no successor → give it the average of all non-zero durations.
    const nonZero = resolved.slice(0, -1).map(s => s.durationMs).filter(d => d > 0);
    if (nonZero.length && resolved[resolved.length - 1].durationMs === 0) {
        const avg = Math.round(nonZero.reduce((a, b) => a + b, 0) / nonZero.length);
        resolved[resolved.length - 1] = { ...resolved[resolved.length - 1], durationMs: avg };
    }
    return resolved;
}

function WaterfallGraph({ spans }) {
    if (!spans?.length) return null;

    const resolved = resolveSpanDurations(spans);
    const totalDuration = resolved.reduce((sum, s) => sum + (s.durationMs || 0), 0);
    if (!totalDuration) return null;

    let cumulative = 0;

    return (
        <VerticalStack gap="2">
            <HorizontalStack gap="1" blockAlign="baseline">
                <Text variant="headingSm" fontWeight="semibold">Span waterfall</Text>
                <Text variant="bodySm" color="subdued">({resolved.length} {resolved.length === 1 ? "span" : "spans"})</Text>
            </HorizontalStack>
            <Box borderWidth="1" borderColor="border" borderRadius="2" overflowX="hidden" overflowY="hidden">
                {resolved.map((span, i) => {
                    const leftPct     = (cumulative / totalDuration) * 100;
                    const widthPct    = Math.max((span.durationMs / totalDuration) * 100, 1.5);
                    cumulative       += (span.durationMs || 0);
                    const color       = spanBarColor(span.durationMs, totalDuration);
                    const hasDuration = span.durationMs > 0;
                    const isLast      = i === resolved.length - 1;
                    const violated    = !!span.guardrailViolated;
                    return (
                        <Box key={span.spanId || i} style={{cursor: "pointer"}}>
                            <Box
                                paddingBlockStart="2" paddingBlockEnd="2" paddingInlineStart="3" paddingInlineEnd="3"
                                onClick={() => document.getElementById(spanSectionId(span, i))
                                    ?.scrollIntoView({ behavior: "smooth", block: "start" })}
                            >
                                <HorizontalStack gap="3" blockAlign="center" wrap={false}>
                                    <Box width="180px" minWidth="0">
                                        <HorizontalStack gap="1" blockAlign="center" wrap={false}>
                                            {violated && (
                                                <Tooltip content={span.guardrailPolicy ? `Guardrail hit: ${span.guardrailPolicy}` : "Guardrail hit"} dismissOnMouseOut>
                                                    <div style={{
                                                        flexShrink: 0, width: 8, height: 8, borderRadius: "50%",
                                                        background: WATERFALL_COLORS.red,
                                                    }} />
                                                </Tooltip>
                                            )}
                                            <Text variant="bodySm" color="subdued" truncate>
                                                {truncate(spanWaterfallLabel(span, i), 32)}
                                            </Text>
                                        </HorizontalStack>
                                    </Box>
                                    {/* flex:1 + position:absolute bar — inexpressible via Box props */}
                                    <div style={{ flex: 1, position: "relative", height: 12, background: "#F3F4F6", borderRadius: 4 }}>
                                        {hasDuration && (
                                            <div style={{
                                                position: "absolute", left: `${leftPct}%`, width: `${widthPct}%`,
                                                minWidth: 6, height: "100%", background: color, borderRadius: 4,
                                            }} />
                                        )}
                                    </div>
                                    <Box width="52px">
                                        <Text variant="bodySm" color="subdued" alignment="end">
                                            {hasDuration ? formatDurationMs(span.durationMs) : "-"}
                                        </Text>
                                    </Box>
                                </HorizontalStack>
                            </Box>
                            {!isLast && <Divider />}
                        </Box>
                    );
                })}
            </Box>
        </VerticalStack>
    );
}

// ─── TraceDetailView ──────────────────────────────────────────────────────────

export default function TraceDetailView({ trace, currDateRange, initialSpans }) {
    const [spans, setSpans]     = useState(initialSpans || []);
    const [traceEvents, setTraceEvents] = useState([]);
    useEffect(() => {
        setTraceEvents([]);
        if (!isEndpointSecurityCategory() || !trace?.traceId) return undefined;
        let cancelled = false;
        fetchTraceGuardrailEvents(trace.traceId)
            .then(events => { if (!cancelled) setTraceEvents(events); })
            .catch(() => {});
        return () => { cancelled = true; };
    }, [trace?.traceId]);
    const displaySpans = useMemo(() => withEventVerdicts(spans, traceEvents), [spans, traceEvents]);
    const [loading, setLoading] = useState(false);

    // Compute the search window once. Prefer the parent's date range (same window
    // the user selected) so searchPrompts returns all spans in scope — a ±24h
    // derivation from latestTimestamp can miss spans near the range edges.
    const searchWindow = useMemo(() => {
        if (currDateRange) {
            return {
                startTime: Math.floor(Date.parse(currDateRange.period.since) / 1000),
                endTime:   Math.floor(Date.parse(currDateRange.period.until) / 1000),
            };
        }
        const fromTs = trace?.latestTimestamp
            ? (trace.latestTimestamp > 1e10 ? Math.floor(trace.latestTimestamp / 1000) : Number(trace.latestTimestamp))
            : Math.floor(Date.now() / 1000);
        return { startTime: fromTs - 86400, endTime: fromTs + 3600 };
    }, [currDateRange, trace?.latestTimestamp]);

    useEffect(() => {
        const traceId   = trace?.traceId;
        const sessionId = trace?.sessionIdentifier;
        if (!traceId && !sessionId) { setSpans([]); return; }
        // Spans pre-fetched by parent (session fallback, or a single untraced row clicked
        // straight from the Traces tab) — sync them in rather than re-fetching. Must actually
        // set state here (not just skip the fetch): this effect can re-run with a *different*
        // initialSpans for the same traceId-less trace/session pair (e.g. clicking between two
        // untraced rows in the same session), and the initial useState(initialSpans) value only
        // applies on first mount.
        if (!traceId && sessionId && initialSpans?.length) { setSpans(initialSpans); return; }
        let cancelled = false;
        setLoading(true);

        const loadSpans = async () => {
            try {
                if (traceId) {
                    // Primary: dedicated trace-detail endpoint
                    const rows = await api.fetchTraceDetail(traceId);
                    if (!cancelled && rows.length > 0) { setSpans(rows.map(enrichRow)); return; }
                    // Fallback: searchPrompts scoped to traceId with the full selected date range
                    const result = await api.searchPrompts({
                        startTime: searchWindow.startTime,
                        endTime:   searchWindow.endTime,
                        traceId,
                        limit:     100,
                    });
                    if (!cancelled) setSpans(result.value || []);
                } else {
                    // No traceId — old records: load flat spans scoped to sessionIdentifier
                    const result = await api.searchPrompts({
                        startTime: searchWindow.startTime,
                        endTime:   searchWindow.endTime,
                        sessionId,
                        limit:     100,
                    });
                    if (!cancelled) setSpans(result.value || []);
                }
            } catch (_) {
                if (!cancelled) setSpans([]);
            } finally {
                if (!cancelled) setLoading(false);
            }
        };
        loadSpans();
        return () => { cancelled = true; };
    }, [trace?.traceId, trace?.sessionIdentifier, searchWindow, initialSpans]);

    const metaItems = [
        { label: "Application",     value: trace.serviceId },
        { label: "Model",           value: trace._model },
        { label: "User",            value: trace.userName },
        { label: "Duration",        value: formatDurationMs(trace.durationMs) },
        { label: "Tokens in / out", value: `${(trace._inputTokens || 0).toLocaleString("en-US")} / ${(trace._outputTokens || 0).toLocaleString("en-US")}`, tooltip: tokenTooltip(trace.cachedInputTokens) },
    ];

    return (
        <Scrollable style={{ flex: 1 }}>
            <Box padding="3">
                <VerticalStack gap="5">
                    <TraceSummaryBlock trace={trace} />
                    <DetailGrid items={metaItems} columns={3} />
                    <TraceGuardrailEventsLink traceId={trace?.traceId} spans={spans} events={traceEvents} />
                    <Divider />

                    {!loading && spans.length > 0 && (
                        <>
                            <VerticalStack gap="3">
                                <Text variant="headingXs" color="subdued">Context graph</Text>
                                <WaterfallGraph spans={spans} />
                            </VerticalStack>
                            <Divider />
                        </>
                    )}

                    {loading ? (
                        <HorizontalStack align="center"><Spinner size="small" /></HorizontalStack>
                    ) : spans.length ? (
                        <VerticalStack gap="3">
                            {displaySpans.map((span, i) => (
                                <SpanSection key={span.spanId || i} span={span} index={i} id={spanSectionId(span, i)} />
                            ))}
                        </VerticalStack>
                    ) : (
                        <Box padding="8">
                            <VerticalStack gap="1" inlineAlign="center">
                                <Text variant="bodySm" color="subdued">No spans available for this trace.</Text>
                            </VerticalStack>
                        </Box>
                    )}
                </VerticalStack>
            </Box>
        </Scrollable>
    );
}
