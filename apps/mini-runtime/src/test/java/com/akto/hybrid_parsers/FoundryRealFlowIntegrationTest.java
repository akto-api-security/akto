package com.akto.hybrid_parsers;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import com.akto.runtime.parser.SampleParser;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mongodb.ConnectionString;
import com.mongodb.client.model.Filters;

import de.flapdoodle.embed.mongo.MongodExecutable;
import de.flapdoodle.embed.mongo.MongodProcess;
import de.flapdoodle.embed.mongo.MongodStarter;
import de.flapdoodle.embed.mongo.config.ImmutableMongodConfig;
import de.flapdoodle.embed.mongo.config.Net;
import de.flapdoodle.embed.mongo.distribution.Version;

/**
 * Replays records captured from a real foundry-shield run (run by the account job executor against a live
 * Foundry project, sanitized) through the real mini-runtime path: one collection per agent and model
 * deployment, a graph of agent, MCP server, tools and model, and an endpoint per tool.
 */
public class FoundryRealFlowIntegrationTest {

    private static final int ACCOUNT_ID = 1000000;
    private static MongodExecutable mongodExe;
    private static MongodProcess mongod;
    private static final Map<Integer, Set<String>> urlsByCollection = new HashMap<>();

    @BeforeAll
    static void replay() throws Exception {
        mongodExe = MongodStarter.getDefaultInstance().prepare(ImmutableMongodConfig.builder()
                .version(Version.Main.PRODUCTION).net(new Net("localhost", 27023, false)).build());
        mongod = mongodExe.start();
        DaoInit.init(new ConnectionString("mongodb://localhost:27023"));
        Context.accountId.set(ACCOUNT_ID);
        Context.setActualAccountId(ACCOUNT_ID);

        try (InputStream in = FoundryRealFlowIntegrationTest.class.getResourceAsStream("/foundry/e2e-flow.json")) {
            for (JsonElement message : JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonArray()) {
                HttpCallParser parser = new HttpCallParser("test-user", 10, 10, 120, false);
                List<HttpResponseParams> out = parser.filterHttpResponseParams(
                        Collections.singletonList(SampleParser.parseSampleMessage(message.toString())), new AccountSettings());
                for (HttpResponseParams r : out) {
                    urlsByCollection.computeIfAbsent(r.getRequestParams().getApiCollectionId(), k -> new HashSet<>()).add(r.getRequestParams().getURL());
                }
            }
        }
    }

    @AfterAll
    static void stopMongo() {
        if (mongod != null) { mongod.stop(); mongodExe.stop(); }
    }

    private static ApiCollection collection(String name) {
        ApiCollection c = ApiCollectionsDao.instance.findOne(Filters.eq("hostName", name));
        assertNotNull(c, "no collection named " + name);
        return c;
    }

    @Test
    public void everyAgentAndDeploymentGetsItsOwnCollection() {
        for (String name : new String[] {"green-agent-q2my9r6pjy", "calm-agent-fgt4295067", "musing-agent-bc516jkt95", "akto-test-agent", "akto-test-gpt4omini"}) {
            collection(name);
        }
    }

    @Test
    public void toolUsingAgentGraphShowsServerAndToolAndModel() {
        Map<String, ServiceGraphEdgeInfo> edges = collection("green-agent-q2my9r6pjy").getServiceGraphEdges();
        assertNotNull(edges);
        assertEquals("User", edges.get("green-agent-q2my9r6pjy").getSourceService());
        assertEquals("green-agent-q2my9r6pjy", edges.get("green-agent-q2my9r6pjy-toolbox").getSourceService(), "agent -> MCP server");
        assertEquals("green-agent-q2my9r6pjy-toolbox", edges.get("web_search_jf42nd").getSourceService(), "MCP server -> tool");
        assertEquals("green-agent-q2my9r6pjy", edges.get("model-router").getSourceService(), "agent -> model");
    }

    @Test
    public void toolboxToolsAreEndpointsOfTheAgentAndUsageLandsOnThem() {
        ApiCollection c = collection("green-agent-q2my9r6pjy");
        Set<String> urls = urlsByCollection.get(c.getId());
        assertNotNull(urls);
        String toolEndpoint = urls.stream().filter(u -> u.endsWith("/mcp/tools/call/web_search_jf42nd")).findFirst().orElse(null);
        assertNotNull(toolEndpoint, "the toolbox tool should be an endpoint: " + urls);
        assertTrue(toolEndpoint.contains("/toolboxes/green-agent-q2my9r6pjy-toolbox/"), "path is the toolbox's MCP route");
        assertTrue(urls.contains("/openai/v1/responses"), "the agent's own calls are endpoints too");
    }

    @Test
    public void builtInToolsBecomeEndpointsOfTheAgent() {
        ApiCollection c = collection("musing-agent-bc516jkt95");
        assertTrue(urlsByCollection.get(c.getId()).contains("/agents/musing-agent-bc516jkt95/mcp/tools/call/web_search"),
            "built-in tools come from the definition: " + urlsByCollection.get(c.getId()));
    }

    @Test
    public void deploymentsDrawAModelNode() {
        Map<String, ServiceGraphEdgeInfo> edges = collection("akto-test-gpt4omini").getServiceGraphEdges();
        assertNotNull(edges);
        assertEquals("User", edges.get("akto-test-gpt4omini").getSourceService());
    }
}
