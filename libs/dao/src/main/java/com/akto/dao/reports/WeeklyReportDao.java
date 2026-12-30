package com.akto.dao.reports;

import com.akto.dao.AccountsContextDao;
import com.akto.dto.reports.WeeklyReport;

public class WeeklyReportDao extends AccountsContextDao<WeeklyReport> {

    public static final WeeklyReportDao instance = new WeeklyReportDao();

    private WeeklyReportDao() {}

    @Override
    public String getCollName() {
        return "weekly_reports";
    }

    @Override
    public Class<WeeklyReport> getClassT() {
        return WeeklyReport.class;
    }
}
