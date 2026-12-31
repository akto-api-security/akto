package com.akto.account_job_executor.executor.executors.datadog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.akto.datadog.DatadogLlmObsClient;
import com.akto.jobs.exception.RetryableJobException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class DatadogSpanImportTest {

    private static final long NOW = 1_800_000_000_000L;
    private static final long AVAILABLE = NOW - DatadogSpanImport.LAG_MS;

    private final List<Long> savedCursors = new ArrayList<>();
    private final List<List<String>> savedDone = new ArrayList<>();
    private final DatadogSpanImport.ProgressSaver progress = (cursor, done) -> {
        savedCursors.add(cursor);
        savedDone.add(done);
    };
    private final List<Map<String, Object>> published = new ArrayList<>();
    private final List<String> mlAppsSeen = new ArrayList<>();

    private Map<String, Object> config(Long cursor) {
        Map<String, Object> config = new HashMap<>();
        config.put("DATADOG_SITE", "datadoghq.com");
        config.put("DATADOG_PARALLELISM", "1");
        if (cursor != null) config.put("DATADOG_CURSOR_MS", Long.toString(cursor));
        return config;
    }

    /** Cursors saved because a whole window finished (checkpoints inside a window carry trace ids). */
    private List<Long> windowEnds() {
        List<Long> ends = new ArrayList<>();
        for (int i = 0; i < savedCursors.size(); i++) {
            if (savedDone.get(i).isEmpty()) ends.add(savedCursors.get(i));
        }
        return ends;
    }

    /** Discovery returns the given roots; a trace search returns just that trace's root. */
    private static DatadogSpanImport.SpanSource roots(String... idAtMs) {
        return (from, to, m, id, c, l) -> {
            List<JsonNode> out = new ArrayList<>();
            for (String entry : idAtMs) {
                String[] parts = entry.split("@");
                long start = Long.parseLong(parts[1]);
                if (id == null && start >= from && start < to || parts[0].equals(id)) {
                    out.add(span(parts[0], "root", "undefined", start));
                }
            }
            return new DatadogLlmObsClient.Page(out, null, 0);
        };
    }

    private static String traceIdOf(Map<String, Object> record) {
        String payload = (String) record.get("responsePayload");
        int at = payload.indexOf("\"sourceTraceId\":\"") + 17;
        return payload.substring(at, payload.indexOf('"', at));
    }

    private DatadogSpanImport importer(Long cursor, DatadogSpanImport.SpanSource source, DatadogSpanImport.TracePublisher publisher) {
        return new DatadogSpanImport(7, "job1", config(cursor), source, publisher, progress, () -> NOW, () -> { });
    }

    private DatadogSpanImport.TracePublisher recording() {
        return record -> published.add(record);
    }

    private static DatadogLlmObsClient.Page page(String next, JsonNode... spans) {
        return new DatadogLlmObsClient.Page(Arrays.asList(spans), next, 0);
    }

    private static JsonNode span(String trace, String id, String parent, long startMs) {
        return DatadogTraceRecordTest.span(trace, id, parent, startMs, id);
    }

    /** Discovery (no trace id) returns the root; a trace search returns the root and its child. */
    private DatadogSpanImport.SpanSource oneTrace(long rootStart) {
        return (from, to, mlApp, traceId, cursor, limit) -> {
            mlAppsSeen.add(mlApp);
            JsonNode root = span("t1", "root", "undefined", rootStart);
            if (traceId == null) return page(null, root, span("t1", "kid", "root", rootStart + 5));
            return page(null, root, span("t1", "kid", "root", rootStart + 5), span("other", "x", "undefined", rootStart));
        };
    }

    @Test
    public void publishesTheTraceAndMovesTheCursorToTheWindowEnd() throws Exception {
        long cursor = AVAILABLE - 60_000;
        importer(cursor, oneTrace(cursor + 1_000), recording()).run();

        assertEquals(1, published.size());
        assertEquals(Arrays.asList(cursor + 1_000, AVAILABLE), savedCursors);
        assertEquals(Collections.singletonList("t1"), savedDone.get(0));
        // the other trace's span returned by the (mis-filtering) server must not leak into this trace
        assertTrue(!((String) published.get(0).get("responsePayload")).contains("\"id\":\"x\""));
    }

    @Test
    public void firstRunSeedsTheCursorAndImportsNothing() throws Exception {
        importer(null, (f, t, m, id, c, l) -> { throw new AssertionError("no backfill: nothing may be read"); }, recording()).run();
        assertEquals(Collections.singletonList(AVAILABLE), savedCursors);
        assertTrue(published.isEmpty());
    }

    @Test
    public void doesNotReadWindowsNewerThanTheLag() throws Exception {
        importer(AVAILABLE, (f, t, m, id, c, l) -> { throw new AssertionError("window is too fresh"); }, recording()).run();
        assertTrue(savedCursors.isEmpty());
    }

    @Test
    public void rootOutsideTheWindowIsLeftForTheNextWindow() throws Exception {
        long cursor = AVAILABLE - 60_000;
        importer(cursor, oneTrace(AVAILABLE + 1), recording()).run();
        assertTrue(published.isEmpty());
        assertEquals(Collections.singletonList(AVAILABLE), savedCursors);
    }

    @Test
    public void spansWithoutARootAreNotPublished() throws Exception {
        long cursor = AVAILABLE - 60_000;
        importer(cursor, (f, t, m, id, c, l) -> page(null, span("t1", "kid", "root", cursor + 5)), recording()).run();
        assertTrue(published.isEmpty());
    }

    @Test
    public void passesTheMlAppFilterToEverySearch() throws Exception {
        long cursor = AVAILABLE - 60_000;
        Map<String, Object> config = config(cursor);
        config.put("DATADOG_ML_APP", "support-copilot");
        new DatadogSpanImport(7, "job1", config, oneTrace(cursor + 1), recording(), progress, () -> NOW, () -> { }).run();
        assertTrue(!mlAppsSeen.isEmpty());
        for (String seen : mlAppsSeen) assertEquals("support-copilot", seen);
    }

    @Test
    public void retryableErrorKeepsTheCursorWhereItWas() throws Exception {
        long cursor = AVAILABLE - 60_000;
        try {
            importer(cursor, oneTrace(cursor + 1), record -> { throw new RetryableJobException("429"); }).run();
            fail("a retryable error must reach the job executor");
        } catch (RetryableJobException expected) {
            assertTrue(savedCursors.isEmpty());
        }
    }

    @Test
    public void rejectedTraceIsCountedAndSurfacedButDoesNotBlockTheCursor() throws Exception {
        long cursor = AVAILABLE - 60_000;
        try {
            importer(cursor, oneTrace(cursor + 1), record -> { throw new DatadogSpanImport.PublishRejectedException("HTTP 422"); }).run();
            fail("a failed trace must make the run fail visibly");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("1 Datadog traces"));
            assertEquals(Collections.singletonList(AVAILABLE), savedCursors);
        }
    }

    @Test
    public void datadogAuthFailureFailsTheJobWithoutAdvancing() throws Exception {
        long cursor = AVAILABLE - 60_000;
        try {
            importer(cursor, (f, t, m, id, c, l) -> { throw new IOException("Datadog rejected the API key or application key (HTTP 403)"); },
                    recording()).run();
            fail("bad credentials must fail the job");
        } catch (IOException expected) {
            assertTrue(savedCursors.isEmpty());
        }
    }

    @Test
    public void shrinksTheWindowWhenItHoldsTooManyPages() throws Exception {
        long cursor = AVAILABLE - DatadogSpanImport.WINDOW_MS;
        List<Long> widths = new ArrayList<>();
        DatadogSpanImport.SpanSource source = (from, to, m, id, c, l) -> {
            widths.add(to - from);
            // Pretend every window wider than 2 minutes has endless pages.
            return page(to - from > 120_000 ? "more" : null);
        };
        importer(cursor, source, recording()).run();
        assertTrue(savedCursors.get(0) < AVAILABLE);
        assertTrue(savedCursors.get(0) > cursor);
        assertTrue(widths.size() > DatadogSpanImport.MAX_DISCOVERY_PAGES);
    }

    @Test
    public void tooManyTracesShrinksTheWindow() throws Exception {
        long cursor = AVAILABLE - DatadogSpanImport.WINDOW_MS;
        DatadogSpanImport.SpanSource source = (from, to, m, id, c, l) -> {
            if (id != null) return page(null, span(id, "root", "undefined", from + DatadogSpanImport.TRACE_LOOKBACK_MS + 1));
            List<JsonNode> roots = new ArrayList<>();
            int count = to - from > 150_000 ? DatadogSpanImport.MAX_TRACES_PER_WINDOW + 1 : 3;
            for (int i = 0; i < count; i++) roots.add(span("t" + i, "root", "undefined", from + 1 + i));
            return new DatadogLlmObsClient.Page(roots, null, 0);
        };
        importer(cursor, source, recording()).run();
        assertTrue(windowEnds().get(0) < AVAILABLE);
        // the first window shrank, so the rest was imported as further windows of 3 traces each
        assertTrue(windowEnds().size() >= 2);
        assertEquals(3 * windowEnds().size(), published.size());
    }

    @Test
    public void oversizedTraceIsCountedAsFailedNotDropped() throws Exception {
        long cursor = AVAILABLE - 60_000;
        DatadogSpanImport.SpanSource source = (from, to, m, id, c, l) -> {
            if (id == null) return page(null, span("t1", "root", "undefined", cursor + 1));
            return page("more", span("t1", "root", "undefined", cursor + 1));
        };
        try {
            importer(cursor, source, recording()).run();
            fail("a trace that cannot be fetched whole must be reported");
        } catch (IOException expected) {
            assertTrue(published.isEmpty());
        }
    }

    @Test
    public void missingConfigurationFailsFast() {
        try {
            new DatadogSpanImport(7, "job1", new HashMap<String, Object>(), null, null, progress, () -> NOW, () -> { });
            fail("site is required");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("DATADOG_SITE"));
        }
    }

    @Test
    public void aRunThatDiesMidWindowResumesAfterTheLastPublishedTrace() throws Exception {
        long cursor = AVAILABLE - 60_000;
        int[] sent = {0};
        try {
            importer(cursor, roots("a@" + (cursor + 1), "b@" + (cursor + 2), "c@" + (cursor + 3)), record -> {
                if (++sent[0] == 3) throw new RetryableJobException("503");
                published.add(record);
            }).run();
            fail("the retryable error must reach the job executor");
        } catch (RetryableJobException expected) {
            assertEquals(2, published.size());
            assertEquals(Arrays.asList(cursor + 1, cursor + 2), savedCursors);
        }

        // next run starts from what the last checkpoint stored
        Map<String, Object> resumed = config(savedCursors.get(1));
        resumed.put("DATADOG_DONE_TRACE_IDS", String.join(",", savedDone.get(1)));
        published.clear();
        new DatadogSpanImport(7, "job1", resumed, roots("a@" + (cursor + 1), "b@" + (cursor + 2), "c@" + (cursor + 3)),
                recording(), progress, () -> NOW, () -> { }).run();
        assertEquals(1, published.size());
        assertEquals("c", traceIdOf(published.get(0)));
    }

    @Test
    public void tracesSharingTheCheckpointMillisecondAreNotSentAgain() throws Exception {
        long cursor = AVAILABLE - 60_000;
        Map<String, Object> resumed = config(cursor + 5);
        resumed.put("DATADOG_DONE_TRACE_IDS", "a");
        new DatadogSpanImport(7, "job1", resumed, roots("a@" + (cursor + 5), "b@" + (cursor + 5)),
                recording(), progress, () -> NOW, () -> { }).run();
        assertEquals(1, published.size());
        assertEquals("b", traceIdOf(published.get(0)));
        assertEquals(Arrays.asList("a", "b"), savedDone.get(0));
    }

    @Test
    public void checkpointingStopsAtAFailedTraceSoItIsRetriedAndCountedAgain() throws Exception {
        long cursor = AVAILABLE - 60_000;
        try {
            importer(cursor, roots("a@" + (cursor + 1), "b@" + (cursor + 2), "c@" + (cursor + 3)), record -> {
                if ("b".equals(traceIdOf(record))) throw new DatadogSpanImport.PublishRejectedException("HTTP 422");
                published.add(record);
            }).run();
            fail("the failed trace must make the run fail");
        } catch (IOException expected) {
            assertEquals(2, published.size());
            // only "a" was checkpointed; saving after "c" would have skipped "b" on the next run
            assertEquals(Arrays.asList(cursor + 1, AVAILABLE), savedCursors);
        }
    }

    private DatadogSpanImport parallelImporter(long cursor, int parallelism, DatadogSpanImport.SpanSource source,
                                               DatadogSpanImport.TracePublisher publisher) {
        Map<String, Object> config = config(cursor);
        config.put("DATADOG_PARALLELISM", Integer.toString(parallelism));
        return new DatadogSpanImport(7, "job1", config, source, publisher, progress, () -> NOW, () -> { });
    }

    private static String[] eight(long cursor) {
        String[] roots = new String[8];
        for (int i = 0; i < roots.length; i++) roots[i] = "t" + i + "@" + (cursor + 1 + i);
        return roots;
    }

    @Test
    public void tracesOfAWindowArePublishedConcurrentlyButCheckpointedInOrder() throws Exception {
        long cursor = AVAILABLE - 60_000;
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        parallelImporter(cursor, 4, roots(eight(cursor)), record -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            try { Thread.sleep(60); } catch (InterruptedException e) { throw new IOException(e); } finally { running.decrementAndGet(); }
            synchronized (published) { published.add(record); }
        }).run();

        assertTrue("traces must overlap", maxRunning.get() >= 2);
        assertTrue("never more than the configured pool", maxRunning.get() <= 4);
        assertEquals(8, published.size());
        List<Long> expected = new ArrayList<>();
        for (int i = 1; i <= 8; i++) expected.add(cursor + i);
        expected.add(AVAILABLE);
        assertEquals(expected, savedCursors);
    }

    @Test
    public void parallelismOfOneNeverOverlaps() throws Exception {
        long cursor = AVAILABLE - 60_000;
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        parallelImporter(cursor, 1, roots(eight(cursor)), record -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            running.decrementAndGet();
            published.add(record);
        }).run();
        assertEquals(1, maxRunning.get());
        assertEquals(8, published.size());
    }

    @Test
    public void aFailedTraceStopsCheckpointingEvenWhenLaterOnesFinishFirst() throws Exception {
        long cursor = AVAILABLE - 60_000;
        try {
            parallelImporter(cursor, 4, roots("a@" + (cursor + 1), "b@" + (cursor + 2), "c@" + (cursor + 3), "d@" + (cursor + 4), "e@" + (cursor + 5)), record -> {
                if ("c".equals(traceIdOf(record))) throw new DatadogSpanImport.PublishRejectedException("HTTP 422");
                synchronized (published) { published.add(record); }
            }).run();
            fail("the failed trace must make the run fail");
        } catch (IOException expected) {
            assertEquals(4, published.size());
            // d and e were sent but must not be checkpointed past c, or c would be skipped on the next run
            assertEquals(Arrays.asList(cursor + 1, cursor + 2, AVAILABLE), savedCursors);
        }
    }

    @Test
    public void aRetryableErrorInAWorkerReachesTheJobExecutor() throws Exception {
        long cursor = AVAILABLE - 60_000;
        try {
            parallelImporter(cursor, 4, roots("a@" + (cursor + 1), "b@" + (cursor + 2), "c@" + (cursor + 3)), record -> {
                if ("b".equals(traceIdOf(record))) throw new RetryableJobException("503");
                synchronized (published) { published.add(record); }
            }).run();
            fail("the retryable error must reach the job executor");
        } catch (RetryableJobException expected) {
            assertTrue("the window must not be marked done", !savedCursors.contains(AVAILABLE));
            assertEquals(Collections.singletonList(cursor + 1), savedCursors);
        }
    }

    @Test
    public void aTraceThatKeepsTimingOutIsSkippedAfterBoundedAttemptsAndDoesNotBlockTheRun() throws Exception {
        long cursor = AVAILABLE - 60_000;
        AtomicInteger attemptsOnB = new AtomicInteger();
        try {
            importer(cursor, roots("a@" + (cursor + 1), "b@" + (cursor + 2), "c@" + (cursor + 3)), record -> {
                if ("b".equals(traceIdOf(record))) {
                    attemptsOnB.incrementAndGet();
                    throw new SocketTimeoutException("timeout");
                }
                published.add(record);
            }).run();
            fail("a skipped trace must make the run fail visibly");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("1 Datadog traces"));
            assertEquals(DatadogSpanImport.MAX_TRACE_ATTEMPTS, attemptsOnB.get());
            assertEquals(2, published.size());
            assertEquals(Arrays.asList(cursor + 1, AVAILABLE), savedCursors);
        }
    }

    @Test
    public void aSingleTimeoutIsRetriedAndThePublishSucceeds() throws Exception {
        long cursor = AVAILABLE - 60_000;
        AtomicInteger calls = new AtomicInteger();
        importer(cursor, roots("a@" + (cursor + 1)), record -> {
            if (calls.incrementAndGet() == 1) throw new SocketTimeoutException("timeout");
            published.add(record);
        }).run();
        assertEquals(2, calls.get());
        assertEquals(1, published.size());
    }

    @Test
    public void lagIsReportedAsHowFarTheCursorIsBehindNow() throws Exception {
        long behind = DatadogSpanImport.WINDOW_MS * (DatadogSpanImport.MAX_WINDOWS_PER_RUN + 4);
        DatadogSpanImport backlog = importer(AVAILABLE - behind, roots(), recording());
        backlog.run();
        assertEquals(DatadogSpanImport.LAG_MS + behind - DatadogSpanImport.WINDOW_MS * DatadogSpanImport.MAX_WINDOWS_PER_RUN, backlog.lagMs());

        DatadogSpanImport caughtUp = importer(AVAILABLE - 60_000, roots(), recording());
        caughtUp.run();
        assertEquals(DatadogSpanImport.LAG_MS, caughtUp.lagMs());
    }
}
