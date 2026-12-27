package com.akto.dto.reports;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.bson.codecs.pojo.annotations.BsonId;

/**
 * When an account gets its weekly report email for one product (category), and how the last run went.
 * One document per account and category, in the common database, so a single query finds every due report.
 * The job creates it for each account that has the report; there is no UI. Akto can change one account's
 * send time here (dayOfWeek/hour) or stop it (enabled: false); the job picks up changes during reconciliation.
 */
@Getter
@Setter
@NoArgsConstructor
public class WeeklyReportSchedule {

    public enum Status { SENT, PARTIAL, FAILED, SKIPPED }

    // "<accountId>_<category>"
    @BsonId
    private String id;
    public static final String ID = "_id";

    public static final String ACCOUNT_ID = "accountId";
    private int accountId;

    // Dashboard category the report covers, e.g. AGENTIC (Argus)
    public static final String CATEGORY = "category";
    private String category;

    // Akto's switch for this one account; the billing feature switches it for the whole account
    public static final String ENABLED = "enabled";
    private boolean enabled;

    // Overrides of the product's send time for this account, both in the account's timezone; null uses the
    // product's time (common.configs WEEKLY_REPORT, else WeeklyReportCategory). ISO day of week, 1 = Monday ... 7 = Sunday; the hour is 0-23.
    public static final String DAY_OF_WEEK = "dayOfWeek";
    private Integer dayOfWeek;
    public static final String HOUR = "hour";
    private Integer hour;

    // Epoch seconds when the report is next due. While a run is in progress it holds the retry time.
    // When it is missing the job computes it from the send time.
    public static final String NEXT_RUN_AT = "nextRunAt";
    private int nextRunAt;

    // Failed attempts for the current week; reset after each finished run
    public static final String FAILED_ATTEMPTS = "failedAttempts";
    private int failedAttempts;

    public static final String LAST_RUN_AT = "lastRunAt";
    private int lastRunAt;
    public static final String LAST_STATUS = "lastStatus";
    private Status lastStatus;
    public static final String LAST_ERROR = "lastError";
    private String lastError;
    public static final String LAST_RECIPIENT_COUNT = "lastRecipientCount";
    private int lastRecipientCount;

    // Test claims and history must never affect the six-day production delivery guard.
    private TestRun test;

    @Getter
    @Setter
    public static class TestRun {
        private int nextRunAt;
        private int lastRunAt;
        private Status lastStatus;
        private int failedAttempts;
        private int lastRecipientCount;
        private String lastError;
        private String scheduleKey;
    }

    public static final String CREATED_AT = "createdAt";
    private int createdAt;

    public static String idFor(int accountId, String category) {
        return accountId + "_" + category;
    }
}
