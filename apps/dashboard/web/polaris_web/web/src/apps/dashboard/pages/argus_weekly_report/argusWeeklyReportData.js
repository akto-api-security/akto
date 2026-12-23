// Data for the Argus weekly report, built only from existing dashboard APIs.
// Every call runs as Argus: the page sets the dashboard category from ?category=AGENTIC first.
import dashboardApi from '../dashboard/api'
import threatApi from '../threat_detection/api'
import testingApi from '../testing/api'
import issuesApi from '../issues/api'
import { DAY, WEEK, SEVERITIES, settle, testsRun, openBySeverity, isHidden, whenLoaded } from '../weekly_report/shared'
const TREND_WEEKS = 8
const TOP_FINDINGS = 5
const RUNS_TO_SCAN = 10
const REDTEAM_DASHBOARD_CATEGORY = 'Agentic Security'
const PROMPT_INJECTION_FILTER = { subCategory: ['PromptInjection'] }

const sum = (arr) => arr.reduce((a, b) => a + (b || 0), 0)
const guardrailTotal = (resp) => (resp.total?.blocked || 0) + (resp.total?.alerted || 0) + (resp.total?.flagged || 0)
const blockedTotal = (resp) => resp.total?.blocked ?? null
// pass + fail. Not skip: the backend counts a result as skipped whenever it has an errors list, even an
// empty one, so skip overlaps pass.

// fetchCategoryWiseScores returns the rows as the JSON root.
const scoreRows = (resp) => (Array.isArray(resp) ? resp : resp?.categoryWiseScores || [])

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

// The posture page shows this count to people who can't open the guardrail pages. A failed count comes back as 0.
function postureViolations(summary) {
    const kpi = (summary.kpis || []).find((k) => k.id === 'guardrailViolations')
    return !kpi || kpi.footnote === 'Guardrail violation data unavailable' ? null : kpi.value ?? null
}

export async function fetchArgusWeeklyReport(weekStart, canCall) {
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
        newIssuesCalls['newIssues_' + sev] = [() =>
            issuesApi.fetchIssues(0, 1, ['OPEN'], [], [sev], [], 'severity', -1, weekStart, weekEnd + 1), 'fetchAllIssues']
    })

    const { data, errors } = await settle({
        postureSummary: [() => dashboardApi.fetchArgusPostureSummary(weekStart, weekEnd, null, weekEnd), 'fetchArgusPostureSummary'],
        compliance: [() => dashboardApi.fetchWeeklyReportCompliance(weekStart, weekEnd), 'fetchWeeklyReportCompliance'],
        guardrailThisWeek: [() => threatApi.fetchGuardrailActionCounts(weekStart, weekEnd, {}), 'fetchGuardrailActionCounts'],
        guardrailLastWeek: [() => threatApi.fetchGuardrailActionCounts(prevStart, prevEnd, {}), 'fetchGuardrailActionCounts'],
        promptInjectionThisWeek: [() => threatApi.fetchGuardrailActionCounts(weekStart, weekEnd, PROMPT_INJECTION_FILTER), 'fetchGuardrailActionCounts'],
        promptInjectionLastWeek: [() => threatApi.fetchGuardrailActionCounts(prevStart, prevEnd, PROMPT_INJECTION_FILTER), 'fetchGuardrailActionCounts'],
        guardrailTrend: [() => threatApi.fetchGuardrailActionCounts(trendStart, weekEnd, {}), 'fetchGuardrailActionCounts'],
        topPolicies: [() => threatApi.fetchGuardrailTopPolicies(weekStart, weekEnd, {}, 0, 3), 'fetchGuardrailTopPolicies'],
        redTeamThisWeek: [() => testingApi.fetchCategoryWiseScores(weekStart, weekEnd, REDTEAM_DASHBOARD_CATEGORY, 'redteaming'), 'fetchCategoryWiseScores'],
        redTeamLastWeek: [() => testingApi.fetchCategoryWiseScores(prevStart, prevEnd, REDTEAM_DASHBOARD_CATEGORY, 'redteaming'), 'fetchCategoryWiseScores'],
        // Open findings found before the week ended. Their status is today's: one fixed since then is not counted.
        openSeverity: [() => testingApi.fetchSeverityInfoForIssues({ filterStatus: ['OPEN'] }, [], asOf), 'fetchSeverityInfoForIssues'],
        topFindings: [() => issuesApi.fetchIssues(0, TOP_FINDINGS, ['OPEN'], [], [], [], 'severity', -1, 0, asOf), 'fetchAllIssues'],
        // Runs scheduled before the week ended, newest finish first; the first one that finished in time is used.
        lastRun: [() => testingApi.fetchTestingDetails(0, weekEnd, 'endTimestamp', -1, 0, RUNS_TO_SCAN, {}, null, ''), 'retrieveAllCollectionTests'],
        ...newIssuesCalls,
    }, canCall)

    // Test names and categories for the red-team rows and the top findings.
    const subTypes = [...new Set([
        ...scoreRows(data.redTeamThisWeek).map((r) => r.categoryName),
        ...scoreRows(data.redTeamLastWeek).map((r) => r.categoryName),
        ...(data.topFindings?.issues || []).map((i) => i.id?.testSubCategory),
    ].filter(Boolean))]
    let subCategoryMap = {}
    if (subTypes.length > 0 && canCall('fetchSubCategoriesByTestSubTypes')) {
        try {
            const resp = await testingApi.fetchSubCategoriesByTestSubTypes(subTypes, false, 0, subTypes.length)
            ;(resp?.subCategories || []).forEach((x) => { subCategoryMap[x.name] = x })
        } catch (e) {
            errors.subCategories = e?.message || String(e)
        }
    }

    // The action returns its `response` object as the JSON root.
    const summary = whenLoaded(data.postureSummary, (resp) => resp.response || resp)
    const kpi = (id) => whenLoaded(summary, (loaded) => kpiValue(loaded, id))
    const redThis = whenLoaded(data.redTeamThisWeek, scoreRows)
    const redLast = whenLoaded(data.redTeamLastWeek, scoreRows)
    const guardrailsHidden = isHidden(data.guardrailThisWeek)

    const newBySeverity = {}
    SEVERITIES.forEach((sev) => {
        newBySeverity[sev] = whenLoaded(data['newIssues_' + sev], (r) =>
            (r.openIssuesCount || 0) + (r.fixedIssuesCount || 0) + (r.ignoredIssuesCount || 0))
    })

    const runEnd = (run) => run.endTimestamp || data.lastRun?.latestTestingRunResultSummaries?.[run.hexId || run.id]?.endTimestamp || 0
    const latestRun = (data.lastRun?.testingRuns || []).find((run) => runEnd(run) > 0 && runEnd(run) < asOf) || null

    return {
        weekStart,
        weekEnd,
        generatedAt: now,
        // The posture score exactly as the posture page shows it: higher = more risk.
        score: whenLoaded(summary, ({ postureScore }) => ({
            value: postureScore?.value ?? null,
            delta: postureScore?.delta ?? null,
            deltaTone: postureScore?.deltaTone || null,
        })),
        agents: {
            total: kpi('assets'),
            coveragePercent: kpi('protectionCoverage'),
        },
        // null when the call failed, so a failure is not reported as "no tests ran".
        redTeam: {
            testsRun: whenLoaded(redThis, testsRun),
            testsRunLastWeek: whenLoaded(redLast, testsRun),
            failed: whenLoaded(redThis, (rows) => sum(rows.map((r) => r.fail))),
            categories: whenLoaded(redThis, (rows) => categoryRows(rows, redLast, subCategoryMap)),
        },
        promptInjection: {
            blocked: whenLoaded(data.promptInjectionThisWeek, blockedTotal),
            blockedLastWeek: whenLoaded(data.promptInjectionLastWeek, blockedTotal),
        },
        guardrail: {
            violations: guardrailsHidden ? whenLoaded(summary, postureViolations) : whenLoaded(data.guardrailThisWeek, guardrailTotal),
            violationsLastWeek: whenLoaded(data.guardrailLastWeek, guardrailTotal),
            blocked: whenLoaded(data.guardrailThisWeek, blockedTotal),
            trend: whenLoaded(data.guardrailTrend, (resp) => weeklyBlocked(resp.days, weekStart)),
            topPolicies: whenLoaded(data.topPolicies, (resp) => resp.rows || []),
        },
        findings: {
            open: whenLoaded(data.openSeverity, (resp) => openBySeverity(resp.severityInfo)),
            newThisWeek: canCall('fetchAllIssues') ? newBySeverity : undefined,
            top: whenLoaded(data.topFindings, (resp) => (resp.issues || []).map((issue) => {
                const sc = subCategoryMap[issue.id?.testSubCategory]
                return {
                    name: sc?.testName || issue.id?.testSubCategory,
                    apiCollectionId: issue.id?.apiInfoKey?.apiCollectionId,
                    severity: issue.severity,
                    status: issue.testRunIssueStatus,
                    openDays: issue.creationTime ? Math.max(0, Math.floor((asOf - issue.creationTime) / DAY)) : null,
                }
            })),
        },
        lastRun: latestRun ? {
            name: latestRun.name,
            endTimestamp: runEnd(latestRun),
            state: latestRun.state,
        } : null,
        compliance: whenLoaded(data.compliance, (resp) => resp.response || resp),
        raw: data,
        errors,
    }
}
