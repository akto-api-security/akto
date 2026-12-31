import React, { useCallback, useEffect, useMemo, useState } from "react";
import { Avatar, Badge, Box, Divider, HorizontalStack, Spinner, Tabs, Text, VerticalStack } from "@shopify/polaris";
import DetailPanelHeader from "@/apps/dashboard/components/shared/DetailPanelHeader";
import SummaryCardInfo from "@/apps/dashboard/components/shared/SummaryCardInfo";
import TooltipText from "@/apps/dashboard/components/shared/TooltipText";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import func from "@/util/func";
import AgenticFlyoutShell from "../observe/agentic/AgenticFlyoutShell";
import FootprintGraph from "../observe/agentic/FootprintGraph";
import DetailGrid from "../observe/agentic/DetailGrid";
import observeRequests from "../observe/api";
import AssetIcon from "../observe/agentic/AssetIcon";
import { formatRelativeTime } from "./nhiUtils";
import { inventoryAgentPath } from "../observe/agent_discovery/inventory/inventoryUtils";
import { accessTokenExpiry, agentDisplayName, cloudExpiryText, cloudIconOf, cloudServiceHostOf, expiryText, isCloudIdentity, secretNameOf, fingerprintOf, valueFingerprintOf, mcpServerOf, ownerOf, statusOf, usedForLabel } from "./identityModel";
import { buildIdentityFootprint, IDENTITY_FOOTPRINT_LEGEND } from "./identityFootprint";
import "../../components/layouts/style.css";

const NHI_VIOLATIONS_PATH = "/dashboard/nhi/violations";
const IDENTITY_VIOLATIONS_LIMIT = 200;
const STATUS_BADGE = { Active: "success", Expired: "critical", Disabled: undefined, Removed: undefined };
const SEVERITY_BADGE = { Critical: "critical", High: "warning", Medium: "attention", Low: undefined };

const VIOLATION_COL_DEF = { cellStyle: { display: "flex", alignItems: "center" } };

const VIOLATION_COLS = [
    { field: "violationType", headerName: "Violation", flex: 2, minWidth: 220 },
    { field: "severity", headerName: "Severity", width: 120, cellRenderer: (p) => <Badge status={SEVERITY_BADGE[p.value]}>{p.value}</Badge> },
    { field: "status", headerName: "Status", width: 120 },
    { field: "discovered", headerName: "Discovered", width: 140 },
];

// A summary value that ellipsizes in its column and shows the full text on hover.
const truncated = (value) => (
    <Box minWidth="0" paddingInlineEnd="2">
        <TooltipText tooltip={value} text={value} textProps={{ variant: "bodyMd", fontWeight: "semibold" }} />
    </Box>
);

function Section({ title, children }) {
    return (
        <VerticalStack gap="3">
            <Text as="h3" variant="headingSm">{title}</Text>
            {children}
        </VerticalStack>
    );
}

const isAzure = (identity) => identity.sourceType === "AZURE_FOUNDRY";

function cloudDetailsOf(identity) {
    const meta = identity.metadata || {};
    const azure = isAzure(identity);
    const roles = (meta.roleAssignments || []).map((item) => `${item.role} on ${item.scope.split("/").pop()}`);
    const date = (value) => (value ? func.prettifyEpoch(Math.floor(Date.parse(value) / 1000)) : "");
    return [
        { label: "Type", value: identity.identityType },
        { label: "Used by", value: identity.agentName, href: inventoryAgentPath(identity.agentCollectionId), external: false },
        { label: "Also used by", value: identity.sharedWith?.join(", ") },
        { label: "Owner", value: [ownerOf(identity), identity.metadata?.ownerType].filter(Boolean).join(" · ") || "-" },
        { label: "Gateway", value: meta.gateway },
        { label: meta.gateway ? "Tool" : "Used for", value: meta.target },
        { label: "Service", value: cloudServiceHostOf(identity) },
        { label: "Client ID", value: meta.clientId },
        { label: "Credential type", value: meta.declaredType },
        { label: "Secret reference", value: (meta.secretArn || meta.secretName) && secretNameOf(identity) },
        { label: "Fingerprint", value: valueFingerprintOf(identity), tooltip: "First 12 characters of the SHA-256 of the secret value. Rows with the same fingerprint hold the same value. The value itself is never stored." },
        { label: "Auth type", value: meta.authType },
        { label: "Foundry project", value: [meta.resource, meta.project].filter(Boolean).join(" / ") },
        { label: azure ? "Principal ID" : "IAM user", value: meta.principal },
        { label: "Azure roles", value: roles.join(", ") },
        { label: "Readable by", value: meta.readableBy?.join(", ") },
        { label: "Graph permissions", value: meta.graphPermissions?.join(", ") },
        { label: "Delegated scopes", value: meta.delegatedScopes?.join(", ") },
        { label: "Last token issued", value: date(meta.lastIssuedAt) },
        { label: "Created", value: date(meta.createdAt) },
        { label: "Last used", value: date(meta.lastUsedAt) },
        { label: "Secret last rotated", value: date(meta.secretLastRotated) || (identity.lastRotatedAt > identity.createdAt ? func.prettifyEpoch(identity.lastRotatedAt) : "") },
        { label: "Secret last accessed", value: meta.secretLastAccessed && new Date(meta.secretLastAccessed).toLocaleDateString("en-US", { month: "short", day: "numeric", year: "numeric", timeZone: "UTC" }) },
        { label: "Secret next rotation", value: date(meta.secretNextRotation) },
        { label: azure ? "Source" : "ARN", value: identity.source },
        { label: "First seen", value: identity.firstSeenAt ? func.prettifyEpoch(identity.firstSeenAt) : "" },
    ].filter((item) => item.value);
}

function detailsOf(identity) {
    if (isCloudIdentity(identity)) return cloudDetailsOf(identity);
    const meta = identity.metadata || {};
    const fingerprint = fingerprintOf(identity);
    return [
        { label: "Used for", value: usedForLabel(identity) },
        { label: "Type", value: identity.identityType },
        { label: "AI agent", value: agentDisplayName(identity.agentName) },
        { label: "MCP server", value: mcpServerOf(identity), href: meta.serverUrl },
        { label: "Scope", value: meta.scope },
        { label: "Client ID", value: meta.clientId },
        { label: "Issuer", value: meta.issuer },
        { label: "Plan", value: meta.subscriptionType },
        { label: "Refresh token expires", value: expiryText(identity.expiryDate) },
        { label: "Access token expires", value: expiryText(accessTokenExpiry(identity)), tooltip: "Short-lived; the agent renews it with the refresh token when it next uses it." },
        { label: "Fingerprint", value: fingerprint, tooltip: "First and last characters of the refresh token; the value itself is never stored." },
        { label: "Source", value: identity.source },
        { label: "First seen", value: identity.firstSeenAt ? func.prettifyEpoch(identity.firstSeenAt) : "" },
        { label: "Last seen", value: identity.lastSeenAt ? func.prettifyEpoch(identity.lastSeenAt) : "" },
    ];
}

export default function IdentityFlyout({ identity, show, onClose }) {
    const [selectedTab, setSelectedTab] = useState(0);
    const [violations, setViolations] = useState(null);
    const [severityCounts, setSeverityCounts] = useState({});
    const [total, setTotal] = useState(null);

    useEffect(() => {
        setSelectedTab(0);
        setViolations(null);
        setSeverityCounts({});
        setTotal(null);
        if (!identity?.hexId) return;
        let cancelled = false;
        observeRequests.fetchViolationsByIdentity(identity.hexId, { limit: IDENTITY_VIOLATIONS_LIMIT })
            .then(({ violations: rows, total: count, stats }) => {
                if (cancelled) return;
                setViolations((rows || []).map((v) => ({ ...v, id: v.hexId || v.id, discovered: formatRelativeTime(v.discoveredAt, "Unknown") })));
                setTotal(count || 0);
                setSeverityCounts(stats?.bySeverityOpen || {});
            })
            .catch(() => { if (!cancelled) { setViolations([]); setTotal(0); } });
        return () => { cancelled = true; };
    }, [identity?.hexId]);

    const buildFootprint = useCallback(() => buildIdentityFootprint({ identity, severityCounts }), [identity, severityCounts]);

    const openViolation = useCallback((e) => {
        if (!e.data) return;
        sessionStorage.setItem("nhi_pending_violation", JSON.stringify(e.data));
        onClose();
        window.location.href = NHI_VIOLATIONS_PATH;
    }, [onClose]);

    const tabs = useMemo(() => [
        { id: "overview", content: "Overview" },
        { id: "violations", content: total == null ? "Violations" : `Violations (${total})` },
    ], [total]);

    if (!identity) return null;
    const status = statusOf(identity);
    const cloud = isCloudIdentity(identity);
    const agentLabel = cloud ? identity.agentName : agentDisplayName(identity.agentName);

    const header = (
        <>
            <DetailPanelHeader
                icon={cloud ? <Avatar source={cloudIconOf(identity)} shape="square" size="small" /> : <AssetIcon assetTagValue={identity.agentName} />}
                title={identity.identityName}
                badge={(
                    <HorizontalStack gap="2" blockAlign="center">
                        <Badge status={STATUS_BADGE[status]}>{status}</Badge>
                        {usedForLabel(identity) && <Badge>{`For ${usedForLabel(identity)}`}</Badge>}
                    </HorizontalStack>
                )}
                subtitle={[identity.identityType || "Identity", agentLabel]}
                onClose={onClose}
            />
            <Box paddingInlineStart="1" paddingInlineEnd="1">
                <Tabs tabs={tabs} selected={selectedTab} onSelect={setSelectedTab} />
            </Box>
            <Divider />
        </>
    );

    const stats = cloud ? [
        isAzure(identity) ? { title: "Subscription", data: truncated(identity.metadata?.subscriptionId || "-"), isComp: true }
            : { title: "AWS account", data: identity.metadata?.accountId || "-" },
        { title: "Region", data: identity.metadata?.region || "-" },
        { title: "Expires", data: cloudExpiryText(identity) },
        { title: "Last seen", data: identity.lastSeenAt ? formatRelativeTime(identity.lastSeenAt) : "-" },
    ] : [
        { title: "Agent account", data: truncated(ownerOf(identity) || "-"), isComp: true },
        { title: "OS user · device", data: truncated([identity.osUser, identity.deviceLabel].filter(Boolean).join(" · ") || "-"), isComp: true },
        { title: "Refresh token expires", data: expiryText(identity.expiryDate) },
        { title: "Last rotated", data: identity.lastRotatedAt ? formatRelativeTime(identity.lastRotatedAt) : "-" },
    ];

    return (
        <AgenticFlyoutShell show={show} width={800} header={header}>
            <Box style={{ flex: 1, minHeight: 0, overflowY: "auto", display: "flex", flexDirection: "column" }}>
                {selectedTab === 0 && (
                    <Box padding="5">
                        <VerticalStack gap="5">
                            <SummaryCardInfo summaryItems={stats} />
                            <FootprintGraph key={`${identity.hexId}:${JSON.stringify(severityCounts)}`} title="Identity footprint" buildModel={buildFootprint} legend={IDENTITY_FOOTPRINT_LEGEND} />
                            <Section title="Details">
                                <DetailGrid items={detailsOf(identity)} labelWidth="160px" valueMaxWidth="460px" valueWeight="regular" />
                            </Section>
                        </VerticalStack>
                    </Box>
                )}
                {selectedTab === 1 && (
                    <Box padding="2" style={{ flex: 1, minHeight: 0, display: "flex", flexDirection: "column" }}>
                        {violations == null ? (
                            <Box padding="8"><Spinner accessibilityLabel="Loading violations" size="large" /></Box>
                        ) : (
                            <AgGridTable
                                rowData={violations}
                                columnDefs={VIOLATION_COLS}
                                defaultColDef={VIOLATION_COL_DEF}
                                noOuterBorder
                                height={480}
                                domLayout="normal"
                                rowHeight={48}
                                headerHeight={40}
                                onRowClicked={openViolation}
                                getRowStyle={() => ({ cursor: "pointer" })}
                                suppressCellFocus
                                getRowId={(params) => params.data.id}
                            />
                        )}
                    </Box>
                )}
            </Box>
        </AgenticFlyoutShell>
    );
}
