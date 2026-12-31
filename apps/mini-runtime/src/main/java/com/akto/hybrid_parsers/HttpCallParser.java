package com.akto.hybrid_parsers;

import com.akto.RuntimeMode;
import com.akto.billing.UsageMetricUtils;
import com.akto.hybrid_runtime.redaction.PayloadRedaction;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.akto.dao.context.Context;
import com.akto.dao.traffic_metrics.TrafficMetricsDao;
import com.akto.dto.claude_identity.ClaudeDesktopInfo;
import com.akto.dto.traffic.CollectionTags.TagSource;
import com.akto.hybrid_dependency.DependencyAnalyser;
import com.akto.data_actor.DataActor;
import com.akto.data_actor.DataActorFactory;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.*;
import com.akto.dto.ApiCollection.ServiceGraphEdgeInfo;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.billing.Organization;
import com.akto.dto.billing.SyncLimit;
import com.akto.dto.bulk_updates.BulkUpdates;
import com.akto.dto.bulk_updates.UpdatePayload;
import com.akto.dto.monitoring.FilterConfig;
import com.akto.dto.monitoring.FilterConfig.FILTER_TYPE;
import com.akto.dto.settings.DefaultPayload;
import com.akto.dto.test_editor.ExecutorNode;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.traffic_metrics.TrafficMetrics;
import com.akto.dto.type.URLMethods.Method;
import com.akto.dto.usage.MetricTypes;
import com.akto.gen_ai.GenAiCollectionUtils;
import com.akto.graphql.GraphQLUtils;
import com.akto.util.trpc.TrpcUtils;
import com.akto.jsonrpc.JsonRpcUtils;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.mcp.McpRequestResponseUtils;
import com.akto.rag.RagDetector;
import com.akto.rest.RestMethodUtils;
import com.akto.runtime.RuntimeUtil;
import com.akto.runtime.parser.SampleParser;
import com.akto.runtime.utils.Utils;
import com.akto.test_editor.execution.ParseAndExecute;
import com.akto.test_editor.execution.VariableResolver;
import com.akto.test_editor.filter.data_operands_impl.ValidationResult;
import com.akto.dto.tracing.Span;
import com.akto.tracing.ServiceGraphBuilder;
import com.akto.tracing.TraceParseResult;
import com.akto.tracing.copilot.CopilotActivityParser;
import com.akto.tracing.copilot.CopilotInventoryParser;
import com.akto.tracing.n8n.N8nTraceParser;
import com.akto.tracing.ImportedTraceSources;
import com.akto.tracing.snowflake.SnowflakeTraceParser;
import com.akto.tracing.bedrock.BedrockAgentTraceParser;
import com.akto.tracing.alibaba.AlibabaCloudTraceParser;
import com.akto.tracing.foundry.FoundryTraceParser;
import com.akto.tracing.vertex.VertexTraceParser;
import com.akto.usage.OrgUtils;
import com.akto.hybrid_runtime.APICatalogSync;
import com.akto.hybrid_runtime.Main;
import com.akto.hybrid_runtime.URLAggregator;
import com.akto.util.Pair;
import com.akto.util.Constants;
import com.akto.util.JSONUtils;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.*;
import com.google.gson.Gson;
import java.util.*;
import java.util.Map.Entry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.collections.CollectionUtils;

import static com.akto.runtime.RuntimeUtil.matchesDefaultPayload;
import static com.akto.runtime.utils.Utils.printL;
import static com.akto.testing.Utils.validateFilter;
import static com.akto.util.Constants.AKTO_MCP_SERVER_TAG;

public class HttpCallParser {
    private final int sync_threshold_count;
    private final int sync_threshold_time;
    private int sync_count = 0;
    private Map<Integer, Integer> apiCollectionIdTagsSyncTimestampMap = new HashMap<>();
    private int last_synced;
    private static final LoggerMaker loggerMaker = new LoggerMaker(HttpCallParser.class, LogDb.RUNTIME);
    private static final Gson gson = new Gson();
    public APICatalogSync apiCatalogSync;
    public DependencyAnalyser dependencyAnalyser;
    private Map<String, Integer> hostNameToIdMap = new HashMap<>();
    private Map<TrafficMetrics.Key, TrafficMetrics> trafficMetricsMap = new HashMap<>();
    public static final ScheduledExecutorService trafficMetricsExecutor = Executors.newScheduledThreadPool(1);
    private static final String NON_HOSTNAME_KEY = "null" + " "; // used for collections created without hostnames

    private static final String AGENTIC_COLLECTION_PREFIX = "-agentic";

    private static final List<Integer> INPROCESS_ADVANCED_FILTERS_ACCOUNTS = Arrays.asList(1736798101, 1718042191, 1759692400);

    // Accounts for which loopback hosts (127.0.0.1[:port], ::1) are normalized to localhost so that
    // they form host-named collections instead of falling into the vxlan bucket. Gated per-account
    // so the behaviour is opt-in and a no-op everywhere else.
    private static final List<Integer> LOOPBACK_HOST_NORMALIZATION_ACCOUNTS = Arrays.asList(1760499072);

    /** HttpResponseParams.direction: "1" = inbound (callee side), "2" = outbound (caller side). */
    public static final String DIRECTION_OUTBOUND = "2";

    // Accounts allowed to tag a caller collection when it is seen calling an AI agent.
    private static final List<Integer> AI_AGENT_CALLER_TAGGING_ACCOUNTS = Arrays.asList(
            1736798101, 1718042191, 1662680463);

    // Last time the ai-agent-caller tag was written, keyed by the CALLER's collection id.
    // Separate from apiCollectionIdTagsSyncTimestampMap, which is keyed by the callee - one
    // callee is called by many services, so a callee-keyed timer would only ever let the
    // caller that happened to hit the window get tagged.
    private Map<Integer, Integer> aiAgentCallerTagSyncTimestampMap = new HashMap<>();
    private DataActor dataActor = DataActorFactory.fetchInstance();
    private Map<Integer, ApiCollection> apiCollectionsMap = new HashMap<>();

    private Map<String, String> deviceUserMapCache = new HashMap<>();
    private int deviceUserMapLastFetchTs = 0;
    private static final int DEVICE_USER_MAP_REFRESH_INTERVAL = 60 * 10;

    private Map<String, Map<String, ClaudeDesktopInfo>> deviceClaudeDesktopInfoMapCache = new HashMap<>();
    private int deviceClaudeDesktopInfoMapLastFetchTs = 0;
    private static final int DEVICE_CLAUDE_DESKTOP_INFO_MAP_REFRESH_INTERVAL = 60;

    // Track which hostnames have been added to each service-tag collection to avoid redundant DB calls
    // Key: collectionId, Value: Set of hostnames already added
    private Map<Integer, Set<String>> serviceTagCollectionHostNamesCache = new HashMap<>();

    // Pre-compiled patterns for better performance
    private static final Pattern IP_ADDRESS_PATTERN = Pattern.compile("\\b\\d{1,3}(?:\\.\\d{1,3}){3}.*");
    private static final String EMPTY_JSON = "{}";

    // List of ignored host names for fast contains() checks
    private static final List<String> IGNORE_HOST_NAMES = Arrays.asList(
        "svc.cluster.local",
        "localhost",
        "kubernetes.default.svc"
    );

    public HttpCallParser(String userIdentifier, int thresh, int sync_threshold_count, int sync_threshold_time, boolean fetchAllSTI) {
        last_synced = 0;
        this.sync_threshold_count = sync_threshold_count;
        this.sync_threshold_time = sync_threshold_time;
        // the constructor already builds from the DB; building again here only re-downloaded every STI and ApiInfo
        apiCatalogSync = new APICatalogSync(userIdentifier, thresh, fetchAllSTI);
        // apiCatalogSync.buildFromDB(false, fetchAllSTI);
        apiCollectionsMap = new HashMap<>();
        apiCollectionIdTagsSyncTimestampMap = new HashMap<>();
        serviceTagCollectionHostNamesCache = new HashMap<>();
        List<ApiCollection> apiCollections = dataActor.fetchAllApiCollectionsMeta(true);
        for (ApiCollection apiCollection: apiCollections) {
            apiCollectionsMap.put(apiCollection.getId(), apiCollection);

            if (apiCollection.getHostName() != null && !apiCollection.getHostName().isEmpty()) {
                hostNameToIdMap.put(apiCollection.getHostName().toLowerCase().trim(), apiCollection.getId());
            }

            // Initialize cache for service-tag collections with existing hostNames
            if (apiCollection.getServiceTag() != null) {
                serviceTagCollectionHostNamesCache.put(
                    apiCollection.getId(),
                    new HashSet<>(apiCollection.getHostNames())
                );
            }
        }
        if (Context.getActualAccountId() == 1745303931 || Context.getActualAccountId() == 1741069294 || Context.getActualAccountId() == 1749515934 || Context.getActualAccountId() == 1753864648) {
            this.dependencyAnalyser = new DependencyAnalyser(apiCatalogSync.dbState, Main.isOnprem, RuntimeMode.isHybridDeployment(), apiCollectionsMap);
        }
    }
    
    public static HttpResponseParams parseKafkaMessage(String message) throws Exception {
        return SampleParser.parseSampleMessage(message);
    }

    public static String getHeaderValue(Map<String,List<String>> headers, String headerKey) {
        return RuntimeUtil.getHeaderValue(headers, headerKey);
    }

    /** Direction "1" = incoming (first party), "2" = outgoing (third party). */
    private static ApiCollection.AccessType getAccessTypeFromDirection(String direction) {
        if (direction == null) return null;
        if ("1".equals(direction)) return ApiCollection.AccessType.INTERNAL;
        if ("2".equals(direction)) return ApiCollection.AccessType.THIRD_PARTY;
        return null;
    }

    private static String computeAccessType(String direction, String existingAccessTypeStr) {
        ApiCollection.AccessType newType = getAccessTypeFromDirection(direction);
        ApiCollection.AccessType existingType = ApiCollection.AccessType.fromDisplayName(existingAccessTypeStr);

        if (newType == null && existingType == null){
            return ApiCollection.AccessType.UNKNOWN.getDisplayName();
        }

        if (newType == null) {
            return existingAccessTypeStr;
        }
        if (existingType == null) {
            return newType.getDisplayName();
        }
        if (existingType == ApiCollection.AccessType.INTERNAL) {
            return ApiCollection.AccessType.INTERNAL.getDisplayName();
        }
        if (existingType == newType) {
            return existingType.getDisplayName();
        }
        return ApiCollection.AccessType.INTERNAL.getDisplayName();
    }


    private String getOrComputeAccessType(String direction, Integer collectionId) {
        String existingAccessType = null;
        if (collectionId != null) {
            ApiCollection existingCollection = apiCollectionsMap.get(collectionId);
            existingAccessType = existingCollection != null ? existingCollection.getAccessType() : null;
        }
        return computeAccessType(direction, existingAccessType);
    }

    public int createCollectionSimple(int vxlanId) {
        dataActor.createCollectionSimple(vxlanId);
        return vxlanId;
    }

    public int createCollectionSimpleForVpc(int vxlanId, String vpcId, List<CollectionTags> tags, String accessType) {
        dataActor.createCollectionSimpleForVpc(vxlanId, vpcId, tags, accessType, false);
        return vxlanId;
    }

    public int createCollectionSimpleForVpc(int vxlanId, String vpcId, List<CollectionTags> tags, String accessType, boolean isLatestRagDetection) {
        dataActor.createCollectionSimpleForVpc(vxlanId, vpcId, tags, accessType, isLatestRagDetection);
        return vxlanId;
    }


    public int createCollectionBasedOnHostName(int id, String host, List<CollectionTags> tags, String accessType)  throws Exception {
        return createCollectionBasedOnHostName(id, host, tags, accessType, false);
    }

    public int createCollectionBasedOnHostName(int id, String host, List<CollectionTags> tags, String accessType, boolean isLatestRagDetection)  throws Exception {
        FindOneAndUpdateOptions updateOptions = new FindOneAndUpdateOptions();
        updateOptions.upsert(true);
        String vpcId = System.getenv("VPC_ID");
        // 3 cases
        // 1. If 2 threads are trying to insert same host simultaneously then both will succeed with upsert true
        // 2. If we are trying to insert different host but same id (hashCode collision) then it will fail,
        //    so we loop 20 times till we succeed
        boolean flag = false;
        for (int i=0;i < 100; i++) {
            id += i;
            try {
                dataActor.createCollectionForHostAndVpc(host, id, vpcId, tags, accessType, isLatestRagDetection);
                flag = true;
                break;
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error while inserting apiCollection, trying again " + i + " " + e.getMessage());
            }
        }
        if (flag) { // flag tells if we were successfully able to insert collection
            loggerMaker.infoAndAddToDb("Using collectionId=" + id + " for " + host);
            return id;
        } else {
            throw new Exception("Not able to insert");
        }
    }


    int numberOfSyncs = 0;

    private static int lastSyncLimitFetch = 0;
    private static final int REFRESH_INTERVAL = 60 * 10; // 10 minutes.
    private static SyncLimit syncLimit = FeatureAccess.fullAccess.fetchSyncLimit();
    private static SyncLimit mcpAssetSyncLimit = FeatureAccess.noAccess.fetchSyncLimit();
    private static SyncLimit aiAssetSyncLimit = FeatureAccess.noAccess.fetchSyncLimit();

    private void fetchSyncLimit() {
        try {
            if ((lastSyncLimitFetch + REFRESH_INTERVAL) >= Context.now()) {
                return;
            }

            int accountId = Context.getActualAccountId();
            // to:do check for on-prem air gapped deployments
            Organization organization = OrgUtils.getOrganizationCached(accountId);
            FeatureAccess featureAccess = UsageMetricUtils.getFeatureAccess(organization, MetricTypes.ACTIVE_ENDPOINTS);
            loggerMaker.infoAndAddToDb("Fetching api sync limit for accountId: " + accountId + " with usageLimit: "
                + featureAccess.getUsageLimit() + " and usage: " + featureAccess.getUsage());
            syncLimit = featureAccess.fetchSyncLimit();
            mcpAssetSyncLimit = fetchSyncLimit(organization, MetricTypes.MCP_ASSET_COUNT);
            aiAssetSyncLimit = fetchSyncLimit(organization, MetricTypes.AI_ASSET_COUNT);
            lastSyncLimitFetch = Context.now();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetching sync limit from feature access " + e);
        }
    }

    public static boolean isBlockedHost(String hostName) {
        if (hostName == null) return false;
        hostName = hostName.toLowerCase();

        // Fast IP address check using pre-compiled pattern
        if (IP_ADDRESS_PATTERN.matcher(hostName).matches()) {
            return true;
        }

        // Fast domain check using the ignore list
        return IGNORE_HOST_NAMES.stream().anyMatch(hostName::contains);
    }

    public static boolean isBlockedContentType(String contentType) {
        if (contentType == null || contentType.isEmpty()) return false;
        contentType = contentType.toLowerCase();
        return contentType.contains("html") || contentType.contains("text/html");
    }

    public static boolean blockRedirects(HttpResponseParams responseParam) {
        // Early exit for non-302 responses
        if (responseParam.getStatusCode() != 302) return false;

        // Early exit for null request params or payload
        boolean isRequestPayloadEmpty = false;
        if (responseParam.getRequestParams().getPayload() == null
                || responseParam.getRequestParams().getPayload().isEmpty()
                || EMPTY_JSON.equals(responseParam.getRequestParams().getPayload())) {
            isRequestPayloadEmpty = true;
        }

        boolean isResponsePayloadEmpty = false;
        if (responseParam.getPayload() == null
                || responseParam.getPayload().isEmpty()
                || EMPTY_JSON.equals(responseParam.getPayload())) {
            isResponsePayloadEmpty = true;
        }

        if (!isRequestPayloadEmpty || !isResponsePayloadEmpty) {
            return false;
        }

        String locationHeader = getHeaderValue(responseParam.getHeaders(), "location");
        return locationHeader != null && locationHeader.contains("pagenotfound");
    }

    /**
     * Parses a tags JSON string into a map. Returns null if the input is null/empty or cannot be parsed.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, String> parseTagsMap(String tagsJson) {
        if (tagsJson == null || tagsJson.isEmpty()) {
            return null;
        }
        try {
            return gson.fromJson(tagsJson, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Gets the hostname to use for collection creation. For AI agent traffic (N8N, LangChain, Copilot),
     * reconstructs the full hostname by prepending bot/workflow name to the base hostname.
     * For regular traffic, returns the hostname from headers as-is.
     *
     * @param responseParam The HTTP response parameters
     * @return The hostname to use for collection creation
     */
    public static String getHostnameForCollection(HttpResponseParams responseParam) {
        return getHostnameForCollection(responseParam, parseTagsMap(responseParam.getTags()));
    }

    // Loopback addresses: "127.0.0.1" (optionally with a port, e.g. "127.0.0.1:2424") and IPv6 "::1".
    private static final Pattern LOOPBACK_HOST_PATTERN =
        Pattern.compile("^(?:127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|\\[?::1\\]?)(:\\d+)?$");

    /**
     * Loopback IP hosts (e.g. "127.0.0.1:2424") are not valid hostnames per
     * {@link RuntimeUtil#isValidHostname(String)} (they contain no letters), so they would never
     * take the host-collection path in {@link #useHostCondition} and would instead be bucketed into
     * the vxlan-based collection. Rewriting them to "localhost" (preserving any port) lets such
     * traffic get its own host-named collection. Only the collection-naming path uses this; the
     * in-process block list ({@link #IGNORE_HOST_NAMES}) is intentionally left untouched.
     */
    static String normalizeLoopbackHost(String hostName) {
        if (hostName == null) return null;
        Matcher m = LOOPBACK_HOST_PATTERN.matcher(hostName.trim());
        if (!m.matches()) return hostName;
        String port = m.group(1);
        return port == null ? "localhost" : "localhost" + port;
    }

    /**
     * Sources whose traffic getHostnameForCollection keys by bot-name instead of the raw Host
     * header - each one gets its own dedicated, per-bot collection that no unrelated real host
     * ever shares. isDedicatedBotCollection() relies on this same list to know when the -agentic
     * fork is unnecessary.
     */
    private static boolean isRecognizedAiAgentSource(String source) {
        return source != null && (source.equals(Constants.AI_AGENT_SOURCE_N8N)
                || source.equals(Constants.AI_AGENT_SOURCE_LANGCHAIN)
                || source.equals(Constants.AI_AGENT_SOURCE_COPILOT_STUDIO)
                || source.equals(Constants.AI_AGENT_SOURCE_DATABRICS)
                || source.equals(Constants.AI_AGENT_SOURCE_VERTEX)
                || source.equals(Constants.AI_AGENT_SOURCE_SNOWFLAKE)
                || source.equals(Constants.AI_AGENT_SOURCE_MICROSOFT_DEFENDER)
                || source.equals(Constants.AI_AGENT_SOURCE_ENDPOINT)
                || source.equals(Constants.AI_AGENT_SOURCE_AWS_BEDROCK)
                || source.equals(Constants.AI_AGENT_SOURCE_AWS_QUICK)
                || source.equals(Constants.AI_AGENT_SOURCE_ALIBABA_CLOUD)
                || source.equals(Constants.AI_AGENT_SOURCE_AZURE_FOUNDRY)
                || source.equals(Constants.AI_AGENT_SOURCE_GCP_VERTEX_AI));
    }

    public static String getHostnameForCollection(HttpResponseParams responseParam, Map<String, String> tagsMap) {
        // Get base hostname from headers
        String baseHostname = getHeaderValue(responseParam.getRequestParams().getHeaders(), "host");
        if (baseHostname == null || baseHostname.isEmpty()) {
            return baseHostname;
        }
        // Loopback IPs (127.0.0.1[:port], ::1) are not valid hostnames, so without this they would
        // fall into the vxlan collection instead of a host-named one. Map them to "localhost".
        // Gated per-account (opt-in); a no-op for every other account.
        if (LOOPBACK_HOST_NORMALIZATION_ACCOUNTS.contains(Context.getActualAccountId())) {
            baseHostname = normalizeLoopbackHost(baseHostname);
        }

        if (tagsMap == null) {
            return baseHostname;
        }

        try {

            // Check if this is an AI agent source
            String source = tagsMap.get(Constants.AI_AGENT_TAG_SOURCE);
            if (!isRecognizedAiAgentSource(source)) {
                // Not AI agent traffic, return base hostname
                return baseHostname;
            }

            // Extract bot name from tags
            String botName = tagsMap.get(Constants.AI_AGENT_TAG_BOT_NAME);
            if (botName == null || botName.isEmpty()) {
                // No bot name provided, log warning and use base hostname as-is
                loggerMaker.infoAndAddToDb("AI agent traffic from " + source + " missing bot-name in tags. Using base hostname: " + baseHostname, LogDb.RUNTIME);
                return baseHostname;
            }

            // Microsoft Defender traffic: collection name is bot-name.openclaw.defender.microsoft.com
            if (source.equals(Constants.AI_AGENT_SOURCE_MICROSOFT_DEFENDER)) {
                return botName;
            }

            // ENDPOINT source with MICROSOFT_DEFENDER connector: collection name is bot-name.openclaw.defender.microsoft.com
            if (source.equals(Constants.AI_AGENT_SOURCE_ENDPOINT)) {
                String connector = tagsMap.get(Constants.AI_AGENT_TAG_CONNECTOR);
                if (Constants.AI_AGENT_CONNECTOR_MICROSOFT_DEFENDER.equals(connector)) {
                    return botName;
                }
            }

            if (source.equals(Constants.AI_AGENT_SOURCE_ENDPOINT)) {
                String connector = tagsMap.get(Constants.AI_AGENT_TAG_CONNECTOR);
                String appName = tagsMap.get(Constants.AI_AGENT_APP_NAME);
                if(Constants.AI_AGENT_CONNECTOR_SENTINEL.equals(connector) || Constants.AI_AGENT_CONNECTOR_CROWDSTRIKE.equals(connector)) {
                    return botName + "." + appName;
                }
            }

            if (source.equals(Constants.AI_AGENT_SOURCE_AWS_BEDROCK) || source.equals(Constants.AI_AGENT_SOURCE_AWS_QUICK)
                    || source.equals(Constants.AI_AGENT_SOURCE_ALIBABA_CLOUD) || source.equals(Constants.AI_AGENT_SOURCE_AZURE_FOUNDRY)
                    || source.equals(Constants.AI_AGENT_SOURCE_GCP_VERTEX_AI)){
                return botName;
            }
            // Reconstruct full hostname: bot-name.base-hostname
            return botName + "." + baseHostname;

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Failed to reconstruct AI agent hostname, using base hostname");
            return baseHostname;
        }
    }

    public static FILTER_TYPE applyTrafficFilterInProcess(HttpResponseParams responseParam){

        FILTER_TYPE filterType = FILTER_TYPE.ALLOWED;
        String hostName = getHeaderValue(responseParam.getRequestParams().getHeaders(), "host");
        String contentType = getHeaderValue(responseParam.getRequestParams().getHeaders(), "content-type");

        // Block filter: Ignore ip host, localhost, kubernetes host etc.
        if (responseParam.getStatusCode() >= 400 || isBlockedHost(hostName) || isBlockedContentType(contentType)) {
            filterType = FILTER_TYPE.BLOCKED;
            return filterType;
        }

        if (blockRedirects(responseParam)) {
            return FILTER_TYPE.BLOCKED;
        }

        // Modify host header to Kubernetes Service filter
        // TODO: Make this generic or customer specific
        // String serviceName = getHeaderValue(responseParam.getRequestParams().getHeaders(), "x-akto-k8s-privatecloud.agoda.com/service");
        // if (serviceName != null && serviceName.length() > 0){
        //     responseParam.getRequestParams().getHeaders().put("host", Arrays.asList(hostName + "-" + serviceName));
        //     filterType = FILTER_TYPE.MODIFIED;
        // }

        // Merge am-pc collections
        if(hostName.contains("am-pc")) {
            responseParam.getRequestParams().getHeaders().put("host", Arrays.asList("am-pc.ID.am.agoda.is"));
            filterType = FILTER_TYPE.MODIFIED;
        }

        return filterType;
    }

    public static FILTER_TYPE isValidResponseParam(HttpResponseParams responseParam, Map<String, FilterConfig> filterMap, Map<String, List<ExecutorNode>> executorNodesMap){
        FILTER_TYPE filterType = FILTER_TYPE.UNCHANGED;
        String message = responseParam.getOrig();
        RawApi rawApi = RawApi.buildFromMessage(message);
        rawApi.getRequest().setHeaders(responseParam.getRequestParams().getHeaders());
        int apiCollectionId = responseParam.requestParams.getApiCollectionId();
        String url = responseParam.getRequestParams().getURL();
        Method method = Method.fromString(responseParam.getRequestParams().getMethod());
        ApiInfoKey apiInfoKey = new ApiInfoKey(apiCollectionId, url, method);
        for (Entry<String, FilterConfig> apiFilterEntry : filterMap.entrySet()) {
            try {
                FilterConfig apiFilter = apiFilterEntry.getValue();
                Map<String, Object> varMap = apiFilter.resolveVarMap();
                VariableResolver.resolveWordList(varMap, new HashMap<ApiInfoKey, List<String>>() {
                    {
                        put(apiInfoKey, Arrays.asList(message));
                    }
                }, apiInfoKey);
                String filterExecutionLogId = UUID.randomUUID().toString();
                ValidationResult res = validateFilter(apiFilter.getFilter().getNode(), rawApi,
                        apiInfoKey, varMap, filterExecutionLogId);
                if (res.getIsValid()) {
                    // handle custom filters here
                    if(apiFilter.getId().equals(FilterConfig.DEFAULT_BLOCK_FILTER)){
                        return FILTER_TYPE.BLOCKED;
                    }

                    // handle execute here
                    List<ExecutorNode> nodes = executorNodesMap.getOrDefault(apiFilter.getId(), new ArrayList<>());
                    if(!nodes.isEmpty()){
                        RawApi modifiedApi = new ParseAndExecute().execute(nodes, rawApi, apiInfoKey, varMap, filterExecutionLogId);
                        responseParam = Utils.convertRawApiToHttpResponseParams(modifiedApi, responseParam);
                        filterType = FILTER_TYPE.MODIFIED;
                    }else{
                        filterType = FILTER_TYPE.ALLOWED;
                    }
                    
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, String.format("Error in httpCallFilter %s", e.toString()));
                filterType = FILTER_TYPE.ERROR;
            }
        }
        return filterType;
    }


    public static Pair<HttpResponseParams,FILTER_TYPE> applyAdvancedFilters(HttpResponseParams responseParams, Map<String, List<ExecutorNode>> executorNodesMap,  Map<String,FilterConfig> filterMap){
        if (filterMap != null && !filterMap.isEmpty()) {
            FILTER_TYPE filterType = FILTER_TYPE.UNCHANGED; 

            if (INPROCESS_ADVANCED_FILTERS_ACCOUNTS.contains(Context.getActualAccountId())) {

                filterType = applyTrafficFilterInProcess(responseParams);
            }else{

                filterType = isValidResponseParam(responseParams, filterMap,  executorNodesMap);
            }

            if(filterType.equals(FILTER_TYPE.BLOCKED)){
                return new Pair<HttpResponseParams,FilterConfig.FILTER_TYPE>(null, FILTER_TYPE.BLOCKED);
            }else{
                return new Pair<HttpResponseParams,FilterConfig.FILTER_TYPE>(responseParams, filterType);
            }
        }
        return new Pair<HttpResponseParams,FilterConfig.FILTER_TYPE>(responseParams, FILTER_TYPE.ERROR);
    }

    public List<HttpResponseParams> syncFunction(List<HttpResponseParams> responseParams, boolean syncImmediately, boolean fetchAllSTI, AccountSettings accountSettings)  {
        // USE ONLY filteredResponseParams and not responseParams
        List<HttpResponseParams> filteredResponseParams = responseParams;
        if (accountSettings != null && accountSettings.getDefaultPayloads() != null) {
            filteredResponseParams = filterDefaultPayloads(filteredResponseParams, accountSettings.getDefaultPayloads());
        }
        filteredResponseParams = filterHttpResponseParams(filteredResponseParams, accountSettings);
        boolean isHarOrPcap = aggregate(filteredResponseParams, aggregatorMap);
        apiCatalogSync.setMergeUrlsOnVersions(accountSettings.isAllowMergingOnVersions());

        for (int apiCollectionId: aggregatorMap.keySet()) {
            URLAggregator aggregator = aggregatorMap.get(apiCollectionId);
            apiCatalogSync.computeDelta(aggregator, false, apiCollectionId);
        }

        if (Context.getActualAccountId() == 1745303931 || Context.getActualAccountId() == 1741069294 || Context.getActualAccountId() == 1749515934 || Context.getActualAccountId() == 1753864648) {
            for (HttpResponseParams responseParam: filteredResponseParams) {
                dependencyAnalyser.analyse(responseParam.getOrig(), responseParam.requestParams.getApiCollectionId());
            }
        }

        this.sync_count += filteredResponseParams.size();
        int syncThresh = numberOfSyncs < 10 ? 10000 : sync_threshold_count;
        executeCatalogSync(syncImmediately, fetchAllSTI, isHarOrPcap, syncThresh);
        return filteredResponseParams;
    }

    private void executeCatalogSync(boolean syncImmediately, boolean fetchAllSTI, boolean isHarOrPcap, int syncThresh) {
        if (syncImmediately || this.sync_count >= syncThresh || (Context.now() - this.last_synced) > this.sync_threshold_time || isHarOrPcap) {
            long startTime = System.currentTimeMillis();
            numberOfSyncs++;
            loggerMaker.infoAndAddToDb("Starting Syncing API catalog..." + numberOfSyncs);
            List<ApiCollection> apiCollections = dataActor.fetchAllApiCollectionsMeta(true);
            for (ApiCollection apiCollection: apiCollections) {
                apiCollectionsMap.put(apiCollection.getId(), apiCollection);
            }
            fetchSyncLimit();
            apiCatalogSync.syncWithDB(syncImmediately, fetchAllSTI, syncLimit, mcpAssetSyncLimit, aiAssetSyncLimit);
            if (Context.getActualAccountId() == 1745303931 || Context.getActualAccountId() == 1741069294 || Context.getActualAccountId() == 1749515934 || Context.getActualAccountId() == 1753864648) {
                dependencyAnalyser.dbState = apiCatalogSync.dbState;
                dependencyAnalyser.syncWithDb();
            }
            syncTrafficMetricsWithDB();
            this.last_synced = Context.now();
            this.sync_count = 0;

            long endTime = System.currentTimeMillis();
            loggerMaker.infoAndAddToDb("Completed Syncing API catalog..." + numberOfSyncs + " " + (endTime - startTime) + " ms");
        }
    }

    /**
     * Checks if the HTTP response is N8N traffic by examining tags.
     *
     * @param httpResponseParam The HTTP response parameters
     * @return true if this is N8N traffic, false otherwise
     */
    private boolean isN8nTraffic(Map<String, String> tagsMap) {
        if (tagsMap == null) {
            return false;
        }
        return Constants.AI_AGENT_SOURCE_N8N.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    private boolean isSnowflakeTraffic(Map<String, String> tagsMap) {
        if (tagsMap == null) {
            return false;
        }
        return Constants.AI_AGENT_SOURCE_SNOWFLAKE.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    private boolean isAlibabaCloudTraffic(Map<String, String> tagsMap) {
        return tagsMap != null && Constants.AI_AGENT_SOURCE_ALIBABA_CLOUD.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    private boolean isFoundryTraffic(Map<String, String> tagsMap) {
        return tagsMap != null && Constants.AI_AGENT_SOURCE_AZURE_FOUNDRY.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    /** Foundry inventory (discovery) or synthesized MCP tool records: no foundryMetadata trace, no elastic record. */
    static boolean isFoundryNonConversation(Map<String, String> tagsMap) {
        return tagsMap != null && Constants.AI_AGENT_SOURCE_AZURE_FOUNDRY.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE))
                && (Constants.AI_AGENT_DISCOVERY_METADATA_ONLY.equals(tagsMap.get(Constants.AI_AGENT_TAG_DISCOVERY_TYPE))
                    || tagsMap.containsKey(Constants.AI_AGENT_TAG_MESSAGE_KIND));
    }

    /** Google Cloud Vertex AI connector (GCP_VERTEX_AI), not the older VERTEX_AI source. */
    private boolean isGcpVertexTraffic(Map<String, String> tagsMap) {
        return tagsMap != null && Constants.AI_AGENT_SOURCE_GCP_VERTEX_AI.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    /**
     * True for the collections of Vertex agents and models, which are not MCP servers even when they hold tool endpoints.
     * A server registered in Agent Registry (agentType VERTEX_MCP_SERVER) has a collection of its own and is one.
     */
    static boolean isVertexAgentOrModelCollection(Map<String, String> tagsMap) {
        return tagsMap != null && Constants.AI_AGENT_SOURCE_GCP_VERTEX_AI.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE))
                && !"VERTEX_MCP_SERVER".equals(tagsMap.get("agentType"));
    }

    /** Vertex inventory (discovery) or synthesized MCP tool records: no vertexMetadata trace, no elastic record. */
    static boolean isVertexNonConversation(Map<String, String> tagsMap) {
        return tagsMap != null && Constants.AI_AGENT_SOURCE_GCP_VERTEX_AI.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE))
                && (Constants.AI_AGENT_DISCOVERY_METADATA_ONLY.equals(tagsMap.get(Constants.AI_AGENT_TAG_DISCOVERY_TYPE))
                    || tagsMap.containsKey(Constants.AI_AGENT_TAG_MESSAGE_KIND));
    }

    private boolean isBedrockAgentTraffic(Map<String, String> tagsMap) {
        if (tagsMap == null) {
            return false;
        }
        return Constants.AI_AGENT_SOURCE_AWS_BEDROCK.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE))
                || Constants.AI_AGENT_SOURCE_AWS_QUICK.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    private boolean isCopilotTrafficRaw(Map<String,String> tagsMap) {
        try {
            if (tagsMap == null) return false;
            return Constants.AI_AGENT_SOURCE_COPILOT_STUDIO.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE))
                    || Constants.COPILOT_STUDIO_AI_AGENT_NAME.equalsIgnoreCase(tagsMap.get(Constants.AI_AGENT_APP_NAME))
                    || Constants.COPILOT_STUDIO_AI_AGENT_NAME.equalsIgnoreCase(tagsMap.get(Constants.SAAS_AGENT_TAG_NAME));
        } catch (Exception e) { return false; }
    }

    /** Configuration snapshots, not conversations; also satisfies isCopilotTrafficRaw, so callers must check this first. */
    private boolean isCopilotInventory(Map<String,String> tagsMap) {
        try {
            if (tagsMap == null) return false;
            return isCopilotTrafficRaw(tagsMap)
                    && "true".equalsIgnoreCase(tagsMap.get(Constants.AKTO_COPILOT_INVENTORY_TAG));
        } catch (Exception e) { return false; }
    }

    private boolean shouldStoreSnowflakeAgentTrace(Map<String,String> tagsMap) {
        try {
            String source = tagsMap != null ? tagsMap.get(Constants.AI_AGENT_TAG_SOURCE) : null;
            return source != null && Constants.AI_AGENT_SOURCE_SNOWFLAKE.equalsIgnoreCase(source.trim());
        } catch (Exception e) { return false; }
    }

    private String resolveAgentNameFromTags(String tagsJson) {
        try {
            if (tagsJson == null || tagsJson.isEmpty()) return null;
            @SuppressWarnings("unchecked")
            Map<String, String> tagsMap = gson.fromJson(tagsJson, Map.class);
            if (tagsMap == null) return null;
            String name = tagsMap.get(Constants.AI_AGENT_TAG_BOT_NAME);
            if (name != null && !name.isEmpty()) return name;
            name = tagsMap.get("agent");
            if (name != null && !name.isEmpty()) return name;
        } catch (Exception ignored) {}
        return null;
    }

    /** The one agent identifier Copilot Studio transcripts actually carry. */
    private String resolveAgentIdFromTags(String tagsJson) {
        try {
            if (tagsJson == null || tagsJson.isEmpty()) return null;
            @SuppressWarnings("unchecked")
            Map<String, String> tagsMap = gson.fromJson(tagsJson, Map.class);
            if (tagsMap == null) return null;
            String id = tagsMap.get(Constants.AI_AGENT_TAG_BOT_SCHEMA_NAME);
            return id != null && !id.isEmpty() ? id : null;
        } catch (Exception ignored) { return null; }
    }

    private void embedTracesInResponsePayload(HttpResponseParams httpResponseParam, String traces) {
        try {
            if (traces == null || traces.isEmpty()) {
                return;
            }
            Map<String, Object> payloadMap = JSONUtils.getMap(httpResponseParam.getPayload());
            if (payloadMap == null) {
                loggerMaker.warn("[Trace Embedding] response payload is not a JSON object, skipping traces embedding");
                return;
            }
            Object tracesValue = JSONUtils.fromJson(traces, Object.class);
            payloadMap.put("traces", tracesValue != null ? tracesValue : traces);
            String updatedPayload = JSONUtils.getString(payloadMap);
            if (updatedPayload == null) {
                return;
            }
            httpResponseParam.setPayload(updatedPayload);
            Map<String, Object> origMap = JSONUtils.getMap(httpResponseParam.getOrig());
            if (origMap != null) {
                origMap.put("responsePayload", updatedPayload);
                String updatedOrig = JSONUtils.getString(origMap);
                if (updatedOrig != null) {
                    httpResponseParam.setOrig(updatedOrig);
                }
            }
            loggerMaker.warn("[Trace Embedding] embedded traces in response payload successfully");
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error embedding traces in response payload: " + e.getMessage());
        }
    }

    /**
     * awsMetadata is already fully captured as structured Trace/Span/service-graph data by
     * BedrockAgentTraceParser by the time this runs — it can embed full tool-call outputs
     * (file listings, page dumps, etc.), which routinely pushes the sample-data message this
     * account's Kafka producer ships to database-abstractor past Kafka's default 1MB
     * max.request.size. That failure is silent (KafkaProducer.doSend() swallows
     * RecordTooLargeException internally and only logs via a bare, non-persisted
     * logger.error in the producer callback), so oversized samples vanish with no trace
     * instead of erroring — stripping it here, before it reaches httpResponseParam.getOrig()
     * (what APICatalogSync.recordMessage() captures as the sample), avoids that outcome.
     */
    private void stripAwsMetadataFromSample(HttpResponseParams httpResponseParam) {
        stripMetadataFromSample(httpResponseParam, "awsMetadata");
    }

    /** Same as stripAwsMetadataFromSample, for any connector's metadata key (e.g. alibabaMetadata). */
    private void stripMetadataFromSample(HttpResponseParams httpResponseParam, String metadataKey) {
        try {
            String updatedPayload = JSONUtils.removeKey(httpResponseParam.getPayload(), metadataKey);
            if (updatedPayload == null || updatedPayload.equals(httpResponseParam.getPayload())) {
                return;
            }
            httpResponseParam.setPayload(updatedPayload);
            Map<String, Object> origMap = JSONUtils.getMap(httpResponseParam.getOrig());
            if (origMap != null) {
                origMap.put("responsePayload", updatedPayload);
                String updatedOrig = JSONUtils.getString(origMap);
                if (updatedOrig != null) {
                    httpResponseParam.setOrig(updatedOrig);
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error stripping " + metadataKey + " from sample payload: " + e.getMessage());
        }
    }

    private void parseCopilotTrace(HttpResponseParams httpResponseParam) {
        try {
            String traces = httpResponseParam.getTraces();
            if (traces == null || traces.isEmpty()) {
                loggerMaker.warn("Copilot trace: traces field is null or empty, skipping");
                return;
            }
            if (!CopilotActivityParser.getInstance().canParse(traces)) {
                loggerMaker.warn("Copilot trace: canParse returned false, skipping");
                return;
            }
            loggerMaker.warn("Copilot trace: attempting to parse activities");
            TraceParseResult result = CopilotActivityParser.getInstance().parse(traces);
            if (result.getTrace() != null) {
                if (httpResponseParam.getRequestParams() != null) {
                    result.getTrace().setApiCollectionId(httpResponseParam.getRequestParams().getApiCollectionId());
                }
                // Enrich agent name from HTTP tags if parser only found the default
                String resolvedName = resolveAgentNameFromTags(httpResponseParam.getTags());
                if (resolvedName != null && result.getTrace().getAiAgentName() != null
                        && result.getTrace().getAiAgentName().equals("Copilot Agent")) {
                    result.getTrace().setAiAgentName(resolvedName);
                    result.getTrace().setName(resolvedName);
                    // Also update root span name
                    if (result.getSpans() != null) {
                        result.getSpans().stream()
                                .filter(s -> s.getParentSpanId() == null)
                                .findFirst()
                                .ifPresent(root -> root.setName(resolvedName));
                    }
                }
            }
            loggerMaker.warn("Copilot trace: parsed " +
                    (result.getSpans() != null ? result.getSpans().size() : 0) +
                    " spans, traceId=" + (result.getTrace() != null ? result.getTrace().getId() : "null") +
                    ", status=" + (result.getTrace() != null ? result.getTrace().getStatus() : "null") +
                    ", apiCollectionId=" + (result.getTrace() != null ? result.getTrace().getApiCollectionId() : "null"));
            dataActor.storeTrace(result.getTrace());
            if (result.getSpans() != null && !result.getSpans().isEmpty()) {
                dataActor.storeSpans(result.getSpans());
            }
            if (httpResponseParam.getRequestParams() != null) {
                int apiCollectionId = httpResponseParam.getRequestParams().getApiCollectionId();
                if (apiCollectionId != -1) {
                    String agentId = resolveAgentIdFromTags(httpResponseParam.getTags());
                    Map<String, ServiceGraphEdgeInfo> edges = buildServiceGraphFromSpans(result.getSpans(), agentId);
                    if (edges != null && !edges.isEmpty()) {
                        ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId, edges);
                    }
                    loggerMaker.warn("Copilot trace: service graph updated with " +
                            (edges != null ? edges.size() : 0) + " edges for collectionId=" + apiCollectionId);
                }
            }
            loggerMaker.warn("Copilot trace: stored successfully, spans=" +
                    (result.getSpans() != null ? result.getSpans().size() : 0));
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing Copilot trace: " + e.getMessage());
        }
    }

    /** Builds the agent's tool graph from an inventory sample — graph edges only, same shape as parseArcadeServiceGraph. */
    private void parseCopilotInventory(HttpResponseParams httpResponseParam) {
        try {
            String payload = httpResponseParam.getPayload();
            if (payload == null || payload.isEmpty()) {
                return;
            }
            if (!CopilotInventoryParser.getInstance().canParse(payload)) {
                loggerMaker.info("Copilot inventory: payload is not an agent row, skipping", LogDb.RUNTIME);
                return;
            }
            if (httpResponseParam.getRequestParams() == null) {
                return;
            }

            int apiCollectionId = httpResponseParam.getRequestParams().getApiCollectionId();
            if (apiCollectionId == -1) {
                return;
            }

            // Fetch existing edges so the parser can merge onto a transcript-created root instead of forking a second one.
            Map<String, ServiceGraphEdgeInfo> existingEdges = null;
            ApiCollection existingCollection = dataActor.fetchApiCollectionMeta(apiCollectionId);
            if (existingCollection != null) {
                existingEdges = existingCollection.getServiceGraphEdges();
            }

            Map<String, ServiceGraphEdgeInfo> edges = CopilotInventoryParser.getInstance().parse(payload, existingEdges);
            if (edges != null && !edges.isEmpty()) {
                // Inventory is a full snapshot every run — anything missing now was genuinely removed, so prune; scope by agentId too since two agents can share a name.
                ServiceGraphEdgeInfo rootEdge = edges.values().stream()
                        .filter(e -> CopilotInventoryParser.USER_NODE.equals(e.getSourceService()))
                        .findFirst().orElse(null);
                String agentId = rootEdge != null && rootEdge.getMetadata() != null
                        ? (String) rootEdge.getMetadata().get(CopilotInventoryParser.AGENT_ID_KEY) : null;
                // Above 200 connectors Microsoft returns a random subset per run, so pruning against it would churn the graph.
                boolean truncated = rootEdge != null && rootEdge.getMetadata() != null
                        && Boolean.TRUE.equals(rootEdge.getMetadata().get(CopilotInventoryParser.SNAPSHOT_TRUNCATED_KEY));
                if (rootEdge != null && agentId != null && !agentId.isEmpty() && !truncated) {
                    Map<String, String> scope = new HashMap<>();
                    scope.put(CopilotInventoryParser.DISCOVERED_VIA_KEY, CopilotInventoryParser.DISCOVERED_VIA);
                    scope.put(CopilotInventoryParser.AGENT_ID_KEY, agentId);
                    ServiceGraphBuilder.getInstance().pruneAndUpdateServiceGraph(
                            apiCollectionId, existingEdges, rootEdge.getTargetService(), scope, edges);
                } else {
                    // Nothing safe to prune against — no agent id, or a partial row; fall back to add-only.
                    ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId, edges);
                }
                loggerMaker.infoAndAddToDb("Copilot inventory: service graph updated with " + edges.size()
                        + " edges for collectionId=" + apiCollectionId, LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing Copilot inventory: " + e.getMessage());
        }
    }

    private boolean isAgenticTraffic(Map<String, String> tagsMap) {
        return isArgusTraffic(tagsMap) || isAtlasTraffic(tagsMap)
                || (tagsMap != null && Constants.AI_AGENT_SOURCE_AWS_BEDROCK.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE)));
    }

    /**
     * Parses N8N trace metadata from responsePayload and stores trace/span data.
     * The responsePayload structure is: {"output": {...}, "n8nTraceMetadata": {...}}
     * where n8nTraceMetadata contains the full n8n execution JSON needed by N8nTraceParser.
     *
     * @param httpResponseParam The HTTP response containing n8n trace data in responsePayload
     */
    private void parseN8nTrace(HttpResponseParams httpResponseParam) {
        try {
            String payload = httpResponseParam.getPayload();
            if (payload == null || payload.isEmpty()) {
                return;
            }

            // Parse the responsePayload JSON to extract n8nTraceMetadata
            @SuppressWarnings("unchecked")
            Map<String, Object> payloadMap = gson.fromJson(payload, Map.class);
            if (payloadMap == null || !payloadMap.containsKey("n8nTraceMetadata")) {
                // Not an n8n trace response, skip
                return;
            }

            // Extract the n8nTraceMetadata field
            Object n8nTraceMetadata = payloadMap.get("n8nTraceMetadata");
            if (n8nTraceMetadata == null) {
                return;
            }

            // Convert metadata back to JSON string for parser
            String n8nTraceJson = gson.toJson(n8nTraceMetadata);

            // Validate if this is parseable n8n trace data
            boolean canParse = N8nTraceParser.getInstance().canParse(n8nTraceJson);
            loggerMaker.info("parseN8nTrace: N8nTraceParser.canParse() = " + canParse, LogDb.RUNTIME);

            if (!canParse) {
                loggerMaker.info("n8nTraceMetadata found but not valid n8n trace format", LogDb.RUNTIME);
                // Log first 500 chars for debugging
                String tracePreview = n8nTraceJson.length() > 500 ? n8nTraceJson.substring(0, 500) + "..." : n8nTraceJson;
                loggerMaker.info("Invalid trace preview: " + tracePreview, LogDb.RUNTIME);
                return;
            }

            loggerMaker.info("Found valid N8N workflow execution trace", LogDb.RUNTIME);

            // Parse trace using N8nTraceParser
            TraceParseResult result = N8nTraceParser.getInstance().parse(n8nTraceJson);
            if (result.getTrace() != null && httpResponseParam.getRequestParams() != null) {
                result.getTrace().setApiCollectionId(httpResponseParam.getRequestParams().getApiCollectionId());
            }

            // Store trace and spans using dataActor
            dataActor.storeTrace(result.getTrace());
            if (result.getSpans() != null && !result.getSpans().isEmpty()) {
                dataActor.storeSpans(result.getSpans());
                loggerMaker.info("Stored N8N trace with " + result.getSpans().size() + " spans", LogDb.RUNTIME);
            }

            // Extract workflowId and get/create API collection
            String workflowId = result.getWorkflowId();
            if (workflowId == null || workflowId.isEmpty()) {
                loggerMaker.info("N8N trace missing workflowId, skipping service graph update", LogDb.RUNTIME);
                return;
            }

            String hostname = getHostnameForCollection(httpResponseParam);
            int apiCollectionId = ServiceGraphBuilder.getInstance().getApiCollectionIdFromWorkflowId(workflowId, hostname);


            if (apiCollectionId != -1) {
                java.util.Map<String, ServiceGraphEdgeInfo> edges = N8nTraceParser.getInstance().extractServiceGraph(n8nTraceJson);
                if (edges != null && !edges.isEmpty()) {
                    ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId, edges);
                    loggerMaker.info("Updated service graph for N8N workflow: " + workflowId
                        + " (collection: " + apiCollectionId + ", hostname: " + hostname + ") with " + edges.size() + " edges", LogDb.RUNTIME);
                }
            } else {
                loggerMaker.info("Invalid API collection ID for N8N workflowId: " + workflowId, LogDb.RUNTIME);
            }

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing N8N trace: " + e.getMessage());
        }
    }

    /**
     * Alibaba Cloud connector (source ALIBABA_CLOUD): responsePayload.alibabaMetadata → a trace with
     * spans (traffic only) and service-graph edges (traffic and discovery) for the collection the
     * record was stored under. Unlike Bedrock, edges refresh their hover metadata on every record,
     * so a gateway's current plug-ins or an agent's current RAM policies show.
     */
    private void parseAlibabaCloudTrace(HttpResponseParams httpResponseParam) {
        try {
            String payload = httpResponseParam.getPayload();
            if (payload == null || payload.isEmpty()) {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> payloadMap = gson.fromJson(payload, Map.class);
            Object metadata = payloadMap == null ? null : payloadMap.get(AlibabaCloudTraceParser.METADATA_KEY);
            if (metadata == null) {
                return;
            }
            String json = gson.toJson(metadata);
            AlibabaCloudTraceParser parser = AlibabaCloudTraceParser.getInstance();
            if (!parser.canParse(json)) {
                loggerMaker.info("alibabaMetadata found but not parseable", LogDb.RUNTIME);
                return;
            }
            String botName = resolveAgentNameFromTags(httpResponseParam.getTags());
            int apiCollectionId = httpResponseParam.getRequestParams() != null
                ? httpResponseParam.getRequestParams().getApiCollectionId() : -1;

            // Discovery records describe inventory: graph edges only, no trace.
            if (!parser.isDiscovery(json)) {
                TraceParseResult result = parser.parse(json, botName);
                if (result.getTrace() != null) {
                    result.getTrace().setApiCollectionId(apiCollectionId);
                    dataActor.storeTrace(result.getTrace());
                }
                if (result.getSpans() != null && !result.getSpans().isEmpty()) {
                    dataActor.storeSpans(result.getSpans());
                }
            }

            if (apiCollectionId != -1) {
                Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, botName);
                if (edges != null && !edges.isEmpty()) {
                    ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId, edges, true);
                    loggerMaker.info("Updated service graph for Alibaba Cloud " + botName + " (collection "
                        + apiCollectionId + ") with " + edges.size() + " edges", LogDb.RUNTIME);
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing Alibaba Cloud metadata: " + e.getMessage());
        }
    }

    /**
     * Microsoft Foundry connector (source AZURE_FOUNDRY): responsePayload.foundryMetadata → a trace with
     * spans (traffic only) and service-graph edges (traffic and discovery). Token counts come from the
     * response's usage. Edges refresh their hover metadata on every record, like Alibaba's.
     */
    private void parseFoundryTrace(HttpResponseParams httpResponseParam) {
        try {
            String payload = httpResponseParam.getPayload();
            if (payload == null || payload.isEmpty()) {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> payloadMap = gson.fromJson(payload, Map.class);
            Object metadata = payloadMap == null ? null : payloadMap.get(FoundryTraceParser.METADATA_KEY);
            if (metadata == null) {
                return;
            }
            String json = gson.toJson(metadata);
            FoundryTraceParser parser = FoundryTraceParser.getInstance();
            if (!parser.canParse(json)) {
                loggerMaker.info("foundryMetadata found but not parseable", LogDb.RUNTIME);
                return;
            }
            String botName = resolveAgentNameFromTags(httpResponseParam.getTags());
            int apiCollectionId = httpResponseParam.getRequestParams() != null
                ? httpResponseParam.getRequestParams().getApiCollectionId() : -1;

            // Discovery records describe inventory: graph edges only, no trace.
            if (!parser.isDiscovery(json)) {
                Object usage = payloadMap.get("usage");
                Map<?, ?> usageMap = usage instanceof Map ? (Map<?, ?>) usage : Collections.emptyMap();
                Object in = usageMap.get("prompt_tokens");
                Object out = usageMap.get("completion_tokens");
                TraceParseResult result = parser.parse(json, botName,
                    in instanceof Number ? ((Number) in).intValue() : 0,
                    out instanceof Number ? ((Number) out).intValue() : 0);
                if (result.getTrace() != null) {
                    result.getTrace().setApiCollectionId(apiCollectionId);
                    dataActor.storeTrace(result.getTrace());
                }
                if (result.getSpans() != null && !result.getSpans().isEmpty()) {
                    dataActor.storeSpans(result.getSpans());
                }
            }

            if (apiCollectionId != -1) {
                Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, botName);
                if (edges != null && !edges.isEmpty()) {
                    ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId, edges, true);
                    loggerMaker.info("Updated service graph for Azure Foundry " + botName + " (collection "
                        + apiCollectionId + ") with " + edges.size() + " edges", LogDb.RUNTIME);
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing Azure Foundry metadata: " + e.getMessage());
        }
    }

    /**
     * Google Cloud Vertex AI connector (source GCP_VERTEX_AI): responsePayload.vertexMetadata → a trace with
     * spans (traffic only) and service-graph edges (traffic and discovery). Token counts come from the
     * response's usage. Edges refresh their hover metadata on every record, like Foundry's.
     */
    private void parseVertexTrace(HttpResponseParams httpResponseParam) {
        try {
            String payload = httpResponseParam.getPayload();
            if (payload == null || payload.isEmpty()) {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> payloadMap = gson.fromJson(payload, Map.class);
            Object metadata = payloadMap == null ? null : payloadMap.get(VertexTraceParser.METADATA_KEY);
            if (metadata == null) {
                return;
            }
            String json = gson.toJson(metadata);
            VertexTraceParser parser = VertexTraceParser.getInstance();
            if (!parser.canParse(json)) {
                loggerMaker.info("vertexMetadata found but not parseable", LogDb.RUNTIME);
                return;
            }
            String botName = resolveAgentNameFromTags(httpResponseParam.getTags());
            int apiCollectionId = httpResponseParam.getRequestParams() != null
                ? httpResponseParam.getRequestParams().getApiCollectionId() : -1;

            // Discovery records describe inventory: graph edges only, no trace.
            if (!parser.isDiscovery(json)) {
                Object usage = payloadMap.get("usage");
                Map<?, ?> usageMap = usage instanceof Map ? (Map<?, ?>) usage : Collections.emptyMap();
                Object in = usageMap.get("prompt_tokens");
                Object out = usageMap.get("completion_tokens");
                TraceParseResult result = parser.parse(json, botName,
                    in instanceof Number ? ((Number) in).intValue() : 0,
                    out instanceof Number ? ((Number) out).intValue() : 0);
                if (result.getTrace() != null) {
                    result.getTrace().setApiCollectionId(apiCollectionId);
                    dataActor.storeTrace(result.getTrace());
                }
                if (result.getSpans() != null && !result.getSpans().isEmpty()) {
                    dataActor.storeSpans(result.getSpans());
                }
            }

            if (apiCollectionId != -1) {
                Map<String, ServiceGraphEdgeInfo> edges = parser.extractServiceGraph(json, botName);
                if (edges != null && !edges.isEmpty()) {
                    ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId, edges, true);
                    loggerMaker.info("Updated service graph for Google Cloud Vertex AI " + botName + " (collection "
                        + apiCollectionId + ") with " + edges.size() + " edges", LogDb.RUNTIME);
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing Google Cloud Vertex AI metadata: " + e.getMessage());
        }
    }

    private void parseBedrockAgentTrace(HttpResponseParams httpResponseParam, Map<String, String> tagsMap) {
        try {
            String payload = httpResponseParam.getPayload();
            if (payload == null || payload.isEmpty()) {
                return;
            }

            // Parse the responsePayload JSON to extract awsMetadata
            @SuppressWarnings("unchecked")
            Map<String, Object> payloadMap = gson.fromJson(payload, Map.class);
            if (payloadMap == null) {
                return;
            }
            if (!payloadMap.containsKey("awsMetadata")) {
                // The connector emits tool requests separately, even if no final answer arrives.
                // Update inventory only. There is no conversation or span to store here.
                HttpRequestParams request = httpResponseParam.getRequestParams();
                if (request != null && request.getApiCollectionId() != -1 && "POST".equals(request.getMethod())) {
                    Map<String, ServiceGraphEdgeInfo> edges = BedrockAgentTraceParser.getInstance()
                        .extractToolRequestGraph(request.getURL(), tagsMap, payloadMap);
                    if (!edges.isEmpty()) {
                        ServiceGraphBuilder.getInstance().updateServiceGraphPreferringDeeperChain(
                            request.getApiCollectionId(), edges);
                    }
                }
                return;
            }

            // Extract the awsMetadata field
            Object awsMetadata = payloadMap.get("awsMetadata");
            if (awsMetadata == null) {
                return;
            }

            // Convert metadata to JSON string for parser
            String bedrockTraceJson = gson.toJson(awsMetadata);

            // Validate if this is parseable Bedrock Agent trace data
            boolean canParse = BedrockAgentTraceParser.getInstance().canParse(bedrockTraceJson);
            loggerMaker.info("parseBedrockAgentTrace: BedrockAgentTraceParser.canParse() = " + canParse, LogDb.RUNTIME);

            if (!canParse) {
                loggerMaker.info("awsMetadata found but not valid Bedrock Agent trace format", LogDb.RUNTIME);
                // Log first 500 chars for debugging
                String tracePreview = bedrockTraceJson.length() > 500 ? bedrockTraceJson.substring(0, 500) + "..." : bedrockTraceJson;
                loggerMaker.info("Invalid trace preview: " + tracePreview, LogDb.RUNTIME);
                return;
            }

            loggerMaker.info("Found valid Bedrock Agent execution trace", LogDb.RUNTIME);

            // awsMetadata's traceData can be empty (e.g. a plain Converse call), leaving
            // BedrockAgentTraceParser nothing to derive a bot name from — the HTTP-level
            // "bot-name" tag (the same one used to name the collection) covers that gap.
            String fallbackBotName = resolveAgentNameFromTags(httpResponseParam.getTags());

            // Parse trace using BedrockAgentTraceParser
            TraceParseResult result = BedrockAgentTraceParser.getInstance().parse(bedrockTraceJson, fallbackBotName);
            if (result.getTrace() != null && httpResponseParam.getRequestParams() != null) {
                result.getTrace().setApiCollectionId(httpResponseParam.getRequestParams().getApiCollectionId());
            }

            // Store trace and spans using dataActor
            dataActor.storeTrace(result.getTrace());
            if (result.getSpans() != null && !result.getSpans().isEmpty()) {
                dataActor.storeSpans(result.getSpans());
                loggerMaker.info("Stored Bedrock Agent trace with " + result.getSpans().size() + " spans", LogDb.RUNTIME);
            }

            // Attach the service graph to the same collection the trace was just stored
            // under (not a name-based lookup, unlike N8N — that breaks whenever the
            // resolved botName doesn't match any stored collection name).
            String botName = (String) result.getMetadata().get("botName");
            String agentType = (String) result.getMetadata().get("agentType");

            if (httpResponseParam.getRequestParams() != null) {
                int apiCollectionId = httpResponseParam.getRequestParams().getApiCollectionId();
                if (apiCollectionId != -1) {
                    Map<String, ServiceGraphEdgeInfo> edges = BedrockAgentTraceParser.getInstance().extractServiceGraph(bedrockTraceJson, fallbackBotName, tagsMap);
                    if (edges != null && !edges.isEmpty()) {
                        // Depth-aware rather than the plain additive merge: these records vary in
                        // how much of the call they can name (a tools/list request has no MCP
                        // target, an unattributable caller has no agent), so the first one a
                        // collection sees must not pin the graph to its shape.
                        ServiceGraphBuilder.getInstance().updateServiceGraphPreferringDeeperChain(apiCollectionId, edges);
                        loggerMaker.info("Updated service graph for Bedrock Agent: " + botName
                            + " (agentType: " + agentType + ", collection: " + apiCollectionId
                            + ") with " + edges.size() + " edges", LogDb.RUNTIME);
                    }
                }
            }

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing Bedrock Agent trace: " + e.getMessage());
        }
    }

    /**
     * Checks if the HTTP response is Arcade traffic by examining tags.
     *
     * @param httpResponseParam The HTTP response parameters
     * @return true if this is Arcade traffic, false otherwise
     */
    private boolean isArcadeTraffic(Map<String, String> tagsMap) {
        if (tagsMap == null) {
            return false;
        }
        return Constants.AI_AGENT_SOURCE_ARCADE_DEV.equals(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    private boolean isAtlasTraffic(Map<String,String> tagsMap) {
        try {
            if (tagsMap == null) {
                return false;
            }

            String source = tagsMap.get(Constants.AI_AGENT_TAG_SOURCE);
            return Constants.AI_AGENT_SOURCE_ENDPOINT.equals(source);

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error checking if traffic is Atlas: " + e.getMessage());
            return false;
        }
    }

    private boolean isArgusTraffic(Map<String,String> tagsMap) {
        try {
            if (tagsMap == null) {
                return false;
            }

            return tagsMap.containsKey(Constants.AKTO_GEN_AI_TAG);

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error checking if traffic is Argus: " + e.getMessage());
            return false;
        }
    }

    /**
     * Builds and updates service graph edges for Arcade traffic.
     * Extracts tool metadata from Arcade-specific request headers.
     *
     * @param httpResponseParam The HTTP response containing Arcade headers
     */
    @SuppressWarnings("unchecked")
    private void parseArcadeServiceGraph(HttpResponseParams httpResponseParam) {
        try {
            int apiCollectionId = httpResponseParam.requestParams.getApiCollectionId();
            if (apiCollectionId == -1) {
                loggerMaker.info("Invalid API collection ID for Arcade traffic, skipping service graph update", LogDb.RUNTIME);
                return;
            }

            Map<String, List<String>> requestHeaders = httpResponseParam.getRequestParams().getHeaders();

            String userAgent = getHeaderValue(requestHeaders, "user-agent");
            String toolkit = getHeaderValue(requestHeaders, "x-arcade-toolkit");

            // Fetch existing collection to merge mcp-server-names across calls
            List<String> mcpServerNames = new ArrayList<>();
            Map<String, ServiceGraphEdgeInfo> existingEdges = new HashMap<>();
            ApiCollection existingCollection = dataActor.fetchApiCollectionMeta(apiCollectionId);
            if (existingCollection != null) {
                if (existingCollection.getServiceGraphEdges() != null) {
                    existingEdges.putAll(existingCollection.getServiceGraphEdges());
                    ServiceGraphEdgeInfo existingEdge = existingEdges.get("ARCADE");
                    if (existingEdge != null && existingEdge.getMetadata() != null) {
                        Object existing = existingEdge.getMetadata().get("mcp-server-names");
                        if (existing instanceof List) {
                            List<String> existingNames = (List<String>) existing;
                            mcpServerNames.addAll(existingNames);
                        }
                    }
                }
            }

            if (toolkit != null && !toolkit.isEmpty() && !mcpServerNames.contains(toolkit)) {
                mcpServerNames.add(toolkit);
            }

            Map<String, Object> metadata = new HashMap<>();
            metadata.put("type", "mcp");
            metadata.put("user-agent", userAgent != null ? userAgent : "");
            metadata.put("mcp-server-names", mcpServerNames);

            // Replace the ARCADE edge with the fully merged one and write directly,
            // bypassing ServiceGraphBuilder which would discard updates to existing edges.
            existingEdges.put("ARCADE", new ServiceGraphEdgeInfo("AGENT", "ARCADE", metadata));
            dataActor.updateServiceGraphEdges(apiCollectionId, existingEdges);
            loggerMaker.info("Updated service graph for Arcade traffic (collection: " + apiCollectionId + ") with toolkits: " + mcpServerNames, LogDb.RUNTIME);

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing Arcade service graph: " + e.getMessage());
        }
    }

    /**
     * Stores Snowflake Cortex traces (multi-span when observability data is present) from {@link HttpResponseParams}.
     */
    private void storeSnowflakeAgentTrace(HttpResponseParams httpResponseParam) {
        try {
            String tagsJson = httpResponseParam.getTags();
            @SuppressWarnings("unchecked")
            Map<String, String> tagsMap = gson.fromJson(tagsJson, Map.class);
            if (tagsMap == null) {
                return;
            }
            String source = tagsMap.get(Constants.AI_AGENT_TAG_SOURCE);
            if (source == null || !Constants.AI_AGENT_SOURCE_SNOWFLAKE.equalsIgnoreCase(source.trim())) {
                return;
            }
            loggerMaker.warn("Snowflake agent trace: attempting to parse and store");
            if (!SnowflakeTraceParser.getInstance().canParse(httpResponseParam)) {
                loggerMaker.warn("Snowflake agent trace: canParse returned false, skipping");
                return;
            }
            TraceParseResult snowflakeResult = SnowflakeTraceParser.getInstance().parse(httpResponseParam);
            loggerMaker.warn("Snowflake agent trace: parsed " + (snowflakeResult.getSpans() != null ? snowflakeResult.getSpans().size() : 0) + " spans, traceId=" + (snowflakeResult.getTrace() != null ? snowflakeResult.getTrace().getId() : "null"));
            loggerMaker.warn("Snowflake trace JSON: " + gson.toJson(snowflakeResult.getTrace()));
            loggerMaker.warn("Snowflake spans JSON: " + gson.toJson(snowflakeResult.getSpans()));
            dataActor.storeTrace(snowflakeResult.getTrace());
            if (snowflakeResult.getSpans() != null && !snowflakeResult.getSpans().isEmpty()) {
                dataActor.storeSpans(snowflakeResult.getSpans());
            }
            loggerMaker.warn("Snowflake agent trace: stored successfully");
            if (httpResponseParam.getRequestParams() != null) {
                int apiCollectionId = httpResponseParam.getRequestParams().getApiCollectionId();
                if (apiCollectionId != -1) {
                    Map<String, ServiceGraphEdgeInfo> edges = buildServiceGraphFromSpans(snowflakeResult.getSpans(), null);
                    if (edges != null && !edges.isEmpty()) {
                        ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId, edges);
                    }
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error storing Snowflake trace: " + e.getMessage());
        }
    }

    // TEMPORARY diagnostics for the Datadog import: Info logs with a payload excerpt. Remove once the import is verified.
    private void importLog(String source, int apiCollectionId, String step) {
        loggerMaker.infoAndAddToDb("[imported-trace " + source + "] collection=" + apiCollectionId + " " + step, LogDb.RUNTIME);
    }

    private void storeImportedTrace(HttpResponseParams response, int apiCollectionId, String source) {
        try {
            String payload = response.getPayload();
            importLog(source, apiCollectionId, "1/5 received payloadLength=" + (payload == null ? -1 : payload.length()));
            TraceParseResult result = ImportedTraceSources.parse(source, payload, apiCollectionId);
            importLog(source, apiCollectionId, "2/5 parsed traceId=" + result.getTrace().getId() + " spans=" + result.getSpans().size()
                    + " rootSpanId=" + result.getTrace().getRootSpanId() + " metadata=" + result.getTrace().getMetadata());
            dataActor.upsertNewRelicTrace(result.getTrace(), result.getSpans());
            importLog(source, apiCollectionId, "3/5 trace and spans upserted traceId=" + result.getTrace().getId());
            ServiceGraphBuilder.getInstance().updateServiceGraph(apiCollectionId,
                    buildServiceGraphFromSpans(result.getSpans(), null),
                    edge -> "null".equals(edge.getSourceService()) || "null".equals(edge.getTargetService()));
            importLog(source, apiCollectionId, "4/5 service graph updated");
            FeatureAccess access = UsageMetricUtils.getFeatureAccessSaas(Context.getActualAccountId(), "AGENT_TRAFFIC_LOGS");
            int agentRecords = 0;
            String host = getHeaderValue(response.getRequestParams().getHeaders(), "host");
            if (access != null && access.getIsGranted()) {
                if (host != null && !host.isEmpty()) {
                    for (Span span : result.getSpans()) {
                        AgentQueryRecord record = ImportedTraceSources.toAgentQueryRecord(source,
                                span, result.getTrace(), Context.getActualAccountId(), host);
                        PayloadRedaction.storeAgentRecord(record, response, dataActor::storeAgentQueryData);
                        agentRecords++;
                    }
                }
            }
            importLog(source, apiCollectionId, "5/5 done agentTrafficLogsGranted=" + (access != null && access.getIsGranted())
                    + " host=" + host + " agentRecordsStored=" + agentRecords);
        } catch (Exception e) {
            String reason = String.valueOf(e.getMessage());
            loggerMaker.errorAndAddToDb(e, "Could not import " + source + " trace for collection " + apiCollectionId
                    + ": " + e.getClass().getSimpleName() + ": " + reason.substring(0, Math.min(reason.length(), 200)), LogDb.RUNTIME);
        } catch (StackOverflowError e) {
            // an Error, not an Exception: uncaught it ends the consumer thread and nothing is read from Kafka again
            loggerMaker.errorAndAddToDb("Could not import " + source + " trace for collection " + apiCollectionId
                    + ": StackOverflowError", LogDb.RUNTIME);
        } finally {
            stripMetadataFromSample(response, ImportedTraceSources.payloadKey(source));
        }
    }

    /** True for connectors that import whole traces (New Relic, Datadog), tagged by source. */
    private static boolean isImportedTraceTraffic(Map<String, String> tagsMap) {
        return tagsMap != null && ImportedTraceSources.isImported(tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
    }

    private Map<String, ServiceGraphEdgeInfo> buildServiceGraphFromSpans(List<Span> spans, String agentId) {
        Map<String, ServiceGraphEdgeInfo> edges = new HashMap<>();
        if (spans == null || spans.isEmpty()) return edges;
        Map<String, Span> byId = new HashMap<>();
        for (Span s : spans) byId.put(s.getId(), s);
        for (Span span : spans) {
            String targetService = sanitizeServiceName(span.getName());
            String spanKind = span.getSpanKind();
            Map<String, Object> meta = new HashMap<>();
            meta.put("type", spanKind);
            meta.put("edgeParam", spanKind);

            if (span.getParentSpanId() == null) {
                // Root (agent) span — add as a target so the UI shows it as "AI Agent"
                // Stamped so same-named agents' transcript roots stay disambiguated, same as inventory-built roots.
                if (agentId != null) meta.put(CopilotInventoryParser.AGENT_ID_KEY, agentId);
                edges.put(targetService, new ServiceGraphEdgeInfo("User", targetService, meta));
            } else {
                Span parent = byId.get(span.getParentSpanId());
                String sourceService = parent != null ? sanitizeServiceName(parent.getName()) : "User";
                edges.put(targetService, new ServiceGraphEdgeInfo(sourceService, targetService, meta));
            }
        }
        return edges;
    }

    /** \p{L}/\p{N} preserves non-Latin names instead of collapsing to underscores; must stay identical to CopilotInventoryParser.sanitizeServiceName. */
    private static String sanitizeServiceName(String name) {
        if (name == null) return "unknown";
        return name.replaceAll("[^\\p{L}\\p{N}_\\-]", "_");
    }

    private List<HttpResponseParams> filterDefaultPayloads(List<HttpResponseParams> filteredResponseParams, Map<String, DefaultPayload> defaultPayloadMap) {
        List<HttpResponseParams> ret = new ArrayList<>();
        for(HttpResponseParams httpResponseParams: filteredResponseParams) {
            if (matchesDefaultPayload(httpResponseParams, defaultPayloadMap)) {
                if (Utils.printDebugUrlLog(httpResponseParams.getRequestParams().getURL())) {
                    Utils.printUrlDebugLog("Found debug url in filterDefaultPayloads " + httpResponseParams.getRequestParams().getURL());
                }
                continue;
            }


            ret.add(httpResponseParams);
        }

        return ret;
    }

    public void syncTrafficMetricsWithDB() {
        loggerMaker.infoAndAddToDb("Starting syncing traffic metrics");
        try {
            syncTrafficMetricsWithDBHelper();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error while updating traffic metrics: " + e.getMessage());
        } finally {
            trafficMetricsMap = new HashMap<>();
        }
        loggerMaker.infoAndAddToDb("Finished syncing traffic metrics");
    }

    public void syncTrafficMetricsWithDBHelper() {
        List<BulkUpdates> bulkUpdates = new ArrayList<>();
        BasicDBObject metricsData = new BasicDBObject();
        int accountId = Context.getActualAccountId();
        Organization organization = OrgUtils.getOrganizationCached(accountId);
        for (TrafficMetrics trafficMetrics: trafficMetricsMap.values()) {
            TrafficMetrics.Key key = trafficMetrics.getId();
            Map<String, Long> countMap = trafficMetrics.getCountMap();

            if (countMap == null || countMap.isEmpty()) continue;

            Map<String, Object> filterMap = TrafficMetricsDao.getFiltersMap(key);

            int count = 0;
            ArrayList<String> individualUpdates = new ArrayList<>();
            for (String ts: countMap.keySet()) {
                UpdatePayload updatePayload = new UpdatePayload("countMap." + ts, countMap.get(ts), "inc");
                individualUpdates.add(updatePayload.toString());
                count += countMap.get(ts);
            }

            if (organization != null && (Main.isOnprem || RuntimeMode.isHybridDeployment())) {
                String metricKey = key.getName().name() + "|" + key.getIp() + "|" + key.getHost() + "|" + key.getVxlanID() + "|" + organization.getId() + "|" + accountId;
                count += (int) metricsData.getOrDefault(metricKey, 0);
                metricsData.put(metricKey, count);
            }

            bulkUpdates.add(new BulkUpdates(filterMap, individualUpdates));

        }

        if (bulkUpdates.size() > 0) {
            List<Object> writesForTraffic = new ArrayList<>();
            writesForTraffic.addAll(bulkUpdates);
            dataActor.bulkWriteTrafficMetrics(writesForTraffic);
        }
    }

    public static boolean useHostCondition(String hostName, HttpResponseParams.Source source) {
        List<HttpResponseParams.Source> whiteListSource = Arrays.asList(HttpResponseParams.Source.MIRRORING);
        boolean hostNameCondition = RuntimeUtil.isValidHostname(hostName);
        return whiteListSource.contains(source) &&  hostNameCondition && ApiCollection.useHost;
    }

    public static int getBucketStartEpoch() {
        return Context.now()/(3600*24);
    }

    public static int getBucketEndEpoch() {
        return Context.now()/(3600*24) + 1;
    }

    public static TrafficMetrics.Key getTrafficMetricsKey(HttpResponseParams httpResponseParam, TrafficMetrics.Name name) {
        int bucketStartEpoch = getBucketStartEpoch();
        int bucketEndEpoch = getBucketEndEpoch();

        String hostName = getHeaderValue(httpResponseParam.getRequestParams().getHeaders(), "host");

        if (hostName != null &&  hostName.toLowerCase().equals(hostName.toUpperCase()) ) {
            hostName = "ip-host";
        }

        return new TrafficMetrics.Key(
                httpResponseParam.getSourceIP(), hostName, httpResponseParam.requestParams.getApiCollectionId(),
                name, bucketStartEpoch, bucketEndEpoch
        );
    }

    public void incTrafficMetrics(TrafficMetrics.Key key, int value)  {
        if (trafficMetricsMap == null) trafficMetricsMap = new HashMap<>();
        TrafficMetrics trafficMetrics = trafficMetricsMap.get(key);
        if (trafficMetrics == null) {
            trafficMetrics = new TrafficMetrics(key, new HashMap<>());
            trafficMetricsMap.put(key, trafficMetrics);
        }

        trafficMetrics.inc(value);
    }

    public static final String CONTENT_TYPE = "CONTENT-TYPE";

    public boolean isRedundantEndpoint(String url, Pattern pattern){
        Matcher matcher = pattern.matcher(url);
        return matcher.matches();
    }

    private boolean isInvalidContentType(String contentType){
        boolean res = false;
        if(contentType == null || contentType.length() == 0) return res;

        res = contentType.contains("javascript") || contentType.contains("png");
        return res;
    }

    /**
     * Updates API collection tags if any new tags are detected.
     * 
     * @param hostNameMapKey     key for the host name map, which is used to create
     *                           collections based on host names.
     * @param httpResponseParams
     */
    public void updateApiCollectionTags(String hostNameMapKey, HttpResponseParams httpResponseParams, String accessType) {
        // The host branch below writes to createCollectionBasedOnHostName(hostNameMapKey.hashCode()),
        // so the id read here has to be the same document or one collection's tags get written onto
        // another. hostName is not unique - a service-tag collection also records the host it was
        // seen on - and hostNameToIdMap keeps one id per host, so for a shared hostname it can
        // resolve to the wrong collection, and which one wins depends on load order. Prefer the
        // host collection's own id, falling back to the map (and leaving the NON_HOSTNAME_KEY
        // branch, which writes by vxlanId, untouched).
        int apiCollectionId;
        if (!hostNameMapKey.contains(NON_HOSTNAME_KEY)
                && apiCollectionsMap.containsKey(hostNameMapKey.hashCode())) {
            apiCollectionId = hostNameMapKey.hashCode();
        } else {
            apiCollectionId = hostNameToIdMap.get(hostNameMapKey);
        }
        updateApiCollectionTags(apiCollectionId, httpResponseParams, hostNameMapKey, false, accessType);
    }

    // Overloaded version for service-tag collections where we already have the apiCollectionId
    public void updateApiCollectionTags(int apiCollectionId, HttpResponseParams httpResponseParams, String hostNameMapKey, boolean isServiceTagCollection, String accessType) {
        ApiCollection apiCollection = apiCollectionsMap.get(apiCollectionId);

        if( apiCollection == null) {
            loggerMaker.debug("No tags updated. ApiCollection not found for id: " + apiCollectionId);
            return;
        }

        boolean accessTypeChanged = false;
        if (accessType != null && !accessType.equals(apiCollection.getAccessType())) {
            apiCollection.setAccessType(accessType);
            accessTypeChanged = true;
        }


        // Update the tags in-memory for the apiCollection
        if(Utils.printDebugUrlLog(httpResponseParams.getRequestParams().getURL()) || (Utils.printDebugHostLog(httpResponseParams) != null)) {
            Utils.printUrlDebugLog("Updating tags in-memory for apiCollectionId: " + apiCollectionId + " with hostNameMapKey: " + hostNameMapKey
                    + " url: " + httpResponseParams.getRequestParams().getURL() + " and tags: " + httpResponseParams.getTags());
        }

        List<CollectionTags> tagsList;
        if (DIRECTION_OUTBOUND.equals(httpResponseParams.getDirection())) {
            // On outbound traffic the pod labels describe the CALLER, not this collection, so
            // merging them here would give the callee one tag per calling service. Keep the tags
            // the collection already has rather than clearing them.
            tagsList = apiCollection.getTagsList();
        } else {
            tagsList = CollectionTags.convertTagsFormat(httpResponseParams.getTags());
            tagsList = filterTagsForAccount(tagsList);
            tagsList = CollectionTags.getUniqueTags(apiCollection, tagsList);
            apiCollection.setTagsList(tagsList);
            apiCollectionsMap.put(apiCollectionId, apiCollection);
        }
        

        int lastSynctime = this.apiCollectionIdTagsSyncTimestampMap.getOrDefault(apiCollectionId, 0);
        if (!accessTypeChanged && Context.now() - lastSynctime < this.sync_threshold_time) {
            // Avoid updating tags too frequently
            return;
        }

        // Fetch from in-memory map 
        tagsList = apiCollectionsMap.get(apiCollectionId).getTagsList();
        this.apiCollectionIdTagsSyncTimestampMap.put(apiCollectionId, Context.now());

        if (CollectionUtils.isEmpty(apiCollection.getTagsList()) || apiCollection.getTagsList().stream()
            .noneMatch(t -> Constants.AKTO_MCP_SERVER_TAG.equals(t.getKeyName()))) {
            Optional<CollectionTags> mcpServerTagOpt = getMcpServerTag(httpResponseParams);
            if (tagsList == null) {
                tagsList = new ArrayList<>();
            }
            if (mcpServerTagOpt.isPresent()) {
                tagsList.add(mcpServerTagOpt.get());
            }
        }

        if (CollectionUtils.isEmpty(apiCollection.getTagsList()) || apiCollection.getTagsList().stream()
                .noneMatch(t -> Constants.AKTO_GEN_AI_TAG.equals(t.getKeyName()))) {
            Optional<CollectionTags> genAiTagOpt = getGenAiTag(httpResponseParams);
            if (tagsList == null) {
                tagsList = new ArrayList<>();
            }
            if (genAiTagOpt.isPresent()) {
                tagsList.add(genAiTagOpt.get());
            }
        }

        if (!accessTypeChanged && (tagsList == null || tagsList.isEmpty())) {
            return;
        }

        // Sync tags to DB based on collection type
        if (isServiceTagCollection) {
            // Service-tag collection - call createCollectionForServiceTag to update tags
            String serviceTag = apiCollection.getServiceTag();
            List<String> hostNames = apiCollection.getHostNames();
            String hostName = apiCollection.getHostName();
            dataActor.createCollectionForServiceTag(apiCollectionId, serviceTag, hostNames, tagsList, hostName, accessType, false);
        } else if (hostNameMapKey.contains(NON_HOSTNAME_KEY)) {
            String vpcId = System.getenv("VPC_ID");
            createCollectionSimpleForVpc(
                    httpResponseParams.requestParams.getApiCollectionId(), vpcId, tagsList, accessType);
        } else {
            try {
                createCollectionBasedOnHostName(hostNameMapKey.hashCode(), hostNameMapKey,
                        tagsList, accessType);
                // New browser LLM collection: audit its site, like a new MCP server.
                if (tagsList != null && tagsList.stream().anyMatch(t -> Constants.AKTO_BROWSER_LLM_TAG.equals(t.getKeyName()))) {
                    insertBrowserLlmAuditInfo(hostNameMapKey);
                }
            } catch (Exception e) {
                loggerMaker.error(
                        "Error while updating api collection tags for host: " + hostNameMapKey + " " + e.getMessage());
                e.printStackTrace();
            }
        }
        String log = "Updated tags for apiCollectionId: " + apiCollectionId + " url: " + httpResponseParams.getRequestParams().getURL() + " with tags: " + tagsList + " hostNameMapKey: " + hostNameMapKey;
        printL(log);
        if(Utils.printDebugUrlLog(httpResponseParams.getRequestParams().getURL()) || (Utils.printDebugHostLog(httpResponseParams) != null)) {
            Utils.printUrlDebugLog(log);
        }
    }

    // Same grouping as the Agentic assets LLMs tab (AgenticObserveAction.extractServiceNameForGrouping), so both tabs list the same sites.
    private static final Set<String> BROWSER_LLM_SUFFIX_TLDS = new HashSet<>(Arrays.asList(
            "io", "com", "net", "org", "cloud", "dev", "app", "ai", "co"));

    private static String browserLlmSite(String hostName) {
        if (hostName == null || hostName.trim().isEmpty() || hostName.contains("not-attached")) return null;
        String host = hostName.toLowerCase();
        String[] parts = host.split("\\.");
        if (parts.length < 3 || BROWSER_LLM_SUFFIX_TLDS.contains(parts[2])) return host;
        return String.join(".", Arrays.copyOfRange(parts, 2, parts.length));
    }

    // One mcp_audit_info row per browser LLM site (<user>.<browser>.<site> -> site) for Audit Data -> LLMs.
    private void insertBrowserLlmAuditInfo(String hostName) {
        String site = browserLlmSite(hostName);
        if (site == null) return;
        try {
            dataActor.insertMCPAuditDataLog(new McpAuditInfo(
                Context.now(), "", Constants.AKTO_BROWSER_LLM_TAG, 0,
                site, "", null, 0, null
            ));
        } catch (Exception e) {
            loggerMaker.error("Error inserting browser LLM audit info for host: " + hostName + " " + e.getMessage());
        }
    }

    // Agoda-specific tag keys
    // public: AktoPolicyNew reads the same key to attribute outbound calls to their caller.
    public static final String SERVICE_TAG_KEY = "privatecloud.agoda.com/service";
    private static final String ENVIRONMENT_TAG_KEY = "privatecloud.agoda.com/environment";
    private static final String COMPONENT_TAG_KEY = "catalog.agoda.com/component";

    private String extractServiceTag(Map<String, String> tagsMap) {
        if (tagsMap == null) {
            return null;
        }
        return tagsMap.get(SERVICE_TAG_KEY);
    }

    public int createApiCollectionId(HttpResponseParams httpResponseParam) {
        return createApiCollectionId(httpResponseParam, parseTagsMap(httpResponseParam.getTags()));
    }

    public int createApiCollectionId(HttpResponseParams httpResponseParam, Map<String, String> tagsMap){
        int apiCollectionId;

        String direction = httpResponseParam.getDirection();
        boolean isOutbound = DIRECTION_OUTBOUND.equals(direction);

        // Check if service tag is present in tags - if yes, use service-tag based collection.
        //
        // LOAD-BEARING: the direction check is what keeps collection membership correct. On
        // outbound traffic the mirroring daemonset resolves the labels of the pod that MADE the
        // call, so routing by them would file the callee's endpoints under the caller. Outbound
        // deliberately falls through to the host path, where the collection is keyed by the Host
        // header - the actual callee. The labels are still read, but only to attribute the call
        // to its caller in markAiAgentCaller().
        String serviceTagValue = extractServiceTag(tagsMap);
        if (serviceTagValue != null && !serviceTagValue.isEmpty() && !isOutbound) {
            return createApiCollectionIdByServiceTag(httpResponseParam, serviceTagValue, tagsMap);
        }

        // Use getHostnameForCollection to get reconstructed hostname for AI agents
        String hostName = getHostnameForCollection(httpResponseParam, tagsMap);

        if (hostName != null && !hostNameToIdMap.containsKey(hostName) && RuntimeUtil.hasSpecialCharacters(hostName)) {
            hostName = "Special_Char_Host";
        }

        int vxlanId = httpResponseParam.requestParams.getApiCollectionId();
        String vpcId = System.getenv("VPC_ID");
        // Outbound labels identify the caller, so they must not become tags on the callee's
        // collection. Matches the same guard in updateApiCollectionTags.
        List<CollectionTags> tagList = isOutbound
                ? new ArrayList<>()
                : CollectionTags.convertTagsFormat(httpResponseParam.getTags());
        if (!isImportedTraceTraffic(tagsMap)) {
            tagList = filterTagsForAccount(tagList);
        }

        if (useHostCondition(hostName, httpResponseParam.getSource())
                || (isImportedTraceTraffic(tagsMap) && HttpResponseParams.Source.MIRRORING == httpResponseParam.getSource()
                        && RuntimeUtil.isValidHostname(hostName))) {
            hostName = hostName.toLowerCase();
            hostName = hostName.trim();

            Optional<CollectionTags> mcpServerTagOpt = getMcpServerTag(httpResponseParam);
            Optional<CollectionTags> ragTagOpt = mcpServerTagOpt.isPresent() ? Optional.empty() : getRagTag(httpResponseParam);
            Optional<CollectionTags> genAiTagOpt = getGenAiTag(httpResponseParam);
            boolean isAgenticEndpoint = mcpServerTagOpt.isPresent() || ragTagOpt.isPresent() || genAiTagOpt.isPresent();
            // The three getters above discard their detection when SECURITY_TYPE_AGENTIC is not
            // granted, so isAgenticEndpoint is always false for an unentitled account. Caller
            // attribution must not depend on that entitlement (it adds a tag to the CALLER and
            // never makes a collection gen-ai/mcp, so it cannot move a collection between quotas),
            // hence the ungated re-check. Short-circuits for entitled accounts.
            // The two checks above re-derive "is the callee an AI asset" from THIS request, so a
            // caller is only attributed when the request it happened to make matches an LLM rule
            // literally. A host Akto has already classified does not count - which is why a caller
            // on /chat/completions was dropped while one on /v1/chat/completions was tagged, same
            // gateway. Consulting the callee's stored tag covers all three agentic families, and is
            // immune to path variation and to body redaction.
            if (isAgenticEndpoint
                    || calleeIsKnownAgentic(hostName)
                    || GenAiCollectionUtils.checkAndTagLLMCollection(httpResponseParam).getFirst()) {
                markAiAgentCaller(httpResponseParam, tagsMap, direction, hostName);
            }

            String contextSource = tagsMap == null ? null : tagsMap.get(Constants.AI_AGENT_TAG_SOURCE);
            String contextBotName = tagsMap == null ? null : tagsMap.get(Constants.AI_AGENT_TAG_BOT_NAME);
            boolean isEndpointSource = Constants.AI_AGENT_SOURCE_ENDPOINT.equals(contextSource);
            boolean isBedrockSource = Constants.AI_AGENT_SOURCE_AWS_BEDROCK.equals(contextSource);
            boolean isFoundrySource = Constants.AI_AGENT_SOURCE_AZURE_FOUNDRY.equals(contextSource);
            boolean isGcpVertexSource = Constants.AI_AGENT_SOURCE_GCP_VERTEX_AI.equals(contextSource);
            boolean isDedicatedBotCollection = isEndpointSource
                    || ((isBedrockSource || isFoundrySource || isGcpVertexSource) && contextBotName != null && !contextBotName.isEmpty());

            String realHostName = hostName;

            Integer realHostCollectionId = hostNameToIdMap.get(realHostName);
            ApiCollection realHostCollection = realHostCollectionId != null ? apiCollectionsMap.get(realHostCollectionId) : null;

            if (realHostCollection != null && !hasAtlasOrArgusTag(realHostCollection)
                    && isAgenticEndpoint && !isDedicatedBotCollection) {
                hostName = hostName + AGENTIC_COLLECTION_PREFIX;
            }

            String key = hostName;
            boolean ismcpServer = false;

            if (hostNameToIdMap.containsKey(key)) {
                apiCollectionId = hostNameToIdMap.get(key);
                String accessType = getOrComputeAccessType(direction, apiCollectionId);
                updateApiCollectionTags(key, httpResponseParam, accessType);

            } else {
                int id = hostName.hashCode();

                if (mcpServerTagOpt.isPresent()) {
                    if (tagList == null) {
                        tagList = new ArrayList<>();
                    }
                    tagList.add(mcpServerTagOpt.get());
                    ismcpServer = true;
                } else if (ragTagOpt.isPresent()) {
                    if (tagList == null) {
                        tagList = new ArrayList<>();
                    }
                    tagList.add(ragTagOpt.get());
                }

                if (genAiTagOpt.isPresent()) {
                    if (tagList == null) {
                        tagList = new ArrayList<>();
                    }
                    tagList.add(genAiTagOpt.get());
                }
                try {
                    String accessType = getOrComputeAccessType(direction, null);

                    apiCollectionId = createCollectionBasedOnHostName(id, hostName, tagList, accessType, true);
                    if(Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL()) || (Utils.printDebugHostLog(httpResponseParam) != null)) {
                        Utils.printUrlDebugLog("Created collection: " + apiCollectionId + " with hostNameMapKey: " + hostName
                            + " url: " + httpResponseParam.getRequestParams().getURL() + " and tags: " + httpResponseParam.getTags()
                        );
                    }

                    //New MCP server detected, audit it
                    if(ismcpServer) {
                        McpAuditInfo auditInfo;
                        try {
                            auditInfo = new McpAuditInfo(
                                Context.now(), "", AKTO_MCP_SERVER_TAG, 0,
                                realHostName, "", null,
                                apiCollectionId,
                                null
                            );
                            dataActor.insertMCPAuditDataLog(auditInfo);
                        } catch (Exception e) {
                            loggerMaker.error("Error creating or inserting MCP audit info: " + e.getMessage());
                        }
                    }
                    hostNameToIdMap.put(key, apiCollectionId);
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Failed to create collection for host : " + hostName);
                    String accessType = getOrComputeAccessType(direction, null);
                    createCollectionSimpleForVpc(vxlanId, vpcId, tagList, accessType, true);
                    hostNameToIdMap.put(NON_HOSTNAME_KEY + vxlanId, vxlanId);
                    apiCollectionId = httpResponseParam.requestParams.getApiCollectionId();
                }
            }

        } else {
            String key = NON_HOSTNAME_KEY + vxlanId;
            if (!hostNameToIdMap.containsKey(key)) {
                String accessType = getOrComputeAccessType(direction, null);
                createCollectionSimpleForVpc(vxlanId, vpcId, tagList, accessType);
                hostNameToIdMap.put(key, vxlanId);
            }else{
                String accessType = getOrComputeAccessType(direction, vxlanId);

                updateApiCollectionTags(key, httpResponseParam, accessType);
            }

            apiCollectionId = vxlanId;
        }
        return apiCollectionId;
    }

    public int createApiCollectionIdByServiceTag(HttpResponseParams httpResponseParam, String serviceTagValue) {
        return createApiCollectionIdByServiceTag(httpResponseParam, serviceTagValue, parseTagsMap(httpResponseParam.getTags()));
    }

    public int createApiCollectionIdByServiceTag(HttpResponseParams httpResponseParam, String serviceTagValue, Map<String, String> tagsMap) {
        int apiCollectionId;
        String hostName = getHostnameForCollection(httpResponseParam, tagsMap);
        String tagsJson = httpResponseParam.getTags();
        String direction = httpResponseParam.getDirection();

        // Generate collection ID from service tag value
        // No need for accountId since each account has its own separate database
        apiCollectionId = ApiCollection.generateServiceTagCollectionId(serviceTagValue);

        // Check if collection already exists in cache
        if (apiCollectionsMap.containsKey(apiCollectionId)) {
            String accessType = getOrComputeAccessType(direction, apiCollectionId);

            // Update hostNames list if hostname is new and update access type
            updateServiceTagCollectionHostNames(apiCollectionId, hostName, tagsJson, httpResponseParam, accessType);
            return apiCollectionId;
        }

        // Collection not in cache - create a dummy collection object and add to cache immediately
        // This prevents making DB calls for every message before the collection is created
        // The actual DB upsert will happen only once (first time we see this service tag)
        try {
            List<String> hostNamesList = new ArrayList<>();
            if (hostName != null && !hostName.isEmpty()) {
                hostNamesList.add(hostName);
            }
            List<CollectionTags> tagsList = CollectionTags.convertTagsFormat(tagsJson);
            tagsList = filterTagsForAccount(tagsList);

            String accessType = getOrComputeAccessType(direction, null);

            ApiCollection collection = new ApiCollection(
                apiCollectionId,
                serviceTagValue,  // name = service tag value
                Context.now(),    // startTs
                new HashSet<>(),  // urls (empty initially)
                hostName,             // hostName = null for service-tag collections
                0,                // vxlanId
                false,            // redact
                true              // sampleCollectionsDropped
            );
            collection.setServiceTag(serviceTagValue);
            collection.setHostNames(hostNamesList);
            collection.setTagsList(tagsList);
            collection.setAccessType(accessType);

            // Add to cache FIRST to prevent redundant calls
            apiCollectionsMap.put(apiCollectionId, collection);

            // Initialize hostname cache for this new collection
            Set<String> cachedHostNames = new HashSet<>();
            cachedHostNames.add(hostName);
            serviceTagCollectionHostNamesCache.put(apiCollectionId, cachedHostNames);

            // Create collection in DB with initial fields (upsert pattern - safe if already exists)
            dataActor.createCollectionForServiceTag(apiCollectionId, serviceTagValue, hostNamesList, tagsList, hostName, accessType, false);

            loggerMaker.infoAndAddToDb("Created service-tag collection: " + serviceTagValue
                + " (ID: " + apiCollectionId + ") for URL: " + httpResponseParam.getRequestParams().getURL());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error creating service-tag collection for: " + serviceTagValue);
            // Return vxlanId as fallback on error
            return httpResponseParam.requestParams.getApiCollectionId();
        }

        return apiCollectionId;
    }

    private void updateServiceTagCollectionHostNames(int collectionId, String hostName, String tagsJson, HttpResponseParams httpResponseParam, String accessType) {
        if (hostName == null || hostName.isEmpty()) {
            return;
        }

        try {
            // Check cache first to avoid redundant calls
            Set<String> cachedHostNames = serviceTagCollectionHostNamesCache.get(collectionId);
            if (cachedHostNames == null) {
                cachedHostNames = new HashSet<>();
                serviceTagCollectionHostNamesCache.put(collectionId, cachedHostNames);
            }

            if (!cachedHostNames.contains(hostName)) {
                dataActor.addHostNameToServiceTagCollection(collectionId, hostName);
                cachedHostNames.add(hostName);
            }

            // Update access type in cache and DB
            ApiCollection apiCollection = apiCollectionsMap.get(collectionId);
            if (apiCollection != null) {
                String oldAccessType = apiCollection.getAccessType();

                apiCollection.setAccessType(accessType);

                if (accessType != null && !accessType.equals(oldAccessType)) {
                    String serviceTag = apiCollection.getServiceTag();
                    List<String> hostNamesList = apiCollection.getHostNames();
                    List<CollectionTags> tagsList = apiCollection.getTagsList();
                    dataActor.createCollectionForServiceTag(collectionId, serviceTag, hostNamesList, tagsList, hostName, accessType, false);
                }

                if (apiCollection.getServiceTag() != null) {
                    updateApiCollectionTags(collectionId, httpResponseParam, apiCollection.getServiceTag(), true, accessType);
                }
            }

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error updating hostNames for collection: " + collectionId);
        }
    }

    private List<CollectionTags> filterTagsForAccount(List<CollectionTags> tagsList) {
        if (tagsList == null || tagsList.isEmpty()) {
            return tagsList;
        }

        if (!INPROCESS_ADVANCED_FILTERS_ACCOUNTS.contains(Context.getActualAccountId())) {
            return tagsList;
        }

        // Keep only these specific tag keys
        Set<String> allowedKeys = new HashSet<>();
        allowedKeys.add(SERVICE_TAG_KEY);
        allowedKeys.add(ENVIRONMENT_TAG_KEY);
        allowedKeys.add(COMPONENT_TAG_KEY);

        List<CollectionTags> filteredTags = new ArrayList<>();
        for (CollectionTags tag : tagsList) {
            if (tag != null && allowedKeys.contains(tag.getKeyName())) {
                filteredTags.add(tag);
            }
        }

        return filteredTags;
    }

    private boolean isBlankResponseBodyForGET(String method, String contentType, String matchContentType,
            String responseBody) {
        boolean res = true;
        if (contentType == null || contentType.length() == 0)
            return false;
        res &= contentType.contains(matchContentType);
        res &= "GET".equals(method.toUpperCase());

        /*
         * To be sure that the content type
         * header matches the actual payload.
         *
         * We will need to add more type validation as needed.
         */
        if (matchContentType.contains("html")) {
            res &= responseBody.startsWith("<") && responseBody.endsWith(">");
        } else {
            res &= false;
        }
        return res;
    }

    /**
     * Sends the agentic trace for this request to cyborg.
     *
     * Kept out of the filter loop's main body so it can also run for traffic the schema filters drop.
     * A prompt blocked by guardrails is ingested as 4xx, and that is exactly the traffic a trace has
     * to show - but API discovery should keep ignoring failed responses, so the message is still
     * dropped for schema purposes.
     */
    private void captureAgentTrace(HttpResponseParams httpResponseParam, Map<String, String> tagsMap) {
        FeatureAccess featureAccess = UsageMetricUtils.getFeatureAccessSaas(Context.getActualAccountId(), "AGENT_TRAFFIC_LOGS");
        boolean allowAnalysis = featureAccess != null && featureAccess.getIsGranted();
        if (!allowAnalysis || !isAgenticTraffic(tagsMap)
                || httpResponseParam.getRequestParams().getUrl().contains("skill")) {
            return;
        }

        // Foundry inventory and tool records have no conversation: graph edges and endpoints only.
        if (isFoundryNonConversation(tagsMap)) {
            return;
        }

        // Same for Vertex AI: inventory and tool records are not conversations.
        if (isVertexNonConversation(tagsMap)) {
            return;
        }

        // A model's tool request belongs in inventory even when there is no conversation.
        if (BedrockAgentTraceParser.isToolRequest(tagsMap)) {
            return;
        }

        AgentQueryRecord record = AgentQueryRecord.fromHttpResponseParams(
                httpResponseParam, tagsMap, getDeviceUserMap(), getDeviceClaudeDesktopInfoMap());
        if (record == null) {
            return;
        }

        loggerMaker.infoAndAddToDb("Storing agent query data " + record.toString());
        String payload = httpResponseParam.getRequestParams().getPayload();
        if ((payload != null && payload.length() > 3)
                || hasCursorResponseModel(record, httpResponseParam, tagsMap)) {
            loggerMaker.info("Actually storing agent record" + record.getSpanId());
            PayloadRedaction.storeAgentRecord(record, httpResponseParam, dataActor::storeAgentQueryData);
        }
    }

    static final String CLAUDE_USAGE_EVENT = "TranscriptUsage";
    static final String MODEL_SWITCH_EVENT = "PostModelSwitch";

    private static final String AI_AGENT_TAG = "\"" + Constants.AI_AGENT_APP_NAME + "\"";
    private static final Pattern NON_BLANK_MODEL = Pattern.compile("\"model\"\\s*:\\s*\"\\s*[^\"\\s]");

    /**
     * Background events of the Claude hooks, not API calls: the token usage of an earlier turn (sent by
     * the agent gateway) and a model switch. Returns the event name, or null for any other traffic.
     * Runs for every message, so headers are read only when the raw tags name an AI agent, as these events' do.
     */
    public static String agentControlEvent(HttpResponseParams params) {
        String tags = params.getTags();
        if (tags == null || !tags.contains(AI_AGENT_TAG)) return null;
        Map<String, List<String>> headers = params.getRequestParams().getHeaders();
        if (CLAUDE_USAGE_EVENT.equals(getHeaderValue(headers, "x-claude-hook"))) return CLAUDE_USAGE_EVENT;
        if (MODEL_SWITCH_EVENT.equals(getHeaderValue(headers, "x-claudecli-hook"))) return MODEL_SWITCH_EVENT;
        return null;
    }

    /** Cursor's reply has no request text, but is worth storing when it names the model. */
    static boolean hasCursorResponseModel(AgentQueryRecord record, HttpResponseParams params,
                                          Map<String, String> tagsMap) {
        if (!record.getIsAtlasTraffic() || !"cursor".equals(tagsMap.get(Constants.AI_AGENT_APP_NAME))
                || !"afterAgentResponse".equals(getHeaderValue(params.getRequestParams().getHeaders(), "x-cursor-hook"))) {
            return false;
        }
        String sessionModel = record.getSessionModel();
        return (sessionModel != null && !sessionModel.trim().isEmpty())
                || NON_BLANK_MODEL.matcher(record.getResponsePayload()).find();
    }

    public List<HttpResponseParams> filterHttpResponseParams(List<HttpResponseParams> httpResponseParamsList, AccountSettings accountSettings) {
        List<HttpResponseParams> filteredResponseParams = new ArrayList<>();
        int originalSize = httpResponseParamsList.size();

        List<String> redundantList = new ArrayList<>();
        if(accountSettings !=null && !accountSettings.getAllowRedundantEndpointsList().isEmpty()){
            redundantList = accountSettings.getAllowRedundantEndpointsList();
        }
        Pattern regexPattern = Utils.createRegexPatternFromList(redundantList);
        Map<String, List<ExecutorNode>> executorNodesMap = ParseAndExecute.createExecutorNodeMap(apiCatalogSync.advancedFilterMap);
        for (HttpResponseParams httpResponseParam: httpResponseParamsList) {

            // WebSocket traffic bypasses HTTP-specific filters (status codes, content-types, etc.)
            // but still goes through collection ID assignment
            boolean isWebSocket = "WEBSOCKET".equals(httpResponseParam.getType());
            
            if (!isWebSocket) {
                if (httpResponseParam.getSource().equals(HttpResponseParams.Source.MIRRORING)) {
                    TrafficMetrics.Key totalRequestsKey = getTrafficMetricsKey(httpResponseParam, TrafficMetrics.Name.TOTAL_REQUESTS_RUNTIME);
                    incTrafficMetrics(totalRequestsKey,1);
                }

                boolean cond = HttpResponseParams.validHttpResponseCode(httpResponseParam.getStatusCode());
                if (httpResponseParam.getSource().equals(HttpResponseParams.Source.POSTMAN) && httpResponseParam.getStatusCode() <= 0) {
                    cond = true;
                }

                if (!cond){
                    // A prompt blocked by guardrails is ingested as 4xx, and that is exactly the
                    // traffic a trace needs to show. Record the trace before dropping the message, so
                    // API discovery keeps ignoring failed responses exactly as it did before.
                    Map<String, String> rejectedTags = parseTagsMap(httpResponseParam.getTags());
                    if (!isImportedTraceTraffic(rejectedTags)) {
                        captureAgentTrace(httpResponseParam, rejectedTags);
                    }

                    if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                        Utils.printUrlDebugLog("Found debug url in filterHttpResponseParams invalid response code "
                                + httpResponseParam.getRequestParams().getURL() + " response code " + httpResponseParam.getStatusCode());
                    }
                    if(Utils.printDebugHostLog(httpResponseParam) != null){
                        Utils.printDebugHostLog(" in filterHttpResponseParams invalid response code "
                                + httpResponseParam.getRequestParams().getURL() + " response code " + httpResponseParam.getStatusCode());
                    }
                    continue;
                }
            }

            String ignoreAktoFlag = getHeaderValue(httpResponseParam.getRequestParams().getHeaders(),Constants.AKTO_IGNORE_FLAG);
            if (ignoreAktoFlag != null){
                if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                    Utils.printUrlDebugLog("Found debug url in filterHttpResponseParams ignoreAktoFlag "
                            + httpResponseParam.getRequestParams().getURL());
                }
                if(Utils.printDebugHostLog(httpResponseParam) != null){
                    Utils.printDebugHostLog(" in filterHttpResponseParams ignoreAktoFlag "
                            + httpResponseParam.getRequestParams().getURL());
                }
                continue;
            }

            if (httpResponseParam.getRequestParams().getURL().toLowerCase().contains("/health") && !TrpcUtils.isTrpcUrl(httpResponseParam.getRequestParams().getURL())) {
                continue;
            }

            Map<String, String> tagsMap = parseTagsMap(httpResponseParam.getTags());
            // Not API traffic: no filters, collection or endpoint. Usage only joins its turn's trace.
            String controlEvent = agentControlEvent(httpResponseParam);
            if (controlEvent != null) {
                if (CLAUDE_USAGE_EVENT.equals(controlEvent)) {
                    captureAgentTrace(httpResponseParam, tagsMap);
                }
                continue;
            }
            boolean importedTraceTraffic = isImportedTraceTraffic(tagsMap);
            if (!importedTraceTraffic) {
                SaasGuardrailForwarder.offer(httpResponseParam);
            }

            // check for garbage points here
            if(!redundantList.isEmpty()){
                if(isRedundantEndpoint(httpResponseParam.getRequestParams().getURL(),regexPattern)){
                    if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                        Utils.printUrlDebugLog("Found debug url in filterHttpResponseParams isRedundantEndpoint "
                                + httpResponseParam.getRequestParams().getURL() + " pattern " + regexPattern.toString());
                    }
                    if(Utils.printDebugHostLog(httpResponseParam) != null){
                        Utils.printDebugHostLog(" in filterHttpResponseParams isRedundantEndpoint "
                                + httpResponseParam.getRequestParams().getURL() + " pattern " + regexPattern.toString());
                    }
                    continue;
                }
                List<String> contentTypeList = (List<String>) httpResponseParam.getRequestParams().getHeaders().getOrDefault("content-type", new ArrayList<>());
                String contentType = null;
                if(!contentTypeList.isEmpty()){
                    contentType = contentTypeList.get(0);
                }
                if(isInvalidContentType(contentType)){
                    if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                        Utils.printUrlDebugLog("Found debug url in filterHttpResponseParams isInvalidContentType "
                                + httpResponseParam.getRequestParams().getURL() + " contentType " + contentType);
                    }
                    if(Utils.printDebugHostLog(httpResponseParam) != null){
                        Utils.printDebugHostLog(" in filterHttpResponseParams isInvalidContentType "
                                + httpResponseParam.getRequestParams().getURL() + " contentType " + contentType);
                    }
                    continue;
                }

                try {
                    List<String> responseContentTypeList = (List<String>) httpResponseParam.getHeaders().getOrDefault("content-type", new ArrayList<>());
                    String allContentTypes = responseContentTypeList.toString();
                    String method = httpResponseParam.getRequestParams().getMethod();
                    String responseBody = httpResponseParam.getPayload();
                    boolean ignore = false;
                    for (String extension : accountSettings.getAllowRedundantEndpointsList()) {
                        if(extension.startsWith(CONTENT_TYPE)){
                            String matchContentType = extension.split(" ")[1];
                            if(isBlankResponseBodyForGET(method, allContentTypes, matchContentType, responseBody)){
                                ignore = true;
                                break;
                            }
                        }
                    }
                    if(ignore){
                        continue;
                    }

                } catch(Exception e){
                    loggerMaker.errorAndAddToDb(e, "Error while ignoring content-type redundant samples " + e.toString());
                }

            }

            if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                Utils.printUrlDebugLog("Found debug url in filterHttpResponseParams starting advanced filters "
                        + httpResponseParam.getRequestParams().getURL());
            }

            if(Utils.printDebugHostLog(httpResponseParam) != null){
                Utils.printDebugHostLog(" in filterHttpResponseParams starting advanced filters "
                        + httpResponseParam.getRequestParams().getURL());
            }

            if (importedTraceTraffic || isAtlasTraffic(tagsMap) || isArgusTraffic(tagsMap)
                    || shouldStoreSnowflakeAgentTrace(tagsMap) || isCopilotTrafficRaw(tagsMap)) {
                if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                    Utils.printUrlDebugLog("Found debug url in filterHttpResponseParams skipping advanced filters for agentic traffic "
                            + httpResponseParam.getRequestParams().getURL());
                }
                if(Utils.printDebugHostLog(httpResponseParam) != null){
                    Utils.printDebugHostLog(" in filterHttpResponseParams skipping advanced filters for agentic traffic "
                            + httpResponseParam.getRequestParams().getURL());
                }
            } else {
                Pair<HttpResponseParams,FILTER_TYPE> temp = applyAdvancedFilters(httpResponseParam, executorNodesMap, apiCatalogSync.advancedFilterMap);
                HttpResponseParams param = temp.getFirst();
                if(param == null || temp.getSecond().equals(FILTER_TYPE.UNCHANGED)){
                    if(param == null && httpResponseParam != null && httpResponseParam.getRequestParams() != null){
                        loggerMaker.infoAndAddToDb("blocked api " + httpResponseParam.getRequestParams().getURL() + " " + httpResponseParam.getRequestParams().getApiCollectionId() + " " + httpResponseParam.getRequestParams().getMethod());
                        if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                            Utils.printUrlDebugLog(
                                    "Found debug url in filterHttpResponseParams advanced filters, skipping "
                                            + httpResponseParam.getRequestParams().getURL() + " filterType "
                                            + temp.getSecond());
                        }
                        if(Utils.printDebugHostLog(httpResponseParam) != null){
                            Utils.printDebugHostLog(" in filterHttpResponseParams advanced filters, skipping "
                                    + httpResponseParam.getRequestParams().getURL() + " filterType "
                                    + temp.getSecond());
                        }
                    }
                    continue;
                }else{
                    httpResponseParam = param;
                    if (Utils.printDebugUrlLog(httpResponseParam.getRequestParams().getURL())) {
                        Utils.printUrlDebugLog("Found debug url in filterHttpResponseParams advanced filters, adding "
                                + httpResponseParam.getRequestParams().getURL() + " filterType " + temp.getSecond());
                    }
                    if(Utils.printDebugHostLog(httpResponseParam) != null){
                        Utils.printDebugHostLog(" in filterHttpResponseParams advanced filters, adding "
                                + httpResponseParam.getRequestParams().getURL() + " filterType " + temp.getSecond());
                    }
                }
            }
            int apiCollectionId = createApiCollectionId(httpResponseParam, tagsMap);
            httpResponseParam.requestParams.setApiCollectionId(apiCollectionId);

            if (importedTraceTraffic) {
                storeImportedTrace(httpResponseParam, apiCollectionId, tagsMap.get(Constants.AI_AGENT_TAG_SOURCE));
            } else {
                captureAgentTrace(httpResponseParam, tagsMap);
            }

            // Parse N8N trace metadata if this is N8N traffic
            if (isN8nTraffic(tagsMap)) {
                parseN8nTrace(httpResponseParam);
            }

            // Parse Bedrock Agent trace metadata if this is Bedrock Agent traffic
            if (isBedrockAgentTraffic(tagsMap)) {
                parseBedrockAgentTrace(httpResponseParam, tagsMap);
                stripAwsMetadataFromSample(httpResponseParam);
            }

            // Alibaba Cloud connector: alibabaMetadata → trace, spans, service graph
            if (isAlibabaCloudTraffic(tagsMap)) {
                parseAlibabaCloudTrace(httpResponseParam);
                stripMetadataFromSample(httpResponseParam, AlibabaCloudTraceParser.METADATA_KEY);
            }

            // Microsoft Foundry connector: foundryMetadata → trace, spans, service graph
            if (isFoundryTraffic(tagsMap) && !tagsMap.containsKey(Constants.AI_AGENT_TAG_MESSAGE_KIND)) {
                parseFoundryTrace(httpResponseParam);
                stripMetadataFromSample(httpResponseParam, FoundryTraceParser.METADATA_KEY);
            }

            // Google Cloud Vertex AI connector: vertexMetadata → trace, spans, service graph
            if (isGcpVertexTraffic(tagsMap) && !tagsMap.containsKey(Constants.AI_AGENT_TAG_MESSAGE_KIND)) {
                parseVertexTrace(httpResponseParam);
                stripMetadataFromSample(httpResponseParam, VertexTraceParser.METADATA_KEY);
            }

            // Build service graph edges for Arcade traffic
            if (isArcadeTraffic(tagsMap)) {
                parseArcadeServiceGraph(httpResponseParam);
            }

            if (isSnowflakeTraffic(tagsMap)) {
                storeSnowflakeAgentTrace(httpResponseParam);
            }

            if (isCopilotInventory(tagsMap)) {
                parseCopilotInventory(httpResponseParam);
                continue; // graph edges only — not a real endpoint, and fanned out to N collections per agent, so must not reach apiCatalogSync.
            } else if (isCopilotTrafficRaw(tagsMap)) {
                parseCopilotTrace(httpResponseParam);
                embedTracesInResponsePayload(httpResponseParam, httpResponseParam.getTraces());
            }

            //TODO("Parse JSON in one place for all the parser methods like Rest/GraphQL/JsonRpc")
            // a tRPC call is split into one REST call per procedure; everything else carries on to the other parsers
            List<HttpResponseParams> responseParamsList = TrpcUtils.parseTrpcResponseParam(httpResponseParam);
            boolean isTrpc = !responseParamsList.isEmpty();
            if (!isTrpc) {
                responseParamsList = GraphQLUtils.getUtils().parseGraphqlResponseParam(httpResponseParam);
            }
            if (responseParamsList.isEmpty()) {
                // Check for REST method payload structure (only for account 1758525547)
                if (Context.getActualAccountId() == 1758525547 || Context.getActualAccountId() == 1667235738) {
                    List<HttpResponseParams> restMethodResponseParams = RestMethodUtils.getUtils().parseRestMethodResponseParam(httpResponseParam);
                    if (!restMethodResponseParams.isEmpty()) {
                        filteredResponseParams.addAll(restMethodResponseParams);
                        loggerMaker.infoAndAddToDb("Adding " + restMethodResponseParams.size() + " new REST method endpoints in inventory");
                    } else {
                        HttpResponseParams jsonRpcResponse = JsonRpcUtils.parseJsonRpcResponse(httpResponseParam);
                        List<HttpResponseParams> mcpResponseParamsList = McpRequestResponseUtils.parseMcpResponseParams(jsonRpcResponse);
                        filteredResponseParams.addAll(mcpResponseParamsList);
                    }
                } else {
                    HttpResponseParams jsonRpcResponse = JsonRpcUtils.parseJsonRpcResponse(httpResponseParam);
                    List<HttpResponseParams> mcpResponseParamsList = McpRequestResponseUtils.parseMcpResponseParams(jsonRpcResponse);
                    filteredResponseParams.addAll(mcpResponseParamsList);
                }
            } else {
                filteredResponseParams.addAll(responseParamsList);
                loggerMaker.infoAndAddToDb("Adding " + responseParamsList.size() + " new " + (isTrpc ? "trpc" : "graphql") + " endpoints in inventory");
            }

            if (httpResponseParam.getSource().equals(HttpResponseParams.Source.MIRRORING)) {
                TrafficMetrics.Key processedRequestsKey = getTrafficMetricsKey(httpResponseParam, TrafficMetrics.Name.FILTERED_REQUESTS_RUNTIME);
                incTrafficMetrics(processedRequestsKey,1);
            }

        }
        int filteredSize = filteredResponseParams.size();
        loggerMaker.debugInfoAddToDb("Filtered " + (originalSize - filteredSize) + " responses");
        return filteredResponseParams;
    }

    private Map<Integer, URLAggregator> aggregatorMap = new HashMap<>();

    public void setAggregatorMap(Map<Integer, URLAggregator> aggregatorMap){
        this.aggregatorMap=aggregatorMap;
    }

    public Map<Integer, URLAggregator> getAggregatorMap(){
        return this.aggregatorMap;
    }

    public static boolean aggregate(List<HttpResponseParams> responses, Map<Integer, URLAggregator> aggregatorMap) {
        int count = 0;
        boolean ret = false;
        Set<String> urlSet= new HashSet<>();
        for (HttpResponseParams responseParams: responses) {
            if (responseParams.getSource() == HttpResponseParams.Source.HAR || responseParams.getSource() == HttpResponseParams.Source.PCAP) {
                ret = true;
            }

            HttpRequestParams requestParams = responseParams.requestParams;
            if (requestParams != null) {
                String path = requestParams.getMethod() + " " + requestParams.url;
                if (urlSet.size() < 50) {
                    urlSet.add(path);
                }
            }

            try {
                int collId = responseParams.getRequestParams().getApiCollectionId();
                URLAggregator aggregator = aggregatorMap.get(collId);
                if (aggregator == null) {
                    aggregator = new URLAggregator();
                    aggregatorMap.put(collId, aggregator);
                }

                aggregator.addURL(responseParams);
                count++;
            } catch (Exception  e) {
            }
        }

        loggerMaker.debugInfoAddToDb("URLs: " + urlSet.toString());
        loggerMaker.infoAndAddToDb("added " + count + " urls");
        return ret;
    }

    public int getLastSyncTime() {
        return this.last_synced;
    }

    public int getSyncCount() {
        return this.sync_count;
    }

    public Map<String, Integer> getHostNameToIdMap() {
        return hostNameToIdMap;
    }

    public void setHostNameToIdMap(Map<String, Integer> hostNameToIdMap) {
        this.hostNameToIdMap = hostNameToIdMap;
    }

    public void setTrafficMetricsMap(Map<TrafficMetrics.Key, TrafficMetrics> trafficMetricsMap) {
        this.trafficMetricsMap = trafficMetricsMap;
    }

    private Map<String, String> getDeviceUserMap() {
        if (Context.now() - deviceUserMapLastFetchTs > DEVICE_USER_MAP_REFRESH_INTERVAL) {
            deviceUserMapCache = dataActor.fetchDeviceUserMap();
            deviceUserMapLastFetchTs = Context.now();
        }
        return deviceUserMapCache;
    }

    /**
     * deviceId -> that device's Claude Desktop identity. Refreshed every 60s rather than every 10
     * minutes like the device->user map: the org a device reports follows whichever org the user
     * last worked in, so a stale entry attributes traffic to the wrong org.
     */
    private Map<String, Map<String, ClaudeDesktopInfo>> getDeviceClaudeDesktopInfoMap() {
        if (Context.now() - deviceClaudeDesktopInfoMapLastFetchTs > DEVICE_CLAUDE_DESKTOP_INFO_MAP_REFRESH_INTERVAL) {
            deviceClaudeDesktopInfoMapCache = dataActor.fetchDeviceClaudeDesktopInfoMap();
            deviceClaudeDesktopInfoMapLastFetchTs = Context.now();
        }
        return deviceClaudeDesktopInfoMapCache;
    }

    private boolean hasAtlasOrArgusTag(ApiCollection collection) {
        List<CollectionTags> existingTags = collection.getTagsList();
        if (existingTags == null) {
            return false;
        }
        for (CollectionTags tag : existingTags) {
            if (Constants.AKTO_MCP_SERVER_TAG.equals(tag.getKeyName())
                    || Constants.AKTO_GEN_AI_TAG.equals(tag.getKeyName())) {
                return true;
            }
            if (Constants.AI_AGENT_TAG_SOURCE.equals(tag.getKeyName())
                    && Constants.AI_AGENT_SOURCE_ENDPOINT.equals(tag.getValue())) {
                return true;
            }
        }
        return false;
    }

    private boolean isAgenticTaggingAllowed(HttpResponseParams responseParams) {
        Map<String, String> tagsMap = parseTagsMap(responseParams.getTags());
        String source = tagsMap == null ? null : tagsMap.get(Constants.AI_AGENT_TAG_SOURCE);
        if (Constants.AI_AGENT_SOURCE_ENDPOINT.equals(source)) {
            return true;
        }

        return UsageMetricUtils.isFeatureAccessGranted(Context.getActualAccountId(), "SECURITY_TYPE_AGENTIC");
    }

    private Optional<CollectionTags> getMcpServerTag(HttpResponseParams responseParams) {
        if (!McpRequestResponseUtils.isMcpRequest(responseParams).getFirst()) {
            return Optional.empty();
        }
        // A Foundry agent's collection also holds its MCP tools' endpoints; the agent is not itself an MCP server.
        if (isFoundryTraffic(parseTagsMap(responseParams.getTags()))) {
            return Optional.empty();
        }
        // Likewise a Vertex AI agent's collection holds its MCP tools' endpoints without being an MCP server.
        if (isVertexAgentOrModelCollection(parseTagsMap(responseParams.getTags()))) {
            return Optional.empty();
        }
        if (!isAgenticTaggingAllowed(responseParams)) {
            loggerMaker.infoAndAddToDb("Agentic tagging not allowed for request: " + responseParams.getRequestParams().getURL());
            return Optional.empty();
        }
        return Optional.of(new CollectionTags(Context.now(), Constants.AKTO_MCP_SERVER_TAG, "MCP Server", TagSource.KUBERNETES));
    }

    private Optional<CollectionTags> getRagTag(HttpResponseParams responseParams) {
        if (!RagDetector.isRagRequest(responseParams)) {
            return Optional.empty();
        }
        if (!isAgenticTaggingAllowed(responseParams)) {
            loggerMaker.infoAndAddToDb("Agentic tagging not allowed for request: " + responseParams.getRequestParams().getURL());
            return Optional.empty();
        }
        return Optional.of(new CollectionTags(Context.now(), Constants.AKTO_RAG_DATABASE_TAG, "RAG Database", TagSource.KUBERNETES));
    }

    private Optional<CollectionTags> getGenAiTag(HttpResponseParams responseParams) {
        Pair<Boolean, String> llmCollectionTag = GenAiCollectionUtils.checkAndTagLLMCollection(responseParams);
        if (!llmCollectionTag.getFirst()) {
            return Optional.empty();
        }
        if (!isAgenticTaggingAllowed(responseParams)) {
            loggerMaker.infoAndAddToDb("Agentic tagging not allowed for request: " + responseParams.getRequestParams().getURL());
            return Optional.empty();
        }
        return Optional.of(new CollectionTags(Context.now(), Constants.AKTO_GEN_AI_TAG, llmCollectionTag.getSecond(), TagSource.KUBERNETES));
    }

    /**
     * True when the host being called already carries gen-ai / mcp-server / rag-database on its own
     * collection. Purely a lookup of what Akto has already decided about the callee - it never
     * classifies anything, so it cannot move a collection between quota buckets.
     *
     * Mixed hosts get split into "<host>-agentic", so check that variant too: the agentic tag can
     * live on either document depending on which one the detection landed on.
     */
    private boolean calleeIsKnownAgentic(String calleeHost) {
        if (calleeHost == null || calleeHost.isEmpty()) {
            return false;
        }
        return hasAgenticTag(calleeHost) || hasAgenticTag(calleeHost + AGENTIC_COLLECTION_PREFIX);
    }

    private boolean hasAgenticTag(String hostName) {
        // hostNameToIdMap is one id per host, but hostName is NOT unique across collections - a
        // service-tag collection also carries the host it was seen on. On real data three
        // collections shared one hostname and the map resolved to a service-tag one with no
        // agentic tag, hiding the rag-database tag that sat on the host collection. The host
        // collection is keyed by hostName.hashCode() (see createCollectionBasedOnHostName), so look
        // that up first and keep the map only as a fallback.
        if (isAgentic(apiCollectionsMap.get(hostName.hashCode()))) {
            return true;
        }
        Integer mapped = hostNameToIdMap.get(hostName);
        return mapped != null && isAgentic(apiCollectionsMap.get(mapped));
    }

    private boolean isAgentic(ApiCollection collection) {
        return collection != null
                && (collection.isGenAICollection()
                        || collection.isMcpCollection()
                        || collection.isRagDatabaseCollection());
    }

    /**
     * Tags the CALLER's collection when its service is seen calling an AI agent / LLM endpoint.
     *
     * Only outbound traffic carries the caller's identity: the daemonset resolves the labels of
     * the pod that made the call. The callee is identified by its Host header and tagged by the
     * normal gen-ai / mcp-server / rag flow; this only annotates the other side of the call.
     */
    private void markAiAgentCaller(HttpResponseParams httpResponseParams, Map<String, String> tagsMap,
            String direction, String calleeHost) {
        // Every early return below logs, so a missing tag can be traced to one branch. The
        // silent version of this method made a live failure impossible to diagnose.
        if (!AI_AGENT_CALLER_TAGGING_ACCOUNTS.contains(Context.getActualAccountId())) {
            loggerMaker.infoAndAddToDb("ai-agent-caller: account not enabled, skipping");
            return;
        }
        // Inbound labels describe the callee, so there is no caller to attribute.
        if (!DIRECTION_OUTBOUND.equals(direction)) {
            loggerMaker.infoAndAddToDb("ai-agent-caller: not outbound (direction=" + direction
                    + "), no caller to attribute");
            return;
        }
        String callerService = tagsMap == null ? null : tagsMap.get(SERVICE_TAG_KEY);
        if (callerService == null || callerService.isEmpty()) {
            loggerMaker.infoAndAddToDb("ai-agent-caller: outbound request carries no " + SERVICE_TAG_KEY
                    + " tag, cannot identify caller. callee=" + calleeHost);
            return;
        }

        int callerCollectionId = ApiCollection.generateServiceTagCollectionId(callerService);
        ApiCollection callerCollection = apiCollectionsMap.get(callerCollectionId);
        if (callerCollection == null) {
            // The caller has no collection of its own: createApiCollectionIdByServiceTag only runs
            // on inbound traffic, so a service that merely CALLS things never gets one. Dropping
            // the signal here loses the only record that this service uses AI, so create a stub
            // instead - createCollectionForServiceTag below upserts it. Reached at most once per
            // caller (alreadyTagged and the sync window guard the rest), and only when the callee
            // is a confirmed AI asset, so this cannot materialise a collection per unlabelled peer.
            loggerMaker.infoAndAddToDb("ai-agent-caller: no collection " + callerCollectionId
                    + " for caller service " + callerService + ", creating stub. callee=" + calleeHost);
            // hostName is what puts a collection on the HOSTNAME tab (CollectionAttrsSync derives
            // the tab from it); with null it lands under CUSTOM and is easy to miss. We never see
            // the caller's own host - the request's Host header is the CALLEE's - so use the service
            // name. That also keeps the id consistent, since generateServiceTagCollectionId is the
            // same hashCode a host collection would be keyed by. The displayed name is unaffected:
            // for a collection with a serviceTag the table shows the name, not "<host> - <name>".
            callerCollection = new ApiCollection(callerCollectionId, callerService, Context.now(),
                    new HashSet<>(), callerService, 0, false, true);
            callerCollection.setServiceTag(callerService);
            callerCollection.setTagsList(new ArrayList<>());
            // setOnInsert writes whatever it is handed, so hand it an empty list rather than null.
            callerCollection.setHostNames(new ArrayList<>(Collections.singletonList(callerService)));
        }

        List<CollectionTags> existingTags = callerCollection.getTagsList();
        boolean alreadyTagged = existingTags != null && existingTags.stream()
                .anyMatch(t -> Constants.AKTO_AI_AGENT_CALLER_TAG.equals(t.getKeyName()));
        if (alreadyTagged) {
            loggerMaker.infoAndAddToDb("ai-agent-caller: collection " + callerCollectionId + " ("
                    + callerService + ") already tagged, skipping");
            return;
        }

        int lastSyncTime = this.aiAgentCallerTagSyncTimestampMap.getOrDefault(callerCollectionId, 0);
        if (Context.now() - lastSyncTime < this.sync_threshold_time) {
            loggerMaker.infoAndAddToDb("ai-agent-caller: collection " + callerCollectionId + " ("
                    + callerService + ") written " + (Context.now() - lastSyncTime)
                    + "s ago, inside the " + this.sync_threshold_time + "s window, skipping");
            return;
        }
        this.aiAgentCallerTagSyncTimestampMap.put(callerCollectionId, Context.now());

        // createCollectionForServiceTag SETS the whole tags array, so the list we send must
        // already contain every tag the collection has - anything missing is destroyed. The
        // in-memory copy is only refreshed on the catalog-sync cycle, so re-read the collection
        // first and merge onto that. This runs once per caller (guarded by alreadyTagged and the
        // sync window above), not per request.
        List<CollectionTags> mergedTags = existingTags == null
                ? new ArrayList<>()
                : new ArrayList<>(existingTags);
        mergedTags.add(new CollectionTags(Context.now(), Constants.AKTO_AI_AGENT_CALLER_TAG,
                calleeHost, TagSource.KUBERNETES));

        callerCollection.setTagsList(mergedTags);
        apiCollectionsMap.put(callerCollectionId, callerCollection);

        // serviceTag can be null when the collection was created by the host path first (its id
        // is hashCode(hostName), which equals hashCode(serviceTag) when they are the same string,
        // and createCollectionForServiceTag only setOnInsert's SERVICE_TAG). Fall back to the
        // caller service name so the upsert stays coherent.
        String serviceTagForWrite = callerCollection.getServiceTag() != null
                ? callerCollection.getServiceTag()
                : callerService;

        loggerMaker.infoAndAddToDb("ai-agent-caller: writing tag to collection " + callerCollectionId
                + " (" + callerService + ") callee=" + calleeHost + " serviceTag=" + serviceTagForWrite
                + " hostName=" + callerCollection.getHostName()
                + " tagCount=" + mergedTags.size() + " tags=" + mergedTags);

        dataActor.createCollectionForServiceTag(callerCollectionId, serviceTagForWrite,
                callerCollection.getHostNames(), mergedTags, callerCollection.getHostName(),
                callerCollection.getAccessType(), false);

        loggerMaker.infoAndAddToDb("Tagged caller collection " + callerCollectionId + " ("
                + callerService + ") as calling AI agent host: " + calleeHost);
    }

    private SyncLimit fetchSyncLimit(Organization organization, MetricTypes metricType) {
        FeatureAccess featureAccess = UsageMetricUtils.getFeatureAccess(organization, metricType);
        if (featureAccess.equals(FeatureAccess.noAccess)) {
            featureAccess.setUsageLimit(0);
        }
        return featureAccess.fetchSyncLimit();
    }
}
