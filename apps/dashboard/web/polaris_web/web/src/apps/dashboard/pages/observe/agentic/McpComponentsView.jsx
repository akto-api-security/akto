import React, { useState, useEffect, useCallback, useRef } from "react";
import { Box, Text, Badge, Divider, ActionList, Button, Spinner, VerticalStack, HorizontalStack, Tabs, Pagination } from "@shopify/polaris";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import { ParamNameCellRenderer, ParamTypeCellRenderer, ParamDescCellRenderer, SeverityBadge, RiskPill } from "./AgenticCellRenderers";
import ComponentRiskAnalysisBadges from "../components/ComponentRiskAnalysisBadges";
import agenticObserveApi from "./agenticObserveApi";
import { buildMcpComponentsFromStis } from "./agenticPageBuilders";
import observeApi from "../api";
import SampleData from "../../../components/shared/SampleData";
import { parseAktoPayload } from "../../guardrails/violations/violationsData";
import ApiIssuesTab from "../api_collections/ApiIssuesTab";
import SkillMarkdownViewer from "./SkillEvidenceView";
import { fetchSkillMarkdownFromCollections, getOwningPluginNameForCollection } from "./SkillComponentsView";

// ── Shared detail panel helpers ───────────────────────────────────────────────

const SCHEMA_COL_DEFS = [
    { field: "name", headerName: "Name",        flex: 1,   minWidth: 140, cellRenderer: ParamNameCellRenderer, cellStyle: { display: "flex", alignItems: "center" } },
    { field: "type", headerName: "Type",        width: 100, suppressHeaderMenuButton: true, suppressHeaderFilterButton: true, cellRenderer: ParamTypeCellRenderer, cellStyle: { display: "flex", alignItems: "center" } },
    { field: "desc", headerName: "Description", flex: 2,   minWidth: 160, cellRenderer: ParamDescCellRenderer, cellStyle: { display: "flex", alignItems: "center" } },
];

const GRID_DEFAULT_COL = { sortable: true, resizable: true, filter: false };

const TRAFFIC_LOADING = <Box padding="4"><Spinner accessibilityLabel="Loading traffic" size="small" /></Box>;
const TRAFFIC_EMPTY  = <Box padding="8"><VerticalStack gap="1" inlineAlign="center"><Text variant="bodySm" fontWeight="semibold">No captured traffic</Text><Text variant="bodySm" color="subdued">No request/response samples recorded for this component.</Text></VerticalStack></Box>;

// One captured sample's request/response, pretty-printed — same friendly presentation the
// Guardrails Violations flyout's Values tab uses (PromptResponseSection), not the old flyout's
// raw HTTP-with-headers viewer.
function TrafficSample({ raw }) {
    const { req, resp } = parseAktoPayload(raw);
    return (
        <VerticalStack gap="4">
            <VerticalStack gap="2">
                <Text variant="headingSm" color="subdued">Request</Text>
                <SampleData
                    data={{ message: req ? JSON.stringify(req, null, 2) : "No request captured" }}
                    editorLanguage="json"
                    minHeight="200px"
                    readOnly
                    wordWrap
                />
            </VerticalStack>
            <VerticalStack gap="2">
                <Text variant="headingSm" color="subdued">Response</Text>
                <SampleData
                    data={{ message: resp ? JSON.stringify(resp, null, 2) : "No response captured" }}
                    editorLanguage="json"
                    minHeight="200px"
                    readOnly
                    wordWrap
                />
            </VerticalStack>
        </VerticalStack>
    );
}

function TrafficView({ traffic, loading }) {
    const [page, setPage] = useState(0);
    useEffect(() => { setPage(0); }, [traffic]);

    if (loading) return TRAFFIC_LOADING;
    if (!traffic?.length) return TRAFFIC_EMPTY;

    const current = traffic[Math.min(page, traffic.length - 1)];
    const raw = typeof current === "string" ? current : JSON.stringify(current);

    return (
        <div style={{ flex: 1, minHeight: 0, overflowY: "auto", overflowX: "hidden", padding: "16px" }}>
            <VerticalStack gap="3">
                {traffic.length > 1 && (
                    <HorizontalStack align="end">
                        <Pagination
                            label={`${page + 1} of ${traffic.length}`}
                            hasPrevious={page > 0}
                            onPrevious={() => setPage(p => p - 1)}
                            hasNext={page < traffic.length - 1}
                            onNext={() => setPage(p => p + 1)}
                        />
                    </HorizontalStack>
                )}
                <TrafficSample raw={raw} />
            </VerticalStack>
        </div>
    );
}

// Shared hook: lazily fetch sample traffic for an endpoint (url + method + collection).
function useEndpointTraffic(item, active) {
    const [traffic, setTraffic] = useState(null);
    const [loading, setLoading] = useState(false);
    const fetched = useRef(false);
    useEffect(() => {
        if (!active || fetched.current) return;
        if (!item?.url || !item?.apiCollectionId) { setTraffic([]); return; }
        fetched.current = true;
        setLoading(true);
        observeApi.fetchSampleData(item.url, item.apiCollectionId, item.method || "GET")
            .then(res => {
                const samples = (res?.sampleDataList || []).flatMap(s => s.samples || []);
                setTraffic(samples);
            })
            .catch(() => setTraffic([]))
            .finally(() => setLoading(false));
    }, [active, item?.url, item?.apiCollectionId, item?.method]);
    return { traffic, loading };
}

export function ToolDetailPanel({ tool, onBack }) {
    const { traffic, loading } = useEndpointTraffic(tool, true);
    return (
        <div style={{ flex: 1, minHeight: 0, display: "flex", flexDirection: "column", overflow: "hidden" }}>
            {tool?.description && (
                <>
                    <Box paddingInlineStart="3" paddingInlineEnd="3" paddingBlockStart="3" paddingBlockEnd="2">
                        <Text variant="bodySm" color="subdued">{tool.description}</Text>
                    </Box>
                    <Divider />
                </>
            )}
            <TrafficView traffic={traffic} loading={loading} />
        </div>
    );
}

function ResourcePromptDetailPanel({ item }) {
    const { traffic, loading } = useEndpointTraffic(item, true);
    return (
        <div style={{ flex: 1, minHeight: 0, display: "flex", flexDirection: "column", overflow: "hidden" }}>
            <Box paddingInlineStart="3" paddingInlineEnd="3" paddingBlockStart="3" paddingBlockEnd="2">
                <VerticalStack gap="1">
                    <Text variant="headingSm" as="h3" fontWeight="semibold">{item.name}</Text>
                    {item.description && <Text variant="bodySm" color="subdued">{item.description}</Text>}
                </VerticalStack>
            </Box>
            <Divider />
            <TrafficView traffic={traffic} loading={loading} />
        </div>
    );
}

const SKILL_VALUE_LOADING = <Box padding="4"><Spinner accessibilityLabel="Loading" size="small" /></Box>;
const SKILL_VALUE_EMPTY = <Box padding="8"><VerticalStack gap="1" inlineAlign="center"><Text variant="bodySm" fontWeight="semibold">No content available</Text><Text variant="bodySm" color="subdued">No content captured. Some sources (e.g. Claude Compliance) report only that a skill was created, without its content.</Text></VerticalStack></Box>;

// Skill invocation traffic can land on any collection the skill is declared on (not just the one
// this particular skill row happened to be attributed to), and the sample-storage URL format
// varies by environment — the server-side lookup handles both. Falls back to
// the skill's own apiCollectionId when the caller doesn't have the full collection set on hand.
function useSkillMarkdown(skill, collectionIds, fetchMarkdown = fetchSkillMarkdownFromCollections) {
    const [markdown, setMarkdown] = useState(null);
    const [evidence, setEvidence] = useState(null);
    const [owningPluginName, setOwningPluginName] = useState(null);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState(false);
    const ids = collectionIds?.length ? collectionIds : [skill?.apiCollectionId].filter(Boolean);
    useEffect(() => {
        if (!ids.length) { setMarkdown(""); setEvidence(null); setError(false); setLoading(false); return; }
        let cancelled = false;
        setLoading(true);
        setError(false);
        // skill.apiCollectionId is the collection this row was attributed to — the server tries it first, alone.
        fetchMarkdown(ids, skill?.rawName || skill?.name, skill?.apiCollectionId)
            .then(({ markdown: found, collectionId, evidence: foundEvidence }) => {
                if (cancelled) return;
                setMarkdown(found || "");
                setEvidence(foundEvidence || null);
                setOwningPluginName(getOwningPluginNameForCollection(collectionId));
            })
            .catch(() => { if (!cancelled) { setMarkdown(""); setEvidence(null); setOwningPluginName(null); setError(true); } })
            .finally(() => { if (!cancelled) setLoading(false); });
        return () => { cancelled = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [skill?.name, skill?.rawName, skill?.apiCollectionId, ids.join(","), fetchMarkdown]);
    return { markdown, evidence, owningPluginName, loading, error };
}

const SKILL_VALUE_ERROR = <Box padding="8"><VerticalStack gap="1" inlineAlign="center"><Text variant="bodySm" fontWeight="semibold">Couldn't load content</Text><Text variant="bodySm" color="subdued">Something went wrong while loading this content. Try again in a moment.</Text></VerticalStack></Box>;

function SkillValueView({ markdown, evidence, loading, error }) {
    if (loading) return SKILL_VALUE_LOADING;
    if (error) return SKILL_VALUE_ERROR;
    if (!markdown) return SKILL_VALUE_EMPTY;
    return (
        <Box className="agentic-flex-fill">
            <Box paddingBlockStart="5" paddingBlockEnd="5" paddingInlineStart="5" paddingInlineEnd="5">
                <SkillMarkdownViewer markdown={markdown} evidence={evidence} />
            </Box>
        </Box>
    );
}

export function SkillDetailPanel({ skill, collectionIds, hideOwningPlugin, fetchMarkdown, entityLabel = "skill" }) {
    const { markdown, evidence, owningPluginName, loading, error } = useSkillMarkdown(skill, collectionIds, fetchMarkdown);
    const [selectedTab, setSelectedTab] = useState(0);
    const isThreatEnabled = skill?.isThreatEnabled || false;

    const tabs = [
        { id: "values", content: "Values" },
        ...(isThreatEnabled ? [{ id: "threat-issues", content: "Threat Issues" }] : []),
    ];
    const activeTab = isThreatEnabled ? selectedTab : 0;

    return (
        <div style={{ flex: 1, minHeight: 0, display: "flex", flexDirection: "column", overflow: "hidden" }}>
            <Box paddingInlineStart="3" paddingInlineEnd="3" paddingBlockStart="3" paddingBlockEnd="2">
                <VerticalStack gap="1">
                    <Text variant="headingSm" as="h3" fontWeight="semibold">{skill.name}</Text>
                    {skill.description && <Text variant="bodySm" color="subdued">{skill.description}</Text>}
                    {!hideOwningPlugin && owningPluginName && (
                        <HorizontalStack gap="1" blockAlign="center">
                            <Badge size="small" status="info">{owningPluginName}</Badge>
                            <Text variant="bodySm" color="subdued">{`uses this ${entityLabel}`}</Text>
                        </HorizontalStack>
                    )}
                </VerticalStack>
            </Box>
            <Divider />
            {isThreatEnabled && (
                <Box paddingInlineStart="3" paddingInlineEnd="3">
                    <Tabs tabs={tabs} selected={activeTab} onSelect={setSelectedTab} />
                </Box>
            )}
            {activeTab === 0 ? (
                <SkillValueView markdown={markdown} evidence={evidence} loading={loading} error={error} />
            ) : (
                <div style={{ flex: 1, minHeight: 0, overflowY: "auto", overflowX: "hidden", padding: "16px" }}>
                    <ApiIssuesTab
                        apiDetail={{ apiCollectionId: skill.apiCollectionId, endpoint: skill.url, method: skill.method }}
                        isThreatEnabled={true}
                    />
                </div>
            )}
        </div>
    );
}

// ── Cell renderers ────────────────────────────────────────────────────────────

const MCP_ITEM_BADGE_STATUS = { Tool: "info", Resource: "success", Prompt: "new", Server: "attention", Skill: "warning" };

function McpItemTypeCellRenderer({ value }) {
    if (!value) return null;
    return <Badge status={MCP_ITEM_BADGE_STATUS[value]}>{value}</Badge>;
}

export function ViolationCountCellRenderer({ value }) {
    if (!value) return <Text variant="bodyMd" color="subdued">-</Text>;
    return <SeverityBadge severity="critical">{value}</SeverityBadge>;
}

function McpRiskScoreCellRenderer({ data }) {
    if (!data) return null;
    const score = data.riskScore;
    if (!score) return <Text variant="bodyMd" color="subdued">-</Text>;
    return <RiskPill score={score} />;
}

function McpRiskCellRenderer({ data }) {
    if (!data) return null;
    const cra = {
        isComponentMalicious: data.isMalicious || false,
        hasPrivilegedAccess: data.hasPrivilegedAccess || false,
        evidence: data.riskDescription || "",
    };
    const hasViolations = data._type === "Tool" && (data.violationCount || 0) > 0;
    const hasRisk = cra.isComponentMalicious || cra.hasPrivilegedAccess;
    if (!hasRisk && !hasViolations) return <Text variant="bodyMd" color="subdued">-</Text>;
    return (
        <HorizontalStack gap="2" blockAlign="center">
            {hasRisk && <ComponentRiskAnalysisBadges componentRiskAnalysis={cra} />}
            {hasViolations && <SeverityBadge severity="medium">{data.violationCount}</SeverityBadge>}
        </HorizontalStack>
    );
}

// ── Column definitions ────────────────────────────────────────────────────────

const COMBINED_MCP_COL_DEFS = [
    {
        field: "name",
        headerName: "Name",
        flex: 1.5,
        minWidth: 160,
        filter: "agTextColumnFilter",
        cellStyle: { display: "flex", alignItems: "center", fontSize: 12, color: "#202223" },
    },
    {
        field: "_type",
        headerName: "Type",
        width: 100,
        filter: false,
        suppressHeaderMenuButton: true,
        suppressHeaderFilterButton: true,
        cellRenderer: McpItemTypeCellRenderer,
        cellStyle: { display: "flex", alignItems: "center" },
    },
    {
        field: "riskScore",
        headerName: "Risk Score",
        width: 110,
        filter: false,
        sort: "desc",
        suppressHeaderMenuButton: true,
        suppressHeaderFilterButton: true,
        cellRenderer: McpRiskScoreCellRenderer,
        cellStyle: { display: "flex", alignItems: "center" },
        valueGetter: p => p.data?.riskScore || 0,
    },
    {
        headerName: "Risk",
        width: 160,
        filter: false,
        suppressHeaderMenuButton: true,
        suppressHeaderFilterButton: true,
        cellRenderer: McpRiskCellRenderer,
        cellStyle: { display: "flex", alignItems: "center" },
        valueGetter: p => (p.data?.isMalicious ? 4 : 0) + (p.data?.hasPrivilegedAccess ? 2 : 0) + (p.data?._type === "Tool" && p.data?.violationCount > 0 ? 1 : 0),
    },
];


// ── Picker dropdown — switch between tools/resources/prompts from breadcrumb ──

function McpPickerDropdown({ allRows, selected, onSelect }) {
    const [open, setOpen] = useState(false);
    const containerRef = useRef(null);

    useEffect(() => {
        if (!open) return;
        const close = (e) => {
            if (containerRef.current && !containerRef.current.contains(e.target)) {
                setOpen(false);
            }
        };
        const timer = setTimeout(() => {
            document.addEventListener("click", close);
        }, 0);
        return () => {
            clearTimeout(timer);
            document.removeEventListener("click", close);
        };
    }, [open]);

    if (!allRows || allRows.length <= 1) {
        return <Text variant="bodySm" fontWeight="semibold">{selected?.name}</Text>;
    }
    return (
        <Box ref={containerRef} style={{ position: "relative", display: "inline-block" }}>
            <Button plain disclosure onClick={() => setOpen(s => !s)}>
                {selected?.name}
            </Button>
            {open && (
                <Box
                    style={{
                        position: "absolute",
                        top: "100%",
                        left: 0,
                        zIndex: 1001,
                        background: "white",
                        border: "1px solid #E1E3E5",
                        borderRadius: 8,
                        boxShadow: "0 4px 12px rgba(0,0,0,0.12)",
                        minWidth: 200,
                        maxHeight: 300,
                        overflowY: "auto",
                    }}
                    padding="1"
                >
                    <ActionList
                        items={allRows.map(r => ({
                            content: r.name,
                            active: r.name === selected?.name,
                            onAction: () => { onSelect(r); setOpen(false); },
                        }))}
                    />
                </Box>
            )}
        </Box>
    );
}

// ── Main view ─────────────────────────────────────────────────────────────────

export default function McpComponentsView({ asset, onNavChange }) {
    const [selectedItem, setSelectedItem] = useState(null);
    const [allRows, setAllRows] = useState([]);

    useEffect(() => {
        const collectionIds = asset?.collectionIds;
        if (!collectionIds?.length) { setAllRows([]); return; }
        let cancelled = false;
        (async () => {
            try {
                // Batched: 3 requests total regardless of collectionIds.length, not 1 request PER
                // id — an agent/mcp group can span thousands of collections, which used to fire
                // that many concurrent requests here and choke the browser on opening this tab.
                const bundleMap = await agenticObserveApi.fetchCollectionStiBundlesBatch(collectionIds);
                if (cancelled) return;
                // Merge across all collections, dedupe by name+type
                const seen = new Set();
                const tools = [], resources = [], prompts = [], skills = [];
                const toolViolations = {};
                bundleMap.forEach(b => {
                    const data = buildMcpComponentsFromStis(b.stiEndpoints, b.apiInfoList, b.id, b.auditRows);
                    Object.assign(toolViolations, data.toolViolations || {});
                    (data.tools     || []).forEach(t  => { const k = `tool:${t.name}`;     if (!seen.has(k)) { seen.add(k); tools.push(t); } });
                    (data.resources || []).forEach(r  => { const k = `resource:${r.name}`; if (!seen.has(k)) { seen.add(k); resources.push(r); } });
                    (data.prompts   || []).forEach(p  => { const k = `prompt:${p.name}`;   if (!seen.has(k)) { seen.add(k); prompts.push(p); } });
                    (data.skills    || []).forEach(s  => { const k = `skill:${s.name}`;    if (!seen.has(k)) { seen.add(k); skills.push(s); } });
                });
                setAllRows([
                    ...tools.map(t     => ({ ...t, _type: "Tool",     violationCount: toolViolations[t.name] || 0 })),
                    ...resources.map(r => ({ ...r, _type: "Resource" })),
                    ...prompts.map(p   => ({ ...p, _type: "Prompt" })),
                    ...skills.map(s    => ({ ...s, _type: "Skill" })),
                ]);
            } catch {
                if (!cancelled) setAllRows([]);
            }
        })();
        return () => { cancelled = true; };
    }, [asset?.id, asset?.collectionIds]);

    const selectItemRef = useRef(null);
    const selectItem = useCallback((row) => {
        setSelectedItem({ item: row, type: row._type.toLowerCase() });
    }, []);
    selectItemRef.current = selectItem;

    // Re-publish nav whenever selectedItem or allRows changes so the picker JSX is always fresh
    useEffect(() => {
        if (!selectedItem) return;
        onNavChange(
            [{ label: asset.name, onClick: () => { setSelectedItem(null); onNavChange(null); } }],
            <McpPickerDropdown allRows={allRows} selected={selectedItem.item} onSelect={(r) => selectItemRef.current?.(r)} />
        );
    // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [selectedItem, allRows, asset.name, onNavChange]);

    const handleRowClick = useCallback((e) => {
        if (!e.data) return;
        selectItem(e.data);
    }, [selectItem]);

    if (selectedItem?.type === "skill") return <SkillDetailPanel key={selectedItem.item.name} skill={selectedItem.item} collectionIds={asset?.collectionIds} />;
    if (selectedItem?.type === "tool")  return <ToolDetailPanel key={selectedItem.item.name} tool={selectedItem.item} />;
    if (selectedItem)                   return <ResourcePromptDetailPanel key={selectedItem.item.name} item={selectedItem.item} />;

    return (
        <Box className="agentic-flex-fill">
            {(asset?.description || asset?.owningPluginName) && (
                <>
                    <Box paddingInlineStart="3" paddingInlineEnd="3" paddingBlockStart="3" paddingBlockEnd="3">
                        <VerticalStack gap="2">
                            {asset?.description && <Text variant="bodySm">{asset.description}</Text>}
                            {asset?.owningPluginName && (
                                <HorizontalStack gap="1" blockAlign="center">
                                    <Badge size="small" status="info">{asset.owningPluginName}</Badge>
                                    <Text variant="bodySm" color="subdued">uses this MCP Server</Text>
                                </HorizontalStack>
                            )}
                        </VerticalStack>
                    </Box>
                    <Divider />
                </>
            )}
            {allRows.length === 0 ? (
                <Box padding="4"><Text variant="bodySm" color="subdued">No tools, resources, prompts or skills found.</Text></Box>
            ) : (
                <AgGridTable
                    rowData={allRows}
                    columnDefs={COMBINED_MCP_COL_DEFS}
                    defaultColDef={GRID_DEFAULT_COL}
                    onRowClicked={handleRowClick}
                    getRowStyle={() => ({ cursor: "pointer" })}
                    fillHeight
                    noOuterBorder
                    searchPlaceholder="Search tools, resources, prompts..."
                    pagination={false}
                    sideBar
                    domLayout="normal"
                />
            )}
        </Box>
    );
}
