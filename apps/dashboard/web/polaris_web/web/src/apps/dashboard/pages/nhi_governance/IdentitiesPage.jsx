import React, { useCallback, useEffect, useMemo, useReducer, useRef, useState } from "react";
import { produce } from "immer";
import { Avatar, Badge, Box, Card, Divider, HorizontalGrid, HorizontalStack, Icon, Link, Modal, Tabs, Text, TextField, VerticalStack } from "@shopify/polaris";
import { SearchMinor } from "@shopify/polaris-icons";
import PageWithMultipleCards from "../../components/layouts/PageWithMultipleCards";
import Dropdown from "../../components/layouts/Dropdown";
import DateRangeFilter from "../../components/layouts/DateRangeFilter";
import SpinnerCentered from "../../components/progress/SpinnerCentered";
import TooltipText from "@/apps/dashboard/components/shared/TooltipText";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import FilterToggleButtons from "@/apps/dashboard/components/shared/FilterToggleButtons";
import func from "@/util/func";
import { isAgenticSecurityCategory } from "@/apps/main/labelHelper";
import values from "@/util/values";
import AgenticStatsCard from "../observe/agentic/AgenticStatsCard";
import AgenticTopListCard from "../observe/agentic/AgenticTopListCard";
import AgentLogo from "../observe/agent_discovery/inventory/AgentLogo";
import { inventoryAgentPath } from "../observe/agent_discovery/inventory/inventoryUtils";
import AssetIcon from "../observe/agentic/AssetIcon";
import observeRequests from "../observe/api";
import { formatRelativeTime } from "./nhiUtils";
import { ViolationBubbles } from "./nhiViolationsData";
import AgGridRow from "@/apps/dashboard/components/tables/rows/AgGridRow";
import { OsIcon } from "../observe/agentic/DeviceEndpoints";
import { OS_ICON_KEYS } from "../observe/atlas/devices_employees/peopleConstants";
import { ageText, agentDisplayName, agentServiceOf, awsAttribution, awsExpiry, awsIdentityDetails, awsIdentityLogo, awsIdentitySummary, awsTargetLogo, bedrockLogo, awsUsage, expiryText, fingerprintOf, isAwsIdentity, isExpiringSoon, mcpServerOf, osKeyOf, ownerOf, scopeText, statusOf, storageOf, USED_FOR_LABELS } from "./identityModel";
import IdentityFlyout from "./IdentityFlyout";
import "../../components/layouts/style.css";

// Expiry states, defined once on the server (fetchNhiIdentitiesStats / fetchAllNhiIdentities).
const LIFECYCLE = [
    { key: "EXPIRED", label: "Expired", color: "#DC2626" },
    { key: "EXPIRING_SOON", label: "Expiring soon", color: "#F97316" },
    { key: "NO_EXPIRY", label: "No expiry recorded", color: "#EAB308" },
    { key: "HEALTHY", label: "Healthy", color: "#4cbebb" },
];
const LIFECYCLE_BY_LABEL = Object.fromEntries(LIFECYCLE.map((l) => [l.label, l.key]));
const TYPE_COLORS = ["#9642FC", "#4cbebb", "#EAB308", "#4F46E5", "#D1D5DB"];
// owner.emailCategory as stored at write time; anything else counts as unknown.
const OWNER_CATEGORIES = [
    { key: "enterprise", label: "Company", color: "#4cbebb" },
    { key: "personal", label: "Personal", color: "#DC2626" },
    { key: "unknown", label: "Unknown", color: "#D1D5DB" },
];
const STATUS_BADGE = { Active: "success", Expired: "critical", Disabled: undefined };
const USED_FOR_TABS = [
    { id: "AI_AGENT", content: "AI Agents", color: "#9642FC" },
    { id: "MCP_SERVER", content: "MCP Servers", color: "#4cbebb" },
];

const SORT_FIELDS = { expiryDate: "expiryDate" };

const THEME_PARAMS = {
    fontSize: 13,
    selectedRowBackgroundColor: "#F8F5FF",
    rowHoverColor: "#FAFAFB",
    checkboxCheckedBackgroundColor: "#6200EA",
    checkboxCheckedBorderColor: "#6200EA",
};
const DEFAULT_COL_DEF = { sortable: false, resizable: true, filter: false, cellStyle: { display: "flex", alignItems: "center" } };
const ROW_SELECTION = { mode: "multiRow", checkboxes: true, headerCheckbox: true, enableClickSelection: false };
const SELECTION_COLUMN_DEF = { pinned: "left" };

// Name with a second line, like the AI Inventory's name cell.
const twoLine = (icon, title, sub, bold, color) => (
    <Box width="100%" minWidth="0">
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            {icon}
            <Box minWidth="0" width="100%">
                <VerticalStack gap="0">
                    <TooltipText text={title} tooltip={title} textProps={{ variant: "bodyMd", color, fontWeight: bold ? "medium" : undefined }} />
                    {sub && <TooltipText text={sub} tooltip={sub} textProps={{ variant: "bodySm", color: "subdued" }} />}
                </VerticalStack>
            </Box>
        </HorizontalStack>
    </Box>
);
const OWNER_CATEGORY_LABELS = Object.fromEntries(OWNER_CATEGORIES.map((c) => [c.key, c.label]));

// What it is: credential type and fingerprint, with the agent holding it underneath.
const logo = source => <Avatar source={source} shape="square" size="extraSmall" />;
const identityCell = ({ data }) => {
    if (!data) return null;
    if (isAwsIdentity(data)) return twoLine(logo(awsIdentityLogo(data)), data.identityName, awsIdentitySummary(data), true);
    return twoLine(<AssetIcon assetTagValue={data.agentName} />, [data.identityType || "Credential", fingerprintOf(data)].filter(Boolean).join(" · "),
        data.agentName ? `held by ${agentDisplayName(data.agentName)}` : "", true);
};
// Who owns it: the account the agent is signed in with, and whether it is a company or personal one.
const ownerCell = ({ data }) => data
    ? twoLine(null, data.ownerEmail || "Unknown", OWNER_CATEGORY_LABELS[data.owner?.emailCategory] || OWNER_CATEGORY_LABELS.unknown)
    : null;
// What it can access: the MCP server or the agent's own service, and the scope recorded with the token.
const accessCell = ({ data }) => {
    if (!data) return null;
    if (isAwsIdentity(data)) {
        const [first, ...more] = awsUsage(data);
        const target = awsIdentityDetails(data).targets[0];
        return twoLine(logo(awsTargetLogo(target) || awsIdentityLogo(data)), first[0], more.length ? `+${more.length} more in details` : first[1]);
    }
    const service = data.usedFor === "MCP_SERVER" ? data.mcpServer : agentServiceOf(data.agentName);
    if (!service) return twoLine(null, USED_FOR_LABELS[data.usedFor] || "-", scopeText(data));
    return twoLine(<AssetIcon assetTagValue={service} />, service, scopeText(data));
};
// Where it is: the device, drawn like the Devices tab (atlas DeviceCellRenderer). The OS user is in the flyout.
const deviceCell = ({ data }) => data
    ? <AgGridRow icon={<OsIcon os={OS_ICON_KEYS[osKeyOf(data)]} />} label={data.deviceLabel || "-"} isBold />
    : null;
const expiresCell = ({ data }) => {
    if (!data) return null;
    const color = data.status === "Expired" ? "critical" : (isExpiringSoon(data.expiryDate) ? "warning" : undefined);
    return (
        <VerticalStack gap="0">
            <Text variant="bodyMd" color={color}>{expiryText(data.expiryDate)}</Text>
            <Text variant="bodySm" color="subdued">{ageText(data)}</Text>
        </VerticalStack>
    );
};
const storedCell = ({ data }) => {
    if (!data) return null;
    const { label, detail } = storageOf(data);
    return twoLine(null, label, detail);
};
const violationsCell = ({ data }) => data ? <ViolationBubbles critical={data.violCrit} high={data.violHigh} medium={data.violMed} /> : null;
const statusCell = ({ data }) => data ? (
    <VerticalStack gap="1" inlineAlign="start">
        <Badge status={STATUS_BADGE[data.status]}>{isAwsIdentity(data) && data.status === "Active" ? "Configured" : data.status}</Badge>
        {data.lastSeenAt > 0 && <Text variant="bodySm" color="subdued">reported {formatRelativeTime(data.lastSeenAt)}</Text>}
    </VerticalStack>
) : null;

const COL_DEFS = [
    { field: "identityName", headerName: "Identity", width: 280, minWidth: 200, pinned: "left", cellRenderer: identityCell },
    { field: "ownerEmail", headerName: "Owner", width: 200, cellRenderer: ownerCell,
        headerTooltip: "The account the agent is signed in with. For an MCP server's token, the account behind it is not recorded, so this is the agent's account." },
    { field: "access", headerName: "Access", width: 240, cellRenderer: accessCell,
        headerTooltip: "The service the credential unlocks, and its scope as granted when the token was issued (not checked live)." },
    { field: "deviceLabel", headerName: "Device", width: 220, cellRenderer: deviceCell },
    { field: "expiryDate", headerName: "Expires", width: 130, sortable: true, cellRenderer: expiresCell },
    { field: "source", headerName: "Stored in", width: 220, cellRenderer: storedCell },
    { field: "violations", headerName: "Violations", width: 130, cellRenderer: violationsCell },
    { field: "status", headerName: "Status", width: 150, cellRenderer: statusCell,
        headerTooltip: "Reported: when the device last sent this credential (it sends only when the credential changes)." },
];

const usedByCell = ({ data, openDetails }) => {
    if (!data) return null;
    const links = data.metadata?.workloads || [];
    if (!links.length) return twoLine(null, data.agentName || "—");
    const { id, name } = links[0];
    const gateway = links.length === 1 && isAwsIdentity(data) && awsIdentityDetails(data).gateway;
    return (
        <Box width="100%" minWidth="0">
            <HorizontalStack gap="1" blockAlign="center" wrap={false}>
                <AgentLogo id={id} name={name} />
                <Box minWidth="0" width="100%">
                    <VerticalStack gap="0">
                        <Link url={inventoryAgentPath(id)}><TooltipText text={name} tooltip={name} textProps={{ variant: "bodyMd" }} /></Link>
                        {links.length > 1 && <Link onClick={() => openDetails(data)}>+{links.length - 1} more</Link>}
                        {gateway && <TooltipText text={`via ${gateway}`} tooltip={gateway} textProps={{ variant: "bodySm", color: "subdued" }} />}
                    </VerticalStack>
                </Box>
            </HorizontalStack>
        </Box>
    );
};

const ARGUS_COLUMNS = [
    { ...COL_DEFS.find(c => c.field === "identityName"), minWidth: 300, flex: 1, headerTooltip: "Identity name, credential type and where AWS manages it." },
    { field: "agentName", headerName: "Used by", minWidth: 180, flex: 1,
        headerTooltip: "Open the linked asset. A declared IAM user link identifies the key owner. Only a matching audit event confirms key use.",
        cellRenderer: usedByCell },
    { field: "access", headerName: "Configured use", minWidth: 260, flex: 1.4, cellRenderer: accessCell,
        headerTooltip: "Tools and roles from configuration. This does not confirm runtime activity or granted permissions." },
    { field: "ownerEmail", headerName: "Owner / Creator", minWidth: 180, flex: 1,
        headerTooltip: "An owner is responsible for the identity or workload. A creator set it up. A dash means neither was reported.",
        cellRenderer: ({ data }) => data && (isAwsIdentity(data) ? twoLine(null, ...awsAttribution(data)) : ownerCell({ data })) },
    { field: "expiryDate", headerName: "Expires", width: 178,
        headerTooltip: "Shows credential expiry or the latest observed STS session expiry. A session ending does not expire the role.",
        cellRenderer: ({ data }) => {
            if (!data || !isAwsIdentity(data)) return data && expiresCell({ data });
            const [title, detail, color] = awsExpiry(data);
            return twoLine(null, title, detail, false, color);
        } },
    COL_DEFS.find(c => c.field === "violations"),
];

// counts: this identity's open violations by severity, e.g. { Critical: 1, High: 2 }.
function shapeRow(identity, counts = {}) {
    return {
        ...identity,
        id: identity.hexId,
        mcpServer: mcpServerOf(identity),
        ownerEmail: ownerOf(identity),
        status: statusOf(identity),
        violCrit: counts.Critical || 0, violHigh: counts.High || 0, violMed: counts.Medium || 0,
    };
}

export default function IdentitiesPage() {
    const isArgus = isAgenticSecurityCategory();
    const gridRef = useRef(null);
    const [stats, setStats] = useState(null);
    const [source, setSource] = useState("");
    const [search, setSearch] = useState("");
    const [usedForTab, setUsedForTab] = useState(isArgus ? "all" : "AI_AGENT");
    const [lifecycle, setLifecycle] = useState(null);
    const [typeFilter, setTypeFilter] = useState(null);
    const [ownerCategory, setOwnerCategory] = useState(null);
    const [refreshKey, setRefreshKey] = useState(0);
    const [flyout, setFlyout] = useState(null);
    const argusColumns = useMemo(() => ARGUS_COLUMNS.map(column => column.cellRenderer === usedByCell
        ? { ...column, cellRendererParams: { openDetails: setFlyout } } : column), []);
    useEffect(() => {
        if (!isArgus) return;
        const timer = setInterval(() => gridRef.current?.api?.refreshCells({ columns: ["expiryDate"], force: true }), 60000);
        return () => clearInterval(timer);
    }, [isArgus]);
    const [selectedRows, setSelectedRows] = useState([]);
    const [showDeleteModal, setShowDeleteModal] = useState(false);
    const [deleting, setDeleting] = useState(false);
    const [currDateRange, dispatchCurrDateRange] = useReducer(
        produce((draft, action) => func.dateRangeReducer(draft, action)),
        values.ranges[2] // Last 7 days
    );
    const startTimestamp = parseInt(currDateRange.period.since.getTime() / 1000);
    const endTimestamp = parseInt(currDateRange.period.until.getTime() / 1000);

    // The cards load on their own; the table never waits for them.
    const fetchOverview = useCallback(async () => {
        try {
            setStats(await observeRequests.fetchNhiIdentitiesStats(startTimestamp, endTimestamp, []));
        } catch (e) {
            console.error("Error fetching identities overview:", e);
            setStats({ total: 0, byType: [], topAgents: [], expiringSoon: [], expiringSoonCount: 0, violationsBySeverity: [] });
        }
    }, [startTimestamp, endTimestamp]);

    useEffect(() => { fetchOverview(); }, [fetchOverview]);

    const violationTotals = useMemo(() => (stats?.violationsBySeverity || []).reduce((acc, row) => {
        acc[row._id] = (acc[row._id] || 0) + (row.count || 0);
        acc.total += row.count || 0;
        return acc;
    }, { total: 0 }), [stats]);

    const usedForCounts = useMemo(() => Object.fromEntries((stats?.byUsedFor || []).map((u) => [u._id || "OTHER", u.count])), [stats]);
    const lifecycleBreakdown = useMemo(() => LIFECYCLE.map((l) => ({ ...l, count: stats?.lifecycle?.[l.key] || 0 })), [stats]);
    const typeBreakdown = useMemo(() => (stats?.byType || []).filter((t) => t._id)
        .map((t, i) => ({ key: t._id, label: t._id, count: t.count, color: TYPE_COLORS[i % TYPE_COLORS.length] })), [stats]);
    const ownerBreakdown = useMemo(() => OWNER_CATEGORIES.map((o) => ({ ...o, count: stats?.ownerCategories?.[o.key] || 0 })), [stats]);
    const toggle = (setter) => (key) => setter((current) => (current === key ? null : key));
    const violationBreakdown = [
        { label: "Critical", key: "Critical", count: violationTotals.Critical || 0, color: "#DC2626" },
        { label: "High", key: "High", count: violationTotals.High || 0, color: "#F97316" },
        { label: "Medium", key: "Medium", count: violationTotals.Medium || 0, color: "#EAB308" },
        { label: "Low", key: "Low", count: violationTotals.Low || 0, color: "#D1D5DB" },
    ];

    const topAgentRows = (stats?.topAgents || []).filter((a) => a._id).map((a) => ({
        id: a._id, name: isArgus ? a._id : agentDisplayName(a._id), assetTagValue: a._id, count: a.count,
        renderValue: (row) => <Text variant="bodyMd">{row.count}</Text>,
    }));


    const sources = useMemo(() => {
        const names = (stats?.bySource || []).map(s => s._id).filter(Boolean).sort();
        const options = [{ label: "All sources", value: "" }];
        const aws = names.filter(name => name.startsWith("AWS_"));
        if (aws.length > 1) options.push({ label: "All AWS", value: "group:aws", types: aws });
        for (const name of names) {
            const label = name === "AWS_AGENTCORE" ? "AWS AgentCore" : name === "AWS_BEDROCK" ? "AWS Bedrock" : name.replaceAll("_", " ");
            options.push({ label, value: name, types: [name] });
        }
        return options;
    }, [stats?.bySource]);
    const selectedSource = sources.find(option => option.value === source) || sources[0];
    const tabs = useMemo(() => [
        { id: "all", content: "All", badge: String(stats?.total || 0) },
        ...USED_FOR_TABS.map((t) => ({ id: t.id, content: t.content, badge: String(usedForCounts[t.id] || 0) })),
    ], [stats, usedForCounts]);
    const selectedTab = Math.max(0, tabs.findIndex((t) => t.id === usedForTab));

    const onServerFetch = useCallback(({ sortKey, sortOrder, skip, limit, searchString }) => {
        // AG Grid sends -1 for asc and 1 for desc; the backend uses Mongo's 1 asc / -1 desc.
        const mongoSortOrder = sortOrder ? -sortOrder : -1;
        return observeRequests.fetchAllNhiIdentities(startTimestamp, endTimestamp, {
            skip, limit: limit || 50,
            sortKey: SORT_FIELDS[sortKey] || "createdAt", sortOrder: mongoSortOrder,
            queryValue: searchString || undefined,
            lifecycle: lifecycle || undefined,
            identityType: typeFilter || undefined,
            ownerCategory: ownerCategory || undefined,
            sourceTypes: isArgus ? selectedSource.types : undefined,
            usedFor: isArgus || usedForTab === "all" ? undefined : usedForTab,
        }).then((res) => ({ value: (res.identities || []).map((i) => shapeRow(i, res.violationCounts[i.hexId])), total: res.total || 0 }));
    }, [startTimestamp, endTimestamp, lifecycle, typeFilter, ownerCategory, usedForTab, isArgus, selectedSource]);

    const handleSelectionChanged = useCallback((e) => {
        const rows = [];
        e.api.forEachNode((node) => { if (!node.stub && node.isSelected() && node.data) rows.push(node.data); });
        setSelectedRows(rows);
    }, []);
    const clearSelection = useCallback(() => {
        gridRef.current?.api?.deselectAll();
        setSelectedRows([]);
    }, []);

    const refresh = useCallback(() => {
        clearSelection();
        setRefreshKey((k) => k + 1);
        fetchOverview();
    }, [clearSelection, fetchOverview]);

    const handleDelete = async () => {
        setDeleting(true);
        try {
            await observeRequests.deleteNhiIdentities(selectedRows.flatMap(row => isAwsIdentity(row) && row.metadata?.workloads?.length
                ? row.metadata.workloads.map(link => link.identityId) : [row.hexId]));
            func.setToast(true, false, `${selectedRows.length} identit${selectedRows.length > 1 ? "ies" : "y"} deleted`);
            setShowDeleteModal(false);
            refresh();
        } catch {
            func.setToast(true, true, "Failed to delete identities");
        } finally {
            setDeleting(false);
        }
    };

    const renderSearch = useCallback(({ value, onChange, placeholder }) => (
        <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockStart="3" paddingBlockEnd="3">
            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                <Box width="100%">
                    <TextField
                        label="Filter identities"
                        labelHidden
                        autoComplete="off"
                        prefix={<Icon source={SearchMinor} color="subdued" />}
                        placeholder={placeholder}
                        value={value}
                        onChange={onChange}
                        clearButton
                        onClearButtonClick={() => onChange("")}
                    />
                </Box>
                {isArgus && (
                    <Box width="220px">
                        <Dropdown id="nhi-source" menuItems={sources} initial={selectedSource.value} selected={setSource} />
                    </Box>
                )}
                {!isArgus && <FilterToggleButtons
                    options={LIFECYCLE.map((l) => l.label)}
                    selected={lifecycle ? [LIFECYCLE.find((l) => l.key === lifecycle).label] : []}
                    onChange={(labels) => setLifecycle(LIFECYCLE_BY_LABEL[labels[0]] || null)}
                    single
                />}
            </HorizontalStack>
        </Box>
    ), [lifecycle, isArgus, sources, selectedSource]);

    const summaryCards = !stats ? (
        <Card key="summary-cards"><SpinnerCentered /></Card>
    ) : (
        <HorizontalGrid key="summary-cards" columns={3} gap="4">
            <Card padding="0">
                <Box className="agentic-stats-card-fill">
                    {!isArgus && <>
                        <Box className="agentic-stats-card-item">
                            <AgenticStatsCard
                                title="Identities"
                                titleTooltip="Credentials (OAuth tokens, API keys, ...) that AI agents hold on your devices, by expiry."
                                total={stats?.total || 0}
                                breakdown={lifecycleBreakdown}
                                onFilterClick={(key) => setLifecycle((current) => (current === key ? null : key))}
                                activeFilter={new Set(lifecycle ? [lifecycle] : [])}
                                noCard
                            />
                        </Box>
                        <Divider />
                    </>}
                    <Box className="agentic-stats-card-item">
                        <AgenticStatsCard
                            title="Violations"
                            titleTooltip="Open violations discovered in the selected date range."
                            total={violationTotals.total}
                            totalColor="critical"
                            breakdown={violationBreakdown}
                            noCard
                        />
                    </Box>
                </Box>
            </Card>
            <AgenticTopListCard
                title={isArgus ? "Top workloads" : "Top AI agents"}
                columns={[{ label: isArgus ? "Workload" : "AI agent" }, { label: "Identities" }]}
                rows={topAgentRows}
                renderIcon={isArgus ? () => logo(bedrockLogo) : undefined}
                emptyStateText="No identities yet."
            />
            <Card padding="0">
                <Box className="agentic-stats-card-fill">
                    <Box className="agentic-stats-card-item">
                        <AgenticStatsCard
                            title={isArgus ? "Identity types" : "Credential types"}
                            total={stats?.total || 0}
                            breakdown={typeBreakdown}
                            onFilterClick={toggle(setTypeFilter)}
                            activeFilter={new Set(typeFilter ? [typeFilter] : [])}
                            noCard
                        />
                    </Box>
                    {!isArgus && <>
                        <Divider />
                        <Box className="agentic-stats-card-item">
                            <AgenticStatsCard
                                title="Agent accounts"
                                titleTooltip="The account each AI agent is signed in with: a company email, a personal one (e.g. Gmail), or unknown."
                                total={stats?.total || 0}
                                breakdown={ownerBreakdown}
                                onFilterClick={toggle(setOwnerCategory)}
                                activeFilter={new Set(ownerCategory ? [ownerCategory] : [])}
                                noCard
                            />
                        </Box>
                    </>}
                </Box>
            </Card>
        </HorizontalGrid>
    );

    const inventory = (
        <Card key="inventory" padding="0">
            <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockStart="4">
                <Text as="h2" variant="headingMd">Inventory</Text>
            </Box>
            {!isArgus && <Tabs tabs={tabs} selected={selectedTab} onSelect={(i) => setUsedForTab(tabs[i]?.id || "all")} />}
            <AgGridTable
                key={`nhi-identities-${startTimestamp}-${endTimestamp}-${selectedSource.value}-${usedForTab}-${lifecycle}-${typeFilter}-${ownerCategory}-${refreshKey}`}
                gridRef={gridRef}
                columnDefs={isArgus ? argusColumns : COL_DEFS}
                defaultColDef={DEFAULT_COL_DEF}
                noOuterBorder
                height={560}
                domLayout="normal"
                rowHeight={56}
                headerHeight={40}
                searchValue={isArgus ? search : undefined}
                onSearchChange={isArgus ? setSearch : undefined}
                searchPlaceholder={isArgus ? "Search by identity or workload" : "Filter by identity or AI agent"}
                renderSearch={renderSearch}
                themeParams={THEME_PARAMS}
                onRowClicked={(e) => e.data && !e.event?.target?.closest?.("a") && setFlyout(e.data)}
                getRowStyle={() => ({ cursor: "pointer" })}
                rowSelection={ROW_SELECTION}
                selectionColumnDef={SELECTION_COLUMN_DEF}
                onSelectionChanged={handleSelectionChanged}
                bulkActionCount={selectedRows.length}
                bulkBarVariant="inline"
                bulkActions={[{ label: "Delete identity", destructive: true, onAction: () => setShowDeleteModal(true) }]}
                onClearBulk={clearSelection}
                animateRows
                suppressCellFocus
                paginationPageSize={50}
                paginationPageSizeSelector={[20, 50, 100]}
                onServerFetch={onServerFetch}
                onFetchError={() => func.setToast(true, true, "Failed to load identities")}
                serverSideRowModel
                getRowId={(params) => params.data.id}
            />
        </Card>
    );

    const title = (
        <HorizontalStack gap="2" blockAlign="center">
            <Text variant="headingLg" as="h1">Identities</Text>
            <Badge status="info">Beta</Badge>
        </HorizontalStack>
    );

    return (
        <>
            <PageWithMultipleCards
                title={title}
                subtitle={isArgus ? "See which workloads are configured to use each identity. Filter by discovery source." : "Non-human identities your AI agents hold on your devices: who owns them, where they live and what they reach."}
                isFirstPage
                secondaryActions={
                    <DateRangeFilter
                        initialDispatch={currDateRange}
                        dispatch={(d) => dispatchCurrDateRange({ type: "update", period: d.period, title: d.title, alias: d.alias })}
                    />
                }
                components={[summaryCards, inventory]}
            />
            <IdentityFlyout
                identity={flyout}
                show={flyout !== null}
                onClose={() => setFlyout(null)}
            />
            <Modal
                open={showDeleteModal}
                onClose={() => setShowDeleteModal(false)}
                title="Delete identity?"
                primaryAction={{ content: "Delete identity", destructive: true, loading: deleting, onAction: handleDelete }}
                secondaryActions={[{ content: "Cancel", onAction: () => setShowDeleteModal(false) }]}
            >
                <Modal.Section>
                    <Text variant="bodyMd">{isArgus ? "Deleting an identity removes its records for all workloads shown in Used by. This cannot be undone." : "The selected identities will be deleted. This cannot be undone."}</Text>
                </Modal.Section>
            </Modal>
        </>
    );
}
