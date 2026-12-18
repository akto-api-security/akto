// Argus weekly report inside the dashboard: Posture Overview > Weekly report. Admins of accounts with
// the ARGUS_WEEKLY_REPORT feature only, like the button and the email.
// Shows the same three pages as the weekly email for last week (the last one that has ended), and downloads
// them as the same PDF. Only last week: the report describes the account at the end of the week, and for
// older weeks some sections could only show today's state.
import { useEffect, useRef, useState } from 'react'
import { Box, Button, Text } from '@shopify/polaris'
import { ArrowDownMinor } from '@shopify/polaris-icons'
import PageWithMultipleCards from '../../components/layouts/PageWithMultipleCards'
import SpinnerCentered from '../../components/progress/SpinnerCentered'
import PersistStore from '@/apps/main/PersistStore'
import func from '@/util/func'
import request from '@/util/request'
import { ArgusWeeklyReportPages } from './ArgusWeeklyReport'
import { fetchArgusWeeklyReport } from './argusWeeklyReportData'
import { WEEK, weeklyReportAccess, PRODUCT_FEATURE, resolveWeekStart } from '../weekly_report/shared'
import '../weekly_report/styles.css'

const POLL_MS = 3000
const DOWNLOAD_TIMEOUT_MS = 5 * 60 * 1000

const weekLabel = (start) => {
    const opts = { month: 'short', day: 'numeric', timeZone: 'UTC' }
    const end = start + WEEK - 1
    return `${new Date(start * 1000).toLocaleDateString('en-US', opts)} – ${new Date(end * 1000).toLocaleDateString('en-US', { ...opts, year: 'numeric' })}`
}

const downloadWeeklyReportPdf = (data = {}) => request({ url: '/api/downloadWeeklyReportPdf', method: 'post', data })

// Prints last week to PDF on the server, as the weekly email does, and saves it.
async function downloadPdf(fileWeek) {
    const started = await downloadWeeklyReportPdf()
    const deadline = Date.now() + DOWNLOAD_TIMEOUT_MS
    while (Date.now() < deadline) {
        await new Promise((resolve) => setTimeout(resolve, POLL_MS))
        const res = await downloadWeeklyReportPdf({ jobId: started.jobId })
        if (res.status === 'COMPLETED' && res.pdf) {
            const bytes = Uint8Array.from(atob(res.pdf), (c) => c.charCodeAt(0))
            const link = document.createElement('a')
            link.href = window.URL.createObjectURL(new Blob([bytes], { type: 'application/pdf' }))
            link.download = `Akto-Argus-Weekly-Report-${fileWeek}.pdf`
            link.click()
            window.URL.revokeObjectURL(link.href)
            return
        }
        if (res.status !== 'IN_PROGRESS') throw new Error(res.error || 'The PDF could not be generated')
    }
    throw new Error('The PDF is taking too long. Try again in a few minutes.')
}

function ArgusWeeklyReportView() {
    const { isAdmin, featureGranted, allowed } = weeklyReportAccess(PRODUCT_FEATURE.ARGUS)
    const weekStart = resolveWeekStart(null)
    const [report, setReport] = useState(null)
    const [error, setError] = useState(null)
    const [downloading, setDownloading] = useState(false)
    const mounted = useRef(true)
    // Agent names come from the collections the dashboard loads; re-render when they arrive.
    PersistStore((state) => state.collectionsMap)

    useEffect(() => () => { mounted.current = false }, [])

    useEffect(() => {
        if (!allowed) return undefined
        let cancelled = false
        setReport(null)
        setError(null)
        fetchArgusWeeklyReport(weekStart)
            .then((r) => { if (!cancelled) setReport(r) })
            .catch((e) => { if (!cancelled) setError(e?.message || String(e)) })
        return () => { cancelled = true }
    }, [weekStart, allowed])

    const onDownload = async () => {
        setDownloading(true)
        func.setToast(true, false, 'Preparing the PDF. This can take a minute.')
        try {
            await downloadPdf(new Date(weekStart * 1000).toISOString().slice(0, 10))
            func.setToast(true, false, 'Weekly report downloaded')
        } catch (e) {
            func.setToast(true, true, e?.response?.data?.actionErrors?.[0] || e?.message || 'The PDF could not be generated')
        } finally {
            if (mounted.current) setDownloading(false)
        }
    }

    const body = !featureGranted ? (
        <Box padding="8"><Text color="subdued">The weekly report is not enabled for this account.</Text></Box>
    ) : !isAdmin ? (
        <Box padding="8"><Text color="subdued">The weekly report is available to admins only.</Text></Box>
    ) : error ? (
        <Box padding="8"><Text color="critical">Could not build the report: {error}</Text></Box>
    ) : !report ? (
        <Box padding="8"><SpinnerCentered /></Box>
    ) : (
        <div className="awr-scroll awr-embedded">
            <ArgusWeeklyReportPages report={report} />
        </div>
    )

    return (
        <PageWithMultipleCards
            title={<Text variant="headingLg">Weekly report</Text>}
            subtitle={allowed ? weekLabel(weekStart) : undefined}
            backUrl="/dashboard/agentic-posture"
            components={[<Box key="report">{body}</Box>]}
            primaryAction={!allowed ? null : (
                <Button primary icon={ArrowDownMinor} onClick={onDownload} loading={downloading}
                    disabled={downloading || !report}>Download PDF</Button>
            )}
        />
    )
}

export default ArgusWeeklyReportView
