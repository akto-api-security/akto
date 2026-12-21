// Shared building blocks for product weekly reports (Argus, Atlas).
import { SEVERITIES, fmt, fmtDate, coveragePct, coverageTotals, ptsChangeText } from './shared'

const SEVERITY_LABEL = { CRITICAL: 'Critical', HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low' }
const REPORT_PAGES = 3
const COVERED_FILL = '#5B3FD6'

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

/** Overall coverage for the page 1 headline: covered clauses over all clauses, and the change vs last week. */
export function ComplianceHeadline({ rows, mapped }) {
    const totals = coverageTotals(rows)
    const pct = coveragePct(totals.covered, totals.total)
    if (pct === null) {
        const configured = (mapped || []).length
        if (configured === 0) return <p className="awr-p awr-muted">–</p>
        return (
            <p className="awr-p">
                {fmt(configured)} framework{configured === 1 ? '' : 's'} configured, none observed this week
            </p>
        )
    }
    const lastPct = coveragePct(totals.lastCovered, totals.total)
    const delta = lastPct === null ? null : pct - lastPct
    const frameworks = (rows || []).length
    return (
        <div className="awr-cov-headline">
            <div className="awr-cov-headline-row">
                <span className="awr-cov-headline-pct">{pct}%</span>
                <span className={`awr-cov-pill awr-cov-${changeTone(delta)}`}>{ptsChangeText(delta)}</span>
            </div>
            <span className="awr-muted awr-small">
                {fmt(totals.covered)} of {fmt(totals.total)} clauses across {fmt(frameworks)} framework{frameworks === 1 ? '' : 's'}. Details on page 3.
            </span>
        </div>
    )
}

/** Frameworks active policies cover, shown when no clause was observed this week. */
export function MappedFrameworks({ rows }) {
    const mapped = rows || []
    if (mapped.length === 0) {
        return <p className="awr-p awr-muted">No guardrail policies are mapped to a compliance framework yet.</p>
    }
    return (
        <section className="awr-col awr-gap-8">
            <p className="awr-p">No guardrail violations were matched to compliance clauses this week. Your active policies cover:</p>
            <table className="awr-table">
                <thead><tr><th>Framework</th><th className="awr-right">Clauses</th><th className="awr-right">Policies</th></tr></thead>
                <tbody>
                    {mapped.map((row) => (
                        <tr key={row.framework}>
                            <td className="awr-strong-500">{row.framework}</td>
                            <td className="awr-right">{fmt(row.totalClauses)}</td>
                            <td className="awr-right">{fmt(row.policies)}</td>
                        </tr>
                    ))}
                </tbody>
            </table>
        </section>
    )
}

/** One coverage bar per framework, with last week's coverage marked and the change vs last week. */
export function CoverageBars({ rows, ariaLabel }) {
    const ranked = [...(rows || [])].sort((a, b) =>
        (coveragePct(b.covered, b.totalClauses) || 0) - (coveragePct(a.covered, a.totalClauses) || 0))
    if (ranked.length === 0) return <p className="awr-p awr-muted">Compliance coverage is unavailable.</p>
    return (
        <div className="awr-cov" role="img" aria-label={ariaLabel}>
            {ranked.map((row) => {
                const pct = coveragePct(row.covered, row.totalClauses)
                const prev = coveragePct(row.lastCovered, row.totalClauses)
                const delta = pct === null || prev === null ? null : pct - prev
                return (
                    <div key={row.framework} className="awr-cov-row">
                        <div className="awr-cov-name" title={row.framework}>{row.framework}</div>
                        <div className="awr-cov-bars">
                            <CoverageTrack pct={pct} lastPct={prev} fill={COVERED_FILL} />
                        </div>
                        <div className="awr-cov-meta">
                            <span className="awr-cov-pct">{pct === null ? '–' : `${pct}%`}</span>
                            <span className="awr-muted awr-tiny awr-nowrap">
                                {fmt(row.covered)} / {fmt(row.totalClauses)}
                            </span>
                            <span className={`awr-cov-pill awr-cov-${changeTone(delta)}`}>{ptsChangeText(delta)}</span>
                        </div>
                    </div>
                )
            })}
            <div className="awr-cov-legend">
                <span><i style={{ background: COVERED_FILL }} />Covered</span>
                <span><i className="awr-cov-tick-swatch" />Last week</span>
            </div>
        </div>
    )
}

const FINDINGS_FILL = {
    passed: '#5B3FD6',
    failed: '#A1231A',
    untested: '#D9D6E3',
}

function findingsCounts(row) {
    const tested = row.redTeamCovered || 0
    const failed = Math.min(row.redTeamFailed || 0, tested)
    return {
        passed: tested - failed,
        failed,
        untested: Math.max(0, (row.totalClauses || 0) - tested),
        tested,
    }
}

/**
 * Red-team results per framework: one stacked bar of passed, failed and not-tested clauses.
 * Coverage % is tested clauses over total; the pill is the change vs last week.
 */
export function RedTeamFindingsBars({ rows, ariaLabel }) {
    const ranked = [...(rows || [])].sort((a, b) =>
        (coveragePct(b.redTeamCovered, b.totalClauses) || 0) - (coveragePct(a.redTeamCovered, a.totalClauses) || 0))
    if (ranked.length === 0) return <p className="awr-p awr-muted">Compliance coverage is unavailable.</p>
    return (
        <div className="awr-cov awr-cov-findings" role="img" aria-label={ariaLabel}>
            {ranked.map((row) => {
                const counts = findingsCounts(row)
                const pct = coveragePct(counts.tested, row.totalClauses)
                const prev = coveragePct(row.lastRedTeamCovered, row.totalClauses)
                const delta = pct === null || prev === null ? null : pct - prev
                const total = row.totalClauses || 0
                const width = (n) => (total ? `${(n * 100) / total}%` : '0%')
                return (
                    <div key={row.framework} className="awr-cov-row">
                        <div className="awr-cov-name" title={row.framework}>{row.framework}</div>
                        <div className="awr-cov-bars">
                            <div className="awr-cov-track awr-cov-stack">
                                {counts.passed > 0 && <span className="awr-cov-seg" style={{ width: width(counts.passed), background: FINDINGS_FILL.passed }} />}
                                {counts.failed > 0 && <span className="awr-cov-seg" style={{ width: width(counts.failed), background: FINDINGS_FILL.failed }} />}
                                {counts.untested > 0 && <span className="awr-cov-seg" style={{ width: width(counts.untested), background: FINDINGS_FILL.untested }} />}
                            </div>
                        </div>
                        <div className="awr-cov-meta">
                            <span className="awr-cov-pct">{pct === null ? '–' : `${pct}%`}</span>
                            <span className="awr-muted awr-tiny awr-nowrap"
                                title={`${fmt(counts.passed)} passed, ${fmt(counts.failed)} failed, ${fmt(counts.untested)} not tested`}>
                                {fmt(counts.passed)} / {fmt(counts.failed)} / {fmt(counts.untested)}
                            </span>
                            <span className={`awr-cov-pill awr-cov-${changeTone(delta)}`}>{ptsChangeText(delta)}</span>
                        </div>
                    </div>
                )
            })}
            <div className="awr-cov-legend">
                <span><i style={{ background: FINDINGS_FILL.passed }} />Passed</span>
                <span><i style={{ background: FINDINGS_FILL.failed }} />Failed</span>
                <span><i style={{ background: FINDINGS_FILL.untested }} />Not tested</span>
            </div>
        </div>
    )
}

export { SEVERITY_LABEL }
