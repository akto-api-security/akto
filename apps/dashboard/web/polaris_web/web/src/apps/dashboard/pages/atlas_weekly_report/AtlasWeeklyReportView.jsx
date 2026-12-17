// Atlas weekly report inside the dashboard: AI Security Posture > Weekly report.
// Admins of accounts with ARGUS_WEEKLY_REPORT (or local deploy). Shows last week's pages and PDF download.
import { useEffect, useRef, useState } from 'react'
import { Box, Button, Text } from '@shopify/polaris'
import { ArrowDownMinor } from '@shopify/polaris-icons'
import PageWithMultipleCards from '../../components/layouts/PageWithMultipleCards'
import SpinnerCentered from '../../components/progress/SpinnerCentered'
import func from '@/util/func'
import request from '@/util/request'
import PersistStore from '@/apps/main/PersistStore'
import { CATEGORY_ENDPOINT_SECURITY, isEndpointSecurityCategory } from '@/apps/main/labelHelper'
import { AtlasWeeklyReportPages } from './AtlasWeeklyReport'
import { fetchAtlasWeeklyReport } from './atlasWeeklyReportData'
import { WEEK, weeklyReportAccess, PRODUCT_FEATURE, resolveWeekStart } from '../weekly_report/shared'
import '../weekly_report/styles.css'

const POLL_MS = 3000
const DOWNLOAD_TIMEOUT_MS = 5 * 60 * 1000
const ENDPOINT_CONTEXT = { contextSource: 'ENDPOINT' }

const weekLabel = (start) => {
    const opts = { month: 'short', day: 'numeric', timeZone: 'UTC' }
    const end = start + WEEK - 1
    return `${new Date(start * 1000).toLocaleDateString('en-US', opts)} – ${new Date(end * 1000).toLocaleDateString('en-US', { ...opts, year: 'numeric' })}`
}

const downloadWeeklyReportPdf = (data = {}) => request({
    url: '/api/downloadWeeklyReportPdf',
    method: 'post',
    data,
    ...ENDPOINT_CONTEXT,
})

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
            link.download = `Akto-Atlas-Weekly-Report-${fileWeek}.pdf`
            link.click()
            window.URL.revokeObjectURL(link.href)
            return
        }
        if (res.status !== 'IN_PROGRESS') throw new Error(res.error || 'The PDF could not be generated')
    }
    throw new Error('The PDF is taking too long. Try again in a few minutes.')
}

function AtlasWeeklyReportView() {
    const { isAdmin, featureGranted, allowed } = weeklyReportAccess(PRODUCT_FEATURE.ATLAS)
    const weekStart = resolveWeekStart(null)
    const [report, setReport] = useState(null)
    const [error, setError] = useState(null)
    const [downloading, setDownloading] = useState(false)
    const mounted = useRef(true)

    useEffect(() => () => { mounted.current = false }, [])

    useEffect(() => {
        if (!isEndpointSecurityCategory()) {
            PersistStore.getState().setDashboardCategory(CATEGORY_ENDPOINT_SECURITY)
        }
        if (!allowed) return undefined
        let cancelled = false
        setReport(null)
        setError(null)
        fetchAtlasWeeklyReport(weekStart)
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
            <AtlasWeeklyReportPages report={report} />
        </div>
    )

    return (
        <PageWithMultipleCards
            title={<Text variant="headingLg">Weekly report</Text>}
            subtitle={allowed ? weekLabel(weekStart) : undefined}
            backUrl="/dashboard/security-posture"
            components={[<Box key="report">{body}</Box>]}
            primaryAction={!allowed ? null : (
                <Button primary icon={ArrowDownMinor} onClick={onDownload} loading={downloading}
                    disabled={downloading || !report}>Download PDF</Button>
            )}
        />
    )
}

export default AtlasWeeklyReportView
