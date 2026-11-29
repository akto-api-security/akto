import React, { useState, useMemo, useCallback, useEffect } from "react";
import { Tabs, Box, VerticalStack, HorizontalStack, HorizontalGrid, Text, Divider } from "@shopify/polaris";
import TopicsGuardrailList from "../../guardrails/components/TopicsGuardrailList";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import FlyoutBreadcrumb from "./FlyoutBreadcrumb";
import AgenticFlyoutShell from "./AgenticFlyoutShell";
import AiChatSection from "./AiChatSection";
import { TypeBadge, SeverityBadge, RiskPill } from "./AgenticCellRenderers";

import AssetTopologyGraph from "./AssetTopologyGraph";
import { RiskFactorRow } from "./RiskFactorRow";
import DetailGrid from "./DetailGrid";
import agenticObserveApi, { buildAgenticObserveChatMetadata, fetchAgenticViolationsPageShared, openViolationInThreatActivity, deviceServiceKey } from "./agenticObserveApi";
import { buildAgentBuiltinToolsFromStis } from "./agenticPageBuilders";
import { TOOL_EDGE_COLOR, useMcpTools, withToolRows } from "./topologyTools";
import api from "../api";
import { extractEndpointId } from "./constants";
import func from "@/util/func";
import settingsApi from "../../settings/api";
import "../../../components/layouts/style.css";

// ─── Risk factor computation ───────────────────────────────────────────────────

export function computeRiskFactors(device, agents) {
    const factors = [];
    const sevLabels = { critical: "Critical", high: "High", medium: "Medium", low: "Low" };

    for (const [sev, label] of Object.entries(sevLabels)) {
        const count = device.violations?.[sev] || 0;
        if (count > 0) {
            factors.push({
                severity: sev,
                title: `${count} ${label} Violation${count > 1 ? "s" : ""}`,
                description: `Contains ${label.toLowerCase()} violations`,
                type: "violation",
            });
        }
    }

    if (device.hasPersonalAccount) {
        factors.push({
            severity: "high",
            title: "Personal Account",
            description: "Contains personal account",
            type: "personal_account",
        });
    }

    const maliciousSkills = agents.filter(a => a.isMalicious);
    if (maliciousSkills.length > 0) {
        const names = maliciousSkills.map(a => a.endpoint).join(", ");
        factors.push({
            severity: "critical",
            title: `${maliciousSkills.length} Malicious Skill${maliciousSkills.length > 1 ? "s" : ""}`,
            description: `Contains malicious skill: ${names}`,
            type: "malicious_skill",
        });
    }

    const misconfiguredSkills = agents.filter(a => a.isMisconfigured);
    if (misconfiguredSkills.length > 0) {
        const names = misconfiguredSkills.map(a => a.endpoint).join(", ");
        factors.push({
            severity: "high",
            title: `${misconfiguredSkills.length} Misconfigured Skill${misconfiguredSkills.length > 1 ? "s" : ""}`,
            description: `Contains misconfigured skill: ${names}`,
            type: "misconfigured_config",
        });
    }

    return factors;
}

// ─── Cell renderers ───────────────────────────────────────────────────────────
// Exception: AG Grid cell renderers use inline styles (Polaris tokens don't reach into the grid sandbox)

function AgentNameCellRenderer({ data }) {
    if (!data) return null;
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <Text variant="bodySm" fontWeight="medium">{data.endpoint}</Text>
            <TypeBadge type={data.type} />
        </HorizontalStack>
    );
}

function AgentRiskCellRenderer({ value }) {
    if (value == null) return <Text variant="bodySm" color="subdued">-</Text>;
    return <RiskPill score={value} />;
}

function AgentViolationsCellRenderer({ value }) {
    const dash = <Text variant="bodySm" color="subdued">-</Text>;
    if (!value) return dash;
    const parts = ["critical", "high", "medium", "low"].filter(k => value[k] > 0);
    if (!parts.length) return dash;
    return (
        <HorizontalStack gap="1" blockAlign="center">
            {parts.map(k => <SeverityBadge key={k} severity={k}>{value[k]}</SeverityBadge>)}
        </HorizontalStack>
    );
}

function AgentSkillsCellRenderer({ data }) {
    if (!data) return null;
    return data.skillCount
        ? <Text variant="bodySm" fontWeight="medium">{data.skillCount}</Text>
        : <Text variant="bodySm" color="subdued">-</Text>;
}

function ViolSeverityCellRenderer({ data }) {
    if (!data) return null;
    return <SeverityBadge severity={data.severity} />;
}

function ViolTitleCellRenderer({ data }) {
    if (!data) return null;
    return (
        <Box width="100%" overflowX="hidden">
            <Text variant="bodySm" fontWeight="semibold" truncate>{data.title}</Text>
        </Box>
    );
}

// ─── Column definitions ───────────────────────────────────────────────────────

// Reads riskScore/violations straight off each row — buildDeviceChildren (Java) already computes
// them there, so no separate agentRiskData side-map/lookup is needed (it used to just re-derive
// the exact same values from the same rows).
function buildAgentsColDefs() {
    return [
    { field: "endpoint", headerName: "Agentic Asset", flex: 1, minWidth: 160, cellRenderer: AgentNameCellRenderer, cellClass: (p) => ({ "AI Agent": "agentic-type-AGENT", "MCP Server": "agentic-type-MCP", "LLM": "agentic-type-LLM", "Skill": "agentic-type-SKILL" })[p.data?.type] || "", cellStyle: { display: "flex", alignItems: "center" } },
    {
        field: "riskScore", headerName: "Risk", width: 80,
        sort: "desc",
        suppressHeaderMenuButton: true, suppressHeaderFilterButton: true,
        cellRenderer: AgentRiskCellRenderer,
        cellStyle: { display: "flex", alignItems: "center" },
    },
    {
        field: "violations", headerName: "Violations", width: 130,
        suppressHeaderMenuButton: true, suppressHeaderFilterButton: true,
        cellRenderer: AgentViolationsCellRenderer,
        cellStyle: { display: "flex", alignItems: "center" },
    },
    { field: "skillCount", headerName: "Skills", width: 80, suppressHeaderMenuButton: true, suppressHeaderFilterButton: true, cellRenderer: AgentSkillsCellRenderer, cellStyle: { display: "flex", alignItems: "center" } },
];
}

// Only "time" (-> detectedAt) and "severity" have a server-side sort mapping (see
// ViolationsTab's onServerFetch) — "title" isn't a real backend field (it's filterId).
const VIOLATIONS_COL_DEFS = [
    { field: "time",     headerName: "Time",      width: 120, suppressHeaderMenuButton: true, suppressHeaderFilterButton: true, cellStyle: { display: "flex", alignItems: "center", fontSize: 12, color: "#6D7175" } },
    { field: "title",    headerName: "Violation", flex: 1, minWidth: 200, cellRenderer: ViolTitleCellRenderer, cellStyle: { display: "flex", alignItems: "center" }, sortable: false },
    { field: "severity", headerName: "Severity",  width: 110, suppressHeaderMenuButton: true, suppressHeaderFilterButton: true, cellRenderer: ViolSeverityCellRenderer, cellStyle: { display: "flex", alignItems: "center" } },
];

const GRID_DEFAULT_COL = { sortable: true, resizable: true, filter: false };

// The violations grid's page size; the header-count prefetch asks for the same first page so the two share one request.
const FIRST_PAGE_SIZE = 20;

// ─── Topology graph ───────────────────────────────────────────────────────────

// Build col3 items (MCPs, Skills, Plugins) linked to a given AI Agent — from the batch detail
// fetch (mcpServers/skillCount/pluginNames, keyed by agent.groupKey), the same fields
// AssetTopologyGraph.jsx's own asset-flyout graph uses. No detail (fetch still pending, or this
// agent has no groupKey) means no col3Items — nothing rather than a wrong guess.
function buildAgentCol3Items(detail, agentIdx, builtinTools = []) {
    const items = [];
    if (detail) {
        const llmNames = new Set(detail.llmServers || []);
        (detail.mcpServers || []).forEach((name, i) => {
            const isLlm = llmNames.has(name);
            const collectionId = detail.mcpServerCollectionIds?.[name]?.[0];
            items.push(isLlm
                ? { id: `c3-${agentIdx}-${i}`, cat: "ai-model", type: "LLM", label: name, agentIdx, edgeColor: "#ec4899" }
                : { id: `c3-${agentIdx}-${i}`, cat: "mcp", type: "MCP Server", label: name, agentIdx, edgeColor: "#4cbebb", collectionId });
        });
        if (detail.skillCount > 0) {
            items.push({ id: `skl-${agentIdx}`, cat: "skill", type: "Skill", label: detail.skillCount === 1 ? "1 Skill" : `${detail.skillCount} Skills`, agentIdx, edgeColor: "#7C3AED" });
        }
        // pluginNames are compound "pluginName|ownerKey" keys (see AgenticObserveAction's
        // classifyAllGroups) — only the bare name in front of "|" is ever shown.
        (detail.pluginNames || []).forEach((key, i) => {
            items.push({ id: `plg-${agentIdx}-${i}`, cat: "plugin", type: "Plugin", label: key.split("|")[0], agentIdx, edgeColor: "#4F46E5" });
        });
    }

    const seenTools = new Set();
    (builtinTools || []).forEach((tool, ti) => {
        const name = tool?.name;
        if (!name || seenTools.has(name)) return;
        seenTools.add(name);
        items.push({ id: `inline-tool-${agentIdx}-${ti}`, cat: "tool", type: "Tool", label: name, agentIdx, edgeColor: TOOL_EDGE_COLOR });
    });

    return items;
}

const TOPO_ROW_H = 76;      // one component row
const TOPO_BLOCK_GAP = 28;  // gap between two agents' blocks
const TOPO_NODE_H = 64;     // rendered node height, for vertical centering

// A device-child row's own edgeColor/cat, for a "direct" node — one that hangs straight off the
// device rather than behind an AI Agent. Only "MCP Server" carries a collectionId (buildDeviceChildren
// — only agent rows get a groupKey instead, for the detail batch fetch), so it's the only direct
// type with tools of its own; LLM/Skill/Plugin render as plain leaves.
function directNodeStyle(type) {
    switch (type) {
        case "LLM":    return { cat: "ai-model", edgeColor: "#ec4899" };
        case "Skill":  return { cat: "skill",    edgeColor: "#7C3AED" };
        case "Plugin": return { cat: "plugin",   edgeColor: "#4F46E5" };
        default:       return { cat: "mcp",      edgeColor: "#4cbebb" }; // MCP Server
    }
}

function TopologyGraph({ device, agents, agentDetails = new Map(), agentTools = {}, mcpTools = {} }) {
    const { nodes, edges } = useMemo(() => {
        const aiAgents = agents.filter(a => a.type === "AI Agent");
        // Anything the device talks to directly, not behind a recognized AI Agent — its own
        // sibling branch off the device, same as an agent's, instead of being dropped just because
        // this device also happens to have agents.
        const directChildren = agents.filter(a => ["MCP Server", "LLM", "Skill", "Plugin"].includes(a.type) && !a.skillOwners?.length);

        const COL1_X = 40, COL2_X = 250, COL3_X = 470, COL4_X = 690;
        const centerIn = (top, blockH) => top + (blockH - TOPO_NODE_H) / 2;

        const deviceLabel = device.username && device.username !== "-" ? device.username : device.endpoint;
        const ns = [];
        const es = [];

        // Each agent (and each direct child) owns a vertical block sized to its own components, so
        // a component always sits directly across from the thing it belongs to. Laying every
        // agent's components out as one flat list instead (the old approach) left them lined up
        // against whichever agent happened to share that row.
        let cursor = 0;
        const agentBlocks = aiAgents.map((a, i) => {
            const items = buildAgentCol3Items(agentDetails.get(a.groupKey), i, agentTools[i] || []);
            const rows = withToolRows(items, mcpTools);
            const blockH = Math.max(1, rows.length) * TOPO_ROW_H;
            const block = { idx: i, label: a.endpoint, rows, top: cursor, blockH };
            cursor += blockH + TOPO_BLOCK_GAP;
            return block;
        });
        const directBlocks = directChildren.map((a, i) => {
            const style = directNodeStyle(a.type);
            const collectionId = a.type === "MCP Server" ? a.collectionIds?.[0] : undefined;
            const item = { id: `direct-${i}`, type: a.type, label: a.endpoint, cat: style.cat, edgeColor: style.edgeColor, collectionId };
            // Row 0 (the item itself) is reserved implicitly — only the tool rows behind it, if any,
            // need laying out here.
            const toolRows = withToolRows([item], mcpTools).slice(1);
            const blockH = Math.max(1, toolRows.length + 1) * TOPO_ROW_H;
            const block = { idx: i, item, toolRows, top: cursor, blockH };
            cursor += blockH + TOPO_BLOCK_GAP;
            return block;
        });
        const contentH = Math.max(cursor - TOPO_BLOCK_GAP, TOPO_ROW_H);

        ns.push({ id: "device", type: "topoNode", draggable: false, position: { x: COL1_X, y: centerIn(0, contentH) }, data: { component: { category: "external", type: "User", label: deviceLabel } } });

        agentBlocks.forEach((b) => {
            ns.push({ id: `agent-${b.idx}`, type: "topoNode", draggable: false, position: { x: COL2_X, y: centerIn(b.top, b.blockH) }, data: { component: { category: "agent", type: "AI Agent", label: b.label } } });
            es.push({ id: `e-d-a${b.idx}`, source: "device", target: `agent-${b.idx}`, type: "smoothstep", style: { stroke: "#9ca3af", strokeWidth: 1.5 } });
            b.rows.forEach((row, j) => {
                const y = b.top + j * TOPO_ROW_H;
                if (row.tool) {
                    ns.push({ id: row.tool.id, type: "topoNode", draggable: false, position: { x: COL4_X, y }, data: { component: { category: "tool", type: "Tool", label: row.tool.label } } });
                    es.push({ id: `e-${row.tool.id}`, source: row.item.id, target: row.tool.id, type: "smoothstep", style: { stroke: TOOL_EDGE_COLOR, strokeWidth: 1.5 } });
                    return;
                }
                const item = row.item;
                ns.push({ id: item.id, type: "topoNode", draggable: false, position: { x: COL3_X, y }, data: { component: { category: item.cat, type: item.type, label: item.label, collectionId: item.collectionId } } });
                es.push({ id: `e-a${b.idx}-${item.id}`, source: `agent-${b.idx}`, target: item.id, type: "smoothstep", style: { stroke: item.edgeColor, strokeWidth: 1.5 } });
            });
        });

        directBlocks.forEach((b) => {
            ns.push({ id: b.item.id, type: "topoNode", draggable: false, position: { x: COL2_X, y: centerIn(b.top, b.blockH) }, data: { component: { category: b.item.cat, type: b.item.type, label: b.item.label } } });
            es.push({ id: `e-d-${b.item.id}`, source: "device", target: b.item.id, type: "smoothstep", style: { stroke: b.item.edgeColor, strokeWidth: 1.5 } });
            b.toolRows.forEach((row, j) => {
                const y = b.top + (j + 1) * TOPO_ROW_H; // row 0 is the item itself
                ns.push({ id: row.tool.id, type: "topoNode", draggable: false, position: { x: COL3_X, y }, data: { component: { category: "tool", type: "Tool", label: row.tool.label } } });
                es.push({ id: `e-${row.tool.id}`, source: b.item.id, target: row.tool.id, type: "smoothstep", style: { stroke: TOOL_EDGE_COLOR, strokeWidth: 1.5 } });
            });
        });

        return { nodes: ns, edges: es };
    }, [agents, device.endpoint, device.username, agentDetails, agentTools, mcpTools]);

    // No height passed — same fixed box the Agentic Assets page graph uses. focusNodeId opens the
    // view on the device this flyout is about, rather than fitting every agent branch at once.
    return <AssetTopologyGraph nodes={nodes} edges={edges} focusNodeId="device" />;
}

// ─── User analysis section ─────────────────────────────────────────────────────

export function UserAnalysisSection({ username, startTimestamp, endTimestamp }) {
    const [analysis, setAnalysis] = useState(null);
    const [loading, setLoading] = useState(true);

    useEffect(() => {
        if (!username) { setLoading(false); return; }
        let cancelled = false;
        setLoading(true);
        settingsApi.getUserAnalysis(username)
            .then(data => {
                if (cancelled) return;
                setAnalysis(data || null);
                setLoading(false);
            })
            .catch(() => { if (!cancelled) setLoading(false); });
        return () => { cancelled = true; };
    }, [username]);

    const sortedTopicHierarchy = useMemo(() => {
        const h = analysis?.topicHierarchy;
        if (!h || typeof h !== "object") return {};
        const entries = Object.entries(h).sort((a, b) => {
            const sumA = Object.values(a[1] || {}).reduce((s, v) => s + v, 0);
            const sumB = Object.values(b[1] || {}).reduce((s, v) => s + v, 0);
            return sumB - sumA;
        });
        return Object.fromEntries(entries);
    }, [analysis]);

    if (!username) return null;
    if (loading) return (
        <Box paddingBlockStart="2">
            <Text variant="bodySm" color="subdued">Loading user analysis...</Text>
        </Box>
    );
    if (!analysis) return null;

    const inputTokens = analysis.totalInputTokens || 0;
    const outputTokens = analysis.totalOutputTokens || 0;

    return (
        <VerticalStack gap="3">
            <Text variant="headingXs" color="subdued">User Analysis</Text>

            {analysis.aiSummary && (
                <Text variant="bodySm">{analysis.aiSummary}</Text>
            )}

            <HorizontalGrid columns={2} gap="3">
                <VerticalStack gap="1">
                    <Text variant="headingMd" as="p">{inputTokens.toLocaleString("en-US")}</Text>
                    <Text variant="bodySm" color="subdued">Input tokens</Text>
                </VerticalStack>
                <VerticalStack gap="1">
                    <Text variant="headingMd" as="p">{outputTokens.toLocaleString("en-US")}</Text>
                    <Text variant="bodySm" color="subdued">Output tokens</Text>
                </VerticalStack>
            </HorizontalGrid>

            {Object.keys(sortedTopicHierarchy).length > 0 && (
                <VerticalStack gap="2" inlineAlign="start">
                    <Divider />
                    <Text variant="headingXs" color="subdued">Topics Queried</Text>
                    <TopicsGuardrailList topicHierarchy={sortedTopicHierarchy} username={username} />
                </VerticalStack>
            )}
        </VerticalStack>
    );
}

// ─── Overview tab ─────────────────────────────────────────────────────────────

const SEV_ORDER = { critical: 0, high: 1, medium: 2, low: 3 };

function OverviewTab({ device, agents, collections, onTabChange, startTimestamp, endTimestamp, violationsTotal }) {
    const [agentTools, setAgentTools] = useState({});

    const aiAgents = useMemo(() => agents.filter(a => a.type === "AI Agent"), [agents]);

    useEffect(() => {
        if (!aiAgents.length) { setAgentTools({}); return; }
        // One batch over every agent's collections (3 requests total) rather than
        // fetchAgentBuiltinToolsData per collection per agent, which was 3 requests each — a
        // device with 10 agents across 3 collections apiece fired 90.
        const allIds = [...new Set(aiAgents.flatMap(a => a.collectionIds || []))];
        if (!allIds.length) { setAgentTools({}); return; }
        let cancelled = false;
        agenticObserveApi.fetchCollectionStiBundlesBatch(allIds)
            .then(bundles => {
                if (cancelled) return;
                const next = {};
                aiAgents.forEach((agent, idx) => {
                    const seen = new Set();
                    const tools = [];
                    (agent.collectionIds || []).forEach((id) => {
                        const b = bundles.get(typeof id === "string" ? parseInt(id, 10) : id);
                        if (!b) return;
                        buildAgentBuiltinToolsFromStis(b.stiEndpoints, b.apiInfoList, b.id, b.auditRows).forEach((tool) => {
                            if (!tool?.name || seen.has(tool.name)) return;
                            seen.add(tool.name);
                            tools.push(tool);
                        });
                    });
                    next[idx] = tools;
                });
                setAgentTools(next);
            })
            .catch(() => { if (!cancelled) setAgentTools({}); });
        return () => { cancelled = true; };
    }, [aiAgents]);

    // One batch call for every AI Agent's mcpServers/skillCount/pluginNames (context graph's
    // col3Items) instead of one fetchAgenticAssetDetail per agent — a device can show 10+ agents.
    const [agentDetails, setAgentDetails] = useState(new Map());
    useEffect(() => {
        const groupKeys = [...new Set(aiAgents.map(a => a.groupKey).filter(Boolean))];
        if (!groupKeys.length) { setAgentDetails(new Map()); return; }
        let cancelled = false;
        api.fetchAgenticAssetDetailsBatch({ groupKeys, rowType: "agent" })
            .then(byGroupKey => { if (!cancelled) setAgentDetails(byGroupKey); })
            .catch(() => { if (!cancelled) setAgentDetails(new Map()); });
        return () => { cancelled = true; };
    }, [aiAgents]);

    // Each MCP server's own tools, keyed by collection id. Fetched here rather than inside
    // AssetTopologyGraph because the graph rows are laid out here — tools need reserved rows or
    // they land on top of the next MCP's row. Covers both an agent-linked MCP (via agentDetails)
    // and a direct one hanging straight off the device (buildDeviceChildren's own collectionIds).
    const mcpCollectionIds = useMemo(() => {
        const ids = new Set();
        agentDetails.forEach(d => Object.values(d?.mcpServerCollectionIds || {}).forEach(arr => {
            if (arr?.[0]) ids.add(arr[0]);
        }));
        agents.forEach(a => { if (a.type === "MCP Server" && a.collectionIds?.[0]) ids.add(a.collectionIds[0]); });
        return [...ids];
    }, [agentDetails, agents]);

    const mcpTools = useMcpTools(mcpCollectionIds);

    const inlineToolCount = useMemo(
        () => Object.values(agentTools).reduce((n, tools) => n + (tools?.length || 0), 0),
        [agentTools],
    );
    const inlineLlmCount = aiAgents.length > 0
        ? aiAgents.filter((agent) => {
            const agentIdSet = new Set((agent.collectionIds || []).map(Number));
            const deviceId = agent.path?.[0];
            return collections.some((c) => {
                if (!agentIdSet.has(Number(c.id))) return false;
                const hostName = c.hostName || c.displayName || c.name || "";
                return hostName.includes(".ai-agent.") && extractEndpointId(hostName) === deviceId;
            });
        }).length
        : 0;

    const { aiCount, mcpCount, llmCount, totalV } = useMemo(() => ({
        aiCount:  aiAgents.length,
        mcpCount: agents.filter(a => a.type === "MCP Server").length,
        llmCount: agents.filter(a => a.type === "LLM").length + inlineLlmCount,
        // null until DeviceFlyout has the verified total (device.violations is an exact-hostName
        // join that undercounts, and can't tell "none" from "not loaded"); shown as "-" meanwhile.
        totalV: violationsTotal,
    }), [agents, aiAgents.length, inlineLlmCount, violationsTotal]);

    const osLabel = useMemo(() => {
        if (device.os === "mac") return "macOS";
        if (device.os === "windows") return "Windows";
        if (device.os === "linux") return "Linux";
        return "Unknown OS";
    }, [device.os]);

    const rawFactors = useMemo(() => computeRiskFactors(device, agents), [device, agents]);
    const factors    = useMemo(() => [...rawFactors].sort((a, b) => (SEV_ORDER[a.severity] ?? 99) - (SEV_ORDER[b.severity] ?? 99)), [rawFactors]);

    const stats = useMemo(() => {
        const rows = [
            { label: aiCount  === 1 ? "AI Agent"   : "AI Agents",   value: aiCount  },
            { label: mcpCount === 1 ? "MCP Server" : "MCP Servers", value: mcpCount },
            { label: llmCount === 1 ? "LLM"        : "LLMs",        value: llmCount },
        ];
        if (inlineToolCount > 0) {
            rows.push({ label: inlineToolCount === 1 ? "Tool" : "Tools", value: inlineToolCount });
        }
        rows.push({ label: totalV === 1 ? "Violation" : "Violations", value: totalV ?? "-" });
        return rows;
    }, [aiCount, mcpCount, llmCount, inlineToolCount, totalV]);

    const safeVal = (v) => (v && v !== "-" ? v : null);
    const deviceDetails = useMemo(() => [
        { label: "User",      value: safeVal(device.username) },
        { label: "OS",        value: osLabel },
        { label: "Last Seen", value: safeVal(device.lastTraffic) },
        device.hasPersonalAccount
            ? { label: "Account", value: "Personal account", isWarning: true }
            : { label: "Account", value: "Corporate" },
    ], [device, osLabel]);

    return (
        <Box padding="4">
            <VerticalStack gap="5">
                <HorizontalGrid columns={stats.length} gap="3">
                    {stats.map(s => (
                        <VerticalStack gap="1" key={s.label}>
                            <Text variant="heading2xl" as="p">{s.value}</Text>
                            <Text variant="bodySm" color="subdued">{s.label}</Text>
                        </VerticalStack>
                    ))}
                </HorizontalGrid>

                <VerticalStack gap="2">
                    <Text variant="headingXs" color="subdued">Context graph</Text>
                    <TopologyGraph device={device} agents={agents} agentDetails={agentDetails} agentTools={agentTools} mcpTools={mcpTools} />
                </VerticalStack>

                <VerticalStack gap="2">
                    <Text variant="headingXs" color="subdued">Risk Analysis</Text>
                    <VerticalStack gap="0">
                        {factors.map((f, i) => {
                            let handleClick;
                            if (f.type === "violation") {
                                handleClick = () => onTabChange?.(2);
                            } else if (f.type === "personal_account") {
                                // Open endpoints page with this specific device's flyout pre-opened
                                const deviceId = device.path?.[0] || device.deviceId;
                                handleClick = deviceId
                                    ? () => { window.location.href = `/dashboard/observe/endpoints?device=${encodeURIComponent(deviceId)}`; }
                                    : undefined;
                            } else if (f.type === "malicious_skill") {
                                const maliciousAgents = agents.filter(a => a.isMalicious);
                                const firstSkill = maliciousAgents[0];
                                handleClick = firstSkill
                                    ? () => { window.location.href = `/dashboard/observe/agentic-assets?asset=${encodeURIComponent(firstSkill.rawServiceName || firstSkill.endpoint)}`; }
                                    : () => { window.location.href = "/dashboard/observe/agentic-assets"; };
                            } else {
                                handleClick = undefined;
                            }
                            return (
                                <React.Fragment key={i}>
                                    {i > 0 && <Divider />}
                                    <RiskFactorRow factor={f} onClick={handleClick} />
                                </React.Fragment>
                            );
                        })}
                    </VerticalStack>
                </VerticalStack>

                <DetailGrid heading="Device Details" items={deviceDetails} columns={3} />

                <UserAnalysisSection
                    username={safeVal(device.username)}
                    startTimestamp={startTimestamp}
                    endTimestamp={endTimestamp}
                />
            </VerticalStack>
        </Box>
    );
}

// ─── Agentic Assets tab ───────────────────────────────────────────────────────

function isAgentNavigable(data) {
    if (!data) return false;
    return !!data.type; // all typed assets are navigable
}

const AGENTS_COL_DEFS = buildAgentsColDefs();

// Server-side paginated — reuses the same fetchDeviceEndpointsSummary(parentDeviceId) endpoint
// the main Endpoints grid's own tree-expand rows already call (AgenticObserveAction.java's
// buildDeviceChildren, now paginated/sorted/searched there too, so both call sites benefit).
// startTimestamp/endTimestamp is the window of the violation counts on each row. It must be the window the
// flyout's header, the table row it was opened from and its Violations tab use, or the counts inside and
// outside never match; the caller passes it, and omitting it means all time (0, 0).
export function AgenticsTab({ deviceId, startTimestamp = 0, endTimestamp = 0 }) {
    const onServerFetch = useCallback(({ sortKey, sortOrder, skip, limit, searchString }) => {
        const mongoOrder = sortOrder ? -sortOrder : -1; // AG-Grid asc/desc convention is inverted vs Mongo
        // attributeViolations: the server computes each row's violation counts itself for the window (cached
        // ~60s) — nothing account-wide is downloaded or uploaded when a device is opened.
        return api.fetchDeviceEndpointsSummary({
            parentDeviceId: deviceId,
            skip,
            limit: limit || 20,
            sortKey,
            sortOrder: mongoOrder,
            queryValue: searchString || undefined,
            attributeViolations: true,
            startTimestamp,
            endTimestamp,
        }).then((res) => ({
            value: res.rows || [],
            total: res.total || 0,
        }));
    }, [deviceId, startTimestamp, endTimestamp]);

    const handleRowClick = useCallback((e) => {
        if (!e.data) return;
        if (!isAgentNavigable(e.data)) return;
        const assetId = e.data.rawServiceName || e.data.endpoint;
        const params = new URLSearchParams({ asset: assetId, type: e.data.type });
        window.location.href = `/dashboard/observe/agentic-assets?${params}`;
    }, []);

    return (
        <AgGridTable
            key={`${deviceId}|${startTimestamp}|${endTimestamp}`}
            columnDefs={AGENTS_COL_DEFS}
            defaultColDef={GRID_DEFAULT_COL}
            onServerFetch={onServerFetch}
            serverSideRowModel
            getRowId={(params) => params.data.id}
            onRowClicked={handleRowClick}
            getRowStyle={({ data }) => isAgentNavigable(data) ? { cursor: "pointer" } : { cursor: "default" }}
            noOuterBorder
            searchPlaceholder="Search assets..."
            paginationPageSize={20}
            paginationPageSizeSelector={[20, 50, 100]}
            sideBar={{ toolPanels: ["columns", "filters"], defaultToolPanel: null }}
            domLayout="normal" />
    );
}

// ─── Violations tab ───────────────────────────────────────────────────────────

// Server-side paginated/searched/sorted — mirrors ViolationsTab.jsx's (Agentic Assets flyout)
// onServerFetch exactly, scoped by this device's own hostNames/deviceId instead of an asset's.
// claudeDeviceIds always includes this device's own id (not just hosts already seen ending in
// ".claude") so an orphan claude-config-scanner event still attributes correctly even if no real
// Claude collection has been seen for this device yet — matches the original client-side filter.
// The host-attribution part of the query, shared by the tab's grid and the flyout's header count so
// both always ask the same question. null when nothing can be attributed (no hosts, no device).
function buildDeviceViolationsArgs({ hostNames = [], deviceId, exactHosts }) {
    if (Array.isArray(exactHosts) ? !exactHosts.length : (!hostNames.length && !deviceId)) return null;

    const claudeDeviceIds = new Set(
        hostNames
            .filter(h => { const parts = h.split("."); return parts[parts.length - 1]?.toLowerCase() === "claude"; })
            .map(h => h.split(".")[0])
            .filter(Boolean)
    );
    if (deviceId) claudeDeviceIds.add(deviceId);
    const looseHostKeys = hostNames.map(h => deviceServiceKey(h)).filter(Boolean);

    return {
        hosts: exactHosts || hostNames,
        looseHostKeys: exactHosts ? [] : looseHostKeys,
        claudeDeviceIds: exactHosts ? [] : Array.from(claudeDeviceIds),
    };
}

// The real, fully-attributed total for the flyout's "Violations (N)" label. It fetches the grid's own first page
// (same query as the Violations tab, via the shared request) rather than a separate one-row query, so opening
// the tab afterwards reuses this response instead of calling the threat backend again. Resolves 0 only when
// nothing can be attributed; rejects on failure so the caller shows "unknown".
async function fetchDeviceViolationsTotal({ hostNames, deviceId, startTimestamp, endTimestamp }) {
    const args = buildDeviceViolationsArgs({ hostNames, deviceId });
    if (!args) return 0;
    const res = await fetchAgenticViolationsPageShared({ startTimestamp, endTimestamp, ...args, skip: 0, limit: FIRST_PAGE_SIZE, sort: { detectedAt: -1 } });
    return res.total ?? 0;
}

export function ViolationsTab({ hostNames = [], deviceId, startTimestamp, endTimestamp, onTotalChange, onViolationClick, columnDefs = VIOLATIONS_COL_DEFS, skillEvaluationMode, exactHosts }) {
    const onServerFetch = useCallback(({ sortKey, sortOrder, skip, limit, searchString }) => {
        const args = buildDeviceViolationsArgs({ hostNames, deviceId, exactHosts });
        if (!args) {
            onTotalChange?.(0);
            return Promise.resolve({ value: [], total: 0 });
        }

        const mongoOrder = sortOrder ? -sortOrder : -1;
        const sortBySeverity = sortKey === "severity";

        return fetchAgenticViolationsPageShared({
            startTimestamp, endTimestamp, skillEvaluationMode,
            ...args,
            skip,
            limit: limit || FIRST_PAGE_SIZE,
            sort: sortBySeverity ? { severity: mongoOrder } : { detectedAt: mongoOrder },
            sortBySeverity,
            searchText: searchString || undefined,
        }).then((res) => {
            onTotalChange?.(res.total ?? 0);
            return {
                value: res.violations.map((r) => ({
                    ...r,
                    time: r.timeEpoch ? func.formatChatTimestamp(r.timeEpoch) : "",
                })),
                total: res.total,
            };
        });
    }, [hostNames, deviceId, startTimestamp, endTimestamp, onTotalChange, skillEvaluationMode, exactHosts]);

    const handleViolationClick = useCallback((e) => {
        if (!e.data) return;
        (onViolationClick || openViolationInThreatActivity)(e.data);
    }, [onViolationClick]);

    return (
        <AgGridTable
            key={deviceId}
            columnDefs={columnDefs}
            defaultColDef={GRID_DEFAULT_COL}
            onServerFetch={onServerFetch}
            serverSideRowModel
            getRowId={(params) => params.data.refId || `${params.data.host}-${params.data.timeEpoch}-${params.data.title}`}
            onRowClicked={handleViolationClick}
            getRowStyle={() => ({ cursor: "pointer" })}
            noOuterBorder
            searchPlaceholder="Search violations..."
            paginationPageSize={FIRST_PAGE_SIZE}
            paginationPageSizeSelector={[20, 50, 100]}
            sideBar={{ toolPanels: ["columns", "filters"], defaultToolPanel: null }}
            domLayout="normal" />
    );
}

// ─── Main DeviceFlyout ────────────────────────────────────────────────────────

export default function DeviceFlyout({ device, agents, show, onClose, onAgentClick, deviceHostNames = [], collections = [], startTimestamp, endTimestamp }) {
    const [selectedTab, setSelectedTab] = useState(0);
    const deviceId = device?.path?.[0] || device?.deviceId;
    // The real violations total (the Violations tab's own query), null until known. device.violations
    // is an exact-hostName join that undercounts and reads 0 for both "none" and "not loaded", so it is
    // never shown — labels stay bare/"-" until this is verified. Reset per device so a stale total
    // never carries over to the next one.
    const [violationsTotal, setViolationsTotal] = useState(null);
    const hostNamesKey = deviceHostNames.join("|");
    useEffect(() => {
        setViolationsTotal(null);
        if (!deviceId) return;
        let cancelled = false;
        fetchDeviceViolationsTotal({ hostNames: deviceHostNames, deviceId, startTimestamp, endTimestamp })
            .then((total) => { if (!cancelled) setViolationsTotal(total); })
            .catch((e) => {
                // eslint-disable-next-line no-console
                console.error("fetchDeviceViolationsTotal failed:", e);
            });
        return () => { cancelled = true; };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [deviceId, hostNamesKey, startTimestamp, endTimestamp]);

    // Minimal identity only — the MCP agent resolves this device's collections and fetches
    // its endpoints/components/violations on demand via akto_agentic_asset_details (deviceId).
    const chatMetadata = useMemo(() => buildAgenticObserveChatMetadata("device", {
        deviceEndpoint: device?.endpoint,
        deviceId: device?.path?.[0],
    }), [device]);

    const tabs = useMemo(() => {
        if (!device) return [];
        return [
            { id: "overview",   content: "Overview" },
            { id: "assets",     content: `Agentic Assets (${(agents || []).length})` },
            { id: "violations", content: violationsTotal == null ? "Violations" : `Violations (${violationsTotal})` },
        ];
    }, [device, agents, violationsTotal]);

    if (!device) return null;

    return (
        <AgenticFlyoutShell
            show={show}
            width={800}
            header={
                <>
                    <FlyoutBreadcrumb
                        items={[{ label: device.username && device.username !== "-" ? device.username : device.endpoint, badge: device.riskScore, badgeFactors: device.riskScoreFactors }]}
                        onClose={onClose}
                    />
                    <Box paddingInlineStart="1" paddingInlineEnd="1">
                        <Tabs tabs={tabs} selected={selectedTab} onSelect={setSelectedTab} />
                    </Box>
                    <Divider />
                </>
            }
            footer={
                <AiChatSection
                    placeholder="Ask anything about this device..."
                    resetKey={device?.endpoint}
                    conversationType="AGENTIC_OBSERVE"
                    chatMetadata={chatMetadata}
                />
            }
        >
            <Box padding="2" style={{ flex: 1, minHeight: 0, overflowY: "auto", display: "flex", flexDirection: "column" }}>
                {selectedTab === 0 && <OverviewTab device={device} agents={agents || []} collections={collections} onTabChange={setSelectedTab} startTimestamp={startTimestamp} endTimestamp={endTimestamp} violationsTotal={violationsTotal} />}
                {selectedTab === 1 && <AgenticsTab deviceId={deviceId} startTimestamp={startTimestamp} endTimestamp={endTimestamp} />}
                {selectedTab === 2 && <ViolationsTab hostNames={deviceHostNames} deviceId={deviceId} startTimestamp={startTimestamp} endTimestamp={endTimestamp} onTotalChange={setViolationsTotal} />}
            </Box>
        </AgenticFlyoutShell>
    );
}
