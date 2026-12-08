package com.akto.tracing.foundry;

import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.dto.tracing.Span;
import com.akto.tracing.TraceParseResult;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * foundryMetadata as the AKTO Foundry connector (foundry-shield) sends it → service-graph edges
 * (what the dashboard's agent graph draws) and traces.
 */
public class FoundryTraceParserTest {

    private final FoundryTraceParser parser = FoundryTraceParser.getInstance();

    private static final String AGENT_TRAFFIC = "{\"foundry-source\":\"AGENT\",\"agent-name\":\"green-agent\",\"agent-id\":\"green-agent:2\","
        + "\"agent-version\":\"2\",\"agent-kind\":\"prompt\",\"model\":\"model-router\",\"project\":\"proj\",\"resource\":\"acct\","
        + "\"region\":\"southindia\",\"conversation-id\":\"conv_1\",\"response-id\":\"resp_1\",\"caller\":\"501281c3\","
        + "\"instructions\":\"answer\",\"configured-tools\":[\"mcp:green-toolbox\"],\"latencyMs\":2000,\"statusCode\":200,"
        + "\"finishReason\":\"stop\",\"traceData\":{\"executionFlow\":["
        + "{\"step\":0,\"type\":\"agent\",\"name\":\"green-agent\",\"action\":\"orchestrate\",\"description\":\"Agent orchestrating tool calls\"},"
        + "{\"step\":1,\"type\":\"llm-call\",\"name\":\"chat model-router\",\"model\":\"model-router\",\"inputTokens\":5891,\"outputTokens\":536},"
        + "{\"step\":2,\"type\":\"tool-call\",\"tool\":\"web_search\",\"action\":\"extension\",\"toolUseId\":\"call_1\",\"result\":\"Retrieved 1 documents\"}],"
        + "\"toolsSummary\":{\"agentOrchestrator\":\"green-agent\",\"tools\":[\"web_search\"],\"actions\":[\"extension\"],\"totalToolCalls\":1,\"executionPattern\":\"green-agent→web_search\"}}}";

    private static ServiceGraphEdgeInfo edge(Map<String, ServiceGraphEdgeInfo> edges, String node) {
        ServiceGraphEdgeInfo e = edges.get(node);
        assertNotNull(e, "missing node " + node + " in " + edges.keySet());
        return e;
    }

    @Test
    public void agentTrafficDrawsAgentModelAndTools() throws Exception {
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(AGENT_TRAFFIC, "green-agent");

        ServiceGraphEdgeInfo agent = edge(edges, "green-agent");
        assertEquals("User", agent.getSourceService());
        assertEquals("agent", agent.getMetadata().get("type"));
        assertEquals("AI Agent", agent.getMetadata().get("edgeParam"));
        assertEquals("prompt", agent.getMetadata().get("kind"));
        assertEquals(Arrays.asList("mcp:green-toolbox"), agent.getMetadata().get("toolsList"));
        assertEquals("southindia", agent.getMetadata().get("region"));
        assertEquals("green-agent", edge(edges, "model-router").getSourceService());
        assertEquals("llmCall", edge(edges, "model-router").getMetadata().get("type"));
        ServiceGraphEdgeInfo tool = edge(edges, "web_search");
        assertEquals("green-agent", tool.getSourceService());
        assertEquals("tool", tool.getMetadata().get("type"));
        assertEquals(1, tool.getMetadata().get("totalToolCalls"));
        assertEquals(3, edges.size(), "configured-tools is hover-only on traffic");
    }

    @Test
    public void agentTrafficBuildsTraceWithSpansAndUsageTokens() throws Exception {
        assertTrue(parser.canParse(AGENT_TRAFFIC));
        assertFalse(parser.isDiscovery(AGENT_TRAFFIC));
        TraceParseResult result = parser.parse(AGENT_TRAFFIC, null, 5891, 536);

        assertEquals("green-agent", result.getTrace().getAiAgentName());
        assertEquals("green-agent - model-router", result.getTrace().getName());
        assertEquals("success", result.getTrace().getStatus());
        assertEquals(6427, result.getTrace().getTotalTokens());
        assertEquals(5891, result.getTrace().getTotalInputTokens());
        assertEquals(3, result.getSpans().size());
        assertEquals(Arrays.asList("agent", "llm", "tool"),
            result.getSpans().stream().map(Span::getSpanKind).collect(java.util.stream.Collectors.toList()));
        assertEquals("web_search", result.getSpans().get(2).getMetadata().get("tool"));
        assertEquals("conv_1", result.getTrace().getMetadata().get("conversationId"));
        assertEquals(1, result.getTrace().getMetadata().get("toolCount"));
    }

    @Test
    public void failedCallIsAnErrorTrace() throws Exception {
        String json = "{\"foundry-source\":\"AGENT\",\"agent-name\":\"a\",\"model\":\"m\",\"statusCode\":500}";
        assertEquals("error", parser.parse(json, null, 0, 0).getTrace().getStatus());
    }

    @Test
    public void workflowIsDrawnAsWorkflow() throws Exception {
        String json = "{\"foundry-source\":\"WORKFLOW\",\"agent-name\":\"triage-flow\",\"agent-kind\":\"workflow\",\"model\":\"gpt-4o-mini\"}";
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, "triage-flow");

        assertEquals("AI Workflow", edge(edges, "triage-flow").getMetadata().get("edgeParam"));
        assertEquals("triage-flow", edge(edges, "gpt-4o-mini").getSourceService());
    }

    @Test
    public void directModelCallIsTheNodeTheUserTalksTo() throws Exception {
        String json = "{\"foundry-source\":\"MODEL\",\"agent-name\":\"akto-test-gpt4omini\",\"model\":\"gpt-4o-mini\",\"project\":\"p\"}";
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, "akto-test-gpt4omini");

        ServiceGraphEdgeInfo model = edge(edges, "akto-test-gpt4omini");
        assertEquals("User", model.getSourceService());
        assertEquals("llmCall", model.getMetadata().get("type"));
        assertEquals("gpt-4o-mini", model.getMetadata().get("model"));
        assertEquals(1, edges.size());
    }

    @Test
    public void agentDiscoveryDrawsConfiguredToolsButNoTrace() throws Exception {
        String json = "{\"resourceType\":\"AGENT\",\"foundry-source\":\"AGENT\",\"resource-name\":\"calm-agent\",\"agent-kind\":\"prompt\","
            + "\"model\":\"model-router\",\"configured-tools\":[\"web_search\",\"mcp:calm-toolbox\"],\"description\":\"d\"}";
        assertTrue(parser.isDiscovery(json));
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, "calm-agent");

        assertEquals("User", edge(edges, "calm-agent").getSourceService());
        assertEquals("d", edge(edges, "calm-agent").getMetadata().get("description"));
        assertEquals("calm-agent", edge(edges, "model-router").getSourceService());
        assertEquals("calm-agent", edge(edges, "web_search").getSourceService());
        assertEquals("tool", edge(edges, "mcp:calm-toolbox").getMetadata().get("type"));
        assertEquals(4, edges.size());
    }

    @Test
    public void deploymentDiscoveryDrawsTheDeployment() throws Exception {
        String json = "{\"resourceType\":\"MODEL_DEPLOYMENT\",\"foundry-source\":\"MODEL\",\"resource-name\":\"akto-test-gpt4omini\","
            + "\"model\":\"gpt-4o-mini\",\"model-version\":\"2024-07-18\",\"sku\":\"GlobalStandard\",\"capacity\":1,\"resource\":\"acct\"}";
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, null);

        ServiceGraphEdgeInfo d = edge(edges, "akto-test-gpt4omini");
        assertEquals("User", d.getSourceService());
        assertEquals("2024-07-18", d.getMetadata().get("modelVersion"));
        assertEquals("GlobalStandard", d.getMetadata().get("sku"));
        assertEquals(1, d.getMetadata().get("capacity"));
        assertEquals("Foundry model deployment", d.getMetadata().get("description"));
    }

    @Test
    public void unnamedAgentFallsBackToBotName() throws Exception {
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph("{\"foundry-source\":\"AGENT\",\"model\":\"unknown\"}", "from-tag");
        assertEquals(1, edges.size());
        assertEquals("User", edge(edges, "from-tag").getSourceService());
    }

    @Test
    public void malformedInputIsRejected() throws Exception {
        assertFalse(parser.canParse(null));
        assertFalse(parser.canParse("not json"));
        assertFalse(parser.canParse("[]"));
        assertFalse(parser.canParse("{\"model\":\"m\"}"));
        assertFalse(parser.isDiscovery("not json"));
        assertThrows(Exception.class, () -> parser.parse("{\"model\":\"m\"}"));
        assertThrows(Exception.class, () -> parser.extractServiceGraph("{\"model\":\"m\"}"));
    }

    @Test
    public void discoveryDrawsAgentMcpServerAndItsTools() throws Exception {
        String inventory = "{\"resourceType\":\"AGENT\",\"foundry-source\":\"AGENT\",\"resource-name\":\"green-agent\",\"model\":\"model-router\","
            + "\"configured-tools\":[\"web_search\"],\"mcp-servers\":[{\"name\":\"green-toolbox\",\"url\":\"https://acct.services.ai.azure.com/api/projects/p/toolboxes/green-toolbox/versions/1/mcp\","
            + "\"tools\":[\"web_search_jf42nd\",\"fetch_page\"]}]}";
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(inventory, "green-agent");

        ServiceGraphEdgeInfo server = edge(edges, "green-toolbox");
        assertEquals("green-agent", server.getSourceService());
        assertEquals("mcp_server", server.getMetadata().get("type"));
        assertEquals("MCP Server", server.getMetadata().get("edgeParam"));
        assertEquals(Arrays.asList("web_search_jf42nd", "fetch_page"), server.getMetadata().get("toolsList"));
        assertTrue(String.valueOf(server.getMetadata().get("endpointUrl")).endsWith("/mcp"));
        ServiceGraphEdgeInfo tool = edge(edges, "web_search_jf42nd");
        assertEquals("green-toolbox", tool.getSourceService());
        assertEquals("mcp_tool", tool.getMetadata().get("type"));
        assertEquals("web_search_jf42nd", tool.getMetadata().get("toolName"));
        assertEquals("green-agent", edge(edges, "web_search").getSourceService(), "non-MCP tools stay under the agent");
    }

    @Test
    public void trafficHangsAToolUnderItsMcpServerWhenKnown() throws Exception {
        String traffic = "{\"foundry-source\":\"AGENT\",\"agent-name\":\"green-agent\",\"model\":\"model-router\",\"traceData\":{\"executionFlow\":[],"
            + "\"toolsSummary\":{\"tools\":[\"web_search_jf42nd\",\"web_search\"],\"totalToolCalls\":2,\"toolServers\":{\"web_search_jf42nd\":\"green-toolbox\"}}}}";
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(traffic, "green-agent");

        assertEquals("green-agent", edge(edges, "green-toolbox").getSourceService(), "the agent -> server edge is ensured");
        ServiceGraphEdgeInfo tool = edge(edges, "web_search_jf42nd");
        assertEquals("green-toolbox", tool.getSourceService());
        assertEquals(2, tool.getMetadata().get("totalToolCalls"));
        assertEquals("green-agent", edge(edges, "web_search").getSourceService(), "a tool without a server stays under the agent");
    }
}
