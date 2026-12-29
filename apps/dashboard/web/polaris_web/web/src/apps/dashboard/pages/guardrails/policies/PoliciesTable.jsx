import React, { useMemo, useState, useEffect, useCallback, useRef } from "react";
import {
  Box,
  Button,
  ButtonGroup,
  Card,
  HorizontalStack,
  Icon,
  Text,
  TextField,
} from "@shopify/polaris";
import { SearchMinor } from "@shopify/polaris-icons";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import Dropdown from "@/apps/dashboard/components/layouts/Dropdown";
import DropdownSearch from "@/apps/dashboard/components/shared/DropdownSearch";
import { isEndpointSecurityCategory } from "../../../../main/labelHelper";
import {
  determineCategoryFromPolicy,
  getAssetCoverageLabel,
  getBehaviourLabel,
  getBehaviourTone,
  getPolicyDetailLine,
  getUserCoverageLabel,
  gapIdsClosedByPolicy,
  isSystemPolicy,
  policyNeedsAttention,
  defaultSeverity,
} from "./policyCoverage";
import { GUARDRAIL_BEHAVIOUR, normalizeBehaviourValue } from "../utils";
import {
  ActionCell,
  AppliesOnCell,
  CoverageCell,
  NoRowsOverlay,
  PolicyCell,
  RowActionsCell,
  StatusCell,
  TriggersCell,
  UpdatedCell,
  displayNameOf,
} from "./PoliciesGridCells";

const SEVERITY_OPTIONS = [
  { label: "Critical", value: "CRITICAL" },
  { label: "High", value: "HIGH" },
  { label: "Medium", value: "MEDIUM" },
  { label: "Low", value: "LOW" },
];

// Dropdown / DropdownSearch select by value, so "no filter" needs a real option value ("" would
// regex-match every option inside them). It is mapped back to "" before it reaches filter state.
const ALL = "__all__";
const withAll = (allLabel, options) => [{ label: allLabel, value: ALL }, ...options];
const FILTER_WIDTH = "170px";
const ALL_CREATORS = "All creators";

const THEME_PARAMS = {
  fontSize: 13,
  selectedRowBackgroundColor: "#F8F5FF",
  rowHoverColor: "#FAFAFB",
  checkboxCheckedBackgroundColor: "#6200EA",
  checkboxCheckedBorderColor: "#6200EA",
};
const DEFAULT_COL_DEF = {
  sortable: false,
  resizable: true,
  filter: false,
  suppressMovable: true,
  cellStyle: { display: "flex", alignItems: "center" },
};
const ROW_SELECTION = { mode: "multiRow", checkboxes: true, headerCheckbox: true, enableClickSelection: false };
// The policy name stays on screen while the other columns scroll: the checkbox and Policy
// columns are pinned left (and locked, so users can't unpin them), the row menu is pinned right.
const SELECTION_COLUMN_DEF = { pinned: "left", lockPinned: true };
const ROW_HEIGHT = 64;
const ROW_HEIGHT_WITH_HINT = 88;
const NON_NAVIGATING_COLUMNS = new Set(["status", "actions", "ag-Grid-SelectionColumn"]);

const whole = (p) => p.data;
const byNumber = (pick) => (a, b) => (pick(a) ?? -1) - (pick(b) ?? -1);

// Unpinned columns share the spare width by flex ratio (Coverage no longer takes it all).
const COL_DEFS = [
  {
    colId: "policy", headerName: "Policy", valueGetter: whole, cellRenderer: PolicyCell,
    pinned: "left", lockPinned: true, width: 360, minWidth: 280, sortable: true,
    comparator: (a, b) => displayNameOf(a).localeCompare(displayNameOf(b)),
  },
  { colId: "coverage", headerName: "Coverage", valueGetter: whole, cellRenderer: CoverageCell, flex: 1, minWidth: 180 },
  { colId: "appliesOn", headerName: "Applies on", valueGetter: whole, cellRenderer: AppliesOnCell, flex: 0.8, minWidth: 120 },
  { colId: "action", headerName: "Action", valueGetter: whole, cellRenderer: ActionCell, flex: 0.8, minWidth: 110 },
  {
    colId: "triggers", headerName: "Triggers · 7d", valueGetter: whole, cellRenderer: TriggersCell,
    flex: 1.2, minWidth: 150, sortable: true, comparator: byNumber((r) => r.triggers),
  },
  {
    colId: "updated", headerName: "Updated", valueGetter: whole, cellRenderer: UpdatedCell,
    flex: 1.3, minWidth: 170, sortable: true, comparator: byNumber((r) => r.originalData?.updatedTimestamp),
  },
  { colId: "status", headerName: "Status", valueGetter: whole, cellRenderer: StatusCell, flex: 0.6, minWidth: 90 },
  {
    colId: "actions", headerName: "", valueGetter: whole, cellRenderer: RowActionsCell,
    pinned: "right", lockPinned: true, width: 64, resizable: false,
  },
];

const rowStyle = ({ data }) => ({
  cursor: "pointer",
  ...(data && (data.isDraft || !data.originalData?.active)
    ? { background: "var(--p-color-bg-subdued)" }
    : {}),
});
const getRowHeight = ({ data }) => (data?.hint ? ROW_HEIGHT_WITH_HINT : ROW_HEIGHT);

function TabButton({ label, count, selected, critical, onClick }) {
  return (
    <Button size="slim" pressed={selected} onClick={onClick}>
      <HorizontalStack gap="1" blockAlign="center" wrap={false}>
        <Text as="span" variant="bodySm" fontWeight={selected ? "semibold" : "regular"}>{label}</Text>
        <Text as="span" variant="bodySm" color={critical && count > 0 ? "critical" : "subdued"}>{count}</Text>
      </HorizontalStack>
    </Button>
  );
}

export default function PoliciesTable({
  rows = [],
  allCollections = [],
  triggersByPolicy = {},
  coverage,
  loading,
  selectedIds,
  onSelectedIdsChange,
  onRowClick,
  onToggleStatus,
  getActionsList,
  canManagePolicies,
  onCreate,
  onBulkBackfill,
  onBulkDelete,
  agentFilterOptions = [],
}) {
  const [tab, setTab] = useState("all");
  const [search, setSearch] = useState("");
  const [severityFilter, setSeverityFilter] = useState("");
  const [categoryFilter, setCategoryFilter] = useState("");
  const [createdByFilter, setCreatedByFilter] = useState("");
  const [agentFilter, setAgentFilter] = useState("");
  const gridRef = useRef(null);

  const enriched = useMemo(() => {
    return rows.map((row) => {
      const policy = row.originalData || {};
      const isDraft = !!(row.isDraft || policy.isDraft);
      const triggerEntry = isDraft
        ? null
        : (triggersByPolicy[policy.name] ?? triggersByPolicy[policy.hexId] ?? null);
      const triggers = triggerEntry == null
        ? null
        : (typeof triggerEntry === "object" ? triggerEntry.count : triggerEntry);
      const trend = triggerEntry && typeof triggerEntry === "object" && Array.isArray(triggerEntry.trend)
        ? triggerEntry.trend
        : null;
      const needsAttention = policyNeedsAttention(policy, triggers || 0);
      const gapIds = gapIdsClosedByPolicy(policy, coverage);
      const behaviour = normalizeBehaviourValue(policy.behaviour);
      let hint = null;
      if (isDraft) {
        hint = {
          type: "gap",
          text: "Finish and create to start enforcing",
        };
      } else if (!policy.active && gapIds.length > 0) {
        hint = {
          type: "gap",
          text: `Enable to close the ${gapIds[0]} gap`,
        };
      } else if (behaviour === GUARDRAIL_BEHAVIOUR.ALERT && Number(triggers) > 0) {
        hint = {
          type: "warn",
          text: `${Number(triggers).toLocaleString()} triggers — switch to Block`,
        };
      }
      return {
        ...row,
        isDraft,
        triggers,
        trend,
        needsAttention,
        hint,
        category: determineCategoryFromPolicy(policy),
        severityKey: defaultSeverity(policy),
        assetsLabel: getAssetCoverageLabel(policy, allCollections),
        usersLabel: getUserCoverageLabel(policy),
        behaviourLabel: getBehaviourLabel(policy),
        behaviourTone: getBehaviourTone(policy),
        detailLine: getPolicyDetailLine(policy),
        isDefault: isSystemPolicy(row),
      };
    });
  }, [rows, triggersByPolicy, coverage, allCollections]);

  const counts = useMemo(() => {
    const all = enriched.length;
    const active = enriched.filter((r) => !r.isDraft && r.originalData?.active).length;
    const inactive = enriched.filter((r) => !r.isDraft && !r.originalData?.active).length;
    const attention = enriched.filter((r) => r.needsAttention).length;
    return { all, active, inactive, attention };
  }, [enriched]);

  const createdByOptions = useMemo(() => {
    const set = new Set();
    enriched.forEach((r) => {
      if (r.createdBy && r.createdBy !== "-") set.add(r.createdBy);
    });
    return [...set].sort().map((c) => ({ label: c, value: c }));
  }, [enriched]);

  const categoryOptions = useMemo(() => {
    const set = new Set(enriched.map((r) => r.category).filter(Boolean));
    return [...set].sort().map((c) => ({ label: c, value: c }));
  }, [enriched]);

  const severityMenu = useMemo(() => withAll("All severities", SEVERITY_OPTIONS), []);
  const categoryMenu = useMemo(() => withAll("All categories", categoryOptions), [categoryOptions]);
  const createdByMenu = useMemo(() => withAll(ALL_CREATORS, createdByOptions), [createdByOptions]);
  // Stable identity: DropdownSearch re-syncs its text from this on every change of the array.
  const createdBySelection = useMemo(() => [createdByFilter || ALL], [createdByFilter]);
  const agentMenu = useMemo(
    () => withAll("All agents", agentFilterOptions.map((opt) => ({ label: opt.label, value: opt.value }))),
    [agentFilterOptions]
  );

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    return enriched.filter((row) => {
      const policy = row.originalData || {};
      if (tab === "active" && (row.isDraft || !policy.active)) return false;
      if (tab === "inactive" && (row.isDraft || policy.active)) return false;
      if (tab === "attention" && !row.needsAttention) return false;
      if (severityFilter && row.severityKey !== severityFilter) return false;
      if (categoryFilter && row.category !== categoryFilter) return false;
      if (createdByFilter && row.createdBy !== createdByFilter) return false;
      if (agentFilter) {
        const keys = row.agent || [];
        if (!keys.includes(agentFilter) && !keys.includes("all")) return false;
      }
      if (q) {
        const hay = `${policy.name || ""} ${row.category} ${row.detailLine} ${row.createdBy}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }, [enriched, tab, search, severityFilter, categoryFilter, createdByFilter, agentFilter]);

  // --- Selection: `selectedIds` (parent) is the source of truth; the grid mirrors it. ---------
  // A row that a filter hides leaves the grid and is therefore deselected, so a bulk action only
  // ever touches rows the user can see.
  const syncSelectionToGrid = useCallback(() => {
    const api = gridRef.current?.api;
    if (!api) return;
    const wanted = new Set(selectedIds);
    api.forEachNode((node) => {
      const should = !!node.data && wanted.has(node.data.id);
      if (node.isSelected() !== should) node.setSelected(should, false, "api");
    });
  }, [selectedIds]);

  useEffect(() => { syncSelectionToGrid(); }, [syncSelectionToGrid, filtered]);

  // Row height depends on whether a hint line shows, which changes when a policy is toggled.
  const handleRowDataUpdated = useCallback((e) => {
    e.api.resetRowHeights();
    syncSelectionToGrid();
  }, [syncSelectionToGrid]);

  const handleSelectionChanged = useCallback((e) => {
    if (e.source === "api") return;
    const ids = e.api.getSelectedNodes().map((n) => n.data?.id).filter(Boolean);
    const same = ids.length === selectedIds.length && ids.every((id) => selectedIds.includes(id));
    if (!same) onSelectedIdsChange(ids);
  }, [selectedIds, onSelectedIdsChange]);

  useEffect(() => {
    const ids = new Set(rows.map((r) => r.id));
    const next = selectedIds.filter((id) => ids.has(id));
    if (next.length !== selectedIds.length) onSelectedIdsChange(next);
  }, [rows]); // eslint-disable-line react-hooks/exhaustive-deps

  // Grid callbacks read the latest props through this ref so COL_DEFS can stay a constant.
  const latest = useRef({});
  latest.current = { onToggleStatus, getActionsList, canManagePolicies, onRowClick };
  const gridContext = useMemo(() => ({ get: () => latest.current }), []);

  const handleCellClicked = useCallback((e) => {
    if (!e.data || NON_NAVIGATING_COLUMNS.has(e.column.getColId())) return;
    latest.current.onRowClick?.(e.data);
  }, []);

  const bulkActions = useMemo(() => [
    onBulkBackfill && rows.some(row => !row.isDraft && selectedIds.includes(row.id)) && {
      label: "Backfill history",
      requires: "api/startPolicyBackfillReplay",
      onAction: () => onBulkBackfill(selectedIds),
    },
    canManagePolicies && onBulkDelete && {
      label: "Delete",
      requires: "api/deleteGuardrailPolicies",
      onAction: () => onBulkDelete(selectedIds),
    },
  ].filter(Boolean), [onBulkBackfill, onBulkDelete, canManagePolicies, selectedIds, rows]);

  const showAgentFilter = !isEndpointSecurityCategory() && agentFilterOptions.length > 0;

  const tabs = [
    { id: "all", label: "All", count: counts.all },
    { id: "active", label: "Active", count: counts.active },
    { id: "inactive", label: "Inactive", count: counts.inactive },
    { id: "attention", label: "Needs attention", count: counts.attention, critical: true },
  ];

  return (
    <Card padding="0">
      <Box padding="3" borderBlockEndWidth="1" borderColor="border-subdued">
        <HorizontalStack align="space-between" blockAlign="center" wrap gap="3">
          <ButtonGroup segmented>
            {tabs.map((t) => (
              <TabButton
                key={t.id}
                label={t.label}
                count={t.count}
                critical={t.critical}
                selected={tab === t.id}
                onClick={() => setTab(t.id)}
              />
            ))}
          </ButtonGroup>
          <HorizontalStack gap="2" wrap blockAlign="center">
            <div className="gp-toolbar-search">
              <TextField
                label="Search policies"
                labelHidden
                value={search}
                onChange={setSearch}
                placeholder="Search policies"
                autoComplete="off"
                clearButton
                onClearButtonClick={() => setSearch("")}
                prefix={<Icon source={SearchMinor} />}
              />
            </div>
            <Box width={FILTER_WIDTH}>
              <Dropdown
                id="gp-filter-severity"
                menuItems={severityMenu}
                initial={severityFilter || ALL}
                selected={(v) => setSeverityFilter(v === ALL ? "" : v)}
              />
            </Box>
            <Box width={FILTER_WIDTH}>
              <Dropdown
                id="gp-filter-category"
                menuItems={categoryMenu}
                initial={categoryFilter || ALL}
                selected={(v) => setCategoryFilter(v === ALL ? "" : v)}
              />
            </Box>
            <Box width={FILTER_WIDTH}>
              <DropdownSearch
                id="gp-filter-created-by"
                optionsList={createdByMenu}
                preSelected={createdBySelection}
                value={(createdByFilter || ALL) === ALL ? ALL_CREATORS : createdByFilter}
                setSelected={(v) => setCreatedByFilter(v === ALL ? "" : v)}
                placeholder="Created by"
              />
            </Box>
            {showAgentFilter ? (
              <Box width={FILTER_WIDTH}>
                <Dropdown
                  id="gp-filter-agent"
                  menuItems={agentMenu}
                  initial={agentFilter || ALL}
                  selected={(v) => setAgentFilter(v === ALL ? "" : v)}
                />
              </Box>
            ) : null}
          </HorizontalStack>
        </HorizontalStack>
      </Box>

      <AgGridTable
        gridRef={gridRef}
        rowData={filtered}
        columnDefs={COL_DEFS}
        defaultColDef={DEFAULT_COL_DEF}
        getRowId={(params) => params.data.id}
        noOuterBorder
        sideBar={false}
        headerHeight={36}
        getRowHeight={getRowHeight}
        themeParams={THEME_PARAMS}
        loading={!!loading}
        noRowsOverlayComponent={NoRowsOverlay}
        context={gridContext}
        getRowStyle={rowStyle}
        onCellClicked={handleCellClicked}
        rowSelection={ROW_SELECTION}
        selectionColumnDef={SELECTION_COLUMN_DEF}
        onSelectionChanged={handleSelectionChanged}
        onRowDataUpdated={handleRowDataUpdated}
        bulkActionCount={selectedIds.length}
        bulkActions={bulkActions}
        bulkBarVariant="inline"
        onClearBulk={() => onSelectedIdsChange([])}
      />

      <Box padding="3" borderBlockStartWidth="1" borderColor="border-subdued">
        <HorizontalStack align="space-between" blockAlign="center" wrap>
          <Text variant="bodySm" color="subdued" as="span">
            Showing {filtered.length} of {enriched.length} polic{enriched.length === 1 ? "y" : "ies"}
          </Text>
          {canManagePolicies && onCreate ? (
            <Button plain onClick={onCreate}>
              + Create from a recommended blueprint
            </Button>
          ) : null}
        </HorizontalStack>
      </Box>
    </Card>
  );
}
