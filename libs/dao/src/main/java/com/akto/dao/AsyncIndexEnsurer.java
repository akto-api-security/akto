package com.akto.dao;

import com.akto.dao.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Creates a collection's indexes for one account the first time the account needs them, without ever
 * making the caller wait for Mongo. For indexes that must exist in deployments where
 * {@code DaoInit.createIndices()} does not run for every account.
 *
 * {@link #ensure} returns at once. The first call for an account hands the work to one shared, bounded
 * background thread; later calls are a map lookup. A failure is logged with the account id and tried
 * again no sooner than {@link #RETRY_AFTER_MS} later, so a broken database is not hammered by every tick.
 * The task must be idempotent (createIndexIfAbsent is), because two pods can both run it.
 *
 * The state map holds one small entry per account that used the feature: bounded by tenants, not by traffic.
 */
public final class AsyncIndexEnsurer {

    private static final Logger logger = LoggerFactory.getLogger(AsyncIndexEnsurer.class);

    static final long RETRY_AFTER_MS = TimeUnit.MINUTES.toMillis(5);
    static final int QUEUE_CAPACITY = 64;
    private static final long DONE = Long.MAX_VALUE;

    /** One thread for all index work: it is rare, and it must not compete with request or cron threads. */
    private static final Executor SHARED = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new LinkedBlockingQueue<>(QUEUE_CAPACITY), r -> {
            Thread t = new Thread(r, "async-index-ensurer");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.AbortPolicy());

    private final String name;
    private final Runnable createIndices;
    private final Executor executor;
    private final LongSupplier clock;
    /** accountId -> earliest time another attempt may start; DONE once the indexes exist. */
    private final Map<Integer, Long> nextAttemptMs = new ConcurrentHashMap<>();

    /** @param createIndices runs on the background thread with the account's context already set */
    public AsyncIndexEnsurer(String name, Runnable createIndices) {
        this(name, createIndices, SHARED, System::currentTimeMillis);
    }

    AsyncIndexEnsurer(String name, Runnable createIndices, Executor executor, LongSupplier clock) {
        this.name = name;
        this.createIndices = createIndices;
        this.executor = executor;
        this.clock = clock;
    }

    /** Never blocks and never throws; a no-op once the account's indexes are known to exist. */
    public void ensure(int accountId) {
        long now = clock.getAsLong();
        boolean[] claimed = {false};
        // No I/O inside compute: it only decides who may start an attempt. While one is in flight (or
        // backing off) the entry holds a future time, so a second caller does not start another.
        nextAttemptMs.compute(accountId, (id, next) -> {
            if (next != null && next > now) return next;
            claimed[0] = true;
            return now + RETRY_AFTER_MS;
        });
        if (!claimed[0]) return;

        try {
            executor.execute(() -> run(accountId));
        } catch (RejectedExecutionException e) {
            // Queue full: forget the claim so the next call tries again instead of waiting out the backoff.
            nextAttemptMs.remove(accountId);
            logger.warn("{}: index creation not queued for account {}: queue full", name, accountId);
        }
    }

    private void run(int accountId) {
        long started = clock.getAsLong();
        Context.accountId.set(accountId);
        try {
            logger.info("{}: creating indexes for account {}", name, accountId);
            createIndices.run();
            nextAttemptMs.put(accountId, DONE);
            logger.info("{}: indexes ready for account {} durationMs={}", name, accountId, clock.getAsLong() - started);
        } catch (Throwable t) {
            // The claim already holds now + RETRY_AFTER_MS, so the next attempt waits that long.
            logger.error("{}: index creation failed for account {} durationMs={} (retry in {} min): {}",
                name, accountId, clock.getAsLong() - started, TimeUnit.MILLISECONDS.toMinutes(RETRY_AFTER_MS), t.toString());
        } finally {
            Context.accountId.remove();
        }
    }
}
