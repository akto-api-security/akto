package com.akto.tracing.foundry;

import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.tracing.TraceParseResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Records captured from a real run of foundry-shield (sanitized): what the connector actually sends
 * must be understood by the parser, not only the hand-written fixtures in FoundryTraceParserTest.
 */
public class FoundryShieldOutputTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final FoundryTraceParser parser = FoundryTraceParser.getInstance();

    private JsonNode records() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/foundry/foundry-shield-sample.json")) {
            return MAPPER.readTree(in);
        }
    }

    /** The foundryMetadata block of record i, as the parser receives it. */
    private String metadata(int i) throws Exception {
        return MAPPER.readTree(records().get(i).path("responsePayload").asText()).path(FoundryTraceParser.METADATA_KEY).toString();
    }

    @Test
    public void toolUsingAgentTurnBecomesTraceAndGraph() throws Exception {
        String meta = metadata(0);
        assertTrue(parser.canParse(meta));
        assertFalse(parser.isDiscovery(meta));

        JsonNode record = records().get(0);
        JsonNode usage = MAPPER.readTree(record.path("responsePayload").asText()).path("usage");
        TraceParseResult result = parser.parse(meta, "calm-agent-fgt4295067", usage.path("prompt_tokens").asInt(), usage.path("completion_tokens").asInt());
        assertEquals("calm-agent-fgt4295067", result.getTrace().getAiAgentName());
        assertEquals(usage.path("prompt_tokens").asInt(), result.getTrace().getTotalInputTokens());
        assertTrue(result.getSpans().size() >= 2, "agent + tool/llm steps");

        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(meta, "calm-agent-fgt4295067");
        assertEquals("User", edges.get("calm-agent-fgt4295067").getSourceService());
        assertEquals("calm-agent-fgt4295067", edges.get("model-router").getSourceService());
        assertEquals("calm-agent-fgt4295067", edges.get("web.search").getSourceService());
    }

    @Test
    public void agentTurnWithoutToolsStillDrawsAgentAndModel() throws Exception {
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(metadata(1), "akto-test-agent");
        assertEquals("User", edges.get("akto-test-agent").getSourceService());
        assertNotNull(edges.get("gpt-4o-mini-2024-07-18"));
    }

    @Test
    public void discoveryDrawsEdgesOnly() throws Exception {
        String agent = metadata(2);
        assertTrue(parser.isDiscovery(agent));
        Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(agent, "green-agent-q2my9r6pjy");
        assertEquals("User", edges.get("green-agent-q2my9r6pjy").getSourceService());
        assertNotNull(edges.get("model-router"));

        String deployment = metadata(3);
        assertTrue(parser.isDiscovery(deployment));
        Map<String, ServiceGraphEdgeInfo> model = parser.extractServiceGraph(deployment, "akto-test-gpt4omini");
        assertEquals("User", model.get("akto-test-gpt4omini").getSourceService());
        assertEquals("GlobalStandard", model.get("akto-test-gpt4omini").getMetadata().get("sku"));
    }
}
