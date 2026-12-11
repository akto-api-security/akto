package com.akto.tracing.vertex;

import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.dto.tracing.Span;
import com.akto.tracing.TraceParseResult;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * vertexMetadata as the AKTO Google Cloud Vertex AI connector (vertex-shield) sends it → service-graph
 * edges (what the dashboard's agent graph draws) and traces.
 */
public class VertexTraceParserTest {

    private final VertexTraceParser parser = VertexTraceParser.getInstance();

    /** The collection key vertex-shield uses as bot-name: slug(display name).project id. */
    private static final String BOT = "weather-agent.prod-433206";

    private static final String AGENT_TRAFFIC = "{\"vertex-source\":\"AGENT\",\"agent-name\":\"weather-agent\",\"agent-id\":\"5890123456789012345\","
        + "\"agent-kind\":\"google-adk\",\"model\":\"gemini-2.5-flash\",\"project\":\"prod-433206\",\"location\":\"us-central1\","
        + "\"session-id\":\"sess_1\",\"request-id\":\"trace-1\",\"caller\":\"demo_user\",\"content-captured\":true,\"record-source\":\"trace\","
        + "\"latencyMs\":2000,\"statusCode\":200,\"finishReason\":\"stop\",\"traceData\":{\"executionFlow\":["
        + "{\"step\":0,\"type\":\"agent\",\"name\":\"weather-agent\",\"action\":\"orchestrate\",\"description\":\"Agent orchestrating tool calls\"},"
        + "{\"step\":1,\"type\":\"llm-call\",\"name\":\"call_llm\",\"model\":\"gemini-2.5-flash\",\"inputTokens\":5891,\"outputTokens\":536},"
        + "{\"step\":2,\"type\":\"tool-call\",\"tool\":\"get_weather\",\"action\":\"function\",\"toolUseId\":\"adk-1\",\"result\":\"18 C\"}],"
        + "\"toolsSummary\":{\"agentOrchestrator\":\"weather-agent\",\"tools\":[\"get_weather\"],\"actions\":[\"function\"],\"totalToolCalls\":1,"
        + "\"toolServers\":{},\"executionPattern\":\"weather-agent→get_weather\"}}}";

    private static ServiceGraphEdgeInfo edge(Map<String, ServiceGraphEdgeInfo> edges, String node) {
        ServiceGraphEdgeInfo e = edges.get(node);
        assertNotNull(e, "missing node " + node + " in " + edges.keySet());
        return e;
    }

    // ---------------------------------------------------------------- agent

    @Test
    public void agentTrafficDrawsAgentModelAndTools() throws Exception {
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(AGENT_TRAFFIC, BOT);

        ServiceGraphEdgeInfo agent = edge(edges, BOT);
        assertEquals("User", agent.getSourceService());
        assertEquals("agent", agent.getMetadata().get("type"));
        assertEquals("AI Agent", agent.getMetadata().get("edgeParam"));
        assertEquals("google-adk", agent.getMetadata().get("kind"));
        assertEquals("gemini-2.5-flash", agent.getMetadata().get("model"));
        assertEquals("prod-433206", agent.getMetadata().get("project"));
        assertEquals("us-central1", agent.getMetadata().get("location"));
        assertEquals(BOT, edge(edges, "gemini-2.5-flash").getSourceService());
        assertEquals("llmCall", edge(edges, "gemini-2.5-flash").getMetadata().get("type"));
        ServiceGraphEdgeInfo tool = edge(edges, "get_weather");
        assertEquals(BOT, tool.getSourceService());
        assertEquals("tool", tool.getMetadata().get("type"));
        assertEquals(1, tool.getMetadata().get("totalToolCalls"));
        assertEquals(3, edges.size());
    }

    @Test
    public void agentTrafficBuildsTraceWithSpansAndUsageTokens() throws Exception {
        assertTrue(parser.canParse(AGENT_TRAFFIC));
        assertFalse(parser.isDiscovery(AGENT_TRAFFIC));
        TraceParseResult result = parser.parse(AGENT_TRAFFIC, BOT, 5891, 536);

        assertEquals(BOT, result.getTrace().getAiAgentName(), "the bot-name (collection key) names the agent");
        assertEquals(BOT + " - gemini-2.5-flash", result.getTrace().getName());
        assertEquals("success", result.getTrace().getStatus());
        assertEquals(6427, result.getTrace().getTotalTokens());
        assertEquals(5891, result.getTrace().getTotalInputTokens());
        assertEquals(536, result.getTrace().getTotalOutputTokens());
        assertEquals(3, result.getSpans().size());
        assertEquals(Arrays.asList("agent", "llm", "tool"),
            result.getSpans().stream().map(Span::getSpanKind).collect(Collectors.toList()));
        assertEquals("get_weather", result.getSpans().get(2).getMetadata().get("tool"));
        assertEquals("sess_1", result.getTrace().getMetadata().get("sessionId"));
        assertEquals("trace", result.getTrace().getMetadata().get("recordSource"));
        assertEquals("AGENT", result.getTrace().getMetadata().get("vertexSource"));
        assertEquals("gcp-vertex-ai", result.getTrace().getMetadata().get("sourceType"));
        assertEquals(1, result.getTrace().getMetadata().get("toolCount"));
    }

    @Test
    public void traceFallsBackToDisplayNameWithoutBotName() throws Exception {
        assertEquals("weather-agent", parser.parse(AGENT_TRAFFIC, null, 0, 0).getTrace().getAiAgentName());
        assertEquals("Google Cloud Vertex AI", parser.parse("{\"vertex-source\":\"AGENT\"}", null, 0, 0).getTrace().getAiAgentName());
    }

    @Test
    public void failedCallIsAnErrorTrace() throws Exception {
        String json = "{\"vertex-source\":\"AGENT\",\"agent-name\":\"a\",\"model\":\"m\",\"statusCode\":500}";
        assertEquals("error", parser.parse(json, null, 0, 0).getTrace().getStatus());
    }

    @Test
    public void sessionRecordWithoutStepsHasNoSpansAndStillDrawsAgentAndModel() throws Exception {
        String json = "{\"vertex-source\":\"AGENT\",\"agent-name\":\"weather-agent\",\"model\":\"gemini-2.5-flash\",\"record-source\":\"session\"}";
        TraceParseResult result = parser.parse(json, BOT, 0, 0);
        assertEquals(0, result.getSpans().size());
        assertEquals(0, result.getTrace().getTotalTokens());
        assertFalse(result.getTrace().getMetadata().containsKey("toolCount"));

        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, BOT);
        assertEquals(2, edges.size());
        assertEquals("User", edge(edges, BOT).getSourceService());
        assertEquals(BOT, edge(edges, "gemini-2.5-flash").getSourceService());
    }

    @Test
    public void agentDiscoveryDrawsConfiguredToolsButNoTrace() throws Exception {
        String json = "{\"resourceType\":\"AGENT\",\"vertex-source\":\"AGENT\",\"resource-name\":\"weather-agent\",\"project\":\"prod-433206\","
            + "\"location\":\"us-central1\",\"agent-id\":\"5890123456789012345\",\"agent-kind\":\"google-adk\",\"description\":\"Answers weather questions\","
            + "\"service-account\":\"sa@prod-433206.iam.gserviceaccount.com\",\"identity-type\":\"SERVICE_ACCOUNT\",\"telemetry\":\"on\","
            + "\"content-capture\":\"off\",\"class-methods\":[\"query\",\"stream_query\"],\"labels\":{\"env\":\"prod\"},"
            + "\"createdAt\":\"2026-11-20T08:15:30Z\",\"updatedAt\":\"2026-12-02T10:01:12Z\",\"configured-tools\":[\"get_weather\",\"get_alerts\"]}";
        assertTrue(parser.canParse(json));
        assertTrue(parser.isDiscovery(json));
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, BOT);

        ServiceGraphEdgeInfo agent = edge(edges, BOT);
        assertEquals("User", agent.getSourceService());
        assertEquals("AI Agent", agent.getMetadata().get("edgeParam"));
        assertEquals("google-adk", agent.getMetadata().get("kind"));
        assertEquals("Answers weather questions", agent.getMetadata().get("description"));
        assertEquals("sa@prod-433206.iam.gserviceaccount.com", agent.getMetadata().get("serviceAccount"));
        assertEquals("on", agent.getMetadata().get("telemetry"));
        assertEquals("off", agent.getMetadata().get("contentCapture"));
        assertEquals(Arrays.asList("query", "stream_query"), agent.getMetadata().get("classMethods"));
        assertEquals("2026-11-20T08:15:30Z", agent.getMetadata().get("createdAt"));
        assertEquals("2026-12-02T10:01:12Z", agent.getMetadata().get("updatedAt"));
        assertEquals(Arrays.asList("get_weather", "get_alerts"), agent.getMetadata().get("toolsList"));
        assertEquals(BOT, edge(edges, "get_weather").getSourceService());
        assertEquals("tool", edge(edges, "get_alerts").getMetadata().get("type"));
        assertEquals(3, edges.size(), "the model lives inside the agent package, so discovery draws none");
    }

    @Test
    public void agentDiscoveryWithModelDrawsTheModelEdge() throws Exception {
        String json = "{\"resourceType\":\"AGENT\",\"vertex-source\":\"AGENT\",\"resource-name\":\"a\",\"model\":\"gemini-2.5-pro\"}";
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, "a.p");
        assertEquals("a.p", edge(edges, "gemini-2.5-pro").getSourceService());
    }

    @Test
    public void trafficHangsAToolUnderItsMcpServerWhenKnown() throws Exception {
        String traffic = "{\"vertex-source\":\"AGENT\",\"agent-name\":\"weather-agent\",\"model\":\"gemini-2.5-flash\",\"traceData\":{\"executionFlow\":[],"
            + "\"toolsSummary\":{\"tools\":[\"get_forecast\",\"get_weather\",\"local_tool\"],\"totalToolCalls\":3,"
            + "\"toolServers\":{\"get_forecast\":\"weather-mcp.prod-433206\",\"local_tool\":\"local\"}}}}";
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(traffic, BOT);

        ServiceGraphEdgeInfo server = edge(edges, "weather-mcp.prod-433206");
        assertEquals(BOT, server.getSourceService(), "the agent -> server edge is ensured");
        assertEquals("mcp_server", server.getMetadata().get("type"));
        ServiceGraphEdgeInfo tool = edge(edges, "get_forecast");
        assertEquals("weather-mcp.prod-433206", tool.getSourceService());
        assertEquals("mcp_tool", tool.getMetadata().get("type"));
        assertEquals(3, tool.getMetadata().get("totalToolCalls"));
        assertEquals(BOT, edge(edges, "get_weather").getSourceService(), "a tool without a server stays under the agent");
        assertEquals(BOT, edge(edges, "local_tool").getSourceService(), "tool-server \"local\" is not an MCP server");
        assertNull(edges.get("local"));
    }

    // ---------------------------------------------------------------- model

    @Test
    public void modelTrafficIsTheNodeTheUserTalksTo() throws Exception {
        String json = "{\"vertex-source\":\"MODEL\",\"agent-name\":\"gemini-2.5-flash\",\"agent-kind\":\"model\",\"model\":\"gemini-2.5-flash\","
            + "\"project\":\"p\",\"location\":\"us-central1\",\"record-source\":\"audit-log\",\"statusCode\":200}";
        String bot = "gemini-2-5-flash.p";
        assertFalse(parser.isDiscovery(json));
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, bot);

        ServiceGraphEdgeInfo model = edge(edges, bot);
        assertEquals("User", model.getSourceService());
        assertEquals("llmCall", model.getMetadata().get("type"));
        assertEquals("Call to model", model.getMetadata().get("edgeParam"));
        assertEquals("gemini-2.5-flash", model.getMetadata().get("model"));
        assertEquals("us-central1", model.getMetadata().get("location"));
        assertEquals("Vertex AI model, called directly", model.getMetadata().get("description"));
        assertEquals(1, edges.size());

        TraceParseResult result = parser.parse(json, bot, 12, 20);
        assertEquals("MODEL", result.getTrace().getMetadata().get("vertexSource"));
        assertEquals(32, result.getTrace().getTotalTokens());
    }

    @Test
    public void endpointDiscoveryDrawsTheEndpoint() throws Exception {
        String json = "{\"resourceType\":\"ENDPOINT\",\"vertex-source\":\"MODEL\",\"resource-name\":\"support-classifier\",\"model\":\"support-classifier-v3\","
            + "\"deployed-models\":[{\"id\":\"1\",\"model\":\"support-classifier-v3\",\"name\":\"deployed-a\"},{\"id\":\"2\",\"name\":\"deployed-b\"}],"
            + "\"request-response-logging\":\"on\",\"project\":\"p\",\"location\":\"us-central1\"}";
        assertTrue(parser.isDiscovery(json));
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, "support-classifier.p");

        ServiceGraphEdgeInfo d = edge(edges, "support-classifier.p");
        assertEquals("User", d.getSourceService());
        assertEquals("llmCall", d.getMetadata().get("type"));
        assertEquals(Arrays.asList("support-classifier-v3", "deployed-b"), d.getMetadata().get("deployedModels"));
        assertEquals("on", d.getMetadata().get("requestResponseLogging"));
        assertEquals("Vertex AI endpoint", d.getMetadata().get("description"));
        assertEquals(1, edges.size());
    }

    @Test
    public void registryAndPublisherModelDiscoveryDrawTheModel() throws Exception {
        String registry = "{\"resourceType\":\"MODEL\",\"vertex-source\":\"MODEL\",\"resource-name\":\"my-model\",\"model\":\"my-model\","
            + "\"model-version\":\"3\",\"model-source\":\"MODEL_GARDEN\"}";
        ServiceGraphEdgeInfo m = edge(parser.extractServiceGraph(registry, "my-model.p"), "my-model.p");
        assertEquals("3", m.getMetadata().get("modelVersion"));
        assertEquals("MODEL_GARDEN", m.getMetadata().get("modelSource"));
        assertEquals("Vertex AI registry model", m.getMetadata().get("description"));

        // vertex-source absent: the resource type alone says it is a model.
        String publisher = "{\"resourceType\":\"PUBLISHER_MODEL\",\"model\":\"claude-sonnet-5\",\"publisher\":\"anthropic\","
            + "\"model-version\":\"20260301\",\"locations\":[\"us-east5\"]}";
        ServiceGraphEdgeInfo p = edge(parser.extractServiceGraph(publisher, "claude-sonnet-5.p"), "claude-sonnet-5.p");
        assertEquals("anthropic", p.getMetadata().get("publisher"));
        assertEquals("llmCall", p.getMetadata().get("type"));
        assertEquals("Vertex AI publisher model", p.getMetadata().get("description"));
    }

    @Test
    public void unnamedModelFallsBackToItsModelId() throws Exception {
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph("{\"vertex-source\":\"MODEL\",\"model\":\"gemini-2.5-flash\"}", null);
        assertEquals("User", edge(edges, "gemini-2.5-flash").getSourceService());
        assertTrue(parser.extractServiceGraph("{\"vertex-source\":\"MODEL\",\"model\":\"unknown\"}", null).isEmpty());
    }

    // ---------------------------------------------------------------- MCP server

    @Test
    public void mcpServerDiscoveryDrawsServerAndItsTools() throws Exception {
        String json = "{\"resourceType\":\"MCP_SERVER\",\"vertex-source\":\"MCP_SERVER\",\"resource-name\":\"weather-mcp\",\"project\":\"prod-433206\","
            + "\"location\":\"us-central1\",\"url\":\"https://weather-mcp-abc123-uc.a.run.app/mcp\",\"description\":\"Forecast and alerts\","
            + "\"tools\":[\"get_forecast\",\"get_alerts\"],\"registry\":\"agent-registry\"}";
        assertTrue(parser.canParse(json));
        assertTrue(parser.isDiscovery(json));
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, "weather-mcp.prod-433206");

        ServiceGraphEdgeInfo server = edge(edges, "weather-mcp.prod-433206");
        assertEquals("User", server.getSourceService());
        assertEquals("mcp_server", server.getMetadata().get("type"));
        assertEquals("MCP Server", server.getMetadata().get("edgeParam"));
        assertEquals("https://weather-mcp-abc123-uc.a.run.app/mcp", server.getMetadata().get("endpointUrl"));
        assertEquals(Arrays.asList("get_forecast", "get_alerts"), server.getMetadata().get("toolsList"));
        assertEquals("Forecast and alerts", server.getMetadata().get("description"));
        assertEquals("prod-433206", server.getMetadata().get("project"));

        ServiceGraphEdgeInfo tool = edge(edges, "get_alerts");
        assertEquals("weather-mcp.prod-433206", tool.getSourceService());
        assertEquals("mcp_tool", tool.getMetadata().get("type"));
        assertEquals("get_alerts", tool.getMetadata().get("toolName"));
        assertEquals(3, edges.size());
    }

    @Test
    public void mcpServerWithoutToolsDrawsOnlyTheServer() throws Exception {
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(
            "{\"resourceType\":\"MCP_SERVER\",\"vertex-source\":\"MCP_SERVER\",\"resource-name\":\"s\",\"tools\":[]}", "s.p");
        assertEquals(Collections.singleton("s.p"), edges.keySet());
        assertFalse(edges.get("s.p").getMetadata().containsKey("toolsList"));
    }

    // ---------------------------------------------------------------- rejection

    @Test
    public void unnamedAgentFallsBackToBotName() throws Exception {
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph("{\"vertex-source\":\"AGENT\",\"model\":\"unknown\"}", "from-tag");
        assertEquals(1, edges.size());
        assertEquals("User", edge(edges, "from-tag").getSourceService());
    }

    @Test
    public void malformedAndNonVertexInputIsRejected() throws Exception {
        assertFalse(parser.canParse(null));
        assertFalse(parser.canParse("not json"));
        assertFalse(parser.canParse("[]"));
        assertFalse(parser.canParse("{\"model\":\"m\"}"));
        // another connector's block is not ours: foundry-source / alibaba keys do not make a Vertex record
        assertFalse(parser.canParse("{\"foundry-source\":\"AGENT\",\"agent-name\":\"a\",\"model\":\"m\"}"));
        assertFalse(parser.canParse("{\"agent-name\":\"a\",\"model\":\"m\",\"traceData\":{}}"));
        assertFalse(parser.isDiscovery("not json"));
        assertFalse(parser.isDiscovery("{\"vertex-source\":\"AGENT\"}"));
        assertThrows(Exception.class, () -> parser.parse("{\"model\":\"m\"}"));
        assertThrows(Exception.class, () -> parser.parse("{\"foundry-source\":\"AGENT\"}", "b", 0, 0));
        assertThrows(Exception.class, () -> parser.extractServiceGraph("{\"model\":\"m\"}"));
        assertEquals("gcp-vertex-ai", parser.getSourceType());
    }
}
