import React, { useCallback, useEffect, useMemo, useReducer, useRef, useState } from "react";
import { produce } from "immer";
import { Badge, Box, Card, Divider, HorizontalGrid, HorizontalStack, Icon, Modal, Tabs, Text, TextField } from "@shopify/polaris";
import { SearchMinor } from "@shopify/polaris-icons";
import PageWithMultipleCards from "../../components/layouts/PageWithMultipleCards";
import DateRangeFilter from "../../components/layouts/DateRangeFilter";
import SpinnerCentered from "../../components/progress/SpinnerCentered";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import FilterToggleButtons from "@/apps/dashboard/components/shared/FilterToggleButtons";
import func from "@/util/func";
import values from "@/util/values";
import AgenticStatsCard from "../observe/agentic/AgenticStatsCard";
import AgenticTopListCard from "../observe/agentic/AgenticTopListCard";
import AssetIcon from "../observe/agentic/AssetIcon";
import observeRequests from "../observe/api";
import { formatRelativeTime } from "./nhiUtils";
import { IdentityIcon, ViolationBubbles } from "./nhiViolationsData";
import { agentDisplayName, expiryText, isExpiringSoon, mcpServerOf, ownerOf, statusOf } from "./identityModel";
import IdentityFlyout from "./IdentityFlyout";
import "../../components/layouts/style.css";

const STATUSES = ["Active", "Expired", "Disabled"];
const STATUS_BADGE = { Active: "success", Expired: "critical", Disabled: undefined };
const TYPE_COLORS = ["#9642FC", "#4cbebb", "#EAB308", "#DB2777", "#4F46E5", "#D1D5DB"];
const SORT_FIELDS = { identityName: "identityName", expiryDate: "expiryDate", createdAt: "createdAt" };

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

const nameCell = ({ data }) => data ? (
    <HorizontalStack gap="2" blockAlign="center" wrap={false}>
        <IdentityIcon name={data.identityName} />
        <Text variant="bodyMd" fontWeight="medium" truncate>{data.identityName}</Text>
    </HorizontalStack>
) : null;
const agentCell = ({ data }) => data?.agentName ? (
    <HorizontalStack gap="2" blockAlign="center" wrap={false}>
        <AssetIcon assetTagValue={data.agentName} />
        <Text variant="bodyMd" truncate>{agentDisplayName(data.agentName)}</Text>
    </HorizontalStack>
) : "-";
const mcpCell = ({ data }) => data?.mcpServer ? (
    <HorizontalStack gap="2" blockAlign="center" wrap={false}>
        <AssetIcon type="MCP Server" />
        <Text variant="bodyMd" truncate>{data.mcpServer}</Text>
    </HorizontalStack>
) : "-";
const badgeCell = (statusMap) => ({ value }) => (value ? <Badge status={statusMap?.[value]}>{value}</Badge> : "-");
const expiresCell = ({ data }) => {
    if (!data) return null;
    const color = data.status === "Expired" ? "critical" : (isExpiringSoon(data.expiryDate) ? "warning" : undefined);
    return <Text variant="bodyMd" color={color}>{expiryText(data.expiryDate)}</Text>;
};
const violationsCell = ({ data }) => data ? <ViolationBubbles critical={data.violCrit} high={data.violHigh} medium={data.violMed} /> : null;

const COL_DEFS = [
    { field: "identityName", headerName: "Identity", width: 260, minWidth: 180, pinned: "left", sortable: true, cellRenderer: nameCell },
    { field: "agentName", headerName: "AI agent", width: 170, cellRenderer: agentCell },
    { field: "mcpServer", headerName: "MCP server", width: 180, cellRenderer: mcpCell },
    { field: "ownerEmail", headerName: "Owner", width: 190 },
    { field: "deviceLabel", headerName: "Device", width: 200 },
    { field: "identityType", headerName: "Type", width: 140, cellRenderer: badgeCell() },
    { field: "status", headerName: "Status", width: 110, cellRenderer: badgeCell(STATUS_BADGE) },
    { field: "expiryDate", headerName: "Expires", width: 130, sortable: true, cellRenderer: expiresCell },
    { field: "violations", headerName: "Violations", width: 130, cellRenderer: violationsCell },
    { field: "createdAt", headerName: "Discovered", width: 130, sortable: true, valueFormatter: (p) => formatRelativeTime(p.value, "Unknown") },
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
    const gridRef = useRef(null);
    const [stats, setStats] = useState(null);
    const [typeTab, setTypeTab] = useState("all");
    const [status, setStatus] = useState([]);
    const [refreshKey, setRefreshKey] = useState(0);
    const [flyout, setFlyout] = useState(null);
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

    const typeBreakdown = useMemo(() => (stats?.byType || [])
        .filter((t) => t._id)
        .map((t, i) => ({ label: t._id, key: t._id, count: t.count, color: TYPE_COLORS[i % TYPE_COLORS.length] })), [stats]);
    const violationBreakdown = [
        { label: "Critical", key: "Critical", count: violationTotals.Critical || 0, color: "#DC2626" },
        { label: "High", key: "High", count: violationTotals.High || 0, color: "#F97316" },
        { label: "Medium", key: "Medium", count: violationTotals.Medium || 0, color: "#EAB308" },
        { label: "Low", key: "Low", count: violationTotals.Low || 0, color: "#D1D5DB" },
    ];

    const topAgentRows = (stats?.topAgents || []).filter((a) => a._id).map((a) => ({
        id: a._id, name: agentDisplayName(a._id), assetTagValue: a._id, count: a.count,
        renderValue: (row) => <Text variant="bodyMd">{row.count}</Text>,
    }));
    const expiringRows = (stats?.expiringSoon || []).map((identity) => ({
        id: identity.hexId, name: identity.identityName, identity,
        renderValue: (row) => <Text variant="bodyMd" color="warning">{expiryText(row.identity.expiryDate)}</Text>,
        onClick: (row) => setFlyout(shapeRow(row.identity)),
    }));

    const tabs = useMemo(() => [
        { id: "all", content: "All", badge: String(stats?.total || 0) },
        ...typeBreakdown.map((t) => ({ id: t.key, content: t.label, badge: String(t.count) })),
    ], [stats, typeBreakdown]);
    const selectedTab = Math.max(0, tabs.findIndex((t) => t.id === typeTab));

    const onServerFetch = useCallback(({ sortKey, sortOrder, skip, limit, searchString }) => {
        // AG Grid sends -1 for asc and 1 for desc; the backend uses Mongo's 1 asc / -1 desc.
        const mongoSortOrder = sortOrder ? -sortOrder : -1;
        return observeRequests.fetchAllNhiIdentities(startTimestamp, endTimestamp, {
            skip, limit: limit || 50,
            sortKey: SORT_FIELDS[sortKey] || "createdAt", sortOrder: mongoSortOrder,
            queryValue: searchString || undefined,
            status: status[0],
            identityType: typeTab === "all" ? undefined : typeTab,
        }).then((res) => ({ value: (res.identities || []).map((i) => shapeRow(i, res.violationCounts[i.hexId])), total: res.total || 0 }));
    }, [startTimestamp, endTimestamp, status, typeTab]);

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
            await observeRequests.deleteNhiIdentities(selectedRows.map((r) => r.hexId));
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
                <FilterToggleButtons options={STATUSES} selected={status} onChange={setStatus} single />
            </HorizontalStack>
        </Box>
    ), [status]);

    const summaryCards = !stats ? (
        <Card key="summary-cards"><SpinnerCentered /></Card>
    ) : (
        <HorizontalGrid key="summary-cards" columns={3} gap="4">
            <Card padding="0">
                <Box className="agentic-stats-card-fill">
                    <Box className="agentic-stats-card-item">
                        <AgenticStatsCard
                            title="Identities"
                            titleTooltip="Credentials (OAuth tokens, API keys, ...) that AI agents hold on your devices."
                            total={stats?.total || 0}
                            breakdown={typeBreakdown}
                            onFilterClick={(key) => setTypeTab((current) => (current === key ? "all" : key))}
                            activeFilter={new Set(typeTab === "all" ? [] : [typeTab])}
                            noCard
                        />
                    </Box>
                    <Divider />
                    <Box className="agentic-stats-card-item">
                        <AgenticStatsCard title="Violations" total={violationTotals.total} totalColor="critical" breakdown={violationBreakdown} noCard />
                    </Box>
                </Box>
            </Card>
            <AgenticTopListCard
                title="Top AI agents"
                columns={[{ label: "AI agent" }, { label: "Identities" }]}
                rows={topAgentRows}
                emptyStateText="No identities yet."
            />
            <AgenticTopListCard
                title="Expiring soon"
                titleTooltip="Identities that expire in the next 30 days."
                columns={[{ label: "Identity" }, { label: "Expires" }]}
                rows={expiringRows}
                renderIcon={(row) => <IdentityIcon name={row.name} />}
                emptyStateText="Nothing expires in the next 30 days."
            />
        </HorizontalGrid>
    );

    const inventory = (
        <Card key="inventory" padding="0">
            <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockStart="4">
                <Text as="h2" variant="headingMd">Inventory</Text>
            </Box>
            <Tabs tabs={tabs} selected={selectedTab} onSelect={(i) => setTypeTab(tabs[i]?.id || "all")} />
            <AgGridTable
                key={`nhi-identities-${startTimestamp}-${endTimestamp}-${typeTab}-${status.join()}-${refreshKey}`}
                gridRef={gridRef}
                columnDefs={COL_DEFS}
                defaultColDef={DEFAULT_COL_DEF}
                noOuterBorder
                height={560}
                domLayout="normal"
                rowHeight={56}
                headerHeight={40}
                searchPlaceholder="Filter by identity or AI agent"
                renderSearch={renderSearch}
                themeParams={THEME_PARAMS}
                onRowClicked={(e) => e.data && setFlyout(e.data)}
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
                subtitle="Non-human identities your AI agents hold on your devices: who owns them, where they live and what they reach."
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
                    <Text variant="bodyMd">The selected identities will be deleted. This cannot be undone.</Text>
                </Modal.Section>
            </Modal>
        </>
    );
}
