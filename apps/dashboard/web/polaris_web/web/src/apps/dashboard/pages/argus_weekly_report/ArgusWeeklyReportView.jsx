// Argus weekly report inside the dashboard: Posture Overview > Weekly report. Anyone with an Argus role, in
// accounts with the ARGUS_WEEKLY_REPORT feature; it shows only what their permissions allow.
// Shows the same pages as the weekly email for last week (the last one that has ended), and downloads
// them as the same PDF. Only last week: the report describes the account at the end of the week, and for
// older weeks some sections could only show today's state.
import PersistStore from '@/apps/main/PersistStore'
import WeeklyReportView from '../weekly_report/WeeklyReportView'
import { ArgusWeeklyReportPages } from './ArgusWeeklyReport'
import { fetchArgusWeeklyReport } from './argusWeeklyReportData'
import { weeklyReportAccess, PRODUCT_FEATURE } from '../weekly_report/shared'

export default function ArgusWeeklyReportView() {
    // Agent names come from the collections the dashboard loads.
    PersistStore((state) => state.collectionsMap)
    return <WeeklyReportView contextSource="AGENTIC" product="Argus" backUrl="/dashboard/agentic-posture"
        access={weeklyReportAccess(PRODUCT_FEATURE.ARGUS)} fetchReport={fetchArgusWeeklyReport} Pages={ArgusWeeklyReportPages} />
}
