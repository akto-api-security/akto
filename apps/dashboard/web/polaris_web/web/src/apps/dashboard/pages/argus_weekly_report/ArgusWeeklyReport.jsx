// Argus weekly security report: two or three Letter-size pages, printed to PDF for the weekly email.
// Sections with nothing to show are left out.
// Print route, with no app chrome: /dashboard/argus/report/weekly?category=AGENTIC&week=YYYY-MM-DD
// &debug=1 lists the API value behind every number; &variant=notests forces the no-tests page 1.
// The dashboard shows the same pages in ArgusWeeklyReportView (Posture Overview > Weekly report).
import { useReportReady, useWeeklyReport } from '../weekly_report/useWeeklyReportAccess'
import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { shortNameToCategory, getReportCategoryShortName } from '@/apps/main/labelHelper'
import PersistStore from '@/apps/main/PersistStore'
import { riskBand, RISK_LABEL_FOR_SEVERITY } from '../dashboard/agenticPostureShared'
import {
    ReportHeader, Footer, KpiGrid, GlanceSection, Highlights, PrintedReport, TrendSection, showTrend, SeverityBoxes, AllVsWeekBars, LaterPages,
    splitPages, reportSection, severitySection, tableHeight, barsHeight, SEVERITY_LABEL,
} from '../weekly_report/WeeklyReportParts'
import { fmt, fmtDate, periodLabel, plural, change, changeText, WEEK, weeklyReportAccess, PRODUCT_FEATURE, resolveWeekStart, isHidden, isLoaded, whenLoaded, tileValue } from '../weekly_report/shared'
import { fetchArgusWeeklyReport } from './argusWeeklyReportData'
import '../weekly_report/styles.css'

// Set the category before the first request so every call runs as Argus (x-context-source: AGENTIC).
// The PDF printer opens this page in a fresh session, where the category defaults to API Security.
const categoryOverride = shortNameToCategory[getReportCategoryShortName()]
if (categoryOverride) {
    PersistStore.getState().setDashboardCategory(categoryOverride)
}

const RED_TEAM_ROWS = 4
const AGENT_NAMES_WAIT_MS = 20000 // the printer gives up after 60 seconds
const STATUS_LABEL = { OPEN: 'Open', FIXED: 'Fixed', IGNORED: 'Ignored' }

function agentName(apiCollectionId) {
    const map = PersistStore.getState().collectionsMap || {}
    return map[apiCollectionId] || (apiCollectionId !== undefined ? 'Unknown agent' : '–')
}

// Dashboard loads the agent names separately from the report. Print only once they are in, but never let
// a slow or failed lookup hold back the report for good.
function useAgentNamesSettled(report) {
    const namesLoaded = PersistStore((state) => Object.keys(state.collectionsMap || {}).length > 0)
    const [timedOut, setTimedOut] = useState(false)
    const waiting = Boolean(report?.findings.top?.length) && !namesLoaded
    useEffect(() => {
        setTimedOut(false)
        if (!waiting) return undefined
        const timer = setTimeout(() => setTimedOut(true), AGENT_NAMES_WAIT_MS)
        return () => clearTimeout(timer)
    }, [waiting, report])
    return !waiting || timedOut
}

// ---- Text and actions built from the numbers, with fixed rules ----

function buildGlance(r) {
    const parts = []
    const newCritHigh = (r.findings.newThisWeek?.CRITICAL || 0) + (r.findings.newThisWeek?.HIGH || 0)
    if (r.redTeam.testsRun > 0) {
        parts.push(`Red-team testing ran ${plural(r.redTeam.testsRun, 'test')} against your agents this week and ${r.redTeam.failed > 0 ? `found ${plural(r.redTeam.failed, 'failure')}` : 'found no failures'}.`)
    } else if (!isHidden(r.redTeam.testsRun)) {
        parts.push(r.redTeam.testsRun === null ? 'Red-team results are unavailable.' : 'No red-team tests ran this week.')
    }
    if (isLoaded(r.guardrail.violations)) {
        const blocked = isHidden(r.guardrail.blocked) ? '' : `, ${fmt(r.guardrail.blocked || 0)} of them blocked`
        parts.push(`Guardrails recorded ${plural(r.guardrail.violations, 'violation')}${blocked}.`)
    }
    const openCrit = r.findings.open?.CRITICAL || 0
    if (openCrit > 0) {
        parts.push(`Start with the ${plural(openCrit, 'open critical finding')}${newCritHigh > 0 ? `, ${fmt(newCritHigh)} critical or high found this week` : ''}.`)
    } else if (isLoaded(r.agents.coveragePercent) && r.agents.coveragePercent < 100) {
        parts.push(`Next, put the ${Math.round(100 - r.agents.coveragePercent)}% of agents without a guardrail policy under one.`)
    }
    return parts.join(' ')
}

function buildHighlights(r) {
    const items = []
    const { newThisWeek } = r.findings
    const newCrit = newThisWeek?.CRITICAL || 0
    const newHigh = newThisWeek?.HIGH || 0
    const topNew = r.findings.top?.[0]
    if (newCrit + newHigh > 0) {
        const found = [newCrit > 0 ? `${fmt(newCrit)} critical` : null, newHigh > 0 ? `${fmt(newHigh)} high-severity` : null].filter(Boolean).join(' and ')
        items.push(`Red-team testing found ${found} ${newCrit + newHigh === 1 ? 'finding' : 'findings'} this week${topNew ? `; the most severe open one is “${topNew.name}” on ${agentName(topNew.apiCollectionId)}` : ''}.`)
    } else if (r.redTeam.failed > 0) {
        items.push(`Red-team tests failed ${plural(r.redTeam.failed, 'time')}${r.redTeam.categories?.[0] ? `, most in “${r.redTeam.categories[0].name}”` : ''}.`)
    } else if (newThisWeek?.CRITICAL === null || newThisWeek?.HIGH === null) {
        items.push('New findings for this week are unavailable.')
    } else if (newThisWeek) {
        items.push('No new critical or high findings this week.')
    }
    const topPolicy = r.guardrail.topPolicies?.[0]
    if (topPolicy) {
        items.push(`“${topPolicy.name}” was the most-triggered guardrail policy (${plural(topPolicy.count, 'event')})${isHidden(r.promptInjection.blocked) ? '' : `; ${fmt(r.promptInjection.blocked)} prompt-injection attempts were blocked`}.`)
    } else if (r.guardrail.violations === null) {
        items.push('Guardrail activity for this week is unavailable.')
    } else if (r.guardrail.violations > 0) {
        items.push(`Guardrails recorded ${plural(r.guardrail.violations, 'violation')} this week.`)
    } else if (r.guardrail.violations === 0) {
        items.push('No guardrail events this week.')
    }
    const diff = change(r.guardrail.violations, r.guardrail.violationsLastWeek)
    if (diff !== null && r.guardrail.violationsLastWeek > 0) {
        const pct = Math.round((diff / r.guardrail.violationsLastWeek) * 100)
        items.push(`Guardrail violations ${diff >= 0 ? 'rose' : 'fell'} ${Math.abs(pct)}% compared with last week (${fmt(r.guardrail.violationsLastWeek)} → ${fmt(r.guardrail.violations)}).`)
    } else if (isLoaded(r.score?.delta)) {
        items.push(`Your agent posture score ${r.score.delta > 0 ? 'rose' : r.score.delta < 0 ? 'fell' : 'held'}${r.score.delta !== 0 ? ` by ${Math.abs(r.score.delta)} points` : ' steady'} over the last 7 days${r.score.delta > 0 ? ', meaning more risk' : r.score.delta < 0 ? ', meaning less risk' : ''}.`)
    }
    return items.slice(0, 3)
}

function buildActions(r) {
    const actions = []
    const open = r.findings.open || {}
    const top = r.findings.top?.[0]
    if ((open.CRITICAL || 0) > 0) {
        actions.push({
            title: `Fix ${plural(open.CRITICAL, 'critical finding')}`,
            why: top ? `Start with “${top.name}” on ${agentName(top.apiCollectionId)}, open for ${plural(top.openDays, 'day')}.` : 'Critical findings can be exploited directly.',
        })
    }
    const topCategory = (r.compliance?.categories || [])[0]
    if (topCategory && topCategory.total > 0) {
        actions.push({
            title: `Fix open issues in “${topCategory.label}”`,
            why: `${plural(topCategory.total, 'open issue')}, ${fmt(topCategory.thisWeek)} of them new this week.`,
        })
    }
    if (isLoaded(r.agents.coveragePercent) && r.agents.coveragePercent < 100) {
        actions.push({
            title: 'Cover every agent with a guardrail policy',
            why: `${Math.round(100 - r.agents.coveragePercent)}% of your agents have no guardrail policy, so attacks on them are not blocked.`,
        })
    }
    if (r.redTeam.testsRun === 0) {
        actions.push({ title: 'Schedule recurring red-team tests', why: 'Run tests weekly so each report reflects your agents’ current state.' })
    }
    if ((open.HIGH || 0) > 0) {
        actions.push({ title: `Triage ${plural(open.HIGH, 'high-severity finding')}`, why: 'Assign each one an owner and a target date.' })
    }
    const worstCategory = r.redTeam.categories?.find((c) => c.failed > 0)
    if (worstCategory) {
        actions.push({ title: `Harden against “${worstCategory.name}”`, why: `${plural(worstCategory.failed, 'test')} failed in this category this week.` })
    }
    if (actions.length < 3 && !isHidden(r.guardrail.blocked)) {
        actions.push({ title: 'Review blocked prompts', why: 'Check the guardrail events of the week for agents that are targeted repeatedly.' })
    }
    return actions.slice(0, 3)
}

// ---- Pages ----

// Agents covered by a guardrail policy, from the total and the coverage percentage.
function coveredAgents({ agents }) {
    return whenLoaded(agents.total, (total) =>
        whenLoaded(agents.coveragePercent, (percent) => Math.round((total * percent) / 100)))
}

function ScoreCard({ score }) {
    const { value = null, delta = null, deltaTone } = score || {}
    const band = riskBand(value)
    return (
        <div className="awr-score-card">
            <span className="awr-score-head">
                <span className="awr-small awr-strong awr-muted">Agent posture score</span>
                {band && (
                    <span className={`awr-pill awr-sev-${band.severity.toLowerCase()}`}>
                        {RISK_LABEL_FOR_SEVERITY[band.severity]}
                    </span>
                )}
            </span>
            <span className="awr-score-line">
                <span className="awr-score-value">{fmt(value)}</span>
                <span className="awr-muted awr-16">/ 100</span>
            </span>
            <span className={`awr-small awr-strong awr-tone-${deltaTone || 'neutral'}`}>
                {delta === null ? 'No score from 7 days ago' : `${delta > 0 ? '+' : delta < 0 ? '−' : '±'}${Math.abs(delta)} pts vs 7 days ago`}
            </span>
        </div>
    )
}

function Metrics({ r, noTests }) {
    const { agents, redTeam, promptInjection, guardrail } = r
    return (
        <KpiGrid tiles={[
            {
                label: 'AI agents protected', value: tileValue(coveredAgents(r)),
                sub: isLoaded(agents.total) ? `of ${fmt(agents.total)} agents · ${fmt(agents.coveragePercent)}% coverage` : '–',
            },
            {
                label: 'Red-team tests run', value: noTests ? '0' : tileValue(redTeam.testsRun),
                sub: noTests ? 'No tests run' : changeText(change(redTeam.testsRun, redTeam.testsRunLastWeek)),
            },
            {
                label: 'Prompt-injection attempts blocked', value: tileValue(promptInjection.blocked),
                sub: changeText(change(promptInjection.blocked, promptInjection.blockedLastWeek)),
            },
            {
                label: 'Guardrail violations', value: tileValue(guardrail.violations),
                sub: isHidden(guardrail.violationsLastWeek) ? 'This week' : changeText(change(guardrail.violations, guardrail.violationsLastWeek)),
            },
        ]} />
    )
}

function PageOne({ r, customer, period, pageCount }) {
    const trendShown = showTrend(r.guardrail.trend, 'blocked')
    const severity = severitySection('Open findings by severity', r.findings, { row: !trendShown })
    return (
        <div className="awr-page">
            <ReportHeader page={1} pageCount={pageCount} period={period} customer={customer} big product="Argus" title="Your AI agents’ security, this week" />
            <GlanceSection scoreCard={isHidden(r.score) ? null : <ScoreCard score={r.score} />} text={buildGlance(r)} />
            <Metrics r={r} />
            {(severity || trendShown) && (
                <section className={severity && trendShown ? 'awr-two-col' : 'awr-col'}>
                    {severity?.node}
                    {trendShown && (
                        <TrendSection wide={!severity} buckets={r.guardrail.trend} weekStart={r.weekStart} valueKey="blocked"
                            ariaLabel="Attacks blocked, last 8 weeks"
                            caption="Attacks blocked by guardrails, per week" />
                    )}
                </section>
            )}
            <Highlights items={buildHighlights(r)} />
            <Footer customer={customer} />
        </div>
    )
}

function PageOneNoTests({ r, customer, period, pageCount }) {
    const lastRunDate = r.lastRun?.endTimestamp ? fmtDate(r.lastRun.endTimestamp, true) : 'never'
    const open = r.findings.open
    return (
        <div className="awr-page">
            <ReportHeader page={1} pageCount={pageCount} period={period} customer={customer} big product="Argus" title="Your AI agents’ security, this week" />
            <section className="awr-warning">
                <span className="awr-warning-icon">
                    <svg aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="#9A4A06" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round"><path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z"></path><line x1="12" y1="9" x2="12" y2="13"></line><line x1="12" y1="17" x2="12.01" y2="17"></line></svg>
                </span>
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-warning-title">No red-team tests were run this week</h2>
                    <p className="awr-p">
                        None of your {isLoaded(r.agents.total) ? `${fmt(r.agents.total)} ` : ''}AI agents were tested between {fmtDate(r.weekStart)} and {fmtDate(r.weekEnd)}.
                        Without regular red-teaming, new prompt-injection weaknesses can go unnoticed. Schedule recurring tests to keep this report meaningful.
                    </p>
                    <div className="awr-buttons">
                        <a className="awr-btn" href={`${window.location.origin}/dashboard/testing`}>Schedule tests</a>
                        <a className="awr-btn-secondary" href="https://docs.akto.io">See the setup guide</a>
                    </div>
                </div>
            </section>
            <Metrics r={r} noTests />
            <section className="awr-col awr-gap-10">
                <h2 className="awr-h2">Get back to full coverage</h2>
                <div className="awr-action-grid">
                    {[
                        ['Schedule recurring red-team tests', 'Run tests weekly so each report reflects your agents’ current state.'],
                        ['Add your agents to a test suite', isLoaded(r.agents.total) ? `You have ${plural(r.agents.total, 'agent')}. Include all of them in the recurring run.` : 'Include all of your agents in the recurring run.'],
                        !isHidden(r.guardrail.blocked) && ['Turn on runtime guardrails', 'Block prompt injection and data leakage in production while testing catches up.'],
                    ].filter(Boolean).map(([title, why], i) => (
                        <div key={i} className="awr-action">
                            <span className="awr-num">{i + 1}</span>
                            <span className="awr-action-title">{title}</span>
                            <span className="awr-small awr-muted awr-lh">{why}</span>
                        </div>
                    ))}
                </div>
            </section>
            {(open === null || Object.values(open || {}).some((n) => n > 0)) && (
                <section className="awr-col awr-gap-10">
                    <div className="awr-title-row awr-baseline awr-no-border">
                        <h2 className="awr-h2">Open findings from your last results</h2>
                        <span className="awr-small awr-muted">Last run: {lastRunDate}</span>
                    </div>
                    {open === null
                        ? <p className="awr-p awr-muted">Severity counts are unavailable.</p>
                        : <SeverityBoxes open={open} compact />}
                </section>
            )}
            <Footer customer={customer} />
        </div>
    )
}

function FindingsTable({ rows }) {
    return (
        <table className="awr-table">
            <thead><tr><th>Finding</th><th>Agent</th><th>Severity</th><th>Status</th><th className="awr-right awr-nowrap">Open for</th></tr></thead>
            <tbody>
                {rows.map((f, i) => (
                    <tr key={i}>
                        <td className="awr-strong-500 awr-clip awr-w-finding" title={f.name}>{f.name}</td>
                        <td className="awr-clip awr-w-agent" title={agentName(f.apiCollectionId)}>{agentName(f.apiCollectionId)}</td>
                        <td><span className={`awr-pill awr-sev-${(f.severity || '').toLowerCase()}`}>{SEVERITY_LABEL[f.severity] || f.severity}</span></td>
                        <td>{STATUS_LABEL[f.status] || f.status}</td>
                        <td className="awr-right awr-nowrap">{plural(f.openDays, 'day')}</td>
                    </tr>
                ))}
            </tbody>
        </table>
    )
}

function RedTeamTable({ rows }) {
    return (
        <table className="awr-table">
            <thead><tr><th>Attack category</th><th className="awr-right">Tests run</th><th className="awr-right">Failed</th><th className="awr-right">Pass rate</th><th className="awr-right">vs last week</th></tr></thead>
            <tbody>
                {rows.map((c) => {
                    const diff = c.lastPassRate === null ? null : c.passRate - c.lastPassRate
                    return (
                        <tr key={c.name}>
                            <td className="awr-strong-500">{c.name}</td>
                            <td className="awr-right">{fmt(c.run)}</td>
                            <td className="awr-right">{fmt(c.failed)}</td>
                            <td className="awr-right">{c.passRate}%</td>
                            <td className="awr-right">{diff === null ? 'Not run' : `${diff > 0 ? '+' : diff < 0 ? '−' : '±'}${Math.abs(diff)} pts`}</td>
                        </tr>
                    )
                })}
            </tbody>
        </table>
    )
}

function laterPages(r) {
    const { compliance, findings } = r
    const redTeamRows = r.redTeam.categories && r.redTeam.categories.slice(0, RED_TEAM_ROWS)
    const frameworks = whenLoaded(compliance, (c) => c.frameworks)
    const categories = whenLoaded(compliance, (c) => c.categories)
    return splitPages({
        details: [
            reportSection({
                title: 'Top open findings',
                data: findings.top,
                height: tableHeight(findings.top?.length),
                unavailable: 'Open findings are unavailable.',
                render: (rows) => <FindingsTable rows={rows} />,
            }),
            reportSection({
                title: 'Red-team results by attack category',
                data: redTeamRows,
                height: tableHeight(redTeamRows?.length),
                unavailable: 'Red-team results are unavailable.',
                render: (rows) => <RedTeamTable rows={rows} />,
            }),
        ],
        compliance: [
            reportSection({
                title: 'Open issues by framework',
                data: frameworks,
                height: barsHeight(frameworks?.length),
                intro: compliance && `Open issues touch ${plural(frameworks.length, 'framework')}, ${fmt(compliance.total)} in all and ${fmt(compliance.thisWeek)} of them first found this week.`,
                unavailable: 'Compliance data is unavailable.',
                render: (rows) => <AllVsWeekBars rows={rows} seriesLabel="Open issues" ariaLabel="Open issues by framework, all and this week" />,
            }),
            reportSection({
                title: 'Red-team findings by category',
                data: categories,
                height: barsHeight(categories?.length),
                unavailable: 'Red-team findings are unavailable.',
                render: (rows) => <AllVsWeekBars rows={rows} seriesLabel="Open issues" ariaLabel="Open issues by attack category, all and this week" />,
            }),
        ],
        actions: buildActions(r),
        dashboardPath: '/dashboard/observe/agent-discovery',
    })
}

function DebugPanel({ r }) {
    const rows = [
        ['Agent posture score', whenLoaded(r.score, (s) => s.value), 'fetchArgusPostureSummary(asOf = week end) → postureScore.value (last hourly score before the week ended)'],
        ['Score change', whenLoaded(r.score, (s) => s.delta), 'fetchArgusPostureSummary(asOf) → postureScore.delta (week end vs 7 days before)'],
        ['Agents (total)', r.agents.total, 'fetchArgusPostureSummary → kpis[assets] (today)'],
        ['Guardrail coverage %', r.agents.coveragePercent, 'fetchArgusPostureSummary → kpis[protectionCoverage] (today)'],
        ['Red-team tests run', tileValue(r.redTeam.testsRun, (n) => `${n} (last week ${r.redTeam.testsRunLastWeek})`), 'fetchCategoryWiseScores(redteaming) → Σ pass+fail'],
        ['Red-team failed', r.redTeam.failed, 'fetchCategoryWiseScores → Σ fail'],
        ['Prompt injections blocked', tileValue(r.promptInjection.blocked, (n) => `${fmt(n)} (last week ${fmt(r.promptInjection.blockedLastWeek)})`), 'fetchGuardrailActionCounts({subCategory:[PromptInjection]}) → total.blocked'],
        ['Guardrail violations', tileValue(r.guardrail.violations, (n) => `${fmt(n)} (last week ${fmt(r.guardrail.violationsLastWeek)})`), 'fetchGuardrailActionCounts → total blocked+alerted+flagged; without guardrail access fetchArgusPostureSummary → kpis[guardrailViolations]'],
        ['Open findings', JSON.stringify(r.findings.open), 'fetchSeverityInfoForIssues(OPEN, created before week end) → Σ over agents'],
        ['New findings this week', JSON.stringify(r.findings.newThisWeek), 'fetchAllIssues(severity, creationTime in week) → open+fixed+ignored counts'],
        ['8-week trend', whenLoaded(r.guardrail.trend, (buckets) => buckets.map((b) => b.blocked).join(', ')), 'fetchGuardrailActionCounts(56 days) → days[].blocked summed per week'],
        ['Top policy', whenLoaded(r.guardrail.topPolicies, (rows) => rows.map((p) => `${p.name}: ${p.count}`).join(', ')), 'fetchGuardrailTopPolicies'],
        ['Last test run', isHidden(r.redTeam.testsRun) ? undefined : r.lastRun ? `${r.lastRun.name} @ ${r.lastRun.endTimestamp}` : '–', 'retrieveAllCollectionTests (scheduled before week end; newest that finished before it)'],
        ['Compliance', whenLoaded(r.compliance, (c) => `${fmt(c.total)} open issues, ${fmt(c.thisWeek)} this week`), 'fetchWeeklyReportCompliance → open issues mapped to frameworks and attack categories'],
    ]
    return (
        <div className="awr-debug">
            <h2 className="awr-h2">Debug: data sources</h2>
            <p className="awr-small">Week {r.weekStart} – {r.weekEnd} (UTC). Category: {PersistStore.getState().dashboardCategory}</p>
            {Object.keys(r.errors).length > 0 && (
                <div className="awr-debug-errors">
                    <strong>Calls that failed:</strong>
                    <ul>{Object.entries(r.errors).map(([k, v]) => <li key={k}><code>{k}</code>: {v}</li>)}</ul>
                </div>
            )}
            <table className="awr-table">
                <thead><tr><th>Number</th><th>Value</th><th>Source</th></tr></thead>
                <tbody>{rows.filter(([, value]) => !isHidden(value)).map(([a, b, c]) => <tr key={a}><td>{a}</td><td>{b === null || b === undefined ? '–' : String(b)}</td><td className="awr-muted">{c}</td></tr>)}</tbody>
            </table>
            <details>
                <summary>Raw API responses</summary>
                <pre>{JSON.stringify(r.raw, null, 2)}</pre>
            </details>
        </div>
    )
}

const ArgusWeeklyReport = () => {
    const [searchParams] = useSearchParams()
    const weekStart = resolveWeekStart(searchParams.get('week'))
    const debug = searchParams.get('debug') === '1'
    const forceNoTests = searchParams.get('variant') === 'notests'
    const { allowed: eligible } = weeklyReportAccess(PRODUCT_FEATURE.ARGUS)
    const state = useWeeklyReport('AGENTIC', eligible, fetchArgusWeeklyReport, weekStart)
    const namesSettled = useAgentNamesSettled(state.report)
    useReportReady(state, !namesSettled)

    return (
        <PrintedReport id="argus-weekly-report" state={state}>
            {(report) => (
                <>
                    <ArgusWeeklyReportPages report={report} forceNoTests={forceNoTests} />
                    {debug && <DebugPanel r={report} />}
                </>
            )}
        </PrintedReport>
    )
}

export function ArgusWeeklyReportPages({ report, forceNoTests }) {
    const customer = window.ACCOUNT_NAME || 'your team'
    const period = periodLabel(report.weekStart, report.weekStart + WEEK - 1)
    const { testsRun } = report.redTeam
    const noTests = testsRun === 0 || (forceNoTests && !isHidden(testsRun))
    const pages = laterPages(report)
    const FirstPage = noTests ? PageOneNoTests : PageOne
    return (
        <>
            <FirstPage r={report} customer={customer} period={period} pageCount={pages.length + 1} />
            <LaterPages pages={pages} customer={customer} period={period} product="Argus" />
        </>
    )
}

export default ArgusWeeklyReport
