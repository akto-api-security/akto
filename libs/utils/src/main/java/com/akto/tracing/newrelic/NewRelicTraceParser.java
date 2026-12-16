package com.akto.tracing.newrelic;

import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import com.akto.tracing.TraceParseResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.stream.Collectors;

public final class NewRelicTraceParser {

    public static final String SOURCE = "NEW_RELIC";
    public static final String PAYLOAD_KEY = "newRelicTrace";
    private static final ObjectMapper JSON = new ObjectMapper();

    private NewRelicTraceParser() {}

    public static TraceParseResult parse(String payload, int collectionId) throws IOException {
        JsonNode data = JSON.readTree(payload).path(PAYLOAD_KEY);
        String traceId = data.path("id").asText();
        String agent = data.path("agentName").asText();
        if (!traceId.matches("newrelic-[a-f0-9-]{36}") || agent.isEmpty() || !data.path("spans").isArray()) {
            throw new IOException("Invalid New Relic trace payload");
        }
        Map<String, JsonNode> records = new LinkedHashMap<>();
        for (JsonNode row : data.path("spans")) {
            String id = row.path("id").asText();
            if (!id.isEmpty() && row.path("timestamp").asLong() > 0) {
                records.putIfAbsent(id, row);
            }
        }
        String rootId = data.path("rootSpanId").asText();
        if (!records.containsKey(rootId)) {
            throw new IOException("Missing New Relic root span");
        }
        Map<String, List<String>> children = new HashMap<>();
        List<String> roots = new ArrayList<>();
        roots.add(rootId);
        for (Map.Entry<String, JsonNode> entry : records.entrySet()) {
            String id = entry.getKey();
            if (id.equals(rootId)) {
                continue;
            }
            String parent = entry.getValue().path("parent.id").asText();
            if (!parent.equals(id) && records.containsKey(parent)) {
                children.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(id);
            } else {
                roots.add(id);
            }
        }
        Map<String, Integer> depths = new HashMap<>();
        Queue<String> queue = new ArrayDeque<>(roots);
        roots.forEach(id -> depths.put(id, 0));
        while (!queue.isEmpty()) {
            String parent = queue.remove();
            for (String child : children.getOrDefault(parent, Collections.emptyList())) {
                if (depths.putIfAbsent(child, depths.get(parent) + 1) == null) {
                    queue.add(child);
                }
            }
        }

        List<Span> spans = new ArrayList<>();
        int inputTokens = 0;
        int outputTokens = 0;
        boolean failed = false;
        for (Map.Entry<String, JsonNode> entry : records.entrySet()) {
            String id = entry.getKey();
            JsonNode row = entry.getValue();
            String parent = row.path("parent.id").asText();
            int depth = depths.getOrDefault(id, 0);
            long start = row.path("timestamp").asLong();
            String statusCode = row.path("otel.status_code").asText();
            boolean error = row.path("error").asBoolean(false) || "ERROR".equalsIgnoreCase(statusCode)
                    || "2".equals(statusCode);
            failed |= error;
            String name = firstText(row, "gen_ai.tool.name", "name");
            Span span = Span.builder()
                    .id(traceId + ":" + id)
                    .traceId(traceId)
                    .parentSpanId(depth > 0 ? traceId + ":" + parent : null)
                    .depth(depth)
                    .name(name.isEmpty() ? row.path("gen_ai.operation.name").asText("Span") : name)
                    .spanKind(id.equals(rootId) ? "agent" : spanKind(row))
                    .startTimeMillis(start)
                    .endTimeMillis(start + Math.max(0L, Math.round(row.path("duration.ms").asDouble())))
                    .status(error ? "error" : "success")
                    .modelName(firstText(row, "gen_ai.response.model", "gen_ai.request.model"))
                    .input(content(row, "gen_ai.input.messages", "gen_ai.tool.call.arguments"))
                    .output(content(row, "gen_ai.output.messages", "gen_ai.tool.call.result"))
                    .build();
            spans.add(span);
            if ("llm".equals(span.getSpanKind())) {
                inputTokens += Math.max(0, row.path("gen_ai.usage.input_tokens").asInt());
                outputTokens += Math.max(0, row.path("gen_ai.usage.output_tokens").asInt());
            }
        }
        JsonNode root = records.get(rootId);
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", SOURCE);
        metadata.put("sourceTraceId", data.path("sourceTraceId").asText());
        Trace trace = Trace.builder().id(traceId).rootSpanId(traceId + ":" + rootId)
                .name(root.path("name").asText(agent)).aiAgentName(agent).apiCollectionId(collectionId)
                .startTimeMillis(spans.stream().mapToLong(Span::getStartTimeMillis).min().orElse(0))
                .endTimeMillis(spans.stream().mapToLong(Span::getEndTimeMillis).max().orElse(0))
                .status(failed ? "error" : "success").totalSpans(spans.size())
                .totalTokens(inputTokens + outputTokens).totalInputTokens(inputTokens).totalOutputTokens(outputTokens)
                .rootInput(content(root, "gen_ai.input.messages", "gen_ai.tool.call.arguments"))
                .rootOutput(content(root, "gen_ai.output.messages", "gen_ai.tool.call.result"))
                .metadata(metadata).spanIds(spans.stream().map(Span::getId).collect(Collectors.toList())).build();
        return TraceParseResult.builder().trace(trace).spans(spans).build();
    }

    private static String spanKind(JsonNode row) {
        switch (row.path("gen_ai.operation.name").asText()) {
            case "invoke_agent": return "agent";
            case "execute_tool": return "tool";
            case "chat":
            case "text_completion":
            case "generate_content": return "llm";
            case "embeddings": return "embedding";
            case "retrieval": return "rag";
            default: return "unknown";
        }
    }

    private static String firstText(JsonNode row, String preferred, String fallback) {
        String value = row.path(preferred).asText();
        return value.isEmpty() ? row.path(fallback).asText() : value;
    }

    private static Map<String, Object> content(JsonNode row, String messages, String tool) {
        Map<String, Object> content = new LinkedHashMap<>();
        putContent(content, "messages", row.path(messages));
        putContent(content, "tool", row.path(tool));
        return content;
    }

    private static void putContent(Map<String, Object> content, String key, JsonNode value) {
        if (!value.isMissingNode() && !value.isNull()) {
            content.put(key, value.isTextual() ? value.asText() : value.toString());
        }
    }
}
