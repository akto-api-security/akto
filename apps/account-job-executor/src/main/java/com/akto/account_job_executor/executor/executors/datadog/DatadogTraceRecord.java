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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    /** Text caps tried in turn: a trace that is too big is shrunk before it is given up on. */
    private static final int[] TEXT_CAPS = {MAX_TEXT_CHARS, 4_000, 1_000, 250};
    // Akto's ingest (ImportedTraceIds in akto-mini-2) rejects a longer session id.
    static final int MAX_SESSION_ID_CHARS = 200;
    // Matches the field in JSON, escaped JSON and key=value text; only a full UUID counts, so "None" never groups.
    private static final Pattern THREAD_ID = Pattern.compile("agent_registry_thread_id\\\\*[\"']?\\s*[:=]\\s*\\\\*[\"']?"
            + "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})");
    private static final String SESSION_TAG_PREFIX = "session_id:";
    private static final ObjectMapper JSON = new ObjectMapper();

    private DatadogTraceRecord() {}

    static final class Built {
        final String traceId;
        final String label;
        final Map<String, Object> record;
        /** Longest text field kept; below MAX_TEXT_CHARS means the trace was shrunk to fit the ingest limit. */
        final int textCap;

        Built(String traceId, String label, Map<String, Object> record, int textCap) {
            this.traceId = traceId;
            this.label = label;
            this.record = record;
            this.textCap = textCap;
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
            normalised.add(copy);
            if (isRoot(copy) && (root == null || startMs < root.path("startMs").asLong())) {
                root = copy;
            }
        }
        if (root == null) {
            throw new UnpublishableTraceException("Datadog trace has no root span");
        }
        String mlApp = text(root, "ml_app");
        String rootName = text(root, "name");
        // What Argus shows as the agent and uses as the service id: the ML app, else the root span's name.
        String label = !mlApp.isEmpty() ? mlApp : (!rootName.isEmpty() ? rootName : "datadog-agent");
        // The stored ids keep their original seed (ML app + root span name), so a re-import of a trace updates what is
        // already stored and the change of label does not create second copies.
        String assetId = uuid(accountId + "\n" + mlApp + "\n" + (!rootName.isEmpty() ? rootName : label));
        String importedId = "datadog-" + uuid(assetId + "\n" + traceId);
        String sessionId = sessionId(root, normalised);
        for (int cap : TEXT_CAPS) {
            Built built = assemble(accountId, site, traceId, normalised, root, mlApp, label, importedId, sessionId, cap);
            if (built != null) {
                return built;
            }
        }
        throw new UnpublishableTraceException("Datadog trace exceeds the Akto ingest payload limit");
    }

    /** One record with every text field cut to textCap, or null when it still exceeds the payload limit. */
    private static Built assemble(int accountId, String site, String traceId, ArrayNode normalised, ObjectNode root,
                                  String mlApp, String label, String importedId, String sessionId, int textCap) throws IOException {
        ArrayNode shaped = JSON.createArrayNode();
        ObjectNode shapedRoot = root;
        for (JsonNode span : normalised) {
            ObjectNode copy = ((ObjectNode) span).deepCopy();
            truncateText(copy, textCap);
            shaped.add(copy);
            if (span == root) {
                shapedRoot = copy;
            }
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("id", importedId);
        details.put("sourceTraceId", traceId);
        details.put("rootSpanId", text(shapedRoot, "id"));
        details.put("agentName", label);
        details.put("mlApp", mlApp);
        if (!sessionId.isEmpty()) {
            details.put("sessionId", sessionId);
        }
        details.put("spans", shaped);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("response", outputText(shapedRoot));
        envelope.put(ENVELOPE_KEY, details);

        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("gen-ai", "Datadog");
        tags.put("source", CONNECTOR_TYPE_DATADOG);
        tags.put("agent", label);
        tags.put("bot-name", label);
        Map<String, String> requestHeaders = new HashMap<>();
        requestHeaders.put("host", label + ".dd-" + accountId + "." + site);
        requestHeaders.put("content-type", "application/json");

        Map<String, Object> record = new LinkedHashMap<>();
        record.put("path", "/agent/run");
        record.put("method", "POST");
        record.put("requestHeaders", JSON.writeValueAsString(requestHeaders));
        record.put("responseHeaders", "{\"content-type\":\"application/json\"}");
        record.put("requestPayload", JSON.writeValueAsString(Collections.singletonMap("prompt", promptText(shapedRoot, shaped))));
        record.put("responsePayload", JSON.writeValueAsString(envelope));
        record.put("ip", "0.0.0.0");
        record.put("destIp", "0.0.0.0");
        record.put("direction", "1");
        record.put("time", Long.toString(shapedRoot.path("startMs").asLong() / 1000L));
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
            return null;
        }
        return new Built(traceId, label, record, textCap);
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
        // Agent Registry runs carry their conversation in the input, not as a Datadog session.
        if (id.isEmpty()) id = threadId(root);
        for (int i = 0; id.isEmpty() && i < spans.size(); i++) {
            id = threadId(spans.get(i));
        }
        return id;
    }

    private static String threadId(JsonNode span) {
        Matcher matcher = THREAD_ID.matcher(span.toString());
        return matcher.find() ? matcher.group(1) : "";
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

    /** The root's own input; a root usually has none, so then the input of the first span below it that has one. */
    static String promptText(JsonNode root, ArrayNode spans) {
        String own = inputText(root);
        if (!own.isEmpty()) {
            return own;
        }
        long earliest = Long.MAX_VALUE;
        String found = "";
        for (JsonNode span : spans) {
            boolean tool = "tool".equalsIgnoreCase(text(span, "span_kind"));
            String text = span == root || tool ? "" : inputText(span);
            long start = span.path("startMs").asLong();
            if (!text.isEmpty() && start < earliest) {
                earliest = start;
                found = text;
            }
        }
        return found;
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

    private static void truncateText(JsonNode node, int cap) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            for (Iterator<Map.Entry<String, JsonNode>> it = object.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> field = it.next();
                if (field.getValue().isTextual() && field.getValue().asText().length() > cap) {
                    field.setValue(new TextNode(field.getValue().asText().substring(0, cap) + "...[truncated]"));
                } else {
                    truncateText(field.getValue(), cap);
                }
            }
        } else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) {
                JsonNode item = array.get(i);
                if (item.isTextual() && item.asText().length() > cap) {
                    array.set(i, new TextNode(item.asText().substring(0, cap) + "...[truncated]"));
                } else {
                    truncateText(item, cap);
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
