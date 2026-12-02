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
import java.util.function.Function;
import java.util.stream.Collectors;

/** Ask Atlas's context, built from the page's own sections so answers keep its numbers. Capped lists carry their totals. */
public class AtlasChatContext {

    private static final int LIST_LIMIT = 25;
    private static final int MCP_LIMIT = 80;
    private static final int TOOL_NAMES_LIMIT = 100;
    private static final int ALTERNATIVES_LIMIT = 5;
    private static final int SERVER_TOOL_NAMES_LIMIT = 20;

    private final AtlasDiscoveryService page;
    private final ZoneId zone;
    // Tool key -> tool name -> capability (null until classified); AtlasChatTools in production.
    private final Function<Collection<AtlasTool>, Map<String, Map<String, String>>> toolsOf;
    // Tool key -> only its tools rated beyond SAFE.
    private final Function<Collection<AtlasTool>, Map<String, Map<String, String>>> riskyToolsOf;

    public AtlasChatContext(AtlasDiscoveryService page, ZoneId zone,
                            Function<Collection<AtlasTool>, Map<String, Map<String, String>>> toolsOf,
                            Function<Collection<AtlasTool>, Map<String, Map<String, String>>> riskyToolsOf) {
        this.page = page;
        this.zone = zone;
        this.toolsOf = toolsOf;
        this.riskyToolsOf = riskyToolsOf;
    }

    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> unavailable = new ArrayList<>();
        out.put("today", date(page.getNow()));
        // Filled by the sections below; first so a length cap never cuts it off.
        out.put("unavailableSources", unavailable);
        page.section(out, unavailable, "tiles", page::tiles);
        out.put("toolsTotal", page.getTools().stream().filter(t -> AtlasCategory.ORDER.contains(t.getCategory())).count());
        page.section(out, unavailable, "needsDecision", () -> page.pageDecisions(0, AtlasDiscoveryService.DETAIL_LIST_LIMIT, false));
        page.section(out, unavailable, "personalAccounts", this::personalAccounts);
        page.section(out, unavailable, "newThisWeek", this::newThisWeek);
        page.section(out, unavailable, "mcpServers", this::mcpServers);
        return out;
    }

    /** Null when the key is unknown. */
    public Map<String, Object> tool(String key) {
        Map<String, Object> out = page.detail(key);
        if (out == null) return null;
        AtlasTool tool = page.find(key);
        List<String> unavailable = new ArrayList<>();
        // Internal ids, not facts about the tool.
        out.remove("capabilityCollectionIds");
        out.remove(AtlasDiscoveryService.WINNING_COLLECTION_ID);
        out.remove("riskScoreFactors");
        out.put("today", date(page.getNow()));
        out.put("unavailableSources", unavailable);
        out.put("firstSeen", date(tool.getRow().getFirstSeen()));
        out.put("lastSeen", date(tool.getRow().getLastSeen()));
        for (Object user : (List<?>) out.get("users")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) user;
            typed.put("lastUsed", date((Integer) typed.get("lastUsed")));
        }
        page.section(out, unavailable, "tools", () -> {
            Map<String, String> observed = toolsOf.apply(Collections.singletonList(tool)).get(key);
            return toolsSummary(observed, riskyOf(observed), TOOL_NAMES_LIMIT);
        });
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

    // Risky tools are read for every server (classified rows only); names only for the servers listed, so neither read grows with the fleet.
    private Map<String, Object> mcpServers() {
        List<AtlasTool> servers = page.getTools().stream().filter(t -> AtlasCategory.MCP.equals(t.getCategory())).collect(Collectors.toList());
        Map<String, Map<String, String>> risky = riskyToolsOf.apply(servers);
        List<AtlasTool> listed = servers.stream()
                .sorted(Comparator.comparing((AtlasTool t) -> !risky.containsKey(t.key()))
                        .thenComparing(Comparator.comparingInt(AtlasTool::devices).reversed())
                        .thenComparing(AtlasTool::key))
                .limit(MCP_LIMIT)
                .collect(Collectors.toList());
        Map<String, Map<String, String>> observed = toolsOf.apply(listed);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AtlasTool server : listed) {
            Map<String, Object> row = brief(server);
            row.put("local", server.getRow().isLocalMcp());
            row.put("malicious", server.getRow().isMalicious());
            row.put("tools", toolsSummary(observed.get(server.key()), risky.getOrDefault(server.key(), Collections.emptyMap()), SERVER_TOOL_NAMES_LIMIT));
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", servers.size());
        out.put("withRiskyTools", risky.size());
        out.put("listed", rows.size());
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

    // observed: every tool name seen (null rating = unclassified); risky: those rated beyond SAFE. Both lists may be capped; the counts are not.
    private static Map<String, Object> toolsSummary(Map<String, String> observed, Map<String, String> risky, int namesLimit) {
        Map<String, String> seen = observed == null ? Collections.<String, String>emptyMap() : observed;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("observed", seen.size());
        out.put("classified", seen.values().stream().filter(Objects::nonNull).count());
        out.put("names", capped(seen.keySet(), namesLimit));
        out.put("riskyCount", risky.size());
        out.put("risky", risky.entrySet().stream().limit(TOOL_NAMES_LIMIT)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, TreeMap::new)));
        return out;
    }

    private static Map<String, String> riskyOf(Map<String, String> observed) {
        Map<String, String> risky = new TreeMap<>();
        if (observed == null) return risky;
        observed.forEach((name, capability) -> {
            if (capability != null && !ToolCapabilityClassifier.SAFE.equals(capability)) risky.put(name, capability);
        });
        return risky;
    }

    private static List<String> capped(Collection<String> values, int limit) {
        return values.stream().sorted().limit(limit).collect(Collectors.toList());
    }

    // Calendar dates, so the model never converts epoch seconds.
    private String date(int epochSeconds) {
        return epochSeconds > 0 ? Instant.ofEpochSecond(epochSeconds).atZone(zone).toLocalDate().toString() : null;
    }
}
