package com.akto.utils.crons;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.Before;
import org.junit.Test;

import com.akto.MongoBasedTest;
import com.akto.dao.RBACDao;
import com.akto.dao.UsersDao;
import com.akto.dto.UserAccountEntry;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import java.util.Collections;
import com.akto.dao.context.Context;
import com.akto.dao.reports.WeeklyReportScheduleDao;
import com.akto.dto.Account;
import com.akto.dto.Config;
import com.akto.dto.RBAC;
import com.akto.dto.RBAC.Role;
import com.akto.dto.User;
import com.akto.dto.reports.WeeklyReportSchedule;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.BasicDBObject;

public class TestWeeklyReportCron extends MongoBasedTest {

    @Before
    public void setup() {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.AGENTIC);
        UsersDao.instance.deleteAll(new BasicDBObject());
        RBACDao.instance.deleteAll(new BasicDBObject());
        WeeklyReportScheduleDao.instance.deleteAll(new BasicDBObject());
    }

    private static final AtomicInteger nextUserId = new AtomicInteger(1);

    // A user with the given role in this account (fresh ids, so the role cache never answers for an old user)
    private static User userWithRole(Role role) {
        User user = new User("name", "user@example.com", new HashMap<>(), null);
        user.setId(nextUserId.getAndIncrement());
        user.setLogin("test-user-" + user.getId());
        user.setAccounts(Collections.singletonMap(String.valueOf(ACCOUNT_ID), new UserAccountEntry(ACCOUNT_ID)));
        UsersDao.instance.insertOne(user);
        RBACDao.instance.insertOne(new RBAC(user.getId(), role.name(), ACCOUNT_ID));
        return user;
    }

    private static List<Integer> ids(List<User> users) {
        return users.stream().map(User::getId).collect(Collectors.toList());
    }

    @Test
    public void onlyAdminsGetTheReport() {
        User admin = userWithRole(Role.ADMIN);
        User member = userWithRole(Role.MEMBER);
        User developer = userWithRole(Role.DEVELOPER);
        User guest = userWithRole(Role.GUEST);
        User secondAdmin = userWithRole(Role.ADMIN);
        List<User> admins = WeeklyReportSchedules.recipients(ACCOUNT_ID, WeeklyReportCategory.AGENTIC,
                RBACDao.instance.findAll(new BasicDBObject()), null);
        admins.sort(java.util.Comparator.comparingInt(User::getId));
        assertEquals(Arrays.asList(admin.getId(), secondAdmin.getId()), ids(admins));
    }

    @Test
    public void noAdminsMeansNoRecipients() {
        userWithRole(Role.MEMBER);
        assertTrue(WeeklyReportSchedules.recipients(ACCOUNT_ID, WeeklyReportCategory.AGENTIC,
                RBACDao.instance.findAll(new BasicDBObject()), null).isEmpty());
    }

    @Test
    public void onlyOneInstanceCanClaimAWeek() {
        WeeklyReportSchedule schedule = new WeeklyReportSchedule();
        schedule.setId(WeeklyReportSchedule.idFor(ACCOUNT_ID, "AGENTIC"));
        schedule.setEnabled(true);
        schedule.setNextRunAt(1000);
        WeeklyReportScheduleDao.instance.insertOne(schedule);

        // Both instances read the schedule before either claimed it
        assertTrue(new WeeklyReportExecution(schedule, false).claim(2000));
        assertFalse(new WeeklyReportExecution(schedule, false).claim(2000));
    }

    @Test
    public void aReportReachedLateInTheRunIsStillClaimedIntoTheFuture() {
        List<WeeklyReportSchedule> due = new ArrayList<>();
        for (int account = 1; account <= 2; account++) {
            WeeklyReportSchedule schedule = new WeeklyReportSchedule();
            schedule.setId(WeeklyReportSchedule.idFor(account, "AGENTIC"));
            schedule.setEnabled(true);
            schedule.setNextRunAt(1000);
            WeeklyReportScheduleDao.instance.insertOne(schedule);
            due.add(schedule);
        }
        // The first account takes 40 minutes, longer than a claim lasts
        int start = 10_000;
        AtomicInteger clock = new AtomicInteger(start);
        List<Integer> sentAt = new ArrayList<>();
        for (WeeklyReportSchedule row : due) {
            int runAt = clock.get();
            assertTrue(new WeeklyReportExecution(row, false).claim(runAt));
            sentAt.add(runAt);
            clock.addAndGet(40 * 60);
        }

        assertEquals(Arrays.asList(start, start + 40 * 60), sentAt);
        WeeklyReportSchedule second = WeeklyReportScheduleDao.instance.findOne(WeeklyReportSchedule.ID, due.get(1).getId());
        // Claimed from the time it was reached (not the run's start, which would give start + 30 min), so another
        // instance looking for due reports while it is being sent does not find it
        assertEquals(start + 40 * 60 + 30 * 60, second.getNextRunAt());
    }

    private static int epoch(int year, int month, int day, int hour, ZoneId zone) {
        return (int) ZonedDateTime.of(year, month, day, hour, 0, 0, 0, zone).toEpochSecond();
    }

    private static Account accountIn(String timezone) {
        Account account = new Account(ACCOUNT_ID, "Acme");
        account.setTimezone(timezone);
        return account;
    }

    @Test
    public void argusIsSentMondayAt8InTheAccountsTimezone() {
        WeeklyReportSchedule schedule = new WeeklyReportSchedule();
        schedule.setCategory("AGENTIC");
        ZoneId kolkata = ZoneId.of("Asia/Kolkata");
        // Wednesday Dec 2, 2026 -> Monday Dec 7, 08:00 IST
        assertEquals(epoch(2026, 12, 7, 8, kolkata),
                WeeklyReportCron.nextRunAt(schedule, accountIn("Asia/Kolkata"), new Config.WeeklyReportConfig(), epoch(2026, 12, 2, 10, kolkata), 0));
    }

    @Test
    public void atlasIsSentMondayAt9InTheAccountsTimezone() {
        WeeklyReportSchedule schedule = new WeeklyReportSchedule();
        schedule.setCategory("ENDPOINT");
        ZoneId kolkata = ZoneId.of("Asia/Kolkata");
        // Wednesday Dec 2, 2026 -> Monday Dec 7, 09:00 IST
        assertEquals(epoch(2026, 12, 7, 9, kolkata),
                WeeklyReportCron.nextRunAt(schedule, accountIn("Asia/Kolkata"), new Config.WeeklyReportConfig(), epoch(2026, 12, 2, 10, kolkata), 0));
    }

    @Test
    public void oneAccountsSendTimeWinsOverTheConfig() {
        WeeklyReportSchedule schedule = new WeeklyReportSchedule();
        schedule.setCategory("AGENTIC");
        schedule.setDayOfWeek(2);
        schedule.setHour(14);
        ZoneId utc = ZoneId.of("UTC");
        // Wednesday Dec 2, 2026 -> Tuesday Dec 8, 14:00 UTC (no timezone on the account)
        assertEquals(epoch(2026, 12, 8, 14, utc),
                WeeklyReportCron.nextRunAt(schedule, accountIn(null), sendTimes(3, 9), epoch(2026, 12, 2, 10, utc), 0));
    }

    private static Config.WeeklyReportConfig sendTimes(int dayOfWeek, int hour) {
        Config.WeeklyReportConfig config = new Config.WeeklyReportConfig();
        config.getDayOfWeek().put("AGENTIC", dayOfWeek);
        config.getHour().put("AGENTIC", hour);
        return config;
    }

    @Test
    public void theSendTimeInTheDbReplacesTheOneInCode() {
        WeeklyReportSchedule schedule = new WeeklyReportSchedule();
        schedule.setCategory("AGENTIC");
        ZoneId utc = ZoneId.of("UTC");
        // Config says Sunday 18:00: Wednesday Dec 2, 2026 -> Sunday Dec 6, 18:00 UTC
        assertEquals(epoch(2026, 12, 6, 18, utc),
                WeeklyReportCron.nextRunAt(schedule, accountIn(null), sendTimes(7, 18), epoch(2026, 12, 2, 10, utc), 0));
    }

    @Test
    public void anInvalidTimeInTheDbIsIgnored() {
        WeeklyReportSchedule schedule = new WeeklyReportSchedule();
        schedule.setCategory("AGENTIC");
        ZoneId utc = ZoneId.of("UTC");
        // Day 9 and hour 25 do not exist: Monday 8:00 from code
        assertEquals(epoch(2026, 12, 7, 8, utc),
                WeeklyReportCron.nextRunAt(schedule, accountIn(null), sendTimes(9, 25), epoch(2026, 12, 2, 10, utc), 0));
    }

    @Test
    public void movingTheTimeLaterInTheWeekDoesNotSendTheSameWeekTwice() {
        WeeklyReportSchedule schedule = new WeeklyReportSchedule();
        schedule.setCategory("AGENTIC");
        ZoneId utc = ZoneId.of("UTC");
        // Sent Monday Nov 30 08:00, then the time moves to Tuesday: the next one is Tuesday Dec 8, not Dec 1
        int sentMonday = epoch(2026, 11, 30, 8, utc);
        assertEquals(epoch(2026, 12, 8, 8, utc),
                WeeklyReportCron.nextRunAt(schedule, accountIn(null), sendTimes(2, 8), sentMonday + 3600, sentMonday));
    }
}
