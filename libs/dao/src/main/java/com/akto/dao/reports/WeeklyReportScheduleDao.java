package com.akto.dao.reports;

import com.akto.dao.CommonContextDao;
import com.akto.dao.MCollection;
import com.akto.dto.reports.WeeklyReportSchedule;
import com.akto.util.DbNames;

public class WeeklyReportScheduleDao extends CommonContextDao<WeeklyReportSchedule> {

    public static final WeeklyReportScheduleDao instance = new WeeklyReportScheduleDao();

    public void createIndicesIfAbsent() {
        // The scheduler looks up enabled schedules that are due
        MCollection.createIndexIfAbsent(DbNames.COMMON, getCollName(),
                new String[] { WeeklyReportSchedule.ENABLED, WeeklyReportSchedule.NEXT_RUN_AT }, true);
    }

    @Override
    public String getCollName() {
        return "weekly_report_schedules";
    }

    @Override
    public Class<WeeklyReportSchedule> getClassT() {
        return WeeklyReportSchedule.class;
    }
}
