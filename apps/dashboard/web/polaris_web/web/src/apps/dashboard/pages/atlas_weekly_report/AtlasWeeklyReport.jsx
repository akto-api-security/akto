// Atlas weekly security report: three Letter-size pages, printed to PDF for the weekly email.
// Print route: /dashboard/atlas/report/weekly?category=ENDPOINT&week=YYYY-MM-DD
// &debug=1 lists the API value behind every number.
import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { shortNameToCategory, getReportCategoryShortName } from '@/apps/main/labelHelper'
import PersistStore from '@/apps/main/PersistStore'
import { ReportHeader, Footer, KpiTile, TrendChart, SeverityBoxes, CoverageBars, SEVERITY_LABEL } from '../weekly_report/WeeklyReportParts'
import { fmt, periodLabel, plural, change, changeText, WEEK, weeklyReportAccess, PRODUCT_FEATURE, resolveWeekStart, coverageTotals, uncoveredLine } from '../weekly_report/shared'
import { fetchAtlasWeeklyReport, riskLabel } from './atlasWeeklyReportData'
import { ATLAS_COMPLIANCE_SERIES } from './atlasComplianceDummyData'
import '../weekly_report/styles.css'

const categoryOverride = shortNameToCategory[getReportCategoryShortName()]
if (categoryOverride) {
    PersistStore.getState().setDashboardCategory(categoryOverride)
}

const CONTACT_EMAIL = 'support@akto.io'
const STATUS_LABEL = {
    ACTIVE: 'Open',
    OPEN: 'Open',
    UNDER_REVIEW: 'Under review',
    IGNORED: 'Ignored',
    FIXED: 'Fixed',
}

function buildGlance(r) {
    const parts = []
    if (r.endpoints.thisWeek === null) {
        parts.push('Endpoint activity for this week is unavailable.')
    } else {
        parts.push(`${plural(r.endpoints.thisWeek, 'endpoint')} reported AI activity this week.`)
    }
    if (r.discovery.agentsMcp !== null) {
        parts.push(`${plural(r.discovery.agentsMcp, 'AI agent or MCP server')} ${r.discovery.agentsMcp === 1 ? 'is' : 'are'} discovered.`)
    }
    if (r.discovery.unsanctioned > 0) {
        parts.push(`${plural(r.discovery.unsanctioned, 'unsanctioned tool')} ${r.discovery.unsanctioned === 1 ? 'needs' : 'need'} a decision.`)
    }
    const blocked = r.guardrail.blocked
    if (blocked !== null) {
        parts.push(`Guardrails blocked ${plural(blocked, 'policy violation')}.`)
    }
    const openCrit = r.findings.open?.CRITICAL || 0
    if (openCrit > 0) {
        parts.push(`Start with the ${plural(openCrit, 'open critical guardrail violation')}.`)
    }
    return parts.join(' ')
}

function buildHighlights(r) {
    const items = []
    if (r.discovery.newlyDiscovered === null) {
        items.push('Newly discovered AI agents and MCP servers are unavailable.')
    } else if (r.discovery.newMcp) {
        items.push(`A new MCP server “${r.discovery.newMcp.name}” was discovered this week`
            + (r.discovery.newMcp.risk ? ` (${r.discovery.newMcp.risk.label} risk)` : '')
            + (r.discovery.newMcp.endpoints ? ` on ${plural(r.discovery.newMcp.endpoints, 'endpoint')}` : '')
            + '.')
    } else if (r.discovery.newlyDiscovered[0]) {
        const t = r.discovery.newlyDiscovered[0]
        items.push(`“${t.name}” (${t.type}) was newly discovered this week`
            + (t.risk ? ` at ${t.risk.label} risk` : '') + '.')
    } else {
        items.push('No new AI agents or MCP servers were discovered this week.')
    }
    if (r.discovery.unsanctioned === null) {
        items.push('Unsanctioned AI tool data is unavailable.')
    } else if (r.discovery.topUnapproved) {
        const u = r.discovery.topUnapproved
        items.push(`“${u.name}” is the top unsanctioned tool`
            + (u.devices > 0 ? `, used on ${plural(u.devices, 'endpoint')}` : '')
            + '.')
    } else {
        items.push('No unsanctioned AI tools are currently detected.')
    }
    const diff = change(r.guardrail.blocked, r.guardrail.blockedLastWeek)
    if (diff !== null && r.guardrail.blockedLastWeek > 0) {
        const pct = Math.round((diff / r.guardrail.blockedLastWeek) * 100)
        items.push(`Policy violations blocked ${diff >= 0 ? 'rose' : 'fell'} ${Math.abs(pct)}% compared with last week (${fmt(r.guardrail.blockedLastWeek)} → ${fmt(r.guardrail.blocked)}).`)
    } else if (r.score.delta !== null && r.score.delta !== undefined) {
        items.push(`Your AI risk score ${r.score.delta > 0 ? 'rose' : r.score.delta < 0 ? 'fell' : 'held'}${r.score.delta !== 0 ? ` by ${Math.abs(r.score.delta)} points` : ' steady'} vs last week${r.score.delta > 0 ? ', meaning more risk' : r.score.delta < 0 ? ', meaning less risk' : ''}.`)
    } else if (r.endpoints.stale7d === null) {
        items.push('Endpoint check-in data is unavailable.')
    } else {
        items.push(`${plural(r.endpoints.stale7d, 'endpoint')} ${r.endpoints.stale7d === 1 ? 'has' : 'have'} not checked in for 7+ days.`)
    }
    return items.slice(0, 3)
}

function buildActions(r) {
    const actions = []
    const open = r.findings.open || {}
    const top = r.findings.top[0]
    if ((open.CRITICAL || 0) > 0) {
        actions.push({
            title: `Triage ${plural(open.CRITICAL, 'critical guardrail violation')}`,
            why: top
                ? `Start with “${top.name}” on ${top.endpoint || 'an agent'}, open for ${plural(top.openDays, 'day')}.`
                : 'Critical guardrail violations need an owner and a next step.',
        })
    }
    const gaps = r.compliance?.uncovered || []
    if (gaps.length > 0) {
        actions.push({
            title: `Cover ${plural(gaps.length, 'compliance clause')} with no guardrail activity`,
            why: `Start with ${gaps.slice(0, 2).join(' and ')}.`,
        })
    }
    if (r.discovery.unsanctioned > 0) {
        actions.push({
            title: `Review ${plural(r.discovery.unsanctioned, 'unsanctioned AI tool')}`,
            why: r.discovery.topUnapproved
                ? `Start with “${r.discovery.topUnapproved.name}”, then approve, block or mark under review.`
                : 'Decide which tools are sanctioned for your workforce.',
        })
    }
    if (r.endpoints.stale7d > 0) {
        actions.push({
            title: 'Confirm endpoints are reporting',
            why: `${plural(r.endpoints.stale7d, 'endpoint')} ${r.endpoints.stale7d === 1 ? 'has' : 'have'} not checked in for 7+ days. Check the Endpoints page.`,
        })
    }
    if ((open.HIGH || 0) > 0) {
        actions.push({
            title: `Triage ${plural(open.HIGH, 'high-severity guardrail violation')}`,
            why: 'Assign each one an owner and a target date.',
        })
    }
    if (actions.length < 3) {
        actions.push({
            title: 'Set your AI usage policies',
            why: 'Decide which AI tools and MCP servers are approved across your fleet.',
        })
    }
    return actions.slice(0, 3)
}

function PageOne({ r, customer, period }) {
    const scoreDelta = r.score.delta
    const band = riskLabel(r.score.value)
    return (
        <div className="awr-page">
            <ReportHeader page={1} period={period} customer={customer} big product="Atlas"
                title="AI usage across your workforce, this week" />
            <section className="awr-score-row">
                <div className="awr-score-card">
                    <span className="awr-score-head">
                        <span className="awr-small awr-strong awr-muted">AI risk score</span>
                        {band && (
                            <span className={`awr-pill awr-sev-${band.severity.toLowerCase()}`}>{band.label}</span>
                        )}
                    </span>
                    <span className="awr-score-line">
                        <span className="awr-score-value">{fmt(r.score.value)}</span>
                        <span className="awr-muted awr-16">/ 100</span>
                    </span>
                    <span className="awr-small awr-strong awr-tone-neutral">
                        {scoreDelta === null || scoreDelta === undefined
                            ? 'No score from last week'
                            : `${scoreDelta > 0 ? '+' : scoreDelta < 0 ? '−' : '±'}${Math.abs(scoreDelta)} pts vs last week`}
                    </span>
                </div>
                <div className="awr-col awr-gap-8 awr-pt-4">
                    <h2 className="awr-h2">This week at a glance</h2>
                    <p className="awr-p">{buildGlance(r)}</p>
                </div>
            </section>
            <section className="awr-kpi-grid">
                <KpiTile label="Endpoints monitored" value={fmt(r.endpoints.thisWeek)}
                    sub={changeText(change(r.endpoints.thisWeek, r.endpoints.lastWeek))} />
                <KpiTile label="AI agents & MCP servers discovered" value={fmt(r.discovery.agentsMcp)}
                    sub={changeText(change(r.discovery.agentsMcp, r.discovery.agentsMcpLastWeek))} />
                <KpiTile label="Unsanctioned AI tools detected" value={fmt(r.discovery.unsanctioned)}
                    sub={changeText(change(r.discovery.unsanctioned, r.discovery.unsanctionedLastWeek))} />
                <KpiTile label="Policy violations blocked" value={fmt(r.guardrail.blocked)}
                    sub={changeText(change(r.guardrail.blocked, r.guardrail.blockedLastWeek))} />
            </section>
            <section className="awr-two-col">
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-h2">Compliance coverage</h2>
                    <CoverageBars rows={r.compliance?.frameworks} series={ATLAS_COMPLIANCE_SERIES} compact
                        ariaLabel="Top frameworks by guardrail coverage" />
                    <span className="awr-muted awr-small">Top frameworks by coverage. Full detail is on page 3.</span>
                </div>
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-h2">8-week trend</h2>
                    {r.discovery.trend === null
                        ? <p className="awr-p awr-muted">Discovery trend is unavailable.</p>
                        : (
                            <TrendChart buckets={r.discovery.trend} weekStart={r.weekStart} valueKey="discovered"
                                ariaLabel="AI tools discovered, last 8 weeks"
                                caption="AI agents & MCP servers discovered, per week" />
                        )}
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

function PageTwo({ r, customer, period }) {
    return (
        <div className="awr-page awr-page-dense">
            <ReportHeader page={2} period={period} customer={customer} product="Atlas" title="This week in detail" />
            <section className="awr-col awr-gap-8">
                <h2 className="awr-h2">Open guardrail violations by severity</h2>
                <SeverityBoxes open={r.findings.open} newThisWeek={r.findings.newThisWeek} row />
            </section>
            <section className="awr-col awr-gap-8">
                <h2 className="awr-h2">Top open guardrail violations</h2>
                {r.findings.top.length === 0 ? <p className="awr-p awr-muted">No open guardrail violations.</p> : (
                    <table className="awr-table">
                        <thead><tr><th>Policy</th><th>Agent / tool</th><th>Severity</th><th>Status</th><th className="awr-right awr-nowrap">Open for</th></tr></thead>
                        <tbody>
                            {r.findings.top.map((f, i) => (
                                <tr key={i}>
                                    <td className="awr-strong-500 awr-clip awr-w-finding" title={f.name}>{f.name}</td>
                                    <td className="awr-clip awr-w-agent" title={f.endpoint}>{f.endpoint || '–'}</td>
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
                <h2 className="awr-h2">Newly discovered AI agents &amp; MCP servers</h2>
                {r.discovery.newlyDiscovered === null ? (
                    <p className="awr-p awr-muted">Newly discovered tools are unavailable.</p>
                ) : r.discovery.newlyDiscovered.length === 0 ? (
                    <p className="awr-p awr-muted">No new AI agents or MCP servers this week.</p>
                ) : (
                    <table className="awr-table">
                        <thead><tr><th>Name</th><th>Type</th><th className="awr-right">Endpoints</th><th>Risk</th><th>Status</th></tr></thead>
                        <tbody>
                            {r.discovery.newlyDiscovered.map((t, i) => (
                                <tr key={i}>
                                    <td className="awr-strong-500 awr-clip awr-w-finding" title={t.name}>{t.name}</td>
                                    <td>{t.type}</td>
                                    <td className="awr-right">{fmt(t.endpoints)}</td>
                                    <td>{t.risk
                                        ? <span className={`awr-pill awr-sev-${t.risk.severity.toLowerCase()}`}>{t.risk.label}</span>
                                        : '–'}</td>
                                    <td>{t.status}</td>
                                </tr>
                            ))}
                        </tbody>
                    </table>
                )}
            </section>
            <Footer customer={customer} />
        </div>
    )
}

function PageThree({ r, customer, period }) {
    const compliance = r.compliance
    const totals = coverageTotals(compliance?.frameworks)
    return (
        <div className="awr-page awr-page-dense">
            <ReportHeader page={3} period={period} customer={customer} product="Atlas" title="Compliance & next steps" />
            {!compliance ? (
                <p className="awr-p awr-muted">Compliance coverage is unavailable.</p>
            ) : (
                <>
                    <p className="awr-p">
                        Guardrail traffic exercised {fmt(totals.covered)} of {fmt(totals.total)} clauses across {plural(compliance.frameworks.length, 'framework')} this week
                        {totals.covered === totals.lastCovered
                            ? ', unchanged from last week'
                            : `, ${totals.covered > totals.lastCovered ? 'up' : 'down'} from ${fmt(totals.lastCovered)}`}.
                    </p>
                    <section className="awr-col awr-gap-8">
                        <h2 className="awr-h2">Coverage by framework</h2>
                        <CoverageBars rows={compliance.frameworks} series={ATLAS_COMPLIANCE_SERIES}
                            ariaLabel="Guardrail coverage by framework" />
                        <p className="awr-gap-line">{uncoveredLine(compliance.uncovered)}</p>
                    </section>
                    <section className="awr-col awr-gap-8">
                        <h2 className="awr-h2">Most violated clauses this week</h2>
                        <table className="awr-table">
                            <thead><tr><th>Framework</th><th>Clause</th><th className="awr-right">Violations</th><th className="awr-right">Blocked</th></tr></thead>
                            <tbody>
                                {compliance.violated.map((row, i) => (
                                    <tr key={i}>
                                        <td className="awr-nowrap">{row.framework}</td>
                                        <td className="awr-strong-500 awr-clip" title={row.clause}>{row.clause}</td>
                                        <td className="awr-right">{fmt(row.violations)}</td>
                                        <td className="awr-right">{fmt(row.blocked)}</td>
                                    </tr>
                                ))}
                            </tbody>
                        </table>
                    </section>
                </>
            )}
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
                <a className="awr-btn" href={`${window.location.origin}/dashboard/security-posture`}>Open live dashboard</a>
            </section>
            <Footer customer={customer} />
        </div>
    )
}

function DebugPanel({ r }) {
    const rows = [
        ['AI risk score', r.score.value, 'fetchPostureSummary → kpis[riskScore].value'],
        ['Score change', r.score.delta, 'fetchPostureSummary → kpis[riskScore].delta (vs prior equal window)'],
        ['Endpoints monitored', `${r.endpoints.thisWeek} (last week ${r.endpoints.lastWeek})`, 'fetchAtlasDevices → lastHeartbeat ≥ week start and firstSeen ≤ week end'],
        ['Stale endpoints (7d+)', r.endpoints.stale7d, 'fetchAtlasDevices → lastHeartbeat older than 7 days'],
        ['Agents & MCP discovered', `${r.discovery.agentsMcp} (last week end ${r.discovery.agentsMcpLastWeek})`, 'fetchAtlasTools category agents|mcp, firstSeen ≤ week end'],
        ['Unsanctioned tools', r.discovery.unsanctioned, 'fetchAtlasTools governable UNAPPROVED with firstSeen ≤ week end'],
        ['Policy violations blocked', `${fmt(r.guardrail.blocked)} (last week ${fmt(r.guardrail.blockedLastWeek)})`, 'fetchGuardrailActionCounts → total.blocked'],
        ['Open guardrail violations', JSON.stringify(r.findings.open), 'fetchCountBySeverity(ACTIVE)'],
        ['New violations this week', JSON.stringify(r.findings.newThisWeek), 'fetchCountBySeverity(week range)'],
        ['Top open violations', (r.findings.top || []).map((f) => f.name).join(', ') || '–', 'fetchSuspectSampleData(ACTIVE, sortBySeverity)'],
        ['8-week trend', r.discovery.trend === null ? '–' : r.discovery.trend.map((b) => b.discovered).join(', '), 'fetchAtlasTools firstSeen bucketed by week'],
        ['Newly discovered', r.discovery.newlyDiscovered === null ? '–' : r.discovery.newlyDiscovered.map((t) => t.name).join(', '), 'fetchAtlasTools firstSeen in week, agents|mcp'],
        ['Compliance', 'dummy data', 'atlasComplianceDummyData.js'],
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

const AtlasWeeklyReport = () => {
    const [searchParams] = useSearchParams()
    const weekStart = resolveWeekStart(searchParams.get('week'))
    const debug = searchParams.get('debug') === '1'
    const [report, setReport] = useState(null)
    const [error, setError] = useState(null)
    const { allowed } = weeklyReportAccess(PRODUCT_FEATURE.ATLAS)

    useEffect(() => {
        if (!allowed) return undefined
        let cancelled = false
        setReport(null)
        fetchAtlasWeeklyReport(weekStart)
            .then((r) => { if (!cancelled) setReport(r) })
            .catch((e) => { if (!cancelled) setError(e?.message || String(e)) })
        return () => { cancelled = true }
    }, [weekStart, allowed])

    useEffect(() => {
        if (allowed && (report || error)) window.__AKTO_REPORT_READY = true
    }, [allowed, report, error])

    if (!allowed) return <div className="awr-scroll"><p className="awr-p awr-muted">The weekly report is available to admins of accounts that have it enabled.</p></div>
    if (error) return <div className="awr-scroll"><p className="awr-p">Could not build the report: {error}</p></div>
    if (!report) return <div className="awr-scroll"><p className="awr-p awr-muted awr-loading">Loading report…</p></div>

    return (
        <div className="awr-scroll" id="atlas-weekly-report" data-report-ready="true">
            <AtlasWeeklyReportPages report={report} />
            {debug && <DebugPanel r={report} />}
        </div>
    )
}

export function AtlasWeeklyReportPages({ report }) {
    const customer = window.ACCOUNT_NAME || 'your team'
    const period = periodLabel(report.weekStart, report.weekStart + WEEK - 1)
    return (
        <>
            <PageOne r={report} customer={customer} period={period} />
            <PageTwo r={report} customer={customer} period={period} />
            <PageThree r={report} customer={customer} period={period} />
        </>
    )
}

export default AtlasWeeklyReport
