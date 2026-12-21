package com.akto.utils.crons;

import com.akto.action.PDFDownloadService;
import com.akto.dao.AccountsDao;
import com.akto.dao.ConfigsDao;
import com.akto.dao.RBACDao;
import com.akto.dao.UsersDao;
import com.akto.dao.context.Context;
import com.akto.dao.reports.WeeklyReportScheduleDao;
import com.akto.dto.Account;
import com.akto.dto.Config;
import com.akto.dto.RBAC.Role;
import com.akto.dto.User;
import com.akto.dto.reports.WeeklyReportSchedule;
import com.akto.dto.reports.WeeklyReportSchedule.Status;
import com.akto.listener.InitializerListener;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.notifications.email.SendgridEmail;
import com.akto.service.posture.ComplianceClauseScanService;
import com.akto.task.Cluster;
import com.akto.util.Constants;
import com.akto.utils.ReportRenderToken;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportEmail;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.akto.utils.weekly_report.WeeklyReportSlack;
import com.akto.utils.weekly_report.WeeklyReportSlack.Outcome;
import com.akto.utils.weekly_report.WeeklyReportTimes;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.sendgrid.Response;
import org.apache.commons.lang3.StringUtils;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.IntSupplier;

/**
 * Sends the weekly report emails. Every 15 minutes one dashboard instance (callDibs) picks the schedules
 * that are due and emails each admin of the account the report as a PDF, printed through puppeteer-replay
 * with that admin's own access.
 * Akto controls the schedule, not the customer: every hour the job creates a schedule for each account that
 * has the report's billing feature. The send time is, first found: the account's schedule document, the
 * WEEKLY_REPORT document in common.configs, the product's time in code (WeeklyReportCategory). Changing it in
 * the DB moves already scheduled runs within the hour, with no release.
 */
public class WeeklyReportCron {

    private static final LoggerMaker logger = new LoggerMaker(WeeklyReportCron.class, LogDb.DASHBOARD);

    private static final String DIBS = "weekly-report-scheduler";
    private static final int INTERVAL_MINUTES = 15;
    // A claimed run is retried after this long if it did not finish (failure or a restarted instance)
    private static final int RETRY_AFTER_SECONDS = 30 * 60;
    private static final int MAX_ATTEMPTS = 3;
    private static final int RENDER_TIMEOUT_SECONDS = 5 * 60;
    // Where puppeteer-replay reaches the dashboard, when that differs from the public URL (local or on-prem networks)
    private static final String RENDER_URL_ENV = "WEEKLY_REPORT_RENDER_URL";
    // How often accounts that newly have the report get a schedule, and runs move to a changed send time
    private static final int SYNC_SCHEDULES_EVERY_SECONDS = 60 * 60;
    // A report is sent at most once in this long, even when its send time moves to a later day of the same week
    private static final int MIN_SECONDS_BETWEEN_RUNS = 6 * 24 * 60 * 60;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private int schedulesSyncedAt = 0;

    public void setUpScheduler() {
        WeeklyReportScheduleDao.instance.createIndicesIfAbsent();
        scheduler.scheduleAtFixedRate(this::sendDueReports, 1, INTERVAL_MINUTES, TimeUnit.MINUTES);
    }

    void sendDueReports() {
        try {
            Context.accountId.set(1_000_000);
            if (!Cluster.callDibs(DIBS, INTERVAL_MINUTES * 60, 60)) {
                return;
            }
            int now = Context.now();
            Config.WeeklyReportConfig sendTimes = sendTimes();
            if (now - schedulesSyncedAt >= SYNC_SCHEDULES_EVERY_SECONDS) {
                createSchedules(now);
                moveToChangedSendTimes(sendTimes, now);
                schedulesSyncedAt = now;
            }
            scheduleNewRuns(sendTimes, now);
            List<WeeklyReportSchedule> due = WeeklyReportScheduleDao.instance.findAll(Filters.and(
                    Filters.eq(WeeklyReportSchedule.ENABLED, true),
                    Filters.lte(WeeklyReportSchedule.NEXT_RUN_AT, now)));
            sendClaimed(due, Context::now, this::sendReport);
        } catch (Throwable e) {
            // Throwable, not Exception: anything that escapes stops scheduleAtFixedRate for good, without a log
            logger.errorAndAddToDb(e instanceof Exception ? (Exception) e : new Exception(e), "Weekly report scheduler failed");
            WeeklyReportSlack.postJobFailed(e);
        }
    }

    /**
     * Creates a schedule, without a run time yet, for each active account that has a product's weekly report
     * and does not have its schedule. An existing schedule is never changed here, so Akto's edits to it stay.
     */
    private static void createSchedules(int now) {
        Set<String> existing = new HashSet<>();
        for (WeeklyReportSchedule schedule : WeeklyReportScheduleDao.instance.findAll(Filters.empty(), Projections.include(WeeklyReportSchedule.ID))) {
            existing.add(schedule.getId());
        }
        for (Account account : AccountsDao.instance.findAll(Filters.ne(Account.INACTIVE_STR, true), Projections.include(Constants.ID))) {
            for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
                String id = WeeklyReportSchedule.idFor(account.getId(), category.name());
                if (existing.contains(id)) continue;
                try {
                    if (!category.isScheduledFor(account.getId())) continue;
                    WeeklyReportScheduleDao.instance.getMCollection().updateOne(Filters.eq(WeeklyReportSchedule.ID, id),
                            Updates.combine(
                                    Updates.setOnInsert(WeeklyReportSchedule.ACCOUNT_ID, account.getId()),
                                    Updates.setOnInsert(WeeklyReportSchedule.CATEGORY, category.name()),
                                    Updates.setOnInsert(WeeklyReportSchedule.ENABLED, true),
                                    Updates.setOnInsert(WeeklyReportSchedule.CREATED_AT, now)),
                            new UpdateOptions().upsert(true));
                    logger.infoAndAddToDb("Weekly report scheduled for account " + account.getId() + ", category " + category);
                } catch (Exception e) {
                    logger.errorAndAddToDb(e, "Could not create the weekly report schedule for account " + account.getId() + ", category " + category);
                }
            }
        }
    }

    // The send times Akto set in common.configs; empty when there is no such document
    private static Config.WeeklyReportConfig sendTimes() {
        Config config = ConfigsDao.instance.findOne(Filters.eq(Constants.ID, Config.WeeklyReportConfig.CONFIG_ID));
        return config instanceof Config.WeeklyReportConfig ? (Config.WeeklyReportConfig) config : new Config.WeeklyReportConfig();
    }

    /** Gives schedules without a run time (new ones, or ones Akto unset it on) their next send time. */
    private static void scheduleNewRuns(Config.WeeklyReportConfig sendTimes, int now) {
        for (WeeklyReportSchedule schedule : WeeklyReportScheduleDao.instance.findAll(Filters.exists(WeeklyReportSchedule.NEXT_RUN_AT, false))) {
            Account account = AccountsDao.instance.findOne(Filters.eq(Constants.ID, schedule.getAccountId()));
            WeeklyReportScheduleDao.instance.updateOneNoUpsert(Filters.and(
                            Filters.eq(WeeklyReportSchedule.ID, schedule.getId()),
                            Filters.exists(WeeklyReportSchedule.NEXT_RUN_AT, false)),
                    Updates.set(WeeklyReportSchedule.NEXT_RUN_AT, nextRunAt(schedule, account, sendTimes, now, schedule.getLastRunAt())));
        }
    }

    /**
     * Moves waiting runs to the send time now in the DB or code. Runs that are due, being sent (nextRunAt holds
     * the claim, at most RETRY_AFTER_SECONDS ahead) or waiting for a retry are left alone.
     */
    private static void moveToChangedSendTimes(Config.WeeklyReportConfig sendTimes, int now) {
        List<WeeklyReportSchedule> waiting = WeeklyReportScheduleDao.instance.findAll(Filters.and(
                Filters.eq(WeeklyReportSchedule.ENABLED, true),
                Filters.gt(WeeklyReportSchedule.NEXT_RUN_AT, now + RETRY_AFTER_SECONDS),
                Filters.or(Filters.exists(WeeklyReportSchedule.FAILED_ATTEMPTS, false), Filters.eq(WeeklyReportSchedule.FAILED_ATTEMPTS, 0))));
        for (WeeklyReportSchedule schedule : waiting) {
            Account account = AccountsDao.instance.findOne(Filters.eq(Constants.ID, schedule.getAccountId()));
            int nextRunAt = nextRunAt(schedule, account, sendTimes, now, schedule.getLastRunAt());
            if (nextRunAt == schedule.getNextRunAt()) continue;
            // Only if nothing claimed or changed the run since it was read
            WeeklyReportScheduleDao.instance.updateOneNoUpsert(Filters.and(
                            Filters.eq(WeeklyReportSchedule.ID, schedule.getId()),
                            Filters.eq(WeeklyReportSchedule.NEXT_RUN_AT, schedule.getNextRunAt())),
                    Updates.set(WeeklyReportSchedule.NEXT_RUN_AT, nextRunAt));
            logger.infoAndAddToDb("Weekly report for account " + schedule.getAccountId() + ", category " + schedule.getCategory()
                    + " moved to the changed send time " + nextRunAt);
        }
    }

    /**
     * The next send time: the account's own day and hour if Akto set them on its schedule, else the product's in
     * common.configs, else the product's in code; in the account's timezone. At least MIN_SECONDS_BETWEEN_RUNS
     * after the last run, so moving the time to later in the week does not send the same week twice.
     */
    static int nextRunAt(WeeklyReportSchedule schedule, Account account, Config.WeeklyReportConfig sendTimes, int now, int lastRunAt) {
        WeeklyReportCategory category = WeeklyReportCategory.fromName(schedule.getCategory());
        String key = schedule.getCategory();
        int dayOfWeek = firstValid(1, 7, schedule.getDayOfWeek(), sendTimes.getDayOfWeek() == null ? null : sendTimes.getDayOfWeek().get(key),
                category == null ? 1 : category.getDayOfWeek());
        int hour = firstValid(0, 23, schedule.getHour(), sendTimes.getHour() == null ? null : sendTimes.getHour().get(key),
                category == null ? 8 : category.getHour());
        int after = lastRunAt > 0 ? Math.max(now, lastRunAt + MIN_SECONDS_BETWEEN_RUNS) : now;
        return WeeklyReportTimes.nextRunAt(dayOfWeek, hour, WeeklyReportTimes.zoneOf(account == null ? null : account.getTimezone()), after);
    }

    // A value typed into the DB that is out of range is skipped, rather than stopping every report
    private static int firstValid(int min, int max, Integer accountValue, Integer configValue, int codeValue) {
        if (accountValue != null && accountValue >= min && accountValue <= max) return accountValue;
        if (configValue != null && configValue >= min && configValue <= max) return configValue;
        return codeValue;
    }

    /**
     * Claims and sends each due schedule, one after another. The time is read again for each one: sending can
     * take longer than the claim lasts (RETRY_AFTER_SECONDS), and a claim from a time read before the loop could
     * already be in the past, letting another instance claim and send the same report.
     */
    static void sendClaimed(List<WeeklyReportSchedule> due, IntSupplier clock, BiConsumer<WeeklyReportSchedule, Integer> send) {
        for (WeeklyReportSchedule schedule : due) {
            int runAt = clock.getAsInt();
            if (claim(schedule, runAt)) {
                send.accept(schedule, runAt);
            }
        }
    }

    /**
     * Moves nextRunAt to the retry time, only if nobody has changed it since we read it. The instance whose
     * update lands owns this week's run, so a report is never sent twice even if two instances run the job.
     */
    static boolean claim(WeeklyReportSchedule schedule, int now) {
        return WeeklyReportScheduleDao.instance.getMCollection().updateOne(
                Filters.and(
                        Filters.eq(WeeklyReportSchedule.ID, schedule.getId()),
                        Filters.eq(WeeklyReportSchedule.NEXT_RUN_AT, schedule.getNextRunAt())),
                Updates.set(WeeklyReportSchedule.NEXT_RUN_AT, now + RETRY_AFTER_SECONDS)
        ).getModifiedCount() == 1;
    }

    private void sendReport(WeeklyReportSchedule schedule, int now) {
        int accountId = schedule.getAccountId();
        WeeklyReportCategory category = WeeklyReportCategory.fromName(schedule.getCategory());
        Context.accountId.set(accountId);
        Account account = AccountsDao.instance.findOne(Filters.eq(Constants.ID, accountId));
        // What Akto's Slack is told about this run
        WeeklyReportSlack.Run run = new WeeklyReportSlack.Run(category, accountId)
                .attempt(schedule.getFailedAttempts() + 1, MAX_ATTEMPTS);
        if (account == null || category == null) {
            skip(schedule, null, run, now, "Account or report category not found");
            return;
        }
        ZoneId zone = WeeklyReportTimes.zoneOf(account.getTimezone());
        run.account(account.getName(), zone).week(WeeklyReportTimes.reportWeekStart(now, zone));
        if (account.isInactive() || !category.isScheduledFor(accountId)) {
            skip(schedule, account, run, now, "Weekly report is not enabled for this account");
            return;
        }
        // Roles are per product: read them for the product this report covers
        Context.contextSource.set(category.getContextSource());

        List<User> admins = admins(UsersDao.instance.findAllForAccount(accountId), accountId);
        if (admins.isEmpty()) {
            skip(schedule, account, run, now, "No admins to send the report to");
            return;
        }

        // Once per schedule, before any PDF, so the printed report can read this week's clause hits.
        scanComplianceForReport(schedule, accountId, category, run.weekStart());

        WeeklyReportEmail.Report report = new WeeklyReportEmail.Report(category, account.getName(),
                run.weekStart(), InitializerListener.getDashboardBaseUrl() + category.getDashboardPath());
        logger.infoAndAddToDb("Weekly report " + category + " for account " + accountId + ", week " + report.weekStart
                + ": sending to " + admins.size() + " admin(s)");
        int sent = 0;
        int recipient = 0;
        String lastError = null;
        for (User admin : admins) {
            recipient++;
            holdClaim(schedule.getId());
            try {
                int status = sendTo(report, admin, accountId);
                sent++;
                run.sent(admin.getLogin());
                logger.infoAndAddToDb("Weekly report " + category + " sent to recipient " + recipient + ", account " + accountId
                        + ", week " + report.weekStart + ", SendGrid status " + status);
            } catch (Exception e) {
                lastError = WeeklyReportLog.failureReason(e);
                run.failed(admin.getLogin(), lastError);
                logger.errorAndAddToDb("Weekly report " + category + " NOT sent to recipient " + recipient + ", account " + accountId
                        + ", week " + report.weekStart + ": " + lastError);
            }
        }

        if (sent == admins.size()) {
            int next = finish(schedule, account, now, Status.SENT, null, sent);
            WeeklyReportSlack.post(run, Outcome.SENT, null, next);
        } else if (sent > 0) {
            // Not retried: the admins who got it would get it twice
            int next = finish(schedule, account, now, Status.PARTIAL, (admins.size() - sent) + " of " + admins.size()
                    + " admins did not get the report: " + lastError, sent);
            WeeklyReportSlack.post(run, Outcome.PARTIAL, null, next);
        } else {
            retryOrFail(schedule, account, run, now, lastError);
        }
    }

    private static void skip(WeeklyReportSchedule schedule, Account account, WeeklyReportSlack.Run run, int now, String reason) {
        int next = finish(schedule, account, now, Status.SKIPPED, reason, 0);
        WeeklyReportSlack.post(run, Outcome.SKIPPED, reason, next);
    }

    /**
     * Prints the report with this admin's own access (a token for them) and emails it to them, so each
     * admin's PDF shows exactly what they can see in the dashboard.
     */
    private static int sendTo(WeeklyReportEmail.Report report, User admin, int accountId) throws Exception {
        String token = ReportRenderToken.create(admin.getLogin(), accountId, report.category.getContextSource().name());
        String pdf = PDFDownloadService.renderReportPdf(reportUrl(report), token, RENDER_TIMEOUT_SECONDS);
        Response response = SendgridEmail.getInstance().send(WeeklyReportEmail.build(report, admin, pdf));
        if (response == null || response.getStatusCode() / 100 != 2) {
            throw new WeeklyReportLog.Failure("SendGrid did not accept the email, status "
                    + (response == null ? "no SendGrid key" : response.getStatusCode()));
        }
        return response.getStatusCode();
    }

    /**
     * Scans the report week and the week before it, in UTC, matching the report page.
     * A failed scan is logged and the report is still sent.
     */
    private static void scanComplianceForReport(WeeklyReportSchedule schedule, int accountId,
            WeeklyReportCategory category, LocalDate weekStart) {
        int scanStart = (int) weekStart.minusWeeks(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        int scanEnd = (int) weekStart.plusWeeks(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond() - 1;
        holdClaim(schedule.getId());
        try {
            ComplianceClauseScanService.run(accountId, category.getContextSource(), scanStart, scanEnd);
        } catch (Exception e) {
            logger.errorAndAddToDb(e, "Compliance clause scan failed for weekly report " + category
                    + ", account " + accountId + ", week " + weekStart + ": " + e.getMessage());
        }
    }

    // "user 123 (name@company.com)": who a log line is about
    private static String reportUrl(WeeklyReportEmail.Report report) {
        return reportUrl(report.category, report.weekStart);
    }

    /** The report page puppeteer-replay prints for this product and week. */
    public static String reportUrl(WeeklyReportCategory category, java.time.LocalDate weekStart) {
        return StringUtils.defaultIfBlank(System.getenv(RENDER_URL_ENV), InitializerListener.getDashboardBaseUrl())
                + category.getReportPath() + "?category=" + category.name() + "&week=" + weekStart;
    }

    /**
     * Each admin can take up to RENDER_TIMEOUT_SECONDS, so an account with many admins can outlast the claim.
     * Moving nextRunAt forward before each one keeps another instance from claiming the run while it is in progress.
     */
    private static void holdClaim(String scheduleId) {
        WeeklyReportScheduleDao.instance.updateOneNoUpsert(Filters.eq(WeeklyReportSchedule.ID, scheduleId),
                Updates.set(WeeklyReportSchedule.NEXT_RUN_AT, Context.now() + RETRY_AFTER_SECONDS));
    }

    // No admin got the report: try again after RETRY_AFTER_SECONDS (nextRunAt already points there)
    private static void retryOrFail(WeeklyReportSchedule schedule, Account account, WeeklyReportSlack.Run run, int now, String error) {
        int attempts = schedule.getFailedAttempts() + 1;
        if (attempts >= MAX_ATTEMPTS) {
            logger.errorAndAddToDb("Weekly report " + schedule.getCategory() + " for account " + schedule.getAccountId()
                    + " FAILED after " + attempts + " attempts, not retried until next week: " + error);
            int next = finish(schedule, account, now, Status.FAILED, error, 0);
            WeeklyReportSlack.post(run, Outcome.FAILED, error, next);
        } else {
            WeeklyReportSlack.post(run, Outcome.RETRYING, error, now + RETRY_AFTER_SECONDS);
            logger.infoAndAddToDb("Weekly report " + schedule.getCategory() + " for account " + schedule.getAccountId()
                    + ": no admin got it (attempt " + attempts + " of " + MAX_ATTEMPTS + "), retrying in "
                    + (RETRY_AFTER_SECONDS / 60) + " minutes: " + error);
            WeeklyReportScheduleDao.instance.updateOneNoUpsert(Filters.eq(WeeklyReportSchedule.ID, schedule.getId()), Updates.combine(
                    Updates.set(WeeklyReportSchedule.FAILED_ATTEMPTS, attempts),
                    Updates.set(WeeklyReportSchedule.LAST_ERROR, error)));
        }
    }

    /**
     * Users whose role in this product is Admin, including custom roles based on Admin. Each one's PDF is
     * printed with their own token, so a custom role limited to some collections only sees those.
     */
    static List<User> admins(List<User> users, int accountId) {
        List<User> admins = new ArrayList<>();
        for (User user : users) {
            if (RBACDao.getCurrentRoleForUser(user.getId(), accountId) == Role.ADMIN) {
                admins.add(user);
            }
        }
        return admins;
    }

    /**
     * Records the run and schedules next week's, from the schedule as it is now (Akto may have edited it).
     * Returns next week's run time (0 if the schedule is gone).
     */
    private static int finish(WeeklyReportSchedule schedule, Account account, int now, Status status, String error, int recipientCount) {
        WeeklyReportSchedule current = WeeklyReportScheduleDao.instance.findOne(Filters.eq(WeeklyReportSchedule.ID, schedule.getId()));
        if (current == null) return 0;
        int nextRunAt = nextRunAt(current, account, sendTimes(), now, now);
        WeeklyReportScheduleDao.instance.updateOneNoUpsert(Filters.eq(WeeklyReportSchedule.ID, schedule.getId()), Updates.combine(
                Updates.set(WeeklyReportSchedule.NEXT_RUN_AT, nextRunAt),
                Updates.set(WeeklyReportSchedule.FAILED_ATTEMPTS, 0),
                Updates.set(WeeklyReportSchedule.LAST_RUN_AT, now),
                Updates.set(WeeklyReportSchedule.LAST_STATUS, status.name()),
                Updates.set(WeeklyReportSchedule.LAST_ERROR, error),
                Updates.set(WeeklyReportSchedule.LAST_RECIPIENT_COUNT, recipientCount)));
        logger.infoAndAddToDb("Weekly report " + status + " for account " + schedule.getAccountId() + ", category "
                + schedule.getCategory() + ", recipients " + recipientCount + (error == null ? "" : ", " + error));
        return nextRunAt;
    }
}
