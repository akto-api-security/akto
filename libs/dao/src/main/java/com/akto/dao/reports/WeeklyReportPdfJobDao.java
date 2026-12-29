package com.akto.dao.reports;

import com.akto.dao.AccountsContextDao;
import com.akto.dao.MCollection;
import com.akto.dto.reports.WeeklyReportPdfJob;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import org.bson.conversions.Bson;

import java.util.Date;
import java.util.concurrent.TimeUnit;

/** Kept in the account's own database, so a job is never found from another account. */
public class WeeklyReportPdfJobDao extends AccountsContextDao<WeeklyReportPdfJob> {

    public static final WeeklyReportPdfJobDao instance = new WeeklyReportPdfJobDao();

    private static final long VALID_MINUTES = 10;

    private WeeklyReportPdfJobDao() {}

    public void createIndicesIfAbsent() {
        // Create the collection first, or the TTL index is silently skipped
        createCollectionIfAbsent(getDBName(), getCollName(), new CreateCollectionOptions());
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), Indexes.ascending(WeeklyReportPdfJob.EXPIRE_AT),
                new IndexOptions().name("expireAt_ttl").expireAfter(0L, TimeUnit.SECONDS));
    }

    public void start(String id, int userId, String category, String weekStart, String accessFingerprint) {
        Date expireAt = new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(VALID_MINUTES));
        insertOne(new WeeklyReportPdfJob(id, userId, category, weekStart, accessFingerprint, expireAt));
    }

    /** The user's own unexpired job in this account and category, or null. */
    public WeeklyReportPdfJob findOwn(String id, int userId, String category) {
        return findOne(Filters.and(own(id, userId, category), Filters.gt(WeeklyReportPdfJob.EXPIRE_AT, new Date())));
    }

    public void deleteOwn(String id, int userId, String category) {
        deleteAll(own(id, userId, category));
    }

    private static Bson own(String id, int userId, String category) {
        return Filters.and(Filters.eq(WeeklyReportPdfJob.ID, id), Filters.eq(WeeklyReportPdfJob.USER_ID, userId),
                Filters.eq(WeeklyReportPdfJob.CATEGORY, category));
    }

    @Override
    public String getCollName() {
        return "weekly_report_pdf_jobs";
    }

    @Override
    public Class<WeeklyReportPdfJob> getClassT() {
        return WeeklyReportPdfJob.class;
    }
}
