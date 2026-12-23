import { CATEGORY_API_SECURITY, isApiSecurityCategory } from '@/apps/main/labelHelper'
import {
    DAY, WEEK, SEVERITIES, apiWeeklyReportFeatureGranted, reportAccess, isHidden, whenLoaded, openBySeverity, testsRun,
} from '../weekly_report/shared'
import dashboardApi from '../dashboard/api'
import issuesApi from '../issues/api'
import observeApi from '../observe/api'
import testingApi from '../testing/api'

export function apiWeeklyReportAccess() {
    const access = reportAccess('API', apiWeeklyReportFeatureGranted())
    const hasRole = isApiSecurityCategory() && access.hasRole
    return { ...access, hasRole, allowed: hasRole && access.allowed }
}

const count = (n) => Number.isFinite(n) && n >= 0 ? n : null
const endpointKey = ({ apiCollectionId, method, url }) => JSON.stringify([apiCollectionId, method, url])

// A failed or incomplete request must never turn into a zero or a "no tests" recommendation.
async function optional(load) {
    try { return await load() } catch { return null }
}

async function testCount(start) {
    const result = await testingApi.fetchCategoryWiseScores(start, start + WEEK - 1, CATEGORY_API_SECURITY, 'testing')
    const rows = Array.isArray(result) ? result : result?.categoryWiseScores
    if (!Array.isArray(rows) || rows.some((row) => count(row?.pass) === null || count(row?.fail) === null)) return null
    return testsRun(rows)
}

async function posture(now) {
    let snapshot = await dashboardApi.fetchPostureSnapshot(now - 30 * DAY, now)
    if (snapshot?.statsPending) {
        await new Promise((resolve) => setTimeout(resolve, 1500))
        snapshot = await dashboardApi.fetchPostureSnapshot(now - 30 * DAY, now)
    }
    return snapshot?.statsPending ? null : snapshot
}

// The issues API counts every status in the creation window even when we only request one row.
// The home trend groups by lastSeen, and the severity summary counts only currently open issues.
async function discoveries(start, severities) {
    const result = await issuesApi.fetchIssues(0, 1, ['OPEN'], [], severities, [], 'creationTime', -1, start, start + WEEK)
    const counts = [result?.openIssuesCount, result?.fixedIssuesCount, result?.ignoredIssuesCount]
    return counts.every((n) => count(n) !== null) ? counts.reduce((a, b) => a + b, 0) : null
}

async function discoveryTrend(weekStart) {
    const starts = Array.from({ length: 8 }, (_, i) => weekStart - (7 - i) * WEEK)
    const queries = [
        ...SEVERITIES.map((sev) => () => discoveries(weekStart, [sev])),
        ...starts.slice(0, -1).map((start) => () => discoveries(start, SEVERITIES)),
    ]
    // Keep the number of concurrent count queries bounded, including on large accounts.
    const counts = []
    for (let i = 0; i < queries.length; i += 3) {
        counts.push(...await Promise.all(queries.slice(i, i + 3).map(optional)))
    }
    const current = counts.slice(0, SEVERITIES.length)
    const total = current.includes(null) ? null : current.reduce((a, b) => a + b, 0)
    const values = [...counts.slice(SEVERITIES.length), total]
    return {
        newThisWeek: Object.fromEntries(SEVERITIES.map((sev, i) => [sev, current[i]])),
        trend: starts.map((start, i) => ({ weekStart: start, value: values[i] })),
    }
}

async function topFindings(end, canCall) {
    const result = await issuesApi.fetchIssues(0, 5, ['OPEN'], [], [], [], 'severity', -1, 0, end)
    if (!Array.isArray(result?.issues)) return null
    const types = [...new Set(result.issues.map((i) => i.id?.testSubCategory).filter(Boolean))]
    const metadata = types.length && canCall('fetchSubCategoriesByTestSubTypes') && await optional(() =>
        testingApi.fetchSubCategoriesByTestSubTypes(types, false, 0, types.length))
    const names = new Map((metadata?.subCategories || []).map((s) => [s.name, s.testName]))
    return result.issues.map(({ id, creationTime, severity, testRunIssueStatus }) => ({
        name: names.get(id?.testSubCategory) || id?.testSubCategory || 'Finding',
        endpoint: id?.apiInfoKey,
        severity,
        status: testRunIssueStatus,
        days: creationTime ? Math.max(0, Math.floor((end - creationTime) / DAY)) : null,
    }))
}

async function lastTest(weekEnd) {
    const result = await testingApi.fetchTestingDetails(0, weekEnd, 'endTimestamp', -1, 0, 10, {}, null, '')
    const ends = (result?.testingRuns || []).map((run) =>
        run.endTimestamp || result.latestTestingRunResultSummaries?.[run.hexId || run.id]?.endTimestamp)
    return Math.max(0, ...ends.filter((t) => t > 0 && t <= weekEnd)) || null
}

// Match the risk bands in the inventory table. A missing score is not a low score.
function risk(score) {
    if (!(score > 0)) return null
    if (score >= 4.5) return 'CRITICAL'
    if (score >= 4) return 'HIGH'
    return score >= 2.5 ? 'MEDIUM' : 'LOW'
}

async function inventoryChanges(start, recent, showSensitiveTypes) {
    const params = await optional(() => observeApi.fetchRecentParams(start, start + WEEK - 1))
    const rows = new Map()
    for (const api of recent?.endpoints || []) {
        if (api.id?.url) rows.set(endpointKey(api.id), { ...api.id, risk: risk(api.riskScore), change: 'New' })
    }
    // Confirm the discovery date before calling a new parameter an update. The same path
    // can exist under different HTTP methods and in different collections.
    const candidates = new Map()
    for (const param of params?.data?.endpoints || []) {
        if (!param.url || rows.has(endpointKey(param))) continue
        candidates.set(endpointKey(param), param)
        if (candidates.size === 4) break
    }
    const updates = await Promise.all([...candidates.values()].map((key) => optional(() => observeApi.fetchEndpoint(key))))
    const changed = updates.filter((api) => api?.id?.url && api.discoveredTimestamp > 0 && api.discoveredTimestamp < start)
    const selected = [...rows.values()].slice(0, changed.length ? 3 : 4)
    for (const api of changed) {
        if (selected.length === 4) break
        selected.push({ ...api.id, risk: risk(api.riskScore), change: 'Updated' })
    }
    if (!selected.length) {
        return recent?.endpoints && params?.data?.endpoints && updates.every((api) => api?.discoveredTimestamp > 0) ? [] : null
    }
    const sensitive = showSensitiveTypes && await optional(() => observeApi.fetchSensitiveParamsForEndpoints([...new Set(selected.map((r) => r.url))]))
    const fields = sensitive?.data?.endpoints
    return selected.map((row) => {
        const labels = fields?.filter((p) => endpointKey(p) === endpointKey(row))
            .map((p) => p.subType?.name || (typeof p.subType === 'string' ? p.subType : 'Sensitive'))
        return { ...row, sensitive: labels ? [...new Set(labels)].join(', ') || 'None' : null }
    })
}

export async function fetchApiWeeklyReport(weekStart, canCall) {
    // Calls this person can't make are not sent, and their values stay undefined (hidden).
    const load = async (fetchValue, ...actions) => (canCall(...actions) ? (await optional(fetchValue)) ?? null : undefined)
    const end = weekStart + WEEK // exclusive Monday boundary in UTC
    const weekEnd = end - 1
    const now = Math.floor(Date.now() / 1000)
    // The inventory table uses strict lower and upper bounds, while score and parameter APIs include both.
    const recent = (start, limit) => observeApi.loadRecentEndpoints(start - 1, start + WEEK, 0, limit, {}, {}, '')
    const [tests, previousTests, inventory, current, snapshot, added, previous, open, top] = await Promise.all([
        load(() => testCount(weekStart), 'fetchCategoryWiseScores'),
        load(() => testCount(weekStart - WEEK), 'fetchCategoryWiseScores'),
        load(() => dashboardApi.fetchEndpointsCount(weekStart - 1, weekEnd), 'fetchEndpointsCount'),
        load(() => dashboardApi.fetchEndpointsCount(weekEnd, now), 'fetchEndpointsCount'),
        load(() => posture(now), 'fetchPostureSnapshot'),
        load(() => recent(weekStart, 4), 'loadRecentEndpoints'),
        load(() => recent(weekStart - WEEK, 1), 'loadRecentEndpoints'),
        load(() => testingApi.fetchSeverityInfoForIssues({ filterStatus: ['OPEN'] }, [], end), 'fetchSeverityInfoForIssues'),
        load(() => topFindings(end, canCall), 'fetchAllIssues'),
    ])
    const newCount = whenLoaded(inventory, (resp) => count(resp.newCount))
    const openCounts = whenLoaded(open, (resp) => (resp.severityInfo ? openBySeverity(resp.severityInfo) : null))
    const visible = [tests, newCount, openCounts].filter((value) => !isHidden(value))
    if (visible.length > 0 && visible.every((value) => value === null)) {
        throw new Error('Weekly metrics are unavailable. Please try again.')
    }
    const total = count(current?.newCount) ?? count(snapshot?.apiStatsEnd?.totalAPIs)
    const tested = count(snapshot?.apiStatsEnd?.apisTestedInLookBackPeriod)
    const showSensitiveTypes = canCall('fetchSensitiveParamsForEndpoints')
    const [findings, changes, lastRun] = await Promise.all([
        tests === 0 || !canCall('fetchAllIssues') ? {} : discoveryTrend(weekStart),
        load(() => inventoryChanges(weekStart, added, showSensitiveTypes), 'loadRecentEndpoints', 'fetchRecentParams', 'getSingleEndpoint'),
        tests === 0 ? load(() => lastTest(weekEnd), 'retrieveAllCollectionTests') : null,
    ])
    return {
        weekStart, weekEnd, tests, previousTests, lastRun,
        inventory: newCount, previousInventory: whenLoaded(inventory, (resp) => count(resp.oldCount)),
        added: whenLoaded(added, (resp) => count(resp.totalCount)), previousAdded: whenLoaded(previous, (resp) => count(resp.totalCount)),
        sensitive: whenLoaded(snapshot, (resp) => count(resp.actionItemCounts?.sensitiveApis)),
        coverage: isHidden(snapshot) ? undefined
            : total && tested !== null ? Number(Math.min(100, 100 * tested / total).toFixed(2)) : null,
        coverageTotal: total,
        findings: { ...findings, open: openCounts, top },
        showSensitiveTypes,
        changes,
    }
}
