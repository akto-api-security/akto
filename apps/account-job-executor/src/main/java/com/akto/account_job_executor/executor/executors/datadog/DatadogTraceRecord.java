package com.akto.account_job_executor.executor.executors.datadog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.akto.jobs.executors.AIAgentConnectorConstants.CONNECTOR_TYPE_DATADOG;

/**
 * Turns the spans of one Datadog LLM Observability trace into the traffic record that the mini-runtime's
 * DatadogTraceParser reads (envelope key "datadogTrace"). Pure: no I/O, so every rule here is unit-tested.
 * Time units are fixed here, so the runtime never has to guess them.
 */
final class DatadogTraceRecord {

    static final String ENVELOPE_KEY = "datadogTrace";
    static final int MAX_PAYLOAD_BYTES = 750_000;
    static final int MAX_TEXT_CHARS = 16_000;
    static final int MAX_SESSION_ID_CHARS = 256;
    private static final String SESSION_TAG_PREFIX = "session_id:";
    private static final ObjectMapper JSON = new ObjectMapper();

    private DatadogTraceRecord() {}

    static final class Built {
        final String traceId;
        final String label;
        final Map<String, Object> record;

        Built(String traceId, String label, Map<String, Object> record) {
            this.traceId = traceId;
            this.label = label;
            this.record = record;
        }
    }

    /** The record is too big for the ingest path, or its trace has no root span. Thrown so the caller counts it. */
    static final class UnpublishableTraceException extends IOException {
        UnpublishableTraceException(String message) {
            super(message);
        }
    }

    static Built build(int accountId, String site, String traceId, List<JsonNode> spans) throws IOException {
        ArrayNode normalised = JSON.createArrayNode();
        ObjectNode root = null;
        for (JsonNode span : spans) {
            String id = text(span, "span_id");
            long startMs = toEpochMillis(span.path("start_ns").asLong(0));
            if (id.isEmpty() || startMs <= 0) {
                continue;
            }
            ObjectNode copy = span.deepCopy();
            copy.put("id", id);
            copy.put("startMs", startMs);
            copy.put("durationMs", Math.max(0d, span.path("duration").asDouble(0)) / 1_000_000d);
            hoistMeta(copy);
            truncateText(copy.path("input"));
            truncateText(copy.path("output"));
            normalised.add(copy);
            if (isRoot(copy) && (root == null || startMs < root.path("startMs").asLong())) {
                root = copy;
            }
        }
        if (root == null) {
            throw new UnpublishableTraceException("Datadog trace has no root span");
        }
        String mlApp = text(root, "ml_app");
        String label = text(root, "name");
        if (label.isEmpty()) label = mlApp.isEmpty() ? "datadog-agent" : mlApp;
        String assetId = uuid(accountId + "\n" + mlApp + "\n" + label);
        String importedId = "datadog-" + uuid(assetId + "\n" + traceId);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("id", importedId);
        details.put("sourceTraceId", traceId);
        details.put("rootSpanId", text(root, "id"));
        details.put("agentName", label);
        details.put("mlApp", mlApp);
        String sessionId = sessionId(root, normalised);
        if (!sessionId.isEmpty()) {
            details.put("sessionId", sessionId);
        }
        details.put("spans", normalised);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("response", outputText(root));
        envelope.put(ENVELOPE_KEY, details);

        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("gen-ai", "Datadog");
        tags.put("source", CONNECTOR_TYPE_DATADOG);
        tags.put("agent", label);
        tags.put("bot-name", label);
        Map<String, String> requestHeaders = new HashMap<>();
        requestHeaders.put("host", "agent-" + assetId + ".dd-" + accountId + "." + site);
        requestHeaders.put("content-type", "application/json");

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("path", "/agent/run");
        record.put("method", "POST");
        record.put("requestHeaders", JSON.writeValueAsString(requestHeaders));
        record.put("responseHeaders", "{\"content-type\":\"application/json\"}");
        record.put("requestPayload", JSON.writeValueAsString(Collections.singletonMap("prompt", inputText(root))));
        record.put("responsePayload", JSON.writeValueAsString(envelope));
        record.put("ip", "0.0.0.0");
        record.put("destIp", "0.0.0.0");
        record.put("direction", "1");
        record.put("time", Long.toString(root.path("startMs").asLong() / 1000L));
        record.put("statusCode", "200");
        record.put("status", "OK");
        record.put("type", "HTTP/1.1");
        record.put("akto_account_id", Integer.toString(accountId));
        record.put("akto_vxlan_id", "0");
        record.put("is_pending", "false");
        record.put("source", "MIRRORING");
        record.put("tag", JSON.writeValueAsString(tags));
        record.put("contextSource", "AGENTIC");
        int size = record.get("responsePayload").toString().getBytes(StandardCharsets.UTF_8).length
                + record.get("requestPayload").toString().getBytes(StandardCharsets.UTF_8).length;
        if (size > MAX_PAYLOAD_BYTES) {
            throw new UnpublishableTraceException("Datadog trace exceeds the Akto ingest payload limit");
        }
        return new Built(traceId, label, record);
    }

    /**
     * Datadog's docs show span_kind, input, output, model_name and metrics both at the top level of a span and
     * under "meta" (the query syntax is @meta.span.kind). The runtime parser reads the top level, so a span that
     * only has them under "meta" is copied up here; a top-level value always wins. Without this every span of such
     * a trace would import as an unknown kind with no tool calls, tokens or text.
     */
    static void hoistMeta(ObjectNode span) {
        JsonNode meta = span.path("meta");
        if (!meta.isObject()) {
            return;
        }
        if (isEmpty(span.path("span_kind"))) {
            JsonNode kind = meta.path("span.kind");
            if (isEmpty(kind)) kind = meta.path("span").path("kind");
            if (isEmpty(kind)) kind = meta.path("span_kind");
            if (!isEmpty(kind)) span.set("span_kind", kind);
        }
        for (String field : new String[]{"input", "output", "model_name", "metrics"}) {
            if (isEmpty(span.path(field)) && !isEmpty(meta.path(field))) {
                span.set(field, meta.path(field).deepCopy());
            }
        }
    }

    /**
     * Datadog's session id for the trace: the root span's, else the first span that has one. It is the span's
     * session_id field when present, otherwise its "session_id:" tag (OTLP spans carry it as a tag). Empty when
     * the trace has no session, so the runtime falls back to one session per trace.
     */
    static String sessionId(ObjectNode root, ArrayNode spans) {
        String id = sessionIdOf(root);
        for (int i = 0; id.isEmpty() && i < spans.size(); i++) {
            id = sessionIdOf(spans.get(i));
        }
        return id;
    }

    private static String sessionIdOf(JsonNode span) {
        String id = text(span, "session_id");
        for (JsonNode tag : span.path("tags")) {
            String value = tag.asText("");
            if (id.isEmpty() && value.startsWith(SESSION_TAG_PREFIX)) {
                id = value.substring(SESSION_TAG_PREFIX.length()).trim();
            }
        }
        return id.length() > MAX_SESSION_ID_CHARS ? id.substring(0, MAX_SESSION_ID_CHARS) : id;
    }

    private static boolean isEmpty(JsonNode node) {
        return node.isMissingNode() || node.isNull() || (node.isTextual() && node.asText().trim().isEmpty());
    }

    /** Datadog documents start_ns as nanoseconds; the magnitude check keeps a different unit from producing garbage times. */
    static long toEpochMillis(long value) {
        if (value <= 0) return 0;
        if (value >= 100_000_000_000_000_000L) return value / 1_000_000L; // nanoseconds
        if (value >= 100_000_000_000_000L) return value / 1_000L;         // microseconds
        if (value >= 100_000_000_000L) return value;                      // milliseconds
        return value * 1000L;                                             // seconds
    }

    /** Datadog marks a root span with the parent id "undefined". */
    static boolean isRoot(JsonNode span) {
        String parent = text(span, "parent_id");
        return parent.isEmpty() || "undefined".equals(parent);
    }

    static String inputText(JsonNode span) {
        return content(span.path("input"), "user");
    }

    static String outputText(JsonNode span) {
        return content(span.path("output"), "assistant");
    }

    private static String content(JsonNode io, String role) {
        String value = text(io, "value");
        if (!value.isEmpty()) return value;
        JsonNode messages = io.path("messages");
        String lastAny = "";
        for (int i = messages.size() - 1; i >= 0; i--) {
            String body = text(messages.get(i), "content");
            if (body.isEmpty()) continue;
            if (role.equals(messages.get(i).path("role").asText())) return body;
            if (lastAny.isEmpty()) lastAny = body;
        }
        return lastAny;
    }

    private static void truncateText(JsonNode node) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            for (Iterator<Map.Entry<String, JsonNode>> it = object.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> field = it.next();
                if (field.getValue().isTextual() && field.getValue().asText().length() > MAX_TEXT_CHARS) {
                    field.setValue(new TextNode(field.getValue().asText().substring(0, MAX_TEXT_CHARS) + "...[truncated]"));
                } else {
                    truncateText(field.getValue());
                }
            }
        } else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                JsonNode item = array.get(i);
                if (item.isTextual() && item.asText().length() > MAX_TEXT_CHARS) {
                    array.set(i, new TextNode(item.asText().substring(0, MAX_TEXT_CHARS) + "...[truncated]"));
                } else {
                    truncateText(item);
                }
            }
        }
    }

    private static String uuid(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return "";
        return value.isContainerNode() ? value.toString() : value.asText("").trim();
    }
}
