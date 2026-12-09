package com.akto.usage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.Before;
import org.junit.Test;

import com.akto.MongoBasedTest;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiInfo;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.type.URLMethods;
import com.akto.dto.usage.MetricTypes;
import com.akto.dto.usage.UsageMetric;
import com.akto.util.Constants;

/**
 * Counts per agent source: devices for shields and extensions, users for Compliance and Claude inference hooks. Rows
 * are seeded with the fields each real producer sends: the desktop agent reports os, browser extensions report
 * browserName, Claude Compliance reports provider=claude and LiteLLM reports source=litellm.
 */
public class TestAgentSourceCounter extends MongoBasedTest {

    private static final String SHIELD = "MCP_ENDPOINT_SHIELD";
    private static final int DAY = 24 * 60 * 60;

    private int now;
    private int since;

    @Before
    public void reset() {
        Context.resetContextThreadLocals();
        Context.accountId.set(ACCOUNT_ID);
        ModuleInfoDao.instance.getMCollection().drop();
        ApiCollectionsDao.instance.getMCollection().drop();
        ApiInfoDao.instance.getMCollection().drop();
        now = Context.now();
        since = now - UsageMetricCalculator.AGENT_SOURCE_ACTIVE_WINDOW_SECONDS;
    }

    private void module(String id, String name, String version, int lastHeartbeat, Object... additionalData) {
        Map<String, Object> data = new HashMap<>();
        for (int i = 0; i < additionalData.length; i += 2) {
            data.put((String) additionalData[i], additionalData[i + 1]);
        }
        Document doc = new Document("_id", id)
                .append("moduleType", SHIELD)
                .append("name", name)
                .append("currentVersion", version)
                .append("lastHeartbeatReceived", lastHeartbeat)
                .append("additionalData", new Document(data));
        ModuleInfoDao.instance.getMCollection().withDocumentClass(Document.class).insertOne(doc);
    }

    private void extension(String id, String name, String browserName) {
        module(id, name, "1.0.60-extension", now, "username", name + "@example.com", "browserName", browserName, "platform", "MacIntel");
    }

    private void agent(String id, String name, String os) {
        module(id, name, "2.4.1", now, "os", os, "username", "jane.doe");
    }

    private void hookCollection(int id, String hostName, boolean deactivated, CollectionTags... tags) {
        ApiCollection c = new ApiCollection(id, "c" + id, now, new HashSet<>(), hostName, 0, false, true);
        c.setTagsList(new ArrayList<>(Arrays.asList(tags)));
        c.setDeactivated(deactivated);
        ApiCollectionsDao.instance.insertOne(c);
    }

    private void traffic(int collectionId, int lastSeen) {
        ApiInfo apiInfo = new ApiInfo(collectionId, "/v1/messages", URLMethods.Method.POST);
        apiInfo.setLastSeen(lastSeen);
        ApiInfoDao.instance.insertOne(apiInfo);
    }

    private static CollectionTags tag(String key, String value) {
        return new CollectionTags(Context.now(), key, value, CollectionTags.TagSource.USER);
    }

    private static CollectionTags[] claudeHookTags(String username) {
        return new CollectionTags[] {
            tag(Constants.AKTO_ENDPOINT_SOURCE_TAG, Constants.AKTO_ENDPOINT_SOURCE_VALUE),
            tag(AgentSourceCounter.INFERENCE_HOOKS_TAG, AgentSourceCounter.CLAUDE_HOOK_PROVIDER),
            tag(AgentSourceCounter.USERNAME_TAG, username)
        };
    }

    @Test
    public void sameUserOnChromeAndEdgeIsTwoBrowserInstalls() {
        extension("9b2f4c1e-0d3a-4e5b-8c7d-1a2b3c4d5e6f", "jane.doe", "Chrome");
        extension("1c3e5a7b-2d4f-4a6c-9e8d-7f6a5b4c3d2e", "jane.doe", "Edge");
        extension("5e6f7a8b-9c0d-4e1f-a2b3-c4d5e6f7a8b9", "john.doe", "Firefox");

        AgentSourceCounter.SourceCount count = AgentSourceCounter.countBrowserExtensions(since);
        assertEquals(3, count.getTotal());
        assertEquals(Integer.valueOf(1), count.getBreakdown().get("chrome"));
        assertEquals(Integer.valueOf(1), count.getBreakdown().get("edge"));
        assertEquals(Integer.valueOf(1), count.getBreakdown().get("firefox"));
    }

    @Test
    public void unrecognisedBrowsersCountUnderUnknown() {
        extension("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", "jane.doe", "Unknown");
        extension("2b3c4d5e-6f7a-4b8c-9d0e-1f2a3b4c5d6e", "john.doe", "unknown");

        AgentSourceCounter.SourceCount count = AgentSourceCounter.countBrowserExtensions(since);
        assertEquals(2, count.getTotal());
        assertEquals(Integer.valueOf(2), count.getBreakdown().get(AgentSourceCounter.UNKNOWN));
        assertEquals(0, AgentSourceCounter.countEndpointShields(since).getTotal());
    }

    @Test
    public void staleRowsAreOutsideTheWindow() {
        module("4d5e6f7a-8b9c-4d0e-9f1a-2b3c4d5e6f7a", "jane.doe", "1.0.60-extension", now - 8 * DAY, "browserName", "Chrome");
        module("shield-stale", "jane-doe-mbp-7d722ffc", "2.4.1", now - 8 * DAY, "os", "mac");
        module("user_stale", "Jane Doe", "1.0.0", now - 8 * DAY, "provider", "claude");

        assertEquals(0, AgentSourceCounter.countBrowserExtensions(since).getTotal());
        assertEquals(0, AgentSourceCounter.countEndpointShields(since).getTotal());
        assertEquals(0, AgentSourceCounter.countComplianceUsers(since).getTotal());
        // a wider window brings them back
        assertEquals(1, AgentSourceCounter.countEndpointShields(now - 9 * DAY).getTotal());
    }

    @Test
    public void endpointShieldsAreOnePerHostAndOs() {
        agent("1765432100000000001", "jane-doe-mbp-7d722ffc", "mac");
        // reinstall on the same host: new id, same name and os
        agent("1765432100000000002", "jane-doe-mbp-7d722ffc", "mac");
        // installer-written AGENT_ID is a UUID
        agent("6e7f8a9b-0c1d-4e2f-b3a4-c5d6e7f8a9b0", "john-doe-pc-1a2b3c4d", "windows");
        agent("1765432100000000003", "build-box-9f8e7d6c", "linux");
        // CLI hook heartbeat (numeric id, no os)
        module("1765432100000000004", "a1b2c3d4e5f60718293a4b5c6d7e8f90", "1.0.0", now, "username", "jane.doe");

        AgentSourceCounter.SourceCount count = AgentSourceCounter.countEndpointShields(since);
        assertEquals(4, count.getTotal());
        assertEquals(Integer.valueOf(1), count.getBreakdown().get(AgentSourceCounter.OS_MAC));
        assertEquals(Integer.valueOf(1), count.getBreakdown().get(AgentSourceCounter.OS_WINDOWS));
        assertEquals(Integer.valueOf(1), count.getBreakdown().get(AgentSourceCounter.OS_LINUX));
        assertEquals(Integer.valueOf(1), count.getBreakdown().get(AgentSourceCounter.UNKNOWN));
        assertEquals(0, AgentSourceCounter.countBrowserExtensions(since).getTotal());
    }

    @Test
    public void installsThatNeverHeartbeatAreNotCounted() {
        module("7f8a9b0c-1d2e-4f3a-a4b5-c6d7e8f9a0b1", "jane-doe-mbp-7d722ffc", "2.4.1", 0, "installStatus", "failed");
        assertEquals(0, AgentSourceCounter.countEndpointShields(since).getTotal());
        assertEquals(0, AgentSourceCounter.countBrowserExtensions(since).getTotal());
    }

    @Test
    public void complianceAndLitellmAreNotEndpointShields() {
        module("user_01", "Jane Doe", "1.0.0", now, "provider", "claude", "email", "jane.doe@example.com");
        // same display name, different Anthropic user
        module("user_02", "Jane Doe", "1.0.0", now, "provider", "claude", "email", "jane.doe2@example.com");
        module("litellm-jane-doe", "jane-doe", "litellm", now, "source", "litellm", "username", "jane.doe@example.com");

        assertEquals(2, AgentSourceCounter.countComplianceUsers(since).getTotal());
        assertEquals(0, AgentSourceCounter.countEndpointShields(since).getTotal());
        assertEquals(0, AgentSourceCounter.countBrowserExtensions(since).getTotal());
    }

    @Test
    public void claudeHookUserCountsOnceAcrossAppsAndMcpServers() {
        hookCollection(1, "inference-hook-jane-doe.ai-agent.claude-code", false, claudeHookTags("jane-doe"));
        hookCollection(2, "inference-hook-jane-doe.claude-code.github", false, claudeHookTags("jane-doe"));
        hookCollection(3, "inference-hook-john-doe.ai-agent.claude-desktop", false, claudeHookTags("john-doe"));
        traffic(1, now);
        traffic(2, now);
        traffic(3, now);

        assertEquals(2, AgentSourceCounter.countClaudeInferenceHookUsers(since).getTotal());
    }

    @Test
    public void onlyActiveNamedClaudeHookCollectionsCount() {
        hookCollection(1, "inference-hook-jane-doe.ai-agent.claude-code", false, claudeHookTags("jane-doe"));
        // no traffic in the window
        hookCollection(2, "inference-hook-old-user.ai-agent.claude-code", false, claudeHookTags("old-user"));
        // username placeholder
        hookCollection(3, "inference-hook-unknown.ai-agent.claude-code", false, claudeHookTags("-"));
        // deactivated
        hookCollection(4, "inference-hook-alex-doe.ai-agent.claude-code", true, claudeHookTags("alex-doe"));
        // another hook provider
        hookCollection(5, "inference-hook-sam-doe.ai-agent.grok", false,
                tag(Constants.AKTO_ENDPOINT_SOURCE_TAG, Constants.AKTO_ENDPOINT_SOURCE_VALUE),
                tag(AgentSourceCounter.INFERENCE_HOOKS_TAG, "grokbot"),
                tag(AgentSourceCounter.USERNAME_TAG, "sam-doe"));
        // not an endpoint-source collection
        hookCollection(6, "inference-hook-kim-doe.ai-agent.claude-code", false,
                tag(AgentSourceCounter.INFERENCE_HOOKS_TAG, AgentSourceCounter.CLAUDE_HOOK_PROVIDER),
                tag(AgentSourceCounter.USERNAME_TAG, "kim-doe"));
        traffic(1, now);
        traffic(2, now - 8 * DAY);
        traffic(3, now);
        traffic(4, now);
        traffic(5, now);
        traffic(6, now);

        assertEquals(1, AgentSourceCounter.countClaudeInferenceHookUsers(since).getTotal());
    }

    @Test
    public void claudeHooksBeyondOneIdBatchAreAllCounted() {
        int collections = AgentSourceCounter.ID_BATCH_SIZE + 500;
        List<ApiCollection> toInsert = new ArrayList<>();
        List<ApiInfo> apiInfos = new ArrayList<>();
        for (int i = 1; i <= collections; i++) {
            ApiCollection c = new ApiCollection(i, "c" + i, now, new HashSet<>(), "inference-hook-user-" + i + ".ai-agent.claude-code", 0, false, true);
            c.setTagsList(new ArrayList<>(Arrays.asList(claudeHookTags("user-" + i))));
            toInsert.add(c);
            ApiInfo apiInfo = new ApiInfo(i, "/v1/messages", URLMethods.Method.POST);
            apiInfo.setLastSeen(now);
            apiInfos.add(apiInfo);
        }
        ApiCollectionsDao.instance.insertMany(toInsert);
        ApiInfoDao.instance.insertMany(apiInfos);

        assertEquals(collections, AgentSourceCounter.countClaudeInferenceHookUsers(since).getTotal());
    }

    @Test
    public void calculatorRecordsTotalAsUsageAndSplitAsMetadata() {
        extension("8a9b0c1d-2e3f-4a4b-b5c6-d7e8f9a0b1c2", "jane.doe", "Chrome");
        extension("9b0c1d2e-3f4a-4b5c-c6d7-e8f9a0b1c2d3", "jane.doe", "Edge");
        module("user_01", "Jane Doe", "1.0.0", now, "provider", "claude");

        UsageMetric browsers = new UsageMetric("org", ACCOUNT_ID, MetricTypes.BROWSER_EXTENSION_DEVICES, 0, 0, "test", "test");
        UsageMetricCalculator.calculateUsageMetric(browsers);
        assertEquals(2, browsers.getUsage());
        assertTrue(browsers.getMetadata().contains("\"chrome\":1"));
        assertTrue(browsers.getMetadata().contains("\"edge\":1"));

        UsageMetric compliance = new UsageMetric("org", ACCOUNT_ID, MetricTypes.CLAUDE_COMPLIANCE_USERS, 0, 0, "test", "test");
        UsageMetricCalculator.calculateUsageMetric(compliance);
        assertEquals(1, compliance.getUsage());
        assertNull(compliance.getMetadata());

        UsageMetric hooks = new UsageMetric("org", ACCOUNT_ID, MetricTypes.CLAUDE_INFERENCE_HOOK_USERS, 0, 0, "test", "test");
        UsageMetricCalculator.calculateUsageMetric(hooks);
        assertEquals(0, hooks.getUsage());
    }

    @Test
    public void osIsNormalisedLikeTheDevicesPage() {
        assertEquals(AgentSourceCounter.OS_MAC, AgentSourceCounter.normalizeOs("mac", null));
        assertEquals(AgentSourceCounter.OS_MAC, AgentSourceCounter.normalizeOs(null, "darwin"));
        assertEquals(AgentSourceCounter.OS_WINDOWS, AgentSourceCounter.normalizeOs("windows", null));
        assertEquals(AgentSourceCounter.OS_LINUX, AgentSourceCounter.normalizeOs(null, "Linux x86_64"));
        assertEquals(AgentSourceCounter.UNKNOWN, AgentSourceCounter.normalizeOs(null, null));
    }
}
