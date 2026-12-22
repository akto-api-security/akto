// Shared building blocks for product weekly reports (Argus, Atlas).
import { Fragment } from 'react'
import { SEVERITIES, fmt, fmtDate, plural } from './shared'

const SEVERITY_LABEL = { CRITICAL: 'Critical', HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' }
const CONTACT_EMAIL = 'support@akto.io'
const BAR_FILL = '#5B3FD6'
const MAX_BAR_ROWS = 6
const OVERFLOW_PREVIEW = 3

// Section heights in px, used to decide the page split before anything is drawn.
// The body is what a Letter page has left after its padding, header and footer.
const PAGE_BODY_HEIGHT = 836
const SECTION_GAP = 14
const SEVERITY_HEIGHT = 112
const UNAVAILABLE_HEIGHT = 50
const INTRO_HEIGHT = 30
const NEXT_STEPS_HEIGHT = 190
const CONTACT_HEIGHT = 76
export const NOTE_HEIGHT = 28
export const tableHeight = (rows) => 60 + rows * 42
export const barsHeight = (rows) => 44 + Math.min(rows, MAX_BAR_ROWS) * 33 + (rows > MAX_BAR_ROWS ? NOTE_HEIGHT : 0)

export function ReportHeader({ page, pageCount, period, customer, big, product, title }) {
    return (
        <header className={big ? 'awr-header awr-header-big' : 'awr-header'}>
            <div className="awr-brand-row">
                <div className="awr-brand">
                    <img className="awr-logo" src="/public/akto_colored.svg" alt="Akto" />
                    <span className="awr-wordmark">akto</span>
                    <span className="awr-divider" />
                    <span className="awr-product">{product}</span>
                </div>
                <span className="awr-muted awr-small">Weekly Security Report · Page {page} of {pageCount}</span>
            </div>
            {big ? (
                <div className="awr-title-row">
                    <div className="awr-col awr-gap-8">
                        <span className="awr-prepared">Prepared for {customer}</span>
                        <h1 className="awr-h1">{title}</h1>
                    </div>
                    <div className="awr-col awr-gap-4 awr-right awr-13">
                        <span className="awr-muted">Reporting period</span>
                        <span className="awr-strong">{period}</span>
                    </div>
                </div>
            ) : (
                <div className="awr-title-row awr-baseline">
                    <h1 className="awr-h1-small">{title}</h1>
                    <span className="awr-muted awr-13">{period}</span>
                </div>
            )}
        </header>
    )
}

export function Footer({ customer }) {
    return (
        <footer className="awr-footer">
            <span>Confidential — prepared for {customer}</span>
            <span>akto.io</span>
        </footer>
    )
}

export function KpiTile({ label, value, sub }) {
    return (
        <div className="awr-kpi">
            <span className="awr-kpi-label">{label}</span>
            <span className="awr-kpi-value">{value}</span>
            <span className="awr-muted awr-small">{sub}</span>
        </div>
    )
}

/** False only when the trend loaded and every week is zero; a failed trend still shows as unavailable. */
export const showTrend = (buckets, valueKey) => buckets === null || buckets.some((b) => b[valueKey] > 0)

/** The 8-week trend with its heading. wide fills the page width at the same height. */
export function TrendSection({ buckets, wide, ...chart }) {
    return (
        <div className="awr-col awr-gap-10">
            <h2 className="awr-h2">8-week trend</h2>
            {buckets === null
                ? <p className="awr-p awr-muted">Trend data is unavailable.</p>
                : <TrendChart buckets={buckets} wide={wide} {...chart} />}
        </div>
    )
}

function TrendChart({ buckets, weekStart, valueKey, ariaLabel, caption, wide }) {
    const max = Math.max(1, ...buckets.map((b) => b[valueKey] || 0))
    const width = wide ? 664 : 320
    const height = 108
    const barGap = 10
    const barWidth = (width - barGap * (buckets.length + 1)) / buckets.length
    return (
        <div className="awr-col awr-gap-6">
            <svg width="100%" viewBox={`0 0 ${width} ${height}`} role="img" aria-label={ariaLabel}>
                <line x1="0" y1={height - 16} x2={width} y2={height - 16} stroke="#E4E2EC" />
                {buckets.map((b, i) => {
                    const value = b[valueKey] || 0
                    const h = value === 0 ? 0 : Math.max(2, ((height - 34) * value) / max)
                    const x = barGap + i * (barWidth + barGap)
                    const current = b.weekStart === weekStart
                    return (
                        <g key={b.weekStart}>
                            <rect x={x} y={height - 16 - h} width={barWidth} height={h} rx="3"
                                fill={current ? '#5B3FD6' : '#C9BFF2'} />
                            <text x={x + barWidth / 2} y={height - 20 - h} textAnchor="middle" fontSize="10" fill="#5D5A6B">
                                {value > 0 ? fmt(value) : ''}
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
            <span className="awr-muted awr-small">{caption}</span>
        </div>
    )
}

export function SeverityBoxes({ open, newThisWeek, compact, row }) {
    const fourAcross = compact || row
    return (
        <div className={fourAcross ? 'awr-sev-grid-4' : 'awr-sev-grid-2'}>
            {SEVERITIES.map((sev) => (
                <div key={sev} className={`awr-sev awr-sev-${sev.toLowerCase()}${fourAcross ? ' awr-sev-compact' : ''}`}>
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

/** Rounded bar scaled to max, with a vertical tick marking last week's level. */
function CountTrack({ total, lastWeek, max }) {
    const fillWidth = max > 0 ? `${(total * 100) / max}%` : '0%'
    const tickLeft = max > 0 ? `${(lastWeek * 100) / max}%` : null
    return (
        <div className="awr-cov-track">
            <span className="awr-cov-fill" style={{ width: fillWidth, background: BAR_FILL }} />
            {tickLeft !== null && (
                <span className="awr-cov-tick" style={{ left: tickLeft }} title={`Last week: ${fmt(lastWeek)}`} />
            )}
        </div>
    )
}

/** Argus page 1: how many open issues touch a framework, and how many are new this week. */
export function ComplianceHeadline({ compliance }) {
    if (!compliance) return <p className="awr-p awr-muted">Compliance data is unavailable.</p>
    const frameworks = (compliance.frameworks || []).filter((row) => (row.total || 0) > 0).length
    const total = compliance.total || 0
    const week = compliance.thisWeek || 0
    return (
        <div className="awr-cov-headline">
            <div className="awr-cov-headline-row">
                <span className="awr-cov-headline-pct">{fmt(total)}</span>
                <span className={`awr-cov-pill awr-cov-${week > 0 ? 'down' : 'flat'}`}>
                    {week > 0 ? `+${fmt(week)} this week` : 'No change'}
                </span>
            </div>
            <span className="awr-muted awr-small">
                Open issues across {plural(frameworks, 'framework')}.
            </span>
        </div>
    )
}

/** One bar per row: all-time count with last week marked by a vertical tick, capped to top 6. */
export function AllVsWeekBars({ rows, seriesLabel, ariaLabel }) {
    const visible = rows.slice(0, MAX_BAR_ROWS)
    const hidden = rows.slice(MAX_BAR_ROWS)
    const max = Math.max(0, ...visible.map((row) => row.total || 0))
    return (
        <div className="awr-cov" role="img" aria-label={ariaLabel}>
            {visible.map((row) => {
                const total = row.total || 0
                const added = Math.min(row.thisWeek || 0, total)
                const lastWeek = total - added
                return (
                    <div key={row.label} className="awr-cov-row">
                        <div className="awr-cov-name" title={row.label}>{row.label}</div>
                        <div className="awr-cov-bars">
                            <CountTrack total={total} lastWeek={lastWeek} max={max} />
                        </div>
                        <div className="awr-cov-meta">
                            <span className="awr-cov-count">{fmt(total)}</span>
                            <span className={`awr-cov-pill awr-cov-${added > 0 ? 'down' : 'flat'}`}>
                                {added > 0 ? `+${fmt(added)}` : 'No change'}
                            </span>
                        </div>
                    </div>
                )
            })}
            <div className="awr-cov-legend">
                <span><i style={{ background: BAR_FILL }} />{seriesLabel}</span>
                <span><i className="awr-cov-tick-swatch" />Last week</span>
            </div>
            {hidden.length > 0 && (
                <p className="awr-gap-line">
                    Also affected: {hidden.slice(0, OVERFLOW_PREVIEW).map((row) => row.label).join(', ')}
                    {hidden.length > OVERFLOW_PREVIEW ? ` +${fmt(hidden.length - OVERFLOW_PREVIEW)} more` : ''}
                </p>
            )}
        </div>
    )
}

/**
 * One section after page 1, or null when there is nothing to show.
 * data is null when its request failed: the section then stays and says so.
 */
export function reportSection({ title, data, isEmpty = (rows) => rows.length === 0, height, intro, unavailable, render }) {
    const failed = data === null
    if (!failed && isEmpty(data)) return null
    const introText = failed ? null : intro
    return {
        key: title,
        height: failed ? UNAVAILABLE_HEIGHT : height + (introText ? INTRO_HEIGHT : 0),
        node: (
            <section className="awr-col awr-gap-8">
                {introText && <p className="awr-p">{introText}</p>}
                <h2 className="awr-h2">{title}</h2>
                {failed ? <p className="awr-p awr-muted">{unavailable}</p> : render(data)}
            </section>
        ),
    }
}

/**
 * Open counts by severity. Hidden only when nothing is open and nothing was found this week.
 * row puts the four boxes side by side; otherwise they form a 2x2 grid for a half-width column.
 */
export function severitySection(title, { open, newThisWeek }, { row = true } = {}) {
    return reportSection({
        title,
        data: open,
        isEmpty: () => SEVERITIES.every((sev) => open[sev] === 0 && newThisWeek?.[sev] === 0),
        height: SEVERITY_HEIGHT,
        unavailable: 'Severity counts are unavailable.',
        render: () => <SeverityBoxes open={open} newThisWeek={newThisWeek} row={row} />,
    })
}

/** Next steps and the contact box, which close every report. */
function closingSections(actions, dashboardPath) {
    return [{
        key: 'next-steps',
        height: NEXT_STEPS_HEIGHT,
        node: (
            <section className="awr-col awr-gap-10">
                <h2 className="awr-h2">Recommended next steps</h2>
                <div className="awr-action-grid">
                    {actions.map((a, i) => (
                        <div key={i} className="awr-action">
                            <span className="awr-action-num">Action {i + 1}</span>
                            <span className="awr-action-title">{a.title}</span>
                            <span className="awr-small awr-muted awr-lh">{a.why}</span>
                        </div>
                    ))}
                </div>
            </section>
        ),
    }, {
        key: 'contact',
        height: CONTACT_HEIGHT,
        node: (
            <section className="awr-contact">
                <div className="awr-col awr-gap-4">
                    <span className="awr-14 awr-strong">Questions about this report?</span>
                    <span className="awr-13 awr-muted">Contact {CONTACT_EMAIL} for email support.</span>
                </div>
                <a className="awr-btn" href={`${window.location.origin}${dashboardPath}`}>Open live dashboard</a>
            </section>
        ),
    }]
}

function closingTitle(details, compliance) {
    if (details.length > 0) return 'Details & next steps'
    return compliance.length > 0 ? 'Compliance & next steps' : 'Next steps'
}

/**
 * The pages after page 1. Everything goes on one page when it fits; otherwise the details get their own
 * page, and the last of them moves on when the closing page would hold only next steps.
 */
export function splitPages({ details, compliance, actions, dashboardPath }) {
    const detailSections = details.filter(Boolean)
    const complianceSections = compliance.filter(Boolean)
    const closing = closingSections(actions, dashboardPath)
    const closingPage = (moved) => ({
        title: closingTitle(moved, complianceSections),
        sections: [...moved, ...complianceSections, ...closing],
    })

    const single = closingPage(detailSections)
    const height = single.sections.reduce((total, s) => total + s.height + SECTION_GAP, 0)
    if (height <= PAGE_BODY_HEIGHT) return [single]

    const keep = complianceSections.length > 0 ? detailSections.length : detailSections.length - 1
    return [
        { title: 'This week in detail', sections: detailSections.slice(0, keep) },
        closingPage(detailSections.slice(keep)),
    ]
}

/** Draws the pages from splitPages, numbered from page 2. */
export function LaterPages({ pages, customer, period, product }) {
    return pages.map((page, i) => (
        <div key={page.title} className="awr-page awr-page-dense">
            <ReportHeader page={i + 2} pageCount={pages.length + 1} period={period} customer={customer}
                product={product} title={page.title} />
            {page.sections.map((s) => <Fragment key={s.key}>{s.node}</Fragment>)}
            <Footer customer={customer} />
        </div>
    ))
}

export { SEVERITY_LABEL }
