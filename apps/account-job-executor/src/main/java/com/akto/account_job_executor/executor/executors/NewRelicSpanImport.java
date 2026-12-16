package com.akto.account_job_executor.executor.executors;

import com.akto.account_job_executor.client.CyborgApiClient;
import com.akto.dto.jobs.AccountJob;
import com.akto.jobs.exception.RetryableJobException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_BACKFILL_CURSOR_MS;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_CURSOR_MS;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_REGION;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_SERVICE;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONFIG_NEW_RELIC_USER_KEY;
import static com.akto.jobs.executors.AIAgentConnectorConstants.CONNECTOR_TYPE_NEW_RELIC;
import static com.akto.jobs.executors.AIAgentConnectorUtils.getDataIngestionEndpoint;

final class NewRelicSpanImport {

    private static final Logger LOGGER = LoggerFactory.getLogger(NewRelicSpanImport.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType JSON_TYPE = MediaType.parse("application/json");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).callTimeout(20, TimeUnit.SECONDS).build();
    private static final String QUERY = "query($accountId: Int!, $nrql: Nrql!) { actor { account(id: $accountId) { nrql(query: $nrql) { results } } } }";
    private static final String COLUMNS = "`trace.id`, id, `parent.id`, name, timestamp, `duration.ms`, `service.name`, appName, "
            + "`gen_ai.provider.name`, `gen_ai.system`, "
            + "`gen_ai.operation.name`, `gen_ai.agent.id`, `gen_ai.agent.name`, `gen_ai.tool.name`, "
            + "`gen_ai.request.model`, `gen_ai.response.model`, `gen_ai.input.messages`, `gen_ai.output.messages`, "
            + "`gen_ai.tool.call.arguments`, `gen_ai.tool.call.result`, `gen_ai.usage.input_tokens`, "
            + "`gen_ai.usage.output_tokens`, `otel.status_code`, error";
    private static final int PAGE_LIMIT = 1000;
    private static final int TRACE_BATCH_SIZE = 20;
    private static final int MAX_SPANS_PER_TRACE = 2000;
    private static final int MAX_REQUESTS = 250;
    private static final int MAX_DISCOVERY_ROWS = 5000;
    private static final int MAX_ENRICHMENT_ROWS = 6000;
    private static final int BACKFILL_PAGE_LIMIT = 200;
    private static final int MAX_BACKFILL_WINDOWS = 8;
    private static final long OVERLAP_MS = TimeUnit.MINUTES.toMillis(5);
    private static final long LOOKBACK_MS = TimeUnit.HOURS.toMillis(1);
    private static final long WINDOW_MS = TimeUnit.MINUTES.toMillis(15);
    private static final long BACKFILL_LOOKBACK_MS = TimeUnit.DAYS.toMillis(30);
    private static final long BACKFILL_WINDOW_MS = TimeUnit.HOURS.toMillis(12);
    private static final long BACKFILL_BUDGET_NS = TimeUnit.SECONDS.toNanos(45);
    private static final long HEARTBEAT_INTERVAL_NS = TimeUnit.SECONDS.toNanos(30);

    private final AccountJob job;
    private final int accountId;
    private final String endpoint;
    private final String key;
    private final String configuredService;
    private final String agent;
    private final HttpUrl ingestion;
    private final String ingestionToken;
    private int requestCount;
    private long lastHeartbeat = System.nanoTime();

    NewRelicSpanImport(AccountJob job) {
        this.job = job;
        Map<String, Object> config = job.getConfig();
        this.accountId = Integer.parseInt(required(config, CONFIG_NEW_RELIC_ACCOUNT_ID));
        this.endpoint = endpoint(required(config, CONFIG_NEW_RELIC_REGION));
        this.key = required(config, CONFIG_NEW_RELIC_USER_KEY);
        this.configuredService = optional(config, CONFIG_NEW_RELIC_SERVICE);
        Object selectedAgent = config.get(CONFIG_NEW_RELIC_AGENT);
        this.agent = selectedAgent == null ? "" : selectedAgent.toString();
        this.ingestion = getDataIngestionEndpoint(required(config, CONFIG_DATA_INGESTION_SERVICE_URL));
        if (this.ingestion == null) {
            throw new IllegalArgumentException("Invalid data ingestion URL");
        }
        this.ingestionToken = required(config, CONFIG_JWT_TOKEN);
    }

    void run() throws Exception {
        long now = System.currentTimeMillis();
        long availableUntil = now - TimeUnit.MINUTES.toMillis(1);
        String discovery = "SELECT `trace.id`, `service.name`, appName FROM Span WHERE " + discoveryFilter();
        if (!configuredService.isEmpty()) discovery += " AND " + serviceFilter(configuredService);
        pollRecent(discovery, availableUntil, now);
        backfill(discovery, availableUntil, now);
    }

    private void pollRecent(String discovery, long availableUntil, long now) throws Exception {
        Object savedCursor = job.getConfig().get(CONFIG_NEW_RELIC_CURSOR_MS);
        long cursor = savedCursor == null ? availableUntil - OVERLAP_MS : Long.parseLong(savedCursor.toString());
        if (cursor >= availableUntil) {
            return;
        }
        long end = Math.min(availableUntil, cursor + WINDOW_MS);
        long start = cursor - OVERLAP_MS;
        importDiscoveredSpans(readWindow(discovery, start, end, MAX_DISCOVERY_ROWS),
                start - LOOKBACK_MS, Math.min(now, end + LOOKBACK_MS));
        saveCursor(CONFIG_NEW_RELIC_CURSOR_MS, end);
    }

    private void backfill(String discovery, long availableUntil, long now) throws Exception {
        long createdAt = TimeUnit.SECONDS.toMillis(job.getCreatedAt());
        if (createdAt <= 0) {
            return;
        }
        long oldest = createdAt - BACKFILL_LOOKBACK_MS;
        Object savedCursor = job.getConfig().get(CONFIG_NEW_RELIC_BACKFILL_CURSOR_MS);
        long end = savedCursor == null ? Math.min(createdAt, availableUntil) : Long.parseLong(savedCursor.toString());
        long previousEnd = end;
        long deadline = System.nanoTime() + BACKFILL_BUDGET_NS;

        for (int i = 0; i < MAX_BACKFILL_WINDOWS && end > oldest
                && System.nanoTime() < deadline && requestCount < MAX_REQUESTS / 2; i++) {
            end = importBackfillWindow(discovery, Math.max(oldest, end - BACKFILL_WINDOW_MS), end, oldest, now);
            saveCursor(CONFIG_NEW_RELIC_BACKFILL_CURSOR_MS, end);
        }
        if (end < previousEnd) {
            LOGGER.info("New Relic backfill for job {} checked {} to {}, complete={}", job.getId(),
                    Instant.ofEpochMilli(end), Instant.ofEpochMilli(previousEnd), end <= oldest);
        }
    }

    private long importBackfillWindow(String discovery, long start, long end, long oldest, long now) throws Exception {
        JsonNode page = readPage(discovery, start, end, BACKFILL_PAGE_LIMIT);
        while (page.size() >= BACKFILL_PAGE_LIMIT && end - start > 1) {
            start += (end - start) / 2;
            page = readPage(discovery, start, end, BACKFILL_PAGE_LIMIT);
        }
        Iterable<JsonNode> spans = page.size() < BACKFILL_PAGE_LIMIT
                ? page : readWindow(discovery, start, end, MAX_DISCOVERY_ROWS);
        importDiscoveredSpans(spans, Math.max(oldest, start - LOOKBACK_MS), Math.min(now, end + LOOKBACK_MS));
        return start;
    }

    private void saveCursor(String field, long cursor) throws IOException {
        CyborgApiClient.updateJobOrThrow(job.getId(), Collections.<String, Object>singletonMap(
                AccountJob.CONFIG + "." + field, Long.toString(cursor)));
    }

    private void importDiscoveredSpans(Iterable<JsonNode> spans, long start, long end) throws Exception {
        Map<String, Set<String>> traceIdsByService = new LinkedHashMap<>();
        for (JsonNode row : spans) {
            String id = text(row, "trace.id");
            String service = serviceName(row);
            if (!id.isEmpty() && !service.isEmpty()) {
                traceIdsByService.computeIfAbsent(service, ignored -> new LinkedHashSet<>()).add(id);
            }
        }
        List<TraceTarget> targets = new ArrayList<>();
        traceIdsByService.forEach((service, ids) -> ids.forEach(id -> targets.add(new TraceTarget(service, id))));
        for (int offset = 0; offset < targets.size(); offset += TRACE_BATCH_SIZE) {
            List<TraceTarget> batch = targets.subList(offset, Math.min(offset + TRACE_BATCH_SIZE, targets.size()));
            importBatch(batch, start, end);
        }
    }

    private void importBatch(List<TraceTarget> batch, long start, long end) throws Exception {
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        batch.forEach(target -> grouped.computeIfAbsent(target.service, ignored -> new ArrayList<>()).add(quote(target.traceId)));
        String scopes = grouped.entrySet().stream().map(entry -> "(" + serviceFilter(entry.getKey())
                + " AND `trace.id` IN (" + String.join(",", entry.getValue()) + "))").collect(Collectors.joining(" OR "));
        List<JsonNode> spans = readWindow("SELECT " + COLUMNS + " FROM Span WHERE (" + scopes + ")", start, end,
                MAX_SPANS_PER_TRACE * batch.size());
        NewRelicSpanEnrichment.inferNativeOperations(spans);
        Map<String, List<JsonNode>> byTraceAndService = spans.stream()
                .collect(Collectors.groupingBy(row -> serviceName(row) + "\n" + text(row, "trace.id")));
        List<AgentRun> runs = new ArrayList<>();
        for (TraceTarget target : batch) {
            List<JsonNode> traceSpans = byTraceAndService.getOrDefault(target.service + "\n" + target.traceId, Collections.emptyList());
            if (traceSpans.size() > MAX_SPANS_PER_TRACE) {
                throw new IOException("New Relic trace exceeded the span limit");
            }
            runs.addAll(collectAgents(target, traceSpans));
        }
        List<JsonNode> importedSpans = runs.stream().flatMap(run -> run.spans.stream()).collect(Collectors.toList());
        Map<String, ObjectNode> byId = NewRelicSpanEnrichment.indexSpans(importedSpans);
        for (NewRelicSpanEnrichment.Source source : NewRelicSpanEnrichment.Source.values()) {
            for (String query : NewRelicSpanEnrichment.queries(source, byId)) {
                try {
                    NewRelicSpanEnrichment.apply(source, byId, readWindow(query, start, end, MAX_ENRICHMENT_ROWS));
                } catch (NrqlQueryException e) {
                    LOGGER.warn("New Relic trace enrichment could not read {} for job {}", source.event, job.getId());
                    break;
                }
            }
        }
        for (AgentRun run : runs) {
            publish(run.target, run.identity, run.label, run.root, run.spans);
        }
    }

    private String discoveryFilter() {
        if (!agent.isEmpty()) {
            return "(`gen_ai.agent.id` = " + quote(agent) + " OR `gen_ai.agent.name` = " + quote(agent) + ")";
        }
        String tagged = "`gen_ai.agent.id` IS NOT NULL OR `gen_ai.agent.name` IS NOT NULL";
        // https://docs.newrelic.com/docs/ai-monitoring/opentelemetry-ai-monitoring/#verify-that-your-data-is-arriving
        // https://github.com/newrelic/newrelic-python-agent/blob/main/newrelic/hooks/mlmodel_langchain.py#L832-L855
        return "(" + tagged + " OR `gen_ai.operation.name` IS NOT NULL OR `gen_ai.provider.name` IS NOT NULL"
                + " OR `gen_ai.system` IS NOT NULL OR name LIKE 'Llm/%')";
    }

    private static String serviceFilter(String service) {
        return "(`service.name` = " + quote(service) + " OR (`service.name` IS NULL AND appName = " + quote(service) + "))";
    }

    private static String serviceName(JsonNode span) {
        String service = text(span, "service.name");
        return service.isEmpty() ? text(span, "appName") : service;
    }

    private List<JsonNode> readWindow(String query, long start, long end, int maxRows) throws Exception {
        List<JsonNode> rows = new ArrayList<>();
        readWindow(query, start, end, maxRows, rows);
        return rows;
    }

    private void readWindow(String query, long start, long end, int maxRows, List<JsonNode> rows) throws Exception {
        int limit = Math.min(PAGE_LIMIT, maxRows);
        JsonNode results = readPage(query, start, end, limit);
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

    private JsonNode readPage(String query, long start, long end, int limit) throws Exception {
        JsonNode variables = JSON.createObjectNode().put("accountId", accountId)
                .put("nrql", query + " SINCE " + start + " UNTIL " + end + " LIMIT " + limit);
        Map<String, Object> body = new HashMap<>();
        body.put("query", QUERY);
        body.put("variables", variables);
        JsonNode response = post(HttpUrl.parse(endpoint), "API-Key", key, body, true);
        JsonNode results = response.path("data").path("actor").path("account").path("nrql").path("results");
        if (response.hasNonNull("errors") || !results.isArray()) {
            throw new NrqlQueryException();
        }
        return results;
    }

    private static final class NrqlQueryException extends IOException {
        NrqlQueryException() {
            super("New Relic did not return NRQL results for the selected account");
        }
    }

    private List<AgentRun> collectAgents(TraceTarget target, List<JsonNode> rows) {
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
        List<AgentRun> runs = new ArrayList<>();
        if (agents.isEmpty() && agent.isEmpty() && !spans.isEmpty()) {
            JsonNode root = spans.values().stream().min(Comparator
                    .comparing((JsonNode row) -> spans.containsKey(text(row, "parent.id")))
                    .thenComparingLong(row -> row.path("timestamp").asLong())
                    .thenComparing(row -> text(row, "id"))).get();
            runs.add(new AgentRun(target, "service:" + target.service, target.service, root, new ArrayList<>(spans.values())));
            return runs;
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
            String name = text(root, "gen_ai.agent.name");
            runs.add(new AgentRun(target, entry.getKey(), name.isEmpty() ? entry.getKey() : name,
                    root, new ArrayList<>(subtree.values())));
        }
        return runs;
    }

    private static final class TraceTarget {
        final String service;
        final String traceId;

        TraceTarget(String service, String traceId) {
            this.service = service;
            this.traceId = traceId;
        }
    }

    private static final class AgentRun {
        final TraceTarget target;
        final String identity;
        final String label;
        final JsonNode root;
        final List<JsonNode> spans;

        AgentRun(TraceTarget target, String identity, String label, JsonNode root, List<JsonNode> spans) {
            this.target = target;
            this.identity = identity;
            this.label = label;
            this.root = root;
            this.spans = spans;
        }
    }

    private void publish(TraceTarget target, String identity, String label, JsonNode root, List<JsonNode> spans) throws Exception {
        String traceId = target.traceId;
        String assetId = UUID.nameUUIDFromBytes((accountId + "\n" + target.service + "\n" + identity)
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
        record.put("request_guardrails", "false");
        record.put("response_guardrails", "false");
        Map<String, Object> batch = new HashMap<>();
        batch.put("batchData", Collections.singletonList(record));
        batch.put("skipThreat", true);
        post(ingestion, "Authorization", ingestionToken, batch, false);
    }

    private JsonNode post(HttpUrl url, String header, String credential, Object body, boolean newRelic) throws Exception {
        long now = System.nanoTime();
        if (now - lastHeartbeat >= HEARTBEAT_INTERVAL_NS) {
            CyborgApiClient.updateJobHeartbeat(job.getId());
            lastHeartbeat = now;
        }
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
            if (responseBody == null) return JSON.createObjectNode();
            JsonNode result = JSON.readTree(responseBody.byteStream());
            if (!newRelic && result != null && result.has("results")) {
                throw new IOException("The Akto account host returned a guardrails validation response instead of a data ingestion receipt");
            }
            return result == null ? JSON.createObjectNode() : result;
        }
    }

    private static String text(JsonNode row, String field) {
        JsonNode value = row.path(field);
        return value.isContainerNode() ? value.toString() : value.asText("");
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

    static String quote(String value) {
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
