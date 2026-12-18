// Shared building blocks for product weekly reports (Argus, Atlas).
import { SEVERITIES, fmt, fmtDate, coveragePct, ptsChangeText } from './shared'

const SEVERITY_LABEL = { CRITICAL: 'Critical', HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' }
const REPORT_PAGES = 3
const SERIES_FILL = ['#5B3FD6', '#C9BFF2']

export function ReportHeader({ page, period, customer, big, product, title }) {
    return (
        <header className={big ? 'awr-header awr-header-big' : 'awr-header'}>
            <div className="awr-brand-row">
                <div className="awr-brand">
                    <img className="awr-logo" src="/public/akto_colored.svg" alt="Akto" />
                    <span className="awr-wordmark">akto</span>
                    <span className="awr-divider" />
                    <span className="awr-product">{product}</span>
                </div>
                <span className="awr-muted awr-small">Weekly Security Report · Page {page} of {REPORT_PAGES}</span>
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

export function TrendChart({ buckets, weekStart, valueKey = 'blocked', ariaLabel, caption }) {
    const max = Math.max(1, ...buckets.map((b) => b[valueKey] || 0))
    const width = 320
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

function seriesPct(row, series) {
    return coveragePct(row[series.coveredKey], row.totalClauses)
}

/** Headline % and change: combined coverage when the row has it, otherwise the first series. */
function headlinePct(row, series) {
    if (row.covered !== undefined) return coveragePct(row.covered, row.totalClauses)
    return seriesPct(row, series)
}

function headlineDelta(row, series) {
    const now = headlinePct(row, series)
    const prev = row.lastCovered !== undefined
        ? coveragePct(row.lastCovered, row.totalClauses)
        : coveragePct(row[series.lastKey], row.totalClauses)
    if (now === null || prev === null) return null
    return now - prev
}

function changeTone(diff) {
    if (diff > 0) return 'up'
    if (diff < 0) return 'down'
    return 'flat'
}

function CoverageTrack({ pct, lastPct, fill }) {
    return (
        <div className="awr-cov-track">
            <span className="awr-cov-fill" style={{ width: `${pct || 0}%`, background: fill }} />
            {lastPct !== null && lastPct !== undefined && (
                <span className="awr-cov-tick" style={{ left: `${lastPct}%` }} title={`Last week ${lastPct}%`} />
            )}
        </div>
    )
}

/**
 * Horizontal coverage bars per framework.
 * series: [{ key, label, coveredKey, lastKey }]. Compact shows the top 4 rows as one bar each.
 */
export function CoverageBars({ rows, series, compact, ariaLabel }) {
    const primary = series[0]
    const ranked = [...(rows || [])].sort((a, b) => (headlinePct(b, primary) || 0) - (headlinePct(a, primary) || 0))
    const shown = compact ? ranked.slice(0, 4) : ranked
    if (shown.length === 0) return <p className="awr-p awr-muted">Compliance coverage is unavailable.</p>
    return (
        <div className={compact ? 'awr-cov awr-cov-compact' : 'awr-cov'} role="img" aria-label={ariaLabel}>
            {shown.map((row) => {
                const pct = headlinePct(row, primary)
                const delta = headlineDelta(row, primary)
                const covered = row.covered !== undefined ? row.covered : row[primary.coveredKey]
                return (
                    <div key={row.framework} className="awr-cov-row">
                        <div className="awr-cov-name" title={row.framework}>{row.framework}</div>
                        <div className="awr-cov-bars">
                            {compact ? (
                                <CoverageTrack
                                    pct={pct}
                                    lastPct={row.lastCovered !== undefined
                                        ? coveragePct(row.lastCovered, row.totalClauses)
                                        : coveragePct(row[primary.lastKey], row.totalClauses)}
                                    fill={SERIES_FILL[0]}
                                />
                            ) : series.map((s, i) => (
                                <CoverageTrack
                                    key={s.key}
                                    pct={seriesPct(row, s)}
                                    lastPct={coveragePct(row[s.lastKey], row.totalClauses)}
                                    fill={SERIES_FILL[i] || SERIES_FILL[0]}
                                />
                            ))}
                        </div>
                        <div className="awr-cov-meta">
                            <span className="awr-cov-pct">{pct === null ? '–' : `${pct}%`}</span>
                            {!compact && (
                                <span className="awr-muted awr-tiny awr-nowrap">
                                    {fmt(covered)} / {fmt(row.totalClauses)}
                                </span>
                            )}
                            <span className={`awr-cov-pill awr-cov-${changeTone(delta)}`}>{ptsChangeText(delta)}</span>
                        </div>
                    </div>
                )
            })}
            <div className="awr-cov-legend">
                {(compact ? [primary] : series).map((s, i) => (
                    <span key={s.key}><i style={{ background: SERIES_FILL[compact ? 0 : i] || SERIES_FILL[0] }} />{s.label}</span>
                ))}
                <span><i className="awr-cov-tick-swatch" />Last week</span>
            </div>
        </div>
    )
}

export { SEVERITY_LABEL }
