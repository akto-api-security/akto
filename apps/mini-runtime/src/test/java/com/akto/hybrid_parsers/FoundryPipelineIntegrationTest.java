package com.akto.hybrid_parsers;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.akto.DaoInit;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.context.Context;
import com.akto.dto.AccountSettings;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.dto.HttpResponseParams;
import com.akto.dto.traffic.CollectionTags;
import com.akto.util.Constants;
import com.akto.runtime.parser.SampleParser;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.google.gson.Gson;
import com.mongodb.ConnectionString;
import com.mongodb.client.model.Filters;

import de.flapdoodle.embed.mongo.MongodExecutable;
import de.flapdoodle.embed.mongo.MongodProcess;
import de.flapdoodle.embed.mongo.MongodStarter;
import de.flapdoodle.embed.mongo.config.ImmutableMongodConfig;
import de.flapdoodle.embed.mongo.config.Net;
import de.flapdoodle.embed.mongo.distribution.Version;

/**
 * Drives Foundry ingest messages, shaped as foundry-shield sends them, through the real
 * mini-runtime path against an embedded Mongo: the collection each agent is filed under, the
 * service graph drawn for traffic and for discovery, and the record Traces would show.
 */
public class FoundryPipelineIntegrationTest {

    private static final int ACCOUNT_ID = 1000000;
    private static final Gson gson = new Gson();
    private static MongodExecutable mongodExe;
    private static MongodProcess mongod;

    @BeforeAll
    static void startMongo() throws Exception {
        ImmutableMongodConfig cfg = ImmutableMongodConfig.builder()
                .version(Version.Main.PRODUCTION)
                .net(new Net("localhost", 27022, false))
                .build();
        mongodExe = MongodStarter.getDefaultInstance().prepare(cfg);
        mongod = mongodExe.start();
        DaoInit.init(new ConnectionString("mongodb://localhost:27022"));
        Context.accountId.set(ACCOUNT_ID);
        Context.setActualAccountId(ACCOUNT_ID);
    }

    @AfterAll
    static void stopMongo() {
        if (mongod != null) { mongod.stop(); mongodExe.stop(); }
    }

    private static final String CALLER = "501281c3-544a-44b5-aaae-e836f23d893c";

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Gson cannot serialize the JDK's private list classes, so lists are plain ArrayLists. */
    private static java.util.List<Object> list(Object... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    /** One ingest message; headers, tag and payloads are JSON strings, as on the wire. */
    private String message(String agent, Map<String, Object> tags, Map<String, Object> response) {
        Map<String, Object> msg = map(
            "path", "/openai/v1/responses", "method", "POST",
            "requestHeaders", gson.toJson(map("host", "acct.services.ai.azure.com", "x-request-id", "resp_" + agent)),
            "responseHeaders", "{}",
            "requestPayload", gson.toJson(map("model", "model-router", "messages", list(map("role", "user", "content", "hi")))),
            "responsePayload", gson.toJson(response),
            "ip", CALLER, "time", String.valueOf(Context.now()), "statusCode", "200",
            "type", "HTTP/1.1", "status", "OK", "akto_account_id", String.valueOf(ACCOUNT_ID),
            "akto_vxlan_id", "0", "is_pending", "false", "source", "MIRRORING", "tag", gson.toJson(tags));
        return gson.toJson(msg);
    }

    private Map<String, Object> tags(String agent, boolean discovery) {
        Map<String, Object> t = map("source", "AZURE_FOUNDRY", "gen-ai", "Gen AI", "bot-name", agent,
            "agentType", "FOUNDRY_AGENT", "model", "model-router", "session-id", "conv_1");
        if (discovery) t.put("discovery-type", "METADATA_ONLY");
        return t;
    }

    private Map<String, Object> traffic() {
        Map<String, Object> flow = map("tools", list("web_search"), "totalToolCalls", 1);
        return map("model", "model-router",
            "choices", list(map("index", 0, "message", map("role", "assistant", "content", "ok"))),
            "usage", map("prompt_tokens", 10, "completion_tokens", 5, "total_tokens", 15),
            "foundryMetadata", map("foundry-source", "AGENT", "model", "model-router", "agent-kind", "prompt",
                "traceData", map("executionFlow", list(), "toolsSummary", flow)));
    }

    /** Runs one record the whole way through and returns the collection it was filed under. */
    private ApiCollection ingest(String message) throws Exception {
        HttpCallParser parser = new HttpCallParser("test-user", 10, 10, 120, false);
        HttpResponseParams record = SampleParser.parseSampleMessage(message);
        int collectionId = parser.createApiCollectionId(record);
        record.getRequestParams().setApiCollectionId(collectionId);
        parser.filterHttpResponseParams(Collections.singletonList(record), new AccountSettings());
        return ApiCollectionsDao.instance.findOne(Filters.eq("_id", collectionId));
    }

    @Test
    public void testTrafficIsFiledUnderItsAgentAndDrawsTheGraph() throws Exception {
        ApiCollection collection = ingest(message("green-agent", tags("green-agent", false), traffic()));

        assertEquals("green-agent", collection.getHostName(), "one collection per agent, named by bot-name");
        Map<String, ServiceGraphEdgeInfo> edges = collection.getServiceGraphEdges();
        assertNotNull(edges, "a Foundry record should have produced graph edges");
        assertEquals("User", edges.get("green-agent").getSourceService());
        assertEquals("green-agent", edges.get("model-router").getSourceService());
        assertEquals("green-agent", edges.get("web_search").getSourceService());
    }

    @Test
    public void testDiscoveryDrawsConfiguredToolsFromTheInventory() throws Exception {
        Map<String, Object> inventory = map("foundryMetadata", map("resourceType", "AGENT", "foundry-source", "AGENT",
            "resource-name", "calm-agent", "model", "model-router", "configured-tools", list("mcp:calm-toolbox")));
        ApiCollection collection = ingest(message("calm-agent", tags("calm-agent", true), inventory));

        Map<String, ServiceGraphEdgeInfo> edges = collection.getServiceGraphEdges();
        assertEquals("User", edges.get("calm-agent").getSourceService());
        assertEquals("calm-agent", edges.get("mcp:calm-toolbox").getSourceService());
    }

    /** The caller, conversation and turn Traces groups on, and no raw foundryMetadata copy. */
    @Test
    public void testRecordNamesTheCallerAndKeepsConversationAndTurn() throws Exception {
        HttpResponseParams p = SampleParser.parseSampleMessage(message("trace-agent", tags("trace-agent", false), traffic()));
        AgentQueryRecord r = AgentQueryRecord.fromHttpResponseParams(
            p, HttpCallParser.parseTagsMap(p.getTags()), new HashMap<>());

        assertNotNull(r);
        assertEquals(CALLER, r.getUserName(), "the Entra object id sent as ip, not the org admin");
        assertEquals("conv_1", r.getSessionIdentifier());
        assertEquals("resp_trace-agent", r.getTraceId());
        assertEquals("PROXY", r.getUsageKind(), "cyborg reads the token counts from the payload");
        assertFalse(r.getResponsePayload().contains("foundryMetadata"));
        assertTrue(r.getResponsePayload().contains("\"model\":\"model-router\""));
    }

    @Test
    public void testAgentCollectionsAreDedicated() throws Exception {
        ApiCollection a = ingest(message("agent_alpha", tags("agent_alpha", false), traffic()));
        ApiCollection b = ingest(message("agent_beta", tags("agent_beta", false), traffic()));

        assertNotEquals(a.getId(), b.getId());
        assertNull(ApiCollectionsDao.instance.findOne(Filters.eq("hostName", "agent_alpha-agentic")));
    }

    // ---- tools as endpoints: synthesized MCP exchanges (message-kind tools-list / tool-call) ----

    private static final String MCP_PATH = "/api/projects/p/toolboxes/green-toolbox/versions/1/mcp";
    private static final String LIST_REQUEST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}";
    private static final String TOOLBOX_TOOL = "{\"name\":\"web_search_jf42nd\",\"description\":\"Web search\",\"inputSchema\":{\"$schema\":\"http://json-schema.org/draft-07/schema#\","
        + "\"type\":\"object\",\"properties\":{\"search_query\":{\"type\":\"string\"}},\"required\":[\"search_query\"]}}";
    private static final String DOCS_TOOL = "{\"name\":\"microsoft_docs_search\",\"description\":\"Docs\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}}";

    private String rpcMessage(String agent, String kind, String request, String response) {
        Map<String, Object> t = tags(agent, kind.equals("tools-list"));
        t.put("message-kind", kind);
        t.put("tool-server", "green-toolbox"); // not "mcp-server": that key is Akto's reserved collection tag
        t.put("operation", kind.equals("tools-list") ? "DISCOVERY" : "execute_tool");
        Map<String, Object> msg = map(
            "path", MCP_PATH, "method", "POST",
            "requestHeaders", gson.toJson(map("host", "acct.services.ai.azure.com", "content-type", "application/json")),
            "responseHeaders", "{}", "requestPayload", request, "responsePayload", response,
            "ip", CALLER, "time", String.valueOf(Context.now()), "statusCode", "200",
            "type", "HTTP/1.1", "status", "OK", "akto_account_id", String.valueOf(ACCOUNT_ID),
            "akto_vxlan_id", "0", "is_pending", "false", "source", "MIRRORING", "tag", gson.toJson(t));
        return gson.toJson(msg);
    }

    /** The records that reach endpoint creation, after MCP expansion, as the runtime sees them. */
    private List<HttpResponseParams> filtered(String message) throws Exception {
        HttpCallParser parser = new HttpCallParser("test-user", 10, 10, 120, false);
        return parser.filterHttpResponseParams(Collections.singletonList(SampleParser.parseSampleMessage(message)), new AccountSettings());
    }

    private void assertToolEndpoints(String agent, List<HttpResponseParams> out, String... tools) {
        int collectionId = out.get(0).getRequestParams().getApiCollectionId();
        ApiCollection collection = ApiCollectionsDao.instance.findOne(Filters.eq("_id", collectionId));
        assertEquals(agent, collection.getHostName(), "tools live in the agent's collection, not a host-named MCP one");
        assertTrue(collection.getTagsList() == null || collection.getTagsList().stream()
            .map(CollectionTags::getKeyName).noneMatch(Constants.AKTO_MCP_SERVER_TAG::equals), "an agent is not an MCP server");
        assertEquals(1 + tools.length, out.size(), "the tools/list record plus one record per tool");
        for (HttpResponseParams r : out) {
            assertEquals(collectionId, r.getRequestParams().getApiCollectionId());
        }
        for (String tool : tools) {
            assertTrue(out.stream().anyMatch(r -> r.getRequestParams().getURL().equals(MCP_PATH + "/tools/call/" + tool)),
                "missing tools/call endpoint for " + tool + " in " + out.stream().map(r -> r.getRequestParams().getURL()).toList());
        }
        assertNull(collection.getServiceGraphEdges(), "tool records are not agent activity, so they draw no graph");
    }

    @Test
    public void testToolsListBecomesOneEndpointPerToolInTheAgentCollection() throws Exception {
        String response = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"tools\":[" + TOOLBOX_TOOL + "," + DOCS_TOOL + "]}}";
        assertToolEndpoints("tools-agent-json", filtered(rpcMessage("tools-agent-json", "tools-list", LIST_REQUEST, response)),
            "web_search_jf42nd", "microsoft_docs_search");
    }

    @Test
    public void testSseToolsListAlsoExpands() throws Exception {
        String response = "event: message\ndata: {\"result\":{\"tools\":[" + DOCS_TOOL + "," + TOOLBOX_TOOL + "],\"jsonrpc\":\"2.0\",\"id\":1}}\n\n";
        assertToolEndpoints("tools-agent-sse", filtered(rpcMessage("tools-agent-sse", "tools-list", LIST_REQUEST, response)),
            "web_search_jf42nd", "microsoft_docs_search");
    }

    @Test
    public void testToolCallLandsOnTheToolEndpointWithoutTraceOrRecord() throws Exception {
        String request = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"web_search_jf42nd\",\"arguments\":{\"search_query\":\"akto\"}}}";
        String response = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Retrieved 1 documents.\"}]}}";
        List<HttpResponseParams> out = filtered(rpcMessage("tools-agent-call", "tool-call", request, response));

        assertEquals(1, out.size());
        assertEquals(MCP_PATH + "/tools/call/web_search_jf42nd", out.get(0).getRequestParams().getURL());
        ApiCollection collection = ApiCollectionsDao.instance.findOne(Filters.eq("_id", out.get(0).getRequestParams().getApiCollectionId()));
        assertEquals("tools-agent-call", collection.getHostName());
        assertNull(collection.getServiceGraphEdges());
    }

    /** Neither inventory nor synthesized tool records may reach the elastic record; real traffic still does. */
    @Test
    public void testOnlyConversationsReachTheElasticRecord() {
        Map<String, String> toolList = new HashMap<>(Map.of("source", "AZURE_FOUNDRY", "message-kind", "tools-list"));
        Map<String, String> toolCall = new HashMap<>(Map.of("source", "AZURE_FOUNDRY", "message-kind", "tool-call"));
        Map<String, String> discovery = new HashMap<>(Map.of("source", "AZURE_FOUNDRY", "discovery-type", "METADATA_ONLY"));
        Map<String, String> traffic = new HashMap<>(Map.of("source", "AZURE_FOUNDRY"));
        assertTrue(HttpCallParser.isFoundryNonConversation(toolList));
        assertTrue(HttpCallParser.isFoundryNonConversation(toolCall));
        assertTrue(HttpCallParser.isFoundryNonConversation(discovery));
        assertFalse(HttpCallParser.isFoundryNonConversation(traffic));
        assertFalse(HttpCallParser.isFoundryNonConversation(null));
    }
}
