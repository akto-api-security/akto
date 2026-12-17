import { SEVERITIES } from '../argus_weekly_report/argusWeeklyReportData'

export const SEVERITY_LABEL = { CRITICAL: 'Critical', HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' }
export const STATUS_LABEL = { OPEN: 'Open', FIXED: 'Fixed', IGNORED: 'Ignored' }

export const fmt = (n) => (n === null || n === undefined ? '–' : Number(n).toLocaleString('en-US'))
export const fmtDate = (ts, withYear) => new Date(ts * 1000).toLocaleDateString('en-US', {
    month: 'short', day: 'numeric', ...(withYear ? { year: 'numeric' } : {}), timeZone: 'UTC',
})
export const periodLabel = (start, end) => `${fmtDate(start)} – ${fmtDate(end, true)}`
export const plural = (n, word) => `${fmt(n)} ${word}${n === 1 ? '' : 's'}`

export function change(current, previous) {
    if (current === null || current === undefined || previous === null || previous === undefined) return null
    return current - previous
}
export function changeText(diff, suffix = 'vs last week') {
    if (diff === null) return 'No data for last week'
    if (diff === 0) return `No change ${suffix}`
    return `${diff > 0 ? '+' : '−'}${fmt(Math.abs(diff))} ${suffix}`
}

export function ReportHeader({ page, period, customer, big, product = 'Argus', title = 'Your AI agents’ security, this week' }) {
    return (
        <header className={big ? 'awr-header awr-header-big' : 'awr-header'}>
            <div className="awr-brand-row">
                <div className="awr-brand">
                    <img className="awr-logo" src="/public/akto_colored.svg" alt="Akto" />
                    <span className="awr-wordmark">akto</span>
                    <span className="awr-divider" />
                    <span className="awr-product">{product}</span>
                </div>
                <span className="awr-muted awr-small">Weekly Security Report · Page {page} of 2</span>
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
                    <h1 className="awr-h1-small">Details &amp; recommended actions</h1>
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

export function TrendChart({ buckets, weekStart, label, caption }) {
    const max = Math.max(1, ...buckets.map((b) => b.value))
    const width = 320
    const height = 108
    const barGap = 10
    const barWidth = (width - barGap * (buckets.length + 1)) / buckets.length
    return (
        <div className="awr-col awr-gap-6">
            <svg width="100%" viewBox={`0 0 ${width} ${height}`} role="img" aria-label={label}>
                <line x1="0" y1={height - 16} x2={width} y2={height - 16} stroke="#E4E2EC" />
                {buckets.map((b, i) => {
                    const h = !b.value ? 0 : Math.max(2, ((height - 34) * b.value) / max)
                    const x = barGap + i * (barWidth + barGap)
                    const current = b.weekStart === weekStart
                    return (
                        <g key={b.weekStart}>
                            <rect x={x} y={height - 16 - h} width={barWidth} height={h} rx="3"
                                fill={current ? '#5B3FD6' : '#C9BFF2'} />
                            <text x={x + barWidth / 2} y={height - 20 - h} textAnchor="middle" fontSize="10" fill="#5D5A6B">
                                {b.value == null ? '–' : b.value > 0 ? fmt(b.value) : ''}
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

export function SeverityBoxes({ open, newThisWeek, compact }) {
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
