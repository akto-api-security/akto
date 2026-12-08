package com.akto.usage;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.bson.Document;
import org.bson.conversions.Bson;

import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiInfo;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.traffic.CollectionTags;
import com.akto.util.Constants;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.CountOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;

/**
 * Counts per agent source for the usage cron: endpoint shield and browser extension installs (devices), Claude
 * Compliance and Claude inference hook users. Every query is anchored on an index (module_info
 * {moduleType, lastHeartbeatReceived}, api_collections {tagsList.keyName, tagsList.value}, api_info
 * {_id.apiCollectionId, lastSeen}). module_info is aggregated in Mongo, so only per browser / OS counts come back;
 * hook collections are streamed and checked against api_info in batches.
 */
public final class AgentSourceCounter {

    private AgentSourceCounter() {}

    public static final String UNKNOWN = "unknown";
    public static final String OS_MAC = "macos";
    public static final String OS_WINDOWS = "windows";
    public static final String OS_LINUX = "linux";

    static final String INFERENCE_HOOKS_TAG = "inference-hooks";
    // inference-hooks tag value of Claude's hook collections (the webhook's provider path segment, lowercased).
    static final String CLAUDE_HOOK_PROVIDER = "claude";
    static final String USERNAME_TAG = "username";
    static final String LITELLM_SOURCE = "litellm";
    // Size of each $in batch against api_info.
    static final int ID_BATCH_SIZE = 1000;

    private static final long QUERY_TIMEOUT_SECONDS = 60;
    private static final String COUNT = "count";
    private static final String PLATFORM = "platform";
    private static final String OS = "os";
    private static final List<String> NO_OWNER_USERNAMES = Arrays.asList("-", "not-available");

    public static final class SourceCount {
        private final int total;
        private final Map<String, Integer> breakdown;

        SourceCount(int total, Map<String, Integer> breakdown) {
            this.total = total;
            this.breakdown = breakdown;
        }

        public int getTotal() {
            return total;
        }

        public Map<String, Integer> getBreakdown() {
            return breakdown;
        }
    }

    /**
     * One browser extension install per module_info row (its id is per install), so the same person on Chrome and Edge
     * counts twice. Split by browser, lowercased; an undetected browser reports "Unknown" and lands in "unknown".
     */
    public static SourceCount countBrowserExtensions(int since) {
        List<Bson> pipeline = Arrays.asList(
            Aggregates.match(Filters.and(ModuleInfoDao.endpointShieldHeartbeatSince(since), ModuleInfoDao.browserExtensionFilter())),
            Aggregates.group(new Document("$toLower", new Document("$ifNull", Arrays.asList("$" + ModuleInfoDao.AD_BROWSER_NAME, UNKNOWN))),
                Accumulators.sum(COUNT, 1))
        );
        Map<String, Integer> byBrowser = new LinkedHashMap<>();
        int total = 0;
        for (Document row : aggregateModules(pipeline)) {
            Object browser = row.get(ModuleInfoDao.ID);
            String key = browser instanceof String && !((String) browser).trim().isEmpty() ? ((String) browser).trim() : UNKNOWN;
            int count = row.getInteger(COUNT, 0);
            byBrowser.merge(key, count, Integer::sum);
            total += count;
        }
        return new SourceCount(total, byBrowser);
    }

    /**
     * Installed desktop agents: not a browser extension, Claude Compliance user or LiteLLM device. One device per
     * {name, os}, the grouping the Devices page uses, so a reinstall on the same host counts once. Split by OS.
     */
    public static SourceCount countEndpointShields(int since) {
        Bson filter = Filters.and(
            ModuleInfoDao.endpointShieldHeartbeatSince(since),
            Filters.nor(ModuleInfoDao.browserExtensionFilter()),
            Filters.ne(ModuleInfoDao.AD_PROVIDER, ModuleInfo.CLAUDE_COMPLIANCE_PROVIDER),
            Filters.ne(ModuleInfoDao.AD_SOURCE, LITELLM_SOURCE)
        );
        List<Bson> pipeline = Arrays.asList(
            Aggregates.match(filter),
            Aggregates.group(new Document(ModuleInfo.NAME, "$" + ModuleInfo.NAME).append(OS, "$" + ModuleInfoDao.AD_OS),
                Accumulators.first(PLATFORM, "$" + ModuleInfoDao.AD_PLATFORM)),
            Aggregates.group(new Document(OS, "$" + ModuleInfoDao.ID + "." + OS).append(PLATFORM, "$" + PLATFORM),
                Accumulators.sum(COUNT, 1))
        );
        Map<String, Integer> byOs = new LinkedHashMap<>();
        int total = 0;
        for (Document row : aggregateModules(pipeline)) {
            Document key = row.get(ModuleInfoDao.ID, Document.class);
            String os = normalizeOs(stringOrNull(key.get(OS)), stringOrNull(key.get(PLATFORM)));
            int count = row.getInteger(COUNT, 0);
            byOs.merge(os, count, Integer::sum);
            total += count;
        }
        return new SourceCount(total, byOs);
    }

    /** One row per Anthropic user the Compliance connector covers (its id is the Anthropic user id). */
    public static SourceCount countComplianceUsers(int since) {
        Bson filter = Filters.and(
            ModuleInfoDao.endpointShieldHeartbeatSince(since),
            Filters.nor(ModuleInfoDao.browserExtensionFilter()),
            Filters.eq(ModuleInfoDao.AD_PROVIDER, ModuleInfo.CLAUDE_COMPLIANCE_PROVIDER)
        );
        long total = ModuleInfoDao.instance.getMCollection().countDocuments(filter,
            new CountOptions().maxTime(QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        return new SourceCount((int) total, Collections.emptyMap());
    }

    /**
     * Claude inference hook users. Hooks never heartbeat and the webhook carries no device, only the user: each user is
     * the first host label ("inference-hook-<identity>") of its source=ENDPOINT collections tagged inference-hooks=claude
     * and username, with traffic (api_info lastSeen) at or after since. The same user across apps, MCP servers and
     * machines counts once. Other hook providers are not counted here.
     */
    public static SourceCount countClaudeInferenceHookUsers(int since) {
        Bson filter = Filters.and(
            Filters.elemMatch(ApiCollection.TAGS_STRING, Filters.and(
                Filters.eq(CollectionTags.KEY_NAME, INFERENCE_HOOKS_TAG),
                Filters.eq(CollectionTags.VALUE, CLAUDE_HOOK_PROVIDER))),
            Filters.elemMatch(ApiCollection.TAGS_STRING, Filters.and(
                Filters.eq(CollectionTags.KEY_NAME, Constants.AKTO_ENDPOINT_SOURCE_TAG),
                Filters.eq(CollectionTags.VALUE, Constants.AKTO_ENDPOINT_SOURCE_VALUE))),
            Filters.elemMatch(ApiCollection.TAGS_STRING, Filters.eq(CollectionTags.KEY_NAME, USERNAME_TAG)),
            Filters.ne(ApiCollection._DEACTIVATED, true)
        );
        Map<Integer, String> identityById = new HashMap<>();
        try (MongoCursor<ApiCollection> cursor = ApiCollectionsDao.instance.getMCollection().find(filter)
                .projection(Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING))
                .batchSize(ID_BATCH_SIZE)
                .maxTime(QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .cursor()) {
            while (cursor.hasNext()) {
                ApiCollection c = cursor.next();
                String identity = identityOf(c.getHostName());
                if (identity != null && isRealUsername(firstTagValue(c, USERNAME_TAG))) identityById.put(c.getId(), identity);
            }
        }

        Set<String> identities = new HashSet<>();
        for (Integer id : collectionsWithTrafficSince(new ArrayList<>(identityById.keySet()), since)) {
            identities.add(identityById.get(id));
        }
        return new SourceCount(identities.size(), Collections.emptyMap());
    }

    // Same buckets as the Devices page's OS split.
    static String normalizeOs(String os, String platform) {
        String value = (os != null ? os : platform != null ? platform : "").toLowerCase(Locale.ROOT);
        if (value.startsWith("mac") || value.contains("darwin")) return OS_MAC;
        if (value.startsWith("win")) return OS_WINDOWS;
        if (value.contains("linux") || value.contains("x11") || value.contains("ubuntu")) return OS_LINUX;
        return UNKNOWN;
    }

    // Collections with any endpoint seen at or after since, in batches so each $in stays small.
    private static Set<Integer> collectionsWithTrafficSince(List<Integer> collectionIds, int since) {
        Set<Integer> active = new HashSet<>();
        for (int i = 0; i < collectionIds.size(); i += ID_BATCH_SIZE) {
            List<Integer> batch = collectionIds.subList(i, Math.min(i + ID_BATCH_SIZE, collectionIds.size()));
            Bson filter = Filters.and(Filters.in(ApiInfo.ID_API_COLLECTION_ID, batch), Filters.gte(ApiInfo.LAST_SEEN, since));
            try (MongoCursor<Integer> cursor = ApiInfoDao.instance.getMCollection()
                    .distinct(ApiInfo.ID_API_COLLECTION_ID, filter, Integer.class)
                    .maxTime(QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .cursor()) {
                while (cursor.hasNext()) active.add(cursor.next());
            }
        }
        return active;
    }

    private static List<Document> aggregateModules(List<Bson> pipeline) {
        List<Document> rows = new ArrayList<>();
        try (MongoCursor<Document> cursor = ModuleInfoDao.instance.getMCollection()
                .aggregate(pipeline, Document.class)
                .allowDiskUse(true)
                .maxTime(QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .cursor()) {
            while (cursor.hasNext()) rows.add(cursor.next());
        }
        return rows;
    }

    // First host label, lowercased: the identity an inference hook collection belongs to.
    // Inline: this branch has no AgenticObserveUtil.extractEndpointId, which master uses.
    private static String identityOf(String hostName) {
        if (hostName == null || hostName.trim().isEmpty()) return null;
        int dot = hostName.indexOf('.');
        String label = (dot >= 0 ? hostName.substring(0, dot) : hostName).trim();
        return label.isEmpty() ? null : label.toLowerCase(Locale.ROOT);
    }

    private static String firstTagValue(ApiCollection c, String key) {
        if (c.getTagsList() == null) return null;
        for (CollectionTags tag : c.getTagsList()) {
            if (tag != null && key.equals(tag.getKeyName())) return tag.getValue();
        }
        return null;
    }

    // Same rule as the Devices page: blank, "-" and "not-available" name no one.
    private static boolean isRealUsername(String username) {
        if (username == null || username.trim().isEmpty()) return false;
        String value = username.trim();
        for (String placeholder : NO_OWNER_USERNAMES) {
            if (placeholder.equalsIgnoreCase(value)) return false;
        }
        return true;
    }

    private static String stringOrNull(Object value) {
        return value instanceof String ? (String) value : null;
    }
}
