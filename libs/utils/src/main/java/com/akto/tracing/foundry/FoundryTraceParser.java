package com.akto.tracing.foundry;

import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import com.akto.dto.tracing.TracingConstants;
import com.akto.tracing.TraceParseResult;
import com.akto.tracing.TraceParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Parses the {@code foundryMetadata} block the AKTO Microsoft Foundry connector (foundry-shield)
 * puts in {@code responsePayload} (source tag {@code AZURE_FOUNDRY}) — the Foundry counterpart of
 * {@link com.akto.tracing.bedrock.BedrockAgentTraceParser} and {@code awsMetadata}.
 *
 * <p>{@code foundry-source} says what the record is about: {@code AGENT} (prompt, hosted or
 * external agent), {@code WORKFLOW}, or {@code MODEL} (a model called without an agent).
 *
 * <p>Traffic and discovery records both carry the block. Discovery ones (they have
 * {@code resourceType}) draw the inventory — an agent's model and tools, a model deployment —
 * before any traffic; they produce graph edges but no trace. Edges use the same metadata
 * conventions as the Bedrock and Alibaba parsers so the agent graph draws them alike.
 */
public class FoundryTraceParser implements TraceParser {

    public static final String METADATA_KEY = "foundryMetadata";
    private static final String SOURCE_TYPE = "azure-foundry";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final FoundryTraceParser INSTANCE = new FoundryTraceParser();

    static final String SRC_AGENT = "AGENT";
    static final String SRC_WORKFLOW = "WORKFLOW";
    static final String SRC_MODEL = "MODEL";
    private static final String USER = "User";

    public static FoundryTraceParser getInstance() {
        return INSTANCE;
    }

    private JsonNode parseToJsonNode(Object input) throws Exception {
        if (input instanceof JsonNode) return (JsonNode) input;
        String json = input instanceof String ? (String) input : OBJECT_MAPPER.writeValueAsString(input);
        return OBJECT_MAPPER.readTree(json);
    }

    /** A traffic record names its source; a discovery record has a resource type. */
    @Override
    public boolean canParse(Object input) {
        if (input == null) return false;
        try {
            JsonNode m = parseToJsonNode(input);
            return m.isObject() && (!text(m, "foundry-source").isEmpty() || !text(m, "resourceType").isEmpty());
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isDiscovery(Object input) {
        try {
            return !text(parseToJsonNode(input), "resourceType").isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- traces

    @Override
    public TraceParseResult parse(Object input) throws Exception {
        return parse(input, null, 0, 0);
    }

    /**
     * One trace per traffic record, spans from traceData.executionFlow.
     * Token counts live in the response's {@code usage}, outside the metadata, so the caller passes them.
     *
     * @param botName the HTTP-level bot-name tag: the fallback agent name
     */
    public TraceParseResult parse(Object input, String botName, int inputTokens, int outputTokens) throws Exception {
        JsonNode m = parseToJsonNode(input);
        if (!canParse(m)) {
            throw new Exception("Invalid Foundry metadata: " + m);
        }
        String agent = firstNonEmpty(text(m, "agent-name"), botName, "Azure Foundry");
        String model = firstNonEmpty(text(m, "model"), "unknown");
        String traceId = UUID.randomUUID().toString();
        String rootSpanId = UUID.randomUUID().toString();
        JsonNode traceData = m.path("traceData");
        List<Span> spans = buildSpans(traceId, rootSpanId, traceData.path("executionFlow"));

        Map<String, Object> metadata = new HashMap<>();
        metadata.put("sourceType", SOURCE_TYPE);
        metadata.put("foundrySource", text(m, "foundry-source"));
        metadata.put("model", model);
        putIfPresent(metadata, "agentKind", text(m, "agent-kind"));
        putIfPresent(metadata, "project", text(m, "project"));
        putIfPresent(metadata, "resource", text(m, "resource"));
        putIfPresent(metadata, "region", text(m, "region"));
        putIfPresent(metadata, "subscriptionId", text(m, "subscription-id"));
        putIfPresent(metadata, "conversationId", text(m, "conversation-id"));
        putIfPresent(metadata, "responseId", text(m, "response-id"));
        putIfPresent(metadata, "caller", text(m, "caller"));
        JsonNode toolsSummary = traceData.path("toolsSummary");
        if (!toolsSummary.isMissingNode()) {
            metadata.put("toolCount", toolsSummary.path("totalToolCalls").asInt(0));
            metadata.put("executionPattern", toolsSummary.path("executionPattern").asText(""));
        }

        Map<String, Object> rootInput = new HashMap<>();
        rootInput.put("model", model);
        rootInput.put("agent", agent);
        Map<String, Object> rootOutput = new HashMap<>();
        rootOutput.put("status", "processed");
        putIfPresent(rootOutput, "finishReason", text(m, "finishReason"));

        long now = System.currentTimeMillis();
        long latency = m.path("latencyMs").asLong(0);
        int statusCode = m.path("statusCode").asInt(200);
        Trace trace = Trace.builder()
            .id(traceId)
            .rootSpanId(rootSpanId)
            .aiAgentName(agent)
            .name(agent + " - " + model)
            .startTimeMillis(now - latency)
            .endTimeMillis(now)
            .status(statusCode >= 400 ? "error" : "success")
            .totalSpans(spans.size())
            .totalTokens(inputTokens + outputTokens)
            .totalInputTokens(inputTokens)
            .totalOutputTokens(outputTokens)
            .rootInput(rootInput)
            .rootOutput(rootOutput)
            .spanIds(spans.stream().map(Span::getId).collect(Collectors.toList()))
            .metadata(metadata)
            .build();

        Map<String, Object> resultMetadata = new HashMap<>();
        resultMetadata.put("botName", agent);
        resultMetadata.put("model", model);
        resultMetadata.put("foundrySource", text(m, "foundry-source"));
        return TraceParseResult.builder()
            .trace(trace)
            .spans(spans)
            .workflowId(agent)
            .sourceIdentifier(traceId)
            .metadata(resultMetadata)
            .build();
    }

    private List<Span> buildSpans(String traceId, String rootSpanId, JsonNode executionFlow) {
        List<Span> spans = new ArrayList<>();
        if (!executionFlow.isArray()) return spans;
        String parent = rootSpanId;
        int depth = 0;
        for (JsonNode step : executionFlow) {
            String id = UUID.randomUUID().toString();
            String type = step.path("type").asText("unknown");
            boolean failed = !step.path("success").asBoolean(true);

            Map<String, Object> input = new HashMap<>();
            input.put("type", type);
            Map<String, Object> meta = new HashMap<>();
            meta.put("type", type);
            meta.put("sourceType", SOURCE_TYPE);
            Map<String, Object> output = new HashMap<>();
            output.put("completed", !failed);
            if ("tool-call".equalsIgnoreCase(type)) {
                String result = step.path("result").asText("");
                input.put("tool", step.path("tool").asText("unknown"));
                input.put("action", step.path("action").asText("unknown"));
                meta.put("tool", step.path("tool").asText("unknown"));
                meta.put("action", step.path("action").asText("unknown"));
                meta.put("toolUseId", step.path("toolUseId").asText(""));
                meta.put("result", result);
                if (!result.isEmpty()) output.put("result", result);
            } else if ("llm-call".equalsIgnoreCase(type)) {
                input.put("model", step.path("model").asText(""));
                meta.put("inputTokens", step.path("inputTokens").asInt(0));
                meta.put("outputTokens", step.path("outputTokens").asInt(0));
            }
            if (step.has("description")) meta.put("description", step.path("description").asText(""));

            long t = System.currentTimeMillis();
            spans.add(Span.builder()
                .id(id).traceId(traceId).parentSpanId(parent)
                .spanKind(spanKind(type))
                .name(step.path("name").asText(step.path("tool").asText("unknown")))
                .startTimeMillis(t).endTimeMillis(t)
                .status(failed ? "error" : "success")
                .input(input).output(output).metadata(meta)
                .depth(depth++)
                .tags(Arrays.asList(SOURCE_TYPE, type))
                .build());
            parent = id;
        }
        return spans;
    }

    private static String spanKind(String type) {
        if ("agent".equalsIgnoreCase(type)) return TracingConstants.SpanKind.AGENT;
        if ("tool-call".equalsIgnoreCase(type)) return TracingConstants.SpanKind.TOOL;
        if ("llm-call".equalsIgnoreCase(type)) return TracingConstants.SpanKind.LLM;
        return TracingConstants.SpanKind.TASK;
    }

    // ---------------------------------------------------------------- service graph

    @Override
    public Map<String, ServiceGraphEdgeInfo> extractServiceGraph(Object input) throws Exception {
        return extractServiceGraph(input, null);
    }

    /** @param botName the HTTP-level bot-name tag (also the collection name): the fallback node name. */
    public Map<String, ServiceGraphEdgeInfo> extractServiceGraph(Object input, String botName) throws Exception {
        JsonNode m = parseToJsonNode(input);
        if (!canParse(m)) {
            throw new Exception("Invalid Foundry metadata for service graph");
        }
        Map<String, ServiceGraphEdgeInfo> edges = new LinkedHashMap<>();
        String source = firstNonEmpty(text(m, "foundry-source"), sourceOfResourceType(text(m, "resourceType")));
        if (SRC_MODEL.equals(source)) {
            modelNode(m, botName, edges);
        } else {
            agentNode(m, SRC_WORKFLOW.equals(source), botName, edges);
        }
        return edges;
    }

    private static String sourceOfResourceType(String resourceType) {
        if ("MODEL_DEPLOYMENT".equals(resourceType)) return SRC_MODEL;
        return "WORKFLOW".equals(resourceType) ? SRC_WORKFLOW : SRC_AGENT;
    }

    /** User → agent (or workflow), then agent → its model and tools. */
    private void agentNode(JsonNode m, boolean workflow, String botName, Map<String, ServiceGraphEdgeInfo> edges) {
        String agent = firstNonEmpty(text(m, "agent-name"), text(m, "resource-name"), botName, workflow ? "Foundry Workflow" : "Foundry Agent");
        Map<String, Object> meta = typed(TracingConstants.SpanKind.AGENT, workflow ? "AI Workflow" : "AI Agent");
        putIfPresent(meta, "kind", text(m, "agent-kind"));
        putIfPresent(meta, "model", text(m, "model"));
        putList(meta, "toolsList", list(m, "configured-tools"));
        putIfPresent(meta, "instructions", text(m, "instructions"));
        putIfPresent(meta, "description", text(m, "description"));
        putPlacement(meta, m);
        edges.put(agent, new ServiceGraphEdgeInfo(USER, agent, meta));
        modelEdge(agent, text(m, "model"), edges);

        if (isDiscovery(m)) {
            for (String tool : list(m, "configured-tools")) {
                edges.putIfAbsent(tool, new ServiceGraphEdgeInfo(agent, tool, toolMeta(tool)));
            }
            // agent → MCP server → its tools
            for (JsonNode server : m.path("mcp-servers")) {
                String name = text(server, "name");
                if (name.isEmpty()) continue;
                List<String> tools = list(server, "tools");
                mcpServerEdge(agent, name, text(server, "url"), tools, edges);
                for (String tool : tools) {
                    Map<String, Object> tMeta = typed(TracingConstants.SpanKind.MCP_TOOL, "MCP tool");
                    tMeta.put("toolName", tool);
                    edges.putIfAbsent(tool, new ServiceGraphEdgeInfo(name, tool, tMeta));
                }
            }
            return;
        }
        // One node per tool this call actually used (traceData.toolsSummary.tools), under its MCP server when known.
        JsonNode summary = m.path("traceData").path("toolsSummary");
        int total = summary.path("totalToolCalls").asInt(0);
        for (String tool : list(summary, "tools")) {
            String server = text(summary.path("toolServers"), tool);
            Map<String, Object> tMeta = server.isEmpty() ? toolMeta(tool) : typed(TracingConstants.SpanKind.MCP_TOOL, "MCP tool");
            tMeta.put("toolName", tool);
            tMeta.put("lastToolInvoked", tool);
            tMeta.put("totalToolCalls", total);
            if (!server.isEmpty()) mcpServerEdge(agent, server, "", Collections.emptyList(), edges);
            edges.put(tool, new ServiceGraphEdgeInfo(server.isEmpty() ? agent : server, tool, tMeta));
        }
    }

    /** agent → MCP server; an existing server edge (e.g. from discovery) is kept as it is. */
    private static void mcpServerEdge(String agent, String server, String url, List<String> tools, Map<String, ServiceGraphEdgeInfo> edges) {
        Map<String, Object> meta = typed(TracingConstants.SpanKind.MCP_SERVER, "MCP Server");
        putIfPresent(meta, "endpointUrl", url);
        putList(meta, "toolsList", tools);
        edges.putIfAbsent(server, new ServiceGraphEdgeInfo(agent, server, meta));
    }

    /** A model deployment, or a model called without an agent: the model itself is the node the user talks to. */
    private void modelNode(JsonNode m, String botName, Map<String, ServiceGraphEdgeInfo> edges) {
        String node = firstNonEmpty(text(m, "resource-name"), text(m, "agent-name"), botName, text(m, "model"));
        if (node.isEmpty() || "unknown".equals(node)) return;
        Map<String, Object> meta = typed("llmCall", "Call to model");
        putIfPresent(meta, "model", text(m, "model"));
        putIfPresent(meta, "modelVersion", text(m, "model-version"));
        putIfPresent(meta, "sku", text(m, "sku"));
        if (m.path("capacity").isNumber()) meta.put("capacity", m.path("capacity").asInt());
        putIfPresent(meta, "description", isDiscovery(m) ? "Foundry model deployment" : "Foundry model, called directly");
        putPlacement(meta, m);
        edges.put(node, new ServiceGraphEdgeInfo(USER, node, meta));
    }

    private void modelEdge(String from, String model, Map<String, ServiceGraphEdgeInfo> edges) {
        if (model == null || model.isEmpty() || "unknown".equals(model)) return;
        edges.putIfAbsent(model, new ServiceGraphEdgeInfo(from, model, typed("llmCall", "Call to model")));
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> toolMeta(String tool) {
        Map<String, Object> meta = typed(TracingConstants.SpanKind.TOOL, "tool call");
        meta.put("toolName", tool);
        return meta;
    }

    private static Map<String, Object> typed(String type, String edgeParam) {
        Map<String, Object> meta = new HashMap<>();
        meta.put("type", type);
        meta.put("edgeParam", edgeParam);
        meta.put("cloud", "AZURE_FOUNDRY");
        return meta;
    }

    /** Where the resource lives, for node hover. */
    private static void putPlacement(Map<String, Object> meta, JsonNode m) {
        putIfPresent(meta, "project", text(m, "project"));
        putIfPresent(meta, "resource", text(m, "resource"));
        putIfPresent(meta, "region", text(m, "region"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isValueNode() ? v.asText("").trim() : "";
    }

    /** An array of strings, or a comma-separated string. */
    private static List<String> list(JsonNode node, String field) {
        JsonNode v = node.path(field);
        List<String> out = new ArrayList<>();
        if (v.isArray()) {
            for (JsonNode e : v) {
                String s = e.isValueNode() ? e.asText("") : e.path("name").asText("");
                if (!s.trim().isEmpty()) out.add(s.trim());
            }
        } else if (v.isTextual()) {
            for (String s : v.asText("").split(",")) if (!s.trim().isEmpty()) out.add(s.trim());
        }
        return out;
    }

    private static void putIfPresent(Map<String, Object> map, String key, String value) {
        if (value != null && !value.isEmpty()) map.put(key, value);
    }

    private static void putList(Map<String, Object> map, String key, List<String> value) {
        if (value != null && !value.isEmpty()) map.put(key, new ArrayList<>(value));
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    @Override
    public String getSourceType() {
        return SOURCE_TYPE;
    }
}
