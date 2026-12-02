package com.akto.service.atlas;

import com.akto.dto.ApiInfo;
import com.akto.dto.type.URLMethods;
import com.akto.gpt.handlers.gpt_prompts.ToolCapabilityClassifier;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

public class TestAtlasChatTools {

    private static final String AGENT = AtlasAssetStatusService.toolKey(AtlasAssetStatusService.ROW_TYPE_AGENT, "sample-agent");
    private static final String SERVER = AtlasAssetStatusService.toolKey(AtlasAssetStatusService.ROW_TYPE_SERVICE, "sample-server");

    private static ApiInfo api(int collectionId, String url, String capability) {
        ApiInfo info = new ApiInfo(collectionId, url, URLMethods.Method.POST);
        if (capability != null) info.setToolInfo(new ApiInfo.ToolInfo(capability, 1));
        return info;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Set<Integer>> collections(Object... pairs) {
        Map<String, Set<Integer>> map = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], new HashSet<>((List<Integer>) pairs[i + 1]));
        return map;
    }

    @Test
    public void agentsKeepTheirBuiltInToolsAndServersTheirMcpTools() {
        // The agent's collection also carries an MCP server's traffic.
        Map<Integer, List<ApiInfo>> byCollection = new HashMap<>();
        byCollection.put(1, Arrays.asList(api(1, "/tool/Bash", null), api(1, "/mcp/tools/call/create_order", null)));
        byCollection.put(2, Arrays.asList(api(2, "/mcp/tools/call/create_order", null), api(2, "/mcp/tools/list", null), api(2, "/tools/STRING", null)));

        Map<String, Map<String, String>> tools = AtlasChatTools.byKey(collections(AGENT, Arrays.asList(1), SERVER, Arrays.asList(1, 2)), byCollection);

        assertEquals(Collections.singleton("Bash"), tools.get(AGENT).keySet());
        // MCP methods and path parameters are not tools.
        assertEquals(Collections.singleton("create_order"), tools.get(SERVER).keySet());
    }

    @Test
    public void aToolSeenTwiceKeepsItsRiskiestCapability() {
        Map<Integer, List<ApiInfo>> byCollection = new HashMap<>();
        byCollection.put(1, Arrays.asList(api(1, "/mcp/tools/call/create_order", ToolCapabilityClassifier.SAFE), api(1, "/mcp/tools/call/list_orders", null)));
        byCollection.put(2, Arrays.asList(api(2, "/mcp/tools/call/create_order", ToolCapabilityClassifier.CRITICAL_RESOURCE_WRITE), api(2, "/mcp/tools/call/list_orders", null)));
        byCollection.put(3, Collections.singletonList(api(3, "/mcp/tools/call/create_order", null)));

        Map<String, String> tools = AtlasChatTools.byKey(collections(SERVER, Arrays.asList(1, 2, 3)), byCollection).get(SERVER);

        assertEquals(ToolCapabilityClassifier.CRITICAL_RESOURCE_WRITE, tools.get("create_order"));
        assertNull(tools.get("list_orders"));
    }

    @Test
    public void aToolWithNoObservedToolsIsLeftOut() {
        Map<String, Map<String, String>> tools = AtlasChatTools.byKey(collections(SERVER, Arrays.asList(9)), new HashMap<>());

        assertFalse(tools.containsKey(SERVER));
    }
}
