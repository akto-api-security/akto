package com.akto.logpipeline;

import com.akto.listener.InfraMetricsListener;
import com.akto.metrics.CyborgMetricsConfig;
import com.akto.metrics.KafkaFlowMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.kafka.KafkaClientMetrics;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fire-and-forget Kafka producer for the log pipeline.
 *
 * Guarantees for the calling (API request) thread:
 *  - {@link #offer} never blocks and never throws: it only does a non-blocking enqueue.
 *  - Sends happen on dedicated daemon threads with a bounded queue. A full queue DROPS the record.
 *  - The Kafka client itself is created lazily and re-tried in the background, so a broker that is
 *    down at startup (or later) never leaves the pipeline permanently dead.
 *  - A circuit breaker stops even enqueueing work while Kafka is failing repeatedly.
 *  - Records are never written to Mongo as a fallback: dropping is intentional (logs/metrics are
 *    non-critical, and falling back would dump the full load on Mongo during a Kafka outage).
 *
 * This class intentionally uses plain slf4j and not LoggerMaker: LoggerMaker writes to the DB, which
 * would feed this very pipeline.
 */
final class LogPipelineProducer {

    private static final Logger logger = LoggerFactory.getLogger(LogPipelineProducer.class);

    private static volatile LogPipelineProducer instance;

    static LogPipelineProducer getInstance() {
        LogPipelineProducer local = instance;
        if (local == null) {
            synchronized (LogPipelineProducer.class) {
                local = instance;
                if (local == null) {
                    local = new LogPipelineProducer();
                    instance = local;
                }
            }
        }
        return local;
    }

    private final ThreadPoolExecutor sendExecutor;
    private volatile KafkaProducer<String, String> producer;
    private volatile long nextCreateAttemptAt = 0L;

    private final AtomicLong enqueued = new AtomicLong();
    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private volatile long breakerOpenUntil = 0L;

    private long lastReportedDropped = 0L;
    private long lastReportedFailed = 0L;

    private static final long FAILURE_LOG_INTERVAL_MS = 60_000L;
    private final AtomicLong lastFailureLogAt = new AtomicLong(0L);
    private final AtomicLong failuresSinceLastLog = new AtomicLong(0L);

    private LogPipelineProducer() {
        ThreadFactory tf = new ThreadFactory() {
            private final AtomicInteger n = new AtomicInteger();

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "log-pipeline-send-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        };
        // AbortPolicy => execute() throws RejectedExecutionException when the queue is full; offer() turns that into a drop.
        this.sendExecutor = new ThreadPoolExecutor(
                LogPipelineConfig.SEND_THREADS, LogPipelineConfig.SEND_THREADS,
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(LogPipelineConfig.QUEUE_SIZE),
                tf, new ThreadPoolExecutor.AbortPolicy());

        ScheduledExecutorService reporter = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "log-pipeline-reporter");
            t.setDaemon(true);
            return t;
        });
        reporter.scheduleWithFixedDelay(this::report, 60, 60, TimeUnit.SECONDS);

        registerMetrics();
    }

    /**
     * Non-blocking. Returns false when the record was dropped.
     *
     * @param type      the record's trigger method (metric label only)
     * @param accountId the record's account (metric label only)
     */
    boolean offer(String topic, String type, int accountId, String message) {
        try {
            if (System.currentTimeMillis() < breakerOpenUntil) {
                onDropped(topic, type, accountId);
                return false;
            }
            sendExecutor.execute(() -> doSend(topic, type, accountId, message));
            enqueued.incrementAndGet();
            count("log_pipeline_enqueued_total", topic, type, accountId);
            return true;
        } catch (RejectedExecutionException e) {
            onDropped(topic, type, accountId);
            return false;
        } catch (Throwable t) {
            onDropped(topic, type, accountId);
            return false;
        }
    }

    private void doSend(String topic, String type, int accountId, String message) {
        try {
            KafkaProducer<String, String> p = ensureProducer();
            if (p == null) {
                onFailure(topic, type, accountId, null, message);
                return;
            }
            p.send(new ProducerRecord<>(topic, message), (metadata, exception) -> {
                if (exception != null) {
                    onFailure(topic, type, accountId, exception, message);
                } else {
                    sent.incrementAndGet();
                    consecutiveFailures.set(0);
                    count("log_pipeline_sent_total", topic, type, accountId);
                    KafkaFlowMetrics.recordPublished(KafkaFlowMetrics.KAFKA_LOGS, topic, type, accountId);
                }
            });
        } catch (Throwable t) {
            // includes TimeoutException from max.block.ms when metadata/buffer is unavailable
            onFailure(topic, type, accountId, t, message);
        }
    }

    private void onDropped(String topic, String type, int accountId) {
        dropped.incrementAndGet();
        count("log_pipeline_dropped_total", topic, type, accountId);
    }

    static final String REASON_TOO_LARGE = "too_large";
    static final String REASON_TIMEOUT = "timeout";
    static final String REASON_NO_PRODUCER = "no_producer";
    static final String REASON_OTHER = "other";

    /** Metric/log label for why a send failed. Walks the cause chain; never throws. */
    static String failureReason(Throwable t) {
        if (t == null) {
            return REASON_NO_PRODUCER;
        }
        Throwable c = t;
        for (int i = 0; c != null && i < 10; i++, c = c.getCause()) {
            if (c instanceof RecordTooLargeException) {
                return REASON_TOO_LARGE;
            }
            if (c instanceof org.apache.kafka.common.errors.TimeoutException
                    || c instanceof java.util.concurrent.TimeoutException) {
                return REASON_TIMEOUT;
            }
        }
        return REASON_OTHER;
    }

    private void onFailure(String topic, String type, int accountId, Throwable cause, String message) {
        String reason = failureReason(cause);
        countFailed(topic, type, accountId, reason);
        failed.incrementAndGet();
        logFailure(topic, type, accountId, reason, cause, message);
        if (REASON_TOO_LARGE.equals(reason)) {
            // an oversized record says nothing about broker health: do not let it trip the breaker
            return;
        }
        if (consecutiveFailures.incrementAndGet() >= LogPipelineConfig.BREAKER_THRESHOLD) {
            breakerOpenUntil = System.currentTimeMillis() + LogPipelineConfig.BREAKER_OPEN_MS;
            consecutiveFailures.set(0);
            logger.warn("log pipeline circuit breaker opened for {} ms", LogPipelineConfig.BREAKER_OPEN_MS);
        }
    }

    /**
     * At most one line per minute: why a send failed and how big the record was. Never the record itself
     * (it holds customer log content); the Kafka exception text carries only sizes/limits/timeouts.
     */
    private void logFailure(String topic, String type, int accountId, String reason, Throwable cause, String message) {
        try {
            long suppressed = failuresSinceLastLog.incrementAndGet();
            long now = System.currentTimeMillis();
            long last = lastFailureLogAt.get();
            if (now - last < FAILURE_LOG_INTERVAL_MS || !lastFailureLogAt.compareAndSet(last, now)) {
                return;
            }
            failuresSinceLastLog.set(0L);
            logger.warn("log pipeline send failed: reason={} topic={} type={} account={} chars={} maxMessageBytes={} failuresInLastWindow={} error={}",
                    reason, topic, type, accountId, message == null ? -1 : message.length(),
                    LogPipelineConfig.MAX_MESSAGE_BYTES, suppressed,
                    cause == null ? "producer unavailable" : cause.getClass().getSimpleName() + ": " + cause.getMessage());
        } catch (Throwable ignored) {
        }
    }

    private KafkaProducer<String, String> ensureProducer() {
        KafkaProducer<String, String> p = producer;
        if (p != null) {
            return p;
        }
        synchronized (this) {
            if (producer != null) {
                return producer;
            }
            long now = System.currentTimeMillis();
            if (now < nextCreateAttemptAt) {
                return null;
            }
            nextCreateAttemptAt = now + 30_000L;
            if (LogPipelineConfig.BROKER_URL == null) {
                logger.error("LOG_PIPELINE_ACCOUNTS is set but LOG_KAFKA_BROKER_URL is not set; log pipeline records are being dropped");
                return null;
            }
            try {
                Properties props = new Properties();
                props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, LogPipelineConfig.BROKER_URL);
                props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
                props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
                props.put(ProducerConfig.CLIENT_ID_CONFIG, "log-pipeline-producer");
                props.put(ProducerConfig.ACKS_CONFIG, "1");
                props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "lz4");
                props.put(ProducerConfig.LINGER_MS_CONFIG, LogPipelineConfig.LINGER_MS);
                props.put(ProducerConfig.BATCH_SIZE_CONFIG, LogPipelineConfig.BATCH_SIZE);
                props.put(ProducerConfig.BUFFER_MEMORY_CONFIG, LogPipelineConfig.BUFFER_MEMORY_BYTES);
                props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, LogPipelineConfig.MAX_BLOCK_MS);
                props.put(ProducerConfig.MAX_REQUEST_SIZE_CONFIG, LogPipelineConfig.MAX_MESSAGE_BYTES);
                props.put(ProducerConfig.RETRIES_CONFIG, 1);
                props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
                props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10_000);
                KafkaProducer<String, String> created = new KafkaProducer<>(props);
                if (CyborgMetricsConfig.isEnabled()) {
                    try {
                        // per-topic record-send/error/byte rate of the log pipeline producer
                        new KafkaClientMetrics(created).bindTo(InfraMetricsListener.registry);
                    } catch (Throwable metricsErr) {
                        logger.warn("could not bind log pipeline producer metrics: {}", metricsErr.toString());
                    }
                }
                // Warm up topic metadata on this (send) thread so the first real records are not
                // lost to a metadata timeout. Failure here is fine: sends will retry metadata.
                try {
                    created.partitionsFor(LogPipelineConfig.TOPIC_LOGS);
                    created.partitionsFor(LogPipelineConfig.TOPIC_METRICS);
                } catch (Throwable warm) {
                    logger.warn("log pipeline metadata warm-up failed: {}", warm.toString());
                }
                producer = created;
                logger.info("log pipeline producer created for {} (max message bytes {})",
                        LogPipelineConfig.BROKER_URL, LogPipelineConfig.MAX_MESSAGE_BYTES);
                return producer;
            } catch (Throwable t) {
                logger.error("log pipeline producer creation failed; will retry in 30s: {}", t.toString());
                return null;
            }
        }
    }

    private void report() {
        try {
            long d = dropped.get();
            long f = failed.get();
            if (d != lastReportedDropped || f != lastReportedFailed) {
                logger.warn("log pipeline: enqueued={} sent={} dropped={} (+{}) failed={} (+{}) queued={}",
                        enqueued.get(), sent.get(), d, d - lastReportedDropped, f, f - lastReportedFailed,
                        sendExecutor.getQueue().size());
                lastReportedDropped = d;
                lastReportedFailed = f;
            }
        } catch (Throwable ignored) {
        }
    }

    private void registerMetrics() {
        try {
            if (!CyborgMetricsConfig.isEnabled()) {
                return;
            }
            Gauge.builder("log_pipeline_queue_size", sendExecutor, e -> e.getQueue().size())
                    .description("Log pipeline records waiting to be sent")
                    .register(InfraMetricsListener.registry);
        } catch (Throwable t) {
            logger.warn("could not register log pipeline metrics: {}", t.toString());
        }
    }

    /** log_pipeline_failed_total{topic, type, account_id, reason}; never throws. */
    private static void countFailed(String topic, String type, int accountId, String reason) {
        if (!CyborgMetricsConfig.isEnabled()) {
            return;
        }
        try {
            Counter.builder("log_pipeline_failed_total")
                    .tag("topic", topic == null ? "unknown" : topic)
                    .tag("type", type == null ? "unknown" : type)
                    .tag("account_id", KafkaFlowMetrics.accountLabelFor(accountId))
                    .tag("reason", reason)
                    .register(InfraMetricsListener.registry)
                    .increment();
        } catch (Throwable ignored) {
        }
    }

    /** log_pipeline_{enqueued,sent,dropped}_total{topic, type, account_id}; never throws. */
    private static void count(String name, String topic, String type, int accountId) {
        if (!CyborgMetricsConfig.isEnabled()) {
            return;
        }
        try {
            Counter.builder(name)
                    .tag("topic", topic == null ? "unknown" : topic)
                    .tag("type", type == null ? "unknown" : type)
                    .tag("account_id", KafkaFlowMetrics.accountLabelFor(accountId))
                    .register(InfraMetricsListener.registry)
                    .increment();
        } catch (Throwable ignored) {
        }
    }
}
