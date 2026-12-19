package com.akto.utils.crons;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.bson.conversions.Bson;

import com.akto.billing.UsageMetricUtils;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.dto.billing.Organization;
import com.akto.dto.billing.Tokens;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.task.Cluster;
import com.akto.util.AccountTask;
import com.akto.util.DashboardMode;
import com.akto.util.UsageUtils;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Updates;

import static com.akto.task.Cluster.callDibs;

public class TokenGeneratorCron {

    private static final LoggerMaker loggerMaker = new LoggerMaker(TokenGeneratorCron.class, LogDb.DASHBOARD);
    private static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

    public void tokenGeneratorScheduler() {
        scheduler.scheduleAtFixedRate(() -> {
            try {
                if (!DashboardMode.isOnPremDeployment() && !DashboardMode.isSaasDeployment()) {
                    loggerMaker.info("Skipping token refresh for this deployment");
                    return;
                }
                runSweep(OrganizationsDao.instance, AccountTask.instance);
            } catch (RuntimeException e) {
                loggerMaker.error("Token refresh sweep failed", e);
            }
        }, 0, 4, TimeUnit.HOURS);
    }

    void runSweep(OrganizationsDao organizations, AccountTask tasks) {
        // Read current memberships once per sweep. Tokens are needed by tests on every plan.
        Map<Integer, String> orgIds = new HashMap<>();
        for (Organization org : organizations.findAll(Filters.empty(),
                Projections.include(Organization.ID, Organization.ACCOUNTS))) {
            if (org.getAccounts() == null || org.getId() == null) continue;
            for (Integer id : org.getAccounts()) {
                if (id == null) continue;
                // Preserve the original DAO selection for ambiguous memberships.
                if (orgIds.containsKey(id)) {
                    orgIds.put(id, null);
                } else {
                    orgIds.put(id, org.getId());
                }
            }
        }
        if (orgIds.isEmpty()) return;
        tasks.executeTaskForAccountIds(orgIds.keySet(), account -> {
            if (!callDibs(Cluster.TOKEN_GENERATOR_CRON, 600, 60)) {
                loggerMaker.info("Skipping token refresh for account {}, lock not acquired", account.getId());
                return;
            }
            int accountId = account.getId();
            String orgId = orgIds.get(accountId);
            if (orgId == null) {
                Organization org = organizations.findOneByAccountId(accountId);
                if (org == null) return;
                orgId = org.getId();
            }
            refreshToken(orgId, accountId);
        }, "token-generator-cron");
    }

    static void refreshToken(String orgId, int accountId) {
        BasicDBObject reqBody = new BasicDBObject(Tokens.ORG_ID, orgId).append(Tokens.ACCOUNT_ID, accountId);
        BasicDBObject resp = UsageMetricUtils.fetchFromBillingService("saveToken", reqBody);
        if (resp == null || !(resp.get("tokens") instanceof BasicDBObject)) {
            loggerMaker.info("Skipping token refresh for account {}, billing request failed", accountId);
            return;
        }
        BasicDBObject respToken = (BasicDBObject) resp.get("tokens");
        if (respToken.get(Tokens.UPDATED_AT) == null || respToken.get(Tokens.TOKEN) == null) {
            loggerMaker.info("Skipping token refresh for account {}, incomplete billing response", accountId);
            return;
        }
        Bson filters = Filters.and(Filters.eq(Tokens.ACCOUNT_ID, accountId), Filters.eq(Tokens.ORG_ID, orgId));
        Bson updates = Updates.combine(
                Updates.setOnInsert(Tokens.CREATED_AT, Context.now()),
                Updates.setOnInsert(Tokens.ORG_ID, orgId),
                Updates.setOnInsert(Tokens.ACCOUNT_ID, accountId),
                Updates.set(Tokens.UPDATED_AT, respToken.getInt(Tokens.UPDATED_AT)));
        UsageUtils.saveToken(orgId, accountId, updates, filters, respToken.getString(Tokens.TOKEN));
    }
}
