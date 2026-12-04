// Argus weekly security report: two Letter-size pages, printed to PDF for the weekly email.
// Print route, with no app chrome: /dashboard/argus/report/weekly?category=AGENTIC&week=YYYY-MM-DD
// &debug=1 lists the API value behind every number; &variant=notests forces the no-tests page 1.
// The dashboard shows the same pages in ArgusWeeklyReportView (Posture Overview > Weekly report).
import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { shortNameToCategory, getReportCategoryShortName } from '@/apps/main/labelHelper'
import PersistStore from '@/apps/main/PersistStore'
import { riskBand, RISK_LABEL_FOR_SEVERITY } from '../dashboard/agenticPostureShared'
import { fetchArgusWeeklyReport, resolveWeekStart, SEVERITIES, WEEK, weeklyReportAccess } from './argusWeeklyReportData'
import './styles.css'

// Set the category before the first request so every call runs as Argus (x-context-source: AGENTIC).
// The PDF printer opens this page in a fresh session, where the category defaults to API Security.
const categoryOverride = shortNameToCategory[getReportCategoryShortName()]
if (categoryOverride) {
    PersistStore.getState().setDashboardCategory(categoryOverride)
}

const CONTACT_EMAIL = 'support@akto.io'
const SEVERITY_LABEL = { CRITICAL: 'Critical', HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' }
const STATUS_LABEL = { OPEN: 'Open', FIXED: 'Fixed', IGNORED: 'Ignored' }

const fmt = (n) => (n === null || n === undefined ? '–' : Number(n).toLocaleString('en-US'))
const fmtDate = (ts, withYear) => new Date(ts * 1000).toLocaleDateString('en-US', {
    month: 'short', day: 'numeric', ...(withYear ? { year: 'numeric' } : {}), timeZone: 'UTC',
})
const periodLabel = (start, end) => `${fmtDate(start)} – ${fmtDate(end, true)}`
const plural = (n, word) => `${fmt(n)} ${word}${n === 1 ? '' : 's'}`

function change(current, previous) {
    if (current === null || current === undefined || previous === null || previous === undefined) return null
    return current - previous
}
function changeText(diff, suffix = 'vs last week') {
    if (diff === null) return 'No data for last week'
    if (diff === 0) return `No change ${suffix}`
    return `${diff > 0 ? '+' : '−'}${fmt(Math.abs(diff))} ${suffix}`
}

function agentName(apiCollectionId) {
    const map = PersistStore.getState().collectionsMap || {}
    return map[apiCollectionId] || (apiCollectionId !== undefined ? `Agent ${apiCollectionId}` : '–')
}

function ReportHeader({ page, period, customer, big }) {
    return (
        <header className={big ? 'awr-header awr-header-big' : 'awr-header'}>
            <div className="awr-brand-row">
                <div className="awr-brand">
                    <img className="awr-logo" src="/public/akto_colored.svg" alt="Akto" />
                    <span className="awr-wordmark">akto</span>
                    <span className="awr-divider" />
                    <span className="awr-product">Argus</span>
                </div>
                <span className="awr-muted awr-small">Weekly Security Report · Page {page} of 2</span>
            </div>
            {big ? (
                <div className="awr-title-row">
                    <div className="awr-col awr-gap-8">
                        <span className="awr-prepared">Prepared for {customer}</span>
                        <h1 className="awr-h1">Your AI agents’ security, this week</h1>
                    </div>
                    <div className="awr-col awr-gap-4 awr-right awr-13">
                        <span className="awr-muted">Reporting period</span>
                        <span className="awr-strong">{period}</span>
                    </div>
                </div>
            ) : (
                <div className="awr-title-row awr-baseline">
                    <h1 className="awr-h1-small">Details &amp; recommended actions</h1>
                    <span className="awr-muted awr-13">{period}</span>
                </div>
            )}
        </header>
    )
}

function Footer({ customer }) {
    return (
        <footer className="awr-footer">
            <span>Confidential — prepared for {customer}</span>
            <span>akto.io</span>
        </footer>
    )
}

function KpiTile({ label, value, sub }) {
    return (
        <div className="awr-kpi">
            <span className="awr-kpi-label">{label}</span>
            <span className="awr-kpi-value">{value}</span>
            <span className="awr-muted awr-small">{sub}</span>
        </div>
    )
}

function TrendChart({ buckets, weekStart }) {
    const max = Math.max(1, ...buckets.map((b) => b.blocked))
    const width = 320
    const height = 108
    const barGap = 10
    const barWidth = (width - barGap * (buckets.length + 1)) / buckets.length
    return (
        <div className="awr-col awr-gap-6">
            <svg width="100%" viewBox={`0 0 ${width} ${height}`} role="img" aria-label="Attacks blocked, last 8 weeks">
                <line x1="0" y1={height - 16} x2={width} y2={height - 16} stroke="#E4E2EC" />
                {buckets.map((b, i) => {
                    const h = b.blocked === 0 ? 0 : Math.max(2, ((height - 34) * b.blocked) / max)
                    const x = barGap + i * (barWidth + barGap)
                    const current = b.weekStart === weekStart
                    return (
                        <g key={b.weekStart}>
                            <rect x={x} y={height - 16 - h} width={barWidth} height={h} rx="3"
                                fill={current ? '#5B3FD6' : '#C9BFF2'} />
                            <text x={x + barWidth / 2} y={height - 20 - h} textAnchor="middle" fontSize="10" fill="#5D5A6B">
                                {b.blocked > 0 ? fmt(b.blocked) : ''}
                            </text>
                        </g>
                    )
                })}
            </svg>
            <div className="awr-trend-labels">
                {buckets.map((b) => (
                    <span key={b.weekStart}>{b.weekStart === weekStart ? 'This wk' : fmtDate(b.weekStart)}</span>
                ))}
            </div>
            <span className="awr-muted awr-small">Attacks blocked by guardrails, per week</span>
        </div>
    )
}

function SeverityBoxes({ open, newThisWeek, compact }) {
    return (
        <div className={compact ? 'awr-sev-grid-4' : 'awr-sev-grid-2'}>
            {SEVERITIES.map((sev) => (
                <div key={sev} className={`awr-sev awr-sev-${sev.toLowerCase()}${compact ? ' awr-sev-compact' : ''}`}>
                    <span className="awr-col awr-gap-2">
                        <span className="awr-sev-label">{SEVERITY_LABEL[sev]}</span>
                        {!compact && <span className="awr-small awr-ink">{fmt(newThisWeek?.[sev])} new this week</span>}
                    </span>
                    <span className="awr-sev-count">{fmt(open?.[sev])}</span>
                </div>
            ))}
        </div>
    )
}

// ---- Text and actions built from the numbers, with fixed rules ----

function buildGlance(r) {
    const parts = []
    const newCritHigh = (r.findings.newThisWeek.CRITICAL || 0) + (r.findings.newThisWeek.HIGH || 0)
    if (r.redTeam.testsRun > 0) {
        parts.push(`Red-team testing ran ${plural(r.redTeam.testsRun, 'test')} against your agents this week and ${r.redTeam.failed > 0 ? `found ${plural(r.redTeam.failed, 'failure')}` : 'found no failures'}.`)
    } else {
        parts.push('No red-team tests ran this week.')
    }
    if (r.guardrail.violations !== null) {
        const blocked = r.guardrail.thisWeek?.blocked || 0
        parts.push(`Guardrails recorded ${plural(r.guardrail.violations, 'violation')}, ${fmt(blocked)} of them blocked.`)
    }
    const openCrit = r.findings.open?.CRITICAL || 0
    if (openCrit > 0) {
        parts.push(`Start with the ${plural(openCrit, 'open critical finding')}${newCritHigh > 0 ? `, ${fmt(newCritHigh)} critical or high found this week` : ''}.`)
    } else if (r.agents.coveragePercent !== null && r.agents.coveragePercent < 100) {
        parts.push(`Next, put the ${Math.round(100 - r.agents.coveragePercent)}% of agents without a guardrail policy under one.`)
    }
    return parts.join(' ')
}

function buildHighlights(r) {
    const items = []
    const newCrit = r.findings.newThisWeek.CRITICAL || 0
    const newHigh = r.findings.newThisWeek.HIGH || 0
    const topNew = r.findings.top[0]
    if (newCrit + newHigh > 0) {
        const found = [newCrit > 0 ? `${fmt(newCrit)} critical` : null, newHigh > 0 ? `${fmt(newHigh)} high-severity` : null].filter(Boolean).join(' and ')
        items.push(`Red-team testing found ${found} ${newCrit + newHigh === 1 ? 'finding' : 'findings'} this week${topNew ? `; the most severe open one is “${topNew.name}” on ${agentName(topNew.apiCollectionId)}` : ''}.`)
    } else if (r.redTeam.failed > 0) {
        items.push(`Red-team tests failed ${plural(r.redTeam.failed, 'time')}${r.redTeam.categories[0] ? `, most in “${r.redTeam.categories[0].name}”` : ''}.`)
    } else {
        items.push('No new critical or high findings this week.')
    }
    const topPolicy = r.guardrail.topPolicies[0]
    if (topPolicy) {
        items.push(`“${topPolicy.name}” was the most-triggered guardrail policy (${plural(topPolicy.count, 'event')}); ${fmt(r.promptInjection.blocked)} prompt-injection attempts were blocked.`)
    } else {
        items.push('No guardrail events this week.')
    }
    const diff = change(r.guardrail.violations, r.guardrail.violationsLastWeek)
    if (diff !== null && r.guardrail.violationsLastWeek > 0) {
        const pct = Math.round((diff / r.guardrail.violationsLastWeek) * 100)
        items.push(`Guardrail violations ${diff >= 0 ? 'rose' : 'fell'} ${Math.abs(pct)}% compared with last week (${fmt(r.guardrail.violationsLastWeek)} → ${fmt(r.guardrail.violations)}).`)
    } else if (r.score.delta !== null && r.score.delta !== undefined) {
        items.push(`Your agent posture score ${r.score.delta > 0 ? 'rose' : r.score.delta < 0 ? 'fell' : 'held'}${r.score.delta !== 0 ? ` by ${Math.abs(r.score.delta)} points` : ' steady'} over the last 7 days${r.score.delta > 0 ? ', meaning more risk' : r.score.delta < 0 ? ', meaning less risk' : ''}.`)
    }
    return items.slice(0, 3)
}

function buildActions(r) {
    const actions = []
    const open = r.findings.open || {}
    const top = r.findings.top[0]
    if ((open.CRITICAL || 0) > 0) {
        actions.push({
            title: `Fix ${plural(open.CRITICAL, 'critical finding')}`,
            why: top ? `Start with “${top.name}” on ${agentName(top.apiCollectionId)}, open for ${plural(top.openDays, 'day')}.` : 'Critical findings can be exploited directly.',
        })
    }
    if (r.agents.coveragePercent !== null && r.agents.coveragePercent < 100) {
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
    const worstCategory = r.redTeam.categories.find((c) => c.failed > 0)
    if (worstCategory) {
        actions.push({ title: `Harden against “${worstCategory.name}”`, why: `${plural(worstCategory.failed, 'test')} failed in this category this week.` })
    }
    if (actions.length < 3) {
        actions.push({ title: 'Review blocked prompts', why: 'Check the guardrail events of the week for agents that are targeted repeatedly.' })
    }
    return actions.slice(0, 3)
}

// ---- Pages ----

// Agents covered by a guardrail policy, from the total and the coverage percentage.
function coveredAgents(r) {
    return r.agents.total !== null && r.agents.coveragePercent !== null
        ? Math.round((r.agents.total * r.agents.coveragePercent) / 100) : null
}

function PageOne({ r, customer, period }) {
    const scoreDelta = r.score.delta
    const covered = coveredAgents(r)
    return (
        <div className="awr-page">
            <ReportHeader page={1} period={period} customer={customer} big />
            <section className="awr-score-row">
                <div className="awr-score-card">
                    <span className="awr-score-head">
                        <span className="awr-small awr-strong awr-muted">Agent posture score</span>
                        {/* The same band and label as the posture page's score card. */}
                        {riskBand(r.score.value) && (
                            <span className={`awr-pill awr-sev-${riskBand(r.score.value).severity.toLowerCase()}`}>
                                {RISK_LABEL_FOR_SEVERITY[riskBand(r.score.value).severity]}
                            </span>
                        )}
                    </span>
                    <span className="awr-score-line">
                        <span className="awr-score-value">{fmt(r.score.value)}</span>
                        <span className="awr-muted awr-16">/ 100</span>
                    </span>
                    <span className={`awr-small awr-strong awr-tone-${r.score.deltaTone || 'neutral'}`}>
                        {scoreDelta === null ? 'No score from 7 days ago' : `${scoreDelta > 0 ? '+' : scoreDelta < 0 ? '−' : '±'}${Math.abs(scoreDelta)} pts vs 7 days ago`}
                    </span>
                </div>
                <div className="awr-col awr-gap-8 awr-pt-4">
                    <h2 className="awr-h2">This week at a glance</h2>
                    <p className="awr-p">{buildGlance(r)}</p>
                </div>
            </section>
            <section className="awr-kpi-grid">
                <KpiTile label="AI agents protected" value={fmt(covered)}
                    sub={r.agents.total !== null ? `of ${fmt(r.agents.total)} agents · ${fmt(r.agents.coveragePercent)}% coverage` : '–'} />
                <KpiTile label="Red-team tests run" value={fmt(r.redTeam.testsRun)}
                    sub={changeText(change(r.redTeam.testsRun, r.redTeam.testsRunLastWeek))} />
                <KpiTile label="Prompt-injection attempts blocked" value={fmt(r.promptInjection.blocked)}
                    sub={changeText(change(r.promptInjection.blocked, r.promptInjection.blockedLastWeek))} />
                <KpiTile label="Guardrail violations" value={fmt(r.guardrail.violations)}
                    sub={changeText(change(r.guardrail.violations, r.guardrail.violationsLastWeek))} />
            </section>
            <section className="awr-two-col">
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-h2">Open findings by severity</h2>
                    <SeverityBoxes open={r.findings.open} newThisWeek={r.findings.newThisWeek} />
                </div>
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-h2">8-week trend</h2>
                    <TrendChart buckets={r.guardrail.trend} weekStart={r.weekStart} />
                </div>
            </section>
            <section className="awr-col awr-gap-12">
                <h2 className="awr-h2">Key highlights</h2>
                <ol className="awr-list">
                    {buildHighlights(r).map((text, i) => (
                        <li key={i}><span className="awr-num">{i + 1}</span><span className="awr-li-text">{text}</span></li>
                    ))}
                </ol>
            </section>
            <Footer customer={customer} />
        </div>
    )
}

function PageOneNoTests({ r, customer, period }) {
    const lastRunDate = r.lastRun?.endTimestamp ? fmtDate(r.lastRun.endTimestamp, true) : 'never'
    return (
        <div className="awr-page">
            <ReportHeader page={1} period={period} customer={customer} big />
            <section className="awr-warning">
                <span className="awr-warning-icon">
                    <svg aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="#9A4A06" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round"><path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z"></path><line x1="12" y1="9" x2="12" y2="13"></line><line x1="12" y1="17" x2="12.01" y2="17"></line></svg>
                </span>
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-warning-title">No red-team tests were run this week</h2>
                    <p className="awr-p">
                        None of your {r.agents.total !== null ? `${fmt(r.agents.total)} ` : ''}AI agents were tested between {fmtDate(r.weekStart)} and {fmtDate(r.weekEnd)}.
                        Without regular red-teaming, new prompt-injection weaknesses can go unnoticed. Schedule recurring tests to keep this report meaningful.
                    </p>
                    <div className="awr-buttons">
                        <a className="awr-btn" href={`${window.location.origin}/dashboard/testing`}>Schedule tests</a>
                        <a className="awr-btn-secondary" href="https://docs.akto.io">See the setup guide</a>
                    </div>
                </div>
            </section>
            <section className="awr-kpi-grid">
                <KpiTile label="AI agents protected" value={fmt(coveredAgents(r))}
                    sub={r.agents.total !== null ? `of ${fmt(r.agents.total)} agents · ${fmt(r.agents.coveragePercent)}% coverage` : '–'} />
                <KpiTile label="Red-team tests run" value="0" sub="No tests run" />
                <KpiTile label="Prompt-injection attempts blocked" value={fmt(r.promptInjection.blocked)}
                    sub={changeText(change(r.promptInjection.blocked, r.promptInjection.blockedLastWeek))} />
                <KpiTile label="Guardrail violations" value={fmt(r.guardrail.violations)}
                    sub={changeText(change(r.guardrail.violations, r.guardrail.violationsLastWeek))} />
            </section>
            <section className="awr-col awr-gap-10">
                <h2 className="awr-h2">Get back to full coverage</h2>
                <div className="awr-action-grid">
                    {[
                        ['Schedule recurring red-team tests', 'Run tests weekly so each report reflects your agents’ current state.'],
                        ['Add your agents to a test suite', r.agents.total !== null ? `You have ${plural(r.agents.total, 'agent')}. Include all of them in the recurring run.` : 'Include all of your agents in the recurring run.'],
                        ['Turn on runtime guardrails', 'Block prompt injection and data leakage in production while testing catches up.'],
                    ].map(([title, why], i) => (
                        <div key={i} className="awr-action">
                            <span className="awr-num">{i + 1}</span>
                            <span className="awr-action-title">{title}</span>
                            <span className="awr-small awr-muted awr-lh">{why}</span>
                        </div>
                    ))}
                </div>
            </section>
            <section className="awr-col awr-gap-10">
                <div className="awr-title-row awr-baseline awr-no-border">
                    <h2 className="awr-h2">Open findings from your last results</h2>
                    <span className="awr-small awr-muted">Last run: {lastRunDate}</span>
                </div>
                <SeverityBoxes open={r.findings.open} compact />
            </section>
            <Footer customer={customer} />
        </div>
    )
}

function PageTwo({ r, customer, period }) {
    return (
        <div className="awr-page awr-page-dense">
            <ReportHeader page={2} period={period} customer={customer} />
            <section className="awr-col awr-gap-8">
                <h2 className="awr-h2">Top open findings</h2>
                {r.findings.top.length === 0 ? <p className="awr-p awr-muted">No open findings.</p> : (
                    <table className="awr-table">
                        <thead><tr><th>Finding</th><th>Agent</th><th>Severity</th><th>Status</th><th className="awr-right awr-nowrap">Open for</th></tr></thead>
                        <tbody>
                            {r.findings.top.map((f, i) => (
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
                )}
            </section>
            <section className="awr-col awr-gap-8">
                <h2 className="awr-h2">Red-team results by attack category</h2>
                {r.redTeam.categories.length === 0 ? <p className="awr-p awr-muted">No red-team tests ran this week.</p> : (
                    <table className="awr-table">
                        <thead><tr><th>Attack category</th><th className="awr-right">Tests run</th><th className="awr-right">Failed</th><th className="awr-right">Pass rate</th><th className="awr-right">vs last week</th></tr></thead>
                        <tbody>
                            {r.redTeam.categories.slice(0, 4).map((c) => {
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
                )}
            </section>
            <section className="awr-col awr-gap-10">
                <h2 className="awr-h2">Recommended next steps</h2>
                <div className="awr-action-grid">
                    {buildActions(r).map((a, i) => (
                        <div key={i} className="awr-action">
                            <span className="awr-action-num">Action {i + 1}</span>
                            <span className="awr-action-title">{a.title}</span>
                            <span className="awr-small awr-muted awr-lh">{a.why}</span>
                        </div>
                    ))}
                </div>
            </section>
            <section className="awr-contact">
                <div className="awr-col awr-gap-4">
                    <span className="awr-14 awr-strong">Questions about this report?</span>
                    <span className="awr-13 awr-muted">Contact {CONTACT_EMAIL} for email support.</span>
                </div>
                <a className="awr-btn" href={`${window.location.origin}/dashboard/observe/agent-discovery`}>Open live dashboard</a>
            </section>
            <Footer customer={customer} />
        </div>
    )
}

// ---- Debug: where every number came from ----

function DebugPanel({ r }) {
    const rows = [
        ['Agent posture score', r.score.value, 'fetchArgusPostureSummary(asOf = week end) → postureScore.value (last hourly score before the week ended)'],
        ['Score change', r.score.delta, 'fetchArgusPostureSummary(asOf) → postureScore.delta (week end vs 7 days before)'],
        ['Agents (total)', r.agents.total, 'fetchArgusPostureSummary → kpis[assets] (today)'],
        ['Guardrail coverage %', r.agents.coveragePercent, 'fetchArgusPostureSummary → kpis[protectionCoverage] (today)'],
        ['Red-team tests run', `${r.redTeam.testsRun} (last week ${r.redTeam.testsRunLastWeek})`, 'fetchCategoryWiseScores(redteaming) → Σ pass+fail'],
        ['Red-team failed', r.redTeam.failed, 'fetchCategoryWiseScores → Σ fail'],
        ['Prompt injections blocked', `${fmt(r.promptInjection.blocked)} (last week ${fmt(r.promptInjection.blockedLastWeek)})`, 'fetchGuardrailActionCounts({subCategory:[PromptInjection]}) → total.blocked'],
        ['Guardrail violations', `${fmt(r.guardrail.violations)} (last week ${fmt(r.guardrail.violationsLastWeek)})`, 'fetchGuardrailActionCounts → total blocked+alerted+flagged'],
        ['Open findings', JSON.stringify(r.findings.open), 'fetchSeverityInfoForIssues(OPEN, created before week end) → Σ over agents'],
        ['New findings this week', JSON.stringify(r.findings.newThisWeek), 'fetchAllIssues(severity, creationTime in week) → open+fixed+ignored counts'],
        ['8-week trend', r.guardrail.trend.map((b) => b.blocked).join(', '), 'fetchGuardrailActionCounts(56 days) → days[].blocked summed per week'],
        ['Top policy', r.guardrail.topPolicies.map((p) => `${p.name}: ${p.count}`).join(', '), 'fetchGuardrailTopPolicies'],
        ['Last test run', r.lastRun ? `${r.lastRun.name} @ ${r.lastRun.endTimestamp}` : '–', 'retrieveAllCollectionTests (scheduled before week end; newest that finished before it)'],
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
                <tbody>{rows.map(([a, b, c]) => <tr key={a}><td>{a}</td><td>{b === null || b === undefined ? '–' : String(b)}</td><td className="awr-muted">{c}</td></tr>)}</tbody>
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
    const [report, setReport] = useState(null)
    const [error, setError] = useState(null)
    // This route is reachable by URL, so it checks access itself, like the dashboard view.
    const { allowed } = weeklyReportAccess()
    // Agent names come from the collections the dashboard loads on its own; re-render when they arrive.
    PersistStore((state) => state.collectionsMap)

    useEffect(() => {
        if (!allowed) return undefined
        let cancelled = false
        setReport(null)
        fetchArgusWeeklyReport(weekStart)
            .then((r) => { if (!cancelled) setReport(r) })
            .catch((e) => { if (!cancelled) setError(e?.message || String(e)) })
        return () => { cancelled = true }
    }, [weekStart, allowed])

    // Tells the PDF printer (puppeteer-replay) the data is in and the pages are drawn. Never set when access
    // is refused, so the printer times out and the email job fails and retries instead of mailing this message.
    useEffect(() => {
        if (allowed && (report || error)) window.__AKTO_REPORT_READY = true
    }, [allowed, report, error])

    if (!allowed) return <div className="awr-scroll"><p className="awr-p awr-muted">The weekly report is available to admins of accounts that have it enabled.</p></div>
    if (error) return <div className="awr-scroll"><p className="awr-p">Could not build the report: {error}</p></div>
    if (!report) return <div className="awr-scroll"><p className="awr-p awr-muted awr-loading">Loading report…</p></div>

    return (
        <div className="awr-scroll" id="argus-weekly-report" data-report-ready="true">
            <ArgusWeeklyReportPages report={report} forceNoTests={forceNoTests} />
            {debug && <DebugPanel r={report} />}
        </div>
    )
}

// The report's two pages, for the print route above and the dashboard view.
export function ArgusWeeklyReportPages({ report, forceNoTests }) {
    const customer = window.ACCOUNT_NAME || 'your team'
    const period = periodLabel(report.weekStart, report.weekStart + WEEK - 1)
    const noTests = forceNoTests || report.redTeam.testsRun === 0
    return (
        <>
            {noTests
                ? <PageOneNoTests r={report} customer={customer} period={period} />
                : <PageOne r={report} customer={customer} period={period} />}
            <PageTwo r={report} customer={customer} period={period} />
        </>
    )
}

export default ArgusWeeklyReport
