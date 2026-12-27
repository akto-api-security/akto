import { useEffect, useRef, useState } from 'react'
import { Box, Button, Text } from '@shopify/polaris'
import { ArrowDownMinor } from '@shopify/polaris-icons'
import PageWithMultipleCards from '../../components/layouts/PageWithMultipleCards'
import SpinnerCentered from '../../components/progress/SpinnerCentered'
import func from '@/util/func'
import request from '@/util/request'
import { useWeeklyReportAccess } from './useWeeklyReportAccess'
import { resolveWeekStart, WEEK } from './shared'
import './styles.css'

const POLL_MS = 3000
const DOWNLOAD_TIMEOUT_MS = 5 * 60 * 1000

const weekLabel = (start) => {
    const opts = { month: 'short', day: 'numeric', timeZone: 'UTC' }
    const end = start + WEEK - 1
    return `${new Date(start * 1000).toLocaleDateString('en-US', opts)} – ${new Date(end * 1000).toLocaleDateString('en-US', { ...opts, year: 'numeric' })}`
}

const downloadWeeklyReportPdf = (contextSource, data = {}) => request({ url: '/api/downloadWeeklyReportPdf', method: 'post', data, contextSource })

// Prints last week to PDF on the server, as the weekly email does, and saves it.
async function downloadPdf(product, contextSource, fileWeek) {
    const started = await downloadWeeklyReportPdf(contextSource)
    if (!started?.jobId) throw new Error('Could not start the PDF. Please try again.')
    const deadline = Date.now() + DOWNLOAD_TIMEOUT_MS
    while (Date.now() < deadline) {
        await new Promise((resolve) => setTimeout(resolve, POLL_MS))
        const res = await downloadWeeklyReportPdf(contextSource, { jobId: started.jobId })
        if (res.status === 'COMPLETED' && res.pdf) {
            const bytes = Uint8Array.from(atob(res.pdf), (c) => c.charCodeAt(0))
            const link = document.createElement('a')
            link.href = window.URL.createObjectURL(new Blob([bytes], { type: 'application/pdf' }))
            link.download = `Akto-${product}-Weekly-Report-${fileWeek}.pdf`
            link.click()
            window.URL.revokeObjectURL(link.href)
            return
        }
        if (res.status !== 'IN_PROGRESS') throw new Error(res.error || 'The PDF could not be generated')
    }
    throw new Error('The PDF is taking too long. Try again in a few minutes.')
}

export default function WeeklyReportView({ product, contextSource, backUrl, access, fetchReport, Pages }) {
    const { isAdmin, featureGranted } = access
    const allowed = useWeeklyReportAccess(contextSource, access.allowed)
    const weekStart = resolveWeekStart(null)
    const [report, setReport] = useState(null)
    const [error, setError] = useState(null)
    const [downloading, setDownloading] = useState(false)
    const mounted = useRef(true)
    useEffect(() => {
        mounted.current = true
        return () => { mounted.current = false }
    }, [])

    useEffect(() => {
        if (!allowed) return undefined
        let cancelled = false
        setReport(null)
        setError(null)
        fetchReport(weekStart)
            .then((r) => { if (!cancelled) setReport(r) })
            .catch((e) => { if (!cancelled) setError(e?.message || String(e)) })
        return () => { cancelled = true }
    }, [weekStart, allowed, fetchReport])

    const onDownload = async () => {
        setDownloading(true)
        func.setToast(true, false, 'Preparing the PDF. This can take a minute.')
        try {
            await downloadPdf(product, contextSource, new Date(weekStart * 1000).toISOString().slice(0, 10))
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
    ) : allowed === undefined ? (
        <Box padding="8"><SpinnerCentered /></Box>
    ) : !allowed ? (
        <Box padding="8"><Text color="subdued">Weekly report access is unavailable.</Text></Box>
    ) : error ? (
        <Box padding="8"><Text color="critical">Could not build the report: {error}</Text></Box>
    ) : !report ? (
        <Box padding="8"><SpinnerCentered /></Box>
    ) : (
        <div className="awr-scroll awr-embedded">
            <Pages report={report} />
        </div>
    )

    return (
        <PageWithMultipleCards
            title={<Text variant="headingLg">Weekly report</Text>}
            subtitle={allowed ? weekLabel(weekStart) : undefined}
            backUrl={backUrl}
            components={[<Box key="report">{body}</Box>]}
            primaryAction={!allowed ? null : (
                <Button primary icon={ArrowDownMinor} onClick={onDownload} loading={downloading}
                    disabled={downloading || !report}>Download PDF</Button>
            )}
        />
    )
}
