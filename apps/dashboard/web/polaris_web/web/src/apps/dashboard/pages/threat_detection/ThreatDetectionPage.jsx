import { useReducer, useState, useEffect, useCallback, useMemo, useRef } from "react";
import DateRangeFilter from "../../components/layouts/DateRangeFilter";
import PageWithMultipleCards from "../../components/layouts/PageWithMultipleCards";
import TitleWithInfo from "../../components/shared/TitleWithInfo";
import SusDataTable from "./components/SusDataTable";
import values from "@/util/values";
import { produce } from "immer"
import func from "@/util/func";
import SampleDetails from "./components/SampleDetails";
import threatDetectionRequests from "./api";
import tempFunc from "./dummyData";
import NormalSampleDetails from "./components/NormalSampleDetails";
import { HorizontalGrid, VerticalStack, HorizontalStack, Popover, Button, ActionList, Box, Icon, Modal, Text } from "@shopify/polaris";
import { FileMinor } from '@shopify/polaris-icons';
import TopThreatTypeChart from "./components/TopThreatTypeChart";
import api from "./api";
import threatDetectionFunc from "./transform";
import InfoCard from "../dashboard/new_components/InfoCard";
import SpinnerCentered from "../../components/progress/SpinnerCentered";
import BarGraph from "../../components/charts/BarGraph";
import SessionStore from "../../../main/SessionStore";
import { useNavigate, useSearchParams, useLocation } from "react-router-dom";
import { getDashboardCategory, isApiSecurityCategory, isDastCategory, isAgenticSecurityCategory, isEndpointSecurityCategory, mapLabel, getReportCategoryShortName, shortNameToCategory } from "../../../main/labelHelper";
import PersistStore from "../../../main/PersistStore";
import LineChart from "../../components/charts/LineChart";
import P95LatencyGraph from "../../components/charts/P95LatencyGraph";
import { LABELS } from "./constants";
import useThreatReportDownload from "../../hooks/useThreatReportDownload";
import WebhookIntegrationModal from "./components/WebhookIntegrationModal";
import { updateThreatFiltersStore } from "./utils/threatFilters";
import { applyThreatActivityTableFilter } from "./utils/threatDashboardUtils";
import { redactSampleDataByKeywords } from "./utils/redactSampleData";
import useEventExport from "./utils/useEventExport";
import { resolveComplianceClauseMap, extractBehaviour } from "./utils/formatUtils";
import LocalStore from "@/apps/main/LocalStorageStore";
import NewLayoutTooltip from "@/apps/dashboard/pages/observe/agentic/NewLayoutTooltip";
import { withPermissions } from "@/util/permissions";

// Opened in a fresh tab (e.g. "View All"), so apply ?category= before first render, same as ThreatReport.jsx.
const categoryOverride = shortNameToCategory[getReportCategoryShortName()]
if (categoryOverride) {
    PersistStore.getState().setDashboardCategory(categoryOverride)
}

const convertToGraphData = (severityMap) => {
    let dataArr = []
    Object.keys(severityMap).forEach((x) => {
        const color = func.getHexColorForSeverity(x)
        let text = func.toSentenceCase(x)
        const value =  severityMap[x]
        dataArr.push({
            text, value, color, filterKey: x
        })
    })
    return dataArr
}

const directionData = [
    {
        name: 'Request',
        data: [
            [1722556800000, 12], // Aug 1
            [1722816000000, 8],  // Aug 4
            [1723161600000, 15], // Aug 8
            [1723507200000, 11], // Aug 12
            [1723852800000, 18], // Aug 16
            [1724198400000, 7],  // Aug 20
            [1724544000000, 14], // Aug 24
            [1724889600000, 9],  // Aug 28
            [1725235200000, 16], // Sept 1
            [1725580800000, 13], // Sept 5
            [1725926400000, 6],  // Sept 9
            [1726272000000, 19], // Sept 13
            [1726617600000, 10], // Sept 17
            [1726963200000, 17], // Sept 21
            [1727308800000, 8],  // Sept 25
            [1727654400000, 15], // Sept 29
        ],
        color: '#6200EA'
    },
    {
        name: 'Response',
        data: [
            [1722556800000, 9],  // Aug 1
            [1722816000000, 14], // Aug 4
            [1723161600000, 7],  // Aug 8
            [1723507200000, 16], // Aug 12
            [1723852800000, 11], // Aug 16
            [1724198400000, 18], // Aug 20
            [1724544000000, 6],  // Aug 24
            [1724889600000, 13], // Aug 28
            [1725235200000, 8],  // Sept 1
            [1725580800000, 17], // Sept 5
            [1725926400000, 12], // Sept 9
            [1726272000000, 5],  // Sept 13
            [1726617600000, 15], // Sept 17
            [1726963200000, 9],  // Sept 21
            [1727308800000, 19], // Sept 25
            [1727654400000, 10], // Sept 29
        ],
        color: '#AF6CF6'
    }
]

const flaggedData = [
    {
        name: 'Safe',
        data: [
            [1722556800000, 53], // Aug 1
            [1722816000000, 76], // Aug 4
            [1723161600000, 56], // Aug 8
            [1723507200000, 51], // Aug 12
            [1723852800000, 57], // Aug 16
            [1724198400000, 75], // Aug 20
            [1724544000000, 50], // Aug 24
            [1724889600000, 76], // Aug 28
            [1725235200000, 72], // Sept 1
            [1725580800000, 70], // Sept 5
            [1725926400000, 74], // Sept 9
            [1726272000000, 32], // Sept 13
            [1726617600000, 85], // Sept 17
            [1726963200000, 88], // Sept 21
            [1727308800000, 81], // Sept 25
            [1727654400000, 95], // Sept 29
        ],
        color: '#AEE9D1'
    },
    {
        name: 'Flagged',
        data: [
            [1722556800000, 21], // Aug 1 (12+9 from directionData)
            [1722816000000, 22], // Aug 4 (8+14)
            [1723161600000, 22], // Aug 8 (15+7)
            [1723507200000, 27], // Aug 12 (11+16)
            [1723852800000, 29], // Aug 16 (18+11)
            [1724198400000, 25], // Aug 20 (7+18)
            [1724544000000, 20], // Aug 24 (14+6)
            [1724889600000, 22], // Aug 28 (9+13)
            [1725235200000, 24], // Sept 1 (16+8)
            [1725580800000, 30], // Sept 5 (13+17)
            [1725926400000, 18], // Sept 9 (6+12)
            [1726272000000, 24], // Sept 13 (19+5)
            [1726617600000, 25], // Sept 17 (10+15)
            [1726963200000, 26], // Sept 21 (17+9)
            [1727308800000, 27], // Sept 25 (8+19)
            [1727654400000, 25], // Sept 29 (15+10)
        ],
        color: '#E45357'
    }
]

const ChartComponent = ({ categoryCount, severityCountMap, categoryLoading, severityLoading, onThreatTypeClick, onSeverityClick }) => {
    return (
      <VerticalStack gap={4} columns={2}>
        <HorizontalGrid gap={4} columns={2}>
          <TopThreatTypeChart
            key={"top-threat-types"}
            data={categoryCount}
            loading={categoryLoading}
            onBarClick={onThreatTypeClick}
          />
          <InfoCard
                title={`${mapLabel("Threat", getDashboardCategory())} by severity`}
                titleToolTip={`Number of ${mapLabel("APIs", getDashboardCategory())} per each category`}
                component={severityLoading ? <SpinnerCentered height="280px" /> :
                    <BarGraph
                        data={severityCountMap}
                        areaFillHex="true"
                        height={"280px"}
                        defaultChartOptions={{
                            "legend": {
                                enabled: false
                            },
                        }}
                        showYAxis={true}
                        yAxisTitle={`Number of ${mapLabel("APIs", getDashboardCategory())}`}
                        showGridLines={true}
                        barWidth={100 - (severityCountMap.length * 6)}
                        barGap={12}
                        onBarClick={onSeverityClick}
                    />
                }
            />
        </HorizontalGrid>
        {
            func.isDemoAccount() && !(isApiSecurityCategory() || isDastCategory()) ? <HorizontalGrid gap={4} columns={2}>
                <InfoCard
                    title={`${mapLabel("Threat", getDashboardCategory())}`}
                    titleToolTip={`Number of ${mapLabel("Threat", getDashboardCategory())} messages found in requests vs responses over time`}
                    component={
                        <LineChart
                            data={directionData}
                            exportingDisabled={true}
                            height={280}
                            yAxisTitle={`Number of messages`}
                            type="line"
                            text={true}
                            showGridLines={true}
                        />
                    }
                />
                <InfoCard
                    title={`Flagged/Safe messages`}
                    titleToolTip={`Number of messages flagged as ${mapLabel("Threat", getDashboardCategory())} vs those marked safe over time`}
                    component={
                        <LineChart
                            data={flaggedData}
                            exportingDisabled={true}
                            height={280}
                            yAxisTitle={`Number of messages`}
                            type="line"
                            text={true}
                            showGridLines={true}
                        />
                    }
                />
            </HorizontalGrid> : <></>
        }
      </VerticalStack>
    );
  };

// Initial state for event-related data (constant, defined outside component)
const initialEventState = {
    currentRefId: '',
    rowDataList: [],
    moreInfoData: {},
    currentEventId: '',
    currentEventStatus: '',
    currentJiraTicketUrl: '',
    currentHumanResponse: ''
};

function ThreatDetectionPage() {
    const navigate = useNavigate();
    const location = useLocation();
    const [searchParams] = useSearchParams();
    
    // Consolidate query parameters into a single object
    const queryParams = useMemo(() => {
        const eventStatusFromQuery = searchParams.get("eventStatus");
        // Legacy 'filters' is a status only when it's a bare token, not "key__value".
        const legacyFilters = searchParams.get("filters");
        const legacyStatus = legacyFilters && !legacyFilters.includes("__") ? legacyFilters.replace(/#/g, "").toUpperCase() : "";
        const statusValue = eventStatusFromQuery || legacyStatus;
        return {
            refId: searchParams.get("refId"),
            eventType: searchParams.get("eventType"),
            actor: searchParams.get("actor"),
            filterId: searchParams.get("filterId"),
            status: statusValue,
            severity: searchParams.get("severity") || '',
            url: searchParams.get("url") || '',
            method: searchParams.get("method") || '',
            ruleViolated: searchParams.get("ruleViolated") || '-',
            hasQueryEvent: Boolean(
                searchParams.get("refId") &&
                searchParams.get("eventType") &&
                searchParams.get("filterId")
            )
        };
    }, [searchParams]);
    
    const [eventState, setEventState] = useState(initialEventState);
    const [triggerTableRefresh, setTriggerTableRefresh] = useState(0)

    const applyChartTableFilter = useCallback((filterKey, filterValue, label) => {
        if (!filterValue) return;
        const result = applyThreatActivityTableFilter(filterKey, filterValue);
        if (!result) return;
        const params = new URLSearchParams(location.search);
        if (result.filterStr) {
            params.set("filters", result.filterStr);
        } else {
            params.delete("filters");
        }
        navigate({ pathname: location.pathname, search: params.toString(), hash: location.hash }, { replace: true });
        func.setToast(true, false, `Table filtered by "${label || result.resolvedValue}" — scroll down to view results`);
        // Remount after navigate updates location so GithubServerTable reads the new filters= param
        setTimeout(() => setTriggerTableRefresh(prev => prev + 1), 0);
    }, [navigate, location.pathname, location.search, location.hash]);

    const handleThreatTypeClick = useCallback((_name, custom) => {
        applyChartTableFilter('latestAttack', custom?.filterKey, _name);
    }, [applyChartTableFilter]);

    const handleSeverityClick = useCallback((_name, custom) => {
        applyChartTableFilter('severity', custom?.filterKey, _name);
    }, [applyChartTableFilter]);

    const initialVal = useMemo(() => {
        // Support navigation from dashboard with period passed via location state
        const period = location.state?.period;
        if (period?.since != null && period?.until != null) {
            return {
                alias: 'custom',
                title: 'Custom',
                period: {
                    since: period.since instanceof Date ? period.since : new Date(period.since),
                    until: period.until instanceof Date ? period.until : new Date(period.until)
                }
            };
        }
        // Support range alias preset (e.g. ?range=last7days)
        const rangeAlias = searchParams.get('range');
        if (rangeAlias) {
            const preset = values.ranges.find((r) => r.alias === rangeAlias);
            if (preset) return preset;
        }
        // Support startTimestamp/endTimestamp params
        const startTs = searchParams.get('startTimestamp');
        const endTs = searchParams.get('endTimestamp');
        if (startTs && endTs) {
            const since = new Date(parseInt(startTs, 10) * 1000);
            const until = new Date(parseInt(endTs, 10) * 1000);
            if (!Number.isNaN(since.getTime()) && !Number.isNaN(until.getTime())) {
                return { alias: 'custom', title: 'Custom', period: { since, until } };
            }
        }
        // Support since/until params with formatted title
        const sinceParam = searchParams.get('since');
        const untilParam = searchParams.get('until');
        if (sinceParam != null && untilParam != null) {
            const sinceTs = parseInt(sinceParam, 10);
            const untilTs = parseInt(untilParam, 10);
            if (!Number.isNaN(sinceTs) && !Number.isNaN(untilTs)) {
                const sinceDate = new Date(sinceTs * 1000);
                const untilDate = new Date(untilTs * 1000);
                const title = sinceDate.toLocaleDateString('en-US', { month: 'short', day: '2-digit', year: 'numeric' }) + " - " + untilDate.toLocaleDateString('en-US', { month: 'short', day: '2-digit', year: 'numeric' });
                return { alias: 'custom', title, period: { since: sinceDate, until: untilDate } };
            }
        }
        const specialAccounts = [1776384040, 1776625569, 1776626846];
        if (specialAccounts.includes(Number(window.ACTIVE_ACCOUNT))) return values.ranges[4];
        return func.getDefaultDateRange(values.ranges[2]);
    }, [location.state, searchParams]);
    const [currDateRange, dispatchCurrDateRange] = useReducer(produce((draft, action) => func.dateRangeReducer(draft, action)), initialVal);

    useEffect(() => {
        const startTs = searchParams.get('startTimestamp');
        const endTs = searchParams.get('endTimestamp');
        if (startTs && endTs) {
            const since = new Date(parseInt(startTs, 10) * 1000);
            const until = new Date(parseInt(endTs, 10) * 1000);
            if (!Number.isNaN(since.getTime()) && !Number.isNaN(until.getTime())) {
                dispatchCurrDateRange({ type: 'update', period: { since, until }, title: 'Custom', alias: 'custom' });
            }
        }
    }, [searchParams]);
    const [showDetails, setShowDetails] = useState(false);
    const applyPayloadSearchRef = useRef(() => {});
    const applyExportRef = useRef(null);
    const { startExport, cancelExport, exporting, exportLabel } = useEventExport();
    const [sampleData, setSampleData] = useState([])
    const [showNewTab, setShowNewTab] = useState(false)
    const [categoryCount, setCategoryCount] = useState([]);
    const [severityCountMap, setSeverityCountMap] = useState([]);
    const [categoryLoading, setCategoryLoading] = useState(true);
    const [severityLoading, setSeverityLoading] = useState(true);
    const [moreActions, setMoreActions] = useState(false);
    const [webhookIntegrationModalOpen, setWebhookIntegrationModalOpen] = useState(false);
    const [webhookIntegrationData, setWebhookIntegrationData] = useState(null);
    const [latencyData, setLatencyData] = useState(null);
    const [detailsLoading, setDetailsLoading] = useState(false);
    const pollingIntervalRef = useRef(null);
    const [pendingRowContext, setPendingRowContext] = useState(null);
    const [revealedRefId, setRevealedRefId] = useState(null);
    const [revealing, setRevealing] = useState(false);
    // Content access is audited only for Argus and Atlas, not API Security.
    const revealRequired = isEndpointSecurityCategory() || isAgenticSecurityCategory();

    const threatFiltersMap = SessionStore((state) => state.threatFiltersMap);
    const showNewLayoutToggle = isEndpointSecurityCategory() || isAgenticSecurityCategory();
    const newLayout = LocalStore((state) => state.guardrailViolationsNewLayout);
    const setGuardrailViolationsNewLayout = LocalStore((state) => state.setGuardrailViolationsNewLayout);

    // Captured once at mount so a later URL cleanup (clearEventState) can't flip this.
    const hadDashboardFilterLinkRef = useRef(Boolean(searchParams.get("filters") || searchParams.get("eventStatus") || searchParams.get("tool")));
    useEffect(() => {
        if (showNewLayoutToggle && newLayout && !hadDashboardFilterLinkRef.current) {
            const traceId = searchParams.get("traceId");
            navigate(traceId ? `/dashboard/guardrails/violations?${new URLSearchParams({ traceId })}` : "/dashboard/guardrails/violations", { replace: true });
        }
    }, [navigate, showNewLayoutToggle, newLayout, searchParams]);

    const handleLayoutToggle = useCallback(() => {
        setGuardrailViolationsNewLayout(true);
        navigate("/dashboard/guardrails/violations");
    }, [navigate, setGuardrailViolationsNewLayout]);

    useEffect(() => {
        let cancelled = false;
        (async () => {
            try {
                const resp = await api.fetchFilterYamlTemplate();
                const templates = Array.isArray(resp?.templates) ? resp.templates : [];
                if (!cancelled && templates.length > 0) {
                    updateThreatFiltersStore(templates);
                }
            } catch (e) {
                if (!cancelled) console.error(`Failed to load threat filter templates: ${e?.message}`);
            }
        })();
        return () => { cancelled = true; };
    }, []);

    const startTimestamp = parseInt(currDateRange.period.since.getTime()/1000)
    const endTimestamp = parseInt(currDateRange.period.until.getTime()/1000)

    const { downloadThreatReport } = useThreatReportDownload({
        startTimestamp,
        endTimestamp,
        onComplete: () => setMoreActions(false)
    })
    const clearEventState = useCallback(() => {
        setShowNewTab(false);
        setEventState(initialEventState);
        setPendingRowContext(null);
        setDetailsLoading(false);

        const params = new URLSearchParams(searchParams.toString());
        const keysToRemove = ['refId', 'eventType', 'actor', 'filterId', 'eventStatus'];
        let hasChanges = false;
        keysToRemove.forEach((key) => {
            if (params.has(key)) {
                params.delete(key);
                hasChanges = true;
            }
        });
        if (hasChanges) {
            const newSearch = params.toString();
            navigate(newSearch ? `${location.pathname}?${newSearch}` : location.pathname, { replace: true });
        }
    }, [location.pathname, navigate, searchParams]);

    const handleDetailsVisibility = useCallback((visible) => {
        setShowDetails(visible);
        if (!visible) {
            setRevealedRefId(null);
            clearEventState();
        }
    }, [clearEventState]);

    const rowClicked = (data) => {
        if (!data?.refId) {
            clearEventState();
            const tempData = tempFunc.getSampleDataOfUrl(data.url);
            const sameRow = func.deepComparison(tempData, sampleData);
            if (!sameRow) {
                let redactedSample = tempData ;
                try {
                    redactedSample = redactSampleDataByKeywords(tempData);
                } catch {
                }
                setSampleData([{ "message": JSON.stringify(redactedSample), "highlightPaths": [] }]);
                setShowDetails(true);
            } else {
                setShowDetails(!showDetails);
            }
            return;
        }

        setPendingRowContext({
            refId: data.refId,
            url: data.url,
            method: data.method,
            apiCollectionId: data.apiCollectionId,
            templateId: data.filterId,
            status: data.status || '',
            eventId: data.id || '',
            // A grouped activity's events, shown as its attempts.
            groupEventIds: data.groupCount > 1 ? (data.groupEventIds || []) : [],
            jiraTicketUrl: data.jiraTicketUrl || '',
            severity: data.severity || '',
            sessionId: data.sessionId || '',
            ruleViolated: data.ruleViolated || '-',
            complianceMapData: data.complianceMapData || {},
            metadata: data.metadata || '',
            behaviourRaw: data.behaviourRaw || extractBehaviour(data.metadata) || '',
            host: data.host || '',
            remediation: data.remediation || '',
            humanResponse: data.humanResponse || '',
            evidenceLineFull: data.evidenceLineFull || '',
            traceId: data.traceId || '',
        });

        setShowDetails(true);
        setShowNewTab(true);
        setDetailsLoading(true);
        setEventState({
            currentRefId: data.refId,
            rowDataList: [],
            moreInfoData: {
                url: data.url || '',
                method: data.method || '',
                apiCollectionId: data.apiCollectionId,
                templateId: data.filterId,
                severity: data.severity || '',
                sessionId: data.sessionId || '',
                traceId: data.traceId || '',
                ruleViolated: data.ruleViolated || '-',
                complianceMap: data.complianceMapData || {},
                metadata: data.metadata || '',
                behaviour: data.behaviourRaw || extractBehaviour(data.metadata) || '',
                refId: data.refId || '',
                host: data.host || '',
                remediation: data.remediation || '',
                evidenceLine: data.evidenceLineFull || ''
            },
            currentEventId: data.id || '',
            currentEventStatus: data.status || '',
            currentJiraTicketUrl: data.jiraTicketUrl || '',
            currentHumanResponse: data.humanResponse || ''
        });
        if (data.nextUrl) {
            navigate(data.nextUrl, { replace: eventState.currentRefId === data.refId });
        }
    }

    const handleStatusUpdate = (newStatus) => {
        setEventState(prev => ({ ...prev, currentEventStatus: newStatus }))
        // Force table refresh by incrementing the trigger
        setTriggerTableRefresh(prev => prev + 1)
    }

      // Cleanup polling interval on unmount
      useEffect(() => {
        return () => {
          if (pollingIntervalRef.current) {
            clearInterval(pollingIntervalRef.current);
            pollingIntervalRef.current = null;
          }
        };
      }, []);

      useEffect(() => {
        const fetchThreatCategoryCount = async () => {
            setCategoryLoading(true);
            try {
                const res = await api.fetchThreatCategoryCount(startTimestamp, endTimestamp);
                const finalObj = threatDetectionFunc.getGraphsData(res);
                // categoryCountRes groups by policy name (category), not the generic rule-type
                // subCategory (e.g. "UserDefinedLLMRule" shared by many distinct policies) — same
                // source ThreatApiPage.jsx already uses for this same chart.
                setCategoryCount(finalObj.categoryCountRes);
            } finally {
                setCategoryLoading(false);
            }
          };

          const fetchCountBySeverity = async () => {
            let severityMap = {
                CRITICAL: 0,
                HIGH: 0,
                MEDIUM: 0,
                LOW: 0,
            }
            setSeverityLoading(true);
            try {
                const res = await api.fetchCountBySeverity(startTimestamp, endTimestamp);
                res.categoryCounts.forEach(({ subCategory, count }) => {
                    severityMap[subCategory] = count;
                });
                setSeverityCountMap(convertToGraphData(severityMap));
            } finally {
                setSeverityLoading(false);
            }
        };

        const DEMO_ACCOUNT_ID = 1669322524;
        const activeAccount = Number(window.ACTIVE_ACCOUNT);
        const isAktoUser = window.USER_NAME?.includes('@akto.io');

        const fetchLatencyData = async () => {
            if (!isAktoUser) return;

            if (activeAccount === DEMO_ACCOUNT_ID) {
                const latencyValues = [
                    { incoming: 12.5, output: 8.2,  total: 21.4 },
                    { incoming: 15.3, output: 9.8,  total: 25.7 },
                    { incoming: 11.7, output: 7.4,  total: 20.3 },
                    { incoming: 10.3, output: 16.1, total: 27.9 },
                    { incoming: 13.8, output: 8.6,  total: 23.1 },
                    { incoming: 14.6, output: 9.9,  total: 25.5 },
                    { incoming: 12.2, output: 7.5,  total: 20.8 },
                    { incoming: 10.6, output: 15.6, total: 26.2 },
                    { incoming: 16.4, output: 11.8, total: 29.2 },
                    { incoming: 13.1, output: 9.3,  total: 23.7 },
                    { incoming: 11.9, output: 14.2, total: 27.1 },
                    { incoming: 15.7, output: 8.9,  total: 25.8 },
                    { incoming: 12.8, output: 10.4, total: 24.3 },
                    { incoming: 14.2, output: 12.1, total: 27.6 },
                    { incoming: 11.4, output: 13.7, total: 26.4 },
                    { incoming: 16.1, output: 9.5,  total: 27.2 },
                    { incoming: 13.5, output: 11.2, total: 25.8 },
                    { incoming: 15.8, output: 9.6,  total: 26.7 },
                    { incoming: 12.1, output: 14.8, total: 28.1 },
                    { incoming: 14.9, output: 8.7,  total: 24.9 },
                ];
                const now = Date.now();
                const data = [];
                for (let i = 0; i < 21; i++) {
                    const latency = latencyValues[i % latencyValues.length];
                    data.push({
                        timestamp: Math.floor((now - i * 3 * 24 * 60 * 60 * 1000) / 1000),
                        incomingRequestP95: latency.incoming,
                        outputResultP95: latency.output,
                        totalP95: latency.total,
                    });
                }
                setLatencyData(data.sort((a, b) => a.timestamp - b.timestamp));
                return;
            }

            try {
                const res = await api.fetchGuardrailLatency(startTimestamp, endTimestamp);
                const metrics = res?.result?.metrics || [];

                const byTimestamp = {};
                metrics.forEach(m => {
                    if (!byTimestamp[m.timestamp]) byTimestamp[m.timestamp] = {};
                    if (m.metricId === 'GUARDRAIL_REQUEST_LATENCY')  byTimestamp[m.timestamp].incomingRequestP95 = m.value;
                    if (m.metricId === 'GUARDRAIL_RESPONSE_LATENCY') byTimestamp[m.timestamp].outputResultP95    = m.value;
                });

                const raw = Object.entries(byTimestamp)
                    .map(([ts, vals]) => {
                        const req = vals.incomingRequestP95 || 0;
                        const res = vals.outputResultP95    || 0;
                        return { timestamp: parseInt(ts), incomingRequestP95: req, outputResultP95: res, totalP95: req + res };
                    })
                    .sort((a, b) => a.timestamp - b.timestamp);

                const MAX_POINTS = 100;
                let latency;
                if (raw.length <= MAX_POINTS) {
                    latency = raw;
                } else {
                    const bucketSize = Math.ceil(raw.length / MAX_POINTS);
                    latency = [];
                    for (let i = 0; i < raw.length; i += bucketSize) {
                        const bucket = raw.slice(i, i + bucketSize);
                        // Downsample long ranges by averaging the per-minute averages in each bucket.
                        const avgOf = field => bucket.reduce((sum, x) => sum + x[field], 0) / bucket.length;
                        latency.push({
                            timestamp: bucket[Math.floor(bucket.length / 2)].timestamp,
                            incomingRequestP95: avgOf('incomingRequestP95'),
                            outputResultP95:    avgOf('outputResultP95'),
                            totalP95:           avgOf('totalP95'),
                        });
                    }
                }
                setLatencyData(latency);
            } catch (error) {
                console.error('Error fetching latency data:', error);
                setLatencyData([]);
            }
        };

        fetchThreatCategoryCount();
        fetchCountBySeverity();
        fetchLatencyData();
      }, [startTimestamp, endTimestamp]);

      // Fetch event data when required query params are in URL
      const fetchEventDetails = useCallback(async (isMountedRef) => {
        if (!queryParams.hasQueryEvent) {
            return;
        }

        // Always show loading state when fetching new event
        setShowDetails(true);
        setShowNewTab(true);
        setDetailsLoading(true);
        
        // Get row context from pendingRowContext if it matches, otherwise use queryParams
        const rowContext = pendingRowContext && pendingRowContext.refId === queryParams.refId ? pendingRowContext : null;
        
        try {
          const payloadResponse = await threatDetectionRequests.fetchMaliciousRequest(
            queryParams.refId,
            queryParams.eventType,
            queryParams?.actor || "",
            queryParams.filterId,
            rowContext?.groupEventIds || []
          );

          if (!isMountedRef.current) {
              return;
          }
          const rawPayloads = payloadResponse?.maliciousPayloadsResponses || [];
          const maliciousPayloads = rawPayloads.map((p) => ({
            ...p,
            orig: redactSampleDataByKeywords(p.orig),
          }));

          setEventState({
            currentRefId: queryParams.refId,
            rowDataList: maliciousPayloads,
            moreInfoData: {
              url: rowContext?.url || queryParams.url || '',
              method: rowContext?.method || queryParams.method || '',
              apiCollectionId: rowContext?.apiCollectionId,
              templateId: queryParams.filterId,
              // Prefer the row's severity (set by rowClicked or passed via ?severity= URL param),
              // so deep-linked opens show the actual event severity, not the template default.
              severity: rowContext?.severity || queryParams.severity || '',
              sessionId: rowContext?.sessionId || '',
              traceId: rowContext?.traceId || '',
              ruleViolated: rowContext?.ruleViolated || queryParams.ruleViolated || '-',
              metadata: rowContext?.metadata || '',
              behaviour: rowContext?.behaviourRaw || extractBehaviour(rowContext?.metadata) || '',
              refId: queryParams.refId || '',
              host: rowContext?.host || '',
              remediation: rowContext?.remediation || '',
              evidenceLine: rowContext?.evidenceLineFull || '',
              complianceMap: rowContext?.complianceMapData || (() => {
                if (!queryParams.filterId) return {};
                const { threatFiltersMap, guardrailComplianceMap } = SessionStore.getState();
                const isGuardrail = isAgenticSecurityCategory() || isEndpointSecurityCategory();
                const event = { filterId: queryParams.filterId };
                if (queryParams.ruleViolated && queryParams.ruleViolated !== '-') {
                  event.metadata = JSON.stringify({ rule_violated: queryParams.ruleViolated });
                }
                return resolveComplianceClauseMap(event, isGuardrail, threatFiltersMap, guardrailComplianceMap);
              })()
            },
            currentEventId: rowContext?.eventId || '',
            currentEventStatus: queryParams.status || rowContext?.status || '',
            currentJiraTicketUrl: rowContext?.jiraTicketUrl || '',
            currentHumanResponse: rowContext?.humanResponse || ''
          });
        } catch (error) {
          console.error('Error fetching event:', error);
          if (isMountedRef.current) {
              func.setToast(true, true, 'Failed to load event. Please try again.');
              handleDetailsVisibility(false);
          }
        } finally {
          if (isMountedRef.current) {
              setDetailsLoading(false);
          }
        }
      }, [
        queryParams,
        pendingRowContext,
        handleDetailsVisibility
      ]);

      useEffect(() => {
        // Check both queryParams and location.search to handle timing issues
        const urlParams = new URLSearchParams(location.search);
        const hasParams = Boolean(
          urlParams.get("refId") && 
          urlParams.get("eventType") && 
          urlParams.get("filterId")
        );
        
        if (!hasParams || !queryParams.hasQueryEvent || (revealRequired && revealedRefId !== queryParams.refId)) {
            return;
        }
        
        const isMountedRef = { current: true };
        fetchEventDetails(isMountedRef);
        return () => {
            isMountedRef.current = false;
        };
      }, [queryParams.hasQueryEvent, queryParams.refId, fetchEventDetails, location.search, revealedRefId, revealRequired]);

      const revealPending = revealRequired && queryParams.hasQueryEvent && revealedRefId !== queryParams.refId;

      const confirmReveal = async () => {
        if (revealing) return;
        setRevealing(true);
        try {
            await threatDetectionRequests.auditContentView(queryParams.refId, pendingRowContext?.eventId);
            setRevealedRefId(queryParams.refId);
        } catch (e) {
            func.setToast(true, true, 'Could not record this access in audit data. Please try again.');
        } finally {
            setRevealing(false);
        }
      };

    // Normal mode - show table, charts, and sidebar
    const components = [
        <ChartComponent
            categoryCount={categoryCount}
            severityCountMap={severityCountMap}
            categoryLoading={categoryLoading}
            severityLoading={severityLoading}
            onThreatTypeClick={handleThreatTypeClick}
            onSeverityClick={handleSeverityClick}
        />,
        ...((isEndpointSecurityCategory() || isAgenticSecurityCategory()) && window.USER_NAME?.includes('@akto.io') ? [
            <P95LatencyGraph
                key="threat-detection-latency"
                title={`${mapLabel("Threat", getDashboardCategory())} Detection Latency`}
                subtitle={`95th percentile latency metrics for ${mapLabel("Threat", getDashboardCategory())}-detection`}
                dataType="threat-security"
                startTimestamp={startTimestamp}
                endTimestamp={endTimestamp}
                latencyData={latencyData}
            />
        ] : []),
        <SusDataTable
            currDateRange={currDateRange}
            rowClicked={rowClicked}
            triggerRefresh={() => setTriggerTableRefresh(prev => prev + 1)}
            refreshNonce={triggerTableRefresh}
            initialTab={queryParams.status ? queryParams.status.toLowerCase() : undefined}
            label={LABELS.THREAT}
            onRegisterPayloadSearch={(fn) => { applyPayloadSearchRef.current = fn; }}
            onRegisterExport={(fn) => { applyExportRef.current = fn; }}
        />,
        !showNewTab ? <NormalSampleDetails
            title={"Attacker payload"}
            showDetails={showDetails}
            setShowDetails={handleDetailsVisibility}
            sampleData={sampleData}
            key={"sus-sample-details"}
        /> :  <SampleDetails
                title={"Attacker payload"}
                showDetails={showDetails && !revealPending}
                setShowDetails={handleDetailsVisibility}
                data={eventState.rowDataList}
                key={`sus-sample-details-${eventState.currentRefId || 'default'}`}
                moreInfoData={eventState.moreInfoData}
                threatFiltersMap={threatFiltersMap}
                eventId={eventState.currentEventId}
                eventStatus={eventState.currentEventStatus}
                onStatusUpdate={handleStatusUpdate}
                jiraTicketUrl={eventState.currentJiraTicketUrl}
                humanResponse={eventState.currentHumanResponse}
                loading={detailsLoading}
                onAddAsSearchFilter={(text, side, line) => applyPayloadSearchRef.current?.(text, side, line)}
            />,
        <Modal
            key="reveal-content"
            open={revealPending}
            onClose={() => { if (!revealing) handleDetailsVisibility(false); }}
            title="Show Guardrail Activity?"
            primaryAction={{ content: "Show content", onAction: confirmReveal, loading: revealing }}
            secondaryActions={[{ content: "Cancel", onAction: () => handleDetailsVisibility(false), disabled: revealing }]}
        >
            <Modal.Section>
                <Text variant="bodyMd">
                    Guardrail Activity can contain sensitive data. Your email, IP address and the time of
                    this access will be recorded in audit data.
                </Text>
            </Modal.Section>
        </Modal>
    ]

    // Both reuse the exact filters/tab/search currently applied on the table (registered by
    // SusDataTable via onRegisterExport), instead of dumping every event regardless of filters.
    const exportActivity = (format) => {
        setMoreActions(false);
        try {
            const request = applyExportRef.current?.();
            if (!request) throw new Error("Wait for the activity table to load before exporting.");
            startExport(format, request.fetchPage, `malicious_events_${request.tab || 'active'}`);
        } catch (error) {
            func.setToast(true, true, error.message);
        }
    };

    const exportToAdx = async () => {
        if (pollingIntervalRef.current) {
            clearInterval(pollingIntervalRef.current);
            pollingIntervalRef.current = null;
        }
        try {
            const resp = await api.exportThreatActivityToAdx(startTimestamp, endTimestamp);
            func.setToast(true, false, resp.exportMessage || "Export under processing");
            pollingIntervalRef.current = setInterval(async () => {
                try {
                    const statusResp = await api.getAdxExportStatus();
                    if (statusResp.exportMessage === "No export in progress.") {
                        if (pollingIntervalRef.current) {
                            clearInterval(pollingIntervalRef.current);
                            pollingIntervalRef.current = null;
                        }
                        return;
                    }
                    const message = statusResp.exportMessage || "";
                    const isProcessing = message.includes("Export under processing");
                    if (isProcessing) return;
                    if (pollingIntervalRef.current) {
                        clearInterval(pollingIntervalRef.current);
                        pollingIntervalRef.current = null;
                    }
                    if (statusResp.exportSuccess) {
                        func.setToast(true, false, message || "Exported successfully");
                    } else {
                        func.setToast(true, true, message || "Failed to export threat activity to ADX");
                    }
                } catch (error) {
                    if (pollingIntervalRef.current) {
                        clearInterval(pollingIntervalRef.current);
                        pollingIntervalRef.current = null;
                    }
                    func.setToast(true, true, "Error checking export status: " + (error.message || "Unknown error"));
                }
            }, 2000);
        } catch (error) {
            func.setToast(true, true, "Error exporting to ADX: " + (error.message || "Unknown error"));
        }
        setMoreActions(false);
    };

    const secondaryActionsComp = (
        <HorizontalStack gap={2}>
            {exporting && <Button onClick={cancelExport}>Cancel export</Button>}
            <Popover
                active={moreActions}
                activator={(
                    <Button onClick={() => setMoreActions(!moreActions)} disclosure removeUnderline loading={exporting}>
                        {exportLabel}
                    </Button>
                )}
                autofocusTarget="first-node"
                onClose={() => { setMoreActions(false) }}
            >
                <Popover.Pane fixed>
                    <ActionList
                        actionRole="menuitem"
                        sections={
                            withPermissions([
                                {
                                    title: 'Export',
                                    items: [
                                        {
                                            content: 'Download Threat Report',
                                            onAction: () => downloadThreatReport(),
                                            requires: 'api/generateThreatReport',
                                            prefix: <Box><Icon source={FileMinor} /></Box>
                                        },
                                        {
                                            content: 'Export as JSON',
                                            onAction: () => exportActivity('json'),
                                            disabled: exporting,
                                            prefix: <Box><Icon source={FileMinor} /></Box>
                                        },
                                        {
                                            content: 'Export as CSV',
                                            onAction: () => exportActivity('csv'),
                                            disabled: exporting,
                                            prefix: <Box><Icon source={FileMinor} /></Box>
                                        },
                                        {
                                            content: 'Export to ADX(Azure Data Explorer)',
                                            onAction: exportToAdx,
                                            requires: ['api/exportGuardrailActivityToAdx', 'api/getAdxExportStatus'],
                                            prefix: <Box><Icon source={FileMinor} /></Box>
                                        },
                                        {
                                            content: 'Export via webhook integration',
                                            onAction: async () => {
                                                setMoreActions(false);
                                                try {
                                                    const resp = await api.fetchThreatActivityWebhookIntegration();
                                                    const integ = resp?.webhookIntegration;
                                                    if (integ) {
                                                        const headers = integ.customHeaders && typeof integ.customHeaders === 'object'
                                                            ? Object.entries(integ.customHeaders).map(([key, value]) => ({ key, value: value || '' }))
                                                            : [{ key: '', value: '' }];
                                                        setWebhookIntegrationData({
                                                            url: integ.url || '',
                                                            customHeaders: headers.length > 0 ? headers : [{ key: '', value: '' }],
                                                            useGzip: Boolean(integ.useGzip),
                                                            lastSyncTime: integ.lastSyncTime || 0
                                                        });
                                                    } else {
                                                        setWebhookIntegrationData(null);
                                                    }
                                                } catch (_) {
                                                    setWebhookIntegrationData(null);
                                                }
                                                setWebhookIntegrationModalOpen(true);
                                            },
                                            requires: ['api/fetchThreatActivityWebhookIntegration', 'api/addThreatActivityWebhookIntegration'],
                                            prefix: <Box><Icon source={FileMinor} /></Box>
                                        },
                                        {
                                            content: 'Configure Successful Exploits',
                                            onAction: () => navigate('/dashboard/protection/configure-exploits'),
                                            prefix: <Box><Icon source={FileMinor} /></Box>
                                        },
                                        {
                                            content: 'Configure Ignored Events',
                                            onAction: () => navigate('/dashboard/protection/configure-ignored-events'),
                                            prefix: <Box><Icon source={FileMinor} /></Box>
                                        }
                                    ]
                                },
                            ])
                        }
                    />
                </Popover.Pane>
            </Popover>
        </HorizontalStack>
    )
    return (
        <>
            <WebhookIntegrationModal
                open={webhookIntegrationModalOpen}
                onClose={() => setWebhookIntegrationModalOpen(false)}
                initialEndpoint={webhookIntegrationData?.url ?? ''}
                initialHeaders={webhookIntegrationData?.customHeaders ?? [{ key: '', value: '' }]}
                initialUseGzip={webhookIntegrationData?.useGzip ?? false}
                lastSyncTime={webhookIntegrationData?.lastSyncTime ?? 0}
                onSave={async (config) => {
                    try {
                        await api.addThreatActivityWebhookIntegration(config.webhookEndpoint, config.customHeaders, config.useGzip);
                        func.setToast(true, false, 'Webhook integration saved');
                        setWebhookIntegrationModalOpen(false);
                    } catch (e) {
                        func.setToast(true, true, e?.message || 'Failed to save webhook integration');
                    }
                }}
            />
            <PageWithMultipleCards
                title={
                    <TitleWithInfo
                        titleText={mapLabel("API Threat Activity", getDashboardCategory())}
                        tooltipContent={`Identify malicious requests with Akto's powerful ${mapLabel("Threat", getDashboardCategory())} detection capabilities`}
                    />
                }
                isFirstPage={true}
                primaryAction={<DateRangeFilter initialDispatch={currDateRange} dispatch={(dateObj) => dispatchCurrDateRange({ type: "update", period: dateObj.period, title: dateObj.title, alias: dateObj.alias })} />}
                components={components}
                secondaryActions={
                    <HorizontalStack gap={2}>
                        {showNewLayoutToggle && <NewLayoutTooltip invert checked={false} onChange={handleLayoutToggle} />}
                        {secondaryActionsComp}
                    </HorizontalStack>
                }
            />
        </>
    );
}

export default ThreatDetectionPage;
