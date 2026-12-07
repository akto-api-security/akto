package com.akto.usage;

import com.akto.DaoInit;
import com.akto.dao.context.Context;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.ConnectionString;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import org.junit.Test;

/*
 * Repro: the scheduled usage cron (InitializerListener.calcUsage) calls
 * fetchEndpointCountOnDashboard(API) then (DAST) after each account. That sets
 * Context.contextSource = DAST and Context.userId = -1 and never clears them, so the next
 * account measured on the same thread sees only DAST collections and ACTIVE_ENDPOINTS = 0.
 *
 * Needs a local Mongo with the customer dump restored into DB "1000000".
 */
public class UsageContextLeakReproTest {

    private static final int ACCOUNT_ID = 1000000;

    @Test
    public void repro() {
        DaoInit.init(new ConnectionString("mongodb://localhost:27017"), ReadPreference.primary(), WriteConcern.ACKNOWLEDGED);

        // 1. Thread left over from the previous account's mismatch check (= scheduled calcUsage)
        clearDeactivatedCache();
        Context.resetContextThreadLocals();
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.DAST);
        Context.userId.set(-1);
        System.out.println("after DAST check (scheduled cron) : " + UsageMetricCalculator.calculateActiveEndpoints());

        // 1b. Same leaked thread, then the fix: clear contextSource/userId before measuring
        clearDeactivatedCache();
        Context.resetContextThreadLocals();
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.DAST);
        Context.userId.set(-1);
        Context.contextSource.remove();
        Context.userId.remove();
        System.out.println("leaked thread + fix               : " + UsageMetricCalculator.calculateActiveEndpoints());

        // 2. Clean thread (= manual "refresh usage")
        clearDeactivatedCache();
        Context.resetContextThreadLocals();
        Context.accountId.set(ACCOUNT_ID);
        System.out.println("clean thread (manual refresh)     : " + UsageMetricCalculator.calculateActiveEndpoints());
    }

    // getDeactivated() caches per account for 2 minutes; clear it so one run doesn't leak into the other.
    private static void clearDeactivatedCache() {
        try {
            for (String name : new String[]{"lastDeactivatedFetchedMap", "deactivatedCollectionsMap"}) {
                java.lang.reflect.Field f = UsageMetricCalculator.class.getDeclaredField(name);
                f.setAccessible(true);
                ((java.util.Map<?, ?>) f.get(null)).clear();
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
