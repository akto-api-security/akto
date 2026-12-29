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
 * Drives Google Cloud Vertex AI ingest messages, shaped as the contract says vertex-shield sends them,
 * through the real mini-runtime path against an embedded Mongo: the collection each resource is filed
 * under, the service graph drawn for traffic and for discovery, and the record Traces would show.
 */
public class VertexPipelineIntegrationTest {

    private static final int ACCOUNT_ID = 1000000;
    private static final Gson gson = new Gson();
    private static MongodExecutable mongodExe;
    private static MongodProcess mongod;

    @BeforeAll
    static void startMongo() throws Exception {
        ImmutableMongodConfig cfg = ImmutableMongodConfig.builder()
                .version(Version.Main.PRODUCTION)
                .net(new Net("localhost", 27025, false))
                .build();
        mongodExe = MongodStarter.getDefaultInstance().prepare(cfg);
        mongod = mongodExe.start();
        DaoInit.init(new ConnectionString("mongodb://localhost:27025"));
        Context.accountId.set(ACCOUNT_ID);
        Context.setActualAccountId(ACCOUNT_ID);
    }

    @AfterAll
    static void stopMongo() {
        if (mongod != null) { mongod.stop(); mongodExe.stop(); }
    }

    private static final String CALLER = "demo_user";
    private static final String PROJECT = "prod-433206";
    private static final String API_HOST = "us-central1-aiplatform.googleapis.com";

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Gson cannot serialize the JDK's private list classes, so lists are plain ArrayLists. */
    private static List<Object> list(Object... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    /** The collection key vertex-shield uses as bot-name and as the host header. */
    private static String key(String name) {
        return name + "." + PROJECT;
    }

    /** One ingest message; headers, tag and payloads are JSON strings, as on the wire. */
    private String message(String path, String bot, Map<String, Object> tags, Map<String, Object> response) {
        Map<String, Object> msg = map(
            "path", path, "method", "POST",
            "requestHeaders", gson.toJson(map("Content-Type", "application/json", "host", bot, "x-original-host", API_HOST,
                "x-request-id", "req_" + bot, "gcp-project", PROJECT, "gcp-location", "us-central1")),
            "responseHeaders", "{}",
            "requestPayload", gson.toJson(map("model", "gemini-2.5-flash", "messages", list(map("role", "user", "content", "hi")))),
            "responsePayload", gson.toJson(response),
            "ip", CALLER, "time", String.valueOf(Context.now()), "statusCode", "200",
            "type", "HTTP", "status", "OK", "akto_account_id", String.valueOf(ACCOUNT_ID),
            "akto_vxlan_id", "0", "is_pending", "false", "source", "MIRRORING", "tag", gson.toJson(tags));
        return gson.toJson(msg);
    }

    private String agentMessage(String name, boolean discovery, Map<String, Object> response) {
        return message("/v1/projects/" + PROJECT + "/locations/us-central1/reasoningEngines/1234" + (discovery ? "" : ":streamQuery"),
            key(name), tags(name, "VERTEX_AGENT", discovery), response);
    }

    private Map<String, Object> tags(String name, String agentType, boolean discovery) {
        Map<String, Object> t = map("source", "GCP_VERTEX_AI", "gen-ai", "Gen AI", "bot-name", key(name),
            "agentType", agentType, "model", "gemini-2.5-flash", "gcp-project", PROJECT, "gcp-location", "us-central1",
            "session-id", "sess_1");
        if (discovery) t.put("discovery-type", "METADATA_ONLY");
        return t;
    }

    private Map<String, Object> traffic() {
        Map<String, Object> flow = map("tools", list("get_weather"), "totalToolCalls", 1);
        return map("model", "gemini-2.5-flash",
            "choices", list(map("index", 0, "message", map("role", "assistant", "content", "ok"))),
            "usage", map("prompt_tokens", 10, "completion_tokens", 5, "total_tokens", 15),
            "vertexMetadata", map("vertex-source", "AGENT", "model", "gemini-2.5-flash", "agent-kind", "google-adk",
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
        ApiCollection collection = ingest(agentMessage("green-agent", false, traffic()));

        assertEquals(key("green-agent"), collection.getHostName(), "one collection per agent, named by bot-name exactly");
        Map<String, ServiceGraphEdgeInfo> edges = collection.getServiceGraphEdges();
        assertNotNull(edges, "a Vertex record should have produced graph edges");
        assertEquals("User", edges.get(key("green-agent")).getSourceService());
        assertEquals(key("green-agent"), edges.get("gemini-2.5-flash").getSourceService());
        assertEquals(key("green-agent"), edges.get("get_weather").getSourceService());
    }

    @Test
    public void testDiscoveryDrawsConfiguredToolsFromTheInventory() throws Exception {
        Map<String, Object> inventory = map("vertexMetadata", map("resourceType", "AGENT", "vertex-source", "AGENT",
            "resource-name", "calm-agent", "agent-kind", "google-adk", "configured-tools", list("get_weather")));
        ApiCollection collection = ingest(agentMessage("calm-agent", true, inventory));

        Map<String, ServiceGraphEdgeInfo> edges = collection.getServiceGraphEdges();
        assertEquals("User", edges.get(key("calm-agent")).getSourceService());
        assertEquals(key("calm-agent"), edges.get("get_weather").getSourceService());
    }

    @Test
    public void testModelTrafficAndEndpointDiscoveryDrawAModelNode() throws Exception {
        Map<String, Object> modelTraffic = traffic();
        modelTraffic.put("vertexMetadata", map("vertex-source", "MODEL", "model", "gemini-2.5-flash", "agent-kind", "model"));
        ApiCollection model = ingest(message("/v1/projects/" + PROJECT + "/locations/us-central1/publishers/google/models/gemini-2.5-flash:generateContent",
            key("gemini-2-5-flash"), tags("gemini-2-5-flash", "VERTEX_MODEL", false), modelTraffic));
        assertEquals(key("gemini-2-5-flash"), model.getHostName());
        assertEquals("User", model.getServiceGraphEdges().get(key("gemini-2-5-flash")).getSourceService());
        assertEquals("llmCall", model.getServiceGraphEdges().get(key("gemini-2-5-flash")).getMetadata().get("type"));

        Map<String, Object> endpoint = map("vertexMetadata", map("resourceType", "ENDPOINT", "vertex-source", "MODEL",
            "resource-name", "classifier", "model", "classifier-v3", "request-response-logging", "on"));
        ApiCollection ep = ingest(message("/v1/projects/" + PROJECT + "/locations/us-central1/endpoints/99",
            key("classifier"), tags("classifier", "VERTEX_MODEL", true), endpoint));
        assertEquals("User", ep.getServiceGraphEdges().get(key("classifier")).getSourceService());
    }

    @Test
    public void testMcpServerDiscoveryDrawsServerAndToolsInItsOwnCollection() throws Exception {
        Map<String, Object> server = map("vertexMetadata", map("resourceType", "MCP_SERVER", "vertex-source", "MCP_SERVER",
            "resource-name", "weather-mcp", "url", "https://weather-mcp.example.run.app/mcp", "tools", list("get_forecast", "get_alerts"),
            "registry", "agent-registry"));
        ApiCollection collection = ingest(message("/mcp", key("weather-mcp"), tags("weather-mcp", "VERTEX_MCP_SERVER", true), server));

        assertEquals(key("weather-mcp"), collection.getHostName());
        Map<String, ServiceGraphEdgeInfo> edges = collection.getServiceGraphEdges();
        assertEquals("User", edges.get(key("weather-mcp")).getSourceService());
        assertEquals("mcp_server", edges.get(key("weather-mcp")).getMetadata().get("type"));
        assertEquals(key("weather-mcp"), edges.get("get_forecast").getSourceService());
        assertEquals(key("weather-mcp"), edges.get("get_alerts").getSourceService());
    }

    /** The caller, session and turn Traces groups on, and no raw vertexMetadata copy. */
    @Test
    public void testRecordNamesTheCallerAndKeepsSessionAndTurn() throws Exception {
        HttpResponseParams p = SampleParser.parseSampleMessage(agentMessage("trace-agent", false, traffic()));
        AgentQueryRecord r = AgentQueryRecord.fromHttpResponseParams(
            p, HttpCallParser.parseTagsMap(p.getTags()), new HashMap<>());

        assertNotNull(r);
        assertEquals(CALLER, r.getUserName(), "the caller id sent as ip, not the org admin");
        assertEquals("sess_1", r.getSessionIdentifier());
        assertEquals("req_" + key("trace-agent"), r.getTraceId());
        assertEquals("PROXY", r.getUsageKind(), "cyborg reads the token counts from the payload");
        assertFalse(r.getResponsePayload().contains("vertexMetadata"));
        assertTrue(r.getResponsePayload().contains("\"model\":\"gemini-2.5-flash\""));
    }

    @Test
    public void testResourceCollectionsAreDedicated() throws Exception {
        ApiCollection a = ingest(agentMessage("agent-alpha", false, traffic()));
        ApiCollection b = ingest(agentMessage("agent-beta", false, traffic()));

        assertNotEquals(a.getId(), b.getId());
        assertNull(ApiCollectionsDao.instance.findOne(Filters.eq("hostName", key("agent-alpha") + "-agentic")));
    }

    // ---- tools as endpoints: synthesized MCP exchanges (message-kind tools-list / tool-call) ----

    private static final String MCP_PATH = "/agents/tools-agent/mcp";
    private static final String LIST_REQUEST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}";
    private static final String WEATHER_TOOL = "{\"name\":\"get_weather\",\"description\":\"Weather\",\"inputSchema\":{\"$schema\":\"http://json-schema.org/draft-07/schema#\","
        + "\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}},\"required\":[\"city\"]}}";
    private static final String ALERTS_TOOL = "{\"name\":\"get_alerts\",\"description\":\"Alerts\",\"inputSchema\":{\"type\":\"object\",\"properties\":{\"region\":{\"type\":\"string\"}}}}";

    private String rpcMessage(String agent, String kind, String request, String response) {
        Map<String, Object> t = tags(agent, "VERTEX_AGENT", kind.equals("tools-list"));
        t.put("message-kind", kind);
        t.put("tool-server", "local"); // not "mcp-server": that key is Akto's reserved collection tag
        t.put("operation", kind.equals("tools-list") ? "DISCOVERY" : "execute_tool");
        Map<String, Object> msg = map(
            "path", MCP_PATH, "method", "POST",
            "requestHeaders", gson.toJson(map("host", key(agent), "x-original-host", API_HOST, "content-type", "application/json")),
            "responseHeaders", "{}", "requestPayload", request, "responsePayload", response,
            "ip", CALLER, "time", String.valueOf(Context.now()), "statusCode", "200",
            "type", "HTTP", "status", "OK", "akto_account_id", String.valueOf(ACCOUNT_ID),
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
        assertEquals(key(agent), collection.getHostName(), "tools live in the agent's collection, not a host-named MCP one");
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
        String response = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"tools\":[" + WEATHER_TOOL + "," + ALERTS_TOOL + "]}}";
        assertToolEndpoints("tools-agent-json", filtered(rpcMessage("tools-agent-json", "tools-list", LIST_REQUEST, response)),
            "get_weather", "get_alerts");
    }

    @Test
    public void testSseToolsListAlsoExpands() throws Exception {
        String response = "event: message\ndata: {\"result\":{\"tools\":[" + ALERTS_TOOL + "," + WEATHER_TOOL + "],\"jsonrpc\":\"2.0\",\"id\":1}}\n\n";
        assertToolEndpoints("tools-agent-sse", filtered(rpcMessage("tools-agent-sse", "tools-list", LIST_REQUEST, response)),
            "get_weather", "get_alerts");
    }

    @Test
    public void testToolCallLandsOnTheToolEndpointWithoutTraceOrRecord() throws Exception {
        String request = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"get_weather\",\"arguments\":{\"city\":\"Pune\"}}}";
        String response = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"18 C, cloudy\"}]}}";
        List<HttpResponseParams> out = filtered(rpcMessage("tools-agent-call", "tool-call", request, response));

        assertEquals(1, out.size());
        assertEquals(MCP_PATH + "/tools/call/get_weather", out.get(0).getRequestParams().getURL());
        ApiCollection collection = ApiCollectionsDao.instance.findOne(Filters.eq("_id", out.get(0).getRequestParams().getApiCollectionId()));
        assertEquals(key("tools-agent-call"), collection.getHostName());
        assertNull(collection.getServiceGraphEdges());
    }

    /** Agents and models hold tool endpoints without being MCP servers; a server registered in Agent Registry is one. */
    @Test
    public void testOnlyRegisteredMcpServersCanBeTaggedAsMcpServers() {
        assertTrue(HttpCallParser.isVertexAgentOrModelCollection(Map.of("source", "GCP_VERTEX_AI", "agentType", "VERTEX_AGENT")));
        assertTrue(HttpCallParser.isVertexAgentOrModelCollection(Map.of("source", "GCP_VERTEX_AI", "agentType", "VERTEX_MODEL")));
        assertTrue(HttpCallParser.isVertexAgentOrModelCollection(Map.of("source", "GCP_VERTEX_AI")));
        assertFalse(HttpCallParser.isVertexAgentOrModelCollection(Map.of("source", "GCP_VERTEX_AI", "agentType", "VERTEX_MCP_SERVER")));
        assertFalse(HttpCallParser.isVertexAgentOrModelCollection(Map.of("source", "AZURE_FOUNDRY", "agentType", "VERTEX_AGENT")), "other sources are not affected");
        assertFalse(HttpCallParser.isVertexAgentOrModelCollection(Map.of("source", "VERTEX_AI")), "the older Vertex source is not affected");
        assertFalse(HttpCallParser.isVertexAgentOrModelCollection(null));
    }

    /** Neither inventory nor synthesized tool records may reach the elastic record; real traffic still does. */
    @Test
    public void testOnlyConversationsReachTheElasticRecord() {
        Map<String, String> toolList = new HashMap<>(Map.of("source", "GCP_VERTEX_AI", "message-kind", "tools-list"));
        Map<String, String> toolCall = new HashMap<>(Map.of("source", "GCP_VERTEX_AI", "message-kind", "tool-call"));
        Map<String, String> discovery = new HashMap<>(Map.of("source", "GCP_VERTEX_AI", "discovery-type", "METADATA_ONLY"));
        Map<String, String> traffic = new HashMap<>(Map.of("source", "GCP_VERTEX_AI"));
        assertTrue(HttpCallParser.isVertexNonConversation(toolList));
        assertTrue(HttpCallParser.isVertexNonConversation(toolCall));
        assertTrue(HttpCallParser.isVertexNonConversation(discovery));
        assertFalse(HttpCallParser.isVertexNonConversation(traffic));
        assertFalse(HttpCallParser.isVertexNonConversation(null));
        // the rule is per source: another connector's discovery / tool records are not Vertex's to classify
        assertFalse(HttpCallParser.isVertexNonConversation(new HashMap<>(Map.of("source", "AZURE_FOUNDRY", "message-kind", "tool-call"))));
        assertFalse(HttpCallParser.isVertexNonConversation(new HashMap<>(Map.of("source", "VERTEX_AI", "discovery-type", "METADATA_ONLY"))));
        assertFalse(HttpCallParser.isFoundryNonConversation(toolCall));
    }
}
