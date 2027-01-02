// Atlas weekly security report: two or three Letter-size pages, printed to PDF for the weekly email.
// Sections with nothing to show are left out.
// Print route: /dashboard/atlas/report/weekly?category=ENDPOINT&week=YYYY-MM-DD
// &debug=1 lists the API value behind every number.
import { useReportReady, useWeeklyReport } from '../weekly_report/useWeeklyReportAccess'
import { useSearchParams } from 'react-router-dom'
import { shortNameToCategory, getReportCategoryShortName } from '@/apps/main/labelHelper'
import PersistStore from '@/apps/main/PersistStore'
import {
    ReportHeader, Footer, KpiGrid, GlanceSection, Highlights, PrintedReport, TrendSection, showTrend, AllVsWeekBars, LaterPages, splitPages, reportSection,
    severitySection, tableHeight, barsHeight, NOTE_HEIGHT, SEVERITY_LABEL,
} from '../weekly_report/WeeklyReportParts'
import { fmt, periodLabel, plural, change, changeText, WEEK, weeklyReportAccess, PRODUCT_FEATURE, resolveWeekStart, isHidden, isLoaded, whenLoaded, tileValue } from '../weekly_report/shared'
import { fetchAtlasWeeklyReport, riskLabel } from './atlasWeeklyReportData'
import '../weekly_report/styles.css'

const categoryOverride = shortNameToCategory[getReportCategoryShortName()]
if (categoryOverride) {
    PersistStore.getState().setDashboardCategory(categoryOverride)
}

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
    } else if (isLoaded(r.endpoints.thisWeek)) {
        parts.push(`${plural(r.endpoints.thisWeek, 'endpoint')} reported AI activity this week.`)
    }
    if (isLoaded(r.discovery.agentsMcp)) {
        parts.push(`${plural(r.discovery.agentsMcp, 'AI agent or MCP server')} ${r.discovery.agentsMcp === 1 ? 'is' : 'are'} discovered.`)
    }
    if (r.discovery.unsanctioned > 0) {
        parts.push(`${plural(r.discovery.unsanctioned, 'unsanctioned tool')} ${r.discovery.unsanctioned === 1 ? 'needs' : 'need'} a decision.`)
    }
    const blocked = r.guardrail.blocked
    if (isLoaded(blocked)) {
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
    } else if (r.discovery.newlyDiscovered?.[0]) {
        const t = r.discovery.newlyDiscovered[0]
        items.push(`“${t.name}” (${t.type}) was newly discovered this week`
            + (t.risk ? ` at ${t.risk.label} risk` : '') + '.')
    } else if (r.discovery.newlyDiscovered) {
        items.push('No new AI agents or MCP servers were discovered this week.')
    }
    if (r.discovery.unsanctioned === null) {
        items.push('Unsanctioned AI tool data is unavailable.')
    } else if (r.discovery.topUnapproved) {
        const u = r.discovery.topUnapproved
        items.push(`“${u.name}” is the top unsanctioned tool`
            + (u.devices > 0 ? `, used on ${plural(u.devices, 'endpoint')}` : '')
            + '.')
    } else if (r.discovery.unsanctioned === 0) {
        items.push('No unsanctioned AI tools are currently detected.')
    }
    const diff = change(r.guardrail.blocked, r.guardrail.blockedLastWeek)
    if (diff !== null && r.guardrail.blockedLastWeek > 0) {
        const pct = Math.round((diff / r.guardrail.blockedLastWeek) * 100)
        items.push(`Policy violations blocked ${diff >= 0 ? 'rose' : 'fell'} ${Math.abs(pct)}% compared with last week (${fmt(r.guardrail.blockedLastWeek)} → ${fmt(r.guardrail.blocked)}).`)
    } else if (isLoaded(r.score?.delta)) {
        items.push(`Your AI risk score ${r.score.delta > 0 ? 'rose' : r.score.delta < 0 ? 'fell' : 'held'}${r.score.delta !== 0 ? ` by ${Math.abs(r.score.delta)} points` : ' steady'} vs last week${r.score.delta > 0 ? ', meaning more risk' : r.score.delta < 0 ? ', meaning less risk' : ''}.`)
    } else if (r.endpoints.stale7d === null) {
        items.push('Endpoint check-in data is unavailable.')
    } else if (isLoaded(r.endpoints.stale7d)) {
        items.push(`${plural(r.endpoints.stale7d, 'endpoint')} ${r.endpoints.stale7d === 1 ? 'has' : 'have'} not checked in for 7+ days.`)
    }
    return items.slice(0, 3)
}

function buildActions(r) {
    const actions = []
    const open = r.findings.open || {}
    const top = r.findings.top?.[0]
    if ((open.CRITICAL || 0) > 0) {
        actions.push({
            title: `Triage ${plural(open.CRITICAL, 'critical guardrail violation')}`,
            why: top
                ? `Start with “${top.name}” on ${top.endpoint || 'an agent'}, open for ${plural(top.openDays, 'day')}.`
                : 'Critical guardrail violations need an owner and a next step.',
        })
    }
    const topFramework = (r.compliance?.frameworks || []).find((row) => (row.total || 0) > 0)
    if (topFramework) {
        actions.push({
            title: `Review ${topFramework.label} violations`,
            why: `${plural(topFramework.total, 'violation')} ${topFramework.total === 1 ? 'touches' : 'touch'} this framework, ${fmt(topFramework.thisWeek)} of them this week.`,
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

function ScoreCard({ score }) {
    const { value = null, delta = null } = score || {}
    const band = riskLabel(value)
    return (
        <div className="awr-score-card">
            <span className="awr-score-head">
                <span className="awr-small awr-strong awr-muted">AI risk score</span>
                {band && (
                    <span className={`awr-pill awr-sev-${band.severity.toLowerCase()}`}>{band.label}</span>
                )}
            </span>
            <span className="awr-score-line">
                <span className="awr-score-value">{fmt(value)}</span>
                <span className="awr-muted awr-16">/ 100</span>
            </span>
            <span className="awr-small awr-strong awr-tone-neutral">
                {delta === null
                    ? 'No score from last week'
                    : `${delta > 0 ? '+' : delta < 0 ? '−' : '±'}${Math.abs(delta)} pts vs last week`}
            </span>
        </div>
    )
}

function PageOne({ r, customer, period, pageCount }) {
    const trendShown = showTrend(r.discovery.trend, 'discovered')
    const severity = severitySection('Open guardrail violations by severity', r.findings, { row: !trendShown })
    const tile = (label, value, lastWeek) => ({ label, value: tileValue(value), sub: changeText(change(value, lastWeek)) })
    return (
        <div className="awr-page">
            <ReportHeader page={1} pageCount={pageCount} period={period} customer={customer} big product="Atlas"
                title="AI usage across your workforce, this week" />
            <GlanceSection scoreCard={isHidden(r.score) ? null : <ScoreCard score={r.score} />} text={buildGlance(r)} />
            <KpiGrid tiles={[
                tile('Endpoints monitored', r.endpoints.thisWeek, r.endpoints.lastWeek),
                tile('AI agents & MCP servers discovered', r.discovery.agentsMcp, r.discovery.agentsMcpLastWeek),
                tile('Unsanctioned AI tools detected', r.discovery.unsanctioned, r.discovery.unsanctionedLastWeek),
                tile('Policy violations blocked', r.guardrail.blocked, r.guardrail.blockedLastWeek),
            ]} />
            {(severity || trendShown) && (
                <section className={severity && trendShown ? 'awr-two-col' : 'awr-col'}>
                    {severity?.node}
                    {trendShown && (
                        <TrendSection wide={!severity} buckets={r.discovery.trend} weekStart={r.weekStart} valueKey="discovered"
                            ariaLabel="AI tools discovered, last 8 weeks"
                            caption="AI agents & MCP servers discovered, per week" />
                    )}
                </section>
            )}
            <Highlights items={buildHighlights(r)} />
            <Footer customer={customer} />
        </div>
    )
}

function ViolationsTable({ rows }) {
    return (
        <table className="awr-table">
            <thead><tr><th>Policy</th><th>Agent / tool</th><th>Severity</th><th>Status</th><th className="awr-right awr-nowrap">Open for</th></tr></thead>
            <tbody>
                {rows.map((f, i) => (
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
    )
}

function NewToolsTable({ rows }) {
    return (
        <table className="awr-table">
            <thead><tr><th>Name</th><th>Type</th><th className="awr-right">Endpoints</th><th>Risk</th><th>Status</th></tr></thead>
            <tbody>
                {rows.map((t, i) => (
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
    )
}

function laterPages(r) {
    const { compliance, findings, discovery } = r
    const frameworks = whenLoaded(compliance, (c) => c.frameworks)
    return splitPages({
        details: [
            reportSection({
                title: 'Top open guardrail violations',
                data: findings.top,
                height: tableHeight(findings.top?.length),
                unavailable: 'Open guardrail violations are unavailable.',
                render: (rows) => <ViolationsTable rows={rows} />,
            }),
            reportSection({
                title: 'Newly discovered AI agents & MCP servers',
                data: discovery.newlyDiscovered,
                height: tableHeight(discovery.newlyDiscovered?.length),
                unavailable: 'Newly discovered tools are unavailable.',
                render: (rows) => <NewToolsTable rows={rows} />,
            }),
        ],
        compliance: [
            reportSection({
                title: 'Violations by framework',
                data: frameworks,
                height: barsHeight(frameworks?.length) + (compliance?.truncated ? NOTE_HEIGHT : 0),
                intro: compliance && `Guardrail violations have touched ${plural(frameworks.length, 'framework')} to date, ${fmt(compliance.total)} in all and ${fmt(compliance.thisWeek)} of them this week.`,
                unavailable: 'Compliance data is unavailable.',
                render: (rows) => (
                    <>
                        <AllVsWeekBars rows={rows} seriesLabel="Guardrails" ariaLabel="Guardrail violations by framework, all and this week" />
                        {compliance.truncated && (
                            <p className="awr-gap-line">
                                Based on the most recent {fmt(compliance.sampleLimit)} active guardrail violations.
                            </p>
                        )}
                    </>
                ),
            }),
        ],
        actions: buildActions(r),
        dashboardPath: '/dashboard/security-posture',
    })
}

function DebugPanel({ r }) {
    const rows = [
        ['AI risk score', whenLoaded(r.score, (s) => s.value), 'fetchPostureSummary → kpis[riskScore].value'],
        ['Score change', whenLoaded(r.score, (s) => s.delta), 'fetchPostureSummary → kpis[riskScore].delta (vs prior equal window)'],
        ['Endpoints monitored', tileValue(r.endpoints.thisWeek, (n) => `${n} (last week ${r.endpoints.lastWeek})`), 'fetchAtlasDevices → lastHeartbeat ≥ week start and firstSeen ≤ week end'],
        ['Stale endpoints (7d+)', r.endpoints.stale7d, 'fetchAtlasDevices → lastHeartbeat older than 7 days'],
        ['Agents & MCP discovered', tileValue(r.discovery.agentsMcp, (n) => `${n} (last week end ${r.discovery.agentsMcpLastWeek})`), 'fetchAtlasTools category agents|mcp, firstSeen ≤ week end'],
        ['Unsanctioned tools', r.discovery.unsanctioned, 'fetchAtlasTools governable UNAPPROVED with firstSeen ≤ week end'],
        ['Policy violations blocked', tileValue(r.guardrail.blocked, (n) => `${fmt(n)} (last week ${fmt(r.guardrail.blockedLastWeek)})`), 'fetchGuardrailActionCounts → total.blocked'],
        ['Open guardrail violations', JSON.stringify(r.findings.open), 'fetchCountBySeverity(ACTIVE)'],
        ['New violations this week', JSON.stringify(r.findings.newThisWeek), 'fetchCountBySeverity(week range)'],
        ['Top open violations', whenLoaded(r.findings.top, (rows) => rows.map((f) => f.name).join(', ') || '–'), 'fetchSuspectSampleData(ACTIVE, sortBySeverity)'],
        ['8-week trend', whenLoaded(r.discovery.trend, (buckets) => buckets.map((b) => b.discovered).join(', ')), 'fetchAtlasTools firstSeen bucketed by week'],
        ['Newly discovered', whenLoaded(r.discovery.newlyDiscovered, (rows) => rows.map((t) => t.name).join(', ')), 'fetchAtlasTools firstSeen in week, agents|mcp'],
        ['Compliance', whenLoaded(r.compliance, (c) => `${fmt(c.total)} violations, ${fmt(c.thisWeek)} this week`), 'fetchSuspectSampleData(ACTIVE) + loadGuardrailComplianceMap → resolveComplianceClauseMap'],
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

const AtlasWeeklyReport = () => {
    const [searchParams] = useSearchParams()
    const weekStart = resolveWeekStart(searchParams.get('week'))
    const debug = searchParams.get('debug') === '1'
    const { allowed: eligible } = weeklyReportAccess(PRODUCT_FEATURE.ATLAS)
    const state = useWeeklyReport('ENDPOINT', eligible, fetchAtlasWeeklyReport, weekStart)
    useReportReady(state)

    return (
        <PrintedReport id="atlas-weekly-report" state={state}>
            {(report) => (
                <>
                    <AtlasWeeklyReportPages report={report} />
                    {debug && <DebugPanel r={report} />}
                </>
            )}
        </PrintedReport>
    )
}

export function AtlasWeeklyReportPages({ report }) {
    const customer = window.ACCOUNT_NAME || 'your team'
    const period = periodLabel(report.weekStart, report.weekStart + WEEK - 1)
    const pages = laterPages(report)
    return (
        <>
            <PageOne r={report} customer={customer} period={period} pageCount={pages.length + 1} />
            <LaterPages pages={pages} customer={customer} period={period} product="Atlas" />
        </>
    )
}

export default AtlasWeeklyReport
