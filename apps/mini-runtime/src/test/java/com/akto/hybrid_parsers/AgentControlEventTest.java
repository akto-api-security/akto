package com.akto.hybrid_parsers;

import com.akto.DaoInit;
import com.akto.dao.context.Context;
import com.akto.dto.HttpRequestParams;
import com.akto.dto.HttpResponseParams;
import com.akto.dto.AccountSettings;
import com.akto.util.Constants;
import com.mongodb.ConnectionString;
import de.flapdoodle.embed.mongo.MongodExecutable;
import de.flapdoodle.embed.mongo.MongodProcess;
import de.flapdoodle.embed.mongo.MongodStarter;
import de.flapdoodle.embed.mongo.config.ImmutableMongodConfig;
import de.flapdoodle.embed.mongo.config.Net;
import de.flapdoodle.embed.mongo.distribution.Version;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Claude hook background events (usage, model switch) never become API traffic. */
class AgentControlEventTest {

    private static final int ACCOUNT_ID = 1000000;
    private static final String TAGS = "{\"" + Constants.AI_AGENT_TAG_SOURCE + "\":\"" + Constants.AI_AGENT_SOURCE_ENDPOINT
            + "\",\"gen-ai\":\"Gen AI\",\"ai-agent\":\"claudecli\"}";
    private static MongodExecutable mongodExe;
    private static MongodProcess mongod;

    @BeforeAll
    static void startMongo() throws Exception {
        ImmutableMongodConfig config = ImmutableMongodConfig.builder()
                .version(Version.Main.PRODUCTION)
                .net(new Net("localhost", 27026, false))
                .build();
        mongodExe = MongodStarter.getDefaultInstance().prepare(config);
        mongod = mongodExe.start();
        DaoInit.init(new ConnectionString("mongodb://localhost:27026"));
        Context.accountId.set(ACCOUNT_ID);
        Context.setActualAccountId(ACCOUNT_ID);
    }

    @AfterAll
    static void stopMongo() {
        if (mongod != null) {
            mongod.stop();
            mongodExe.stop();
        }
    }

    @Test
    void recognisesOnlyTheTwoBackgroundEvents() {
        assertEquals("TranscriptUsage", control("x-claude-hook", "TranscriptUsage", TAGS));
        assertEquals("PostModelSwitch", control("x-claudecli-hook", "PostModelSwitch", TAGS));
        assertNull(control("x-claude-hook", "Stop", TAGS));
        assertNull(control("x-claudecli-hook", "SessionStart", TAGS));
        // The model switch arrives on the observability header, not the one the response hook uses.
        assertNull(control("x-claude-hook", "PostModelSwitch", TAGS));
        // Headers are not even read for traffic that is not an AI agent's.
        assertNull(control("x-claude-hook", "TranscriptUsage", null));
        assertNull(control("x-claude-hook", "TranscriptUsage", "{\"service\":\"shop\"}"));
    }

    private static String control(String header, String hook, String tags) {
        HttpResponseParams params = event(headers(header, hook, "h"), "{}");
        params.setTags(tags);
        return HttpCallParser.agentControlEvent(params);
    }

    @Test
    void backgroundEventsSkipApiProcessingAndCollections() throws Exception {
        HttpCallParser parser = new HttpCallParser("test-user", 10, 10, 120, false);
        Map<String, Integer> hosts = new HashMap<>();
        parser.setHostNameToIdMap(hosts);

        HttpResponseParams usage = event(headers("x-claude-hook", "TranscriptUsage", "usage-only.ai-agent.claudecli"),
                "{\"calls\":[{\"callId\":\"a\",\"model\":\"claude-opus-5-6\",\"inputTokens\":1,\"outputTokens\":1}]}");
        HttpResponseParams modelSwitch = event(headers("x-claudecli-hook", "PostModelSwitch", "switch-only.ai-agent.claudecli"), "{}");
        HttpResponseParams stop = event(headers("x-claude-hook", "Stop", "device.ai-agent.claudecli"), "{\"body\":\"Answer\"}");

        List<HttpResponseParams> out = parser.filterHttpResponseParams(
                new ArrayList<>(Arrays.asList(usage, modelSwitch, stop)), new AccountSettings());

        assertEquals(1, out.size());
        assertEquals("Stop", HttpCallParser.getHeaderValue(out.get(0).getRequestParams().getHeaders(), "x-claude-hook"));
        assertFalse(hosts.containsKey("usage-only.ai-agent.claudecli"));
        assertFalse(hosts.containsKey("switch-only.ai-agent.claudecli"));
        assertTrue(hosts.containsKey("device.ai-agent.claudecli"));
    }

    private static Map<String, List<String>> headers(String hookHeader, String hook, String host) {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("host", Collections.singletonList(host));
        headers.put("content-type", Collections.singletonList("application/json"));
        headers.put(hookHeader, Collections.singletonList(hook));
        return headers;
    }

    private static HttpResponseParams event(Map<String, List<String>> headers, String responsePayload) {
        HttpRequestParams request = new HttpRequestParams("POST", "/v1/messages", "HTTP/1.1", headers,
                "{\"body\":\"Question\"}", 0);
        return new HttpResponseParams("HTTP/1.1", 200, "OK", new HashMap<>(), responsePayload, request,
                Context.now(), String.valueOf(ACCOUNT_ID), false, HttpResponseParams.Source.MIRRORING,
                "", "10.0.1.15", "", "1", TAGS, new ArrayList<>());
    }
}
