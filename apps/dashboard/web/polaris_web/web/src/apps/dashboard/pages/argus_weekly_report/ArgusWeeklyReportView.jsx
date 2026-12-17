import PersistStore from '@/apps/main/PersistStore'
import WeeklyReportView from '../weekly_report/WeeklyReportView'
import { ArgusWeeklyReportPages } from './ArgusWeeklyReport'
import { fetchArgusWeeklyReport, weeklyReportAccess } from './argusWeeklyReportData'

export default function ArgusWeeklyReportView() {
    // Agent names come from the collections the dashboard loads.
    PersistStore((state) => state.collectionsMap)
    return <WeeklyReportView product="Argus" backUrl="/dashboard/agentic-posture"
        access={weeklyReportAccess()} fetchReport={fetchArgusWeeklyReport} Pages={ArgusWeeklyReportPages} />
}
