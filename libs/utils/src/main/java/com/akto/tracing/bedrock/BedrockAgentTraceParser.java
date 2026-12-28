package com.akto.tracing.bedrock;

import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.dto.tracing.Trace;
import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.TracingConstants;
import com.akto.tracing.*;
import com.akto.util.Constants;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class BedrockAgentTraceParser implements TraceParser {

    private static final BedrockAgentTraceParser INSTANCE = new BedrockAgentTraceParser();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String SOURCE_TYPE = "bedrock-agent";
    private static final String AGENT_TYPE_AGENTCORE = "AGENTCORE";
    private static final String AGENT_TYPE_BEDROCK = "BEDROCK";
    // Same limits as the unified Bedrock connector's tool inventory records.
    private static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}");
    private static final Pattern TOOL_USE_ID = Pattern.compile("[A-Za-z0-9_-]{1,256}");

    // AWS surfaces the execution role under different keys depending on how the
    // agent was deployed: Harness-based AgentCore, native AgentCore Runtime, or a
    // bare Bedrock model invoke with no agent harness at all.
    private static final String FIELD_HARNESS_ROLE = "harness-execution-role";
    private static final String FIELD_RUNTIME_ROLE = "runtime-execution-role";
    private static final String FIELD_BEDROCK_ROLE = "bedrock-execution-role";
    private static final String FIELD_BEDROCK_POLICIES = "bedrock-role-policies";
    private static final String FIELD_HARNESS_POLICIES = "harness-role-policies";

    // A node's position in the User -> ... -> leaf chain, carried in the edge metadata so
    // ServiceGraphBuilder can tell whether an incoming record describes the call in more
    // detail than the one that created the node. Not a HOVER_FIELDS key, so it never renders.
    public static final String CHAIN_DEPTH = "chainDepth";

    // CloudWatch's trace data has no structured success/failure field for a tool
    // result — only free-text. These are the phrasings actually observed across real
    // tool failures (validation errors, missing-session lookups, etc.); this is a
    // heuristic, not a guarantee, since a tool can fail in wording we haven't seen yet.
    private static final String[] FAILURE_INDICATORS = {
        "error", "not found", "failed", "invalid", "denied", "exception", "unable to"
    };

    private boolean looksLikeFailure(String result) {
        if (result == null || result.isEmpty()) {
            return false;
        }
        String lower = result.toLowerCase();
        for (String indicator : FAILURE_INDICATORS) {
            if (lower.contains(indicator)) {
                return true;
            }
        }
        return false;
    }

    public static BedrockAgentTraceParser getInstance() {
        return INSTANCE;
    }

    /**
     * The caller (HttpCallParser) already extracts and unwraps the "awsMetadata"
     * field from the response payload before handing input here, so the parsed
     * root IS the awsMetadata content — not a wrapper around it.
     */
    private JsonNode parseToJsonNode(Object input) throws Exception {
        String jsonStr = input instanceof String ? (String) input : OBJECT_MAPPER.writeValueAsString(input);
        return OBJECT_MAPPER.readTree(jsonStr);
    }

    private boolean isValidBedrockTrace(JsonNode awsMetadata) {
        boolean hasExecutionRole = awsMetadata.has(FIELD_HARNESS_ROLE)
            || awsMetadata.has(FIELD_RUNTIME_ROLE)
            || awsMetadata.has(FIELD_BEDROCK_ROLE);
        if (!hasExecutionRole) {
            return false;
        }
        return awsMetadata.has("model") && awsMetadata.has("traceData");
    }

    // Harness-based AgentCore and native AgentCore Runtime traces both drive tool
    // calls through an agent; a bare "bedrock-execution-role" means a direct,
    // un-orchestrated model invoke with no agent involved.
    private String resolveAgentType(JsonNode awsMetadata) {
        if (awsMetadata.has(FIELD_HARNESS_ROLE) || awsMetadata.has(FIELD_RUNTIME_ROLE)) {
            return AGENT_TYPE_AGENTCORE;
        }
        return AGENT_TYPE_BEDROCK;
    }

    // AWS sends all three keys and blanks the ones that don't apply, so presence alone
    // isn't enough — take the first field that actually carries a value.
    private String extractExecutionRoleValue(JsonNode awsMetadata) {
        for (String field : new String[]{FIELD_HARNESS_ROLE, FIELD_RUNTIME_ROLE, FIELD_BEDROCK_ROLE}) {
            String value = awsMetadata.path(field).asText("").trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "unknown";
    }

    /**
     * AWS sends the attached policies as one comma-separated string. It's stored split, as
     * metadata.policies = ["policy1", "policy2"] — a BSON array, so a consumer can count them
     * or render one per line without re-parsing the string.
     */
    private List<String> extractRolePolicies(JsonNode awsMetadata) {
        for (String field : new String[]{FIELD_HARNESS_POLICIES, FIELD_BEDROCK_POLICIES}) {
            List<String> policies = splitPolicies(awsMetadata.path(field).asText(""));
            if (!policies.isEmpty()) {
                return policies;
            }
        }
        return Collections.emptyList();
    }

    /** One comma-separated string in, the non-empty names out. See {@link #extractRolePolicies}. */
    private List<String> splitPolicies(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> policies = new ArrayList<>();
        for (String part : raw.split(",")) {
            String policy = part.trim();
            if (!policy.isEmpty()) {
                policies.add(policy);
            }
        }
        return policies;
    }

    /** A trimmed tag value, or "" — so every caller can test emptiness without a null check. */
    private static String tagValue(Map<String, String> tagsMap, String key) {
        if (tagsMap == null) {
            return "";
        }
        String value = tagsMap.get(key);
        return value != null ? value.trim() : "";
    }

    /**
     * The gateway's role, as a name. Prefers the ARN's last segment over the older
     * "gateway-role-resources" tag, which is a list of everything the role can act on — useful
     * detail, but an ARN blob where a reader expects a role.
     */
    private String gatewayRole(Map<String, String> tagsMap) {
        String arn = tagValue(tagsMap, Constants.AI_AGENT_TAG_GATEWAY_EXECUTION_ROLE_ARN);
        if (!arn.isEmpty()) {
            String name = arn.substring(arn.lastIndexOf('/') + 1);
            if (!name.isEmpty()) {
                return name;
            }
        }
        return tagValue(tagsMap, Constants.AI_AGENT_TAG_GATEWAY_ROLE);
    }

    /**
     * The gateway's policy names, inline first (an AgentCore gateway service role keeps its
     * grants inline and attaches nothing, so the attached list is empty exactly when the inline
     * one matters). Falls back to whatever the caller decided is attributable to the gateway.
     */
    private List<String> gatewayPolicies(Map<String, String> tagsMap, List<String> fallback) {
        for (String key : new String[]{Constants.AI_AGENT_TAG_GATEWAY_INLINE_POLICIES,
                                       Constants.AI_AGENT_TAG_GATEWAY_POLICIES}) {
            List<String> policies = splitPolicies(tagValue(tagsMap, key));
            if (!policies.isEmpty()) {
                return policies;
            }
        }
        return fallback;
    }

    /** One chain hop's edge metadata. Empty role/policies/host are left out rather than blanked. */
    private Map<String, Object> nodeMetadata(String type, String edgeParam, String role,
            List<String> policies, String host) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("type", type);
        metadata.put("edgeParam", edgeParam);
        metadata.put("role", role);
        if (!policies.isEmpty()) {
            metadata.put("policies", policies);
        }
        if (!host.isEmpty()) {
            metadata.put("host", host);
        }
        return metadata;
    }

    @Override
    public boolean canParse(Object input) {
        if (input == null) return false;

        try {
            return isValidBedrockTrace(parseToJsonNode(input));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public TraceParseResult parse(Object input) throws Exception {
        return parse(input, null);
    }

    /** @param botName the HTTP-level "bot-name" tag; this class has no other source for it. */
    public TraceParseResult parse(Object input, String botName) throws Exception {
        try {
            JsonNode awsMetadata = parseToJsonNode(input);

            if (!isValidBedrockTrace(awsMetadata)) {
                throw new Exception("Invalid Bedrock Agent trace: " + awsMetadata);
            }

            // Extract agent/harness info
            botName = extractBotName(botName);
            String model = awsMetadata.path("model").asText("unknown");
            String agentType = resolveAgentType(awsMetadata);

            // Generate IDs
            String traceId = UUID.randomUUID().toString();
            String rootSpanId = UUID.randomUUID().toString();

            // Parse trace data from executionFlow
            JsonNode traceData = awsMetadata.path("traceData");
            JsonNode executionFlow = traceData.path("executionFlow");
            JsonNode toolsSummary = traceData.path("toolsSummary");

            // Build spans from execution flow
            List<Span> spans = buildSpansFromExecutionFlow(traceId, rootSpanId, executionFlow);

            // Build trace metadata
            Map<String, Object> metadata = buildTraceMetadata(awsMetadata, agentType, toolsSummary);

            // Create input/output maps
            Map<String, Object> rootInput = new HashMap<>();
            rootInput.put("model", model);
            rootInput.put("agent", botName);

            Map<String, Object> rootOutput = new HashMap<>();
            rootOutput.put("status", "processed");

            // Create Trace object
            long currentTimeMillis = System.currentTimeMillis();
            Trace trace = Trace.builder()
                .id(traceId)
                .rootSpanId(rootSpanId)
                .aiAgentName(botName)
                .name(botName + " - " + model)
                .startTimeMillis(currentTimeMillis)
                .endTimeMillis(currentTimeMillis)
                .status("success")
                .totalSpans(spans.size())
                .totalTokens(0)
                .totalInputTokens(0)
                .totalOutputTokens(0)
                .rootInput(rootInput)
                .rootOutput(rootOutput)
                .spanIds(spans.stream().map(Span::getId).collect(Collectors.toList()))
                .metadata(metadata)
                .build();

            Map<String, Object> resultMetadata = new HashMap<>();
            resultMetadata.put("botName", botName);
            resultMetadata.put("model", model);
            resultMetadata.put("agentType", agentType);

            return TraceParseResult.builder()
                .trace(trace)
                .spans(spans)
                .workflowId(botName)
                .sourceIdentifier(traceId)
                .metadata(resultMetadata)
                .build();

        } catch (Exception e) {
            throw new Exception("Failed to parse Bedrock Agent trace: " + e.getMessage(), e);
        }
    }

    @Override
    public Map<String, ServiceGraphEdgeInfo> extractServiceGraph(Object input) throws Exception {
        return extractServiceGraph(input, null, null);
    }

    public Map<String, ServiceGraphEdgeInfo> extractServiceGraph(Object input, String botName) throws Exception {
        return extractServiceGraph(input, botName, null);
    }

    private static boolean isToolName(String name) {
        return name != null && !"unknown".equals(name) && !"User".equals(name)
            && TOOL_NAME.matcher(name).matches();
    }

    public static boolean isToolRequest(Map<String, String> tags) {
        return tags != null && Constants.AI_AGENT_SOURCE_AWS_BEDROCK.equals(tags.get(Constants.AI_AGENT_TAG_SOURCE))
            && "BEDROCK_AGENT".equals(tags.get("agentType")) && "TOOL_REQUEST".equals(tags.get("operation"));
    }

    /** A v4.7 inventory record describes a model request, with no trace or execution result. */
    public Map<String, ServiceGraphEdgeInfo> extractToolRequestGraph(String path,
            Map<String, String> tags, Map<String, Object> payload) {
        if (!isToolRequest(tags) || payload == null || !"requested".equals(payload.get("status"))) {
            return Collections.emptyMap();
        }
        String agent = tagValue(tags, Constants.AI_AGENT_TAG_BOT_NAME);
        Object name = payload.get("toolName");
        Object id = payload.get("toolUseId");
        if (!(name instanceof String) || !isToolName((String) name)
                || agent.isEmpty() || "User".equals(agent) || agent.equals(name)
                || name.equals(tags.get(Constants.AI_AGENT_TAG_MODEL))
                || !("/bedrock/tool/" + name).equals(path)
                || !(id instanceof String) || !TOOL_USE_ID.matcher((String) id).matches()) {
            return Collections.emptyMap();
        }

        // Leave both edges depthless so a full trace can enrich them in either arrival order.
        String tool = (String) name;
        Map<String, ServiceGraphEdgeInfo> edges = new HashMap<>();
        edges.put(agent, new ServiceGraphEdgeInfo("User", agent,
            nodeMetadata(TracingConstants.SpanKind.AGENT, "AI Agent", "", Collections.emptyList(), "")));
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("type", TracingConstants.SpanKind.TOOL);
        metadata.put("edgeParam", "tool requested");
        edges.put(tool, new ServiceGraphEdgeInfo(agent, tool, metadata));
        return edges;
    }

    /**
     * Builds the call chain as an ordered list of hops — User -> [Gateway] -> [AI Agent] ->
     * [MCP Server] — emitting one edge per consecutive pair, with tools hanging off the last
     * hop. Each hop is added only when the record actually identifies it, so a request that
     * names fewer participants simply yields a shorter chain rather than a different shape.
     *
     * @param botName see {@link #parse(Object, String)}.
     * @param tagsMap the HTTP-level tags map. Reads, all optional:
     *        <ul>
     *        <li>"gateway-name", plus a gateway role from "gateway-execution-role-arn" (or the
     *        older "gateway-role-resources") — adds the Gateway hop. A gateway node with no
     *        role to show isn't worth drawing, hence the second requirement.</li>
     *        <li>"agent-name" — the agent that actually made this call. One gateway serves many
     *        agents, so only the per-request principal separates them; this is the sole source
     *        for the AI Agent hop once an MCP target has claimed "bot-name".</li>
     *        <li>"request-metadata-orchestrator_name" — the agent that owns the conversation,
     *        added as its own hop ahead of the calling agent. Ignored when it names that same
     *        agent, which is what an application reports on the orchestrator's own calls.</li>
     *        <li>AKTO_MCP_SERVER_TAG ("mcp-server") + "mcp-server-host" — the MCP target the
     *        call reached, added as the hop after the agent and named after its real host,
     *        since a Gateway-fronted target has no "bot" of its own.</li>
     *        </ul>
     */
    public Map<String, ServiceGraphEdgeInfo> extractServiceGraph(Object input, String botName,
            Map<String, String> tagsMap) throws Exception {
        try {
            JsonNode awsMetadata = parseToJsonNode(input);

            if (!isValidBedrockTrace(awsMetadata)) {
                throw new Exception("Invalid Bedrock Agent trace for service graph extraction");
            }

            String gatewayName = tagValue(tagsMap, Constants.AI_AGENT_TAG_GATEWAY_NAME);
            String agentName = tagValue(tagsMap, Constants.AI_AGENT_TAG_AGENT_NAME);
            String mcpServerHost = tagValue(tagsMap, Constants.AKTO_MCP_SERVER_HOST_TAG);
            String orchestratorName = tagValue(tagsMap,
                Constants.AI_AGENT_TAG_REQUEST_METADATA_ORCHESTRATOR_NAME);
            boolean isMcpServer = tagsMap != null && tagsMap.containsKey(Constants.AKTO_MCP_SERVER_TAG);

            String agentType = resolveAgentType(awsMetadata);

            String model = awsMetadata.path("model").asText("unknown");
            String executionRole = extractExecutionRoleValue(awsMetadata);
            List<String> rolePolicies = extractRolePolicies(awsMetadata);

            boolean hasMcpServer = isMcpServer && !mcpServerHost.isEmpty();

            // A gateway-fronted MCP record puts its target in bot-name (as "<server>.<gateway>"),
            // so bot-name must not become an agent node there — only an explicit agent-name may.
            // Everywhere else bot-name is still the agent's own identity, exactly as before.
            String agentNode = !agentName.isEmpty() ? agentName
                : (hasMcpServer ? "" : extractBotName(botName));

            String gatewayRole = gatewayRole(tagsMap);
            boolean hasGateway = !gatewayName.isEmpty() && !gatewayRole.isEmpty();

            // The gateway's policies are only separable from the agent's when no agent is in the
            // chain. The interceptor aliases the gateway's role onto the harness- keys, and a
            // resolved agent overwrites them, so with an agent present the record does not carry
            // the gateway's policy names at all and the Gateway node shows a role with no list.
            List<String> gatewayPolicies = gatewayPolicies(tagsMap,
                agentNode.isEmpty() ? rolePolicies : Collections.emptyList());

            // Node identity is the name alone; role and policies live in the edge metadata. The
            // map key IS the node id, so folding text that changes (a policy attached to the
            // role, a reordered list) into the name forks a second node for the same thing, and
            // the merge in ServiceGraphBuilder never removes the old one.
            List<String> chain = new ArrayList<>();
            Map<String, Map<String, Object>> metadataByNode = new HashMap<>();
            chain.add("User");

            if (hasGateway) {
                chain.add(gatewayName);
                metadataByNode.put(gatewayName, nodeMetadata(TracingConstants.SpanKind.GATEWAY,
                    "Gateway", gatewayRole, gatewayPolicies, ""));
            }
            // The agent that owns the conversation, when the caller names one and it is not
            // simply this same agent - an application reports the orchestrator on every call,
            // including the calls the orchestrator makes itself, and a node must not parent itself.
            boolean hasOrchestrator = !orchestratorName.isEmpty()
                && !orchestratorName.equals(agentNode);
            if (hasOrchestrator) {
                chain.add(orchestratorName);
                // Typed as an agent deliberately: the dashboard maps node types by substring and
                // has no orchestrator category, so anything else renders as "Internal Service".
                metadataByNode.put(orchestratorName, nodeMetadata(TracingConstants.SpanKind.AGENT,
                    "AI Agent", executionRole, rolePolicies, ""));
            }
            if (!agentNode.isEmpty()) {
                chain.add(agentNode);
                metadataByNode.put(agentNode, nodeMetadata(TracingConstants.SpanKind.AGENT,
                    "AI Agent", executionRole, rolePolicies, ""));
            }
            if (hasMcpServer) {
                // The gateway's identity is what reaches the backend, so that is the role worth
                // showing here. With no Gateway hop the harness- keys hold that same role by the
                // aliasing above, which is what this node already showed before the chain existed.
                chain.add(mcpServerHost);
                metadataByNode.put(mcpServerHost, nodeMetadata(TracingConstants.SpanKind.MCP_SERVER,
                    "MCP Server",
                    hasGateway ? gatewayRole : executionRole,
                    hasGateway ? gatewayPolicies : rolePolicies,
                    mcpServerHost));
            }
            // Every hop above can decline, and a chain of just "User" has nothing to draw.
            if (chain.size() == 1) {
                String fallback = extractBotName(botName);
                chain.add(fallback);
                metadataByNode.put(fallback, nodeMetadata(TracingConstants.SpanKind.AGENT,
                    "AI Agent", executionRole, rolePolicies, ""));
            }

            Map<String, ServiceGraphEdgeInfo> edges = new HashMap<>();
            // Keyed and targeted by the same name — the incoming edge is what gives a node its
            // type; a node that is only ever a source has no type and the UI falls back to
            // "Internal Service" (same pattern as buildServiceGraphFromSpans in HttpCallParser,
            // used by Copilot/Snowflake).
            for (int depth = 1; depth < chain.size(); depth++) {
                String node = chain.get(depth);
                Map<String, Object> metadata = metadataByNode.get(node);
                metadata.put(CHAIN_DEPTH, depth);
                edges.put(node, new ServiceGraphEdgeInfo(chain.get(depth - 1), node, metadata));
            }

            String leaf = chain.get(chain.size() - 1);
            int leafDepth = chain.size() - 1;
            // A model is called by the agent; with no agent hop the leaf is the best stand-in.
            String modelCaller = !agentNode.isEmpty() ? agentNode : leaf;
            int modelDepth = chain.indexOf(modelCaller) + 1;

            // LLM Call edge. Skipped when the model is unknown: a gateway
            // interceptor sees MCP tool traffic and never a model call, so it sends
            // "model" empty to satisfy the validity check without naming something
            // it cannot know. Keying an edge on "" would put a nameless node in the
            // graph for every such request.
            if (!model.isEmpty() && !model.equals("unknown")) {
                Map<String, Object> llmMetadata = new HashMap<>();
                llmMetadata.put("type", "llmCall");
                llmMetadata.put("edgeParam", "Call to model");
                llmMetadata.put(CHAIN_DEPTH, modelDepth);
                edges.put(model, new ServiceGraphEdgeInfo(modelCaller, model, llmMetadata));
            }

            // Classic Bedrock reports observed calls in the same summary as AgentCore.
            // AWS Quick shares this parser but does not emit Bedrock tool inventory.
            boolean agentCore = AGENT_TYPE_AGENTCORE.equals(agentType);
            boolean classicBedrock = !agentCore && !isMcpServer && Constants.AI_AGENT_SOURCE_AWS_BEDROCK.equals(
                tagValue(tagsMap, Constants.AI_AGENT_TAG_SOURCE));
            if (agentCore || classicBedrock) {
                JsonNode toolsSummary = awsMetadata.path("traceData").path("toolsSummary");
                JsonNode toolsActuallyUsed = toolsSummary.path("tools");

                if (toolsActuallyUsed.isArray() && toolsActuallyUsed.size() > 0) {
                    // Reflects what this specific request actually called, not just what
                    // the harness has configured — one edge per distinct tool used.
                    int totalToolCalls = toolsSummary.path("totalToolCalls").asInt(0);
                    for (JsonNode toolNameNode : toolsActuallyUsed) {
                        String toolName = toolNameNode.asText("unknown");
                        if (!agentCore && (!toolNameNode.isTextual() || !isToolName(toolName)
                                || edges.containsKey(toolName))) {
                            continue;
                        }
                        Map<String, Object> toolsMetadata = new HashMap<>();
                        toolsMetadata.put("type", isMcpServer ? TracingConstants.SpanKind.MCP_TOOL : TracingConstants.SpanKind.TOOL);
                        toolsMetadata.put("edgeParam", isMcpServer ? "MCP tool call" : "tool call");
                        if (agentCore || totalToolCalls > 0) {
                            toolsMetadata.put("totalToolCalls", totalToolCalls);
                        }
                        toolsMetadata.put(CHAIN_DEPTH, leafDepth + 1);
                        edges.put(toolName, new ServiceGraphEdgeInfo(leaf, toolName, toolsMetadata));
                    }
                } else if (agentCore) {
                    // No tool was actually called in this request — fall back to the
                    // harness's static configuration so the graph still shows what it can do.
                    String tools = awsMetadata.path("harness-configured-tools").asText("unknown");
                    if (!tools.isEmpty() && !tools.equals("unknown")) {
                        Map<String, Object> toolsMetadata = new HashMap<>();
                        toolsMetadata.put("type", isMcpServer ? TracingConstants.SpanKind.MCP_TOOL : TracingConstants.SpanKind.TOOL);
                        toolsMetadata.put("edgeParam", isMcpServer ? "configured MCP tools" : "configured tools");
                        toolsMetadata.put(CHAIN_DEPTH, leafDepth + 1);
                        edges.put(tools, new ServiceGraphEdgeInfo(leaf, tools, toolsMetadata));
                    }
                }
            }

            if (agentCore) {
                // Add skills edge (always static config — we don't yet extract per-call skill usage)
                String skills = awsMetadata.path("harness-configured-skills").asText("unknown");
                if (!skills.isEmpty() && !skills.equals("unknown")) {
                    Map<String, Object> skillsMetadata = new HashMap<>();
                    skillsMetadata.put("type", "skill");
                    skillsMetadata.put("edgeParam", "configured skills");
                    skillsMetadata.put(CHAIN_DEPTH, leafDepth + 1);
                    edges.put(skills, new ServiceGraphEdgeInfo(leaf, skills, skillsMetadata));
                }
            }

            return edges;

        } catch (Exception e) {
            throw new Exception("Failed to extract Bedrock Agent service graph: " + e.getMessage(), e);
        }
    }

    @Override
    public String getSourceType() {
        return SOURCE_TYPE;
    }

    // The HTTP-level "bot-name" tag (also used to name the collection itself) is the
    // agent's identity — awsMetadata's own traceData can be empty (e.g. a plain
    // Converse call), so it's not a reliable source to derive a name from.
    private String extractBotName(String botName) {
        return (botName != null && !botName.isEmpty()) ? botName : "Bedrock Agent";
    }

    private List<Span> buildSpansFromExecutionFlow(String traceId, String rootSpanId, JsonNode executionFlow) {
        List<Span> spans = new ArrayList<>();
        String parentSpanId = rootSpanId;

        if (!executionFlow.isArray()) {
            return spans;
        }

        // executionFlow steps form a linear chain (each step's parent is the previous
        // step), so depth == position in the chain.
        int depth = 0;
        for (JsonNode step : executionFlow) {
            String spanId = UUID.randomUUID().toString();
            String stepType = step.path("type").asText("unknown");
            String spanKind = mapStepTypeToSpanKind(stepType, step);
            String name = step.path("name").asText(step.path("tool").asText("unknown"));

            Map<String, Object> input = new HashMap<>();
            input.put("type", stepType);
            if ("tool-call".equalsIgnoreCase(stepType)) {
                input.put("tool", step.path("tool").asText("unknown"));
                input.put("action", step.path("action").asText("unknown"));
            }

            // The tool's actual result/error text (empty for non-tool-call steps, e.g. the
            // root "agent" step). See looksLikeFailure() for why this is a heuristic.
            String result = step.path("result").asText("");
            boolean failed = looksLikeFailure(result);

            Map<String, Object> output = new HashMap<>();
            output.put("completed", !failed);
            if (!result.isEmpty()) {
                output.put("result", result);
            }

            long stepTimeMillis = System.currentTimeMillis();
            Span span = Span.builder()
                .id(spanId)
                .traceId(traceId)
                .parentSpanId(parentSpanId)
                .spanKind(spanKind)
                .name(name)
                .startTimeMillis(stepTimeMillis)
                .endTimeMillis(stepTimeMillis)
                .status(failed ? "error" : "success")
                .input(input)
                .output(output)
                .metadata(extractStepMetadata(step, stepType))
                .depth(depth++)
                .tags(Arrays.asList(SOURCE_TYPE, stepType))
                .build();

            spans.add(span);
            parentSpanId = spanId; // Set as parent for next span
        }

        return spans;
    }

    private String mapStepTypeToSpanKind(String stepType, JsonNode step) {
        if ("agent".equalsIgnoreCase(stepType)) {
            return TracingConstants.SpanKind.AGENT;
        }
        if ("tool-call".equalsIgnoreCase(stepType)) {
            return TracingConstants.SpanKind.TOOL;
        }
        if ("llm-call".equalsIgnoreCase(stepType)) {
            return TracingConstants.SpanKind.LLM;
        }
        return TracingConstants.SpanKind.TASK;
    }

    private Map<String, Object> extractStepMetadata(JsonNode step, String stepType) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("type", stepType);
        metadata.put("sourceType", SOURCE_TYPE);

        if ("tool-call".equalsIgnoreCase(stepType)) {
            metadata.put("tool", step.path("tool").asText("unknown"));
            metadata.put("action", step.path("action").asText("unknown"));
            metadata.put("toolUseId", step.path("toolUseId").asText(""));
            metadata.put("result", step.path("result").asText(""));
        }

        if (step.has("description")) {
            metadata.put("description", step.path("description").asText(""));
        }

        return metadata;
    }

    private Map<String, Object> buildTraceMetadata(JsonNode awsMetadata, String agentType, JsonNode toolsSummary) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("sourceType", SOURCE_TYPE);
        metadata.put("agentType", agentType);
        metadata.put("model", awsMetadata.path("model").asText("unknown"));

        // Add role information
        if (agentType.equals(AGENT_TYPE_AGENTCORE)) {
            metadata.put("harnessExecutionRole", awsMetadata.path(FIELD_HARNESS_ROLE).asText(""));
            metadata.put("runtimeExecutionRole", awsMetadata.path(FIELD_RUNTIME_ROLE).asText(""));
            metadata.put("configuredTools", awsMetadata.path("harness-configured-tools").asText(""));
            metadata.put("configuredSkills", awsMetadata.path("harness-configured-skills").asText(""));
        } else {
            metadata.put("bedrockExecutionRole", awsMetadata.path(FIELD_BEDROCK_ROLE).asText(""));
        }

        // Add execution summary
        if (!toolsSummary.isMissingNode()) {
            metadata.put("toolCount", toolsSummary.path("totalToolCalls").asInt(0));
            metadata.put("executionPattern", toolsSummary.path("executionPattern").asText(""));
        }

        return metadata;
    }
}
