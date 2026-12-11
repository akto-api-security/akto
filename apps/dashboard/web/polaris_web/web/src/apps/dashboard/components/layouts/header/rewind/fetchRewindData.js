import request from '@/util/request';
import { CATEGORY_API_SECURITY, CATEGORY_AGENTIC_SECURITY, CATEGORY_ENDPOINT_SECURITY, CATEGORY_DAST } from '../../../../../main/labelHelper';
import { REWIND_YEAR } from './rewindSeason';

// Builds the Rewind video's data (see video/data.ts) from the account's existing dashboard endpoints.
// Each product is fetched with its own x-context-source, so the page behind the overlay keeps its category.
// A product whose headline number is 0 is left out, and so is any stat whose call fails, times out,
// is not allowed for this account, or answers in a shape we don't expect: the video plays with what is left.
//
// Kept light on the backend: products load one after another (at most 4 calls at a time), no call
// scans the account's whole history, and a complete result is cached for the browser tab, so
// reopening or replaying the Rewind sends nothing.

// set per load; closing the overlay aborts whatever is still in flight
let signal;
const post = (contextSource, url, data) =>
    request({ url, method: 'post', data, contextSource, signal, timeout: 20000, suppressErrorToast: true });

// any value -> a whole number >= 0 (0 for missing, negative or non-numeric)
const num = (x) => {
    const n = typeof x === 'string' ? Number(x) : x;
    return typeof n === 'number' && Number.isFinite(n) && n > 0 ? Math.round(n) : 0;
};
const pos = (x) => num(x) || undefined;
const list = (x) => (Array.isArray(x) ? x : []);
const text = (x, max = 40) => {
    const t = (typeof x === 'string' || typeof x === 'number') ? String(x).trim() : '';
    return t.length > max ? `${t.slice(0, max - 1).trimEnd()}…` : t;
};
// why a product is left out, for whoever opens the browser console after an empty Rewind
const dropped = (product, reason) => {
    // eslint-disable-next-line no-console
    console.info(`[Rewind] ${product} left out: ${reason}`);
    return undefined;
};
const sum = (rows) => list(rows).reduce((s, r) => s + num(r?.count), 0);
const ranked = (rows, label, value) => {
    const out = list(rows).map((r) => ({ label: text(r?.[label]), value: num(r?.[value]) })).filter((r) => r.label && r.value > 0).slice(0, 5);
    return out.length ? out : undefined;
};
const severity = (s) => {
    const v = { critical: num(s?.critical), high: num(s?.high), medium: num(s?.medium), low: num(s?.low) };
    return v.critical + v.high + v.medium + v.low ? v : undefined;
};
// settles every call; a failed one reads as undefined (and keeps this load out of the cache)
let failed = false;
const settle = async (calls) => (await Promise.allSettled(calls)).map((r) => {
    if (r.status === 'fulfilled') return r.value;
    failed = true;
    return undefined;
});

const CACHE_TTL_MS = 6 * 60 * 60 * 1000;
// bump the version when what a Rewind contains changes, so tabs don't replay an older answer
const cacheKey = (categories) => `akto-rewind:v2:${window.ACTIVE_ACCOUNT || ''}:${REWIND_YEAR}:${list(categories).join(',')}`;
const readCache = (key) => {
    try {
        const hit = JSON.parse(window.sessionStorage.getItem(key));
        return hit && Date.now() - hit.at < CACHE_TTL_MS ? hit.data : undefined;
    } catch (e) {
        return undefined;
    }
};
const writeCache = (key, data) => {
    try {
        window.sessionStorage.setItem(key, JSON.stringify({ at: Date.now(), data }));
    } catch (e) {
        // storage full or blocked: the Rewind still plays, it just loads again next time
    }
};

const api = async (start, end) => {
    const ctx = 'API';
    // fetchRewindStats: this year's counts only, from indexed counts (no documents loaded on the server)
    const [stats, tests] = await settle([
        post(ctx, '/api/fetchRewindStats', { startTimestamp: start, endTimestamp: end }),
        post(ctx, '/api/getAllTestsCountMap', { startTimestamp: start, endTimestamp: end, filters: {} }),
    ]);
    if (!stats) return dropped('API Security', 'api/fetchRewindStats failed');
    const apis = pos(stats.apisTotal);
    if (!apis) return dropped('API Security', 'no APIs in the inventory');
    const newApis = pos(stats.apis);
    return {
        apis,
        newApis: newApis && newApis < apis ? newApis : undefined,
        sensitiveApis: pos(stats?.sensitiveApis),
        testsRun: pos(tests?.allTestRuns),
        issues: severity(stats?.issuesBySeverity),
        topIssues: ranked(stats?.topIssues, 'label', 'count'),
        fixed: pos(stats?.fixed),
        // API threat detection reports detections, not blocks, so attacksBlocked stays empty
    };
};

const argus = async (start, end) => {
    const ctx = 'AGENTIC';
    const [overview, stats, actions, policies] = await settle([
        post(ctx, '/api/fetchArgusDiscoveryOverview', { startTimestamp: start, endTimestamp: end, environment: '' }),
        post(ctx, '/api/fetchArgusStats', { startTime: start, endTime: end }),
        post(ctx, '/api/fetchGuardrailActionCounts', { startTimestamp: start, endTimestamp: end, filters: {} }),
        post(ctx, '/api/fetchGuardrailTopPolicies', { startTimestamp: start, endTimestamp: end, filters: {}, skip: 0, limit: 5 }),
    ]);
    const kpis = overview?.kpis;
    const agents = pos(kpis?.agents?.value);
    if (!agents) return dropped('Argus', overview ? 'no AI agents discovered' : 'api/fetchArgusDiscoveryOverview failed');
    return {
        agents,
        mcpServers: pos(kpis?.mcpServers?.value),
        shadowAi: pos(kpis?.shadowAi?.value),
        traces: pos(stats?.aggTotalSpans),
        guardrailBlocks: pos(actions?.total?.blocked),
        topRisks: ranked(policies?.rows, 'name', 'count'),
    };
};

const atlas = async (start, end) => {
    const ctx = 'ENDPOINT';
    const [overview, devices, actions] = await settle([
        post(ctx, '/api/fetchAtlasDiscoveryOverview', { deviceScope: 'all' }),
        post(ctx, '/api/fetchAtlasOverview', { deviceScope: 'all', startTimestamp: start, endTimestamp: end }),
        post(ctx, '/api/fetchGuardrailActionCounts', { startTimestamp: start, endTimestamp: end, filters: {} }),
    ]);
    const aiTools = pos(sum(overview?.tiles?.categories));
    if (!aiTools) return dropped('Atlas', overview ? 'no AI tools discovered' : 'api/fetchAtlasDiscoveryOverview failed');
    return {
        aiTools,
        devices: pos(devices?.atlasOverview?.deviceCount),
        topTools: ranked(overview?.adoption, 'name', 'employees'),
        riskyTools: pos(overview?.statusCounts?.UNAPPROVED),
        blocked: pos(actions?.total?.blocked),
        alerted: pos(actions?.total?.alerted),
    };
};

const dast = async (start, end) => {
    const ctx = 'DAST';
    const [runs, stats] = await settle([
        post(ctx, '/api/fetchAllDastScans', {}),
        post(ctx, '/api/fetchRewindStats', { startTimestamp: start, endTimestamp: end }),
    ]);
    // pages crawled are only available as every crawled URL of every scan, too heavy to fetch: count scans
    const scans = list(runs).filter((r) => r?.crawlId && num(r.startTimestamp) >= start && num(r.startTimestamp) <= end).length;
    if (!scans) return dropped('DAST', runs ? `no DAST scans in ${REWIND_YEAR}` : 'api/fetchAllDastScans failed');
    return {
        scans,
        vulns: severity(stats?.issuesBySeverity),
        topVuln: text(list(stats?.topIssues)[0]?.label) || undefined,
        fixed: pos(stats?.fixed),
    };
};

const PRODUCTS = [
    ['api', CATEGORY_API_SECURITY, api],
    ['argus', CATEGORY_AGENTIC_SECURITY, argus],
    ['atlas', CATEGORY_ENDPOINT_SECURITY, atlas],
    ['dast', CATEGORY_DAST, dast],
];

/** categories: the dashboard categories this user can open. Resolves to null when there is nothing to show. */
const fetchRewindData = async (categories, abortSignal) => {
    const key = cacheKey(categories);
    const cached = readCache(key);
    if (cached !== undefined) return cached;

    signal = abortSignal;
    failed = false;
    const start = Date.UTC(REWIND_YEAR, 0, 1) / 1000;
    const end = Math.min(Math.floor(Date.now() / 1000), Date.UTC(REWIND_YEAR + 1, 0, 1) / 1000 - 1);
    const wanted = PRODUCTS.filter(([, category]) => list(categories).includes(category));
    // one product at a time, so a single open never sends more than 4 calls at once
    const blocks = [];
    for (const [, , load] of wanted) {
        if (signal?.aborted) return null;
        blocks.push((await settle([load(start, end)]))[0]);
    }

    const data = { client: text(window.ACCOUNT_NAME, 60) || 'Your team', year: REWIND_YEAR };
    wanted.forEach(([k], i) => {
        if (blocks[i]) data[k] = blocks[i];
    });
    const result = wanted.some(([k]) => data[k]) ? data : null;
    // cache only a complete answer: one with a failed call is fetched again next time
    if (!failed && !signal?.aborted) writeCache(key, result);
    return result;
};

export default fetchRewindData;
