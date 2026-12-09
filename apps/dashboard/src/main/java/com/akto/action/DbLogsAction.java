package com.akto.action;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dto.Log;
import com.akto.dto.RBAC.Role;
import com.akto.dto.User;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;

import lombok.Getter;
import lombok.Setter;

public class DbLogsAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(DbLogsAction.class, LogDb.DASHBOARD);;

    /**
     * Log groups of modules that can be self-hosted in the customer environment
     * (see ModuleInfo.ModuleType). Everything else (DASHBOARD, BILLING, ANALYSER, ...) is internal.
     */
    private static final Set<LogDb> CUSTOMER_VISIBLE_LOG_DBS = Collections.unmodifiableSet(EnumSet.of(
        LogDb.RUNTIME, LogDb.TESTING, LogDb.THREAT_DETECTION,
        LogDb.AGENTIC_TESTING, LogDb.SMART_TESTING,
        LogDb.MINI_TESTING_ORCHESTRATOR, LogDb.DAST, LogDb.PUPPETEER
    ));

    /** Log groups customers may see only on specific accounts, on top of CUSTOMER_VISIBLE_LOG_DBS. */
    private static final Map<LogDb, Set<Integer>> ACCOUNT_RESTRICTED_LOG_DBS;
    static {
        Set<Integer> dataIngestionAndGuardrailsAccounts = Collections.singleton(1789954857);
        Map<LogDb, Set<Integer>> restricted = new EnumMap<>(LogDb.class);
        restricted.put(LogDb.DATA_INGESTION, dataIngestionAndGuardrailsAccounts);
        restricted.put(LogDb.GUARDRAILS_SERVICE, dataIngestionAndGuardrailsAccounts);
        ACCOUNT_RESTRICTED_LOG_DBS = Collections.unmodifiableMap(restricted);
    }

    private static final String INTERNAL_EMAIL_DOMAIN = "@akto.io";

    /** Longest log range served per call, so one request cannot scan a huge range of the shared logs collections. */
    private static final int MAX_LOG_RANGE_SECONDS = 15 * 60;

    private List<LogDb> allowedLogGroups;
    private List<Log> logs;
    private int startTime;

    public int getStartTime() {
        return startTime;
    }

    public void setStartTime(int startTime) {
        this.startTime = startTime;
    }
    private int endTime;
    public int getEndTime() {
        return endTime;
    }

    public void setEndTime(int endTime) {
        this.endTime = endTime;
    }
    private LogDb logDb;
    public LogDb getLogDb() {
        return logDb;
    }

    public void setLogDb(LogDb logDb) {
        this.logDb = logDb;
    }

    /** Optional. Omit or empty = no {@code key} filter. Otherwise subset of {@link com.akto.log.LoggerMaker#STORED_LOG_KEYS}. */
    @Getter
    @Setter
    private List<String> logKeys;

    /** Testing run result summary id whose scoped TESTING logs should be fetched. */
    @Getter
    @Setter
    private String testingRunResultSummaryId;

    private boolean isInternalUser() {
        User user = getSUser();
        return user != null && user.getLogin() != null
            && user.getLogin().toLowerCase().endsWith(INTERNAL_EMAIL_DOMAIN);
    }

    /**
     * Customers need the ADMIN role for logs. The interceptor skips role checks on non-metered dashboards and only
     * checks LOGS READ elsewhere, so the role is checked here, which makes the page admin-only on every deployment.
     */
    private boolean isAdmin() {
        Integer accountId = Context.accountId.get();
        User user = getSUser();
        return accountId != null && user != null
            && RBACDao.getCurrentRoleForUser(user.getId(), accountId) == Role.ADMIN;
    }

    private List<LogDb> computeAllowedLogGroups() {
        boolean internal = isInternalUser();
        // Akto users see logs irrespective of their role; everyone else must be an admin
        if (!internal && !isAdmin()) {
            return Collections.emptyList();
        }
        return Arrays.stream(LogDb.values())
            .filter(db -> internal || isCustomerVisible(db, Context.accountId.get()))
            .collect(Collectors.toList());
    }

    private static boolean isCustomerVisible(LogDb db, Integer accountId) {
        Set<Integer> restrictedToAccounts = ACCOUNT_RESTRICTED_LOG_DBS.get(db);
        if (restrictedToAccounts != null) {
            return accountId != null && restrictedToAccounts.contains(accountId);
        }
        return CUSTOMER_VISIBLE_LOG_DBS.contains(db);
    }

    public String fetchAllowedLogGroups() {
        allowedLogGroups = computeAllowedLogGroups();
        return SUCCESS.toUpperCase();
    }

    public String fetchLogsFromDb() {
        if(logDb==null){
            addActionError("Invalid log collection");
            return ERROR.toUpperCase();
        }
        if (!computeAllowedLogGroups().contains(logDb)) {
            addActionError("You do not have access to these logs");
            return "FORBIDDEN";
        }
        // keep the most recent part of the requested range
        int clampedStartTime = Math.max(startTime, endTime - MAX_LOG_RANGE_SECONDS);
        try {
            logs = loggerMaker.fetchLogRecords(clampedStartTime, endTime, logDb, logKeys);
        } catch (Exception e) {
            // e.g. logs Mongo (LOG_MONGO_CONN) unreachable; message not echoed (may contain connection details)
            addActionError("Error fetching logs");
            return ERROR.toUpperCase();
        }

        return SUCCESS.toUpperCase();
    }

    public String fetchTestRunLogs() {
        if (testingRunResultSummaryId == null || testingRunResultSummaryId.isEmpty()) {
            addActionError("Invalid testing run result summary id");
            return ERROR.toUpperCase();
        }
        try {
            logs = loggerMaker.fetchTestingLogRecordsByActivity(Log.ActivityType.TESTING_RUN_RESULT_SUMMARY_ACTIVITY, testingRunResultSummaryId, logKeys);
        } catch (Exception e) {
            addActionError("Error fetching logs");
            return ERROR.toUpperCase();
        }

        return SUCCESS.toUpperCase();
    }
    public List<LogDb> getAllowedLogGroups() {
        return allowedLogGroups;
    }
    public List<Log> getLogs() {
        return logs;
    }
    public void setLogs(List<Log> logs) {
        this.logs = logs;
    }
}
