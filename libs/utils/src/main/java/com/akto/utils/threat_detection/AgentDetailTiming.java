package com.akto.utils.threat_detection;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One summary per synchronous agent detail request. Only fixed stage names, IDs,
 * counts and timings belong here. Never include event content or request filters.
 * Worker threads do not inherit the scope.
 */
public final class AgentDetailTiming implements AutoCloseable {
    public static final String HEADER = "X-Akto-Agent-Detail-Trace";
    private static final ThreadLocal<AgentDetailTiming> CURRENT = new ThreadLocal<>();

    private final String id;
    private final Consumer<String> log;
    private final StringBuilder summary;
    private final long start = System.nanoTime();
    private long last = start;
    private int calls;

    private AgentDetailTiming(String id, String service, Consumer<String> log) {
        this.id = id;
        this.log = log;
        this.summary = new StringBuilder("AgentDetailTiming service=").append(service).append(" trace=").append(id);
        CURRENT.set(this);
    }

    public static AgentDetailTiming dashboard(Consumer<String> log) {
        return new AgentDetailTiming(UUID.randomUUID().toString(), "dashboard", log);
    }

    public static AgentDetailTiming backend(String id, Consumer<String> log) {
        // Only accept IDs in the format generated below, never log an arbitrary header.
        if (id == null || id.length() > 45 || !id.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}/[0-9]+")) return null;
        return new AgentDetailTiming(id, "threat", log);
    }

    public static String traceSuffix() {
        AgentDetailTiming timing = CURRENT.get();
        return timing == null ? "" : " trace=" + timing.id;
    }

    public static String nextCall() {
        AgentDetailTiming timing = CURRENT.get();
        if (timing == null) return null;
        field("call", ++timing.calls);
        return timing.id + "/" + timing.calls;
    }

    public static void field(String key, Object value) {
        AgentDetailTiming timing = CURRENT.get();
        if (timing != null) timing.summary.append(' ').append(key).append('=').append(value);
    }

    /** Elapsed since the previous checkpoint. */
    public static void mark(String stage) {
        AgentDetailTiming timing = CURRENT.get();
        if (timing == null) return;
        long now = System.nanoTime();
        field(stage + "Ms", TimeUnit.NANOSECONDS.toMillis(now - timing.last));
        timing.last = now;
    }

    /** Inclusive section total, including any nested checkpoints. */
    public static <T> T section(String name, Supplier<T> work) {
        AgentDetailTiming timing = CURRENT.get();
        if (timing == null) return work.get();
        long before = System.nanoTime();
        timing.last = before;
        try {
            return work.get();
        } catch (RuntimeException failure) {
            field("failedSection", name);
            throw failure;
        } finally {
            timing.last = System.nanoTime();
            field(name + "TotalMs", TimeUnit.NANOSECONDS.toMillis(timing.last - before));
        }
    }

    @Override
    public void close() {
        CURRENT.remove();
        summary.append(" totalMs=").append(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        try {
            log.accept(summary.toString());
        } catch (RuntimeException ignored) {
            // A logging failure must not change the request outcome.
        }
    }
}
