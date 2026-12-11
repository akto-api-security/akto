package com.akto.tracing.vertex;

import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.tracing.TraceParseResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The records vertex-shield (Go) really produces, as written by its own test run against a fake Google API serving
 * captured Agent Runtime, session, model and Agent Registry responses (demo data): the parser must understand every one,
 * not only the fixtures written by hand in the other tests. Regenerate with
 * {@code VERTEX_DUMP_DIR=<dir> go test -run TestFirstRunDiscoversEverything ./pkg/vertex/} in ai-agent-framework-shield.
 */
public class VertexGoOutputTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final VertexTraceParser parser = VertexTraceParser.getInstance();

    private JsonNode records() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/vertex/vertex-shield-go-output.json")) {
            return MAPPER.readTree(in);
        }
    }

    private static JsonNode json(JsonNode record, String field) throws Exception {
        return MAPPER.readTree(record.path(field).asText());
    }

    @Test
    public void everyRecordIsUnderstood() throws Exception {
        int discovery = 0, traffic = 0, tools = 0;
        for (JsonNode r : records()) {
            JsonNode tags = json(r, "tag");
            String bot = tags.path("bot-name").asText();
            assertEquals("GCP_VERTEX_AI", tags.path("source").asText());
            assertEquals(bot, json(r, "requestHeaders").path("host").asText(), "host header is the collection key");
            assertFalse(bot.isEmpty());
            JsonNode response = json(r, "responsePayload");

            if (tags.has("message-kind")) { // tool records make endpoints, never a trace
                tools++;
                assertFalse(response.has(VertexTraceParser.METADATA_KEY), bot);
                assertEquals("2.0", json(r, "requestPayload").path("jsonrpc").asText());
                continue;
            }
            String meta = response.path(VertexTraceParser.METADATA_KEY).toString();
            assertTrue(parser.canParse(meta), bot + " " + tags.path("operation").asText());
            Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(meta, bot);
            assertEquals("User", edges.get(bot).getSourceService(), bot);

            if (parser.isDiscovery(meta)) {
                discovery++;
                assertEquals("METADATA_ONLY", tags.path("discovery-type").asText());
                assertFalse(r.path("publishToGuardrails").asBoolean(), "a resource description is not scanned");
            } else {
                traffic++;
                JsonNode usage = response.path("usage");
                TraceParseResult result = parser.parse(meta, bot, usage.path("prompt_tokens").asInt(), usage.path("completion_tokens").asInt());
                assertEquals(bot, result.getTrace().getAiAgentName());
                assertTrue(result.getSpans().size() >= 4, "agent + three tool steps");
                assertTrue(edges.containsKey("get_weather") && edges.containsKey("calculate"), "tool nodes: " + edges.keySet());
                assertEquals(bot, edges.get("get_weather").getSourceService());
            }
        }
        assertTrue(discovery >= 5, "agent, registry model, two publisher models, MCP server: " + discovery);
        assertEquals(1, traffic);
        assertEquals(4, tools, "one tools/list and three tool calls");
    }

    @Test
    public void mcpServerAndItsToolsAreDrawn() throws Exception {
        for (JsonNode r : records()) {
            JsonNode tags = json(r, "tag");
            if (!"VERTEX_MCP_SERVER".equals(tags.path("agentType").asText()) || tags.has("message-kind")) continue;
            String bot = tags.path("bot-name").asText();
            Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(
                json(r, "responsePayload").path(VertexTraceParser.METADATA_KEY).toString(), bot);
            assertEquals("User", edges.get(bot).getSourceService());
            assertEquals(bot, edges.get("get_stock").getSourceService());
            assertEquals(bot, edges.get("reserve").getSourceService());
            return;
        }
        fail("no MCP server discovery record");
    }
}
