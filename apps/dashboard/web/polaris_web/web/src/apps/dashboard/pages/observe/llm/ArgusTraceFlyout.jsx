import { useEffect, useMemo, useState } from "react";
import { Badge, Box, Divider, HorizontalGrid, HorizontalStack, Scrollable, Text, VerticalStack } from "@shopify/polaris";
import InfoTooltipIcon from "@/apps/dashboard/components/shared/InfoTooltipIcon";
import AgenticFlyoutShell from "../agentic/AgenticFlyoutShell";
import FlyoutBreadcrumb from "../agentic/FlyoutBreadcrumb";
import AiChatSection from "../agentic/AiChatSection";
import { buildAgenticObserveChatMetadata } from "../agentic/agenticObserveApi";
import ChatMessage from "../../testing/TestRunResultPage/components/ChatMessage";
import TraceSpanGraph from "../api_collections/TraceSpanGraph";
import { formatCompact, parsePromptText, parseResponseText, truncate, TOKEN_ESTIMATE_TOOLTIP } from "./constants";
import api from "./api";
import { GuardrailBanner, hasGuardrailVerdict, verdictStatus, verdictTone } from "./GuardrailVerdict";

// Ask Akto chat is temporarily hidden here; flip to re-enable.
const SHOW_ASK_AKTO_CHAT = false;

function toSeconds(ts) {
    if (!ts) return 0;
    return ts > 1e10 ? Math.floor(ts / 1000) : ts;
}

function formatTs(ts) {
    if (!ts) return "-";
    const ms = ts > 1e10 ? ts : ts * 1000;
    return new Date(ms).toLocaleString("en-US", {
        month: "numeric", day: "numeric", year: "2-digit",
        hour: "numeric", minute: "2-digit", hour12: true,
    });
}

function spanResponseText(span) {
    if (span.importedSpan && span.responsePayload) {
        try {
            const payload = JSON.parse(span.responsePayload);
            if (payload?.model && Object.keys(payload).length === 1) return "";
        } catch (_) {}
    }
    return parseResponseText(span.responsePayload) || span._responseText || "";
}

export default function ArgusTraceFlyout({ trace, onClose }) {
    const [conversations, setConversations] = useState([]);
    const [spanRows, setSpanRows] = useState([]);
    // A trace opened as a bare {traceId} (e.g. an insight's "view real invocation" CTA, before
    // any row data exists) has none of the meta fields below on `trace` itself — backfilled here
    // from the first fetched span so Time/Application/Session ID don't just show placeholders.
    const [firstSpan, setFirstSpan] = useState(null);

    useEffect(() => {
        const traceKey = trace?.traceId || trace?.id;
        if (!traceKey) { setConversations([]); setSpanRows([]); setFirstSpan(null); return; }
        let cancelled = false;

        // Seed from the row's own payloads — works even when traceId is absent
        const promptText   = trace._promptText   || parsePromptText(trace.queryPayload)      || "";
        const responseText = trace._responseText || parseResponseText(trace.responsePayload) || "";
        const ts = trace.latestTimestamp || trace.timestamp;
        const seed = [];
        if (promptText)   seed.push({ role: "user",      message: promptText,   customLabel: "User prompt",       creationTimestamp: ts, span: trace });
        if (responseText) seed.push({ role: "assistant", message: responseText, customLabel: "AI agent response", creationTimestamp: ts });
        setConversations(seed);
        setSpanRows([]);
        setFirstSpan(null);

        // If a real traceId exists, fetch span-level rows for richer detail
        if (trace.traceId) {
            (trace.spans ? Promise.resolve(trace.spans) : api.fetchTraceDetail(trace.traceId)).then(spans => {
                if (cancelled || !spans?.length) return;
                const msgs = [];
                spans.forEach(span => {
                    const prompt   = parsePromptText(span.queryPayload)      || span._promptText   || "";
                    const response = spanResponseText(span);
                    const tool = span.importedSpan?.spanKind === "tool";
                    const lastUserMsg = [...msgs].reverse().find(m => m.role === "user");
                    if (prompt && (tool || prompt !== lastUserMsg?.message)) {
                        msgs.push({ role: "user", message: prompt, customLabel: tool ? "Tool call" : "User prompt", creationTimestamp: span.timestamp, span });
                    }
                    if (response) {
                        msgs.push({
                            role: "assistant", message: response, customLabel: tool ? "Tool result" : "AI agent response",
                            creationTimestamp: span.importedSpan?.endTimeMillis ?? span.timestamp,
                        });
                    }
                });
                if (spans.some(span => span.importedSpan)) {
                    msgs.sort((a, b) => a.creationTimestamp - b.creationTimestamp);
                }
                if (msgs.length) setConversations(msgs);
                setSpanRows(spans);
                setFirstSpan(spans[0]);
            });
        }

        return () => { cancelled = true; };
    }, [trace]);

    const importedSpans = useMemo(() => spanRows.filter(span => span.importedSpan).map(span => {
        const input = parsePromptText(span.queryPayload);
        const output = spanResponseText(span);
        return {
            ...span.importedSpan,
            id: span.spanId,
            input: input ? { input } : {},
            output: output ? { output } : {},
        };
    }), [spanRows]);

    // Guardrail results saved on this trace's spans. Uses the row itself when the trace has no
    // separate span rows, so a trace with one span still shows its result.
    const evaluatedSpans = useMemo(() => {
        const rows = spanRows.length ? spanRows : (trace ? [trace] : []);
        return rows.filter(hasGuardrailVerdict);
    }, [spanRows, trace]);
    const violatingSpans = useMemo(
        () => evaluatedSpans.filter(s => s.guardrailViolated),
        [evaluatedSpans],
    );
    // Show the trace badge as critical only when a prompt was actually blocked. If every hit was a
    // warn or alert the traffic went through, so it should read as caution.
    const summaryStatus = useMemo(
        () => (violatingSpans.some(s => verdictStatus(s) === "critical") ? "critical" : "warning"),
        [violatingSpans],
    );

    // One box per exchange: a user prompt and the responses after it. Keeps the guardrail result
    // next to its own turn instead of splitting the prompt from the response.
    const turns = useMemo(() => {
        const out = [];
        conversations.forEach((msg) => {
            if (msg.role === "user" || out.length === 0) {
                out.push({ span: msg.span, messages: [msg] });
            } else {
                out[out.length - 1].messages.push(msg);
            }
        });
        return out;
    }, [conversations]);

    const chatMetadata = useMemo(() => {
        if (!trace) return null;
        return buildAgenticObserveChatMetadata("session", {
            sessionId: trace.traceId,
            serviceId: trace.serviceId || firstSpan?.serviceId,
            userName:  trace.userName  || firstSpan?.userName,
            model:     trace._model,
        });
    }, [trace, firstSpan]);

    if (!trace) return null;

    const inputTokens  = Number(trace._inputTokens  ?? firstSpan?.inputTokens)  || 0;
    const outputTokens = Number(trace._outputTokens ?? firstSpan?.outputTokens) || 0;
    const totalTokens = inputTokens + outputTokens;

    const stats = [
        { label: "Total tokens",  value: formatCompact(totalTokens),                                                     tooltip: TOKEN_ESTIMATE_TOOLTIP },
        { label: "Tokens in/out", value: `${inputTokens.toLocaleString("en-US")} / ${outputTokens.toLocaleString("en-US")}`, tooltip: TOKEN_ESTIMATE_TOOLTIP },
    ];

    const metaItems = [
        { label: "Time",        value: formatTs(trace.latestTimestamp || firstSpan?.timestamp) },
        { label: "Application", value: trace.importedSpan?.agentName || firstSpan?.importedSpan?.agentName || trace.serviceId || firstSpan?.serviceId || "-" },
        { label: "Session ID",  value: trace.sessionIdentifier || firstSpan?.sessionIdentifier || "-" },
    ];

    return (
        <AgenticFlyoutShell
            show={!!trace}
            width={800}
            header={
                <FlyoutBreadcrumb
                    items={[{ label: trace._promptText ? truncate(trace._promptText, 40) : "Trace" }]}
                    onClose={onClose}
                />
            }
            footer={
                SHOW_ASK_AKTO_CHAT ? (
                    <AiChatSection
                        placeholder="Ask anything about this trace..."
                        resetKey={trace?.traceId}
                        conversationType="AGENTIC_OBSERVE"
                        chatMetadata={chatMetadata}
                    />
                ) : null
            }
        >
            <Scrollable style={{ flex: 1 }}>
                <Box padding="4">
                    <VerticalStack gap="5">
                        {/* Stats */}
                        <HorizontalGrid columns={4} gap="3">
                            {stats.map(s => (
                                <VerticalStack gap="1" key={s.label}>
                                    <Text variant="heading2xl" as="p">{s.value}</Text>
                                    <HorizontalStack gap="1" blockAlign="center">
                                        <Text variant="bodySm" color="subdued">{s.label}</Text>
                                        <InfoTooltipIcon content={s.tooltip} />
                                    </HorizontalStack>
                                </VerticalStack>
                            ))}
                        </HorizontalGrid>

                        <Divider />

                        {/* Time + Application below stats */}
                        <HorizontalStack gap="10">
                            {metaItems.map(m => (
                                <VerticalStack gap="1" key={m.label}>
                                    <Text variant="bodySm" color="subdued">{m.label}</Text>
                                    <Text variant="bodySm" fontWeight="medium">{m.value}</Text>
                                </VerticalStack>
                            ))}
                        </HorizontalStack>

                        {/* Guardrail results saved on this trace */}
                        {evaluatedSpans.length > 0 && (
                            <HorizontalStack gap="2" blockAlign="center" wrap>
                                <Text variant="bodySm" color="subdued" fontWeight="semibold">GUARDRAIL</Text>
                                {violatingSpans.length === 0 ? (
                                    <Badge status="success" size="small">
                                        {evaluatedSpans.length === 1 ? "Prompt passed" : `All ${evaluatedSpans.length} prompts passed`}
                                    </Badge>
                                ) : (
                                    <Badge status={summaryStatus} size="small">
                                        {evaluatedSpans.length === 1 ? "Prompt hit a policy" : `${violatingSpans.length} of ${evaluatedSpans.length} prompts hit a policy`}
                                    </Badge>
                                )}
                            </HorizontalStack>
                        )}

                        {importedSpans.length > 0 && <TraceSpanGraph key={trace.traceId} spans={importedSpans} height="380px" />}

                        {/* Conversation: one box per exchange, with a small banner on top when
                            that exchange hit a guardrail. */}
                        <VerticalStack gap="4">
                            {turns.map((turn, i) => {
                                const tone = verdictTone(turn.span);
                                return (
                                    <Box
                                        key={turn.span?.spanId ? `${turn.span.spanId}-${i}` : `turn-${i}`}
                                        borderWidth="1"
                                        borderRadius="2"
                                        borderColor={tone ? tone.border : "border-subdued"}
                                        background="bg"
                                    >
                                        {tone && (
                                            <Box background={tone.bg} padding="2" borderRadius="2">
                                                <GuardrailBanner span={turn.span} />
                                            </Box>
                                        )}
                                        <Box padding="3">
                                            <VerticalStack gap="3">
                                                {turn.messages.map((msg, j) => (
                                                    <ChatMessage
                                                        key={`m-${i}-${j}`}
                                                        type={msg.role === "user" ? "request" : "response"}
                                                        content={msg.message}
                                                        timestamp={toSeconds(msg.creationTimestamp)}
                                                        customLabel={msg.customLabel}
                                                        isCode={false}
                                                        toolsMetadata={{}}
                                                    />
                                                ))}
                                            </VerticalStack>
                                        </Box>
                                    </Box>
                                );
                            })}
                        </VerticalStack>
                    </VerticalStack>
                </Box>
            </Scrollable>
        </AgenticFlyoutShell>
    );
}
