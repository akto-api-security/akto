import { useEffect } from 'react'
import PersistStore from '@/apps/main/PersistStore'
import { CATEGORY_ENDPOINT_SECURITY, isEndpointSecurityCategory } from '@/apps/main/labelHelper'
import WeeklyReportView from '../weekly_report/WeeklyReportView'
import { weeklyReportAccess, PRODUCT_FEATURE } from '../weekly_report/shared'
import { AtlasWeeklyReportPages } from './AtlasWeeklyReport'
import { fetchAtlasWeeklyReport } from './atlasWeeklyReportData'

export default function AtlasWeeklyReportView() {
    useEffect(() => {
        if (!isEndpointSecurityCategory()) PersistStore.getState().setDashboardCategory(CATEGORY_ENDPOINT_SECURITY)
    }, [])
    return <WeeklyReportView contextSource="ENDPOINT" product="Atlas" backUrl="/dashboard/security-posture"
        access={weeklyReportAccess(PRODUCT_FEATURE.ATLAS)} fetchReport={fetchAtlasWeeklyReport} Pages={AtlasWeeklyReportPages} />
}
