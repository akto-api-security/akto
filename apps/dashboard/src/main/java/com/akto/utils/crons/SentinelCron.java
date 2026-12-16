package com.akto.utils.crons;

import com.akto.log.LoggerMaker;
import com.akto.siem.SentinelAuditForwarder;
import com.akto.task.Cluster;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class SentinelCron {
    private static final LoggerMaker logger = new LoggerMaker(SentinelCron.class, LoggerMaker.LogDb.DASHBOARD);
    private static final String DIBS = "sentinel-forwarding";
    private static final int INTERVAL_SECONDS = 10 * 60;
    // Keep the lease across the scheduled delay, with time for the final batch to finish.
    private static final int LEASE_SECONDS = INTERVAL_SECONDS + 120;

    private SentinelCron() {}

    public static void schedule() {
        Executors.newSingleThreadScheduledExecutor().scheduleWithFixedDelay(SentinelCron::run, 0,
            INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    private static void run() {
        try {
            SentinelAuditForwarder.runOnce(SentinelCron::renewLease);
        } catch (RuntimeException e) {
            logger.errorAndAddToDb(e, "Sentinel forwarding cron failed");
        }
    }

    private static boolean renewLease() {
        return Cluster.callGlobalDibs(DIBS, LEASE_SECONDS, INTERVAL_SECONDS);
    }
}
