package com.akto.utils.crons;

import com.akto.dao.reports.WeeklyReportScheduleDao;
import com.akto.dto.Config.WeeklyReportConfig;
import com.akto.dto.User;
import com.akto.dto.reports.WeeklyReportSchedule;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportTimes;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import org.bson.conversions.Bson;

import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/** A delivery owns exactly one set of timestamps. Never claim a production run to perform a test. */
final class WeeklyReportExecution {
    static final int RETRY_SECONDS = 30 * 60;

    final WeeklyReportSchedule schedule;
    final boolean test;
    final List<User> testers;
    final int attempts;
    final int dueAt;
    private final String lease = UUID.randomUUID().toString();

    WeeklyReportExecution(WeeklyReportSchedule schedule, boolean test) {
        this(schedule, test ? List.of() : null);
    }

    WeeklyReportExecution(WeeklyReportSchedule schedule, List<User> testers) {
        this.schedule = schedule;
        this.test = testers != null;
        this.testers = testers;
        WeeklyReportSchedule.TestRun state = schedule.getTest();
        this.attempts = test ? (state == null ? 0 : state.getFailedAttempts()) : schedule.getFailedAttempts();
        this.dueAt = test ? (state == null ? 0 : state.getNextRunAt()) : schedule.getNextRunAt();
    }

    String field(String name) {
        return test ? "test." + name : name;
    }

    private Bson enabled() {
        return Filters.and(Filters.eq("_id", schedule.getId()), Filters.eq("enabled", true));
    }

    private Bson owned() {
        return Filters.and(enabled(), Filters.eq(field("claimId"), lease));
    }

    boolean claim(int now) {
        if (dueAt <= 0 || dueAt > now) return false;
        Bson due = Filters.and(enabled(), Filters.eq(field("nextRunAt"), dueAt));
        if (test) due = Filters.and(due, Filters.eq("test.scheduleKey", schedule.getTest().getScheduleKey()));
        return update(due,
                Updates.combine(Updates.set(field("claimId"), lease),
                        Updates.set(field("nextRunAt"), now + RETRY_SECONDS)));
    }

    boolean renew(int now) {
        return update(owned(), Updates.set(field("nextRunAt"), now + RETRY_SECONDS));
    }

    boolean retry(int retryAt, String error) {
        return update(owned(), Updates.combine(Updates.set(field("nextRunAt"), retryAt),
                Updates.set(field("failedAttempts"), attempts + 1), Updates.set(field("lastError"), error),
                Updates.unset(field("claimId"))));
    }

    Bson completion(int now, int next, WeeklyReportSchedule.Status status, String error, int sent) {
        return Updates.combine(Updates.set(field("nextRunAt"), next), Updates.set(field("lastRunAt"), now),
                Updates.set(field("lastStatus"), status.name()), Updates.set(field("lastError"), error),
                Updates.set(field("lastRecipientCount"), sent), Updates.set(field("failedAttempts"), 0),
                Updates.unset(field("claimId")));
    }

    boolean finish(int now, int next, WeeklyReportSchedule.Status status, String error, int sent) {
        return update(owned(), completion(now, next, status, error, sent));
    }

    private static boolean update(Bson filter, Bson changes) {
        // A renewal in the same second is a match even if MongoDB doesn't change the timestamp.
        return WeeklyReportScheduleDao.instance.getMCollection().updateOne(filter, changes).getMatchedCount() == 1;
    }

    static int testHour(WeeklyReportConfig config, WeeklyReportCategory category) {
        Integer hour = config.getTestHour() == null ? null : config.getTestHour().get(category.name());
        return hour == null ? category.defaultTestHour() : hour;
    }

    static int nextTest(WeeklyReportConfig config, WeeklyReportCategory category, int now) {
        int hour = testHour(config, category);
        if (hour < 0 || hour > 23) throw new IllegalArgumentException("Invalid testHour for " + category);
        return WeeklyReportTimes.nextRunAt(config.getTestDayOfWeek(), hour,
                ZoneId.of(config.getTestTimezone()), now);
    }

    static String testKey(WeeklyReportConfig config, WeeklyReportCategory category, List<User> testers) {
        // Sorting preserves manual overrides across changes in query order and keeps single-user keys unchanged.
        String ids = testers.stream().map(User::getId).distinct().sorted().map(String::valueOf).collect(Collectors.joining(","));
        return ids + "/" + config.getTestTimezone() + "/" + config.getTestDayOfWeek() + "/" + testHour(config, category);
    }
}
