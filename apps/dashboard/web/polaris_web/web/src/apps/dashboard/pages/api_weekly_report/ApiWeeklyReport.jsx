import { useReportReady, useWeeklyReport } from '../weekly_report/useWeeklyReportAccess'
import { useSearchParams } from 'react-router-dom'
import PersistStore from '@/apps/main/PersistStore'
import { resolveWeekStart, fmt, fmtDate, periodLabel, plural, change, changeText, isHidden, isLoaded, tileValue } from '../weekly_report/shared'
import WeeklyReportView from '../weekly_report/WeeklyReportView'
import {
    ReportHeader, Footer, KpiGrid, GlanceSection, Highlights, PrintedReport, ReportContact, TrendChart, SeverityBoxes, SEVERITY_LABEL,
} from '../weekly_report/WeeklyReportParts'
import { apiWeeklyReportAccess, fetchApiWeeklyReport } from './apiWeeklyReportData'
import './styles.css'

const STATUS_LABEL = { OPEN: 'Open', FIXED: 'Fixed', IGNORED: 'Ignored' }

// The SaaS printer opens the dashboard through its internal service address.
const dashboard = () => window.IS_SAAS === 'true' && window.location.hostname === 'akto-api-security-dashboard'
    ? 'https://app.akto.io/dashboard' : `${window.location.origin}/dashboard`

function Coverage({ r }) {
    if (isHidden(r.coverage)) return null
    return (
        <div className="api-weekly-coverage">
            <span>Testing coverage over the last 30 days</span>
            <strong>{r.coverageTotal === 0 ? 'No APIs in inventory' : r.coverage === null ? 'Unavailable' : `${r.coverage}%`}</strong>
        </div>
    )
}

function Metrics({ r }) {
    const metric = (n) => n >= 1000000 ? <span className="api-weekly-large">{fmt(n)}</span> : fmt(n)
    const delta = (value, previous) => value === null ? 'Unavailable' : changeText(change(value, previous))
    return (
        <KpiGrid tiles={[
            { label: 'APIs in inventory', value: tileValue(r.inventory, metric), sub: delta(r.inventory, r.previousInventory) },
            { label: 'New APIs discovered', value: tileValue(r.added, metric), sub: delta(r.added, r.previousAdded) },
            { label: 'Security tests run', value: tileValue(r.tests, metric), sub: r.tests === 0 ? 'No tests run' : delta(r.tests, r.previousTests) },
            { label: 'Endpoints with sensitive data', value: tileValue(r.sensitive, metric), sub: r.sensitive === null ? 'Unavailable' : 'Current inventory' },
        ]} />
    )
}

function Actions({ title, items }) {
    if (items.length === 0) return null
    return (
        <section className="awr-col awr-gap-10">
            <h2 className="awr-h2">{title}</h2>
            <div className="awr-action-grid">
                {items.map(([name, detail], i) => (
                    <div className="awr-action" key={name}>
                        <span className="awr-action-num">Action {i + 1}</span>
                        <span className="awr-action-title">{name}</span>
                        <span className="awr-small awr-muted awr-lh">{detail}</span>
                    </div>
                ))}
            </div>
        </section>
    )
}

function NoTests({ r }) {
    const empty = r.inventory === 0
    return (
        <>
            <section className="awr-warning">
                <span className="awr-warning-icon" aria-hidden="true">!</span>
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-warning-title">{empty ? 'No APIs in inventory at week end' : 'No security tests recorded this week'}</h2>
                    <p className="awr-p">{empty
                        ? 'Connect a traffic source to discover APIs, then include them in a test suite.'
                        : 'Untested APIs may have vulnerabilities this report cannot show. Schedule regular tests and include newly discovered APIs.'}</p>
                    <div className="awr-buttons">
                        <a className="awr-btn" href={`${dashboard()}/testing`}>Schedule tests</a>
                        <a className="awr-btn-secondary" href="https://docs.akto.io/api-security-testing/concepts/test">See the setup guide</a>
                    </div>
                </div>
            </section>
            <Metrics r={r} />
            <Coverage r={r} />
            <Actions title="Improve testing coverage" items={[
                ['Schedule recurring tests', 'Run your most important API collections every week.'],
                ['Expand your test suite', 'Include new endpoints and APIs that handle sensitive data.'],
                ['Turn on discovery alerts', 'Review new APIs as soon as they appear in inventory.'],
            ]} />
            {!isHidden(r.findings.open) && (
                <section className="awr-col awr-gap-10">
                    <div className="awr-title-row awr-baseline">
                        <h2 className="awr-h2">Open findings from earlier results</h2>
                        <span className="awr-small awr-muted">{r.lastRun ? `Last run · ${fmtDate(r.lastRun, true)}` : 'No prior run available'}</span>
                    </div>
                    <SeverityBoxes open={r.findings.open} compact />
                </section>
            )}
        </>
    )
}

function buildGlance(r, urgent) {
    const testsVisible = !isHidden(r.tests)
    const parts = []
    if (testsVisible) {
        parts.push(r.tests === null ? 'Test results are unavailable.' : `Akto recorded ${plural(r.tests, 'security test')} this week.`)
    }
    if (urgent === null) {
        parts.push('Review open findings in the dashboard.')
    } else if (urgent > 0) {
        parts.push(`${plural(urgent, 'critical or high finding')} remain${urgent === 1 ? 's' : ''} open. Start with the highest severity finding on page 2.`)
    } else if (urgent === 0) {
        parts.push(`No critical or high findings remain open.${testsVisible ? ' Prioritize testing newly discovered APIs.' : ''}`)
    }
    return parts.join(' ')
}

function buildHighlights(r) {
    const { newThisWeek, trend } = r.findings
    const items = []
    if (trend) {
        const discoveries = trend[trend.length - 1].value
        const previous = trend[trend.length - 2].value
        items.push(discoveries === null ? 'New vulnerability counts are unavailable.' :
            `${fmt(discoveries)} new ${discoveries === 1 ? 'vulnerability' : 'vulnerabilities'}${previous === null ? '' : ` compared with ${fmt(previous)} last week`}.`)
        const newUrgent = newThisWeek.CRITICAL === null || newThisWeek.HIGH === null ? null : newThisWeek.CRITICAL + newThisWeek.HIGH
        items.push(newUrgent === null ? 'Critical and high severity discovery counts are unavailable.' :
            `${plural(newUrgent, 'new critical or high severity finding')} across all statuses.`)
    }
    if (r.changes?.some((api) => api.change === 'Updated')) {
        items.push('New parameters appeared on existing APIs. Review the changes on page 2.')
    } else if (r.added > 0) {
        items.push('Review authentication and authorization on the new APIs listed on page 2.')
    } else if (!isHidden(r.tests)) {
        items.push('Include sensitive endpoints in recurring authorization tests.')
    }
    return items
}

// Critical and high findings still open; hidden or null like the counts it comes from.
const urgentCount = (open) => (isLoaded(open) ? open.CRITICAL + open.HIGH : open)

function Overview({ r }) {
    const { open, newThisWeek, trend } = r.findings
    const severityShown = !isHidden(open)
    const both = severityShown && trend
    return (
        <>
            <GlanceSection text={buildGlance(r, urgentCount(open))} />
            <Metrics r={r} />
            <Coverage r={r} />
            {(severityShown || trend) && (
                <section className={both ? 'awr-two-col' : 'awr-col'}>
                    {severityShown && (
                        <div className="awr-col awr-gap-10">
                            <h2 className="awr-h2">Open findings by severity</h2>
                            <SeverityBoxes open={open} newThisWeek={newThisWeek} row={!both} />
                            {newThisWeek && <span className="awr-small awr-muted">New counts include findings since fixed or ignored.</span>}
                        </div>
                    )}
                    {trend && (
                        <div className="awr-col awr-gap-10">
                            <h2 className="awr-h2">New vulnerabilities discovered</h2>
                            <TrendChart buckets={trend} weekStart={r.weekStart} wide={!both}
                                valueKey="value" ariaLabel="New vulnerabilities discovered over eight weeks" caption="Weekly discoveries over the last eight weeks" />
                        </div>
                    )}
                </section>
            )}
            <Highlights items={buildHighlights(r)} gap={10} />
        </>
    )
}

function Pill({ severity }) {
    if (!severity) return '–'
    return <span className={`awr-pill awr-sev-${severity.toLowerCase()}`}>{SEVERITY_LABEL[severity] || severity}</span>
}

function ReportTable({ title, headings, rows, empty, children }) {
    if (isHidden(rows)) return null
    return (
        <section className="awr-col awr-gap-6">
            <h2 className="awr-h2">{title}</h2>
            <table className="awr-table">
                <thead><tr>{headings.map(([name, width]) => <th style={{ width }} key={name}>{name}</th>)}</tr></thead>
                <tbody>
                    {rows?.length ? rows.map(children) :
                        <tr><td colSpan={headings.length} className="awr-muted">{rows ? empty : 'Data unavailable'}</td></tr>}
                </tbody>
            </table>
        </section>
    )
}

function buildActions(r) {
    const urgent = urgentCount(r.findings.open)
    const items = []
    if (!isHidden(urgent)) {
        items.push(urgent > 0 ? ['Prioritize severe findings', `Review the ${fmt(urgent)} open critical or high severity findings and retest after fixes.`]
            : ['Review test results', 'Check the latest findings and verify fixes by retesting affected APIs.'])
    }
    if (!isHidden(r.added) && !isHidden(r.tests)) {
        items.push(r.added > 0 ? ['Test newly discovered APIs', `Check test coverage for ${plural(r.added, 'new API')} discovered this week.`]
            : ['Review inventory', 'Verify that all critical API collections are included in recurring tests.'])
    }
    if (r.sensitive > 0) {
        items.push(['Check sensitive endpoints', 'Verify authentication and access controls on APIs handling sensitive data.'])
    } else if (r.showSensitiveTypes) {
        items.push(['Review data classification', 'Confirm that sensitive fields are detected in requests and responses.'])
    }
    return items
}

function tableNotes({ findings, changes }) {
    const findingsShown = !isHidden(findings.top)
    const changesShown = !isHidden(changes)
    return [
        changesShown && 'Updated means a new parameter appeared on an existing API.',
        findingsShown && 'Age is measured at week end.',
        findingsShown && changesShown ? 'Status and risk are current.' : findingsShown ? 'Status is current.' : changesShown && 'Risk is current.',
    ].filter(Boolean).join(' ')
}

function Details({ r }) {
    const { top } = r.findings
    const notes = tableNotes(r)
    return (
        <>
            <ReportTable title="Top open findings" rows={top} empty="No open findings discovered by the end of this week."
                headings={[['Finding', '27%'], ['API endpoint', '32%'], ['Severity', '14%'], ['Status', '12%'], ['Age', '15%']]}>
                {(f, i) => (
                    <tr key={i}>
                        <td title={f.name}>{f.name}</td>
                        <td title={f.endpoint?.url}>{f.endpoint ? `${f.endpoint.method} ${f.endpoint.url}` : '–'}</td>
                        <td><Pill severity={f.severity} /></td>
                        <td>{STATUS_LABEL[f.status] || f.status || '–'}</td>
                        <td>{f.days === null ? '–' : plural(f.days, 'day')}</td>
                    </tr>
                )}
            </ReportTable>
            <ReportTable title="API inventory changes" rows={r.changes} empty="No endpoint changes found for this week."
                headings={[['Endpoint', '37%'], ['Method', '13%'], ['Change', '15%'], ...(r.showSensitiveTypes ? [['Sensitive data', '21%']] : []), ['Risk', '14%']]}>
                {(api, i) => (
                    <tr key={i}>
                        <td title={api.url}>{api.url}</td>
                        <td>{api.method}</td>
                        <td>{api.change}</td>
                        {r.showSensitiveTypes && <td title={api.sensitive}>{api.sensitive || '–'}</td>}
                        <td><Pill severity={api.risk} /></td>
                    </tr>
                )}
            </ReportTable>
            {notes && <p className="awr-small awr-muted">{notes}</p>}
            <Actions title="Recommended next steps" items={buildActions(r)} />
            <ReportContact dashboardUrl={`${dashboard()}/home`} />
        </>
    )
}

export function ApiWeeklyReportPages({ report }) {
    const customer = window.ACCOUNT_NAME || 'your team'
    const period = periodLabel(report.weekStart, report.weekEnd)
    return (
        <>
            <article className="awr-page api-weekly">
                <ReportHeader product="API Security" page={1} big customer={customer} period={period}
                    title="Your API security posture, this week" />
                {report.tests === 0 ? <NoTests r={report} /> : <Overview r={report} />}
                <Footer customer={customer} />
            </article>
            <article className="awr-page api-weekly awr-page-dense">
                <ReportHeader product="API Security" page={2} customer={customer} period={period} />
                <Details r={report} />
                <Footer customer={customer} />
            </article>
        </>
    )
}

export function ApiWeeklyReportView() {
    PersistStore((state) => state.dashboardCategory)
    return <WeeklyReportView contextSource="API" product="API-Security" backUrl="/dashboard/home"
        access={apiWeeklyReportAccess()} fetchReport={fetchApiWeeklyReport} Pages={ApiWeeklyReportPages} />
}

export function ApiWeeklyReportPrint() {
    const [params] = useSearchParams()
    const week = resolveWeekStart(params.get('week'))
    const { allowed: eligible } = apiWeeklyReportAccess()
    const state = useWeeklyReport('API', eligible, fetchApiWeeklyReport, week)
    useReportReady(state)
    return <PrintedReport state={state}>{(report) => <ApiWeeklyReportPages report={report} />}</PrintedReport>
}
