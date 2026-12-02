import {
  IndexTable,
  LegacyCard,
  IndexFilters,
  useSetIndexFiltersMode,
  IndexFiltersMode,
  useIndexResourceState,
  Pagination,
  HorizontalStack,
  HorizontalGrid,
  Key,
  ChoiceList,
  Tabs,
  LegacyTabs,
  Text,
  Link,
  Button,
  Tooltip,
  Box,
  Popover,
  ActionList
} from '@shopify/polaris';
import { GithubRow} from './rows/GithubRow';
import { useState, useCallback, useEffect, useMemo, useRef, useReducer } from 'react';
import { createPortal } from 'react-dom';
import "./style.css"
import { withPermissions } from "@/util/permissions";
import transform from '../../pages/observe/transform';
import DropdownSearch from '../shared/DropdownSearch';
import PersistStore from '../../../main/PersistStore';
import tableFunc from './transform';
import useTable from './TableContext';
import { debounce } from 'lodash';

import { useNavigate,  useSearchParams } from 'react-router-dom';
import TableStore from './TableStore';
import func from '../../../../util/func';
import values from "@/util/values"
import { produce } from 'immer';
import DateRangePicker from '../layouts/DateRangePicker';
import SpinnerCentered from '../progress/SpinnerCentered';
import { ImportMinor } from '@shopify/polaris-icons';

// Rows per CSV-export request — at or under every backend's per-request cap, so no single call is huge.
const EXPORT_CHUNK_SIZE = 500;

function GithubServerTable(props) {

  const navigate = useNavigate();

  const [searchParams] = useSearchParams();
  // {replace: true} — this only mirrors internal filter state into the URL (for shareability/
  // refresh-persistence), it isn't a user-initiated navigation. Without replace, every mount
  // (this runs even with an empty filter set, see the effect below) pushes a second, near-duplicate
  // history/location entry on top of whatever page just navigated here — PageWithMultipleCards'
  // own back-navigation stack (which tracks pathname+search) then sees that as a distinct entry,
  // so its back arrow has to be pressed twice to actually leave a page that mounted this table.
  // Keep the hash: setSearchParams navigates to "?..." and drops it, which changes currentPageKey
  // and re-runs the URL-filter sync below — after a page reload that sync ignores the URL and
  // resets the filter the user just picked, so the first click on a filter option did nothing.
  const updateQueryParams = (key, value) => {
    const newSearchParams = new URLSearchParams(searchParams);
    newSearchParams.set(key, value);
    navigate({ search: newSearchParams.toString(), hash: window.location.hash }, { replace: true });
  };

  const [currDateRange, dispatchCurrDateRange] = useReducer(produce((draft, action) => func.dateRangeReducer(draft, action)), values.ranges[5])
  const [hideFilter, setHideFilter] = useState(false)
  const filtersWrapRef = useRef(null)
  const [exportPortalTarget, setExportPortalTarget] = useState(null)

  const filtersMap = PersistStore(state => state.filtersMap)
  const setFiltersMap = PersistStore(state => state.setFiltersMap)
  const tableInitialState = PersistStore(state => state.tableInitialState)
  const setTableInitialState = PersistStore(state => state.setTableInitialState)
  const tableSelectedMap = PersistStore(state => state.tableSelectedTab)
  const setTableSelectedMap = PersistStore(state => state.setTableSelectedTab)
  const currentPageKey = props?.filterStateUrl || (window.location.pathname + "/" +  window.location.hash)
  const pageFiltersMap = filtersMap[currentPageKey];

  const abortControllerRef = useRef(null);

  const { selectedItems, selectItems, applyFilter } = useTable();

  const handleRemoveAppliedFilter = (key) => {
    let temp = appliedFilters
    temp = temp.filter((filter) => {
      return filter.key != key
    })
    props?.appliedFilters?.forEach((defaultAppliedFilter) => {
      if (key === defaultAppliedFilter.key) {
        temp.push(defaultAppliedFilter)
      }
    })
    setAppliedFilters(temp);
    let tempFilters = {}

    let updatedFilters = {...filtersMap}
    updatedFilters[currentPageKey] = {
      'filters': temp,
      'sort': pageFiltersMap?.sort || []
    }
    setFiltersMap(updatedFilters)
  }
  

  const filterMode = (pageFiltersMap?.filters?.length > 0) ? IndexFiltersMode.Filtering : (props?.mode ? props.mode : IndexFiltersMode.Filtering)
  const initialStateFilters = tableFunc.mergeFilters(props.appliedFilters || [], (pageFiltersMap?.filters || []),props.disambiguateLabel, handleRemoveAppliedFilter)
  const { mode, setMode } = useSetIndexFiltersMode(filterMode);
  const [sortSelected, setSortSelected] = useState(tableFunc.getInitialSortSelected(props.sortOptions, pageFiltersMap))
  const [data, setData] = useState([]);
  const [total, setTotal] = useState([]);
  const [page, setPage] = useState(0);
  // The page-size selector defaults every table to 50, regardless of whatever pageLimit a given
  // page happens to pass in — a page only keeps its own smaller pageLimit (e.g. a compact 10-row
  // flyout list) by also opting out of the selector via hidePageSizeSelector.
  const [pageLimit, setPageLimit] = useState(props?.hidePageSizeSelector ? (props?.pageLimit || 50) : 50);
  const [pageSizePopoverActive, setPageSizePopoverActive] = useState(false);
  const handlePageLimitChange = (value) => {
    setPage(0);
    setPageLimit(Number(value));
    setPageSizePopoverActive(false);
  }
  // Selector is on by default for every GithubServerTable/GithubSimpleTable — opt out per-table
  // with hidePageSizeSelector, or override the choices with pageSizeOptions. The table's own
  // configured pageLimit (e.g. a flyout using 10) is always included so the Select's value is
  // never left pointing at an option that doesn't exist.
  const pageSizeOptions = props?.hidePageSizeSelector ? null :
    [...new Set([...(props?.pageSizeOptions || [20, 50, 100]), props?.pageLimit || 50])].sort((a, b) => a - b);
  const [appliedFilters, setAppliedFilters] = useState(initialStateFilters);
  const [queryValue, setQueryValue] = useState('');
  const [fullDataIds, setFullDataIds] = useState([])

  const [sortableColumns, setSortableColumns] = useState([])
  const [activeColumnSort, setActiveColumnSort] = useState({columnIndex: -1, sortDirection: 'descending'})
  const [filterNegationState, setFilterNegationState] = useState({})

  let filterOperators = props.headers.reduce((map, e) => { map[e.sortKey || e.filterKey || e.value] = 'OR'; return map }, {})

  useEffect(() => {
    if (!filtersWrapRef.current) return
    const actionWrap = filtersWrapRef.current.querySelector('[class*="ActionWrap"]')
    if (!actionWrap) return

    const target = document.createElement('div')
    target.style.display = 'inline-flex'
    actionWrap.insertBefore(target, actionWrap.firstChild)
    setExportPortalTarget(target)

    return () => {
      target.remove()
      setExportPortalTarget(null)
    }
  }, [mode])

  useEffect(() => {
    const handleEsc = (event) => {
      if (event.key === "Escape") {
        setMode(IndexFiltersMode.Default)
      }
    }

    window.addEventListener("keydown", handleEsc)
    return () => {
      window.removeEventListener("keydown", handleEsc)
    }
  }, [])

  useEffect(()=> {
    if (props?.skipUrlFilters) return;
    let queryFilters
    if (performance.getEntriesByType('navigation')[0].type === 'reload') {
      queryFilters = []
    }else{
      queryFilters = tableFunc.getFiltersMapFromUrl(decodeURIComponent(searchParams.get("filters") || ""), props?.disambiguateLabel, handleRemoveAppliedFilter, currentPageKey)
    }
    const queryFilterKeys = new Set(queryFilters.map((f) => f.key));
    const nonOverlappingInitialFilters = initialStateFilters.filter((f) => !queryFilterKeys.has(f.key));
    const currentFilters = tableFunc.mergeFilters(queryFilters,nonOverlappingInitialFilters,props?.disambiguateLabel, handleRemoveAppliedFilter)
    setAppliedFilters((prev) => {
      if(func.deepComparison(prev, currentFilters)){
        return prev
      }else{
        return currentFilters;
      }
    })
    setSortSelected(tableFunc.getInitialSortSelected(props.sortOptions, pageFiltersMap))
  },[currentPageKey])

  // Update sortSelected when sortOptions changes and current sort is invalid
  useEffect(() => {
    if (props.sortOptions && props.sortOptions.length > 0 && sortSelected && sortSelected.length > 0) {
      const isCurrentSortValid = props.sortOptions.some(opt => opt.value === sortSelected[0]);
      if (!isCurrentSortValid) {
        setSortSelected([props.sortOptions[0].value]);
      }
    }
  }, [props.sortOptions])

  useEffect(() => {
    if (props?.skipUrlFilters) return;
    const tempFilters = appliedFilters.filter((filter) => !filter?.key?.includes("dateRange"))
    updateQueryParams("filters",tableFunc.getPrettifiedFilter(tempFilters))
  },[appliedFilters])

  // Initialize negation state from appliedFilters
  useEffect(() => {
    const negationMap = {};
    appliedFilters.forEach(filter => {
      if (filter.value && typeof filter.value === 'object' && filter.value.negated !== undefined) {
        negationMap[filter.key] = filter.value.negated;
      }
    });
    setFilterNegationState(negationMap);
  }, [appliedFilters])

  async function fetchData(searchVal, tempFilters = []) {
    if (abortControllerRef.current) {
      abortControllerRef.current.abort(); // Cancel the previous request
    }
    abortControllerRef.current = new AbortController();
    const { signal } = abortControllerRef.current;

    let [sortKey, sortOrder] = sortSelected.length == 0 ? ["", ""] : sortSelected[0].split(" ");
    let filters = props.headers.reduce((map, e) => { map[e.filterKey || e.value] = []; return map }, {})

    const processFilter = (filter) => {
      const value = filter.value;
      if (value && typeof value === 'object' && value.values !== undefined) {
        // New format - pass as is for client-side, extract values for server-side
        filters[filter.key] = props.supportsNegationFilter ? value : value.values;
      } else if (Array.isArray(value)) {
        // Legacy format - convert only if negation is supported
        filters[filter.key] = props.supportsNegationFilter ? { values: value, negated: false } : value;
      } else {
        filters[filter.key] = value;
      }
    };

    if(tempFilters.length === 0){
      appliedFilters.forEach(processFilter);
    }else{
      tempFilters.forEach(processFilter);
    }
  
    let tempData = await props.fetchData(sortKey, sortOrder == 'asc' ? -1 : 1, page * pageLimit, pageLimit, filters, filterOperators, searchVal);
    if(signal.aborted){
      return;
    }
    tempData ? setData([...tempData.value]) : setData([])
    tempData ? setTotal(tempData.total) : setTotal(0)
    tempData ? setFullDataIds(tempData?.fullDataIds) : setFullDataIds([])
    
    applyFilter(tempData.total)
    if (!performance.getEntriesByType('navigation')[0].type === 'reload') {
      setTableInitialState({
        ...tableInitialState,
        [currentPageKey]: tempData.total
      })
    }
  }

  const handleSelectedTab = (x) => {
    const tableTabs = props.tableTabs ? props.tableTabs : props.tabs
    if(tableTabs){
      const id = tableTabs[x]?.id;
      setTableSelectedMap({
        ...tableSelectedMap,
        [window.location.pathname]: id
      })
      const primitivePath = window.location.pathname + window.location?.search
      const newUrl = primitivePath + "#" +  tableTabs[x].id
      navigate(newUrl, { replace: true });
    }
    let val = total
    if(total instanceof Object){
      val = total.length
    }
    applyFilter(val) 
  }

  useEffect(() => {
    handleSelectedTab(props?.selected)
  }, [props?.selected])

  useEffect(() => {
    setActiveColumnSort(tableFunc.getColumnSort(sortSelected, props?.sortOptions))
    fetchData(queryValue);
  }, [sortSelected, appliedFilters, page, pageLimit, pageFiltersMap])

  useEffect(()=> {
    setSortableColumns(tableFunc.getSortableChoices(props?.headers))
  },[props?.headers])

  useEffect(() => {
    if (props?.callFromOutside) {
      fetchData(queryValue);
    }
  },[props?.callFromOutside])

  useEffect(() => {
    if (props?.clientSideDataUpdateKey && props?.clientSideDataTransformer) {
      setData((prevData) => props.clientSideDataTransformer(prevData));
    }
  }, [props?.clientSideDataUpdateKey])

  const handleSort = (col, dir) => {
    let tempSortSelected = props?.sortOptions.filter(x => x.columnIndex === (col + 1))
    if (tempSortSelected.length === 0) return
    // Match by the option's own "asc"/"desc" value suffix rather than array position — some pages'
    // sortOptions list the desc variant before the asc variant for a given column (e.g. Endpoints.jsx,
    // to make "highest risk first" the page's default sort), and indexing by [0]/[1] silently picked
    // the wrong direction on every click for exactly those columns, getting the toggle stuck on one
    // direction forever (Polaris keeps requesting the direction we never actually select).
    const wantsDesc = dir.includes("desc")
    const target = tempSortSelected.find(x => x.value.includes(wantsDesc ? "desc" : "asc")) || tempSortSelected[0]
    let sortVal = [target.value]
    setSortSelected(sortVal)
    let copyFilters = filtersMap
    copyFilters[currentPageKey] = {
      'filters': pageFiltersMap?.filters || [],
      'sort': sortVal
    }
    setFiltersMap(copyFilters)
  }

  const changeAppliedFilters = useCallback((key, value) => {
    let temp = appliedFilters.filter(filter => filter.key !== key);
    
    // Normalize value to new format {values, negated} - optimize for common cases
    let normalizedValue;
    if (value && typeof value === 'object' && value.values !== undefined) {
      // Already in new format
      normalizedValue = value;
    } else if (Array.isArray(value)) {
      // Legacy array format - most common
      normalizedValue = { values: value, negated: false };
    } else if (typeof value === 'object' && value.since === undefined) {
      // Legacy object format (not dateRange)
      normalizedValue = { values: Object.values(value).flat(), negated: false };
    } else {
      // dateRange or other - keep as is
      normalizedValue = value;
    }
    
    // Only add filter if it has values, is a dateRange, or has explicit negation state
    const hasExplicitNegation = normalizedValue.negated !== undefined && normalizedValue.negated !== false;
    if (normalizedValue.values?.length > 0 || normalizedValue.since || key.includes("dateRange") || hasExplicitNegation) {
      // Extract values for disambiguateLabel - it expects an array for non-dateRange filters
      // For dateRange, pass the object as-is since disambiguateLabel handles it specially
      const labelValue = key.includes("dateRange")
        ? normalizedValue
        : (normalizedValue.values || []);
      let label = props.disambiguateLabel(key, labelValue);

      // Add negation prefix if negated (only for non-dateRange filters)
      if (normalizedValue.negated && !key.includes("dateRange")) {
        label = `Exclude: ${label}`;
      }

      temp.push({
        key: key,
        label: label,
        onRemove: handleRemoveAppliedFilter,
        value: normalizedValue
      });
    }
    setPage(0);
    if(!key.includes("dateRange")){
      let tempFilters = {...filtersMap}
      tempFilters[currentPageKey]= {
        filters: temp,
        sort: pageFiltersMap?.sort || []
      }
      setFiltersMap(tempFilters);
    }
    setAppliedFilters(temp);
  }, [appliedFilters, props.disambiguateLabel, handleRemoveAppliedFilter, setFiltersMap, currentPageKey, pageFiltersMap]);

  // Always call the latest fetchData. Without this ref the handlers below (useCallback([])) freeze
  // the first-render fetchData/props.data, so searching/clearing re-filters a stale snapshot — e.g.
  // dropping async-enriched badges when the source has since been enriched but the table isn't
  // remounting.
  const fetchDataRef = useRef(fetchData);
  fetchDataRef.current = fetchData;

  const debouncedSearch = useMemo(() => debounce((searchQuery) => {
      fetchDataRef.current(searchQuery)
  }, 500), []);

  const handleFiltersQueryChange = useCallback((val) => {
    setQueryValue(val);
    debouncedSearch(val);
  }, [debouncedSearch]);

  const handleFiltersQueryClear = useCallback(
    () => {setQueryValue("");
    debouncedSearch("")},
    [debouncedSearch],
  );

  const handleFilterStatusChange = (key, value) => {
    // Handle negation filter - value can be array or object with {values, negated}
    let filterValue = value;
    if (typeof value === 'object' && !Array.isArray(value) && value.values !== undefined) {
      // Value is already in the new format {values, negated}
      filterValue = value;
    } else if (Array.isArray(value)) {
      // Legacy format - convert to new format with negated: false
      filterValue = { values: value, negated: false };
    }
    changeAppliedFilters(key, filterValue);
  }

  const handleNegationToggle = (key, negated) => {
    // Always update the negation state for this filter
    setFilterNegationState(prev => ({
      ...prev,
      [key]: negated
    }));

    const currentFilter = appliedFilters.find(f => f.key === key);
    if (currentFilter) {
      const currentValue = currentFilter.value;
      const values = Array.isArray(currentValue) ? currentValue : (currentValue?.values || []);
      changeAppliedFilters(key, { values, negated });
    } else {
      // Even with no values, we still update the filter with the negation state
      changeAppliedFilters(key, { values: [], negated });
    }
  }
  const getSortedChoices = (choices) => {
    return [...choices].sort((a, b) => {
      const labelA = a?.label ?? a;
      const labelB = b?.label ?? b;
      if (typeof labelA === 'number' && typeof labelB === 'number') {
        return labelA - labelB;
      }
      return String(labelA).localeCompare(String(labelB), undefined, { numeric: true, sensitivity: 'base' });
    });
  }

  const filters = useMemo(() => {
    return formatFilters(props.filters);
  }, [props.filters, appliedFilters, filterNegationState]);

  const handleDateChange = (dateObj, filterKey) => {
    dispatchCurrDateRange({type: "update", period: dateObj.period, title: dateObj.title, alias: dateObj.alias})
    let obj = dateObj.period.period;
    handleFilterStatusChange(filterKey + "_dateRange", obj)
  }

  function formatFilters(filters) {
    let formattedFilters = filters
      .map((filter) => {
        const currentFilter = appliedFilters.find((localFilter) => localFilter.key === filter.key);
        const filterValue = currentFilter?.value || filter.selected || [];
        // Check if we have a stored negation state for this filter
        const storedNegation = filterNegationState[filter.key];
        // Normalize filter value to new format {values, negated}
        const normalizedValue = Array.isArray(filterValue)
          ? { values: filterValue, negated: storedNegation !== undefined ? storedNegation : false }
          : (filterValue?.values !== undefined ? { ...filterValue, negated: storedNegation !== undefined ? storedNegation : filterValue.negated } : { values: filterValue || [], negated: storedNegation !== undefined ? storedNegation : false });
        
        // Add negation choice only if component-level negation is supported (GithubSimpleTable)
        // Individual filters can still opt-out via filter.supportsNegation === false
        const supportsNegation = props.supportsNegationFilter === true && filter.supportsNegation !== false;

        return {
          key: filter.key,
          label: filter.label,
          filter: (
            <div>
              {supportsNegation && (
                <div style={{
                  marginBottom: '8px',
                  marginLeft: '-8px',
                  marginRight: '-8px',
                  marginTop: '-8px'
                }}>
                  <div style={{
                    fontSize: '12px',
                    lineHeight: '1.2'
                  }}>
                    <LegacyTabs
                      tabs={[
                        {
                          id: 'include',
                          content: 'Include',
                          panelID: 'include-panel'
                        },
                        {
                          id: 'exclude',
                          content: 'Exclude',
                          panelID: 'exclude-panel'
                        }
                      ]}
                      selected={normalizedValue.negated ? 1 : 0}
                      onSelect={(selectedTabIndex) => {
                        handleNegationToggle(filter.key, selectedTabIndex === 1);
                      }}
                      fitted
                    />
                  </div>
                </div>
              )}
              {filter.renderFilter ? filter.renderFilter({
                selected: normalizedValue.values || [],
                onChange: (value) => {
                  const newValue = { ...normalizedValue, values: value };
                  handleFilterStatusChange(filter.key, newValue);
                },
                onClose: () => {
                  setHideFilter(true);
                  setTimeout(() => setHideFilter(false), 10);
                },
              }) : (filter.choices || []).length < 10 ?
                <ChoiceList
                  title={filter.title}
                  titleHidden
                  choices={getSortedChoices(filter.choices || [])}
                  selected={normalizedValue.values || []}
                  onChange={(value) => {
                    const newValue = { ...normalizedValue, values: value };
                    handleFilterStatusChange(filter.key, newValue);
                  }}
                  {...(filter.singleSelect ? {} : { allowMultiple: true })}
                />
                :
                <DropdownSearch
                  placeHoder={"Apply filters"}
                  optionsList={getSortedChoices(filter.choices || [])}
                  setSelected={(value) => {
                    const newValue = { ...normalizedValue, values: value };
                    handleFilterStatusChange(filter.key, newValue);
                  }}
                  {...(filter.singleSelect ? {} : { allowMultiple: true })}
                  allowMultiple
                  preSelected={normalizedValue.values || []}
                />
              }
            </div>
          ),
          // shortcut: true,
          pinned: true
        }
      })
    if(props?.calendarFilterKeys && Object.keys(props?.calendarFilterKeys).length > 0){
      Object.keys(props?.calendarFilterKeys).forEach((key) => {
        formattedFilters.push({
          key: key + "_dateRange",
          label: props?.calendarFilterKeys[key],
          filter: <DateRangePicker
            dispatch={(dateObj) => handleDateChange(dateObj, key)}
            initialDispatch={currDateRange}
            ranges={values.ranges}
            setPopoverState={() => {
                setHideFilter(true)
                setTimeout(() => {
                    setHideFilter(false)
                }, 10)
            }}
          />,
          pinned: true
        })
      })
    }
    return formattedFilters;
  }

  const handleFiltersClearAll = useCallback(() => {
    setFiltersMap({
      ...filtersMap,
      [currentPageKey]:{
        sort: filtersMap[currentPageKey]?.sort || []
      }
    })
    setAppliedFilters([])
  }, [filtersMap, currentPageKey, setFiltersMap]);

  const resourceIDResolver = (data) => {
    return data.id;
  };

  const [allDataIds, setAllDataIds] = useState([])

  const {selectedResources: rawSelectedResources, allResourcesSelected, handleSelectionChange } =
    useIndexResourceState(fullDataIds!== undefined ? fullDataIds : data , {
      resourceIDResolver,
      // Deep link from elsewhere (e.g. an Insight CTA's ?policyIds=a,b) — pre-checks those rows
      // for the existing bulk-action bar instead of landing on an unfiltered, unselected table.
      // Only an initial value (useIndexResourceState's own state, not reactive to prop changes).
      selectedResources: props.initialSelectedResourceIds,
    });

  useEffect(() => {
    if(!window.location.pathname.includes("testing") && !props.selectAllAddsRowIds){
      return
    }
    if (!allResourcesSelected || (data && data.length >= total) || (fullDataIds && fullDataIds.length >= total) || (rawSelectedResources && rawSelectedResources.length >= total)) {
      setAllDataIds([])
      return
    }
    let [sortKey, sortOrder] = sortSelected.length === 0 ? ["", ""] : sortSelected[0].split(" ");
    let filters = props.headers.reduce((map, e) => { map[e.filterKey || e.value] = []; return map }, {})
    appliedFilters.forEach((filter) => {
      const value = filter.value;
      if (value && typeof value === 'object' && value.values !== undefined) {
        filters[filter.key] = props.supportsNegationFilter ? value : value.values;
      } else if (Array.isArray(value)) {
        filters[filter.key] = props.supportsNegationFilter ? { values: value, negated: false } : value;
      } else {
        filters[filter.key] = value;
      }
    });
    props.fetchData(sortKey, sortOrder === 'asc' ? -1 : 1, 0, 1000000, filters, filterOperators, queryValue).then((result) => {
      if (result?.value) {
        setAllDataIds(result.value.map(resourceIDResolver).filter(Boolean))
      }
    })
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [allResourcesSelected])

  const selectedResources = allResourcesSelected && allDataIds.length > 0 ? allDataIds : rawSelectedResources;

  useEffect(() => {
    if (!props.clearSelectionKey) return;
    handleSelectionChange("all", false);
    selectItems([]);
    setAllDataIds([]);
    TableStore.getState().setSelectedItems([]);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [props.clearSelectionKey]);

  const customSelectionChange = (selectionType,toggleType, selection) => {
    if(props?.treeView || props?.isMultipleItemsSelected === true){
      let tempItems = selection;
        if(typeof selectItems !== 'object'){
          tempItems = [selection]
        }
      if(selectionType !== "page"){
        let newItems = []
        if(toggleType){
          newItems = [...new Set([...selectedItems, ...tempItems])]
        }else{
          newItems = selectedItems.filter((x) => !tempItems.includes(x))
        }
        selectItems(newItems);
        TableStore.getState().setSelectedItems(newItems)
      }else{
        if(selection === false){
          selectItems([])
          TableStore.getState().setSelectedItems([])
        }else{
          if (data) {
            if (toggleType) {
              let allItemsSet = new Set()
              for (let row of data) {
                  if (row?.id instanceof Array) {
                    row?.id.forEach(item => allItemsSet.add(item));
                  } else if (props?.selectAllAddsRowIds && row?.id !== undefined) {
                    allItemsSet.add(row.id);
                  }
              }
              selectItems([...allItemsSet])
              TableStore.getState().setSelectedItems([...allItemsSet])
            } else {
              selectItems([])
              TableStore.getState().setSelectedItems([])
            }
          }
        }
      }
    }
    if(selectionType === "page"){
      handleSelectionChange("all",toggleType, selection)
    }else{
      handleSelectionChange(selectionType,toggleType, selection)
    }
    
  }

  const [popoverActive, setPopoverActive] = useState(-1);

  // sending all data in case of simple table because the select-all state is controlled from the data.
  // not doing this affects bulk select functionality.
  // let tmp = data && data.length <= pageLimit ? data :
  //   data.slice(page * pageLimit, Math.min((page + 1) * pageLimit, data.length))

  // Ensure all headings have unique id properties to avoid duplicate key warnings
  const processedHeadings = useMemo(() => {
    if (props?.headings) {
      return props.headings.map((heading, index) => ({
        ...heading,
        id: heading.id || heading.value || heading.text || `heading-${index}`
      }));
    }
    return [
      {
        id: "data",
        hidden: true,
        flush: true
      }
    ];
  }, [props?.headings]);

  const rowMarkup = useMemo(() => {
    return data.map(
      (data, index) => {
        // Ensure row key is never empty - use index as fallback
        const rowKey = data.id || `row-${index}`;
        return (
          <GithubRow
            key={rowKey}
            id={data.id}
            dataObj={data}
            index={index}
            getActions={props.getActions}
            getStatus={props.getStatus}
            selectedResources={selectedResources}
            headers={props.headers}
            isRowClickable={props.rowClickable}
            hasRowActions={props.hasRowActions || false}
            page={props.page || 0}
            getNextUrl={props?.getNextUrl}
            onRowClick={props.onRowClick}
            newRow={props?.useNewRow}
            headings={props?.headings}
            notHighlightOnselected={props.notHighlightOnselected}
            popoverActive={popoverActive}
            setPopoverActive={setPopoverActive}
            treeView={props?.treeView}
            preventRowClickOnActions={props?.preventRowClickOnActions || false}
          />
        );
      },
    );
  }, [data, selectedResources, props, popoverActive, setPopoverActive]);

  const onPageNext = () => {
    setPage((page) => (page + 1));
  }

  const onPagePrevious = () => {
    setPage((page) => (page - 1));
  }

  const handleTabChange = (x) => {
    props?.onSelect(x); 
    updateQueryParams("filters", tableFunc.getPrettifiedFilter([])) ;
    handleSelectedTab(x)
  }

  let tableHeightClass = props.increasedHeight ? "control-row" : (props.condensedHeight ? "condensed-row" : '') 
  let tableClass = props.useNewRow ? "new-table" : (props.selectable ? "removeHeaderColor" : "hideTableHead")
  // Grouped tables keep their selection in selectedItems; "Select all" across pages still means every row
  const bulkActionResources = (props.selectAllAddsRowIds && allResourcesSelected && allDataIds.length > 0)
    ? allDataIds
    : (selectedItems.length > 0 ? selectedItems : selectedResources)
  
  // Move setState out of render to avoid "Cannot update a component while rendering" warning
  useEffect(() => {
    if (typeof props.setSelectedResourcesForPrimaryAction === 'function') {
      props.setSelectedResourcesForPrimaryAction(bulkActionResources)
    }
  }, [bulkActionResources, props.setSelectedResourcesForPrimaryAction])


  const handleExportCsv = useCallback(async () => {
    let [sortKey, sortOrder] = sortSelected.length == 0 ? ["", ""] : sortSelected[0].split(" ");
    let filters = props.headers.reduce((map, e) => { map[e.filterKey || e.value] = []; return map }, {})
    appliedFilters.forEach((filter) => {
      const value = filter.value;
      if (value && typeof value === 'object' && value.values !== undefined) {
        filters[filter.key] = props.supportsNegationFilter ? value : value.values;
      } else if (Array.isArray(value)) {
        filters[filter.key] = props.supportsNegationFilter ? { values: value, negated: false } : value;
      } else {
        filters[filter.key] = value;
      }
    });

    // Pages that export on their own get the table's active sort, filters and query, in the same
    // shape fetchData receives them
    if (props.onExportCsv) return props.onExportCsv({ sortKey, sortOrder: sortOrder == 'asc' ? -1 : 1, filters, filterOperators, queryValue })
    const fileName = props.csvFileName || props.resourceName?.plural || "export"

    func.setToast(true, false, "Exporting CSV, please wait...")
    // Page through in bounded chunks rather than one huge request. Backends also cap rows per
    // request (50/200/500), so step by the size the first response actually came back with — the
    // same skip/limit stepping the table's own pagination uses.
    // Rows are de-duped by id and a page adding nothing new stops the loop, so a fetchData that
    // ignores skip can't duplicate rows or spin. Filters are cloned since some pages mutate them.
    const fetchChunk = (skip, limit) => props.fetchData(sortKey, sortOrder == 'asc' ? -1 : 1, skip, limit, structuredClone(filters), structuredClone(filterOperators), queryValue)
    const first = await fetchChunk(0, EXPORT_CHUNK_SIZE)
    const rows = [...(first?.value || data)]
    const chunkSize = rows.length
    const expected = first?.total ?? total
    if (chunkSize > 0 && chunkSize < expected) {
      const seen = new Set(rows.map(r => r.id))
      for (let skip = chunkSize; skip < expected; skip += chunkSize) {
        const fresh = ((await fetchChunk(skip, chunkSize))?.value || []).filter(r => r.id == null || !seen.has(r.id))
        if (fresh.length === 0) break
        fresh.forEach(r => seen.add(r.id))
        rows.push(...fresh)
      }
      // chunk fetches overwrite page state (loading, row caches) — restore the visible page
      fetchDataRef.current(queryValue)
    }
    func.exportTableAsCSV(props.headers, rows, fileName)
  }, [props.onExportCsv, props.headers, props.csvFileName, data, sortSelected, appliedFilters, total, queryValue, props.fetchData])

  return (
    <div className={tableClass} style={{display: "flex", flexDirection: "column", gap: "20px"}}>
      <LegacyCard>
        {props.tabs && <Tabs tabs={props.tabs} selected={props.selected} onSelect={(x) => handleTabChange(x)}></Tabs>}
        {props.tabs && props.tabs[props.selected].component ? props.tabs[props.selected].component :
          <div>
            <LegacyCard.Section flush>
              <span ref={filtersWrapRef}>
                <IndexFilters
                  sortOptions={props.sortOptions}
                  sortSelected={sortSelected}
                  queryValue={queryValue}
                  queryPlaceholder={`Search in ${transform.formatNumberWithCommas(total)} ${total === 1 ? props.resourceName.singular : props.resourceName.plural}`}
                  onQueryChange={handleFiltersQueryChange}
                  onQueryClear={handleFiltersQueryClear}
                  {...(props.hideQueryField ? { hideQueryField: props.hideQueryField } : {})}
                  onSort={setSortSelected}
                  cancelAction={{
                    onAction: () => {
                      handleFiltersQueryClear();
                    },
                    disabled: false,
                    loading: false,
                  }}
                  tabs={props.tableTabs ? props.tableTabs : []}
                  canCreateNewView={false}
                  filters={filters}
                  appliedFilters={appliedFilters}
                  onClearAll={handleFiltersClearAll}
                  mode={mode}
                  setMode={setMode}
                  loading={props.loading || false}
                  selected={props?.selected}
                  onSelect={(x) => handleTabChange(x)}
                  hideFilters={hideFilter}
                />
              </span>
              {props.searchBelow ? (
                <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockStart="3" paddingBlockEnd="3">
                  {props.searchBelow}
                </Box>
              ) : null}
              {exportPortalTarget && (props.searchAccessory || data.length > 0) && createPortal(
                <HorizontalStack gap="2" blockAlign="center">
                  {props.searchAccessory}
                  {data.length > 0 ? (
                    <Tooltip content="Export as CSV" dismissOnMouseOut>
                      <Button size="slim" icon={ImportMinor} onClick={handleExportCsv} accessibilityLabel="Export as CSV" />
                    </Tooltip>
                  ) : null}
                </HorizontalStack>,
                exportPortalTarget
              )}
              {props?.bannerComp?.selected === props?.selected ? props?.bannerComp?.comp : null}
              {props?.customFilterContent && mode === IndexFiltersMode.Filtering && props.customFilterContent}
              <div className={tableHeightClass} style={{ paddingTop: '8px' }}>
              {props.loading && props.loadingText ? (
                <SpinnerCentered text={props.loadingText}/>
              ) : (
              <IndexTable
                resourceName={props.resourceName}
                itemCount={data.length}
                selectedItemsCount={
                  allResourcesSelected ? 'All' : bulkActionResources.length
                }
                // condensed
                selectable={props.selectable || false}
                onSelectionChange={customSelectionChange}
                headings={processedHeadings}
                promotedBulkActions={props.selectable ? props.promotedBulkActions && withPermissions(props.promotedBulkActions(bulkActionResources)) : []}
                hasZebraStriping={props.hasZebraStriping || false}
                sortable={sortableColumns}
                sortColumnIndex={activeColumnSort.columnIndex}
                sortDirection={activeColumnSort.sortDirection}
                onSort={handleSort}
                lastColumnSticky={props?.lastColumnSticky || false}
                {...(props?.emptyStateMarkup ? {emptyState:props?.emptyStateMarkup} : {})}
              >
                {rowMarkup}
              </IndexTable>
              )}
            </div>
            </LegacyCard.Section>
            {(total !== 0 && !props?.hidePagination) && <LegacyCard.Section>
              <HorizontalGrid columns="1fr auto 1fr" gap="4" alignItems="center">
                <Box />
                <Pagination
                  label={
                    total == 0 ? 'No data found' :
                        <div data-testid="pagination-label">
                            {`Showing ${transform.formatNumberWithCommas(page * pageLimit + Math.min(1, total))}-${transform.formatNumberWithCommas(Math.min((page + 1) * pageLimit, total))} of ${transform.formatNumberWithCommas(total)}`}
                        </div>
                }
                  hasPrevious={page > 0}
                  previousKeys={[Key.LeftArrow]}
                  onPrevious={onPagePrevious}
                  hasNext={total > (page + 1) * pageLimit}
                  nextKeys={[Key.RightArrow]}
                  onNext={onPageNext}
                />
                {pageSizeOptions && pageSizeOptions.length > 0 ? (
                  <HorizontalStack align="end">
                    <Popover
                      active={pageSizePopoverActive}
                      onClose={() => setPageSizePopoverActive(false)}
                      preferredAlignment="right"
                      fullWidth
                      activator={
                        <Box width="120px">
                          <Button
                            disclosure="select"
                            fullWidth
                            onClick={() => setPageSizePopoverActive((active) => !active)}
                          >
                            {`Show ${pageLimit}`}
                          </Button>
                        </Box>
                      }
                    >
                      <ActionList
                        items={pageSizeOptions.map((size) => ({
                          content: String(size),
                          active: size === pageLimit,
                          onAction: () => handlePageLimitChange(size),
                        }))}
                      />
                    </Popover>
                  </HorizontalStack>
                ) : <Box />}
              </HorizontalGrid>
            </LegacyCard.Section>}
          </div>
        }

      </LegacyCard>
      {(props?.showFooter !== false) && <HorizontalStack gap="1" align="center">
        <Text>Stuck? feel free to</Text>
        <Link onClick={() => {
          window?.Intercom("show")
        }}>Contact us</Link>
        <Text>or</Text>
        <Link url="https://akto.io/api-security-demo" target="_blank">Book a call</Link>
      </HorizontalStack>}
    </div>
  );
}

export default GithubServerTable
