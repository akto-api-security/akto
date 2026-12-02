package com.akto.service.atlas;

import com.akto.gpt.handlers.gpt_prompts.ToolCapabilityClassifier;
import org.junit.Test;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.akto.service.atlas.TestAtlasDiscoveryService.DAY;
import static com.akto.service.atlas.TestAtlasDiscoveryService.NOW;
import static com.akto.service.atlas.TestAtlasDiscoveryService.section;
import static com.akto.service.atlas.TestAtlasDiscoveryService.service;
import static com.akto.service.atlas.TestAtlasDiscoveryService.tool;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TestAtlasChatContext {

    @Test
    @SuppressWarnings("unchecked")
    public void overviewUsesThePagesOwnNumbers() {
        AtlasToolRow app = tool("llm", "app-a", 1, NOW - 30 * DAY, "d1", "d2");
        app.setPersonal(true);
        app.setPersonalDeviceIds(new HashSet<>(Collections.singletonList("d1")));
        AtlasToolRow freshAgent = tool("agent", "agent-new", 1, NOW - 2 * DAY, "d1");
        AtlasToolRow freshSkill = tool("skill", "skill-new", 0, NOW - DAY, "d1");
        AtlasToolRow seenServer = tool("service", "server-seen", 1, NOW - 30 * DAY, "d1");
        AtlasToolRow unseenServer = tool("service", "server-unseen", 1, NOW - 30 * DAY, "d1", "d2");
        AtlasDiscoveryService page = service(Arrays.asList(app, freshAgent, freshSkill, seenServer, unseenServer), new HashMap<>(), Collections.emptySet());
        Map<String, String> serverTools = new TreeMap<>();
        serverTools.put("list_orders", ToolCapabilityClassifier.SAFE);
        serverTools.put("create_order", ToolCapabilityClassifier.CRITICAL_RESOURCE_WRITE);
        serverTools.put("refund_order", null);
        Map<String, Map<String, String>> toolsByKey = new HashMap<>();
        toolsByKey.put(AtlasAssetStatusService.toolKey("service", "server-seen"), serverTools);

        Map<String, Object> overview = page.buildOverview();
        Map<String, Object> chat = new AtlasChatContext(page, ZoneOffset.UTC).overview(toolsByKey);

        assertEquals("2027-01-15", chat.get("today"));
        assertEquals(overview.get("tiles"), chat.get("tiles"));
        long tilesTotal = 0;
        for (Map<String, Object> tile : (List<Map<String, Object>>) section(chat, "tiles").get("categories")) tilesTotal += (Integer) tile.get("count");
        assertEquals(tilesTotal, chat.get("toolsTotal"));
        assertTrue(((List<String>) chat.get("unavailableSources")).isEmpty());

        // The tile's rule: only employees on personal-account devices.
        Map<String, Object> personal = section(chat, "personalAccounts");
        assertEquals(1, personal.get("employeesTotal"));
        assertEquals(Collections.singletonList("user.one"), personal.get("employees"));
        assertEquals(1, ((List<Map<String, Object>>) personal.get("tools")).get(0).get("personalEmployeeCount"));
        assertEquals(Collections.singletonMap("UNAPPROVED", 1L), personal.get("toolsByStatus"));
        assertEquals(Collections.singletonMap("UNAPPROVED", 1), personal.get("employeesByStatus"));

        // Same tools as the chart's last bar; skills are only counted.
        Map<String, Object> lastBar = ((List<Map<String, Object>>) overview.get("newToolsTrend")).get(11);
        int lastBarTotal = 0;
        for (AtlasAssetStatus status : AtlasAssetStatus.values()) lastBarTotal += (Integer) lastBar.get(status.name());
        Map<String, Object> newThisWeek = section(chat, "newThisWeek");
        assertEquals(lastBarTotal, newThisWeek.get("total"));
        assertEquals("agent-new", ((List<Map<String, Object>>) newThisWeek.get("tools")).get(0).get("name"));
        assertEquals(1L, newThisWeek.get("newSkillsAndPlugins"));

        // Servers with observed tools first; one without any has toolsObserved 0.
        List<Map<String, Object>> servers = (List<Map<String, Object>>) section(chat, "mcpServers").get("servers");
        assertEquals("server-seen", servers.get(0).get("name"));
        assertEquals(Arrays.asList("create_order", "list_orders", "refund_order"), servers.get(0).get("tools"));
        // Only non-SAFE ratings are risky; unclassified tools are not.
        assertEquals(Collections.singletonMap("create_order", ToolCapabilityClassifier.CRITICAL_RESOURCE_WRITE), servers.get(0).get("riskyTools"));
        assertEquals(2L, servers.get(0).get("toolsClassified"));
        assertEquals("server-unseen", servers.get(1).get("name"));
        assertEquals(0, servers.get(1).get("toolsObserved"));
        assertEquals(1L, section(chat, "mcpServers").get("withUnknownTools"));

        // 08:00 UTC is the previous day in Honolulu.
        assertEquals("2027-01-14", new AtlasChatContext(page, ZoneId.of("Pacific/Honolulu")).overview(toolsByKey).get("today"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void toolNamesTheFirstUserAndOnlyApprovedAlternatives() {
        AtlasToolRow open = tool("agent", "agent-open", 1, NOW - 40 * DAY, "d1", "d2");
        open.getDeviceFirstSeen().put("d1", NOW - 10 * DAY);
        open.getDeviceFirstSeen().put("d2", NOW - 40 * DAY);
        AtlasToolRow approved = tool("agent", "agent-approved", 1, NOW, "d1");
        AtlasToolRow unapproved = tool("agent", "agent-unapproved", 1, NOW, "d1");
        AtlasToolRow approvedServer = tool("service", "server-approved", 1, NOW, "d1");
        Map<String, AtlasAssetStatus> decisions = new HashMap<>();
        decisions.put("ai-agent|agent-approved", AtlasAssetStatus.APPROVED);
        decisions.put("mcp-server|server-approved", AtlasAssetStatus.APPROVED);
        AtlasChatContext chatContext = new AtlasChatContext(service(Arrays.asList(open, approved, unapproved, approvedServer), decisions, Collections.emptySet()), ZoneOffset.UTC);

        Map<String, Object> chat = chatContext.tool(AtlasAssetStatusService.toolKey("agent", "agent-open"), Collections.singletonMap("Bash", null));

        List<Map<String, Object>> firstUsers = (List<Map<String, Object>>) chat.get("firstUsers");
        assertEquals("user.two", firstUsers.get(0).get("username"));
        assertEquals("2026-12-06", firstUsers.get(0).get("firstSeen"));
        assertEquals("2026-12-06", chat.get("firstSeen"));
        // Same category and approved only.
        List<Map<String, Object>> alternatives = (List<Map<String, Object>>) chat.get("approvedAlternatives");
        assertEquals(1, alternatives.size());
        assertEquals("agent-approved", alternatives.get(0).get("name"));
        assertEquals(Collections.singletonList("Bash"), chat.get("tools"));
        assertFalse(chat.containsKey("capabilityCollectionIds"));
        assertNull(chatContext.tool(AtlasAssetStatusService.toolKey("agent", "missing"), null));
    }
}
