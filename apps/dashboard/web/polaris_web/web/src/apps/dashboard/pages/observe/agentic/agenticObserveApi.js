import request from "@/util/request";
import LocalStore from "@/apps/main/LocalStorageStore";
import observeApi from "../api";
import threatDetectionApi from "../../threat_detection/api";
import { buildMcpComponentsFromStis, buildAgentBuiltinToolsFromStis, buildSkillsFlyoutData, normalizeSeverity } from "./agenticPageBuilders";
import { deviceServiceKey } from "./constants";

export { deviceServiceKey };

function extractRuleViolated(metadata) {
    if (!metadata) return "-";
    try {
        const obj = JSON.parse(metadata);
        return obj.rule_violated || obj.ruleViolated || "-";
    } catch {
        return "-";
    }
}

function extractBehaviour(metadata) {
    if (!metadata) return "";
    try {
        return JSON.parse(metadata).behaviour || "";
    } catch {
        return "";
    }
}

function normalizeEvent(e) {
    return {
        host:         e.host || "",
        url:          e.url || "",
        severity:     e.severity?.toLowerCase() || "medium",
        title:        e.filterId || "Policy violation",
        timeEpoch:    e.timestamp || 0,
        time:         e.timestamp || 0,
        refId:        e.refId || "",
        eventType:    e.eventType || "",
        actor:        e.actor || "",
        filterId:     e.filterId || "",
        status:       e.status || "",
        sessionId:    e.sessionId || "",
        ruleViolated: extractRuleViolated(e.metadata),
        method:       e.method || "",
        subCategory:  e.subCategory || "",
        behaviour:    extractBehaviour(e.metadata),
    };
}

export async function fetchAgenticViolations({ startTimestamp, endTimestamp, hosts = [], limit = 100000 } = {}) {
    const resp = await observeApi.fetchSuspectSampleData({ startTimestamp, endTimestamp, hosts, limit });
    return (resp?.maliciousEvents || []).map(normalizeEvent);
}

// Server-side paginated/searchable violations page for the flyout's Violations tab (see
// AgGridTable's SSRM contract) — a separate function from fetchAgenticViolations (which several
// other callers, e.g. DeviceFlyout.jsx, still use expecting a plain unpaginated array) so this
// tab's pagination/search/sort additions can't affect them.
export async function fetchAgenticViolationsPage({ startTimestamp, endTimestamp, hosts = [], looseHostKeys = [], claudeDeviceIds = [], matchClaudeConfig, skillEvaluationMode, skip = 0, limit = 20, sort, sortBySeverity, searchText } = {}) {
    const resp = await observeApi.fetchSuspectSampleData({
        startTimestamp, endTimestamp, hosts, looseHostKeys, claudeDeviceIds, matchClaudeConfig, skillEvaluationMode, skip, limit, sort, sortBySeverity, searchText,
    });
    return {
        violations: (resp?.maliciousEvents || []).map(normalizeEvent),
        total: resp?.total || 0,
    };
}

// One shared request per distinct violations-page query, reused for a short while. The flyout asks for the
// total as soon as it opens (for the tab label) and the Violations tab asks for its first page when opened —
// the same query — so both go through here and the second reuses the first (in flight or finished) instead of
// hitting the threat backend again. Only identical queries share: a different page, sort or search is a
// real request. The key is normalised (not the raw args) so equivalent calls built in different key order or
// with defaults omitted still match. A failed request is never kept; entries expire and the cache is bounded.
const VIOLATIONS_PAGE_TTL_MS = 60 * 1000 * 3;
const VIOLATIONS_PAGE_MAX_ENTRIES = 30;
const violationsPageCache = new Map(); // key -> { at, promise }

function violationsPageKey({ startTimestamp, endTimestamp, hosts = [], looseHostKeys = [], claudeDeviceIds = [], matchClaudeConfig, skillEvaluationMode, skip = 0, limit = 20, sort, sortBySeverity, searchText } = {}) {
    return JSON.stringify([
        startTimestamp ?? 0, endTimestamp ?? 0, hosts, looseHostKeys, claudeDeviceIds, !!matchClaudeConfig,
        skillEvaluationMode || null, skip, limit, sort || null, !!sortBySeverity, searchText || null,
    ]);
}

export function fetchAgenticViolationsPageShared(args = {}) {
    const key = violationsPageKey(args);
    const now = Date.now();
    const hit = violationsPageCache.get(key);
    if (hit && now - hit.at < VIOLATIONS_PAGE_TTL_MS) return hit.promise;

    if (violationsPageCache.size >= VIOLATIONS_PAGE_MAX_ENTRIES) {
        violationsPageCache.forEach((v, k) => { if (now - v.at >= VIOLATIONS_PAGE_TTL_MS) violationsPageCache.delete(k); });
        if (violationsPageCache.size >= VIOLATIONS_PAGE_MAX_ENTRIES) {
            violationsPageCache.delete(violationsPageCache.keys().next().value); // oldest
        }
    }
    const promise = fetchAgenticViolationsPage(args).catch((e) => {
        if (violationsPageCache.get(key)?.promise === promise) violationsPageCache.delete(key);
        throw e;
    });
    violationsPageCache.set(key, { at: now, promise });
    return promise;
}

// Per-host severity counts for the whole date range, server-aggregated — returns a
// {[host]: {critical, high, medium, low}} map instead of every raw event doc. Use this wherever only
// COUNTS are needed (list-page violation columns, severity totals); fetchAgenticViolations is still
// needed for actual per-event detail (flyout tables, timestamps for trend sparklines).
export async function fetchAgenticViolationCountsByHost({ startTimestamp, endTimestamp } = {}) {
    // Unlike fetchAgenticViolations (always called outside the blocking Promise.all, with its own
    // .catch() at the call site), this is called INSIDE the blocking Promise.all on every agentic list
    // page's mount — so a failure here must not propagate, or it takes down collections/risk/traffic/
    // everything else in the same batch via Promise.all's all-or-nothing semantics. Degrade to "no
    // violation counts yet" instead.
    let rows;
    try {
        rows = await observeApi.fetchHostSeverityCounts(startTimestamp, endTimestamp);
    } catch (e) {
        // eslint-disable-next-line no-console
        console.error("fetchAgenticViolationCountsByHost failed:", e);
        rows = [];
    }
    const byHost = {};
    (rows || []).forEach((r) => {
        if (!r?.host) return;
        byHost[r.host] = {
            critical: r.critical || 0,
            high: r.high || 0,
            medium: r.medium || 0,
            low: r.low || 0,
        };
    });
    return byHost;
}

// Skill-name equivalent of fetchAgenticViolationCountsByHost above — skills aren't attributable
// by host/collection (a skill's declaring collection is shared with the agent/device that
// invoked it), so this is keyed by the skill name the backend extracts from each event's
// /skills/<name> endpoint instead. Same "must not fail the caller's Promise.all" contract.
export async function fetchAgenticSkillViolationCounts({ startTimestamp, endTimestamp } = {}) {
    let rows;
    try {
        rows = await observeApi.fetchSkillSeverityCounts(startTimestamp, endTimestamp);
    } catch (e) {
        // eslint-disable-next-line no-console
        console.error("fetchAgenticSkillViolationCounts failed:", e);
        rows = [];
    }
    const bySkill = {};
    (rows || []).forEach((r) => {
        if (!r?.skillName) return;
        bySkill[r.skillName] = {
            critical: r.critical || 0,
            high: r.high || 0,
            medium: r.medium || 0,
            low: r.low || 0,
        };
    });
    return bySkill;
}

// Server-side violation counts by collection id for [startTimestamp, endTimestamp] — the server fetches the
// per-host counts itself and attributes them to collections (AgenticObserveAction.
// attributeViolationCountsToCollections, cached ~60s), so nothing account-wide is downloaded or uploaded
// here. Resolves null (unknown, not "none") if the lookup fails, so callers can tell the two apart.
export async function fetchViolationCountsByCollection({ startTimestamp, endTimestamp } = {}) {
    try {
        const resp = await request({
            url: "/api/attributeViolationCountsToCollections",
            method: "post",
            data: { startTimestamp, endTimestamp },
        });
        return resp?.collectionViolationCounts || {};
    } catch (e) {
        // eslint-disable-next-line no-console
        console.error("fetchViolationCountsByCollection failed:", e);
        return null;
    }
}

// Last-7-days violation counts keyed by collection id, for the AI inventory asset panel's violations
// line (independent of the page's date range). Account-wide, so one fetch is shared by every panel
// opened within the TTL.
const RECENT_VIOLATIONS_DAYS = 7;
const RECENT_VIOLATIONS_TTL_MS = 60 * 1000;
let recentViolationsCache = null; // { fetchedAt, promise }

function fetchRecentViolationCountsByCollection() {
    if (recentViolationsCache && Date.now() - recentViolationsCache.fetchedAt < RECENT_VIOLATIONS_TTL_MS) {
        return recentViolationsCache.promise;
    }
    const endTimestamp = Math.floor(Date.now() / 1000);
    const startTimestamp = endTimestamp - RECENT_VIOLATIONS_DAYS * 24 * 60 * 60;
    const promise = fetchViolationCountsByCollection({ startTimestamp, endTimestamp }).then((counts) => {
        // A failed lookup (null) is never cached — the next panel retries instead of reusing it for a minute.
        if (counts === null && recentViolationsCache?.promise === promise) recentViolationsCache = null;
        return counts;
    });
    recentViolationsCache = { fetchedAt: Date.now(), promise };
    return promise;
}

// An asset's last-7-days violations by severity, summed across its collections. Skills aren't
// host-attributable, so they get none — same as the inventory's Violations column.
export async function fetchRecentViolations(asset) {
    const totals = { critical: 0, high: 0, medium: 0, low: 0 };
    if (asset?.rowType === "skill" || !asset?.collectionIds?.length) return totals;
    const byCollection = await fetchRecentViolationCountsByCollection();
    // Unknown, not zero: reject so the caller does not show 0 for a failed lookup.
    if (!byCollection) throw new Error("violation counts unavailable");
    asset.collectionIds.forEach((id) => {
        const v = byCollection[String(id)] || {};
        Object.keys(totals).forEach((severity) => { totals[severity] += v[severity] || 0; });
    });
    return totals;
}

// LatestAPICollectionID in events is set to time.Now().Unix() (a fake timestamp),
// so apiCollectionId cannot be used to match events to collections.
// The real join key is the host: agentic traffic events and their collections are both
// built by ingest.go as `deviceLabel[.clientType].projectName`, so event.host === collection.hostName.
//
// Attribution uses three levels in order:
// 1. Exact:         event.host === collection.hostName
// 2. Loose:         device+service (first + last segment) — covers 2-segment events whose
//                   collection is 3-segment (`device.source.service` vs `device.service`)
// 3. Claude-config: host is 2-segment ending in `.claude-settings` or `.claude` — these are
//                   config scanner events with no collection. Attributed to any claude collection
//                   on the same device. Old ingest = `claude-settings`, new ingest = `claude`.

// Returns true for 2-segment claude config event hosts (no matching collection exists for these).
export function isClaudeConfigHost(hostName) {
    if (!hostName) return false;
    const parts = hostName.split(".");
    if (parts.length !== 2) return false;
    const service = parts[1].toLowerCase();
    return service === "claude-settings" || service === "claude";
}

// Builds the host → [collectionId] attribution maps shared by both aggregateViolationsByCollectionId
// (raw rows) and aggregateViolationCountsByCollectionId (pre-aggregated host counts), so the exact/loose/
// claude-config matching rules stay in one place.
function buildHostAttributionMaps(collections = []) {
    const hostToIds        = {};  // exact hostName → [collectionId]
    const looseToIds       = {};  // device+service key → [collectionId]
    const claudeDeviceToIds = {}; // deviceId → [collectionId] for collections whose last segment is "claude"
    const allClaudeIds = [];      // all claude collection IDs across all devices (fallback for untracked devices)

    collections.forEach((c) => {
        if (!c.hostName) return;

        if (!hostToIds[c.hostName]) hostToIds[c.hostName] = [];
        hostToIds[c.hostName].push(c.id);

        const lk = deviceServiceKey(c.hostName);
        if (lk) {
            if (!looseToIds[lk]) looseToIds[lk] = [];
            looseToIds[lk].push(c.id);
        }

        const parts = c.hostName.split(".");
        const deviceId = parts[0];
        const service  = parts[parts.length - 1]?.toLowerCase();
        if (deviceId && service === "claude") {
            if (!claudeDeviceToIds[deviceId]) claudeDeviceToIds[deviceId] = [];
            claudeDeviceToIds[deviceId].push(c.id);
            allClaudeIds.push(c.id);
        }
    });

    return { hostToIds, looseToIds, claudeDeviceToIds, allClaudeIds };
}

// Resolves a single event/count host to the collection IDs it should be attributed to, using the same
// exact → loose → claude-config fallback tiers for both raw-row and pre-aggregated-count callers.
function resolveHostToCollectionIds(host, { hostToIds, looseToIds, claudeDeviceToIds, allClaudeIds }) {
    let ids = hostToIds[host];
    if (!ids?.length) ids = looseToIds[deviceServiceKey(host)];
    if (!ids?.length && isClaudeConfigHost(host)) {
        const deviceId = host.split(".")[0];
        // Attribute to ONE canonical collection (first found) so the same event isn't counted
        // multiple times when there are several claude collections in the tenant.
        const pool = claudeDeviceToIds[deviceId]?.length ? claudeDeviceToIds[deviceId] : allClaudeIds;
        ids = pool.length ? [pool[0]] : undefined;
    }
    return ids;
}

export function aggregateViolationsByCollectionId(violationRows = [], collections = []) {
    const maps = buildHostAttributionMaps(collections);

    const byCollection = {};
    violationRows.forEach((row) => {
        const ids = resolveHostToCollectionIds(row.host, maps);
        if (!ids?.length) return;

        const sev = normalizeSeverity(row.severity);
        if (!sev) return;
        const key = sev.toLowerCase();
        ids.forEach((id) => {
            if (!byCollection[id]) byCollection[id] = { critical: 0, high: 0, medium: 0, low: 0 };
            byCollection[id][key] += 1;
        });
    });
    return byCollection;
}

// Same host→collection attribution as aggregateViolationsByCollectionId, but sums server-pre-aggregated
// per-host severity counts (from fetchAgenticViolationCountsByHost) instead of incrementing per raw row —
// avoids fetching every raw violation event just to compute this rollup.
export function aggregateViolationCountsByCollectionId(hostCounts = {}, collections = []) {
    const maps = buildHostAttributionMaps(collections);

    const byCollection = {};
    Object.entries(hostCounts).forEach(([host, counts]) => {
        const ids = resolveHostToCollectionIds(host, maps);
        if (!ids?.length) return;

        ids.forEach((id) => {
            if (!byCollection[id]) byCollection[id] = { critical: 0, high: 0, medium: 0, low: 0 };
            byCollection[id].critical += counts.critical || 0;
            byCollection[id].high     += counts.high || 0;
            byCollection[id].medium   += counts.medium || 0;
            byCollection[id].low      += counts.low || 0;
        });
    });
    return byCollection;
}

// Guardrail activity page (GuardrailDetection.jsx) for a time range: a values.ranges alias such as
// "last7days", or explicit epoch seconds. startTimestamp 0 means all time.
export function guardrailActivityPath({ range, startTimestamp, endTimestamp } = {}) {
    const params = new URLSearchParams();
    if (range) params.set("range", range);
    else if (!startTimestamp) params.set("range", "allTime");
    else {
        params.set("startTimestamp", String(startTimestamp));
        params.set("endTimestamp", String(endTimestamp));
    }
    return `/dashboard/guardrails/activity?${params.toString()}`;
}

// Same-tab deep-link into the new Guardrails Violations page (New Layout's AgenticAssetFlyout
// only — ViolationsTab.jsx/AgentComponentsView.jsx). Legacy DeviceFlyout.jsx still uses
// openViolationInThreatActivity below. ViolationsPage redirects back to the legacy activity page
// unless guardrailViolationsNewLayout is set — mirrors ThreatDetectionPage's own toggle-on
// handler so this deep link doesn't get bounced straight back. refId is passed through so
// ViolationsPage can auto-open that exact row's flyout once its data loads (see its own
// refId-handling effect), not just land on the filtered list.
export function openViolationInGuardrailViolations(row = {}) {
    LocalStore.getState().setGuardrailViolationsNewLayout(true);
    const { filterId, actor, refId } = row;
    const params = new URLSearchParams();
    if (filterId) params.set("policy", filterId);
    if (actor) params.set("user", actor);
    if (refId) params.set("refId", refId);
    const query = params.toString();
    window.location.href = query ? `/dashboard/guardrails/violations?${query}` : "/dashboard/guardrails/violations";
}

// Deep-links to the one activity page that reads these params (ThreatDetectionPage). All 3 callers
// live under pages/observe/agentic (Atlas-only) — hardcoded rather than dashboardCategory-gated
// since these pages have no category check of their own and can load before it's set to ENDPOINT.
export function openViolationInThreatActivity(row = {}) {
    const base = "/dashboard/protection/threat-activity";
    const { refId, eventType, actor, filterId, status } = row;
    const statusUpper = (status || "ACTIVE").toUpperCase();
    const hash = { UNDER_REVIEW: "under_review", IGNORED: "ignored" }[statusUpper] || "active";
    if (refId && eventType && actor && filterId) {
        const params = new URLSearchParams();
        params.set("refId", refId);
        params.set("eventType", eventType);
        params.set("actor", actor);
        params.set("filterId", filterId);
        params.set("eventStatus", statusUpper);
        const { severity, url, method, ruleViolated } = row;
        if (severity) params.set("severity", String(severity).toUpperCase());
        if (url) params.set("url", url);
        if (method) params.set("method", method);
        if (ruleViolated && ruleViolated !== "-") params.set("ruleViolated", ruleViolated);
        window.location.href = `${base}?${params.toString()}#${hash}`;
    } else {
        window.location.href = `${base}#${hash}`;
    }
}

export const fetchTraceGuardrailEvents = (traceId) =>
    threatDetectionApi.fetchViolationsByTraceId(traceId)
        .then(response => (response?.maliciousEvents || []).filter(event => event.traceId === traceId));

export function openGuardrailEvent(event) {
    if (LocalStore.getState().guardrailViolationsNewLayout) {
        openViolationInGuardrailViolations({ refId: event.refId, filterId: event.filterId });
    } else {
        openViolationInThreatActivity(event);
    }
}

// ── Config violation scoping (Claude, Codex, Copilot) ────────────────────────

const CONFIG_URL_PATTERN = /^\/[a-zA-Z0-9_-]+\/config\//;

export function isConfigViolationRow(row) {
    return !!row?.url && CONFIG_URL_PATTERN.test(row.url);
}

function assetHostSets(asset, collections = []) {
    const ids = new Set((asset?.collectionIds || []).map(Number));
    const hosts = new Set();
    const looseKeys = new Set();
    collections.forEach((c) => {
        if (!ids.has(Number(c.id)) || !c.hostName) return;
        hosts.add(c.hostName);
        const lk = deviceServiceKey(c.hostName);
        if (lk) looseKeys.add(lk);
    });
    return { hosts, looseKeys };
}

// Config violation rows (url contains /config/) attributed to this asset's hosts.
export function selectConfigViolationRows(violationRows = [], asset, collections = []) {
    const { hosts, looseKeys } = assetHostSets(asset, collections);
    if (!hosts.size && !looseKeys.size) return [];
    return violationRows.filter((r) =>
        isConfigViolationRow(r) &&
        r.host &&
        (hosts.has(r.host) || looseKeys.has(deviceServiceKey(r.host))),
    );
}

export function summarizeViolations(rows = []) {
    const t = { critical: 0, high: 0, medium: 0, low: 0 };
    rows.forEach((r) => {
        const sev = (r.severity || "").toLowerCase();
        if (t[sev] != null) t[sev] += 1;
    });
    t.total = t.critical + t.high + t.medium + t.low;
    return t;
}

// Rows that carry an approvalStatus can be approved/blocked; LLM rows need an audit record to update.
export function canUpdateApproval(row) {
    if (!row?.approvalStatus) return false;
    return row.rowType !== "llm" || (row.auditHexIds || []).length > 0;
}

// AI inventory approval actions; `status` is the approvalStatus a row ends up with.
export const APPROVAL_ACTIONS = {
    APPROVE: { label: "Approve", remarks: "Approved", status: "Approved", primary: true },
    BLOCK: { label: "Block", remarks: "Rejected", status: "Blocked", destructive: true },
    UNDER_REVIEW: { label: "Mark under review", remarks: "Under review", status: "Under review" },
};

// Only offer an action that changes the row; marking under review never unblocks (backend enforces it too).
export function approvalActionApplies(action, row) {
    if (!canUpdateApproval(row) || row.approvalStatus === action.status) return false;
    return !(action === APPROVAL_ACTIONS.UNDER_REVIEW && row.approvalStatus === "Blocked");
}

export function approvalActionRequires(rows) {
    return rows.some((r) => r.rowType === "service") ? "api/updateAuditData" : "api/updateLlmAuditData";
}

// Applies an APPROVAL_ACTIONS entry through the Audit Data page's own APIs: MCP servers for all
// agents (same as its "Block for all agents"), LLM sites by record id, AI agents by name.
// Resolves to the number of rows it changed.
export async function updateAssetApproval(rows, action) {
    const target = rows.filter((r) => approvalActionApplies(action, r));
    const servers = target.filter((r) => r.rowType === "service").map((r) => r.groupKey);
    const llmHexIds = target.filter((r) => r.rowType === "llm").flatMap((r) => r.auditHexIds);
    const agentNames = target.filter((r) => r.rowType === "agent").map((r) => r.groupKey);
    const calls = servers.map((name) => observeApi.updateAuditData(null, action.remarks, null, null, null, name));
    if (llmHexIds.length) calls.push(observeApi.updateLlmAuditData(llmHexIds, action.remarks, "browser-llm"));
    if (agentNames.length) calls.push(observeApi.updateLlmAuditData(agentNames, action.remarks, "ai-agent"));
    await Promise.all(calls);
    return target.length;
}

// MCP servers, AI agents and LLM sites can be guardrail policy targets; skills/plugins/SaaS agents can't.
export function canTargetGuardrail(row) {
    return row?.rowType === "service" || row?.rowType === "llm" || (row?.rowType === "agent" && row.type === "AI Agent");
}

// Prefill for GuardrailPolicies' create flow (location.state.topicGuardrailPrefill), scoped to these
// rows. groupKeys are what the policy form resolves server entries to: service name for MCP servers
// and LLM sites, canonical client key for agents.
export function buildGuardrailPrefillForAssets(rows) {
    const targets = rows.filter(canTargetGuardrail);
    const entries = (rowType) => targets.filter((r) => r.rowType === rowType).map((r) => ({ id: r.groupKey, name: r.groupKey }));
    return {
        name: targets.length === 1 ? `Guardrail for ${targets[0].name}` : `Guardrail for ${targets.length} AI tools`,
        applyToAllServers: false,
        selectedMcpServersV2: entries("service"),
        selectedAgentServersV2: entries("agent"),
        selectedLlmServersV2: entries("llm"),
    };
}

export function buildAgenticObserveChatMetadata(scope, data = {}) {
    return {
        type: "agentic_observe",
        data: {
            scope,
            ...data,
        },
    };
}

const agenticObserveApi = {
    async listUserAnalysis(startTime, endTime) {
        const resp = await request({
            url: "/api/listUserAnalysis",
            method: "post",
            data: { startTime: startTime || 0, endTime: endTime || 0 },
        });
        if (Array.isArray(resp)) return resp;
        if (Array.isArray(resp?.userAnalysisList)) return resp.userAnalysisList;
        return [];
    },

    async fetchCollectionStiBundle(apiCollectionId) {
        const id = typeof apiCollectionId === "string" ? parseInt(apiCollectionId, 10) : apiCollectionId;
        const [stiResp, apiResp, auditRows] = await Promise.all([
            observeApi.fetchApisFromStis(id),
            observeApi.fetchApiInfosForCollection(id),
            observeApi.fetchMcpAuditInfoByCollection(id),
        ]);
        const stiEndpoints = (stiResp?.list || []).map((x) => ({
            method: x?._id?.method,
            url: x?._id?.url,
        }));
        return {
            id,
            stiEndpoints,
            apiInfoList: apiResp?.apiInfoList || [],
            auditRows: auditRows || [],
        };
    },

    // Batch form of fetchCollectionStiBundle — 3 requests total (one per data type) regardless of how
    // many collection ids are passed, instead of 3 requests PER id. An agentic asset group can span
    // thousands of underlying collections, so the per-id form could fire thousands of concurrent
    // browser requests when a flyout opened (AgenticAssetFlyout.jsx). Returns a Map<id, bundle>.
    async fetchCollectionStiBundlesBatch(apiCollectionIds) {
        const ids = (apiCollectionIds || []).map((x) => (typeof x === "string" ? parseInt(x, 10) : x));
        if (!ids.length) return new Map();
        const [stiById, apiInfoById, auditById] = await Promise.all([
            observeApi.fetchApisFromStisBatch(ids),
            observeApi.fetchApiInfosForCollectionBatch(ids),
            observeApi.fetchMcpAuditInfoByCollectionBatch(ids),
        ]);
        const bundles = new Map();
        ids.forEach((id) => {
            const stiList = stiById[String(id)] || [];
            bundles.set(id, {
                id,
                stiEndpoints: stiList.map((x) => ({ method: x?._id?.method, url: x?._id?.url })),
                apiInfoList: apiInfoById[String(id)] || [],
                auditRows: auditById[String(id)] || [],
            });
        });
        return bundles;
    },

    // Tools/resources/prompts sourced from the collection's STI endpoints (for real url+method, used
    // to fetch sample traffic) classified by the MCP audit `type` field (the authoritative source for
    // tool/resource/prompt/server — same as the legacy Audit Data page), joined with apiInfoList for risk.
    async fetchMcpComponentsData(apiCollectionId) {
        const { id, stiEndpoints, apiInfoList, auditRows } = await this.fetchCollectionStiBundle(apiCollectionId);
        return buildMcpComponentsFromStis(stiEndpoints, apiInfoList, id, auditRows);
    },

    // Built-in tools on the agent host (/tool/*) — Claude Cowork, Claude CLI, etc.
    async fetchAgentBuiltinToolsData(apiCollectionId) {
        const { id, stiEndpoints, apiInfoList, auditRows } = await this.fetchCollectionStiBundle(apiCollectionId);
        return buildAgentBuiltinToolsFromStis(stiEndpoints, apiInfoList, id, auditRows);
    },

    async fetchSkillsFlyoutData(apiCollectionId, collection = null) {
        const id = typeof apiCollectionId === "string" ? parseInt(apiCollectionId, 10) : apiCollectionId;
        let coll = collection;
        const [apiResp, stiResp] = await Promise.all([
            observeApi.fetchApiInfosForCollection(id),
            observeApi.fetchApisFromStis(id),
        ]);
        if (!coll) {
            const resp = await observeApi.getAllCollectionsBasic();
            coll = (resp?.apiCollections || []).find((c) => c.id === id);
        }
        const stiEndpoints = (stiResp?.list || []).map((x) => ({ method: x?._id?.method, url: x?._id?.url }));
        return buildSkillsFlyoutData(coll, apiResp?.apiInfoList || [], stiEndpoints, id);
    },

};

export default agenticObserveApi;
