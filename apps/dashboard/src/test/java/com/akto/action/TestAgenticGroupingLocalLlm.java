package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.akto.agentic.AgenticAssetGrouping;
import com.akto.agentic.GroupSummary;
import com.akto.dto.ApiCollection;
import com.akto.dto.traffic.CollectionTags;
import com.akto.service.atlas.AtlasCategory;
import com.akto.util.AgenticObserveUtil;
import com.akto.util.Constants;

/**
 * Local models reported by the endpoint agent's port scan (llm-app tag). Their ai-agent value is a
 * model id, which the known-client lookup used to misread: "gpt-oss:20b" became a Browser AI app
 * (no status, so it could not be approved) and "devstral:24b" "De VS Code Tral:24b". Collections
 * without the tag must come out exactly as before.
 */
public class TestAgenticGroupingLocalLlm {

    private static int nextId = 1;

    // <device>.<app>-<model>.localhost:<port>, tagged the way the endpoint agent ingests a local model.
    private ApiCollection model(String device, String modelId, int port, boolean portScanTag) {
        String host = device + ".ollama-" + modelId.replaceAll("[^a-z0-9]+", "-") + ".localhost:" + port;
        ApiCollection c = new ApiCollection(nextId++, host, 1, new HashSet<>(), host, 0, false, true);
        List<CollectionTags> tags = new ArrayList<>();
        tags.add(new CollectionTags(0, Constants.AKTO_GEN_AI_TAG, "Gen AI", CollectionTags.TagSource.KUBERNETES));
        tags.add(new CollectionTags(0, Constants.AKTO_AI_AGENT_TAG, modelId, CollectionTags.TagSource.KUBERNETES));
        if (portScanTag) tags.add(new CollectionTags(0, Constants.AKTO_LLM_APP_TAG, "ollama", CollectionTags.TagSource.KUBERNETES));
        c.setTagsList(tags);
        return c;
    }

    private Map<String, GroupSummary> classify(ApiCollection... collections) {
        return AgenticAssetGrouping.classifyAllGroups(Arrays.asList(collections),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap());
    }

    private GroupSummary agent(Map<String, GroupSummary> groups, String key) {
        GroupSummary g = groups.get("agent|" + key);
        assertNotNull("no agent group for " + key + ": " + groups.keySet(), g);
        return g;
    }

    @Test
    public void taggedModelNamesSkipTheKnownClientLookup() {
        Map<String, GroupSummary> groups = classify(
                model("dev1", "gpt-oss:20b", 11500, true),
                model("dev1", "devstral:24b", 11500, true),
                model("dev1", "all-minilm:latest", 11500, true));

        GroupSummary gpt = agent(groups, "gpt-oss:20b");
        assertEquals("Gpt Oss:20b", gpt.name);
        assertEquals(AgenticObserveUtil.CLIENT_TYPE_AI_AGENT, gpt.clientType);
        assertEquals("agent", AtlasCategory.inventoryCategory(gpt.clientType, gpt.groupKey));
        assertTrue(gpt.localLlm);

        assertEquals("Devstral:24b", agent(groups, "devstral:24b").name);
        // A name that matched no client is unchanged.
        assertEquals("All Minilm:latest", agent(groups, "all-minilm:latest").name);
    }

    @Test
    public void untaggedCollectionsKeepTodaysBehaviour() {
        Map<String, GroupSummary> groups = classify(
                model("dev1", "gpt-oss:20b", 11434, false),
                model("dev1", "devstral:24b", 11434, false));

        GroupSummary gpt = agent(groups, "gpt-oss:20b");
        assertEquals("GPT Oss:20b", gpt.name);
        assertEquals(AgenticObserveUtil.CLIENT_TYPE_LLM, gpt.clientType);
        assertFalse(gpt.localLlm);
        assertEquals("De VS Code Tral:24b", agent(groups, "devstral:24b").name);
    }

    @Test
    public void anyTaggedMemberDecidesWhateverTheOrder() {
        ApiCollection untagged = model("dev1", "gpt-oss:20b", 11434, false);
        ApiCollection tagged = model("dev2", "gpt-oss:20b", 11500, true);
        for (Map<String, GroupSummary> groups : Arrays.asList(classify(untagged, tagged), classify(tagged, untagged))) {
            GroupSummary g = agent(groups, "gpt-oss:20b");
            assertEquals("Gpt Oss:20b", g.name);
            assertEquals(AgenticObserveUtil.CLIENT_TYPE_AI_AGENT, g.clientType);
            assertEquals(2, g.endpointIds.size());
            // Only the scanned server is a local LLM server; the other stays an MCP server as before.
            assertEquals(new HashSet<>(Arrays.asList("localhost:11434", "localhost:11500")), g.serviceNames);
            assertEquals(Collections.singleton("localhost:11500"), g.localLlmServers);
        }
    }

    @Test
    public void knownAgentsAreUntouched() {
        String host = "dev1.claude-cli.api.anthropic.com";
        ApiCollection claude = new ApiCollection(nextId++, host, 1, new HashSet<>(), host, 0, false, true);
        claude.setTagsList(new ArrayList<>(Collections.singletonList(
                new CollectionTags(0, Constants.AKTO_MCP_CLIENT_TAG, "claude-cli", CollectionTags.TagSource.KUBERNETES))));
        Map<String, GroupSummary> groups = classify(claude, model("dev1", "gpt-oss:20b", 11500, true));

        GroupSummary g = agent(groups, "claude2");
        assertEquals("Claude CLI", g.name);
        assertFalse(g.localLlm);
        assertTrue(g.localLlmServers.isEmpty());
    }
}
