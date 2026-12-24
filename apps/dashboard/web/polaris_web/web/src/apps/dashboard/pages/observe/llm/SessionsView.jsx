import { useCallback, useEffect, useRef, useState } from "react";
import AgGridTable from "@/apps/dashboard/components/tables/AgGridTable";
import { SESSION_COLUMN_DEFS } from "./columns";
import api from "./api";
import { lockedRowStyle } from "./LLMCellRenderers";

const DEFAULT_COL_DEF = { sortable: true, resizable: true, filter: false };

// Columns a URL query param can pre-filter (see LLMObservability's urlFilters).
const URL_FILTER_FIELDS = ["userName", "topic", "subTopic"];

function mergeUnique(a, b) {
    return [...new Set([...(a || []), ...(b || [])])];
}

export default function SessionsView({ currDateRange, onOpenSession, initialFilters = null }) {
    const [rows, setRows] = useState([]);
    const [columnDefs, setColumnDefs] = useState(SESSION_COLUMN_DEFS);
    const gridRef = useRef(null);

    const getEpochs = useCallback(() => ({
        since: Math.floor(Date.parse(currDateRange.period.since) / 1000),
        until: Math.floor(Date.parse(currDateRange.period.until) / 1000),
    }), [currDateRange]);

    useEffect(() => {
        const { since, until } = getEpochs();
        api.fetchFilterChoices(since, until)
            .then(choices => {
                // Ensure initialFilter values are present in each column's option list
                // so the set-filter renders them as selected even if they have no sessions
                // in the current window yet.
                const merged = {
                    userName:  mergeUnique(choices.userName,  initialFilters?.userName),
                    topic:     mergeUnique(choices.topic,     initialFilters?.topic),
                    subTopic:  mergeUnique(choices.subTopic,  initialFilters?.subTopic),
                    serviceId: choices.serviceId || [],
                    guardrailPolicy: mergeUnique(choices.guardrailPolicy, initialFilters?.guardrailPolicy),
                    // Boolean column — fixed two-value domain, not sourced from fetchFilterChoices.
                    hasActiveGuardrail: ["true", "false"],
                };
                setColumnDefs(SESSION_COLUMN_DEFS.map(col =>
                    col.filterAllowed ? { ...col, filterParams: { ...col.filterParams, values: merged[col.colId || col.field] || [] } } : col
                ));

                // Apply the URL filters to the grid so the filter icon lights up on those columns.
                // Merge into the current model (the one AgGridTable restored from PersistStore)
                // rather than replacing it, so persisted filters on other columns, and persisted
                // values on these columns, survive.
                const api = gridRef.current?.api;
                if (initialFilters && api) {
                    const model = { ...api.getFilterModel() };
                    URL_FILTER_FIELDS.forEach(field => {
                        const urlValues = initialFilters[field];
                        if (!urlValues?.length) return;
                        const existing = model[field]?.filterType === "set" ? model[field].values : [];
                        model[field] = { filterType: "set", values: mergeUnique(existing, urlValues) };
                    });
                    api.setFilterModel(model);
                }
            })
            .catch(() => setColumnDefs(SESSION_COLUMN_DEFS));
    }, [getEpochs]); // eslint-disable-line react-hooks/exhaustive-deps

    const onServerFetch = useCallback(({ filters, skip, limit, searchString, sortKey, sortOrder }) => {
        const pageSize = limit || 20;
        const { since, until } = getEpochs();

        // Merge initial URL filters; deduplicate so the grid filter + URL filter don't
        // double-send the same value after setFilterModel fires a second fetch.
        const mergedFilters = initialFilters ? {
            ...filters,
            userName: mergeUnique(filters?.userName, initialFilters.userName),
            topic:    mergeUnique(filters?.topic,    initialFilters.topic),
            subTopic: mergeUnique(filters?.subTopic, initialFilters.subTopic),
        } : filters;

        // The backend treats sessionsAfterKey as an integer offset — pass skip directly.
        return api.fetchSessionsPaged({
            startTime: since, endTime: until,
            limit: pageSize, afterKey: String(skip || 0), filters: mergedFilters,
            searchString, sortKey, sortOrder
        }).then(result => {
            setRows(result.sessions);
            return { value: result.sessions, total: result.total };
        });
    }, [getEpochs, initialFilters]);

    const handleRowClick = useCallback(
        p => p.data && onOpenSession?.(p.data),
        [onOpenSession]
    );

    // Re-key on date range change so AgGridTable remounts, resets its page to 0,
    // and triggers a fresh fetch with the new time window.
    const tableKey = `${currDateRange.period.since}~${currDateRange.period.until}`;

    return (
        <AgGridTable
            key={tableKey}
            gridRef={gridRef}
            rowData={rows}
            columnDefs={columnDefs}
            defaultColDef={DEFAULT_COL_DEF}
            height={500}
            domLayout="normal"
            rowHeight={44}
            headerHeight={40}
            searchPlaceholder="Search sessions..."
            rowSelection="single"
            paginationPageSize={20}
            animateRows
            suppressCellFocus
            getRowStyle={lockedRowStyle}
            onRowClicked={handleRowClick}
            sideBar={{ toolPanels: ["columns", "filters"] }}
            onServerFetch={onServerFetch}
        />
    );
}
