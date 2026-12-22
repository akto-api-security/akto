// Shared helpers for product weekly reports (Argus, Atlas, API Security).
import func from '@/util/func'

export const DAY = 24 * 60 * 60
export const WEEK = 7 * DAY
export const SEVERITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW']

/** Stigg product features; same keys as WeeklyReportCategory on the backend. */
export const PRODUCT_FEATURE = {
    ARGUS: 'SECURITY_TYPE_AGENTIC',
    ATLAS: 'ENDPOINT_SECURITY',
}

const WEEKLY_REPORT_FEATURE = 'ARGUS_WEEKLY_REPORT'

/**
 * Real local development: LOCAL_DEPLOY and not SaaS. SaaS also uses DASHBOARD_MODE=LOCAL_DEPLOY
 * with IS_SAAS=true, so checkLocal() alone would bypass Stigg for every SaaS account.
 */
const isLocalDev = () => window.DASHBOARD_MODE === 'LOCAL_DEPLOY' && window.IS_SAAS !== 'true'

/**
 * Admins of accounts with the product feature and ARGUS_WEEKLY_REPORT.
 * Local dashboards skip Stigg. productFeature is PRODUCT_FEATURE.ARGUS or .ATLAS.
 */
export function weeklyReportAccess(productFeature) {
    const scope = productFeature === PRODUCT_FEATURE.ARGUS ? 'AGENTIC' : 'ENDPOINT'
    const base = window.SCOPE_BASE_ROLE_MAPPING || {}
    const roles = window.SCOPE_ROLE_MAPPING || {}
    const scoped = Object.keys(base).length > 0 || Object.keys(roles).length > 0
    const isAdmin = (scoped ? base[scope] || roles[scope] : window.USER_ROLE) === 'ADMIN'
    const featureGranted = isLocalDev()
        || (func.checkForFeatureSaas(productFeature) && func.checkForFeatureSaas(WEEKLY_REPORT_FEATURE))
    return { isAdmin, featureGranted, allowed: isAdmin && featureGranted }
}

// API Security has no separate product entitlement. The view checks its scoped admin role.
export function apiWeeklyReportFeatureGranted() {
    return isLocalDev() || func.checkForFeatureSaas(WEEKLY_REPORT_FEATURE)
}

// The Monday (00:00 UTC) of the week given as YYYY-MM-DD, or of last week when none is given.
export function resolveWeekStart(weekParam) {
    if (weekParam) {
        const parsed = Date.parse(weekParam + 'T00:00:00Z')
        if (!isNaN(parsed)) {
            const day = new Date(parsed).getUTCDay() // 0 = Sunday
            return parsed / 1000 - ((day + 6) % 7) * DAY
        }
    }
    const now = new Date()
    const todayStart = Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate()) / 1000
    const thisMonday = todayStart - ((now.getUTCDay() + 6) % 7) * DAY
    return thisMonday - WEEK
}

// Runs every call even if some fail, so one missing source doesn't blank the report.
export async function settle(calls) {
    const keys = Object.keys(calls)
    const results = await Promise.allSettled(keys.map((k) => calls[k]()))
    const data = {}
    const errors = {}
    results.forEach((r, i) => {
        if (r.status === 'fulfilled') data[keys[i]] = r.value
        else errors[keys[i]] = r.reason?.message || r.reason?.response?.data?.actionErrors?.[0] || String(r.reason)
    })
    return { data, errors }
}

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

export const testsRun = (rows) => (rows || []).reduce((n, row) => n + (row.pass || 0) + (row.fail || 0), 0)

export function openBySeverity(severityInfo) {
    const counts = { CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0 }
    Object.values(severityInfo || {}).forEach((bySeverity) => {
        Object.entries(bySeverity || {}).forEach(([sev, n]) => {
            if (counts[sev] !== undefined) counts[sev] += n || 0
        })
    })
    return counts
}
