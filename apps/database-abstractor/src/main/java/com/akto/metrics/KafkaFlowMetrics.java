package com.akto.metrics;

import com.akto.listener.InfraMetricsListener;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Metrics for the write paths of logs/metrics and the Kafka hops they take:
 *
 * <pre>
 * kafka_published_total{kafka, topic, type, account_id}     record handed to a Kafka producer
 * kafka_consumed_total{kafka, topic, type, account_id}      record processed by a consumer
 * kafka_process_seconds{kafka, type, account_id}            consumer time to process one record
 * kafka_end_to_end_seconds{kafka, type, account_id}         record publish time -> processed
 * log_write_seconds{api, path, account_id}                  time the API spent writing one log call, by path
 * </pre>
 *
 * kafka = "main" (each VM's traffic Kafka) or "logs" (the log pipeline Kafka).
 * path  = "mongo_direct" | "main_kafka" | "log_pipeline".
 * The fleet (ultron/cyborg) and VM come from the Prometheus job labels, not from here.
 *
 * Cardinality: account_id is the real id only for accounts listed in METRICS_ACCOUNT_IDS
 * (comma separated); every other account is "other". Timers have a small fixed bucket set.
 * Every method is a no-op when metrics are disabled and never throws.
 */
public final class KafkaFlowMetrics {

    public static final String KAFKA_MAIN = "main";
    public static final String KAFKA_LOGS = "logs";

    public static final String PATH_MONGO_DIRECT = "mongo_direct";
    public static final String PATH_MAIN_KAFKA = "main_kafka";
    public static final String PATH_LOG_PIPELINE = "log_pipeline";

    static final String OTHER = "other";
    private static final String UNKNOWN = "unknown";

    private static final Duration[] SLOS = new Duration[] {
            Duration.ofMillis(5), Duration.ofMillis(10), Duration.ofMillis(25), Duration.ofMillis(50),
            Duration.ofMillis(100), Duration.ofMillis(250), Duration.ofMillis(500), Duration.ofSeconds(1),
            Duration.ofMillis(2500), Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(30),
            Duration.ofSeconds(60), Duration.ofSeconds(300)
    };

    private static final Set<String> ACCOUNTS = parseAccounts(System.getenv("METRICS_ACCOUNT_IDS"));

    private KafkaFlowMetrics() {
    }

    static Set<String> parseAccounts(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> ids = new HashSet<>();
        for (String s : raw.split(",")) {
            String t = s.trim();
            if (!t.isEmpty()) {
                ids.add(t);
            }
        }
        return Collections.unmodifiableSet(ids);
    }

    static String accountLabel(Set<String> allowed, Object accountId) {
        if (accountId == null) {
            return OTHER;
        }
        String id = String.valueOf(accountId);
        return allowed.contains(id) ? id : OTHER;
    }

    /** account_id label value: the id if listed in METRICS_ACCOUNT_IDS, else "other". */
    public static String accountLabelFor(Object accountId) {
        return accountLabel(ACCOUNTS, accountId);
    }

    private static String account(Object accountId) {
        return accountLabel(ACCOUNTS, accountId);
    }

    private static String nz(String v) {
        return v == null || v.isEmpty() ? UNKNOWN : v;
    }

    /** One record handed to a Kafka producer. */
    public static void recordPublished(String kafka, String topic, String type, Object accountId) {
        if (!CyborgMetricsConfig.isEnabled()) {
            return;
        }
        try {
            Counter.builder("kafka_published_total")
                    .description("Records handed to a Kafka producer")
                    .tag("kafka", kafka)
                    .tag("topic", nz(topic))
                    .tag("type", nz(type))
                    .tag("account_id", account(accountId))
                    .register(InfraMetricsListener.registry)
                    .increment();
        } catch (Throwable ignored) {
        }
    }

    /**
     * One record processed by a consumer.
     *
     * @param processNanos      time spent processing this record
     * @param publishedAtMillis the record's Kafka timestamp (producer create time); <= 0 skips end-to-end
     */
    public static void recordConsumed(String kafka, String topic, String type, Object accountId,
                                      long processNanos, long publishedAtMillis) {
        if (!CyborgMetricsConfig.isEnabled()) {
            return;
        }
        try {
            String t = nz(type);
            String acc = account(accountId);
            Counter.builder("kafka_consumed_total")
                    .description("Records processed by a Kafka consumer")
                    .tag("kafka", kafka)
                    .tag("topic", nz(topic))
                    .tag("type", t)
                    .tag("account_id", acc)
                    .register(InfraMetricsListener.registry)
                    .increment();
            timer("kafka_process", "Consumer time to process one record", kafka, t, acc)
                    .record(Math.max(0L, processNanos), TimeUnit.NANOSECONDS);
            if (publishedAtMillis > 0) {
                long e2e = System.currentTimeMillis() - publishedAtMillis;
                timer("kafka_end_to_end", "Record publish time to processed", kafka, t, acc)
                        .record(Math.max(0L, e2e), TimeUnit.MILLISECONDS);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Time one log API spent on its write, by the path it took. */
    public static void recordLogWrite(String api, String path, Object accountId, long startNanos) {
        if (!CyborgMetricsConfig.isEnabled()) {
            return;
        }
        try {
            Timer.builder("log_write")
                    .description("Time a log API spent writing, by write path")
                    .tag("api", nz(api))
                    .tag("path", nz(path))
                    .tag("account_id", account(accountId))
                    .serviceLevelObjectives(SLOS)
                    .register(InfraMetricsListener.registry)
                    .record(Math.max(0L, System.nanoTime() - startNanos), TimeUnit.NANOSECONDS);
        } catch (Throwable ignored) {
        }
    }

    private static Timer timer(String name, String description, String kafka, String type, String account) {
        return Timer.builder(name)
                .description(description)
                .tag("kafka", kafka)
                .tag("type", type)
                .tag("account_id", account)
                .serviceLevelObjectives(SLOS)
                .register(InfraMetricsListener.registry);
    }
}
