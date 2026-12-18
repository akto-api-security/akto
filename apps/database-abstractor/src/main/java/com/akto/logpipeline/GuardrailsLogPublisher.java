package com.akto.logpipeline;

import com.akto.dao.context.Context;
import com.akto.data_actor.DbLayer;
import com.akto.dto.AccountSettings;
import com.akto.dto.Log;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class GuardrailsLogPublisher {
    private static final int MAX_QUEUED_CHARS = 8 * 1024 * 1024;
    private static final int MAX_QUEUED_LOGS = 1024;
    private static final int BATCH_SIZE = 32;
    private static final int MAX_CACHED_ACCOUNTS = 4096;
    private static final long CACHE_TTL = TimeUnit.SECONDS.toNanos(10);
    private static final long ERROR_CACHE_TTL = TimeUnit.SECONDS.toNanos(1);
    private static final String PAYLOAD_OMITTED = "[Log payload omitted: redaction unavailable]";
    private static final GuardrailsLogPublisher INSTANCE = new GuardrailsLogPublisher();

    private final ArrayBlockingQueue<Pending> queue = new ArrayBlockingQueue<>(MAX_QUEUED_LOGS);
    private final Semaphore queueChars = new Semaphore(MAX_QUEUED_CHARS);
    private final Map<Integer, CachedSetting> settings = new LinkedHashMap<>(16, 0.75f, true);
    private final GuardrailsLogRedactor redactor = new GuardrailsLogRedactor();
    private final Thread worker = new Thread(this::run, "guardrails-log-publisher");

    private GuardrailsLogPublisher() {
        worker.setDaemon(true);
    }

    public static void start() {
        INSTANCE.worker.start();
    }

    public static void shutdown() {
        INSTANCE.worker.interrupt();
    }

    public static void offer(int accountId, Log log, Object metadataCodePoints) {
        Pending pending = new Pending(accountId, log, metadataCodePoints);
        if (!INSTANCE.queueChars.tryAcquire(pending.chars)) {
            recordDrop(accountId);
        } else if (!INSTANCE.queue.offer(pending)) {
            INSTANCE.queueChars.release(pending.chars);
            recordDrop(accountId);
        }
    }

    private static void recordDrop(int accountId) {
        LogPipelineProducer.getInstance().onDropped(LogPipelineConfig.TOPIC_LOGS, LogPipeline.GUARDRAILS_SERVICE_LOG, accountId);
    }

    private void run() {
        List<Pending> batch = new ArrayList<>(BATCH_SIZE);
        while (!Thread.currentThread().isInterrupted()) {
            try {
                batch.add(queue.take());
                queue.drainTo(batch, BATCH_SIZE - 1);
                publishBatch(batch);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                for (Pending pending : batch) {
                    queueChars.release(pending.chars);
                }
                batch.clear();
            }
        }
    }

    private void publishBatch(List<Pending> batch) {
        List<Pending> toRedact = new ArrayList<>(batch.size());
        List<String> payloads = new ArrayList<>(batch.size());
        for (Pending pending : batch) {
            String message = pending.log.getLog();
            Boolean redact = redactionSetting(pending.accountId);
            if (Boolean.FALSE.equals(redact)) {
                publish(pending, message);
                continue;
            }

            int metadataEnd = metadataEnd(message, pending.metadataCodePoints);
            if (metadataEnd < 0) {
                publish(pending, sanitizedMessage(null, null));
                continue;
            }
            if (metadataEnd == message.length()) {
                publish(pending, message);
                continue;
            }

            String payload = redact == null ? null : GuardrailsLogRedactor.getPayload(message, metadataEnd + 1);
            if (payload == null) {
                publish(pending, sanitizedMessage(message.substring(0, metadataEnd), null));
                continue;
            }
            pending.metadataEnd = metadataEnd;
            toRedact.add(pending);
            payloads.add(payload);
        }
        if (toRedact.isEmpty()) {
            return;
        }
        List<String> masked = redactor.redact(payloads);
        for (int i = 0; i < toRedact.size(); i++) {
            Pending pending = toRedact.get(i);
            String metadata = pending.log.getLog().substring(0, pending.metadataEnd);
            publish(pending, sanitizedMessage(metadata, masked.get(i)));
        }
    }

    static int metadataEnd(String message, int metadataCodePoints) {
        if (message == null || metadataCodePoints <= 0 || metadataCodePoints > message.length()) {
            return -1;
        }
        try {
            int end = message.offsetByCodePoints(0, metadataCodePoints);
            return end == message.length() || message.charAt(end) == ' ' ? end : -1;
        } catch (IndexOutOfBoundsException e) {
            return -1;
        }
    }

    private Boolean redactionSetting(int accountId) {
        CachedSetting cached = settings.get(accountId);
        long now = System.nanoTime();
        if (cached != null && now - cached.loadedAt < (cached.enabled == null ? ERROR_CACHE_TTL : CACHE_TTL)) {
            return cached.enabled;
        }

        Boolean enabled;
        Context.accountId.set(accountId);
        try {
            AccountSettings accountSettings = DbLayer.fetchAccountSettings(accountId);
            enabled = accountSettings != null && accountSettings.isRedactGuardrailsLogPayloads();
        } catch (RuntimeException e) {
            enabled = null;
        } finally {
            Context.accountId.remove();
        }
        settings.put(accountId, new CachedSetting(enabled, System.nanoTime()));
        if (settings.size() > MAX_CACHED_ACCOUNTS) {
            settings.remove(settings.keySet().iterator().next());
        }
        return enabled;
    }

    private static void publish(Pending pending, String message) {
        pending.log.setLog(message);
        LogPipeline.publishLog(LogPipeline.GUARDRAILS_SERVICE_LOG, pending.accountId, pending.log, false);
    }

    static String sanitizedMessage(String metadata, String masked) {
        String payload = masked == null ? PAYLOAD_OMITTED : masked;
        return metadata == null || metadata.isEmpty() ? payload : metadata + " " + payload;
    }

    private static final class Pending {
        final int accountId;
        final Log log;
        final int metadataCodePoints;
        final int chars;
        int metadataEnd;

        Pending(int accountId, Log log, Object metadataCodePoints) {
            this.accountId = accountId;
            this.log = log;
            this.metadataCodePoints = readMetadataCodePoints(metadataCodePoints);
            long size = (long) length(log.getLog()) + length(log.getKey());
            this.chars = (int) Math.min(size, Integer.MAX_VALUE);
        }

        private static int readMetadataCodePoints(Object marker) {
            if (!(marker instanceof Number)) {
                return -1;
            }
            Number number = (Number) marker;
            int codePoints = number.intValue();
            return codePoints == number.doubleValue() ? codePoints : -1;
        }

        private static int length(String text) {
            return text == null ? 0 : text.length();
        }
    }

    private static final class CachedSetting {
        final Boolean enabled;
        final long loadedAt;

        CachedSetting(Boolean enabled, long loadedAt) {
            this.enabled = enabled;
            this.loadedAt = loadedAt;
        }
    }
}
