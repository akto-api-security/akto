package com.akto.tracing.vertex;

import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.tracing.TraceParseResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Records in the shape vertex-shield sends them (written by hand from the connector contract's examples;
 * to be replaced by a capture of a real run): what the connector sends must be understood by the parser,
 * not only the inline fixtures in VertexTraceParserTest.
 *
 * <p>Record order in vertex-shield-sample.json: 0 agent turn with a tool, 1 agent turn from a session event
 * (no tokens, no steps), 2 agent discovery, 3 model traffic, 4 endpoint discovery, 5 MCP server discovery.
 */
public class VertexShieldOutputTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final VertexTraceParser parser = VertexTraceParser.getInstance();

    private static final String AGENT_BOT = "weather-agent.prod-433206";

    private JsonNode records() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/vertex/vertex-shield-sample.json")) {
            return MAPPER.readTree(in);
        }
    }

    private JsonNode payload(int i) throws Exception {
        return MAPPER.readTree(records().get(i).path("responsePayload").asText());
    }

    private JsonNode tags(int i) throws Exception {
        return MAPPER.readTree(records().get(i).path("tag").asText());
    }

    /** The vertexMetadata block of record i, as the parser receives it. */
    private String metadata(int i) throws Exception {
        return payload(i).path(VertexTraceParser.METADATA_KEY).toString();
    }

    @Test
    public void everyRecordCarriesTheTagsTheRuntimeKeysOn() throws Exception {
        for (int i = 0; i < records().size(); i++) {
            JsonNode t = tags(i);
            assertEquals("GCP_VERTEX_AI", t.path("source").asText(), "record " + i);
            assertEquals("Gen AI", t.path("gen-ai").asText(), "record " + i);
            assertFalse(t.path("bot-name").asText().isEmpty(), "record " + i);
            assertEquals(t.path("bot-name").asText(),
                MAPPER.readTree(records().get(i).path("requestHeaders").asText()).path("host").asText(),
                "host header is the collection key, record " + i);
            assertTrue(payload(i).has(VertexTraceParser.METADATA_KEY), "record " + i);
            assertEquals("POST", records().get(i).path("method").asText(), "record " + i);
        }
    }

    @Test
    public void toolUsingAgentTurnBecomesTraceAndGraph() throws Exception {
        String meta = metadata(0);
        assertTrue(parser.canParse(meta));
        assertFalse(parser.isDiscovery(meta));

        JsonNode usage = payload(0).path("usage");
        TraceParseResult result = parser.parse(meta, AGENT_BOT, usage.path("prompt_tokens").asInt(), usage.path("completion_tokens").asInt());
        assertEquals(AGENT_BOT, result.getTrace().getAiAgentName());
        assertEquals(usage.path("prompt_tokens").asInt(), result.getTrace().getTotalInputTokens());
        assertEquals(3, result.getSpans().size(), "agent + llm + tool steps");

        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(meta, AGENT_BOT);
        assertEquals("User", edges.get(AGENT_BOT).getSourceService());
        assertEquals(AGENT_BOT, edges.get("gemini-2.5-flash").getSourceService());
        assertEquals(AGENT_BOT, edges.get("get_weather").getSourceService());
    }

    @Test
    public void sessionTurnWithoutTokensOrStepsStillDrawsAgentAndModel() throws Exception {
        assertEquals(0, payload(1).path("usage").path("prompt_tokens").asInt());
        String meta = metadata(1);
        assertTrue(parser.parse(meta, AGENT_BOT, 0, 0).getSpans().isEmpty());

        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(meta, AGENT_BOT);
        assertEquals("User", edges.get(AGENT_BOT).getSourceService());
        assertNotNull(edges.get("gemini-2.5-flash"));
        assertEquals(2, edges.size());
    }

    @Test
    public void agentDiscoveryDrawsEdgesOnly() throws Exception {
        String agent = metadata(2);
        assertTrue(parser.isDiscovery(agent));
        assertEquals("METADATA_ONLY", tags(2).path("discovery-type").asText());
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(agent, AGENT_BOT);

        ServiceGraphEdgeInfo node = edges.get(AGENT_BOT);
        assertEquals("User", node.getSourceService());
        assertEquals("google-adk", node.getMetadata().get("kind"));
        assertEquals(Arrays.asList("query", "stream_query", "async_stream_query"), node.getMetadata().get("classMethods"));
        assertEquals(AGENT_BOT, edges.get("get_weather").getSourceService());
    }

    @Test
    public void modelTrafficAndEndpointDiscoveryDrawTheModelNode() throws Exception {
        String traffic = metadata(3);
        assertFalse(parser.isDiscovery(traffic));
        JsonNode usage = payload(3).path("usage");
        assertEquals(32, parser.parse(traffic, "gemini-2-5-flash.prod-433206", usage.path("prompt_tokens").asInt(),
            usage.path("completion_tokens").asInt()).getTrace().getTotalTokens());
        Map<String, ServiceGraphEdgeInfo> model = parser.extractServiceGraph(traffic, "gemini-2-5-flash.prod-433206");
        assertEquals("User", model.get("gemini-2-5-flash.prod-433206").getSourceService());
        assertEquals("llmCall", model.get("gemini-2-5-flash.prod-433206").getMetadata().get("type"));

        String endpoint = metadata(4);
        assertTrue(parser.isDiscovery(endpoint));
        Map<String, ServiceGraphEdgeInfo> ep = parser.extractServiceGraph(endpoint, "support-classifier.prod-433206");
        assertEquals("User", ep.get("support-classifier.prod-433206").getSourceService());
        assertEquals(Arrays.asList("support-classifier-v3"), ep.get("support-classifier.prod-433206").getMetadata().get("deployedModels"));
        assertEquals("on", ep.get("support-classifier.prod-433206").getMetadata().get("requestResponseLogging"));
    }

    @Test
    public void mcpServerDiscoveryDrawsServerAndTools() throws Exception {
        String server = metadata(5);
        assertTrue(parser.isDiscovery(server));
        assertEquals("VERTEX_MCP_SERVER", tags(5).path("agentType").asText());
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(server, "weather-mcp.prod-433206");

        assertEquals("User", edges.get("weather-mcp.prod-433206").getSourceService());
        assertEquals("mcp_server", edges.get("weather-mcp.prod-433206").getMetadata().get("type"));
        assertEquals("weather-mcp.prod-433206", edges.get("get_forecast").getSourceService());
        assertEquals("weather-mcp.prod-433206", edges.get("get_alerts").getSourceService());
    }
}
