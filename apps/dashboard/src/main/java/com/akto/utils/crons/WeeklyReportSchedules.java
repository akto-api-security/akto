package com.akto.utils.crons;

import com.akto.dao.AccountsDao;
import com.akto.dao.RBACDao;
import com.akto.dao.RbacCacheVersionDao;
import com.akto.dao.UsersDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.dao.reports.WeeklyReportScheduleDao;
import com.akto.dto.Account;
import com.akto.dto.Config.WeeklyReportConfig;
import com.akto.dto.RBAC;
import com.akto.dto.User;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.dto.reports.WeeklyReportSchedule;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportPolicy;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static com.akto.utils.weekly_report.WeeklyReportCategory.WEEKLY_REPORT_FEATURE;

/** Discover accounts in batches. Whitelist runs only visit accounts of the configured testers. */
final class WeeklyReportSchedules {
    private static final int BATCH_SIZE = 250;
    private static final WeeklyReportScheduleDao schedules = WeeklyReportScheduleDao.instance;

    private WeeklyReportSchedules() {}

    static Map<Integer, List<User>> testers(WeeklyReportConfig config) {
        Set<String> logins = WeeklyReportPolicy.whitelistedLogins(config);
        if (logins.isEmpty()) return Collections.emptyMap();
        List<User> matches = UsersDao.instance.findAll(Filters.in(User.LOGIN, logins),
                Projections.include(User.LOGIN, User.NAME, User.ACCOUNTS));
        return groupTesters(matches);
    }

    static Map<Integer, List<User>> groupTesters(List<User> matches) {
        Map<String, User> unique = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (User user : matches) {
            if (StringUtils.isBlank(user.getLogin())) continue;
            String login = user.getLogin().toLowerCase(Locale.ROOT);
            if (unique.putIfAbsent(login, user) != null) ambiguous.add(login);
        }
        Map<Integer, List<User>> accounts = new HashMap<>();
        unique.keySet().removeAll(ambiguous);
        for (User user : unique.values()) {
            if (user.getAccounts() == null) continue;
            for (String key : user.getAccounts().keySet()) {
                try {
                    accounts.computeIfAbsent(Integer.parseInt(key), ignored -> new ArrayList<>()).add(user);
                } catch (NumberFormatException ignored) { /* Not an account id. */ }
            }
        }
        return accounts;
    }

    private static Map<Integer, Set<WeeklyReportCategory>> licensedAccounts() {
        Map<Integer, Set<WeeklyReportCategory>> result = new HashMap<>();
        for (Organization org : OrganizationsDao.instance.findAll(
                Filters.eq(Organization.FEATURE_WISE_ALLOWED + "." + WEEKLY_REPORT_FEATURE + ".isGranted", true),
                Projections.include(Organization.ACCOUNTS, Organization.FEATURE_WISE_ALLOWED))) {
            Map<String, FeatureAccess> grants = org.getFeatureWiseAllowed();
            if (grants == null || org.getAccounts() == null) continue;
            Set<WeeklyReportCategory> categories = EnumSet.noneOf(WeeklyReportCategory.class);
            for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
                if (category.hasProductGrant(grants)) categories.add(category);
            }
            for (Integer account : org.getAccounts()) result.put(account, categories);
        }
        return result;
    }

    static void reconcile(WeeklyReportConfig config, int now, Map<Integer, List<User>> testers, boolean enteringTest,
                          BiConsumer<String, Exception> failed) {
        boolean test = config.isWhitelistEnabled();
        boolean local = WeeklyReportCategory.isLocalDev();
        Map<Integer, Set<WeeklyReportCategory>> products = new HashMap<>();
        if (test) {
            for (Integer id : testers.keySet()) products.put(id, EnumSet.allOf(WeeklyReportCategory.class));
        } else if (local) {
            for (Account account : AccountsDao.instance.findAll(Filters.ne(Account.INACTIVE_STR, true), Projections.include("_id"))) {
                products.put(account.getId(), EnumSet.allOf(WeeklyReportCategory.class));
            }
        } else {
            products = licensedAccounts();
        }
        List<Integer> ids = new ArrayList<>(products.keySet());
        for (int i = 0; i < ids.size(); i += BATCH_SIZE) {
            List<Integer> batch = ids.subList(i, Math.min(ids.size(), i + BATCH_SIZE));
            Map<String, WeeklyReportSchedule> existing = new HashMap<>();
            List<String> keys = new ArrayList<>();
            for (int id : batch) {
                for (WeeklyReportCategory category : products.get(id)) {
                    keys.add(WeeklyReportSchedule.idFor(id, category.name()));
                }
            }
            for (WeeklyReportSchedule row : schedules.findAll(Filters.in("_id", keys))) existing.put(row.getId(), row);
            List<Account> accounts = AccountsDao.instance.findAll(
                    Filters.and(Filters.in("_id", batch), Filters.ne(Account.INACTIVE_STR, true)),
                    Projections.include("timezone"));
            for (Account account : accounts) {
                int id = account.getId();
                Context.accountId.set(id);
                List<User> members = test ? testers.get(id) : null;
                for (WeeklyReportCategory category : products.get(id)) {
                    String key = WeeklyReportSchedule.idFor(id, category.name());
                    WeeklyReportSchedule row = existing.get(key);
                    if ((row != null && !row.isEnabled()) || !WeeklyReportPolicy.productAvailable(id, category)) continue;
                    try {
                        Context.contextSource.set(category.getContextSource());
                        if (test && row != null && row.getTest() != null && row.getTest().getNextRunAt() > 0
                                && !enteringTest && WeeklyReportExecution.testKey(config, category, members)
                                        .equals(row.getTest().getScheduleKey())) {
                            // A due delivery will revalidate roles and licensing. Waiting rows need no per-product reads.
                            continue;
                        }
                        if (test) {
                            RbacCacheVersionDao.syncIfChanged(id);
                            if (members.stream().noneMatch(user -> isAdmin(user, id))
                                    || !category.isScheduledFor(id)) continue;
                        }
                        if (row == null) {
                            row = new WeeklyReportSchedule();
                            row.setId(key);
                            row.setAccountId(id);
                            row.setCategory(category.name());
                            List<Bson> insert = new ArrayList<>();
                            insert.add(Updates.setOnInsert("accountId", id));
                            insert.add(Updates.setOnInsert("category", category.name()));
                            insert.add(Updates.setOnInsert("enabled", true));
                            insert.add(Updates.setOnInsert("createdAt", now));
                            insert.add(Updates.setOnInsert("nextRunAt", WeeklyReportCron.nextRunAt(row, account, config, now, 0)));
                            schedules.getMCollection().updateOne(Filters.eq("_id", key),
                                    Updates.combine(insert), new UpdateOptions().upsert(true));
                            if (!test) continue;
                        }
                        if (test) syncTest(row, category, config, members, now, enteringTest);
                        else syncProduction(row, account, config, now);
                    } catch (Exception e) {
                        failed.accept("SYNC_" + key, e);
                    }
                }
            }
        }
    }

    private static Bson unchanged(WeeklyReportSchedule row, String field, int value) {
        return Filters.and(Filters.eq("_id", row.getId()), Filters.eq("enabled", true),
                value == 0 ? Filters.or(Filters.exists(field, false), Filters.eq(field, 0)) : Filters.eq(field, value));
    }

    private static void syncProduction(WeeklyReportSchedule row, Account account, WeeklyReportConfig config, int now) {
        int current = row.getNextRunAt();
        if (current > 0 && (current <= now + WeeklyReportExecution.RETRY_SECONDS || row.getFailedAttempts() > 0)) return;
        int next = WeeklyReportCron.nextRunAt(row, account, config, now, row.getLastRunAt());
        if (current != next) schedules.updateOneNoUpsert(unchanged(row, "nextRunAt", current), Updates.set("nextRunAt", next));
    }

    private static void syncTest(WeeklyReportSchedule row, WeeklyReportCategory category, WeeklyReportConfig config,
                                 List<User> members, int now, boolean enteringTest) {
        WeeklyReportSchedule.TestRun state = row.getTest();
        int current = state == null ? 0 : state.getNextRunAt();
        String key = WeeklyReportExecution.testKey(config, category, members);
        boolean changed = state != null && state.getScheduleKey() != null && !key.equals(state.getScheduleKey());
        // Preserve explicit overrides. On activation, discard overdue weekly slots from a disabled period.
        boolean stale = current > 0 && current < now - WeeklyReportCron.INTERVAL_MINUTES * 60 && enteringTest;
        if (!changed && !stale && current > 0 && state.getScheduleKey() != null) return;
        List<Bson> updates = new ArrayList<>();
        updates.add(Updates.set("test.scheduleKey", key));
        if (current == 0 || changed || stale) {
            updates.add(Updates.set("test.nextRunAt", WeeklyReportExecution.nextTest(config, category, now)));
            updates.add(Updates.set("test.failedAttempts", 0));
            updates.add(Updates.unset("test.claimId"));
        }
        Bson filter = unchanged(row, "test.nextRunAt", current);
        // A config edit must not take the lease away from a running delivery.
        if (current > now) filter = Filters.and(filter, Filters.exists("test.claimId", false));
        schedules.updateOneNoUpsert(filter, Updates.combine(updates));
    }

    static List<WeeklyReportSchedule> due(int now, Set<Integer> testAccounts) {
        if (testAccounts == null) {
            return schedules.findAll(Filters.and(Filters.eq("enabled", true), Filters.lte("nextRunAt", now)));
        }
        if (testAccounts.isEmpty()) return Collections.emptyList();
        List<String> ids = new ArrayList<>();
        for (int account : testAccounts) {
            for (WeeklyReportCategory category : WeeklyReportCategory.values()) ids.add(account + "_" + category.name());
        }
        return schedules.findAll(Filters.and(Filters.in("_id", ids), Filters.eq("enabled", true),
                Filters.lte("test.nextRunAt", now)));
    }

    /** One projected RBAC read per due batch. Resolve membership by indexed user ids, never users.accounts.<id>. */
    static Map<Integer, List<RBAC>> roles(List<WeeklyReportSchedule> due) {
        Set<Integer> ids = new HashSet<>();
        for (WeeklyReportSchedule row : due) ids.add(row.getAccountId());
        Map<Integer, List<RBAC>> result = new HashMap<>();
        if (ids.isEmpty()) return result;
        for (RBAC role : RBACDao.instance.findAll(Filters.in(RBAC.ACCOUNT_ID, ids),
                Projections.include("accountId", "userId", "role", "scopeRoleMapping", "accessExpiresAt"))) {
            result.computeIfAbsent(role.getAccountId(), ignored -> new ArrayList<>()).add(role);
        }
        return result;
    }

    private static boolean isAdmin(User user, int accountId) {
        return WeeklyReportPolicy.member(user, accountId)
                && RBACDao.getCurrentRoleForUser(user.getId(), accountId) == RBAC.Role.ADMIN;
    }

    static List<User> recipients(int accountId, WeeklyReportCategory category, List<RBAC> roles, List<User> testers) {
        RbacCacheVersionDao.syncIfChanged(accountId);
        if (testers != null) {
            return testers.stream().filter(user -> isAdmin(user, accountId)).toList();
        }
        Set<Integer> ids = adminIds(accountId, category, roles);
        if (ids.isEmpty()) return Collections.emptyList();
        List<User> members = UsersDao.instance.findAll(Filters.in("_id", ids),
                Projections.include(User.NAME, User.LOGIN, User.ACCOUNTS + "." + accountId));
        members.removeIf(user -> !WeeklyReportPolicy.member(user, accountId));
        return members;
    }

    static Set<Integer> adminIds(int accountId, WeeklyReportCategory category, List<RBAC> roles) {
        Set<Integer> ids = new HashSet<>();
        for (RBAC role : roles) {
            if (role.getAccountId() == accountId && !role.hasAccessExpired()
                    && role.getRoleForScope(category.getContextSource()) == RBAC.Role.ADMIN) ids.add(role.getUserId());
        }
        return ids;
    }
}
