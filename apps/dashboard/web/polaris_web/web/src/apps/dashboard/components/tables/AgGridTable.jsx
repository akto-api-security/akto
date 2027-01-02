import React, { useCallback, useEffect, useMemo, useReducer, useRef, useState } from "react";
import { AgGridReact } from "ag-grid-react";
import { themeQuartz } from "ag-grid-enterprise";
import { ActionList, Box, HorizontalGrid, HorizontalStack, Pagination, Popover, Text, VerticalStack, Button, TextField, Icon } from "@shopify/polaris";
import { MobileCancelMajor, SearchMinor } from "@shopify/polaris-icons";
import PersistStore from "@/apps/main/PersistStore";
import "./rows/row.css";
import { debounce } from 'lodash';
import { AgGridRowRenderer } from "./rows/AgGridRow";
import { CellType } from "./rows/GithubRow";
import { withPermissions } from "@/util/permissions";
import AllowedAction from "../shared/AllowedAction";

const AG_GRID_COLUMN_TYPES = {
    [CellType.TEXT]: { cellRenderer: "agGridRow" },
};

export const agTableTheme = themeQuartz.withParams({
    accentColor: "#9642FC",
    borderColor: "#E1E3E5",
    browserColorScheme: "light",
    cellTextColor: "#202223",
    columnBorder: false,
    fontFamily: "Inter, -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif",
    fontSize: 12,
    foregroundColor: "#202223",
    headerFontFamily: "Inter, -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif",
    headerRowBorder: true,
    headerTextColor: "#6D7175",
    iconSize: 16,
    rowBorder: true,
    spacing: 8,
    wrapperBorder: true,
    wrapperBorderRadius: 8,
    headerFontSize: 12,
    headerFontWeight: 500,
    checkboxBorderRadius: 4,
});


function SearchBar({ value, onChange, placeholder, topRadius = true }) {
    return (
        <Box
            borderColor="border-subdued"
            borderRadiusStartStart={topRadius ? 2 : 0}
            borderRadiusStartEnd={topRadius ? 2 : 0}
            padding={1}
            {...(topRadius
                ? { borderWidth: "1", borderInlineStartWidth: "1", borderBlockStartWidth: "1", borderInlineEndWidth: "1" }
                : { borderBlockStartWidth: "1", borderBlockEndWidth: "1" })}
        >
            <div className="ag-grid-search-bar">
            <TextField
                prefix={<Box><Icon source={SearchMinor} /></Box>}
                placeholder={placeholder}
                value={value}
                onChange={onChange}
                borderless
                autoComplete="off"
            />
            </div>
        </Box>
    );
}

// variant "inline": one row, "N selected" + plain buttons + "Clear selection" (AI inventory design).
function BulkActionBar({ count, bulkActions = [], onClear, noRadius = false, variant = "default" }) {
    if (!count) return null;
    if (variant === "inline") {
        return (
            <div style={{ padding: "8px 16px", background: "#F5F0FF", borderTop: "1px solid #DDD3FA", borderBottom: "1px solid #DDD3FA" }}>
                <HorizontalStack align="space-between" blockAlign="center" wrap={false}>
                    <HorizontalStack gap="2" blockAlign="center">
                        <Text variant="bodyMd" fontWeight="semibold">{count} selected</Text>
                        {withPermissions(bulkActions).map(action => (
                            <AllowedAction key={action.label} allowed={!action.disabled} reason={action.helpText}>
                                <Button size="slim" onClick={action.onAction}>{action.label}</Button>
                            </AllowedAction>
                        ))}
                    </HorizontalStack>
                    <Button plain onClick={onClear}>Clear selection</Button>
                </HorizontalStack>
            </div>
        );
    }
    return (
        <Box paddingBlockEnd={noRadius ? "0" : "2"}>
            <div style={{
                padding: "8px 14px",
                background: "#F5F0FF",
                border: "1px solid #DDD3FA",
                borderRadius: noRadius ? 0 : 8,
                borderLeft: noRadius ? "none" : undefined,
                borderRight: noRadius ? "none" : undefined,
            }}>
                <VerticalStack gap="2">
                    <HorizontalStack align="space-between" blockAlign="center">
                        <HorizontalStack gap="2" blockAlign="center">
                            <span style={{
                                display: "inline-flex", alignItems: "center", justifyContent: "center",
                                minWidth: 24, height: 24, padding: "0 7px", borderRadius: 12,
                                fontSize: 12, fontWeight: 700,
                                background: "#7C3AED", color: "white",
                            }}>
                                {count}
                            </span>
                            <Text variant="bodySm" color="subdued">
                                {count === 1 ? "row" : "rows"} selected
                            </Text>
                        </HorizontalStack>
                        <Button plain icon={MobileCancelMajor} onClick={onClear} accessibilityLabel="Clear selection" />
                    </HorizontalStack>
                    {bulkActions.length > 0 && (
                        <HorizontalStack gap="2">
                            {withPermissions(bulkActions).map(action => (
                                <AllowedAction key={action.label} allowed={!action.disabled} reason={action.helpText}>
                                    <Button size="slim" destructive={action.destructive} onClick={action.onAction}>
                                        {action.label}
                                    </Button>
                                </AllowedAction>
                            ))}
                        </HorizontalStack>
                    )}
                </VerticalStack>
            </div>
        </Box>
    );
}

// ── Server-fetch query reducer ────────────────────────────────────────────────
// Used only when onServerFetch is provided. Owns filter/sort/page state,
// persisted to PersistStore.filtersMap keyed by filterStateUrl or pathname.

function extractFilterModel(model) {
    const out = {};
    Object.entries(model || {}).forEach(([field, state]) => {
        if (state.filterType === "set" && Array.isArray(state.values)) {
            out[field] = state.values;
        } else if (state.filterType === "text" && state.filter) {
            out[field] = [state.filter];
        } else if (state.filterType === "number") {
            out[field] = { type: state.type, filter: state.filter, filterTo: state.filterTo };
        }
    });
    return out;
}

// Rebuilds a grid filter model from persisted state. `filterModel` is the raw AG Grid model
// (keeps text/number filter types intact); entries saved before it existed only have the
// flattened `filters`, which can only be rebuilt as set filters.
function persistedToFilterModel(persisted) {
    if (persisted?.filterModel && Object.keys(persisted.filterModel).length > 0) return persisted.filterModel;
    const model = {};
    Object.entries(persisted?.filters || {}).forEach(([field, values]) => {
        if (Array.isArray(values)) model[field] = { filterType: "set", values };
    });
    return model;
}

// App-wide sortOrder convention (same as GithubServerTable): -1 = ascending, 1 = descending —
// the opposite of MongoDB. Callers such as ViolationsPage rely on it, so don't flip it here.
const sortToOrder = (sort) => (sort === "asc" ? -1 : 1);
const orderToSort = (order) => (order === -1 ? "asc" : "desc");

const QUERY_INIT = { filters: {}, filterModel: {}, sortKey: "", sortOrder: 1, page: 0, total: 0 };

function queryReducer(state, action) {
    switch (action.type) {
        case "SET_FILTERS": return { ...state, filters: action.filters, filterModel: action.filterModel, page: 0 };
        case "SET_SORT":    return { ...state, sortKey: action.sortKey, sortOrder: action.sortOrder, page: 0 };
        case "SET_PAGE":    return { ...state, page: action.page };
        case "SET_TOTAL":   return { ...state, total: action.total };
        default:            return state;
    }
}

// ── AgGridTable ───────────────────────────────────────────────────────────────

export default function AgGridTable({
    rowData,
    columnDefs,
    defaultColDef,
    treeData,
    getDataPath,
    autoGroupColumnDef,
    groupDefaultExpanded,
    noOuterBorder = false,
    searchPlaceholder,
    quickFilter: quickFilterProp,
    onQuickFilterChange,
    rowHeight = 44,
    headerHeight = 40,
    rowSelection = "multiple",
    onRowClicked,
    onSelectionChanged,
    getRowStyle,
    bulkActionCount = 0,
    bulkActions = [],
    onClearBulk,
    // "default" | "inline" — see BulkActionBar.
    bulkBarVariant = "default",
    // Per-table overrides on top of agTableTheme (e.g. selected-row colour); keep the object stable.
    themeParams,
    pagination,
    // Every table defaults to 50, regardless of whatever paginationPageSize a given page passes —
    // a page only keeps its own smaller size (e.g. a compact 10-row list) by also opting out of
    // the selector via hidePageSizeSelector. Mirrors GithubServerTable's page-size default.
    paginationPageSize: paginationPageSizeProp = 50,
    hidePageSizeSelector = false,
    paginationPageSizeSelector = [20, 50, 100],
    sideBar = { toolPanels: ["columns", "filters"], defaultToolPanel: null },
    gridRef: gridRefProp,
    animateRows = true,
    suppressCellFocus = true,
    domLayout = "autoHeight",
    height,
    onServerFetch,
    onFetchError,
    renderSearch,
    searchValue: searchValueProp,
    onSearchChange,
    searchAccessory,
    searchBelow,
    fetchTrigger,
    resetSelectionOnRefresh = false,
    filterStateUrl,
    // Opt-in: use AG Grid's native Server-Side Row Model + built-in pagination footer
    // instead of the custom Polaris Pagination bar. Only affects callers that pass this;
    // MessagesView/SessionsView keep the existing custom-bar behavior untouched.
    serverSideRowModel = false,
    ...rest
}) {
    const [paginationPageSize, setPaginationPageSize] = useState(hidePageSizeSelector ? (paginationPageSizeProp || 20) : 50);
    const [pageSizePopoverActive, setPageSizePopoverActive] = useState(false);
    const hasSearch = !!searchPlaceholder || !!renderSearch;
    const isSearchControlled = searchValueProp !== undefined;
    const [uncontrolledSearch, setUncontrolledSearch] = useState("");
    const searchValue = isSearchControlled ? searchValueProp : uncontrolledSearch;
    const setSearchValue = (val) => {
        if (!isSearchControlled) setUncontrolledSearch(val);
        onSearchChange?.(val);
    };
    const [debouncedSearchValue, setDebouncedSearchValue] = useState(searchValue || "");
    const skipMinSearchLength = !!renderSearch;
    const theme = useMemo(() => {
        const base = noOuterBorder
            ? agTableTheme.withParams({ wrapperBorder: false, wrapperBorderRadius: 0 })
            : agTableTheme;
        return themeParams ? base.withParams(themeParams) : base;
    }, [noOuterBorder, themeParams]);

    const debouncedSetSearch = useRef(
        debounce((val, serverMode) => {
            setDebouncedSearchValue(val);
            if (serverMode) dispatchQuery({ type: "SET_PAGE", page: 0 });
        }, 400)
    ).current;

    useEffect(() => {
        debouncedSetSearch(searchValue, isServerMode);
    }, [searchValue]); // eslint-disable-line react-hooks/exhaustive-deps

    const internalRef = useRef(null);
    const gridRef = gridRefProp || internalRef;

    // ── Server-fetch state ──────────────────────────────────────────────────
    const isServerMode = !!onServerFetch;
    const useSSRM = isServerMode && serverSideRowModel;
    const pageKey = filterStateUrl || (window.location.pathname + "/ag-grid");

    const filtersMap    = PersistStore(s => s.filtersMap);
    const setFiltersMap = PersistStore(s => s.setFiltersMap);

    const persisted = filtersMap[pageKey] || {};
    const [query, dispatchQuery] = useReducer(
        queryReducer,
        isServerMode
            ? { ...QUERY_INIT, filters: persisted.filters || {}, filterModel: persisted.filterModel || {}, sortKey: persisted.sortKey || "", sortOrder: persisted.sortOrder ?? 1 }
            : QUERY_INIT
    );

    // Persist filter/sort to PersistStore (not page) on change
    const prevPersistKey = useRef(null);
    useEffect(() => {
        if (!isServerMode) return;
        const key = JSON.stringify({ f: query.filters, fm: query.filterModel, sk: query.sortKey, so: query.sortOrder });
        if (key === prevPersistKey.current) return;
        prevPersistKey.current = key;
        setFiltersMap({ ...filtersMap, [pageKey]: { filters: query.filters, filterModel: query.filterModel, sortKey: query.sortKey, sortOrder: query.sortOrder } });
    });

    // Latest applied filters, so a filter-changed event that only echoes them back (e.g. from
    // restoring the persisted model into the grid) doesn't reset the page and refetch.
    const appliedFiltersRef = useRef(query.filters);
    appliedFiltersRef.current = query.filters;

    // Tracks the last page's final sort values for search_after deep pagination
    const lastSortValues = useRef(null);

    // Call onServerFetch whenever query changes; callback returns { value, total }
    useEffect(() => {
        if (!isServerMode || useSSRM) return;
        const skip = query.page * paginationPageSize;
        // Use search_after when skip >= 9980 (approaching the 10k from/size hard limit)
        const searchAfterJson = (skip >= 9980 && lastSortValues.current)
            ? JSON.stringify(lastSortValues.current)
            : undefined;
        const result = onServerFetch({ filters: query.filters, sortKey: query.sortKey, sortOrder: query.sortOrder, skip, limit: paginationPageSize, searchAfterJson, searchString: (skipMinSearchLength || debouncedSearchValue.length >= 3) ? debouncedSearchValue : "" });
        if (result && typeof result.then === "function") {
            result.then(r => {
                if (r?.total !== undefined) dispatchQuery({ type: "SET_TOTAL", total: r.total });
                // Store the sort values of the last returned row for the next deep page
                const rows = r?.value || [];
                if (rows.length > 0) {
                    const last = rows[rows.length - 1];
                    lastSortValues.current = last._sortValues || null;
                }
            });
        }
    }, [query.filters, query.sortKey, query.sortOrder, query.page, paginationPageSize, debouncedSearchValue, fetchTrigger]); // eslint-disable-line react-hooks/exhaustive-deps

    const handleFilterChanged = useCallback((e) => {
        if (!isServerMode) return;
        const filterModel = e.api.getFilterModel() || {};
        const filters = extractFilterModel(filterModel);
        if (useSSRM) {
            const prev = PersistStore.getState().filtersMap;
            PersistStore.getState().setFiltersMap({ ...prev, [pageKey]: { ...(prev[pageKey] || {}), filters, filterModel } });
            return;
        }
        if (JSON.stringify(filters) === JSON.stringify(appliedFiltersRef.current)) return;
        dispatchQuery({ type: "SET_FILTERS", filters, filterModel });
    }, [isServerMode, useSSRM, pageKey]);

    const handleSortChanged = useCallback((e) => {
        if (!isServerMode) return;
        const col = e.api.getColumnState().find(c => c.sort);
        const sortKey = col?.colId || "";
        const sortOrder = sortToOrder(col?.sort);
        if (useSSRM) {
            const prev = PersistStore.getState().filtersMap;
            PersistStore.getState().setFiltersMap({ ...prev, [pageKey]: { ...(prev[pageKey] || {}), sortKey, sortOrder } });
            return;
        }
        dispatchQuery({ type: "SET_SORT", sortKey, sortOrder });
    }, [isServerMode, useSSRM, pageKey]);

    // ── SSRM datasource — AG Grid calls getRows itself on page/sort/filter change ──
    const onFetchErrorRef = useRef(onFetchError);
    onFetchErrorRef.current = onFetchError;
    const onServerFetchRef = useRef(onServerFetch);
    onServerFetchRef.current = onServerFetch;

    const searchRef = useRef(searchValue || "");
    useEffect(() => { searchRef.current = debouncedSearchValue; }, [debouncedSearchValue]);

    const firstSearchRun = useRef(true);
    useEffect(() => {
        if (!useSSRM) return;
        if (firstSearchRun.current) { firstSearchRun.current = false; return; }
        // Without this, a user on page N whose search narrows the result set below N pages lands
        // on a blank page with no indication why — refreshServerSide alone re-fetches the current
        // page index against the new filter, it doesn't reset it.
        if (resetSelectionOnRefresh) gridRef.current?.api?.deselectAll();
        gridRef.current?.api?.paginationGoToFirstPage();
        gridRef.current?.api?.refreshServerSide({ purge: true });
    }, [debouncedSearchValue, fetchTrigger]); // eslint-disable-line react-hooks/exhaustive-deps

    const serverSideDatasource = useMemo(() => {
        if (!useSSRM) return undefined;
        return {
            getRows: (params) => {
                const { startRow, endRow, sortModel, filterModel } = params.request;
                const filters = extractFilterModel(filterModel);
                const sortEntry = (sortModel || [])[0];
                const sortKey = sortEntry?.colId || "";
                const sortOrder = sortToOrder(sortEntry?.sort);
                const skip = startRow;
                const limit = (endRow ?? (startRow + paginationPageSize)) - startRow;
                const searchString = (skipMinSearchLength || searchRef.current.length >= 3) ? searchRef.current : "";
                // groupKeys is [] at the top level; for SSRM tree-data callers (isServerSideGroup/
                // getServerSideGroupKey passed via ...rest) it holds the expand path when a parent
                // row's children are being fetched — e.g. [deviceId] for that device's children.
                const groupKeys = params.request.groupKeys || [];
                Promise.resolve(onServerFetchRef.current({ filters, sortKey, sortOrder, skip, limit, searchString, groupKeys }))
                    .then(r => params.success({ rowData: r?.value || [], rowCount: r?.total ?? undefined }))
                    .catch(error => {
                        params.fail();
                        onFetchErrorRef.current?.(error);
                    });
            },
        };
    }, [useSSRM, paginationPageSize, skipMinSearchLength]);

    const handleGridReady = useCallback((e) => {
        if (!isServerMode) return;
        // Persisted filters already drive the first fetch (see QUERY_INIT above); this pushes them
        // into the grid so the column filter icons / Filters panel show them as applied.
        const persisted = filtersMap[pageKey] || {};
        const model = persistedToFilterModel(persisted);
        if (Object.keys(model).length > 0) e.api.setFilterModel(model);
        if (persisted.sortKey) {
            e.api.applyColumnState({
                state: [{ colId: persisted.sortKey, sort: orderToSort(persisted.sortOrder) }],
                defaultState: { sort: null },
            });
        }
    }, [isServerMode, useSSRM, filtersMap, pageKey]);

    // Custom pagination bar — only rendered in the non-SSRM server mode; SSRM uses AG Grid's own footer.
    const serverPaginationBar = isServerMode && !useSSRM && query.total > 0 ? (
        <Box padding="2" borderBlockStartWidth="1" borderColor="border-subdued">
            <HorizontalGrid columns="1fr auto 1fr" gap="4" alignItems="center">
                <Box />
                <Pagination
                    hasPrevious={query.page > 0}
                    onPrevious={() => dispatchQuery({ type: "SET_PAGE", page: query.page - 1 })}
                    hasNext={(query.page + 1) * paginationPageSize < query.total}
                    onNext={() => dispatchQuery({ type: "SET_PAGE", page: query.page + 1 })}
                    label={query.total === 0 ? "No results" : query.page * paginationPageSize + 1 + "-" + Math.min((query.page + 1) * paginationPageSize, query.total) + " of " + query.total}
                />
                {hidePageSizeSelector ? <Box /> : (
                    <HorizontalStack align="end">
                        <Popover
                            active={pageSizePopoverActive}
                            onClose={() => setPageSizePopoverActive(false)}
                            preferredAlignment="right"
                            fullWidth
                            activator={
                                <Box width="120px">
                                    <Button disclosure="select" fullWidth onClick={() => setPageSizePopoverActive((active) => !active)}>
                                        {`Show ${paginationPageSize}`}
                                    </Button>
                                </Box>
                            }
                        >
                            <ActionList
                                items={paginationPageSizeSelector.map((size) => ({
                                    content: String(size),
                                    active: size === paginationPageSize,
                                    onAction: () => {
                                        dispatchQuery({ type: "SET_PAGE", page: 0 });
                                        setPaginationPageSize(size);
                                        setPageSizePopoverActive(false);
                                    },
                                }))}
                            />
                        </Popover>
                    </HorizontalStack>
                )}
            </HorizontalGrid>
        </Box>
    ) : null;

    // ── Grid node ───────────────────────────────────────────────────────────
    // Row Group / Values / Pivot Mode never make sense in this app's tables (asset/entity lists,
    // not analytics grids) — unconditionally off, not just on a server-paginated table where they'd
    // also be misleading (operating on whatever page happens to be loaded client-side).
    const effectiveDefaultColDef = React.useMemo(() => ({
        enableRowGroup: false,
        enablePivot: false,
        enableValue: false,
        ...defaultColDef,
    }), [defaultColDef]);

    // Mirrors effectiveDefaultColDef above: also closes the Columns tool panel's own Row
    // Group/Values/Pivot Mode UI, and the right-click context menu's "Group by"/"Pivot"/
    // "Aggregate" options (which key off the columnDef flags above independently of this panel).
    // Column show/hide and the Filters panel are unaffected. `sideBar` shorthand `true` (AG Grid's
    // own default) is expanded to the same panel set first so it gets the same treatment.
    const effectiveSideBar = useMemo(() => {
        if (!sideBar) return sideBar;
        const base = sideBar === true ? { toolPanels: ["columns", "filters"] } : sideBar;
        const toolPanels = (base.toolPanels || []).map((panel) => {
            const isColumnsPanel = panel === "columns" || panel?.toolPanel === "agColumnsToolPanel";
            if (!isColumnsPanel) return panel;
            const basePanel = panel === "columns"
                ? { id: "columns", labelDefault: "Columns", labelKey: "columns", iconKey: "columns", toolPanel: "agColumnsToolPanel" }
                : panel;
            return {
                ...basePanel,
                toolPanelParams: {
                    ...basePanel.toolPanelParams,
                    suppressRowGroups: true,
                    suppressValues: true,
                    suppressPivots: true,
                    suppressPivotMode: true,
                },
            };
        });
        return { ...base, toolPanels };
    }, [sideBar]);

    const gridNode = (
        <AgGridReact
            ref={gridRef}
            theme={theme}
            rowData={useSSRM ? undefined : rowData}
            columnDefs={columnDefs}
            defaultColDef={effectiveDefaultColDef}
            rowHeight={rowHeight}
            headerHeight={headerHeight}
            animateRows={animateRows}
            suppressCellFocus={suppressCellFocus}
            rowSelection={rowSelection}
            onRowClicked={onRowClicked}
            onSelectionChanged={onSelectionChanged}
            getRowStyle={getRowStyle}
            rowModelType={useSSRM ? "serverSide" : undefined}
            serverSideDatasource={useSSRM ? serverSideDatasource : undefined}
            cacheBlockSize={useSSRM ? paginationPageSize : undefined}
            pagination={useSSRM ? true : pagination}
            paginationPageSize={paginationPageSize}
            paginationPageSizeSelector={paginationPageSizeSelector}
            quickFilterText={isServerMode ? undefined : debouncedSearchValue}
            sideBar={effectiveSideBar}
            treeData={treeData}
            getDataPath={getDataPath}
            autoGroupColumnDef={autoGroupColumnDef}
            groupDefaultExpanded={groupDefaultExpanded}
            components={{ agGridRow: AgGridRowRenderer }}
            columnTypes={AG_GRID_COLUMN_TYPES}
            onFilterChanged={handleFilterChanged}
            onSortChanged={handleSortChanged}
            onGridReady={handleGridReady}
            domLayout={domLayout}
            {...rest}
        />
    );

    return (
        <div style={{ flex: 1, minHeight: 0, display: "flex", flexDirection: "column", overflow: "hidden" }}>
            {hasSearch && (renderSearch
                ? renderSearch({ value: searchValue, onChange: setSearchValue, placeholder: searchPlaceholder })
                : (
                    <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                        <div style={{ flex: 1, minWidth: 0 }}>
                            <SearchBar value={searchValue} onChange={(val) => {
                                setSearchValue(val);
                            }} placeholder={searchPlaceholder} topRadius={!noOuterBorder} />
                        </div>
                        {searchAccessory}
                    </div>
                )
            )}
            {searchBelow ? <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockStart="3" paddingBlockEnd="3">{searchBelow}</Box> : null}
            <BulkActionBar count={bulkActionCount} bulkActions={bulkActions} onClear={onClearBulk} noRadius variant={bulkBarVariant} />
            <div style={height ? { height } : { flex: 1, minHeight: 0 }}>
                {gridNode}
            </div>
            {serverPaginationBar}
        </div>
    );
}