package com.akto.utils.weekly_report;

import com.akto.dao.context.Context;
import com.akto.dao.reports.WeeklyReportDao;
import com.akto.dto.reports.WeeklyReport;
import com.akto.dto.reports.WeeklyReport.Source;
import com.mongodb.client.model.Filters;

/** Keeps a copy of every weekly report PDF that reached someone, in the current account's database. */
public final class WeeklyReportStore {

    private WeeklyReportStore() {}

    /**
     * Saving the same id again replaces the copy. Never throws: a copy that can't be saved (e.g. over Mongo's 16 MB
     * limit) must not fail the download, or make the job send an email again.
     */
    public static void save(String id, int userId, WeeklyReportCategory category, String weekStart, Source source, String pdf) {
        long started = System.nanoTime();
        try {
            WeeklyReportDao.instance.replaceOne(Filters.eq(WeeklyReport.ID, id),
                    new WeeklyReport(id, userId, category.name(), weekStart, source, Context.now(), pdf));
        } catch (Exception e) {
            WeeklyReportLog.job(id, source == Source.DOWNLOAD ? "MANUAL" : "SCHEDULED", "SAVE", "FAILED", started,
                    WeeklyReportLog.failureReason(e));
        }
    }
}
