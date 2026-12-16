package com.akto.account_job_executor.executor.executors;

import com.akto.account_job_executor.client.CyborgApiClient;
import com.akto.dto.jobs.AccountJob;
import com.akto.jobs.exception.RetryableJobException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_DATA_INGESTION_SERVICE_URL;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_JWT_TOKEN;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_ACCOUNT_ID;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_AGENT;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_CURSOR_MS;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_REGION;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_SERVICE;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_USER_KEY;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONNECTOR_TYPE_NEW_RELIC;

final class NewRelicSpanImport {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType JSON_TYPE = MediaType.parse("application/json");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).callTimeout(20, TimeUnit.SECONDS).build();
    private static final String QUERY = "query($accountId: Int!, $nrql: Nrql!) { actor { account(id: $accountId) { nrql(query: $nrql) { results } } } }";
    private static final String COLUMNS = "`trace.id`, id, `parent.id`, name, timestamp, `duration.ms`, "
            + "`gen_ai.operation.name`, `gen_ai.agent.id`, `gen_ai.agent.name`, `gen_ai.tool.name`, "
            + "`gen_ai.request.model`, `gen_ai.response.model`, `gen_ai.input.messages`, `gen_ai.output.messages`, "
            + "`gen_ai.tool.call.arguments`, `gen_ai.tool.call.result`, `gen_ai.usage.input_tokens`, "
            + "`gen_ai.usage.output_tokens`, `otel.status_code`, error";
    private static final int PAGE_LIMIT = 1000;
    private static final int TRACE_BATCH_SIZE = 20;
    private static final int MAX_SPANS_PER_TRACE = 2000;
    private static final int MAX_REQUESTS = 250;
    private static final int MAX_DISCOVERY_ROWS = 5000;
    private static final long OVERLAP_MS = TimeUnit.MINUTES.toMillis(5);
    private static final long LOOKBACK_MS = TimeUnit.HOURS.toMillis(1);
    private static final long WINDOW_MS = TimeUnit.MINUTES.toMillis(15);

    private final AccountJob job;
    private final int accountId;
    private final String endpoint;
    private final String key;
    private final String service;
    private final String agent;
    private final String serviceFilter;
    private final HttpUrl ingestion;
    private final String ingestionToken;
    private int requestCount;

    NewRelicSpanImport(AccountJob job) {
        this.job = job;
        Map<String, Object> config = job.getConfig();
        this.accountId = Integer.parseInt(required(config, CONFIG_NEW_RELIC_ACCOUNT_ID));
        this.endpoint = endpoint(required(config, CONFIG_NEW_RELIC_REGION));
        this.key = required(config, CONFIG_NEW_RELIC_USER_KEY);
        this.service = required(config, CONFIG_NEW_RELIC_SERVICE);
        Object selectedAgent = config.get(CONFIG_NEW_RELIC_AGENT);
        this.agent = selectedAgent == null ? "" : selectedAgent.toString();
        this.serviceFilter = "(`service.name` = " + quote(service) + " OR (`service.name` IS NULL AND appName = " + quote(service) + "))";
        HttpUrl base = HttpUrl.parse(required(config, CONFIG_DATA_INGESTION_SERVICE_URL));
        if (base == null || !base.username().isEmpty() || !base.password().isEmpty()
                || base.query() != null || base.fragment() != null) {
            throw new IllegalArgumentException("Invalid data ingestion URL");
        }
        this.ingestion = base.newBuilder().addPathSegments("api/ingestData").build();
        this.ingestionToken = required(config, CONFIG_JWT_TOKEN);
    }

    void run() throws Exception {
        long now = System.currentTimeMillis();
        long availableUntil = now - TimeUnit.MINUTES.toMillis(1);
        Object savedCursor = job.getConfig().get(CONFIG_NEW_RELIC_CURSOR_MS);
        long cursor = savedCursor == null ? availableUntil - OVERLAP_MS : Long.parseLong(savedCursor.toString());
        if (cursor >= availableUntil) {
            return;
        }
        long end = Math.min(availableUntil, cursor + WINDOW_MS);
        long start = cursor - OVERLAP_MS;
        String discovery = "SELECT `trace.id` FROM Span WHERE " + serviceFilter
                + " AND (`gen_ai.agent.id` IS NOT NULL OR `gen_ai.agent.name` IS NOT NULL)";
        if (!agent.isEmpty()) {
            discovery += " AND (`gen_ai.agent.id` = " + quote(agent) + " OR `gen_ai.agent.name` = " + quote(agent) + ")";
        }
        Set<String> traces = new LinkedHashSet<>();
        for (JsonNode row : readWindow(discovery, start, end, MAX_DISCOVERY_ROWS)) {
            String id = text(row, "trace.id");
            if (!id.isEmpty()) {
                traces.add(id);
            }
        }
        List<String> traceIds = new ArrayList<>(traces);
        for (int offset = 0; offset < traceIds.size(); offset += TRACE_BATCH_SIZE) {
            List<String> batch = traceIds.subList(offset, Math.min(offset + TRACE_BATCH_SIZE, traceIds.size()));
            String ids = batch.stream().map(NewRelicSpanImport::quote).collect(Collectors.joining(","));
            String detail = "SELECT " + COLUMNS + " FROM Span WHERE " + serviceFilter + " AND `trace.id` IN (" + ids + ")";
            List<JsonNode> spans = readWindow(detail, start - LOOKBACK_MS, Math.min(now, end + LOOKBACK_MS),
                    MAX_SPANS_PER_TRACE * batch.size());
            Map<String, List<JsonNode>> spansByTrace = spans.stream()
                    .collect(Collectors.groupingBy(row -> text(row, "trace.id")));
            for (String traceId : batch) {
                List<JsonNode> traceSpans = spansByTrace.getOrDefault(traceId, Collections.emptyList());
                if (traceSpans.size() > MAX_SPANS_PER_TRACE) {
                    throw new IOException("New Relic trace exceeded the span limit");
                }
                publishAgents(traceId, traceSpans);
            }
            CyborgApiClient.updateJobHeartbeat(job.getId());
        }
        CyborgApiClient.updateJobOrThrow(job.getId(), Collections.<String, Object>singletonMap(
                AccountJob.CONFIG + "." + CONFIG_NEW_RELIC_CURSOR_MS, Long.toString(end)));
    }

    private List<JsonNode> readWindow(String query, long start, long end, int maxRows) throws Exception {
        List<JsonNode> rows = new ArrayList<>();
        readWindow(query, start, end, maxRows, rows);
        return rows;
    }

    private void readWindow(String query, long start, long end, int maxRows, List<JsonNode> rows) throws Exception {
        int limit = Math.min(PAGE_LIMIT, maxRows);
        JsonNode variables = JSON.createObjectNode().put("accountId", accountId)
                .put("nrql", query + " SINCE " + start + " UNTIL " + end + " LIMIT " + limit);
        Map<String, Object> body = new HashMap<>();
        body.put("query", QUERY);
        body.put("variables", variables);
        JsonNode response = post(HttpUrl.parse(endpoint), "API-Key", key, body, true);
        JsonNode results = response.path("data").path("actor").path("account").path("nrql").path("results");
        if (response.hasNonNull("errors") || !results.isArray()) {
            throw new IOException("New Relic did not return span data for the configured account");
        }
        if (results.size() >= limit && end - start > 1) {
            long middle = start + (end - start) / 2;
            readWindow(query, start, middle, maxRows, rows);
            readWindow(query, middle, end, maxRows, rows);
            return;
        }
        if (results.size() >= limit || rows.size() + results.size() > maxRows) {
            throw new IOException("New Relic span import exceeded its row limit. Narrow the service or agent selection");
        }
        results.forEach(rows::add);
    }

    private void publishAgents(String traceId, List<JsonNode> rows) throws Exception {
        Map<String, JsonNode> spans = new LinkedHashMap<>();
        Map<String, List<JsonNode>> children = new HashMap<>();
        for (JsonNode span : rows) {
            String id = text(span, "id");
            if (!id.isEmpty() && spans.putIfAbsent(id, span) == null) {
                children.computeIfAbsent(text(span, "parent.id"), ignored -> new ArrayList<>()).add(span);
            }
        }
        Map<String, List<JsonNode>> agents = new LinkedHashMap<>();
        for (JsonNode span : spans.values()) {
            String id = text(span, "gen_ai.agent.id");
            String name = text(span, "gen_ai.agent.name");
            if ((!id.isEmpty() || !name.isEmpty()) && (agent.isEmpty() || agent.equals(id) || agent.equals(name))) {
                String identity = id.isEmpty() ? name : id;
                agents.computeIfAbsent(identity, ignored -> new ArrayList<>()).add(span);
            }
        }
        for (Map.Entry<String, List<JsonNode>> entry : agents.entrySet()) {
            Map<String, JsonNode> subtree = new LinkedHashMap<>();
            List<JsonNode> queue = new ArrayList<>(entry.getValue());
            for (int i = 0; i < queue.size(); i++) {
                JsonNode span = queue.get(i);
                String id = text(span, "id");
                if (subtree.putIfAbsent(id, span) == null) {
                    queue.addAll(children.getOrDefault(id, Collections.emptyList()));
                }
            }
            JsonNode root = entry.getValue().stream().min(Comparator
                    .comparing((JsonNode row) -> !"invoke_agent".equals(text(row, "gen_ai.operation.name")))
                    .thenComparingLong(row -> row.path("timestamp").asLong())
                    .thenComparing(row -> text(row, "id"))).get();
            publish(traceId, entry.getKey(), root, new ArrayList<>(subtree.values()));
        }
    }

    private void publish(String traceId, String identity, JsonNode root, List<JsonNode> spans) throws Exception {
        String name = text(root, "gen_ai.agent.name");
        String label = name.isEmpty() ? identity : name;
        String assetId = UUID.nameUUIDFromBytes((accountId + "\n" + service + "\n" + identity)
                .getBytes(StandardCharsets.UTF_8)).toString();
        String host = "agent-" + assetId + ".nr-" + accountId + ".newrelic.com";
        String importedId = "newrelic-" + UUID.nameUUIDFromBytes((assetId + "\n" + traceId)
                .getBytes(StandardCharsets.UTF_8));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("id", importedId);
        details.put("sourceTraceId", traceId);
        details.put("rootSpanId", text(root, "id"));
        details.put("agentName", label);
        details.put("spans", spans);
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("gen-ai", "New Relic");
        tags.put("source", CONNECTOR_TYPE_NEW_RELIC);
        tags.put("agent", label);
        tags.put("bot-name", label);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("response", text(root, "gen_ai.output.messages"));
        envelope.put("newRelicTrace", details);
        String serialized = JSON.writeValueAsString(envelope);
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("path", "/agent/run");
        record.put("method", "POST");
        Map<String, String> requestHeaders = new HashMap<>();
        requestHeaders.put("host", host);
        requestHeaders.put("content-type", "application/json");
        record.put("requestHeaders", JSON.writeValueAsString(requestHeaders));
        record.put("responseHeaders", "{\"content-type\":\"application/json\"}");
        record.put("requestPayload", JSON.writeValueAsString(Collections.singletonMap("prompt", text(root, "gen_ai.input.messages"))));
        record.put("responsePayload", serialized);
        record.put("ip", "0.0.0.0");
        record.put("destIp", "0.0.0.0");
        record.put("direction", "1");
        record.put("time", Long.toString(root.path("timestamp").asLong() / 1000L));
        record.put("statusCode", "200");
        record.put("status", "OK");
        record.put("type", "HTTP/1.1");
        record.put("akto_account_id", Integer.toString(job.getAccountId()));
        record.put("akto_vxlan_id", "0");
        record.put("is_pending", "false");
        record.put("source", "MIRRORING");
        record.put("tag", JSON.writeValueAsString(tags));
        record.put("publishToGuardrails", false);
        post(ingestion, "Authorization", ingestionToken, Collections.singletonMap("batchData", Collections.singletonList(record)), false);
    }

    private JsonNode post(HttpUrl url, String header, String credential, Object body, boolean newRelic) throws Exception {
        if (newRelic && ++requestCount > MAX_REQUESTS) {
            throw new IOException("New Relic span import exceeded its request limit. Narrow the service or agent selection");
        }
        String payload = JSON.writeValueAsString(body);
        if (!newRelic && payload.getBytes(StandardCharsets.UTF_8).length > 750000) {
            throw new IOException("New Relic trace exceeds the Akto ingest payload limit");
        }
        Request request = new Request.Builder().url(url).header(header, credential)
                .post(RequestBody.create(payload, JSON_TYPE)).build();
        try (Response response = HTTP.newCall(request).execute()) {
            if (response.code() == 429 || response.code() >= 500) {
                throw new RetryableJobException((newRelic ? "New Relic" : "Akto ingestion") + " returned HTTP " + response.code());
            }
            if (!response.isSuccessful()) {
                throw new IOException((newRelic ? "New Relic" : "Akto ingestion") + " returned HTTP " + response.code());
            }
            ResponseBody responseBody = response.body();
            return newRelic && responseBody != null ? JSON.readTree(responseBody.byteStream()) : JSON.createObjectNode();
        }
    }

    private static String text(JsonNode row, String field) {
        JsonNode value = row.path(field);
        return value.isContainerNode() ? value.toString() : value.asText("");
    }

    private static String required(Map<String, Object> config, String field) {
        Object value = config.get(field);
        if (value == null || value.toString().trim().isEmpty()) {
            throw new IllegalArgumentException("Missing connector configuration: " + field);
        }
        return value.toString().trim();
    }

    private static String quote(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static String endpoint(String region) {
        switch (region) {
            case "us": return "https://api.newrelic.com/graphql";
            case "eu": return "https://api.eu.newrelic.com/graphql";
            case "jp": return "https://api.jp.newrelic.com/graphql";
            default: throw new IllegalArgumentException("Unsupported New Relic region");
        }
    }
}
