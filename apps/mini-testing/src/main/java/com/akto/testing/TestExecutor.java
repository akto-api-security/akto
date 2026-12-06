package com.akto.testing;

import com.akto.PayloadEncodeUtil;
import com.akto.crons.GetRunningTestsStatus;
import com.akto.dao.context.Context;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.data_actor.DataActor;
import com.akto.data_actor.DataActorFactory;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiInfo;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.CustomAuthType;
import com.akto.dto.Log;
import com.akto.dto.DependencyNode;
import com.akto.dto.DependencyNode.ParamInfo;
import com.akto.dto.OriginalHttpRequest;
import com.akto.dto.OriginalHttpResponse;
import com.akto.dto.RawApi;
import com.akto.dto.api_workflow.Graph;
import com.akto.dto.billing.SyncLimit;
import com.akto.dto.dependency_flow.KVPair;
import com.akto.dto.dependency_flow.ReplaceDetail;
import com.akto.dto.test_editor.*;
import com.akto.dto.testing.*;
import com.akto.dto.testing.TestResult.Confidence;
import com.akto.dto.testing.TestResult.TestError;
import com.akto.dto.testing.TestingRun.State;
import com.akto.dto.type.RequestTemplate;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.dto.type.URLMethods;
import com.akto.dto.type.URLMethods.Method;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.metrics.AllMetrics;
import com.akto.store.SampleMessageStore;
import com.akto.store.TestingUtil;
import com.akto.test_editor.execution.Build;
import com.akto.test_editor.execution.Executor;
import com.akto.test_editor.execution.VariableResolver;
import com.akto.testing.yaml_tests.YamlTestTemplate;
import com.akto.testing_db_layer_client.ClientLayer;
import com.akto.testing_issues.TestingIssuesHandler;
import com.akto.util.JSONUtils;
import com.akto.util.Constants;
import com.akto.util.enums.GlobalEnums;
import com.akto.util.enums.GlobalEnums.Severity;
import com.akto.util.enums.LoginFlowEnums;
import com.akto.mcp.McpToolDescriptionsRegistry;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import com.mongodb.BasicDBObject;
import com.mongodb.BasicDBList;

import static com.akto.test_editor.execution.Build.modifyRequest;
import com.akto.testing.kafka_utils.TestingConfigurations;
import com.akto.testing.kafka_utils.Producer;
import com.akto.testing.kafka_utils.TestingStateStore;
import com.akto.dto.testing.info.SingleTestPayload;

import org.apache.commons.lang3.StringUtils;
import org.bson.types.ObjectId;
import org.json.JSONObject;
import static com.akto.testing.Utils.generateFailedRunResultForMessage;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.interfaces.RSAPrivateKey;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.akto.testing.workflow_node_executor.Utils;
import com.akto.agent.AgenticUtils;

public class TestExecutor {

    private static final LoggerMaker loggerMaker = new LoggerMaker(TestExecutor.class, LogDb.TESTING);

    public static long acceptableSizeInBytes = 5_000_000;
    private static final Gson gson = new Gson();

    private static final DataActor dataActor = DataActorFactory.fetchInstance();

    public static final String REQUEST_HOUR = "requestHour";
    public static final String COUNT = "count";
    public static final int ALLOWED_REQUEST_PER_HOUR = 100;
    private static final ClientLayer clientLayer = new ClientLayer();
    private static final AtomicInteger totalTestsCount = new AtomicInteger(0);
    private static final boolean shouldCallClientLayerForSampleData = System.getenv("TESTING_DB_LAYER_SERVICE_URL") != null && !System.getenv("TESTING_DB_LAYER_SERVICE_URL").isEmpty();
    // rollout toggle for the consolidated bulkRecordTestingRunResults flow (cyborg); default keeps the old per-call flow.
    private static final boolean USE_BULK_RECORD_TESTING_RUN_RESULTS =
        Boolean.parseBoolean(System.getenv().getOrDefault(
                "USE_BULK_RECORD_TESTING_RUN_RESULTS", "true"));
    private static RSAPrivateKey privateKey = PayloadEncodeUtil.getPrivateKey();
    
    // Current execution fallback flag - used when Kafka fails during current test run
    private volatile boolean currentExecutionFallback = false;
    private static int runPickedUp;
    private static int runMaxSec;
    
    /**
     * Resets the current execution fallback flag for a new test cycle.
     * This should be called at the beginning of each test execution in Main.java
     */
    public void resetCurrentExecutionFallback() {
        currentExecutionFallback = false;
    }

    public static void initRunDeadline(TestingRunResultSummary trrs, int maxRunTime) {
        runPickedUp = trrs.getStartTimestamp() > 0  ? trrs.getStartTimestamp() : 0;
        runMaxSec = maxRunTime;
    }

    public static boolean shouldContinueTestExecution(ObjectId summaryId) {
        if (!GetRunningTestsStatus.getRunningTests().isTestRunning(summaryId)) {
            return false;
        }
        return Context.now() - runPickedUp < runMaxSec;
    }

    /**
     * Executes all tests using legacy (non-Kafka) approach when Kafka fails.
     * This method handles the complete test execution flow including thread management,
     * timeout handling, and test completion for fallback scenarios.
     */
    private void executeAllTestsInLegacyMode(TestingRun testingRun, ObjectId summaryId, SyncLimit syncLimit, 
            List<ApiInfo.ApiInfoKey> apiInfoKeyList, List<String> testingRunSubCategories, 
            TestingUtil testingUtil, Map<ApiInfo.ApiInfoKey, List<String>> finalApiInfoKeySubcategoryMap,
            Map<ApiInfoKey, String> apiInfoKeyToHostMap, ConcurrentHashMap<String, String> subCategoryEndpointMap, 
            Map<String, TestConfig> testConfigMap, List<TestingRunResult.TestLog> testLogs, int accountId) {
        
        loggerMaker.insertImportantTestingLog("FALLBACK METHOD CALLED: executeAllTestsInLegacyMode started with " + apiInfoKeyList.size() + " API endpoints and " + testingRunSubCategories.size() + " subcategories");
        
        // Pre-fetch isConnectionString for WS endpoints once before the loop to avoid per-iteration DB calls.
        Map<ApiInfoKey, Boolean> wsConnectionStringMap = buildWsConnectionStringMap(testingUtil.getSampleMessages());

        int maxThreads = Math.min(100, Math.max(10, testingRun.getMaxConcurrentRequests()));
        List<Future<Void>> testingRecords = new ArrayList<>();
        ExecutorService threadPool = Executors.newFixedThreadPool(maxThreads);
        CountDownLatch latch = new CountDownLatch(apiInfoKeyList.size());
        
        // Process all API endpoints for legacy testing
        for (ApiInfo.ApiInfoKey apiInfoKey: apiInfoKeyList) {
            List<String> messages = testingUtil.getSampleMessages().get(apiInfoKey);
            if (messages == null || messages.isEmpty()) {
                countDownLatch(latch);
                createAndSaveSampleNotFoundResultForOneTestSubcategory(apiInfoKey, testingRun.getId(), summaryId, testingRunSubCategories, null, testConfigMap);
                continue;
            }
            String sample = messages.get(messages.size() - 1);
            if(sample == null || sample.isEmpty()){
                countDownLatch(latch);
                createAndSaveSampleNotFoundResultForOneTestSubcategory(apiInfoKey, testingRun.getId(), summaryId, testingRunSubCategories, null, testConfigMap);
                continue;
            }
            if (skipIfSampleTooLarge(sample, apiInfoKey, testingRun.getId(), summaryId, testingRunSubCategories, null, testConfigMap)) {
                countDownLatch(latch);
                continue;
            }
            if(sample.contains("originalRequestPayload")){
                // make map of original request payload if this key is present
                Map<String, Object> json = gson.fromJson(sample, Map.class);
                String originalRequestPayload = (String) json.get("originalRequestPayload");
                if(originalRequestPayload != null && !originalRequestPayload.isEmpty()){
                    String key = apiInfoKey.getMethod() + "_" + apiInfoKey.getUrl();
                    OriginalReqResPayloadInformation.getInstance().getOriginalReqPayloadMap().put(key, originalRequestPayload);
                }
            }
            RawApi rawApi = RawApi.buildFromMessages(messages, true);
            if (rawApi != null
                    && rawApi.getRequest().getProtocolType() == OriginalHttpRequest.ProtocolType.WEBSOCKET
                    && Boolean.TRUE.equals(wsConnectionStringMap.get(apiInfoKey))) {
                rawApi.getRequest().setIsConnectionString(true);
                if (rawApi.getResponse() != null) {
                    rawApi.getResponse().setStatusCode(200);
                }
            }
            if(rawApi != null){
                TestingConfigurations.getInstance().getRawApiMap().put(apiInfoKey, rawApi);
            }
            
            // Execute legacy testing
            // WebSocket endpoints run serially to avoid broadcast mixing across parallel connections
            boolean isWebSocket = rawApi != null &&
                rawApi.getRequest().getProtocolType() == OriginalHttpRequest.ProtocolType.WEBSOCKET;
            try {
                if (isWebSocket) {
                    startWithLatch(testingRunSubCategories, accountId, apiInfoKey, messages, summaryId,
                        syncLimit, apiInfoKeyToHostMap, subCategoryEndpointMap, testConfigMap,
                        testLogs, testingRun, latch, finalApiInfoKeySubcategoryMap);
                } else {
                    Future<Void> future = threadPool.submit(() -> startWithLatch(testingRunSubCategories, accountId, apiInfoKey, messages, summaryId, syncLimit, apiInfoKeyToHostMap, subCategoryEndpointMap, testConfigMap, testLogs, testingRun, latch, finalApiInfoKeySubcategoryMap));
                    testingRecords.add(future);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in starting with latch for API " + apiInfoKey + " : " + e.getMessage());
                countDownLatch(latch);
            }
        }
        
        try {
            // Wait for all tests to complete with timeout handling
            int prevCalcTime = Context.now();
            int lastCheckedCount = 0;
            while(latch.getCount() > 0 && shouldContinueTestExecution(summaryId)) {
                    loggerMaker.infoAndAddToDb("waiting for tests to finish, count left: " + totalTestsCount.get());

                    if(lastCheckedCount != totalTestsCount.get()){
                        lastCheckedCount = totalTestsCount.get();
                        loggerMaker.debugInfoAddToDb("Total tests left to be executed :" + totalTestsCount.get());
                        prevCalcTime = Context.now();
                    }else{
                        if((Context.now() - prevCalcTime) > 20 * 60){
                            loggerMaker.debugInfoAddToDb("No new tests are being executed in the last 20 minutes, stopping the test run");
                            break;
                        }
                    }

                    Thread.sleep(10000);
            }

            // Cancel any remaining futures
            for (Future<Void> future : testingRecords) {
                future.cancel(true);
            }
            loggerMaker.insertImportantTestingLog("Legacy mode execution completed. All tests processed.");
            threadPool.shutdownNow();
            
        } catch (Exception e) {
            loggerMaker.insertImportantTestingLog("Error during legacy mode execution: " + e.getMessage());
            throw new RuntimeException("Legacy mode execution failed", e);
        } finally {
            threadPool.shutdown();
        }
    }

    public void init(TestingRun testingRun, ObjectId summaryId, SyncLimit syncLimit, boolean shouldInitOnly) {
        totalTestsCount.set(0);
        PrometheusMetricsHandler.markModuleBusy();
        if (testingRun.getTestIdConfig() != 1) {
            apiWiseInit(testingRun, summaryId, false, new ArrayList<>(), syncLimit, shouldInitOnly);
        } else {
            workflowInit(testingRun, summaryId, false, new ArrayList<>());
        }
    } 

    public void workflowInit (TestingRun testingRun, ObjectId summaryId, boolean debug, List<TestingRunResult.TestLog> testLogs) {
        TestingEndpoints testingEndpoints = testingRun.getTestingEndpoints();
        if (!testingEndpoints.getType().equals(TestingEndpoints.Type.WORKFLOW)) {
            loggerMaker.errorAndAddToDb("Invalid workflow type");
            return;
        }

        WorkflowTestingEndpoints workflowTestingEndpoints = (WorkflowTestingEndpoints) testingEndpoints;
        WorkflowTest workflowTestOld = workflowTestingEndpoints.getWorkflowTest();

        WorkflowTest workflowTest = dataActor.fetchWorkflowTest(workflowTestOld.getId());

        if (workflowTest == null) {
            loggerMaker.errorAndAddToDb("Workflow test has been deleted");
            return ;
        }

        ApiWorkflowExecutor apiWorkflowExecutor = new ApiWorkflowExecutor();
        try {
            Map<String, Object> valuesMap = new HashMap<>();
            Graph graph = new Graph();
            graph.buildGraph(workflowTest);
            GraphExecutorRequest graphExecutorRequest = new GraphExecutorRequest(graph, workflowTest, testingRun.getId(), summaryId, valuesMap, false, "linear");
            GraphExecutorResult graphExecutorResult = apiWorkflowExecutor.init(graphExecutorRequest, debug, testLogs, null);
            dataActor.insertWorkflowTestResult(graphExecutorResult.getWorkflowTestResult());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error while executing workflow test " + e);
        }

        Map<String, Integer> totalCountIssues = new HashMap<>();
        totalCountIssues.put("HIGH", 0);
        totalCountIssues.put("MEDIUM", 0);
        totalCountIssues.put("LOW", 0);

        dataActor.updateIssueCountInTestSummary(summaryId.toHexString(), totalCountIssues);
    }

    public void apiWiseInit(TestingRun testingRun, ObjectId summaryId, boolean debug, List<TestingRunResult.TestLog> testLogs, SyncLimit syncLimit, boolean shouldInitOnly) {

        // Clear authStatus hashmap for new test runs (different accounts)
        authStatus.clear();

        // write producer running here as producer has been initiated now
        int accountId = Context.accountId.get();

        BasicDBObject dbObject = new BasicDBObject();
        if(!shouldInitOnly && Constants.IS_NEW_TESTING_ENABLED){
            dbObject.put(TestingStateStore.PRODUCER_RUNNING, true);
            dbObject.put(TestingStateStore.CONSUMER_RUNNING, false);
            dbObject.put(TestingStateStore.ACCOUNT_ID, accountId);
            dbObject.put(TestingStateStore.SUMMARY_ID, summaryId.toHexString());
            dbObject.put(TestingStateStore.TESTING_RUN_ID, testingRun.getId().toHexString());
            TestingStateStore.update(dbObject);
        }

        TestingEndpoints testingEndpoints = testingRun.getTestingEndpoints();

        List<ApiInfoKey> apiInfoKeyList;
        Map<ApiInfoKey, List<String>> apiInfoKeySubcategoryMap = null;
        Set<String> testingSubCategorySet = new HashSet<>();
        if (TestingConfigurations.getInstance().getTestingRunResultList() != null) {

            Set<ApiInfoKey> apiInfoKeySet = new HashSet<>();
            apiInfoKeySubcategoryMap = new HashMap<>();

            for (TestingRunResult testingRunResult: TestingConfigurations.getInstance().getTestingRunResultList()) {
                apiInfoKeySubcategoryMap
                        .computeIfAbsent(testingRunResult.getApiInfoKey(), k -> new ArrayList<>())
                        .add(testingRunResult.getTestSubType());
                apiInfoKeySet.add(testingRunResult.getApiInfoKey());

                testingSubCategorySet.add(testingRunResult.getTestSubType());
            }

            apiInfoKeyList = new ArrayList<>(apiInfoKeySet);
        } else {
            apiInfoKeyList = testingEndpoints.returnApis();
        }

        final Map<ApiInfoKey, List<String>> finalApiInfoKeySubcategoryMap = apiInfoKeySubcategoryMap;
        List<String> testingRunSubCategories;
        if (!testingSubCategorySet.isEmpty()) {
            testingRunSubCategories = new ArrayList<>(testingSubCategorySet);
        } else {
            if(testingRun.getTestingRunConfig().getTestSuiteIds() != null && !testingRun.getTestingRunConfig().getTestSuiteIds().isEmpty()){
                testingRunSubCategories = dataActor.findTestSubCategoriesByTestSuiteId(testingRun.getTestingRunConfig().getTestSuiteIds());
            }else{
                testingRunSubCategories = testingRun.getTestingRunConfig().getTestSubCategoryList();
            }
        }

        if (testingRun.getTestingRunConfig() != null) {
            dataActor.updateTestInitiatedCountInTestSummary(summaryId.toHexString(), testingRunSubCategories.size());
        }


        if (apiInfoKeyList == null || apiInfoKeyList.isEmpty()) return;
        loggerMaker.infoAndAddToDb("APIs found: " + apiInfoKeyList.size());

        boolean collectionWise = testingEndpoints.getType().equals(TestingEndpoints.Type.COLLECTION_WISE);

        SampleMessageStore sampleMessageStore = SampleMessageStore.create();
        if(collectionWise || apiInfoKeyList.size() > 500){
            sampleMessageStore.fetchSampleMessages(Main.extractApiCollectionIds(apiInfoKeyList));
        }else{
            sampleMessageStore.fetchSampleMessages(apiInfoKeyList);
        }
        

        List<TestRoles> testRoles = sampleMessageStore.fetchTestRoles();
        TestRoles attackerTestRole = Executor.fetchOrFindAttackerRole();
        
        List<YamlTemplate> yamlTemplates = new ArrayList<>();
        final int TEST_LIMIT = 50;
        List<YamlTemplate> yamlTemplatesTemp;
        for(int i = 0; i < testingRunSubCategories.size(); i += TEST_LIMIT) {
            int end = Math.min(i + TEST_LIMIT, testingRunSubCategories.size());
            List<String> subCategories = new ArrayList<>(testingRunSubCategories.subList(i, end)); // Make a copy
            yamlTemplatesTemp = dataActor.fetchYamlTemplatesWithIds(subCategories, true);
            if (yamlTemplatesTemp != null) {
                yamlTemplates.addAll(yamlTemplatesTemp);
            }
        }

        YamlTemplate commonTemplate = dataActor.fetchCommonWordList();

        Map<String, TestConfig> testConfigMap = YamlTemplateDao.instance.fetchTestConfigMap(false, false, yamlTemplates, commonTemplate);

        testingRunSubCategories = filterSubCategoriesByCollectionType(testingRun, testingRunSubCategories, testConfigMap);

        List<CustomAuthType> customAuthTypes = dataActor.fetchCustomAuthTypes();
        TestingUtil testingUtil = new TestingUtil(sampleMessageStore, testRoles, testingRun.getUserEmail(), customAuthTypes);

        Map<ApiInfo.ApiInfoKey, List<String>> sampleDataMapForStatusCodeAnalyser = new HashMap<>();
        Set<ApiInfo.ApiInfoKey> apiInfoKeySet = new HashSet<>(apiInfoKeyList);
        Map<ApiInfo.ApiInfoKey, List<String>> sampleMessages = sampleMessageStore.getSampleDataMap();
        for (ApiInfo.ApiInfoKey apiInfoKey: sampleMessages.keySet()) {
            if (apiInfoKeySet.contains(apiInfoKey)) {
                sampleDataMapForStatusCodeAnalyser.put(apiInfoKey, sampleMessages.get(apiInfoKey));
            }
        }

        int currentTime = Context.now();
        Map<String, String> hostAndContentType = new HashMap<>();
        try {
            loggerMaker.infoAndAddToDb("Starting findAllHosts at: " + currentTime);
            hostAndContentType = StatusCodeAnalyser.findAllHosts(sampleMessageStore, sampleDataMapForStatusCodeAnalyser);
            loggerMaker.infoAndAddToDb("Completing findAllHosts in: " + (Context.now() -  currentTime) + " at: " + Context.now());
        } catch (Exception e){
            loggerMaker.errorAndAddToDb("Error while running findAllHosts " + e.getMessage());
        }
        currentTime = Context.now();
        loggerMaker.infoAndAddToDb("Starting status code analyser");
        try {
            StatusCodeAnalyser.run(sampleDataMapForStatusCodeAnalyser, sampleMessageStore ,  attackerTestRole.findMatchingAuthMechanism(null), testingRun.getTestingRunConfig(), hostAndContentType);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error while running status code analyser " + e.getMessage());
        }

        loggerMaker.infoAndAddToDb("StatusCodeAnalyser result = " + StatusCodeAnalyser.result + " defaultPayloadMap: " + StatusCodeAnalyser.defaultPayloadsMap + " calculated in: " + (Context.now() - currentTime));

        dataActor.updateTotalApiCountInTestSummary(summaryId.toHexString(), apiInfoKeyList.size());

        // Todo: Aryan? [entire for-loop] 
        ConcurrentHashMap<String, String> subCategoryEndpointMap = new ConcurrentHashMap<>();
        Map<ApiInfoKey, String> apiInfoKeyToHostMap = new HashMap<>();

        // init the singleton class here
        TestingConfigurations.getInstance().init(testingUtil, testingRun.getTestingRunConfig(), debug, testConfigMap, testingRun.getMaxConcurrentRequests(), testingRun.getDoNotMarkIssuesAsFixed(), testingRun.getRunAutomatedTests());
        TestingConfigurations.getInstance().setAutomatedTestsCustomPrompt(testingRun.getAutomatedTestsCustomPrompt());
        TestingConfigurations.getInstance().setSmartAgentConfig(testingRun.getSmartAgentConfig());
        TestingConfigurations.getInstance().setDashboardContext(
                testingRun.getDashboardContext() != null ? testingRun.getDashboardContext().toString() : null);

        Set<Integer> collectionIds = Main.extractApiCollectionIds(apiInfoKeyList);
        List<ApiCollection> apiCollections = dataActor.fetchApiCollectionsByIds(new ArrayList<>(collectionIds), LogDb.TESTING);
        Map<Integer, ApiCollection> apiCollectionMap = new HashMap<>();
        if (apiCollections != null) {
            for (ApiCollection col : apiCollections) {
                apiCollectionMap.put(col.getId(), col);
            }
        }
        testingUtil.setApiCollectionMap(apiCollectionMap);

        //Clear the cache for sample data
        VariableResolver.clearSampleDataCache();
        totalTestsCount.set(
            testingRunSubCategories.size() * apiInfoKeyList.size()
        );

        // Pre-fetch auth token before inserting records in Kafka
        if (testingRun.getTestingRunConfig() != null && testingRun.getTestingRunConfig().getTestRoleId() != null && !testingRun.getTestingRunConfig().getTestRoleId().isEmpty()) {
            try {
                TestRoles testRole = Executor.fetchOrFindTestRole(testingRun.getTestingRunConfig().getTestRoleId(), true);
                if (testRole != null) {
                    loggerMaker.infoAndAddToDb("Pre-fetching auth token for test role: " + testRole.getName(), LogDb.TESTING);
                    // Use first API to prefetch auth
                    RawApi rawApiForAuth = null;
                    if (apiInfoKeyList != null && !apiInfoKeyList.isEmpty()) {
                        ApiInfo.ApiInfoKey firstApiKey = apiInfoKeyList.get(0);
                        List<String> messages = testingUtil.getSampleMessages().get(firstApiKey);
                        if (messages != null && !messages.isEmpty()) {
                            try {
                                rawApiForAuth = RawApi.buildFromMessages(messages, true);
                            } catch (Exception e) {
                                loggerMaker.errorAndAddToDb("Error building RawApi for auth prefetch: " + e.getMessage(), LogDb.TESTING);
                            }
                        }
                    }
                    
                    if (rawApiForAuth != null && !prefetchAuthWithRetry(testRole, rawApiForAuth, 3)) {
                        String errorMessage = "Failed to fetch auth token after three retries";
                        loggerMaker.errorAndAddToDb(errorMessage, LogDb.TESTING);
                        testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, errorMessage));

                        Map<String, String> metadata = new HashMap<>();
                        metadata.put("error", errorMessage);
                        dataActor.updateIssueCountAndStateInSummary(summaryId.toHexString(), new HashMap<>(), State.FAILED.toString());
                        dataActor.updateMetadataInSummary(summaryId.toHexString(), metadata);
                        loggerMaker.infoAndAddToDb("Test run marked as FAILED due to auth failure", LogDb.TESTING);
                        return;
                    }
                    loggerMaker.infoAndAddToDb("Successfully pre-fetched auth token", LogDb.TESTING);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("Error during auth prefetch: " + e.getMessage(), LogDb.TESTING);
            }
        }

        if(!shouldInitOnly){
            int maxThreads = Math.min(yamlTemplates.size(), 1000);
            if(maxThreads == 0){
                loggerMaker.infoAndAddToDb("Subcategories list are empty");
                return;
            }

            if(!Constants.IS_NEW_TESTING_ENABLED){
                maxThreads = Math.min(100, Math.max(10, testingRun.getMaxConcurrentRequests()));
            }

            List<Future<Void>> testingRecords = new ArrayList<>();
            ExecutorService threadPool = Executors.newFixedThreadPool(maxThreads);

            // create count down latch to know when inserting kafka records are completed.
            CountDownLatch latch = new CountDownLatch(apiInfoKeyList.size());
            if(Constants.IS_NEW_TESTING_ENABLED){
                try {
                    Producer.createTopicWithRetries(Constants.LOCAL_KAFKA_BROKER_URL, Constants.getTestResultsTopicName(summaryId.toHexString()));
                } catch (Exception e) {
                    e.printStackTrace();
                    loggerMaker.errorAndAddToDb(e, "Error in creating topic");
                }
            }

            // Pre-fetch isConnectionString for WS endpoints once before the loop to avoid per-iteration DB calls.
            Map<ApiInfoKey, Boolean> wsConnectionStringMap = buildWsConnectionStringMap(testingUtil.getSampleMessages());

            AtomicInteger totalRecords = new AtomicInteger(0);
            AtomicInteger throttleNumber = new AtomicInteger(0);
            for (ApiInfo.ApiInfoKey apiInfoKey: apiInfoKeyList) {
                if (Constants.IS_NEW_TESTING_ENABLED && !shouldContinueTestExecution(summaryId)) {
                    break;
                }
                List<String> messages = testingUtil.getSampleMessages().get(apiInfoKey);
                if (messages == null || messages.isEmpty()) {
                    countDownLatch(latch);
                    createAndSaveSampleNotFoundResultForOneTestSubcategory(apiInfoKey, testingRun.getId(), summaryId, testingRunSubCategories, apiInfoKeySubcategoryMap, testConfigMap);
                    continue;
                }
                String sample = messages.get(messages.size() - 1);
                if(sample == null || sample.isEmpty()){
                    countDownLatch(latch);
                    createAndSaveSampleNotFoundResultForOneTestSubcategory(apiInfoKey, testingRun.getId(), summaryId, testingRunSubCategories, apiInfoKeySubcategoryMap, testConfigMap);
                    continue;
                }
                if (skipIfSampleTooLarge(sample, apiInfoKey, testingRun.getId(), summaryId, testingRunSubCategories, apiInfoKeySubcategoryMap, testConfigMap)) {
                    countDownLatch(latch);
                    continue;
                }
                if(sample.contains("originalRequestPayload")){
                    // make map of original request payload if this key is present
                    Map<String, Object> json = gson.fromJson(sample, Map.class);
                    String originalRequestPayload = (String) json.get("originalRequestPayload");
                    if(originalRequestPayload != null && !originalRequestPayload.isEmpty()){
                        String key = apiInfoKey.getMethod() + "_" + apiInfoKey.getUrl();
                        OriginalReqResPayloadInformation.getInstance().getOriginalReqPayloadMap().put(key, originalRequestPayload);
                    }
                }
                RawApi rawApi = RawApi.buildFromMessages(messages, true);
                if (rawApi != null
                        && rawApi.getRequest().getProtocolType() == OriginalHttpRequest.ProtocolType.WEBSOCKET
                        && Boolean.TRUE.equals(wsConnectionStringMap.get(apiInfoKey))) {
                    rawApi.getRequest().setIsConnectionString(true);
                    if (rawApi.getResponse() != null) {
                        rawApi.getResponse().setStatusCode(200);
                    }
                }
                if(rawApi != null){
                    TestingConfigurations.getInstance().getRawApiMap().put(apiInfoKey, rawApi);
                }
                if(Constants.IS_NEW_TESTING_ENABLED){
                    for (String testSubCategory: testingRunSubCategories) {
                        if (!shouldContinueTestExecution(summaryId)) {
                            break;
                        }
                        if (apiInfoKeySubcategoryMap == null || apiInfoKeySubcategoryMap.get(apiInfoKey).contains(testSubCategory)) {
                            insertRecordInKafka(accountId, testSubCategory, apiInfoKey, messages, summaryId, syncLimit, apiInfoKeyToHostMap, subCategoryEndpointMap, testConfigMap, testLogs, testingRun, new AtomicBoolean(false), totalRecords, throttleNumber);
                        }
                    }
                } else {
                    try {
                        List<String> finalTestingRunSubCategories = testingRunSubCategories;
                        Future<Void> future = threadPool.submit(() -> startWithLatch(finalTestingRunSubCategories, accountId,
                                apiInfoKey, messages, summaryId, syncLimit, apiInfoKeyToHostMap, subCategoryEndpointMap,
                                testConfigMap, testLogs, testingRun, latch, finalApiInfoKeySubcategoryMap));
                        testingRecords.add(future);
                    } catch (Exception e) {
                        loggerMaker.errorAndAddToDb(e, "Error in starting with latch for API " + apiInfoKey + " : " + e.getMessage());
                        countDownLatch(latch);
                    }
                }
            }
            buildMcpToolDescriptions();
            try {
                if(!Constants.IS_NEW_TESTING_ENABLED){
                    int prevCalcTime = Context.now();
                    int lastCheckedCount = 0;
                    while(latch.getCount() > 0 && shouldContinueTestExecution(summaryId)) {
                            loggerMaker.infoAndAddToDb("waiting for tests to finish, count left: " + totalTestsCount.get());

                            if(lastCheckedCount != totalTestsCount.get()){
                                lastCheckedCount = totalTestsCount.get();
                                loggerMaker.debugInfoAddToDb("Total tests left to be executed :" + totalTestsCount.get());
                                prevCalcTime = Context.now();
                            }else{
                                if((Context.now() - prevCalcTime) > 20 * 60){
                                    loggerMaker.debugInfoAddToDb("No new tests are being executed in the last 20 minutes, stopping the test run");
                                    break;
                                }
                            }

                            Thread.sleep(10000);
                    }
    
                    for (Future<Void> future : testingRecords) {
                        future.cancel(true);
                    }
                    loggerMaker.infoAndAddToDb("Canceled all running future tasks due to timeout.");
                    threadPool.shutdownNow();
                }else{
                    // This else block only executes when IS_NEW_TESTING_ENABLED is true AND kafkaFallbackMode is false
                    // So we can directly proceed with Kafka completion logic
                    Thread.sleep(20000); // wait for 20 seconds to ensure all messages are sent

                    int unsentRecords = throttleNumber.get();
                    loggerMaker.insertImportantTestingLog("Finished inserting records in kafka, Total records: " + totalRecords.get() + " Unsent records: " + unsentRecords);

                    if (!shouldContinueTestExecution(summaryId)) {
                        loggerMaker.infoAndAddToDb("Test run time expired during Kafka production; deleting topic and skipping consumer.");
                        Producer.deleteTestResultsTopic(summaryId.toHexString());
                        TestingStateStore.clear();
                    } else if (unsentRecords == totalRecords.get()) {
                        // Check producer status
                        loggerMaker.infoAndAddToDb("Producer status: " + Producer.getProducerStatus());
                        loggerMaker.infoAndAddToDb("KAFKA FAILURE DETECTED: All " + totalRecords.get() + " records failed to send. Switching to legacy mode immediately to run all tests.");
                        
                        // Set fallback mode for current execution
                        currentExecutionFallback = true;
                        
                        // Execute all tests using legacy approach immediately
                        executeAllTestsInLegacyMode(testingRun, summaryId, syncLimit, apiInfoKeyList, testingRunSubCategories, 
                            testingUtil, finalApiInfoKeySubcategoryMap, apiInfoKeyToHostMap, subCategoryEndpointMap,
                            testConfigMap, testLogs, accountId);
                    } else {
                        loggerMaker.infoAndAddToDb("All records sent successfully to Kafka");
                        
                        // Normal Kafka completion - start consumer
                        dbObject.put(TestingStateStore.PRODUCER_RUNNING, false);
                        dbObject.put(TestingStateStore.CONSUMER_RUNNING, true);
                        dbObject.put(TestingRun.PICKED_UP_TIMESTAMP, runPickedUp);
                        dbObject.put(TestingStateStore.TEST_RUN_MAX_TIME_SECONDS, runMaxSec);
                        // Successfully sent = total - still-throttled/unacked. Consumer waits for this many.
                        int expectedRecords = Math.max(0, totalRecords.get() - unsentRecords);
                        dbObject.put(TestingStateStore.EXPECTED_RECORDS, expectedRecords);
                        loggerMaker.insertImportantTestingLog("Writing expectedRecords=" + expectedRecords + " for consumer completion check");
                        TestingStateStore.update(dbObject);

                    }
                }
                

            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    private void buildMcpToolDescriptions() {
        Map<String, String> toolDescriptions = new HashMap<>();
        for (Map.Entry<ApiInfo.ApiInfoKey, RawApi> entry : TestingConfigurations.getInstance().getRawApiMap().entrySet()) {
            String url = entry.getKey().getUrl();
            if (url == null || !url.contains("tools/list")) {
                continue;
            }
            RawApi rawApi = entry.getValue();
            if (rawApi.getResponse() == null) continue;
            String body = rawApi.getResponse().getBody();
            if (body == null || body.isEmpty()) continue;
            try {
                com.alibaba.fastjson2.JSONObject jsonRpc = JSON.parseObject(body);
                com.alibaba.fastjson2.JSONObject result = jsonRpc.getJSONObject("result");
                if (result == null) continue;
                JSONArray tools = result.getJSONArray("tools");
                if (tools == null) continue;
                for (int i = 0; i < tools.size(); i++) {
                    com.alibaba.fastjson2.JSONObject tool = tools.getJSONObject(i);
                    String name = tool.getString("name");
                    String description = tool.getString("description");
                    if (name != null && description != null) {
                        toolDescriptions.put(name, description);
                    }
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Failed to parse tools/list response for MCP tool descriptions");
            }
            break;
        }
        if (!toolDescriptions.isEmpty()) {
            McpToolDescriptionsRegistry.set(toolDescriptions);
        }
    }

    private void createAndSaveSampleNotFoundResultForOneTestSubcategory(ApiInfoKey apiInfoKey, ObjectId testingRunId,
            ObjectId testingRunResultSummaryId, List<String> testingRunSubCategories,
            Map<ApiInfoKey, List<String>> apiInfoKeySubcategoryMap, Map<String, TestConfig> testConfigMap) {
        createAndSaveSkippedResultForOneTestSubcategory(apiInfoKey, testingRunId, testingRunResultSummaryId,
                testingRunSubCategories, apiInfoKeySubcategoryMap, testConfigMap,
                Collections.singletonList(TestError.NO_PATH.getMessage()));
    }

    // Whole sample (request + response + headers) above this skips all tests on the API; 0 disables.
    private static final int MAX_SAMPLE_PAYLOAD_KB = Integer.parseInt(System.getenv().getOrDefault("MAX_SAMPLE_PAYLOAD_KB", "75"));

    private boolean skipIfSampleTooLarge(String sample, ApiInfoKey apiInfoKey, ObjectId testingRunId,
            ObjectId testingRunResultSummaryId, List<String> testingRunSubCategories,
            Map<ApiInfoKey, List<String>> apiInfoKeySubcategoryMap, Map<String, TestConfig> testConfigMap) {
        if (MAX_SAMPLE_PAYLOAD_KB <= 0 || sample.length() <= MAX_SAMPLE_PAYLOAD_KB * 1024L) {
            return false;
        }
        String detail = "Sample payload " + (sample.length() / 1024) + " KB exceeds the " + MAX_SAMPLE_PAYLOAD_KB
                + " KB limit (MAX_SAMPLE_PAYLOAD_KB)";
        loggerMaker.infoAndAddToDb("Skipping tests for " + apiInfoKey + ": " + detail);
        // the dashboard's Skipped tab matches on the first error, so it must be a known skip message
        createAndSaveSkippedResultForOneTestSubcategory(apiInfoKey, testingRunId, testingRunResultSummaryId,
                testingRunSubCategories, apiInfoKeySubcategoryMap, testConfigMap,
                Arrays.asList(TestError.SKIPPING_EXECUTION_BECAUSE_FILTERS.getMessage(), detail));
        return true;
    }

    private void createAndSaveSkippedResultForOneTestSubcategory(ApiInfoKey apiInfoKey, ObjectId testingRunId,
            ObjectId testingRunResultSummaryId, List<String> testingRunSubCategories,
            Map<ApiInfoKey, List<String>> apiInfoKeySubcategoryMap, Map<String, TestConfig> testConfigMap,
            List<String> errors) {
        try {
            for (String testSubCategory : testingRunSubCategories) {
                if (apiInfoKeySubcategoryMap == null
                        || apiInfoKeySubcategoryMap.get(apiInfoKey).contains(testSubCategory)) {
                    TestConfig testConfig = testConfigMap.get(testSubCategory);
                    if (testConfig != null) {
                        // save for one test subcategory if no sample is found
                        // since the same result will be saved for all test subcategories
                        String testSuperType = testConfig.getInfo().getCategory().getName();
                        String testSubType = testConfig.getInfo().getSubCategory();
                        TestingRunResult runResult = generateFailedRunResultForMessage(
                                testingRunId, apiInfoKey, testSuperType, testSubType,
                                testingRunResultSummaryId, new ArrayList<>(), errors.get(0));
                        if (errors.size() > 1) {
                            ((TestResult) runResult.getTestResults().get(0)).setErrors(errors);
                        }
                        this.insertResultsAndMakeIssues(Collections.singletonList(runResult),
                                testingRunResultSummaryId);
                        break;
                    }
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e,
                    "Error while creating and saving sample not found result for one test subcategory: "
                            + e.getMessage());
        }
    }

    /** Returns the state the summary was finished with. */
    public static State updateTestSummary(ObjectId summaryId){
        loggerMaker.infoAndAddToDb("Finished updating results count");

         TestingRunResultSummary currentSummary = dataActor.fetchTestingRunResultSummary(summaryId.toHexString());

        State updatedState;
        if (currentSummary != null && currentSummary.getState() == State.FAILED) {
            // Keep FAILED state (auth failed)
            updatedState = State.FAILED;
            loggerMaker.infoAndAddToDb("Preserving FAILED state for test run", LogDb.TESTING);
        } else {
            updatedState = GetRunningTestsStatus.getRunningTests().isTestRunning(summaryId) ? State.COMPLETED : GetRunningTestsStatus.getRunningTests().getCurrentState(summaryId);
        }

        TestingRunResultSummary testingRunResultSummary = dataActor.updateIssueCountAndStateInSummary(summaryId.toHexString(), new HashMap<>(), updatedState.toString());
        if (TestingConfigurations.getInstance().getRerunTestingRunResultSummary() != null) {
            dataActor.deleteTestRunResultSummary(TestingConfigurations.getInstance().getRerunTestingRunResultSummary().getId().toHexString());
            loggerMaker.infoAndAddToDb("Deleting rerun testing result summary after completion of test: TRRS_ID:" + TestingConfigurations.getInstance().getRerunTestingRunResultSummary().getHexId());
            TestingConfigurations.getInstance().setRerunTestingRunResultSummary(null);
        }
        // GithubUtils.publishGithubComments(testingRunResultSummary);
        return updatedState;
    }

    public static Severity getSeverityFromTestingRunResult(TestingRunResult testingRunResult){
        Severity severity = Severity.HIGH;
        try {
            Confidence confidence = testingRunResult.getTestResults().get(0).getConfidence();
            severity = Severity.valueOf(confidence.toString());
        } catch (Exception e){
        }
        return severity;
    }


    private Map<ApiInfoKey, Boolean> buildWsConnectionStringMap(Map<ApiInfoKey, List<String>> sampleDataMap) {
        Map<ApiInfoKey, Boolean> result = new HashMap<>();
        if (sampleDataMap == null) return result;
        for (Map.Entry<ApiInfoKey, List<String>> entry : sampleDataMap.entrySet()) {
            List<String> msgs = entry.getValue();
            if (msgs == null || msgs.isEmpty()) continue;
            String first = msgs.get(0);
            if (first != null && first.contains("\"WEBSOCKET\"")) {
                try {
                    ApiInfo apiInfo = dataActor.fetchApiInfo(entry.getKey());
                    result.put(entry.getKey(), apiInfo != null && apiInfo.getIsConnectionString());
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Error fetching ApiInfo for WS endpoint " + entry.getKey());
                    result.put(entry.getKey(), false);
                }
            }
        }
        return result;
    }

    public static OriginalHttpRequest findOriginalHttpRequest(ApiInfo.ApiInfoKey apiInfoKey, Map<ApiInfo.ApiInfoKey, List<String>> sampleMessagesMap, SampleMessageStore sampleMessageStore){
        if (sampleMessagesMap==null || sampleMessagesMap.isEmpty()) {
            return null;
        }
        List<String> sampleMessages = sampleMessagesMap.get(apiInfoKey);
        if (sampleMessages == null || sampleMessages.isEmpty()) {
            return null;
        }
        String message = sampleMessages.get(sampleMessages.size() - 1);
        if(shouldCallClientLayerForSampleData){
            try {
                message = clientLayer.fetchLatestSample(apiInfoKey);
                if(message == null){
                    loggerMaker.infoAndAddToDb("No fetchLatestSample response found for " + apiInfoKey.toString() + " from testing db layer in findOriginalHttpRequest");
                }else if (!message.contains("requestPayload") && privateKey != null) {
                    message = PayloadEncodeUtil.decryptPacked(message, privateKey);
                }
            } catch (JWTVerificationException e) {
                loggerMaker.errorAndAddToDb(e, "Error while decoding encoded payload in findOriginalHttpRequest: " + e.getMessage());
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error while fetching sample from testing db layer in findOriginalHttpRequest: " + e.getMessage());
            }
            if (message == null) {
                return null;
            }
        }
        OriginalHttpRequest originalHttpRequest = new OriginalHttpRequest();
        originalHttpRequest.buildFromSampleMessage(message);
        return originalHttpRequest;
    }

    public static String findHostFromOriginalHttpRequest(OriginalHttpRequest originalHttpRequest)
            throws URISyntaxException {
        if(originalHttpRequest == null){
            return null;
        }
        String baseUrl = originalHttpRequest.getUrl();
        if (baseUrl.startsWith("http")) {
            URI uri = new URI(baseUrl);
            String host = uri.getScheme() + "://" + uri.getHost();
            return (uri.getPort() != -1) ? host + ":" + uri.getPort() : host;
        } else {
            return "https://" + originalHttpRequest.findHostFromHeader();
        }
    }

    public static String findContentTypeFromOriginalHttpRequest(OriginalHttpRequest originalHttpRequest) {
        Map<String, List<String>> headers = originalHttpRequest.getHeaders();
        if (headers == null || headers.isEmpty()) {
            return null;
        }
        final String CONTENT_TYPE = "content-type";
        if (headers.containsKey(CONTENT_TYPE)) {
            List<String> headerValues = headers.get(CONTENT_TYPE);
            if (headerValues == null || headerValues.isEmpty()) {
                return null;
            }
            return headerValues.get(0);
        }
        return null;
    }


    private LoginFlowResponse triggerLoginFlow(AuthMechanism authMechanism, int retries) {
        LoginFlowResponse loginFlowResponse = null;
        for (int i=0; i<retries; i++) {
            try {
                loginFlowResponse = executeLoginFlow(authMechanism, null);
                if (loginFlowResponse.getSuccess()) {
                    loggerMaker.infoAndAddToDb("login flow success");
                    break;
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e.getMessage());
            }
        }
        return loginFlowResponse;
    }

    public static LoginFlowResponse executeLoginFlow(AuthMechanism authMechanism, LoginFlowParams loginFlowParams) throws Exception {

        if (authMechanism.getType() == null) {
            loggerMaker.infoAndAddToDb("auth type value is null");
            return new LoginFlowResponse(null, null, true);
        }

        if (!authMechanism.getType().equals(LoginFlowEnums.AuthMechanismTypes.LOGIN_REQUEST.toString())) {
            loggerMaker.infoAndAddToDb("invalid auth type for login flow execution");
            return new LoginFlowResponse(null, null, true);
        }

        loggerMaker.infoAndAddToDb("login flow execution started");

        WorkflowTest workflowObj = convertToWorkflowGraph(authMechanism.getRequestData());
        ApiWorkflowExecutor apiWorkflowExecutor = new ApiWorkflowExecutor();
        LoginFlowResponse loginFlowResp;
        loginFlowResp =  Utils.runLoginFlow(workflowObj, authMechanism, loginFlowParams);
        return loginFlowResp;
    }

    public static WorkflowTest convertToWorkflowGraph(ArrayList<RequestData> requestData) {

        String source, target;
        List<String> edges = new ArrayList<>();
        int edgeNumber = 1;
        LoginWorkflowGraphEdge edgeObj;
        Map<String,WorkflowNodeDetails> mapNodeIdToWorkflowNodeDetails = new HashMap<>();
        for (int i=0; i< requestData.size(); i++) {

            RequestData data = requestData.get(i);
            source = (i==0)? "1" : "x"+ (edgeNumber - 2);
            target = "x"+ edgeNumber;
            edgeNumber += 2;

            edgeObj = new LoginWorkflowGraphEdge(source, target, target);
            edges.add(edgeObj.toString());

            JSONObject json = new JSONObject() ;
            json.put("method", data.getMethod());
            json.put("requestPayload", data.getBody());
            json.put("path", data.getUrl());
            json.put("requestHeaders", data.getHeaders());
            json.put("type", "");

            WorkflowUpdatedSampleData sampleData = new WorkflowUpdatedSampleData(json.toString(), data.getQueryParams(),
                    data.getHeaders(), data.getBody(), data.getUrl());

            int waitTime = 0;
            WorkflowNodeDetails.Type nodeType = WorkflowNodeDetails.Type.API;
            if ((data.getType() != null
                    && data.getType().equals(LoginFlowEnums.LoginStepTypesEnums.OTP_VERIFICATION.toString()))
                    || (data.getUrl() != null && data.getUrl().contains("fetchOtpData"))) {
                nodeType = WorkflowNodeDetails.Type.OTP;
                waitTime = 60;
            }
            if (data.getType() != null
                    && data.getType().equals(LoginFlowEnums.LoginStepTypesEnums.RECORDED_FLOW.toString())) {
                nodeType = WorkflowNodeDetails.Type.RECORDED;
            }

            WorkflowNodeDetails workflowNodeDetails = new WorkflowNodeDetails(0, data.getUrl(),
                    URLMethods.Method.fromString(data.getMethod()), "", sampleData, nodeType,
                    true, waitTime, 0, 0, data.getRegex(), data.getOtpRefUuid());
            mapNodeIdToWorkflowNodeDetails.put(target, workflowNodeDetails);
        }

        edgeObj = new LoginWorkflowGraphEdge("x"+ (edgeNumber - 2), "3", "x"+ edgeNumber);
        edges.add(edgeObj.toString());

        return new WorkflowTest(0, 0, "", Context.now(), "", Context.now(),
                null, edges, mapNodeIdToWorkflowNodeDetails, WorkflowTest.State.DRAFT);
    }

    public Map<String, Object> generateResponseMap(String payloadStr, Map<String, List<String>> headers) {
        boolean isList = false;

        Map<String, Object> respMap = new HashMap<>();

        if (payloadStr == null) payloadStr = "{}";
        if (payloadStr.startsWith("[")) {
            payloadStr = "{\"json\": "+payloadStr+"}";
            isList = true;
        }

        BasicDBObject payloadObj;
        try {
            payloadObj = BasicDBObject.parse(payloadStr);
        } catch (Exception e) {
            boolean isPostFormData = payloadStr.contains("&") && payloadStr.contains("=");
            if (isPostFormData) {
                String mockUrl = "url?"+ payloadStr; // because getQueryJSON function needs complete url
                payloadObj = RequestTemplate.getQueryJSON(mockUrl);
            } else {
                payloadObj = BasicDBObject.parse("{}");
            }
        }

        Object obj;
        if (isList) {
            obj = payloadObj.get("json");
        } else {
            obj = payloadObj;
        }

        BasicDBObject flattened = JSONUtils.flattenWithDots(obj);


        for (String param: flattened.keySet()) {
            respMap.put(param, flattened.get(param));
        }

        for (String headerName: headers.keySet()) {
            for (String val: headers.get(headerName)) {
                respMap.put(headerName, val);
            }
        }
        return respMap;
    }

    /**
     * Establishes a clean activity context for a test run. Tests start from several flows that run on
     * pooled/reused threads, so we always set explicitly when a summaryId is present and otherwise clear
     * any stale value left behind by a previous task on the same thread.
     */
    public static void setTestRunActivityContext(ObjectId summaryId) {
        if (summaryId != null) {
            Context.activityId.set(summaryId.toHexString());
            Context.activityType.set(Log.ActivityType.TESTING_RUN_RESULT_SUMMARY_ACTIVITY);
        } else {
            clearActivityContext();
        }
    }

    public static void clearActivityContext() {
        Context.activityId.remove();
        Context.activityType.remove();
    }

    public Void startWithLatch(
        List<String> testingRunSubCategories,int accountId,ApiInfo.ApiInfoKey apiInfoKey,
        List<String> messages, ObjectId summaryId, SyncLimit syncLimit, Map<ApiInfoKey, String> apiInfoKeyToHostMap,
        ConcurrentHashMap<String, String> subCategoryEndpointMap, Map<String, TestConfig> testConfigMap,
        List<TestingRunResult.TestLog> testLogs, TestingRun testingRun, CountDownLatch latch, Map<ApiInfoKey, List<String>> apiInfoKeySubcategoryMap) {

        Context.accountId.set(accountId);
        setTestRunActivityContext(summaryId);
        loggerMaker.warnAndAddToDb("Starting test for " + apiInfoKey);
        AtomicBoolean isApiInfoTested = new AtomicBoolean(false);
        try {
            for (String testSubCategory: testingRunSubCategories) {
                if (apiInfoKeySubcategoryMap == null || apiInfoKeySubcategoryMap.get(apiInfoKey).contains(testSubCategory)) {
                    if(shouldContinueTestExecution(summaryId)){
                        insertRecordInKafka(accountId, testSubCategory, apiInfoKey, messages, summaryId, syncLimit, apiInfoKeyToHostMap, subCategoryEndpointMap, testConfigMap, testLogs, testingRun, isApiInfoTested, new AtomicInteger(0), new AtomicInteger(0));
                    }else{
                        loggerMaker.warnAndAddToDb("Test stopped or run time expired for id: " + testingRun.getHexId());
                        break;
                    }
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error while running tests: " + e);
        } finally {
            clearActivityContext();
        }
        if(isApiInfoTested.get()){
            loggerMaker.warnAndAddToDb("API: " + apiInfoKey.toString() + " has been successfully tested");
            dataActor.updateLastTestedField(apiInfoKey.getApiCollectionId(), apiInfoKey.getUrl(), apiInfoKey.getMethod().toString());
        }
        countDownLatch(latch);
        return null;
    }

    public void countDownLatch(CountDownLatch latch) {
        latch.countDown();
        loggerMaker.warnAndAddToDb("DONE FINAL: " + latch.getCount() + " totalTestsCount: " + totalTestsCount.get());
    }

    public static void trim(TestingRunResult testingRunResult) {
        List<GenericTestResult> testResults = testingRunResult.getTestResults();
        int endIdx = testResults.size();
        long currentSize = 0;

        for (int idx=0;idx< testResults.size();idx++) {
            GenericTestResult tr = testResults.get(idx);

            if (tr instanceof MultiExecTestResult) {
                return;
            }

            TestResult testResult = (TestResult) tr;

            String originalMessage = testResult.getOriginalMessage();
            long originalMessageSize = originalMessage == null ? 0 : originalMessage.getBytes().length;

            String message = testResult.getMessage();
            long messageSize = message == null ? 0 : message.getBytes().length;

            currentSize += originalMessageSize + messageSize;

            if (currentSize > acceptableSizeInBytes) {
                endIdx = idx;
                break;
            }
        }

        testResults = testResults.subList(0,endIdx);
        testingRunResult.setTestResults(testResults);
    }

    public void trim(List<TestingRunResult> testingRunResults) {
        for (TestingRunResult testingRunResult: testingRunResults) {
            trim(testingRunResult);
        }
    }

    private void recordTestExecutionMetrics(List<TestResult> testResults) {
        AllMetrics.instance.setTestingTestsExecutedCount(1);
        for (TestResult testResult : testResults) {
            List<String> errors = testResult.getErrors();
            if (errors == null || errors.isEmpty()) {
                AllMetrics.instance.setTestingApiHitSuccessCount(1);
            } else if (TestResult.isApiCallFailure(errors)) {
                AllMetrics.instance.setTestingApiHitFailureCount(1);
            }
        }
    }

    public void insertResultsAndMakeIssues(List<TestingRunResult> testingRunResults, ObjectId testRunResultSummaryId) {
        int resultSize = testingRunResults.size();
        if (resultSize > 0) {
            loggerMaker.infoAndAddToDb("testingRunResults size: " + resultSize);
            trim(testingRunResults);
            TestingRunResult originalTestingRunResultForRerun = TestingConfigurations.getInstance().getTestingRunResultForApiKeyInfo(testingRunResults.get(0).getApiInfoKey(), testingRunResults.get(0).getTestSubType());
            if (originalTestingRunResultForRerun != null) {
                loggerMaker.infoAndAddToDb("Deleting original testingRunResults for rerun after replaced with run TRR_ID: " + originalTestingRunResultForRerun.getHexId());
                /*
                 * delete from vulnerableTestResults as well.
                 * assuming if original was vulnerable, entry will be in VulnerableTestingRunResultDao
                 * for API_INFO_KEY, TEST_RUN_RESULT_SUMMARY_ID, TEST_SUB_TYPE, VulnerableTestingRunResultDao will have
                 * single entry
                 * */
                // Under the new bulk-record flow the delete is folded into rerunDeleteIds and happens
                // server-side, atomically with the insert + issue write - see recordViaBulkApi.
                if (!USE_BULK_RECORD_TESTING_RUN_RESULTS) {
                    dataActor.deleteTestingRunResults(originalTestingRunResultForRerun.getHexId());
                }
            }
            TestingRunResult trr = testingRunResults.get(0);
            trr.setTestRunHexId(trr.getTestRunHexId());
            trr.setTestRunResultSummaryHexId(trr.getTestRunResultSummaryHexId());
            GenericTestResult testRes = trr.getTestResults().get(0);
            if (testRes instanceof TestResult) {
                List<TestResult> list = new ArrayList<>();
                for(GenericTestResult testResult: trr.getTestResults()){
                    list.add((TestResult) testResult);
                }
                trr.setSingleTestResults(list);
                recordTestExecutionMetrics(list);
            } else {
                List<MultiExecTestResult> list = new ArrayList<>();
                for(GenericTestResult testResult: trr.getTestResults()){
                    list.add((MultiExecTestResult) testResult);
                }
                trr.setMultiExecTestResults(list);
            }
            trr.setTestResults(null);
            trr.setTestLogs(null);

            if (USE_BULK_RECORD_TESTING_RUN_RESULTS) {
                recordViaBulkApi(trr, originalTestingRunResultForRerun);
            } else {
                recordViaLegacyFlow(trr, testRes, testingRunResults, testRunResultSummaryId, resultSize);
            }
        }
    }

    private void recordViaLegacyFlow(TestingRunResult trr, GenericTestResult testRes, List<TestingRunResult> testingRunResults,
            ObjectId testRunResultSummaryId, int resultSize) {
        dataActor.insertTestingRunResults(trr);
        loggerMaker.infoAndAddToDb("Inserted testing results");
        dataActor.updateTestResultsCountInTestSummary(testRunResultSummaryId.toHexString(), resultSize);
        loggerMaker.infoAndAddToDb("Updated count in summary");

        TestingIssuesHandler handler = new TestingIssuesHandler();
        boolean triggeredByTestEditor = false;
        try{
            List<GenericTestResult> list = new ArrayList<>();
            list.add(testRes);
            trr.setTestResults(list);
            handler.handleIssuesCreationFromTestingRunResults(testingRunResults, triggeredByTestEditor);
        } catch (Exception e){
            loggerMaker.errorAndAddToDb(e, "Unable to create issues");
        }
    }

    private void recordViaBulkApi(TestingRunResult trr, TestingRunResult originalTestingRunResultForRerun) {
        List<String> rerunDeleteIds = new ArrayList<>();
        if (originalTestingRunResultForRerun != null) {
            rerunDeleteIds.add(originalTestingRunResultForRerun.getHexId());
        }
        dataActor.bulkRecordTestingRunResults(Collections.singletonList(trr), rerunDeleteIds,
                TestingConfigurations.getInstance().getDoNotMarkIssuesAsFixed());
        loggerMaker.infoAndAddToDb("Recorded testing run result via bulk API");
    }

    private Void insertRecordInKafka(int accountId, String testSubCategory, ApiInfo.ApiInfoKey apiInfoKey,
            List<String> messages, ObjectId summaryId, SyncLimit syncLimit, Map<ApiInfoKey, String> apiInfoKeyToHostMap,
            ConcurrentHashMap<String, String> subCategoryEndpointMap, Map<String, TestConfig> testConfigMap,
            List<TestingRunResult.TestLog> testLogs, TestingRun testingRun, AtomicBoolean isApiInfoTested, AtomicInteger totalRecords, AtomicInteger throttleNumber) {
        Context.accountId.set(accountId);
        if (!shouldContinueTestExecution(summaryId)) {
            totalTestsCount.decrementAndGet();
            return null;
        }
        TestConfig testConfig = testConfigMap.get(testSubCategory);
        if (testConfig == null) {
            totalTestsCount.decrementAndGet();
            if(Constants.KAFKA_DEBUG_MODE){
                loggerMaker.infoAndAddToDb("Found testing config null: " + apiInfoKey.toString() + " : " + testSubCategory);
            }
            return null;
        }

        if (!applyRunOnceCheck(apiInfoKey, testConfig, subCategoryEndpointMap, apiInfoKeyToHostMap, testSubCategory)) {
            totalTestsCount.decrementAndGet();
            return null;
        }

        String testSuperType = testConfig.getInfo().getCategory().getName();
        String testSubType = testConfig.getInfo().getSubCategory();

        String failMessage = null;
        TestingRunResult testingRunResult = com.akto.testing.Utils.generateFailedRunResultForMessage(testingRun.getId(), apiInfoKey, testSuperType, testSubType, summaryId, messages, failMessage); 
        if(testingRunResult != null){
            if(Constants.KAFKA_DEBUG_MODE){
                loggerMaker.infoAndAddToDb("Skipping test from producers because: " + failMessage + " apiInfo: " + apiInfoKey.toString());
            }
        }else if (Constants.IS_NEW_TESTING_ENABLED && !currentExecutionFallback){
            // push data to kafka here and inside that call run test new function
            // create an object of TestMessage
            SingleTestPayload singleTestPayload = new SingleTestPayload(
                testingRun.getId(), summaryId, apiInfoKey, testSubType, testLogs, accountId
            );
            if(Constants.KAFKA_DEBUG_MODE){
                loggerMaker.info("Inserting record for apiInfoKey: " + apiInfoKey.toString() + " subcategory: " + testSubType);
            }
            try {
                Producer.pushMessagesToKafka(Arrays.asList(singleTestPayload), totalRecords, throttleNumber);
            } catch (Exception e) {
                loggerMaker.insertImportantTestingLog("Kafka push failed. Error: " + e.getMessage());
                if (accountId == 1764738582) {
                    loggerMaker.errorAndAddToDb(e, "[DEBUG-KAFKA-1764738582] Kafka push failed."
                        + " apiInfoKey: " + apiInfoKey
                        + " | subcategory: " + testSubType
                        + " | summaryId: " + summaryId
                        + " | currentExecutionFallback: " + currentExecutionFallback
                        + " | errorType: " + e.getClass().getName()
                        + " | cause: " + (e.getCause() != null ? e.getCause().getClass().getName() + " - " + e.getCause().getMessage() : "none")
                        + " | producerStatus: " + Producer.getProducerStatus());
                }
                executeLegacyTesting(apiInfoKey, summaryId, messages, testConfig, isApiInfoTested);
                throttleNumber.decrementAndGet();
            }
        }else{ 
            // Use legacy testing approach (either IS_NEW_TESTING_ENABLED is false OR kafkaFallbackMode is true)
            executeLegacyTesting(apiInfoKey, summaryId, messages, testConfig, isApiInfoTested);
            throttleNumber.decrementAndGet();
        }
        totalTestsCount.decrementAndGet();
        return null;
    }

    private static final ExecutorService legacyTestTimeoutExecutor = Executors.newCachedThreadPool();
    private static final int MAX_LEGACY_PER_TEST_TIMEOUT_SECONDS = System.getenv("MAX_LEGACY_PER_TEST_TIMEOUT_SECONDS") != null ? Integer.parseInt(System.getenv("MAX_LEGACY_PER_TEST_TIMEOUT_SECONDS")) : 12 * 60;

    /**
     * Executes legacy testing approach (fallback mode)
     * @return TestingRunResult if test executed, null otherwise
     */
    private TestingRunResult executeLegacyTesting(ApiInfo.ApiInfoKey apiInfoKey, ObjectId summaryId, 
            List<String> messages, TestConfig testConfig, AtomicBoolean isApiInfoTested) {
        
        if(shouldContinueTestExecution(summaryId)){
            TestingConfigurations instance = TestingConfigurations.getInstance();
            String sampleMessage = messages.get(messages.size() - 1);
            int currentAccountId = Context.accountId.get();
            TestingRunResult testingRunResult = null;
            Future<TestingRunResult> future = legacyTestTimeoutExecutor.submit(() -> {
                Context.accountId.set(currentAccountId);
                setTestRunActivityContext(summaryId);
                try {
                    // Per-test list: the run-wide list is shared by every API thread, so persisting it below
                    // threw ConcurrentModificationException under load and the result was dropped.
                    List<TestingRunResult.TestLog> testLogs = new ArrayList<>();
                    TestingRunResult legacyResult = runTestNew(apiInfoKey, summaryId, instance.getTestingUtil(), summaryId, testConfig,
                        instance.getTestingRunConfig(), instance.isDebug(), testLogs, sampleMessage);
                    persistTestLogsToDb(legacyResult != null ? legacyResult.getTestLogs() : null);
                    return legacyResult;
                } finally {
                    clearActivityContext();
                }
            });
            try {
                testingRunResult = future.get(MAX_LEGACY_PER_TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
                loggerMaker.errorAndAddToDb(e, "Legacy test timed out after " + MAX_LEGACY_PER_TEST_TIMEOUT_SECONDS + "s for apiInfoKey: " + apiInfoKey);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Legacy test execution error for apiInfoKey: " + apiInfoKey + " cause: " + e.getCause());
            }
            if (testingRunResult != null) {
                List<String> errorList = testingRunResult.getErrorsList();
                if (errorList == null || !errorList.contains(TestResult.API_CALL_FAILED_ERROR_STRING)) {
                    isApiInfoTested.set(true);
                }
                insertResultsAndMakeIssues(Collections.singletonList(testingRunResult), summaryId);
            }
            return testingRunResult;
        }
        return null;
    }

    /**
     * Persists the per-test transient testLogs (which are @BsonIgnore on TestingRunResult and would
     * otherwise be dropped) into the TESTING logs collection. The current thread's
     * Context.activityId/activityType (TESTING_RUN_RESULT_SUMMARY_ACTIVITY) is expected to be set so each line is scoped to the run summary.
     */
    public void persistTestLogsToDb(List<TestingRunResult.TestLog> testLogs) {
        if (testLogs == null || testLogs.isEmpty()) {
            return;
        }
        for (TestingRunResult.TestLog testLog : testLogs) {
            if (testLog == null || testLog.getMessage() == null) {
                continue;
            }
            if (testLog.getTestLogType() == TestingRunResult.TestLogType.ERROR) {
                loggerMaker.errorAndAddToDb(testLog.getMessage(), LogDb.TESTING);
            } else {
                loggerMaker.infoAndAddToDb(testLog.getMessage(), LogDb.TESTING);
            }
        }
    }

    // Track auth status per test run: if auth fails, kill all remaining tests
    private static final ConcurrentHashMap<String, Boolean> authStatus = new ConcurrentHashMap<>();

    public boolean applyRunOnceCheck(ApiInfoKey apiInfoKey, TestConfig testConfig, ConcurrentHashMap<String, String> subCategoryEndpointMap, Map<ApiInfoKey, String> apiInfoKeyToHostMap, String testSubCategory) {

        if (testConfig.getStrategy() == null || testConfig.getStrategy().getRunOnce() == null) {
            return true;
        }

        String val = subCategoryEndpointMap.get(apiInfoKey.getApiCollectionId() + "_" + testSubCategory);
        if (val == null) {
            subCategoryEndpointMap.put(apiInfoKey.getApiCollectionId() + "_" + testSubCategory, "true");
            return true;
        }
        return false;
    }

    //Set<Integer> deactivatedCollections = UsageMetricCalculator.getDeactivated();

    public TestingRunResult runTestNew(ApiInfo.ApiInfoKey apiInfoKey, ObjectId testRunId, TestingUtil testingUtil,
        ObjectId testRunResultSummaryId, TestConfig testConfig, TestingRunConfig testingRunConfig, boolean debug, List<TestingRunResult.TestLog> testLogs, String message) {
            RawApi rawApi = TestingConfigurations.getInstance().getRawApiMap().get(apiInfoKey);
            if (rawApi == null) {
                rawApi = RawApi.buildFromMessage(message, true);
                TestingConfigurations.getInstance().getRawApiMap().put(apiInfoKey, rawApi);
            }
                     
            TestRoles attackerTestRole = Executor.fetchOrFindAttackerRole();
            AuthMechanism attackerAuthMechanism = null;
            if (attackerTestRole == null) {
                loggerMaker.infoAndAddToDb("ATTACKER_TOKEN_ALL test role not found");
            } else {
                attackerAuthMechanism = attackerTestRole.findMatchingAuthMechanism(rawApi);
            }
            return runTestNew(apiInfoKey, testRunId, testingUtil.getSampleMessageStore(), attackerAuthMechanism, testingUtil.getCustomAuthTypes(), testRunResultSummaryId, testConfig, testingRunConfig, debug, testLogs, rawApi);
    }

    public TestingRunResult runTestNew(ApiInfo.ApiInfoKey apiInfoKey, ObjectId testRunId, SampleMessageStore sampleMessageStore, AuthMechanism attackerAuthMechanism, List<CustomAuthType> customAuthTypes,
                                       ObjectId testRunResultSummaryId, TestConfig testConfig, TestingRunConfig testingRunConfig, boolean debug, List<TestingRunResult.TestLog> testLogs, RawApi rawApi) {
        String testSuperType = testConfig.getInfo().getCategory().getName();
        String testSubType = testConfig.getInfo().getSubCategory();
        Boolean agenticTestingAllowed = testConfig.getInfo().getAgenticTestingAllowed();
        Boolean onlySmartTestingAllowed = testConfig.getInfo().getOnlySmartTestingAllowed();

        // Copilot Studio bots expose a /copilot/conversation endpoint that is a duplicate of the
        // actual bot endpoint we already test. Skip it to avoid redundant test results.
        TestingUtil testingUtil = TestingConfigurations.getInstance().getTestingUtil();
        ApiCollection apiCollection = testingUtil != null
                ? testingUtil.getApiCollectionMap().get(apiInfoKey.getApiCollectionId())
                : null;
        if (apiCollection == null) {
            apiCollection = dataActor.fetchApiCollectionMeta(apiInfoKey.getApiCollectionId());
        }
        if (AgenticUtils.isCopilotBotCollection(apiCollection) &&
                apiInfoKey.getUrl().startsWith(Constants.AKTO_COPILOT_CONVERSATION_URL_PREFIX)) {
            loggerMaker.infoAndAddToDb("Skipping test for Copilot Studio endpoint already covered: " + apiInfoKey);
            return generateFailedRunResultForMessage(testRunId, apiInfoKey, testSuperType, testSubType,
                    testRunResultSummaryId, Collections.singletonList(rawApi.getOriginalMessage()),
                    TestError.SKIPPING_COPILOT_INTERNAL_ENDPOINT.getMessage());
        }

        if (apiCollection != null && apiCollection.getIsOutOfTestingScope()) {
            loggerMaker.infoAndAddToDb("Skipping test for out of scope collection: " + apiInfoKey);
            return generateFailedRunResultForMessage(testRunId, apiInfoKey, testSuperType, testSubType,
                    testRunResultSummaryId, Collections.singletonList(rawApi.getOriginalMessage()),
                    TestError.OUT_OF_TESTING_SCOPE_COLLECTION.getMessage());
        }

        if (testingRunConfig != null && testingRunConfig.getCleanUp()
                && (apiInfoKey.getMethod() == Method.POST || apiInfoKey.getMethod() == Method.PUT)) {
            List<DependencyNode> deleteDependencyNodes = dataActor.findDependencyNodes(
                    apiInfoKey.getApiCollectionId(), apiInfoKey.getUrl(), apiInfoKey.getMethod().name(), "DELETE");
            if (deleteDependencyNodes == null || deleteDependencyNodes.isEmpty()) {
                loggerMaker.infoAndAddToDb("Skipping test on this API, because clean up artifact is missing: " + apiInfoKey);
                return generateFailedRunResultForMessage(testRunId, apiInfoKey, testSuperType, testSubType,
                        testRunResultSummaryId, Collections.singletonList(rawApi.getOriginalMessage()),
                        TestError.NO_RESPECTIVE_DELETE_API.getMessage());
            }
        }

        if(shouldCallClientLayerForSampleData){
            try {
                long start = System.currentTimeMillis();
                String msg = null;
                
                try {
                    msg = clientLayer.fetchLatestSample(apiInfoKey);
                    if(msg == null){
                        loggerMaker.infoAndAddToDb("No fetchLatestSample response found for " + apiInfoKey.toString() + " from testing db layer in runTestNew");
                    }else if (!msg.contains("requestPayload") && privateKey != null) {
                            msg = PayloadEncodeUtil.decryptPacked(msg, privateKey);
                    }
                } catch (JWTVerificationException e) {
                    loggerMaker.errorAndAddToDb(e, "Error while decoding encoded payload in runTestNew: " + e.getMessage());
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Error while fetching sample from testing db layer in runTestNew: " + e.getMessage());
                }
                if (msg != null) {
                    rawApi = RawApi.buildFromMessage(msg, true);
                }
                AllMetrics.instance.setSampleDataFetchLatency(System.currentTimeMillis() - start);
            } catch (Exception e) {
                e.printStackTrace();
                loggerMaker.errorAndAddToDb(e, "Error while fetchLatestSample in runTestNew: " + e.getMessage());
            }
        }
        int startTime = Context.now();

        try {
            boolean isGraphQlPayload = filterGraphQlPayload(rawApi, apiInfoKey);
            if (isGraphQlPayload) testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.INFO, "GraphQL payload found"));
        } catch (Exception e) {
            testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, e.getMessage()));
        }

        FilterNode filterNode = testConfig.getApiSelectionFilters().getNode();
        FilterNode validatorNode = null;
        if (testConfig.getValidation() != null) {
            validatorNode = testConfig.getValidation().getNode();
        }
        ExecutorNode executorNode = testConfig.getExecute().getNode();
        Auth auth = testConfig.getAuth();
        Map<String, List<String>> wordListsMap = testConfig.getWordlists();
        Map<String, Object> varMap = new HashMap<>();
        String severity = testConfig.getInfo().getSeverity();

        for (String key: wordListsMap.keySet()) {
            varMap.put("wordList_" + key, wordListsMap.get(key));
        }

        VariableResolver.resolveWordList(varMap, sampleMessageStore.getSampleDataMap(), apiInfoKey);

        // Add SSRF tracking values to varMap
        if(testRunId != null) {
            varMap.put("testRunId", testRunId.toHexString());
        }
        String dashboardContext = TestingConfigurations.getInstance().getDashboardContext();
        if (dashboardContext != null) {
            varMap.put("dashboardContext", dashboardContext);
        }
        if(testRunResultSummaryId != null) {
            varMap.put("testRunResultSummaryId", testRunResultSummaryId.toHexString());
        }
        varMap.put("accountId", Context.accountId.get());
        if(apiInfoKey != null) {
            varMap.put("apiInfoKey", apiInfoKey.toString());
        }
        if(testSubType != null) {
            varMap.put("testSubType", testSubType);
        }
        if(testSuperType != null) {
            varMap.put("testCategory", testSuperType);
        }
        if(agenticTestingAllowed != null) {
            varMap.put("agenticTestingAllowed", agenticTestingAllowed);
        }
        if(onlySmartTestingAllowed != null){
            varMap.put("onlySmartTestingAllowed", onlySmartTestingAllowed);
        }
        if (testConfig.getContent() != null) {
            varMap.put("yaml_template_content", testConfig.getContent());
        }

        String collectionDescription = apiCollection != null ? apiCollection.getDescription() : null;
        if (!StringUtils.isEmpty(collectionDescription)) {
            String collectionDataContext = extractCollectionDataContext(collectionDescription);
            String collectionEveryPrompt = extractCollectionEveryPrompt(collectionDescription);

            if (!StringUtils.isEmpty(collectionDataContext)) {
                @SuppressWarnings("unchecked")
                List<String> existingContext = (List<String>) varMap.get("wordList_data_context");
                String yamlContext = null;
                if (existingContext != null && !existingContext.isEmpty()) {
                    yamlContext = existingContext.get(0);
                }
                String combinedContext;
                if (yamlContext != null && !yamlContext.isEmpty()) {
                    combinedContext = yamlContext.contains(collectionDataContext)
                            ? yamlContext
                            : yamlContext + "\n\n" + collectionDataContext;
                } else {
                    combinedContext = collectionDataContext;
                }
                varMap.put("wordList_data_context", Collections.singletonList(combinedContext));
            }

            if (!StringUtils.isEmpty(collectionEveryPrompt)) {
                @SuppressWarnings("unchecked")
                List<String> existingEveryPrompt = (List<String>) varMap.get("wordList_every_prompt");
                String yamlEveryPrompt = null;
                if (existingEveryPrompt != null && !existingEveryPrompt.isEmpty()) {
                    yamlEveryPrompt = existingEveryPrompt.get(0);
                }
                String combinedEveryPrompt;
                if (yamlEveryPrompt != null && !yamlEveryPrompt.isEmpty()) {
                    combinedEveryPrompt = yamlEveryPrompt.contains(collectionEveryPrompt)
                            ? yamlEveryPrompt
                            : yamlEveryPrompt + "\n\n" + collectionEveryPrompt;
                } else {
                    combinedEveryPrompt = collectionEveryPrompt;
                }
                varMap.put("wordList_every_prompt", Collections.singletonList(combinedEveryPrompt));
            }
        }

        String testExecutionLogId = UUID.randomUUID().toString();
        
        loggerMaker.infoAndAddToDb("triggering test run for apiInfoKey " + apiInfoKey + "test " + 
            testSubType + " logId " + testExecutionLogId);

        if (testingRunConfig != null && testRunResultSummaryId != null) {
            testingRunConfig.setTestRunResultSummaryId(testRunResultSummaryId);
        }

        com.akto.test_editor.execution.Executor executor = new Executor();
        executor.overrideTestUrl(rawApi, testingRunConfig);
        YamlTestTemplate yamlTestTemplate = new YamlTestTemplate(apiInfoKey,filterNode, validatorNode, executorNode,
                rawApi, varMap, auth, attackerAuthMechanism, testExecutionLogId, testingRunConfig, customAuthTypes, testConfig.getStrategy());
        YamlTestResult testResults = yamlTestTemplate.run(debug, testLogs);
        if (testResults == null || testResults.getTestResults().isEmpty()) {
            List<GenericTestResult> res = new ArrayList<>();
            res.add(new TestResult(null, rawApi.getOriginalMessage(), Collections.singletonList(TestError.SOMETHING_WENT_WRONG.getMessage()), 0, false, TestResult.Confidence.HIGH, null));
            testResults.setTestResults(res);
        }
        int endTime = Context.now();
        boolean templateAllowsAutomated = varMap.containsKey("agenticTestingAllowed") && Boolean.TRUE.equals(varMap.get("agenticTestingAllowed"));
        boolean runAutomatedPentest = TestingConfigurations.getInstance().isRunAutomatedTests() && templateAllowsAutomated;

        boolean vulnerable = false;
        for (GenericTestResult testResult: testResults.getTestResults()) {
            if (testResult == null) continue;
            vulnerable = vulnerable || testResult.isVulnerable();

            // Do not override for smart testing
            if (runAutomatedPentest) {
                continue;
            }
            try {
                testResult.setConfidence(Confidence.valueOf(severity));
            } catch (Exception e){
                testResult.setConfidence(Confidence.HIGH);
            }
            // dynamic severity for tests
            Confidence overConfidence = getConfidenceForTests(testConfig, yamlTestTemplate);
            if (overConfidence != null) {
                testResult.setConfidence(overConfidence);
            }
        }

        List<SingleTypeInfo> singleTypeInfos = new ArrayList<>();

        int confidencePercentage = 100;

        TestingRunResult ret = new TestingRunResult(
            testRunId, apiInfoKey, testSuperType, testSubType ,testResults.getTestResults(),
            vulnerable,singleTypeInfos,confidencePercentage,startTime,
            endTime, testRunResultSummaryId, testResults.getWorkflowTest(), testLogs);
        ret.setAiSummaryTraces(testResults.getAiSummaryTraces());

        Object callbackUuidsObj = varMap.get("random_uuid");
        if (callbackUuidsObj instanceof List) {
            @SuppressWarnings("unchecked")
            List<String> callbackUuids = (List<String>) callbackUuidsObj;
            ret.setCallbackUuids(callbackUuids);
            if (!vulnerable && callbackUuids != null && !callbackUuids.isEmpty()) {
                ret.setCallbackCheckPending(true);
            }
        }

        if (testingRunConfig!=null && testingRunConfig.getCleanUp()) {
            try {
                loggerMaker.warnAndAddToDb("Initiating the cleanUp for apiInfoKey " + apiInfoKey + "test " + testSubType + " logId " + testExecutionLogId);
                cleanUpTestArtifacts(Collections.singletonList(ret), apiInfoKey, sampleMessageStore, testingRunConfig);
            } catch(Exception e){
                loggerMaker.errorAndAddToDb(e, "Error while cleaning up test artifacts: " + e.getMessage());
            }
        }

        return ret;
    }

    private Map<ApiInfoKey, List<ApiInfoKey>> cleanUpTestArtifacts(List<TestingRunResult> testingRunResults, ApiInfoKey apiInfoKey, SampleMessageStore sampleMessageStore, TestingRunConfig testingRunConfig) {
        loggerMaker.warnAndAddToDb("cleanUpTestArtifacts starting for apiInfoKey: " + apiInfoKey);
        Map<ApiInfoKey, List<ApiInfoKey>> cleanedUpRequests = new HashMap<>();

        for (TestingRunResult trr: testingRunResults) {

            for(GenericTestResult gtr: trr.getTestResults()) {                
                for(String message: gtr.getResponses()) {
                    if (message != null) {
                        String formattedMessage = null;
                        try {
                            formattedMessage = com.akto.runtime.utils.Utils.convertToSampleMessage(message);
                        } catch (Exception e) {
                            loggerMaker.errorAndAddToDb("cleanUpTestArtifacts: Error while formatting message: " + e.getMessage());
                        }
                        if (formattedMessage == null) {
                            continue;
                        }
                        RawApi rawApiToBeReplayed = RawApi.buildFromMessage(formattedMessage, true);
                        if (rawApiToBeReplayed.getResponse().getStatusCode() >= 300) {
                            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts rawApiToBeReplayed status code invalid: " + rawApiToBeReplayed.getResponse().getStatusCode());
                            continue;
                        }
                        loggerMaker.warnAndAddToDb("cleanUpTestArtifacts rawApiToBeReplayed url will be " + apiInfoKey.getUrl() + " collectionId " + apiInfoKey.getApiCollectionId() + " method " + apiInfoKey.getMethod().name());
                        switch (apiInfoKey.getMethod()) {
                            case POST:
                            case PUT:
                                // TODO: Handle cases where the delete API does not have the delete method
                                List<DependencyNode> children = dataActor.findDependencyNodes(apiInfoKey.getApiCollectionId(), apiInfoKey.getUrl(), apiInfoKey.getMethod().name(), "DELETE");

                                loggerMaker.infoAndAddToDb("cleanUpTestArtifacts findDependencyNodes returned " + (children != null ? children.size() : 0) + " nodes");
                                if (children != null && !children.isEmpty()) {
                                    for(DependencyNode node: children) {
                                        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts the node will be - urlResp: " + node.getUrlResp() 
                                                    + " | methodResp: " + node.getMethodResp() 
                                                    + " | urlReq: " + node.getUrlReq() 
                                                    + " | methodReq: " + node.getMethodReq() 
                                                    + " | paramInfos: " + node.getParamInfos()
                                                    + " | isArrayResponse: " + node.isArrayResponse());


                                        Map<String, Set<Object>> valuesMap = Build.getValuesMap(rawApiToBeReplayed.getResponse());
                                        Map<String, Set<Object>> requestBodyValuesMap = Build.getRequestValuesMap(rawApiToBeReplayed.getRequest());
                                        String requestUrl = rawApiToBeReplayed.getRequest().getUrl();

                                        ApiInfoKey cleanUpApiInfoKey = new ApiInfoKey(Integer.valueOf(node.getApiCollectionIdReq()), node.getUrlReq(), Method.valueOf(node.getMethodReq()));
                                        List<String> samples = sampleMessageStore.getSampleDataMap().get(cleanUpApiInfoKey);

                                        if (samples == null || samples.isEmpty()) {
                                            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts fetching samples for cleanup endpoint");
                                            List<ApiInfoKey> keyList = new ArrayList<>();
                                            keyList.add(cleanUpApiInfoKey);
                                            Map<ApiInfoKey, List<String>> cleanupSampleMap =
                                                    sampleMessageStore.fetchSampleMessagesIntoNewMap(keyList);
                                            samples = cleanupSampleMap.get(cleanUpApiInfoKey);
                                        }

                                        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts samples count: " + (samples != null ? samples.size() : 0));

                                        if (samples == null || samples.isEmpty()) {
                                            loggerMaker.infoAndAddToDb(String.format("cleanUpTestArtifacts samples not found for: %s %s %s", node.getApiCollectionIdReq(), node.getUrlReq(), node.getMethodReq()));
                                            continue;
                                        }

                                        String sampleMessage = samples.get(0);
                                        boolean arrayCleanupHandled = false;

                                        if (node.isArrayResponse()) {
                                            String responseBody = rawApiToBeReplayed.getResponse().getBody();
                                            List<BasicDBObject> arrayElements = extractResponseArrayElements(responseBody);
                                            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts the array elements will be " + arrayElements);

                                            if (arrayElements.isEmpty()) {
                                                String trimmedResponse = responseBody != null ? responseBody.trim() : "";
                                                if (trimmedResponse.startsWith("[")) {
                                                    loggerMaker.infoAndAddToDb("cleanUpTestArtifacts array response is empty, skipping cleanup");
                                                    arrayCleanupHandled = true;
                                                } else {
                                                    loggerMaker.warnAndAddToDb("cleanUpTestArtifacts isArrayResponse=true but response is not an array, falling back to single-delete");
                                                }
                                            } else {
                                                int totalElements = arrayElements.size();
                                                loggerMaker.infoAndAddToDb("cleanUpTestArtifacts array cleanup starting for " + totalElements + " elements");
                                                for (int i = 0; i < totalElements; i++) {
                                                    BasicDBObject element = arrayElements.get(i);
                                                    Map<String, Set<Object>> elementValuesMap = JSONUtils.flatten(element);
                                                    RawApi nextApi = RawApi.buildFromMessage(sampleMessage, true);
                                                    List<KVPair> kvPairs = new ArrayList<>();

                                                    if (!buildKvPairsFromParamInfos(node.getParamInfos(), elementValuesMap, requestBodyValuesMap, requestUrl, kvPairs)) {
                                                        loggerMaker.warnAndAddToDb("cleanUpTestArtifacts array cleanup iteration " + (i + 1) + "/" + totalElements + " skipped: unable to extract all param values");
                                                        continue;
                                                    }

                                                    loggerMaker.infoAndAddToDb("cleanUpTestArtifacts array cleanup iteration " + (i + 1) + "/" + totalElements + " kvPairs: " + kvPairs);
                                                    ReplaceDetail replaceDetail = new ReplaceDetail(apiInfoKey.getApiCollectionId(), apiInfoKey.getUrl(), apiInfoKey.getMethod().name(), kvPairs);
                                                    executeCleanupDelete(nextApi, replaceDetail, apiInfoKey, cleanUpApiInfoKey, testingRunConfig, cleanedUpRequests);
                                                }
                                                arrayCleanupHandled = true;
                                            }
                                        }

                                        if (!arrayCleanupHandled) {
                                            RawApi nextApi = RawApi.buildFromMessage(sampleMessage, true);
                                            List<KVPair> kvPairs = new ArrayList<>();

                                            if (!buildKvPairsFromParamInfos(node.getParamInfos(), valuesMap, requestBodyValuesMap, requestUrl, kvPairs)) {
                                                loggerMaker.infoAndAddToDb(String.format("cleanUpTestArtifacts unable to replace all values in dependency node %s %s %s", node.getApiCollectionIdReq(), node.getUrlReq(), node.getMethodReq()));
                                                continue;
                                            }

                                            ReplaceDetail replaceDetail = new ReplaceDetail(apiInfoKey.getApiCollectionId(), apiInfoKey.getUrl(), apiInfoKey.getMethod().name(), kvPairs);
                                            executeCleanupDelete(nextApi, replaceDetail, apiInfoKey, cleanUpApiInfoKey, testingRunConfig, cleanedUpRequests);
                                        }
                                    }
                                } else {
                                    loggerMaker.infoAndAddToDb(String.format(
                                            "cleanUpTestArtifacts: dependency nodes not found for %s %s %s %s",
                                            String.valueOf(apiInfoKey.getApiCollectionId()), apiInfoKey.getUrl(),
                                            apiInfoKey.getMethod().name(), "POST"));
                                }

                                break;
                            // TODO: implement for other methods
                            case PATCH:

                                break;
                            case DELETE:

                                break;

                            case GET:    
                            default:
                                break;
                        }
                    }
                }
            }
        }        

        return cleanedUpRequests;
    }

    public Confidence getConfidenceForTests(TestConfig testConfig, YamlTestTemplate template) {
        Confidence someConfidence = null;
        if (testConfig.getDynamicSeverityList() != null) {
            for (SeverityParserResult temp : testConfig.getDynamicSeverityList()) {
                if (temp.getCheck() != null) {
                    FilterNode filterNode = temp.getCheck().getNode();
                    template.setFilterNode(filterNode);
                    boolean res = template.filter();
                    if (res) {
                        try {
                            return Confidence.valueOf(temp.getSeverity());
                        } catch (Exception e) {
                        }
                    }
                } else {
                    /*
                     * Default value has no check condition.
                     */
                    someConfidence = Confidence.valueOf(temp.getSeverity());
                }
            }
        }
        return someConfidence;
    }

    private boolean prefetchAuthWithRetry(TestRoles testRole, RawApi rawApi, int maxAttempts) {
        AuthMechanism authMechanism = testRole.findMatchingAuthMechanism(rawApi);

        if (authMechanism == null) {
            return true; // No auth mechanism, no prefetch needed
        }

        String authType = authMechanism.getType();

        // Handle digest authentication
        if (LoginFlowEnums.AuthMechanismTypes.DIGEST_AUTH.toString().equalsIgnoreCase(authType)) {
            return true; // Digest auth doesn't require prefetch - works directly via DigestAuthParam.addAuthTokens()
        }

        if (LoginFlowEnums.AuthMechanismTypes.COPILOT_OAUTH.toString().equalsIgnoreCase(authType)) {
            return true; // Copilot OAuth doesn't require prefetch - works directly via CopilotOAuthAuthParam.addAuthTokens()
        }

        if (!LoginFlowEnums.AuthMechanismTypes.LOGIN_REQUEST.toString().equalsIgnoreCase(authType)) {
            return true; // Not a login request type, no prefetch needed
        }
        
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                loggerMaker.infoAndAddToDb("Attempt " + attempt + ": Prefetching auth for role " + testRole.getName(), LogDb.TESTING);
                
                LoginFlowResponse response = executeLoginFlow(authMechanism, null);
                
                if (response.getSuccess()) {
                    loggerMaker.infoAndAddToDb("Attempt " + attempt + ": Auth prefetch succeeded", LogDb.TESTING);
                    return true;
                }
                
                loggerMaker.errorAndAddToDb("Attempt " + attempt + ": Auth prefetch failed - " + response.getError(), LogDb.TESTING);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("Attempt " + attempt + ": Exception during auth prefetch - " + e.getMessage(), LogDb.TESTING);
            }
            
            // Wait 10s before retry (unless last attempt)
            if (attempt < maxAttempts) {
                try {
                    loggerMaker.infoAndAddToDb("Waiting 10 seconds before retry...", LogDb.TESTING);
                    Thread.sleep(10000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        
        return false;
    }

    private static boolean isCategoryMcp(String name) {
        if (name == null) return false;
        return name.toUpperCase().startsWith("MCP");
    }

    private static boolean isCategoryAgentic(String name) {
        if (name == null) return false;
        // covers both AGENT_ (e.g. AGENT_GOAL_HIJACK) and AGENTIC_ (e.g. AGENTIC_SUPPLY_CHAIN)
        return name.toUpperCase().startsWith("AGENT");
    }

    private List<String> filterSubCategoriesByCollectionType(TestingRun testingRun, List<String> subCategories, Map<String, TestConfig> testConfigMap) {
        if (subCategories == null || subCategories.isEmpty()) {
            return subCategories;
        }

        GlobalEnums.CONTEXT_SOURCE contextSource = testingRun.getContextSource();
        if (contextSource == null) {
            // contextSource not set — no filtering, run all tests
            return subCategories;
        }

        boolean isMcpRun = contextSource == GlobalEnums.CONTEXT_SOURCE.MCP;
        boolean isGenAiRun = contextSource == GlobalEnums.CONTEXT_SOURCE.GEN_AI || contextSource == GlobalEnums.CONTEXT_SOURCE.AGENTIC;

        loggerMaker.infoAndAddToDb("Category filter - contextSource: " + contextSource + ", MCP run: " + isMcpRun + ", GenAI run: " + isGenAiRun);

        List<String> filtered = new ArrayList<>();
        for (String subCat : subCategories) {
            TestConfig config = testConfigMap.get(subCat);
            if (config == null || config.getInfo() == null || config.getInfo().getCategory() == null) {
                // no config loaded — fall back to test ID prefix
                String upper = subCat.toUpperCase();
                if (upper.startsWith("MCP") && !isMcpRun) continue;
                if (upper.startsWith("AGENT") && !isGenAiRun) continue;
                filtered.add(subCat);
                continue;
            }

            // check both name and shortName: category name can be AGENT_GOAL_HIJACK or AGENTIC_SUPPLY_CHAIN
            String categoryName = config.getInfo().getCategory().getName();
            String shortName = config.getInfo().getCategory().getShortName();
            boolean isMcpTest = isCategoryMcp(categoryName) || isCategoryMcp(shortName);
            boolean isAgenticTest = isCategoryAgentic(categoryName) || isCategoryAgentic(shortName);

            if (isMcpTest && !isMcpRun) {
                loggerMaker.debugInfoAddToDb("Skipping MCP test " + subCat + " (category: " + categoryName + "): contextSource is " + contextSource);
                continue;
            }
            if (isAgenticTest && !isGenAiRun) {
                loggerMaker.debugInfoAddToDb("Skipping Agentic test " + subCat + " (category: " + categoryName + "): contextSource is " + contextSource);
                continue;
            }
            filtered.add(subCat);
        }

        loggerMaker.infoAndAddToDb("Category filter: " + subCategories.size() + " -> " + filtered.size() + " subcategories after contextSource check");
        return filtered;
    }

    public boolean filterGraphQlPayload(RawApi rawApi, ApiInfo.ApiInfoKey apiInfoKey) throws Exception {

        String url = apiInfoKey.getUrl();
        if (!url.toLowerCase().contains("graphql") || (!url.toLowerCase().contains("query") && !url.toLowerCase().contains("mutation"))) {
            return false;
        }

        String queryName;

        try {
            String []split;
            if(url.contains("query")) {
                split = apiInfoKey.getUrl().split("query/");
            } else{
                split = apiInfoKey.getUrl().split("mutation/");
            }
            if (split.length < 2) {
                return false;
            }
            String queryStr = split[1];

            String []querySplit = queryStr.split("/");
            if (querySplit.length < 2) {
                return false;
            }
            queryName = querySplit[0];
        } catch (Exception e) {
            throw new Exception("Error while getting queryString");
        }

        ObjectMapper m = new ObjectMapper();
        String updatedBody, updatedRespBody;
        try {
            Object obj = JSON.parse(rawApi.getRequest().getBody());
            List<Object> objList = Arrays.asList((Object[])obj);

            Object respObj = JSON.parse(rawApi.getResponse().getBody());
            List<Object> respObjList = Arrays.asList((Object[])respObj);

            if (objList.size() != respObjList.size()) {
                return false;
            }
            int index = 0;

            List<Object> updatedObjList = new ArrayList<>();
            for (int i = 0; i < objList.size(); i++) {
                Map<String,Object> mapValues = m.convertValue(objList.get(i), Map.class);
                if (mapValues.get("operationName").toString().equalsIgnoreCase(queryName)) {
                    updatedObjList.add(objList.get(i));
                    index = i;
                    break;
                }
            }
            updatedBody = gson.toJson(updatedObjList);

            List<Object> updatedRespObjList = new ArrayList<>();
            updatedRespObjList.add(respObjList.get(index));
            updatedRespBody = gson.toJson(updatedRespObjList);

            Map<String, Object> json = gson.fromJson(rawApi.getOriginalMessage(), Map.class);
            json.put("requestPayload", updatedBody);
            json.put("responsePayload", updatedRespBody);
            rawApi.setOriginalMessage(gson.toJson(json));

            rawApi.getRequest().setBody(updatedBody);
            rawApi.getResponse().setBody(updatedRespBody);
            return true;
        } catch (Exception e) {
            throw new Exception("Error while modifying graphQL payload");
        }
    }

    private static final String EVERY_PROMPT_MARKER = "every_prompt:";

    private static String extractCollectionDataContext(String collectionDescription) {
        if (StringUtils.isEmpty(collectionDescription)) {
            return "";
        }
        int markerIndex = indexOfEveryPromptMarker(collectionDescription);
        if (markerIndex < 0) {
            return collectionDescription.trim();
        }
        return collectionDescription.substring(0, markerIndex).trim();
    }

    private static String extractCollectionEveryPrompt(String collectionDescription) {
        if (StringUtils.isEmpty(collectionDescription)) {
            return "";
        }
        int markerIndex = indexOfEveryPromptMarker(collectionDescription);
        if (markerIndex < 0) {
            return "";
        }
        return collectionDescription.substring(markerIndex + EVERY_PROMPT_MARKER.length()).trim();
    }

    private static int indexOfEveryPromptMarker(String collectionDescription) {
        return collectionDescription.toLowerCase().indexOf(EVERY_PROMPT_MARKER);
    }

    private static Object extractValueFromRequestUrlPath(String requestUrl, String urlPathIndex) {
        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts extracted from request URL path: " + requestUrl + " = " + urlPathIndex);
        if (requestUrl == null || requestUrl.isEmpty() || urlPathIndex == null || urlPathIndex.isEmpty()) {
            return null;
        }
        try {
            String[] urlSegments = requestUrl.split("/");
            int index = Integer.parseInt(urlPathIndex);
            if (index >= 0 && index < urlSegments.length) {
                return urlSegments[index];
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    private static List<BasicDBObject> extractResponseArrayElements(String body) {
        List<BasicDBObject> elements = new ArrayList<>();
        if (body == null || body.trim().isEmpty()) {
            return elements;
        }

        String trimmedBody = body.trim();
        BasicDBList arrayList = null;

        try {
            if (trimmedBody.startsWith("[")) {
                BasicDBObject wrapped = BasicDBObject.parse("{\"json\": " + trimmedBody + "}");
                Object jsonVal = wrapped.get("json");
                if (jsonVal instanceof BasicDBList) {
                    arrayList = (BasicDBList) jsonVal;
                }
            } else if (trimmedBody.startsWith("{")) {
                BasicDBObject obj = BasicDBObject.parse(trimmedBody);
                Object jsonVal = obj.get("json");
                if (jsonVal instanceof BasicDBList) {
                    arrayList = (BasicDBList) jsonVal;
                }
            }
        } catch (Exception e) {
            return elements;
        }

        if (arrayList == null) {
            return elements;
        }

        for (Object elem : arrayList) {
            if (elem instanceof BasicDBObject) {
                elements.add((BasicDBObject) elem);
            }
        }
        return elements;
    }

    private static boolean buildKvPairsFromParamInfos(
            List<ParamInfo> paramInfos,
            Map<String, Set<Object>> responseValuesMap,
            Map<String, Set<Object>> requestBodyValuesMap,
            String requestUrl,
            List<KVPair> outKvPairs) {
        for (ParamInfo paramInfo : paramInfos) {
            if (paramInfo.isHeader()) continue;

            Object valueExtracted = null;
            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts the paramInfo will be: " + paramInfo.getResponseParam() + " = " + valueExtracted);

            if (paramInfo.getResponseBody() != null && !paramInfo.getResponseBody().isEmpty()) {
                Set<Object> valuesFromRequestBody = requestBodyValuesMap.get(paramInfo.getResponseBody());
                if (valuesFromRequestBody != null && !valuesFromRequestBody.isEmpty()) {
                    valueExtracted = valuesFromRequestBody.iterator().next();
                    loggerMaker.infoAndAddToDb("cleanUpTestArtifacts extracted from request body: " + paramInfo.getResponseBody() + " = " + valueExtracted);
                }
            } else if (paramInfo.getResponseUrlPath() != null && !paramInfo.getResponseUrlPath().isEmpty()) {
                valueExtracted = extractValueFromRequestUrlPath(requestUrl, paramInfo.getResponseUrlPath());
                if (valueExtracted != null) {
                    loggerMaker.infoAndAddToDb("cleanUpTestArtifacts extracted from request URL path: " + paramInfo.getResponseUrlPath() + " = " + valueExtracted);
                }
            } else {
                Set<Object> valuesFromResponse = responseValuesMap.get(paramInfo.getResponseParam());
                if (valuesFromResponse != null && !valuesFromResponse.isEmpty()) {
                    valueExtracted = valuesFromResponse.iterator().next();
                    loggerMaker.infoAndAddToDb("cleanUpTestArtifacts extracted from response: " + paramInfo.getResponseParam() + " = " + valueExtracted);
                }
            }

            if (valueExtracted == null) {
                loggerMaker.warnAndAddToDb("cleanUpTestArtifacts unable to extract value for paramInfo: " + paramInfo.getRequestParam());
                return false;
            }

            KVPair.KVType type = valueExtracted instanceof Integer ? KVPair.KVType.INTEGER : KVPair.KVType.STRING;
            KVPair kvPair = new KVPair(paramInfo.getRequestParam(), valueExtracted.toString(), false, paramInfo.isUrlParam(), type);
            loggerMaker.warnAndAddToDb("cleanUpTestArtifacts kvPair created - key: " + kvPair.getKey() + " | value: " + kvPair.getValue());
            outKvPairs.add(kvPair);
        }
        return true;
    }

    private static boolean  executeCleanupDelete(
            RawApi nextApi,
            ReplaceDetail replaceDetail,
            ApiInfoKey apiInfoKey,
            ApiInfoKey cleanUpApiInfoKey,
            TestingRunConfig testingRunConfig,
            Map<ApiInfoKey, List<ApiInfoKey>> cleanedUpRequests) {
        if (testingRunConfig != null && StringUtils.isNotBlank(testingRunConfig.getTestRoleId())) {
            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts overriding auth with test role: " + testingRunConfig.getTestRoleId());
            try {
                TestRoles role = Executor.fetchOrFindTestRole(testingRunConfig.getTestRoleId(), true);
                loggerMaker.infoAndAddToDb("cleanUpTestArtifacts role fetched: " + (role != null ? "YES" : "NULL"));
                if (role != null) {
                    String endpointLogicalGroupId = role.getEndpointLogicalGroupIdHexId();
                    EndpointLogicalGroup endpointLogicalGroup = dataActor.fetchEndpointLogicalGroupById(endpointLogicalGroupId);
                    if (endpointLogicalGroup != null && endpointLogicalGroup.getTestingEndpoints() != null && endpointLogicalGroup.getTestingEndpoints().containsApi(apiInfoKey)) {
                        if (Executor.modifyAuthTokenInRawApi(role, nextApi) == null) {
                            loggerMaker.infoAndAddToDb("Default auth mechanism absent");
                        }
                    }
                } else {
                    loggerMaker.infoAndAddToDb("Test role not found, using sample auth");
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "cleanUpTestArtifacts auth override failed: " + e.getMessage());
            }
        }

        modifyRequest(nextApi.getRequest(), replaceDetail);
        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: ====REQUEST====");
        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: REQUEST: " + nextApi.getRequest().getMethod() + " " + nextApi.getRequest().getUrl() + "?" + nextApi.getRequest().getQueryParams());
        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: REQUEST headers: " + nextApi.getRequest().getHeaders());
        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: REQUEST body: " + nextApi.getRequest().getBody());
        loggerMaker.warnAndAddToDb("cleanUpTestArtifacts final URL after replacement: " + nextApi.getRequest().getUrl());
        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: REQUEST: " + nextApi.getRequest().getMethod() + " " + nextApi.getRequest().getUrl());
        loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: ====RESPONSE====");

        try {
            OriginalHttpResponse nextResponse = ApiExecutor.sendRequest(nextApi.getRequest(), true, testingRunConfig, false, new ArrayList<>());
            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: RESPONSE headers: " + nextApi.getResponse().getHeaders());
            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: RESPONSE body: " + nextResponse.getBody());
            loggerMaker.infoAndAddToDb("cleanUpTestArtifacts: RESPONSE status code: " + nextResponse.getStatusCode());
            loggerMaker.warnAndAddToDb("cleanUpTestArtifacts: RESPONSE status: " + nextResponse.getStatusCode());

            if (nextResponse.getStatusCode() < 300) {
                if (cleanedUpRequests.get(apiInfoKey) != null) {
                    cleanedUpRequests.get(apiInfoKey).add(cleanUpApiInfoKey);
                } else {
                    cleanedUpRequests.put(apiInfoKey, Arrays.asList(cleanUpApiInfoKey));
                }
                return true;
            }
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.errorAndAddToDb(e, "cleanUpTestArtifacts: exception in sending api request for cleanup" + e.getMessage());
        }
        return false;
    }

}
