import React, { useCallback, useEffect, useMemo, useReducer, useRef, useState } from "react";
import { useNavigate, useLocation } from "react-router-dom";
import { produce } from "immer";
import {
    ActionList,
    Badge,
    Box,
    Button,
    Card,
    HorizontalGrid,
    HorizontalStack,
    Icon,
    Modal,
    Popover,
    RadioButton,
    Tabs,
    Text,
    TextField,
    Tooltip,
    VerticalStack,
} from "@shopify/polaris";
import { FileMinor } from "@shopify/polaris-icons";

import PageWithMultipleCards from "@/apps/dashboard/components/layouts/PageWithMultipleCards";
import SpinnerCentered from "@/apps/dashboard/components/progress/SpinnerCentered";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import DonutChart from "@/apps/dashboard/components/shared/DonutChart";
import InfoTooltipIcon from "@/apps/dashboard/components/shared/InfoTooltipIcon";
import AgenticStatsCard from "@/apps/dashboard/pages/observe/agentic/AgenticStatsCard";
import AgenticTopListCard from "@/apps/dashboard/pages/observe/agentic/AgenticTopListCard";
import AssetIcon from "@/apps/dashboard/pages/observe/agentic/AssetIcon";
import { SeverityBadge } from "@/apps/dashboard/pages/observe/agentic/AgenticCellRenderers";
import { OsIcon, TYPE_CLASS_MAP } from "@/apps/dashboard/pages/observe/agentic/DeviceEndpoints";
import func from "@/util/func";
import DateRangeFilter from "@/apps/dashboard/components/layouts/DateRangeFilter";
import PersistStore from "@/apps/main/PersistStore";
import SessionStore from "@/apps/main/SessionStore";
import LocalStore from "@/apps/main/LocalStorageStore";
import guardrailApi from "@/apps/dashboard/pages/guardrails/api";
import { buildApprovedByPolicy, isServerApproved } from "@/apps/dashboard/pages/guardrails/utils";
import { resolveComplianceClauseMap, isBackfillRefId, loadGuardrailComplianceMap, formatActorId, actorIdDisplayText } from "@/apps/dashboard/pages/threat_detection/utils/formatUtils";
import { downloadMaliciousEventsAsJson, downloadMaliciousEventsAsCsv } from "@/apps/dashboard/pages/threat_detection/utils/exportEvents";
import NewLayoutTooltip from "@/apps/dashboard/pages/observe/agentic/NewLayoutTooltip";
import { isEndpointSecurityCategory, isAgenticSecurityCategory } from "@/apps/main/labelHelper";

import { fetchEndpointShieldUsernameMap, getUsernameForCollection } from "@/apps/dashboard/pages/observe/api_collections/endpointShieldHelper";
import { formatDisplayName, isKnownAiAgentTag } from "@/apps/dashboard/pages/observe/agentic/mcpClientHelper";
import { extractServiceName } from "@/apps/dashboard/pages/observe/agentic/constants";

import TitleWithInfo from "@/apps/dashboard/components/shared/TitleWithInfo";
import P95LatencyGraph from "@/apps/dashboard/components/charts/P95LatencyGraph";
import threatDetectionApi from "@/apps/dashboard/pages/threat_detection/api";
import { ActivityGroupBadges, ActivityGroupingToggle, expandToGroupEvents as expandRowsToEvents } from "@/apps/dashboard/pages/threat_detection/utils/activityGroups";
import { dateRangeFromSearchParams, fetchEndpointViolationCounts } from "@/apps/dashboard/pages/threat_detection/utils/threatDashboardUtils";
import { getDashboardCategory, mapLabel } from "@/apps/main/labelHelper";
import ViolationFlyout from "./ViolationFlyout";
import SkippedChecksTable, { SKIPPED_CHECKS_TAB, skippedChecksEnabled } from "@/apps/dashboard/pages/guardrails/components/SkippedChecksTable";
import { HumanApprovalActions, HumanApprovalTabLabel, HumanResponseBadge, humanApprovalTabAccessibilityLabel, isHumanApprovalPending } from "./ViolationFlyoutSections";
import { coerceToText, sanitizeDisplayText, extractPromptBody, isEmptyJsonText, normalizeReasonPunctuation, parseActivityResponse } from "./violationsData";
import AdvancedPayloadSearch from "./AdvancedPayloadSearch";
import { addAdvancedFilter, filterFromEditorSelection, toLatestApiOrigRegex } from "./attributeSearch";
import InsightsFlyout from "@/apps/dashboard/pages/observe/agentic/insights/InsightsFlyout";
import InsightsEntryButton from "@/apps/dashboard/pages/observe/agentic/insights/InsightsEntryButton";
import useInsightsEntryPoint from "@/apps/dashboard/pages/observe/agentic/insights/useInsightsEntryPoint";
import { INSIGHT_GROUP } from "@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers";
import { usePermissions } from "@/util/permissions";
import AllowedAction from "@/apps/dashboard/components/shared/AllowedAction";
import ViolationStatusBadge from "@/apps/dashboard/components/shared/ViolationStatusBadge";
import GuardrailActionBadge, { guardrailActionLabel } from "@/apps/dashboard/components/shared/GuardrailActionBadge";
import ReviewCaseModal from "@/apps/dashboard/pages/guardrails/components/ReviewCaseModal";
import useCaseOwners from "@/apps/dashboard/pages/threat_detection/utils/useCaseOwners";
import { UNASSIGNED_OWNER, CASE_NOTES_FILTER_CHOICES, applyCaseUpdate, caseFilterRequestParams, ownerLabel, ownerOptionLabel, truncateText } from "@/apps/dashboard/pages/threat_detection/utils/caseManagement";

// ─── Method → display type mapping ──────────────────────────────────────────────

const METHOD_TO_TYPE = {
    POST: "Prompt",
    SKILL: "Skill",
    TOOL: "Tool",
    CONFIG: "Config",
    LLM: "LLM",
};

// ─── Cell renderers ─────────────────────────────────────────────────────────────

function TypeCellRenderer({ value }) {
    if (!value) return null;
    return (
        <Box as="span" className={TYPE_CLASS_MAP[value] || "agentic-type-DEFAULT"}>
            <Badge size="small">{value}</Badge>
        </Box>
    );
}

function detectOs(host) {
    if (!host) return null;
    const h = host.toLowerCase();
    if (h.includes("mac")) return "mac";
    if (h.includes("windows")) return "windows";
    if (h.includes("linux")) return "linux";
    return null;
}

function getClaudeInferenceHookClient(host) {
    // MCP hosts use <hook>.<client>.<server>, while model traffic uses <hook>.ai-agent.<client>.
    const match = host?.match(/^inference-hook-[^.]+\.(?:ai-agent\.)?(claude-app|cowork|claude[-_]cowork)(?=\.|$)/i);
    if (!match) return null;
    return match[1].toLowerCase() === "claude-app" ? "claude-app" : "claude_cowork";
}

const MCP_TOOL_RPC_PATH = /^\/(?:mcp\/)?tools\/(?:call|list)(?=[/?#]|$)/i;

// MCP tool calls from an AI agent come from <device>.<client>.<server>: the agent is the asset, the server is what gets approved.
// Argus hosts are real service hostnames, never in this format.
function getMcpToolRpcAgent(host, url, inferenceHookClient) {
    if (!host || !MCP_TOOL_RPC_PATH.test(url || "")) return null;
    // Inference-hook servers are internal ids (Cowork's workspace sandbox, connector UUIDs), so only the agent is readable.
    if (inferenceHookClient) return { agent: inferenceHookClient, server: null };
    const parts = host.split(".");
    if (isAgenticSecurityCategory() || parts.length < 3 || extractServiceName(host) === host) return null;
    return isKnownAiAgentTag(parts[1]) ? { agent: parts[1], server: parts.slice(2).join(".") } : null;
}

function getAssetServiceName(raw) {
    if (!raw) return null;
    const inferenceHookClient = getClaudeInferenceHookClient(raw);
    if (inferenceHookClient) return inferenceHookClient;
    const hex = raw.match(/^[0-9a-f]{32}\.(.+)$/i);
    if (hex) return hex[1].split('.')[0];
    // Argus uses the full service hostname. Treating it as device.source.service
    // would group unrelated hosts like api.langchain.com and api.anthropic.com under "Com".
    if (isAgenticSecurityCategory()) return raw;
    const parts = raw.split('.');
    return parts.length === 2 ? parts[1] : extractServiceName(raw);
}

export function formatAssetDisplayName(raw) {
    if (!raw) return null;
    return formatDisplayName(getAssetServiceName(raw));
}

function AssetCellRenderer({ value, data }) {
    if (!value) return null;
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <AssetIcon type={null} assetTagValue={data?.agenticAssetTag || value} size={24} />
            <Box width="100%" overflowX="hidden">
                <Text variant="bodySm" fontWeight="medium" truncate>{value}</Text>
            </Box>
        </HorizontalStack>
    );
}

function SeverityCellRenderer({ value }) {
    if (!value) return null;
    return <SeverityBadge severity={value} />;
}

function violationUser(host, usernameMap) {
    const user = getUsernameForCollection({ displayName: host }, usernameMap);
    return user && user !== "-" ? user : host?.split(".")[0] || "-";
}

function UserCellRenderer({ value, data }) {
    if (!value) return null;
    const os = detectOs(data?.userHost);
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <AssetIcon type="OS" assetTagValue={os} size={20} />
            <Box minWidth="0" overflowX="hidden">
                <Text variant="bodySm" fontWeight="medium" truncate>{value}</Text>
            </Box>
        </HorizontalStack>
    );
}

function ActorCellRenderer({ value }) {
    return formatActorId(value, { variant: "bodySm" });
}

function RuleViolatedCellRenderer({ value }) {
    if (!value || value === "-") return <Text variant="bodySm" color="subdued">-</Text>;
    return <Text variant="bodySm" truncate>{value}</Text>;
}

// Frameworks only (not every clause) - the flyout shows the full clause list per framework.
function ComplianceCellRenderer({ data }) {
    const frameworks = Object.keys(data?.complianceMap || {});
    if (frameworks.length === 0) return <Text variant="bodySm" color="subdued">-</Text>;
    const [first, ...rest] = frameworks;
    return (
        <HorizontalStack gap="1" wrap={false} blockAlign="center">
            <Badge size="small">{first}</Badge>
            {rest.length > 0 && (
                <Tooltip content={rest.join(", ")} dismissOnMouseOut>
                    <Badge size="small">{`+${rest.length}`}</Badge>
                </Tooltip>
            )}
        </HorizontalStack>
    );
}

function ActionCellRenderer({ value, data }) {
    const isBackfill = isBackfillRefId(data?.refId);
    if (!value && !isBackfill) return null;
    return (
        // One tag only: Backfill replaces the action badge.
        isBackfill
            ? <Badge size="small" status="info">Backfill</Badge>
            : <GuardrailActionBadge action={value} />
    );
}

function RiskScoreCellRenderer({ value }) {
    if (value == null || value === "") return null;
    return <Text variant="bodySm">{value}</Text>;
}

function ReasonCellRenderer({ value }) {
    if (!value) return <Text variant="bodySm" color="subdued">-</Text>;
    return (
        <div style={{ width: "100%", minWidth: 0, overflow: "hidden" }}>
            <Tooltip content={value} dismissOnMouseOut width="wide">
                <div
                    style={{
                        width: "100%",
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                        whiteSpace: "nowrap",
                    }}
                >
                    <Text variant="bodySm" as="span">{value}</Text>
                </div>
            </Tooltip>
        </div>
    );
}

// Needs Approval tab only. Stops the click from bubbling into the row's onRowClicked (which
// would otherwise open the ViolationFlyout instead of the approve modal).
function ApproveCellRenderer({ data, onApprove }) {
    const { canCall } = usePermissions();
    return (
        <div onClick={(e) => e.stopPropagation()}>
            <AllowedAction allowed={canCall("api/approveServerForPolicy")}>
                <Button size="slim" onClick={() => onApprove?.(data)}>Approve</Button>
            </AllowedAction>
        </div>
    );
}

const HUMAN_RESPONSE = { PENDING: "PENDING", APPROVED: "APPROVED", BLOCKED: "BLOCKED" };

function StatusCellRenderer({ value }) {
    return <ViolationStatusBadge status={value} />;
}

// ─── Column definitions ─────────────────────────────────────────────────────────

const DEFAULT_COL_DEF = {
    sortable: true,
    resizable: true,
    filter: false,
    cellStyle: { display: "flex", alignItems: "center" },
};

function HumanResponseCellRenderer({ value, data, onHumanApproval }) {
    const { canCall } = usePermissions();
    const response = data?.humanResponse ?? value;
    const pending = isHumanApprovalPending(response);
    return (
        <div onClick={(e) => e.stopPropagation()} style={{ display: "flex", alignItems: "center", gap: 8, minWidth: 0 }}>
            <HumanResponseBadge response={response} />
            {pending && (
                <HumanApprovalActions
                    pending
                    subtle
                    allowed={canCall("api/updateMaliciousEventStatus")}
                    onApprove={() => onHumanApproval?.(data, "APPROVED")}
                    onBlock={() => onHumanApproval?.(data, "BLOCKED")}
                />
            )}
        </div>
    );
}

// Column defs are built dynamically so we can inject backend filter values. showApprove/onApprove
// add the Needs Approval tab's Action column. On Human Approval the Status column is
// pending/approved/blocked (every row already has event status HUMAN_APPROVAL).
// A grouped activity (same prompt from the same Bedrock caller) shows how many events it holds.
function DetectedCellRenderer({ value, data }) {
    const time = value != null ? func.epochToDateTime(value) : "";
    if (!(data?.groupCount > 1)) return time;
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <span>{time}</span>
            <ActivityGroupBadges count={data.groupCount} firstDetectedAt={data.groupFirstDetectedAt} lastDetectedAt={value} policies={data.groupFilterIds} />
        </HorizontalStack>
    );
}

// Skill and Config events already have their own tabs, so they are not offered here.
const TYPE_FILTER_ACCOUNT_ID = 1791484402;
const typeFilterEnabled = () => isEndpointSecurityCategory() && Number(window.ACTIVE_ACCOUNT) === TYPE_FILTER_ACCOUNT_ID;

// Content access is audited only for Argus and Atlas, not API Security.
const revealRequired = () => isEndpointSecurityCategory() || isAgenticSecurityCategory();

const AGENTIC_TYPE_FILTER_VALUES = ["Prompt", "Tool", "Resource"];
const ACTION_FILTER_LABELS = { block: "Blocked", alert: "Alert", flag: "Flagged" };

// The Owner and Notes columns of the Under Review tab, each with its filter. caseOwners are the account's members.
function buildCaseColDefs(caseOwners) {
    return [
        {
            field: "caseOwner",
            headerName: "Owner",
            minWidth: 160,
            sortable: false,
            // Owners with cases on this page may not be members any more; the filter offers members and Unassigned.
            valueFormatter: (p) => (p.value ? ownerLabel(p.value, caseOwners) : "Unassigned"),
            filter: "agSetColumnFilter",
            filterParams: {
                values: [UNASSIGNED_OWNER, ...caseOwners.map((o) => o.login)],
                valueFormatter: (p) => (p.value === UNASSIGNED_OWNER ? "Unassigned" : ownerOptionLabel(caseOwners.find((o) => o.login === p.value) || { login: p.value })),
            },
        },
        {
            field: "caseNotes",
            headerName: "Notes",
            minWidth: 220,
            sortable: false,
            valueFormatter: (p) => truncateText(p.value, 100),
            tooltipValueGetter: (p) => p.value || undefined,
            filter: "agSetColumnFilter",
            filterParams: {
                values: CASE_NOTES_FILTER_CHOICES.map((c) => c.value),
                valueFormatter: (p) => CASE_NOTES_FILTER_CHOICES.find((c) => c.value === p.value)?.label || p.value,
            },
        },
    ];
}

// caseColumnOwners: the account's members when the Under Review tab (which has the case columns) is open, else null.
function buildColDefs(filterValues, showApprove, onApprove, isHumanApprovalTab, onHumanApproval, hideTypeFilter, caseColumnOwners) {
    const humanStatusCol = {
        field: "humanResponse",
        headerName: "Status",
        minWidth: 220,
        sortable: false,
        cellRenderer: HumanResponseCellRenderer,
        cellRendererParams: { onHumanApproval },
    };
    const eventStatusCol = {
        field: "_status",
        headerName: "Status",
        minWidth: 110,
        sortable: false,
        cellRenderer: StatusCellRenderer,
    };
    const cols = [
        ...(isHumanApprovalTab ? [humanStatusCol] : []),
        {
            field: "detected",
            headerName: isHumanApprovalTab ? "Reported" : "Detected",
            minWidth: 150,
            valueFormatter: p => p.value != null ? func.epochToDateTime(p.value) : "",
            cellRenderer: DetectedCellRenderer,
            // Most recent first by default. Declared here (rather than defaulting inside
            // onServerFetch) so the header's sort indicator matches what's actually requested.
            sort: "desc",
        },
        {
            field: "type",
            headerName: "Type",
            minWidth: 100,
            sortable: false,
            ...(typeFilterEnabled() && !hideTypeFilter ? { filter: "agSetColumnFilter", filterParams: { values: AGENTIC_TYPE_FILTER_VALUES } } : {}),
            cellRenderer: TypeCellRenderer,
        },
        {
            field: "severity",
            headerName: "Severity",
            minWidth: 110,
            filter: "agSetColumnFilter",
            filterParams: { values: ["CRITICAL", "HIGH", "MEDIUM", "LOW"] },
            cellRenderer: SeverityCellRenderer,
            // Not sorted by default (detected is) — asc here would mean ascending severityRank,
            // and the backend ranks CRITICAL as 1, so clicking this header still ranks Critical first.
        },
        // Under Review: the case's owner and notes, each with a filter.
        ...(caseColumnOwners ? buildCaseColDefs(caseColumnOwners) : []),
        // Atlas: username from Endpoint Shield metadata. Argus: identity actor (IAM ARN, etc.),
        // distinct from the Agentic Asset column.
        ...(isEndpointSecurityCategory() ? [{
            field: "user",
            headerName: "User",
            minWidth: 140,
            filter: "agSetColumnFilter",
            filterParams: { values: filterValues.users },
            cellRenderer: UserCellRenderer,
        }] : []),
        ...(isAgenticSecurityCategory() ? [{
            field: "actor",
            headerName: "Actor",
            minWidth: 160,
            sortable: false,
            filter: "agSetColumnFilter",
            filterParams: {
                values: filterValues.actors || [],
                valueFormatter: (p) => actorIdDisplayText(p.value),
            },
            cellRenderer: ActorCellRenderer,
        }] : []),
        ...((isEndpointSecurityCategory() || isAgenticSecurityCategory()) ? [{
            field: "reason",
            headerName: "Reason",
            width: 200,
            minWidth: 120,
            suppressAutoSize: true,
            resizable: true,
            sortable: false,
            wrapText: false,
            cellRenderer: ReasonCellRenderer,
            cellStyle: { display: "flex", alignItems: "center", overflow: "hidden" },
        }, {
            field: "evidenceLine",
            headerName: "Evidence",
            width: 220,
            minWidth: 120,
            suppressAutoSize: true,
            resizable: true,
            sortable: false,
            wrapText: false,
            cellRenderer: ReasonCellRenderer,
            cellStyle: { display: "flex", alignItems: "center", overflow: "hidden" },
        }, {
            field: "riskScore",
            headerName: "Risk score",
            minWidth: 130,
            filter: "agNumberColumnFilter",
            filterParams: {
                filterOptions: ["equals", "greaterThan", "lessThan"],
                maxNumConditions: 1,
            },
            cellRenderer: RiskScoreCellRenderer,
            valueFormatter: p => (p.value == null || p.value === "") ? "" : String(p.value),
        }] : []),
        {
            field: "agenticAsset",
            headerName: "Agentic Asset",
            minWidth: 160,
            sortable: false,
            ...(isEndpointSecurityCategory() ? { filter: "agSetColumnFilter", filterParams: { values: filterValues.assetLabels || [] } } : {}),
            cellRenderer: AssetCellRenderer,
        },
        {
            field: "action",
            headerName: "Actions",
            minWidth: 110,
            sortable: false,
            ...(isEndpointSecurityCategory() ? {
                filter: "agSetColumnFilter",
                filterParams: {
                    values: Object.keys(ACTION_FILTER_LABELS),
                    valueFormatter: (p) => ACTION_FILTER_LABELS[p.value] || p.value,
                },
            } : {}),
            cellRenderer: ActionCellRenderer,
        },
        {
            field: "policyName",
            headerName: "Policy Triggered",
            minWidth: 160,
            filter: "agSetColumnFilter",
            filterParams: { values: filterValues.subCategory || [] },
        },
        {
            field: "violation",
            headerName: "Rule Violated",
            minWidth: 150,
            sortable: false,
            cellRenderer: RuleViolatedCellRenderer,
        },
        {
            field: "complianceMap",
            headerName: "Compliance",
            minWidth: 140,
            sortable: false,
            cellRenderer: ComplianceCellRenderer,
        },
        ...(!isHumanApprovalTab ? [eventStatusCol] : []),
    ];
    if (showApprove) {
        cols.push({
            field: "_approve",
            headerName: "Action",
            minWidth: 110,
            sortable: false,
            cellRenderer: ApproveCellRenderer,
            cellRendererParams: { onApprove },
        });
    }
    return cols;
}

// scaleUpToFitGridWidth proportionally stretches columns after content-sizing so they fill the
// grid width — without it, tabs whose rows all have short/uniform values (e.g. Misconfigured
// Settings: every row is "Codex" / "codex_config_risk" / "High") size narrower than the grid and
// leave a blank gutter after the last column.
const AUTO_SIZE_STRATEGY = { type: "fitCellContents", scaleUpToFitGridWidth: true };

// ─── Data helpers ────────────────────────────────────────────────────────────────

const SEVERITY_COLORS = {
    CRITICAL: "#DF2909",
    HIGH: "#FED3D1",
    MEDIUM: "#FFD79D",
    LOW: "#E4E5E7",
};

const STATUS_COLORS = {
    OPEN: "#9642FC",
    UNDER_REVIEW: "#637381",
    IGNORED: "#F5C451",
};

const TYPE_COLORS = {
    Prompt: "#5BC0DE",
    Skill: "#C4CDD5",
    Config: "#F5C451",
    Vulnerability: "#E8826E",
    Tool: "#A4E8C4",
    "Tool Call": "#A4E8C4",
    Resource: "#B4A7D6",
    LLM: "#F4A09C",
    Other: "#E4E5E7",
};

function parseMetadata(raw) {
    if (!raw) return {};
    if (typeof raw === "object") return raw;
    try { return JSON.parse(raw); } catch {}
    const result = {};
    for (const line of raw.split('\n')) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        const colonIdx = trimmed.indexOf(':');
        if (colonIdx < 1) continue;
        const key = trimmed.slice(0, colonIdx).trim();
        let val = trimmed.slice(colonIdx + 1).trim();
        if (val.startsWith('"') && val.endsWith('"')) val = val.slice(1, -1).replace(/\\"/g, '"');
        result[key] = val;
    }
    return result;
}

function parseStoredRiskScore(meta) {
    const raw = meta?.riskScore ?? meta?.risk_score;
    if (raw == null || raw === "") return null;
    const n = Number(raw);
    return Number.isFinite(n) ? n : null;
}

function parseAktoPayload(payloadStr) {
    if (!payloadStr) return {};
    try {
        const outer = JSON.parse(payloadStr);
        const safeJson = s => { try { return JSON.parse(s); } catch { return null; } };
        const reqStr = outer.requestPayload || outer.request_body;
        const respStr = outer.responsePayload || outer.response_body;
        const req = reqStr ? safeJson(reqStr) : null;
        const { resp } = parseActivityResponse(respStr);
        return { req, resp, raw: outer };
    } catch { return {}; }
}

function deriveSkillOrToolName(url) {
    if (!url) return null;
    const skillMatch = url.match(/\/skills\/([^/?#]+)/i);
    if (skillMatch) return skillMatch[1];
    // MCP JSON-RPC paths (/tools/call/<tool>, /mcp/tools/call): the verb is never the asset; no tool name falls back to the host.
    const rpcMatch = url.match(/\/tools\/(?:call|list)(?:\/([^/?#]+))?(?=[?#]|\/?$)/i);
    if (rpcMatch) return rpcMatch[1] || null;
    const toolMatch = url.match(/\/tools\/([^/?#]+)/i);
    if (toolMatch) return toolMatch[1];
    const mcpToolMatch = url.match(/\/mcp\/([^/?#]+)/i);
    if (mcpToolMatch) return mcpToolMatch[1];
    return null;
}

function deriveAgenticType(url, method) {
    const lower = (url || "").toLowerCase();
    if (lower.startsWith("/vulnerable-apps/"))                         return "Vulnerability";
    if (lower.includes("tool"))                                        return "Tool";
    if (lower.includes("skill"))                                       return "Skill";
    if (lower.includes("resource"))                                    return "Resource";
    if (lower.includes("prompt"))                                      return "Prompt";
    if (lower.includes("config") || lower.includes("setting"))        return "Config";
    if (lower.includes("mcp") || lower.includes("server"))            return "Tool";
    if (lower.includes("message") || lower.includes("completion") || lower.includes("chat")) return "Prompt";
    const m = method ? String(method).toUpperCase() : null;
    return METHOD_TO_TYPE[m] || "Prompt";
}

// Transform a single backend event into a table row.
// Kept lightweight — runs only on the current page of results (not all data).
// Skills Evaluations / Misconfigured Settings partitions (Atlas/ENDPOINT only): "only" on their own
// tab, "exclude" on Active (both at once, so Active shows neither) - same convention as
// SusDataTable.jsx. Backend applies these only when contextSource === ENDPOINT; undefined (no-op)
// for Agentic accounts or the other tabs. Shared by the grid and the summary cards so a card never
// counts rows its click-through can't show.
function evaluationModesForTab(tab) {
    if (!isEndpointSecurityCategory()) return { skillEvaluationMode: undefined, configEvaluationMode: undefined };
    return {
        skillEvaluationMode: tab === "skills_evaluations" ? "only" : (tab === "active" ? "exclude" : undefined),
        configEvaluationMode: tab === "misconfigured_settings" ? "only" : tab === "vulnerable_apps" ? "vulnApps" : (tab === "active" ? "exclude" : undefined),
    };
}

function transformEvent(event, collectionsMap, usernameMap, guardrailComplianceMap) {
    const meta = parseMetadata(event.metadata);
    // typeLabel (request-shape, from the actual URL/method) drives the Type column and the
    // flyout's Values tab extraction - not the policy name, which is user-editable
    // text and would misclassify (or dump into "Other") the moment someone renames a policy.
    const typeLabel = deriveAgenticType(event.url, event.method);
    // a vulnerable-apps alert comes from the CVE scan, so there is no policy to name
    const policyName = typeLabel === "Vulnerability" ? "-" : (meta.rule_violated || meta.npolicy_name || event.filterId || "-");

    const { req: reqPayload, resp: respPayload, raw: rawPayload } = parseAktoPayload(event.payload);
    const rawBehaviour = respPayload?.error?.data?.behaviour || meta.behaviour || meta.nbehaviour || null;
    const action = guardrailActionLabel(rawBehaviour);

    const rawHost = event.host || event.actor || null;
    const rawAsset = collectionsMap?.[event.apiCollectionId] || meta.agenticAsset || meta.agentName || event.host || null;
    const inferenceHookClient = getClaudeInferenceHookClient(event.host);
    const toolRpc = getMcpToolRpcAgent(event.host, event.url, inferenceHookClient);
    const toolRpcAgent = toolRpc?.agent;
    const agenticAssetTag = toolRpcAgent || inferenceHookClient || getAssetServiceName(rawAsset);
    const skillOrToolName = toolRpcAgent ? null : deriveSkillOrToolName(event.url);

    const isPromptOrTool = typeLabel === "Prompt" || typeLabel === "Tool";
    // extractPromptBody unpacks a chat-shaped body ({messages: [...]}) to the actual last user
    // message instead of dumping raw {"messages":[{"role":"user",...}]} JSON. Tool events store
    // the request payload flat (reqPayload *is* the tool args, e.g. {file_path, content}) rather
    // than wrapped in a {body: ...} envelope, so it finds nothing for those - fall back to the
    // whole object. And when requestPayload fails to JSON.parse at all (e.g. a captured tool
    // call whose command text breaks JSON escaping), reqPayload is null even though the raw
    // string has real content - fall back to that raw string rather than showing nothing.
    const primaryValueRaw = coerceToText(isPromptOrTool
        ? (extractPromptBody(reqPayload) ?? (typeLabel === "Tool" ? reqPayload : null) ?? rawPayload?.requestPayload ?? null)
        : typeLabel === "Skill" ? (respPayload?.evidence || null) : (reqPayload?.evidence || null));
    // An empty {}/[] carries no useful info - treat it the same as nothing captured rather
    // than showing the literal "{}" in the Evidence column.
    const primaryValue = isEmptyJsonText(primaryValueRaw) ? "" : sanitizeDisplayText(primaryValueRaw, 300);

    return {
        id: event.id,
        apiCollectionId: event.apiCollectionId,
        url: event.url,
        // Only link the asset when its collection actually resolves - events can carry ids that
        // aren't in api_collections, and the inventory page spins forever on those.
        assetLinkable: !!collectionsMap?.[event.apiCollectionId],
        detected: event.timestamp,
        // Raw filterId/host/behaviour kept as explicit fields (not just folded into policyName/user)
        // for the Needs Approval tab's client-side filter and "Approve server" action, which need
        // the exact values the backend expects (approveServerForPolicy takes policyName + serverId).
        filterId: event.filterId,
        // refId/eventType: same fields SusDataTable uses to deep-link into fetchMaliciousRequest -
        // lets the flyout fetch the full captured request/response when row.payload is empty.
        refId: event.refId,
        traceId: event.traceId || "",
        eventType: event.eventType,
        host: rawHost,
        behaviourRaw: rawBehaviour,
        type: typeLabel,
        violation: meta.rule_violated || meta.nrule_violated || meta.nruleViolated || event.subCategory || event.filterId || "-",
        severity: (event.severity || "HIGH").toUpperCase(),
        // Same resolver the old UI and the flyout use, so the column, the flyout and the
        // compliance report all agree on a row's clauses.
        complianceMap: resolveComplianceClauseMap(event, true, {}, guardrailComplianceMap || {}),
        // Request-derived only - never falls back to meta.reason (a response/guardrail
        // explanation), which would show up as if it were the captured request content.
        evidenceText: primaryValue || "-",
        evidenceLine: event.evidenceLine || "",
        // Case management (events marked for review): owner login, notes, and the status/owner/notes history.
        caseOwner: event.caseOwner || "",
        caseNotes: event.caseNotes || "",
        caseTimeline: event.caseTimeline || [],
        riskScore: parseStoredRiskScore(meta),
        reason: normalizeReasonPunctuation(meta.reason || meta.nreason) || "",
        actor: event.actor || "",
        user: violationUser(rawHost, usernameMap),
        userHost: rawHost,
        agenticAsset: skillOrToolName || (agenticAssetTag ? formatDisplayName(agenticAssetTag) : null),
        agenticAssetRaw: rawAsset,
        agenticAssetTag: skillOrToolName ? (typeLabel === "Skill" ? "skill" : typeLabel === "Tool" ? "tool" : agenticAssetTag) : agenticAssetTag,
        // The column names the agent for MCP tool calls; approvals target the host, so name its server.
        agenticAssetServer: toolRpc?.server ? formatDisplayName(toolRpc.server) : null,
        action,
        policyName,
        _status: event.status || "ACTIVE",
        payload: event.payload || null,
        metadata: event.metadata || null,
        sessionId: event.sessionId || null,
        deviceId: rawHost,
        remediation: event.remediation || null,
        humanResponse: String(event.humanResponse || HUMAN_RESPONSE.PENDING).toUpperCase(),
        groupCount: event.groupCount || 0,
        groupFirstDetectedAt: event.groupFirstDetectedAt || null,
        groupEventIds: event.groupEventIds || [],
        groupFilterIds: event.groupFilterIds || [],
    };
}

// ─── Dashboard summary section ───────────────────────────────────────────────────

function useSummaryRequest(fetchData, refresh) {
    const [state, setState] = useState({ data: null, loading: true, error: false });
    useEffect(() => {
        let cancelled = false;
        setState({ data: null, loading: true, error: false });
        Promise.resolve().then(fetchData).then(
            data => { if (!cancelled) setState({ data, loading: false, error: false }); },
            () => { if (!cancelled) setState({ data: null, loading: false, error: true }); },
        );
        return () => { cancelled = true; };
    }, [fetchData, refresh]);
    return state;
}

function useViolationsSummary({ startTimestamp, endTimestamp, status, skillEvaluationMode, configEvaluationMode, endpoint, agentic, refresh }) {
    const fetchSeverity = useCallback(() => threatDetectionApi.fetchCountBySeverity(
        startTimestamp, endTimestamp, "ACTIVE", endpoint ? "exclude" : undefined, endpoint ? "exclude" : undefined,
    ), [startTimestamp, endTimestamp, endpoint]);
    const fetchCategory = useCallback(() => threatDetectionApi.fetchThreatCategoryCount(
        startTimestamp, endTimestamp, status,
    ), [startTimestamp, endTimestamp, status]);
    // The pie counts events by the same type the table's Type column shows (derived from each event's endpoint). Atlas applies the
    // same skill/config exclusions as the severity card, so a slice never counts rows the Active table hides.
    const fetchTypes = useCallback(() => threatDetectionApi.fetchThreatTypeCount(
        startTimestamp, endTimestamp, status, endpoint ? "exclude" : undefined, endpoint ? "exclude" : undefined,
    ), [startTimestamp, endTimestamp, status, endpoint]);
    const fetchHosts = useCallback(() => threatDetectionApi.fetchThreatTopNData(
        startTimestamp, endTimestamp, [], 5, status, skillEvaluationMode, configEvaluationMode, true,
    ), [startTimestamp, endTimestamp, status, skillEvaluationMode, configEvaluationMode]);
    const fetchCounts = useCallback(async () => {
        if (endpoint) {
            const counts = await fetchEndpointViolationCounts(startTimestamp, endTimestamp);
            if ([counts.active, counts.underReview, counts.ignored, counts.skillsEvaluations, counts.misconfiguredSettings].some(count => count == null)) {
                throw new Error("Could not load violation counts");
            }
            return counts;
        }
        const [daily, humanApproval] = await Promise.all([
            threatDetectionApi.getDailyThreatActorsCount(startTimestamp, endTimestamp, []),
            agentic
                ? threatDetectionApi.fetchSuspectSampleData(0, [], [], [], [], {}, startTimestamp, endTimestamp, [], 1, "HUMAN_APPROVAL", undefined, undefined, undefined, undefined, undefined, false, [], undefined, undefined, undefined, undefined, "PENDING")
                : Promise.resolve(null),
        ]);
        return {
            active: daily?.totalActiveStatus || 0,
            underReview: daily?.totalUnderReviewStatus || 0,
            ignored: daily?.totalIgnoredStatus || 0,
            humanApproval: humanApproval?.total || 0,
        };
    }, [startTimestamp, endTimestamp, endpoint, agentic]);

    const severity = useSummaryRequest(fetchSeverity, refresh);
    const category = useSummaryRequest(fetchCategory, refresh);
    const types = useSummaryRequest(fetchTypes, refresh);
    const hosts = useSummaryRequest(fetchHosts, refresh);
    const counts = useSummaryRequest(fetchCounts, refresh);
    return { severity, category, types, hosts, counts };
}

function SummaryPanel({ loading, error, children }) {
    if (loading) return <Card><SpinnerCentered /></Card>;
    if (error) return <Card><Text color="critical">Could not load this summary. Refresh the page to retry.</Text></Card>;
    return children;
}

function ViolationsDashboard({ summaryData, usernameMap, summary, onSeverityClick, activeSeverityFilter, onPolicyClick, activePolicyFilter, onClearPolicySelection, onHostClick, activeHostFilter, onClearHostSelection, onAssetClick, activeAssetFilter, onClearAssetSelection, onTypeClick, activeTypeFilter, selectedCard, onOpenCardClick, onOtherCardClick, onOtherBreakdownClick, activeStatusValue, currentTab, latencyData, startTimestamp, endTimestamp }) {
    const { severityDistribution, categoryTotal, statusCounts, topPolicies, topHosts, byType, skillsEvaluationsCount, misconfiguredSettingsCount, vulnerableAppsCount, humanApprovalCount } = summaryData;

    const totalBreakdown = ["CRITICAL", "HIGH", "MEDIUM", "LOW"].map(k => ({
        label: k.charAt(0) + k.slice(1).toLowerCase(),
        count: severityDistribution[k] || 0,
        color: SEVERITY_COLORS[k],
        key: k,
    }));

    const otherBreakdown = [
        { label: "Under Review", count: statusCounts.UNDER_REVIEW || 0, color: STATUS_COLORS.UNDER_REVIEW || "#F5A623", key: "UNDER_REVIEW" },
        { label: "Ignored",      count: statusCounts.IGNORED || 0,      color: STATUS_COLORS.IGNORED, key: "IGNORED" },
        // Skills Evaluations / Misconfigured Settings are partitions of ACTIVE (not real statuses),
        // fetched the same way the tabs themselves count their rows (skillEvaluationMode/
        // configEvaluationMode "only") — NOT derived from byType, which excludes /skills/ events
        // entirely and buckets Config by category text (a skill's "Config Mutation" sub-category
        // would otherwise get miscounted as Misconfigured Settings).
        // Atlas only - their tabs are gated the same way below, and their counts are never
        // fetched on Argus (wantsPartitionCounts), so listing them there would show a dead 0
        // whose click target doesn't exist.
        ...(isEndpointSecurityCategory() ? [
            { label: "Skills Evaluations",     count: skillsEvaluationsCount || 0,     color: TYPE_COLORS.Skill,  key: "SKILLS_EVALUATIONS" },
            { label: "Misconfigured Settings", count: misconfiguredSettingsCount || 0, color: TYPE_COLORS.Config, key: "MISCONFIGURED_SETTINGS" },
            // only listed once the account has events, so accounts without the scan never see a dead 0
            ...((vulnerableAppsCount || 0) > 0 ? [{ label: "Vulnerable Apps", count: vulnerableAppsCount, color: TYPE_COLORS.Vulnerability, key: "VULNERABLE_APPS" }] : []),
        ] : []),
        ...(isAgenticSecurityCategory() ? [
            { label: "Human Approval", count: humanApprovalCount || 0, color: TYPE_COLORS.Prompt, key: "HUMAN_APPROVAL" },
        ] : []),
    ];

    const policyRows = topPolicies.map((item, i) => ({
        id: `p${i}`,
        name: item.name,
        count: item.count,
        onClick: () => onPolicyClick?.(item.name),
        renderValue: () => <Text variant="bodyMd">{item.count.toLocaleString("en-US")}</Text>,
    }));

    // Group by the table's asset label and keep the original hosts for click-through filtering.
    const assetGroups = new Map();
    (topHosts || []).forEach((item) => {
        const label = formatAssetDisplayName(item.host) || item.name || "-";
        const entry = assetGroups.get(label) || { label, count: 0, hosts: [] };
        entry.count += item.count;
        if (item.host) entry.hosts.push(item.host);
        assetGroups.set(label, entry);
    });
    const assetRows = [...assetGroups.values()]
        .sort((a, b) => b.count - a.count)
        .slice(0, 5)
        .map((g, i) => ({
            id: `a${i}`,
            name: g.label,
            hosts: g.hosts,
            assetTagValue: getAssetServiceName(g.hosts[0]) || g.label,
            count: g.count,
            onClick: () => onAssetClick?.(g.hosts),
            renderValue: () => <Text variant="bodyMd">{g.count.toLocaleString("en-US")}</Text>,
        }));

    const activeAssetNames = new Set(
        assetRows.filter(r => r.hosts.some(h => activeAssetFilter?.has(h))).map(r => r.name)
    );

    const hostRows = (topHosts || []).slice(0, 5).map((item, i) => {
        const displayName = violationUser(item.host, usernameMap);
        return {
        id: `h${i}`,
        name: displayName,
        count: item.count,
        os: detectOs(item.host),
        onClick: () => onHostClick?.(displayName),
        renderValue: () => <Text variant="bodyMd">{item.count.toLocaleString("en-US")}</Text>,
        };
    });

    // Latency graph is Akto-internal only (matches the same gate on ThreatDetectionPage.jsx),
    // and hidden on the demo account, which has no Agent Gateway writing GUARDRAIL_* metrics.
    // Everyone else gets Open/Other Violations side by side instead of stacked, since there's
    // no third column to fill the space next to them.
    const { canCall } = usePermissions();
    const isAktoUser = canCall('api/metrics') && window.USER_NAME?.includes('@akto.io') && !func.isDemoAccount();

    const openCard = (
        <SummaryPanel loading={summary.severity.loading || summary.counts.loading} error={summary.severity.error || summary.counts.error}>
            <Box
                className="violations-card-wrap"
                style={selectedCard === "open" ? { outline: "1px solid var(--p-color-border-critical)" } : undefined}
                onClick={onOpenCardClick}
            >
                <AgenticStatsCard
                    title="Open Violations"
                    titleTooltip="Active violations that need attention, broken down by severity. Click a severity to filter the table below."
                    total={statusCounts.ACTIVE || 0}
                    delta={0}
                    deltaColor="subdued"
                    breakdown={totalBreakdown}
                    onFilterClick={onSeverityClick}
                    activeFilter={activeSeverityFilter}
                    bodyGap="4"
                />
            </Box>
        </SummaryPanel>
    );

    const isOtherCardFamily = selectedCard === "other" || selectedCard === "other-view";
    const otherCard = (
        <SummaryPanel loading={summary.counts.loading} error={summary.counts.error}>
            <Box
                className="violations-card-wrap"
                style={isOtherCardFamily ? { outline: "1px solid var(--p-color-border-critical)" } : undefined}
                onClick={onOtherCardClick}
            >
                <AgenticStatsCard
                    title="Other Violations"
                    titleTooltip="Violations that are under review or ignored. Click a status to filter the table."
                    // Sum the same breakdown segments rendered below, so the headline number can never
                    // drift from the bar (it previously hardcoded Under Review + Ignored only, missing
                    // Skills Evaluations / Misconfigured Settings on Atlas).
                    total={otherBreakdown.reduce((sum, seg) => sum + (seg.count || 0), 0)}
                    delta={0}
                    deltaColor="subdued"
                    breakdown={otherBreakdown}
                    onFilterClick={onOtherBreakdownClick}
                    // currentTab (not activeStatusValue) drives the highlight — activeStatusValue is
                    // hardcoded to "ACTIVE" for Skills Evaluations/Misconfigured Settings/Needs Approval
                    // (required for the backend fetch), so it'd never match those breakdown keys.
                    activeFilter={isOtherCardFamily ? new Set([currentTab.toUpperCase()]) : undefined}
                    bodyGap="4"
                />
            </Box>
        </SummaryPanel>
    );

    return (
        <VerticalStack gap="4">
            {isAktoUser ? (
                <HorizontalGrid columns={2} gap="4" alignItems="start">
                    <VerticalStack gap="4">
                        {openCard}
                        {otherCard}
                    </VerticalStack>
                    <P95LatencyGraph
                        title={`${mapLabel("Guardrail", getDashboardCategory())} Detection Latency`}
                        subtitle="95th percentile latency metrics for guardrail detection"
                        dataType="threat-security"
                        startTimestamp={startTimestamp}
                        endTimestamp={endTimestamp}
                        latencyData={latencyData}
                        height={230}
                    />
                </HorizontalGrid>
            ) : (
                <HorizontalGrid columns={2} gap="4" alignItems="center">
                    {openCard}
                    {otherCard}
                </HorizontalGrid>
            )}

            <HorizontalGrid columns={3} gap="4">
                <SummaryPanel loading={summary.hosts.loading} error={summary.hosts.error}>
                    <AgenticTopListCard
                        title={isEndpointSecurityCategory() ? "Violations by Top Users" : "Violations by Top Agentic Assets"}
                        titleTooltip={isEndpointSecurityCategory()
                            ? "Top 5 users by number of violations. Click a user to filter the table below."
                            : "Top 5 agentic assets by number of violations. Click an asset to filter the table below."}
                        columns={[{ label: isEndpointSecurityCategory() ? "User" : "Agentic Asset" }, { label: "Violations" }]}
                        rows={isEndpointSecurityCategory() ? hostRows : assetRows}
                        renderIcon={isEndpointSecurityCategory()
                            ? (row) => <OsIcon os={row.os} size={20} />
                            : (row) => <AssetIcon type={null} assetTagValue={row.assetTagValue} size={20} />}
                        activeRows={isEndpointSecurityCategory() ? activeHostFilter : activeAssetNames}
                        onClearSelection={isEndpointSecurityCategory() ? onClearHostSelection : onClearAssetSelection}
                    />
                </SummaryPanel>
                <SummaryPanel loading={summary.category.loading} error={summary.category.error}>
                    <AgenticTopListCard
                        title="Top Policies Triggered"
                        titleTooltip="Top 5 guardrail policies by number of active violations. Click a policy to filter the table below."
                        columns={[{ label: "Policy" }, { label: "Count" }]}
                        rows={policyRows}
                        renderIcon={() => null}
                        activeRows={activePolicyFilter}
                        onClearSelection={onClearPolicySelection}
                    />
                </SummaryPanel>
                <SummaryPanel loading={summary.types.loading} error={summary.types.error}>
                    <Card padding="0">
                        <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="3">
                            <HorizontalStack gap="1" blockAlign="center">
                                <Text variant="headingSm">Violations by Type</Text>
                                <InfoTooltipIcon content="Active violations grouped by type. Click a segment or label to filter the table below." />
                            </HorizontalStack>
                        </Box>
                        <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockEnd="4">
                            <VerticalStack gap="2">
                                <HorizontalStack align="center">
                                    <DonutChart
                                        data={byType}
                                        title={categoryTotal}
                                        subtitle="Violations"
                                        size={180}
                                        pieInnerSize="55%"
                                        onSegmentClick={onTypeClick}
                                    />
                                </HorizontalStack>
                                {Object.keys(byType).length > 0 && (
                                    <HorizontalStack gap="2" wrap align="center">
                                        {Object.entries(byType).map(([label, seg]) => (
                                            <Box
                                                key={label}
                                                className="agentic-chip"
                                                style={activeTypeFilter === label ? { borderColor: "var(--p-color-border)", background: "var(--p-color-bg-subdued)" } : undefined}
                                                onClick={() => onTypeClick?.(label)}
                                            >
                                                <HorizontalStack gap="1" blockAlign="center">
                                                    <Box className="agentic-dot" style={{ "--dot-color": seg.color }} />
                                                    <Text variant="bodySm" color={activeTypeFilter === label ? undefined : "subdued"} fontWeight={activeTypeFilter === label ? "semibold" : undefined}>{label} ({seg.text})</Text>
                                                </HorizontalStack>
                                            </Box>
                                        ))}
                                    </HorizontalStack>
                                )}
                            </VerticalStack>
                        </Box>
                    </Card>
                </SummaryPanel>
            </HorizontalGrid>
        </VerticalStack>
    );
}

// ─── Page ────────────────────────────────────────────────────────────────────────

function Violations() {
    const navigate = useNavigate();
    const location = useLocation();
    const insights = useInsightsEntryPoint();
    const [traceIdFilter] = useState(() => new URLSearchParams(location.search).get("traceId") || "");

    const newLayout = LocalStore((state) => state.guardrailViolationsNewLayout);
    const setGuardrailViolationsNewLayout = LocalStore((state) => state.setGuardrailViolationsNewLayout);

    // Atlas and Argus both reach Guardrail Activity via /protection/threat-activity
    // (see LeftNav); only MCP Security / Gen AI use /guardrails/activity.
    const legacyPath = (isEndpointSecurityCategory() || isAgenticSecurityCategory())
        ? "/dashboard/protection/threat-activity"
        : "/dashboard/guardrails/activity";

    useEffect(() => {
        if (!newLayout) {
            navigate(traceIdFilter ? `${legacyPath}?${new URLSearchParams({ traceId: traceIdFilter })}` : legacyPath, { replace: true });
        }
    }, [navigate, legacyPath, newLayout, traceIdFilter]);

    const handleLayoutToggle = useCallback((checked) => {
        setGuardrailViolationsNewLayout(checked);
        if (!checked) navigate(legacyPath);
    }, [navigate, setGuardrailViolationsNewLayout, legacyPath]);

    const [rows, setRows] = useState([]);
    const [payloadSearch, setPayloadSearch] = useState("");
    const [advancedFilters, setAdvancedFilters] = useState([]);
    const [summaryRefresh, setSummaryRefresh] = useState(0);
    const [selectedViolation, setSelectedViolation] = useState(null);
    const [pendingReveal, setPendingReveal] = useState(null);
    const [revealing, setRevealing] = useState(false);
    const openedDeepLinkRef = useRef(null);
    const [bulkSelectedCount, setBulkSelectedCount] = useState(0);
    const [bulkPendingCount, setBulkPendingCount] = useState(0);
    const [deleteConfirmOpen, setDeleteConfirmOpen] = useState(false);
    const [reviewModalOpen, setReviewModalOpen] = useState(false);
    const [moreActionsOpen, setMoreActionsOpen] = useState(false);
    const [filterValues, setFilterValues] = useState({ hosts: [], subCategory: [], actors: [] });
    const [latencyData, setLatencyData] = useState(null);
    const [activeSeverityFilter, setActiveSeverityFilter] = useState(new Set());
    const [activePolicyFilter, setActivePolicyFilter] = useState(new Set());
    // The pie's selected type is sent straight to the server as the agenticTypes filter (the same filter and type the Type column
    // uses), not through the policyName set-filter.
    const [activeTypeFilter, setActiveTypeFilter] = useState(null);

    // Single source of truth for the tab bar, mirroring the old UI's SusDataTable tab ids exactly:
    // 'active' | 'under_review' | 'ignored' | 'needs_approval' | 'skills_evaluations' |
    // 'misconfigured_settings'.
    const [currentTab, setCurrentTab] = useState("active");
    const isSkillsEvaluationsTab = currentTab === "skills_evaluations";
    const isNeedsApprovalTab = currentTab === "needs_approval";
    const isMisconfiguredTab = currentTab === "misconfigured_settings";
    const isVulnerableAppsTab = currentTab === "vulnerable_apps";
    const isHumanApprovalTab = currentTab === "human_approval";
    // Not a view of violations: it has its own table and no status.
    const isSkippedChecksTab = currentTab === SKIPPED_CHECKS_TAB.id;
    // Under Review is where cases live: it has the Owner and Notes columns and their filters.
    const isUnderReviewTab = currentTab === "under_review";
    const { owners: caseOwners } = useCaseOwners();
    // Needs Approval / Skills Evaluations / Misconfigured Settings are views over ACTIVE events
    // narrowed by other means. Human Approval is its own status (HUMAN_APPROVAL) so Active's
    // existing status index already excludes those rows — same isolation as Training Data.
    const activeStatusValue = (isSkillsEvaluationsTab || isNeedsApprovalTab || isMisconfiguredTab || isVulnerableAppsTab || isSkippedChecksTab) ? "ACTIVE" : currentTab.toUpperCase();
    // Drives the summary cards' outline - neither "open" nor "other" card highlights on these
    // orthogonal views, since they're not a status.
    const selectedCard = isSkippedChecksTab ? null : currentTab === "active" ? "open" : ((isSkillsEvaluationsTab || isNeedsApprovalTab || isMisconfiguredTab || isVulnerableAppsTab || isHumanApprovalTab) ? "other-view" : "other");
    const gridRef = useRef(null);

    const expandToGroupEvents = useCallback((ids) => {
        const eventIdsByRow = {};
        gridRef.current?.api?.forEachNode(node => {
            if (node.data?.groupCount > 1 && node.data.groupEventIds?.length) eventIdsByRow[node.data.id] = node.data.groupEventIds;
        });
        return expandRowsToEvents(ids, eventIdsByRow);
    }, []);

    const prevSelectedIdRef = useRef(null);
    const gridFilterKey = useRef(`violations-${Date.now()}`);
    const collectionsMap = PersistStore((state) => state.collectionsMap);
    const usernameMapRef = useRef({});
    const guardrailComplianceMapRef = useRef({});

    // One attempt of a grouped activity, as its own row (built like every table row); it keeps the
    // row's id and group so actions still apply to the whole activity.
    const toAttemptRow = useCallback((row, attempt) => ({
        ...transformEvent({
            id: attempt.eventId, refId: attempt.refId, filterId: attempt.filterId, severity: attempt.severity,
            metadata: attempt.metadata, url: attempt.endpoint, method: attempt.method, timestamp: attempt.ts,
            payload: attempt.orig, evidenceLine: attempt.evidenceLine, remediation: attempt.remediation, status: attempt.status,
            host: row.host, actor: row.actor, apiCollectionId: row.apiCollectionId, eventType: row.eventType,
            sessionId: row.sessionId, humanResponse: row.humanResponse,
        }, collectionsMap, usernameMapRef.current, guardrailComplianceMapRef.current),
        id: row.id,
        groupCount: row.groupCount,
        groupEventIds: row.groupEventIds,
        groupFilterIds: row.groupFilterIds,
        groupFirstDetectedAt: row.groupFirstDetectedAt,
        // The case belongs to the whole activity, not to the attempt being looked at.
        _status: row._status,
        caseOwner: row.caseOwner,
        caseNotes: row.caseNotes,
        caseTimeline: row.caseTimeline,
    }), [collectionsMap]);
    const [usernameMap, setUsernameMap] = useState({});

    useEffect(() => {
        const key = gridFilterKey.current;
        const oldKey = window.location.pathname + "/ag-grid";
        const { filtersMap: fm, setFiltersMap: sfm } = PersistStore.getState();
        if (fm[oldKey]) {
            const cleaned = { ...fm };
            delete cleaned[oldKey];
            sfm(cleaned);
        }
        return () => {
            const { filtersMap, setFiltersMap } = PersistStore.getState();
            if (filtersMap[key]) {
                const next = { ...filtersMap };
                delete next[key];
                setFiltersMap(next);
            }
        };
    }, []);

    // values.ranges has no 30-day preset (it jumps 7 days -> 2 months), so pass the range inline.
    // A link can carry its own range (?since=&until=, epoch seconds).
    const [currDateRange, dispatchCurrDateRange] = useReducer(
        produce((draft, action) => func.dateRangeReducer(draft, action)),
        location.search,
        (search) => dateRangeFromSearchParams(new URLSearchParams(search)) || func.getAllTimeRangeForAccounts() || func.getLast30DaysRange(),
    );

    const getTimeEpoch = useCallback((key) => {
        return Math.floor(Date.parse(currDateRange.period[key]) / 1000);
    }, [currDateRange]);

    const startTimestamp = getTimeEpoch("since");
    const endTimestamp = getTimeEpoch("until");

    const currentSummaryModes = evaluationModesForTab(currentTab);
    const summary = useViolationsSummary({
        startTimestamp,
        endTimestamp,
        status: activeStatusValue,
        ...currentSummaryModes,
        endpoint: isEndpointSecurityCategory(),
        agentic: isAgenticSecurityCategory(),
        refresh: summaryRefresh,
    });
    const summaryData = useMemo(() => {
        const severityResp = summary.severity.data;
        const categoryResp = summary.category.data;
        const topNResp = summary.hosts.data;
        const partitionCounts = summary.counts.data;
        const skillsEvaluationsCount = partitionCounts?.skillsEvaluations || 0;
        const misconfiguredSettingsCount = partitionCounts?.misconfiguredSettings || 0;
        const vulnerableAppsCount = partitionCounts?.vulnerableApps || 0;
        const humanApprovalCount = partitionCounts?.humanApproval;
        const severityDistribution = { CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0 };
        let totalCount = 0;
        (severityResp?.categoryCounts || []).forEach(item => {
            const sev = String(item.subCategory || item.severity || '').toUpperCase();
            if (severityDistribution[sev] !== undefined) {
                severityDistribution[sev] = item.count || 0;
                totalCount += item.count || 0;
            }
        });

        const statusCounts = {
            ACTIVE: partitionCounts?.active,
            IGNORED: partitionCounts?.ignored,
            UNDER_REVIEW: partitionCounts?.underReview,
            FIXED: 0,
        };

        const subcategoryMap = {};
        (categoryResp?.categoryCounts || []).forEach(item => {
            const sub = item.category || item.subCategory || "Unknown";
            subcategoryMap[sub] = (subcategoryMap[sub] || 0) + (item.count || 0);
        });
        const topPolicies = Object.entries(subcategoryMap)
            .sort((a, b) => b[1] - a[1])
            .slice(0, 5)
            .map(([name, count]) => ({ name, count }));

        // Already typed by the server (the same type as each row's Type column), most first.
        const byType = {};
        (summary.types.data?.categoryCounts || []).forEach(item => {
            const type = item.category || "Prompt";
            if (!byType[type]) byType[type] = { text: 0, color: TYPE_COLORS[type] || "#999", filterKey: type };
            byType[type].text += item.count || 0;
        });
        const categoryTotal = Object.values(byType).reduce((sum, v) => sum + v.text, 0);

        const topHosts = (topNResp?.topHosts || []).map(h => ({
            name: h.host || "-",
            count: h.attacks || 0,
            host: h.host || "",
        }));

        return { severityDistribution, totalCount, categoryTotal, statusCounts, topPolicies, topHosts, byType, skillsEvaluationsCount, misconfiguredSettingsCount, vulnerableAppsCount, humanApprovalCount };
    }, [summary.severity.data, summary.category.data, summary.types.data, summary.hosts.data, summary.counts.data]);

    // ─── Load username map once ──────────────────────────────────────────────
    useEffect(() => {
        fetchEndpointShieldUsernameMap().then(map => {
            usernameMapRef.current = map;
            setUsernameMap(map);
        });
    }, []);

    // ─── Fetch filter values from backend ────────────────────────────────────
    useEffect(() => {
        threatDetectionApi.fetchFiltersThreatTable(startTimestamp, endTimestamp).then(res => {
            setFilterValues({
                hosts: (res?.hosts || []).filter(h => h && h.trim() !== '' && h !== '-'),
                // fetchFilters maps proto actors onto `ips` (legacy name from when actor === IP).
                actors: (res?.ips || []).filter(a => a && String(a).trim() !== '' && a !== '-'),
                subCategory: res?.subCategory || [],
            });
        });
    }, [startTimestamp, endTimestamp]);

    // ─── Card click → AG Grid column filter ─────────────────────────────────
    const applyGridFilter = useCallback((colId, values) => {
        const api = gridRef.current?.api;
        if (!api) return;
        const model = values.length > 0 ? { filterType: "set", values } : null;
        api.setColumnFilterModel(colId, model).then(() => api.onFilterChanged());
    }, []);

    const handleSeverityClick = useCallback((key) => {
        setActiveSeverityFilter(prev => {
            const next = new Set(prev);
            if (next.has(key)) next.delete(key); else next.add(key);
            applyGridFilter("severity", [...next]);
            return next;
        });
    }, [applyGridFilter]);

    // Top Policies filter is driven straight into the server fetch (see onServerFetch), NOT the
    // policyName set-filter: the policy names come from a different endpoint than the set filter's
    // known values, so setColumnFilterModel would silently drop them and the table wouldn't filter.
    const handlePolicyClick = useCallback((name) => {
        setActivePolicyFilter(prev => {
            const next = new Set(prev);
            if (next.has(name)) next.delete(name); else next.add(name);
            return next;
        });
    }, []);

    const handleClearPolicySelection = useCallback(() => {
        setActivePolicyFilter(new Set());
    }, []);

    const [activeHostFilter, setActiveHostFilter] = useState(new Set());
    const [activeAssetFilter, setActiveAssetFilter] = useState(new Set());

    const handleHostClick = useCallback((host) => {
        setActiveHostFilter(prev => {
            const next = new Set(prev);
            if (next.has(host)) next.delete(host); else next.add(host);
            applyGridFilter("user", [...next]);
            return next;
        });
    }, [applyGridFilter]);

    const handleClearHostSelection = useCallback(() => {
        setActiveHostFilter(new Set());
        applyGridFilter("user", []);
    }, [applyGridFilter]);

    // Deep link from an Insight CTA (?policy=a,b&user=x,y) — same two filter mechanisms a manual
    // card click already drives (see handlePolicyClick/handleHostClick above). `policy` goes
    // straight into React state (that's the reliable path per the comment on activePolicyFilter —
    // the grid's own policyName set-filter silently drops values outside its known list). `user`
    // is both seeded into the grid's persisted filter state (for a fresh page load, before
    // AgGridTable's own onGridReady has run — see AgGridTable.jsx) AND applied live via
    // applyGridFilter (for when this page is already mounted and the CTA just changed the URL —
    // ViolationsPage is rendered by the Violations page itself hosting the insight flyout, so a
    // CTA click often doesn't remount this component at all). Depends on location.search, not []
    // — a mount-only effect would silently no-op on that already-mounted case.
    useEffect(() => {
        const params = new URLSearchParams(location.search);
        const policyNames = (params.get("policy") || "").split(",").map(s => s.trim()).filter(Boolean);
        const userNames = (params.get("user") || "").split(",").map(s => s.trim()).filter(Boolean);
        if (policyNames.length > 0) {
            setActivePolicyFilter(new Set(policyNames));
        }
        if (userNames.length > 0) {
            setActiveHostFilter(new Set(userNames));
            const key = gridFilterKey.current;
            const { filtersMap, setFiltersMap } = PersistStore.getState();
            setFiltersMap({
                ...filtersMap,
                [key]: { ...(filtersMap[key] || {}), filters: { ...(filtersMap[key]?.filters || {}), user: userNames } },
            });
            applyGridFilter("user", userNames);
        }
        // ?severity=CRITICAL,HIGH is seeded the same way as user above.
        const severities = (params.get("severity") || "").split(",").map(s => s.trim()).filter(Boolean);
        if (severities.length > 0) {
            setActiveSeverityFilter(new Set(severities));
            const key = gridFilterKey.current;
            const { filtersMap, setFiltersMap } = PersistStore.getState();
            setFiltersMap({
                ...filtersMap,
                [key]: { ...(filtersMap[key] || {}), filters: { ...(filtersMap[key]?.filters || {}), severity: severities } },
            });
            applyGridFilter("severity", severities);
        }
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [location.search]);

    const handleTypeClick = useCallback((typeName) => {
        setActiveTypeFilter(current => (current === typeName ? null : typeName));
    }, []);

    // Re-fetch the server-side rows whenever the pie's type filter changes (skip the initial mount).
    const typeFilterFirstRun = useRef(true);
    useEffect(() => {
        if (typeFilterFirstRun.current) { typeFilterFirstRun.current = false; return; }
        gridRef.current?.api?.refreshServerSide({ purge: true });
    }, [activeTypeFilter]);

    // ─── Card selection (Open vs Other) ─────────────────────────────────────
    const [tableKey, setTableKey] = useState(0);
    const [groupActivities, setGroupActivities] = useState(true);
    const triggerTableRefresh = useCallback(() => setTableKey(k => k + 1), []);
    const triggerDataRefresh = useCallback(() => {
        setSummaryRefresh(value => value + 1);
        triggerTableRefresh();
    }, [triggerTableRefresh]);

    const handleAssetClick = useCallback((hosts) => {
        const list = Array.isArray(hosts) ? hosts : [hosts];
        setActiveAssetFilter(prev => {
            const next = new Set(prev);
            const isActive = list.some(h => next.has(h));
            list.forEach(h => { if (isActive) next.delete(h); else next.add(h); });
            return next;
        });
        triggerTableRefresh();
    }, [triggerTableRefresh]);

    const handleClearAssetSelection = useCallback(() => {
        setActiveAssetFilter(new Set());
        triggerTableRefresh();
    }, [triggerTableRefresh]);

    // Deep link from the Guardrail overview (?host=a,b): the agent hosts go into the filter the Agents card drives.
    useEffect(() => {
        const hosts = (new URLSearchParams(location.search).get("host") || "").split(",").map(s => s.trim()).filter(Boolean);
        if (hosts.length === 0) return;
        setActiveAssetFilter(new Set(hosts));
        triggerTableRefresh();
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [location.search]);

    const handleOpenCardClick = useCallback(() => {
        if (currentTab === "active") return;
        setCurrentTab("active");
        triggerTableRefresh();
    }, [currentTab, triggerTableRefresh]);

    const handleOtherCardClick = useCallback(() => {
        if (currentTab === "under_review" || currentTab === "ignored") return;
        setCurrentTab("under_review");
        triggerTableRefresh();
    }, [currentTab, triggerTableRefresh]);

    const handleOtherBreakdownClick = useCallback((key) => {
        const target = key === "IGNORED" ? "ignored"
            : key === "SKILLS_EVALUATIONS" ? "skills_evaluations"
            : key === "MISCONFIGURED_SETTINGS" ? "misconfigured_settings"
            : key === "VULNERABLE_APPS" ? "vulnerable_apps"
            : key === "HUMAN_APPROVAL" ? "human_approval"
            : "under_review";
        setCurrentTab(prev => prev === target ? "under_review" : target);
        triggerTableRefresh();
    }, [triggerTableRefresh]);

    const handleTabSelect = useCallback((tabId) => {
        if (tabId === currentTab) return;
        setCurrentTab(tabId);
        triggerTableRefresh();
    }, [currentTab, triggerTableRefresh]);

    // ─── Needs Approval: inline "Approve server" action ─────────────────────
    // Mirrors SusDataTable.jsx (old UI) exactly — approveRow holds the raw row being approved.
    const guardrailApprovedByPolicy = SessionStore((state) => state.guardrailApprovedByPolicy);
    const setGuardrailApprovedByPolicy = SessionStore((state) => state.setGuardrailApprovedByPolicy);
    const [approveRow, setApproveRow] = useState(null);
    const [approveMode, setApproveMode] = useState("ALWAYS"); // ALWAYS | DURATION
    const [approveDays, setApproveDays] = useState("7");
    const [approveLoading, setApproveLoading] = useState(false);

    const openInlineApprove = useCallback((row) => {
        setApproveMode("ALWAYS");
        setApproveDays("7");
        setApproveRow(row);
    }, []);

    // Refetch policies and refresh the approved-servers map (e.g. right after an approve), so the
    // just-approved server drops off the Needs Approval tab immediately.
    const refreshApprovedByPolicy = useCallback(async () => {
        try {
            const resp = await guardrailApi.fetchGuardrailPolicies();
            setGuardrailApprovedByPolicy(buildApprovedByPolicy(resp?.guardrailPolicies));
        } catch (error) {
            console.error('Error refreshing approved servers:', error);
        }
    }, [setGuardrailApprovedByPolicy]);

    useEffect(() => {
        refreshApprovedByPolicy();
    }, [refreshApprovedByPolicy]);

    // Compliance clauses for the Compliance column. Shared loader (formatUtils.js) - was
    // copy-pasted here from SusDataTable.jsx/ThreatCompliancePage.jsx; centralised so there's
    // one fetch, and skipped entirely if a prior page already populated the SessionStore map.
    useEffect(() => {
        let cancelled = false;
        loadGuardrailComplianceMap().then((capabilityMap) => {
            if (cancelled) return;
            guardrailComplianceMapRef.current = capabilityMap;
            gridRef.current?.api?.refreshServerSide({ purge: false });
        });
        return () => { cancelled = true; };
    }, []);

    const submitInlineApprove = useCallback(async () => {
        const policyName = approveRow?.filterId;
        const serverId = approveRow?.host;
        if (!policyName) { func.setToast(true, true, "Could not resolve the policy for this event"); return; }
        if (!serverId || serverId === '-') { func.setToast(true, true, "Could not resolve the server for this event"); return; }
        let value = 0;
        if (approveMode === "DURATION") {
            value = parseInt(approveDays, 10);
            if (!Number.isInteger(value) || value <= 0) { func.setToast(true, true, "Enter a valid number of days"); return; }
        }
        setApproveLoading(true);
        try {
            // request util rejects (and toasts the backend error) on non-2xx, so reaching here = success.
            await guardrailApi.approveServerForPolicy({
                policyName,
                approvedServerId: serverId,
                approvedServerName: serverId,
                approvalMode: approveMode,
                approvalValue: value,
            });
            const scope = approveMode === "DURATION" ? `for ${value} day(s)` : "always";
            func.setToast(true, false, `Approved ${serverId} ${scope}`);
            setApproveRow(null);
            await refreshApprovedByPolicy();
            triggerDataRefresh();
        } catch {
            // Error toast already surfaced by the request interceptor; keep the modal open.
        } finally {
            setApproveLoading(false);
        }
    }, [approveRow, approveMode, approveDays, refreshApprovedByPolicy, triggerDataRefresh]);

    const handleHumanApproval = useCallback(async (row, response) => {
        if (!row?.id) return;
        try {
            const result = await threatDetectionApi.updateMaliciousEventStatus({
                eventIds: expandToGroupEvents([row.id]),
                humanResponse: response,
            });
            if (result?.updateSuccess) {
                const verb = response === HUMAN_RESPONSE.APPROVED ? "approved" : "blocked";
                func.setToast(true, false, `Event ${verb}`);
                setSelectedViolation(prev => prev?.id === row.id ? { ...prev, humanResponse: response } : prev);
                triggerDataRefresh();
            } else {
                func.setToast(true, true, "Failed to update human approval");
            }
        } catch {
            func.setToast(true, true, "Failed to update human approval");
        }
    }, [expandToGroupEvents, triggerDataRefresh]);

    // The flyout saved a status and/or case change ({ status?, caseOwner?, caseNotes? }): show it in the open
    // flyout at once — with the timeline entries the server adds for it — and refresh the table.
    const handleCaseUpdate = useCallback((update) => {
        setSelectedViolation(prev => {
            if (!prev) return prev;
            const next = applyCaseUpdate(
                { status: prev._status, caseOwner: prev.caseOwner, caseNotes: prev.caseNotes, caseTimeline: prev.caseTimeline },
                update,
                window.USER_NAME,
            );
            return { ...prev, _status: next.status, caseOwner: next.caseOwner, caseNotes: next.caseNotes, caseTimeline: next.caseTimeline };
        });
        triggerDataRefresh();
    }, [triggerDataRefresh]);

    // Same label the Agentic Asset column renders, so each filter option maps to the hosts behind it.
    const assetHostsByLabel = useMemo(() => {
        const byLabel = {};
        (filterValues.hosts || []).forEach((host) => {
            const label = formatAssetDisplayName(host);
            if (label) (byLabel[label] = byLabel[label] || []).push(host);
        });
        return byLabel;
    }, [filterValues.hosts]);

    const hostsByUser = useMemo(() => {
        const byUser = new Map();
        for (const host of filterValues.hosts) {
            const user = violationUser(host, usernameMap);
            if (!byUser.has(user)) byUser.set(user, []);
            byUser.get(user).push(host);
        }
        return byUser;
    }, [filterValues.hosts, usernameMap]);

    const extendedFilterValues = useMemo(() => ({
        ...filterValues,
        users: [...hostsByUser.keys()].sort(),
        assetLabels: Object.keys(assetHostsByLabel).sort(),
    }), [filterValues, assetHostsByLabel, hostsByUser]);

    const colDefs = useMemo(
        () => buildColDefs(extendedFilterValues, isNeedsApprovalTab && func.canManageGuardrailPolicies(), openInlineApprove, isHumanApprovalTab, handleHumanApproval, isSkillsEvaluationsTab || isMisconfiguredTab || isVulnerableAppsTab, isUnderReviewTab ? caseOwners : null),
        [extendedFilterValues, isNeedsApprovalTab, openInlineApprove, isHumanApprovalTab, handleHumanApproval, isSkillsEvaluationsTab, isMisconfiguredTab, isVulnerableAppsTab, isUnderReviewTab, caseOwners],
    );

    // ─── Fetch latency data ──────────────────────────────────────────────────
    useEffect(() => {
        threatDetectionApi.fetchGuardrailLatency(startTimestamp, endTimestamp)
            .then(res => {
                const metrics = res?.result?.metrics || [];
                const byTimestamp = {};
                metrics.forEach(m => {
                    if (!byTimestamp[m.timestamp]) byTimestamp[m.timestamp] = {};
                    byTimestamp[m.timestamp][m.metricId] = m.value;
                });
                const raw = Object.entries(byTimestamp)
                    .map(([ts, vals]) => {
                        const req = vals.GUARDRAIL_REQUEST_LATENCY || 0;
                        const resp = vals.GUARDRAIL_RESPONSE_LATENCY || 0;
                        return { timestamp: parseInt(ts), incomingRequestP95: req, outputResultP95: resp, totalP95: req + resp };
                    })
                    .sort((a, b) => a.timestamp - b.timestamp);
                const MAX_POINTS = 100;
                if (raw.length <= MAX_POINTS) {
                    setLatencyData(raw);
                } else {
                    const bucketSize = Math.ceil(raw.length / MAX_POINTS);
                    const downsampled = [];
                    for (let i = 0; i < raw.length; i += bucketSize) {
                        const bucket = raw.slice(i, i + bucketSize);
                        const avgOf = field => bucket.reduce((sum, x) => sum + x[field], 0) / bucket.length;
                        downsampled.push({
                            timestamp: bucket[Math.floor(bucket.length / 2)].timestamp,
                            incomingRequestP95: avgOf('incomingRequestP95'),
                            outputResultP95: avgOf('outputResultP95'),
                            totalP95: avgOf('totalP95'),
                        });
                    }
                    setLatencyData(downsampled);
                }
            })
            .catch(() => setLatencyData([]));
    }, [startTimestamp, endTimestamp]);

    // ─── Server-side data fetch for AG Grid (replaces fetch-all-then-filter) ──
    // Uses the existing fetchSuspectSampleData API that SusDataTable also uses.
    // AgGridTable's onServerFetch mode handles pagination, sort, and search automatically.
    // Split out the pure request-building + response fetch (no setState) from onServerFetch's grid
    // side-effects, so Export can reuse the exact same filters without disturbing the visible page.
    const lastServerFetchArgsRef = useRef({ filters: {} });
    const fetchViolations = useCallback(({ filters, sortKey, sortOrder, skip, limit, searchString }) => {
        const severityFilter = filters?.severity || [];
        const userHosts = (filters?.user || []).flatMap(user => hostsByUser.get(user) || [user]);
        let hostFilter = [...new Set([...userHosts, ...activeAssetFilter])];
        const atlasFilters = isEndpointSecurityCategory();
        const assetColumnHosts = (atlasFilters ? filters?.agenticAsset || [] : []).flatMap(label => assetHostsByLabel[label] || []);
        if (assetColumnHosts.length > 0) {
            hostFilter = hostFilter.length > 0 ? hostFilter.filter(h => assetColumnHosts.includes(h)) : assetColumnHosts;
            // An empty host list means "no host filter" to the backend, so an empty intersection needs a value that matches nothing.
            if (hostFilter.length === 0) hostFilter = ["__no_match__"];
        }
        // Union the column filter and the "Top Policies" card selection (both map to the backend latestAttack).
        const policyFilter = [...new Set([...(filters?.policyName || []), ...activePolicyFilter])];
        const statusFilter = activeStatusValue;
        const { skillEvaluationMode, configEvaluationMode } = evaluationModesForTab(currentTab);
        // Needs Approval is a CLIENT-side view over ACTIVE events (no server-side "behaviour"
        // filter exists) — fetch one big page and filter after mapping, same as SusDataTable.jsx.
        const effectiveSkip = isNeedsApprovalTab ? 0 : skip;
        const pageSize = isNeedsApprovalTab ? 200 : (limit || 50);

        // AgGridTable sends sortOrder: -1 for asc, 1 for desc (opposite of MongoDB convention)
        const mongoSort = sortOrder ? -sortOrder : -1;
        const isSeveritySort = sortKey === "severity";
        const SORT_FIELD_MAP = { detected: "detectedAt", severity: "severity", riskScore: "riskScore" };
        const sort = sortKey ? { [SORT_FIELD_MAP[sortKey] || sortKey]: mongoSort } : { detectedAt: -1 };
        const riskScoreFilter = filters?.riskScore;

        // Keep advanced clauses separate so they apply to both user and payload matches.
        const term = (searchString || "").trim().toLowerCase();
        const searchUserHosts = atlasFilters && term.length >= 3
            ? [...hostsByUser].flatMap(([user, hosts]) => user.toLowerCase().includes(term) ? hosts : [])
            : [];
        const payloadRegex = toLatestApiOrigRegex(searchUserHosts.length ? "" : searchString, advancedFilters);
        return threatDetectionApi.fetchSuspectSampleData(
            effectiveSkip,
            filters?.actor || [],
            [],             // apiCollectionIds
            [],             // urls
            [],             // types
            sort,
            traceIdFilter ? undefined : startTimestamp,
            traceIdFilter ? undefined : endTimestamp,
            policyFilter.length > 0 ? policyFilter : [],  // latestAttack (filters by filterId/subCategory)
            pageSize,
            statusFilter,   // statusFilter — defaults to "ACTIVE", can be changed via Status column filter
            undefined,      // successfulExploit
            undefined,      // label
            hostFilter.length > 0 ? hostFilter : undefined, // hosts
            payloadRegex || undefined,
            undefined,      // method
            isSeveritySort, // sortBySeverity — triggers aggregation-based rank sort in backend
            severityFilter.length > 0 ? severityFilter : undefined,
            skillEvaluationMode,
            configEvaluationMode,
            riskScoreFilter?.type,
            riskScoreFilter?.filter,
            undefined,
            !groupActivities,
            {
                // The pie's selection wins over the Type column's own filter; both are the same agenticTypes filter on the server.
                agenticTypes: activeTypeFilter ? [activeTypeFilter] : (typeFilterEnabled() && !isSkillsEvaluationsTab && !isMisconfiguredTab && !isVulnerableAppsTab ? filters?.type : undefined),
                behaviours: atlasFilters ? filters?.action : undefined,
                searchUserHosts, searchText: searchString?.trim(),
                traceId: traceIdFilter || undefined,
                ...caseFilterRequestParams(currentTab, filters),
            },
        ).then(result => {
            const rawEvents = result?.maliciousEvents || [];
            let transformed = rawEvents.map(e => transformEvent(e, collectionsMap, usernameMapRef.current, guardrailComplianceMapRef.current));
            let total = result?.total || 0;
            // Needs Approval: keep only approval-behaviour rows, and drop rows whose (policy, server)
            // is already approved for that policy — same filter as SusDataTable.jsx.
            if (isNeedsApprovalTab) {
                const keepIds = new Set();
                transformed = transformed.filter(r => {
                    const keep = String(r.behaviourRaw || '').toLowerCase() === 'approval' &&
                        !isServerApproved(guardrailApprovedByPolicy, r.filterId, r.host);
                    if (keep) keepIds.add(r.id);
                    return keep;
                });
                total = transformed.length;
                return { value: transformed, total, rawEvents: rawEvents.filter(e => keepIds.has(e.id)) };
            }
            return { value: transformed, total, rawEvents };
        });
    }, [startTimestamp, endTimestamp, collectionsMap, activeStatusValue, activeTypeFilter, activePolicyFilter, activeAssetFilter, assetHostsByLabel, hostsByUser, currentTab, isSkillsEvaluationsTab, isMisconfiguredTab, isVulnerableAppsTab, isNeedsApprovalTab, isUnderReviewTab, guardrailApprovedByPolicy, advancedFilters, groupActivities, traceIdFilter]);

    const onServerFetch = useCallback((args) => {
        lastServerFetchArgsRef.current = args;
        return fetchViolations(args).then(({ value, total }) => {
            setRows(value);
            return { value, total };
        });
    }, [fetchViolations]);

    useEffect(() => {
        const params = new URLSearchParams(location.search);
        const refId = params.get("refId");
        if (!refId || openedDeepLinkRef.current === refId) return;
        let cancelled = false;
        const policies = (params.get("policy") || "").split(",").map(value => value.trim()).filter(Boolean);
        threatDetectionApi.fetchViolationByRefId(refId, policies).then(response => {
            if (cancelled) return;
            const event = response?.maliciousEvents?.find(row => row.refId === refId);
            if (!event) {
                func.setToast(true, true, "The linked violation was not found or is not accessible.");
                return;
            }
            const row = transformEvent(event, PersistStore.getState().collectionsMap, usernameMapRef.current, guardrailComplianceMapRef.current);
            openedDeepLinkRef.current = refId;
            if (revealRequired()) setPendingReveal(row);
            else setSelectedViolation(row);
        }).catch(() => {
            if (!cancelled) func.setToast(true, true, "Could not load the linked violation.");
        });
        return () => { cancelled = true; };
    }, [location.search]);

    // Export the currently filtered view (same filters/tab/search/sort as the visible grid last
    // fetched with) instead of dumping every event — mirrors GuardrailDetection/ThreatDetectionPage.
    const exportViolations = async () => {
        const args = lastServerFetchArgsRef.current || { filters: {} };
        const { rawEvents } = await fetchViolations({ ...args, skip: 0, limit: 2000 });
        downloadMaliciousEventsAsJson(rawEvents, `guardrail_violations_${currentTab}.json`);
    };

    const exportViolationsCsv = async () => {
        const args = lastServerFetchArgsRef.current || { filters: {} };
        const { rawEvents } = await fetchViolations({ ...args, skip: 0, limit: 2000 });
        downloadMaliciousEventsAsCsv(rawEvents, `guardrail_violations_${currentTab}`);
    };

    // Reload the grid when the Top Policies card selection changes (skip the initial mount).
    const policyFilterFirstRun = useRef(true);
    useEffect(() => {
        if (policyFilterFirstRun.current) { policyFilterFirstRun.current = false; return; }
        gridRef.current?.api?.refreshServerSide({ purge: true });
    }, [activePolicyFilter]);

    // ─── Bulk actions ──────────────────────────────────────────────────────────
    // Under Server-Side Row Model, "select all" tracks selection as an abstract
    // {selectAll: true, toggledNodes} flag rather than concrete node references, which
    // leaves api.getSelectedRows() empty the instant select-all is used (it only reads a
    // separate map that select-all never populates). node.isSelected() correctly reflects
    // the select-all state per row though, so walk loaded nodes ourselves instead.
    const getSelectedIds = useCallback(() => {
        const ids = [];
        gridRef.current?.api?.forEachNode(node => {
            if (!node.stub && node.isSelected() && node.data?.id) ids.push(node.data.id);
        });
        return ids;
    }, []);

    const getSelectedPendingIds = useCallback(() => {
        const ids = [];
        gridRef.current?.api?.forEachNode(node => {
            if (!node.stub && node.isSelected() && node.data?.id && isHumanApprovalPending(node.data.humanResponse)) {
                ids.push(node.data.id);
            }
        });
        return ids;
    }, []);

    const clearBulkSelection = useCallback(() => {
        gridRef.current?.api?.deselectAll();
        setBulkSelectedCount(0);
        setBulkPendingCount(0);
    }, []);

    // caseFields: { caseOwner?, caseNotes? } from the review dialog, applied together with the status.
    const handleBulkStatusUpdate = useCallback(async (status, pastTenseLabel, caseFields = {}) => {
        const ids = expandToGroupEvents(getSelectedIds());
        if (!ids.length) return;
        try {
            const response = await threatDetectionApi.updateMaliciousEventStatus({ eventIds: ids, status, ...caseFields });
            if (response?.updateSuccess) {
                func.setToast(true, false, `${ids.length} event${ids.length === 1 ? "" : "s"} ${pastTenseLabel} successfully`);
                clearBulkSelection();
                triggerDataRefresh();
            } else {
                func.setToast(true, true, "Failed to update selected events");
            }
        } catch {
            func.setToast(true, true, "Failed to update selected events");
        }
    }, [getSelectedIds, expandToGroupEvents, clearBulkSelection, triggerDataRefresh]);

    const handleBulkDelete = useCallback(async () => {
        const ids = expandToGroupEvents(getSelectedIds());
        setDeleteConfirmOpen(false);
        if (!ids.length) return;
        try {
            const response = await threatDetectionApi.deleteMaliciousEvents({ eventIds: ids });
            if (response?.deleteSuccess) {
                func.setToast(true, false, `${ids.length} event${ids.length === 1 ? "" : "s"} deleted successfully`);
                clearBulkSelection();
                triggerDataRefresh();
            } else {
                func.setToast(true, true, "Failed to delete selected events");
            }
        } catch {
            func.setToast(true, true, "Failed to delete selected events");
        }
    }, [getSelectedIds, expandToGroupEvents, clearBulkSelection, triggerDataRefresh]);

    const handleBulkHumanApproval = useCallback(async (response) => {
        const ids = expandToGroupEvents(getSelectedPendingIds());
        if (!ids.length) {
            func.setToast(true, true, "No pending events selected");
            return;
        }
        try {
            const result = await threatDetectionApi.updateMaliciousEventStatus({ eventIds: ids, humanResponse: response });
            if (result?.updateSuccess) {
                const verb = response === HUMAN_RESPONSE.APPROVED ? "approved" : "blocked";
                func.setToast(true, false, `${ids.length} event${ids.length === 1 ? "" : "s"} ${verb}`);
                clearBulkSelection();
                triggerDataRefresh();
            } else {
                func.setToast(true, true, "Failed to update selected events");
            }
        } catch {
            func.setToast(true, true, "Failed to update selected events");
        }
    }, [getSelectedPendingIds, expandToGroupEvents, clearBulkSelection, triggerDataRefresh]);

    const bulkActions = useMemo(() => {
        // AgGridTable disables (with the reason) actions whose `requires` the role can't call
        if (isHumanApprovalTab) {
            const actions = [];
            if (bulkPendingCount > 0) {
                actions.push({ label: "Approve", requires: "api/updateMaliciousEventStatus", onAction: () => handleBulkHumanApproval(HUMAN_RESPONSE.APPROVED) });
                actions.push({ label: "Deny", requires: "api/updateMaliciousEventStatus", onAction: () => handleBulkHumanApproval(HUMAN_RESPONSE.BLOCKED) });
            }
            actions.push({ label: "Delete", requires: "api/deleteMaliciousEvents", destructive: true, onAction: () => setDeleteConfirmOpen(true) });
            return actions;
        }
        return [
            { label: "Mark for Review", requires: "api/updateMaliciousEventStatus", onAction: () => setReviewModalOpen(true) },
            { label: "Ignore", requires: "api/updateMaliciousEventStatus", onAction: () => handleBulkStatusUpdate("IGNORED", "ignored") },
            { label: "Delete", requires: "api/deleteMaliciousEvents", destructive: true, onAction: () => setDeleteConfirmOpen(true) },
        ];
    }, [isHumanApprovalTab, bulkPendingCount, handleBulkStatusUpdate, handleBulkHumanApproval]);

    const handleRowClick = (e) => {
        if (!e?.data) return;
        if (revealRequired()) setPendingReveal(e.data);
        else setSelectedViolation(e.data);
    };

    // Opens the content only after the view is audited.
    const confirmReveal = async () => {
        const row = pendingReveal;
        if (!row || revealing) return;
        setRevealing(true);
        try {
            await threatDetectionApi.auditContentView(row.refId, row.id);
            setSelectedViolation(row);
            setPendingReveal(null);
        } catch (e) {
            func.setToast(true, true, "Could not record this access in audit data. Please try again.");
        } finally {
            setRevealing(false);
        }
    };

    const handleAddSearchFilter = useCallback((text, side, line) => {
        const parsed = filterFromEditorSelection(text, line, side);
        if (!parsed) {
            func.setToast(true, true, "Select a field and value, like host: example.com");
            return;
        }
        setAdvancedFilters((prev) => addAdvancedFilter(prev, parsed));
        func.setToast(true, false, "Added as search filter");
    }, []);

    useEffect(() => {
        const api = gridRef.current?.api;
        if (!api) return;
        const ids = new Set([prevSelectedIdRef.current, selectedViolation?.id].filter(Boolean));
        if (ids.size > 0) {
            const nodes = [];
            api.forEachNode(n => { if (ids.has(n.data?.id)) nodes.push(n); });
            if (nodes.length) api.redrawRows({ rowNodes: nodes });
        }
        prevSelectedIdRef.current = selectedViolation?.id ?? null;
    }, [selectedViolation]);

    const getRowClass = useCallback((params) => {
        return params.data?.id === selectedViolation?.id ? "violations-row-selected" : undefined;
    }, [selectedViolation]);

    // Active/Under Review/Ignored/Skills Evaluations mirror SusDataTable.jsx (old UI) exactly.
    // Misconfigured Settings is new here - both it and Skills Evaluations are gated to Endpoint
    // Security, matching where skillEvaluationMode/configEvaluationMode actually take effect
    // server-side.
    const tabItems = useMemo(() => {
        const statusCounts = summaryData?.statusCounts || {};
        const withCount = (label, key) => {
            const count = statusCounts[key];
            return typeof count === "number" ? `${label} (${count.toLocaleString()})` : label;
        };
        const items = [
            { id: "active", content: withCount("Active", "ACTIVE") },
            { id: "under_review", content: withCount("Under Review", "UNDER_REVIEW") },
            { id: "ignored", content: withCount("Ignored", "IGNORED") },
        ];
        if (isEndpointSecurityCategory()) {
            // Tabs' `badge` prop is declared in this Polaris version's types but not actually
            // rendered by the component - `content` is also strictly a string, not a node, so
            // there's no way to attach a real Badge here. Folding "(Beta)" into the label is the
            // only thing that reliably renders.
            items.push({ id: "needs_approval", content: "Needs Approval (Beta)" });
            if ((summaryData?.vulnerableAppsCount || 0) > 0 || currentTab === "vulnerable_apps") {
                items.push({ id: "vulnerable_apps", content: "Vulnerable Apps (Beta)" });
            }
            items.push({ id: "skills_evaluations", content: "Skills Evaluations (Beta)" });
            items.push({ id: "misconfigured_settings", content: "Misconfigured Settings (Beta)" });
        }
        if (isAgenticSecurityCategory()) {
            const haCount = summaryData?.humanApprovalCount;
            items.push({
                id: "human_approval",
                content: <HumanApprovalTabLabel count={haCount} />,
                accessibilityLabel: humanApprovalTabAccessibilityLabel(haCount),
            });
        }
        if (skippedChecksEnabled()) items.push(SKIPPED_CHECKS_TAB);
        return items;
    }, [summaryData, currentTab]);
    const selectedTabIndex = Math.max(0, tabItems.findIndex(t => t.id === currentTab));

    const tableComponent = (
        <Box key="table" className="violations-table-wrap">
            <Box paddingBlockEnd="3">
                <Tabs
                    tabs={tabItems}
                    selected={selectedTabIndex}
                    onSelect={(index) => handleTabSelect(tabItems[index].id)}
                />
            </Box>
            {isSkippedChecksTab ? (
                <SkippedChecksTable startTimestamp={startTimestamp} endTimestamp={endTimestamp} />
            ) : (
                <AgGridTable
                    key={`violations-grid-${tableKey}-${startTimestamp}-${endTimestamp}`}
                    rowData={rows}
                    columnDefs={colDefs}
                    defaultColDef={DEFAULT_COL_DEF}
                    autoSizeStrategy={AUTO_SIZE_STRATEGY}
                    searchPlaceholder="Search violations"
                    searchValue={payloadSearch}
                    onSearchChange={setPayloadSearch}
                    searchAccessory={
                        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                            <ActivityGroupingToggle pressed={groupActivities} onToggle={() => { setGroupActivities(!groupActivities); triggerTableRefresh(); }} />
                            <AdvancedPayloadSearch
                                filters={advancedFilters}
                                onChange={setAdvancedFilters}
                                showTags={false}
                            />
                        </HorizontalStack>
                    }
                    searchBelow={advancedFilters.length > 0 ? (
                        <AdvancedPayloadSearch
                            filters={advancedFilters}
                            onChange={setAdvancedFilters}
                            showButton={false}
                        />
                    ) : null}
                    fetchTrigger={advancedFilters}
                    onRowClicked={handleRowClick}
                    suppressRowClickSelection
                    getRowStyle={() => ({ cursor: "pointer" })}
                    getRowClass={getRowClass}
                    gridRef={gridRef}
                    rowSelection={{
                        mode: "multiRow",
                        // Dedicated checkbox column (colDef-level checkboxSelection is deprecated in
                        // AG Grid v32+ and, combined with rowModelType="serverSide", stopped rendering
                        // altogether — this is the supported replacement).
                        checkboxes: true,
                        headerCheckbox: true,
                        // selectAll: "currentPage"/"filtered" only work for rowModelType="clientSide"
                        // (AG Grid warns and ignores it otherwise) — SSRM's header checkbox always
                        // does the abstract "select all" below, regardless of this setting. We handle
                        // reading the actual selection ourselves (see getSelectedIds/onSelectionChanged)
                        // instead of fighting that, so this is left at the SSRM-only default.
                        enableClickSelection: false,
                    }}
                    onSelectionChanged={(e) => {
                        let count = 0;
                        let pendingCount = 0;
                        e.api.forEachNode(node => {
                            if (!node.stub && node.isSelected()) {
                                count++;
                                if (isHumanApprovalPending(node.data?.humanResponse)) pendingCount++;
                            }
                        });
                        setBulkSelectedCount(count);
                        setBulkPendingCount(pendingCount);
                    }}
                    bulkActionCount={bulkSelectedCount}
                    bulkActions={bulkActions}
                    onClearBulk={clearBulkSelection}
                    paginationPageSize={50}
                    paginationPageSizeSelector={[20, 50, 100]}
                    height={500}
                    domLayout="normal"
                    onServerFetch={onServerFetch}
                    filterStateUrl={gridFilterKey.current}
                    serverSideRowModel
                    getRowId={(params) => params.data.id}
                />
            )}
        </Box>
    );

    const components = [
        <ViolationsDashboard
            key="dashboard"
            summaryData={summaryData}
            usernameMap={usernameMap}
            summary={summary}
            onSeverityClick={handleSeverityClick}
            activeSeverityFilter={activeSeverityFilter}
            onPolicyClick={handlePolicyClick}
            activePolicyFilter={activePolicyFilter}
            onClearPolicySelection={handleClearPolicySelection}
            onHostClick={handleHostClick}
            activeHostFilter={activeHostFilter}
            onClearHostSelection={handleClearHostSelection}
            onAssetClick={handleAssetClick}
            activeAssetFilter={activeAssetFilter}
            onClearAssetSelection={handleClearAssetSelection}
            onTypeClick={handleTypeClick}
            activeTypeFilter={activeTypeFilter}
            selectedCard={selectedCard}
            onOpenCardClick={handleOpenCardClick}
            onOtherCardClick={handleOtherCardClick}
            onOtherBreakdownClick={handleOtherBreakdownClick}
            activeStatusValue={activeStatusValue}
            currentTab={currentTab}
            latencyData={latencyData}
            startTimestamp={startTimestamp}
            endTimestamp={endTimestamp}
        />,
        tableComponent,
        <ViolationFlyout
            key="flyout"
            violation={selectedViolation}
            toAttemptRow={toAttemptRow}
            show={selectedViolation !== null}
            onClose={() => setSelectedViolation(null)}
            onAddAsSearchFilter={handleAddSearchFilter}
            onStatusUpdate={handleCaseUpdate}
            onHumanApproval={(response) => selectedViolation && handleHumanApproval(selectedViolation, response)}
        />,
        <Modal
            key="reveal-content"
            open={!!pendingReveal}
            onClose={() => { if (!revealing) setPendingReveal(null); }}
            title="Show Guardrail Activity?"
            primaryAction={{ content: "Show content", onAction: confirmReveal, loading: revealing }}
            secondaryActions={[{ content: "Cancel", onAction: () => setPendingReveal(null), disabled: revealing }]}
        >
            <Modal.Section>
                <Text variant="bodyMd">
                    Guardrail Activity can contain sensitive data. Your email, IP address and the time of
                    this access will be recorded in audit data.
                </Text>
            </Modal.Section>
        </Modal>,
        <ReviewCaseModal
            key="review-case"
            open={reviewModalOpen}
            onClose={() => setReviewModalOpen(false)}
            onConfirm={(caseFields) => { setReviewModalOpen(false); handleBulkStatusUpdate("UNDER_REVIEW", "marked for review", caseFields); }}
            summary={`${bulkSelectedCount} selected event${bulkSelectedCount === 1 ? "" : "s"} will be marked for review.`}
        />,
        <Modal
            key="delete-confirm"
            open={deleteConfirmOpen}
            onClose={() => setDeleteConfirmOpen(false)}
            title="Delete selected events"
            primaryAction={{ content: "Delete", destructive: true, onAction: handleBulkDelete }}
            secondaryActions={[{ content: "Cancel", onAction: () => setDeleteConfirmOpen(false) }]}
        >
            <Modal.Section>
                <Text variant="bodyMd" color="subdued">
                    {`This will permanently delete ${bulkSelectedCount} selected event${bulkSelectedCount === 1 ? "" : "s"}. This action cannot be undone.`}
                </Text>
            </Modal.Section>
        </Modal>,
        <Modal
            key="approve-server"
            open={approveRow !== null}
            onClose={() => setApproveRow(null)}
            title="Approve server"
            primaryAction={{ content: "Approve", loading: approveLoading, onAction: submitInlineApprove }}
            secondaryActions={[{ content: "Cancel", onAction: () => setApproveRow(null) }]}
        >
            <Modal.Section>
                <VerticalStack gap="4">
                    <Text variant="bodyMd">
                        Approving <Text as="span" fontWeight="semibold">{approveRow?.host || "this server"}</Text> will
                        allow it to bypass the <Text as="span" fontWeight="semibold">{approveRow?.filterId || "policy"}</Text> guardrail policy on future requests.
                    </Text>
                    <VerticalStack gap="2">
                        <RadioButton
                            label="Always"
                            name="approveMode"
                            checked={approveMode === "ALWAYS"}
                            onChange={() => setApproveMode("ALWAYS")}
                        />
                        <RadioButton
                            label="Number of days"
                            name="approveMode"
                            checked={approveMode === "DURATION"}
                            onChange={() => setApproveMode("DURATION")}
                        />
                    </VerticalStack>
                    {approveMode === "DURATION" && (
                        <TextField
                            label="Number of days"
                            type="number"
                            min={1}
                            value={approveDays}
                            onChange={setApproveDays}
                            autoComplete="off"
                        />
                    )}
                </VerticalStack>
            </Modal.Section>
        </Modal>,
        insights.granted ? (
            <InsightsFlyout
                key="insights"
                show={insights.open}
                onClose={insights.handleClose}
                startTimestamp={startTimestamp}
                endTimestamp={endTimestamp}
                initialInsightId={insights.initialInsightId}
                group={INSIGHT_GROUP.GUARDRAIL_VIOLATIONS}
            />
        ) : null,
    ];

    return (
        <PageWithMultipleCards
            title={
                <TitleWithInfo
                    titleText="Violations"
                    tooltipContent="A real-time log of every guardrail trigger across your agentic environment. Blocked prompts, suspicious tool calls, policy breaches, and more. Use this page to investigate incidents, understand what was sent, and take action."
                />
            }
            isFirstPage
            secondaryActions={
                <HorizontalStack gap="2" blockAlign="center">
                    <NewLayoutTooltip invert checked={newLayout} onChange={handleLayoutToggle} />
                    <InsightsEntryButton granted={insights.granted} onClick={insights.handleOpen} label="Guardrail Insights" />
                    {!isSkippedChecksTab && (
                        <Popover
                            active={moreActionsOpen}
                            activator={(
                                <Button onClick={() => setMoreActionsOpen((v) => !v)} disclosure removeUnderline>
                                    More Actions
                                </Button>
                            )}
                            autofocusTarget="first-node"
                            onClose={() => setMoreActionsOpen(false)}
                        >
                            <Popover.Pane fixed>
                                <Box minWidth="200px">
                                    <ActionList
                                        actionRole="menuitem"
                                        sections={[
                                            {
                                                items: [
                                                    {
                                                        content: "Export as JSON",
                                                        onAction: () => { setMoreActionsOpen(false); exportViolations(); },
                                                        prefix: <Box><Icon source={FileMinor} /></Box>,
                                                    },
                                                    {
                                                        content: "Export as CSV",
                                                        onAction: () => { setMoreActionsOpen(false); exportViolationsCsv(); },
                                                        prefix: <Box><Icon source={FileMinor} /></Box>,
                                                    },
                                                ],
                                            },
                                        ]}
                                    />
                                </Box>
                            </Popover.Pane>
                        </Popover>
                    )}
                </HorizontalStack>
            }
            primaryAction={
                <DateRangeFilter
                    initialDispatch={currDateRange}
                    dispatch={(dateObj) =>
                        dispatchCurrDateRange({ type: "update", period: dateObj.period, title: dateObj.title, alias: dateObj.alias })
                    }
                />
            }
            components={components}
        />
    );
}

export default Violations;
