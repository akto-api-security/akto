package com.akto.service.atlas;

import com.akto.dao.ApiInfoDao;
import com.akto.dao.context.Context;
import com.akto.dto.ApiInfo;
import com.akto.gpt.handlers.gpt_prompts.ToolCapabilityClassifier;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.posture.ArgusInventorySource;
import com.akto.utils.TtlCache;
import com.akto.utils.crons.ToolClassificationCron;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Tools each Atlas agent and MCP server called (Argus inventory's naming rule), with their classifier capability.
 * Read from the same few collections per tool as the flyout (AtlasToolRow.capabilityCollectionIds), so the read is bounded; cached per tool.
 */
public class AtlasChatTools {

    private static final LoggerMaker loggerMaker = new LoggerMaker(AtlasChatTools.class, LogDb.DASHBOARD);

    private static final long CACHE_TTL_MS = 60_000;
    private static final int CACHE_MAX_ENTRIES = 20_000;
    private static final int MAX_TOOL_ROWS = 50_000;
    // An agent's collections also carry its MCP servers' traffic; only these URLs are its own tools.
    private static final String BUILTIN_TOOL_PREFIX = "/tool/";
    private static final String AGENT_KEY_PREFIX = AtlasAssetStatusService.toolKey(AtlasAssetStatusService.ROW_TYPE_AGENT, "");
    private static final TtlCache<String, Map<String, String>> CACHE = new TtlCache<>(CACHE_TTL_MS, CACHE_MAX_ENTRIES);
    private static final TtlCache<String, Map<String, String>> RISKY_CACHE = new TtlCache<>(CACHE_TTL_MS, CACHE_MAX_ENTRIES);
    // $exists lets the planner use the partial capability index.
    private static final Bson RISKY = Filters.and(Filters.exists(ApiInfo.TOOL_INFO_CAPABILITY, true),
            Filters.nin(ApiInfo.TOOL_INFO_CAPABILITY, Arrays.<String>asList(null, ToolCapabilityClassifier.SAFE)));

    /** Tool key -> tool name -> capability, null until classified; tools with none observed are left out. */
    public static Map<String, Map<String, String>> load(Collection<AtlasTool> tools) {
        return cachedRead(tools, CACHE, null);
    }

    /** Tool key -> its tools rated beyond SAFE; reads classified rows only, so it stays small across every tool. */
    public static Map<String, Map<String, String>> risky(Collection<AtlasTool> tools) {
        return cachedRead(tools, RISKY_CACHE, RISKY);
    }

    private static Map<String, Map<String, String>> cachedRead(Collection<AtlasTool> tools, TtlCache<String, Map<String, String>> cache, Bson extraFilter) {
        String account = Context.accountId.get() + "|";
        Map<String, Map<String, String>> out = new HashMap<>();
        Map<String, Set<Integer>> missing = new HashMap<>();
        for (AtlasTool tool : tools) {
            List<Integer> collectionIds = tool.getRow().getCapabilityCollectionIds();
            if (collectionIds.isEmpty()) continue;
            Map<String, String> cached = cache.get(account + tool.key());
            if (cached == null) missing.put(tool.key(), new HashSet<>(collectionIds));
            else if (!cached.isEmpty()) out.put(tool.key(), cached);
        }
        if (missing.isEmpty()) return out;
        Set<Integer> collectionIds = new HashSet<>();
        missing.values().forEach(collectionIds::addAll);
        List<ApiInfo> rows = read(collectionIds, extraFilter);
        // A capped read may miss tools, so it is used but never cached as complete.
        boolean complete = rows.size() < MAX_TOOL_ROWS;
        if (!complete) loggerMaker.errorAndAddToDb("Atlas chat: tool read hit " + MAX_TOOL_ROWS + " rows for " + collectionIds.size() + " collections");
        Map<String, Map<String, String>> read = byKey(missing, byCollection(rows));
        for (String key : missing.keySet()) {
            Map<String, String> found = read.getOrDefault(key, Collections.emptyMap());
            // Cached even when empty, so a tool with none observed is not read again.
            if (complete) cache.put(account + key, found);
            if (!found.isEmpty()) out.put(key, found);
        }
        return out;
    }

    private static List<ApiInfo> read(Set<Integer> collectionIds, Bson extraFilter) {
        Bson toolFilter = Filters.and(Filters.in(ApiInfo.ID_API_COLLECTION_ID, collectionIds), Filters.regex(ApiInfo.ID_URL, ToolClassificationCron.TOOL_URL));
        Bson filter = extraFilter == null ? toolFilter : Filters.and(toolFilter, extraFilter);
        return ApiInfoDao.instance.findAll(filter, 0, MAX_TOOL_ROWS, null, Projections.include(ApiInfo.TOOL_INFO));
    }

    private static Map<Integer, List<ApiInfo>> byCollection(List<ApiInfo> rows) {
        Map<Integer, List<ApiInfo>> toolsOf = new HashMap<>();
        for (ApiInfo tool : rows) toolsOf.computeIfAbsent(tool.getId().getApiCollectionId(), id -> new ArrayList<>()).add(tool);
        return toolsOf;
    }

    static Map<String, Map<String, String>> byKey(Map<String, Set<Integer>> collectionsByKey, Map<Integer, List<ApiInfo>> toolsByCollection) {
        Map<String, Map<String, String>> out = new HashMap<>();
        for (Map.Entry<String, Set<Integer>> e : collectionsByKey.entrySet()) {
            boolean agent = e.getKey().startsWith(AGENT_KEY_PREFIX);
            Map<String, String> byName = new TreeMap<>();
            for (Integer id : e.getValue()) {
                for (ApiInfo tool : toolsByCollection.getOrDefault(id, Collections.emptyList())) {
                    if (agent != tool.getId().getUrl().startsWith(BUILTIN_TOOL_PREFIX)) continue;
                    String name = ArgusInventorySource.toolName(tool);
                    if (name != null) byName.put(name, riskier(byName.get(name), capabilityOf(tool)));
                }
            }
            if (!byName.isEmpty()) out.put(e.getKey(), byName);
        }
        return out;
    }

    private static String capabilityOf(ApiInfo tool) {
        return tool.getToolInfo() == null ? null : tool.getToolInfo().getCapability();
    }

    // Across collections a non-SAFE rating wins over SAFE or unclassified; the first one seen is kept.
    private static String riskier(String current, String next) {
        if (next == null) return current;
        return current == null || ToolCapabilityClassifier.SAFE.equals(current) ? next : current;
    }
}
