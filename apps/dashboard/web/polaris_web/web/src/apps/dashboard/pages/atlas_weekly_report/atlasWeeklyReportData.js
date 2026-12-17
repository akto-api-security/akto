// Data for the Atlas weekly report, built only from existing dashboard APIs.
// Every call runs as Atlas: the page sets the dashboard category from ?category=ENDPOINT first.
import dashboardApi from '../dashboard/api'
import settingsApi from '../settings/api'
import discoveryApi from '../observe/atlas/discovery/discoveryApi'
import threatApi from '../threat_detection/api'
import testingApi from '../testing/api'
import issuesApi from '../issues/api'
import { getRiskLevel } from '../observe/agentic/agenticPageBuilders'
import { DAY, WEEK, SEVERITIES, settle, resolveWeekStart } from '../weekly_report/shared'

export { DAY, WEEK, SEVERITIES, resolveWeekStart }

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

async function fetchAllPages(fetchPage) {
    const rows = []
    for (let skip = 0; skip < PAGE_LIMIT; skip += PAGE_SIZE) {
        const { page, total } = await fetchPage(skip, PAGE_SIZE)
        rows.push(...page)
        if (page.length < PAGE_SIZE || rows.length >= total) break
    }
    return rows
}

function kpiValue(summary, id) {
    return (summary?.kpis || []).find((k) => k.id === id)?.value ?? null
}

function kpiDelta(summary, id) {
    return (summary?.kpis || []).find((k) => k.id === id)?.delta ?? null
}

function openBySeverity(severityInfo) {
    const counts = { CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0 }
    Object.values(severityInfo || {}).forEach((bySeverity) => {
        Object.entries(bySeverity || {}).forEach(([sev, n]) => {
            if (counts[sev] !== undefined) counts[sev] += n || 0
        })
    })
    return counts
}

function emptySeverity() {
    return { CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0 }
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

export async function fetchAtlasWeeklyReport(weekStart) {
    const weekEnd = weekStart + WEEK - 1
    const prevStart = weekStart - WEEK
    const prevEnd = weekStart - 1
    const now = Math.floor(Date.now() / 1000)
    const asOf = weekEnd + 1

    const newIssuesCalls = {}
    SEVERITIES.forEach((sev) => {
        newIssuesCalls['newIssues_' + sev] = () =>
            issuesApi.fetchIssues(0, 1, ['OPEN'], [], [sev], [], 'severity', -1, weekStart, weekEnd + 1)
    })

    const { data, errors } = await settle({
        postureSummary: () => dashboardApi.fetchPostureSummary(weekStart, weekEnd),
        devices: () => fetchAllPages(async (skip, limit) => {
            const resp = await settingsApi.fetchAtlasDevices({ deviceScope: 'all', skip, limit, sortKey: 'lastHeartbeat', sortOrder: -1 })
            return { page: resp?.atlasRows || [], total: resp?.atlasTotal || 0 }
        }),
        tools: () => fetchAllPages(async (skip, limit) => {
            const resp = await discoveryApi.fetchAtlasTools({ deviceScope: 'all', skip, limit, sortKey: 'firstSeen', sortOrder: -1 })
            return { page: resp?.tools || [], total: resp?.total || 0 }
        }),
        shieldStats: () => settingsApi.fetchEndpointShieldStats({ deviceScope: 'all' }),
        guardrailThisWeek: () => threatApi.fetchGuardrailActionCounts(weekStart, weekEnd, {}),
        guardrailLastWeek: () => threatApi.fetchGuardrailActionCounts(prevStart, prevEnd, {}),
        openSeverity: () => testingApi.fetchSeverityInfoForIssues({ filterStatus: ['OPEN'] }, [], asOf),
        topFindings: () => issuesApi.fetchIssues(0, TOP_FINDINGS, ['OPEN'], [], [], [], 'severity', -1, 0, asOf),
        ...newIssuesCalls,
    })

    const subTypes = [...new Set((data.topFindings?.issues || []).map((i) => i.id?.testSubCategory).filter(Boolean))]
    let subCategoryMap = {}
    if (subTypes.length > 0) {
        try {
            const resp = await testingApi.fetchSubCategoriesByTestSubTypes(subTypes, false, 0, subTypes.length)
            ;(resp?.subCategories || []).forEach((x) => { subCategoryMap[x.name] = x })
        } catch (e) {
            errors.subCategories = e?.message || String(e)
        }
    }

    const summary = data.postureSummary?.response || data.postureSummary || {}
    const devicesUnavailable = Boolean(errors.devices)
    const toolsUnavailable = Boolean(errors.tools)
    const devices = devicesUnavailable ? null : (data.devices || [])
    const tools = toolsUnavailable ? null : (data.tools || [])
    const agentMcp = tools ? tools.filter((t) => AGENT_MCP_CATEGORIES.has(t.category)) : null

    const endpointsThisWeek = devices ? countReporting(devices, weekStart, weekEnd) : null
    const endpointsLastWeek = devices ? countReporting(devices, prevStart, prevEnd) : null
    const agentsMcpThis = agentMcp ? countDiscoveredBy(agentMcp, () => true, weekEnd) : null
    const agentsMcpLast = agentMcp ? countDiscoveredBy(agentMcp, () => true, prevEnd) : null
    const unsanctioned = tools
        ? tools.filter((t) => t.governable !== false && t.status === 'UNAPPROVED' && (t.firstSeen || 0) > 0 && t.firstSeen <= weekEnd)
        : null
    const unsanctionedThis = unsanctioned ? unsanctioned.length : null
    // Status is today's; vs last week approximates by firstSeen up to each week's end among today's unapproved.
    const unsanctionedLast = unsanctioned
        ? unsanctioned.filter((t) => t.firstSeen <= prevEnd).length
        : null

    const newBySeverity = emptySeverity()
    SEVERITIES.forEach((sev) => {
        const r = data['newIssues_' + sev]
        newBySeverity[sev] = r
            ? (r.openIssuesCount || 0) + (r.fixedIssuesCount || 0) + (r.ignoredIssuesCount || 0)
            : null
    })

    const newlyDiscovered = agentMcp
        ? agentMcp
            .filter((t) => (t.firstSeen || 0) >= weekStart && t.firstSeen <= weekEnd)
            .sort((a, b) => (b.riskScore || 0) - (a.riskScore || 0) || (b.devices || 0) - (a.devices || 0))
            .slice(0, NEW_TOOLS_ROWS)
            .map((t) => ({
                name: t.name,
                type: TYPE_LABEL[t.category] || t.category,
                category: t.category,
                endpoints: t.devices ?? null,
                riskScore: t.riskScore ?? null,
                risk: toolRiskLabel(t.riskScore),
                status: STATUS_LABEL[t.status] || t.status,
                statusKey: t.status,
            }))
        : null

    const topUnapproved = unsanctioned
        ? ([...unsanctioned].sort((a, b) => (b.devices || 0) - (a.devices || 0))[0] || null)
        : null
    const newMcp = newlyDiscovered ? (newlyDiscovered.find((t) => t.category === 'mcp') || null) : null

    return {
        weekStart,
        weekEnd,
        generatedAt: now,
        score: {
            value: kpiValue(summary, 'riskScore'),
            delta: kpiDelta(summary, 'riskScore'),
        },
        endpoints: {
            thisWeek: endpointsThisWeek,
            lastWeek: endpointsLastWeek,
            managed: devicesUnavailable
                ? null
                : (data.shieldStats?.deviceStats?.managedDevices
                    ?? data.shieldStats?.managedDevices
                    ?? devices.length),
            stale7d: devices ? countStale(devices, asOf) : null,
        },
        discovery: {
            agentsMcp: agentsMcpThis,
            agentsMcpLastWeek: agentsMcpLast,
            unsanctioned: unsanctionedThis,
            unsanctionedLastWeek: unsanctionedLast,
            newlyDiscovered,
            newMcp,
            topUnapproved: topUnapproved ? {
                name: topUnapproved.name,
                devices: topUnapproved.devices ?? 0,
                employees: topUnapproved.employees ?? topUnapproved.users?.length ?? 0,
            } : null,
            trend: tools ? toolsDiscoveredTrend(tools, weekStart) : null,
        },
        guardrail: {
            blocked: data.guardrailThisWeek?.total?.blocked ?? null,
            blockedLastWeek: data.guardrailLastWeek?.total?.blocked ?? null,
        },
        findings: {
            open: data.openSeverity ? openBySeverity(data.openSeverity.severityInfo) : null,
            newThisWeek: newBySeverity,
            top: (data.topFindings?.issues || []).map((issue) => {
                const sc = subCategoryMap[issue.id?.testSubCategory]
                const endpoint = issue.id?.apiInfoKey
                    ? `${issue.id.apiInfoKey.method} ${issue.id.apiInfoKey.url}`
                    : ''
                return {
                    name: sc?.testName || issue.id?.testSubCategory,
                    endpoint,
                    severity: issue.severity,
                    status: issue.testRunIssueStatus,
                    openDays: issue.creationTime ? Math.max(0, Math.floor((asOf - issue.creationTime) / DAY)) : null,
                }
            }),
        },
        raw: data,
        errors,
    }
}
