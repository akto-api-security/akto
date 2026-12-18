import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import PersistStore from '@/apps/main/PersistStore'
import { resolveWeekStart } from '../argus_weekly_report/argusWeeklyReportData'
import { ReportContact } from '../argus_weekly_report/ArgusWeeklyReport'
import WeeklyReportView from '../weekly_report/WeeklyReportView'
import {
    ReportHeader, Footer, KpiTile, TrendChart, SeverityBoxes, SEVERITY_LABEL, STATUS_LABEL,
    fmt, fmtDate, periodLabel, plural, change, changeText,
} from '../weekly_report/WeeklyReportParts'
import { apiWeeklyReportAccess, fetchApiWeeklyReport } from './apiWeeklyReportData'
import './styles.css'

// The SaaS printer opens the dashboard through its internal service address.
const dashboard = () => window.IS_SAAS === 'true' && window.location.hostname === 'akto-api-security-dashboard'
    ? 'https://app.akto.io/dashboard' : `${window.location.origin}/dashboard`

function Coverage({ r }) {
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
        <section className="awr-kpi-grid">
            <KpiTile label="APIs in inventory" value={metric(r.inventory)} sub={delta(r.inventory, r.previousInventory)} />
            <KpiTile label="New APIs discovered" value={metric(r.added)} sub={delta(r.added, r.previousAdded)} />
            <KpiTile label="Security tests run" value={metric(r.tests)} sub={r.tests === 0 ? 'No tests run' : delta(r.tests, r.previousTests)} />
            <KpiTile label="Endpoints with sensitive data" value={metric(r.sensitive)} sub={r.sensitive === null ? 'Unavailable' : 'Current inventory'} />
        </section>
    )
}

function Actions({ title, items }) {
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
            <section className="awr-col awr-gap-10">
                <div className="awr-title-row awr-baseline">
                    <h2 className="awr-h2">Open findings from earlier results</h2>
                    <span className="awr-small awr-muted">{r.lastRun ? `Last run · ${fmtDate(r.lastRun, true)}` : 'No prior run available'}</span>
                </div>
                <SeverityBoxes open={r.findings.open} compact />
            </section>
        </>
    )
}

function Overview({ r }) {
    const { open, newThisWeek, trend } = r.findings
    const urgent = open ? open.CRITICAL + open.HIGH : null
    const discoveries = trend[trend.length - 1].value
    const previous = trend[trend.length - 2].value
    const newUrgent = newThisWeek.CRITICAL === null || newThisWeek.HIGH === null ? null : newThisWeek.CRITICAL + newThisWeek.HIGH
    const highlights = [
        discoveries === null ? 'New vulnerability counts are unavailable.' :
            `${fmt(discoveries)} new ${discoveries === 1 ? 'vulnerability' : 'vulnerabilities'}${previous === null ? '' : ` compared with ${fmt(previous)} last week`}.`,
        newUrgent === null ? 'Critical and high severity discovery counts are unavailable.' :
            `${plural(newUrgent, 'new critical or high severity finding')} across all statuses.`,
        r.changes?.some((api) => api.change === 'Updated')
            ? 'New parameters appeared on existing APIs. Review the changes on page 2.'
            : r.added > 0 ? 'Review authentication and authorization on the new APIs listed on page 2.'
                : 'Include sensitive endpoints in recurring authorization tests.',
    ]
    return (
        <>
            <section className="awr-col awr-gap-8">
                <h2 className="awr-h2">This week at a glance</h2>
                <p className="awr-p">
                    {r.tests === null ? 'Test results are unavailable.' : `Akto recorded ${plural(r.tests, 'security test')} this week.`}{' '}
                    {urgent === null ? 'Review open findings in the dashboard.' : urgent > 0
                        ? `${plural(urgent, 'critical or high finding')} remain${urgent === 1 ? 's' : ''} open. Start with the highest severity finding on page 2.`
                        : 'No critical or high findings remain open. Prioritize testing newly discovered APIs.'}
                </p>
            </section>
            <Metrics r={r} />
            <Coverage r={r} />
            <section className="awr-two-col">
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-h2">Open findings by severity</h2>
                    <SeverityBoxes open={open} newThisWeek={newThisWeek} />
                    <span className="awr-small awr-muted">New counts include findings since fixed or ignored.</span>
                </div>
                <div className="awr-col awr-gap-10">
                    <h2 className="awr-h2">New vulnerabilities discovered</h2>
                    <TrendChart buckets={trend} weekStart={r.weekStart}
                        label="New vulnerabilities discovered over eight weeks" caption="Weekly discoveries over the last eight weeks" />
                </div>
            </section>
            <section className="awr-col awr-gap-10">
                <h2 className="awr-h2">Key highlights</h2>
                <ol className="awr-list">{highlights.map((text, i) => (
                    <li key={text}><span className="awr-num">{i + 1}</span><span className="awr-li-text">{text}</span></li>
                ))}</ol>
            </section>
        </>
    )
}

function Pill({ severity }) {
    if (!severity) return '–'
    return <span className={`awr-pill awr-sev-${severity.toLowerCase()}`}>{SEVERITY_LABEL[severity] || severity}</span>
}

function ReportTable({ title, headings, rows, empty, children }) {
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

function Details({ r }) {
    const { top, open } = r.findings
    const urgent = open && open.CRITICAL + open.HIGH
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
                headings={[['Endpoint', '37%'], ['Method', '13%'], ['Change', '15%'], ['Sensitive data', '21%'], ['Risk', '14%']]}>
                {(api, i) => (
                    <tr key={i}>
                        <td title={api.url}>{api.url}</td>
                        <td>{api.method}</td>
                        <td>{api.change}</td>
                        <td title={api.sensitive}>{api.sensitive || '–'}</td>
                        <td><Pill severity={api.risk} /></td>
                    </tr>
                )}
            </ReportTable>
            <p className="awr-small awr-muted">Updated means a new parameter appeared on an existing API. Age is measured at week end. Status and risk are current.</p>
            <Actions title="Recommended next steps" items={[
                urgent > 0 ? ['Prioritize severe findings', `Review the ${fmt(urgent)} open critical or high severity findings and retest after fixes.`]
                    : ['Review test results', 'Check the latest findings and verify fixes by retesting affected APIs.'],
                r.added > 0 ? ['Test newly discovered APIs', `Check test coverage for ${plural(r.added, 'new API')} discovered this week.`]
                    : ['Review inventory', 'Verify that all critical API collections are included in recurring tests.'],
                r.sensitive > 0 ? ['Check sensitive endpoints', 'Verify authentication and access controls on APIs handling sensitive data.']
                    : ['Review data classification', 'Confirm that sensitive fields are detected in requests and responses.'],
            ]} />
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
    return <WeeklyReportView product="API-Security" backUrl="/dashboard/home"
        access={apiWeeklyReportAccess()} fetchReport={fetchApiWeeklyReport} Pages={ApiWeeklyReportPages} />
}

export function ApiWeeklyReportPrint() {
    const [params] = useSearchParams()
    const week = resolveWeekStart(params.get('week'))
    const { allowed } = apiWeeklyReportAccess()
    const [report, setReport] = useState(null)
    const [failed, setFailed] = useState(false)
    useEffect(() => {
        let cancelled = false
        window.__AKTO_REPORT_READY = false
        setReport(null)
        setFailed(false)
        if (allowed) fetchApiWeeklyReport(week)
            .then((data) => { if (!cancelled) setReport(data) })
            .catch(() => { if (!cancelled) setFailed(true) })
        return () => { cancelled = true }
    }, [week, allowed])

    useEffect(() => {
        if (!allowed || report?.weekStart !== week) return undefined
        let cancelled = false
        Promise.resolve(document.fonts?.ready).then(() => {
            if (!cancelled) window.__AKTO_REPORT_READY = true
        })
        return () => {
            cancelled = true
            window.__AKTO_REPORT_READY = false
        }
    }, [report, week, allowed])

    if (!allowed) return <p>This report requires API Security admin access and weekly reports enabled.</p>
    if (failed) return <p>Could not build the weekly report.</p>
    if (!report) return <p>Loading weekly report…</p>
    return <div className="awr-scroll" data-report-ready="true"><ApiWeeklyReportPages report={report} /></div>
}
