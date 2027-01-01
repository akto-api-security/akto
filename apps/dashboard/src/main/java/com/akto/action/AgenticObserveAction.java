package com.akto.action;

import static com.akto.agentic.AgenticAssetGrouping.DOT_SPLIT;
import static com.akto.agentic.AgenticAssetGrouping.classifyAllGroups;
import static com.akto.agentic.AgenticAssetGrouping.extractServiceNameForGrouping;
import static com.akto.agentic.AgenticAssetGrouping.isConnectorIngested;


import com.akto.service.agentic.ComponentContentService;
import com.akto.utils.ArgusCollectionScope;
import com.akto.utils.RiskScoreExplainer;
import com.akto.action.threat_detection.AbstractThreatDetectionAction;
import com.akto.action.threat_detection.DashboardMaliciousEvent;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.RuleCollections;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.McpAuditInfoDao;
import com.akto.dao.SingleTypeInfoDao;
import com.akto.dao.context.Context;
import com.akto.action.monitoring.EndpointShieldAgentAction;
import com.akto.dao.AgentUsersDao;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.service.atlas.AtlasAssetStatusService;
import com.akto.service.atlas.AtlasCategory;
import com.akto.service.atlas.AtlasPeopleService;
import com.akto.service.atlas.AtlasToolRow;
import com.akto.service.insights.HostCollectionResolver;
import com.akto.service.insights.InsightUtil;
import com.akto.dto.ApiCollection;
import com.akto.dto.agentic_sessions.UserAnalysisData;
import com.akto.dto.ApiInfo;
import com.akto.dto.ComponentRiskAnalysis;
import com.akto.dto.DeviceTag;
import com.akto.dto.McpAuditInfo;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.test_editor.Info;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.mcp.McpRequestResponseUtils;
import com.akto.usage.UsageMetricCalculator;
import com.akto.agentic.AgenticAssetGrouping;
import com.akto.agentic.GroupSummary;
import com.akto.util.AgenticObserveUtil;
import com.akto.util.Constants;
import com.akto.util.McpClientRegistry;
import com.akto.util.enums.GlobalEnums;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;

import java.time.Instant;
import java.time.YearMonth;
import java.io.IOException;
import java.time.ZoneId;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

/**
 * Violations for agentic observe flyouts and assets table.
 * Also: server-side pagination for the Agentic Assets "New Layout" table (see
 * fetchAgenticAssetsSummary/fetchAgenticAssetsStats) — see this action's per-method docs and
 * atlas-scale-test/DASHBOARD_OPTIMIZATION.md's "paginated server-side aggregation rebuild" entry for
 * why this exists (computing all ~795 grouped rows client-side on every load was the root latency
 * cause at real account scale).
 */
public class AgenticObserveAction extends AbstractThreatDetectionAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(AgenticObserveAction.class, LogDb.DASHBOARD);
    private static final ExecutorService VIOLATION_TREND_EXECUTOR = Executors.newFixedThreadPool(6);
    private static final int MAX_THREAT_FETCH_LIMIT = 100_000;
    // Matches com.akto.action.observe.Utils.DELTA_PERIOD_VALUE — duplicated locally rather than
    // importing a same-named-but-different-package "Utils" class for one constant.
    private static final int DELTA_PERIOD_VALUE = 60 * 24 * 60 * 60;

    @Getter
    private BasicDBObject response = new BasicDBObject();

    @Setter
    private String deviceId;

    @Setter
    private String assetId;

    @Setter
    private List<Integer> apiCollectionIds;

    @Setter
    private int startTimestamp;

    @Setter
    private int endTimestamp;

    // Optional first-seen window of the inventory rows: [firstSeenStart, firstSeenEnd), 0 = no bound. The Atlas Overview's new-tools chart links here.
    @Setter
    private int firstSeenStart;

    @Setter
    private int firstSeenEnd;

    // ---- Server-side pagination for fetchAgenticAssetsSummary ----
    @Setter private int skip;
    @Setter private int limit;
    @Setter private String sortKey;
    @Setter private int sortOrder; // 1 asc, -1 desc (Mongo convention, matches NhiGovernanceViolationsAction)
    @Setter private String queryValue; // free-text search — asset/group name (summary), or username/deviceId (fetchAgenticAssetDevicesPage)
    @Setter private Map<String, Integer> trafficMap;
    @Setter private Map<String, Double> riskScoreMap;
    @Setter private Map<String, List<String>> filters; // AG Grid column filters, keyed by field name (e.g. "tags", "groupName")
    // fetchAgenticAssetsSummary from the AI inventory (new layout): adds tool search and per-row tools,
    // approval status, employees and category. The legacy Endpoints page leaves it off.
    @Setter private boolean aiInventory;

    // ---- Server-side pagination for fetchUsersAndDevicesSummary ----
    @Setter private String groupBy; // "user" | "device"
    @Setter private Map<String, List<String>> sensitiveMap; // collection id (string) -> sensitive types
    @Setter private Map<String, String> usernameMap; // Endpoint Shield username resolution map
    // username -> that user's generic device tags (AgenticUsers.deviceTags, each {key, value, source}).
    // Device rows inherit their resolved owner's tags (see classifyHostGroupedRows).
    @Setter private Map<String, List<Map<String, String>>> tagsByUsername;

    // ---- Server-side pagination for fetchDeviceEndpointsSummary ----
    @Setter private String parentDeviceId; // blank => paginated top-level device rows; set => that device's (device,service) children
    @Setter private Map<String, Map<String, String>> deviceMetadataMap; // deviceId -> {username, os}
    @Setter private Map<String, Map<String, Integer>> violationsByCollectionId; // collection id (string) -> {critical, high, medium, low}
    // skill name -> {critical, high, medium, low} — skill invocations aren't attributable by
    // collection (a skill's declaring collection is shared with the agent/device that invoked it,
    // so collection-based attribution can't give a skill its own count), so skill rows use this
    // instead of violationsByCollectionId. See ThreatActorService.fetchSkillSeverityCounts.
    @Setter private Map<String, Map<String, Integer>> skillViolationsByName;
    @Setter private Map<String, Integer> userAnalysisFlatMap; // "serviceId|deviceId" -> total AI-interaction tokens (see constants.js's buildUserAnalysisFlatMap)

    // ---- Server-side pagination for fetchAgenticComponentsPage ----
    @Setter private List<String> mcpServerNames; // asset.mcpServers, already known/cheap client-side — passed through rather than re-derived
    @Setter private Map<String, List<Integer>> mcpServerCollectionIds; // asset.mcpServerCollectionIds — needed on each MCP-server row so AgentMcpToolsView's drill-down keeps working
    @Setter private List<String> pluginNames; // asset.pluginNames — same shape/reasoning as mcpServerNames above

    /**
     * ATLAS skill enrichment in a SINGLE query. Skill (/skills/&lt;name&gt;) and agent-config (/config/)
     * endpoints only ever exist on agentic collections, so one regex scan of api_info returns everything
     * the Agentic-assets / Users-and-devices pages need — replacing the old per-collection N+1 that fired
     * one fetchApiInfosForCollection call for each of the account's ~26k collections.
     */
    // Per-account cache of fetchAgenticSkillData's own computation — the frontend fetches this once
    // (its own 2-min PersistStore cache: skillRiskScoreCache) but then has to re-POST the resulting
    // maliciousSkillKeys back into fetchAgenticAssetsSummary on every single paginated request just
    // so that endpoint can check Set membership — measured at 14,218 entries (~500KB+) for Atlas
    // Scale Test, the single largest contributor to that endpoint's ~650KB request payload. Since
    // fetchAgenticSkillData lives on this same class, fetchAgenticAssetsSummary can just read this
    // cache directly instead of requiring the client to round-trip the whole set back to us. Same
    // TTL/eviction shape as getOrBuildClassification (see its own doc for the rationale).
    private static final Map<String, SkillDataCacheEntry> skillDataCache = new ConcurrentHashMap<>();

    private static final class SkillDataCacheEntry {
        // skillName -> max riskScore (number) for the ApiInfo that last wrote the score
        final BasicDBObject skillScoreMap;
        // skillName -> riskScoreFactors list for that same ApiInfo (kept separate so skillScoreMap stays numeric)
        final BasicDBObject skillRiskScoreFactors;
        final Set<String> maliciousSkills;
        final Set<String> maliciousSkillKeys;
        final Set<String> misconfiguredSkills;
        final Set<Integer> misconfiguredCollectionIds;
        // Same "<collectionId>|<skillNameLowercase>" keys as maliciousSkillKeys -> that copy's skill-tags
        final Map<String, Set<String>> skillTagsByKey;
        final long builtAt;
        SkillDataCacheEntry(BasicDBObject skillScoreMap, BasicDBObject skillRiskScoreFactors,
                Set<String> maliciousSkills, Set<String> maliciousSkillKeys,
                Set<String> misconfiguredSkills, Set<Integer> misconfiguredCollectionIds,
                Map<String, Set<String>> skillTagsByKey, long builtAt) {
            this.skillScoreMap = skillScoreMap;
            this.skillRiskScoreFactors = skillRiskScoreFactors;
            this.maliciousSkills = maliciousSkills;
            this.maliciousSkillKeys = maliciousSkillKeys;
            this.misconfiguredSkills = misconfiguredSkills;
            this.misconfiguredCollectionIds = misconfiguredCollectionIds;
            this.skillTagsByKey = skillTagsByKey;
            this.builtAt = builtAt;
        }
    }

    private SkillDataCacheEntry getOrBuildSkillData() {
        // Users limited to specific collections get their own entry, so their view never mixes with another user's
        String cacheKey = ArgusCollectionScope.isLimited(getSUser())
            ? scopedCacheKey() : accountCacheKey();
        long now = System.currentTimeMillis();
        SkillDataCacheEntry existing = skillDataCache.get(cacheKey);
        if (existing != null && (now - existing.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
            return existing;
        }
        if (skillDataCache.size() > CLASSIFICATION_CACHE_SWEEP_THRESHOLD) {
            skillDataCache.entrySet().removeIf(e -> (now - e.getValue().builtAt) > CLASSIFICATION_CACHE_TTL_MS * 10);
        }
        return skillDataCache.compute(cacheKey, (id, cached) -> {
            if (cached != null && (System.currentTimeMillis() - cached.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
                return cached;
            }
            long tStart = System.currentTimeMillis();
            Set<Integer> deactivated = UsageMetricCalculator.getDeactivated();
            List<ApiInfo> apiInfos = ApiInfoDao.dashboardReads.findAll(
                    Filters.and(
                            Filters.or(
                                    Filters.regex(ApiInfo.ID_URL, "skills/"),
                                    Filters.regex(ApiInfo.ID_URL, "/config/")
                            ),
                            Filters.nin(ApiInfo.ID_API_COLLECTION_ID, deactivated)
                    ),
                    // only the fields the loop below reads, full api_info docs are large
                    Projections.include(Constants.ID, ApiInfo.RISK_SCORE, ApiInfo.RISK_SCORE_FACTORS,
                            ApiInfo.RISK_SCORE_FACTORS_SCORE, ApiInfo.TAGS_STRING));

            BasicDBObject skillScoreMap = new BasicDBObject();
            BasicDBObject skillRiskScoreFactors = new BasicDBObject();
            Set<String> maliciousSkills = new HashSet<>();
            // Collection-scoped "<collectionId>|<skillNameLowercase>" keys — matches constants.js's
            // skillCollectionKey exactly — so a same-named skill on a different user/collection
            // doesn't inherit the malicious flag (the account-wide maliciousSkills set is name-only).
            Set<String> maliciousSkillKeys = new HashSet<>();
            Set<String> misconfiguredSkills = new HashSet<>();
            Set<Integer> misconfiguredCollectionIds = new HashSet<>();
            Map<String, Set<String>> skillTagsByKey = new HashMap<>();

            for (ApiInfo info : apiInfos) {
                if (info == null || info.getId() == null) continue;
                String url = info.getId().getUrl();
                if (url == null) url = "";
                boolean malicious = hasTrueTag(info.getTagsList(), "malicious-skill-tag");
                boolean misconfigured = hasTrueTag(info.getTagsList(), "misconfigured-config");

                int idx = url.indexOf("skills/");
                if (idx >= 0) {
                    String skillName = url.substring(idx + "skills/".length());
                    if (!skillName.isEmpty()) {
                        // Last ApiInfo for this skill name wins — score and factors stay in sync.
                        skillScoreMap.put(skillName, info.getRiskScore());
                        List<BasicDBObject> factors = RiskScoreExplainer.factorsIfMatches(info, info.getRiskScore());
                        if (!factors.isEmpty()) {
                            skillRiskScoreFactors.put(skillName, factors);
                        } else {
                            skillRiskScoreFactors.remove(skillName);
                        }
                        if (malicious) {
                            maliciousSkills.add(skillName);
                            maliciousSkillKeys.add(info.getId().getApiCollectionId() + "|" + skillName.toLowerCase(Locale.ROOT));
                        }
                        if (misconfigured) misconfiguredSkills.add(skillName);
                        Set<String> skillTags = skillTagValues(info.getTagsList());
                        if (!skillTags.isEmpty()) {
                            skillTagsByKey.put(info.getId().getApiCollectionId() + "|" + skillName.toLowerCase(Locale.ROOT), skillTags);
                        }
                    }
                }
                if (url.contains("/config/") && misconfigured) {
                    misconfiguredCollectionIds.add(info.getId().getApiCollectionId());
                }
            }
            loggerMaker.warnAndAddToDb("[agenticSkillDataCache] rebuilt: " + (System.currentTimeMillis() - tStart)
                    + "ms, apiInfos=" + apiInfos.size() + ", maliciousSkillKeys=" + maliciousSkillKeys.size());
            return new SkillDataCacheEntry(skillScoreMap, skillRiskScoreFactors, maliciousSkills,
                    maliciousSkillKeys, misconfiguredSkills, misconfiguredCollectionIds, skillTagsByKey,
                    System.currentTimeMillis());
        });
    }

    public String fetchAgenticSkillData() {
        response = new BasicDBObject();
        SkillDataCacheEntry cached = getOrBuildSkillData();
        response.put("skillScoreMap", cached.skillScoreMap);
        response.put("skillRiskScoreFactors", cached.skillRiskScoreFactors);
        response.put("maliciousSkills", new ArrayList<>(cached.maliciousSkills));
        response.put("maliciousSkillKeys", new ArrayList<>(cached.maliciousSkillKeys));
        response.put("misconfiguredSkills", new ArrayList<>(cached.misconfiguredSkills));
        response.put("misconfiguredCollectionIds", new ArrayList<>(cached.misconfiguredCollectionIds));
        return SUCCESS.toUpperCase();
    }

    private static boolean hasTrueTag(List<CollectionTags> tags, String keyName) {
        if (tags == null) return false;
        for (CollectionTags t : tags) {
            if (t != null && keyName.equals(t.getKeyName()) && "true".equals(t.getValue())) return true;
        }
        return false;
    }

    // A skill's risk tags as the agent page shows them: skill-tags values, minus the "version=" marker
    private static Set<String> skillTagValues(List<CollectionTags> tags) {
        Set<String> out = new TreeSet<>();
        if (tags == null) return out;
        for (CollectionTags t : tags) {
            if (t == null || !"skill-tags".equals(t.getKeyName())) continue;
            String v = t.getValue();
            if (StringUtils.isBlank(v) || v.toLowerCase(Locale.ROOT).startsWith("version=")) continue;
            out.add(v);
        }
        return out;
    }

    public String fetchAgenticViolations() {
        response = new BasicDBObject();
        try {
            if (endTimestamp == 0) {
                endTimestamp = Context.now();
            }
            // startTimestamp <= 0 means "all time" (no lower bound) — do NOT clamp to a default window.
            // fetchAllMaliciousEvents already omits the start bound when startTimestamp <= 0, and the
            // issues filter below applies the lower bound only when startTimestamp > 0.
            boolean hasStartBound = startTimestamp > 0;
            Set<Integer> demoCollections = getDemoCollections();
            Set<Integer> collectionIds = resolveCollectionIdsForViolations();
            List<BasicDBObject> rows = new ArrayList<>();

            List<DashboardMaliciousEvent> threats = super.fetchAllMaliciousEvents(
                    startTimestamp, endTimestamp, MAX_THREAT_FETCH_LIMIT, null);
            int id = 0;
            for (DashboardMaliciousEvent event : threats) {
                if (demoCollections.contains(event.getApiCollectionId())) {
                    continue;
                }
                if (!collectionIds.isEmpty() && !collectionIds.contains(event.getApiCollectionId())) {
                    continue;
                }
                GlobalEnums.Severity sev = AgenticObserveUtil.parseSeverity(event.getSeverity());
                if (sev == null) {
                    sev = GlobalEnums.Severity.MEDIUM;
                }
                BasicDBObject row = new BasicDBObject();
                row.put("id", id++);
                row.put("severity", sev.name().toLowerCase());
                row.put("title", StringUtils.defaultIfBlank(event.getFilterId(), "Policy violation"));
                row.put("description", StringUtils.defaultIfBlank(event.getUrl(), event.getHost()));
                row.put("agent", StringUtils.defaultIfBlank(event.getHost(), "Unknown"));
                row.put("agentType", AgenticObserveUtil.CLIENT_TYPE_MCP_SERVER);
                row.put("apiCollectionId", event.getApiCollectionId());
                row.put("time", event.getTimestamp());
                rows.add(row);
            }

            List<Bson> issuesFilters = new ArrayList<>();
            if (hasStartBound) {
                issuesFilters.add(Filters.gte(TestingRunIssues.CREATION_TIME, startTimestamp));
            }
            issuesFilters.add(Filters.lte(TestingRunIssues.CREATION_TIME, endTimestamp));
            issuesFilters.add(Filters.eq(TestingRunIssues.TEST_RUN_ISSUES_STATUS, GlobalEnums.TestRunIssueStatus.OPEN));
            issuesFilters.add(Filters.nin(TestingRunIssues.ID_API_COLLECTION_ID, demoCollections));
            Bson issuesFilter = Filters.and(issuesFilters);
            if (!collectionIds.isEmpty()) {
                issuesFilter = Filters.and(issuesFilter, Filters.in(TestingRunIssues.ID_API_COLLECTION_ID, collectionIds));
            }
            List<TestingRunIssues> issues = TestingRunIssuesDao.dashboardReads.findAll(issuesFilter);
            Map<String, String> testNames = fetchTestNames(issues);

            for (TestingRunIssues issue : issues) {
                if (issue.getId() == null) {
                    continue;
                }
                GlobalEnums.Severity sev = issue.getSeverity();
                if (sev == null) {
                    sev = GlobalEnums.Severity.MEDIUM;
                }
                String subCategory = issue.getId().getTestSubCategory();
                BasicDBObject row = new BasicDBObject();
                row.put("id", id++);
                row.put("severity", sev.name().toLowerCase());
                row.put("title", testNames.getOrDefault(subCategory, StringUtils.defaultString(subCategory, "Security issue")));
                row.put("description", subCategory);
                row.put("agent", issue.getId().getApiInfoKey() != null ? issue.getId().getApiInfoKey().getUrl() : "Unknown");
                row.put("agentType", AgenticObserveUtil.CLIENT_TYPE_AI_AGENT);
                if (issue.getId().getApiInfoKey() != null) {
                    row.put("apiCollectionId", issue.getId().getApiInfoKey().getApiCollectionId());
                }
                row.put("time", issue.getCreationTime());
                rows.add(row);
            }

            rows.sort((a, b) -> Integer.compare(b.getInt("time", 0), a.getInt("time", 0)));
            response.put("violations", rows);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic violations: " + e.getMessage());
            addActionError("Error fetching agentic violations: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    private Set<Integer> resolveCollectionIdsForViolations() {
        if (apiCollectionIds != null && !apiCollectionIds.isEmpty()) {
            return new HashSet<>(apiCollectionIds);
        }
        if (StringUtils.isNotBlank(assetId)) {
            return Collections.emptySet();
        }
        return resolveCollectionIdsForDevice();
    }

    private Set<Integer> resolveCollectionIdsForDevice() {
        if (StringUtils.isBlank(deviceId)) {
            return Collections.emptySet();
        }
        return com.akto.dao.ApiCollectionsDao.dashboardReads.findAll(
                Filters.regex(com.akto.dto.ApiCollection.HOST_NAME, "^" + Pattern.quote(deviceId) + "\\."),
                Projections.include(Constants.ID)
        ).stream().map(com.akto.dto.ApiCollection::getId).collect(java.util.stream.Collectors.toSet());
    }

    private Map<String, String> fetchTestNames(List<TestingRunIssues> issues) {
        Set<String> ids = new HashSet<>();
        for (TestingRunIssues issue : issues) {
            if (issue.getId() != null && issue.getId().getTestSubCategory() != null
                    && !issue.getId().getTestSubCategory().startsWith("http")) {
                ids.add(issue.getId().getTestSubCategory());
            }
        }
        Map<String, String> names = new java.util.HashMap<>();
        if (ids.isEmpty()) {
            return names;
        }
        List<YamlTemplate> templates = YamlTemplateDao.dashboardReads.findAll(
                Filters.in("_id", ids),
                Projections.include(YamlTemplate.INFO)
        );
        for (YamlTemplate t : templates) {
            if (t != null && t.getInfo() != null) {
                Info info = t.getInfo();
                if (StringUtils.isNotBlank(info.getName())) {
                    names.put(t.getId(), info.getName());
                }
            }
        }
        return names;
    }

    private Set<Integer> getDemoCollections() {
        Set<Integer> demoCollections = new HashSet<>(UsageMetricCalculator.getDeactivated());
        com.akto.dto.ApiCollection juiceshop = com.akto.dao.ApiCollectionsDao.dashboardReads.findByName("juice_shop_demo");
        if (juiceshop != null) {
            demoCollections.add(juiceshop.getId());
        }
        return demoCollections;
    }

    // Same "self collection" preference as GroupSummary's own description field (see its comment
    // there) — duplicated rather than shared because this resolves one specific group's (e.g. one
    // MCP server's) description from an ad-hoc collection map, not GroupSummary's incremental
    // per-collection accumulation across the whole account.
    private static String resolveGroupDescription(List<Integer> collectionIds, Map<Integer, ApiCollection> byId, String groupKey) {
        if (collectionIds == null || collectionIds.isEmpty()) return null;
        String fallback = null;
        for (Integer id : collectionIds) {
            ApiCollection c = byId.get(id);
            if (c == null || StringUtils.isBlank(c.getDescription())) continue;
            String serviceName = extractServiceNameForGrouping(c.getHostName());
            if (serviceName != null && serviceName.equalsIgnoreCase(groupKey)) {
                return c.getDescription();
            }
            if (fallback == null) fallback = c.getDescription();
        }
        return fallback;
    }

    // Java port of transform.js's splitCollectionNameForEndpointSecurity's "sourceId" segment
    // (parts[1]) — used by fetchAgenticAssetEndpointsPage's child rows for MCP Server/LLM assets,
    // whose "source" column shows which agent/client called into them, not their own service name.
    // <endpointId>.<agent>.<name> -> "<agent>.<name>", lowercased: one agentic entity regardless of
    // which device it was seen on (AgenticCountBadges' counts; AgentEndpointTreeTable keys the same way).
    private static String entityKeyWithoutDevice(String hostName) {
        if (StringUtils.isBlank(hostName)) return "";
        int dot = hostName.indexOf('.');
        return (dot >= 0 ? hostName.substring(dot + 1) : hostName).toLowerCase(Locale.ROOT);
    }

    private static String extractSourceIdForGrouping(String hostName) {
        if (StringUtils.isBlank(hostName)) return "";
        String[] parts = DOT_SPLIT.split(hostName);
        return parts.length >= 2 ? parts[1] : "";
    }

    // ApiInfoDao/SingleTypeInfoDao's scoped lookups key by the raw int collection id; every other
    // consumer in this file (trafficMap/riskScoreMap/sensitiveMap, whether client-posted or
    // computed here) expects String keys, matching how these maps travel over JSON.
    private static <V> Map<String, V> toStringKeyedMap(Map<Integer, V> intKeyed) {
        Map<String, V> result = new HashMap<>();
        if (intKeyed == null) return result;
        for (Map.Entry<Integer, V> e : intKeyed.entrySet()) {
            result.put(String.valueOf(e.getKey()), e.getValue());
        }
        return result;
    }

    // Java port of mcpClientHelper.js's hasPersonalAccountTag/hasLocalMcpServerTag/
    // hasMisconfiguredConfigTag — extracted (unlike GroupSummary.accumulateCheap's own inline copy
    // of this same logic) because fetchAgenticAssetEndpointsPage needs it per-child, not just once
    // per group. {personal, localMcp, misconfigured, owner}.
    private static boolean[] computeAgenticTagFlags(List<CollectionTags> envType) {
        boolean personal = false, localMcp = false, misconfigured = false, owner = false;
        if (envType != null) {
            for (CollectionTags tag : envType) {
                if (tag == null) continue;
                String key = tag.getKeyName();
                String value = tag.getValue();
                if (("browser-llm-account-type".equals(key) || "login-user-email-type".equals(key)) && "personal".equals(value)) {
                    personal = true;
                }
                if ("local-mcp-server".equals(key)) localMcp = true;
                if ("misconfigured-config".equals(key) && "true".equals(value)) misconfigured = true;
                if (Constants.AKTO_AI_AGENT_OWNER_TAG.equals(key) && "true".equals(value)) owner = true;
            }
        }
        return new boolean[]{personal, localMcp, misconfigured, owner};
    }

    // The agent's signed-in email, written onto the collection by Endpoint Shield's login detector
    // alongside login-user-email-type (see CreateCollectionForAgentSkills). Read from the same
    // already-projected tagsList computeAgenticTagFlags above walks, so this costs no extra query.
    private static final String AI_AGENT_EMAIL_TAG = "ai-agent-email";

    // McpClientRegistry canonical group keys the ai-agent-email filter is offered for. "claude1" is
    // Claude Desktop (raw tag value "claude-desktop" folds into it via resolveClientKey); "claude2"
    // is Claude CLI. Scoped to Claude Desktop for now — add keys here to widen it. Kept in sync with
    // AI_AGENT_EMAIL_GROUP_KEYS in AgenticAssetDevicesPage.jsx, which decides whether to show the chip.
    private static final Set<String> AI_AGENT_EMAIL_GROUP_KEYS = new HashSet<>(Arrays.asList("claude1"));

    // Upper bound on a user-supplied regex. The pattern runs against every row's emails, so this
    // caps how much catastrophic backtracking one request can buy.
    private static final int MAX_AI_AGENT_EMAIL_REGEX_LEN = 200;

    private static String extractAiAgentEmail(List<CollectionTags> envType) {
        if (envType == null) return null;
        for (CollectionTags tag : envType) {
            if (tag != null && AI_AGENT_EMAIL_TAG.equals(tag.getKeyName())
                    && StringUtils.isNotBlank(tag.getValue())) {
                return tag.getValue().trim();
            }
        }
        return null;
    }

    private static String extractEnvironmentName(List<CollectionTags> envType) {
        if (envType == null) return null;
        for (CollectionTags tag : envType) {
            if (tag != null && Constants.AKTO_COPILOT_BOT_ENVIRONMENT_NAME_TAG.equals(tag.getKeyName())) {
                return tag.getValue();
            }
        }
        return null;
    }

    // Expensive per-device accumulator — only built for groups on the page actually being returned
    // (see fetchAgenticAssetsSummary), not all ~800 groups. This is what made the old client-side
    // pipeline (and the reverted first Stage 3 attempt, which built this for every group) slow.
    private static final class DeviceAcc {
        final String deviceId;
        double riskScore;
        int lastSeenEpoch;
        int aiInteractions;
        final Set<String> services = new HashSet<>();
        final Set<String> seenAnalysisKeys = new HashSet<>();
        // Plugin-asset devices tab only — this device's own AKTO_PLUGIN_STATUS_TAG, null for every
        // other asset type (no plugin collection to read it from).
        String pluginStatus;
        String pluginScope;

        String hookUsername;
        DeviceAcc(String deviceId) { this.deviceId = deviceId; }

        BasicDBObject toResponse() {
            BasicDBObject d = new BasicDBObject();
            d.put("deviceId", deviceId);
            d.put("endpoint", deviceId);
            d.put("riskScore", riskScore > 0 ? AgenticObserveUtil.roundRiskScore(riskScore) : null);
            d.put("lastSeenEpoch", lastSeenEpoch);
            d.put("services", new ArrayList<>(services));
            d.put("aiInteractions", aiInteractions);
            if (pluginStatus != null) d.put("pluginStatus", pluginStatus);
            if (pluginScope != null) d.put("pluginScope", pluginScope);
            return d;
        }
    }

    // Same hostname-segment candidate derivation as fetchAgenticAssetsStats' "Top Used Applications"
    // ranking (see buildUserAnalysisFlatMap) — UserAnalysisData's serviceId is a readable client name
    // matching the collection's own hostname's second segment, not module_info's id/name.
    private static void accumulateAiInteractions(DeviceAcc d, String hostName, Map<String, Integer> userAnalysisMap) {
        if (userAnalysisMap == null || userAnalysisMap.isEmpty()) return;
        String[] parts = DOT_SPLIT.split(hostName);
        if (parts.length < 2) return;
        String deviceId = parts[0];
        List<String> candidates = new ArrayList<>();
        candidates.add(parts[1]);
        if (parts.length >= 3) candidates.add(String.join(".", Arrays.asList(parts).subList(2, parts.length)));
        for (String serviceId : candidates) {
            String key = serviceId + "|" + deviceId;
            if (!d.seenAnalysisKeys.add(key)) continue;
            d.aiInteractions += userAnalysisMap.getOrDefault(key, 0);
        }
    }

    // Shared by buildDevicesForGroup (bulk summary, scoped to a GroupSummary's own
    // collectionIds) and fetchAgenticAssetDevicesPage (the flyout's paginated Devices tab,
    // scoped to the same collectionIds fetched fresh via apiCollectionIds) — same
    // accumulation, two different callers/scopes.
    private static Map<String, DeviceAcc> accumulateDevices(Collection<Integer> collectionIds, Map<Integer, ApiCollection> byId,
            Map<String, Integer> traffic, Map<String, Double> risk, Map<String, Integer> userAnalysisMap) {
        Map<String, DeviceAcc> devices = new LinkedHashMap<>();
        for (Integer cid : collectionIds) {
            ApiCollection c = byId.get(cid);
            if (c == null) continue;
            String hostName = c.getHostName();
            String deviceId = AgenticObserveUtil.extractEndpointId(hostName);
            if (deviceId == null) continue;
            String serviceName = extractServiceNameForGrouping(hostName);
            String idStr = String.valueOf(cid);
            Integer t = traffic.get(idStr);
            int collTraffic = t != null ? t : 0;
            Double r = risk.get(idStr);
            double collRisk = r != null ? r : 0.0;
            DeviceAcc d = devices.computeIfAbsent(deviceId, DeviceAcc::new);
            if (d.hookUsername == null) d.hookUsername = inferenceHookUsername(c);
            if (collRisk > d.riskScore) d.riskScore = collRisk;
            if (collTraffic > d.lastSeenEpoch) d.lastSeenEpoch = collTraffic;
            if (serviceName != null) d.services.add(serviceName);
            accumulateAiInteractions(d, hostName, userAnalysisMap);
            // Plugin collections only (getPluginTagValue returns null for anything else) — one
            // device only ever has one collection for a given plugin, so no conflict to resolve.
            String devicePluginStatus = AgenticObserveUtil.getPluginTagValue(c, Constants.AKTO_PLUGIN_STATUS_TAG);
            if (devicePluginStatus != null) d.pluginStatus = devicePluginStatus;
            String devicePluginScope = AgenticObserveUtil.getPluginTagValue(c, Constants.AKTO_PLUGIN_SCOPE_TAG);
            if (devicePluginScope != null) d.pluginScope = devicePluginScope;
        }
        return devices;
    }

    private static List<BasicDBObject> buildDevicesForGroup(GroupSummary g, Map<Integer, ApiCollection> byId,
            Map<String, Integer> traffic, Map<String, Double> risk, Map<String, Integer> userAnalysisMap) {
        Map<String, DeviceAcc> devices = accumulateDevices(g.collectionIds, byId, traffic, risk, userAnalysisMap);
        List<BasicDBObject> out = new ArrayList<>();
        for (DeviceAcc d : devices.values()) out.add(d.toResponse());
        return out;
    }

    // Inference-hook collections have no Endpoint Shield module, so their username comes from the username collection tag.
    private static String inferenceHookUsername(ApiCollection c) {
        List<CollectionTags> tags = c.getEnvType();
        if (tags == null) return null;
        boolean isHook = false;
        for (CollectionTags t : tags) {
            if (t != null && "inference-hooks".equals(t.getKeyName())) {
                isHook = true;
                break;
            }
        }
        return isHook ? findUsernameFromEnvTypeTags(tags) : null;
    }

    private static String resolveUsernameByDeviceId(String deviceId, Map<String, String> usernameMap) {
        if (usernameMap == null || usernameMap.isEmpty() || deviceId == null) return "-";
        String v = usernameMap.get("__deviceId__" + deviceId.toLowerCase(Locale.ROOT));
        return StringUtils.isNotBlank(v) ? v : "-";
    }

    private static Comparator<BasicDBObject> buildDeviceComparator(String key) {
        if ("username".equals(key)) {
            return Comparator.comparing((BasicDBObject r) -> String.valueOf(r.get("username")), String.CASE_INSENSITIVE_ORDER);
        } else if ("lastSeenEpoch".equals(key) || "lastSeen".equals(key)) {
            return Comparator.comparingInt(r -> ((Number) r.get("lastSeenEpoch")).intValue());
        }
        return Comparator.comparingDouble(r -> {
            Object v = r.get("riskScore");
            return v == null ? 0.0 : ((Number) v).doubleValue();
        });
    }

    /**
     * Server-side paginated device list for ONE asset's flyout Devices tab — scoped to just
     * this asset's own collectionIds (sent as apiCollectionIds, already known client-side),
     * cheap unlike classifyAllGroups which walks every collection in the account. Resolves
     * username via the same Endpoint Shield usernameMap fetchUsersAndDevicesSummary already
     * accepts, so search/sort can work against the person's name, not just the raw deviceId —
     * matches constants.js's enrichDevicesWithUsername lookup key format exactly
     * ("__deviceId__" + lowercased deviceId).
     */
    public String fetchAgenticAssetDevicesPage() {
        response = new BasicDBObject();
        try {
            List<Integer> ids = apiCollectionIds != null ? apiCollectionIds : Collections.emptyList();
            if (ids.isEmpty()) {
                response.put("devices", new ArrayList<>());
                response.put("total", 0);
                return SUCCESS.toUpperCase();
            }

            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.in(Constants.ID, ids),
                    // TAGS_STRING needed so accumulateDevices can read a plugin collection's own
                    // AKTO_PLUGIN_STATUS_TAG (getEnvType()/getPluginTagValue) for Plugin-asset devices.
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING)
            );
            Map<Integer, ApiCollection> byId = new HashMap<>();
            for (ApiCollection c : collections) byId.put(c.getId(), c);

            // The AI inventory no longer sends trafficMap/riskScoreMap — fall back to the same cached
            // server-side maps fetchAgenticAssetsSummary uses, so device last-seen/risk aren't 0.
            Map<String, Integer> traffic = getOrComputeTrafficMap();
            Map<String, Double> risk = getOrComputeRiskScoreMap();
            Map<String, Integer> userAnalysis = getOrComputeUserAnalysisFlatMap();

            Map<String, DeviceAcc> devices = accumulateDevices(ids, byId, traffic, risk, userAnalysis);

            Map<String, String> usernames = getOrComputeUsernameMap();
            List<BasicDBObject> rows = new ArrayList<>();
            for (DeviceAcc d : devices.values()) {
                BasicDBObject row = d.toResponse();
                String resolvedUsername = resolveUsernameByDeviceId(d.deviceId, usernames);
                if ("-".equals(resolvedUsername) && d.hookUsername != null) resolvedUsername = d.hookUsername;
                row.put("username", resolvedUsername);
                rows.add(row);
            }

            if (StringUtils.isNotBlank(queryValue)) {
                String q = queryValue.toLowerCase(Locale.ROOT);
                rows.removeIf(r -> {
                    String u = String.valueOf(r.get("username")).toLowerCase(Locale.ROOT);
                    String did = String.valueOf(r.get("deviceId")).toLowerCase(Locale.ROOT);
                    return !u.contains(q) && !did.contains(q);
                });
            }

            Comparator<BasicDBObject> cmp = buildDeviceComparator(sortKey);
            if (sortOrder < 0) cmp = cmp.reversed();
            rows.sort(cmp);

            int total = rows.size();
            int effectiveLimit = limit > 0 ? Math.min(limit, 500) : 20;
            int from = Math.max(0, skip);
            int to = Math.min(rows.size(), from + effectiveLimit);
            List<BasicDBObject> page = from < to ? rows.subList(from, to) : Collections.emptyList();

            response.put("devices", page);
            response.put("total", total);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic asset devices page: " + e.getMessage());
            addActionError("Error fetching agentic asset devices page: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // Richer per-device accumulator for fetchAgenticAssetEndpointsPage — unlike DeviceAcc (which
    // only keeps merged service NAMES for the flat devices tab), this keeps every member
    // collection's own row (risk/sensitive/tags/skills) so the frontend can render an expandable
    // per-device breakdown — the Java equivalent of AgentEndpointTreeTable.jsx's groupByEndpointId,
    // scoped to one asset's own collectionIds instead of the whole account.
    private static final class EndpointGroup {
        final String deviceId;
        String username = "-";
        double riskScore = 0;
        // Collection whose collRisk last raised riskScore — for the risk-score tooltip factors.
        // 0 means none; hashed collection ids may be negative. Factors are stamped after pagination
        // in fetchAgenticAssetEndpointsPage.
        int winningCollectionId;
        Double baseRiskScore = null;
        String baseRiskScoreReason = null;
        int lastSeenEpoch = 0;
        int startTs = 0; // 0 == "no discovered time seen yet"; matches JS's Infinity->0 fallback
        final Set<String> sensitiveTypes = new LinkedHashSet<>();
        boolean hasPersonalAccount = false;
        boolean hasLocalMcpServer = false;
        boolean hasMisconfiguredConfig = false;
        boolean hasMaliciousSkill = false;
        boolean hasOwnerTag = false;
        // Plugin rows only — a device only ever has one collection for a given plugin, so no
        // conflict to resolve (unlike riskScore/lastSeenEpoch above, which merge across children).
        String pluginStatus = null;
        String pluginScope = null;
        String environmentName = null;
        // A Set, not a single value: one device row merges several collections, and nothing
        // guarantees they were all signed in as the same account.
        final Set<String> aiAgentEmails = new LinkedHashSet<>();
        final List<BasicDBObject> children = new ArrayList<>();

        EndpointGroup(String deviceId) { this.deviceId = deviceId; }
    }

    // Java port of AgentEndpointTreeTable.jsx's groupByEndpointId — scoped to a single asset's own
    // collectionIds (never account-wide). rowType decides each child's display name field, matching
    // getChildColumnConfig: agent/skill rows show their own service name, service(mcp)/llm rows show
    // the calling source's id (transform.js's splitCollectionNameForEndpointSecurity's sourceId).
    private static Map<String, EndpointGroup> groupCollectionsByEndpointId(List<ApiCollection> collections,
            Map<String, Integer> traffic, Map<String, Double> risk, Map<String, List<String>> sensitive,
            Set<String> maliciousSkillKeys, Map<String, String> usernameMap, String rowType) {
        boolean useServiceName = "agent".equals(rowType) || "skill".equals(rowType) || "plugin".equals(rowType);
        Map<String, EndpointGroup> groups = new LinkedHashMap<>();
        for (ApiCollection c : collections) {
            String hostName = c.getHostName();
            if (StringUtils.isBlank(hostName)) continue;
            String deviceId = AgenticObserveUtil.extractEndpointId(hostName);
            if (deviceId == null) continue;

            String idStr = String.valueOf(c.getId());
            Integer t = traffic.get(idStr);
            int collTraffic = t != null ? t : 0;
            Double r = risk.get(idStr);
            double collRisk = r != null ? r : 0.0;
            List<String> collSensitive = sensitive != null ? sensitive.get(idStr) : null;
            boolean[] flags = computeAgenticTagFlags(c.getEnvType());
            String environmentName = extractEnvironmentName(c.getEnvType());
            String aiAgentEmail = extractAiAgentEmail(c.getEnvType());
            int childStartTs = c.getStartTs();

            int skillCount = 0;
            boolean childMalicious = false;
            boolean skipSkillsForPluginCollapsedService = "service".equals(rowType)
                    && AgenticObserveUtil.getOwningPluginName(c) != null;
            if (c.getSkills() != null && !skipSkillsForPluginCollapsedService) {
                skillCount = c.getSkills().size();
                for (String s : c.getSkills()) {
                    if (StringUtils.isNotBlank(s) && maliciousSkillKeys.contains(idStr + "|" + s.toLowerCase(Locale.ROOT))) {
                        childMalicious = true;
                        break;
                    }
                }
            }

            String displayName = useServiceName ? extractServiceNameForGrouping(hostName) : extractSourceIdForGrouping(hostName);

            BasicDBObject child = new BasicDBObject();
            child.put("id", c.getId());
            child.put("name", StringUtils.isNotBlank(displayName) ? displayName : hostName);
            child.put("riskScore", collRisk > 0 ? AgenticObserveUtil.roundRiskScore(collRisk) : 0);
            child.put("sensitiveInRespTypes", collSensitive != null ? collSensitive : Collections.emptyList());
            child.put("lastSeenEpoch", collTraffic);
            child.put("startTs", childStartTs);
            child.put("hasPersonalAccount", flags[0]);
            child.put("hasLocalMcpServer", flags[1]);
            child.put("hasMisconfiguredConfig", flags[2]);
            child.put("hasOwnerTag", flags[3]);
            if (StringUtils.isNotBlank(environmentName)) child.put("environmentName", environmentName);
            if (aiAgentEmail != null) child.put("aiAgentEmail", aiAgentEmail);
            child.put("hasMaliciousSkill", childMalicious);
            child.put("skillCount", skillCount);
            child.put("baseRiskScore", c.getBaseRiskScore());
            child.put("baseRiskScoreReason", c.getBaseRiskScoreReason());
            // Lets the devices page's bulk actions offer only the toggles that apply to the selection.
            child.put("deactivated", c.isDeactivated());
            child.put("isOutOfTestingScope", c.getIsOutOfTestingScope());
            List<BasicDBObject> childTags = new ArrayList<>();
            if (c.getEnvType() != null) {
                for (CollectionTags tag : c.getEnvType()) {
                    childTags.add(new BasicDBObject("keyName", tag.getKeyName()).append("value", tag.getValue()));
                }
            }
            child.put("envType", childTags);

            // Plugin collections carry the agent's mcp-client/ai-agent tags (naming where the plugin is
            // installed), so label the child by its own type rather than letting those tags speak.
            String childPluginStatus = null;
            String childPluginScope = null;
            if ("plugin".equals(rowType)) {
                child.put("type", AgenticObserveUtil.CLIENT_TYPE_PLUGIN);
                childPluginStatus = AgenticObserveUtil.getPluginTagValue(c, Constants.AKTO_PLUGIN_STATUS_TAG);
                if (childPluginStatus != null) child.put("pluginStatus", childPluginStatus);
                childPluginScope = AgenticObserveUtil.getPluginTagValue(c, Constants.AKTO_PLUGIN_SCOPE_TAG);
                if (childPluginScope != null) child.put("pluginScope", childPluginScope);
            } else {
                // MCP Server/LLM asset's own device tree only — each child IS that server's own
                // collection, so its plugin-name tag (if any) is unambiguous here (see
                // AgenticObserveUtil.getOwningPluginName). Excluded for "plugin" rows: there, the
                // child IS the plugin's own collection, so this would show the plugin as "bundled
                // by" itself.
                String owningPluginName = AgenticObserveUtil.getOwningPluginName(c);
                if (owningPluginName != null) child.put("owningPluginName", owningPluginName);
            }

            EndpointGroup g = groups.computeIfAbsent(deviceId, id -> {
                EndpointGroup ng = new EndpointGroup(id);
                ng.username = resolveUsernameByDeviceId(id, usernameMap);
                if ("-".equals(ng.username)) {
                    String hookUsername = inferenceHookUsername(c);
                    if (hookUsername != null) ng.username = hookUsername;
                }
                return ng;
            });
            g.children.add(child);
            if ("plugin".equals(rowType) && childPluginStatus != null) g.pluginStatus = childPluginStatus;
            if ("plugin".equals(rowType) && childPluginScope != null) g.pluginScope = childPluginScope;
            if (collTraffic > g.lastSeenEpoch) g.lastSeenEpoch = collTraffic;
            if (childStartTs > 0 && (g.startTs == 0 || childStartTs < g.startTs)) g.startTs = childStartTs;
            // Carry the base score/remarks from whichever child owns the current max risk score,
            // so the device row's tooltip can explain the score it displays (mirrors
            // AgentEndpointTreeTable.jsx's groupByEndpointId).
            if (collRisk >= g.riskScore) {
                g.baseRiskScore = c.getBaseRiskScore();
                g.baseRiskScoreReason = c.getBaseRiskScoreReason();
                g.riskScore = collRisk;
                g.winningCollectionId = c.getId();
            }
            if (collSensitive != null) g.sensitiveTypes.addAll(collSensitive);
            if (flags[0]) g.hasPersonalAccount = true;
            if (flags[1]) g.hasLocalMcpServer = true;
            if (flags[2]) g.hasMisconfiguredConfig = true;
            if (flags[3]) g.hasOwnerTag = true;
            // First non-blank wins — every child of one owner-tagged group is the same bot, same environment.
            if (g.environmentName == null && StringUtils.isNotBlank(environmentName)) g.environmentName = environmentName;
            // Unlike environmentName above, every distinct email is kept: the device row matches the
            // ai-agent-email filter if ANY of its collections was signed in as a matching account.
            if (aiAgentEmail != null) g.aiAgentEmails.add(aiAgentEmail);
            if (childMalicious) g.hasMaliciousSkill = true;
        }
        // Factors are stamped after pagination in fetchAgenticAssetEndpointsPage (page-scoped only).
        return groups;
    }

    private static Comparator<BasicDBObject> buildEndpointGroupComparator(String key) {
        if ("username".equals(key)) {
            return Comparator.comparing((BasicDBObject r) -> String.valueOf(r.get("username")), String.CASE_INSENSITIVE_ORDER);
        } else if ("endpointId".equals(key)) {
            return Comparator.comparing((BasicDBObject r) -> String.valueOf(r.get("endpointId")), String.CASE_INSENSITIVE_ORDER);
        } else if ("lastSeenEpoch".equals(key) || "detectedTimestamp".equals(key)) {
            return Comparator.comparingInt(r -> ((Number) r.get("lastSeenEpoch")).intValue());
        } else if ("startTs".equals(key) || "discovered".equals(key)) {
            return Comparator.comparingInt(r -> ((Number) r.get("startTs")).intValue());
        }
        return Comparator.comparingDouble(r -> {
            Object v = r.get("riskScore");
            return v == null ? 0.0 : ((Number) v).doubleValue();
        });
    }

    /**
     * Server-side paginated, per-device TREE list for ONE asset's legacy-layout row-click page —
     * the richer sibling of fetchAgenticAssetDevicesPage, matching AgentEndpointTreeTable.jsx's
     * expandable device -> children UI, but scoped to just this asset's own collectionIds and
     * paginated at the device-group level instead of loading the whole account's collections
     * (getAllCollectionsBasic) into the browser to group/filter client-side.
     */
    public String fetchAgenticAssetEndpointsPage() {
        response = new BasicDBObject();
        try {
            List<Integer> ids = apiCollectionIds != null ? apiCollectionIds : Collections.emptyList();
            if (ids.isEmpty()) {
                response.put("endpoints", new ArrayList<>());
                response.put("total", 0);
                return SUCCESS.toUpperCase();
            }

            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.in(Constants.ID, ids),
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING,
                            ApiCollection.SKILLS, ApiCollection.START_TS, ApiCollection.BASE_RISK_SCORE,
                            ApiCollection.BASE_RISK_SCORE_REASON, "deactivated", ApiCollection.IS_OUT_OF_TESTING_SCOPE)
            );
            AgenticObserveUtil.retainSkillsWithApiInfo(collections, ApiInfoDao.dashboardReads);

            // Computed here, scoped to just this asset's own `ids` — unlike every other agentic
            // endpoint on this page, which reads trafficMap/riskScoreMap/sensitiveMap off the
            // request because they're genuinely account-wide maps a LIST page already has to fetch
            // once for all its rows. A single-asset page has no such list to amortize across, so
            // requiring the client to fetch the whole account's map just to read a handful of
            // entries back out of it was pure waste — these three DAO calls are real Mongo queries
            // filtered by `ids`, not a repost of client-supplied data.
            Map<String, Integer> traffic = toStringKeyedMap(ApiInfoDao.dashboardReads.getLastTrafficSeenForCollections(ids));
            Map<String, Double> risk = toStringKeyedMap(ApiInfoDao.dashboardReads.getRiskScoreForCollections(ids));
            List<String> sensitiveSubtypes = SingleTypeInfoDao.dashboardReads.sensitiveSubTypeInResponseNames();
            sensitiveSubtypes.addAll(SingleTypeInfoDao.dashboardReads.sensitiveSubTypeNames());
            sensitiveSubtypes.addAll(SingleTypeInfoDao.dashboardReads.sensitiveSubTypeInRequestNames());
            Map<String, List<String>> sensitive = toStringKeyedMap(
                    SingleTypeInfoDao.dashboardReads.getSensitiveSubtypesDetectedForCollections(sensitiveSubtypes, ids));

            Set<String> maliciousSkillKeys = getOrBuildSkillData().maliciousSkillKeys;
            String effectiveRowType = StringUtils.isNotBlank(rowType) ? rowType : "agent";

            Map<String, EndpointGroup> groups = groupCollectionsByEndpointId(
                    collections, traffic, risk, sensitive, maliciousSkillKeys, getOrComputeUsernameMap(), effectiveRowType);

            List<BasicDBObject> rows = new ArrayList<>();
            for (EndpointGroup g : groups.values()) {
                BasicDBObject row = new BasicDBObject();
                row.put("endpointId", g.deviceId);
                row.put("username", g.username);
                row.put("riskScore", g.riskScore > 0 ? AgenticObserveUtil.roundRiskScore(g.riskScore) : 0);
                if (RiskScoreExplainer.isSetCollectionId(g.winningCollectionId)) {
                    row.put("winningCollectionId", g.winningCollectionId);
                }
                row.put("baseRiskScore", g.baseRiskScore);
                row.put("baseRiskScoreReason", g.baseRiskScoreReason);
                row.put("sensitiveInRespTypes", new ArrayList<>(g.sensitiveTypes));
                row.put("lastSeenEpoch", g.lastSeenEpoch);
                row.put("startTs", g.startTs);
                if (g.pluginStatus != null) row.put("pluginStatus", g.pluginStatus);
                if (g.pluginScope != null) row.put("pluginScope", g.pluginScope);
                row.put("hasPersonalAccount", g.hasPersonalAccount);
                row.put("hasLocalMcpServer", g.hasLocalMcpServer);
                row.put("hasMisconfiguredConfig", g.hasMisconfiguredConfig);
                row.put("hasMaliciousSkill", g.hasMaliciousSkill);
                row.put("hasOwnerTag", g.hasOwnerTag);
                row.put("environmentName", g.environmentName);
                row.put("aiAgentEmails", new ArrayList<>(g.aiAgentEmails));
                row.put("childCount", g.children.size());
                row.put("children", g.children);
                rows.add(row);
            }

            // Filter-chip choices — matches AgentEndpointTreeTable.jsx's own Endpoint ID/Username
            // facets, which enumerate every value present rather than a free-text field, since this
            // asset's own device count is small enough to list directly (bounded by ids.size(), not
            // account-wide). Computed from the full unfiltered/unsearched set so choices stay stable
            // regardless of what's currently searched/filtered — same as prod's own behavior.
            Set<String> distinctEndpointIds = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            Set<String> distinctUsernames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (BasicDBObject r : rows) {
                distinctEndpointIds.add(String.valueOf(r.get("endpointId")));
                String u = String.valueOf(r.get("username"));
                if (StringUtils.isNotBlank(u) && !"-".equals(u)) distinctUsernames.add(u);
            }

            if (StringUtils.isNotBlank(queryValue)) {
                String q = queryValue.toLowerCase(Locale.ROOT);
                rows.removeIf(r -> {
                    String u = String.valueOf(r.get("username")).toLowerCase(Locale.ROOT);
                    String eid = String.valueOf(r.get("endpointId")).toLowerCase(Locale.ROOT);
                    return !u.contains(q) && !eid.contains(q);
                });
            }

            List<String> endpointTagFilters = filters != null ? filters.get("endpointTags") : null;
            if (endpointTagFilters != null && !endpointTagFilters.isEmpty()) {
                Set<String> wanted = new HashSet<>(endpointTagFilters);
                rows.removeIf(r -> {
                    if (wanted.contains("Contains personal account") && Boolean.TRUE.equals(r.getBoolean("hasPersonalAccount", false))) return false;
                    if (wanted.contains("Local MCP Server") && Boolean.TRUE.equals(r.getBoolean("hasLocalMcpServer", false))) return false;
                    if (wanted.contains("Misconfigured") && Boolean.TRUE.equals(r.getBoolean("hasMisconfiguredConfig", false))) return false;
                    if (wanted.contains("Malicious Skills") && Boolean.TRUE.equals(r.getBoolean("hasMaliciousSkill", false))) return false;
                    if (wanted.contains("Owner") && Boolean.TRUE.equals(r.getBoolean("hasOwnerTag", false))) return false;
                    return true;
                });
            }

            List<String> endpointIdFilters = filters != null ? filters.get("endpointId") : null;
            if (endpointIdFilters != null && !endpointIdFilters.isEmpty()) {
                Set<String> wanted = new HashSet<>(endpointIdFilters);
                rows.removeIf(r -> !wanted.contains(String.valueOf(r.get("endpointId"))));
            }

            List<String> usernameFilters = filters != null ? filters.get("username") : null;
            if (usernameFilters != null && !usernameFilters.isEmpty()) {
                Set<String> wanted = new HashSet<>(usernameFilters);
                rows.removeIf(r -> !wanted.contains(String.valueOf(r.get("username"))));
            }

            // ai-agent-email regex filter. Sits with the other filters — after grouping, before the
            // sort/subList below — so it applies across every device of this asset, not just the
            // page being returned. Offered only for the asset groups in AI_AGENT_EMAIL_GROUP_KEYS;
            // the check is repeated here (the UI already hides the chip elsewhere) so a stale URL
            // carrying this filter onto another asset is ignored rather than silently applied.
            List<String> aiAgentEmailFilters = filters != null ? filters.get("aiAgentEmail") : null;
            boolean aiAgentEmailFilterAllowed = "agent".equals(effectiveRowType)
                    && AI_AGENT_EMAIL_GROUP_KEYS.contains(groupKey);
            if (aiAgentEmailFilterAllowed && aiAgentEmailFilters != null && !aiAgentEmailFilters.isEmpty()
                    && StringUtils.isNotBlank(aiAgentEmailFilters.get(0))) {
                String rawPattern = aiAgentEmailFilters.get(0).trim();
                Pattern compiled = null;
                if (rawPattern.length() <= MAX_AI_AGENT_EMAIL_REGEX_LEN) {
                    try {
                        compiled = Pattern.compile(rawPattern, Pattern.CASE_INSENSITIVE);
                    } catch (PatternSyntaxException e) {
                        // Half-typed regex ("...gmail.com[") is a normal intermediate state on a
                        // debounced text field — treat it as no filter instead of erroring the page.
                        compiled = null;
                    }
                }
                if (compiled != null) {
                    final Pattern emailPattern = compiled; // compiled once, not per row
                    rows.removeIf(r -> {
                        Object raw = r.get("aiAgentEmails");
                        if (!(raw instanceof List)) return true;
                        for (Object e : (List<?>) raw) {
                            // find(), not matches(): "gmail" works as a substring search while
                            // "^.*@akto\.io$" still anchors.
                            if (e != null && emailPattern.matcher(String.valueOf(e)).find()) return false;
                        }
                        return true;
                    });
                }
            }

            Comparator<BasicDBObject> cmp = buildEndpointGroupComparator(sortKey);
            if (sortOrder < 0) cmp = cmp.reversed();
            rows.sort(cmp);

            int total = rows.size();
            int effectiveLimit = limit > 0 ? Math.min(limit, 500) : 20;
            int from = Math.max(0, skip);
            int to = Math.min(rows.size(), from + effectiveLimit);
            List<BasicDBObject> page = from < to ? new ArrayList<>(rows.subList(from, to)) : new ArrayList<>();
            stampEndpointPageRiskScoreFactors(page);

            response.put("endpoints", page);
            response.put("total", total);
            response.put("distinctEndpointIds", new ArrayList<>(distinctEndpointIds));
            response.put("distinctUsernames", new ArrayList<>(distinctUsernames));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic asset endpoints page: " + e.getMessage());
            addActionError("Error fetching agentic asset endpoints page: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    /** Page-scoped factors load: only the winning + child collections on this page of devices. */
    private static void stampEndpointPageRiskScoreFactors(List<BasicDBObject> page) {
        if (page == null || page.isEmpty()) return;
        Set<Integer> collectionIds = new HashSet<>();
        for (BasicDBObject row : page) {
            Object winningId = row.get("winningCollectionId");
            if (winningId instanceof Number && RiskScoreExplainer.isSetCollectionId((Number) winningId)) {
                collectionIds.add(((Number) winningId).intValue());
            }
            Object children = row.get("children");
            if (!(children instanceof List)) continue;
            for (Object childObj : (List<?>) children) {
                if (!(childObj instanceof BasicDBObject)) continue;
                Object childId = ((BasicDBObject) childObj).get("id");
                Object childRisk = ((BasicDBObject) childObj).get("riskScore");
                if (childId instanceof Number && childRisk instanceof Number
                        && ((Number) childRisk).doubleValue() > 0) {
                    collectionIds.add(((Number) childId).intValue());
                }
            }
        }
        RiskScoreExplainer.LoadResult loaded =
                RiskScoreExplainer.loadHighestRiskApiInfoByCollectionResult(collectionIds);
        if (loaded.unavailable) return;
        for (BasicDBObject row : page) {
            Object winningId = row.remove("winningCollectionId");
            Object rowRisk = row.get("riskScore");
            if (winningId instanceof Number && rowRisk instanceof Number
                    && RiskScoreExplainer.isSetCollectionId((Number) winningId)
                    && ((Number) rowRisk).doubleValue() > 0) {
                ApiInfo winning = loaded.byCollection.get(((Number) winningId).intValue());
                RiskScoreExplainer.putExplanationIfMatches(row, winning, ((Number) rowRisk).doubleValue());
            }
            Object children = row.get("children");
            if (!(children instanceof List)) continue;
            for (Object childObj : (List<?>) children) {
                if (!(childObj instanceof BasicDBObject)) continue;
                BasicDBObject child = (BasicDBObject) childObj;
                Object childId = child.get("id");
                Object childRisk = child.get("riskScore");
                if (!(childId instanceof Number) || !(childRisk instanceof Number)) continue;
                if (((Number) childRisk).doubleValue() <= 0) continue;
                ApiInfo childWinning = loaded.byCollection.get(((Number) childId).intValue());
                RiskScoreExplainer.putExplanationIfMatches(child, childWinning, ((Number) childRisk).doubleValue());
            }
        }
    }

    // ---- fetchAgenticComponentsPage helpers — Java port of agenticPageBuilders.js's
    // buildSkillsFlyoutData/buildMcpComponentsFromStis/buildAgentBuiltinToolsFromStis, batched
    // across an asset's whole collectionIds set instead of one collection at a time. ----

    private static String skillNameFromUrl(String url) {
        if (StringUtils.isBlank(url)) return null;
        int idx = url.indexOf("skills/");
        if (idx < 0) return null;
        String name = url.substring(idx + "skills/".length());
        return StringUtils.isNotBlank(name) ? name : null;
    }

    // Plugin-bundled agent definitions (bundle.go's tagPluginAgent) live at "/agents/<name>" on the
    // plugin's own collection — same URL-based discovery as skills, just a different path segment.
    private static String agentNameFromUrl(String url) {
        if (StringUtils.isBlank(url)) return null;
        int idx = url.indexOf("agents/");
        if (idx < 0) return null;
        String name = url.substring(idx + "agents/".length());
        return StringUtils.isNotBlank(name) ? name : null;
    }

    // Last non-empty path segment — mirrors agenticPageBuilders.js's mcpDisplayName.
    private static String mcpDisplayName(String url) {
        if (url == null) return null;
        String trimmed = url.replaceAll("/+$", "");
        String[] parts = trimmed.split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (StringUtils.isNotBlank(parts[i])) return parts[i];
        }
        return StringUtils.isNotBlank(trimmed) ? trimmed : url;
    }

    // Authoritative classification from McpAuditInfo's own `type` — mirrors bucketFromAuditType.
    private static String bucketFromAuditType(String type) {
        if (type == null) return null;
        String t = type.toLowerCase(Locale.ROOT);
        if (t.contains("skill")) return "Skill";
        if (t.contains("resource")) return "Resource";
        if (t.contains("prompt")) return "Prompt";
        if (t.contains("server")) return "Server";
        if (t.contains("tool")) return "Tool";
        return null;
    }

    // Fallback when no audit record matches — mirrors bucketFromUrl.
    private static String bucketFromUrl(String url) {
        String u = url == null ? "" : url.toLowerCase(Locale.ROOT);
        if (u.contains("skill")) return "Skill";
        if (u.contains("resource")) return "Resource";
        if (u.contains("prompt")) return "Prompt";
        if (u.contains("server")) return "Server";
        if (u.matches("^/mcp\\b.*") || "initialize".equals(u) || "ping".equals(u)) return "Server";
        return "Tool";
    }

    private static boolean isAgentBuiltinToolUrl(String url) {
        return url != null && url.startsWith("/tool/") && url.length() > "/tool/".length();
    }

    // LLM traffic on the agent host — mirrors agenticPageBuilders.js's isAgentLlmMessagesUrl.
    private static boolean isAgentLlmMessagesUrl(String url) {
        return "/v1/messages".equals(url) || (url != null && url.startsWith("/v1/messages/"));
    }

    // Split-and-capitalize fallback only — mirrors mcpClientHelper.js's formatDisplayName minus its
    // MCP-client-keyword branch (that branch matches known client/service names like "cursor", not
    // skill/tool names, so it never fires for this endpoint's inputs in practice).
    private static String formatComponentDisplayName(String raw) {
        if (StringUtils.isBlank(raw)) return "Unknown";
        if (raw.contains(".")) return raw;
        StringBuilder sb = new StringBuilder();
        for (String w : raw.split("[-_\\s]+")) {
            if (StringUtils.isBlank(w)) continue;
            if (sb.length() > 0) sb.append(' ');
            String lower = w.toLowerCase(Locale.ROOT);
            if ("cli".equals(lower) || "mcp".equals(lower)) sb.append(w.toUpperCase(Locale.ROOT));
            else sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1).toLowerCase(Locale.ROOT));
        }
        return sb.length() > 0 ? sb.toString() : raw;
    }

    private static int sumViolations(Map<String, Integer> violations) {
        if (violations == null) return 0;
        int total = 0;
        for (Integer v : violations.values()) total += v != null ? v : 0;
        return total;
    }

    private static final class SkillAcc {
        final String name;
        String url;
        String method;
        String description = "";
        double riskScore = 0;
        int violations = 0;
        double threatScore = 0;
        boolean hasThreatTag = false;
        Integer apiCollectionId;
        SkillAcc(String name) { this.name = name; }
    }

    private static Comparator<BasicDBObject> buildComponentComparator(String key) {
        if ("violations".equals(key)) {
            return Comparator.comparingInt(r -> ((Number) r.getOrDefault("violations", 0)).intValue());
        } else if ("riskScore".equals(key)) {
            return Comparator.comparingDouble(r -> {
                Object v = r.get("riskScore");
                return v == null ? 0.0 : ((Number) v).doubleValue();
            });
        } else if ("_type".equals(key) || "type".equals(key)) {
            return Comparator.comparing((BasicDBObject r) -> String.valueOf(r.get("_type")), String.CASE_INSENSITIVE_ORDER);
        }
        return Comparator.comparing((BasicDBObject r) -> String.valueOf(r.get("name")), String.CASE_INSENSITIVE_ORDER);
    }

    /**
     * Server-side paginated Components list for ONE AI-Agent asset's flyout — merges skills
     * (collection.skills ∪ /skills/&lt;name&gt; apiInfo/STI matches, mirrors buildSkillsFlyoutData),
     * built-in tools (STI /tool/* endpoints, audit-type/url-bucket classified, mirrors
     * buildAgentBuiltinToolsFromStis), and connected MCP servers (passed through from the
     * already-known mcpServerNames — cheap, no re-derivation) into one sorted, paginated list.
     * Batches what the old per-collection-id JS pipeline fired as 3N+N round trips
     * (fetchApisFromStis/fetchApiInfosForCollection/fetchMcpAuditInfoByCollection × N collections,
     * plus a full-account getAllCollectionsBasic() scan per collection just to look up one
     * ApiCollection by id) into 3 total queries. The synthetic "Config" row stays client-side
     * (AgentComponentsView.jsx pins it above this list) — it's derived from violation rows this
     * endpoint has no reason to touch.
     */
    public String fetchAgenticComponentsPage() {
        response = new BasicDBObject();
        try {
            List<Integer> ids = apiCollectionIds != null ? apiCollectionIds : Collections.emptyList();
            if (ids.isEmpty()) {
                response.put("components", new ArrayList<>());
                response.put("total", 0);
                return SUCCESS.toUpperCase();
            }

            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.in(Constants.ID, ids),
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.SKILLS, ApiCollection.TAGS_STRING)
            );
            AgenticObserveUtil.retainSkillsWithApiInfo(collections, ApiInfoDao.dashboardReads);

            Set<String> skillNamesFromCollections = new LinkedHashSet<>();
            Set<String> mcpHostNames = new HashSet<>();
            Map<Integer, ApiCollection> collectionById = new HashMap<>();
            for (ApiCollection c : collections) {
                collectionById.put(c.getId(), c);
                if (c.getSkills() != null) {
                    for (String s : c.getSkills()) if (StringUtils.isNotBlank(s)) skillNamesFromCollections.add(s);
                }
                String mcpHost = McpRequestResponseUtils.extractServiceNameFromHost(c.getHostName());
                if (StringUtils.isNotBlank(mcpHost)) mcpHostNames.add(mcpHost);
            }

            List<ApiInfo> apiInfos = ApiInfoDao.dashboardReads.findAll(Filters.in(SingleTypeInfo._COLLECTION_IDS, ids));

            List<BasicDBObject> stiRows = ApiCollectionsDao.fetchEndpointsInCollection(SingleTypeInfoDao.dashboardReads,
                    Filters.in(SingleTypeInfo._COLLECTION_IDS, ids), 0, -1, DELTA_PERIOD_VALUE);

            List<McpAuditInfo> auditRows = mcpHostNames.isEmpty() ? Collections.emptyList() :
                    McpAuditInfoDao.dashboardReads.findAll(
                            Filters.and(Filters.in(McpAuditInfo.MCP_HOST, mcpHostNames), Filters.ne(McpAuditInfo.TYPE, McpAuditInfo.TYPE_AGENT_SKILL)),
                            0, 1000, null);

            // "method url" -> [riskScore, violationCount], shared by both skills and tools.
            Map<String, double[]> infoByKey = new HashMap<>();
            for (ApiInfo info : apiInfos) {
                if (info.getId() == null || info.getId().getMethod() == null || info.getId().getUrl() == null) continue;
                infoByKey.put(info.getId().getMethod().name() + " " + info.getId().getUrl(),
                        new double[]{ info.getRiskScore(), sumViolations(info.getViolations()) });
            }

            // resourceName -> type/malicious/privileged/evidence from McpAuditInfo (server-type rows excluded).
            Map<String, String> typeByName = new HashMap<>();
            Map<String, Boolean> maliciousByName = new HashMap<>();
            Map<String, Boolean> privilegedByName = new HashMap<>();
            Map<String, String> riskDescByName = new HashMap<>();
            for (McpAuditInfo row : auditRows) {
                if (StringUtils.isBlank(row.getType()) || StringUtils.isBlank(row.getResourceName())) continue;
                if (row.getType().toLowerCase(Locale.ROOT).contains("server")) continue;
                typeByName.put(row.getResourceName(), row.getType());
                ComponentRiskAnalysis cra = row.getComponentRiskAnalysis();
                if (cra != null) {
                    if (cra.getIsComponentMalicious()) maliciousByName.put(row.getResourceName(), true);
                    if (cra.getHasPrivilegedAccess()) privilegedByName.put(row.getResourceName(), true);
                    if (StringUtils.isNotBlank(cra.getEvidence())) riskDescByName.put(row.getResourceName(), cra.getEvidence());
                    else if (StringUtils.isNotBlank(row.getRemarks())) riskDescByName.put(row.getResourceName(), row.getRemarks());
                } else if (StringUtils.isNotBlank(row.getRemarks())) {
                    riskDescByName.put(row.getResourceName(), row.getRemarks());
                }
            }

            // ---- Skills: collection.skills ∪ apiInfo "/skills/<name>" matches ∪ STI fallback ----
            Map<String, SkillAcc> skillAcc = new LinkedHashMap<>();
            for (String s : skillNamesFromCollections) skillAcc.computeIfAbsent(s, SkillAcc::new);
            for (ApiInfo info : apiInfos) {
                if (info.getId() == null) continue;
                String skillName = skillNameFromUrl(info.getId().getUrl());
                if (skillName == null) continue;
                SkillAcc acc = skillAcc.computeIfAbsent(skillName, SkillAcc::new);
                acc.url = info.getId().getUrl();
                if (info.getId().getMethod() != null) acc.method = info.getId().getMethod().name();
                // A skill can exist on both a shared agent collection and a plugin's own collection
                // (plugin-bundled skills are ingested onto both) — prefer the plugin-tagged one so
                // owningPluginName resolves, instead of whichever collection's ApiInfo iterates last.
                Integer candidateId = info.getId().getApiCollectionId();
                boolean currentIsPlugin = acc.apiCollectionId != null && AgenticObserveUtil.getOwningPluginName(collectionById.get(acc.apiCollectionId)) != null;
                if (acc.apiCollectionId == null || !currentIsPlugin) {
                    acc.apiCollectionId = candidateId;
                }
                if (StringUtils.isNotBlank(info.getDescription())) acc.description = info.getDescription();
                acc.riskScore = Math.max(acc.riskScore, info.getRiskScore());
                int vCount = sumViolations(info.getViolations());
                if (vCount > 0) acc.violations = vCount;
                acc.threatScore = Math.max(acc.threatScore, info.getThreatScore());
                if (info.getTagsList() != null) {
                    for (CollectionTags t : info.getTagsList()) {
                        if (t == null) continue;
                        String key = t.getKeyName();
                        String value = t.getValue();
                        if ("skill-tags".equals(key) && StringUtils.isNotBlank(value) && !value.toLowerCase(Locale.ROOT).startsWith("version=")) acc.hasThreatTag = true;
                        if ("malicious-skill-tag".equals(key) && "true".equals(value)) acc.hasThreatTag = true;
                    }
                }
            }
            for (BasicDBObject sti : stiRows) {
                Object idObj = sti.get("_id");
                if (!(idObj instanceof BasicDBObject)) continue;
                BasicDBObject stiId = (BasicDBObject) idObj;
                String skillName = skillNameFromUrl(stiId.getString("url"));
                if (skillName == null) continue;
                SkillAcc acc = skillAcc.computeIfAbsent(skillName, SkillAcc::new);
                if (acc.url == null) acc.url = stiId.getString("url");
                if (acc.method == null) acc.method = stiId.getString("method");
                if (acc.apiCollectionId == null) acc.apiCollectionId = stiId.getInt("apiCollectionId", -1);
            }

            // ---- Agents: plugin-bundled agent definitions, apiInfo "/agents/<name>" matches only —
            // no collection.skills-equivalent source, no STI fallback needed (a plugin's own
            // collection always has real traffic from tagPluginAgent's ingest). ----
            Map<String, Integer> agentNameToCollectionId = new LinkedHashMap<>();
            for (ApiInfo info : apiInfos) {
                if (info.getId() == null) continue;
                String agentName = agentNameFromUrl(info.getId().getUrl());
                if (agentName == null) continue;
                agentNameToCollectionId.putIfAbsent(agentName, info.getId().getApiCollectionId());
            }

            List<BasicDBObject> rows = new ArrayList<>();
            for (SkillAcc acc : skillAcc.values()) {
                BasicDBObject row = new BasicDBObject();
                row.put("_type", "Skill");
                row.put("name", formatComponentDisplayName(acc.name));
                row.put("rawName", acc.name);
                row.put("isNew", false);
                row.put("violations", acc.violations);
                row.put("blocked", false);
                row.put("riskScore", acc.riskScore);
                row.put("url", acc.url != null ? acc.url : "/skills/" + acc.name);
                row.put("method", acc.method != null ? acc.method : "SKILL");
                row.put("apiCollectionId", acc.apiCollectionId);
                row.put("description", acc.description);
                row.put("threatScore", acc.threatScore);
                row.put("isThreatEnabled", acc.threatScore > 0 || acc.hasThreatTag);
                // Plugin-bundled skills live directly in the plugin's own collection (bundle.go's
                // tagPluginSkill), so the skill's own apiCollectionId's plugin-name tag is the answer.
                ApiCollection skillCollection = acc.apiCollectionId != null ? collectionById.get(acc.apiCollectionId) : null;
                String owningPluginName = AgenticObserveUtil.getOwningPluginName(skillCollection);
                if (owningPluginName != null) row.put("owningPluginName", owningPluginName);
                rows.add(row);
            }

            for (Map.Entry<String, Integer> e : agentNameToCollectionId.entrySet()) {
                String agentName = e.getKey();
                Integer apiCollectionId = e.getValue();
                BasicDBObject row = new BasicDBObject();
                row.put("_type", "Agent");
                row.put("name", formatComponentDisplayName(agentName));
                row.put("rawName", agentName);
                row.put("url", "/agents/" + agentName);
                row.put("method", "AGENT");
                row.put("apiCollectionId", apiCollectionId);
                ApiCollection agentCollection = apiCollectionId != null ? collectionById.get(apiCollectionId) : null;
                String owningPluginNameForAgent = AgenticObserveUtil.getOwningPluginName(agentCollection);
                if (owningPluginNameForAgent != null) row.put("owningPluginName", owningPluginNameForAgent);
                rows.add(row);
            }

            // ---- Built-in tools: STI /tool/* endpoints only, Tool/Server buckets only (matches
            // buildAgentBuiltinToolsFromStis returning just .tools) ----
            for (BasicDBObject sti : stiRows) {
                Object idObj = sti.get("_id");
                if (!(idObj instanceof BasicDBObject)) continue;
                BasicDBObject stiId = (BasicDBObject) idObj;
                String method = stiId.getString("method");
                String url = stiId.getString("url");
                if (method == null || url == null || !isAgentBuiltinToolUrl(url)) continue;
                String name = mcpDisplayName(url);
                String bucketType = bucketFromAuditType(typeByName.get(name));
                if (bucketType == null) bucketType = bucketFromUrl(url);
                if (!"Tool".equals(bucketType) && !"Server".equals(bucketType)) continue;
                double[] info = infoByKey.getOrDefault(method + " " + url, new double[]{0, 0});
                boolean isMalicious = maliciousByName.getOrDefault(name, false);
                BasicDBObject row = new BasicDBObject();
                row.put("_type", "Tool");
                row.put("name", name);
                row.put("url", url);
                row.put("method", method);
                row.put("apiCollectionId", stiId.getInt("apiCollectionId", -1));
                row.put("description", "");
                row.put("riskScore", info[0]);
                row.put("riskLevel", isMalicious ? "critical" : null);
                row.put("isMalicious", isMalicious);
                row.put("hasPrivilegedAccess", privilegedByName.getOrDefault(name, false));
                row.put("riskDescription", riskDescByName.getOrDefault(name, ""));
                row.put("params", new ArrayList<>());
                row.put("violations", (int) info[1]);
                row.put("_serverType", "Server".equals(bucketType));
                rows.add(row);
            }

            // ---- Connected MCP servers — already known/cheap, no re-derivation ----
            if (mcpServerNames != null) {
                // These are a DIFFERENT set of collections than this agent's own `ids`/`collectionById`
                // above (the MCP server's own collections), so its description needs its own small,
                // separately-scoped query rather than reusing collectionById.
                Set<Integer> mcpCollectionIdSet = new HashSet<>();
                if (mcpServerCollectionIds != null) {
                    for (List<Integer> v : mcpServerCollectionIds.values()) {
                        if (v != null) mcpCollectionIdSet.addAll(v);
                    }
                }
                Map<Integer, ApiCollection> mcpCollectionById = new HashMap<>();
                if (!mcpCollectionIdSet.isEmpty()) {
                    List<ApiCollection> mcpCollections = ApiCollectionsDao.dashboardReads.findAll(
                            Filters.in(Constants.ID, new ArrayList<>(mcpCollectionIdSet)),
                            Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.DESCRIPTION, ApiCollection.TAGS_STRING));
                    for (ApiCollection c : mcpCollections) mcpCollectionById.put(c.getId(), c);
                }

                Set<String> seen = new HashSet<>();
                for (String mcpName : mcpServerNames) {
                    if (StringUtils.isBlank(mcpName) || !seen.add(mcpName.toLowerCase(Locale.ROOT))) continue;
                    BasicDBObject row = new BasicDBObject();
                    List<Integer> mcpCollectionIds = mcpServerCollectionIds != null ? mcpServerCollectionIds.get(mcpName) : null;
                    // A local model server reported by the endpoint agent's port scan is an LLM, not an MCP server.
                    boolean localLlm = mcpCollectionIds != null && mcpCollectionIds.stream().map(mcpCollectionById::get)
                            .anyMatch(mc -> mc != null && AgenticObserveUtil.getTagValue(mc.getEnvType(), Constants.AKTO_LLM_APP_TAG) != null);
                    row.put("_type", localLlm ? "LLM" : "MCP Server");
                    row.put("name", mcpName);
                    row.put("endpoint", mcpName);
                    row.put("toolCount", 0);
                    row.put("collectionIds", mcpCollectionIds != null ? mcpCollectionIds : Collections.emptyList());
                    String description = resolveGroupDescription(mcpCollectionIds, mcpCollectionById, mcpName);
                    if (StringUtils.isNotBlank(description)) row.put("description", description);
                    rows.add(row);
                }
            }

            // ---- Installed plugins — already known/cheap (GroupSummary.pluginNames' reverse link
            // from classifyAllGroups' plugin fan-out), no re-derivation. Same shape as MCP servers
            // above: this list has no per-plugin tools/traffic of its own, so clicking one just opens
            // that Plugin asset directly (AgentComponentsView's handleListRowClick _type dispatch)
            // rather than a drill-down view like AgentMcpToolsView.
            if (pluginNames != null) {
                Set<String> seenPlugins = new HashSet<>();
                for (String pluginKey : pluginNames) {
                    // pluginKey is "<pluginName>|<ownerKeyOrCollectionId>" — the compound identity
                    // classifyAllGroups now keys plugin groups by (see the "figma on claude AND
                    // copilot" case this disambiguates); split off just the display name here.
                    if (StringUtils.isBlank(pluginKey) || !seenPlugins.add(pluginKey.toLowerCase(Locale.ROOT))) continue;
                    int sep = pluginKey.indexOf('|');
                    String displayName = sep > 0 ? pluginKey.substring(0, sep) : pluginKey;
                    BasicDBObject row = new BasicDBObject();
                    row.put("_type", "Plugin");
                    row.put("name", displayName);
                    row.put("rawName", pluginKey);
                    rows.add(row);
                }
            }

            if (StringUtils.isNotBlank(queryValue)) {
                String q = queryValue.toLowerCase(Locale.ROOT);
                rows.removeIf(r -> {
                    Object n = r.get("name");
                    return n == null || !n.toString().toLowerCase(Locale.ROOT).contains(q);
                });
            }

            Comparator<BasicDBObject> cmp = buildComponentComparator(sortKey);
            if (sortOrder < 0) cmp = cmp.reversed();
            rows.sort(cmp);

            int total = rows.size();
            int effectiveLimit = limit > 0 ? Math.min(limit, 500) : 20;
            int from = Math.max(0, skip);
            int to = Math.min(rows.size(), from + effectiveLimit);
            List<BasicDBObject> page = from < to ? rows.subList(from, to) : Collections.emptyList();

            response.put("components", page);
            response.put("total", total);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic components page: " + e.getMessage());
            addActionError("Error fetching agentic components page: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // ---- fetchComponentContent ----
    @Setter private String componentKind; // "skill" | "agent"
    @Setter private String componentName; // raw name as in the /skills/<name> or /agents/<name> url
    @Setter private Integer hintCollectionId; // collection the component row was attributed to — tried first, alone

    /**
     * Markdown (and, for skills, evidence) of ONE skill or plugin-bundled agent, found server-side in
     * one query across the asset's collections instead of the browser fetching every collection's
     * api_info and sample data in turn (see ComponentContentService). Request ids are narrowed to the
     * collections this user may see. Response: {found:false} when no collection holds it (a real
     * "no content"), versus a 422 when the lookup itself failed.
     */
    public String fetchComponentContent() {
        response = new BasicDBObject();
        long startedAt = System.currentTimeMillis();
        try {
            ComponentContentService.Kind kind = ComponentContentService.Kind.fromString(componentKind);
            if (kind == null || StringUtils.isBlank(componentName)
                    || componentName.length() > ComponentContentService.MAX_NAME_LENGTH) {
                addActionError("componentKind (skill|agent) and a componentName of at most "
                        + ComponentContentService.MAX_NAME_LENGTH + " characters are required");
                return ERROR.toUpperCase();
            }
            if (apiCollectionIds == null || apiCollectionIds.size() > ComponentContentService.MAX_COLLECTION_IDS) {
                addActionError("apiCollectionIds is required, with at most "
                        + ComponentContentService.MAX_COLLECTION_IDS + " ids");
                return ERROR.toUpperCase();
            }

            List<Integer> allowed = new ArrayList<>(apiCollectionIds);
            List<Integer> restricted = ArgusCollectionScope.getRestrictedCollectionIds(getSUser());
            if (restricted != null) allowed.retainAll(new HashSet<>(restricted));

            BasicDBObject content = ComponentContentService.find(kind, componentName, hintCollectionId, allowed);
            response.put("found", content != null);
            if (content != null) response.putAll((Map<String, Object>) content);
            loggerMaker.infoAndAddToDb("fetchComponentContent kind=" + kind + " collections=" + allowed.size()
                    + " found=" + (content != null) + " durationMs=" + (System.currentTimeMillis() - startedAt));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("fetchComponentContent failed after "
                    + (System.currentTimeMillis() - startedAt) + "ms: " + e.getMessage());
            addActionError("Error fetching component content");
            return ERROR.toUpperCase();
        }
    }

    /**
     * One pass over every collection classifying it into agent/service/llm/skill groups — mirrors
     * groupCollectionsByAgent/Service/LLM/Skill in constants.js combined, including the agent-type
     * KNOWN_CLIENTS/alias resolution (McpClientRegistry) that the reverted first Stage 3 attempt
     * deliberately left client-side (see atlas-scale-test/DASHBOARD_OPTIMIZATION.md — leaving it out
     * is what made that attempt not a win, since agent groups cover ~98% of this account's
     * collections). Cheap: no per-device breakdown here, see buildDevicesForGroup.
     */
    // Per-scope cache of (findAll + classifyAllGroups) — shared by fetchAgenticAssetsSummary,
    // fetchAgenticAssetsStats and fetchAgenticAssetDetail, the 3 callers that each independently
    // re-ran this same O(N) pass over EVERY collection in the account on EVERY request (every sort
    // click, filter change, tab switch, page turn, or asset open). Measured live on Atlas Scale Test
    // (25,890 collections): findAll ~1-3s, but classifyAllGroups alone took 30s+ under concurrent
    // load (multiple tabs/requests all recomputing this at once, contending for CPU) — this is what
    // actually made fetchAgenticAssetsSummary take 13-17s for a ~5KB response.
    // ConcurrentHashMap.compute() holds its per-key lock for the whole remapping call, so concurrent
    // requests for the same scope serialize onto one recompute instead of each redoing the full
    // pass (the "thundering herd" that made the live numbers above so much worse than a single
    // isolated call) — different accounts don't block each other.
    // TTL is deliberately short (not the 45-minute style of ApiCollectionsAction's one-hardcoded-
    // account cache): traffic/risk/sensitive inputs are themselves already frontend-cached for ~2
    // minutes, and newly-discovered assets only need to show up within a similarly short window, not
    // instantly — this just eliminates the redundant recompute across the handful of calls one
    // page-load/interactive session naturally makes within that window.
    private static final long CLASSIFICATION_CACHE_TTL_MS = 60_000L;
    private static final Map<String, ClassificationCacheEntry> classificationCache = new ConcurrentHashMap<>();

    private static final class ClassificationCacheEntry {
        final List<ApiCollection> collections;
        final Map<String, GroupSummary> groups;
        final long builtAt;
        ClassificationCacheEntry(List<ApiCollection> collections, Map<String, GroupSummary> groups, long builtAt) {
            this.collections = collections;
            this.groups = groups;
            this.builtAt = builtAt;
        }
    }

    // Entries are only ever overwritten on that same account's next miss, never proactively evicted
    // — over a long server uptime with many distinct accounts, stale entries for accounts nobody
    // revisits would otherwise sit in memory forever. Piggybacks a cheap sweep onto the (already
    // slow-path) rebuild rather than running a separate background thread for it.
    private static final int CLASSIFICATION_CACHE_SWEEP_THRESHOLD = 50;

    // Fallback for fetchAgenticAssetsSummary/Stats only: use the client-supplied map if present, else compute it here via ApiCollectionsAction so the client no longer has to fetch+re-POST it.
    private static final class ScopedMapCacheEntry<V> {
        final Map<String, V> map;
        final long builtAt;
        ScopedMapCacheEntry(Map<String, V> map, long builtAt) {
            this.map = map;
            this.builtAt = builtAt;
        }
    }
    private static final Map<String, ScopedMapCacheEntry<Integer>> trafficMapFallbackCache = new ConcurrentHashMap<>();
    private static final Map<String, ScopedMapCacheEntry<Double>> riskScoreMapFallbackCache = new ConcurrentHashMap<>();
    // Both account-scoped, not RBAC-scoped: module_info/agent_users have no per-user view to leak.
    private static final Map<String, ScopedMapCacheEntry<String>> usernameMapFallbackCache = new ConcurrentHashMap<>();
    private static final Map<String, ScopedMapCacheEntry<List<Map<String, String>>>> tagsByUsernameFallbackCache = new ConcurrentHashMap<>();
    private static final Map<String, ScopedMapCacheEntry<Map<String, String>>> deviceMetadataMapFallbackCache = new ConcurrentHashMap<>();
    private static final Map<String, ScopedMapCacheEntry<Integer>> userAnalysisFlatMapFallbackCache = new ConcurrentHashMap<>();

    // Both underlying DAO calls RBAC-scope by (userId, accountId) — keyed on accountId alone, one user's restricted view would leak into another's.
    private static String scopedCacheKey() {
        return Context.accountId.get() + "_" + Context.userId.get();
    }

    // Account-scoped cache key, unlike scopedCacheKey()'s RBAC-scoped traffic/risk maps.
    private static String accountCacheKey() {
        return String.valueOf(Context.accountId.get());
    }

    private Map<String, Integer> getOrComputeTrafficMap() {
        if (trafficMap != null && !trafficMap.isEmpty()) return trafficMap;
        String key = scopedCacheKey();
        long now = System.currentTimeMillis();
        ScopedMapCacheEntry<Integer> existing = trafficMapFallbackCache.get(key);
        if (existing != null && (now - existing.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
            return existing.map;
        }
        if (trafficMapFallbackCache.size() > CLASSIFICATION_CACHE_SWEEP_THRESHOLD) {
            trafficMapFallbackCache.entrySet().removeIf(e -> (now - e.getValue().builtAt) > CLASSIFICATION_CACHE_TTL_MS * 10);
        }
        // compute() serializes concurrent misses for the same key instead of each racing to Mongo.
        return trafficMapFallbackCache.compute(key, (k, cached) -> {
            long recheckNow = System.currentTimeMillis();
            if (cached != null && (recheckNow - cached.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
                return cached;
            }
            try {
                ApiCollectionsAction apiCollectionsAction = new ApiCollectionsAction();
                apiCollectionsAction.fetchLastSeenInfoInCollections();
                Map<Integer, Integer> raw = apiCollectionsAction.getLastTrafficSeenMap();
                Map<String, Integer> result = new HashMap<>();
                if (raw != null) raw.forEach((id, ts) -> result.put(String.valueOf(id), ts));
                return new ScopedMapCacheEntry<>(result, recheckNow);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Failed computing traffic map server-side for agentic assets", LogDb.DASHBOARD);
                return cached != null ? cached : new ScopedMapCacheEntry<>(Collections.emptyMap(), recheckNow);
            }
        }).map;
    }

    private Map<String, Double> getOrComputeRiskScoreMap() {
        if (riskScoreMap != null && !riskScoreMap.isEmpty()) return riskScoreMap;
        String key = scopedCacheKey();
        long now = System.currentTimeMillis();
        ScopedMapCacheEntry<Double> existing = riskScoreMapFallbackCache.get(key);
        if (existing != null && (now - existing.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
            return existing.map;
        }
        if (riskScoreMapFallbackCache.size() > CLASSIFICATION_CACHE_SWEEP_THRESHOLD) {
            riskScoreMapFallbackCache.entrySet().removeIf(e -> (now - e.getValue().builtAt) > CLASSIFICATION_CACHE_TTL_MS * 10);
        }
        return riskScoreMapFallbackCache.compute(key, (k, cached) -> {
            long recheckNow = System.currentTimeMillis();
            if (cached != null && (recheckNow - cached.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
                return cached;
            }
            try {
                ApiCollectionsAction apiCollectionsAction = new ApiCollectionsAction();
                apiCollectionsAction.fetchRiskScoreInfo();
                Map<Integer, Double> raw = apiCollectionsAction.getRiskScoreOfCollectionsMap();
                Map<String, Double> result = new HashMap<>();
                if (raw != null) raw.forEach((id, score) -> result.put(String.valueOf(id), score));
                return new ScopedMapCacheEntry<>(result, recheckNow);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Failed computing risk score map server-side for agentic assets", LogDb.DASHBOARD);
                return cached != null ? cached : new ScopedMapCacheEntry<>(Collections.emptyMap(), recheckNow);
            }
        }).map;
    }

    // Shared TTL-cache read used by the two resolvers below; mirrors getOrComputeTrafficMap's shape.
    private static <V> Map<String, V> getOrComputeCachedMap(Map<String, ScopedMapCacheEntry<V>> cache, String key,
            Supplier<Map<String, V>> compute, String what) {
        long now = System.currentTimeMillis();
        ScopedMapCacheEntry<V> existing = cache.get(key);
        if (existing != null && (now - existing.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
            return existing.map;
        }
        if (cache.size() > CLASSIFICATION_CACHE_SWEEP_THRESHOLD) {
            cache.entrySet().removeIf(e -> (now - e.getValue().builtAt) > CLASSIFICATION_CACHE_TTL_MS * 10);
        }
        // compute() serializes concurrent misses for the same key instead of each racing to Mongo.
        return cache.compute(key, (k, cached) -> {
            long recheckNow = System.currentTimeMillis();
            if (cached != null && (recheckNow - cached.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
                return cached;
            }
            try {
                return new ScopedMapCacheEntry<>(compute.get(), recheckNow);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Failed computing " + what + " server-side for agentic assets", LogDb.DASHBOARD);
                return cached != null ? cached : new ScopedMapCacheEntry<>(Collections.emptyMap(), recheckNow);
            }
        }).map;
    }

    // Endpoint Shield hostname -> username, server-side so the client stops POSTing every device id.
    private Map<String, String> getOrComputeUsernameMap() {
        if (usernameMap != null && !usernameMap.isEmpty()) return usernameMap;
        return getOrComputeCachedMap(usernameMapFallbackCache, accountCacheKey(),
                () -> ModuleInfoDao.dashboardReads.fetchUsernameLookupMapForEndpointShield(), "username map");
    }

    // Username -> device tags, server-side so the client stops POSTing the account's identity list.
    private Map<String, List<Map<String, String>>> getOrComputeTagsByUsername() {
        if (tagsByUsername != null && !tagsByUsername.isEmpty()) return tagsByUsername;
        return getOrComputeCachedMap(tagsByUsernameFallbackCache, accountCacheKey(),
                () -> AgentUsersDao.dashboardReads.fetchDeviceTagsByUsername(), "tags-by-username map");
    }

    // deviceId -> {username, os, browserName}, server-side so the client stops POSTing device identities.
    private Map<String, Map<String, String>> getOrComputeDeviceMetadataMap() {
        if (deviceMetadataMap != null && !deviceMetadataMap.isEmpty()) return deviceMetadataMap;
        return getOrComputeCachedMap(deviceMetadataMapFallbackCache, accountCacheKey(),
                () -> ModuleInfoDao.dashboardReads.fetchDeviceMetadataMapForEndpointShield(), "device metadata map");
    }

    // "serviceId|deviceId" -> total tokens; keyed by time range too since this varies with the picker.
    private Map<String, Integer> getOrComputeUserAnalysisFlatMap() {
        if (userAnalysisFlatMap != null && !userAnalysisFlatMap.isEmpty()) return userAnalysisFlatMap;
        String key = accountCacheKey() + "_" + startTimestamp + "_" + endTimestamp;
        return getOrComputeCachedMap(userAnalysisFlatMapFallbackCache, key, this::buildUserAnalysisFlatMap, "user analysis map");
    }

    // Mirrors constants.js's buildUserAnalysisFlatMap; reuses EndpointShieldAgentAction for the ES-vs-counter branching.
    private Map<String, Integer> buildUserAnalysisFlatMap() {
        EndpointShieldAgentAction action = new EndpointShieldAgentAction();
        action.setStartTime(startTimestamp);
        action.setEndTime(endTimestamp);
        action.fetchUserAnalysisList();

        Map<String, Integer> result = new HashMap<>();
        List<UserAnalysisData> rows = action.getUserAnalysisList();
        if (rows == null) return result;
        for (UserAnalysisData row : rows) {
            if (row == null || row.getId() == null) continue;
            String serviceId = row.getId().getServiceId();
            String deviceId = row.getId().getDeviceId();
            if (StringUtils.isBlank(serviceId) || StringUtils.isBlank(deviceId)) continue;
            long total = row.getTotalInputTokens() + row.getTotalOutputTokens();
            if (total <= 0) continue;
            int capped = (int) Math.min(total, Integer.MAX_VALUE);
            result.put(serviceId + "|" + deviceId, capped);
            result.put(serviceId.toLowerCase(Locale.ROOT) + "|" + deviceId.toLowerCase(Locale.ROOT), capped);
        }
        return result;
    }

    // Called by ModuleInfoAction after a device-tag write so the edit shows on the next fetch, not after the TTL.
    public static void invalidateTagsByUsernameCache() {
        tagsByUsernameFallbackCache.remove(accountCacheKey());
    }

    private  ClassificationCacheEntry getOrBuildClassification(Map<String, Integer> traffic,
            Map<String, Double> risk, Map<String, List<String>> sensitive) {
        String cacheKey = scopedCacheKey() + "|" + Context.contextSource.get();
        long now = System.currentTimeMillis();
        ClassificationCacheEntry existing = classificationCache.get(cacheKey);
        if (existing != null && (now - existing.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
            return existing;
        }
        if (classificationCache.size() > CLASSIFICATION_CACHE_SWEEP_THRESHOLD) {
            classificationCache.entrySet().removeIf(e -> (now - e.getValue().builtAt) > CLASSIFICATION_CACHE_TTL_MS * 10);
        }
        return classificationCache.compute(cacheKey, (id, cached) -> {
            long recheckNow = System.currentTimeMillis();
            if (cached != null && (recheckNow - cached.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
                return cached;
            }
            long tStart = System.currentTimeMillis();
            List<ApiCollection> collections = AgenticAssetGrouping.fetchCollections(ApiCollectionsDao.dashboardReads, ApiInfoDao.dashboardReads);
            long tFindAll = System.currentTimeMillis();
            Map<String, GroupSummary> groups = classifyAllGroups(collections, traffic, risk, sensitive);
            long tClassify = System.currentTimeMillis();
            loggerMaker.warnAndAddToDb("[agenticClassificationCache] rebuilt: findAll=" + (tFindAll - tStart)
                    + "ms, classify=" + (tClassify - tFindAll) + "ms, collections=" + collections.size()
                    + ", groups=" + groups.size());
            return new ClassificationCacheEntry(collections, groups, tClassify);
        });
    }

    private static Comparator<GroupSummary> buildSummaryComparator(String key) {
        Comparator<GroupSummary> cmp;
        if ("name".equals(key)) {
            cmp = Comparator.comparing((GroupSummary g) -> g.name == null ? "" : g.name, String.CASE_INSENSITIVE_ORDER);
        } else if ("lastSeenEpoch".equals(key) || "lastSeen".equals(key)) {
            cmp = Comparator.comparingInt(g -> g.maxTrafficTimestamp);
        } else if ("endpointsCount".equals(key) || "deviceCount".equals(key)) {
            cmp = Comparator.comparingInt(g -> g.endpointIds.size());
        } else if ("skillCount".equals(key)) {
            cmp = Comparator.comparingInt(g -> g.skillNames.size());
        } else if ("pluginCount".equals(key)) {
            cmp = Comparator.comparingInt(g -> g.pluginNames.size());
        } else {
            cmp = Comparator.comparingDouble(g -> g.maxRiskScore);
        }
        return cmp;
    }

    @Setter
    private Map<String, Map<String, Integer>> hostCounts;

    @Getter
    private Map<String, Map<String, Integer>> collectionViolationCounts;

    // deviceServiceKey/isClaudeConfigHost moved to HostCollectionResolver, which now also owns
    // the exact/loose/claude-config join below — so any other caller needing "host -> collection
    // ids" (e.g. the Argus/AGENTIC insight providers) shares this implementation instead of a
    // second hand-copied matcher.

    /**
     * Attributes server-aggregated per-host violation severity counts (from
     * ThreatApiAction.fetchHostSeverityCounts, already fetched client-side and passed in as
     * hostCounts) to collection ids — the same exact/loose/claude-config three-tier join
     * agenticObserveApi.js's buildHostAttributionMaps/resolveHostToCollectionIds used to do
     * client-side, which required fetching every ApiCollection in the account (getAllCollectionsBasic,
     * ~19 fields/doc, several MB on large accounts) just to read two fields (id, hostName) off each
     * one. Ported here instead: loads only {id, hostName} for the join, runs entirely server-side, and
     * returns counts already keyed by collection id — the Agentic Assets page no longer needs the
     * account's collection list for this at all.
     */
    public String attributeViolationCountsToCollections() {
        collectionViolationCounts = new HashMap<>();
        long startedAt = System.currentTimeMillis();
        try {
            if (hostCounts != null) {
                // Caller supplied the per-host map (older client builds, or a caller that already holds it).
                if (!hostCounts.isEmpty()) {
                    collectionViolationCounts = attributeHostCountsToCollections(hostCounts);
                }
                return SUCCESS.toUpperCase();
            }
            // No map uploaded: fetch and attribute server-side for [startTimestamp, endTimestamp]. A
            // failure surfaces as an error (never as an empty map that reads as "no violations").
            collectionViolationCounts = getOrComputeViolationsByCollection();
            loggerMaker.infoAndAddToDb("attributeViolationCountsToCollections collections=" + collectionViolationCounts.size()
                    + " durationMs=" + (System.currentTimeMillis() - startedAt));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error attributing violation counts to collections after "
                    + (System.currentTimeMillis() - startedAt) + "ms: " + e.getMessage());
            addActionError(e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    private Map<String, Map<String, Integer>> attributeHostCountsToCollections(Map<String, Map<String, Integer>> byHost) {
        if (byHost == null || byHost.isEmpty()) return new HashMap<>();
        List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                Filters.empty(),
                Projections.include(Constants.ID, ApiCollection.HOST_NAME)
        );
        return attributeHostCounts(byHost, new HostCollectionResolver(collections));
    }

    // host -> {critical,high,medium,low} attributed to every collection id the host resolves to
    // (HostCollectionResolver's exact/loose/claude-config join), summed per collection id.
    static Map<String, Map<String, Integer>> attributeHostCounts(Map<String, Map<String, Integer>> byHost, HostCollectionResolver resolver) {
        Map<String, Map<String, Integer>> out = new HashMap<>();
        if (byHost == null) return out;
        for (Map.Entry<String, Map<String, Integer>> entry : byHost.entrySet()) {
            String host = entry.getKey();
            Map<String, Integer> counts = entry.getValue();
            if (host == null || counts == null) continue;

            List<Integer> ids = resolver.resolve(host);
            if (ids.isEmpty()) continue;

            for (Integer id : ids) {
                Map<String, Integer> agg = out.computeIfAbsent(String.valueOf(id), k -> {
                    Map<String, Integer> m = new HashMap<>();
                    m.put("critical", 0);
                    m.put("high", 0);
                    m.put("medium", 0);
                    m.put("low", 0);
                    return m;
                });
                agg.merge("critical", counts.getOrDefault("critical", 0), Integer::sum);
                agg.merge("high", counts.getOrDefault("high", 0), Integer::sum);
                agg.merge("medium", counts.getOrDefault("medium", 0), Integer::sum);
                agg.merge("low", counts.getOrDefault("low", 0), Integer::sum);
            }
        }
        return out;
    }

    // Per-host severity rows from the threat backend -> host -> counts. Hosts outside allowedHosts (a user
    // limited to specific collections) are dropped; allowedHosts == null means unrestricted. Rows of the same
    // host are summed.
    static Map<String, Map<String, Integer>> hostCountsFromRows(List<com.akto.action.threat_detection.HostSeverityCount> rows, Set<String> allowedHosts) {
        Map<String, Map<String, Integer>> byHost = new HashMap<>();
        for (com.akto.action.threat_detection.HostSeverityCount r : rows) {
            if (r.getHost() == null || (allowedHosts != null && !allowedHosts.contains(r.getHost()))) continue;
            Map<String, Integer> counts = byHost.computeIfAbsent(r.getHost(), h -> new HashMap<>());
            counts.merge("critical", r.getCritical(), Integer::sum);
            counts.merge("high", r.getHigh(), Integer::sum);
            counts.merge("medium", r.getMedium(), Integer::sum);
            counts.merge("low", r.getLow(), Integer::sum);
        }
        return byHost;
    }

    // ---- Server-side violations-by-collection (replaces the client uploading the account-wide per-host map) ----
    // Set by callers that want the per-row violation counts computed here for [startTimestamp, endTimestamp]
    // instead of uploading violationsByCollectionId (hundreds of KB to MBs on large accounts).
    @Setter private boolean attributeViolations;

    private static final long VIOLATIONS_BY_COLLECTION_TTL_MS = 60_000L;
    private static final int VIOLATIONS_BY_COLLECTION_MAX_ENTRIES = 200;
    // Window edges are bucketed so a client passing "now" doesn't create a cache entry per second; the
    // bucketed values are also what is queried, so a cached entry is exactly what its key says.
    private static final int VIOLATIONS_WINDOW_BUCKET_SECONDS = 60;
    private static final Map<String, ViolationsByCollectionEntry> violationsByCollectionCache = new ConcurrentHashMap<>();

    private static final class ViolationsByCollectionEntry {
        final Map<String, Map<String, Integer>> byCollection;
        final long builtAt;
        ViolationsByCollectionEntry(Map<String, Map<String, Integer>> byCollection, long builtAt) {
            this.byCollection = byCollection;
            this.builtAt = builtAt;
        }
    }

    private static int bucketWindowEdge(int ts) {
        return ts <= 0 ? 0 : ts - (ts % VIOLATIONS_WINDOW_BUCKET_SECONDS);
    }

    /**
     * collectionId (string) -> {critical,high,medium,low} for the request's window: per-host counts from the
     * threat backend (limited users only see their own hosts, as in ThreatApiAction.fetchHostSeverityCounts),
     * attributed with HostCollectionResolver. Cached briefly per account/scope/window; throws on a threat-backend
     * failure and never caches one.
     */
    private Map<String, Map<String, Integer>> getOrComputeViolationsByCollection() throws IOException {
        int start = bucketWindowEdge(startTimestamp);
        int end = bucketWindowEdge(endTimestamp);
        boolean limited = ArgusCollectionScope.isLimited(getSUser());
        String cacheKey = (limited ? scopedCacheKey() : accountCacheKey()) + "|" + start + "|" + end;
        long now = System.currentTimeMillis();
        ViolationsByCollectionEntry cached = violationsByCollectionCache.get(cacheKey);
        if (cached != null && (now - cached.builtAt) < VIOLATIONS_BY_COLLECTION_TTL_MS) {
            return cached.byCollection;
        }

        List<com.akto.action.threat_detection.HostSeverityCount> rows = fetchHostSeverityCountsOrThrow(start, end);
        Set<String> allowedHosts = ArgusCollectionScope.getRestrictedHosts(getSUser());
        Map<String, Map<String, Integer>> result = attributeHostCountsToCollections(hostCountsFromRows(rows, allowedHosts));

        if (violationsByCollectionCache.size() >= VIOLATIONS_BY_COLLECTION_MAX_ENTRIES) {
            violationsByCollectionCache.entrySet().removeIf(e -> (now - e.getValue().builtAt) >= VIOLATIONS_BY_COLLECTION_TTL_MS);
            if (violationsByCollectionCache.size() >= VIOLATIONS_BY_COLLECTION_MAX_ENTRIES) {
                violationsByCollectionCache.clear();
            }
        }
        violationsByCollectionCache.put(cacheKey, new ViolationsByCollectionEntry(result, now));
        return result;
    }

    /**
     * When the caller asked for server-side attribution (attributeViolations) and did not upload the map,
     * fills violationsByCollectionId from the server. On failure it is left unset (rows show no violation
     * data, as before) and the failure is logged and flagged on the response, never cached.
     */
    private void resolveViolationsByCollectionIfRequested() {
        if (violationsByCollectionId != null || !attributeViolations) return;
        try {
            violationsByCollectionId = getOrComputeViolationsByCollection();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Server-side violations by collection unavailable: " + e.getMessage());
            response.put("violationsUnavailable", true);
        }
    }

    // Sums an already-computed collectionId -> {critical,high,medium,low} map (from
    // attributeViolationCountsToCollections, fetched once account-wide and passed in as
    // violationsByCollectionId) over one row's own collectionIds. Returns null (not a zeroed object)
    // when the total is 0, matching the old client-side violationsForCollections' contract exactly.
    private static BasicDBObject sumViolationsForCollections(List<Integer> collectionIds, Map<String, Map<String, Integer>> violationsByCollectionId) {
        if (violationsByCollectionId == null || violationsByCollectionId.isEmpty()) return null;
        int critical = 0, high = 0, medium = 0, low = 0;
        for (Integer cid : collectionIds) {
            Map<String, Integer> v = violationsByCollectionId.get(String.valueOf(cid));
            if (v == null) continue;
            critical += v.getOrDefault("critical", 0);
            high += v.getOrDefault("high", 0);
            medium += v.getOrDefault("medium", 0);
            low += v.getOrDefault("low", 0);
        }
        if (critical + high + medium + low == 0) return null;
        BasicDBObject out = new BasicDBObject();
        out.put("critical", critical);
        out.put("high", high);
        out.put("medium", medium);
        out.put("low", low);
        return out;
    }
    // Total violation count for one group, used to make "violations" a real server-side sort key
    // (see fetchAgenticAssetsSummary's sortKey handling) instead of only a per-page display value.
    // Skill rows always sort as 0 here, matching the per-row "violations" field above which no
    // longer surfaces skill-name-keyed violations on this grid at all.
    private static int violationsTotalForGroup(GroupSummary g, Map<String, Map<String, Integer>> violationsByCollectionId, Map<String, Map<String, Integer>> skillViolationsByName) {
        if ("skill".equals(g.rowType)) return 0;
        BasicDBObject v = sumViolationsForCollections(g.collectionIds, violationsByCollectionId);
        if (v == null) return 0;
        return v.getInt("critical", 0) + v.getInt("high", 0) + v.getInt("medium", 0) + v.getInt("low", 0);
    }

    // Discovered tools per collection, account-wide, for the AI inventory's Tool capabilities column
    // and tool search. Read from api_info (one small record per endpoint, ids only) rather than
    // aggregating single_type_info, which holds a record per parameter. Cached like the skill data:
    // one read per TTL, not per page.
    private static final Map<String, ToolNamesCacheEntry> toolNamesCache = new ConcurrentHashMap<>();

    private static final class ToolNamesCacheEntry {
        final long builtAt = System.currentTimeMillis();
        // Agent hosts' built-in tools (/tool/*) and MCP servers' tool endpoints, kept apart because an
        // agent row's collections also carry its MCP servers' traffic.
        final Map<Integer, Set<String>> builtinTools = new HashMap<>();
        final Map<Integer, Set<String>> mcpTools = new HashMap<>();
    }

    private ToolNamesCacheEntry getOrBuildToolNames(Collection<GroupSummary> groups) {
        String cacheKey = ArgusCollectionScope.isLimited(getSUser()) ? scopedCacheKey() : accountCacheKey();
        ToolNamesCacheEntry existing = toolNamesCache.get(cacheKey);
        if (existing != null && (System.currentTimeMillis() - existing.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
            return existing;
        }
        return toolNamesCache.compute(cacheKey, (k, cached) -> {
            if (cached != null && (System.currentTimeMillis() - cached.builtAt) < CLASSIFICATION_CACHE_TTL_MS) {
                return cached;
            }
            ToolNamesCacheEntry entry = new ToolNamesCacheEntry();
            Set<Integer> collectionIds = new HashSet<>();
            for (GroupSummary g : groups) {
                if ("agent".equals(g.rowType) || "service".equals(g.rowType)) collectionIds.addAll(g.collectionIds);
            }
            if (collectionIds.isEmpty()) return entry;
            for (ApiInfo info : ApiInfoDao.dashboardReads.findAll(
                    Filters.in(SingleTypeInfo._COLLECTION_IDS, collectionIds), Projections.include(Constants.ID))) {
                if (info.getId() == null) continue;
                String url = info.getId().getUrl();
                int collectionId = info.getId().getApiCollectionId();
                if (url == null) continue;
                if (isAgentBuiltinToolUrl(url)) {
                    entry.builtinTools.computeIfAbsent(collectionId, c -> new TreeSet<>()).add(mcpDisplayName(url));
                } else if ("Tool".equals(bucketFromUrl(url)) && !isAgentLlmMessagesUrl(url)) {
                    entry.mcpTools.computeIfAbsent(collectionId, c -> new TreeSet<>()).add(mcpDisplayName(url));
                }
            }
            return entry;
        });
    }

    // Agent rows: their own built-in tools; MCP server rows: their tools; others have none.
    private static Set<String> toolNamesOf(GroupSummary g, ToolNamesCacheEntry tools) {
        Map<Integer, Set<String>> source = "agent".equals(g.rowType) ? tools.builtinTools
                : "service".equals(g.rowType) ? tools.mcpTools : null;
        Set<String> names = new TreeSet<>();
        if (source == null) return names;
        for (Integer id : g.collectionIds) {
            Set<String> s = source.get(id);
            if (s != null) names.addAll(s);
        }
        return names;
    }

    static final String APPROVAL_APPROVED = "Approved";
    static final String APPROVAL_UNAPPROVED = "Unapproved";
    static final String APPROVAL_BLOCKED = "Blocked";
    static final String APPROVAL_UNDER_REVIEW = "Under review";

    // Filter values the AI inventory's Tags and Risk columns accept besides the ones the grid lists itself.
    private static final String TAG_MALICIOUS_MCP_SERVER = "Malicious MCP Server";
    private static final String RISK_BAND_HIGH = "High risk";

    private static Set<Integer> maliciousServerCollectionIds(List<ApiCollection> collections) {
        Set<Integer> ids = new HashSet<>();
        for (ApiCollection c : collections) {
            if (InsightUtil.isMaliciousMcpServer(c)) ids.add(c.getId());
        }
        return ids;
    }

    // AI inventory tab of a row (keys; AgenticInventoryTable.jsx owns the labels).
    private static String inventoryCategory(GroupSummary g) {
        return AtlasCategory.inventoryCategory(g.clientType, g.groupKey);
    }

    // Audit type whose Allow/Block decisions apply to this row, or null when the row can't be approved.
    private static String approvalAuditType(GroupSummary g) {
        if ("service".equals(g.rowType)) return Constants.AKTO_MCP_SERVER_TAG;
        if ("llm".equals(g.rowType)) return Constants.AKTO_BROWSER_LLM_TAG;
        if ("agent".equals(g.rowType) && AgenticObserveUtil.CLIENT_TYPE_AI_AGENT.equals(g.clientType)) return Constants.AKTO_AI_AGENT_TAG;
        return null;
    }

    private static final class ApprovalState {
        int priority = Integer.MAX_VALUE;
        // browser-llm rows are updated by record id (updateLlmAuditData)
        final List<String> hexIds = new ArrayList<>();

        String status() {
            // Same collapse as AuditDataAction.collapseRemarksArr: an expired conditional shows as Rejected.
            if (priority == 0 || priority == 3) return APPROVAL_BLOCKED;
            if (priority == 1 || priority == 2) return APPROVAL_APPROVED;
            return priority == 4 ? APPROVAL_UNDER_REVIEW : APPROVAL_UNAPPROVED;
        }
    }

    /**
     * Approval state per approvable group (keyed by approvalAuditType + "|" + groupKey), from the same
     * mcp_audit_info records the Audit Data page shows. Groups with no record are absent (Unapproved).
     * mcp-server records are named bare, agent- or device+agent-prefixed ("mcp.notion.com",
     * "cursor.akto-docs", "<device>.cursor.akto-docs"), so they go to the longest groupKey they end
     * with, the same suffix rule updateAuditData's mcpServerForAllAgents uses.
     */
    private static Map<String, ApprovalState> fetchApprovalStates(List<GroupSummary> groups) {
        Map<String, Set<String>> keysByType = new HashMap<>();
        for (GroupSummary g : groups) {
            String type = approvalAuditType(g);
            if (type != null) keysByType.computeIfAbsent(type, k -> new HashSet<>()).add(g.groupKey);
        }
        Map<String, ApprovalState> states = new HashMap<>();
        if (keysByType.isEmpty()) return states;

        List<Bson> byType = new ArrayList<>();
        Set<String> serverKeys = keysByType.getOrDefault(Constants.AKTO_MCP_SERVER_TAG, Collections.emptySet());
        if (!serverKeys.isEmpty()) {
            Bson serverFilter = Filters.eq(McpAuditInfo.TYPE, Constants.AKTO_MCP_SERVER_TAG);
            if (Context.contextSource.get() != null) {
                serverFilter = Filters.and(serverFilter, Filters.or(
                        Filters.eq(McpAuditInfo.CONTEXT_SOURCE, Context.contextSource.get().name()),
                        Filters.exists(McpAuditInfo.CONTEXT_SOURCE, false)));
            }
            byType.add(serverFilter);
        }
        for (String type : Arrays.asList(Constants.AKTO_BROWSER_LLM_TAG, Constants.AKTO_AI_AGENT_TAG)) {
            Set<String> keys = keysByType.get(type);
            if (keys != null) byType.add(Filters.and(Filters.eq(McpAuditInfo.TYPE, type), Filters.in(McpAuditInfo.RESOURCE_NAME, keys)));
        }
        if (byType.isEmpty()) return states;

        long now = System.currentTimeMillis() / 1000L;
        List<McpAuditInfo> records = McpAuditInfoDao.dashboardReads.findAll(Filters.or(byType),
                Projections.include(McpAuditInfo.TYPE, McpAuditInfo.RESOURCE_NAME, McpAuditInfo.REMARKS, McpAuditInfo.APPROVAL_CONDITIONS));
        for (McpAuditInfo rec : records) {
            String name = rec.getResourceName();
            if (StringUtils.isBlank(name)) continue;
            String groupKey = Constants.AKTO_MCP_SERVER_TAG.equals(rec.getType()) ? longestSuffixKey(name, serverKeys) : name;
            if (groupKey == null) continue;
            ApprovalState state = states.computeIfAbsent(rec.getType() + "|" + groupKey, k -> new ApprovalState());
            state.priority = Math.min(state.priority, AuditDataAction.remarksPriority(rec.getRemarks(), rec.getApprovalConditions(), now));
            if (Constants.AKTO_BROWSER_LLM_TAG.equals(rec.getType()) && rec.getId() != null) state.hexIds.add(rec.getId().toHexString());
        }
        return states;
    }

    // "a.b.c" tries "a.b.c", then "b.c", then "c".
    private static String longestSuffixKey(String name, Set<String> keys) {
        for (String candidate = name; candidate != null; ) {
            if (keys.contains(candidate)) return candidate;
            int dot = candidate.indexOf('.');
            candidate = dot < 0 ? null : candidate.substring(dot + 1);
        }
        return null;
    }

    private static String approvalStatusOf(GroupSummary g, Map<String, ApprovalState> states) {
        String type = approvalAuditType(g);
        if (type == null) return null;
        ApprovalState state = states.get(type + "|" + g.groupKey);
        return state == null ? APPROVAL_UNAPPROVED : state.status();
    }

    /**
     * Paginated, sorted, searchable grouped-asset rows for the Agentic Assets "New Layout" table.
     * Builds lightweight summaries for every group (classifyAllGroups — one pass, no per-device
     * breakdown) so sort/search/pagination can run over the full ~800-group set cheaply, then does
     * the expensive per-device breakdown ONLY for the page being returned. Team breakdown and
     * AI-interaction totals stay client-side (need Endpoint Shield / user-analysis data this
     * endpoint doesn't touch), scoped to just this page's devices — see AgenticAssetsPage.jsx.
     */
    public String fetchAgenticAssetsSummary() {
        // Argus and Atlas asset page: newly found agents may match custom roles' rules
        RuleCollections.refreshInBackground(Context.accountId.get());
        response = new BasicDBObject();
        resolveViolationsByCollectionIfRequested();
        try {
            long tStart = System.currentTimeMillis();
            Map<String, Integer> traffic = getOrComputeTrafficMap();
            Map<String, Double> risk = getOrComputeRiskScoreMap();
            Map<String, List<String>> sensitive = sensitiveMap != null ? sensitiveMap : Collections.emptyMap();

            ClassificationCacheEntry cached = getOrBuildClassification(traffic, risk, sensitive);
            List<ApiCollection> collections = cached.collections;
            List<GroupSummary> all = new ArrayList<>(cached.groups.values());

            // Matches agenticPageBuilders.js's filterAssetsByLastSeen exactly — startTimestamp <= 0
            // means "all time" (no filter).
            if (startTimestamp > 0) {
                int end = endTimestamp > 0 ? endTimestamp : (int) (System.currentTimeMillis() / 1000);
                all.removeIf(g -> g.maxTrafficTimestamp < startTimestamp || g.maxTrafficTimestamp > end);
            }
            // Same "first seen" the Atlas Overview counts; a group with no known start is left out once a bound is set.
            if (firstSeenStart > 0) {
                all.removeIf(g -> g.minStartTs < firstSeenStart || (firstSeenEnd > 0 && g.minStartTs >= firstSeenEnd));
            }

            if (StringUtils.isNotBlank(queryValue)) {
                String q = queryValue.toLowerCase(Locale.ROOT);
                ToolNamesCacheEntry searchTools = aiInventory ? getOrBuildToolNames(cached.groups.values()) : null;
                all.removeIf(g -> {
                    if (g.name != null && g.name.toLowerCase(Locale.ROOT).contains(q)) return false;
                    if (searchTools != null) {
                        for (String t : toolNamesOf(g, searchTools)) if (t.toLowerCase(Locale.ROOT).contains(q)) return false;
                    }
                    return true;
                });
            }

            // Read fresh on every call (not part of the classification cache) so an Approve/Block shows immediately.
            Map<String, ApprovalState> approvalStates = aiInventory ? fetchApprovalStates(all) : Collections.emptyMap();

            // AG Grid column filters. "type" is a small fixed enum (AgenticObserveUtil.CLIENT_TYPE_*),
            // matched directly. "tags" mirrors AgenticAssetsPage.jsx's shapeRow tag derivation exactly
            // (an array-valued field — Set Filter semantics: match if ANY selected tag is present),
            // including the "Malicious Skill" branch, which reads maliciousSkillKeys from this same
            // class's own skill-data cache (getOrBuildSkillData) instead of requiring the client to
            // re-POST the whole account-wide set (measured 14,218 entries / ~500KB+ on Atlas Scale
            // Test — the single largest contributor to this endpoint's request payload).
            if (filters != null) {
                if (filters.containsKey("type")) {
                    Set<String> allowed = new HashSet<>(filters.get("type"));
                    all.removeIf(g -> !allowed.contains(g.clientType));
                }
                if (filters.containsKey("pluginStatus")) {
                    Set<String> allowed = new HashSet<>(filters.get("pluginStatus"));
                    all.removeIf(g -> {
                        String status = StringUtils.isBlank(g.pluginStatus) ? null
                                : "enabled".equalsIgnoreCase(g.pluginStatus) ? "enabled" : "disabled";
                        return status == null || !allowed.contains(status);
                    });
                }
                if (filters.containsKey("tags")) {
                    Set<String> allowedTags = new HashSet<>(filters.get("tags"));
                    Set<String> maliciousKeys = getOrBuildSkillData().maliciousSkillKeys;
                    Set<Integer> maliciousServers = allowedTags.contains(TAG_MALICIOUS_MCP_SERVER) ? maliciousServerCollectionIds(cached.collections) : Collections.<Integer>emptySet();
                    all.removeIf(g -> {
                        boolean isSkill = "skill".equals(g.rowType);
                        // Fan-out rows borrow their parent agent collection's flags, so suppress both.
                        boolean isFanout = isSkill || "plugin".equals(g.rowType);
                        Set<String> groupTags = new HashSet<>();
                        if (g.hasPersonalAccount && !isFanout) groupTags.add("Contains personal account");
                        if (g.hasLocalMcpServer && !isFanout) groupTags.add("Local MCP Server");
                        if (g.hasMisconfiguredConfig && !isFanout) groupTags.add("Misconfigured");
                        if (isSkill && StringUtils.isNotBlank(g.name)) {
                            String lname = g.name.toLowerCase(Locale.ROOT);
                            boolean malicious = g.collectionIds.stream()
                                    .anyMatch(cid -> maliciousKeys.contains(cid + "|" + lname));
                            if (malicious) groupTags.add("Malicious Skill");
                        }
                        if ("service".equals(g.rowType) && g.collectionIds.stream().anyMatch(maliciousServers::contains)) groupTags.add(TAG_MALICIOUS_MCP_SERVER);
                        return groupTags.stream().noneMatch(allowedTags::contains);
                    });
                }
                // "username" — a group matches if ANY of its member devices resolves (via the client's
                // Endpoint Shield usernameMap) to one of the selected usernames. Mirrors
                // resolveUsernameByDeviceId's use elsewhere in this class (e.g. fetchAgenticAssetDetail).
                if (filters.containsKey("username")) {
                    Set<String> allowedUsernames = new HashSet<>(filters.get("username"));
                    Map<String, String> resolveMap = getOrComputeUsernameMap();
                    all.removeIf(g -> g.endpointIds.stream()
                            .noneMatch(id -> allowedUsernames.contains(resolveUsernameByDeviceId(id, resolveMap))));
                }
                // "severity" — drives the Violations card's Critical/High/Medium/Low chips. Skill rows
                // never carry violations on this grid (see the row-loop's own comment below), so they
                // never match. Same "null when zero" contract as sumViolationsForCollections itself.
                if (filters.containsKey("severity")) {
                    Set<String> allowedSeverities = new HashSet<>(filters.get("severity"));
                    all.removeIf(g -> {
                        if ("skill".equals(g.rowType)) return true;
                        BasicDBObject v = sumViolationsForCollections(g.collectionIds, violationsByCollectionId);
                        if (v == null) return true;
                        return allowedSeverities.stream().noneMatch(s -> v.getInt(s, 0) > 0);
                    });
                }
                // "riskBand" — "High risk" keeps the rows at the Atlas Overview's high-risk score or above.
                if (filters.containsKey("riskBand") && filters.get("riskBand").contains(RISK_BAND_HIGH)) {
                    all.removeIf(g -> AgenticObserveUtil.roundRiskScore(g.maxRiskScore) < AtlasPeopleService.HIGH_RISK_SCORE);
                }
                // "approvalStatus" — Approved / Unapproved / Under review / Blocked; rows that can't be approved never match.
                if (filters.containsKey("approvalStatus")) {
                    Set<String> allowedStatuses = new HashSet<>(filters.get("approvalStatus"));
                    all.removeIf(g -> !allowedStatuses.contains(approvalStatusOf(g, approvalStates)));
                }
            }

            if (aiInventory) {
                Map<String, Integer> categoryCounts = new LinkedHashMap<>();
                categoryCounts.put("all", all.size());
                for (GroupSummary group : all) {
                    String category = inventoryCategory(group);
                    if (category != null) categoryCounts.merge(category, 1, Integer::sum);
                }
                response.put("categoryCounts", categoryCounts);
            }
            if (filters != null && filters.containsKey("category")) {
                Set<String> allowedCategories = new HashSet<>(filters.get("category"));
                all.removeIf(g -> !allowedCategories.contains(inventoryCategory(g)));
            }

            long total = all.size();

            // "violations" isn't a stored/indexed field on GroupSummary — it's derived from the
            // violationsByCollectionId/skillViolationsByName maps the client already fetched once at
            // mount (see fetchAgenticAssetsStats' identical routing) — so it needs its own branch here
            // rather than going through buildSummaryComparator, which only knows about GroupSummary's
            // own fields.
            Comparator<GroupSummary> cmp = "violations".equals(sortKey)
                    ? Comparator.comparingInt(g -> violationsTotalForGroup(g, violationsByCollectionId, skillViolationsByName))
                    : buildSummaryComparator(sortKey);
            if (sortOrder < 0) cmp = cmp.reversed();
            all.sort(cmp);

            int effectiveLimit = limit > 0 ? Math.min(limit, 500) : 50;
            int from = Math.max(0, skip);
            int to = Math.min(all.size(), from + effectiveLimit);
            List<GroupSummary> page = from < to ? all.subList(from, to) : Collections.emptyList();

            Map<Integer, ApiCollection> byId = new HashMap<>();
            for (ApiCollection c : collections) byId.put(c.getId(), c);

            Map<String, Integer> userAnalysis = getOrComputeUserAnalysisFlatMap();
            Map<String, String> usernameMap = getOrComputeUsernameMap();
            ToolNamesCacheEntry rowTools = aiInventory ? getOrBuildToolNames(cached.groups.values()) : null;
            SkillDataCacheEntry skillData = getOrBuildSkillData();
            Set<String> maliciousKeys = skillData.maliciousSkillKeys;
            // Risk-score tooltip factors: one aggregation for this page's winning collections only
            // (not all ~800 groups). Explains the endpoint that produced each row's max riskScore.
            Set<Integer> winningCollectionIds = new HashSet<>();
            for (GroupSummary g : page) {
                if (RiskScoreExplainer.isSetCollectionId(g.winningCollectionId)
                        && g.maxRiskScore > 0 && !"plugin".equals(g.rowType)) {
                    winningCollectionIds.add(g.winningCollectionId);
                }
            }
            RiskScoreExplainer.LoadResult winningApiInfos =
                    RiskScoreExplainer.loadHighestRiskApiInfoByCollectionResult(winningCollectionIds);
            Set<Integer> maliciousServerIds = maliciousServerCollectionIds(cached.collections);
            List<BasicDBObject> rowsOut = new ArrayList<>();
            for (GroupSummary g : page) {
                BasicDBObject row = g.toSummaryResponse();
                if (!winningApiInfos.unavailable
                        && !"plugin".equals(g.rowType)
                        && RiskScoreExplainer.isSetCollectionId(g.winningCollectionId)
                        && g.maxRiskScore > 0) {
                    ApiInfo winning = winningApiInfos.byCollection.get(g.winningCollectionId);
                    RiskScoreExplainer.putExplanationIfMatches(row, winning, g.maxRiskScore);
                }
                // devices itself is NOT sent (dropped in favor of the two small values actually
                // derived from it below) — a group with hundreds of member devices turned this into
                // the single biggest contributor to a 16MB response once hostNames/collectionIds were
                // fixed (see fetchAgenticAssetDetail, the lazy per-asset endpoint the Overview tab's
                // full device list — topology graph, etc. — now comes from instead).
                List<BasicDBObject> devices = buildDevicesForGroup(g, byId, traffic, risk, userAnalysis);
                // Only "agent" rows have their own token identity — service/llm/skill/plugin rows
                // would just redundantly echo whichever agent's tokens their hostname happens to embed.
                if ("agent".equals(g.rowType)) {
                    int aiInteractionsTotal = 0;
                    for (BasicDBObject d : devices) {
                        Object v = d.get("aiInteractions");
                        if (v instanceof Number) aiInteractionsTotal += ((Number) v).intValue();
                    }
                    if (aiInteractionsTotal > 0) row.put("aiInteractions", aiInteractionsTotal);
                }
                // Precomputed here (server already has g.collectionIds in memory) instead of sending
                // the raw collectionIds list to the browser just so it can do this same sum — see
                // toSummaryResponse()'s comment for why collectionIds/hostNames/etc. no longer appear
                // in this response at all.
                // Skill rows deliberately carry no "violations" here — same reasoning as the
                // "Top Assets with Violations" ranking above: skill-name-keyed violation counts
                // are a different signal (which skill got invoked during an attack) from this
                // grid's per-asset "how much trouble is this asset in" column, and mixing them in
                // made ~770 near-identical skill rows dominate a column meant for agents/devices/LLMs.
                BasicDBObject violations = "skill".equals(g.rowType)
                        ? null
                        : sumViolationsForCollections(g.collectionIds, violationsByCollectionId);
                if (violations != null) row.put("violations", violations);
                if ("service".equals(g.rowType) && g.collectionIds.stream().anyMatch(maliciousServerIds::contains)) row.put("isMalicious", true);
                // Misconfigured is an Agent/MCP-server-only concept (a bad tool/config setup on that
                // asset) — Skill rows never show it, regardless of any tag collision. isMalicious flags
                // skills (below) and, set above, MCP servers.
                if ("skill".equals(g.rowType) && StringUtils.isNotBlank(g.name)) {
                    String lname = g.name.toLowerCase(Locale.ROOT);
                    boolean malicious = g.collectionIds.stream().anyMatch(cid -> maliciousKeys.contains(cid + "|" + lname));
                    if (malicious) row.put("isMalicious", true);
                    // Every user's copy of the skill, each tag once
                    Set<String> skillTags = new TreeSet<>();
                    for (Integer cid : g.collectionIds) {
                        Set<String> tags = skillData.skillTagsByKey.get(cid + "|" + lname);
                        if (tags != null) skillTags.addAll(tags);
                    }
                    if (!skillTags.isEmpty()) row.put("skillTags", new ArrayList<>(skillTags));
                }
                // Plugin discovery carries no risk of its own, and g.maxRiskScore is the AGENT's —
                // showing it would mark every plugin on a risky agent as risky.
                if ("plugin".equals(g.rowType)) {
                    row.put("riskScore", null);
                    row.remove("baseRiskScore");
                    row.remove("baseRiskScoreReason");
                }
                if (aiInventory) {
                    row.put("inventoryCategory", inventoryCategory(g));
                    // Discovered tool names, for the Tool capabilities column and the asset panel's tools list.
                    row.put("tools", new ArrayList<>(toolNamesOf(g, rowTools)));
                    Set<String> employees = new HashSet<>();
                    for (String id : g.endpointIds) {
                        String u = resolveUsernameByDeviceId(id, usernameMap);
                        if (StringUtils.isNotBlank(u) && !"-".equals(u)) employees.add(u.toLowerCase(Locale.ROOT));
                    }
                    row.put("employeesCount", employees.size());
                    String approvalStatus = approvalStatusOf(g, approvalStates);
                    if (approvalStatus != null) {
                        row.put("approvalStatus", approvalStatus);
                        ApprovalState state = approvalStates.get(approvalAuditType(g) + "|" + g.groupKey);
                        if ("llm".equals(g.rowType)) row.put("auditHexIds", state == null ? Collections.emptyList() : state.hexIds);
                    }
                }
                rowsOut.add(row);
            }
            loggerMaker.warnAndAddToDb("[fetchAgenticAssetsSummary-timing] TOTAL=" + (System.currentTimeMillis() - tStart)
                    + "ms, rows=" + rowsOut.size() + ", accountCollections=" + collections.size());

            // Current-page-only, same as fetchAgenticAssetEndpointsPage's distinctUsernames — the
            // client accumulates these across page turns to progressively populate the Username filter's
            // choices (see Endpoints.jsx's updateFilterChoicesIfChanged).
            Set<String> distinctUsernames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (GroupSummary g : page) {
                for (String id : g.endpointIds) {
                    String u = resolveUsernameByDeviceId(id, usernameMap);
                    if (StringUtils.isNotBlank(u) && !"-".equals(u)) distinctUsernames.add(u);
                }
            }
            response.put("distinctUsernames", new ArrayList<>(distinctUsernames));

            response.put("rows", rowsOut);
            response.put("total", total);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic assets summary: " + e.getMessage());
            addActionError("Error fetching agentic assets summary: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    @Setter private String groupKey;
    @Setter private String rowType;
    @Setter private List<String> groupKeys;

    @Getter private List<String> assetHostNames;
    @Getter private List<Integer> assetCollectionIds;
    // Same "self collection" description GroupSummary.toSummaryResponse() ships on the new-UI
    // summary rows — not included there for old-UI's dedicated AgenticAssetDevicesPage.jsx, which
    // never fetches the summary list and only ever calls this endpoint for its page title.
    @Getter private String assetDescription;
    // Count only, not the full name list — the only consumer is the Overview tab's topology graph,
    // which just needs a "N Skills" summary node (see AssetTopologyGraph.jsx). The actual skill
    // *names* are never read off this response: the Components tab's fetchAgenticComponentsPage
    // independently re-derives its own full skill listing straight from apiCollectionIds/STIs when
    // opened (see its own comment), so shipping g.skillNames here too was pure duplicate payload —
    // unlike assetMcpServers/assetHostNames below, which ARE consumed as real inputs downstream
    // (AgentComponentsView's Components-tab fetch and ViolationsTab's own query, respectively).
    @Getter private int assetSkillCount;
    // Agent rows only. Plugin-bundled agent definitions (/agents/<name>) the Components list shows as
    // "Agent" rows, counted so the tab badge matches that list.
    @Getter private int assetBundledAgentCount;
    // True when the skill/agent lookup failed: assetSkillCount/assetBundledAgentCount are then NOT
    // valid (they hold only what the classification already knew), and callers must show "unknown".
    @Getter private boolean assetSkillCountUnavailable;
    @Getter private List<String> assetPluginNames;
    @Getter private String assetPluginVersion;
    @Getter private String assetPluginScope;
    @Getter private String assetPluginStatus;
    @Getter private String assetPluginMarketplace;
    @Getter private String assetPluginParentAgent;
    // Service/LLM/Skill rows — which plugin bundled this component (AgenticObserveUtil.getOwningPluginName).
    @Getter private String assetOwningPluginName;
    // Plugin rows only — the MCP servers/skills this plugin bundles (reverse of assetOwningPluginName
    // above), so the plugin's own flyout can list what it brought in.
    @Getter private List<String> assetPluginMcpServers;
    @Getter private Map<String, List<Integer>> assetPluginMcpServerCollectionIds;
    @Getter private List<String> assetPluginSkills;
    @Getter private List<String> assetPluginAgents;
    @Getter private List<String> assetMcpServers;
    // Subset of assetMcpServers that are local model servers (llm-app tag).
    @Getter private List<String> assetLlmServers;
    @Getter private Map<String, List<Integer>> assetMcpServerCollectionIds;
    // Agent rows only — collectionIds of every plugin this agent owns (assetPluginNames' groups),
    // so the Components tab can search plugin-bundled skill content, not just the agent's own collection.
    @Getter private List<Integer> assetPluginCollectionIds;
    // Count + a small capped sample only, not the full per-device list — mirrors assetSkillCount's
    // reasoning above. The flyout's Devices tab never reads this at all (it independently calls the
    // server-paginated fetchAgenticAssetDevicesPage, scoped by assetCollectionIds); the Overview tab
    // only needs the count (a "Devices: N" stat) and one sample deviceId (a risk-factor deep link);
    // and the topology graph only ever rendered a handful of device nodes usefully anyway — one
    // ReactFlow node per device stopped making sense once a group had hundreds/thousands of members.
    // A group with 1000 devices turned assetDevices into ~260KB of a ~630KB response on its own.
    @Getter private int assetDeviceCount;
    @Getter private List<BasicDBObject> assetDeviceSample;
    @Getter private String assetTagKey;
    @Getter private List<String> assetRawTagValues;
    // Inline-topology summary for the flyout's Overview tab — computed here (scoped to just this
    // asset's own collectionIds, via the same ApiCollectionsDao.fetchEndpointsInCollection STI
    // aggregation fetchAgenticComponentsPage already uses) instead of the browser fetching raw STI
    // data itself (fetchApiInfosFromSTIs) and re-deriving these same three values client-side. Only
    // one of the two is ever populated: hasInlineLlm/inlineToolNames for AI Agent rows,
    // mcpComponentCount for MCP Server/LLM rows (Skill rows need neither).
    @Getter private boolean assetHasInlineLlm;
    @Getter private List<String> assetInlineToolNames;
    @Getter private int assetMcpComponentCount;
    // Asset-level risk badge next to "AI Agent - Cursor" on the legacy devices page.
    @Getter private Double assetRiskScore;
    @Getter private List<BasicDBObject> assetRiskScoreFactors;

    /**
     * Lazy per-asset detail — hostNames/collectionIds/skillCount/mcpServers/mcpServerCollectionIds/
     * devices for exactly ONE group (identified by groupKey+rowType, both already on every row
     * fetchAgenticAssetsSummary returns), fetched only when a user actually opens that asset's
     * flyout instead of being shipped for all 50 rows of every page (see toSummaryResponse()'s
     * comment, and fetchAgenticAssetsSummary's row-loop comment for the devices/groups/aiInteractions
     * split — together these are what used to make that response 16MB, mostly from raw per-device
     * breakdowns on rows with hundreds of member devices). Pays the same classifyAllGroups
     * full-account-scan cost fetchAgenticAssetsSummary already pays on every page turn (documented
     * tech debt, not made worse by this endpoint), just on-demand instead of on every list load.
     * trafficMap/riskScoreMap/userAnalysisFlatMap are the same account-wide maps already sent to
     * fetchAgenticAssetsSummary/fetchAgenticAssetDevicesPage — reused here for the same per-device
     * enrichment (risk score, last seen, AI interactions) the Overview tab's topology graph needs.
     * Ships skillCount rather than the full skill-name list (see assetSkillCount's own comment) —
     * the individual names aren't read by anything downstream of this response. Likewise ships
     * deviceCount + a small capped deviceSample rather than the full per-device list (see
     * assetDeviceCount/assetDeviceSample's own comment) — the Devices tab re-fetches its own
     * paginated device list and never reads this response's devices at all.
     */
    public String fetchAgenticAssetDetail() {
        response = new BasicDBObject();
        try {
            if (StringUtils.isBlank(groupKey) || StringUtils.isBlank(rowType)) {
                addActionError("groupKey and rowType are required");
                return ERROR.toUpperCase();
            }

            // Same server-side traffic/risk fallback as fetchAgenticAssetDevicesPage — a cold call
            // without client maps must not rebuild the shared classification cache with zeros.
            Map<String, Integer> traffic = getOrComputeTrafficMap();
            Map<String, Double> risk = getOrComputeRiskScoreMap();
            ClassificationCacheEntry cached = getOrBuildClassification(traffic, risk, Collections.emptyMap());
            List<ApiCollection> collections = cached.collections;
            GroupSummary g = cached.groups.get(rowType + "|" + groupKey);

            if (g == null) {
                assetHostNames = Collections.emptyList();
                assetCollectionIds = Collections.emptyList();
                assetDescription = null;
                assetSkillCount = 0;
                assetBundledAgentCount = 0;
                assetSkillCountUnavailable = false;
                assetPluginNames = Collections.emptyList();
                assetPluginVersion = null;
                assetPluginScope = null;
                assetPluginStatus = null;
                assetPluginMarketplace = null;
                assetPluginParentAgent = null;
                assetOwningPluginName = null;
                assetPluginMcpServers = Collections.emptyList();
                assetPluginMcpServerCollectionIds = Collections.emptyMap();
                assetPluginSkills = Collections.emptyList();
                assetPluginAgents = Collections.emptyList();
                assetMcpServers = Collections.emptyList();
                assetLlmServers = Collections.emptyList();
                assetMcpServerCollectionIds = Collections.emptyMap();
                assetPluginCollectionIds = Collections.emptyList();
                assetDeviceCount = 0;
                assetDeviceSample = Collections.emptyList();
                assetTagKey = null;
                assetRawTagValues = Collections.emptyList();
                assetHasInlineLlm = false;
                assetInlineToolNames = Collections.emptyList();
                assetMcpComponentCount = 0;
                assetRiskScore = null;
                assetRiskScoreFactors = Collections.emptyList();
                return SUCCESS.toUpperCase();
            }

            assetHostNames = new ArrayList<>(g.hostNames);
            assetCollectionIds = g.collectionIds;
            assetDescription = g.description();
            assetSkillCount = g.skillNames.size();
            assetBundledAgentCount = 0;
            assetSkillCountUnavailable = false;
            if ("skill".equals(g.rowType)) {
                // List shows skillScoreMap[name]; header must match that score/factors, not g.maxRiskScore.
                SkillDataCacheEntry skillData = getOrBuildSkillData();
                Object skillScore = skillData.skillScoreMap.get(g.groupKey);
                if (skillScore instanceof Number && ((Number) skillScore).doubleValue() > 0) {
                    assetRiskScore = AgenticObserveUtil.roundRiskScore(((Number) skillScore).doubleValue());
                    Object factors = skillData.skillRiskScoreFactors.get(g.groupKey);
                    if (factors instanceof List) {
                        @SuppressWarnings("unchecked")
                        List<BasicDBObject> typed = (List<BasicDBObject>) factors;
                        assetRiskScoreFactors = typed;
                    } else {
                        assetRiskScoreFactors = Collections.emptyList();
                    }
                } else {
                    assetRiskScore = null;
                    assetRiskScoreFactors = Collections.emptyList();
                }
            } else if (g.maxRiskScore > 0
                    && RiskScoreExplainer.isSetCollectionId(g.winningCollectionId)
                    && !"plugin".equals(g.rowType)) {
                assetRiskScore = AgenticObserveUtil.roundRiskScore(g.maxRiskScore);
                RiskScoreExplainer.LoadResult winning =
                        RiskScoreExplainer.loadHighestRiskApiInfoByCollectionResult(
                                Collections.singleton(g.winningCollectionId));
                ApiInfo top = winning.unavailable ? null : winning.byCollection.get(g.winningCollectionId);
                assetRiskScoreFactors = RiskScoreExplainer.factorsIfMatches(top, g.maxRiskScore);
            } else {
                assetRiskScore = null;
                assetRiskScoreFactors = Collections.emptyList();
            }
            assetPluginNames = new ArrayList<>(g.pluginNames);
            assetPluginVersion = g.pluginVersion;
            assetPluginScope = g.pluginScope;
            assetPluginStatus = g.pluginStatus;
            assetPluginMarketplace = g.pluginMarketplace;
            assetPluginParentAgent = g.pluginParentAgent;
            assetMcpServers = new ArrayList<>(g.serviceNames);
            assetLlmServers = new ArrayList<>(g.localLlmServers);
            assetMcpServerCollectionIds = new HashMap<>();
            for (Map.Entry<String, Set<Integer>> e : g.serviceCollectionIds.entrySet()) {
                assetMcpServerCollectionIds.put(e.getKey(), new ArrayList<>(e.getValue()));
            }
            assetTagKey = g.tagKey;
            assetRawTagValues = new ArrayList<>(g.rawTagValues);
            assetOwningPluginName = g.owningPluginName;

            Set<Integer> pluginCollectionIdsOut = new LinkedHashSet<>();
            for (String pluginKey : g.pluginNames) {
                GroupSummary pluginGroup = cached.groups.get("plugin|" + pluginKey);
                if (pluginGroup != null) pluginCollectionIdsOut.addAll(pluginGroup.collectionIds);
            }
            assetPluginCollectionIds = new ArrayList<>(pluginCollectionIdsOut);

            // Plugin rows only — reverse of assetOwningPluginName: which MCP servers/skills does
            // THIS plugin bundle. Servers are found by scanning already-classified "service"/"llm"
            // GroupSummary rows (never raw collections) for one whose own collection carries this
            // plugin's plugin-name tag — reusing classifyAllGroups' classification instead of
            // re-deriving it here is what keeps this from matching a plugin-name tag that landed on
            // an unrelated collection (e.g. a shared agent collection carrying stale plugin-name
            // tags from an older, since-fixed ingestion bug — see plugin-tag-attribution-and-flyout.md).
            // Excluded by id (own collectionIds), not by isPluginCollection — a plugin can bundle a
            // server sharing its own name (tagPluginMCPServers then re-tags the plugin's own
            // collection), and plugin-name is still the honest owner there too.
            assetPluginMcpServers = Collections.emptyList();
            assetPluginMcpServerCollectionIds = Collections.emptyMap();
            assetPluginSkills = Collections.emptyList();
            assetPluginAgents = Collections.emptyList();

            Map<Integer, ApiCollection> byId = new HashMap<>();
            for (ApiCollection c : collections) byId.put(c.getId(), c);

            if ("plugin".equals(rowType)) {
                List<String> mcpServers = new ArrayList<>();
                Map<String, List<Integer>> mcpServerCollectionIdsOut = new HashMap<>();
                for (GroupSummary other : cached.groups.values()) {
                    if (!"service".equals(other.rowType) && !"llm".equals(other.rowType)) continue;
                    boolean ownedByThisPlugin = false;
                    for (Integer id : other.collectionIds) {

                        ApiCollection c = byId.get(id);
                        // Match by g.name (bare plugin name — a server's plugin-name tag never
                        // carries the owner-agent suffix), NOT groupKey, which is the compound
                        // "pluginName|ownerAgent" key since the same plugin name can be installed
                        // under multiple agents.
                        if (c != null && g.name.equals(AgenticObserveUtil.getOwningPluginName(c))) {
                            ownedByThisPlugin = true;
                            break;
                        }
                    }
                    if (ownedByThisPlugin) {
                        mcpServers.add(other.name);
                        mcpServerCollectionIdsOut.put(other.name, new ArrayList<>(other.collectionIds));
                    }
                }
                assetPluginMcpServers = mcpServers;
                assetPluginMcpServerCollectionIds = mcpServerCollectionIdsOut;
                if (!g.collectionIds.isEmpty()) {
                    List<ApiInfo> pluginApiInfos = ApiInfoDao.dashboardReads.findAll(Filters.in(SingleTypeInfo._COLLECTION_IDS, g.collectionIds));
                    Set<String> skillNames = new LinkedHashSet<>();
                    Set<String> agentNames = new LinkedHashSet<>();
                    for (ApiInfo info : pluginApiInfos) {
                        if (info.getId() == null) continue;
                        String skillName = skillNameFromUrl(info.getId().getUrl());
                        if (skillName != null) skillNames.add(skillName);
                        String agentName = agentNameFromUrl(info.getId().getUrl());
                        if (agentName != null) agentNames.add(agentName);
                    }
                    assetPluginSkills = new ArrayList<>(skillNames);
                    assetPluginAgents = new ArrayList<>(agentNames);
                }
            }

            Map<String, Integer> userAnalysis = getOrComputeUserAnalysisFlatMap();
            // Count comes from the same accumulateDevices() map buildDevicesForGroup uses internally —
            // that per-collection accumulation pass can't be skipped for the count either way, but we
            // avoid the more costly per-device toResponse()/serialization step for anything past the
            // small sample cap below (that's what actually bloated the payload, not the accumulation).
            Map<String, DeviceAcc> deviceAccs = accumulateDevices(g.collectionIds, byId, traffic, risk, userAnalysis);
            assetDeviceCount = deviceAccs.size();
            List<BasicDBObject> deviceSample = new ArrayList<>();
            int deviceSampleCap = 25;
            for (DeviceAcc d : deviceAccs.values()) {
                if (deviceSample.size() >= deviceSampleCap) break;
                deviceSample.add(d.toResponse());
            }
            assetDeviceSample = deviceSample;

            // Scoped to just THIS asset's own collectionIds (never account-wide) — same STI
            // aggregation fetchAgenticComponentsPage already runs when the Components tab opens, just
            // a cheap boolean/name-set pass over it instead of the full skill/tool/resource/prompt
            // breakdown. "agent" rows want hasInlineLlm/inlineToolNames; "service"/"llm" rows want
            // mcpComponentCount; "skill" rows need neither, so skip the query entirely for those.
            assetHasInlineLlm = false;
            assetInlineToolNames = Collections.emptyList();
            assetMcpComponentCount = 0;
            // "skill" and "plugin" rows want neither, so they skip the expensive STI query below.
            boolean wantsInlineTopology = "agent".equals(g.rowType);
            Set<String> stiSkillNames = new LinkedHashSet<>();
            boolean wantsComponentCount = "service".equals(g.rowType) || "llm".equals(g.rowType);
            if ((wantsInlineTopology || wantsComponentCount) && !g.collectionIds.isEmpty()) {
                List<BasicDBObject> stiRows = ApiCollectionsDao.fetchEndpointsInCollection(SingleTypeInfoDao.dashboardReads,
                        Filters.in(SingleTypeInfo._COLLECTION_IDS, g.collectionIds), 0, -1, DELTA_PERIOD_VALUE);
                if (wantsInlineTopology) {
                    boolean hasLlm = false;
                    Set<String> toolNames = new LinkedHashSet<>();
                    for (BasicDBObject sti : stiRows) {
                        Object idObj = sti.get("_id");
                        if (!(idObj instanceof BasicDBObject)) continue;
                        String url = ((BasicDBObject) idObj).getString("url");
                        if (isAgentLlmMessagesUrl(url)) hasLlm = true;
                        if (isAgentBuiltinToolUrl(url)) toolNames.add(mcpDisplayName(url));
                        String stiSkill = skillNameFromUrl(url);
                        if (stiSkill != null) stiSkillNames.add(stiSkill);
                    }
                    assetHasInlineLlm = hasLlm;
                    assetInlineToolNames = new ArrayList<>(toolNames);
                } else {
                    // Distinct Tool/Resource/Prompt names (Skill/Server buckets excluded) — mirrors
                    // buildMcpComponentsFromStis' tools+resources+prompts count, url-based fallback
                    // bucketing only (no apiInfo/audit — this is a count, not a detailed listing).
                    Set<String> componentKeys = new HashSet<>();
                    for (BasicDBObject sti : stiRows) {
                        Object idObj = sti.get("_id");
                        if (!(idObj instanceof BasicDBObject)) continue;
                        BasicDBObject stiId = (BasicDBObject) idObj;
                        String method = stiId.getString("method");
                        String url = stiId.getString("url");
                        if (method == null || url == null) continue;
                        String bucket = bucketFromUrl(url);
                        if ("Tool".equals(bucket) || "Resource".equals(bucket) || "Prompt".equals(bucket)) {
                            componentKeys.add(bucket + ":" + mcpDisplayName(url));
                        }
                    }
                    assetMcpComponentCount = componentKeys.size();
                }
            }

            if (wantsInlineTopology) {
                countSkillsAndBundledAgents(g, pluginCollectionIdsOut, stiSkillNames);
            }

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic asset detail: " + e.getMessage());
            addActionError("Error fetching agentic asset detail: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    /**
     * Sets assetSkillCount / assetBundledAgentCount for an agent row from the same sources the
     * Components list (fetchAgenticComponentsPage) builds its Skill and Agent rows from: the
     * classification's collection.skills, "/skills/&lt;name&gt;" and "/agents/&lt;name&gt;" api_info
     * entries across the agent's own AND its plugins' collections (the list is asked for both), and
     * STI. collection.skills alone missed every skill that only exists as api_info, so the badge read
     * 0 while the list showed skills. Only {_id} is read from api_info. On failure the counts are
     * flagged unavailable rather than left at the undercount.
     */
    private void countSkillsAndBundledAgents(GroupSummary g, Set<Integer> pluginCollectionIds, Set<String> stiSkillNames) {
        long startedAt = System.currentTimeMillis();
        try {
            Set<Integer> ids = new LinkedHashSet<>(g.collectionIds);
            ids.addAll(pluginCollectionIds);
            Set<String> skills = new LinkedHashSet<>(g.skillNames);
            skills.addAll(stiSkillNames);
            Set<String> agents = new LinkedHashSet<>();
            if (!ids.isEmpty()) {
                List<ApiInfo> infos = ApiInfoDao.dashboardReads.findAll(
                        Filters.and(
                                Filters.in(SingleTypeInfo._COLLECTION_IDS, ids),
                                Filters.or(Filters.regex(ApiInfo.ID_URL, "skills/"), Filters.regex(ApiInfo.ID_URL, "agents/"))),
                        Projections.include(Constants.ID));
                for (ApiInfo info : infos) {
                    if (info.getId() == null) continue;
                    String skill = skillNameFromUrl(info.getId().getUrl());
                    if (skill != null) skills.add(skill);
                    String agent = agentNameFromUrl(info.getId().getUrl());
                    if (agent != null) agents.add(agent);
                }
            }
            assetSkillCount = skills.size();
            assetBundledAgentCount = agents.size();
            loggerMaker.infoAndAddToDb("countSkillsAndBundledAgents group=" + g.groupKey + " collections=" + ids.size()
                    + " skills=" + assetSkillCount + " agents=" + assetBundledAgentCount
                    + " durationMs=" + (System.currentTimeMillis() - startedAt));
        } catch (Exception e) {
            assetSkillCountUnavailable = true;
            loggerMaker.errorAndAddToDb("countSkillsAndBundledAgents failed for group " + g.groupKey + " after "
                    + (System.currentTimeMillis() - startedAt) + "ms: " + e.getMessage());
        }
    }

    /**
     * Batch form of fetchAgenticAssetDetail, scoped to just the fields the device flyout's
     * context graph needs per agent (mcpServers/mcpServerCollectionIds/skillCount/pluginNames) —
     * a device can show 10+ AI Agents, and firing fetchAgenticAssetDetail once per agent means
     * that many concurrent requests just to draw one graph. getOrBuildClassification is called
     * once for the whole batch (not once per groupKey); every other rowType-specific branch in
     * fetchAgenticAssetDetail (plugin reverse-lookup, device sampling, inline topology) is left
     * out here since the device flyout graph doesn't use them.
     */
    public String fetchAgenticAssetDetailsBatch() {
        response = new BasicDBObject();
        Map<String, BasicDBObject> byGroupKey = new HashMap<>();
        try {
            if (groupKeys == null || groupKeys.isEmpty() || StringUtils.isBlank(rowType)) {
                response.put("detailsByGroupKey", byGroupKey);
                return SUCCESS.toUpperCase();
            }

            Map<String, Integer> traffic = trafficMap != null ? trafficMap : Collections.emptyMap();
            Map<String, Double> risk = riskScoreMap != null ? riskScoreMap : Collections.emptyMap();
            ClassificationCacheEntry cached = getOrBuildClassification(traffic, risk, Collections.emptyMap());
            Map<Integer, ApiCollection> byId = new HashMap<>();
            for (ApiCollection c : cached.collections) byId.put(c.getId(), c);

            for (String key : groupKeys) {
                GroupSummary g = cached.groups.get(rowType + "|" + key);
                BasicDBObject item = new BasicDBObject();
                if (g == null) {
                    item.put("mcpServers", Collections.emptyList());
                    item.put("mcpServerCollectionIds", Collections.emptyMap());
                    item.put("llmServers", Collections.emptyList());
                    item.put("skillCount", 0);
                    item.put("pluginNames", Collections.emptyList());
                } else {
                    item.put("mcpServers", new ArrayList<>(g.serviceNames));
                    Map<String, List<Integer>> serviceCollectionIdsOut = new HashMap<>();
                    // serviceNames is one flat set of everything linked to this agent, so callers
                    // can't tell an LLM from an MCP server on their own — split out the LLMs using
                    // the same classifier every other surface uses (buildDeviceChildren's row
                    // types, the flyout's own stat counts). Deliberately NOT a raw tag check: a
                    // gen-ai tag means AI Agent, not LLM, and an mcp-server tag outranks both.
                    List<String> llmServers = new ArrayList<>();
                    for (Map.Entry<String, Set<Integer>> e : g.serviceCollectionIds.entrySet()) {
                        serviceCollectionIdsOut.put(e.getKey(), new ArrayList<>(e.getValue()));
                        if (g.localLlmServers.contains(e.getKey())) {
                            llmServers.add(e.getKey());
                            continue;
                        }
                        for (Integer id : e.getValue()) {
                            ApiCollection c = byId.get(id);
                            if (c == null) continue;
                            if (AgenticObserveUtil.CLIENT_TYPE_LLM.equals(AgenticObserveUtil.getTypeFromCollection(c))) {
                                llmServers.add(e.getKey());
                                break;
                            }
                        }
                    }
                    item.put("mcpServerCollectionIds", serviceCollectionIdsOut);
                    item.put("llmServers", llmServers);
                    item.put("skillCount", g.skillNames.size());
                    item.put("pluginNames", new ArrayList<>(g.pluginNames));
                }
                byGroupKey.put(key, item);
            }

            response.put("detailsByGroupKey", byGroupKey);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic asset details batch: " + e.getMessage());
            addActionError("Error fetching agentic asset details batch: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    /**
     * Header-tile stats (asset counts by type) for the Agentic Assets page — same classification
     * pass as fetchAgenticAssetsSummary, aggregated rather than paginated. Violation totals stay
     * client-side (already cheap — see aggregateViolationCountsByCollectionId in constants.js,
     * proportional to the server-aggregated host-severity-count list, not to collection count).
     */
    public String fetchAgenticAssetsStats() {
        response = new BasicDBObject();
        resolveViolationsByCollectionIfRequested();
        try {
            long tStatsStart = System.currentTimeMillis();
            Map<String, Integer> traffic = getOrComputeTrafficMap();
            Map<String, Double> risk = getOrComputeRiskScoreMap();
            Map<String, Map<String, Integer>> violations = violationsByCollectionId != null ? violationsByCollectionId : Collections.emptyMap();

            // This endpoint doesn't send/read sensitiveMap (no "Sensitive data" breakdown on the
            // stats cards) — shares the classification cache with fetchAgenticAssetsSummary anyway,
            // so if THIS call happens to win the rebuild race, sensitiveTypes will be empty for every
            // group until the cache's short TTL naturally expires. Accepted as a minor, self-healing
            // edge case (see AgenticObserveAction.getOrBuildClassification's own doc) rather than
            // plumbing sensitiveMap through a card that never uses it.
            ClassificationCacheEntry cached = getOrBuildClassification(traffic, risk, Collections.emptyMap());
            List<ApiCollection> collections = cached.collections;
            Map<String, GroupSummary> groups = cached.groups;
            Collection<GroupSummary> counted = groups.values();
            if (startTimestamp > 0) {
                int end = endTimestamp > 0 ? endTimestamp : (int) (System.currentTimeMillis() / 1000);
                List<GroupSummary> filtered = new ArrayList<>(counted);
                filtered.removeIf(g -> g.maxTrafficTimestamp < startTimestamp || g.maxTrafficTimestamp > end);
                counted = filtered;
            }

            Map<String, Integer> countsByType = new LinkedHashMap<>();
            Map<String, Integer> countsByCategory = new LinkedHashMap<>();
            List<Integer> assetTs = new ArrayList<>();
            for (GroupSummary g : counted) {
                countsByType.merge(g.clientType, 1, Integer::sum);
                String category = inventoryCategory(g);
                if (category != null) countsByCategory.merge(category, 1, Integer::sum);
                assetTs.add(g.maxTrafficTimestamp);
            }
            response.put("totalAssets", counted.size());
            response.put("countsByType", countsByType);
            response.put("countsByCategory", countsByCategory);

            // Legacy Endpoints.jsx's "Total endpoints" summary card — unique device count across the
            // whole account (not deduped per-group, since one device can belong to several groups).
            // collections is already in memory for classification above; one more cheap pass.
            Set<String> allEndpointIds = new HashSet<>();
            for (ApiCollection c : collections) {
                if (c.isDeactivated()) continue;
                String endpointId = AgenticObserveUtil.extractEndpointId(c.getHostName());
                if (endpointId != null) allEndpointIds.add(endpointId);
            }
            response.put("totalEndpoints", allEndpointIds.size());

            // Asset-count trend for the "Agentic Assets" card — same buildWindowSlots/cumulativeCounts
            // pattern already used for Endpoints/Users-and-Devices; bucketing ~800 group timestamps is
            // cheap, no extra query. Mirrors the pre-rebuild client-side cumulativeByMonth(..., r =>
            // r.lastSeenEpoch, ...) exactly — bucketed by each asset's own last-traffic timestamp.
            int nowSec = (int) (System.currentTimeMillis() / 1000);
            int end = endTimestamp > 0 ? endTimestamp : nowSec;
            List<MonthSlot> slots = buildWindowSlots(startTimestamp, endTimestamp, earliestTs(assetTs));
            List<String> monthLabels = new ArrayList<>();
            for (MonthSlot s : slots) monthLabels.add(s.label);
            int[] assetCounts = cumulativeCounts(assetTs, slots, end);
            response.put("monthLabels", monthLabels);
            response.put("assetSparkline", assetCounts);
            response.put("assetDelta", windowDelta(assetCounts));

            // "Top Assets with Violations" ranking — per-group totals from the violationsByCollectionId
            // map the frontend already fetched once at mount (aggregateViolationCountsByCollectionId),
            // summed over each group's own collectionIds. No new data source; top-N of what's already
            // available. Computed before the trend fetches below so we know which 5 assets need one.
            // Skill rows are deliberately excluded from this specific ranking — it's meant to surface
            // which agent/device/LLM is attracting the most attacks (an actionable "which asset to
            // triage" leaderboard), and with ~770 skills per account, mixing in skill-name entries
            // (which have their own accurate count elsewhere — the grid row, the flyout) would drown
            // out the agent/device signal this widget exists to show.
            List<Map.Entry<GroupSummary, Integer>> violRanked = new ArrayList<>();
            for (GroupSummary g : groups.values()) {
                if ("skill".equals(g.rowType)) continue;
                int groupTotal = 0;
                for (Integer cid : g.collectionIds) {
                    Map<String, Integer> v = violations.get(String.valueOf(cid));
                    if (v == null) continue;
                    groupTotal += v.getOrDefault("critical", 0) + v.getOrDefault("high", 0)
                            + v.getOrDefault("medium", 0) + v.getOrDefault("low", 0);
                }
                if (groupTotal > 0) violRanked.add(new AbstractMap.SimpleEntry<>(g, groupTotal));
            }
            violRanked.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
            List<Map.Entry<GroupSummary, Integer>> topViolPage = violRanked.subList(0, Math.min(5, violRanked.size()));

            // Violations trend for the "Violations" card (overall) + one per top-5 asset, scoped via
            // host_filter — each is its own HTTP round-trip to the threat-detection-backend
            // (fetchViolationsMonthlyTotals), and these 6 calls were previously issued one after
            // another. That sequential chain — NOT classifyAllGroups, already cached above — is what
            // actually dominated this endpoint's latency (measured 8s+ on Atlas Scale Test even with a
            // warm classification cache). They're independent of each other, so fire them concurrently
            // and only pay the slowest one instead of the sum of all six.
            List<Integer> monthBoundaries = new ArrayList<>();
            for (MonthSlot s : slots) monthBoundaries.add(s.boundary);
            Future<List<Integer>> overallTrendFuture = VIOLATION_TREND_EXECUTOR.submit(Context.withContext(
                    Context.accountId.get(), Context.userId.get(), Context.contextSource.get(),
                    () -> fetchViolationsMonthlyTotals(startTimestamp, endTimestamp, monthBoundaries, null)));
            List<Future<List<Integer>>> topViolTrendFutures = new ArrayList<>();
            for (Map.Entry<GroupSummary, Integer> entry : topViolPage) {
                GroupSummary g = entry.getKey();
                topViolTrendFutures.add(VIOLATION_TREND_EXECUTOR.submit(Context.withContext(
                        Context.accountId.get(), Context.userId.get(), Context.contextSource.get(),
                        () -> fetchViolationsMonthlyTotals(
                                startTimestamp, endTimestamp, monthBoundaries, new ArrayList<>(g.hostNames)))));
            }

            List<Integer> monthlyViolations = overallTrendFuture.get();
            int[] violationsCounts = cumulativeFromMonthlyCounts(monthlyViolations, slots.size());
            response.put("violationsSparkline", violationsCounts);
            response.put("violationsDelta", windowDelta(violationsCounts));

            List<BasicDBObject> topViol = new ArrayList<>();
            for (int i = 0; i < topViolPage.size(); i++) {
                Map.Entry<GroupSummary, Integer> entry = topViolPage.get(i);
                GroupSummary g = entry.getKey();
                BasicDBObject row = new BasicDBObject();
                row.put("id", g.rowType + "-" + g.groupKey);
                row.put("name", g.name);
                row.put("type", g.clientType);
                row.put("violations", entry.getValue());
                List<Integer> assetMonthly = topViolTrendFutures.get(i).get();
                row.put("sparkline", cumulativeFromMonthlyCounts(assetMonthly, slots.size()));
                topViol.add(row);
            }
            response.put("topAssetsWithViolations", topViol);

            // "Top Used Applications" — per-group AI-interaction totals from userAnalysisFlatMap (see
            // constants.js's buildUserAnalysisFlatMap). UserAnalysisData's serviceId is a readable
            // client name ("claudecli", "codexcli", ...) matching the SECOND segment of the
            // collection's own hostname (<deviceId>.<serviceId>.<host>) — mirrors
            // analysisKeysForCollection's hostname-segment candidates, not module_info's own id/name
            // (which never actually matches UserAnalysisData's key scheme).
            Map<String, Integer> userAnalysis = getOrComputeUserAnalysisFlatMap();
            List<BasicDBObject> topApps = new ArrayList<>();
            for (GroupSummary g : groups.values()) {
                // Only "agent" rows get ranked here — same reasoning as the grid column above.
                if (!"agent".equals(g.rowType)) continue;
                int groupTotal = 0;
                Set<String> seenKeys = new HashSet<>();
                for (String hostName : g.hostNames) {
                    String[] parts = DOT_SPLIT.split(hostName);
                    if (parts.length < 2) continue;
                    String deviceId = parts[0];
                    List<String> candidates = new ArrayList<>();
                    candidates.add(parts[1]);
                    if (parts.length >= 3) candidates.add(String.join(".", Arrays.asList(parts).subList(2, parts.length)));
                    for (String serviceId : candidates) {
                        String key = serviceId + "|" + deviceId;
                        if (!seenKeys.add(key)) continue;
                        groupTotal += userAnalysis.getOrDefault(key, 0);
                    }
                }
                if (groupTotal > 0) {
                    BasicDBObject row = new BasicDBObject();
                    row.put("id", g.rowType + "-" + g.groupKey);
                    row.put("name", g.name);
                    row.put("type", g.clientType);
                    // Frontend maps this to assetTagValue to resolve a per-app icon (see shapeRow).
                    row.put("groupKey", g.groupKey);
                    row.put("aiInteractions", groupTotal);
                    topApps.add(row);
                }
            }
            topApps.sort((a, b) -> Integer.compare(b.getInt("aiInteractions"), a.getInt("aiInteractions")));
            response.put("topUsedApplications", topApps.subList(0, Math.min(5, topApps.size())));

            loggerMaker.warnAndAddToDb("[fetchAgenticAssetsStats-timing] TOTAL=" + (System.currentTimeMillis() - tStatsStart) + "ms");
            return SUCCESS.toUpperCase();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ERROR.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching agentic assets stats: " + e.getMessage());
            addActionError("Error fetching agentic assets stats: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // ==================== Server-side pagination for Users-and-Devices / Endpoints ====================
    // Mirrors constants.js's groupCollectionsByUser/groupCollectionsByDevice — same shared
    // accumulate/finalize shape as those two share (accumulateHostGroupedCollection/
    // finalizeHostGroupedRow), just one grouping key resolver (username vs deviceId) branching on
    // `groupBy`. Unlike Agentic Assets, sensitive-data (`sensitiveMap`) is load-bearing here — it's
    // an actual rendered column on this page, not dropped — so it's threaded through as an input map
    // the same way trafficMap/riskScoreMap already are (frontend keeps it cached, no new server-side
    // fetch needed).

    private static final Set<String> USERNAME_TAG_KEYS = new HashSet<>(Arrays.asList(
            "username", "user", "useremail", "employee", "employeeemail", "employeemail"
    ));

    // Mirrors endpointShieldHelper.js's findUsernameFromEnvTypeTags.
    private static String findUsernameFromEnvTypeTags(List<CollectionTags> envType) {
        if (envType == null) return null;
        for (CollectionTags tag : envType) {
            if (tag == null || StringUtils.isBlank(tag.getKeyName()) || StringUtils.isBlank(tag.getValue())) continue;
            String normalized = tag.getKeyName().toLowerCase(Locale.ROOT).replace(" ", "");
            if (USERNAME_TAG_KEYS.contains(normalized)) {
                String v = tag.getValue().trim();
                if (StringUtils.isNotBlank(v)) return v;
            }
        }
        return null;
    }

    // Mirrors endpointShieldHelper.js's getUsernameForCollection + getResolvedUsernameForCollection.
    // JS also tries collection.displayName/collection.name before falling back to hostname-derived
    // deviceId parsing — Java's ApiCollection has no displayName field for agentic collections, so
    // hostName (already the primary identifier used throughout this file) covers that tier too.
    private static String resolveUsername(String hostName, Map<String, String> usernameMap, List<CollectionTags> envType) {
        if (usernameMap != null && !usernameMap.isEmpty() && StringUtils.isNotBlank(hostName)) {
            String lower = hostName.toLowerCase(Locale.ROOT);
            String direct = usernameMap.get(lower);
            if (direct != null) return direct;

            String[] parts = DOT_SPLIT.split(lower);
            if (parts.length >= 1) {
                String deviceId = parts[0];
                String deviceIdKey = "__deviceId__" + deviceId;
                String viaDeviceId = usernameMap.get(deviceIdKey);
                if (viaDeviceId != null) return viaDeviceId;

                if (parts.length >= 3) {
                    StringBuilder serviceName = new StringBuilder(parts[2]);
                    for (int i = 3; i < parts.length; i++) serviceName.append('.').append(parts[i]);
                    String endpointShieldKey = deviceId + "." + serviceName;
                    String viaEndpointShieldKey = usernameMap.get(endpointShieldKey);
                    if (viaEndpointShieldKey != null) return viaEndpointShieldKey;
                }
            }
        }
        String fromTags = findUsernameFromEnvTypeTags(envType);
        return fromTags != null ? fromTags : "-";
    }

    // Cheap per-group accumulator for user/device rows — mirrors constants.js's
    // accumulateHostGroupedCollection + finalizeHostGroupedRow shape (shared by both grouping modes).
    private static final class HostGroupSummary {
        final String groupKey;
        String groupName;
        final Set<String> hostNames = new HashSet<>();
        final Set<String> clientTypes = new HashSet<>();
        final Set<String> sensitiveTypes = new HashSet<>();
        double maxRiskScore = 0;
        // Collection whose collRisk last raised maxRiskScore — for the risk-score tooltip factors.
        // 0 means none; hashed collection ids may be negative.
        int winningCollectionId;
        int maxTrafficTimestamp = 0;
        boolean hasPersonalAccount = false;
        boolean hasLocalMcpServer = false;
        boolean hasMisconfiguredConfig = false;
        // Generic device tags (AgenticUsers.deviceTags), resolved via this group's owner username.
        List<Map<String, String>> tags = Collections.emptyList();
        int nonSkillCollectionsCount = 0;
        // For the per-entity count badges. An entity is the hostname without its device prefix
        // (<agent>.<name>): the same MCP server under two agents is two, the same agent+server on two
        // devices is one. Keyed by type (getTypeFromCollection). Skills are counted by name alone
        // (uniqueSkillNames): agents that share a skills folder all report the same skills.
        final Map<String, Set<String>> entityKeysByType = new HashMap<>();
        final Set<String> uniqueSkillNames = new HashSet<>();
        final Set<String> uniquePluginNames = new HashSet<>();
        // Device-row extras (DeviceEndpoints only — null/zero when not populated, e.g. Users-and-Devices).
        String os = null;
        String username = "-";
        final int[] violations = new int[4]; // critical, high, medium, low

        HostGroupSummary(String groupKey) {
            this.groupKey = groupKey;
            this.groupName = groupKey;
        }

        void accumulate(ApiCollection c, String hostName, List<CollectionTags> envType, double collRisk,
                int collTraffic, List<String> sensitive, int[] collViolations) {
            hostNames.add(hostName);
            String category = AgenticObserveUtil.getTypeFromCollection(c);
            clientTypes.add(category);
            String entityKey = entityKeyWithoutDevice(hostName);
            entityKeysByType.computeIfAbsent(category, k -> new HashSet<>()).add(entityKey);
            if (!AgenticObserveUtil.CLIENT_TYPE_SKILL.equals(category)) nonSkillCollectionsCount++;
            if (c.getSkills() != null && !c.getSkills().isEmpty()) {
                clientTypes.add(AgenticObserveUtil.CLIENT_TYPE_SKILL);
                for (String s : c.getSkills()) {
                    if (StringUtils.isNotBlank(s)) uniqueSkillNames.add(s.toLowerCase(Locale.ROOT));
                }
            } else if (AgenticObserveUtil.CLIENT_TYPE_SKILL.equals(category)) {
                // A standalone skill collection is the skill itself
                String skillName = extractServiceNameForGrouping(hostName);
                if (StringUtils.isNotBlank(skillName)) uniqueSkillNames.add(skillName.toLowerCase(Locale.ROOT));
            }
            // Plugins have their own collection, so nonSkillCollectionsCount above already counted it —
            // this set is for the "N plugins" badge only, never added to the asset total.
            String pluginName = AgenticObserveUtil.getPluginName(c);
            if (pluginName != null) uniquePluginNames.add(pluginName.toLowerCase(Locale.ROOT));
            if (sensitive != null) sensitiveTypes.addAll(sensitive);
            if (collRisk > maxRiskScore) {
                maxRiskScore = collRisk;
                winningCollectionId = c.getId();
            }
            if (collTraffic > maxTrafficTimestamp) maxTrafficTimestamp = collTraffic;
            if (collViolations != null) {
                for (int i = 0; i < 4; i++) violations[i] += collViolations[i];
            }
            if (envType != null) {
                for (CollectionTags tag : envType) {
                    if (tag == null) continue;
                    String key = tag.getKeyName();
                    String value = tag.getValue();
                    if (("browser-llm-account-type".equals(key) || "login-user-email-type".equals(key)) && "personal".equals(value)) {
                        hasPersonalAccount = true;
                    }
                    if ("local-mcp-server".equals(key)) hasLocalMcpServer = true;
                    if ("misconfigured-config".equals(key) && "true".equals(value)) hasMisconfiguredConfig = true;
                }
            }
        }

        BasicDBObject toRow(boolean isUserGroup) {
            BasicDBObject row = new BasicDBObject();
            List<String> sortedTypes = new ArrayList<>(clientTypes);
            Collections.sort(sortedTypes);
            row.put("groupKey", groupKey);
            row.put("id", (isUserGroup ? "user-" : "device-") + groupKey.replaceAll("[^a-zA-Z0-9_.-]", "_"));
            row.put("groupName", groupName);
            row.put("rowType", "service"); // matches mcpClientHelper.js's ROW_TYPES.SERVICE
            row.put("inventoryScopeLabel", groupName);
            row.put("clientType", sortedTypes.isEmpty() ? "-" : String.join(", ", sortedTypes));
            row.put("hostNames", new ArrayList<>(hostNames));
            // Keep in sync with fetchUsersAndDevicesStats' own copy of this sum, or the header tile and
            // the rows below it disagree.
            row.put("endpointsCount", isUserGroup
                    ? nonSkillCollectionsCount + uniqueSkillNames.size()
                    : hostNames.size());
            row.put("sensitiveInRespTypes", new ArrayList<>(sensitiveTypes));
            row.put("riskScore", maxRiskScore);
            row.put("lastSeenEpoch", maxTrafficTimestamp);
            row.put("tags", tags);
            // Bare tag keys only — matches constants.js's buildTagFilterValues ("filtering is by
            // tag key only... regardless of value") so the Tags column's Set Filter/dropdown options
            // and this row's own filter-membership value stay derived the same way client- and
            // server-side.
            Set<String> tagKeys = new LinkedHashSet<>();
            for (Map<String, String> t : tags) {
                String k = t != null ? t.get(DeviceTag.KEY) : null;
                if (StringUtils.isNotBlank(k)) tagKeys.add(k);
            }
            row.put("tagFilterValues", new ArrayList<>(tagKeys));
            row.put("hasPersonalAccount", hasPersonalAccount);
            row.put("hasLocalMcpServer", hasLocalMcpServer);
            row.put("hasMisconfiguredConfig", hasMisconfiguredConfig);
            row.put("uniqueSkillNames", new ArrayList<>(uniqueSkillNames));
            row.put("uniquePluginNames", new ArrayList<>(uniquePluginNames));
            BasicDBObject countsByType = new BasicDBObject();
            entityKeysByType.forEach((type, keys) -> countsByType.put(type, keys.size()));
            row.put("countsByType", countsByType);
            row.put("os", os);
            row.put("username", username);
            BasicDBObject violationsObj = new BasicDBObject();
            violationsObj.put("critical", violations[0]);
            violationsObj.put("high", violations[1]);
            violationsObj.put("medium", violations[2]);
            violationsObj.put("low", violations[3]);
            row.put("violations", violationsObj);
            return row;
        }
    }

    // Mirrors agenticPageBuilders.js's mergeViolations — collViolations is {critical,high,medium,low}.
    private static int[] violationsArrayFor(String idStr, Map<String, Map<String, Integer>> violationsByCollectionId) {
        if (violationsByCollectionId == null) return null;
        Map<String, Integer> v = violationsByCollectionId.get(idStr);
        if (v == null) return null;
        return new int[]{
                v.getOrDefault("critical", 0), v.getOrDefault("high", 0),
                v.getOrDefault("medium", 0), v.getOrDefault("low", 0),
        };
    }


    private Map<String, HostGroupSummary> classifyHostGroupedRows(List<ApiCollection> collections, String groupBy,
            Map<String, Integer> traffic, Map<String, Double> risk, Map<String, List<String>> sensitive,
            Map<String, String> usernames,
            Map<String, Map<String, String>> deviceMeta, Map<String, Map<String, Integer>> violationsByCollectionId,
            boolean excludeConnectorIngested) {
        return classifyHostGroupedRows(collections, groupBy, traffic, risk, sensitive, usernames,
                deviceMeta, violationsByCollectionId, excludeConnectorIngested, Collections.emptyMap());
    }

    private Map<String, HostGroupSummary> classifyHostGroupedRows(List<ApiCollection> collections, String groupBy,
            Map<String, Integer> traffic, Map<String, Double> risk, Map<String, List<String>> sensitive,
            Map<String, String> usernames,
            Map<String, Map<String, String>> deviceMeta, Map<String, Map<String, Integer>> violationsByCollectionId,
            boolean excludeConnectorIngested, Map<String, List<Map<String, String>>> tagsByUser) {
        boolean isUserGroup = "user".equals(groupBy);
        Map<String, List<Map<String, String>>> tags = tagsByUser != null ? tagsByUser : Collections.emptyMap();
        Map<String, HostGroupSummary> groups = new LinkedHashMap<>();

        for (ApiCollection c : collections) {
            if (c == null || c.isDeactivated()) continue;
            String hostName = c.getHostName();
            if (StringUtils.isBlank(hostName)) continue;
            List<CollectionTags> envType = c.getEnvType();
            if (excludeConnectorIngested && isConnectorIngested(envType)) continue;

            String key;
            if (isUserGroup) {
                key = resolveUsername(hostName, usernames, envType);
                if (StringUtils.isBlank(key) || "-".equals(key)) continue;
            } else {
                key = AgenticObserveUtil.extractEndpointId(hostName);
                if (StringUtils.isBlank(key)) continue;
            }

            String idStr = String.valueOf(c.getId());
            Integer trafficVal = traffic.get(idStr);
            int collTraffic = trafficVal != null ? trafficVal : 0;
            Double riskVal = risk.get(idStr);
            double collRisk = riskVal != null ? riskVal : 0.0;
            List<String> sensitiveTypes = sensitive != null ? sensitive.get(idStr) : null;
            int[] collViolations = violationsArrayFor(idStr, violationsByCollectionId);

            final String fKey = key;
            HostGroupSummary g = groups.computeIfAbsent(key, k -> {
                HostGroupSummary gs = new HostGroupSummary(fKey);
                if (isUserGroup) {
                    gs.tags = tags.getOrDefault(fKey, Collections.emptyList());
                }
                if (!isUserGroup && deviceMeta != null) {
                    Map<String, String> meta = deviceMeta.get(fKey);
                    if (meta != null) {
                        gs.os = meta.get("os");
                        gs.username = StringUtils.isNotBlank(meta.get("username")) ? meta.get("username") : "-";
                    }
                }
                return gs;
            });
            // Endpoint Shield username resolution takes priority over the device-module fallback,
            // matching agenticPageBuilders.js's `resolvedUsername !== DEFAULT_VALUE ? resolvedUsername : mod.username`.
            if (!isUserGroup && "-".equals(g.username)) {
                String resolved = resolveUsername(hostName, usernames, envType);
                if (StringUtils.isNotBlank(resolved) && !"-".equals(resolved)) g.username = resolved;
            }
            // Device tags are the resolved owner's device tags (AgenticUsers.deviceTags is keyed by
            // username, not deviceId) — re-derive whenever the username above may have just changed.
            if (!isUserGroup && !"-".equals(g.username)) {
                g.tags = tags.getOrDefault(g.username, Collections.emptyList());
            }
            g.accumulate(c, hostName, envType, collRisk, collTraffic, sensitiveTypes, collViolations);
        }

        return groups;
    }

    private static Comparator<HostGroupSummary> buildHostGroupComparator(String key) {
        if ("name".equals(key) || "groupName".equals(key)) {
            return Comparator.comparing((HostGroupSummary g) -> g.groupName == null ? "" : g.groupName, String.CASE_INSENSITIVE_ORDER);
        } else if ("lastSeenEpoch".equals(key) || "lastSeen".equals(key)) {
            return Comparator.comparingInt(g -> g.maxTrafficTimestamp);
        } else if ("endpointsCount".equals(key)) {
            return Comparator.comparingInt(g -> g.hostNames.size());
        }
        return Comparator.comparingDouble(g -> g.maxRiskScore);
    }

    /**
     * Paginated, sorted, searchable user/device rows for Users-and-Devices ("old layout") and
     * Endpoints' device rows ("new layout"). Same lightweight-summary-first-then-slice shape as
     * fetchAgenticAssetsSummary. `groupBy` selects "user" or "device" grouping.
     */
    public String fetchUsersAndDevicesSummary() {
        response = new BasicDBObject();
        try {
            Map<String, Integer> traffic = trafficMap != null ? trafficMap : Collections.emptyMap();
            Map<String, Double> risk = riskScoreMap != null ? riskScoreMap : Collections.emptyMap();
            Map<String, List<String>> sensitive = sensitiveMap != null ? sensitiveMap : Collections.emptyMap();
            Map<String, String> usernames = getOrComputeUsernameMap();
            Map<String, List<Map<String, String>>> tagsByUser = getOrComputeTagsByUsername();

            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.empty(),
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING, ApiCollection.SKILLS, ApiCollection.START_TS)
            );
            AgenticObserveUtil.retainSkillsWithApiInfo(collections, ApiInfoDao.dashboardReads);

            Map<String, HostGroupSummary> groups = classifyHostGroupedRows(collections, groupBy, traffic, risk, sensitive, usernames, null, null, false, tagsByUser);
            List<HostGroupSummary> all = new ArrayList<>(groups.values());

            if (StringUtils.isNotBlank(queryValue)) {
                String q = queryValue.toLowerCase(Locale.ROOT);
                all.removeIf(g -> g.groupName == null || !g.groupName.toLowerCase(Locale.ROOT).contains(q));
            }

            // AG Grid column filters (agSetColumnFilter on "tags", agTextColumnFilter on "groupName")
            // — extractFilterModel (AgGridTable.jsx) keys these by colDef field name.
            if (filters != null) {
                List<String> nameFilter = filters.get("groupName");
                if (nameFilter != null && !nameFilter.isEmpty() && StringUtils.isNotBlank(nameFilter.get(0))) {
                    String q = nameFilter.get(0).toLowerCase(Locale.ROOT);
                    all.removeIf(g -> g.groupName == null || !g.groupName.toLowerCase(Locale.ROOT).contains(q));
                }
                // Devices tab's "User" filter (choices sourced from fetchUsersAndDevicesStats'
                // usernames list) — matches each device row's already-resolved owner username.
                List<String> usernameFilter = filters.get("username");
                if (usernameFilter != null && !usernameFilter.isEmpty()) {
                    Set<String> allowed = new HashSet<>(usernameFilter);
                    all.removeIf(g -> !allowed.contains(g.username));
                }
                // Generic device-tag filter — matches by tag KEY only (buildTagFilterValues'
                // semantics: "group" matches any row with a "group" tag, regardless of value).
                List<String> tagsFilter = filters.get("tags");
                if (tagsFilter != null && !tagsFilter.isEmpty()) {
                    Set<String> allowedKeys = new HashSet<>(tagsFilter);
                    all.removeIf(g -> g.tags.stream().noneMatch(t -> t != null && allowedKeys.contains(t.get(DeviceTag.KEY))));
                }
            }

            long total = all.size();

            Comparator<HostGroupSummary> cmp = buildHostGroupComparator(sortKey);
            if (sortOrder < 0) cmp = cmp.reversed();
            all.sort(cmp);

            int effectiveLimit = limit > 0 ? Math.min(limit, 500) : 50;
            int from = Math.max(0, skip);
            int to = Math.min(all.size(), from + effectiveLimit);
            List<HostGroupSummary> page = from < to ? all.subList(from, to) : Collections.emptyList();

            boolean isUserGroup = "user".equals(groupBy);
            Set<Integer> winningCollectionIds = new HashSet<>();
            for (HostGroupSummary g : page) {
                if (RiskScoreExplainer.isSetCollectionId(g.winningCollectionId) && g.maxRiskScore > 0) {
                    winningCollectionIds.add(g.winningCollectionId);
                }
            }
            RiskScoreExplainer.LoadResult winningApiInfos =
                    RiskScoreExplainer.loadHighestRiskApiInfoByCollectionResult(winningCollectionIds);
            List<BasicDBObject> rowsOut = new ArrayList<>();
            for (HostGroupSummary g : page) {
                BasicDBObject row = g.toRow(isUserGroup);
                if (!winningApiInfos.unavailable
                        && RiskScoreExplainer.isSetCollectionId(g.winningCollectionId)
                        && g.maxRiskScore > 0) {
                    ApiInfo winning = winningApiInfos.byCollection.get(g.winningCollectionId);
                    RiskScoreExplainer.putExplanationIfMatches(row, winning, g.maxRiskScore);
                }
                rowsOut.add(row);
            }

            response.put("rows", rowsOut);
            response.put("total", total);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching users and devices summary: " + e.getMessage());
            addActionError("Error fetching users and devices summary: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    /**
     * Tab-header counts ("Users (1234)" / "Devices (567)"), distinct device-tag keys for the Tags
     * filter/"Edit device tags" modal, and each tab's "Agentic assets" total (sum of endpointsCount
     * across every row — needs the full per-group classification, not just distinct-key counting, so
     * this calls classifyHostGroupedRows for both groupBy modes; same order of cost as
     * fetchUsersAndDevicesSummary itself, just without the pagination slice).
     */
    public String fetchUsersAndDevicesStats() {
        response = new BasicDBObject();
        try {
            Map<String, Integer> traffic = trafficMap != null ? trafficMap : Collections.emptyMap();
            Map<String, Double> risk = riskScoreMap != null ? riskScoreMap : Collections.emptyMap();
            Map<String, String> usernames = getOrComputeUsernameMap();
            Map<String, List<Map<String, String>>> tagsByUser = getOrComputeTagsByUsername();
            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.empty(),
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING, ApiCollection.SKILLS, ApiCollection.START_TS)
            );
            AgenticObserveUtil.retainSkillsWithApiInfo(collections, ApiInfoDao.dashboardReads);

            Map<String, HostGroupSummary> userGroups = classifyHostGroupedRows(collections, "user", traffic, risk,
                    Collections.emptyMap(), usernames, null, null, false, tagsByUser);
            Map<String, HostGroupSummary> deviceGroups = classifyHostGroupedRows(collections, "device", traffic, risk,
                    Collections.emptyMap(), usernames, null, null, false, tagsByUser);

            long usersAgenticAssetsTotal = 0;
            for (HostGroupSummary g : userGroups.values()) {
                // Mirrors HostGroupSummary.toRow's endpointsCount — change both together.
                usersAgenticAssetsTotal += g.nonSkillCollectionsCount + g.uniqueSkillNames.size();
            }
            long devicesAgenticAssetsTotal = 0;
            for (HostGroupSummary g : deviceGroups.values()) {
                devicesAgenticAssetsTotal += g.hostNames.size();
            }

            // Distinct device-owner usernames — feeds the Devices tab's "User" filter (GithubServerTable
            // choices, UsersAndDevices.jsx). deviceGroups already resolved each device's username
            // (Endpoint Shield first, device-module fallback), so this is free/complete, not a guess.
            Set<String> deviceUsernames = new HashSet<>();
            for (HostGroupSummary g : deviceGroups.values()) {
                if (StringUtils.isNotBlank(g.username) && !"-".equals(g.username)) deviceUsernames.add(g.username);
            }
            List<String> deviceUsernameList = new ArrayList<>(deviceUsernames);
            Collections.sort(deviceUsernameList);

            // Distinct device-tag keys across every known user/device — feeds the Tags column's Set
            // Filter dropdown (both tabs) and the "Edit device tags" modal's key autocomplete.
            Set<String> tagKeys = new TreeSet<>();
            for (HostGroupSummary g : userGroups.values()) {
                for (Map<String, String> t : g.tags) {
                    if (t != null && StringUtils.isNotBlank(t.get(DeviceTag.KEY))) tagKeys.add(t.get(DeviceTag.KEY));
                }
            }
            for (HostGroupSummary g : deviceGroups.values()) {
                for (Map<String, String> t : g.tags) {
                    if (t != null && StringUtils.isNotBlank(t.get(DeviceTag.KEY))) tagKeys.add(t.get(DeviceTag.KEY));
                }
            }

            response.put("usersCount", userGroups.size());
            response.put("devicesCount", deviceGroups.size());
            response.put("usersAgenticAssetsTotal", usersAgenticAssetsTotal);
            response.put("devicesAgenticAssetsTotal", devicesAgenticAssetsTotal);
            response.put("usernames", deviceUsernameList);
            response.put("tagKeys", new ArrayList<>(tagKeys));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching users and devices stats: " + e.getMessage());
            addActionError("Error fetching users and devices stats: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // ==================== Server-side tree pagination for Endpoints (DeviceEndpoints.jsx) ====================
    // Mirrors agenticPageBuilders.js's buildDeviceEndpointsPageData's two-level shape (device rows,
    // each with a small (device,service) child list) as an AG-Grid SSRM tree: top-level device rows
    // are paginated/sorted like classifyHostGroupedRows already does; a device's children are only
    // computed when that row is expanded (parentDeviceId set), scoped to just that device's
    // collections — never a full second pass over the whole account.

    // Sorts the flyout's own "Agentic Assets" tab / the main grid's tree-expand children rows —
    // reads riskScore/violations/skillCount straight off the row (buildDeviceChildren already
    // computed them), no separate lookup map needed.
    private static Comparator<BasicDBObject> buildDeviceChildComparator(String key) {
        if ("riskScore".equals(key)) {
            return Comparator.comparingDouble(r -> {
                Object v = r.get("riskScore");
                return v == null ? 0.0 : ((Number) v).doubleValue();
            });
        } else if ("violations".equals(key)) {
            return Comparator.comparingInt(r -> {
                Object v = r.get("violations");
                if (!(v instanceof BasicDBObject)) return 0;
                BasicDBObject vo = (BasicDBObject) v;
                return vo.getInt("critical", 0) + vo.getInt("high", 0) + vo.getInt("medium", 0) + vo.getInt("low", 0);
            });
        } else if ("skillCount".equals(key)) {
            return Comparator.comparingInt(r -> ((Number) r.getOrDefault("skillCount", 0)).intValue());
        } else if ("pluginCount".equals(key)) {
            return Comparator.comparingInt(r -> ((Number) r.getOrDefault("pluginCount", 0)).intValue());
        }
        return Comparator.comparing((BasicDBObject r) -> String.valueOf(r.get("endpoint")), String.CASE_INSENSITIVE_ORDER);
    }

    private static String toChildPathKey(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    // Mirrors agenticPageBuilders.js's child row shape within one device, grouped by service name
    // (toChildPathKey(extractServiceName(hostName))) rather than across the whole account.
    private BasicDBObject buildDeviceChildren(String deviceId, List<ApiCollection> collections,
            Map<String, Integer> traffic, Map<String, Double> risk, Map<String, Map<String, Integer>> violationsByCollection) {
        Map<String, BasicDBObject> children = new LinkedHashMap<>();
        Map<String, double[]> childRisk = new HashMap<>(); // pathKey -> {riskScore, lastTraffic}
        Map<String, int[]> childViolations = new HashMap<>();
        Map<String, Integer> childSkillCount = new HashMap<>();
        // Only ever read for a direct (non-agent) MCP Server row's own tools — an agent's linked
        // MCP servers get their collection ids from fetchAgenticAssetDetailsBatch instead.
        Map<String, Set<Integer>> childCollectionIds = new HashMap<>();
        // Plugins live in their own child row (own collection), not embedded in the agent's — so
        // "how many plugins does this agent have" is answered by matching sibling plugin children
        // under the same device to this agent's own owner tag (mcp-client/ai-agent value).
        Map<String, Integer> pluginCountByOwnerTag = new HashMap<>();
        Map<String, String> ownerTagByPathKey = new HashMap<>();
        Map<String, String> skillNameByKey = new LinkedHashMap<>();
        Map<String, Set<String>> skillOwnersByKey = new HashMap<>();
        Map<String, Integer> skillLastTraffic = new HashMap<>();

        for (ApiCollection c : collections) {
            if (c == null || c.isDeactivated()) continue;
            String hostName = c.getHostName();
            if (StringUtils.isBlank(hostName)) continue;
            List<CollectionTags> envType = c.getEnvType();
            if (isConnectorIngested(envType)) continue;
            if (!deviceId.equals(AgenticObserveUtil.extractEndpointId(hostName))) continue;

            String serviceName = extractServiceNameForGrouping(hostName);
            if (StringUtils.isBlank(serviceName)) serviceName = hostName;
            String pathKey = toChildPathKey(serviceName);
            if (StringUtils.isBlank(pathKey)) pathKey = "unknown";

            String idStr = String.valueOf(c.getId());
            Integer trafficVal = traffic.get(idStr);
            int collTraffic = trafficVal != null ? trafficVal : 0;
            Double riskVal = risk.get(idStr);
            double collRisk = riskVal != null ? riskVal : 0.0;
            int skillCount = c.getSkills() != null ? c.getSkills().size() : 0;

            final String fServiceName = serviceName;
            // getTypeFromCollection alone isn't enough here: it classifies purely off which type tags
            // are present, and a known client like claude-cli/cursor commonly carries ONLY an
            // mcp-client tag (no ai-agent/mcp-server/gen-ai tag of its own) — which getTypeFromCollection
            // falls through to its raw MCP Server default. Mirror classifyAllGroups' precedent of
            // checking the asset-owner tag through McpClientRegistry so a known client still resolves
            // to AI Agent (or SaaS Agent) instead.
            // But when the collection DOES carry its own definitive type tag (mcp-server/gen-ai/
            // browser-llm) — e.g. an Atlassian-hosted MCP server tagged mcp-client=kiroide to record
            // who it belongs to, or a client's own locally-hosted MCP sub-server (mcp-client=
            // claude-desktop + mcp-server=MCP Server) — that own tag wins instead, same as
            // findTypeTag's "mcp-server wins regardless of tag insertion order" rule. Otherwise this
            // row would show up mislabeled with the SERVER's name but the OWNER's agent type.
            boolean isPlugin = AgenticObserveUtil.isPluginCollection(c);
            CollectionTags assetTag = isPlugin ? null : AgenticObserveUtil.findAssetTag(c);
            boolean ownedByAgent = assetTag != null && StringUtils.isNotBlank(assetTag.getValue())
                    && !Constants.AKTO_BROWSER_LLM_AGENT_TAG.equals(assetTag.getKeyName())
                    && AgenticObserveUtil.findTypeTag(c) == null;
            String childType;
            if (isPlugin) {
                childType = AgenticObserveUtil.CLIENT_TYPE_PLUGIN;
            } else if (ownedByAgent) {
                String key = McpClientRegistry.resolveClientKey(assetTag.getValue());
                childType = AgenticObserveUtil.hasSaasAgentTag(c)
                        ? AgenticObserveUtil.CLIENT_TYPE_SAAS_AGENT
                        : McpClientRegistry.getAgentTypeFromValue(key);
            } else {
                childType = AgenticObserveUtil.getTypeFromCollection(c);
            }
            // Same key classifyAllGroups uses for "agent" GroupSummary rows (McpClientRegistry.
            // resolveClientKey off the asset tag, not this row's own rawServiceName/hostname
            // parsing) — lets the frontend look this agent up via fetchAgenticAssetDetailsBatch.
            final CollectionTags fAssetTag = AgenticObserveUtil.CLIENT_TYPE_AI_AGENT.equals(childType)
                    ? assetTag : null;
            BasicDBObject child = children.computeIfAbsent(pathKey, k -> {
                BasicDBObject row = new BasicDBObject();
                row.put("path", Arrays.asList(deviceId, k));
                row.put("id", "device-" + deviceId + "-" + k);
                row.put("endpoint", McpClientRegistry.formatDisplayName(fServiceName));
                row.put("rawServiceName", fServiceName);
                row.put("type", childType);
                if (fAssetTag != null && StringUtils.isNotBlank(fAssetTag.getValue())) {
                    row.put("groupKey", McpClientRegistry.resolveClientKey(fAssetTag.getValue()));
                    row.put("rowType", "agent");
                }
                return row;
            });
            double[] rt = childRisk.computeIfAbsent(pathKey, k -> new double[2]);
            if (collRisk > rt[0]) rt[0] = collRisk;
            if (collTraffic > rt[1]) rt[1] = collTraffic;
            childSkillCount.merge(pathKey, skillCount, Math::max);
            childCollectionIds.computeIfAbsent(pathKey, k -> new HashSet<>()).add(c.getId());
            if (AgenticObserveUtil.CLIENT_TYPE_AI_AGENT.equals(childType)) {
                CollectionTags ownerTag = AgenticObserveUtil.findAssetTag(c);
                if (ownerTag != null) ownerTagByPathKey.put(pathKey, ownerTag.getValue());
            }
            String pluginOwnerValue = AgenticObserveUtil.CLIENT_TYPE_PLUGIN.equals(childType)
                    ? (AgenticObserveUtil.findAssetTag(c) != null ? AgenticObserveUtil.findAssetTag(c).getValue() : null)
                    : null;
            if (pluginOwnerValue != null) {
                pluginCountByOwnerTag.merge(pluginOwnerValue, 1, Integer::sum);
            }
            int[] cv = violationsArrayFor(idStr, violationsByCollection);
            if (cv != null) {
                int[] acc = childViolations.computeIfAbsent(pathKey, k -> new int[4]);
                for (int i = 0; i < 4; i++) acc[i] += cv[i];
            }
            if (c.getSkills() != null) {
                for (String skill : c.getSkills()) {
                    if (StringUtils.isBlank(skill)) continue;
                    String skillKey = toChildPathKey(skill);
                    if (StringUtils.isBlank(skillKey)) continue;
                    skillNameByKey.putIfAbsent(skillKey, skill.trim());
                    skillOwnersByKey.computeIfAbsent(skillKey, k -> new LinkedHashSet<>()).add(child.getString("endpoint"));
                    skillLastTraffic.merge(skillKey, collTraffic, Math::max);
                }
            }
        }

        List<BasicDBObject> rows = new ArrayList<>();
        for (Map.Entry<String, BasicDBObject> e : children.entrySet()) {
            String pathKey = e.getKey();
            BasicDBObject row = e.getValue();
            double[] rt = childRisk.get(pathKey);
            row.put("riskScore", Math.round(rt[0] * 10) / 10.0);
            row.put("lastTrafficEpoch", (int) rt[1]);
            int skillCount = childSkillCount.getOrDefault(pathKey, 0);
            if (skillCount > 0) row.put("skillCount", skillCount);
            if ("MCP Server".equals(row.getString("type"))) {
                Set<Integer> ids = childCollectionIds.get(pathKey);
                if (ids != null && !ids.isEmpty()) row.put("collectionIds", new ArrayList<>(ids));
            }
            String ownerTagValue = ownerTagByPathKey.get(pathKey);
            int pluginCount = ownerTagValue != null ? pluginCountByOwnerTag.getOrDefault(ownerTagValue, 0) : 0;
            if (pluginCount > 0) row.put("pluginCount", pluginCount);
            int[] cv = childViolations.get(pathKey);
            BasicDBObject violationsObj = new BasicDBObject();
            violationsObj.put("critical", cv != null ? cv[0] : 0);
            violationsObj.put("high", cv != null ? cv[1] : 0);
            violationsObj.put("medium", cv != null ? cv[2] : 0);
            violationsObj.put("low", cv != null ? cv[3] : 0);
            row.put("violations", violationsObj);
            rows.add(row);
        }

        for (Map.Entry<String, String> e : skillNameByKey.entrySet()) {
            String skillKey = e.getKey();
            BasicDBObject standalone = children.get(skillKey);
            if (standalone != null && AgenticObserveUtil.CLIENT_TYPE_SKILL.equals(standalone.getString("type"))) continue;
            BasicDBObject row = new BasicDBObject();
            row.put("path", Arrays.asList(deviceId, "skill-" + skillKey));
            row.put("id", "device-" + deviceId + "-skill-" + skillKey);
            row.put("endpoint", formatComponentDisplayName(e.getValue()));
            row.put("rawServiceName", e.getValue());
            row.put("type", AgenticObserveUtil.CLIENT_TYPE_SKILL);
            row.put("skillOwners", new ArrayList<>(skillOwnersByKey.getOrDefault(skillKey, Collections.emptySet())));
            row.put("riskScore", 0.0);
            row.put("lastTrafficEpoch", skillLastTraffic.getOrDefault(skillKey, 0));
            BasicDBObject violationsObj = new BasicDBObject();
            violationsObj.put("critical", 0);
            violationsObj.put("high", 0);
            violationsObj.put("medium", 0);
            violationsObj.put("low", 0);
            row.put("violations", violationsObj);
            rows.add(row);
        }

        BasicDBObject out = new BasicDBObject();
        out.put("rows", rows);
        out.put("total", rows.size());
        return out;
    }

    /**
     * Paginated, sorted, searchable device rows (top level) for Endpoints' tree grid, or — when
     * `parentDeviceId` is set — that one device's (device,service) children. Mirrors
     * agenticPageBuilders.js's buildDeviceEndpointsPageData, split into a cheap top-level pass (like
     * classifyHostGroupedRows) plus an on-demand per-device children pass, matching how
     * fetchAgenticAssetsSummary only builds device breakdowns for the page actually returned.
     */
    public String fetchDeviceEndpointsSummary() {
        response = new BasicDBObject();
        resolveViolationsByCollectionIfRequested();
        try {
            Map<String, Integer> traffic = getOrComputeTrafficMap();
            Map<String, Double> risk = getOrComputeRiskScoreMap();
            Map<String, Map<String, String>> deviceMeta = getOrComputeDeviceMetadataMap();
            Map<String, String> usernames = getOrComputeUsernameMap();
            Map<String, Map<String, Integer>> violations = violationsByCollectionId != null ? violationsByCollectionId : Collections.emptyMap();
            Map<String, List<Map<String, String>>> tagsByUser = getOrComputeTagsByUsername();

            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.empty(),
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING, ApiCollection.SKILLS, ApiCollection.START_TS)
            );
            AgenticObserveUtil.retainSkillsWithApiInfo(collections, ApiInfoDao.dashboardReads);

            if (StringUtils.isNotBlank(parentDeviceId)) {
                BasicDBObject childrenResp = buildDeviceChildren(parentDeviceId, collections, traffic, risk, violations);
                @SuppressWarnings("unchecked")
                List<BasicDBObject> childRows = (List<BasicDBObject>) childrenResp.get("rows");

                if (StringUtils.isNotBlank(queryValue)) {
                    String q = queryValue.toLowerCase(Locale.ROOT);
                    childRows.removeIf(r -> {
                        Object name = r.get("endpoint");
                        return name == null || !name.toString().toLowerCase(Locale.ROOT).contains(q);
                    });
                }

                Comparator<BasicDBObject> cmp = buildDeviceChildComparator(sortKey);
                if (sortOrder < 0) cmp = cmp.reversed();
                childRows.sort(cmp);

                int childTotal = childRows.size();
                int effectiveLimit = limit > 0 ? Math.min(limit, 500) : 20;
                int from = Math.max(0, skip);
                int to = Math.min(childRows.size(), from + effectiveLimit);
                List<BasicDBObject> page = from < to ? childRows.subList(from, to) : Collections.emptyList();

                response.put("rows", page);
                response.put("total", childTotal);
                return SUCCESS.toUpperCase();
            }

            Map<String, HostGroupSummary> groups = classifyHostGroupedRows(collections, "device", traffic, risk,
                    Collections.emptyMap(), usernames, deviceMeta, violations, true, tagsByUser);
            List<HostGroupSummary> all = new ArrayList<>(groups.values());

            if (StringUtils.isNotBlank(queryValue)) {
                String q = queryValue.toLowerCase(Locale.ROOT);
                all.removeIf(g -> {
                    String name = StringUtils.isNotBlank(g.username) && !"-".equals(g.username) ? g.username : g.groupName;
                    return name == null || !name.toLowerCase(Locale.ROOT).contains(q);
                });
            }

            // AG Grid column filters (agSetColumnFilter on "os"/"tags") — extractFilterModel
            // (AgGridTable.jsx) keys these by colDef field name, matching DEVICE_COL_DEFS in
            // DeviceEndpoints.jsx. A key present with an empty list means the user unchecked every
            // value, which must match zero rows (real Set Filter semantics) — containsKey (not
            // null-and-nonempty) is what distinguishes that from "filter untouched".
            if (filters != null) {
                if (filters.containsKey("deviceId")) {
                    Set<String> allowed = new HashSet<>(filters.get("deviceId"));
                    all.removeIf(g -> !allowed.contains(g.groupKey));
                }
                if (filters.containsKey("os")) {
                    Set<String> allowed = new HashSet<>(filters.get("os"));
                    all.removeIf(g -> !allowed.contains(g.os));
                }
                if (filters.containsKey("tags")) {
                    Set<String> allowedKeys = new HashSet<>(filters.get("tags"));
                    all.removeIf(g -> g.tags.stream().noneMatch(t -> t != null && allowedKeys.contains(t.get(DeviceTag.KEY))));
                }
            }

            long total = all.size();

            Comparator<HostGroupSummary> cmp = buildHostGroupComparator(sortKey);
            if (sortOrder < 0) cmp = cmp.reversed();
            all.sort(cmp);

            int effectiveLimit = limit > 0 ? Math.min(limit, 500) : 50;
            int from = Math.max(0, skip);
            int to = Math.min(all.size(), from + effectiveLimit);
            List<HostGroupSummary> page = from < to ? all.subList(from, to) : Collections.emptyList();

            List<BasicDBObject> rowsOut = new ArrayList<>();
            for (HostGroupSummary g : page) {
                BasicDBObject row = g.toRow(false);
                row.put("path", Collections.singletonList(g.groupKey));
                row.put("deviceId", g.groupKey);
                rowsOut.add(row);
            }

            response.put("rows", rowsOut);
            response.put("total", total);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching device endpoints summary: " + e.getMessage());
            addActionError("Error fetching device endpoints summary: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // ==================== Endpoints header stats: trend charts, deltas, Browsers/Endpoints/Users ====================
    // Mirrors agenticPageBuilders.js's buildDeviceEndpointsPageData's summary section
    // (buildWindowSlots/cumulativeCounts/cumulativeByMonth/cumulativeSeriesByMonth) exactly, computed
    // server-side rather than client-side: bucketing ~26k collections' first-seen timestamps by month
    // is real O(n) work, and redoing it in the browser on every load would reintroduce a meaningful
    // chunk of the cost this whole rebuild moved off the client. Violations delta/sparkline (below,
    // deltaViolations/sparklines.violations) comes from fetchViolationsMonthlyTotals's cheap $bucket
    // aggregation on threat-detection-backend, not the raw up-to-100k-row event fetch — no full
    // violation history is pulled here.

    private static final String[] MONTH_ABBR = {"Jan","Feb","Mar","Apr","May","Jun","Jul","Aug","Sep","Oct","Nov","Dec"};

    public static final class MonthSlot {
        public final int boundary;
        public final String label;
        MonthSlot(int boundary, String label) { this.boundary = boundary; this.label = label; }
    }

    private static int monthStartEpoch(int year, int month0) {
        return (int) YearMonth.of(year, month0 + 1).atDay(1).atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
    }

    // Mirrors buildWindowSlots exactly: windowStart>0 spans [windowStart, windowEnd] months;
    // windowStart<=0 (all-time) anchors at the earliest data point (or 365 days back if none).
    public static List<MonthSlot> buildWindowSlots(int windowStart, int windowEnd, int dataMinTs) {
        int nowSec = (int) (System.currentTimeMillis() / 1000);
        int end = windowEnd > 0 ? windowEnd : nowSec;
        int startSec = windowStart > 0 ? windowStart : (dataMinTs > 0 ? dataMinTs : end - 365 * 86400);

        java.time.LocalDate startDate = Instant.ofEpochSecond(startSec).atZone(ZoneId.systemDefault()).toLocalDate();
        java.time.LocalDate endDate = Instant.ofEpochSecond(end).atZone(ZoneId.systemDefault()).toLocalDate();
        YearMonth startYm = YearMonth.from(startDate);
        YearMonth endYm = YearMonth.from(endDate);
        int numMonths = Math.max((int) startYm.until(endYm, java.time.temporal.ChronoUnit.MONTHS) + 1, 1);

        List<MonthSlot> slots = new ArrayList<>();
        for (int i = 0; i < numMonths; i++) {
            YearMonth ym = startYm.plusMonths(i);
            int boundary = monthStartEpoch(ym.getYear(), ym.getMonthValue() - 1);
            String label = MONTH_ABBR[ym.getMonthValue() - 1] + " '" + String.valueOf(ym.getYear()).substring(2);
            slots.add(new MonthSlot(boundary, label));
        }
        return slots;
    }

    // Mirrors cumulativeCounts: a true cumulative running total — items before the first slot seed
    // the baseline so the line ends at the true grand total, not just in-window additions.
    public static int[] cumulativeCounts(List<Integer> timestamps, List<MonthSlot> slots, int end) {
        int n = slots.size();
        int firstBoundary = slots.get(0).boundary;
        int baseline = 0;
        int[] perMonth = new int[n];
        for (Integer ts : timestamps) {
            if (ts == null || ts <= 0 || ts < firstBoundary) { baseline++; continue; }
            if (ts > end) continue;
            int idx = -1;
            for (int i = 0; i < n; i++) {
                if (ts >= slots.get(i).boundary) idx = i;
            }
            if (idx >= 0) perMonth[idx]++;
        }
        int[] counts = new int[n];
        int acc = baseline;
        for (int i = 0; i < n; i++) { acc += perMonth[i]; counts[i] = acc; }
        return counts;
    }

    public static int earliestTs(List<Integer> timestamps) {
        int min = Integer.MAX_VALUE;
        for (Integer ts : timestamps) if (ts != null && ts > 0 && ts < min) min = ts;
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private static int windowDelta(int[] counts) {
        if (counts == null || counts.length < 2) return 0;
        return Math.max(0, counts[counts.length - 1] - counts[0]);
    }

    // Running total from already-bucketed per-month counts (as opposed to cumulativeCounts, which
    // buckets raw per-item timestamps) — the threat-detection-backend does the bucketing, this just
    // accumulates it into the same cumulative-trend shape the other sparklines use.
    private static int[] cumulativeFromMonthlyCounts(List<Integer> monthlyCounts, int n) {
        int[] counts = new int[n];
        int acc = 0;
        for (int i = 0; i < n; i++) {
            acc += (monthlyCounts != null && i < monthlyCounts.size() && monthlyCounts.get(i) != null) ? monthlyCounts.get(i) : 0;
            counts[i] = acc;
        }
        return counts;
    }

    public String fetchDeviceEndpointsStats() {
        response = new BasicDBObject();
        try {
            Map<String, String> usernames = getOrComputeUsernameMap();
            Map<String, Map<String, String>> deviceMeta = getOrComputeDeviceMetadataMap();

            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.empty(),
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING, ApiCollection.START_TS)
            );

            // First-seen (earliest startTs) per device, and derived os/browser-only/username.
            Map<String, Integer> deviceFirstSeen = new HashMap<>();
            Map<String, String> deviceOs = new HashMap<>();
            Map<String, Boolean> deviceIsBrowserOnly = new HashMap<>();
            Map<String, String> deviceBrowser = new HashMap<>();
            Map<String, Integer> userFirstSeen = new HashMap<>();

            for (ApiCollection c : collections) {
                if (c == null || c.isDeactivated()) continue;
                String hostName = c.getHostName();
                if (StringUtils.isBlank(hostName)) continue;
                String deviceId = AgenticObserveUtil.extractEndpointId(hostName);
                if (StringUtils.isBlank(deviceId)) continue;
                int ts = c.getStartTs();

                Integer existing = deviceFirstSeen.get(deviceId);
                if (existing == null || ts < existing) {
                    deviceFirstSeen.put(deviceId, ts);
                    Map<String, String> meta = deviceMeta.get(deviceId);
                    String os = meta != null ? meta.get("os") : null;
                    String browserName = meta != null ? meta.get("browserName") : null;
                    deviceOs.put(deviceId, os);
                    boolean isBrowserOnly = StringUtils.isNotBlank(browserName);
                    deviceIsBrowserOnly.put(deviceId, isBrowserOnly);
                    if (isBrowserOnly) deviceBrowser.put(deviceId, browserName.toLowerCase(Locale.ROOT));
                }

                List<CollectionTags> envType = c.getEnvType();
                String username = resolveUsername(hostName, usernames, envType);
                if (StringUtils.isBlank(username) || "-".equals(username)) {
                    Map<String, String> meta = deviceMeta.get(deviceId);
                    username = meta != null ? meta.get("username") : null;
                }
                if (StringUtils.isNotBlank(username) && !"-".equals(username)) {
                    Integer existingUser = userFirstSeen.get(username);
                    if (existingUser == null || ts < existingUser) userFirstSeen.put(username, ts);
                }
            }

            List<String> endpointDeviceIds = new ArrayList<>();
            List<String> browserDeviceIds = new ArrayList<>();
            for (String devId : deviceFirstSeen.keySet()) {
                if (Boolean.TRUE.equals(deviceIsBrowserOnly.get(devId))) browserDeviceIds.add(devId);
                else endpointDeviceIds.add(devId);
            }

            List<Integer> endpointTs = new ArrayList<>();
            for (String d : endpointDeviceIds) endpointTs.add(deviceFirstSeen.get(d));
            List<Integer> browserTs = new ArrayList<>();
            for (String d : browserDeviceIds) browserTs.add(deviceFirstSeen.get(d));
            List<Integer> userTs = new ArrayList<>(userFirstSeen.values());

            List<Integer> macTs = new ArrayList<>(), winTs = new ArrayList<>(), linuxTs = new ArrayList<>(), unknownTs = new ArrayList<>();
            for (String d : endpointDeviceIds) {
                String os = deviceOs.get(d);
                int ts = deviceFirstSeen.get(d);
                if ("mac".equals(os)) macTs.add(ts);
                else if ("windows".equals(os)) winTs.add(ts);
                else if ("linux".equals(os)) linuxTs.add(ts);
                else unknownTs.add(ts);
            }
            List<Integer> chromeTs = new ArrayList<>(), firefoxTs = new ArrayList<>(), edgeTs = new ArrayList<>(), safariTs = new ArrayList<>();
            for (String d : browserDeviceIds) {
                String b = deviceBrowser.get(d);
                int ts = deviceFirstSeen.get(d);
                if ("chrome".equals(b)) chromeTs.add(ts);
                else if ("firefox".equals(b)) firefoxTs.add(ts);
                else if ("edge".equals(b)) edgeTs.add(ts);
                else if ("safari".equals(b)) safariTs.add(ts);
            }

            int nowSec = (int) (System.currentTimeMillis() / 1000);
            int end = endTimestamp > 0 ? endTimestamp : nowSec;
            List<Integer> allForMin = new ArrayList<>();
            allForMin.addAll(endpointTs); allForMin.addAll(browserTs); allForMin.addAll(userTs);
            int dataMin = earliestTs(allForMin);
            List<MonthSlot> slots = buildWindowSlots(startTimestamp, endTimestamp, dataMin);
            List<String> monthLabels = new ArrayList<>();
            for (MonthSlot s : slots) monthLabels.add(s.label);

            int[] macCounts = cumulativeCounts(macTs, slots, end);
            int[] winCounts = cumulativeCounts(winTs, slots, end);
            int[] linuxCounts = cumulativeCounts(linuxTs, slots, end);
            int[] unknownCounts = cumulativeCounts(unknownTs, slots, end);
            int[] chromeCounts = cumulativeCounts(chromeTs, slots, end);
            int[] firefoxCounts = cumulativeCounts(firefoxTs, slots, end);
            int[] edgeCounts = cumulativeCounts(edgeTs, slots, end);
            int[] safariCounts = cumulativeCounts(safariTs, slots, end);
            int[] endpointCounts = cumulativeCounts(endpointTs, slots, end);
            int[] browserCounts = cumulativeCounts(browserTs, slots, end);
            int[] userCounts = cumulativeCounts(userTs, slots, end);

            BasicDBObject osTrend = new BasicDBObject();
            osTrend.put("mac", macCounts); osTrend.put("windows", winCounts);
            osTrend.put("linux", linuxCounts); osTrend.put("unknown", unknownCounts);
            BasicDBObject browserTrend = new BasicDBObject();
            browserTrend.put("chrome", chromeCounts); browserTrend.put("firefox", firefoxCounts);
            browserTrend.put("edge", edgeCounts); browserTrend.put("safari", safariCounts);
            // Server-side $bucket aggregation in threat-detection-backend — one more cheap call, no
            // raw violation events fetched — mirrors the endpoint/browser/user trends above.
            List<Integer> monthBoundaries = new ArrayList<>();
            for (MonthSlot s : slots) monthBoundaries.add(s.boundary);
            List<Integer> monthlyViolations = fetchViolationsMonthlyTotals(startTimestamp, endTimestamp, monthBoundaries, null);
            int[] violationsCounts = cumulativeFromMonthlyCounts(monthlyViolations, slots.size());

            BasicDBObject sparklines = new BasicDBObject();
            sparklines.put("endpoints", endpointCounts); sparklines.put("browsers", browserCounts); sparklines.put("users", userCounts);
            sparklines.put("violations", violationsCounts);

            // Distinct device ids for the "Endpoint" column's Set Filter on DeviceEndpoints.jsx —
            // deviceFirstSeen.keySet() is the same extractEndpointId(hostName) grouping key the grid's
            // own rows use, so this is guaranteed complete/consistent (not an approximation), and free
            // since it's already computed above for the trend charts.
            List<String> deviceIds = new ArrayList<>(deviceFirstSeen.keySet());
            Collections.sort(deviceIds);

            response.put("deviceCount", endpointDeviceIds.size());
            response.put("browserDeviceCount", browserDeviceIds.size());
            response.put("totalUsers", userFirstSeen.size());
            response.put("deviceIds", deviceIds);
            response.put("monthLabels", monthLabels);
            response.put("osTrend", osTrend);
            response.put("browserTrend", browserTrend);
            response.put("sparklines", sparklines);
            response.put("deltaEndpoints", windowDelta(endpointCounts));
            response.put("deltaBrowsers", windowDelta(browserCounts));
            response.put("deltaUsers", windowDelta(userCounts));
            response.put("deltaViolations", windowDelta(violationsCounts));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching device endpoints stats: " + e.getMessage());
            addActionError("Error fetching device endpoints stats: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // Agentic assets' AI Agents as audit rows (resourceName = group key), the source of Audit Data -> AI Agents.
    public List<McpAuditInfo> fetchAiAgentAuditRows() {
        ClassificationCacheEntry cached = getOrBuildClassification(getOrComputeTrafficMap(), getOrComputeRiskScoreMap(), Collections.emptyMap());
        List<McpAuditInfo> rows = new ArrayList<>();
        for (GroupSummary g : cached.groups.values()) {
            if (!AgenticObserveUtil.CLIENT_TYPE_AI_AGENT.equals(g.clientType)) continue;
            McpAuditInfo row = new McpAuditInfo();
            row.setType(Constants.AKTO_AI_AGENT_TAG);
            row.setResourceName(g.groupKey);
            row.setLastDetected(g.maxTrafficTimestamp);
            row.setRawValues(new ArrayList<>(aiAgentRawValues(g)));
            rows.add(row);
        }
        return rows;
    }

    // Names guardrails matches the agent on: tag values plus host segments that aren't another known agent.
    private static Set<String> aiAgentRawValues(GroupSummary g) {
        Set<String> raws = new TreeSet<>();
        if (!"agent".equals(g.rowType)) {
            raws.add(g.groupKey.toLowerCase(Locale.ROOT));
            return raws;
        }
        for (String v : g.rawTagValues) raws.add(v.toLowerCase(Locale.ROOT));
        for (String host : g.hostNames) {
            String seg = hostAgentSegment(host);
            if (seg != null && !namesOtherAgent(seg, g.groupKey)) raws.add(seg);
        }
        return raws;
    }

    // "claude" on a cursor row is another agent; "ollama-devstral-latest" isn't, despite the substring "vs".
    private static boolean namesOtherAgent(String seg, String key) {
        String segKey = McpClientRegistry.resolveClientKey(seg);
        McpClientRegistry.ClientInfo info = McpClientRegistry.findClientInfo(segKey);
        return !key.equals(segKey) && info != null && segKey.equals(info.keyword);
    }

    // Agent segment of "{device}.{agent}.{server}", or everything after "ai-agent" in "{device}.ai-agent.{agent}".
    private static String hostAgentSegment(String host) {
        String[] parts = DOT_SPLIT.split(host.toLowerCase(Locale.ROOT));
        if (parts.length < 3) return null;
        if (Constants.AKTO_AI_AGENT_TAG.equals(parts[1])) return StringUtils.trimToNull(String.join(".", Arrays.copyOfRange(parts, 2, parts.length)));
        return parts[1];
    }

    private static final int ATLAS_VENDOR_HOST_SCAN_LIMIT = 50;
    // Hosts of tools with no known vendor carry this placeholder in the vendor segment.
    private static final String ATLAS_UNKNOWN_VENDOR = "unknown";

    // Same server runs on many devices with the same tools, so a few collections describe it.
    private static final int ATLAS_CAPABILITY_COLLECTIONS = 5;

    // Atlas discovery's per-tool rows: one per classified group, with its devices and agent -> MCP server edges.
    public List<AtlasToolRow> fetchAtlasToolRows() {
        ClassificationCacheEntry cached = getOrBuildClassification(getOrComputeTrafficMap(), getOrComputeRiskScoreMap(), Collections.emptyMap());
        Map<Integer, String> deviceByCollection = new HashMap<>();
        Set<Integer> maliciousCollectionIds = new HashSet<>();
        for (ApiCollection c : cached.collections) {
            String deviceId = AgenticObserveUtil.extractEndpointId(c.getHostName());
            if (deviceId != null) deviceByCollection.put(c.getId(), deviceId);
            if (InsightUtil.isMaliciousMcpServer(c)) maliciousCollectionIds.add(c.getId());
        }
        SkillDataCacheEntry skillData = atlasSkillData();
        Set<String> maliciousSkillKeys = skillData == null ? Collections.<String>emptySet() : skillData.maliciousSkillKeys;
        BasicDBObject skillScores = skillData == null ? new BasicDBObject() : skillData.skillScoreMap;
        List<AtlasToolRow> rows = new ArrayList<>();
        for (GroupSummary g : cached.groups.values()) {
            AtlasToolRow row = new AtlasToolRow();
            row.setGroupKey(g.groupKey);
            row.setRowType(g.rowType);
            row.setName(StringUtils.defaultIfBlank(g.name, g.groupKey));
            row.setClientType(g.clientType);
            row.setVendorName(atlasVendorName(g));
            row.setRiskReason(g.baseRiskScoreReason);
            row.setBaseRiskScore(g.baseRiskScore);
            // A skill carries its own score, kept per skill name apart from its collections' scores.
            double skillRisk = 0;
            if (AtlasAssetStatusService.ROW_TYPE_SKILL.equals(g.rowType) && g.name != null) {
                Object skillEntryObj = skillScores.get(g.name);
                if (skillEntryObj instanceof Number) {
                    skillRisk = ((Number) skillEntryObj).doubleValue();
                }
            }
            double risk = AtlasAssetStatusService.ROW_TYPE_SKILL.equals(g.rowType)
                    ? Math.max(g.maxRiskScore, skillRisk) : g.maxRiskScore;
            row.setRiskScore(risk > 0 ? AgenticObserveUtil.roundRiskScore(risk) : 0);
            // Risk-score tooltip source for the score shown above: whatever produced it, the skill's own factors first on a tie.
            boolean skillScoreShown = skillRisk > 0 && skillRisk >= g.maxRiskScore;
            // The reason explains the collection's score, so a skill showing its own higher score has none.
            if (skillRisk > g.maxRiskScore) row.setBaseRiskScore(null);
            Object skillFactors = skillScoreShown && skillData != null ? skillData.skillRiskScoreFactors.get(g.name) : null;
            if (skillFactors instanceof List) {
                @SuppressWarnings("unchecked")
                List<BasicDBObject> typed = (List<BasicDBObject>) skillFactors;
                row.setRiskScoreFactors(typed);
            } else if (skillRisk <= g.maxRiskScore && !AtlasAssetStatusService.ROW_TYPE_PLUGIN.equals(g.rowType)) {
                row.setWinningCollectionId(g.winningCollectionId);
            }
            row.setFirstSeen(g.minStartTs);
            row.setLastSeen(g.maxTrafficTimestamp);
            // Skill and plugin rows borrow their parent agent's flags, so they must not count them again.
            boolean fanOut = AtlasAssetStatusService.ROW_TYPE_SKILL.equals(g.rowType) || AtlasAssetStatusService.ROW_TYPE_PLUGIN.equals(g.rowType);
            row.setPersonal(g.hasPersonalAccount && !fanOut);
            row.setLocalMcp(g.hasLocalMcpServer && !fanOut);
            row.setMisconfigured(g.hasMisconfiguredConfig && !fanOut);
            row.setMisconfiguredDevices(fanOut ? 0 : g.misconfiguredEndpointIds.size());
            row.setPersonalDevices(fanOut ? 0 : g.personalEndpointIds.size());
            if (!fanOut) {
                row.setMisconfiguredDeviceIds(new HashSet<>(g.misconfiguredEndpointIds));
                row.setPersonalDeviceIds(new HashSet<>(g.personalEndpointIds));
            }
            row.setMalicious(atlasIsMalicious(g, maliciousCollectionIds, maliciousSkillKeys));
            if (row.isMalicious() && AtlasAssetStatusService.ROW_TYPE_SKILL.equals(g.rowType)) row.setCollectionIds(new ArrayList<>(g.collectionIds));
            row.setDeviceIds(new HashSet<>(g.endpointIds));
            row.setDeviceLastSeen(new HashMap<>(g.endpointLastSeen));
            row.setCapabilityCollectionIds(g.capabilityCollectionIds.stream().limit(ATLAS_CAPABILITY_COLLECTIONS).collect(Collectors.toList()));
            if (AgenticObserveUtil.CLIENT_TYPE_AI_AGENT.equals(g.clientType)) row.setRawValues(new ArrayList<>(aiAgentRawValues(g)));
            // Servers that differ only by case are one server; one with no resolved device is left out.
            Map<String, String> serverNames = new HashMap<>();
            for (Map.Entry<String, Set<Integer>> e : g.serviceCollectionIds.entrySet()) {
                Set<String> devices = new HashSet<>();
                for (Integer collectionId : e.getValue()) {
                    String deviceId = deviceByCollection.get(collectionId);
                    if (deviceId != null) devices.add(deviceId);
                }
                if (devices.isEmpty()) continue;
                String name = serverNames.computeIfAbsent(e.getKey().toLowerCase(Locale.ROOT), k -> e.getKey());
                row.getMcpDevices().computeIfAbsent(name, k -> new HashSet<>()).addAll(devices);
            }
            rows.add(row);
        }
        return rows;
    }

    // Use the overview resolver so aliases, agentic twins and configuration hosts match the same collections.
    public Set<String> fetchAtlasEventHosts(String toolKey, String sourceType, List<String> eventHosts) {
        ClassificationCacheEntry cached = getOrBuildClassification(getOrComputeTrafficMap(), getOrComputeRiskScoreMap(), Collections.emptyMap());
        Set<Integer> ids = new HashSet<>();
        if (StringUtils.isNotBlank(toolKey)) {
            GroupSummary group = cached.groups.get(toolKey);
            if (group == null) return Collections.emptySet();
            ids.addAll(group.collectionIds);
        } else {
            for (ApiCollection collection : cached.collections) {
                if (sourceType.equals(AgenticObserveUtil.getTypeFromCollection(collection))) ids.add(collection.getId());
            }
        }
        return matchingEventHosts(new HostCollectionResolver(cached.collections), ids, eventHosts, "Other".equals(sourceType));
    }

    static Set<String> matchingEventHosts(HostCollectionResolver resolver, Set<Integer> ids,
                                          List<String> eventHosts, boolean unmatched) {
        Set<String> result = new HashSet<>();
        for (String host : eventHosts) {
            List<Integer> resolved = resolver.resolve(host);
            if (unmatched ? resolved.isEmpty() : !Collections.disjoint(ids, resolved)) result.add(host);
        }
        return result;
    }

    // A malicious-tagged MCP server collection, or a skill the skill scan flagged ("<collectionId>|<skill>" keys).
    private static boolean atlasIsMalicious(GroupSummary g, Set<Integer> maliciousCollectionIds, Set<String> maliciousSkillKeys) {
        // An agent row also holds its MCP servers' collections, so only servers and skills are flagged (as in the inventory).
        if (!AtlasAssetStatusService.ROW_TYPE_SERVICE.equals(g.rowType) && !AtlasAssetStatusService.ROW_TYPE_SKILL.equals(g.rowType)) return false;
        boolean skill = AtlasAssetStatusService.ROW_TYPE_SKILL.equals(g.rowType) && StringUtils.isNotBlank(g.name);
        String skillKeySuffix = skill ? "|" + g.name.toLowerCase(Locale.ROOT) : null;
        for (Integer collectionId : g.collectionIds) {
            if (maliciousCollectionIds.contains(collectionId)) return true;
            if (skill && maliciousSkillKeys.contains(collectionId + skillKeySuffix)) return true;
        }
        return false;
    }

    // The skill scan is cached for a minute and optional here: a failure must not blank the overview.
    private SkillDataCacheEntry atlasSkillData() {
        try {
            return getOrBuildSkillData();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Atlas discovery: skill scan unavailable: " + e.getMessage());
            return null;
        }
    }

    // First vendor an endpoint host of this group resolves to; bounded so a 25k-host group stays cheap.
    private static String atlasVendorName(GroupSummary g) {
        int scanned = 0;
        for (String host : g.hostNames) {
            if (scanned++ >= ATLAS_VENDOR_HOST_SCAN_LIMIT) break;
            String vendor = InsightUtil.endpointVendorNameOfHost(host);
            if (vendor != null && !ATLAS_UNKNOWN_VENDOR.equalsIgnoreCase(vendor)) return vendor;
        }
        return null;
    }

}
