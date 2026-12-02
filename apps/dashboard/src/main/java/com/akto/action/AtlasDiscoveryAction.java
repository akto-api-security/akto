package com.akto.action;

import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.ApiCollection;
import com.akto.dto.User;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.atlas.AtlasAssetStatus;
import com.akto.service.atlas.AtlasAssetStatusService;
import com.akto.service.atlas.AtlasChatContext;
import com.akto.service.atlas.AtlasChatPrompt;
import com.akto.service.atlas.AtlasChatTools;
import com.akto.service.atlas.AtlasDeviceScope;
import com.akto.service.atlas.AtlasDiscoveryService;
import com.akto.service.atlas.AtlasPeople;
import com.akto.service.atlas.AtlasPeopleService;
import com.akto.service.atlas.AtlasPeopleSource;
import com.akto.service.atlas.AtlasToolRow;
import com.akto.service.insights.InsightUtil;
import com.akto.utils.ArgusCollectionScope;
import com.akto.utils.RiskScoreExplainer;
import com.akto.utils.TtlCache;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

public class AtlasDiscoveryAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(AtlasDiscoveryAction.class, LogDb.DASHBOARD);

    private static final int MAX_STATUS_UPDATE_KEYS = 100;
    private static final int MAX_PAGE_SIZE = 500;
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final long DEVICE_CACHE_TTL_MS = 60_000;
    private static final int DEVICE_CACHE_MAX_ENTRIES = 1000;
    private static final String TOOL_NOT_FOUND = "Tool not found";
    private static final List<Integer> DEMO_ACCOUNT_IDS = Arrays.asList(1669322524);
    private static final TtlCache<Integer, Map<String, Map<String, String>>> DEVICE_CACHE = new TtlCache<>(DEVICE_CACHE_TTL_MS, DEVICE_CACHE_MAX_ENTRIES);
    private static final TtlCache<Integer, Map<String, String>> HOOK_USER_CACHE = new TtlCache<>(DEVICE_CACHE_TTL_MS, DEVICE_CACHE_MAX_ENTRIES);
    private static final TtlCache<Integer, List<ModuleInfo>> COMPLIANCE_USER_CACHE = new TtlCache<>(DEVICE_CACHE_TTL_MS, DEVICE_CACHE_MAX_ENTRIES);

    private final AtlasPeopleSource peopleSource = new AtlasPeopleSource();
    private final AtlasAssetStatusService statusService = new AtlasAssetStatusService();

    @Getter @Setter private String deviceScope;
    @Getter @Setter private List<String> assetKeys;
    @Getter @Setter private String assetKey;
    @Getter @Setter private String status;
    @Getter @Setter private String category;
    @Getter @Setter private String queryValue;
    @Getter @Setter private String sortKey;
    @Getter @Setter private int sortOrder;
    @Getter @Setter private int skip;
    @Getter @Setter private int limit;

    @Getter private BasicDBObject response = new BasicDBObject();

    public String fetchAtlasDiscoveryOverview() {
        return serve("Failed to load the agentic discovery overview", AtlasDiscoveryService::buildOverview);
    }

    // One page of the "needs a decision" list; the card asks for as many rows as fit its height.
    public String fetchAtlasDecisions() {
        return serve("Failed to load the tools that need a decision", service -> {
            Map<String, Object> page = service.pageDecisions(skip, pageSize());
            attachRiskScoreFactors(rowsOf(page));
            return page;
        });
    }

    // Filterable, sortable, paged list of discovered tools; backs the CSV export.
    public String fetchAtlasTools() {
        return serve("Failed to load the discovered tools", service -> {
            AtlasDiscoveryService.Query query = new AtlasDiscoveryService.Query();
            query.setCategory(category);
            query.setStatus(status);
            query.setText(queryValue);
            query.setSortKey(sortKey);
            query.setSortOrder(sortOrder);
            query.setSkip(skip);
            query.setLimit(pageSize());
            return service.pageTools(query);
        });
    }

    // One tool for the flyout: its row, top employees and connections.
    public String fetchAtlasToolDetail() {
        return serve("Failed to load the tool", service -> {
            Map<String, Object> detail = StringUtils.isBlank(assetKey) ? null : service.detail(assetKey);
            if (detail != null) attachRiskScoreFactors(Collections.singletonList(detail));
            return detail;
        });
    }

    public String updateAtlasAssetStatus() {
        try {
            User user = getSUser();
            // A decision applies to every device, so a collection-restricted user may not make it.
            if (ArgusCollectionScope.isLimited(user)) {
                addActionError("Not allowed to change the status of tools on all devices");
                return ERROR.toUpperCase();
            }
            AtlasAssetStatus target = parseStatus(status);
            if (target == null || assetKeys == null || assetKeys.isEmpty() || assetKeys.size() > MAX_STATUS_UPDATE_KEYS) {
                addActionError("Invalid status update request");
                return ERROR.toUpperCase();
            }
            // Only keys that match a discovered tool are written; anything else is ignored.
            Set<String> selected = new HashSet<>(assetKeys);
            List<AtlasToolRow> chosen = toolRows().stream()
                    .filter(row -> selected.contains(AtlasAssetStatusService.toolKey(row.getRowType(), row.getGroupKey())))
                    .collect(Collectors.toList());
            int updated = statusService.updateStatus(chosen, target, user.getLogin());
            response = new BasicDBObject("updatedCount", updated);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error updating Atlas asset status: " + e.getMessage());
            addActionError("Failed to update the tool status");
            return ERROR.toUpperCase();
        }
    }

    // Runs one read over the discovery service; users restricted to some collections get an empty page, an unknown tool an error.
    private String serve(String failureMessage, Function<AtlasDiscoveryService, Map<String, Object>> read) {
        try {
            AtlasDiscoveryService service = buildService(getSUser());
            if (service == null) return SUCCESS.toUpperCase();
            Map<String, Object> result = read.apply(service);
            if (result == null) {
                addActionError(TOOL_NOT_FOUND);
                return ERROR.toUpperCase();
            }
            response = new BasicDBObject(result);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Atlas discovery: " + failureMessage + ": " + e.getMessage());
            addActionError(failureMessage);
            return ERROR.toUpperCase();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rowsOf(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("rows");
    }

    // Risk-score tooltip factors, as the AI inventory loads them: one read of the rows' winning collections, kept only when that score is the one shown.
    private static void attachRiskScoreFactors(List<Map<String, Object>> rows) {
        Set<Integer> collectionIds = new HashSet<>();
        for (Map<String, Object> row : rows) {
            Object id = row.get(AtlasDiscoveryService.WINNING_COLLECTION_ID);
            if (id instanceof Integer) collectionIds.add((Integer) id);
        }
        RiskScoreExplainer.LoadResult winning = RiskScoreExplainer.loadHighestRiskApiInfoByCollectionResult(collectionIds);
        for (Map<String, Object> row : rows) {
            Object id = row.remove(AtlasDiscoveryService.WINNING_COLLECTION_ID);
            Object score = row.get("riskScore");
            if (winning.unavailable || !(id instanceof Integer) || !(score instanceof Number)) continue;
            RiskScoreExplainer.putExplanationIfMatches(row, winning.byCollection.get(id), ((Number) score).doubleValue());
        }
    }

    private int pageSize() {
        return limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
    }

    private static List<AtlasToolRow> toolRows() {
        return new AgenticObserveAction().fetchAtlasToolRows();
    }

    // Null for users restricted to some collections: employee-level data is account-wide, so they get an empty page.
    // Like the Devices & employees endpoints, this only applies in Argus contexts (ArgusCollectionScope); in Endpoint security nobody is restricted.
    private AtlasDiscoveryService buildService(User user) {
        if (ArgusCollectionScope.isLimited(user)) return null;
        int now = Context.now();
        AtlasPeopleSource.Snapshot account = peopleSource.load();
        Map<String, Map<String, String>> devices = loadDevices();
        List<AtlasToolRow> allRows = toolRows();
        List<AtlasToolRow> rows = AtlasDeviceScope.apply(allRows, deviceScope, AtlasDeviceScope.browserDevices(devices));
        // Decisions do not depend on the device scope; malicious skills are looked up by name.
        Map<String, AtlasAssetStatus> decisions = new HashMap<>(statusService.loadDecisions());
        decisions.putAll(statusService.loadSkillDecisions(allRows));
        return new AtlasDiscoveryService(rows, decisions, account.getAllowlistNamesLower(),
                AtlasPeople.of(devices, loadHookUsers(), account.getTeamByUser(), loadComplianceUsers()), now, DEMO_ACCOUNT_IDS.contains(Context.accountId.get()));
    }

    // Inference-hooks device -> its user, read as Devices & employees reads them, so people seen only through hooks are counted too.
    private static Map<String, String> loadHookUsers() {
        Integer account = Context.accountId.get();
        Map<String, String> cached = HOOK_USER_CACHE.get(account);
        if (cached != null) return cached;
        Map<String, String> hookUsers = new HashMap<>();
        List<ApiCollection> collections = ApiCollectionsDao.instance.findAll(
                Filters.eq(ApiCollection.TAGS_STRING + ".keyName", AtlasPeopleService.INFERENCE_HOOKS_TAG_KEY),
                Projections.include(ApiCollection.HOST_NAME, ApiCollection.TAGS_STRING));
        for (ApiCollection c : collections) {
            String deviceId = InsightUtil.deviceIdOf(c);
            String username = AtlasPeopleService.hookUsername(c);
            if (deviceId != null && username != null) hookUsers.putIfAbsent(deviceId, username);
        }
        HOOK_USER_CACHE.put(account, hookUsers);
        return hookUsers;
    }

    // Claude Compliance users (module name = display name), one per module: the device map merges modules by name, which would hide two users sharing a name.
    private static List<ModuleInfo> loadComplianceUsers() {
        Integer account = Context.accountId.get();
        List<ModuleInfo> cached = COMPLIANCE_USER_CACHE.get(account);
        if (cached != null) return cached;
        List<ModuleInfo> users = ModuleInfoDao.instance.findAll(
                Filters.and(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD),
                        Filters.eq(ModuleInfo.ADDITIONAL_DATA + ".provider", AtlasPeopleService.CLAUDE_COMPLIANCE_PROVIDER)),
                Projections.include(ModuleInfo.NAME, ModuleInfo.ADDITIONAL_DATA + ".username", ModuleInfo.ADDITIONAL_DATA + ".userName",
                        ModuleInfo.ADDITIONAL_DATA + ".user", ModuleInfo.ADDITIONAL_DATA + ".email"));
        COMPLIANCE_USER_CACHE.put(account, users);
        return users;
    }

    // Every endpoint-shield module is read, so share one read per account across the requests of a page load.
    private static Map<String, Map<String, String>> loadDevices() {
        Integer account = Context.accountId.get();
        Map<String, Map<String, String>> cached = DEVICE_CACHE.get(account);
        if (cached != null) return cached;
        // Read outside any lock; two concurrent loads at worst both read and the later put wins.
        Map<String, Map<String, String>> devices = ModuleInfoDao.instance.fetchDeviceMetadataMapForEndpointShield();
        DEVICE_CACHE.put(account, devices);
        return devices;
    }

    private static AtlasAssetStatus parseStatus(String value) {
        for (AtlasAssetStatus candidate : AtlasAssetStatus.values()) {
            if (candidate.name().equals(value)) return candidate;
        }
        return null;
    }

    @Override
    public String execute() {
        return SUCCESS.toUpperCase();
    }

    // Ask Atlas: the overview's context, or a tool's when chatData has assetKey; null makes the caller fall back.
    public String chatContext(User user, Map<String, Object> chatData) {
        try {
            this.deviceScope = textOf(chatData.get("deviceScope"));
            String assetKey = textOf(chatData.get("assetKey"));
            AtlasDiscoveryService service = buildService(user);
            if (service == null) return null;
            AtlasChatContext chat = new AtlasChatContext(service, AtlasChatPrompt.zoneOf(textOf(chatData.get("timeZone"))));
            Map<String, Map<String, String>> tools = AtlasChatTools.load(service);
            boolean flyout = StringUtils.isNotBlank(assetKey);
            Map<String, Object> context = flyout ? chat.tool(assetKey, tools.get(assetKey)) : chat.overview(tools);
            return context == null ? null : AtlasChatPrompt.of(context, flyout);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Atlas discovery: Ask Atlas context failed: " + e.getMessage());
            return null;
        }
    }

    private static String textOf(Object value) {
        return value instanceof String ? (String) value : null;
    }
}
