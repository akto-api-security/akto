package com.akto.tracing.datadog;

import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import com.akto.dto.tracing.TracingConstants.SpanKind;
import com.akto.tracing.TraceParseResult;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;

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

/**
 * Parses the {@code datadogTrace} envelope published by the Datadog LLM Observability import
 * (account-job-executor). Times arrive already normalised to epoch milliseconds ({@code startMs},
 * {@code durationMs}); this class never guesses units.
 */
public final class DatadogTraceParser {

    public static final String SOURCE = "DATADOG";
    public static final String PAYLOAD_KEY = "datadogTrace";
    /** Trace metadata key for Datadog's session id; the Sessions view groups on it. */
    public static final String SESSION_ID_KEY = "sessionId";
    /** Set on a root whose prompt was taken from a child span, to the id of that span. */
    static final String PROMPT_FROM_KEY = "promptFromSpanId";
    private static final ObjectMapper JSON = new ObjectMapper();

    private DatadogTraceParser() {}

    public static TraceParseResult parse(String payload, int collectionId) throws IOException {
        JsonNode data = JSON.readTree(payload).path(PAYLOAD_KEY);
        String traceId = data.path("id").asText();
        String agent = data.path("agentName").asText();
        if (!traceId.matches("datadog-[a-f0-9-]{36}") || agent.isEmpty() || !data.path("spans").isArray()) {
            throw new IOException("Invalid Datadog trace payload");
        }
        Map<String, JsonNode> records = new LinkedHashMap<>();
        for (JsonNode row : data.path("spans")) {
            String id = row.path("id").asText();
            if (!id.isEmpty() && row.path("startMs").asLong() > 0) {
                records.putIfAbsent(id, row);
            }
        }
        String rootId = data.path("rootSpanId").asText();
        if (!records.containsKey(rootId)) {
            throw new IOException("Missing Datadog root span");
        }
        Map<String, List<String>> children = new HashMap<>();
        List<String> roots = new ArrayList<>();
        roots.add(rootId);
        for (Map.Entry<String, JsonNode> entry : records.entrySet()) {
            String id = entry.getKey();
            if (id.equals(rootId)) {
                continue;
            }
            String parent = entry.getValue().path("parent_id").asText();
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

        // A root span often has no input of its own; the user's prompt is on the first span below it that has one.
        String promptSpanId = null;
        Map<String, Object> promptContent = content(records.get(rootId).path("input"), SpanKind.AGENT);
        if (!promptContent.containsKey("messages")) {
            long earliest = Long.MAX_VALUE;
            for (Map.Entry<String, JsonNode> entry : records.entrySet()) {
                JsonNode row = entry.getValue();
                Map<String, Object> candidate = content(row.path("input"), spanKind(row));
                long start = row.path("startMs").asLong();
                if (!entry.getKey().equals(rootId) && candidate.containsKey("messages") && start < earliest) {
                    earliest = start;
                    promptSpanId = entry.getKey();
                    promptContent = candidate;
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
            String parent = row.path("parent_id").asText();
            int depth = depths.getOrDefault(id, 0);
            long start = row.path("startMs").asLong();
            boolean error = "error".equalsIgnoreCase(row.path("status").asText());
            failed |= error;
            String kind = id.equals(rootId) ? SpanKind.AGENT : spanKind(row);
            String name = firstText(row, "name");
            if (name.isEmpty()) name = id.equals(rootId) ? agent : "Span";
            Map<String, Object> tokens = new HashMap<>();
            boolean promptFromChild = id.equals(rootId) && promptSpanId != null;
            if (promptFromChild) {
                tokens.put(PROMPT_FROM_KEY, traceId + ":" + promptSpanId);
            }
            if (SpanKind.LLM.equals(kind)) {
                int input = Math.max(0, row.path("metrics").path("input_tokens").asInt());
                int output = Math.max(0, row.path("metrics").path("output_tokens").asInt());
                tokens.put("inputTokens", input);
                tokens.put("outputTokens", output);
                inputTokens += input;
                outputTokens += output;
            }
            spans.add(Span.builder()
                    .id(traceId + ":" + id)
                    .traceId(traceId)
                    .parentSpanId(depth > 0 ? traceId + ":" + parent : null)
                    .depth(depth)
                    .name(name)
                    .spanKind(kind)
                    .startTimeMillis(start)
                    .endTimeMillis(start + Math.max(0L, Math.round(row.path("durationMs").asDouble())))
                    .status(error ? "error" : "success")
                    .modelName(firstText(row, "model_name"))
                    .input(id.equals(rootId) ? promptContent : content(row.path("input"), kind))
                    .output(content(row.path("output"), kind))
                    .metadata(tokens)
                    .build());
        }
        JsonNode root = records.get(rootId);
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", SOURCE);
        metadata.put("sourceTraceId", data.path("sourceTraceId").asText());
        String sessionId = data.path("sessionId").asText("").trim();
        if (!sessionId.isEmpty()) {
            metadata.put(SESSION_ID_KEY, sessionId);
        }
        String rootName = firstText(root, "name");
        String rootKind = SpanKind.AGENT;
        Trace trace = Trace.builder().id(traceId).rootSpanId(traceId + ":" + rootId)
                .name(rootName.isEmpty() ? agent : rootName).aiAgentName(agent).apiCollectionId(collectionId)
                .startTimeMillis(spans.stream().mapToLong(Span::getStartTimeMillis).min().orElse(0))
                .endTimeMillis(spans.stream().mapToLong(Span::getEndTimeMillis).max().orElse(0))
                .status(failed ? "error" : "success").totalSpans(spans.size())
                .totalTokens(inputTokens + outputTokens).totalInputTokens(inputTokens).totalOutputTokens(outputTokens)
                .rootInput(promptContent)
                .rootOutput(content(root.path("output"), rootKind))
                .metadata(metadata).spanIds(spans.stream().map(Span::getId).collect(Collectors.toList())).build();
        return TraceParseResult.builder().trace(trace).spans(spans).build();
    }

    public static AgentQueryRecord toAgentQueryRecord(Span span, Trace trace, int accountId, String serviceId)
            throws IOException {
        Map<String, Object> request = new LinkedHashMap<>();
        Map<String, Object> response = new LinkedHashMap<>();
        if (SpanKind.TOOL.equals(span.getSpanKind())) {
            request.put("toolName", span.getName());
            Object arguments = span.getInput().get("tool");
            if (arguments != null) request.put("toolArgs", arguments);
            Object result = span.getOutput().get("tool");
            if (result != null) response.put("message", result);
        } else {
            Object input = span.getInput().get("messages");
            if (input != null) {
                ArrayNode messages = DatadogMessages.requestMessages(input.toString());
                request.put("messages", messages);
                String shown = DatadogMessages.displayPrompt(messages);
                if (shown != null) request.put("displayPrompt", shown);
            }
            Object output = span.getOutput().get("messages");
            if (output != null) {
                String text = DatadogMessages.responseText(output.toString());
                response.put("message", text);
                if (!text.equals(output.toString())) response.put("raw", output.toString());
            }
        }
        if (!span.getModelName().isEmpty()) response.put("model", span.getModelName());
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("agentName", trace.getAiAgentName());
        metadata.put("name", span.getName());
        metadata.put("spanKind", span.getSpanKind());
        metadata.put("parentSpanId", span.getParentSpanId());
        metadata.put("depth", span.getDepth());
        metadata.put("endTimeMillis", span.getEndTimeMillis());
        metadata.put("status", span.getStatus());
        metadata.put("root", span.getId().equals(trace.getRootSpanId()));
        Object promptFrom = span.getMetadata().get(PROMPT_FROM_KEY);
        if (promptFrom != null) metadata.put(PROMPT_FROM_KEY, promptFrom);
        AgentQueryRecord record = new AgentQueryRecord(accountId + ":" + span.getId(), accountId, serviceId,
                null, null, sessionIdentifier(trace), request.isEmpty() ? "" : JSON.writeValueAsString(request),
                response.isEmpty() ? "" : JSON.writeValueAsString(response), span.getStartTimeMillis(),
                (int) span.getMetadata().getOrDefault("inputTokens", 0),
                (int) span.getMetadata().getOrDefault("outputTokens", 0), trace.getId(), span.getId(), false);
        record.setImportedSpan(metadata);
        return record;
    }

    /** Datadog's session id so one conversation's traces group into one session; the trace id when it has none. */
    private static String sessionIdentifier(Trace trace) {
        Object session = trace.getMetadata() == null ? null : trace.getMetadata().get(SESSION_ID_KEY);
        return session == null || session.toString().isEmpty() ? trace.getId() : session.toString();
    }

    private static String spanKind(JsonNode row) {
        switch (row.path("span_kind").asText().toLowerCase()) {
            case "workflow":
            case "agent": return SpanKind.AGENT;
            case "llm": return SpanKind.LLM;
            case "tool": return SpanKind.TOOL;
            case "embedding": return SpanKind.EMBEDDING;
            case "retrieval": return SpanKind.RAG;
            case "task": return SpanKind.TASK;
            default: return SpanKind.UNKNOWN;
        }
    }

    private static String firstText(JsonNode row, String... fields) {
        for (String field : fields) {
            String value = row.path(field).asText("").trim();
            if (!value.isEmpty() && !"null".equalsIgnoreCase(value)) return value;
        }
        return "";
    }

    /** Tool spans keep their payload under "tool"; everything else under "messages" (messages, else value). */
    private static Map<String, Object> content(JsonNode io, String kind) {
        Map<String, Object> content = new LinkedHashMap<>();
        JsonNode messages = io.path("messages");
        JsonNode value = io.path("value");
        boolean hasMessages = messages.isArray() && messages.size() > 0;
        JsonNode chosen = hasMessages ? messages : value;
        if (!chosen.isMissingNode() && !chosen.isNull() && !(chosen.isTextual() && chosen.asText().isEmpty())) {
            content.put(SpanKind.TOOL.equals(kind) ? "tool" : "messages",
                    chosen.isTextual() ? chosen.asText() : chosen.toString());
        }
        return content;
    }
}
