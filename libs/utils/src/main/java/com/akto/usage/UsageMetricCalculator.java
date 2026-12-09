package com.akto.usage;

import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import com.akto.agentic.AgenticAssetGrouping;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.SingleTypeInfoDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing.TestingRunResultDao;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiInfo;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.testing.custom_groups.UnauthenticatedEndpoint;
import com.akto.dto.testing.TestResult;
import com.akto.dto.testing.TestingRunResult;
import com.akto.dto.usage.MetricTypes;
import com.akto.dto.usage.UsageMetric;
import com.akto.dto.usage.metadata.ActiveAccounts;
import com.akto.log.LoggerMaker;
import com.akto.util.Constants;
import com.akto.util.Pair;
import com.akto.util.enums.GlobalEnums.YamlTemplateSource;
import com.google.gson.Gson;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.bson.conversions.Bson;

public class UsageMetricCalculator {
    private static final LoggerMaker loggerMaker = new LoggerMaker(UsageMetricCalculator.class);
    public static Set<Integer> getDemos() {
        Set<Integer> demos = new HashSet<>();
        demos.add(1111111111);

        Integer juiceShopId = getJuiceShopId();
        if (juiceShopId != null) {
            demos.add(juiceShopId);
        }

        return demos;
    }

    // findByName scans every api_collections doc and getDemos runs on most requests, so cache the id (or its absence) per account
    private static final Map<Integer, Pair<Integer, Integer>> juiceShopIdCache = new ConcurrentHashMap<>();

    private static Integer getJuiceShopId() {
        Integer accountId = Context.accountId.get();
        int now = Context.now();
        Pair<Integer, Integer> cached = accountId == null ? null : juiceShopIdCache.get(accountId);
        if (cached != null && cached.getSecond() + REFRESH_INTERVAL >= now) {
            return cached.getFirst();
        }

        ApiCollection juiceShop = ApiCollectionsDao.instance.findByName("juice_shop_demo");
        Integer juiceShopId = juiceShop == null ? null : juiceShop.getId();
        if (accountId != null) {
            juiceShopIdCache.put(accountId, new Pair<>(juiceShopId, now));
        }
        return juiceShopId;
    }

    /*
     * to handle multiple accounts using static maps.
     */
    /*
     * RBAC_FEATURE is advanced RBAC, for collection based RBAC and custom roles.
     * RBAC_BASIC is basic RBAC for inviting with multiple roles.
     */
    private final static String FEATURE_LABEL_STRING = "RBAC_FEATURE";
    private final static String BASIC_RBAC_FEATURE = "RBAC_BASIC";
    private static Map<Integer, Integer> lastDeactivatedFetchedMap = new HashMap<>();
    private static final int REFRESH_INTERVAL = 60 * 2; // 2 minutes.
    private static final int REFRESH_INTERVAL_RBAC = 5 * 60; // 5 minutes.
    private static Map<Integer, Set<Integer>> deactivatedCollectionsMap = new HashMap<>();

    private static final ConcurrentHashMap<Integer, Pair<Boolean, Integer>> hasRbacFeatureEnabledMap = new ConcurrentHashMap<>();

    // Agent sources (shield and extension devices, Compliance and inference hook users) count only when seen within this window.
    public static final int AGENT_SOURCE_ACTIVE_WINDOW_SECONDS = 7 * 24 * 60 * 60;

    public static Set<Integer> getDeactivated() {
        int accountId = Context.accountId.get();
        if (lastDeactivatedFetchedMap.containsKey(accountId)
                && (lastDeactivatedFetchedMap.get(accountId) + REFRESH_INTERVAL) >= Context.now()
                && deactivatedCollectionsMap.containsKey(accountId)) {
            return deactivatedCollectionsMap.get(accountId);
        }

        deactivatedCollectionsMap.put(accountId, getDeactivatedLatest());
        lastDeactivatedFetchedMap.put(accountId, Context.now());
        return deactivatedCollectionsMap.get(accountId);
    }

    private static boolean checkForPaidFeature(int accountId){
        Organization organization = OrganizationsDao.instance.findOne(Filters.in(Organization.ACCOUNTS, accountId));
        if(organization == null || organization.getFeatureWiseAllowed() == null || organization.getFeatureWiseAllowed().isEmpty()){
            return true;
        }

        HashMap<String, FeatureAccess> featureWiseAllowed = organization.getFeatureWiseAllowed();
        FeatureAccess featureAccess = featureWiseAllowed.getOrDefault(FEATURE_LABEL_STRING, FeatureAccess.noAccess);
        FeatureAccess basicAccess = featureWiseAllowed.getOrDefault(BASIC_RBAC_FEATURE, FeatureAccess.noAccess);
        return featureAccess.getIsGranted() || basicAccess.getIsGranted();
    }

    public static boolean isRbacFeatureAvailable(int accountId){
        int timeNow = Context.now();
        Pair<Boolean, Integer> prevVal = hasRbacFeatureEnabledMap.getOrDefault(accountId, new Pair<>(false, timeNow));
        boolean ans = prevVal.getFirst();
        int lastCalTime = prevVal.getSecond();
        if(!hasRbacFeatureEnabledMap.containsKey(accountId) || (lastCalTime + REFRESH_INTERVAL_RBAC < timeNow)){
            ans = checkForPaidFeature(accountId);
            hasRbacFeatureEnabledMap.put(accountId, new Pair<>(ans, timeNow));
        }
        return ans;
    }


    /**
     * Get the list of accessible product scopes for an account based on STIGG feature grants.
     * Mirrors the frontend's getStiggFeatureGrants() logic.
     *
     * @param accountId the account ID
     * @return Set of accessible scopes (API is always included, others based on feature access)
     */
    public static Set<String> getAccessibleProductScopes(int accountId) {
        Set<String> accessibleScopes = new HashSet<>();
        accessibleScopes.add("API"); // API is always accessible

        try {
            Organization organization = OrganizationsDao.instance.findOne(Filters.in(Organization.ACCOUNTS, accountId));
            if (organization == null || organization.getFeatureWiseAllowed() == null || organization.getFeatureWiseAllowed().isEmpty()) {
                // Default to all scopes if no feature restrictions
                accessibleScopes.add("AGENTIC");
                accessibleScopes.add("ENDPOINT");
                accessibleScopes.add("DAST");
                return accessibleScopes;
            }

            HashMap<String, FeatureAccess> featureWiseAllowed = organization.getFeatureWiseAllowed();

            // Check AGENTIC (Akto ARGUS) access
            FeatureAccess agenticAccess = featureWiseAllowed.get("SECURITY_TYPE_AGENTIC");
            if (agenticAccess != null && agenticAccess.getIsGranted()) {
                accessibleScopes.add("AGENTIC");
            }

            // Check ENDPOINT (Akto ATLAS) access
            FeatureAccess endpointAccess = featureWiseAllowed.get("ENDPOINT_SECURITY");
            if (endpointAccess == null || endpointAccess.getIsGranted()) {
                // Default to true if not specified
                accessibleScopes.add("ENDPOINT");
            }

            // Check DAST access
            FeatureAccess dastAccess = featureWiseAllowed.get("AKTO_DAST");
            if (dastAccess != null && dastAccess.getIsGranted()) {
                accessibleScopes.add("DAST");
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error getting accessible product scopes for accountId: " + accountId);
        }

        return accessibleScopes;
    }


    public static Set<Integer> getDeactivatedLatest(){
        List<ApiCollection> deactivated = ApiCollectionsDao.instance
                .findAll(Filters.eq(ApiCollection._DEACTIVATED, true), Projections.include(Constants.ID));
        Set<Integer> deactivatedIds = new HashSet<>(
                deactivated.stream().map(apiCollection -> apiCollection.getId()).collect(Collectors.toList()));

        return deactivatedIds;
    }
    
    public static Bson excludeDemosAndDeactivated(String key){
        List<Integer> demos = new ArrayList<>(getDemos());
        List<Integer> deactivated = new ArrayList<>(getDeactivatedLatest());
        deactivated.addAll(demos);
        return Filters.nin(key, deactivated);
    }

    public static Set<Integer> getDemosAndDeactivated() {
        Set<Integer> ret = new HashSet<>();
        ret.addAll(getDeactivated());
        ret.addAll(getDemos());
        return ret;
    }

    public static Set<Integer> getMcpCollections() {
        return UsersCollectionsList.getContextCollections(CONTEXT_SOURCE.MCP);
    }

    public static Set<Integer> getGenAiCollections() {
        return UsersCollectionsList.getContextCollections(CONTEXT_SOURCE.GEN_AI);
    }

    public static Set<Integer> getApiCollections() {
        return UsersCollectionsList.getContextCollections(CONTEXT_SOURCE.API);
    }

    public static Set<Integer> getAgenticCollections() {
        return UsersCollectionsList.getContextCollections(CONTEXT_SOURCE.AGENTIC);
    }

    public static Set<Integer> getEndpointCollections() {
        return UsersCollectionsList.getContextCollections(CONTEXT_SOURCE.ENDPOINT);
    }

    public static List<String> getInvalidTestErrors() {
        List<String> invalidErrors = new ArrayList<String>() {{
            add(TestResult.TestError.DEACTIVATED_ENDPOINT.getMessage());
            add(TestResult.TestError.USAGE_EXCEEDED.getMessage());
        }};
        return invalidErrors;
    }

    public static int calculateActiveEndpoints() {
        /*
         * Endpoints in API Security / DAST collections: everything except agentic collections
         * (MCP, GenAI, ai-agent-caller) and endpoint-source collections.
         * Demos and deactivated collections are discarded in calculateEndpoints.
         */
        Set<Integer> collectionsToDiscard = getAgenticCollections();
        collectionsToDiscard.addAll(getEndpointCollections());
        return calculateEndpoints(collectionsToDiscard);
    }

    /*
     * AI_ASSET_COUNT counts collections, not endpoints: the collections that make up the AGENTIC
     * context (same filter the dashboard uses), minus demos and deactivated collections, and minus
     * the unauthenticated MCP tools group, which is a group with no endpoints of its own.
     */
    static int calculateAgenticAssets() {
        Bson filter = Filters.and(
            UsersCollectionsList.agenticCollectionsFilter(),
            Filters.ne(Constants.ID, UnauthenticatedEndpoint.UNAUTHENTICATED_MCP_TOOLS_GROUP_ID),
            excludeDemosAndDeactivated(Constants.ID)
        );
        return (int) ApiCollectionsDao.instance.getMCollection().countDocuments(filter);
    }

    /*
     * ENDPOINT_ASSET_COUNT: the largest number of endpoints (devices) running a single AI agent,
     * i.e. the max endpointsCount of the "AI Agent" rows on the Agentic assets page.
     */
    static int calculateEndpointAssets() {
        return AgenticAssetGrouping.computeMaxEndpointsPerAiAgent();
    }


    private static int calculateEndpoints(Set<Integer> collectionsIdsToDiscard) {
        // Billed figure: read deactivated collections fresh, not through the 2-minute getDeactivated()
        // cache, which would count a just-deactivated collection (same as calculateAgenticAssets).
        collectionsIdsToDiscard.addAll(getDeactivatedLatest());
        collectionsIdsToDiscard.addAll(getDemos());
        return (int) SingleTypeInfoDao.instance.fetchEndpointsCount(0, Context.now(), collectionsIdsToDiscard, false);
    }

    public static int calculateCustomTests(UsageMetric usageMetric) {
        int customTemplates = (int) YamlTemplateDao.instance.count(
            Filters.eq(YamlTemplate.SOURCE, YamlTemplateSource.CUSTOM)
        );
        return customTemplates;
    }

    public static int calculateTestRuns(UsageMetric usageMetric) {
        int measureEpoch = usageMetric.getMeasureEpoch();

        // Get valid collection IDs (excluding demos and deactivated collections)
        Set<Integer> validCollectionIds = getValidCollectionIds();

        // Create optimized filters using $in instead of $nin
        List<Bson> filters = new ArrayList<Bson>(){{
            add(Filters.gt(TestingRunResult.END_TIMESTAMP, measureEpoch));
            add(Filters.in(TestingRunResult.API_INFO_KEY + "." + ApiInfo.ApiInfoKey.API_COLLECTION_ID, validCollectionIds));
        }};

        // Use direct MongoDB count (no RBAC filtering; internal cron)
        Bson testRunsFilter = Filters.and(filters);
        int testRuns = (int) TestingRunResultDao.instance.getMCollection().countDocuments(testRunsFilter);

        // Calculate invalid test runs count
        List<Bson> invalidRunFilters = new ArrayList<>(filters);
        invalidRunFilters.add(Filters.in(TestResult.TEST_RESULTS_ERRORS, getInvalidTestErrors()));
        Bson invalidTestRunsFilter = Filters.and(invalidRunFilters);
        int invalidTestRuns = (int) TestingRunResultDao.instance.getMCollection().countDocuments(invalidTestRunsFilter);
        
        int finalCount = Math.max(testRuns - invalidTestRuns, 0);

        return finalCount;
    }

    // RBAC filtering intentionally omitted for internal cron usage

    /**
     * Get valid collection IDs (all collections excluding demos and deactivated)
     * This avoids using $nin queries in favor of $in queries
     */
    private static Set<Integer> getValidCollectionIds() {
        // Fetch only active collections (deactivated=false or not present) and project only _id
        Bson activeFilter = Filters.or(
                Filters.exists(ApiCollection._DEACTIVATED, false),
                Filters.eq(ApiCollection._DEACTIVATED, false)
        );
        List<ApiCollection> activeCollections = ApiCollectionsDao.instance.findAll(activeFilter, Projections.include(ApiCollection.ID));

        // Map to ids
        Set<Integer> ids = activeCollections.stream()
                .map(ApiCollection::getId)
                .collect(Collectors.toSet());

        // Exclude demo collections after fetching the ids
        ids.removeAll(getDemos());

        return ids;
    }

    public static int calculateActiveAccounts(UsageMetric usageMetric) {
        String organizationId = usageMetric.getOrganizationId();

        if (organizationId == null) {
            return 0;
        }

        // Get organization
        Organization organization = OrganizationsDao.instance.findOne(
            Filters.eq(Organization.ID, organizationId)
        );

        if (organization == null) {
            return 0;
        }

        // String adminEmail = organization.getAdminEmail();

        // // Get admin user id
        // User admin = UsersDao.instance.findOne(
        //     Filters.eq(User.LOGIN, adminEmail)
        // );

        // if (admin == null) {
        //     return 0;
        // }

        // int adminUserId = admin.getId();

        // Get accounts belonging to organization
        //Set<Integer> accounts = OrganizationUtils.findAccountsBelongingToOrganization(adminUserId);
        Set<Integer> accounts = organization.getAccounts();

        Gson gson = new Gson();
        ActiveAccounts activeAccounts = new ActiveAccounts(accounts);
        String jsonString = gson.toJson(activeAccounts);
        usageMetric.setMetadata(jsonString);

        /*
         * since we are running this query for each account,
         * and while consolidating the usage metrics
         * we are summing up the usage metrics for each account,
         * thus to avoid over counting, we should just return 1 here.
         */
        return 1;
    }

    /*
     * ENDPOINT_SHIELD_DEVICES: desktop agents with a heartbeat in the active window, one per host and OS.
     * The per OS split goes to metadata.
     */
    static int calculateEndpointShieldDevices(UsageMetric usageMetric) {
        return recordSourceCount(usageMetric, AgentSourceCounter.countEndpointShields(agentSourceActiveSince()));
    }

    /*
     * BROWSER_EXTENSION_DEVICES: browser extension installs with a heartbeat in the active window.
     * The per browser split goes to metadata.
     */
    static int calculateBrowserExtensionDevices(UsageMetric usageMetric) {
        return recordSourceCount(usageMetric, AgentSourceCounter.countBrowserExtensions(agentSourceActiveSince()));
    }

    // CLAUDE_COMPLIANCE_USERS: users the Claude Compliance connector covered in the active window.
    static int calculateClaudeComplianceUsers() {
        return AgentSourceCounter.countComplianceUsers(agentSourceActiveSince()).getTotal();
    }

    // CLAUDE_INFERENCE_HOOK_USERS: Claude inference hook users with traffic in the active window.
    static int calculateClaudeInferenceHookUsers() {
        return AgentSourceCounter.countClaudeInferenceHookUsers(agentSourceActiveSince()).getTotal();
    }

    private static int recordSourceCount(UsageMetric usageMetric, AgentSourceCounter.SourceCount sourceCount) {
        if (!sourceCount.getBreakdown().isEmpty()) {
            usageMetric.setMetadata(new Gson().toJson(sourceCount.getBreakdown()));
        }
        return sourceCount.getTotal();
    }

    private static int agentSourceActiveSince() {
        return Context.now() - AGENT_SOURCE_ACTIVE_WINDOW_SECONDS;
    }
    
    /**
     * Measures the usage metric and sets its usage. Throws if the metric cannot be measured
     * (a failed query, or a metric that is not measured at all, such as the retired
     * MCP_ASSET_COUNT) rather than reporting 0; the caller decides to skip and log it.
     */
    public static void calculateUsageMetric(UsageMetric usageMetric) {
        MetricTypes metricType = usageMetric.getMetricType();
        int usage = 0;

        usageMetric.setRecordedAt(Context.now());
        int now = Context.now();
        long startMs = System.currentTimeMillis();
        loggerMaker.infoAndAddToDb("calculating as of measure-epoch: " + usageMetric.getMeasureEpoch() + " " + (now-usageMetric.getMeasureEpoch())/60 + " minutes ago", LoggerMaker.LogDb.DASHBOARD);
        loggerMaker.infoAndAddToDb("calculate "+metricType+" for account: "+ Context.accountId.get() +" org: " + usageMetric.getOrganizationId(), LoggerMaker.LogDb.DASHBOARD);

        if (metricType == null) {
            throw new IllegalArgumentException("usage metric has no metric type");
        }

        switch (metricType) {
            case ACTIVE_ENDPOINTS:
                usage = calculateActiveEndpoints();
                break;
            case AI_ASSET_COUNT:
                usage = calculateAgenticAssets();
                break;
            case ENDPOINT_ASSET_COUNT:
                usage = calculateEndpointAssets();
                break;
            case CUSTOM_TESTS:
                usage = calculateCustomTests(usageMetric);
                break;
            case TEST_RUNS:
                usage = calculateTestRuns(usageMetric);
                break;
            case ACTIVE_ACCOUNTS:
                usage = calculateActiveAccounts(usageMetric);
                break;
            case ENDPOINT_SHIELD_DEVICES:
                usage = calculateEndpointShieldDevices(usageMetric);
                break;
            case BROWSER_EXTENSION_DEVICES:
                usage = calculateBrowserExtensionDevices(usageMetric);
                break;
            case CLAUDE_COMPLIANCE_USERS:
                usage = calculateClaudeComplianceUsers();
                break;
            case CLAUDE_INFERENCE_HOOK_USERS:
                usage = calculateClaudeInferenceHookUsers();
                break;
            default:
                // includes the retired MCP_ASSET_COUNT
                throw new IllegalArgumentException(metricType + " is not a measured metric");
        }

        loggerMaker.infoAndAddToDb("measured "+metricType+": " + usage +" for account: "+ Context.accountId.get() +" epoch: " + usageMetric.getMeasureEpoch() + " duration: " + (System.currentTimeMillis() - startMs) + "ms", LoggerMaker.LogDb.DASHBOARD);

        usageMetric.setUsage(usage);
    }

}
