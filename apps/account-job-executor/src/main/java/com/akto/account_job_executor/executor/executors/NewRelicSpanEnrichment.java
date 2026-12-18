package com.akto.account_job_executor.executor.executors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

final class NewRelicSpanEnrichment {

    enum Source {
        // https://docs.newrelic.com/docs/opentelemetry/best-practices/opentelemetry-best-practices-traces/#otlp-span-mapping
        SPAN_EVENT("SpanEvent", "`trace.id`", "`span.id`",
                "name, `gen_ai.input.messages`, `gen_ai.output.messages`, `gen_ai.tool.name`, "
                        + "`gen_ai.tool.call.arguments`, `gen_ai.tool.call.result`, `gen_ai.request.model`, `gen_ai.response.model`",
                " AND name LIKE 'gen_ai.%'"),
        // https://docs.newrelic.com/attribute-dictionary/?event=LlmChatCompletionMessage
        APM_MESSAGE("LlmChatCompletionMessage", "trace_id", "span_id",
                "id, sequence, role, is_response, content, `response.model`", "");

        final String event;
        final String traceColumn;
        final String spanColumn;
        final String columns;
        final String filter;

        Source(String event, String traceColumn, String spanColumn, String columns, String filter) {
            this.event = event;
            this.traceColumn = traceColumn;
            this.spanColumn = spanColumn;
            this.columns = columns;
            this.filter = filter;
        }
    }

    private static final int SPANS_PER_QUERY = 60;
    private static final List<String> GEN_AI_FIELDS = Arrays.asList("gen_ai.input.messages", "gen_ai.output.messages",
            "gen_ai.tool.name", "gen_ai.tool.call.arguments", "gen_ai.tool.call.result", "gen_ai.request.model", "gen_ai.response.model");

    private NewRelicSpanEnrichment() {}

    static Map<String, ObjectNode> indexSpans(List<JsonNode> spans) {
        Map<String, ObjectNode> byId = new LinkedHashMap<>();
        for (JsonNode row : spans) {
            String traceId = row.path("trace.id").asText();
            String spanId = row.path("id").asText();
            if (!traceId.isEmpty() && !spanId.isEmpty() && row instanceof ObjectNode) {
                byId.putIfAbsent(key(traceId, spanId), (ObjectNode) row);
            }
        }
        return byId;
    }

    static List<String> queries(Source source, Map<String, ObjectNode> spans) {
        List<ObjectNode> rows = spans.values().stream().filter(span -> canFill(source, span)).collect(Collectors.toList());
        List<String> queries = new ArrayList<>();
        for (int offset = 0; offset < rows.size(); offset += SPANS_PER_QUERY) {
            List<ObjectNode> batch = rows.subList(offset, Math.min(rows.size(), offset + SPANS_PER_QUERY));
            Map<String, List<String>> idsByTrace = new LinkedHashMap<>();
            for (ObjectNode span : batch) {
                idsByTrace.computeIfAbsent(span.path("trace.id").asText(), ignored -> new ArrayList<>())
                        .add(NewRelicSpanImport.quote(span.path("id").asText()));
            }
            String predicates = idsByTrace.entrySet().stream().map(entry -> "(" + source.traceColumn + " = "
                    + NewRelicSpanImport.quote(entry.getKey()) + " AND " + source.spanColumn + " IN ("
                    + String.join(",", entry.getValue()) + "))").collect(Collectors.joining(" OR "));
            queries.add("SELECT " + source.traceColumn + " AS traceId, " + source.spanColumn + " AS spanId, "
                    + "timestamp, " + source.columns + " FROM " + source.event + " WHERE (" + predicates + ")" + source.filter);
        }
        return queries;
    }

    private static boolean canFill(Source source, ObjectNode span) {
        String operation = span.path("gen_ai.operation.name").asText();
        if (operation.isEmpty() && missing(span.path("gen_ai.agent.name")) && missing(span.path("gen_ai.agent.id"))
                && missing(span.path("gen_ai.provider.name")) && missing(span.path("gen_ai.system"))) {
            return false;
        }
        boolean tool = "execute_tool".equals(operation);
        boolean missingMessages = missing(span.path("gen_ai.input.messages")) || missing(span.path("gen_ai.output.messages"));
        boolean missingTool = missing(span.path("gen_ai.tool.name")) || missing(span.path("gen_ai.tool.call.arguments"))
                || missing(span.path("gen_ai.tool.call.result"));
        return tool ? source == Source.SPAN_EVENT && missingTool : missingMessages;
    }

    static void apply(Source source, Map<String, ObjectNode> spans, List<JsonNode> rows) {
        Map<String, List<JsonNode>> messages = new HashMap<>();
        rows.sort(Comparator.comparingLong(row -> row.path("timestamp").asLong()));
        for (JsonNode row : rows) {
            String key = key(row.path("traceId").asText(), row.path("spanId").asText());
            ObjectNode span = spans.get(key);
            if (span == null) continue;
            switch (source) {
                case SPAN_EVENT:
                    for (String field : GEN_AI_FIELDS) fill(span, field, row.path(field));
                    break;
                case APM_MESSAGE:
                    messages.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
                    fill(span, "gen_ai.response.model", row.path("response.model"));
                    if (span.path("gen_ai.operation.name").asText().isEmpty()) span.put("gen_ai.operation.name", "chat");
                    break;
            }
        }
        messages.forEach((id, events) -> applyMessages(spans.get(id), events));
    }

    private static void applyMessages(ObjectNode span, List<JsonNode> events) {
        Map<String, JsonNode> unique = new LinkedHashMap<>();
        for (JsonNode event : events) {
            String id = event.path("id").asText();
            if (!id.isEmpty()) unique.putIfAbsent(id, event);
        }
        List<JsonNode> ordered = new ArrayList<>(unique.values());
        ordered.sort(Comparator.comparingInt(event -> event.path("sequence").asInt()));
        StringBuilder input = new StringBuilder();
        StringBuilder output = new StringBuilder();
        for (JsonNode event : ordered) {
            String content = event.path("content").asText();
            if (content.isEmpty()) continue;
            StringBuilder target = event.path("is_response").asBoolean() ? output : input;
            if (target.length() != 0) target.append('\n');
            String role = event.path("role").asText();
            if (!role.isEmpty()) target.append(role).append(": ");
            target.append(content);
        }
        if (input.length() != 0 && missing(span.path("gen_ai.input.messages"))) span.put("gen_ai.input.messages", input.toString());
        if (output.length() != 0 && missing(span.path("gen_ai.output.messages"))) span.put("gen_ai.output.messages", output.toString());
    }

    static void inferNativeOperations(List<JsonNode> spans) {
        for (JsonNode row : spans) {
            if (!(row instanceof ObjectNode) || !missing(row.path("gen_ai.operation.name"))) continue;
            String name = row.path("name").asText().toLowerCase(Locale.ROOT);
            ObjectNode span = (ObjectNode) row;
            if (name.startsWith("llm/agent/")) span.put("gen_ai.operation.name", "invoke_agent");
            else if (name.startsWith("llm/tool/")) span.put("gen_ai.operation.name", "execute_tool");
            else if (name.startsWith("llm/embedding/")) span.put("gen_ai.operation.name", "embeddings");
            else if (name.startsWith("llm/completion/") || name.startsWith("llm/chain/")) span.put("gen_ai.operation.name", "chat");
        }
    }

    private static void fill(ObjectNode span, String field, JsonNode value) {
        if (!missing(value) && missing(span.path(field))) span.set(field, value);
    }

    private static boolean missing(JsonNode value) {
        return value.isMissingNode() || value.isNull() || (value.isTextual() && value.asText().trim().isEmpty());
    }

    private static String key(String traceId, String spanId) {
        return traceId + "\n" + spanId;
    }
}
