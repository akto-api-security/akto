package com.akto.gateway;

import com.akto.data_actor.ClientActor;
import com.akto.log.LoggerMaker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Metrics;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

/** Best-effort shadow delivery of shared endpoint hooks from authenticated ingestion. */
final class EndpointObservationForwarder {
    private static final LoggerMaker LOG = new LoggerMaker(EndpointObservationForwarder.class, LoggerMaker.LogDb.DATA_INGESTION);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType CONTENT_TYPE = MediaType.get("application/json; charset=utf-8");
    private static final String HOOK_PATH_PREFIX = "/v1/hooks/";
    private static final String OBSERVE_PATH = "/api/drift/observe";
    private static final int MAX_BODY_BYTES = 128 * 1024; // Guardrails-service observation receiver limit.
    private static final int MAX_HOOK_CHARS = 64;
    private static final int MAX_FIELD_CHARS = 64 * 1024;
    private static final long DELIVERY_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final Set<String> SHARED_HOOKS = immutableSet(
            "userpromptsubmit", "userpromptsubmitted", "beforesubmitprompt", "beforeagent",
            "pretooluse", "beforetool", "beforemcpexecution", "beforeshellexecution", "pre_tool_call",
            "posttooluse", "aftertool", "aftermcpexecution", "aftershellexecution", "post_tool_call",
            "posttoolusefailure", "precompact", "postcompact", "stop", "agentstop", "afteragentresponse", "afteragent");
    private static final Set<String> HOOKS_WITHOUT_PAYLOAD = immutableSet(
            "precompact", "postcompact", "stop", "agentstop", "afteragentresponse", "afteragent");
    private static final String[] METADATA_FIELDS = {"tag", "requestHeaders", "time", "ip", "path", "method"};
    private static final String[] DATA_FIELDS = Stream.concat(Arrays.stream(METADATA_FIELDS),
            Stream.of("requestPayload", "responsePayload")).toArray(String[]::new);
    private static final Set<String> TAG_FIELDS = immutableSet("ai-agent", "mcp-client", "hook");
    private static final Set<String> CORRELATION_HEADERS = immutableSet(
            "x-akto-installer-akto_session_id", "x-akto-installer-prompt_id",
            "x-akto-installer-akto_message_id", "x-akto-installer-tool_use_id", "x-mcp-server", "host");

    private final Integer accountId;
    private final String token;
    private final String url;
    private final Executor executor;
    private final OkHttpClient client;
    private final LongSupplier nanoTime;

    private static Set<String> immutableSet(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }

    static EndpointObservationForwarder fromEnvironment() {
        if (!Boolean.parseBoolean(System.getenv("INTENT_DRIFT_FORWARD_INGESTION"))) {
            return null;
        }
        Integer account = ClientActor.getAbstractorAccountIdFromEnvOrNull();
        String token = System.getenv("DATABASE_ABSTRACTOR_SERVICE_TOKEN");
        if (!Boolean.parseBoolean(System.getenv("AKTO_DI_AUTHENTICATE"))
                || account == null || account <= 0 || token == null || token.isEmpty()) {
            LOG.warnAndAddToDb("Endpoint shadow sender unavailable: authenticated ingestion and a deployment token are required");
            return null;
        }
        Executor executor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(64), task -> {
                    Thread thread = new Thread(task, "endpoint-shadow-forwarder");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        OkHttpClient client = new OkHttpClient.Builder()
                .callTimeout(1, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .build();
        return new EndpointObservationForwarder(account, token.trim(), GuardrailsClient.loadServiceUrlFromEnv(), executor, client);
    }

    EndpointObservationForwarder(Integer accountId, String token, String baseUrl, Executor executor, OkHttpClient client) {
        this(accountId, token, baseUrl, executor, client, System::nanoTime);
    }

    EndpointObservationForwarder(Integer accountId, String token, String baseUrl, Executor executor, OkHttpClient client,
                                 LongSupplier nanoTime) {
        this.accountId = accountId;
        this.token = token;
        this.url = baseUrl + OBSERVE_PATH;
        this.executor = executor;
        this.client = client;
        this.nanoTime = nanoTime;
    }

    void forward(Map<String, Object> requestData, Integer requestAccountId) {
        Object hook = requestData.get("client_hook");
        if (!(hook instanceof String) || ((String) hook).length() > MAX_HOOK_CHARS
                || !(HOOK_PATH_PREFIX + hook).equals(requestData.get("path"))) {
            return;
        }
        String event = ((String) hook).toLowerCase(Locale.ROOT);
        if (!SHARED_HOOKS.contains(event)) {
            return;
        }
        long queuedAt = nanoTime.getAsLong();
        if (!accountId.equals(requestAccountId)) {
            record("account_unavailable", queuedAt);
            return;
        }

        Map<String, String> envelope = new HashMap<>();
        boolean copyPayloads = !HOOKS_WITHOUT_PAYLOAD.contains(event);
        for (String field : copyPayloads ? DATA_FIELDS : METADATA_FIELDS) {
            Object value = requestData.get(field);
            if (value instanceof String) {
                String text = (String) value;
                if (text.length() > MAX_FIELD_CHARS) {
                    record("oversized", queuedAt);
                    return;
                }
                envelope.put(field, text);
            }
        }

        try {
            executor.execute(() -> deliver(envelope, event, queuedAt));
        } catch (RejectedExecutionException e) {
            record("queue_full", queuedAt);
        }
    }

    private void deliver(Map<String, String> envelope, String event, long queuedAt) {
        long deadline = queuedAt + DELIVERY_BUDGET_NANOS;
        String outcome;
        try {
            if (nanoTime.getAsLong() - deadline >= 0) {
                record("expired", queuedAt);
                return;
            }
            retainMetadata(envelope, "tag", event);
            retainMetadata(envelope, "requestHeaders", event);
            byte[] body = JSON.writeValueAsBytes(envelope);
            if (body.length > MAX_BODY_BYTES) {
                record("oversized", queuedAt);
                return;
            }
            LOG.info("Endpoint shadow delivery starting, account={}", accountId);
            Call call = client.newCall(new Request.Builder().url(url).header("Authorization", token)
                    .post(RequestBody.create(body, CONTENT_TYPE)).build());
            call.timeout().deadlineNanoTime(deadline);
            try (Response response = call.execute()) {
                outcome = response.code() == 202 ? "acknowledged" : "http_" + response.code();
            }
        } catch (IOException | IllegalArgumentException e) {
            outcome = "delivery_error";
        }
        record(outcome, queuedAt);
    }

    private void retainMetadata(Map<String, String> envelope, String key, String event) throws IOException {
        String value = envelope.get(key);
        if (value == null || value.isEmpty()) {
            return;
        }
        JsonNode original = JSON.readTree(value);
        if (original == null || !original.isObject()) {
            throw new IOException("Endpoint hook metadata is not an object");
        }
        ObjectNode retained = JSON.createObjectNode();
        original.fields().forEachRemaining(field -> {
            if (!field.getValue().isTextual()) {
                return;
            }
            String name = field.getKey();
            String text = field.getValue().asText();
            boolean keep;
            if ("tag".equals(key)) {
                keep = TAG_FIELDS.contains(name);
            } else {
                String normalized = name.toLowerCase(Locale.ROOT);
                keep = CORRELATION_HEADERS.contains(normalized)
                        || (normalized.startsWith("x-") && normalized.endsWith("-hook") && event.equalsIgnoreCase(text));
            }
            if (keep) {
                retained.put(name, text);
            }
        });
        envelope.put(key, JSON.writeValueAsString(retained));
    }

    private void record(String outcome, long queuedAt) {
        double millis = (nanoTime.getAsLong() - queuedAt) / 1_000_000.0;
        LOG.info("Endpoint shadow delivery finished, account={}, outcome={}, latencyMs={}", accountId, outcome, millis);
        try {
            Metrics.counter("akto.endpoint.shadow.deliveries", "account.id", accountId.toString(), "outcome", outcome).increment();
        } catch (RuntimeException e) {
            LOG.info("Endpoint shadow metric unavailable, account={}, outcome={}", accountId, outcome);
        }
    }
}
