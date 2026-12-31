package com.akto.account_job_executor.executor.executors.datadog;

import com.akto.account_job_executor.client.CyborgApiClient;
import com.akto.account_job_executor.executor.executors.datadog.DatadogTraceRecord.Built;
import com.akto.datadog.DatadogLlmObsClient;
import com.akto.dto.jobs.AccountJob;
import com.akto.jobs.exception.RetryableJobException;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.HttpUrl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATADOG_API_KEY;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATADOG_APP_KEY;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATADOG_CURSOR_MS;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATADOG_DONE_TRACE_IDS;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATADOG_ML_APP;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATADOG_SITE;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATA_INGESTION_SERVICE_URL;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_JWT_TOKEN;
import static com.akto.jobs.executors.AIAgentConnectorUtils.getHttpProxyEndpoint;

/**
 * Imports finished Datadog LLM Observability traces: finds root spans in a time window, fetches each
 * whole trace and publishes it through the data ingestion service with guardrails on.
 *
 * A trace is picked up once, when its root span (which ends last) starts in a window that is at least
 * LAG_MS old. Traces of a window are published oldest root first and the cursor is checkpointed after each
 * one (the root start, plus the ids already published at that exact millisecond), so a run that dies
 * mid-window resumes after the last published trace instead of re-sending the window. Checkpointing stops
 * at the first failed trace of a window, so that trace is retried and counted again. Anything a failed
 * checkpoint save loses is re-sent; trace ids are deterministic, so storage upserts.
 * New data only: there is no backfill.
 */
public final class DatadogSpanImport {

    private static final Logger LOGGER = LoggerFactory.getLogger(DatadogSpanImport.class);
    static final long LAG_MS = TimeUnit.MINUTES.toMillis(10);
    static final long WINDOW_MS = TimeUnit.MINUTES.toMillis(5);
    static final long MIN_WINDOW_MS = TimeUnit.SECONDS.toMillis(1);
    static final long TRACE_HORIZON_MS = TimeUnit.HOURS.toMillis(1);
    static final long TRACE_LOOKBACK_MS = TimeUnit.MINUTES.toMillis(1);
    static final int MAX_WINDOWS_PER_RUN = 6;
    static final int MAX_TRACES_PER_WINDOW = 50;
    static final int MAX_DISCOVERY_PAGES = 10;
    static final int MAX_TRACE_PAGES = 3;
    static final int MAX_SPANS_PER_TRACE = 2000;
    /** Per run, summed over the parallel workers; a runaway guard, not a throttle. */
    static final int MAX_REQUESTS = 1000;
    /** A trace whose fetch or publish times out is tried this many times, then skipped and counted as failed. */
    static final int MAX_TRACE_ATTEMPTS = 3;
    static final long TRACE_RETRY_BACKOFF_MS = 200;
    static final String CONFIG_PARALLELISM = "DATADOG_PARALLELISM";
    static final int DEFAULT_PARALLELISM = 4;
    static final int MAX_PARALLELISM = 8;
    private static final int MAX_SHRINKS = 8;
    private static final long RUN_BUDGET_NS = TimeUnit.SECONDS.toNanos(240);
    private static final long HEARTBEAT_INTERVAL_NS = TimeUnit.SECONDS.toNanos(30);

    interface SpanSource {
        DatadogLlmObsClient.Page search(long fromMs, long toMs, String mlApp, String traceId, String cursor, int limit)
                throws IOException, RetryableJobException;
    }

    /** Persists the cursor and the trace ids already published at exactly that millisecond (empty = window done). */
    interface ProgressSaver {
        void save(long cursorMs, List<String> doneTraceIds);
    }

    interface TracePublisher {
        void publish(Map<String, Object> record) throws IOException, RetryableJobException;
    }

    /** The ingestion service refused this one trace; the others can still be published. */
    static final class PublishRejectedException extends IOException {
        PublishRejectedException(String message) {
            super(message);
        }
    }

    private static final class WindowTooLargeException extends IOException {
        WindowTooLargeException(String message) {
            super(message);
        }
    }

    private static final class Stats {
        int windows;
        int discovered;
        int published;
        int failed;
        final AtomicInteger malformedEvents = new AtomicInteger();
        final AtomicInteger requests = new AtomicInteger();
    }

    private static final class Outcome {
        final String traceId;
        final long rootStartMs;
        /** null when the trace was published. */
        final String failure;

        Outcome(String traceId, long rootStartMs, String failure) {
            this.traceId = traceId;
            this.rootStartMs = rootStartMs;
            this.failure = failure;
        }
    }

    private final int accountId;
    private final String jobId;
    private final String site;
    private final String mlApp;
    private final Long savedCursor;
    private final SpanSource source;
    private final TracePublisher publisher;
    private final ProgressSaver progressSaver;
    private final Set<String> doneAtCursor;
    private final int parallelism;
    private long lastCursor;
    private long checkpointMs;
    private boolean windowFailed;
    private final LongSupplier clock;
    private final Runnable heartbeat;
    private final Stats stats = new Stats();
    private long lastHeartbeat = System.nanoTime();
    private ExecutorService pool;

    public DatadogSpanImport(AccountJob job) {
        this(job.getAccountId(), job.getId().toHexString(), job.getConfig(), null, null,
                (cursor, doneIds) -> {
                    Map<String, Object> update = new HashMap<>();
                    update.put(AccountJob.CONFIG + "." + CONFIG_DATADOG_CURSOR_MS, Long.toString(cursor));
                    update.put(AccountJob.CONFIG + "." + CONFIG_DATADOG_DONE_TRACE_IDS, String.join(",", doneIds));
                    CyborgApiClient.updateJob(job.getId(), update);
                },
                System::currentTimeMillis, () -> CyborgApiClient.updateJobHeartbeat(job.getId()));
    }

    DatadogSpanImport(int accountId, String jobId, Map<String, Object> config, SpanSource source, TracePublisher publisher,
                      ProgressSaver progressSaver, LongSupplier clock, Runnable heartbeat) {
        this.accountId = accountId;
        this.jobId = jobId;
        this.site = required(config, CONFIG_DATADOG_SITE);
        this.mlApp = optional(config, CONFIG_DATADOG_ML_APP);
        String cursor = optional(config, CONFIG_DATADOG_CURSOR_MS);
        this.savedCursor = cursor.isEmpty() ? null : Long.valueOf(cursor);
        this.progressSaver = progressSaver;
        this.parallelism = parallelism(optional(config, CONFIG_PARALLELISM));
        this.lastCursor = savedCursor == null ? 0 : savedCursor;
        this.checkpointMs = savedCursor == null ? -1 : savedCursor;
        this.doneAtCursor = new LinkedHashSet<>();
        for (String id : optional(config, CONFIG_DATADOG_DONE_TRACE_IDS).split(",")) {
            if (!id.trim().isEmpty()) {
                doneAtCursor.add(id.trim());
            }
        }
        this.clock = clock;
        this.heartbeat = heartbeat;
        if (source != null && publisher != null) {
            this.source = source;
            this.publisher = publisher;
            return;
        }
        HttpUrl proxy = getHttpProxyEndpoint(required(config, CONFIG_DATA_INGESTION_SERVICE_URL));
        if (proxy == null) {
            throw new IllegalArgumentException("Invalid data ingestion URL");
        }
        this.source = new DatadogLlmObsClient(site, required(config, CONFIG_DATADOG_API_KEY),
                required(config, CONFIG_DATADOG_APP_KEY))::search;
        this.publisher = new HttpProxyPublisher(proxy, required(config, CONFIG_JWT_TOKEN));
    }

    public void run() throws Exception {
        long started = System.nanoTime();
        LOGGER.info("Datadog import started: accountId={} jobId={}", accountId, jobId);
        try {
            importNewTraces();
        } catch (Exception e) {
            LOGGER.error("Datadog import failed: accountId={} jobId={} {} error={}", accountId, jobId,
                    summary(started), e.getMessage());
            throw e;
        }
        LOGGER.info("Datadog import finished: accountId={} jobId={} {}", accountId, jobId, summary(started));
        if (stats.failed > 0) {
            throw new IOException(stats.failed + " Datadog traces could not be published; see the job logs");
        }
    }

    private void importNewTraces() throws Exception {
        long availableUntil = clock.getAsLong() - LAG_MS;
        long cursor;
        if (savedCursor == null) {
            cursor = availableUntil;
            progressSaver.save(cursor, Collections.<String>emptyList());
        } else {
            cursor = savedCursor;
        }
        lastCursor = cursor;
        long deadline = System.nanoTime() + RUN_BUDGET_NS;
        if (parallelism > 1) {
            pool = Executors.newFixedThreadPool(parallelism, runnable -> {
                Thread worker = new Thread(runnable, "datadog-import-" + jobId);
                worker.setDaemon(true);
                return worker;
            });
        }
        try {
            while (cursor < availableUntil && stats.windows < MAX_WINDOWS_PER_RUN && System.nanoTime() < deadline) {
                long end = importWindow(cursor, Math.min(availableUntil, cursor + WINDOW_MS));
                progressSaver.save(end, Collections.<String>emptyList());
                checkpointMs = -1;
                doneAtCursor.clear();
                cursor = end;
                lastCursor = end;
                stats.windows++;
            }
        } finally {
            if (pool != null) {
                pool.shutdownNow();
                pool = null;
            }
        }
    }

    /** How far the cursor is behind now: LAG_MS when caught up, more while a backlog is being worked off. */
    long lagMs() {
        return clock.getAsLong() - lastCursor;
    }

    /** Imports the roots in [start, end) and returns the end it covered; the window shrinks when it holds too much. */
    private long importWindow(long start, long end) throws Exception {
        for (int attempt = 0; attempt <= MAX_SHRINKS; attempt++) {
            boolean canShrink = end - start > MIN_WINDOW_MS && attempt < MAX_SHRINKS;
            try {
                Map<String, Long> roots = discoverRoots(start, end);
                if (roots.size() > MAX_TRACES_PER_WINDOW && canShrink) {
                    end = start + (end - start) / 2;
                    continue;
                }
                stats.discovered += roots.size();
                windowFailed = false;
                publishAll(oldestFirst(roots));
                return end;
            } catch (WindowTooLargeException e) {
                if (!canShrink) {
                    throw e;
                }
                end = start + (end - start) / 2;
            }
        }
        throw new IOException("Datadog window " + start + " could not be narrowed enough to import");
    }

    /** Trace id -> start of its root span, for root spans that start inside [start, end). */
    private Map<String, Long> discoverRoots(long start, long end) throws Exception {
        Map<String, Long> roots = new LinkedHashMap<>();
        String cursor = null;
        for (int page = 0; page < MAX_DISCOVERY_PAGES; page++) {
            DatadogLlmObsClient.Page result = search(start, end, null, cursor);
            for (JsonNode span : result.spans) {
                long startMs = DatadogTraceRecord.toEpochMillis(span.path("start_ns").asLong(0));
                String traceId = span.path("trace_id").asText("");
                if (!traceId.isEmpty() && DatadogTraceRecord.isRoot(span) && startMs >= start && startMs < end) {
                    roots.merge(traceId, startMs, Math::min);
                }
            }
            cursor = result.nextCursor;
            if (cursor == null) {
                return roots;
            }
        }
        throw new WindowTooLargeException("Datadog window holds more than " + MAX_DISCOVERY_PAGES + " pages of spans");
    }

    /**
     * Publishes the roots of a window, up to `parallelism` at a time. Results are applied strictly in order, so the
     * checkpoint (and the stop at the first failed trace) behaves exactly as when they are published one by one.
     */
    private void publishAll(List<Map.Entry<String, Long>> ordered) throws Exception {
        List<Map.Entry<String, Long>> todo = new ArrayList<>();
        for (Map.Entry<String, Long> root : ordered) {
            if (root.getValue() == checkpointMs && doneAtCursor.contains(root.getKey())) {
                continue;
            }
            todo.add(root);
        }
        if (pool == null || todo.size() < 2) {
            for (Map.Entry<String, Long> root : todo) {
                apply(process(root.getKey(), root.getValue()));
            }
            return;
        }
        List<Future<Outcome>> futures = new ArrayList<>();
        for (Map.Entry<String, Long> root : todo) {
            futures.add(pool.submit(() -> process(root.getKey(), root.getValue())));
        }
        try {
            for (Future<Outcome> future : futures) {
                apply(future.get());
            }
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw e;
        } finally {
            for (Future<Outcome> future : futures) {
                future.cancel(true);
            }
        }
    }

    private void apply(Outcome outcome) {
        if (outcome.failure == null) {
            stats.published++;
            checkpoint(outcome.traceId, outcome.rootStartMs);
            return;
        }
        stats.failed++;
        windowFailed = true;
        LOGGER.error("Datadog trace skipped: accountId={} jobId={} traceId={} reason={}", accountId, jobId, outcome.traceId, outcome.failure);
    }

    /** Fetches, builds and publishes one trace. Runs on a worker thread, so it touches no checkpoint state. */
    private Outcome process(String traceId, long rootStartMs) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                List<JsonNode> spans = fetchTrace(traceId, rootStartMs);
                Built built = DatadogTraceRecord.build(accountId, site, traceId, spans);
                if (built.textCap < DatadogTraceRecord.MAX_TEXT_CHARS) {
                    LOGGER.warn("Datadog trace shrunk to fit the ingest limit: accountId={} jobId={} traceId={} textCap={}",
                            accountId, jobId, traceId, built.textCap);
                }
                beat();
                publisher.publish(built.record);
                return new Outcome(traceId, rootStartMs, null);
            } catch (DatadogTraceRecord.UnpublishableTraceException | PublishRejectedException e) {
                return new Outcome(traceId, rootStartMs, e.getMessage());
            } catch (InterruptedIOException e) {
                // OkHttp reports its call timeout (and a socket timeout) as an InterruptedIOException
                if (attempt >= MAX_TRACE_ATTEMPTS) {
                    return new Outcome(traceId, rootStartMs, "timed out after " + attempt + " attempts: " + e.getMessage());
                }
                LOGGER.warn("Datadog trace timed out, retrying: accountId={} jobId={} traceId={} attempt={}", accountId, jobId, traceId, attempt);
                Thread.sleep(TRACE_RETRY_BACKOFF_MS * attempt);
            }
        }
    }

    /** Roots ordered by start then id, so the checkpoint cursor never passes a trace that is still to publish. */
    private static List<Map.Entry<String, Long>> oldestFirst(Map<String, Long> roots) {
        List<Map.Entry<String, Long>> ordered = new ArrayList<>(roots.entrySet());
        ordered.sort(Map.Entry.<String, Long>comparingByValue().thenComparing(Map.Entry.<String, Long>comparingByKey()));
        return ordered;
    }

    private void checkpoint(String traceId, long rootStartMs) {
        if (windowFailed) {
            return;
        }
        if (rootStartMs != checkpointMs) {
            doneAtCursor.clear();
            checkpointMs = rootStartMs;
        }
        doneAtCursor.add(traceId);
        progressSaver.save(checkpointMs, new ArrayList<>(doneAtCursor));
    }

    private List<JsonNode> fetchTrace(String traceId, long rootStartMs) throws Exception {
        List<JsonNode> spans = new ArrayList<>();
        long from = rootStartMs - TRACE_LOOKBACK_MS;
        long to = Math.min(clock.getAsLong(), rootStartMs + TRACE_HORIZON_MS);
        String cursor = null;
        for (int page = 0; page < MAX_TRACE_PAGES; page++) {
            DatadogLlmObsClient.Page result = search(from, to, traceId, cursor);
            for (JsonNode span : result.spans) {
                if (traceId.equals(span.path("trace_id").asText(""))) {
                    spans.add(span);
                }
            }
            cursor = result.nextCursor;
            if (spans.size() > MAX_SPANS_PER_TRACE) {
                break;
            }
            if (cursor == null) {
                return spans;
            }
        }
        throw new DatadogTraceRecord.UnpublishableTraceException("Datadog trace exceeds the span limit of " + MAX_SPANS_PER_TRACE);
    }

    private DatadogLlmObsClient.Page search(long from, long to, String traceId, String cursor) throws Exception {
        if (stats.requests.incrementAndGet() > MAX_REQUESTS) {
            throw new IOException("Datadog import exceeded its request limit of " + MAX_REQUESTS);
        }
        beat();
        DatadogLlmObsClient.Page page = source.search(from, to, mlApp, traceId, cursor, DatadogLlmObsClient.MAX_PAGE_LIMIT);
        stats.malformedEvents.addAndGet(page.malformed);
        return page;
    }

    private synchronized void beat() {
        long now = System.nanoTime();
        if (now - lastHeartbeat >= HEARTBEAT_INTERVAL_NS) {
            heartbeat.run();
            lastHeartbeat = now;
        }
    }

    private String summary(long startedNs) {
        return "windows=" + stats.windows + " traces=" + stats.discovered + " published=" + stats.published
                + " failed=" + stats.failed + " malformedEvents=" + stats.malformedEvents.get() + " requests=" + stats.requests.get()
                + " lagMs=" + lagMs() + " durationMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs);
    }

    private static int parallelism(String configured) {
        if (configured.isEmpty()) {
            return DEFAULT_PARALLELISM;
        }
        try {
            return Math.max(1, Math.min(MAX_PARALLELISM, Integer.parseInt(configured)));
        } catch (NumberFormatException e) {
            return DEFAULT_PARALLELISM;
        }
    }

    private static String required(Map<String, Object> config, String field) {
        String value = optional(config, field);
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Missing connector configuration: " + field);
        }
        return value;
    }

    private static String optional(Map<String, Object> config, String field) {
        Object value = config.get(field);
        return value == null ? "" : value.toString().trim();
    }
}
