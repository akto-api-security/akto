package com.akto.service.atlas;

import com.akto.gpt.handlers.gpt_prompts.ToolCapabilityClassifier;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** Ask Atlas's context, built from the page's own sections so answers keep its numbers. Capped lists carry their totals. */
public class AtlasChatContext {

    private static final int LIST_LIMIT = 25;
    private static final int MCP_LIMIT = 80;
    private static final int TOOL_NAMES_LIMIT = 100;
    private static final int ALTERNATIVES_LIMIT = 5;

    private final AtlasDiscoveryService page;
    private final ZoneId zone;

    public AtlasChatContext(AtlasDiscoveryService page, ZoneId zone) {
        this.page = page;
        this.zone = zone;
    }

    public Map<String, Object> overview(Map<String, Map<String, String>> toolsByKey) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> unavailable = new ArrayList<>();
        out.put("today", date(page.getNow()));
        page.section(out, unavailable, "tiles", page::tiles);
        out.put("toolsTotal", page.getTools().stream().filter(t -> AtlasCategory.ORDER.contains(t.getCategory())).count());
        page.section(out, unavailable, "needsDecision", () -> page.pageDecisions(0, AtlasDiscoveryService.DETAIL_LIST_LIMIT, false));
        page.section(out, unavailable, "personalAccounts", this::personalAccounts);
        page.section(out, unavailable, "newThisWeek", this::newThisWeek);
        page.section(out, unavailable, "mcpServers", () -> mcpServers(toolsByKey));
        out.put("unavailableSources", unavailable);
        return out;
    }

    /** Null when the key is unknown. */
    public Map<String, Object> tool(String key, Map<String, String> toolCapabilities) {
        Map<String, Object> out = page.detail(key);
        if (out == null) return null;
        AtlasTool tool = page.find(key);
        // Internal ids, not facts about the tool.
        out.remove("capabilityCollectionIds");
        out.remove(AtlasDiscoveryService.WINNING_COLLECTION_ID);
        out.remove("riskScoreFactors");
        out.put("today", date(page.getNow()));
        out.put("firstSeen", date(tool.getRow().getFirstSeen()));
        out.put("lastSeen", date(tool.getRow().getLastSeen()));
        for (Object user : (List<?>) out.get("users")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) user;
            typed.put("lastUsed", date((Integer) typed.get("lastUsed")));
        }
        putTools(out, toolCapabilities);
        out.put("firstUsers", firstUsers(tool));
        out.put("approvedAlternatives", approvedAlternatives(tool));
        return out;
    }

    // Same personal-user rule as the tiles.
    private Map<String, Object> personalAccounts() {
        Map<AtlasTool, Set<String>> usersByTool = new LinkedHashMap<>();
        for (AtlasTool tool : page.getTools()) {
            if (tool.getRow().isPersonal()) usersByTool.put(tool, new TreeSet<>(page.personalUsersOf(tool)));
        }
        Set<String> employees = new TreeSet<>();
        usersByTool.values().forEach(employees::addAll);
        List<Map<String, Object>> rows = usersByTool.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<AtlasTool, Set<String>> e) -> e.getValue().size()).reversed()
                        .thenComparing(e -> e.getKey().key()))
                .limit(LIST_LIMIT)
                .map(e -> {
                    Map<String, Object> row = brief(e.getKey());
                    row.put("personalAccountDevices", e.getKey().getRow().getPersonalDevices());
                    row.put("personalEmployeeCount", e.getValue().size());
                    row.put("personalEmployees", capped(e.getValue(), LIST_LIMIT));
                    return row;
                })
                .collect(Collectors.toList());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("toolsTotal", usersByTool.size());
        out.put("toolsByStatus", usersByTool.keySet().stream().collect(Collectors.groupingBy(t -> t.getStatus().name(), TreeMap::new, Collectors.counting())));
        // Distinct employees, so the model never adds up per-tool counts that overlap.
        Map<String, Set<String>> usersByStatus = new TreeMap<>();
        usersByTool.forEach((tool, users) -> usersByStatus.computeIfAbsent(tool.getStatus().name(), s -> new TreeSet<>()).addAll(users));
        Map<String, Integer> employeesByStatus = new TreeMap<>();
        usersByStatus.forEach((status, users) -> employeesByStatus.put(status, users.size()));
        out.put("employeesByStatus", employeesByStatus);
        out.put("employeesTotal", employees.size());
        out.put("employees", capped(employees, LIST_LIMIT));
        out.put("tools", rows);
        return out;
    }

    // Same tools as the new-tools chart's last bar.
    private Map<String, Object> newThisWeek() {
        List<AtlasTool> fresh = page.getTools().stream().filter(t -> t.governable() && page.isNew(t))
                .sorted(Comparator.comparingInt((AtlasTool t) -> t.getRow().getFirstSeen()).reversed().thenComparing(AtlasTool::key))
                .collect(Collectors.toList());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AtlasTool tool : fresh.subList(0, Math.min(LIST_LIMIT, fresh.size()))) {
            Map<String, Object> row = brief(tool);
            row.put("firstSeen", date(tool.getRow().getFirstSeen()));
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", fresh.size());
        out.put("tools", rows);
        // The chart leaves these out, so they are only counted.
        out.put("newSkillsAndPlugins", page.getTools().stream().filter(t -> !t.governable() && page.isNew(t)).count());
        return out;
    }

    // Servers with observed tools first, so the cap drops the unknown ones.
    private Map<String, Object> mcpServers(Map<String, Map<String, String>> toolsByKey) {
        List<AtlasTool> servers = page.getTools().stream().filter(t -> AtlasCategory.MCP.equals(t.getCategory()))
                .sorted(Comparator.comparing((AtlasTool t) -> !toolsByKey.containsKey(t.key()))
                        .thenComparing(Comparator.comparingInt(AtlasTool::devices).reversed())
                        .thenComparing(AtlasTool::key))
                .collect(Collectors.toList());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AtlasTool server : servers.subList(0, Math.min(MCP_LIMIT, servers.size()))) {
            Map<String, Object> row = brief(server);
            row.put("local", server.getRow().isLocalMcp());
            row.put("malicious", server.getRow().isMalicious());
            putTools(row, toolsByKey.get(server.key()));
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        long observed = servers.stream().filter(t -> toolsByKey.containsKey(t.key())).count();
        out.put("total", servers.size());
        out.put("withObservedTools", observed);
        out.put("withUnknownTools", servers.size() - observed);
        out.put("servers", rows);
        return out;
    }

    private List<Map<String, Object>> firstUsers(AtlasTool tool) {
        return page.getPeople().firstSeenPerUser(tool.getRow().getDeviceFirstSeen()).entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .limit(AtlasDiscoveryService.DETAIL_LIST_LIMIT)
                .map(e -> {
                    Map<String, Object> user = new LinkedHashMap<>();
                    user.put("username", e.getKey());
                    user.put("firstSeen", date(e.getValue()));
                    return user;
                })
                .collect(Collectors.toList());
    }

    private List<Map<String, Object>> approvedAlternatives(AtlasTool tool) {
        return page.getTools().stream()
                .filter(t -> t != tool && t.getCategory().equals(tool.getCategory()) && t.getStatus() == AtlasAssetStatus.APPROVED)
                .sorted(Comparator.comparingInt(AtlasTool::devices).reversed().thenComparing(AtlasTool::key))
                .limit(ALTERNATIVES_LIMIT)
                .map(AtlasChatContext::brief)
                .collect(Collectors.toList());
    }

    private static Map<String, Object> brief(AtlasTool tool) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", tool.getRow().getName());
        row.put("category", tool.getCategory());
        row.put("status", tool.getStatus().name());
        row.put("devices", tool.devices());
        row.put("employees", tool.getUsers().size());
        return row;
    }

    // riskyTools: rated beyond SAFE; a null rating is unclassified.
    private static void putTools(Map<String, Object> row, Map<String, String> capabilities) {
        Map<String, String> observed = capabilities == null ? Collections.<String, String>emptyMap() : capabilities;
        Map<String, String> risky = new TreeMap<>();
        observed.forEach((name, capability) -> {
            if (capability != null && !ToolCapabilityClassifier.SAFE.equals(capability) && risky.size() < TOOL_NAMES_LIMIT) risky.put(name, capability);
        });
        row.put("toolsObserved", observed.size());
        row.put("toolsClassified", observed.values().stream().filter(Objects::nonNull).count());
        row.put("tools", capped(observed.keySet(), TOOL_NAMES_LIMIT));
        row.put("riskyTools", risky);
    }

    private static List<String> capped(Collection<String> values, int limit) {
        return values.stream().sorted().limit(limit).collect(Collectors.toList());
    }

    // Calendar dates, so the model never converts epoch seconds.
    private String date(int epochSeconds) {
        return epochSeconds > 0 ? Instant.ofEpochSecond(epochSeconds).atZone(zone).toLocalDate().toString() : null;
    }
}
