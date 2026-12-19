package com.akto.utils.crons;

import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.Account;
import com.akto.dto.billing.Organization;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.AccountTask;
import com.mongodb.client.model.Filters;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Shared by dashboard jobs that opt into customer plan selection. */
public final class PlanAccountFilter {
    private static final List<String> ALLOWED_PLAN_TYPES = Collections.unmodifiableList(
        Arrays.asList("Enterprise", "Professional", "Trial", "TRIAL"));

    private static final LoggerMaker loggerMaker = new LoggerMaker(PlanAccountFilter.class, LogDb.DASHBOARD);
    public static final PlanAccountFilter INSTANCE = new PlanAccountFilter(
        OrganizationsDao.instance, AccountTask.instance, System.getenv("ENABLE_CUSTOMER_PLAN_FILTER"));

    private final OrganizationsDao organizations;
    private final AccountTask accountTask;
    private final boolean enabled;
    private volatile boolean loaded;
    private volatile Set<Integer> accountIds = Collections.emptySet();

    PlanAccountFilter(OrganizationsDao organizations, AccountTask accountTask, String enabled) {
        this.enabled = Boolean.parseBoolean(enabled);
        this.organizations = organizations;
        this.accountTask = accountTask;
    }

    /** Load each JVM's customer IDs before registering its jobs. No shared lock or database writes. */
    public void initialize(ScheduledExecutorService executor, Runnable startJobs) {
        if (enabled) {
            refresh(executor, startJobs);
        } else {
            startJobs.run();
        }
    }

    private void refresh(ScheduledExecutorService executor, Runnable startJobs) {
        try {
            Set<Integer> ids = organizations.findDistinctFields(Organization.ACCOUNTS, Integer.class,
                Filters.in(Organization.PLAN_TYPE, ALLOWED_PLAN_TYPES));
            accountIds = Collections.unmodifiableSet(new HashSet<>(ids));
        } catch (RuntimeException e) {
            accountIds = Collections.emptySet();
            loggerMaker.error("Customer plan lookup failed, retrying in one minute: {}", e.getClass().getSimpleName());
            executor.schedule(() -> refresh(executor, startJobs), 1, TimeUnit.MINUTES);
            return;
        }
        loaded = true;
        loggerMaker.info("Loaded {} customer account IDs from billing.organizations", accountIds.size());
        executor.schedule(() -> refresh(executor, null), 6, TimeUnit.HOURS);
        if (startJobs != null) {
            startJobs.run();
        }
    }

    public boolean isReady() {
        return !enabled || loaded;
    }

    public void executeTask(Consumer<Account> consumer, String taskName) {
        if (!enabled) {
            accountTask.executeTask(consumer, taskName);
            return;
        }
        Set<Integer> ids = accountIds;
        if (!ids.isEmpty()) {
            accountTask.executeTaskForAccountIds(ids, consumer, taskName);
        }
    }

    public void executeTaskSafely(Consumer<Account> consumer, String taskName) {
        try {
            executeTask(consumer, taskName);
        } catch (RuntimeException e) {
            // An exception escaping a periodic runnable would cancel every subsequent tick.
            loggerMaker.error("Account selection failed for {}, skipping tick: {}", taskName, e.getClass().getSimpleName());
        }
    }
}
