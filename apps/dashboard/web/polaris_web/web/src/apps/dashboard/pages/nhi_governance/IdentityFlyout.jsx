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
import { inventoryAgentPath } from "../observe/agent_discovery/inventory/inventoryUtils";
import AssetIcon from "../observe/agentic/AssetIcon";
import { formatRelativeTime } from "./nhiUtils";
import { accessTokenExpiry, agentDisplayName, awsIdentityDetails, awsExpiry, awsIdentityLogo, awsIdentitySummary, awsSecretStatus, awsUsage, knownOwner, expiryText, fingerprintOf, isAwsIdentity, mcpServerOf, ownerOf, statusOf, usedForLabel } from "./identityModel";
import { buildIdentityFootprint, IDENTITY_FOOTPRINT_LEGEND } from "./identityFootprint";
import "../../components/layouts/style.css";

const NHI_VIOLATIONS_PATH = "/dashboard/nhi/violations";
const IDENTITY_VIOLATIONS_LIMIT = 200;
const STATUS_BADGE = { Active: "success", Expired: "critical", Disabled: undefined };
const SEVERITY_BADGE = { Critical: "critical", High: "warning", Medium: "attention", Low: undefined };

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

function detailsOf(identity, technical = false) {
    const meta = isAwsIdentity(identity) ? awsIdentityDetails(identity) : identity.metadata || {};
    if (isAwsIdentity(identity)) {
        const discovery = meta.discovery || {};
        if (!technical) return [
            ...(meta.workloads?.length ? meta.workloads.map((link, index) => ({
                label: meta.principal ? "Linked workload" : index ? "Also used by" : "Used by", value: link.name, href: inventoryAgentPath(link.id), external: false
            })) : [{ label: "Used by", value: identity.agentName }]),
            { label: "Last session issued", value: meta.latestSession?.createdAt },
            { label: "STS issuance window", value: meta.sessionWindow },
            { label: "Session coverage", value: meta.history && "The last recorded issuance is kept after the lookup window closes. Each scan checks up to 50 regional role events. Activity covers the preceding 24 hours." },
            ...meta.knowledgeBases.flatMap(kb => [
                { label: "Knowledge base", value: [kb.name, kb.state, kb.agentVersion].filter(Boolean).join(" · ") },
                { label: "Knowledge base ARN", value: kb.arn },
                { label: "Vector store", value: [kb.vectorStore, kb.collectionArn].filter(Boolean).join(" · ") },
                ...(kb.dataSources || []).map(source => ({ label: "Data source", value: [source.resourceType, source.bucketArn, source.kmsKeyArn].filter(Boolean).join(" · ") }))
            ]),
            { label: "Review grant", value: meta.broadTokenAccess && "An unconditional IAM Allow on * includes GetWorkloadAccessTokenForUserId. Check policy boundaries and explicit denies." },
            ...meta.sessions.map(session => ({
                label: "STS access key ID",
                value: [session.label, session.created && "Issued " + session.created,
                    session.expiry ? (session.expired ? "Expired " : "Expires ") + session.expiry : "Expiry unavailable"].filter(Boolean).join(" · ")
            })),
            ...(meta.roleEvents.length ? [
                { label: "CloudTrail · 24h", value: "Activity belongs to this role. Other workloads may also use it." },
                ...meta.roleEvents.map(event => ({ label: event.status + " · " + event.eventName, value: [meta.sessions.find(s => s.id === event.id)?.label, event.arn, event.time].filter(Boolean).join(" · ") }))
            ] : []),
            { label: "IAM user", value: meta.principal },
            { label: "Caller evidence", value: meta.principal && (meta.eventName ? [meta.eventName, meta.time].join(" · ") : "Declared by workload tag. Key ownership does not establish use.") },
            { label: "AWS key status", value: meta.credentialStatus },
            { label: "Key expires", value: meta.credentialExpiry },
            { label: "Key last used", value: meta.lastUsedAt },
            { label: "Last service", value: meta.lastUsedService },
            { label: "Key association", value: !meta.principal && identity.identityType === "IAM access key" && "This key belongs to the IAM user. It may be used by other AWS services." },
            { label: "Via gateway", value: meta.gateway !== identity.agentName && meta.gateway },
            ...awsUsage(identity).map(([name, detail], index) => ({
                label: index ? `Use ${index + 1}` : "Configured use", value: [name, detail].filter(Boolean).join(" · ")
            })),
            { label: "Downstream access", value: !meta.functionRole && meta.targets.some(t => t.functionArn && t.authentication === "GATEWAY_IAM_ROLE") && "The role authorizes the Lambda invocation. Credentials used inside the function are outside this discovery record." },
            { label: "Identity owner", value: ownerOf(identity) },
            { label: "Workload owner", value: knownOwner(discovery.ownership?.owner) },
            { label: "Workload creator tag", value: discovery.ownership?.declaredCreator },
            { label: "Created by (CloudTrail)", value: discovery.creator?.principal },
            { label: "Credential storage", value: meta.secretArn && meta.storage },
            { label: "Secret purpose", value: meta.secretPurpose },
            { label: identity.identityType === "IAM role" ? "Credentials" : "Token / secret", value: awsSecretStatus(identity)[1] },
            { label: "Declared type", value: meta.declaredCredentialType },
            { label: "Requested scopes", value: meta.scope },
            { label: "Token expiry", value: accessTokenExpiry(identity) ? func.prettifyEpoch(accessTokenExpiry(identity)) : null },
            { label: "Declared expiry", value: meta.declaredExpiry },
            { label: "Partial discovery", value: discovery.discoveryWarnings?.join(", ") || meta.discoveryWarnings?.join(", ") },
        ].filter(({ value }) => value);
        return [
            { label: "Workload ARN", value: discovery.resourceArn || identity.deviceId },
            { label: "Identity creator tag", value: meta.declaredCreator },
            { label: "Runtime ARN", value: discovery.runtimeArn },
            { label: "MCP host", value: mcpServerOf(identity) },
            { label: "Inbound authentication", value: meta.gateways.map(g => g.inboundAuth).filter(Boolean).join(", ") },
            { label: "Gateway owner", value: meta.gateways.map(g => knownOwner(g.gatewayOwner)).filter(Boolean).join(", ") },
            { label: "Credential type", value: meta.credentialType },
            { label: "Vendor", value: meta.vendor },
            { label: "Grant type", value: meta.grantType },
            { label: "Credential source", value: meta.credentialSource },
            { label: "Secret ARN", value: meta.secretArn },
            { label: "Secret owner", value: knownOwner(meta.secretOwner) },
            { label: "Secret rotation", value: meta.rotationEnabled == null ? null : meta.rotationEnabled ? "Enabled" : "Disabled" },
            { label: "Secret last rotated", value: meta.lastRotated },
            { label: "Next rotation", value: meta.nextRotation },
            { label: "Secret versions", value: meta.versionCount },
            { label: "Current version created", value: meta.currentVersionCreated },
            { label: "Secret last accessed", value: meta.secretLastAccessed },
            { label: "Trusted principals", value: meta.principals?.join(", ") },
            { label: "Managed policies", value: meta.managedPolicyArns?.join(", ") },
            { label: "Function secret references", value: meta.secretReferences },
            { label: "Policy references", value: meta.policySecretReferences?.map(s => s.secretArn).join(", ") },
            { label: "IAM statements", value: meta.identityStatements?.map(s => [s.effect, s.actions?.join(", "), s.resources?.join(", ")].filter(Boolean).join(" · ")).join(" | ") },
            { label: "Action groups", value: discovery.actionGroups?.map(g => [g.name, g.executor, g.functionArn].filter(Boolean).join(" · ")).join(", ") },
            { label: "Identity ARN", value: !meta.keyIdSuffix && identity.source },
            { label: "Harness", value: meta.harnessArn },
            { label: "Model", value: meta.model },
            { label: "Execution role", value: meta.executionRole },
            { label: "Gateway", value: meta.gatewayArn },
            { label: "Direct MCP servers", value: discovery.remoteMcpServers?.map(s => [s.name, s.host, s.selectors?.join(", ")].filter(Boolean).join(" · ")).join(" | ") },
            { label: "Gateway role", value: meta.gatewayRole },
            { label: "Target", value: meta.target },
            { label: "Gateway to target", value: meta.authentication },
            { label: "Tools", value: meta.tools },
            { label: "Tool selectors", value: meta.selectors },
            { label: "Lambda function", value: meta.functionArn },

            { label: "Discovery evidence", value: meta.evidence },
            { label: "First seen", value: identity.firstSeenAt && func.prettifyEpoch(identity.firstSeenAt) },
            { label: "Last seen", value: identity.lastSeenAt && func.prettifyEpoch(identity.lastSeenAt) },
        ].filter(({ value }) => value);
    }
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

    const cloud = isAwsIdentity(identity);
    const tabs = useMemo(() => [
        { id: "overview", content: "Overview" },
        { id: "violations", content: total == null ? "Violations" : `Violations (${total})` },
    ], [total]);

    if (!identity) return null;
    const status = statusOf(identity);
    const workloadCount = identity.metadata?.workloads?.length || 0;
    const workloadLabel = workloadCount > 1 ? workloadCount + " workloads" : identity.agentName;

    const header = (
        <>
            <DetailPanelHeader
                icon={cloud ? <Avatar source={awsIdentityLogo(identity)} shape="square" size="small" /> : <AssetIcon assetTagValue={identity.agentName} />}
                title={identity.identityName}
                badge={cloud ? null : (
                    <HorizontalStack gap="2" blockAlign="center">
                        <Badge status={STATUS_BADGE[status]}>{status}</Badge>
                        {usedForLabel(identity) && <Badge>{`For ${usedForLabel(identity)}`}</Badge>}
                    </HorizontalStack>
                )}
                subtitle={[cloud ? awsIdentitySummary(identity) : identity.identityType || "Identity", cloud ? workloadLabel : agentDisplayName(identity.agentName)]}
                onClose={onClose}
            />
            <Box paddingInlineStart="1" paddingInlineEnd="1">
                <Tabs tabs={tabs} selected={selectedTab} onSelect={setSelectedTab} />
            </Box>
            <Divider />
        </>
    );

    const [expiry, , expiryColor] = cloud ? awsExpiry(identity) : [];
    const stats = cloud ? [
        { title: "AWS account", data: identity.metadata?.accountId || "-" },
        { title: "Region", data: identity.metadata?.region || "-" },
        { title: identity.identityType === "IAM role" ? "Session expiry" : "Expires", data: expiry, color: expiryColor },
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
                            <FootprintGraph key={identity.hexId} title={isAwsIdentity(identity) ? (awsIdentityDetails(identity).roleEvents.length || awsIdentityDetails(identity).sessions.length ? "Configured access and role activity" : "Configured access") : "Identity footprint"} buildModel={buildFootprint} legend={IDENTITY_FOOTPRINT_LEGEND} />
                            <Section title="Details">
                                <DetailGrid items={detailsOf(identity)} labelWidth="160px" valueMaxWidth="460px" valueWeight="regular" />
                            </Section>
                            {cloud && (
                                <Section title="AWS details">
                                    <DetailGrid items={detailsOf(identity, true)} labelWidth="160px" valueMaxWidth="460px" valueWeight="regular" />
                                </Section>
                            )}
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
