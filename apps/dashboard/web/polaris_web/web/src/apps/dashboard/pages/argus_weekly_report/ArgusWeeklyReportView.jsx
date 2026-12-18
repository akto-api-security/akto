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
