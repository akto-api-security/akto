import { useEffect, useRef, useState } from 'react'
import request from '@/util/request'

const CHECKING = { status: 'checking' }
const DENIED = { status: 'denied' }
const FAILED = { status: 'failed' }

const post = (url, contextSource) => request({ url, method: 'post', contextSource, data: {} })

// Never publish the test login to the browser.
const fetchAccess = (source) => post('/api/weeklyReportAccess', source)

/**
 * What this person can call in the report's product. Not util/permissions: that allows everything when its
 * own request fails, and the report must know the difference between hidden and unavailable data.
 */
async function loadPermissions(source) {
    const [report, permissions] = await Promise.all([fetchAccess(source), post('/api/fetchUserPermissions', source)])
    if (report?.allowed !== true) return DENIED
    const { featureAccess, deniedActions } = permissions || {}
    if (!featureAccess || typeof featureAccess !== 'object' || !Object.keys(featureAccess).length || !Array.isArray(deniedActions)) {
        return FAILED
    }
    const denied = new Set(deniedActions)
    return {
        status: 'allowed',
        roleName: report.roleName,
        signature: JSON.stringify([report.roleName, featureAccess, deniedActions]),
        canCall: (...actions) => actions.every((action) => !denied.has(`api/${action}`)),
    }
}

async function loadAllowed(source) {
    return (await fetchAccess(source))?.allowed === true ? { status: 'allowed' } : DENIED
}

// Checks on entry and after a tab is refocused. A failed or malformed response never counts as allowed.
function useAccessCheck(source, eligible, load) {
    const key = eligible ? [window.ACTIVE_ACCOUNT, source].join('/') : null
    const [decision, setDecision] = useState(null)
    const recheck = useRef(() => {})
    useEffect(() => {
        if (!key) {
            setDecision(null)
            return undefined
        }
        let version = 0
        const check = async () => {
            const current = ++version
            const access = await load(source).catch(() => FAILED)
            if (version !== current) return
            // Keep the same object while nothing changed, so the report is not fetched again on every focus.
            setDecision((last) => last?.key === key && last.access.status === access.status
                && last.access.signature === access.signature ? last : { key, access })
        }
        recheck.current = () => {
            setDecision(null)
            check()
        }
        check()
        window.addEventListener('focus', check)
        return () => {
            version++
            window.removeEventListener('focus', check)
        }
    }, [key, source, load])
    const access = !key ? DENIED : decision?.key === key ? decision.access : CHECKING
    return { access, retry: () => recheck.current() }
}

/** For the buttons that open the report. */
export function useWeeklyReportAccess(source, eligible) {
    return useAccessCheck(source, eligible, loadAllowed).access.status === 'allowed'
}

/**
 * The report for one week, once the person's permissions are verified. status is checking, denied, failed
 * (permissions could not be verified) or allowed; report and error belong to the current permissions only.
 */
export function useWeeklyReport(source, eligible, fetchReport, weekStart) {
    const { access, retry } = useAccessCheck(source, eligible, loadPermissions)
    const [result, setResult] = useState(null)
    useEffect(() => {
        if (access.status !== 'allowed') return undefined
        let cancelled = false
        const finish = (outcome) => { if (!cancelled) setResult({ access, weekStart, ...outcome }) }
        fetchReport(weekStart, access.canCall)
            .then((report) => finish({ report }))
            .catch((e) => finish({ error: e?.message || String(e) }))
        return () => { cancelled = true }
    }, [access, fetchReport, weekStart])
    const current = result?.access === access && result.weekStart === weekStart ? result : null
    return { status: access.status, roleName: access.roleName, retry, report: current?.report || null, error: current?.error || null }
}

// A printer must never turn an access denial or a failed data load into a successful attachment.
export function useReportReady({ status, report, error }, waiting = false) {
    const failed = status === 'denied' || status === 'failed' || Boolean(error)
    const ready = !failed && Boolean(report) && !waiting
    useEffect(() => {
        let cancelled = false
        window.__AKTO_REPORT_READY = false
        window.__AKTO_REPORT_FAILED = failed
        if (ready) {
            Promise.resolve(document.fonts?.ready).then(() => {
                if (!cancelled) window.__AKTO_REPORT_READY = true
            })
        }
        return () => {
            cancelled = true
            window.__AKTO_REPORT_READY = false
            window.__AKTO_REPORT_FAILED = false
        }
    }, [failed, ready, report])
}
