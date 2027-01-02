import { Text, HorizontalStack, VerticalStack, Box, Badge, Banner, Button, ActionList, Icon, List, Popover, Tooltip, Avatar, Spinner } from "@shopify/polaris"
import { useRef, useMemo, useCallback, useEffect, useState } from "react"
import { useNavigate } from "react-router-dom"
import { motion, AnimatePresence } from 'framer-motion'
import { CodeMinor, DynamicSourceMinor, ClockMinor, CalendarMinor, ExportMinor, RefreshMinor, ChevronLeftMinor, ChevronRightMinor, CircleTickMajor } from '@shopify/polaris-icons'
import InlineEditableText from "../../../components/shared/InlineEditableText"
import func from "@/util/func"
import FlyLayout from "../../../components/layouts/FlyLayout";
import LayoutWithTabs from "../../../components/layouts/LayoutWithTabs";
import GithubSimpleTable from "../../../components/tables/GithubSimpleTable";
import { DEFAULT_VALUE, isExtensionAgent, hasFailedDeployment, installIdToEpoch, getDeploymentAttempt } from "../api_collections/endpointShieldHelper";
import ModuleEnvConfigComponent from "../../settings/health_logs/ModuleEnvConfig";
import settingRequests from "../../settings/api";
import DetailGrid from "../agentic/DetailGrid";
import DiagnosticsTab from "./DiagnosticsTab";
import { usePermissions } from "@/util/permissions";
import { AppCveSummary, AppCvesModal, CveSeverityBadge } from "../../guardrails/violations/vulnerableApps/InstalledAppVulnerabilityComponent";
import { overallSeverity, severityRank, verdictCves } from "../../guardrails/violations/vulnerableApps/cveUtils";

const ANIMATION_DURATION = 0.2;
// Badge status per level. DEBUG maps to no status on purpose — the neutral grey badge
// is what separates it from INFO — so the lookup below must not collapse it into the
// 'info' fallback, which is only there for a level we do not know.
const LOG_LEVEL_TONES = {
    DEBUG: undefined,
    INFO: 'info',
    WARN: 'warning',
    WARNING: 'warning',
    ERROR: 'critical',
    CRITICAL: 'critical'
};
// Minimum-severity filter (getAgentLogs `level`): each option includes every
// level above it. '' = no filter.
const LOG_LEVEL_FILTER_OPTIONS = [
    { label: 'All levels', value: '' },
    { label: 'Critical', value: 'critical' },
    { label: 'Error & above', value: 'error' },
    { label: 'Warning & above', value: 'warn' },
    { label: 'Info & above', value: 'info' },
];
const ICON_SIZE = { maxWidth: "1rem", maxHeight: "1rem" };
const LOG_TIMESTAMP_WIDTH = "140px";
const LOG_LEVEL_WIDTH = "50px";

const PAGE_SIZE = 500; // logs displayed per page


const MetadataField = ({ icon, tooltip, value }) => {
    if (!value || value === DEFAULT_VALUE) return null;
    return (
        <HorizontalStack wrap={false} gap="1">
            <Box maxWidth={ICON_SIZE.maxWidth} minHeight={ICON_SIZE.maxHeight}>
                <Tooltip content={tooltip} dismissOnMouseOut>
                    <Icon source={icon} color="subdued" />
                </Tooltip>
            </Box>
            <Text variant="bodySm" color="subdued">{value}</Text>
        </HorizontalStack>
    );
};

const getMetadataFields = (agent) => [
    { icon: CodeMinor, tooltip: "Agent ID", value: agent.agentId },
    { icon: DynamicSourceMinor, tooltip: "Device ID", value: agent.deviceId },
    { icon: ClockMinor, tooltip: "Last Heartbeat", value: func.prettifyEpoch(agent.lastHeartbeat) },
    { icon: CalendarMinor, tooltip: "Last Deployed", value: func.prettifyEpoch(agent.lastDeployed) },
];

const DEVICE_INFO_SECTIONS = [
    {
        title: "Hardware",
        fields: [
            { label: "CPU Model",      key: "cpuModel" },
            { label: "Mac Model",      key: "macModel" },
            { label: "Architecture",   key: "arch" },
            { label: "RAM",            key: "totalRamGB",    format: (v) => (v != null && v !== DEFAULT_VALUE) ? `${v} GB` : null },
            { label: "Total Disk",     key: "totalDiskGB",   format: (v) => (v != null && v !== DEFAULT_VALUE) ? `${v} GB` : null },
            { label: "Free Disk",      key: "availableDiskGB", format: (v) => (v != null && v !== DEFAULT_VALUE) ? `${v} GB` : null },
            { label: "CPU Cores",      key: "cpuCount",      format: (v) => (v != null && v !== DEFAULT_VALUE) ? String(v) : null },
            { label: "Virtual Machine",key: "isVM",          isVM: true },
        ],
    },
    {
        title: "Operating System",
        fields: [
            { label: "OS",             key: "osDisplayName", format: (v, agent) => v || agent?.os || null },
            { label: "OS Version",     key: "osVersion" },
            { label: "Kernel",         key: "kernelVersion" },
            { label: "Last Boot",      key: "bootTime",      format: (v) => (v && v !== DEFAULT_VALUE) ? func.prettifyEpoch(v) : null },
            { label: "Locale",         key: "locale" },
        ],
    },
    {
        title: "Network",
        fields: [
            { label: "Public IP",      key: "publicIP" },
            { label: "Local IP",       key: "localIP" },
            { label: "Hostname",       key: "localHostname" },
        ],
    },
    {
        title: "User",
        fields: [
            { label: "Full Name",      key: "userFullName" },
            { label: "Username",       key: "username" },
            { label: "Shell",          key: "userShell" },
        ],
    },
    {
        title: "Agent",
        fields: [
            { label: "Shield Version", key: "agentVersion" },
            { label: "Last Deployment", key: "installStartedTs", format: (v, agent) => {
                const attempt = getDeploymentAttempt(agent);
                if (!attempt) return null;
                return `${func.epochToDateTime(attempt.startedTs)} · ${attempt.outcome || 'unknown'}`;
            } },
            { label: "Deployed Version", key: "installVersion" },
            { label: "First Seen",     key: "firstSeen",     format: (v) => v ? func.epochToDateTime(v) : null },
        ],
    },
];

const DeviceInfoGrid = ({ agent }) => {
    if (!agent) return null;

    const visibleSections = DEVICE_INFO_SECTIONS.map(section => {
        const items = section.fields.map(field => {
            if (field.isVM) {
                const val = agent.isVM;
                if (val == null) return null;
                return { label: field.label, value: val ? 'Yes' : 'No' };
            }
            const raw = field.format ? field.format(agent[field.key], agent) : agent[field.key];
            if (!raw || raw === DEFAULT_VALUE) return null;
            return { label: field.label, value: String(raw) };
        }).filter(Boolean);
        return { title: section.title, items };
    }).filter(s => s.items.length > 0);

    if (visibleSections.length === 0) return (
        <Box padding="4">
            <Text variant="bodyMd" color="subdued" alignment="center">No device info available yet</Text>
        </Box>
    );

    return (
        <VerticalStack gap="5">
            {visibleSections.map(section => (
                <DetailGrid key={section.title} heading={section.title} items={section.items} columns={2} />
            ))}
        </VerticalStack>
    );
};

// Decodes literal \uXXXX sequences (double-escaped by some agents) then strips
// invisible Unicode formatting chars (LTR/RTL marks, zero-width spaces, etc.)
const sanitizeAppText = (str) => {
    if (!str) return str;
    const decoded = str.replace(/\\u([0-9a-fA-F]{4})/g, (_, hex) => String.fromCharCode(parseInt(hex, 16)));
    return decoded.replace(/[\u200b-\u200f\u202a-\u202e\u2060\ufeff]/g, '').trim();
};

const createSimpleHeader = (text, value = null) => ({
    text,
    title: text,
    value: value || text.toLowerCase().replace(/ /g, '')
});

const mcpServersHeaders = [
    createSimpleHeader("Server Name", "serverName"),
    createSimpleHeader("Endpoint / Command", "serverUrl"),
    createSimpleHeader("Last Updated", "lastSeenFormatted")
];

const installedAppsHeaders = [
    createSimpleHeader("App Name", "name"),
    createSimpleHeader("Version", "version"),
];

const vulnStatusHeader = {
    ...createSimpleHeader("Vulnerabilities", "vulnComp"),
    title: (
        <HorizontalStack gap="1" wrap={false} blockAlign="center">
            <Text as="span">Vulnerabilities</Text>
            <Badge size="small" status="info">Beta</Badge>
        </HorizontalStack>
    ),
};

const installedAppsHeadersWithVulnStatus = [
    ...installedAppsHeaders,
    vulnStatusHeader,
    createSimpleHeader("Status", "statusComp"),
];

// vuln is the checkInstalledAppVulnerabilities verdict of one app, undefined until its result lands; checking is true until the fetch settles.
// The Vulnerabilities cell links two of the app's CVEs and counts the rest; onShowAll opens them all.
const getAppVulnsComp = (vuln, checking, cves, onShowAll) => {
    if (!vuln) return checking ? <Spinner size="small" accessibilityLabel="Checking for known vulnerabilities" /> : null;
    if (vuln.misconfiguredApp) return <AppCveSummary cves={cves} total={vuln.total} severityCounts={vuln.severityCounts} onShowAll={onShowAll} />;
    return <Text as="span" color="subdued">None</Text>;
};

// The Status column is the app as a whole: its worst CVE's severity, Medium when none is rated, a tick when it has none.
const getAppStatusComp = (vuln, cves) => {
    if (!vuln) return null;
    if (vuln.misconfiguredApp) return <CveSeverityBadge severity={overallSeverity(cves)} />;
    return (
        <Tooltip content="No known vulnerabilities found" dismissOnMouseOut>
            <Icon source={CircleTickMajor} color="success" />
        </Tooltip>
    );
};

// Verdicts fetched for the Apps tab are kept for a few minutes, so coming back to the tab or reopening the device does not wait on the lookup again.
const VERDICT_TTL_MS = 10 * 60 * 1000;
const verdictCache = new Map(); // "name#version" -> { vuln, at }

function AgentDescription({ agent, onSave, readOnly }) {
    const description = agent._moduleData?.agentDescription || "";
    const [draft, setDraft] = useState(description);
    const [editing, setEditing] = useState(false);
    const saving = useRef(false);

    const save = async () => {
        if (saving.current) return;
        setEditing(false);
        const value = draft.trim();
        if (value === description) return;
        saving.current = true;
        try {
            await onSave(agent.agentId, value);
            func.setToast(true, false, "Description saved");
        } catch {
            func.setToast(true, true, "Could not save description");
            setEditing(true);
        } finally {
            saving.current = false;
        }
    };

    if (readOnly) return <Text as="span">{description}</Text>;
    if (editing) {
        return (
            <InlineEditableText
                textValue={draft}
                setTextValue={setDraft}
                handleSaveClick={save}
                setIsEditing={setEditing}
                placeholder="Add a brief description"
                maxLength={64}
            />
        );
    }
    return (
        <Button plain removeUnderline onClick={() => {
            if (saving.current) return;
            setDraft(description);
            setEditing(true);
        }} textAlign="left">
            <Text as="span" variant="bodyMd" color={description ? "subdued" : undefined} alignment="start">
                {description || "Add description"}
            </Text>
        </Button>
    );
}

function AgentDetails({
    show,
    setShow,
    selectedAgent,
    allCollections,
    allowedEnvFields,
    onSaveEnv,
    onSaveDescription,
    startTimestamp,
    endTimestamp,
}) {
    const navigate = useNavigate();
    const { canCall } = usePermissions();
    const copyRef = useRef(null);

    const [loading, setLoading] = useState(false);
    const [tabLoading, setTabLoading] = useState(false);
    const [mcpServers, setMcpServers] = useState([]);
    const [currentPageLogs, setCurrentPageLogs] = useState([]);
    const [logsLoading, setLogsLoading] = useState(false);
    const [exportLoading, setExportLoading] = useState(false);
    const [pageStack, setPageStack] = useState([null]); // [null, afterId_p0, afterId_p1, ...]
    const [pageIndex, setPageIndex] = useState(0);
    const [hasMore, setHasMore] = useState(false);
    const [totalCount, setTotalCount] = useState(0);
    const [selectedLogSource, setSelectedLogSource] = useState('installation-logs');
    const logSourceRef = useRef('installation-logs');
    // Minimum log level shown ('' = all). A failed install's Install tab is
    // 1-2.5k rows; the handful that explain the failure are the error ones.
    const [minLevel, setMinLevel] = useState('');
    const minLevelRef = useRef('');
    const [levelPopoverActive, setLevelPopoverActive] = useState(false);
    // Lets the failure banner open the Logs tab (see LayoutWithTabs selectedTabId).
    const [selectedTab, setSelectedTab] = useState({ id: null, nonce: 0 });
    const [appVulnerabilities, setAppVulnerabilities] = useState({}); // "name#version" -> InstalledAppVulnerability
    const [appVulnLoading, setAppVulnLoading] = useState(false);
    const appVulnRequestedRef = useRef(false); // the apps of this device were asked for already, so visiting the tab again does not ask again
    // GithubSimpleTable wraps `data` in a fetchData callback that GithubServerTable only re-invokes on
    // sort/filter/page changes or when this callFromOutside value changes — not on every parent re-render
    // — so without bumping it, the table keeps showing its initial (pre-fetch) snapshot forever.
    const [appVulnRefreshKey, setAppVulnRefreshKey] = useState(0);
    const [cveApp, setCveApp] = useState(null); // the app whose full CVE list is open: { name, version, cves }

    const canCallAgentLogsEndpoints = canCall('api/getAgentLogs');
    const canCallEndpointShieldDiagnosticsEndpoints = canCall('api/fetchEndpointShieldDiagnostics');

    const fetchPage = useCallback(async (afterId, updateTotal = false) => {
        if (!selectedAgent) return;
        setLogsLoading(true);
        try {
            const res = await settingRequests.getAgentLogs(
                selectedAgent.agentId, startTimestamp, endTimestamp,
                logSourceRef.current,
                afterId,
                PAGE_SIZE,
                minLevelRef.current || null
            );
            const transformed = (res.agentLogs || []).map(log => ({
                hexId: log.hexId,
                timestamp: log.timestamp,
                // Senders differ in case (agent "ERROR", installers "error").
                level: (log.level || 'INFO').toUpperCase(),
                message: log.log || log.message
            }));
            setCurrentPageLogs(transformed);
            setHasMore(res.hasMore || false);
            if (updateTotal) setTotalCount(res.totalCount || 0);
        } catch (error) {
            console.error("Error fetching agent logs:", error);
            setCurrentPageLogs([]);
        } finally {
            setLogsLoading(false);
        }
    }, [selectedAgent, startTimestamp, endTimestamp]);

    const handleSourceChange = useCallback(async (source) => {
        if (logSourceRef.current === source) return;
        logSourceRef.current = source;
        setSelectedLogSource(source);
        if (!selectedAgent) return;
        setPageStack([null]);
        setPageIndex(0);
        setCurrentPageLogs([]);
        await fetchPage(null, true);
    }, [selectedAgent, fetchPage]);

    const handleMinLevelChange = useCallback(async (value) => {
        setLevelPopoverActive(false);
        if (minLevelRef.current === value) return;
        minLevelRef.current = value;
        setMinLevel(value);
        if (!selectedAgent) return;
        setPageStack([null]);
        setPageIndex(0);
        setCurrentPageLogs([]);
        await fetchPage(null, true);
    }, [selectedAgent, fetchPage]);

    // Failure banner action: Install logs at "Error & above", on the Logs tab.
    const showInstallErrors = useCallback(() => {
        logSourceRef.current = 'installation-logs';
        setSelectedLogSource('installation-logs');
        minLevelRef.current = 'error';
        setMinLevel('error');
        setPageStack([null]);
        setPageIndex(0);
        setSelectedTab(prev => ({ id: 'agent-logs', nonce: prev.nonce + 1 }));
    }, []);

    const handleRefresh = useCallback(async () => {
        setPageStack([null]);
        setPageIndex(0);
        await fetchPage(null, true);
    }, [fetchPage]);

    const handlePrevPage = useCallback(async () => {
        const newIndex = pageIndex - 1;
        setPageIndex(newIndex);
        await fetchPage(pageStack[newIndex]);
    }, [pageIndex, pageStack, fetchPage]);

    const handleNextPage = useCallback(async () => {
        const lastId = currentPageLogs[currentPageLogs.length - 1]?.hexId;
        if (!lastId) return; // no cursor — can't advance safely
        const newIndex = pageIndex + 1;
        if (newIndex >= pageStack.length) {
            setPageStack(prev => [...prev, lastId]);
        }
        setPageIndex(newIndex);
        await fetchPage(lastId);
    }, [currentPageLogs, pageIndex, pageStack, fetchPage]);

    const handleExportLogs = useCallback(async () => {
        if (!selectedAgent) return;
        setExportLoading(true);
        try {
            const res = await settingRequests.exportAgentLogs(
                selectedAgent.agentId, startTimestamp, endTimestamp,
                logSourceRef.current,
                minLevelRef.current || null
            );
            const logs = res.agentLogs || [];
            if (logs.length === 0) return;
            const txt = [...logs].reverse()
                .map(l => `[${func.epochToDateTime(l.timestamp)}] [${(l.level || 'INFO').toUpperCase()}] ${l.log || l.message || ''}`)
                .join('\n');
            const blob = new Blob([txt], { type: 'text/plain' });
            const url = URL.createObjectURL(blob);
            const a = document.createElement('a');
            a.href = url;
            a.download = `${logSourceRef.current}${minLevelRef.current ? `-${minLevelRef.current}-and-above` : ''}-${selectedAgent.agentId}.log`;
            a.click();
            URL.revokeObjectURL(url);
        } catch (error) {
            console.error("Error exporting logs:", error);
        } finally {
            setExportLoading(false);
        }
    }, [selectedAgent, startTimestamp, endTimestamp]);

    // Reset state when agent changes and fetch data for the default first tab (MCP Servers).
    useEffect(() => {
        if (!selectedAgent || !show) {
            // Closing has to clear the log view as well. The panel's children unmount, so
            // on the next open LayoutWithTabs mounts and acts on selectedTabId before this
            // effect runs (child effects flush first) — left stale after "View error logs",
            // it would reopen on the Logs tab and fetch error-only rows while the level
            // chip, reset a moment later, reads "All levels".
            setSelectedTab(prev => (prev.id === null && prev.nonce === 0 ? prev : { id: null, nonce: 0 }));
            setSelectedLogSource('installation-logs');
            logSourceRef.current = 'installation-logs';
            setMinLevel('');
            minLevelRef.current = '';
            return;
        }

        setMcpServers([]);
        setCurrentPageLogs([]);
        setLogsLoading(false);
        setPageStack([null]);
        setPageIndex(0);
        setHasMore(false);
        setTotalCount(0);
        setSelectedLogSource('installation-logs');
        logSourceRef.current = 'installation-logs';
        setMinLevel('');
        minLevelRef.current = '';
        setSelectedTab({ id: null, nonce: 0 });
        setAppVulnerabilities({});
        setAppVulnLoading(false);
        appVulnRequestedRef.current = false;
        setAppVulnRefreshKey(0);
        setCveApp(null);

        setLoading(true);
        settingRequests.getMcpServersByAgent(selectedAgent.agentId, selectedAgent.hostname)
            .then(res => setMcpServers(res.mcpServers || []))
            .catch(() => setMcpServers([]))
            .finally(() => setLoading(false));
    }, [selectedAgent, show]);

    const handleTabChange = useCallback(async (tab) => {
        if (!selectedAgent) return;
        switch (tab.id) {
            case 'mcp-servers':
                setTabLoading(true);
                try {
                    const res = await settingRequests.getMcpServersByAgent(selectedAgent.agentId, selectedAgent.hostname);
                    setMcpServers(res.mcpServers || []);
                } catch {
                    setMcpServers([]);
                } finally {
                    setTabLoading(false);
                }
                break;
            case 'agent-logs': {
                setCurrentPageLogs([]);
                setPageStack([null]);
                setPageIndex(0);
                setHasMore(false);
                setTotalCount(0);
                await fetchPage(null, true);
                break;
            }
            case 'installed-apps': {
                // the apps table renders from selectedAgent at once; only the Vulnerabilities and Status cells wait for this fetch
                const appsToCheck = (selectedAgent.installedApps || [])
                    .map(app => ({ name: sanitizeAppText(app.name), version: app.version ? sanitizeAppText(app.version) : '' }))
                    .filter(app => app.name && app.version);
                if (appsToCheck.length === 0) break;
                // Only the apps without a recent verdict are asked for, and only once while this device is open.
                const known = {};
                const missing = [];
                const now = Date.now();
                appsToCheck.forEach(app => {
                    const key = `${app.name}#${app.version}`;
                    const hit = verdictCache.get(key);
                    if (hit && now - hit.at < VERDICT_TTL_MS) known[key] = hit.vuln;
                    else missing.push(app);
                });
                if (Object.keys(known).length > 0) {
                    setAppVulnerabilities(prev => ({ ...known, ...prev }));
                    setAppVulnRefreshKey(k => k + 1);
                }
                if (missing.length === 0 || appVulnRequestedRef.current) break;
                appVulnRequestedRef.current = true;
                setAppVulnLoading(true);
                try {
                    const res = await settingRequests.checkInstalledAppVulnerabilities(missing);
                    Object.entries(res || {}).forEach(([key, vuln]) => verdictCache.set(key, { vuln, at: Date.now() }));
                    setAppVulnerabilities(prev => ({ ...prev, ...res }));
                } catch {
                    appVulnRequestedRef.current = false; // the next visit tries again
                } finally {
                    setAppVulnLoading(false);
                    setAppVulnRefreshKey(k => k + 1);
                }
                break;
            }
            default:
                break;
        }
    }, [selectedAgent, fetchPage]);

    const mcpServersTableData = useMemo(() =>
        mcpServers.map(server => ({
            serverName: server.serverName,
            serverUrl: server.serverUrl,
            lastSeenFormatted: func.prettifyEpoch(server.lastSeen),
            lastSeen: server.lastSeen,
            collectionName: server.collectionName
        })), [mcpServers]);

    const installedAppsTableData = useMemo(() => {
        const enriched = (selectedAgent?.installedApps || []).map(app => {
            const name = sanitizeAppText(app.name);
            const version = app.version ? sanitizeAppText(app.version) : '';
            const vuln = (name && version) ? appVulnerabilities[`${name}#${version}`] : null;
            const cves = verdictCves(vuln);
            return { name, version, vuln, cves };
        });

        // vulnerable apps first, the worst of them leading; the rest by name
        const rank = ({ vuln, cves }) => (vuln?.misconfiguredApp ? severityRank(overallSeverity(cves)) + 1 : 0);
        return enriched
            .sort((a, b) => (rank(b) - rank(a)) || (a.name || '').localeCompare(b.name || ''))
            .map(({ name, version, vuln, cves }) => ({
                name: name || '\u2014',
                version: version || '\u2014',
                vulnComp: getAppVulnsComp(vuln, appVulnLoading, cves, () => setCveApp({ name, version, cves, total: vuln?.total })),
                statusComp: getAppStatusComp(vuln, cves),
            }));
    }, [selectedAgent, appVulnerabilities, appVulnLoading]);

    const handleServerClick = useCallback((server) => {
        const collection = allCollections.find(col =>
            col.name === server.collectionName || col.displayName === server.collectionName
        );
        if (collection) {
            navigate(`/dashboard/observe/inventory/${collection.id}`);
        } else {
            func.setToast(true, true, `Collection "${server.collectionName}" not found`);
        }
    }, [allCollections, navigate]);

    const renderLogs = () => {
        const logSources = [
            // { label: 'All', value: 'all' }, // removed — use specific sources
            { label: 'Install', value: 'installation-logs' },
            { label: 'Agent', value: 'agent-logs' },
            { label: 'Proxy', value: 'proxy-logs' },
            { label: 'System Proxy', value: 'system-proxy-logs' },
        ];

        const controls = (
            <HorizontalStack gap="2" align="space-between" wrap={false}>
                <HorizontalStack gap="1">
                    {logSources.map(({ label, value }) => (
                        <Button
                            key={value}
                            size="micro"
                            pressed={selectedLogSource === value}
                            onClick={() => handleSourceChange(value)}
                        >
                            {label}
                        </Button>
                    ))}
                </HorizontalStack>
                <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                    <Popover
                        active={levelPopoverActive}
                        onClose={() => setLevelPopoverActive(false)}
                        preferredAlignment="right"
                        activator={
                            <Button
                                size="micro"
                                disclosure
                                pressed={!!minLevel}
                                disabled={logsLoading}
                                onClick={() => setLevelPopoverActive(active => !active)}
                            >
                                {`Level: ${LOG_LEVEL_FILTER_OPTIONS.find(o => o.value === minLevel)?.label || 'All levels'}`}
                            </Button>
                        }
                    >
                        <ActionList
                            actionRole="menuitemradio"
                            items={LOG_LEVEL_FILTER_OPTIONS.map(({ label, value }) => ({
                                content: label,
                                active: minLevel === value,
                                onAction: () => handleMinLevelChange(value),
                            }))}
                        />
                    </Popover>
                    <Button
                        size="micro"
                        icon={RefreshMinor}
                        disabled={logsLoading}
                        onClick={handleRefresh}
                        accessibilityLabel="Refresh logs"
                    />
                    <Button
                        size="micro"
                        icon={ExportMinor}
                        disabled={logsLoading || exportLoading}
                        loading={exportLoading}
                        onClick={handleExportLogs}
                    >
                        Export
                    </Button>
                </HorizontalStack>
            </HorizontalStack>
        );

        const pageStart = pageIndex * PAGE_SIZE + 1;
        const pageEnd = !hasMore ? totalCount : pageIndex * PAGE_SIZE + currentPageLogs.length;
        const canGoPrev = pageIndex > 0;
        const canGoNext = hasMore;

        let logBody;
        if (logsLoading) {
            logBody = (
                <Box padding="8">
                    <VerticalStack gap="3" inlineAlign="center">
                        <Spinner size="small" accessibilityLabel="Loading logs" />
                        <Text variant="bodySm" color="subdued" alignment="center">Loading logs…</Text>
                    </VerticalStack>
                </Box>
            );
        } else if (currentPageLogs.length === 0) {
            logBody = (
                <Box padding="8">
                    <Text variant="bodyMd" color="subdued" alignment="center">{minLevel ? `No logs at ${LOG_LEVEL_FILTER_OPTIONS.find(o => o.value === minLevel)?.label.toLowerCase()} for this time window.` : "No logs found for this time window."}</Text>
                </Box>
            );
        } else {
            logBody = (
                <div className="max-h-[55vh] overflow-auto">
                    <AnimatePresence initial={false}>
                        {currentPageLogs.map((log, index) => (
                            <motion.div
                                key={log.hexId || `${log.timestamp}-${index}`}
                                initial={false}
                                animate={{ opacity: 1, y: 0 }}
                                transition={{ duration: ANIMATION_DURATION, ease: "easeOut" }}
                                className="px-3 py-1 hover:bg-[var(--background-selected)] border-b border-[#E4E5E7] last:border-0"
                            >
                                <HorizontalStack gap="3" align="start" wrap={false}>
                                    <Box minWidth={LOG_TIMESTAMP_WIDTH}>
                                        <Text variant="bodySm" fontWeight="medium" tone="subdued">
                                            {func.epochToDateTime(log.timestamp)}
                                        </Text>
                                    </Box>
                                    <Box minWidth={LOG_LEVEL_WIDTH}>
                                        <Badge size="small" status={log.level in LOG_LEVEL_TONES ? LOG_LEVEL_TONES[log.level] : 'info'}>
                                            {log.level}
                                        </Badge>
                                    </Box>
                                    <Box overflow="hidden">
                                        <Text variant="bodySm" as="p" breakWord>{log.message}</Text>
                                    </Box>
                                </HorizontalStack>
                            </motion.div>
                        ))}
                    </AnimatePresence>
                </div>
            );
        }

        const footer = (
            <HorizontalStack align="center" wrap={false} gap="2">
                <Button
                    plain
                    icon={ChevronLeftMinor}
                    disabled={!canGoPrev || logsLoading}
                    onClick={handlePrevPage}
                    accessibilityLabel="Previous page"
                />
                {totalCount > 0 && (
                    <Text variant="bodySm" color="subdued" alignment="center">
                        {`${pageStart}-${pageEnd} of ${totalCount}`}
                    </Text>
                )}
                <Button
                    plain
                    icon={ChevronRightMinor}
                    disabled={!canGoNext || logsLoading}
                    onClick={handleNextPage}
                    accessibilityLabel="Next page"
                />
            </HorizontalStack>
        );

        return (
            <VerticalStack gap="2">
                {controls}
                <div className="rounded-lg overflow-hidden border border-[#C9CCCF] bg-[#F6F6F7]">
                    {logBody}
                </div>
                {footer}
            </VerticalStack>
        );
    };

    const McpServersTab = {
        id: 'mcp-servers',
        content: 'MCP Servers',
        component: (
            <Box paddingBlockStart={"4"}>
                <GithubSimpleTable
                    key="mcp-servers-table"
                    data={mcpServersTableData}
                    resourceName={{ singular: "server", plural: "servers" }}
                    headers={mcpServersHeaders}
                    headings={mcpServersHeaders}
                    useNewRow={true}
                    condensedHeight={true}
                    hideQueryField={true}
                    loading={tabLoading}
                    loadingText="Loading MCP servers..."
                    pageLimit={10}
                    showFooter={false}
                    onRowClick={handleServerClick}
                    rowClickable={true}
                />
            </Box>
        ),
        panelID: 'mcp-servers-panel',
    };

    const AgentLogsTab = {
        id: 'agent-logs',
        content: 'Logs',
        component: (
            <Box paddingBlockStart={"4"}>
                <VerticalStack gap="2">
                    {renderLogs()}
                </VerticalStack>
            </Box>
        ),
        panelID: 'agent-logs-panel',
    };

    const configureEnvFields = useMemo(() => {
        if (!selectedAgent) return allowedEnvFields;
        const isExtension = isExtensionAgent(selectedAgent.deviceId, selectedAgent.agentVersion);
        // ENABLE_WSL: the Windows agent installs Akto inside its users' WSL2 distros.
        // Meaningless on other devices (a WSL distro reports as its own Linux device).
        const os = (selectedAgent.os || "").toLowerCase();
        const knownNonWindows = os !== "" && os !== "-" && !os.startsWith("windows");
        return (allowedEnvFields || []).filter((field) => {
            if (isExtension && (field.key === "ENABLE_AUTO_UPDATE" || field.key === "UPDATE_TO_LATEST_VERSION")) return false;
            if (field.key === "ENABLE_WSL" && (isExtension || knownNonWindows)) return false;
            return true;
        });
    }, [allowedEnvFields, selectedAgent]);

    // The device's diagnostic history (installer, agent setup, on-demand reports).
    const DiagnosticsTabDef = {
        id: 'diagnostics',
        content: 'Diagnostics',
        component: <DiagnosticsTab agent={selectedAgent} />,
        panelID: 'diagnostics-panel',
    };

    const ConfigureTab = {
        id: 'configure',
        content: 'Configure',
        component: (
            <Box paddingBlockStart={"4"}>
                <ModuleEnvConfigComponent
                    title="Environment Variables"
                    description="Configure environment variables for this agent. Changes will be picked up on the next poll cycle."
                    module={selectedAgent?._moduleData}
                    allowedEnvFields={configureEnvFields}
                    onSaveEnv={onSaveEnv}
                    readOnly={!canCall('api/updateModuleEnvAndReboot')}
                />
            </Box>
        ),
        panelID: 'configure-panel',
    };

    const DeviceTab = {
        id: 'device-info',
        content: 'Device',
        component: (
            <Box paddingBlockStart="4">
                <DeviceInfoGrid agent={selectedAgent} />
            </Box>
        ),
        panelID: 'device-info-panel',
    };

    const AppsTab = {
        id: 'installed-apps',
        content: 'Apps',
        component: (
            <Box paddingBlockStart={"4"}>
                <GithubSimpleTable
                    key="installed-apps-table"
                    data={installedAppsTableData}
                    callFromOutside={appVulnRefreshKey}
                    resourceName={{ singular: "app", plural: "apps" }}
                    headers={installedAppsHeadersWithVulnStatus}
                    headings={installedAppsHeadersWithVulnStatus}
                    useNewRow={true}
                    condensedHeight={true}
                    hideQueryField={true}
                    loading={false}
                    pageLimit={20}
                />
            </Box>
        ),
        panelID: 'installed-apps-panel',
    };

    // Failure summary the installer sends with a failed installStatus. Shown at
    // the top of the panel so the cause is visible without reading the logs.
    // installOutcome is the installer's verdict for the latest attempt and is never
    // overwritten by the agent — so a failed deploy still shows when an older agent
    // keeps running (e.g. a corrupt pkg left the previous install in place).
    const installFailureBanner = hasFailedDeployment(selectedAgent) ? (() => {
        // Kept to what a reader acts on: what failed, the specific causes, and
        // when. The exit code and install-run id stay in the logs ("View error
        // logs"), where they are used to correlate a run.
        const findings = (selectedAgent.installFindings || []).slice(0, 3);
        // The diagnostic's verdict describes the device as it is now. It adds
        // nothing when the device is healthy (e.g. a failed deploy that left the
        // previous install running — the reason already says so).
        const deviceState = selectedAgent.installDiagnosis && !/^HEALTHY\b/.test(selectedAgent.installDiagnosis)
            ? selectedAgent.installDiagnosis : null;
        const attemptedAt = selectedAgent.installStartedTs || installIdToEpoch(selectedAgent.installId);
        return (
            <Box paddingBlockStart="3" key="install-failure">
                <Banner
                    status="critical"
                    title="Last deployment failed"
                    action={canCallAgentLogsEndpoints ? { content: 'View error logs', onAction: showInstallErrors } : undefined}
                    secondaryAction={canCallEndpointShieldDiagnosticsEndpoints ? {
                        content: 'View diagnostic report',
                        onAction: () => setSelectedTab(prev => ({ id: 'diagnostics', nonce: prev.nonce + 1 }))
                    } : undefined}
                >
                    <VerticalStack gap="2">
                        <Text as="p">
                            {selectedAgent.installFailureReason || 'The installer reported a failure. Open the error logs for details.'}
                        </Text>
                        {findings.length > 0 ? (
                            <List type="bullet">
                                {findings.map((finding, i) => <List.Item key={i}>{finding}</List.Item>)}
                            </List>
                        ) : null}
                        {deviceState ? (
                            <Text as="p"><Text as="span" fontWeight="semibold">Device state: </Text>{deviceState}</Text>
                        ) : null}
                        {attemptedAt ? (
                            <Text as="p" variant="bodySm" color="subdued">{`Attempted ${func.prettifyEpoch(attemptedAt)}`}</Text>
                        ) : null}
                    </VerticalStack>
                </Banner>
            </Box>
        );
    })() : null;

    if (!selectedAgent) return null;

    // A scanned device has no agent to send logs or to pick up settings.
    const detailTabs = [McpServersTab, DeviceTab, AppsTab,
        ...(selectedAgent?.scannedBy ? [] : [AgentLogsTab, DiagnosticsTabDef, ConfigureTab])];

    const disabledTabs = [
        ...(canCallAgentLogsEndpoints ? [] : [AgentLogsTab.id]),
        ...(canCallEndpointShieldDiagnosticsEndpoints ? [] : [DiagnosticsTabDef.id]),
    ];

    return (
        <FlyLayout
            show={show}
            setShow={setShow}
            loading={loading}
            title="Endpoint Details"
            components={[
                <HorizontalStack align="space-between" wrap={false} key="agent-heading">
                    <VerticalStack gap="2">
                        <HorizontalStack gap="2" wrap={false}>
                            <Text variant="headingMd" as="h2">
                                {selectedAgent.username}
                            </Text>
                            <Box paddingBlockStart={"05"}>
                                <Button plain onClick={() => func.copyToClipboard(selectedAgent.agentId, copyRef, "Agent ID copied")}>
                                    <Tooltip content="Copy Agent ID" dismissOnMouseOut>
                                        <div className="reduce-size">
                                            <Avatar size="extraSmall" source="/public/copy_icon.svg" />
                                        </div>
                                    </Tooltip>
                                    <Box ref={copyRef} />
                                </Button>
                            </Box>
                        </HorizontalStack>
                        <Box maxWidth="32vw">
                            <AgentDescription
                                key={selectedAgent.agentId}
                                agent={selectedAgent}
                                onSave={onSaveDescription}
                                readOnly={!canCall('api/updateEndpointShieldDescription')}
                            />
                        </Box>
                        <Box>
                            <HorizontalStack gap="2" align="start">
                                {getMetadataFields(selectedAgent).map((field, index) => (
                                    <MetadataField
                                        key={index}
                                        icon={field.icon}
                                        tooltip={field.tooltip}
                                        value={field.value}
                                    />
                                ))}
                            </HorizontalStack>
                        </Box>
                    </VerticalStack>
                </HorizontalStack>,
                installFailureBanner,
                <LayoutWithTabs
                    key="tabs"
                    tabs={detailTabs}
                    disabledTabs={disabledTabs}
                    currTab={handleTabChange}
                    selectedTabId={selectedTab.id}
                    selectedTabNonce={selectedTab.nonce}
                />,
                <AppCvesModal key="app-cves" app={cveApp} onClose={() => setCveApp(null)} />
            ].filter(Boolean)}
        />
    );
}

export default AgentDetails;
