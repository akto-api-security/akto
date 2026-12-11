package com.akto.dao;

import com.akto.dao.context.Context;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class AsyncIndexEnsurerTest {

    /** Holds submitted work until the test runs it, so "did the caller wait?" has a plain answer. */
    private static final class ManualExecutor implements Executor {
        final Queue<Runnable> queue = new ArrayDeque<>();
        boolean reject = false;

        @Override
        public synchronized void execute(Runnable r) {
            if (reject) throw new RejectedExecutionException("full");
            queue.add(r);
        }

        synchronized int pending() { return queue.size(); }

        synchronized void runAll() {
            Runnable r;
            while ((r = queue.poll()) != null) r.run();
        }
    }

    private final ManualExecutor executor = new ManualExecutor();
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final AtomicInteger runs = new AtomicInteger();
    private final List<Integer> accountsSeen = Collections.synchronizedList(new ArrayList<>());
    private boolean failNext = false;

    private AsyncIndexEnsurer ensurer() {
        return new AsyncIndexEnsurer("test", () -> {
            runs.incrementAndGet();
            accountsSeen.add(Context.accountId.get());
            if (failNext) { failNext = false; throw new IllegalStateException("mongo down"); }
        }, executor, now::get);
    }

    @Test
    public void theCallerNeverRunsTheWorkItself() {
        AsyncIndexEnsurer e = ensurer();
        e.ensure(1);
        assertEquals(1, executor.pending());
        assertEquals("ensure must return before the indexes are built", 0, runs.get());
    }

    @Test
    public void onlyTheFirstCallQueuesWorkAndNothingIsQueuedOnceTheIndexesExist() {
        AsyncIndexEnsurer e = ensurer();
        e.ensure(1); e.ensure(1); e.ensure(1);
        assertEquals("while one is queued, others do not queue another", 1, executor.pending());
        executor.runAll();
        e.ensure(1); e.ensure(1);
        assertEquals(0, executor.pending());
        assertEquals(1, runs.get());
    }

    @Test
    public void eachAccountGetsItsOwnRunWithItsOwnContext() {
        AsyncIndexEnsurer e = ensurer();
        e.ensure(1); e.ensure(2);
        executor.runAll();
        assertEquals(2, runs.get());
        assertEquals(new ArrayList<>(java.util.Arrays.asList(1, 2)), new ArrayList<>(accountsSeen));
    }

    @Test
    public void theWorkerThreadDoesNotKeepTheAccountContextAfterwards() {
        AsyncIndexEnsurer e = ensurer();
        e.ensure(7);
        executor.runAll();                       // runs on this thread, like a pooled worker would
        assertNull(Context.accountId.get());
    }

    @Test
    public void aFailureNeverReachesTheCallerAndIsRetriedOnlyAfterTheBackoff() {
        AsyncIndexEnsurer e = ensurer();
        failNext = true;
        e.ensure(1);
        executor.runAll();                       // would throw here if the failure escaped
        assertEquals(1, runs.get());

        e.ensure(1);
        assertEquals("still backing off", 0, executor.pending());
        now.addAndGet(AsyncIndexEnsurer.RETRY_AFTER_MS - 1);
        e.ensure(1);
        assertEquals("one millisecond early", 0, executor.pending());

        now.addAndGet(1);
        e.ensure(1);
        assertEquals("backoff over: tried again", 1, executor.pending());
        executor.runAll();
        assertEquals(2, runs.get());

        e.ensure(1);
        assertEquals("succeeded this time: done for good", 0, executor.pending());
    }

    @Test
    public void aFullQueueNeverThrowsAndTheNextCallTriesAgainWithoutWaiting() {
        AsyncIndexEnsurer e = ensurer();
        executor.reject = true;
        e.ensure(1);                             // must not throw
        assertEquals(0, executor.pending());

        executor.reject = false;
        e.ensure(1);
        assertEquals("not stuck behind a backoff that never ran", 1, executor.pending());
    }

    @Test(timeout = 30_000)
    public void callsFromManyThreadsAtOnceQueueExactlyOneRun() throws Exception {
        AsyncIndexEnsurer e = ensurer();
        int threads = 16;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int i = 0; i < threads; i++) {
            new Thread(() -> {
                try { start.await(); } catch (InterruptedException ignored) { }
                e.ensure(1);
                done.countDown();
            }).start();
        }
        start.countDown();
        done.await();
        assertEquals(1, executor.pending());
    }
}
