package com.akto.test_editor.execution;

import com.akto.agent.AgentClient;
import com.akto.billing.UsageMetricUtils;

import com.akto.dao.billing.OrganizationsDao;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


import com.akto.dao.context.Context;
import com.akto.dao.testing.TestRolesDao;
import com.akto.dto.ApiInfo;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.CustomAuthType;
import com.akto.dto.HttpResponseParams;
import com.akto.dto.OriginalHttpResponse;
import com.akto.dto.RawApi;
import com.akto.dto.testing.*;
import com.akto.testing.*;
import com.akto.testing.kafka_utils.TestingConfigurations;
import com.akto.testing.smart_testing.SmartTestingInputs;
import com.akto.util.enums.LoginFlowEnums.AuthMechanismTypes;
import com.akto.dto.api_workflow.Graph;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.test_editor.*;
import com.akto.dto.testing.TestResult.Confidence;
import com.akto.dto.testing.TestResult.TestError;
import com.akto.dto.type.KeyTypes;
import com.akto.gpt.handlers.gpt_prompts.TestExecutorModifier;
import com.akto.jsonrpc.McpToolDescriptionsRegistry;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.mcp.McpJsonRpcModel;
import com.akto.mcp.McpRequestResponseUtils;
import com.akto.rules.TestPlugin;
import com.akto.test_editor.TestingUtilsSingleton;
import com.akto.test_editor.Utils;
import com.akto.test_editor.filter.data_operands_impl.ValidationResult;
import com.akto.util.Constants;
import com.akto.util.CookieTransformer;
import com.akto.util.HttpRequestResponseUtils;
import com.akto.util.JSONUtils;
import com.akto.util.modifier.JWTPayloadReplacer;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;

import org.json.JSONArray;
import org.json.JSONObject;
import com.mongodb.BasicDBObject;
import static com.akto.test_editor.Utils.bodyValuesUnchanged;
import static com.akto.test_editor.Utils.headerValuesUnchanged;
import static com.akto.runtime.utils.Utils.convertOriginalReqRespToString;
import static com.akto.testing.Utils.compareWithOriginalResponse;
import static com.akto.runtime.utils.Utils.parseCookie;


import org.apache.commons.lang3.StringUtils;
import org.bson.types.ObjectId;

import com.akto.util.McpSseEndpointHelper;
import com.akto.agent.AutomatedAgenticTestExecutor;
import com.akto.agent.PentestExecutionResult;
import com.akto.dto.testing.AiSummaryEntry;
import com.akto.testing.ApiExecutorUtil;
import com.akto.testing.smart_testing.SmartTestingRun;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.apache.commons.lang3.math.NumberUtils;


public class Executor {

    private static final LoggerMaker loggerMaker = new LoggerMaker(Executor.class, LogDb.TESTING);

    public final String _HOST = "host";
    private final AgentClient agentClient = new AgentClient(
        Constants.AGENT_BASE_URL
    );
    // smart testing's client, created on first use only: runs without smart testing never load it
    private static final class SmartTesting {
        private static final AutomatedAgenticTestExecutor CLIENT = new AutomatedAgenticTestExecutor();
        // the engine shares this container's memory with the JVM: capping its concurrent tests caps its memory
        // ponytail: default not load-tested; tune with SMART_TESTING_MAX_CONCURRENT
        private static final Semaphore SLOTS = new Semaphore(Math.max(1, NumberUtils.toInt(System.getenv("SMART_TESTING_MAX_CONCURRENT"), 4)), true);
    }

    // one call to smart testing, waiting for a free slot; interrupted while waiting = no result (the template's verdict stands)
    private static PentestExecutionResult withSmartTestingSlot(Supplier<PentestExecutionResult> call) {
        try {
            SmartTesting.SLOTS.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new PentestExecutionResult(Collections.emptyList(), null);
        }
        try {
            return call.get();
        } finally {
            SmartTesting.SLOTS.release();
        }
    }


    public static void modifyRawApiUsingTestRole(String logId, TestingRunConfig testingRunConfig, RawApi sampleRawApi, ApiInfo.ApiInfoKey apiInfoKey){
        if (testingRunConfig != null && StringUtils.isNotBlank(testingRunConfig.getTestRoleId())) {
            TestRoles role = fetchOrFindTestRole(testingRunConfig.getTestRoleId(), true);
            if (role != null) {
                EndpointLogicalGroup endpointLogicalGroup = role.fetchEndpointLogicalGroup();
                if (endpointLogicalGroup != null && endpointLogicalGroup.getTestingEndpoints() != null  && endpointLogicalGroup.getTestingEndpoints().containsApi(apiInfoKey)) {
                    synchronized(role) {
                        loggerMaker.debugAndAddToDb("attempting to override auth " + logId, LogDb.TESTING);
                        if (modifyAuthTokenInRawApi(role, sampleRawApi) == null) {
                            loggerMaker.debugAndAddToDb("Default auth mechanism absent: " + logId, LogDb.TESTING);
                        }
                    }
                } else {
                    loggerMaker.debugAndAddToDb("Endpoint didn't satisfy endpoint condition for testRole" + logId, LogDb.TESTING);
                }
            } else {
                String reason = "Test role has been deleted";
                loggerMaker.debugAndAddToDb(reason + ", going ahead with sample auth", LogDb.TESTING);
            }
        }
    }

    public YamlTestResult execute(ExecutorNode node, RawApi rawApi, Map<String, Object> varMap, String logId,
                                  AuthMechanism authMechanism, FilterNode validatorNode, ApiInfo.ApiInfoKey apiInfoKey, TestingRunConfig testingRunConfig,
                                  List<CustomAuthType> customAuthTypes, boolean debug, List<TestingRunResult.TestLog> testLogs,
                                  Memory memory) {
        List<GenericTestResult> result = new ArrayList<>();

        ExecutionListBuilder executionListBuilder = new ExecutionListBuilder();
        List<ExecutorNode> executorNodes = new ArrayList<>();
        ExecutionOrderResp executionOrderResp = executionListBuilder.parseExecuteOperations(node, executorNodes);

        boolean followRedirect = executionOrderResp.getFollowRedirect();
        
        TestResult invalidExecutionResult = new TestResult(null, rawApi.getOriginalMessage(), Collections.singletonList(TestError.INVALID_EXECUTION_BLOCK.getMessage()), 0, false, TestResult.Confidence.HIGH, null);
        YamlTestResult yamlTestResult;
        WorkflowTest workflowTest = null;
        if (node.getChildNodes().size() < 2) {
            testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, "executor child nodes is less than 2, returning empty execution result"));
            loggerMaker.errorAndAddToDb("executor child nodes is less than 2, returning empty execution result " + logId, LogDb.TESTING);
            /*
             * Do not store messages in case the execution block is invalid.
             */
            invalidExecutionResult.setOriginalMessage(null);
            result.add(invalidExecutionResult);
            yamlTestResult = new YamlTestResult(result, workflowTest);
            return yamlTestResult;
        }

        List<String> error_messages = new ArrayList<>();

        ModifyExecutionOrderResp modifyExecutionOrderResp = executionListBuilder.modifyExecutionFlow(executorNodes, varMap);

        Map<ApiInfo.ApiInfoKey, List<String>> newSampleDataMap = new HashMap<>();
        Map<String, Object> resolved = VariableResolver.resolveDynamicWordList(varMap, apiInfoKey, newSampleDataMap);
        varMap.clear();
        varMap.putAll(resolved);

        if (modifyExecutionOrderResp.getError() != null) {
            error_messages.add(modifyExecutionOrderResp.getError());
            testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, modifyExecutionOrderResp.getError()));
            invalidExecutionResult = new TestResult(null, rawApi.getOriginalMessage(), error_messages, 0, false, TestResult.Confidence.HIGH, null);
            result.add(invalidExecutionResult);
            yamlTestResult = new YamlTestResult(result, workflowTest);
            return yamlTestResult;
        }
        executorNodes = modifyExecutionOrderResp.getExecutorNodes();

        ExecutorNode reqNodes = node.getChildNodes().get(1);
        OriginalHttpResponse testResponse;
        RawApi origRawApi = rawApi.copy();
        RawApi sampleRawApi = rawApi.copy();
        if (reqNodes.getChildNodes() == null || reqNodes.getChildNodes().size() == 0) {
            result.add(invalidExecutionResult);
            yamlTestResult = new YamlTestResult(result, workflowTest);
            return yamlTestResult;
        }

        // new role being updated here without using modify_header {normal role replace here}
        modifyRawApiUsingTestRole(logId, testingRunConfig, sampleRawApi, apiInfoKey);
        origRawApi = sampleRawApi.copy();

        boolean requestSent = false;
        boolean onlySmartTestingAllowed = varMap.containsKey("onlySmartTestingAllowed") && Boolean.TRUE.equals(varMap.get("onlySmartTestingAllowed"));
        // smart testing (as in mini-testing): only when the run turns it on and the template allows it
        boolean templateAllowsAutomated = varMap.containsKey("agenticTestingAllowed") && Boolean.TRUE.equals(varMap.get("agenticTestingAllowed"));
        SmartTestingRun smartTesting = SmartTestingRun.current();
        boolean runAutomatedPentest = smartTesting.isOn() && templateAllowsAutomated;
        List<AiSummaryEntry> aiSummaryTraces = null;

        boolean allowAllCombinations = executionListBuilder.isAllowAllCombinations();

        String executionType = node.getChildNodes().get(0).getValues().toString();
        boolean isParallelExecution = executionType.equals("parallel");
        if (!runAutomatedPentest && (executionType.equals("multiple") || executionType.equals("graph") || isParallelExecution) && !onlySmartTestingAllowed) {
            if (executionType.equals("graph")) {
                List<ApiInfo.ApiInfoKey> apiInfoKeys = new ArrayList<>();
                apiInfoKeys.add(apiInfoKey);
                memory = new Memory(apiInfoKeys, new HashMap<>());
                memory.setTestingRunConfig(testingRunConfig);
                memory.setLogId(logId);
            }
            workflowTest = buildWorkflowGraph(reqNodes, sampleRawApi, authMechanism, customAuthTypes, apiInfoKey, varMap, validatorNode);
            result.add(triggerMultiExecution(workflowTest, authMechanism, customAuthTypes, apiInfoKey, varMap, validatorNode, debug, testLogs, memory, allowAllCombinations, isParallelExecution));
            yamlTestResult = new YamlTestResult(result, workflowTest);
            
            return yamlTestResult;
        }

        if (!runAutomatedPentest && executionType.equals("passive") && !onlySmartTestingAllowed) {
            ExecutionResult attempt = new ExecutionResult(true, "", rawApi.getRequest(), rawApi.getResponse());
            TestResult res = validate(attempt, sampleRawApi, varMap, logId, validatorNode, apiInfoKey);
            if (res != null) {
                /*
                 * Since the original message and test message are same, saving only one.
                 * Being set as message in the getter later.
                 */
                res.setOriginalMessage("");
                result.add(res);
            }
            yamlTestResult = new YamlTestResult(result, workflowTest);
            return yamlTestResult;
        }

        List<RawApi> testRawApis = new ArrayList<>();
        testRawApis.add(sampleRawApi.copy());
        ExecutorAlgorithm executorAlgorithm = new ExecutorAlgorithm(sampleRawApi, varMap, authMechanism, customAuthTypes, allowAllCombinations);
        Map<Integer, ExecuteAlgoObj> algoMap = new HashMap<>();
        ExecutorSingleRequest singleReq = executorAlgorithm.execute(executorNodes, 0, algoMap, testRawApis, false, 0, apiInfoKey);
        
        if (!singleReq.getSuccess()) {
            testRawApis = new ArrayList<>();
            error_messages.add(singleReq.getErrMsg());
        }

        boolean vulnerable = false;
        // Smart testing module: every attempt the template marks vulnerable is verified as it is found. A rejected
        // one is marked not vulnerable and the remaining payloads are still sent.
        boolean verifyFindings = smartTesting.isOn() && smartTesting.getSkipReason() == null;
        String verificationSubType = varMap.containsKey("testSubType") ? varMap.get("testSubType").toString() : "unknown";
        RawApi verificationBaseline = null;
        String smartTestingSkipReason = null;

        if (runAutomatedPentest && smartTesting.getSkipReason() != null) {
            // no model, models unreadable or engine down: skipped visibly instead of sent and reported as not vulnerable
            smartTestingSkipReason = smartTesting.getSkipReason();
            smartTesting.countTest(false, true);
        } else if (runAutomatedPentest) {
            String testSubType = varMap.containsKey("testSubType") ? varMap.get("testSubType").toString() : "unknown";
            RawApi preparedForPentest = prepareForSmartTesting(origRawApi, testingRunConfig);
            String testingRunResultSummaryIdHex = testingRunConfig != null && testingRunConfig.getTestRunResultSummaryId() != null
                    ? testingRunConfig.getTestRunResultSummaryId().toHexString() : null;
            // tells smart testing which run this call belongs to, so the dashboard can show it live
            Map<String, Object> runContext = AutomatedAgenticTestExecutor.runContext(testingRunResultSummaryIdHex,
                    apiInfoKey != null ? apiInfoKey.getApiCollectionId() : null,
                    apiInfoKey != null && apiInfoKey.getMethod() != null ? apiInfoKey.getMethod().name() : null,
                    apiInfoKey != null ? apiInfoKey.getUrl() : null);
            Map<String, Object> inputs = SmartTestingInputs.forTest(testSubType, smartTesting.getAgentModels());
            PentestExecutionResult pentestResult = withSmartTestingSlot(() ->
                    SmartTesting.CLIENT.executeAgenticTest(preparedForPentest, testSubType, smartTesting.getCustomPrompt(),
                            smartTesting.getSmartAgent(), runContext, inputs));
            List<TestResult> automatedAgenticResults = pentestResult.getTestResults();
            aiSummaryTraces = pentestResult.getAiSummaryTraces();
            smartTestingSkipReason = pentestResult.getSkipReason();
            if (automatedAgenticResults != null && !automatedAgenticResults.isEmpty()) {
                requestSent = true;
                String originalMessage = origRawApi.getOriginalMessage();
                for (TestResult tr : automatedAgenticResults) {
                    tr.setOriginalMessage(originalMessage);
                    vulnerable = vulnerable || tr.getVulnerable();
                }
                result.addAll(automatedAgenticResults);
                TestResult last = automatedAgenticResults.get(automatedAgenticResults.size() - 1);
                loggerMaker.infoAndAddToDb("Smart test " + testSubType + " on " + apiInfoKey + ": vulnerable=" + vulnerable
                        + ", confidence=" + last.getConfidence() + ", attempts=" + automatedAgenticResults.size(), LogDb.TESTING);
            } else {
                loggerMaker.infoAndAddToDb("Smart test " + testSubType + " on " + apiInfoKey + ": skipped"
                        + (smartTestingSkipReason != null ? " (" + smartTestingSkipReason + ")" : " (no result from smart testing)"), LogDb.TESTING);
            }
            smartTesting.countTest(vulnerable, automatedAgenticResults == null || automatedAgenticResults.isEmpty());
        } else if (onlySmartTestingAllowed) {
            // do not execute normal testing
            loggerMaker.infoAndAddToDb("Skipping normal testing as only smart testing is allowed", LogDb.TESTING);
        } else {
            for (RawApi testReq: testRawApis) {
                if (executorNodes.size() > 0 && testReq.equals(origRawApi)) {
                    continue;
                }
                if (vulnerable) { //todo: introduce a flag stopAtFirstMatch
                    break;
                }
                try {
                    // follow redirects = true for now
                    TestResult res = null;
                    if (AgentClient.isRawApiValidForAgenticTest(testReq)) {
                        // execute agentic test here
                        res = agentClient.executeAgenticTest(testReq, apiInfoKey.getApiCollectionId());
                    }else{
                        String url = testReq.getRequest().getUrl();
                        if (url.contains("sampl-aktol-1exannwybqov-67928726")) {
                            try {
                                URI uri = new URI(url);
                                String newUrl = "https://vulnerable-server.akto.io" + uri.getPath();
                                testReq.getRequest().setUrl(newUrl);
                            } catch (Exception e) {
                                // TODO: handle exception
                            }
                        }
                        List<String> contentType = origRawApi.getRequest().getHeaders().getOrDefault("content-type", new ArrayList<>());
                        String contentTypeString = "";
                        if(!contentType.isEmpty()){
                            contentTypeString = contentType.get(0);
                        }
                        if(!contentTypeString.isEmpty() && (contentTypeString.contains(HttpRequestResponseUtils.SOAP) || contentTypeString.contains(HttpRequestResponseUtils.XML))){
                            // since we are storing a map for original raw payload, we need original raw url and method to float to api executor
                            // we are adding custom header here and when sending request we will remove them
                            testReq.getRequest().getHeaders().put("x-akto-original-url", Collections.singletonList(origRawApi.getRequest().getUrl()));
                            testReq.getRequest().getHeaders().put("x-akto-original-method", Collections.singletonList(origRawApi.getRequest().getMethod()));
                        }

                        // Add SSE endpoint header for MCP collections
                        McpSseEndpointHelper.addSseEndpointHeader(testReq.getRequest(), apiInfoKey.getApiCollectionId());

                        testResponse = ApiExecutor.sendRequest(testReq.getRequest(), followRedirect, testingRunConfig, debug, testLogs, Utils.SKIP_SSRF_CHECK, false);
                        requestSent = true;
                        ExecutionResult attempt = new ExecutionResult(singleReq.getSuccess(), singleReq.getErrMsg(), testReq.getRequest(), testResponse);
                        res = validate(attempt, sampleRawApi, varMap, logId, validatorNode, apiInfoKey);
                        if (res != null && res.getVulnerable() && verifyFindings) {
                            // its own try: a failed verification never loses the template's finding
                            try {
                                if (verificationBaseline == null) {
                                    verificationBaseline = prepareForSmartTesting(origRawApi, testingRunConfig);
                                }
                                // sendRequest already ran the pre-request script on this request
                                RawApi vulnerableAttempt = new RawApi(testReq.getRequest(), testResponse, null);
                                RawApi baseline = verificationBaseline;
                                Map<String, Object> inputs = SmartTestingInputs.forTest(verificationSubType, smartTesting.getAgentModels());
                                PentestExecutionResult verification = withSmartTestingSlot(() -> SmartTesting.CLIENT.verifyFinding(
                                        baseline, vulnerableAttempt, verificationSubType, smartTesting.getSmartAgent(), inputs));
                                List<TestResult> verdicts = verification.getTestResults();
                                if (verdicts != null && !verdicts.isEmpty()) {
                                    boolean confirmed = verdicts.get(verdicts.size() - 1).getVulnerable();
                                    res.setVulnerable(confirmed);
                                    aiSummaryTraces = verification.getAiSummaryTraces();
                                    loggerMaker.infoAndAddToDb("Smart testing verified " + verificationSubType + " on " + apiInfoKey + ": "
                                            + (confirmed ? "confirmed" : "rejected, marked not vulnerable"), LogDb.TESTING);
                                    smartTesting.countVerification();
                                } else {
                                    // couldn't judge it (down, timed out, skipped): the template's verdict stands
                                    loggerMaker.infoAndAddToDb("Smart testing could not verify " + verificationSubType + " on " + apiInfoKey
                                            + ": the template's result stands", LogDb.TESTING);
                                }
                            } catch (Exception e) {
                                loggerMaker.errorAndAddToDb("Smart testing verification failed for " + verificationSubType + " on " + apiInfoKey
                                        + ", the template's result stands: " + e.getMessage(), LogDb.TESTING);
                            }
                        }
                    }
                    if (res != null) {
                        result.add(res);
                        vulnerable = res.getVulnerable();
                    }

                } catch(Exception e) {
                    testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, "Error executing test request: " + e.getMessage()));
                    error_messages.add("Error executing test request: " + e.getMessage());
                    loggerMaker.errorAndAddToDb("Error executing test request " + logId + " " + e.getMessage());
                }
            }
        }
        
        if(result.isEmpty()){
            String message = rawApi.getOriginalMessage();
            if(requestSent){
                error_messages.add(TestError.API_REQUEST_FAILED.getMessage());
            } else if (smartTestingSkipReason != null && !smartTestingSkipReason.isEmpty()) {
                error_messages.add("Smart testing skipped: " + smartTestingSkipReason);
            } else {
                error_messages.add(TestError.NO_API_REQUEST.getMessage());
                /*
                 * In case no API requests are created,
                 * do not store the original message
                 */
                message = "";
            }
            result.add(new TestResult(null, message, error_messages, 0, false, TestResult.Confidence.HIGH, null));
        }

        yamlTestResult = new YamlTestResult(result, workflowTest);
        yamlTestResult.setAiSummaryTraces(withSmartTestingNote(aiSummaryTraces, smartTesting.getNote(), runAutomatedPentest));

        return yamlTestResult;
    }

    // a smart test's steps start with the run's note (e.g. agent files that could not be read), so it is seen on the result
    static List<AiSummaryEntry> withSmartTestingNote(List<AiSummaryEntry> traces, String note, boolean smartTest) {
        if (!smartTest || note == null) {
            return traces;
        }
        List<AiSummaryEntry> out = new ArrayList<>();
        out.add(new AiSummaryEntry("observation", null, note));
        if (traces != null) {
            out.addAll(traces);
        }
        return out;
    }

    // what smart testing receives as the captured request: the run's auth hash and advanced settings applied, as
    // sendRequest would apply them to a normal test request
    private static RawApi prepareForSmartTesting(RawApi rawApi, TestingRunConfig testingRunConfig) {
        if (rawApi == null) {
            return null;
        }
        RawApi prepared = rawApi.copy();
        if (testingRunConfig == null || prepared.getRequest() == null) {
            return rawApi;
        }
        ApiExecutorUtil.calculateHashAndAddAuth(prepared.getRequest(), testingRunConfig);
        ApiExecutor.applyAdvancedSettings(prepared.getRequest(), testingRunConfig);
        return prepared;
    }

    public void overrideTestUrl(RawApi rawApi, TestingRunConfig testingRunConfig) {
        try {
            String url = "";
            List<String> originalHostHeaders = rawApi.getRequest().getHeaders().getOrDefault(_HOST, new ArrayList<>());
            if (!originalHostHeaders.isEmpty() && testingRunConfig != null
                && !StringUtils.isEmpty(testingRunConfig.getOverriddenTestAppUrl())) {

                Pattern pattern = Pattern.compile("\\$\\{[^}]*\\}");
                Matcher matcher = pattern.matcher(testingRunConfig.getOverriddenTestAppUrl());
                if (matcher.find()) {
                    String match = matcher.group(0);
                    match = match.substring(2, match.length());
                    match = match.substring(0, match.length() - 1);
                    String[] params = match.split("\\+");
                    for (int i = 0; i < params.length; i++) {
                        url += resolveParam(params[i], rawApi);
                    }
                    testingRunConfig.setOverriddenTestAppUrl(url);
                } else {
                    url = testingRunConfig.getOverriddenTestAppUrl();
                }

                String newUrl = ApiExecutor.replacePathFromConfig(rawApi.getRequest().getUrl(), testingRunConfig);
                URI uri = new URI(newUrl);
                String host = uri.getHost();
                if (uri.getPort() != -1) {
                    host += ":" + uri.getPort();
                }
                rawApi.getRequest().getHeaders().put(_HOST, Collections.singletonList(host));
                rawApi.getRequest().setUrl(newUrl);

            }

        } catch (Exception e) {
            //testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, "unable to update host header for overridden test URL"));
            loggerMaker.errorAndAddToDb(e,"unable to update host header for overridden test URL",
                    LogDb.TESTING);
        }
    }

    public String resolveParam(String param, RawApi rawApi) {
        param = param.trim();
        String[] params = param.split("\\.");

        if (params.length == 1) {
            return params[0];
        }

        String key = params[params.length - 1];
        String val = rawApi.getRequest().getHeaders().get(key).get(0);
        return val;
    }

    public WorkflowTest buildWorkflowGraph(ExecutorNode reqNodes, RawApi rawApi, AuthMechanism authMechanism,
        List<CustomAuthType> customAuthTypes, ApiInfo.ApiInfoKey apiInfoKey, Map<String, Object> varMap, FilterNode validatorNode) {

            return convertToWorkflowGraph(reqNodes, rawApi, authMechanism, customAuthTypes, apiInfoKey, varMap, validatorNode);
        }

    public MultiExecTestResult triggerMultiExecution(WorkflowTest workflowTest, AuthMechanism authMechanism,
        List<CustomAuthType> customAuthTypes, ApiInfo.ApiInfoKey apiInfoKey, Map<String, Object> varMap, FilterNode validatorNode, boolean debug, List<TestingRunResult.TestLog> testLogs, Memory memory, boolean allowAllCombinations, boolean isParallelExecution) {
        
        ApiWorkflowExecutor apiWorkflowExecutor = new ApiWorkflowExecutor();
        Graph graph = new Graph();
        graph.buildGraph(workflowTest);
        int id = Context.now();
        List<String> executionOrder = new ArrayList<>();
        WorkflowTestResult workflowTestResult = new WorkflowTestResult(id, workflowTest.getId(), new HashMap<>(), null, null);
        String executionType = isParallelExecution ? "parallel" : "conditional";
        GraphExecutorRequest graphExecutorRequest = new GraphExecutorRequest(graph, graph.getNode("x1"), workflowTest, null, null, varMap, executionType, workflowTestResult, new HashMap<>(), executionOrder);
        GraphExecutorResult graphExecutorResult = apiWorkflowExecutor.init(graphExecutorRequest, debug, testLogs, memory, allowAllCombinations);
        return new MultiExecTestResult(graphExecutorResult.getWorkflowTestResult().getNodeResultMap(), graphExecutorResult.getVulnerable(), Confidence.HIGH, graphExecutorRequest.getExecutionOrder());
    }

    public WorkflowTest convertToWorkflowGraph(ExecutorNode reqNodes, RawApi rawApi, AuthMechanism authMechanism, 
        List<CustomAuthType> customAuthTypes, ApiInfo.ApiInfoKey apiInfoKey, Map<String, Object> varMap, FilterNode validatorNode) {

        ObjectMapper m = new ObjectMapper();
        String source, target;
        List<String> edges = new ArrayList<>();
        int edgeNumber = 1;
        LoginWorkflowGraphEdge edgeObj;
        Map<String,WorkflowNodeDetails> mapNodeIdToWorkflowNodeDetails = new HashMap<>();

        for (ExecutorNode reqNode: reqNodes.getChildNodes()) {

            source = "x"+ edgeNumber;

            String testId = null;
            try {
                Map<String,Object> mapValues = m.convertValue(reqNode.getValues(), Map.class);
                testId = (String) mapValues.get("test_name");
            } catch (Exception e) {
                try {
                    List<Object> listValues = (List<Object>) reqNode.getValues();
                    for (int i = 0; i < listValues.size(); i++) {
                        Map<String,Object> mapValues = m.convertValue(listValues.get(i), Map.class);
                        testId = (String) mapValues.get("test_name");
                        if (testId != null) {
                            break;
                        }
                    }
                } catch (Exception er) {
                    // TODO: handle exception
                }
                // TODO: handle exception
            }

            String successNodeId = reqNode.fetchConditionalString("success");
            String failureNodeId = reqNode.fetchConditionalString("failure");
            String waitInSecondsStr = reqNode.fetchConditionalString("wait");
            int waitInSeconds = 0;
            try {
                waitInSeconds = Integer.parseInt(waitInSecondsStr);
            } catch (Exception e) {
            }

            if (testId != null) {
                JSONObject json = new JSONObject() ;
                json.put("method", rawApi.getRequest().getMethod());
                json.put("requestPayload", rawApi.getRequest().getBody());
                json.put("path", rawApi.getRequest().getUrl());
                json.put("requestHeaders", rawApi.getRequest().getHeaders().toString());
                json.put("type", "");
                
                YamlNodeDetails yamlNodeDetails = new YamlNodeDetails(testId, null, reqNode, customAuthTypes, authMechanism, rawApi, apiInfoKey, rawApi.getOriginalMessage(), successNodeId, failureNodeId, waitInSeconds);
                mapNodeIdToWorkflowNodeDetails.put(source, yamlNodeDetails);
            } else {
                YamlNodeDetails yamlNodeDetails = new YamlNodeDetails(null, validatorNode, reqNode, customAuthTypes, authMechanism, rawApi, apiInfoKey, rawApi.getOriginalMessage(), successNodeId, failureNodeId, waitInSeconds);
                mapNodeIdToWorkflowNodeDetails.put(source, yamlNodeDetails);
            }

            target = successNodeId;
            if (edgeNumber != reqNodes.getChildNodes().size()) {
                if (target == null || target.equals("vulnerable") || target.equals("exit")) {
                    target = com.akto.testing.workflow_node_executor.Utils.evaluateNextNodeId(source);
                }
                edgeObj = new LoginWorkflowGraphEdge(source, target, target);
                edges.add(edgeObj.toString());
            } else {
                edgeObj = new LoginWorkflowGraphEdge(source, "terminal", "terminal");
                edges.add(edgeObj.toString());
            }
            target = failureNodeId;
            if (target != null && !target.equals("vulnerable") && !target.equals("exit")) {
                edgeObj = new LoginWorkflowGraphEdge(source, target, target);
                edges.add(edgeObj.toString());
            }

            edgeNumber++;

        }

        return new WorkflowTest(Context.now(), apiInfoKey.getApiCollectionId(), "", Context.now(), "", Context.now(),
                null, edges, mapNodeIdToWorkflowNodeDetails, WorkflowTest.State.DRAFT);
    }

    public TestResult validate(ExecutionResult attempt, RawApi rawApi, Map<String, Object> varMap, String logId, FilterNode validatorNode, ApiInfo.ApiInfoKey apiInfoKey) {
        if (attempt == null || attempt.getResponse() == null) {
            return null;
        }

        String msg = convertOriginalReqRespToString(attempt.getRequest(), attempt.getResponse());
        RawApi testRawApi = new RawApi(attempt.getRequest(), attempt.getResponse(), msg);
        ValidationResult vulnerable = TestPlugin.validateValidator(validatorNode, rawApi, testRawApi , apiInfoKey, varMap, logId);
        if (vulnerable.getIsValid()) {
            loggerMaker.debugAndAddToDb("found vulnerable " + logId);
        }
        double percentageMatch = 0;
        if (rawApi.getResponse() != null && testRawApi.getResponse() != null) {
            percentageMatch = compareWithOriginalResponse(
                rawApi.getResponse().getBody(), testRawApi.getResponse().getBody(), new HashMap<>()
            );
        }
        TestResult testResult = new TestResult(
                msg, rawApi.getOriginalMessage(), new ArrayList<>(), percentageMatch, vulnerable.getIsValid(), TestResult.Confidence.HIGH, null
        );
        testResult.setValidationReason(vulnerable.getValidationReason());

        return testResult;
    }
    private List<BasicDBObject> parseGeneratedKeyValues(BasicDBObject generatedData, String operationType, Object value) {
        List<BasicDBObject> generatedOperationKeyValuePairs = new ArrayList<>();
        if (generatedData.containsKey(operationType)) {
            Object generatedValue = generatedData.get(operationType);
            parseGeneratedValueRecursively(generatedValue, generatedOperationKeyValuePairs, value, null);
        } else {
            loggerMaker.errorAndAddToDb("operation " + operationType + " not found in generated response");
        }
        return generatedOperationKeyValuePairs;
    }

    private void parseGeneratedValueRecursively(Object obj, List<BasicDBObject> result, Object value, String parentKey) {
        if (obj instanceof JSONObject) {
            JSONObject jsonObject = (JSONObject) obj;
            for (String key : jsonObject.keySet()) {
                Object nestedValue = jsonObject.get(key);
                parseGeneratedValueRecursively(nestedValue, result, value, key);
            }
        } else if (obj instanceof JSONArray) {
            JSONArray jsonArray = (JSONArray) obj;
            for (int i = 0; i < jsonArray.length(); i++) {
                Object arrayElement = jsonArray.get(i);
                parseGeneratedValueRecursively(arrayElement, result, value, null);
            }
        } else if (obj instanceof String) {
            String generatedValue = obj.toString();
            result.add(new BasicDBObject(parentKey, generatedValue));
        } else {
            // For other types, add the key-value pair directly
            result.add(new BasicDBObject(parentKey, obj.toString()));
        }
    }

    public ExecutorSingleOperationResp invokeOperation(String operationType, Object key, Object value, RawApi rawApi,
            Map<String, Object> varMap, AuthMechanism authMechanism, List<CustomAuthType> customAuthTypes,
            ApiInfo.ApiInfoKey apiInfoKey) {
        List<BasicDBObject> generatedOperationKeyValuePairs = new ArrayList<>();
        try {
            int accountId = Context.accountId.get();
            FeatureAccess featureAccess = UsageMetricUtils.getFeatureAccessSaas(accountId, TestExecutorModifier._AKTO_GPT_AI);
            // FeatureAccess featureAccess = FeatureAccess.fullAccess;
            if (featureAccess.getIsGranted()) {

                if (McpRequestResponseUtils.isMcpRequest(rawApi)) {
                    McpJsonRpcModel mcpModel = JSONUtils.fromJson(rawApi.getRequest().getBody(), McpJsonRpcModel.class);
                    if (mcpModel != null && mcpModel.getParams() != null) {
                        String toolName = mcpModel.getParams().getName();
                        if (toolName != null && !toolName.isEmpty()) {
                            String toolDescription = McpToolDescriptionsRegistry.get(toolName);
                            String operationTypeLower = operationType.toLowerCase();
                            String operationContext = "Tool: " + toolName  + "\nParam under test: " + key + "\nTest intent: " + value;
                            if (toolDescription != null && !toolDescription.isEmpty()) {
                                operationContext += "\nDescription: " + toolDescription;
                            }
                            BasicDBObject queryData = new BasicDBObject();
                            queryData.put(TestExecutorModifier._REQUEST, com.akto.test_editor.Utils.buildRequestIHttpFormat(rawApi));
                            queryData.put(TestExecutorModifier._TOOL_CONTEXT, operationContext);
                            queryData.put(TestExecutorModifier._OPERATION, operationTypeLower + ": " + value);
                            BasicDBObject generatedData = new TestExecutorModifier().handle(queryData);
                            generatedOperationKeyValuePairs = parseGeneratedKeyValues(generatedData, operationTypeLower, value);
                        }
                    }
                }

                String request = Utils.buildRequestIHttpFormat(rawApi);

                String operationPrompt = "";

                boolean isMagicContext = false;
                // for $magic_context - no request is passed as context.
                if (key.equals(Utils.MAGIC_CONTEXT)) {
                    operationPrompt = value.toString();
                    isMagicContext = true;
                } else if (key.toString().startsWith(Utils.MAGIC_CONTEXT)) {
                    operationPrompt = key.toString().replace(Utils.MAGIC_CONTEXT, "").trim();
                    isMagicContext = true;
                }

                if (!isMagicContext) {
                    if (key.equals(Utils._MAGIC)) {
                        operationPrompt = value.toString();
                    } else if (key.toString().startsWith(Utils._MAGIC)) {
                        operationPrompt = key.toString().replace(Utils._MAGIC, "").trim();
                    }
                }

                if (!operationPrompt.isEmpty()) {
                    String operationTypeLower = operationType.toLowerCase();
                    String operation = operationTypeLower + ": " + operationPrompt;

                    BasicDBObject queryData = new BasicDBObject();
                    if (!isMagicContext) {
                        queryData.put(TestExecutorModifier._REQUEST, request);
                    }
                    queryData.put(TestExecutorModifier._OPERATION, operation);
                    BasicDBObject generatedData = new TestExecutorModifier().handle(queryData);
                    // now as the prompt handles operation type too, we need to parse the generated data for the operation type
                    generatedOperationKeyValuePairs = parseGeneratedKeyValues(generatedData, operationTypeLower, value);
                }
            }

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error invoking operation " + operationType + " " + e.getMessage());
        }

        boolean isMcpRequest = TestingUtilsSingleton.getInstance().isMcpRequest(apiInfoKey, rawApi);
        try {
            if (generatedOperationKeyValuePairs != null && !generatedOperationKeyValuePairs.isEmpty()) {
                ExecutorSingleOperationResp resp = new ExecutorSingleOperationResp(false, "AI generated operation key value pairs, executing them");
                for (BasicDBObject generatedPair : generatedOperationKeyValuePairs) {
                    String generatedKey = generatedPair.keySet().iterator().next();
                    Object generatedValue = generatedPair.get(generatedKey);
                    resp = runOperation(operationType, rawApi, generatedKey, generatedValue, varMap, authMechanism, customAuthTypes, apiInfoKey, isMcpRequest);
                }
                return resp;
            }

            

            ExecutorSingleOperationResp resp = runOperation(operationType, rawApi, key, value, varMap, authMechanism, customAuthTypes, apiInfoKey, isMcpRequest);
            return resp;
        } catch (Exception e) {
            return new ExecutorSingleOperationResp(false, "error executing executor operation " + e.getMessage());
        }
    }

    private static boolean removeAuthIfNotChanged(RawApi originalRawApi, RawApi testRawApi, String authMechanismHeaderKey, List<CustomAuthType> customAuthTypes) {
        boolean removed = false;
        // find set of all headers and body params that didn't change
        Map<String, List<String>> originalRequestHeaders = originalRawApi.fetchReqHeaders();
        Map<String, List<String>> testRequestHeaders = testRawApi.fetchReqHeaders();
        Set<String> unchangedHeaders = headerValuesUnchanged(originalRequestHeaders, testRequestHeaders);

        String originalJsonRequestBody = originalRawApi.getRequest().getJsonRequestBody();
        String testJsonRequestBody = testRawApi.getRequest().getJsonRequestBody();
        Set<String> unchangedBodyKeys = bodyValuesUnchanged(originalJsonRequestBody, testJsonRequestBody);

        // then loop over custom auth types and hardcoded auth mechanism to see if any auth token hasn't changed
        List<String> authHeaders = new ArrayList<>();
        List<String> authBodyParams = new ArrayList<>();

        for (CustomAuthType customAuthType : customAuthTypes) {
            List<String> customAuthTypeHeaderKeys = customAuthType.getHeaderKeys();
            authHeaders.addAll(customAuthTypeHeaderKeys);

            List<String> customAuthTypePayloadKeys = customAuthType.getPayloadKeys();
            authBodyParams.addAll(customAuthTypePayloadKeys);
        }

        authHeaders.add(authMechanismHeaderKey);

        for (String headerAuthKey: authHeaders) {
            if (unchangedHeaders.contains(headerAuthKey)) {
                removed = Operations.deleteHeader(testRawApi, headerAuthKey).getErrMsg().isEmpty() || removed;
            }
        }

        for (String payloadAuthKey: authBodyParams) {
            if (unchangedBodyKeys.contains(payloadAuthKey)) {
                removed = Operations.deleteBodyParam(testRawApi, payloadAuthKey).getErrMsg().isEmpty() || removed;
            }
        }

        return removed;
    }

    private static boolean removeCustomAuth(RawApi rawApi, List<CustomAuthType> customAuthTypes) {
        boolean removed = false;

        for (CustomAuthType customAuthType : customAuthTypes) {
            List<String> customAuthTypeHeaderKeys = customAuthType.getHeaderKeys();
            for (String headerAuthKey: customAuthTypeHeaderKeys) {
                removed = Operations.deleteHeader(rawApi, headerAuthKey).getErrMsg().isEmpty() || removed;
            }
            List<String> customAuthTypePayloadKeys = customAuthType.getPayloadKeys();
            for (String payloadAuthKey: customAuthTypePayloadKeys) {
                removed = Operations.deleteBodyParam(rawApi, payloadAuthKey).getErrMsg().isEmpty() || removed;
            }
        }
        return removed;
    }

    // Add support to also update the URL ID 
    // use case for an ai agent.
    public synchronized static ExecutorSingleOperationResp modifyAuthTokenInRawApi(TestRoles testRole, RawApi rawApi) {
        AuthMechanism authMechanismForRole = testRole.findMatchingAuthMechanism(rawApi);

        if (authMechanismForRole == null) {
            return null;
        }
        
        List<AuthParam> authParamList = authMechanismForRole.getAuthParams();
        
        if (authParamList.isEmpty()) {
            return null;
        }
        
        boolean eligibleForCachedToken = AuthMechanismTypes.LOGIN_REQUEST.toString().equalsIgnoreCase(authMechanismForRole.getType()) || AuthMechanismTypes.SAMPLE_DATA.toString().equalsIgnoreCase(authMechanismForRole.getType());
        boolean shouldCalculateNewToken = eligibleForCachedToken && authMechanismForRole.isCacheExpired();

        if (shouldCalculateNewToken) {
            try {
                LoginFlowResponse loginFlowResponse= new LoginFlowResponse();
                loggerMaker.infoAndAddToDb("trying to fetch token of step builder type for role " + testRole.getName() + " at time: " + Context.now() , LogDb.TESTING);
                loginFlowResponse = TestExecutor.executeLoginFlow(authMechanismForRole, null, testRole.getName());
                if (!loginFlowResponse.getSuccess())
                    throw new Exception(loginFlowResponse.getError());
            } catch (Exception e) {
                return new ExecutorSingleOperationResp(false, "Failed to replace roles_access_context: " + e.getMessage());
            }
        }

        if (AuthMechanismTypes.SAMPLE_DATA.toString().equalsIgnoreCase(authMechanismForRole.getType())) {

            String latestSample = "";
            int latestTimestamp = -1;
            for (Map.Entry<ApiInfoKey, List<String>> entry: TestingConfigurations.getInstance().getTestingUtil().getSampleMessageStore().getSampleDataMap().entrySet()) {
                try {
                    if (entry.getValue().size() > 0) {
                        String thisSample = entry.getValue().get(entry.getValue().size() - 1);
                        int thisTimestamp = Integer.parseInt(BasicDBObject.parse(thisSample).getString("time", "0"));
                        if (thisTimestamp > latestTimestamp) {
                            latestSample = thisSample;
                            latestTimestamp = thisTimestamp;
                        }
                    }                
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "SAMPLE_DATA: Error parsing sample data for sample_data test auth mechanism " + testRole.getName() + ": " + e.getMessage());
                }
            }

            if (latestSample.isEmpty()) 
                return new ExecutorSingleOperationResp(false, "SAMPLE_DATA: Couldn't find a sample message to replace auth token");

            Map<String, Object> valuesMap = new HashMap<>();
            try {
                HttpResponseParams httpResponseParams = com.akto.runtime.utils.Utils.parseKafkaMessage(latestSample);
                String[] urlParts = httpResponseParams.getRequestParams().getURL().split("\\?");
                String queryParams = urlParts.length > 1 ? urlParts[1] : null;
                com.akto.testing.Utils.populateValuesMap(valuesMap, httpResponseParams.getRequestParams().getPayload(), "x1", httpResponseParams.getRequestParams().getHeaders(), true, queryParams);
                com.akto.testing.Utils.populateValuesMap(valuesMap, httpResponseParams.getPayload(), "x1", httpResponseParams.getHeaders(), false, null);

            } catch (Exception e) {
                return new ExecutorSingleOperationResp(false, "SAMPLE_DATA: Unable to populate values map");

            }
            
            List<AuthParam> calculatedAuthParams = new ArrayList<>();
            for (AuthParam authParam : authParamList) {
                String key = authParam.getKey();
                String value;
                try {
                    value = com.akto.testing.workflow_node_executor.Utils.executeCode(authParam.getValue(), valuesMap, false);
                    if (value == null) {
                        return new ExecutorSingleOperationResp(false, "SAMPLE_DATA: Unable to find value for key: " + key);
                    }
                    calculatedAuthParams.add(new HardcodedAuthParam(authParam.getWhere(), key, value, authParam.getShowHeader()));
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "SAMPLE_DATA: Error executing code for auth param: " + key, LogDb.TESTING);
                }
                
            }

            authMechanismForRole.updateCacheExpiryEpoch(Integer.MAX_VALUE);
            authMechanismForRole.updateAuthParamsCached(calculatedAuthParams);
        }

        ExecutorSingleOperationResp ret = authMechanismForRole.addAuthToRequest(rawApi.getRequest(), eligibleForCachedToken);

        return ret;
    }

    private static ConcurrentHashMap<String, TestRoles> roleCache = new ConcurrentHashMap<>();

    public static void clearRoleCache() {
        if (roleCache != null) {
            roleCache.clear();
        }
    }

    public static TestRoles fetchOrFindAttackerRole() {
        return fetchOrFindTestRole("ATTACKER_TOKEN_ALL", false);
    }

    public synchronized static TestRoles fetchOrFindTestRole(String name, boolean isId) {
        if (roleCache == null) {
            roleCache = new ConcurrentHashMap<>();
        }
        if (roleCache.containsKey(name)) {
            return roleCache.get(name);
        }
        if(!isId){
            TestRoles testRole = TestRolesDao.instance.findOne(TestRoles.NAME, name);
            roleCache.put(name, testRole);
            return roleCache.get(name);
        }else{
            TestRoles testRole = TestRolesDao.instance.findOne(Constants.ID, new ObjectId(name));
            roleCache.put(name, testRole);
            return roleCache.get(name);
        }
    }

    @SuppressWarnings("unchecked")
    private static String resolveLegacyCallbackUrl(Map<String, Object> varMap, String url, String generatedUUID) {
        List<String> urlList = (List<String>) varMap.get("wordList_url");
        if (urlList != null && !urlList.isEmpty()) {
            String base = urlList.get(0);
            return (base != null && base.contains("{random_uuid}"))
                ? base.replace("{random_uuid}", generatedUUID)
                : (base != null ? base : "") + generatedUUID;
        }
        return (url != null ? url : "") + generatedUUID;
    }

    public ExecutorSingleOperationResp runOperation(String operationType, RawApi rawApi, Object key, Object value, Map<String, Object> varMap, AuthMechanism authMechanism, List<CustomAuthType> customAuthTypes, ApiInfo.ApiInfoKey apiInfoKey, boolean isMcpRequest) {
        switch (operationType.toLowerCase()) {
            case "send_ssrf_req":
                if (isMcpRequest) {
                    return new ExecutorSingleOperationResp(false, "SSRF is not supported for MCP requests");
                }
                String webhookBase = Utils.getSsrfWebhookServiceBase();
                boolean useNewWebhookFlow = webhookBase != null && varMap.containsKey("wordList_url_webhook");
                if (useNewWebhookFlow) {
                    String uuid = Utils.createWebhookSiteToken(webhookBase);
                    if (uuid == null) {
                        return new ExecutorSingleOperationResp(false, "Could not create webhook token");
                    }
                    @SuppressWarnings("unchecked")
                    List<String> urlTemplates = (List<String>) varMap.get("wordList_url_webhook");
                    if (urlTemplates == null || urlTemplates.isEmpty()) {
                        return new ExecutorSingleOperationResp(false, "Template must define wordLists.url with {random_uuid} placeholder");
                    }
                    List<String> callbackUrls = new ArrayList<>();
                    for (String template : urlTemplates) {
                        if (template != null && template.contains("{random_uuid}")) {
                            String url = template.replace("{random_uuid}", uuid);
                            if (url.endsWith("//")) {
                                url = url.substring(0, url.length() - 1);
                            }
                            callbackUrls.add(url);
                        } else {
                            callbackUrls.add(template);
                        }
                    }
                    if (callbackUrls.isEmpty()) {
                        return new ExecutorSingleOperationResp(false, "Template wordLists.url must contain {random_uuid} placeholder");
                    }
                    List<String> uuidList = (List<String>) varMap.getOrDefault("random_uuid", new ArrayList<>());
                    uuidList.add(uuid);
                    Utils.storeSsrfWebhookMapping(uuid, varMap);
                    varMap.put("random_uuid", uuidList);
                    varMap.put("wordList_url_webhook", callbackUrls);
                    String firstCallbackUrl = callbackUrls.get(0);
                    varMap.put("url_webhook", firstCallbackUrl);
                    return new ExecutorSingleOperationResp(true, "");
                } else {

                    String keyValue = key.toString().replaceAll("\\$\\{random_uuid\\}", "");
                    String url = Utils.extractValue(keyValue, "url=");
                    String redirectUrl = Utils.extractValue(keyValue, "redirect_url=");
                    List<String> uuidList = (List<String>) varMap.getOrDefault("random_uuid", new ArrayList<>());
                    String generatedUUID = java.util.UUID.randomUUID().toString();
                    uuidList.add(generatedUUID);
                    varMap.put("random_uuid", uuidList);

                    String callbackUrl = (url != null && !url.isEmpty() && !url.contains("${"))
                        ? url + generatedUUID
                        : resolveLegacyCallbackUrl(varMap, url, generatedUUID);
                    varMap.put("url_webhook", callbackUrl);
                    varMap.put("url", callbackUrl);
                    Utils.storeSsrfWebhookMapping(generatedUUID, varMap);

                    BasicDBObject response = OrganizationsDao.getBillingTokenForAuth();
                    if (response != null && response.getString("token") != null) {
                        String tokenVal = response.getString("token");
                        ExecutorSingleOperationResp postResp = Utils.sendRequestToWebhookService(callbackUrl, redirectUrl, tokenVal);
                        if (!postResp.getSuccess()) {
                            loggerMaker.debugAndAddToDb("Legacy SSRF server POST failed (test will continue): " + postResp.getErrMsg(), LogDb.TESTING);
                        }
                        return new ExecutorSingleOperationResp(true, "");
                    }
                    return new ExecutorSingleOperationResp(false, response != null ? response.getString("error") : "Billing token required for SSRF");
                }
            case "conversations_list":
                @SuppressWarnings("unchecked")
                List<String> initialConversations = (List<String>) varMap.getOrDefault("wordList_initial_conversations", new ArrayList<>());
                @SuppressWarnings("unchecked")
                List<String> conversationsList = (List<String>) value;
                List<String> mergedConversations = new ArrayList<>(initialConversations);
                mergedConversations.addAll(conversationsList);
                rawApi.setConversationsList(mergedConversations);
                return Operations.addHeader(rawApi, Constants.AKTO_AGENT_CONVERSATIONS , "0");
                
            case "attach_file":
                if (isMcpRequest) {
                    return new ExecutorSingleOperationResp(false, "DDOS is not supported for MCP requests");
                }
                
                String headerValue;
                
                if (key instanceof Map) {
                    Map<String, Object> fileAttachMap = (Map<String, Object>) key;
                    if (fileAttachMap.isEmpty()) {
                        return new ExecutorSingleOperationResp(false, "attach_file: Map cannot be empty");
                    }
                    
                    if (fileAttachMap.size() == 1) {
                        // Single file: use simple format "fieldName::fileUrl"
                        Map.Entry<String, Object> entry = fileAttachMap.entrySet().iterator().next();
                        String fieldName = entry.getKey();
                        String fileUrl = entry.getValue().toString();
                        headerValue = fieldName + "::" + fileUrl;
                    } else {
                        // Multiple files: use JSON array format [{"field":"name","url":"url"},...]
                        JSONArray filesArray = new JSONArray();
                        for (Map.Entry<String, Object> entry : fileAttachMap.entrySet()) {
                            JSONObject fileObj = new JSONObject();
                            fileObj.put("field", entry.getKey());
                            fileObj.put("url", entry.getValue().toString());
                            filesArray.put(fileObj);
                        }
                        headerValue = filesArray.toString();
                    }
                } else if (key != null && value != null) {
                    // YAML format: attach_file: {key: fieldName, value: fileUrl}
                    String fieldName = key.toString();
                    String fileUrl = value.toString();
                    headerValue = fieldName + "::" + fileUrl;
                } else if (key != null) {
                    // Legacy format: attach_file: fileUrl (key is the URL, no field name)
                    headerValue = "file::" + key.toString();
                } else {
                    return new ExecutorSingleOperationResp(false, "attach_file: Missing file URL");
                }
                
                return Operations.addHeader(rawApi, Constants.AKTO_ATTACH_FILE , headerValue);

            case "modify_header":
                Object epochVal = Utils.getEpochTime(value);
                String keyStr = key.toString();
                String valStr = value.toString();

                String ACCESS_ROLES_CONTEXT = "${roles_access_context.";
                if (keyStr.startsWith(ACCESS_ROLES_CONTEXT)) {
                    // role being updated here for without
                    keyStr = keyStr.replace(ACCESS_ROLES_CONTEXT, "");
                    keyStr = keyStr.substring(0,keyStr.length()-1).trim();
                    TestRoles testRole = fetchOrFindTestRole(keyStr, false);
                    if (testRole == null) {
                        return new ExecutorSingleOperationResp(false, "Test Role " + keyStr +  " Doesn't Exist ");
                    }
                    ExecutorSingleOperationResp insertedAuthResp = new ExecutorSingleOperationResp(true, "");
                    synchronized (testRole) {
                        insertedAuthResp = modifyAuthTokenInRawApi(testRole, rawApi);
                    }
                    if (insertedAuthResp != null) {
                        return insertedAuthResp;
                    }

                    return new ExecutorSingleOperationResp(true, "Unable to match request headers " + key);
                } else {
                    epochVal = Utils.getEpochTime(valStr);
                    if (epochVal != null) {
                        valStr = epochVal.toString();
                    }
                    return Operations.modifyHeader(rawApi, keyStr, valStr);
                }
            case "remove_auth_header":
                List<String> authHeaders = (List<String>) varMap.get("auth_headers");
                boolean removed = false;
                for (String header: authHeaders) {
                    removed = Operations.deleteHeader(rawApi, header).getErrMsg().isEmpty() || removed;
                }
                removed = removeCustomAuth(rawApi, customAuthTypes) || removed ;
                if (removed) {
                    if (apiInfoKey.getApiCollectionId() == 1111111111) {
                        Operations.addHeader(rawApi, Constants.AKTO_REMOVE_AUTH , "0");
                    }
                    return new ExecutorSingleOperationResp(true, "");
                } else {
                    return new ExecutorSingleOperationResp(false, "header key not present");
                }
            case "replace_auth_header":
                RawApi copy = rawApi.copy();
                authHeaders = (List<String>) varMap.get("auth_headers");
                String authHeader;
                if (authHeaders == null) {
                    return new ExecutorSingleOperationResp(false, "auth headers missing from var map");
                }
                if (authHeaders.size() == 0 || authHeaders.size() > 1){
                    if (authMechanism == null || authMechanism.getAuthParams() == null || authMechanism.getAuthParams().size() == 0) {
                        return new ExecutorSingleOperationResp(false, "auth headers missing");
                    }
                    authHeader = authMechanism.getAuthParams().get(0).getKey();
                } else {
                    authHeader = authHeaders.get(0);
                }
                boolean modifiedAtLeastOne = false;
                String authVal;

                // value of replace_auth_header can be
                //  1. boolean -> Then we only care about hardcoded auth params (handled in the else part)
                //  2. auth_context
                //      a. For hardcoded auth mechanism
                //      b. For custom auths (header and body params)

                if (VariableResolver.isAuthContext(key)) {
                    // resolve context for auth mechanism keys
                    authVal = VariableResolver.resolveAuthContext(key, rawApi.getRequest().getHeaders(), authHeader);
                    // get cookie auth val as well
                    if (authVal != null) {
                        ExecutorSingleOperationResp authMechanismContextResult = Operations.modifyHeader(rawApi, authHeader, authVal, true);
                        modifiedAtLeastOne = modifiedAtLeastOne || authMechanismContextResult.getSuccess();
                    }

                    for (CustomAuthType customAuthType : customAuthTypes) {
                        // resolve context for custom auth header keys
                        List<String> customAuthHeaderKeys = customAuthType.getHeaderKeys();
                        for (String customAuthHeaderKey: customAuthHeaderKeys) {
                            authVal = VariableResolver.resolveAuthContext(key.toString(), rawApi.getRequest().getHeaders(), customAuthHeaderKey);
                            if (authVal == null) continue;
                            ExecutorSingleOperationResp customAuthContextResult = Operations.modifyHeader(rawApi, customAuthHeaderKey, authVal, true);
                            modifiedAtLeastOne = modifiedAtLeastOne || customAuthContextResult.getSuccess();
                        }

                        // resolve context for custom auth body params
                        List<String> customAuthPayloadKeys = customAuthType.getPayloadKeys();
                        for (String customAuthPayloadKey: customAuthPayloadKeys) {
                            authVal = VariableResolver.resolveAuthContext(key.toString(), rawApi.getRequest().getHeaders(), customAuthPayloadKey);
                            if (authVal == null) continue;
                            ExecutorSingleOperationResp customAuthContextResult = Operations.modifyBodyParam(rawApi, customAuthPayloadKey, authVal);
                            modifiedAtLeastOne = modifiedAtLeastOne || customAuthContextResult.getSuccess();
                        }
                    }

                    // if cookie is present in the request, we can also resolve cookie auth context
                    if(rawApi.getRequest().getHeaders().containsKey("cookie")){
                        List<String> cookieList = rawApi.getRequest().getHeaders().get("cookie");
                        VariableResolver.resolveAuthContextForCookie(key.toString(), cookieList);
                    }

                } else {
                    if (authMechanism == null || authMechanism.getAuthParams() == null || authMechanism.getAuthParams().size() == 0) {
                        return new ExecutorSingleOperationResp(false, "auth headers missing");
                    }

                    ExecutorSingleOperationResp opResponse = modifyAuthTokenInRawApi(Executor.fetchOrFindAttackerRole(), rawApi);
                    if (opResponse == null) {
                        return new ExecutorSingleOperationResp(false, "auth headers missing");
                    }
                    
                    modifiedAtLeastOne = modifiedAtLeastOne || opResponse.getSuccess();
                }

                // once all the replacement has been done.. .remove all the auth keys that were not impacted by the change by comparing it with initial request
                removeAuthIfNotChanged(copy,rawApi, authHeader, customAuthTypes);

                if (modifiedAtLeastOne) {
                    return new ExecutorSingleOperationResp(true, "");
                } else {
                    return new ExecutorSingleOperationResp(false, "Couldn't find token");
                }
            case "test_name":
                return new ExecutorSingleOperationResp(true, "");
            case "jwt_replace_body":
                JWTPayloadReplacer jwtPayloadReplacer = new JWTPayloadReplacer(key.toString());
                boolean modified = false;
                String keyToBeModified = "";
                String finalValueToBeModified = "";
                boolean containsCookie = false;
                for (String k: rawApi.getRequest().getHeaders().keySet()) {
                    if(k.equals("cookie")){
                        containsCookie = true;
                        continue; 
                    }
                    List<String> hList = rawApi.getRequest().getHeaders().getOrDefault(k, new ArrayList<>());
                    if (hList.size() == 0){
                        continue;
                    }
                    String hVal = hList.get(0);
                    String[] splitValue = hVal.toString().split(" ");
                    List<String> finalValue = new ArrayList<>();

                    boolean isJwt = false;

                    for (String val: splitValue) {
                        if (!KeyTypes.isJWT(val)) {
                            finalValue.add(val);
                            continue;
                        }
                        isJwt = true;
                        String modifiedHeaderVal = null;

                        try {
                            modifiedHeaderVal = jwtPayloadReplacer.jwtModify("", val);
                        } catch(Exception e) {
                            return null;
                        }
                        finalValue.add(modifiedHeaderVal);
                    }

                    if (!isJwt) {
                        continue;
                    }
                    modified = true;
                    keyToBeModified = k;
                    finalValueToBeModified = String.join( " ", finalValue);
                    break;
                }
                // try for cookie here
                if(containsCookie){
                    List<String> hList = rawApi.getRequest().getHeaders().get("cookie");
                    Map<String, String> cookieMap = parseCookie(hList);
                    for (String k: cookieMap.keySet()) {
                        String val = cookieMap.get(key);
                        if (val == null || !KeyTypes.isJWT(val)) {
                            continue;
                        }
                        try {
                            String modifiedHeaderVal = jwtPayloadReplacer.jwtModify("", val);
                            CookieTransformer.modifyCookie(hList, k, modifiedHeaderVal);
                        } catch (Exception e) {
                            // TODO: handle exception
                        }
                        
                    }
                }

                if(modified){
                    return Operations.modifyHeader(rawApi, keyToBeModified, finalValueToBeModified);
                }
                return new ExecutorSingleOperationResp(true, "");
            default:
                return Utils.modifySampleDataUtil(operationType, rawApi, key, value, varMap, apiInfoKey, isMcpRequest);

        }
    }

}
