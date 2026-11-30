package com.akto.service.atlas;

import com.akto.util.AgenticObserveUtil;
import com.akto.util.McpClientRegistry;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The overview's tool categories and how a tool row falls into one. */
public final class AtlasCategory {

    private AtlasCategory() {}

    public static final String ALL = "all";
    public static final String AGENTS = AtlasPeopleService.CAT_AGENTS;
    public static final String MCP = AtlasPeopleService.CAT_MCP;
    public static final String BROWSER = AtlasPeopleService.CAT_BROWSER;
    public static final String SKILLS = "skills";
    public static final String IDE = AtlasPeopleService.CAT_IDE;
    // SaaS agents, and any type the AI inventory has no tab for: in no tile, as in the inventory.
    public static final String OTHER = "other";
    public static final List<String> ORDER = Arrays.asList(AGENTS, IDE, MCP, BROWSER, SKILLS);

    // AI inventory tab -> overview category; skills and plugins share one tile.
    private static final Map<String, String> BY_INVENTORY_TAB = new HashMap<>();
    static {
        BY_INVENTORY_TAB.put("agent", AGENTS);
        BY_INVENTORY_TAB.put("ide", IDE);
        BY_INVENTORY_TAB.put("mcp", MCP);
        BY_INVENTORY_TAB.put("browser_ai", BROWSER);
        BY_INVENTORY_TAB.put("skills", SKILLS);
        BY_INVENTORY_TAB.put("plugins", SKILLS);
    }

    // The AI inventory's tab for a tool, by its client type; null when it has none.
    public static String inventoryCategory(String clientType, String groupKey) {
        if (AgenticObserveUtil.CLIENT_TYPE_AI_AGENT.equals(clientType)) return McpClientRegistry.isIdeAssistant(groupKey) ? "ide" : "agent";
        if (AgenticObserveUtil.CLIENT_TYPE_SAAS_AGENT.equals(clientType)) return "saas";
        if (AgenticObserveUtil.CLIENT_TYPE_MCP_SERVER.equals(clientType)) return "mcp";
        if (AgenticObserveUtil.CLIENT_TYPE_LLM.equals(clientType)) return "browser_ai";
        if (AgenticObserveUtil.CLIENT_TYPE_SKILL.equals(clientType)) return "skills";
        if (AgenticObserveUtil.CLIENT_TYPE_PLUGIN.equals(clientType)) return "plugins";
        return null;
    }

    // Same rule as the AI inventory, so a tile and its inventory tab count the same tools.
    public static String of(AtlasToolRow row) {
        String tab = inventoryCategory(row.getClientType(), row.getGroupKey());
        return tab == null ? OTHER : BY_INVENTORY_TAB.getOrDefault(tab, OTHER);
    }
}
