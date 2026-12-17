// Data for the Argus weekly report, built only from existing dashboard APIs.
// Every call runs as Argus: the page sets the dashboard category from ?category=AGENTIC first.
import dashboardApi from '../dashboard/api'
import threatApi from '../threat_detection/api'
import testingApi from '../testing/api'
import issuesApi from '../issues/api'
import func from '@/util/func'

export const DAY = 24 * 60 * 60
export const WEEK = 7 * DAY
export const SEVERITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW']
const TREND_WEEKS = 8
const TOP_FINDINGS = 5
const RUNS_TO_SCAN = 10
const REDTEAM_DASHBOARD_CATEGORY = 'Agentic Security'
const PROMPT_INJECTION_FILTER = { subCategory: ['PromptInjection'] }

// The weekly report is for admins of accounts with the ARGUS_WEEKLY_REPORT feature, like the email.
// Checked on both pages that show it: the dashboard view and the print route the email is printed from.
export function weeklyReportAccess() {
    const isAdmin = window.USER_ROLE === 'ADMIN'
    const featureGranted = func.checkForFeatureSaas('ARGUS_WEEKLY_REPORT')
    return { isAdmin, featureGranted, allowed: isAdmin && featureGranted }
}

// The Monday (00:00 UTC) of the week given as YYYY-MM-DD, or of last week when none is given.
// The weekly email covers the week that ended the night before it is sent.
export function resolveWeekStart(weekParam) {
    if (weekParam) {
        const parsed = Date.parse(weekParam + 'T00:00:00Z')
        if (!isNaN(parsed)) {
            const day = new Date(parsed).getUTCDay() // 0 = Sunday
            return parsed / 1000 - ((day + 6) % 7) * DAY
        }
    }
    const now = new Date()
    const todayStart = Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate()) / 1000
    const thisMonday = todayStart - ((now.getUTCDay() + 6) % 7) * DAY
    return thisMonday - WEEK
}

// Runs every call even if some fail, so one missing source doesn't blank the report.
async function settle(calls) {
    const keys = Object.keys(calls)
    const results = await Promise.allSettled(keys.map((k) => calls[k]()))
    const data = {}
    const errors = {}
    results.forEach((r, i) => {
        if (r.status === 'fulfilled') data[keys[i]] = r.value
        else errors[keys[i]] = r.reason?.message || r.reason?.response?.data?.actionErrors?.[0] || String(r.reason)
    })
    return { data, errors }
}

const sum = (arr) => arr.reduce((a, b) => a + (b || 0), 0)
const guardrailTotal = (t) => (t ? (t.blocked || 0) + (t.alerted || 0) + (t.flagged || 0) : 0)
// pass + fail. Not skip: the backend counts a result as skipped whenever it has an errors list, even an
// empty one, so skip overlaps pass.
export const testsRun = (rows) => sum((rows || []).map((r) => (r.pass || 0) + (r.fail || 0)))
// fetchCategoryWiseScores returns the rows as the JSON root.
const scoreRows = (resp) => (Array.isArray(resp) ? resp : resp?.categoryWiseScores || [])

export function openBySeverity(severityInfo) {
    const counts = { CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0 }
    Object.values(severityInfo || {}).forEach((bySeverity) => {
        Object.entries(bySeverity || {}).forEach(([sev, n]) => {
            if (counts[sev] !== undefined) counts[sev] += n || 0
        })
    })
    return counts
}

// Adds the guardrail's per-day blocked counts into 8 weekly buckets ending with the report week.
function weeklyBlocked(days, weekStart) {
    const firstWeek = weekStart - (TREND_WEEKS - 1) * WEEK
    const buckets = Array.from({ length: TREND_WEEKS }, (_, i) => ({ weekStart: firstWeek + i * WEEK, blocked: 0 }))
    ;(days || []).forEach((d) => {
        const idx = Math.floor((d.ts - firstWeek) / WEEK)
        if (idx >= 0 && idx < TREND_WEEKS) buckets[idx].blocked += d.blocked || 0
    })
    return buckets
}

// Groups red-team results (per test) into their test categories for this week and last week.
function categoryRows(thisWeek, lastWeek, subCategoryMap) {
    const groupOf = (testSubType) => {
        const sc = subCategoryMap[testSubType]
        return sc?.superCategory?.displayName || sc?.superCategory?.name || testSubType
    }
    const rows = {}
    const add = (list, key) => (list || []).forEach((r) => {
        const name = groupOf(r.categoryName)
        rows[name] = rows[name] || { name, run: 0, failed: 0, lastRun: 0, lastFailed: 0 }
        const run = (r.pass || 0) + (r.fail || 0)
        if (key === 'this') { rows[name].run += run; rows[name].failed += r.fail || 0 }
        else { rows[name].lastRun += run; rows[name].lastFailed += r.fail || 0 }
    })
    add(thisWeek, 'this')
    add(lastWeek, 'last')
    return Object.values(rows)
        .filter((r) => r.run > 0)
        .map((r) => ({
            ...r,
            passRate: r.run ? Math.round(((r.run - r.failed) / r.run) * 100) : null,
            lastPassRate: r.lastRun ? Math.round(((r.lastRun - r.lastFailed) / r.lastRun) * 100) : null,
        }))
        .sort((a, b) => b.failed - a.failed || b.run - a.run)
}

function kpiValue(summary, id) {
    return (summary?.kpis || []).find((k) => k.id === id)?.value ?? null
}

export async function fetchArgusWeeklyReport(weekStart) {
    const weekEnd = weekStart + WEEK - 1 // Sunday 23:59:59 UTC
    const prevStart = weekStart - WEEK
    const prevEnd = weekStart - 1
    const trendStart = weekStart - (TREND_WEEKS - 1) * WEEK
    const now = Math.floor(Date.now() / 1000)
    // Everything that is a state rather than a count over the week is read as of the end of the week,
    // so the report describes one moment, whenever it is opened.
    const asOf = weekEnd + 1

    const newIssuesCalls = {}
    SEVERITIES.forEach((sev) => {
        // One row is enough: the counts come back for every status, filtered by severity and creation time.
        newIssuesCalls['newIssues_' + sev] = () =>
            issuesApi.fetchIssues(0, 1, ['OPEN'], [], [sev], [], 'severity', -1, weekStart, weekEnd + 1)
    })

    const { data, errors } = await settle({
        postureSummary: () => dashboardApi.fetchArgusPostureSummary(weekStart, weekEnd, null, weekEnd),
        guardrailThisWeek: () => threatApi.fetchGuardrailActionCounts(weekStart, weekEnd, {}),
        guardrailLastWeek: () => threatApi.fetchGuardrailActionCounts(prevStart, prevEnd, {}),
        promptInjectionThisWeek: () => threatApi.fetchGuardrailActionCounts(weekStart, weekEnd, PROMPT_INJECTION_FILTER),
        promptInjectionLastWeek: () => threatApi.fetchGuardrailActionCounts(prevStart, prevEnd, PROMPT_INJECTION_FILTER),
        guardrailTrend: () => threatApi.fetchGuardrailActionCounts(trendStart, weekEnd, {}),
        topPolicies: () => threatApi.fetchGuardrailTopPolicies(weekStart, weekEnd, {}, 0, 3),
        redTeamThisWeek: () => testingApi.fetchCategoryWiseScores(weekStart, weekEnd, REDTEAM_DASHBOARD_CATEGORY, 'redteaming'),
        redTeamLastWeek: () => testingApi.fetchCategoryWiseScores(prevStart, prevEnd, REDTEAM_DASHBOARD_CATEGORY, 'redteaming'),
        // Open findings found before the week ended. Their status is today's: one fixed since then is not counted.
        openSeverity: () => testingApi.fetchSeverityInfoForIssues({ filterStatus: ['OPEN'] }, [], asOf),
        topFindings: () => issuesApi.fetchIssues(0, TOP_FINDINGS, ['OPEN'], [], [], [], 'severity', -1, 0, asOf),
        // Runs scheduled before the week ended, newest finish first; the first one that finished in time is used.
        lastRun: () => testingApi.fetchTestingDetails(0, weekEnd, 'endTimestamp', -1, 0, RUNS_TO_SCAN, {}, null, ''),
        ...newIssuesCalls,
    })

    // Test names and categories for the red-team rows and the top findings.
    const subTypes = [...new Set([
        ...scoreRows(data.redTeamThisWeek).map((r) => r.categoryName),
        ...scoreRows(data.redTeamLastWeek).map((r) => r.categoryName),
        ...(data.topFindings?.issues || []).map((i) => i.id?.testSubCategory),
    ].filter(Boolean))]
    let subCategoryMap = {}
    if (subTypes.length > 0) {
        try {
            const resp = await testingApi.fetchSubCategoriesByTestSubTypes(subTypes, false, 0, subTypes.length)
            ;(resp?.subCategories || []).forEach((x) => { subCategoryMap[x.name] = x })
        } catch (e) {
            errors.subCategories = e?.message || String(e)
        }
    }

    // The action returns its `response` object as the JSON root.
    const summary = data.postureSummary?.response || data.postureSummary || {}
    const score = summary.postureScore || {}
    const redThis = scoreRows(data.redTeamThisWeek)
    const redLast = scoreRows(data.redTeamLastWeek)

    const newBySeverity = {}
    SEVERITIES.forEach((sev) => {
        const r = data['newIssues_' + sev]
        newBySeverity[sev] = r ? (r.openIssuesCount || 0) + (r.fixedIssuesCount || 0) + (r.ignoredIssuesCount || 0) : null
    })

    const runEnd = (run) => run.endTimestamp || data.lastRun?.latestTestingRunResultSummaries?.[run.hexId || run.id]?.endTimestamp || 0
    const latestRun = (data.lastRun?.testingRuns || []).find((run) => runEnd(run) > 0 && runEnd(run) < asOf) || null

    return {
        weekStart,
        weekEnd,
        generatedAt: now,
        // The posture score exactly as the posture page shows it: higher = more risk.
        score: {
            value: score.value ?? null,
            delta: score.delta ?? null,
            deltaTone: score.deltaTone || null,
            trend: score.trend || [],
            agentsScored: score.agentsScored ?? null,
            agentsWithNoSignal: score.agentsWithNoSignal ?? null,
        },
        agents: {
            total: kpiValue(summary, 'assets'),
            coveragePercent: kpiValue(summary, 'protectionCoverage'),
            highRisk: kpiValue(summary, 'highRiskAgents'),
        },
        redTeam: {
            testsRun: testsRun(redThis),
            testsRunLastWeek: testsRun(redLast),
            failed: sum(redThis.map((r) => r.fail)),
            categories: categoryRows(redThis, redLast, subCategoryMap),
        },
        promptInjection: {
            blocked: data.promptInjectionThisWeek?.total?.blocked ?? null,
            blockedLastWeek: data.promptInjectionLastWeek?.total?.blocked ?? null,
        },
        guardrail: {
            violations: data.guardrailThisWeek ? guardrailTotal(data.guardrailThisWeek.total) : null,
            violationsLastWeek: data.guardrailLastWeek ? guardrailTotal(data.guardrailLastWeek.total) : null,
            thisWeek: data.guardrailThisWeek?.total || null,
            trend: data.guardrailTrend ? weeklyBlocked(data.guardrailTrend.days, weekStart) : [],
            topPolicies: data.topPolicies?.rows || [],
        },
        findings: {
            open: data.openSeverity ? openBySeverity(data.openSeverity.severityInfo) : null,
            newThisWeek: newBySeverity,
            top: (data.topFindings?.issues || []).map((issue) => {
                const sc = subCategoryMap[issue.id?.testSubCategory]
                return {
                    name: sc?.testName || issue.id?.testSubCategory,
                    category: sc?.superCategory?.displayName || '',
                    apiCollectionId: issue.id?.apiInfoKey?.apiCollectionId,
                    endpoint: issue.id?.apiInfoKey ? `${issue.id.apiInfoKey.method} ${issue.id.apiInfoKey.url}` : '',
                    severity: issue.severity,
                    status: issue.testRunIssueStatus,
                    openDays: issue.creationTime ? Math.max(0, Math.floor((asOf - issue.creationTime) / DAY)) : null,
                }
            }),
        },
        lastRun: latestRun ? {
            name: latestRun.name,
            endTimestamp: runEnd(latestRun),
            state: latestRun.state,
        } : null,
        raw: data,
        errors,
    }
}
