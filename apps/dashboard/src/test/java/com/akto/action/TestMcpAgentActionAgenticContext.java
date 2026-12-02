package com.akto.action;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TestMcpAgentActionAgenticContext {

    private static final String IDENTITY_ONLY = "This is only the asset/device identity — use the akto_agentic_* tools "
            + "(with the collectionIds, assetName, or deviceId below) to fetch its data before answering.";

    private static Map<String, Object> data(String scope) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("scope", scope);
        return data;
    }

    @Test
    public void anAssetIsStillSentAsIdentityOnly() {
        Map<String, Object> data = data("asset");
        data.put("assetName", "crm-mcp");

        assertEquals("CONTEXT SCOPE: Single agentic asset. " + IDENTITY_ONLY + "\n\n{\"scope\":\"asset\",\"assetName\":\"crm-mcp\"}",
                McpAgentAction.agenticObserveContext(data));
    }

    @Test
    public void aDeviceAndAnUnknownScopeKeepTheirLabels() {
        assertTrue(McpAgentAction.agenticObserveContext(data("device")).startsWith("CONTEXT SCOPE: Single device. " + IDENTITY_ONLY));
        assertTrue(McpAgentAction.agenticObserveContext(data("something-else")).startsWith("CONTEXT SCOPE: Agentic context. " + IDENTITY_ONLY));
        assertTrue(McpAgentAction.agenticObserveContext(new HashMap<>()).startsWith("CONTEXT SCOPE: Agentic context. "));
    }

    @Test
    public void theDiscoveryOverviewIsSentWholeAndTheAgentIsToAnswerFromIt() {
        Map<String, Object> todo = new HashMap<>();
        todo.put("id", "exposedMcp");
        todo.put("title", "1 MCP server reachable from the internet with no authentication");
        todo.put("assets", Collections.singletonList(Collections.singletonMap("id", 42)));
        Map<String, Object> data = data(McpAgentAction.SCOPE_AGENT_DISCOVERY);
        data.put("todos", Arrays.asList(todo));

        String context = McpAgentAction.agenticObserveContext(data);

        assertTrue(context.startsWith("CONTEXT SCOPE: Agent discovery overview. This is the Agent discovery page the user is looking at"));
        assertTrue("the findings are in the context", context.contains("1 MCP server reachable from the internet with no authentication"));
        assertTrue("the asset id is there for the agent's tools", context.contains("\"id\":42"));
        assertFalse("not the identity-only wording", context.contains("only the asset/device identity"));
    }

    @Test
    public void theDiscoveryScopeMatchesTheOneThePageSends() {
        assertEquals("argus_agent_discovery", McpAgentAction.SCOPE_AGENT_DISCOVERY);
    }

    @Test
    public void thePeopleScopeMatchesTheOneThePanelSends() {
        assertEquals("atlas_devices_employees", McpAgentAction.SCOPE_ATLAS_PEOPLE);
    }

    @Test
    public void aPeoplePanelWithoutATargetFallsBackToTheIdentityContext() {
        assertNull(McpAgentAction.atlasPersonContext(null, data(McpAgentAction.SCOPE_ATLAS_PEOPLE)));
        Map<String, Object> blankId = data(McpAgentAction.SCOPE_ATLAS_PEOPLE);
        blankId.put("atlasKind", "employee");
        blankId.put("atlasId", " ");
        assertNull(McpAgentAction.atlasPersonContext(null, blankId));
        Map<String, Object> otherScope = data("asset");
        otherScope.put("atlasKind", "employee");
        otherScope.put("atlasId", "a@b.com");
        assertNull(McpAgentAction.atlasPersonContext(null, otherScope));
    }

    @Test
    public void anEmployeeIsSentAsThePanelShowsItWithItsToolCollections() {
        Map<String, Object> tool = new HashMap<>();
        tool.put("name", "claude-ai");
        tool.put("collectionId", 1234);
        tool.put("approved", false);
        Map<String, Object> device = new HashMap<>();
        device.put("name", "Audie Petrosky");
        device.put("moduleId", "user_01");
        device.put("violationHosts", Collections.singletonList("host-a"));
        device.put("tools", Collections.singletonList(tool));
        Map<String, Object> detail = new HashMap<>();
        detail.put("username", "audie.petrosky@wowinc.com");
        detail.put("riskScore", 3);
        detail.put("violationHosts", Collections.singletonList("host-a"));
        detail.put("deviceDetails", Collections.singletonList(device));
        detail.put("violationStartTimestamp", 1764000000);
        detail.put("violationEndTimestamp", 1764604800);

        String context = McpAgentAction.atlasPersonPrompt("employee", "audie.petrosky@wowinc.com", detail);

        assertTrue(context.startsWith("CONTEXT SCOPE: Atlas Devices & employees panel for the employee \"audie.petrosky@wowinc.com\"."));
        assertTrue("never re-searched by name", context.contains("never look it up with akto_agentic_users_search"));
        assertTrue("the window is a readable date", context.contains("2025-11-24T16:00:00Z to 2025-12-01T16:00:00Z (UTC)"));
        assertTrue("the tool's collection is there for the agent's tools", context.contains("\"collectionId\":1234"));
        assertTrue(context.contains("\"riskScore\":3"));
        assertFalse("hosts are left out", context.contains("host-a"));
        assertFalse("internal ids are left out", context.contains("user_01"));
    }

    @Test
    public void aDeviceIsNamedAsADeviceAndAMissingWindowIsUnknown() {
        Map<String, Object> detail = new HashMap<>();
        detail.put("name", "Audie Petrosky");

        String context = McpAgentAction.atlasPersonPrompt("device", "Audie Petrosky", detail);

        assertTrue(context.startsWith("CONTEXT SCOPE: Atlas Devices & employees panel for the device \"Audie Petrosky\"."));
        assertTrue(context.contains("cover unknown to unknown (UTC)"));
    }
}
