// Data for the Atlas weekly report, built only from existing dashboard APIs.
// Every call runs as Atlas: the page sets the dashboard category from ?category=ENDPOINT first.
import dashboardApi from '../dashboard/api'
import settingsApi from '../settings/api'
import discoveryApi from '../observe/atlas/discovery/discoveryApi'
import threatApi from '../threat_detection/api'
import { getRiskLevel } from '../observe/agentic/agenticPageBuilders'
import { getRecentActivityLabel, parseHostForDisplay } from '../threat_detection/utils/threatDashboardUtils'
import { loadGuardrailComplianceMap, resolveComplianceClauseMap } from '../threat_detection/utils/formatUtils'
import { DAY, WEEK, settle, whenLoaded } from '../weekly_report/shared'
const TREND_WEEKS = 8
const TOP_FINDINGS = 5
const NEW_TOOLS_ROWS = 4
const PAGE_SIZE = 500
const PAGE_LIMIT = 10000
const AGENT_MCP_CATEGORIES = new Set(['agents', 'mcp'])
const TYPE_LABEL = {
    agents: 'AI coding agent',
    mcp: 'MCP server',
    ide: 'AI coding agent',
    browser: 'Browser extension',
    skills: 'Skill',
}
const STATUS_LABEL = {
    APPROVED: 'Sanctioned',
    UNDER_REVIEW: 'Under review',
    UNAPPROVED: 'Unapproved',
    BLOCKED: 'Blocked',
}
const RISK_BANDS = [
    { max: 25, label: 'Low', severity: 'LOW' },
    { max: 50, label: 'Medium', severity: 'MEDIUM' },
    { max: 75, label: 'High', severity: 'HIGH' },
    { max: 100, label: 'Critical', severity: 'CRITICAL' },
]
const TOOL_RISK_LABEL = {
    CRITICAL: { label: 'Critical', severity: 'CRITICAL' },
    HIGH: { label: 'High', severity: 'HIGH' },
    MEDIUM: { label: 'Medium', severity: 'MEDIUM' },
    LOW: { label: 'Low', severity: 'LOW' },
}

/** Composite AI risk score (0–100). */
export function riskLabel(score) {
    if (score === null || score === undefined) return null
    return RISK_BANDS.find((b) => score <= b.max) || RISK_BANDS[RISK_BANDS.length - 1]
}

/** Tool inventory risk score (0–5), same bands as AI inventory. */
export function toolRiskLabel(score) {
    if (score === null || score === undefined) return null
    return TOOL_RISK_LABEL[getRiskLevel(score)] || TOOL_RISK_LABEL.LOW
}

async function fetchAllPagesWithTotal(fetchPage) {
    const rows = []
    let total = 0
    for (let skip = 0; skip < PAGE_LIMIT; skip += PAGE_SIZE) {
        const res = await fetchPage(skip, PAGE_SIZE)
        const page = res?.page || []
        total = Math.max(total, res?.total || 0)
        rows.push(...page)
        if (page.length < PAGE_SIZE || rows.length >= total) break
    }
    return { rows, total }
}

async function fetchAllPages(fetchPage) {
    return (await fetchAllPagesWithTotal(fetchPage)).rows
}

function addDistinctFrameworks(target, clauseMap) {
    Object.keys(clauseMap || {}).forEach((raw) => {
        const label = String(raw || '').trim()
        if (!label) return
        const key = label.toLowerCase()
        if (!target.has(key)) target.set(key, label)
    })
}

function buildAtlasCompliance(events, complianceMap, weekStart, weekEnd, totalAvailable) {
    const byFramework = new Map()
    let total = 0
    let thisWeek = 0

    ;(events || []).forEach((event) => {
        const matched = new Map()
        addDistinctFrameworks(matched, resolveComplianceClauseMap(event, true, {}, complianceMap))
        if (matched.size === 0) return

        const ts = event?.timestamp || event?.groupFirstDetectedAt || 0
        const inWeek = ts >= weekStart && ts <= weekEnd
        total += 1
        if (inWeek) thisWeek += 1

        matched.forEach((label, key) => {
            const entry = byFramework.get(key) || { label, total: 0, thisWeek: 0 }
            entry.total += 1
            if (inWeek) entry.thisWeek += 1
            byFramework.set(key, entry)
        })
    })

    const frameworks = Array.from(byFramework.values()).sort((a, b) =>
        (b.thisWeek - a.thisWeek)
        || (b.total - a.total)
        || a.label.localeCompare(b.label, undefined, { sensitivity: 'base' }))

    return {
        total,
        thisWeek,
        frameworks,
        truncated: totalAvailable > (events || []).length && (events || []).length >= PAGE_LIMIT,
        sampleLimit: PAGE_LIMIT,
    }
}

function kpiValue(summary, id) {
    return (summary?.kpis || []).find((k) => k.id === id)?.value ?? null
}

function kpiDelta(summary, id) {
    return (summary?.kpis || []).find((k) => k.id === id)?.delta ?? null
}

function emptySeverity() {
    return { CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0 }
}

/** categoryCounts from fetchCountBySeverity: [{ subCategory|severity, count }]. */
function severityFromCategoryCounts(resp) {
    if (!Array.isArray(resp.categoryCounts)) return null
    const counts = emptySeverity()
    resp.categoryCounts.forEach((item) => {
        const sev = String(item.subCategory || item.severity || '').toUpperCase()
        if (counts[sev] !== undefined) counts[sev] = item.count || 0
    })
    return counts
}

function toolsDiscoveredTrend(tools, weekStart) {
    const firstWeek = weekStart - (TREND_WEEKS - 1) * WEEK
    const buckets = Array.from({ length: TREND_WEEKS }, (_, i) => ({
        weekStart: firstWeek + i * WEEK,
        discovered: 0,
    }))
    ;(tools || []).forEach((tool) => {
        if (!AGENT_MCP_CATEGORIES.has(tool.category)) return
        const firstSeen = tool.firstSeen || 0
        if (firstSeen <= 0) return
        const idx = Math.floor((firstSeen - firstWeek) / WEEK)
        if (idx >= 0 && idx < TREND_WEEKS) buckets[idx].discovered += 1
    })
    return buckets
}

/** Active at or after week start, and already enrolled by week end. */
function countReporting(devices, start, end) {
    return (devices || []).filter((d) => {
        const hb = d.lastHeartbeat || 0
        const firstSeen = d.firstSeen || 0
        return hb >= start && (!firstSeen || firstSeen <= end)
    }).length
}

function countStale(devices, asOf, staleSeconds = 7 * DAY) {
    return (devices || []).filter((d) => {
        const hb = d.lastHeartbeat || 0
        return hb > 0 && hb < asOf - staleSeconds
    }).length
}

function countDiscoveredBy(tools, predicate, asOfEnd) {
    return (tools || []).filter((t) => predicate(t) && (t.firstSeen || 0) > 0 && t.firstSeen <= asOfEnd).length
}

function agentToolFromEvent(event) {
    const { agent } = parseHostForDisplay(event?.host)
    if (agent) return agent
    return event?.host || event?.url || ''
}

function mapViolation(event, asOf) {
    const ts = event?.timestamp || event?.groupFirstDetectedAt || 0
    return {
        name: getRecentActivityLabel(event),
        endpoint: agentToolFromEvent(event),
        severity: String(event?.severity || 'HIGH').toUpperCase(),
        status: event?.status || 'ACTIVE',
        openDays: ts ? Math.max(0, Math.floor((asOf - ts) / DAY)) : null,
    }
}

export async function fetchAtlasWeeklyReport(weekStart, canCall) {
    const weekEnd = weekStart + WEEK - 1
    const prevStart = weekStart - WEEK
    const prevEnd = weekStart - 1
    const asOf = weekEnd + 1

    const { data, errors } = await settle({
        postureSummary: [() => dashboardApi.fetchPostureSummary(weekStart, weekEnd), 'fetchPostureSummary'],
        compliance: [async () => {
            const [complianceMap, paged] = await Promise.all([
                loadGuardrailComplianceMap(true, { throwOnError: true }),
                fetchAllPagesWithTotal(async (skip, limit) => {
                    const resp = await threatApi.fetchSuspectSampleData(
                        skip, [], [], [], [], { detectedAt: -1 }, 0, weekEnd, [], limit, 'ACTIVE',
                        undefined, undefined, undefined, undefined, [], false,
                    )
                    return { page: resp?.maliciousEvents || [], total: resp?.total || 0 }
                }),
            ])
            return buildAtlasCompliance(paged.rows, complianceMap, weekStart, weekEnd, paged.total)
        }, 'fetchSuspectSampleData', 'fetchGuardrailComplianceInfos', 'fetchGuardrailPolicies'],
        devices: [() => fetchAllPages(async (skip, limit) => {
            const resp = await settingsApi.fetchAtlasDevices({ deviceScope: 'all', skip, limit, sortKey: 'lastHeartbeat', sortOrder: -1 })
            return { page: resp?.atlasRows || [], total: resp?.atlasTotal || 0 }
        }), 'fetchAtlasDevices'],
        tools: [() => fetchAllPages(async (skip, limit) => {
            const resp = await discoveryApi.fetchAtlasTools({ deviceScope: 'all', skip, limit, sortKey: 'firstSeen', sortOrder: -1 })
            return { page: resp?.tools || [], total: resp?.total || 0 }
        }), 'fetchAtlasTools'],
        guardrailThisWeek: [() => threatApi.fetchGuardrailActionCounts(weekStart, weekEnd, {}), 'fetchGuardrailActionCounts'],
        guardrailLastWeek: [() => threatApi.fetchGuardrailActionCounts(prevStart, prevEnd, {}), 'fetchGuardrailActionCounts'],
        openSeverity: [() => threatApi.fetchCountBySeverity(0, asOf, 'ACTIVE'), 'fetchCountBySeverity'],
        newSeverity: [() => threatApi.fetchCountBySeverity(weekStart, weekEnd), 'fetchCountBySeverity'],
        topViolations: [() => threatApi.fetchSuspectSampleData(
            0, [], [], [], [], {}, 0, asOf, [], TOP_FINDINGS, 'ACTIVE',
            undefined, undefined, undefined, undefined, [], true,
        ), 'fetchSuspectSampleData'],
    }, canCall)

    const summary = whenLoaded(data.postureSummary, (resp) => resp.response || resp)
    const { devices, tools } = data
    const agentMcp = whenLoaded(tools, (rows) => rows.filter((t) => AGENT_MCP_CATEGORIES.has(t.category)))
    const unsanctioned = whenLoaded(tools, (rows) =>
        rows.filter((t) => t.governable !== false && t.status === 'UNAPPROVED' && (t.firstSeen || 0) > 0 && t.firstSeen <= weekEnd))

    const newlyDiscovered = whenLoaded(agentMcp, (rows) =>
        rows
            .filter((t) => (t.firstSeen || 0) >= weekStart && t.firstSeen <= weekEnd)
            .sort((a, b) => (b.riskScore || 0) - (a.riskScore || 0) || (b.devices || 0) - (a.devices || 0))
            .slice(0, NEW_TOOLS_ROWS)
            .map((t) => ({
                name: t.name,
                type: TYPE_LABEL[t.category] || t.category,
                category: t.category,
                endpoints: t.devices ?? null,
                risk: toolRiskLabel(t.riskScore),
                status: STATUS_LABEL[t.status] || t.status,
            })))

    const topUnapproved = [...(unsanctioned || [])].sort((a, b) => (b.devices || 0) - (a.devices || 0))[0]
    const blockedTotal = (resp) => resp.total?.blocked ?? null

    return {
        weekStart,
        weekEnd,
        score: whenLoaded(summary, (loaded) => ({
            value: kpiValue(loaded, 'riskScore'),
            delta: kpiDelta(loaded, 'riskScore'),
        })),
        endpoints: {
            thisWeek: whenLoaded(devices, (rows) => countReporting(rows, weekStart, weekEnd)),
            lastWeek: whenLoaded(devices, (rows) => countReporting(rows, prevStart, prevEnd)),
            stale7d: whenLoaded(devices, (rows) => countStale(rows, asOf)),
        },
        discovery: {
            agentsMcp: whenLoaded(agentMcp, (rows) => countDiscoveredBy(rows, () => true, weekEnd)),
            agentsMcpLastWeek: whenLoaded(agentMcp, (rows) => countDiscoveredBy(rows, () => true, prevEnd)),
            unsanctioned: whenLoaded(unsanctioned, (rows) => rows.length),
            // Status is today's; vs last week approximates by firstSeen up to each week's end among today's unapproved.
            unsanctionedLastWeek: whenLoaded(unsanctioned, (rows) => rows.filter((t) => t.firstSeen <= prevEnd).length),
            newlyDiscovered,
            newMcp: newlyDiscovered?.find((t) => t.category === 'mcp') || null,
            topUnapproved: topUnapproved ? {
                name: topUnapproved.name,
                devices: topUnapproved.devices ?? 0,
            } : null,
            trend: whenLoaded(tools, (rows) => toolsDiscoveredTrend(rows, weekStart)),
        },
        guardrail: {
            blocked: whenLoaded(data.guardrailThisWeek, blockedTotal),
            blockedLastWeek: whenLoaded(data.guardrailLastWeek, blockedTotal),
        },
        findings: {
            open: whenLoaded(data.openSeverity, severityFromCategoryCounts),
            newThisWeek: whenLoaded(data.newSeverity, severityFromCategoryCounts),
            top: whenLoaded(data.topViolations, (resp) => (resp.maliciousEvents || []).map((e) => mapViolation(e, asOf))),
        },
        compliance: data.compliance,
        raw: data,
        errors,
    }
}
