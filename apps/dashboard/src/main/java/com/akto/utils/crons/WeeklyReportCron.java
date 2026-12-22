package com.akto.utils.crons;

import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.apache.commons.lang3.StringUtils;

import com.akto.action.PDFDownloadService;
import com.akto.dao.AccountsDao;
import com.akto.dao.RBACDao;
import com.akto.dao.RbacCacheVersionDao;
import com.akto.dao.UsersDao;
import com.akto.dao.context.Context;
import com.akto.dao.reports.WeeklyReportScheduleDao;
import com.akto.dto.Account;
import com.akto.dto.Config.WeeklyReportConfig;
import com.akto.dto.RBAC.Role;
import com.akto.dto.RBAC;
import com.akto.dto.User;
import com.akto.dto.reports.WeeklyReportSchedule.Status;
import com.akto.dto.reports.WeeklyReportSchedule;
import com.akto.listener.InitializerListener;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.log.LoggerMaker;
import com.akto.notifications.email.SendgridEmail;
import com.akto.task.Cluster;
import com.akto.util.Constants;
import com.akto.utils.ReportRenderToken;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportEmail;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.akto.utils.weekly_report.WeeklyReportPolicy;
import com.akto.utils.weekly_report.WeeklyReportSlack.Outcome;
import com.akto.utils.weekly_report.WeeklyReportSlack;
import com.akto.utils.weekly_report.WeeklyReportTimes;
import com.mongodb.ReadPreference;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.sendgrid.Response;

import java.time.LocalDate;
import java.time.ZoneId;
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
 * One cluster-wide poller. Synchronization failures must not block deliveries that already have a schedule.
 */
public class WeeklyReportCron {
    private static final LoggerMaker logger = new LoggerMaker(WeeklyReportCron.class, LogDb.DASHBOARD);
    private static final String DIBS = "weekly-report-scheduler";
    static final int INTERVAL_MINUTES = 15;
    private static final int MAX_ATTEMPTS = 3;
    private static final int RENDER_TIMEOUT_SECONDS = 5 * 60;
    private static final String RENDER_URL_ENV = "WEEKLY_REPORT_RENDER_URL";
    private static final int SYNC_SCHEDULES_EVERY_SECONDS = 6 * 60 * 60;
    private static final int MIN_SECONDS_BETWEEN_RUNS = 6 * 24 * 60 * 60;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private int schedulesSyncedAt;
    private boolean testing;

    public void setUpScheduler() {
        WeeklyReportScheduleDao.instance.createIndicesIfAbsent();
        scheduler.scheduleAtFixedRate(this::sendDueReports, 1, INTERVAL_MINUTES, TimeUnit.MINUTES);
    }

    void sendDueReports() {
        String stage = "LOCK";
        long started = System.nanoTime();
        try {
            Context.accountId.set(1_000_000);
            if (!Cluster.callDibs(DIBS, INTERVAL_MINUTES * 60, 60)) return;
            stage = "READ_CONFIG";
            WeeklyReportConfig config = WeeklyReportPolicy.load();
            boolean test = config.isWhitelistEnabled();
            if (!WeeklyReportPolicy.canSchedule(config, WeeklyReportCategory.isLocalDev(),
                    System.getenv(WeeklyReportCategory.LOCAL_CRON_ENV))) {
                testing = false;
                return;
            }
            int now = Context.now();
            Map<Integer, List<User>> testers = Collections.emptyMap();
            if (test) {
                stage = "LOOKUP_TESTERS";
                testers = WeeklyReportSchedules.testers(config);
                if (testers.isEmpty()) {
                    testing = false;
                    logger.error("Weekly report whitelist has no matching account memberships. Delivery paused.");
                    return;
                }
                // Small, login-indexed lookup on every poll, independent of the production sync interval.
                if (!testing) {
                    logger.infoAndAddToDb("[WeeklyReport] mode=TEST stage=WHITELIST_ACTIVE");
                }
                stage = "SYNC_TEST";
                WeeklyReportSchedules.reconcile(config, now, testers, !testing,
                        (where, e) -> failure(where, started, e));
                testing = true;
                schedulesSyncedAt = 0;
            } else {
                testing = false;
                if (now - schedulesSyncedAt >= SYNC_SCHEDULES_EVERY_SECONDS) {
                    schedulesSyncedAt = now;
                    try {
                        WeeklyReportSchedules.reconcile(config, now, null, false, (where, e) -> failure(where, started, e));
                    } catch (Exception e) {
                        failure("SYNC_SCHEDULES", started, e);
                        WeeklyReportSlack.postJobFailed("SYNC_SCHEDULES", e);
                    }
                }
            }
            stage = "FIND_DUE";
            List<WeeklyReportSchedule> due = WeeklyReportSchedules.due(Context.now(), test ? testers.keySet() : null);
            if (due.isEmpty()) return;
            stage = "FETCH_ROLES";
            Map<Integer, List<RBAC>> roles = test ? Collections.emptyMap() : WeeklyReportSchedules.roles(due);
            for (WeeklyReportSchedule row : due) {
                try {
                    List<User> members = test ? testers.getOrDefault(row.getAccountId(), Collections.emptyList()) : null;
                    if (test && (members.isEmpty() || row.getTest() == null || !WeeklyReportExecution.testKey(config,
                            WeeklyReportCategory.fromName(row.getCategory()), members).equals(row.getTest().getScheduleKey()))) {
                        continue;
                    }
                    WeeklyReportExecution execution = new WeeklyReportExecution(row, members);
                    int runAt = Context.now();
                    if (execution.claim(runAt)) {
                        deliver(execution, config, runAt, roles.getOrDefault(row.getAccountId(), Collections.emptyList()));
                    }
                } catch (Exception e) {
                    failure("CLAIM_OR_RECORD_" + row.getId(), started, e);
                    WeeklyReportSlack.postJobFailed("CLAIM_OR_RECORD_" + row.getId(), e);
                }
            }
        } catch (Throwable e) {
            // An exception escaping scheduleAtFixedRate would permanently stop the task.
            failure(stage, started, e);
            WeeklyReportSlack.postJobFailed(stage, e);
        } finally {
            Context.resetContextThreadLocals();
        }
    }

    private static void failure(String stage, long start, Throwable e) {
        logger.errorAndAddToDb("[WeeklyReport] stage=" + stage + " elapsedMs="
                + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + " exception=" + e.getClass().getSimpleName());
    }

    /**
     * The next send time: the account's own day and hour if Akto set them on its schedule, else the product's in
     * common.configs, else the product's in code; in the account's timezone. At least MIN_SECONDS_BETWEEN_RUNS
     * after the last run, so moving the time to later in the week does not send the same week twice.
     */
    static int nextRunAt(WeeklyReportSchedule schedule, Account account, WeeklyReportConfig sendTimes, int now, int lastRunAt) {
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

    void deliver(WeeklyReportExecution execution, WeeklyReportConfig config, int now, List<RBAC> roles) {
        WeeklyReportSchedule row = execution.schedule;
        int accountId = row.getAccountId();
        WeeklyReportCategory category = WeeklyReportCategory.fromName(row.getCategory());
        WeeklyReportSlack.Run run = new WeeklyReportSlack.Run(category, accountId).testing(execution.test)
                .attempt(execution.attempts + 1, MAX_ATTEMPTS);
        Account account = null;
        String stage = "FETCH_ACCOUNT";
        long started = System.nanoTime();
        int sent = 0;
        String error = null;
        Status status = Status.SKIPPED;
        try {
            Context.accountId.set(accountId);
            account = AccountsDao.instance.findOne(Filters.eq(Constants.ID, accountId));
            if (account == null || account.isInactive() || !WeeklyReportPolicy.productAvailable(accountId, category)) {
                error = "Account or product unavailable";
            } else {
                Context.contextSource.set(category.getContextSource());
                ZoneId zone = WeeklyReportTimes.zoneOf(account.getTimezone());
                run.account(account.getName(), execution.test ? ZoneId.of(config.getTestTimezone()) : zone)
                        .week(WeeklyReportTimes.reportWeekStart(now, zone));
                stage = "CHECK_ENTITLEMENT";
                if (!category.isScheduledFor(accountId)) {
                    error = "Weekly report is not enabled for this account";
                } else {
                    stage = "FETCH_ADMINS";
                    List<User> admins = WeeklyReportSchedules.recipients(accountId, category, roles, execution.testers);
                    WeeklyReportEmail.Report report = new WeeklyReportEmail.Report(category, account.getName(),
                            run.weekStart(), InitializerListener.getDashboardBaseUrl() + category.getDashboardPath());
                    if (admins.isEmpty()) error = "No eligible admins";
                    for (User admin : admins) {
                        try {
                            stage = "CHECK_DELIVERY";
                            if (!stillAllowed(execution, admin, accountId, category)) {
                                error = "Delivery paused or access changed";
                                run.failed(admin.getLogin(), error);
                                continue;
                            }
                            stage = "RENDER_AND_SEND";
                            if (!sendTo(execution, report, admin, accountId)) {
                                error = "Delivery paused or access changed";
                                run.failed(admin.getLogin(), error);
                                continue;
                            }
                            sent++;
                            run.sent(admin.getLogin());
                        } catch (Exception e) {
                            error = stage + " " + WeeklyReportLog.failureReason(e);
                            run.failed(admin.getLogin(), error);
                            failure(stage + "_" + row.getId(), started, e);
                        }
                    }
                    if (!admins.isEmpty()) status = sent == admins.size() ? Status.SENT : sent > 0 ? Status.PARTIAL : Status.FAILED;
                }
            }
        } catch (Exception e) {
            error = stage + " " + WeeklyReportLog.failureReason(e);
            failure(stage + "_" + row.getId(), started, e);
            status = sent > 0 ? Status.PARTIAL : Status.FAILED;
        }
        // Never replay a partial send. A failure recording the result must not enter the send retry path.
        record(execution, config, account, run, status, error, sent, now);
    }

    boolean sendTo(WeeklyReportExecution execution, WeeklyReportEmail.Report report, User admin, int accountId) throws Exception {
        WeeklyReportCategory category = report.category;
        String token = ReportRenderToken.create(admin.getLogin(), accountId, category.name());
        String pdf = PDFDownloadService.renderReportPdf(reportUrl(category, report.weekStart), token, RENDER_TIMEOUT_SECONDS);
        if (!stillAllowed(execution, admin, accountId, category)) return false;
        Response response = SendgridEmail.getInstance().send(WeeklyReportEmail.build(report, admin, pdf));
        if (response == null || response.getStatusCode() / 100 != 2) {
            throw new WeeklyReportLog.Failure("Mail delivery rejected");
        }
        return true;
    }

    boolean stillAllowed(WeeklyReportExecution execution, User admin, int accountId, WeeklyReportCategory category) {
        WeeklyReportConfig current = WeeklyReportPolicy.load();
        if (!WeeklyReportPolicy.canSchedule(current, WeeklyReportCategory.isLocalDev(),
                System.getenv(WeeklyReportCategory.LOCAL_CRON_ENV)) || current.isWhitelistEnabled() != execution.test
                || !WeeklyReportPolicy.permits(current, admin) || !execution.renew(Context.now())) return false;
        if (execution.test && !WeeklyReportExecution.testKey(current, category, execution.testers)
                .equals(execution.schedule.getTest().getScheduleKey())) return false;
        User fresh = UsersDao.instance.getMCollection().withReadPreference(ReadPreference.primary())
                .find(Filters.eq("_id", admin.getId()))
                .projection(Projections.include(User.LOGIN, User.ACCOUNTS + "." + accountId)).first();
        if (!WeeklyReportPolicy.member(fresh, accountId) || !StringUtils.equals(admin.getLogin(), fresh.getLogin())) return false;
        if (!WeeklyReportPolicy.productAvailable(accountId, category) || !category.isScheduledFor(accountId)) return false;
        RbacCacheVersionDao.syncIfChanged(accountId);
        RBAC role = RBACDao.instance.getMCollection().withReadPreference(ReadPreference.primary())
                .find(Filters.and(Filters.eq(RBAC.USER_ID, admin.getId()), Filters.eq(RBAC.ACCOUNT_ID, accountId))).first();
        return role != null && !role.hasAccessExpired() && role.getRoleForScope(category.getContextSource()) == Role.ADMIN;
    }

    private void record(WeeklyReportExecution execution, WeeklyReportConfig config, Account account, WeeklyReportSlack.Run run,
                        Status status, String error, int sent, int now) {
        if (status == Status.FAILED && execution.attempts + 1 < MAX_ATTEMPTS) {
            int retryAt = Context.now() + WeeklyReportExecution.RETRY_SECONDS;
            if (execution.retry(retryAt, error)) WeeklyReportSlack.post(run, Outcome.RETRYING, error, retryAt);
            return;
        }
        WeeklyReportSchedule current = WeeklyReportScheduleDao.instance.findOne(Filters.eq("_id", execution.schedule.getId()));
        if (current == null) return;
        WeeklyReportCategory category = WeeklyReportCategory.fromName(current.getCategory());
        int next = execution.test ? WeeklyReportExecution.nextTest(config, category, now)
                : nextRunAt(current, account, config, now, now);
        if (execution.finish(now, next, status, error, sent)) {
            logger.infoAndAddToDb("[WeeklyReport] mode=" + (execution.test ? "TEST" : "SCHEDULED")
                    + " accountId=" + current.getAccountId() + " category=" + category + " status=" + status
                    + " recipients=" + sent + " nextRunAt=" + next);
            WeeklyReportSlack.post(run, Outcome.valueOf(status.name()), error, next);
        }
    }

    /** The report page puppeteer-replay prints for this product and week. */
    public static String reportUrl(WeeklyReportCategory category, LocalDate weekStart) {
        return StringUtils.defaultIfBlank(System.getenv(RENDER_URL_ENV), InitializerListener.getDashboardBaseUrl())
                + category.getReportPath() + "?category=" + category.name() + "&week=" + weekStart;
    }
}
