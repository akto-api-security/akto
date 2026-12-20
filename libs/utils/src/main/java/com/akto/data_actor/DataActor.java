package com.akto.data_actor;

import com.akto.dto.claude_identity.ClaudeDesktopInfo;
import com.akto.dto.*;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.akto.dto.billing.Organization;
import com.akto.dto.billing.Tokens;
import com.akto.dto.dependency_flow.Node;
import com.akto.dto.filter.MergedUrls;
import com.akto.dto.notifications.CustomWebhook;
import com.akto.dto.jobs.JobExecutorType;
import com.akto.dto.jobs.JobParams;
import com.akto.dto.metrics.MetricData;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.notifications.SlackWebhook;
import com.akto.dto.runtime_filters.RuntimeFilter;
import com.akto.dto.settings.DataControlSettings;
import com.akto.dto.test_editor.TestingRunPlayground;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.test_run_findings.TestingIssuesId;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.testing.AgentConversationResult;
import com.akto.dto.testing.AccessMatrixTaskInfo;
import com.akto.dto.testing.AccessMatrixUrlToRole;
import com.akto.dto.testing.EndpointLogicalGroup;
import com.akto.dto.testing.LoginFlowStepsData;
import com.akto.dto.testing.OtpTestData;
import com.akto.dto.testing.TestRoles;
import com.akto.dto.testing.TestingRun;
import com.akto.dto.testing.TestingRunConfig;
import com.akto.dto.testing.TestingRunResult;
import com.akto.dto.testing.TestingRunResultSummary;
import com.akto.dto.testing.WorkflowTest;
import com.akto.dto.testing.WorkflowTestResult;
import com.akto.dto.testing.config.TestScript;
import com.akto.dto.testing.sources.TestSourceConfig;
import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.traffic.SampleData;
import com.akto.dto.traffic.SensitiveDataCount;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.dto.type.URLMethods;
import com.akto.dto.usage.MetricTypes;
import com.akto.log.LoggerMaker.LogDb;
import com.mongodb.BasicDBObject;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bson.conversions.Bson;
import org.bson.types.ObjectId;
import org.json.JSONObject;

public abstract class DataActor {

    public abstract AccountSettings fetchAccountSettings();

    public abstract Config.DatadogForwarderConfig fetchDatadogForwarderConfig();

    public abstract long fetchEstimatedDocCount();

    public abstract void updateCidrList(List<String> cidrList);

    public abstract void updateApiCollectionNameForVxlan(int vxlanId, String name);

    public abstract APIConfig fetchApiConfig(String configName);

    public abstract void bulkWriteSingleTypeInfo(List<Object> writesForApiInfo);

    public abstract void bulkWriteSensitiveParamInfo(List<Object> writesForSensitiveParamInfo);

    public abstract void bulkWriteSampleData(List<Object> writesForSampleData);

    public abstract void bulkWriteSensitiveSampleData(List<Object> writesForSensitiveSampleData);

    public abstract void bulkWriteTrafficInfo(List<Object> writesForTrafficInfo);

    public abstract void bulkWriteTrafficMetrics(List<Object> writesForTrafficInfo);

    public abstract List<SingleTypeInfo> fetchStiOfCollections(int batchCount, int lastStiFetchTs);

    public abstract List<SingleTypeInfo> fetchAllStis();

    public abstract List<SensitiveParamInfo> getUnsavedSensitiveParamInfos();

    public abstract List<CustomDataType> fetchCustomDataTypes();

    public abstract List<AktoDataType> fetchAktoDataTypes();

    public abstract List<CustomAuthType> fetchCustomAuthTypes();

    public abstract List<ApiInfo> fetchApiInfos();

    public abstract List<ApiInfo> fetchNonTrafficApiInfos();

    public abstract void bulkWriteApiInfo(List<ApiInfo> apiInfoList);

    public abstract void fastDiscoveryBulkWriteSingleTypeInfo(List<Object> writesForSti);

    public abstract void fastDiscoveryBulkWriteApiInfo(List<ApiInfo> apiInfoList);

    public abstract List<ApiInfo.ApiInfoKey> fetchApiIds();

    public abstract List<RuntimeFilter> fetchRuntimeFilters();

    public abstract void updateRuntimeVersion(String fieldName, String version);

    public abstract Account fetchActiveAccount();

    public abstract void updateKafkaIp(String currentInstanceIp);

    public abstract List<ApiInfo.ApiInfoKey> fetchEndpointsInCollection();

    public abstract List<ApiCollection> fetchApiCollections();
    public abstract List<ApiCollection> fetchAllApiCollections();
    public abstract List<ApiCollection> fetchApiCollectionsByIds(List<Integer> apiCollectionIds, LogDb logDb);
    public abstract List<ApiCollection> fetchAllCollections();

    public abstract void createCollectionSimple(int vxlanId);

    public abstract void createCollectionForHost(String host, int colId);

    public abstract AccountSettings fetchAccountSettingsForAccount(int accountId);

    public abstract void insertRuntimeLog(Log log);

    public abstract void insertAnalyserLog(Log log);

    public abstract void modifyHybridSaasSetting(boolean isHybridSaas);

    public abstract Setup fetchSetup();

    public abstract Organization fetchOrganization(int accountId);

    public abstract TestingRunResultSummary createTRRSummaryIfAbsent(String testingRunHexId, int start);

    public abstract void ingestMetricData(List<MetricData> metricData);
    public abstract TestingRun findPendingTestingRun(int delta, String miniTestingName);

    public abstract TestingRunResultSummary findPendingTestingRunResultSummary(int now, int delta, String miniTestingName);

    public static final String VERDICT_FRESH_RUN = "FRESH_RUN";
    public static final String VERDICT_CICD = "CICD";
    public static final String VERDICT_RERUN_SPECIFIC_TESTCASES = "RERUN_SPECIFIC_TESTCASES";
    public static final String VERDICT_RECLAIMED_ABANDONED = "RECLAIMED_ABANDONED";
    public static final String VERDICT_NO_WORK_FOUND = "NO_WORK_FOUND";

    public static class ClaimResult {
        public final String verdict;
        public final TestingRunResultSummary trrs;
        public final TestingRun testingRun;
        public ClaimResult(String verdict, TestingRunResultSummary trrs, TestingRun testingRun) {
            this.verdict = verdict;
            this.trrs = trrs;
            this.testingRun = testingRun;
        }
    }

    public abstract ClaimResult claimNextTestWork(String miniTestingName, String leaseToken, int leaseSeconds);

    public abstract TestingRun findTestingRun(String testingRunId);

    public abstract void updateTestRunResultSummaryNoUpsert(String testingRunResultSummaryId);

    public abstract void updateTestingRun(String testingRunId);

    public abstract void markTestingRunFailed(String testingRunId);

    public abstract void updateTestRunResultSummary(String summaryId);
    public abstract void deleteTestRunResultSummary(String summaryId);
    public abstract void deleteTestingRunResults(String testingRunResultId);
    public abstract void updateStartTsTestRunResultSummary(String summaryId);

    public abstract List<TestingRunResult> fetchLatestTestingRunResult(String testingRunResultSummaryId);
    public abstract List<TestingRunResult> fetchRerunTestingRunResult(String testingRunResultSummaryId);

    public abstract TestingRunResultSummary markTestRunResultSummaryFailed(String testingRunResultSummaryId);

    public abstract void insertTestingRunResultSummary(TestingRunResultSummary trrs);


    public abstract int incrementAndGetTestRateLimitUsage(int limit, String dashboardContext);

    public abstract void bulkWriteTestingRunIssues(List<Object> writesForTestingRunIssues);

    public abstract void bulkWriteOverageInfo(List<Object> writesForOverageInfo);

    public abstract boolean overageApisExists(int apiCollectionId, String urlType, URLMethods.Method method, String url);

    public abstract TestSourceConfig findTestSourceConfig(String subType);

    public abstract void updateTestingRunAndMarkCompleted(String testingRunId, int scheduleTs);

    public abstract List<CustomWebhook> fetchTeamsWebhooksForTestResults();

    public abstract void recordWebhookSendResult(int webhookId, String userEmail, int timestamp, String message, List<String> errors);

    public abstract Map<ObjectId, TestingRunResultSummary> fetchTestingRunResultSummaryMap(String testingRunId);

    public abstract TestingRunConfig findTestingRunConfig(int testIdConfig);

    public abstract List<TestingRunIssues> fetchOpenIssues(String summaryId);

    public abstract TestingRunResult fetchTestingRunResults(Bson filterForRunResult);

    public abstract ApiCollection fetchApiCollectionMeta(int apiCollectionId);

    public abstract TestingRunResultSummary fetchTestingRunResultSummary(String testingRunResultSummaryId);
    public abstract TestingRunResultSummary fetchRerunTestingRunResultSummary(String originalTestingRunResultSummaryId);

    public abstract List<ApiCollection> fetchAllApiCollectionsMeta(boolean includeTagsList);

    public abstract WorkflowTest fetchWorkflowTest(int workFlowTestId);

    public abstract void insertWorkflowTestResult(WorkflowTestResult workflowTestResult);

    public abstract void updateIssueCountInTestSummary(String summaryId, Map<String, Integer> totalCountIssues);

    public abstract void updateTestInitiatedCountInTestSummary(String summaryId, int testInitiatedCount);

    public abstract List<YamlTemplate> fetchYamlTemplates(boolean fetchOnlyActive, int skip);

    public abstract List<YamlTemplate> fetchYamlTemplatesWithIds(List<String> ids, boolean fetchOnlyActive);

    public abstract void updateTestResultsCountInTestSummary(String summaryId, int testResultsCount);

    public abstract void updateLastTestedField(int apiCollectionId, String url, String method);

    public abstract void bulkUpdateLastTestedField(Map<ApiInfo.ApiInfoKey, Integer> testedApisMap);

    public abstract void insertTestingRunResults(TestingRunResult testingRunResults);

    public abstract void bulkRecordTestingRunResults(List<TestingRunResult> testingRunResults, List<String> rerunDeleteIds, boolean doNotMarkIssuesAsFixed);

    public abstract void updateTotalApiCountInTestSummary(String summaryId, int totalApiCount);

    public abstract TestingRunResultSummary updateMetadataInSummary(String summaryId, Map<String, String> metadata);

    public abstract void insertActivity(int count);

    public abstract TestingRunResultSummary updateIssueCountInSummary(String summaryId, Map<String, Integer> totalCountIssues);

    public abstract TestingRunResultSummary updateIssueCountInSummary(String summaryId, Map<String, Integer> totalCountIssues, String operator);

    public abstract TestingRunResultSummary updateIssueCountAndStateInSummary(String summaryId, Map<String, Integer> totalCountIssues, String state);

    public abstract List<TestingRunResult> fetchLatestTestingRunResultBySummaryId(String summaryId, int limit, int skip);

    public abstract List<TestRoles> fetchTestRoles();
    public abstract boolean updateCopilotRefreshToken(String roleId, String newRefreshToken);

    public abstract List<SampleData> fetchSampleData(Set<Integer> apiCollectionIds, int skip);

    public abstract TestRoles fetchTestRole(String key);

    public abstract TestRoles fetchTestRolesforId(String roleId);

    public abstract Tokens fetchToken(String organizationId, int accountId);

    public abstract List<ApiCollection> findApiCollections(List<String> apiCollectionNames);

    public abstract boolean apiInfoExists(List<Integer> apiCollectionIds, List<String> urls);

    public abstract ApiCollection findApiCollectionByName(String apiCollectionName);

    public abstract void insertApiCollection(int apiCollectionId, String apiCollectionName);

    public abstract void createCollectionForServiceTag(int id, String serviceTagValue, List<String> hostNames, List<CollectionTags> tags, String hostName, String accessType, boolean isLatestRagDetection);

    public abstract void addHostNameToServiceTagCollection(int collectionId, String hostName);

    public abstract List<TestingRunIssues> fetchIssuesByIds(Set<TestingIssuesId> issuesIds);

    public abstract List<Integer> fetchDeactivatedCollections();

    public abstract void updateUsage(MetricTypes metricType, int deltaUsage);

    public abstract List<SingleTypeInfo> findStiByParam(int apiCollectionId, String param);

    public abstract SingleTypeInfo findSti(int apiCollectionId, String url, URLMethods.Method method);

    public abstract AccessMatrixUrlToRole fetchAccessMatrixUrlToRole(ApiInfo.ApiInfoKey apiInfoKey);

    public abstract ApiInfo fetchApiInfo(ApiInfo.ApiInfoKey apiInfoKey);

    public abstract SampleData fetchSampleDataById(int apiCollectionId, String url, URLMethods.Method method);

    public abstract SingleTypeInfo findStiWithUrlParamFilters(int apiCollectionId, String url, String method, int responseCode, boolean isHeader, String param, boolean isUrlParam);

    public abstract List<TestRoles> fetchTestRolesForRoleName(String roleFromTask);

    public abstract List<AccessMatrixTaskInfo> fetchPendingAccessMatrixInfo(int ts);

    public abstract void updateAccessMatrixInfo(String taskId, int frequencyInSeconds);

    public abstract EndpointLogicalGroup fetchEndpointLogicalGroup(String logicalGroupName);

    public abstract void updateAccessMatrixUrlToRoles(ApiInfo.ApiInfoKey apiInfoKey, List<String> ret);

    public abstract List<SingleTypeInfo> fetchMatchParamSti(int apiCollectionId, String param);

    public abstract SampleData fetchSampleDataByIdMethod(int apiCollectionId, String url, String method);

    public abstract void modifyHybridTestingSetting(boolean hybridTestingEnabled);

    public abstract void insertTestingLog(Log log);

    public abstract void insertAgenticTestingLog(Log log);

    public abstract EndpointLogicalGroup fetchEndpointLogicalGroupById(String endpointLogicalGroupId);

    public abstract DataControlSettings fetchDataControlSettings(String prevResult, String prevCommand);

    public abstract void bulkWriteDependencyNodes(List<DependencyNode> dependencyNodeList);

    /**
     * Adds hourly per-collection counts of sensitive data events, at most once per idempotency key.
     * Returns false if the write failed.
     */
    public abstract boolean bulkIncSensitiveDataCounts(String idempotencyKey, List<SensitiveDataCount> increments);
    public abstract List<ApiInfo.ApiInfoKey> fetchLatestEndpointsForTesting(int startTimestamp, int endTimestamp, int apiCollectionId);

    public abstract List<YamlTemplate> fetchActiveAdvancedFilters();

    public abstract List<TestingRunResultSummary> fetchStatusOfTests();

    public abstract Set<MergedUrls> fetchMergedUrls();

    public abstract void createCollectionSimpleForVpc(int vxlanId, String vpcId, List<CollectionTags> tags, String accessType, boolean isLatestRagDetection);

    public abstract void createCollectionForHostAndVpc(String host, int colId, String vpcId, List<CollectionTags> tags, String accessType, boolean isLatestRagDetection);

    public abstract List<BasicDBObject> fetchEndpointsInCollectionUsingHost(int apiCollectionId, int skip, int deltaPeriodValue);

    public abstract OtpTestData fetchOtpTestData(String uuid, int curTime);

    public abstract RecordedLoginFlowInput fetchRecordedLoginFlowInput();

    public abstract LoginFlowStepsData fetchLoginFlowStepsData(int userId);

    public abstract void updateLoginFlowStepsData(int userId, Map<String, Object> valuesMap);

    public abstract void persistRecordedLoginFlowScreenshots(String roleName, int userId, List<String> screenshotsBase64);

    public abstract Node fetchDependencyFlowNodesByApiInfoKey(int apiCollectionId, String url, String method);

    public abstract List<SampleData> fetchSampleDataForEndpoints(List<ApiInfo.ApiInfoKey> endpoints);

    public abstract List<Node> fetchNodesForCollectionIds(List<Integer> apiCollectionsIds, boolean removeZeroLevel, int skip);

    public abstract long countTestingRunResultSummaries(String testingRunHexId, int sinceTimestamp, TestingRun.State state);

    /** The default-test-{type} script, or null if there is none. Throws if the script could not be read. */
    public abstract TestScript fetchTestScript(TestScript.Type type);

    /** The library script with this id, or null if there is none. Throws if the script could not be read. */
    public abstract TestScript fetchTestScriptById(String id);

    public abstract List<DependencyNode> findDependencyNodes(int apiCollectionId, String url, String method, String reqMethod);

    public abstract List<String> findTestSubCategoriesByTestSuiteId(List<String> testSuiteId);

    public abstract TestingRunResultSummary findLatestTestingRunResultSummary(String testingRunId);
    public abstract ModuleInfo updateModuleInfo(ModuleInfo moduleInfo);
    public abstract void bulkUpdateModuleInfo(List<ModuleInfo> moduleInfoList);

    public abstract TestingRunPlayground getCurrentTestingRunDetailsFromEditor(int timestamp);

    public abstract void updateTestingRunPlayground(TestingRunPlayground testingRunPlayground);

    public abstract void scheduleAutoCreateTicketsJob(int accountId, JobParams params, JobExecutorType jobExecutorType);

    public abstract String getLLMPromptResponse(JSONObject promptPayload);

    public abstract String getLLMResponseV2(JSONObject promptPayload);

    public abstract List<SlackWebhook> fetchSlackWebhooks();

    public abstract void insertMCPAuditDataLog(McpAuditInfo auditInfo);

    public abstract List<McpReconRequest> fetchPendingMcpReconRequests();

    public abstract void updateMcpReconRequestStatus(String requestId, String status, int serversFound);
    
    public abstract void storeMcpReconResultsBatch(List<McpReconResult> serverDataList);

    /**
     * @return the stored Mongo doc ids, in the same order as conversationResults.
     */
    public abstract List<String> storeConversationResults(List<AgentConversationResult> conversationResults);

    public abstract void updateAgentConversationToolsMetadata(String docId, Map<String, Object> toolsMetadata);

    public abstract void bulkWriteAgentTrafficLogs(List<Object> trafficLogs);
    public abstract YamlTemplate fetchCommonWordList();

    public abstract List<ModuleInfo> fetchAndUpdateModuleForReboot(ModuleInfo.ModuleType moduleType, String miniRuntimeName);
    
    public abstract void storeTrace(Trace trace);

    public abstract void storeSpans(List<Span> spans);

    public abstract void upsertNewRelicTrace(Trace trace, List<Span> spans) throws Exception;

    public abstract boolean updateServiceGraphEdges(int apiCollectionId, Map<String, ApiCollection.ServiceGraphEdgeInfo> serviceGraphEdges);

    public abstract void storeTestingRunWebhook(TestingRunWebhook testingRunWebhook);

    public abstract void writeApiSequences(List<ApiSequences> sequences);

    public abstract void writeSequenceCounts(List<SequenceCount> sequenceCounts);
    public abstract void storeAgentQueryData(AgentQueryRecord agentQueryRecord);
    public abstract List<AgentQueryRecord> fetchAgentQueryRecords(String messageId);

    /**
     * LLM models saved on the dashboard's Agents configuration page, as raw JSON objects
     * ({name, type, params}) so new model types pass through without DTO changes here.
     * Returns null when they couldn't be fetched, to tell an outage apart from "none saved".
     */
    public abstract List<Map<String, Object>> fetchAgentModels();

    /**
     * Relays a red-team learning request (raw JSON, passed through untouched so ids and numbers keep their exact
     * values) to the database-abstractor endpoint of the same name, one of REDTEAM_LEARNING_APIS. Returns the
     * abstractor's response, status and body as they came, or null when it could not be reached.
     */
    public abstract OriginalHttpResponse relayRedteamLearnings(String apiName, String requestJson);

    public static final java.util.Set<String> REDTEAM_LEARNING_APIS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList("storeRedteamObservations", "fetchRedteamConsolidationInput",
                    "saveRedteamProfile", "fetchLatestRedteamProfile", "fetchRedteamLearningsSettings")));

    public abstract Map<String, String> fetchDeviceUserMap();

    public abstract String fetchWebSocketConnectionUrl(int collectionId) throws Exception;
    public abstract Map<String, Map<String, ClaudeDesktopInfo>> fetchDeviceClaudeDesktopInfoMap();
}
