import { useCallback, useEffect, useMemo, useState } from "react";
import { Box, Divider, HorizontalGrid, HorizontalStack, Scrollable, Tabs, Text, VerticalStack } from "@shopify/polaris";
import TopicsGuardrailList from "../../guardrails/components/TopicsGuardrailList";
import InfoTooltipIcon from "@/apps/dashboard/components/shared/InfoTooltipIcon";
import AgenticFlyoutShell from "../agentic/AgenticFlyoutShell";
import FlyoutBreadcrumb from "../agentic/FlyoutBreadcrumb";
import AssetTopologyGraph from "../agentic/AssetTopologyGraph";
import DetailGrid from "../agentic/DetailGrid";
import AiChatSection from "../agentic/AiChatSection";
import { buildAgenticObserveChatMetadata } from "../agentic/agenticObserveApi";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import SpinnerCentered from "../../../components/progress/SpinnerCentered";
import TraceDetailView from "./LLMTraceDetail";
import api from "./api";
import { enrichRow } from "./utils";
import { getTraceColumnDefs } from "./columns";
import { formatCompact, formatDurationMs, truncate, tokenTooltip } from "./constants";

// Ask Akto chat is temporarily hidden here; flip to re-enable.
const SHOW_ASK_AKTO_CHAT = false;

const TAB_OVERVIEW = 0;
const TAB_TRACES   = 1;
const TABS = [
    { id: "overview", content: "Overview", panelID: "panel-overview" },
    { id: "traces",   content: "Traces",   panelID: "panel-traces"   },
];

// ─── Session flow graph ───────────────────────────────────────────────────────

// Every model the session used, latest first; older records only carry the one on the row.
function sessionModels(session) {
    if (session.usedModels?.length) return session.usedModels;
    return session._models || [];
}

function SessionFlowGraph({ session }) {
    const { nodes, edges } = useMemo(() => {
        const used = sessionModels(session);
        const models = used.length ? used : [session._model || "Unknown"];
        const midY = ((models.length - 1) * 90) / 2;
        return {
            nodes: [
                { id: "user",  type: "topoNode", draggable: false, position: { x: 40,  y: midY }, data: { component: { category: "external", type: "User",        label: session.userName  || "Unknown" } } },
                { id: "agent", type: "topoNode", draggable: false, position: { x: 240, y: midY }, data: { component: { category: "agent",    type: "Application", label: session.serviceId || "Unknown" } } },
                ...models.map((model, i) => ({ id: `model-${i}`, type: "topoNode", draggable: false, position: { x: 440, y: i * 90 }, data: { component: { category: "ai-model", type: "LLM", label: model } } })),
            ],
            edges: [
                { id: "e-user-agent", source: "user", target: "agent", type: "smoothstep", style: { stroke: "#9CA3AF", strokeWidth: 1.5 } },
                ...models.map((_, i) => ({ id: `e-agent-model-${i}`, source: "agent", target: `model-${i}`, type: "smoothstep", style: { stroke: "#ec4899", strokeWidth: 1.5 } })),
            ],
        };
    }, [session]);

    return <AssetTopologyGraph nodes={nodes} edges={edges} />;
}

function SessionTopicsSection({ topicHierarchy }) {
    if (Object.keys(topicHierarchy || {}).length === 0) return null;

    return (
        <VerticalStack gap="2" inlineAlign="start">
            <Divider />
            <Text variant="headingXs" color="subdued">Topics queried</Text>
            <TopicsGuardrailList topicHierarchy={topicHierarchy} />
        </VerticalStack>
    );
}

// ─── Overview ─────────────────────────────────────────────────────────────────

function OverviewContent({ session, traceCount, guardrailViolationCount }) {
    const totalTokens = (Number(session._inputTokens) || 0) + (Number(session._outputTokens) || 0);

    // A session is only as described as its records are. Duration is derived from record
    // timestamps, so a source that stamps every turn of a conversation identically has no
    // duration to report - showing a confident "0s" there is worse than showing nothing.
    const stats = [
        { label: "Traces",       value: traceCount },
        { label: "Total tokens", value: formatCompact(totalTokens), tooltip: tokenTooltip(session.cachedInputTokens) },
        session.durationMs > 0
            ? { label: "Duration", value: formatDurationMs(session.durationMs) }
            : null,
        {
            label: "Guardrail violations",
            value: `${guardrailViolationCount} / ${traceCount}`,
            valueColor: guardrailViolationCount > 0 ? "critical" : undefined,
        },
    ].filter(Boolean);

    // DetailGrid renders an absent value as "-", so a field the source never populates would
    // read as a known blank rather than as not applicable. Drop those instead.
    const models = sessionModels(session);
    const detailItems = [
        { label: "User",        value: session.userName },
        { label: "Application", value: session.serviceId },
        { label: "Session ID",  value: truncate(session.sessionIdentifier, 36) },
        { label: "Models",      value: models.length ? models.map(m => <div key={m}>{m}</div>) : undefined },
        { label: "Endpoint ID", value: session.deviceId },
    ].filter(d => d.value);

    return (
        <Box padding="4">
            <VerticalStack gap="5">
                <HorizontalGrid columns={stats.length} gap="3">
                    {stats.map(s => (
                        <VerticalStack gap="1" key={s.label}>
                            <Text variant="heading2xl" as="p" color={s.valueColor}>{s.value}</Text>
                            <HorizontalStack gap="1" blockAlign="center">
                                <Text variant="bodySm" color="subdued">{s.label}</Text>
                                <InfoTooltipIcon content={s.tooltip} />
                            </HorizontalStack>
                        </VerticalStack>
                    ))}
                </HorizontalGrid>

                {session._description && (
                    <>
                        <Divider />
                        <Text variant="bodyMd">{session._description}</Text>
                    </>
                )}

                <SessionFlowGraph session={session} />

                <DetailGrid
                    heading="Session Details"
                    items={detailItems}
                    columns={3}
                />

                <SessionTopicsSection topicHierarchy={session.topicHierarchy} />
            </VerticalStack>
        </Box>
    );
}

// ─── Session traces content ───────────────────────────────────────────────────
// Pure presenter — data is fetched once at SessionFlyout level and passed down.
// If records exist → shows a trace table (clicking a row opens TraceDetailView).
// If empty (old records without traceId) → renders TraceDetailView directly,
// which loads spans via searchPrompts scoped to the sessionIdentifier.

const TRACE_COL_DEFS = getTraceColumnDefs({ showSession: false, showSummary: true });

function SessionTracesContent({ rows, spanRows, loading, hasMessages, session, currDateRange, onTraceClick }) {
    const handleRowClick = useCallback(p => p.data && onTraceClick?.(p.data), [onTraceClick]);

    if (loading || hasMessages === null) return <SpinnerCentered height="200px" />;

    if (!hasMessages) return <TraceDetailView trace={session} currDateRange={currDateRange} initialSpans={spanRows} />;

    return (
        <AgGridTable
            rowData={rows}
            columnDefs={TRACE_COL_DEFS}
            defaultColDef={{ resizable: true, sortable: true, filter: false }}
            searchPlaceholder="Search traces..."
            rowHeight={44}
            headerHeight={40}
            rowSelection="single"
            pagination
            paginationPageSize={20}
            paginationPageSizeSelector={[20, 50, 100]}
            noOuterBorder
            fillHeight
            domLayout="normal"
            animateRows
            suppressCellFocus
            getRowStyle={() => ({ cursor: "pointer" })}
            onRowClicked={handleRowClick}
            sideBar={{ toolPanels: ["columns", "filters"] }}
        />
    );
}

// ─── SessionFlyout ────────────────────────────────────────────────────────────

export default function SessionFlyout({ session, currDateRange, onClose, initialTraceId }) {
    const [activeTab, setActiveTab]     = useState(TAB_OVERVIEW);
    const [topNav, setTopNav]           = useState(null);
    const [traceRows, setTraceRows]       = useState([]);
    const [spanRows, setSpanRows]         = useState([]);
    const [traceLoading, setTraceLoading] = useState(false);
    const [hasMessages, setHasMessages]   = useState(null);

    useEffect(() => {
        setActiveTab(TAB_OVERVIEW);
        setTopNav(null);
        setTraceRows([]);
        setSpanRows([]);
        setHasMessages(null);
    }, [session?.sessionIdentifier]);

    // initialTraceId (deep link from a user summary, Recent activity or an endpoint link) opens that
    // trace's detail at once, by id, so it does not depend on the trace being in the loaded window; the
    // row replaces it when the traces load. Closing the detail leaves the user on the Traces tab.
    useEffect(() => {
        if (session?.sessionIdentifier && initialTraceId) {
            setActiveTab(TAB_TRACES);
            setTopNav({ label: "Trace detail", trace: { traceId: initialTraceId, sessionIdentifier: session.sessionIdentifier } });
        }
    }, [session?.sessionIdentifier, initialTraceId]);

    useEffect(() => {
        if (!initialTraceId) return;
        const row = traceRows.find(r => r.traceId === initialTraceId);
        if (!row) return;
        setTopNav(current => (current?.trace?.traceId === initialTraceId
            ? { label: row._promptText ? truncate(row._promptText, 28) : "Trace detail", trace: row }
            : current));
    }, [traceRows, initialTraceId]);

    useEffect(() => {
        if (!session?.sessionIdentifier || !currDateRange) return;
        let cancelled = false;
        setTraceLoading(true);
        const since = Math.floor(Date.parse(currDateRange.period.since) / 1000);
        const until = Math.floor(Date.parse(currDateRange.period.until) / 1000);
        api.fetchMessages(since, until, { sessionId: session.sessionIdentifier })
            .then(data => {
                if (cancelled) return;
                const traces = (data || []).map(enrichRow);
                if (traces.length > 0) {
                    setTraceRows(traces);
                    setHasMessages(true);
                    setTraceLoading(false);
                } else {
                    // fetchMessages already folds in traceId-less spans as individual rows, so
                    // an empty result here means this session genuinely has nothing in range
                    // (rather than "no traceId") — fall back to a flat span search as a last resort.
                    return api.searchPrompts({ startTime: since, endTime: until, sessionId: session.sessionIdentifier, limit: 100 })
                        .then(result => {
                            if (!cancelled) {
                                setSpanRows(result.value || []);
                                setHasMessages(false);
                                setTraceLoading(false);
                            }
                        });
                }
            })
            .catch(() => { if (!cancelled) { setHasMessages(false); setTraceLoading(false); } });
        return () => { cancelled = true; };
    }, [session?.sessionIdentifier, currDateRange]);

    const chatMetadata = useMemo(() => {
        if (!session) return null;
        return buildAgenticObserveChatMetadata("session", {
            sessionId: session.sessionIdentifier,
            serviceId: session.serviceId,
            userName:  session.userName,
            model:     session._model,
        });
    }, [session?.sessionIdentifier]);

    if (!session) return null;

    const sessionLabel = session._promptText ? truncate(session._promptText, 32) : "Session";
    const openTrace    = (trace) => setTopNav({ label: trace._promptText ? truncate(trace._promptText, 28) : "Trace detail", trace });
    // Accurate count once fetch resolves; fall back to stored agg value while loading.
    const traceCount = hasMessages === true  ? traceRows.length
                     : hasMessages === false ? spanRows.length
                     : (session.messageCount || 0);
    // Traces are pre-aggregated (hasActiveGuardrail); old traceId-less sessions fall back to the
    // flat span rows, which carry the raw guardrailViolated field straight from the ES source.
    const guardrailViolationCount = hasMessages === true  ? traceRows.filter(r => r.hasActiveGuardrail).length
                                   : hasMessages === false ? spanRows.filter(r => r.guardrailViolated).length
                                   : 0;

    function renderContent() {
        // Rows with no traceId (fetchMessages surfaces those as individual single-span
        // "traces" instead of dropping them) can't be re-fetched by traceId — the row itself
        // already *is* the only span, so hand it to TraceDetailView directly.
        if (topNav) return (
            <TraceDetailView
                trace={topNav.trace}
                currDateRange={currDateRange}
                initialSpans={topNav.trace?.traceId ? undefined : [topNav.trace]}
            />
        );
        switch (activeTab) {
            case TAB_OVERVIEW: return (
                <Scrollable style={{ flex: 1 }}>
                    <OverviewContent session={session} traceCount={traceCount} guardrailViolationCount={guardrailViolationCount} />
                </Scrollable>
            );
            case TAB_TRACES: return (
                <div style={{ flex: 1, minHeight: 0, display: "flex", flexDirection: "column" }}>
                    <SessionTracesContent
                        rows={traceRows}
                        spanRows={spanRows}
                        loading={traceLoading}
                        hasMessages={hasMessages}
                        session={session}
                        currDateRange={currDateRange}
                        onTraceClick={openTrace}
                    />
                </div>
            );
            default: return null;
        }
    }

    return (
        <AgenticFlyoutShell
            show={!!session}
            width={800}
            header={
                <>
                    <FlyoutBreadcrumb
                        items={topNav
                            ? [{ label: sessionLabel, onClick: () => setTopNav(null) }, { label: topNav.label }]
                            : [{ label: sessionLabel }]
                        }
                        onClose={onClose}
                    />
                    {!topNav && (
                        <>
                            <Box paddingInlineStart="1" paddingInlineEnd="1">
                                <Tabs tabs={TABS} selected={activeTab} onSelect={setActiveTab} />
                            </Box>
                            <Divider />
                        </>
                    )}
                </>
            }
            footer={
                SHOW_ASK_AKTO_CHAT ? (
                    <AiChatSection
                        placeholder="Ask anything about this session..."
                        resetKey={session?.sessionIdentifier}
                        conversationType="AGENTIC_OBSERVE"
                        chatMetadata={chatMetadata}
                    />
                ) : null
            }
        >
            {renderContent()}
        </AgenticFlyoutShell>
    );
}
