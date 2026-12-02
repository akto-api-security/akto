package com.akto.service.atlas;

import com.akto.dto.ApiInfo;
import com.akto.dto.type.URLMethods;
import com.akto.gpt.handlers.gpt_prompts.ToolCapabilityClassifier;
import org.junit.Test;

import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import static com.akto.service.atlas.TestAtlasDiscoveryService.DAY;
import static com.akto.service.atlas.TestAtlasDiscoveryService.NOW;
import static com.akto.service.atlas.TestAtlasDiscoveryService.section;
import static com.akto.service.atlas.TestAtlasDiscoveryService.service;
import static com.akto.service.atlas.TestAtlasDiscoveryService.tool;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class TestAtlasChatContext {

    // Stands in for AtlasChatTools: the given tools' entries, or only their non-SAFE ones.
    private static Function<Collection<AtlasTool>, Map<String, Map<String, String>>> reader(Map<String, Map<String, String>> byKey, boolean riskyOnly) {
        return tools -> {
            Map<String, Map<String, String>> out = new HashMap<>();
            for (AtlasTool t : tools) {
                Map<String, String> kept = new TreeMap<>();
                byKey.getOrDefault(t.key(), Collections.emptyMap()).forEach((name, cap) -> {
                    if (!riskyOnly || (cap != null && !ToolCapabilityClassifier.SAFE.equals(cap))) kept.put(name, cap);
                });
                if (!kept.isEmpty()) out.put(t.key(), kept);
            }
            return out;
        };
    }

    private static AtlasChatContext chat(AtlasDiscoveryService page, Map<String, Map<String, String>> byKey) {
        return new AtlasChatContext(page, ZoneOffset.UTC, reader(byKey, false), reader(byKey, true));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void overviewKeepsThePagesNumbersAndListsRiskyServersFirst() {
        AtlasToolRow app = tool("llm", "app-a", 1, NOW - 30 * DAY, "d1", "d2");
        app.setPersonal(true);
        app.setPersonalDeviceIds(new HashSet<>(Collections.singletonList("d1")));
        AtlasToolRow freshAgent = tool("agent", "agent-new", 1, NOW - 2 * DAY, "d1");
        AtlasToolRow riskyServer = tool("service", "server-risky", 1, NOW - 30 * DAY, "d1");
        AtlasToolRow widerServer = tool("service", "server-wide", 1, NOW - 30 * DAY, "d1", "d2");
        AtlasDiscoveryService page = service(Arrays.asList(app, freshAgent, riskyServer, widerServer), new HashMap<>(), Collections.emptySet());
        Map<String, String> serverTools = new TreeMap<>();
        serverTools.put("list_orders", ToolCapabilityClassifier.SAFE);
        serverTools.put("create_order", ToolCapabilityClassifier.CRITICAL_RESOURCE_WRITE);

        Map<String, Object> chat = chat(page, Collections.singletonMap(AtlasAssetStatusService.toolKey("service", "server-risky"), serverTools)).overview();

        assertEquals(page.buildOverview().get("tiles"), chat.get("tiles"));
        assertEquals(Collections.emptyList(), chat.get("unavailableSources"));
        assertEquals(Collections.singletonList("user.one"), section(chat, "personalAccounts").get("employees"));
        Map<String, Object> mcp = section(chat, "mcpServers");
        assertEquals(1, mcp.get("withRiskyTools"));
        List<Map<String, Object>> servers = (List<Map<String, Object>>) mcp.get("servers");
        assertEquals("server-risky", servers.get(0).get("name"));
        Map<String, Object> tools = (Map<String, Object>) servers.get(0).get("tools");
        assertEquals(Collections.singletonMap("create_order", ToolCapabilityClassifier.CRITICAL_RESOURCE_WRITE), tools.get("risky"));
        assertEquals(2, tools.get("observed"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void flyoutNamesTheFirstUserAndOnlyApprovedAlternatives() {
        AtlasToolRow open = tool("agent", "agent-open", 1, NOW - 40 * DAY, "d1", "d2");
        open.getDeviceFirstSeen().put("d1", NOW - 10 * DAY);
        open.getDeviceFirstSeen().put("d2", NOW - 40 * DAY);
        AtlasToolRow approved = tool("agent", "agent-approved", 1, NOW, "d1");
        AtlasToolRow unapproved = tool("agent", "agent-unapproved", 1, NOW, "d1");
        Map<String, AtlasAssetStatus> decisions = Collections.singletonMap("ai-agent|agent-approved", AtlasAssetStatus.APPROVED);
        AtlasChatContext context = chat(service(Arrays.asList(open, approved, unapproved), new HashMap<>(decisions), Collections.emptySet()), new HashMap<>());

        Map<String, Object> chat = context.tool(AtlasAssetStatusService.toolKey("agent", "agent-open"));

        assertEquals("user.two", ((List<Map<String, Object>>) chat.get("firstUsers")).get(0).get("username"));
        List<Map<String, Object>> alternatives = (List<Map<String, Object>>) chat.get("approvedAlternatives");
        assertEquals(1, alternatives.size());
        assertEquals("agent-approved", alternatives.get(0).get("name"));
        assertNull(context.tool(AtlasAssetStatusService.toolKey("agent", "missing")));
    }

    @Test
    public void aFailedToolReadBlanksOnlyItsSection() {
        AtlasDiscoveryService page = service(Collections.singletonList(tool("service", "server-a", 1, NOW, "d1")), new HashMap<>(), Collections.emptySet());
        Function<Collection<AtlasTool>, Map<String, Map<String, String>>> failing = tools -> { throw new IllegalStateException("read failed"); };

        Map<String, Object> chat = new AtlasChatContext(page, ZoneOffset.UTC, failing, failing).overview();

        assertEquals(Collections.singletonList("mcpServers"), chat.get("unavailableSources"));
    }

    @Test
    public void agentsKeepTheirBuiltInToolsAndServersTheirMcpTools() {
        String agent = AtlasAssetStatusService.toolKey("agent", "sample-agent");
        String server = AtlasAssetStatusService.toolKey("service", "sample-server");
        Map<Integer, List<ApiInfo>> byCollection = new HashMap<>();
        byCollection.put(1, Arrays.asList(new ApiInfo(1, "/tool/Bash", URLMethods.Method.POST), new ApiInfo(1, "/mcp/tools/call/create_order", URLMethods.Method.POST)));
        byCollection.put(2, Arrays.asList(new ApiInfo(2, "/mcp/tools/list", URLMethods.Method.POST), new ApiInfo(2, "/tools/STRING", URLMethods.Method.POST)));
        Map<String, Set<Integer>> collections = new HashMap<>();
        collections.put(agent, Collections.singleton(1));
        collections.put(server, new HashSet<>(Arrays.asList(1, 2)));

        Map<String, Map<String, String>> tools = AtlasChatTools.byKey(collections, byCollection);

        assertEquals(Collections.singleton("Bash"), tools.get(agent).keySet());
        // MCP methods and path parameters are not tools.
        assertEquals(Collections.singleton("create_order"), tools.get(server).keySet());
        assertEquals(ZoneOffset.UTC, AtlasChatPrompt.zoneOf("Not/AZone"));
    }
}
