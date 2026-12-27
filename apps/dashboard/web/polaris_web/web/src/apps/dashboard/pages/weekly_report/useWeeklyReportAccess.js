import { useEffect, useState } from 'react'
import request from '@/util/request'

// Never publish the test login to the browser. Recheck access on entry and after a tab is refocused.
export function useWeeklyReportAccess(source, eligible) {
    const key = eligible ? [window.ACTIVE_ACCOUNT, source].join('/') : null
    const [decision, setDecision] = useState(null)
    useEffect(() => {
        if (!key) {
            setDecision(null)
            return
        }
        let version = 0
        const check = async () => {
            const current = ++version
            let allowed = false
            try {
                const result = await request({ url: '/api/weeklyReportAccess', method: 'post', contextSource: source, data: {} })
                allowed = result?.allowed === true
            } catch { /* Fail closed on a failed or malformed access response. */ }
            if (version === current) setDecision({ key, allowed })
        }
        check()
        window.addEventListener('focus', check)
        return () => {
            version++
            window.removeEventListener('focus', check)
        }
    }, [key, source])
    return key ? (decision?.key === key ? decision.allowed : undefined) : false
}

// A printer must never turn an access denial or a failed data load into a successful attachment.
export function useReportReady(allowed, report, week, error) {
    useEffect(() => {
        let cancelled = false
        window.__AKTO_REPORT_READY = false
        window.__AKTO_REPORT_FAILED = allowed === false || Boolean(error)
        if (allowed && !error && report?.weekStart === week) {
            Promise.resolve(document.fonts?.ready).then(() => {
                if (!cancelled) window.__AKTO_REPORT_READY = true
            })
        }
        return () => {
            cancelled = true
            window.__AKTO_REPORT_READY = false
            window.__AKTO_REPORT_FAILED = false
        }
    }, [allowed, report, week, error])
}
