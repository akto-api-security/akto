package com.akto.service.posture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.akto.agentic.AgenticAssetGrouping;
import com.akto.dto.ApiCollection;
import com.akto.dto.traffic.CollectionTags;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

// Connectors that import whole agent runs (New Relic, Datadog) group and display their agents the same way.
public class TestImportedTraceAgents {

    private static ApiCollection collection(String host, String source, String botName) {
        ApiCollection c = new ApiCollection(1, host, 1_800_000_000, new HashSet<>(), host, 0, false, true);
        List<CollectionTags> tags = new ArrayList<>();
        tags.add(new CollectionTags(0, "gen-ai", "Imported", CollectionTags.TagSource.KUBERNETES));
        if (source != null) tags.add(new CollectionTags(0, "source", source, CollectionTags.TagSource.KUBERNETES));
        if (botName != null) tags.add(new CollectionTags(0, "bot-name", botName, CollectionTags.TagSource.KUBERNETES));
        c.setTagsList(tags);
        return c;
    }

    @Test
    public void onlyTraceImportingConnectorsCount() {
        assertTrue(AgenticAssetGrouping.isImportedTraceSource("NEW_RELIC"));
        assertTrue(AgenticAssetGrouping.isImportedTraceSource("DATADOG"));
        for (String other : new String[]{null, "", "SNOWFLAKE", "datadog", "AZURE_FOUNDRY"}) {
            assertFalse(String.valueOf(other), AgenticAssetGrouping.isImportedTraceSource(other));
        }
    }

    @Test
    public void aDatadogAgentIsItsOwnAssetKeyedOnTheHost() {
        ApiCollection datadog = collection("agent-1.dd-7.datadoghq.com", "DATADOG", "triage_ticket");
        assertEquals("agent-1.dd-7.datadoghq.com", AgenticAssetGrouping.agentGroupKey(datadog));
        assertNull("not an imported agent, so no host key", AgenticAssetGrouping.agentGroupKey(collection("h", "SNOWFLAKE", null)));
    }

    @Test
    public void theAgentNameComesFromTheBotNameTag() {
        assertEquals("triage_ticket", ArgusPostureUtils.agentDisplayName(collection("h", "DATADOG", " triage_ticket ")));
        assertEquals("support-bot", ArgusPostureUtils.agentDisplayName(collection("h", "NEW_RELIC", "support-bot")));
    }
}
