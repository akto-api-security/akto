package com.akto.test_editor.execution;

import com.akto.agent.AgentClient;
import com.akto.agent.AgentLearningContext;
import com.akto.agent.AutomatedAgenticTestExecutor;
import com.akto.agent.PentestExecutionResult;
import com.akto.billing.UsageMetricUtils;
import com.akto.dto.billing.FeatureAccess;
import com.akto.gpt.handlers.gpt_prompts.TestExecutorModifier;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.akto.dao.context.Context;
import com.akto.data_actor.DataActor;
import com.akto.data_actor.DataActorFactory;
import com.akto.dto.ApiInfo;
import com.akto.dto.CustomAuthType;
import com.akto.dto.OriginalHttpResponse;
import com.akto.dto.RawApi;
import com.akto.dto.testing.*;
import com.akto.dto.testing.AuthParam.Location;
import com.akto.testing.*;
import com.akto.testing.ApiExecutor;
import com.akto.testing.kafka_utils.TestingConfigurations;
import com.akto.util.enums.LoginFlowEnums.AuthMechanismTypes;
import com.akto.dto.api_workflow.Graph;
import com.akto.dto.test_editor.*;
import com.akto.dto.testing.TestResult.Confidence;
import com.akto.dto.testing.TestResult.TestError;
import com.akto.dto.type.KeyTypes;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.rules.TestPlugin;
import com.akto.test_editor.OrgUtils;
import com.akto.test_editor.Utils;
import static com.akto.test_editor.Utils.createWebhookSiteToken;
import static com.akto.test_editor.Utils.getSsrfWebhookServiceBase;
import static com.akto.test_editor.Utils.sendRequestToWebhookService;
import static com.akto.test_editor.Utils.storeSsrfWebhookMapping;
import com.akto.util.Constants;
import com.akto.mcp.McpJsonRpcModel;
import com.akto.mcp.McpRequestResponseUtils;
import com.akto.mcp.McpToolDescriptionsRegistry;
import com.akto.util.HttpRequestResponseUtils;
import com.akto.util.JSONUtils;
import com.akto.util.McpSseEndpointHelper;
import com.akto.util.modifier.JWTPayloadReplacer;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;

import org.json.JSONArray;
import org.json.JSONObject;

import com.mongodb.BasicDBObject;
import static com.akto.test_editor.Utils.bodyValuesUnchanged;
import static com.akto.test_editor.Utils.headerValuesUnchanged;
import static com.akto.runtime.utils.Utils.convertOriginalReqRespToString;

import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.common.protocol.types.Field.Bool;

public class Executor {

    private static final LoggerMaker loggerMaker = new LoggerMaker(Executor.class, LogDb.TESTING);
    private static final DataActor dataActor = DataActorFactory.fetchInstance();
    private final AgentClient agentClient = new AgentClient(
        Constants.AGENT_BASE_URL
    );
    private static final AutomatedAgenticTestExecutor automatedAgenticTestExecutor = new AutomatedAgenticTestExecutor();

    public final String _HOST = "host";

    public YamlTestResult execute(ExecutorNode node, RawApi rawApi, Map<String, Object> varMap, String logId,
                                  AuthMechanism authMechanism, FilterNode validatorNode, ApiInfo.ApiInfoKey apiInfoKey, TestingRunConfig testingRunConfig,
                                  List<CustomAuthType> customAuthTypes, boolean debug, List<TestingRunResult.TestLog> testLogs,
                                  Memory memory) {
        List<GenericTestResult> result = new ArrayList<>();
        List<AiSummaryEntry> aiSummaryTraces = null;

        ExecutionListBuilder executionListBuilder = new ExecutionListBuilder();
        List<ExecutorNode> executorNodes = new ArrayList<>();
        ExecutionOrderResp executionOrderResp = executionListBuilder.parseExecuteOperations(node, executorNodes);

        boolean followRedirect = executionOrderResp.getFollowRedirect();
        
        TestResult invalidExecutionResult = new TestResult(null, rawApi.getOriginalMessage(), Collections.singletonList(TestError.INVALID_EXECUTION_BLOCK.getMessage()), 0, false, TestResult.Confidence.HIGH, null);
        YamlTestResult yamlTestResult;
        WorkflowTest workflowTest = null;
        if (node.getChildNodes().size() < 2) {
            testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, "executor child nodes is less than 2, returning empty execution result"));
            result.add(invalidExecutionResult);
            yamlTestResult = new YamlTestResult(result, workflowTest);
            return yamlTestResult;
        }

        List<String> error_messages = new ArrayList<>();

        ModifyExecutionOrderResp modifyExecutionOrderResp = executionListBuilder.modifyExecutionFlow(executorNodes, varMap);

        Map<ApiInfo.ApiInfoKey, List<String>> newSampleDataMap = new HashMap<>();
        long wordlistStart = System.nanoTime();
        Map<String, Object> resolvedWordList;
        try {
            resolvedWordList = VariableResolver.resolveDynamicWordList(varMap, apiInfoKey, newSampleDataMap);
        } finally {
            // finally, not a bare statement after the call - see YamlTestTemplate.filter()'s comment.
            TestPhaseTimer.addWordlist(System.nanoTime() - wordlistStart);
        }
        varMap.clear();
        varMap.putAll(resolvedWordList);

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
        if (testingRunConfig != null && StringUtils.isNotBlank(testingRunConfig.getTestRoleId())) {
            TestRoles role = Executor.fetchOrFindTestRole(testingRunConfig.getTestRoleId(), true);
            if (role != null) {
                EndpointLogicalGroup endpointLogicalGroup = role.getEndpointLogicalGroup();
                if (endpointLogicalGroup == null) {
                    endpointLogicalGroup = dataActor.fetchEndpointLogicalGroupById(role.getEndpointLogicalGroupId().toHexString());
                }
                if (endpointLogicalGroup != null && endpointLogicalGroup.getTestingEndpoints() != null  && endpointLogicalGroup.getTestingEndpoints().containsApi(apiInfoKey)) {

                    // modifyAuthTokenInRawApi now locks internally, per role name - no need to wrap here.
                    loggerMaker.infoAndAddToDb("attempting to override auth " + logId, LogDb.TESTING);
                    if (modifyAuthTokenInRawApi(role, sampleRawApi) == null) {
                        loggerMaker.infoAndAddToDb("Default auth mechanism absent: " + logId, LogDb.TESTING);
                    }

                } else {
                    loggerMaker.infoAndAddToDb("Endpoint didn't satisfy endpoint condition for testRole" + logId, LogDb.TESTING);
                }
            } else {
                String reason = "Test role has been deleted";
                loggerMaker.infoAndAddToDb(reason + ", going ahead with sample auth", LogDb.TESTING);
            }
        }
        origRawApi = sampleRawApi.copy();

        boolean requestSent = false;
        boolean templateAllowsAutomated = varMap.containsKey("agenticTestingAllowed") && Boolean.TRUE.equals(varMap.get("agenticTestingAllowed"));
        boolean runAutomatedPentest = TestingConfigurations.getInstance().isRunAutomatedTests() && templateAllowsAutomated;
        boolean onlySmartTestingAllowed = varMap.containsKey("onlySmartTestingAllowed") && Boolean.TRUE.equals(varMap.get("onlySmartTestingAllowed"));

        String testingRunResultSummaryIdHex = testingRunConfig != null && testingRunConfig.getTestRunResultSummaryId() != null
                ? testingRunConfig.getTestRunResultSummaryId().toHexString() : null;
        String dashboardContext = varMap != null && varMap.get("dashboardContext") != null
                ? varMap.get("dashboardContext").toString() : null;
        if (TestRateLimitGuard.isDailyLimitExceededAndStop(testingRunResultSummaryIdHex, dashboardContext)) {
            String limitMsg = "Daily test limit reached for this account; stopping test run.";
            testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.INFO, limitMsg));
            loggerMaker.infoAndAddToDb("Daily test limit reached, stopping run " + logId, LogDb.TESTING);
            result.add(new TestResult(null, rawApi.getOriginalMessage(), Collections.singletonList(limitMsg), 0, false, TestResult.Confidence.HIGH, null));
            return new YamlTestResult(result, workflowTest);
        }

        String executionType = node.getChildNodes().get(0).getValues().toString();
        boolean isParallelExecution = executionType.equalsIgnoreCase("parallel");
        if (!runAutomatedPentest && (executionType.equals("multiple") || executionType.equals("graph") || isParallelExecution) && !onlySmartTestingAllowed) {
            if (executionType.equals("graph")) {
                List<ApiInfo.ApiInfoKey> apiInfoKeys = new ArrayList<>();
                apiInfoKeys.add(apiInfoKey);
                memory = new Memory(apiInfoKeys, new HashMap<>());
            }
            workflowTest = buildWorkflowGraph(reqNodes, sampleRawApi, authMechanism, customAuthTypes, apiInfoKey, varMap, validatorNode);
            result.add(triggerMultiExecution(workflowTest, reqNodes, sampleRawApi, authMechanism, customAuthTypes, apiInfoKey, varMap, validatorNode, debug, testLogs, memory, isParallelExecution));
            yamlTestResult = new YamlTestResult(result, workflowTest);
            
            return yamlTestResult;
        }

        if (!runAutomatedPentest && executionType.equals("passive") && !onlySmartTestingAllowed) {
            ExecutionResult attempt = new ExecutionResult(true, "", rawApi.getRequest(), rawApi.getResponse());
            long validateStart = System.nanoTime();
            TestResult res;
            try {
                res = validate(attempt, sampleRawApi, varMap, logId, validatorNode, apiInfoKey);
            } finally {
                // finally, not a bare statement after the call - see YamlTestTemplate.filter()'s comment.
                TestPhaseTimer.addValidate(System.nanoTime() - validateStart);
            }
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
        boolean allowAllCombinations = executionListBuilder.isAllowAllCombinations();
        ExecutorAlgorithm executorAlgorithm = new ExecutorAlgorithm(sampleRawApi, varMap, authMechanism, customAuthTypes, allowAllCombinations);
        Map<Integer, ExecuteAlgoObj> algoMap = new HashMap<>();
        ExecutorSingleRequest singleReq = executorAlgorithm.execute(executorNodes, 0, algoMap, testRawApis, false, 0, apiInfoKey);
        
        if (!singleReq.getSuccess()) {
            testRawApis = new ArrayList<>();
            error_messages.add(singleReq.getErrMsg());
        }

        boolean vulnerable = false;
        boolean requestAttempted = false;
        boolean allRequestsSkippedDueToMatch = false;
        int skippedCount = 0;
        // Smart testing module: every attempt the template marks vulnerable is verified as it is found. A rejected
        // one is marked not vulnerable and the remaining payloads are still sent.
        boolean verifyFindings = TestingConfigurations.getInstance().isRunAutomatedTests();
        String verificationSubType = varMap.containsKey("testSubType") ? varMap.get("testSubType").toString() : "unknown";
        RawApi verificationBaseline = null;
        String smartTestingSkipReason = null;


        if (runAutomatedPentest) {
            String testSubType = varMap.containsKey("testSubType") ? varMap.get("testSubType").toString() : "unknown";
            RawApi preparedForPentest = applyPreRequestScript(origRawApi, testingRunConfig);
            // tells smart testing which run this call belongs to, so the dashboard can show it live
            Map<String, Object> runContext = AutomatedAgenticTestExecutor.runContext(testingRunResultSummaryIdHex,
                    apiInfoKey != null ? apiInfoKey.getApiCollectionId() : null,
                    apiInfoKey != null && apiInfoKey.getMethod() != null ? apiInfoKey.getMethod().name() : null,
                    apiInfoKey != null ? apiInfoKey.getUrl() : null);
            PentestExecutionResult pentestResult =
                    automatedAgenticTestExecutor.executeAgenticTest(preparedForPentest, testSubType,
                            TestingConfigurations.getInstance().getAutomatedTestsCustomPrompt(),
                            TestingConfigurations.getInstance().getSmartAgentConfig(), runContext,
                            TestingConfigurations.getInstance().getUseSmartTestingMemory(),
                            attackerLogin(preparedForPentest));
            List<TestResult> automatedAgenticResults = pentestResult.getTestResults();
            aiSummaryTraces = pentestResult.getAiSummaryTraces();
            smartTestingSkipReason = pentestResult.getSkipReason();
            if (automatedAgenticResults != null && !automatedAgenticResults.isEmpty()) {
                requestAttempted = true;
                String originalMessage = origRawApi.getOriginalMessage();
                for (TestResult tr : automatedAgenticResults) {
                    tr.setOriginalMessage(originalMessage);
                    vulnerable = vulnerable || tr.getVulnerable();
                }
                result.addAll(automatedAgenticResults);
                TestResult last = automatedAgenticResults.get(automatedAgenticResults.size() - 1);
                loggerMaker.infoAndAddToDb("AutomatedAgenticTest: vulnerable=" + vulnerable + ", confidence=" + last.getConfidence() + " for testSubType=" + testSubType);
            } else {
                loggerMaker.infoAndAddToDb("AutomatedAgenticTest: no results returned for testSubType=" + testSubType);
            }
        } else if (onlySmartTestingAllowed) {
            // do not execute normal testing
            loggerMaker.infoAndAddToDb("Skipping normal testing as only smart testing is allowed", LogDb.TESTING);
        } else {
            for (RawApi testReq: testRawApis) {
                if (executorNodes.size() > 0 && testReq.equals(origRawApi)) {
                    skippedCount++;
                    continue;
                }
                if (vulnerable) { //todo: introduce a flag stopAtFirstMatch
                    break;
                }
                try {
                    // follow redirects = true for now
                    TestResult res = null;
                    List<TestResult> agenticResults = null;

                    if (AgentClient.isRawApiValidForAgenticTest(testReq)) {
                        // execute agentic test here
                        requestAttempted = true;
                        if (testingRunConfig != null && testingRunConfig.getTestRunResultSummaryId() != null) {
                            testingRunResultSummaryIdHex = testingRunConfig.getTestRunResultSummaryId().toHexString();
                        }
                        agenticResults = agentClient.executeAgenticTest(testReq, apiInfoKey.getApiCollectionId(), testingRunResultSummaryIdHex,
                                AgentLearningContext.from(apiInfoKey, varMap), testingRunConfig);
                        if (agenticResults != null && !agenticResults.isEmpty()) {
                            result.addAll(agenticResults);
                            // needed to check for vulnerable 
                            res = agenticResults.get(agenticResults.size() - 1);
                        }
                    }else{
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

                        requestAttempted = true;
                        long sendStart = System.nanoTime();
                        try {
                            testResponse = ApiExecutor.sendRequest(testReq.getRequest(), followRedirect, testingRunConfig, debug, testLogs, Main.SKIP_SSRF_CHECK, apiInfoKey.getApiCollectionId());
                        } finally {
                            // finally, not a bare statement after the call: a send that times out or
                            // gets interrupted (e.g. by the 300s task-timeout's future.cancel(true))
                            // throws from ApiExecutor.common(), which previously skipped this line
                            // entirely and silently misattributed the whole blocked duration to OTHER
                            // instead of SEND_REQUEST (08sep customer-run finding, confirmed via jattach:
                            // 100/100 workers blocked in ApiExecutor.common->readResponseHeaders while
                            // SEND_REQUEST's reported average stayed near-zero).
                            TestPhaseTimer.addSendRequest(System.nanoTime() - sendStart);
                        }
                        requestSent = true;
                        ExecutionResult attempt = new ExecutionResult(singleReq.getSuccess(), singleReq.getErrMsg(), testReq.getRequest(), testResponse);
                        long validateStart = System.nanoTime();
                        try {
                            res = validate(attempt, sampleRawApi, varMap, logId, validatorNode, apiInfoKey);
                        } finally {
                            TestPhaseTimer.addValidate(System.nanoTime() - validateStart);
                        }
                        if (res != null && res.getVulnerable() && verifyFindings) {
                            if (verificationBaseline == null) {
                                verificationBaseline = applyPreRequestScript(origRawApi, testingRunConfig);
                            }
                            // sendRequest already ran the pre-request script on this request
                            RawApi vulnerableAttempt = new RawApi(testReq.getRequest(), testResponse, null);
                            PentestExecutionResult verification = automatedAgenticTestExecutor.verifyFinding(
                                    verificationBaseline, vulnerableAttempt, verificationSubType,
                                    TestingConfigurations.getInstance().getSmartAgentConfig());
                            List<TestResult> verdicts = verification.getTestResults();
                            if (verdicts != null && !verdicts.isEmpty()) {
                                boolean confirmed = verdicts.get(verdicts.size() - 1).getVulnerable();
                                res.setVulnerable(confirmed);
                                aiSummaryTraces = verification.getAiSummaryTraces();
                                loggerMaker.infoAndAddToDb("SmartVerification: vulnerable=" + confirmed + " for testSubType=" + verificationSubType);
                            } else {
                                // couldn't judge it (down, timed out, skipped): the template's verdict stands
                                loggerMaker.infoAndAddToDb("SmartVerification: not judged, keeping template result for testSubType=" + verificationSubType);
                            }
                        }
                    }
                    if (res != null && agenticResults == null) {
                        result.add(res);
                    }
                    if (res != null) {
                        vulnerable = res.getVulnerable();
                    }
                } catch(Exception e) {
                    testLogs.add(new TestingRunResult.TestLog(TestingRunResult.TestLogType.ERROR, "Error executing test request: " + e.getMessage()));
                    error_messages.add("Error executing test request: " + e.getMessage());
                    loggerMaker.errorAndAddToDb("Error executing test request " + logId + " " + e.getMessage(), LogDb.TESTING);
                }
            }
        }

        // Check if all requests were skipped due to matching payload
        if (skippedCount > 0 && skippedCount == testRawApis.size()) {
            allRequestsSkippedDueToMatch = true;
        }

        if(result.isEmpty()){
            if(requestSent){
                // Request was sent but failed - likely response processing issues
                error_messages.add(TestError.API_REQUEST_FAILED.getMessage());
            } else if (requestAttempted && !requestSent) {
                // Request was attempted but failed before sending - analyze error to categorize
                // Check if we already have a detailed error message in error_messages from the catch block
                if (!error_messages.isEmpty()) {
                    String lastError = error_messages.get(error_messages.size() - 1);
                    TestError specificError = categorizeError(lastError);
                    try {
                        error_messages.set(error_messages.size() - 1, specificError.getMessage());                        
                    } catch (Exception e) {
                        // TODO: handle exception
                    }
                } else {
                    // Fallback if no error message was captured
                    error_messages.add(TestError.API_REQUEST_FAILED_BEFORE_SENDING.getMessage());
                }
            } else if (allRequestsSkippedDueToMatch) {
                // All requests were skipped because test payload matches original
                error_messages.add(TestError.NO_REQUEST_ATTEMPTED.getMessage());
            } else if (smartTestingSkipReason != null && !smartTestingSkipReason.isEmpty()) {
                error_messages.add("Smart testing skipped: " + smartTestingSkipReason);
            } else {
                error_messages.add(TestError.NO_API_REQUEST.getMessage());
            }
            result.add(new TestResult(null, rawApi.getOriginalMessage(), error_messages, 0, false, TestResult.Confidence.HIGH, null));
        }

        yamlTestResult = new YamlTestResult(result, workflowTest);
        yamlTestResult.setAiSummaryTraces(aiSummaryTraces);

        return yamlTestResult;
    }

    public void overrideTestUrl(RawApi rawApi, TestingRunConfig testingRunConfig) {
        // a WebSocket request's url is its message type; ApiExecutor applies the override to the connection URL
        if (rawApi.getRequest() != null && rawApi.getRequest().getProtocolType() == com.akto.dto.OriginalHttpRequest.ProtocolType.WEBSOCKET) {
            return;
        }
        try {
            String url = "";
            List<String> originalHostHeaders = rawApi.getRequest().getHeaders().getOrDefault(_HOST, new ArrayList<>());
            // agentic samples are often absolute URLs without a host header, so allow override in that case too
            boolean absoluteUrl = rawApi.getRequest().getUrl() != null && rawApi.getRequest().getUrl().startsWith("http");
            // imported (e.g. OpenAPI) samples can be a bare path with no host header: the override is the only host
            boolean pathOnlyUrl = rawApi.getRequest().getUrl() != null && rawApi.getRequest().getUrl().startsWith("/");
            if ((!originalHostHeaders.isEmpty() || absoluteUrl || pathOnlyUrl) && testingRunConfig != null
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

    public MultiExecTestResult triggerMultiExecution(WorkflowTest workflowTest, ExecutorNode reqNodes, RawApi rawApi, AuthMechanism authMechanism,
        List<CustomAuthType> customAuthTypes, ApiInfo.ApiInfoKey apiInfoKey, Map<String, Object> varMap, FilterNode validatorNode, boolean debug, List<TestingRunResult.TestLog> testLogs, Memory memory, boolean isParallelExecution) {
        
        ApiWorkflowExecutor apiWorkflowExecutor = new ApiWorkflowExecutor();
        Graph graph = new Graph();
        graph.buildGraph(workflowTest);
        int id = Context.now();
        List<String> executionOrder = new ArrayList<>();
        WorkflowTestResult workflowTestResult = new WorkflowTestResult(id, workflowTest.getId(), new HashMap<>(), null, null);
        String executionType = isParallelExecution ? "parallel" : "conditional";
        GraphExecutorRequest graphExecutorRequest = new GraphExecutorRequest(graph, graph.getNode("x1"), workflowTest, null, null, varMap, executionType, workflowTestResult, new HashMap<>(), executionOrder);
        GraphExecutorResult graphExecutorResult = apiWorkflowExecutor.init(graphExecutorRequest, debug, testLogs, memory);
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
        boolean vulnerable = TestPlugin.validateValidator(validatorNode, rawApi, testRawApi , apiInfoKey, varMap, logId);
        if (vulnerable) {
            loggerMaker.infoAndAddToDb("found vulnerable " + logId, LogDb.TESTING);
        }
        double percentageMatch = 0;
        if (rawApi.getResponse() != null && testRawApi.getResponse() != null) {
            percentageMatch = TestPlugin.compareWithOriginalResponse(
                rawApi.getResponse().getBody(), testRawApi.getResponse().getBody(), new HashMap<>()
            );
        }
        TestResult testResult = new TestResult(
                msg, rawApi.getOriginalMessage(), new ArrayList<>(), percentageMatch, vulnerable, TestResult.Confidence.HIGH, null
        );

        return testResult;
    }

    public ExecutorSingleOperationResp invokeOperation(String operationType, Object key, Object value, RawApi rawApi,
        Map<String, Object> varMap, AuthMechanism authMechanism, List<CustomAuthType> customAuthTypes,
        ApiInfo.ApiInfoKey apiInfoKey) {
        List<BasicDBObject> generatedOperationKeyValuePairs = new ArrayList<>();
        try {
            int accountId = Context.getActualAccountId();
            FeatureAccess featureAccess = UsageMetricUtils.getFeatureAccessSaas(accountId, TestExecutorModifier._AKTO_GPT_AI);
            if (featureAccess.getIsGranted()) {

                // MCP request: always invoke TestExecutorModifier enriched with tool context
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

                // $magic detection — only runs when MCP path did not already fire
                if (generatedOperationKeyValuePairs == null || generatedOperationKeyValuePairs.isEmpty()) {
                    String request = com.akto.test_editor.Utils.buildRequestIHttpFormat(rawApi);

                    String operationPrompt = "";
                    boolean isMagicContext = false;
                    // for $magic_context - no request is passed as context.
                    if (key.equals(com.akto.test_editor.Utils.MAGIC_CONTEXT)) {
                        operationPrompt = value.toString();
                        isMagicContext = true;
                    } else if (key.toString().startsWith(com.akto.test_editor.Utils.MAGIC_CONTEXT)) {
                        operationPrompt = key.toString().replace(com.akto.test_editor.Utils.MAGIC_CONTEXT, "").trim();
                        isMagicContext = true;
                    }

                    if (!isMagicContext) {
                        if (key.equals(com.akto.test_editor.Utils._MAGIC)) {
                            operationPrompt = value.toString();
                        } else if (key.toString().startsWith(com.akto.test_editor.Utils._MAGIC)) {
                            operationPrompt = key.toString().replace(com.akto.test_editor.Utils._MAGIC, "").trim();
                        }
                    }

                    if (!operationPrompt.isEmpty()) {
                        String operationTypeLower = operationType.toLowerCase();
                        String operation = operationTypeLower + ": " + operationPrompt;

                        BasicDBObject queryData = new BasicDBObject();
                        if (!isMagicContext) {
                            queryData.put(TestExecutorModifier._REQUEST, request);
                        }
                        queryData.put(TestExecutorModifier._IS_EXTERNAL_CONTEXT_IN_OPERATION, isMagicContext);
                        queryData.put(TestExecutorModifier._OPERATION, operation);
                        BasicDBObject generatedData = new TestExecutorModifier().handle(queryData);
                        generatedOperationKeyValuePairs = parseGeneratedKeyValues(generatedData, operationTypeLower, value);
                    }
                } // end: skip $magic when MCP already fired
            }

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error invoking operation " + operationType + " " + e.getMessage());
        }

        try {
            if (generatedOperationKeyValuePairs != null && !generatedOperationKeyValuePairs.isEmpty()) {
                ExecutorSingleOperationResp resp = new ExecutorSingleOperationResp(false, "AI generated operation key value pairs, executing them");
                for (BasicDBObject generatedPair : generatedOperationKeyValuePairs) {
                    String generatedKey = generatedPair.keySet().iterator().next();
                    Object generatedValue = generatedPair.get(generatedKey);
                    resp = runOperation(operationType, rawApi, generatedKey, generatedValue, varMap, authMechanism, customAuthTypes, apiInfoKey);
                }
                return resp;
            }

            ExecutorSingleOperationResp resp = runOperation(operationType, rawApi, key, value, varMap, authMechanism, customAuthTypes, apiInfoKey);
            return resp;
        } catch (Exception e) {
            return new ExecutorSingleOperationResp(false, "error executing executor operation " + e.getMessage());
        }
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

    /**
     * Categorizes error based on exception message to provide more specific error feedback
     */
    public static TestError categorizeError(String errorMessage) {
        if (errorMessage == null) {
            return TestError.API_REQUEST_FAILED;
        }

        String lowerErrorMsg = errorMessage.toLowerCase();

        // Check for timeout errors
        if (lowerErrorMsg.contains("timeout") || lowerErrorMsg.contains("timed out")) {
            return TestError.API_CONNECTION_TIMEOUT;
        }

        // Check for connection refused
        if (lowerErrorMsg.contains("connection refused") || lowerErrorMsg.contains("econnrefused")) {
            return TestError.API_CONNECTION_REFUSED;
        }

        // Check for host unreachable / network errors / DNS failures
        if (lowerErrorMsg.contains("unreachable") || lowerErrorMsg.contains("no route to host")
            || lowerErrorMsg.contains("network is unreachable") || lowerErrorMsg.contains("unknownhost")
            || lowerErrorMsg.contains("nodename") || lowerErrorMsg.contains("name or service not known")
            || lowerErrorMsg.contains("unknown host") || lowerErrorMsg.contains("servname")) {
            return TestError.API_HOST_UNREACHABLE;
        }

        // Check for SSL/TLS errors
        if (lowerErrorMsg.contains("ssl") || lowerErrorMsg.contains("tls")
            || lowerErrorMsg.contains("certificate") || lowerErrorMsg.contains("handshake")) {
            return TestError.API_SSL_HANDSHAKE_FAILED;
        }

        // Check for response body issues
        if (lowerErrorMsg.contains("couldn't read response body") || lowerErrorMsg.contains("response body is null")) {
            return TestError.API_RESPONSE_BODY_NULL;
        }

        // Check for parsing errors
        if (lowerErrorMsg.contains("parse") || lowerErrorMsg.contains("parsing")) {
            return TestError.API_RESPONSE_PARSE_FAILED;
        }

        // Default to generic failure
        return TestError.API_REQUEST_FAILED_BEFORE_SENDING;
    }

    private static final int ATTACKER_LOGIN_RETRY_SECS = 10 * 60;
    private static volatile int attackerLoginFailedAt = 0;

    /**
     * The attacker test role's login, for smart testing to compare with the request's own; null when there is none.
     * A login that fails is tried again only after ten minutes, and never stops the test: it runs with one login.
     */
    static List<Map<String, Object>> attackerLogin(RawApi prepared) {
        if (prepared == null || prepared.getRequest() == null
                || Context.now() - attackerLoginFailedAt < ATTACKER_LOGIN_RETRY_SECS) {
            return null;
        }
        try {
            TestRoles attacker = fetchOrFindAttackerRole();
            if (attacker == null) {
                return null;
            }
            RawApi asAttacker = prepared.copy();
            ExecutorSingleOperationResp applied = modifyAuthTokenInRawApi(attacker, asAttacker);
            if (applied == null) {
                return null; // the role has no credentials for this request
            }
            if (!applied.getSuccess()) {
                attackerLoginFailedAt = Context.now();
                loggerMaker.infoAndAddToDb("Attacker role login not available for smart testing, testing with one login");
                return null;
            }
            Map<String, Object> identity = AutomatedAgenticTestExecutor.identity(attacker.getName(), "attacker",
                    prepared.getRequest(), asAttacker.getRequest());
            return identity == null ? null : Collections.singletonList(identity);
        } catch (Throwable t) {
            attackerLoginFailedAt = Context.now();
            loggerMaker.errorAndAddToDb("Attacker role login not available for smart testing: " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static RawApi applyPreRequestScript(RawApi rawApi, TestingRunConfig testingRunConfig) {
        if (rawApi == null) {
            return null;
        }
        RawApi prepared = rawApi.copy();
        if (testingRunConfig == null || prepared.getRequest() == null) {
            return rawApi;
        }
        ApiExecutorUtil.calculateHashAndAddAuth(prepared.getRequest(), true, testingRunConfig);
        // smart testing sends its requests itself, so the run's advanced settings (e.g. an added header) go on here
        ApiExecutor.applyAdvancedSettings(prepared.getRequest(), testingRunConfig);
        return prepared;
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

        // auth keys can also be cookie names (e.g. a custom auth type for a session cookie); those never show up
        // as header names, so an untouched token cookie kept authenticating the test request
        Map<String, String> originalCookies = com.akto.runtime.utils.Utils.parseCookie(originalRequestHeaders.get("cookie"));
        Map<String, String> testCookies = com.akto.runtime.utils.Utils.parseCookie(testRequestHeaders.get("cookie"));

        for (String headerAuthKey: authHeaders) {
            if (headerAuthKey == null) continue;
            // request header names are lowercase, auth type keys are saved as the user typed them
            String headerName = headerAuthKey.toLowerCase();
            boolean cookieUnchanged = originalCookies.containsKey(headerAuthKey) && originalCookies.get(headerAuthKey).equals(testCookies.get(headerAuthKey));
            if (unchangedHeaders.contains(headerName)) {
                removed = Operations.deleteHeader(testRawApi, headerName).getErrMsg().isEmpty() || removed;
            } else if (cookieUnchanged) {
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

    // Per-role-name lock, not a class-wide `synchronized` - a slow login flow for role X must not
    // block token application (or role lookup) for role Y. Keyed on name rather than the TestRoles
    // instance itself since fetchOrFindTestRole can hand out a fresh instance for the same name after
    // a definition refresh; locking on the instance would let two such instances race on the same
    // underlying auth mechanism. Locking INSIDE the method (rather than at each call site) also covers
    // the call site at line ~1220 that previously had no synchronized(role) wrapper at all.
    private static final ConcurrentHashMap<String, Object> authLocks = new ConcurrentHashMap<>();

    public static ExecutorSingleOperationResp modifyAuthTokenInRawApi(TestRoles testRole, RawApi rawApi) {
        synchronized (authLocks.computeIfAbsent(testRole.getName(), k -> new Object())) {
        AuthMechanism authMechanismForRole = testRole.findMatchingAuthMechanism(rawApi);

        if (authMechanismForRole == null) {
            return null;
        }

        List<AuthParam> authParamList = authMechanismForRole.getAuthParams();

        if (authParamList.isEmpty()) {
            return null;
        }

        boolean eligibleForCachedToken = AuthMechanismTypes.LOGIN_REQUEST.toString().equalsIgnoreCase(authMechanismForRole.getType());
        boolean shouldCalculateNewToken = eligibleForCachedToken && authMechanismForRole.isCacheExpired();

        if (shouldCalculateNewToken) {
            try {
                LoginFlowResponse loginFlowResponse= new LoginFlowResponse();
                loggerMaker.infoAndAddToDb("trying to fetch token of step builder type for role " + testRole.getName(), LogDb.TESTING);
                loginFlowResponse = TestExecutor.executeLoginFlow(authMechanismForRole, null);
                if (!loginFlowResponse.getSuccess())
                    throw new Exception(loginFlowResponse.getError());
            } catch (Exception e) {
                return new ExecutorSingleOperationResp(false, "Failed to replace roles_access_context: " + e.getMessage());
            }
        }

        ExecutorSingleOperationResp ret = authMechanismForRole.addAuthToRequest(rawApi.getRequest(), eligibleForCachedToken);

        for (AuthParam param : authParamList) {
            if (param instanceof CopilotOAuthAuthParam) {
                CopilotOAuthAuthParam copilotParam = (CopilotOAuthAuthParam) param;
                if (copilotParam.isRefreshTokenRotated()
                    && dataActor.updateCopilotRefreshToken(copilotParam.getRoleId(), copilotParam.getRefreshToken())) {
                    copilotParam.setRefreshTokenRotated(false);
                }
            }
        }

        return ret;
        }
    }

    private static final ConcurrentHashMap<String, TestRoles> roleCache = new ConcurrentHashMap<>();
    private static final int ROLE_FETCH_THROTTLE_SECS = 1 * 60; // 1 minute

    public static TestRoles fetchOrFindAttackerRole() {
        return fetchOrFindTestRole("ATTACKER_TOKEN_ALL", false);
    }

    // Per-role-name single-flight via ConcurrentHashMap.compute(): concurrent calls for the SAME name
    // serialize on just that map bin (not a class-wide lock), so a slow/refreshing role never blocks
    // lookups for a different role. Correctness preserved exactly from the old synchronized version:
    // - 60s throttle before refetching
    // - serve the last-known value if a refetch fails (fresh == null)
    // - if the refetched definition isn't newer (lastUpdatedTs), KEEP the old object rather than the
    //   new one - the old object may carry a warm auth token (see modifyAuthTokenInRawApi) that a
    //   same-definition refresh must not discard.
    public static TestRoles fetchOrFindTestRole(String name, boolean isId) {
        return roleCache.compute(name, (key, cached) -> {
            if (cached != null && cached.getLastFetched() > 0
                    && (Context.now() - cached.getLastFetched()) < ROLE_FETCH_THROTTLE_SECS) {
                return cached;
            }
            TestRoles fresh = isId ? dataActor.fetchTestRolesforId(name) : dataActor.fetchTestRole(name);
            if (fresh == null) {
                return cached; // serve stale (or null) on fetch failure
            }
            if (cached != null && fresh.getLastUpdatedTs() <= cached.getLastUpdatedTs()) {
                cached.setLastFetched(Context.now());
                return cached; // keep old object - preserves any warm auth state attached to it
            }
            fresh.setLastFetched(Context.now());
            return fresh;
        });
    }

    public static void clearRoleCache() {
        if (Executor.roleCache != null) {
            roleCache.clear();
        }
    }

    private static Object resolveSelfBodyParamValue(RawApi rawApi, Object key, Object value) {
        if (!(value instanceof String) || key == null) {
            return value;
        }

        String valueStr = value.toString();
        if (!valueStr.contains("${self}")) {
            return value;
        }

        List<String> existingValues = Utils.findAllValuesForKey(rawApi.getRequest().getBody(), key.toString(), false);
        if (existingValues.isEmpty()) {
            return value;
        }

        return valueStr.replace("${self}", existingValues.get(0));
    }

    @SuppressWarnings("unchecked")
    private static List<String> toConversationStringList(Object value) {
        if (value instanceof List) {
            return new ArrayList<>((List<String>) value);
        }
        if (value instanceof String) {
            return new ArrayList<>(Collections.singletonList((String) value));
        }
        return new ArrayList<>();
    }

    private static String resolveEveryPromptSuffix(Map<String, Object> varMap) {
        if (!varMap.containsKey("wordList_every_prompt")) {
            return "";
        }
        @SuppressWarnings("unchecked")
        List<String> everyPromptList = (List<String>) varMap.get("wordList_every_prompt");
        if (everyPromptList == null || everyPromptList.isEmpty()) {
            return "";
        }
        List<String> resolved = new ArrayList<>();
        for (String entry : everyPromptList) {
            if (StringUtils.isEmpty(entry)) {
                continue;
            }
            if (VariableResolver.isWordListVariable(entry, varMap)) {
                resolved.addAll(VariableResolver.resolveWordListVar(entry, varMap));
            } else {
                resolved.add(entry);
            }
        }
        if (resolved.isEmpty()) {
            return "";
        }
        return String.join("\n\n", resolved);
    }

    private static List<String> appendEveryPromptToConversations(List<String> conversations, String everyPromptSuffix) {
        if (StringUtils.isEmpty(everyPromptSuffix)) {
            return conversations;
        }
        List<String> result = new ArrayList<>();
        for (String conversation : conversations) {
            if (StringUtils.isEmpty(conversation)) {
                result.add(everyPromptSuffix);
            } else {
                result.add(conversation + "\n\n" + everyPromptSuffix);
            }
        }
        return result;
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

    public ExecutorSingleOperationResp runOperation(String operationType, RawApi rawApi, Object key, Object value, Map<String, Object> varMap, AuthMechanism authMechanism, List<CustomAuthType> customAuthTypes, ApiInfo.ApiInfoKey apiInfoKey) {
        switch (operationType.toLowerCase()) {
            case "send_ssrf_req":
                String webhookBase = getSsrfWebhookServiceBase();
                boolean useNewWebhookFlow = webhookBase != null && varMap.containsKey("wordList_url_webhook");
                if (useNewWebhookFlow) {
                    String uuid = createWebhookSiteToken(webhookBase);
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
                    @SuppressWarnings("unchecked")
                    List<String> uuidList = (List<String>) varMap.getOrDefault("random_uuid", new ArrayList<>());
                    uuidList.add(uuid);
                    storeSsrfWebhookMapping(uuid, varMap);
                    varMap.put("random_uuid", uuidList);
                    varMap.put("wordList_url_webhook", callbackUrls);
                    String firstCallbackUrl = callbackUrls.get(0);
                    varMap.put("url_webhook", firstCallbackUrl);
                    return new ExecutorSingleOperationResp(true, "");
                } else {
                    String keyValue = key.toString().replaceAll("\\$\\{random_uuid\\}", "");
                    String url = Utils.extractValue(keyValue, "url=");
                    String redirectUrl = Utils.extractValue(keyValue, "redirect_url=");
                    @SuppressWarnings("unchecked")
                    List<String> uuidList = (List<String>) varMap.getOrDefault("random_uuid", new ArrayList<>());
                    String generatedUUID = UUID.randomUUID().toString();
                    uuidList.add(generatedUUID);
                    varMap.put("random_uuid", uuidList);

                    String callbackUrl = (url != null && !url.isEmpty() && !url.contains("${"))
                        ? url + generatedUUID
                        : resolveLegacyCallbackUrl(varMap, url, generatedUUID);
                    varMap.put("url_webhook", callbackUrl);
                    varMap.put("url", callbackUrl);
                    storeSsrfWebhookMapping(generatedUUID, varMap);

                    BasicDBObject response = OrgUtils.getBillingTokenForAuth();
                    if (response != null && response.getString("token") != null) {
                        String tokenVal = response.getString("token");
                        ExecutorSingleOperationResp postResp = sendRequestToWebhookService(callbackUrl, redirectUrl, tokenVal);
                        if (!postResp.getSuccess()) {
                            loggerMaker.infoAndAddToDb("Legacy SSRF server POST failed (test will continue): " + postResp.getErrMsg(), LogDb.TESTING);
                        }
                        return new ExecutorSingleOperationResp(true, "");
                    }
                    return new ExecutorSingleOperationResp(false, response != null ? response.getString("error") : "Billing token required for SSRF");
                }
            case "conversations_list":
                @SuppressWarnings("unchecked")
                List<String> initialConversations = (List<String>) varMap.getOrDefault("wordList_initial_conversations", new ArrayList<>());
                List<String> conversationsList = toConversationStringList(value);
                String everyPromptSuffix = resolveEveryPromptSuffix(varMap);
                conversationsList = appendEveryPromptToConversations(conversationsList, everyPromptSuffix);
                List<String> mergedConversations = new ArrayList<>(initialConversations);
                mergedConversations.addAll(conversationsList);
                rawApi.setConversationsList(mergedConversations);
                return Operations.addHeader(rawApi, Constants.AKTO_AGENT_CONVERSATIONS , "0");
            case "attach_file":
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

            case "add_body_param":
                return Operations.addBody(rawApi, key.toString(), value);
            case "modify_body_param":
                value = resolveSelfBodyParamValue(rawApi, key, value);
                return Operations.modifyBodyParam(rawApi, key.toString(), value);
            case "delete_graphql_field":
                return Operations.deleteGraphqlField(rawApi, key == null ? "": key.toString());
            case "add_graphql_field":
                return Operations.addGraphqlField(rawApi, key == null ? "": key.toString(), value == null ? "" : value.toString());
            case "add_unique_graphql_field":
                return Operations.addUniqueGraphqlField(rawApi, key == null ? "": key.toString(), value == null ? "" : value.toString());
            case "modify_graphql_field":
                return Operations.modifyGraphqlField(rawApi, key == null ? "": key.toString(), value == null ? "" : value.toString());
            case "delete_body_param":
                return Operations.deleteBodyParam(rawApi, key.toString());
            case "replace_body":
                String newPayload = rawApi.getRequest().getBody();
                if (key instanceof Map) {
                    Map<String, Map<String, String>> regexReplace = (Map) key;
                    String payload = rawApi.getRequest().getBody();
                    Map<String, String> regexInfo = regexReplace.get("regex_replace");
                    String regex = regexInfo.get("regex");
                    String replaceWith = regexInfo.get("replace_with");
                    newPayload = Utils.applyRegexModifier(payload, regex, replaceWith);
                } else {
                    newPayload = key.toString();
                }
                return Operations.replaceBody(rawApi, newPayload);
            case "add_header":
                if (value.equals("${akto_header}")) {
                    BasicDBObject tokenResponse = OrgUtils.getBillingTokenForAuth();
                    if(tokenResponse.getString("token") != null){
                        value = tokenResponse.getString("token");
                    }else{
                        return new ExecutorSingleOperationResp(false, tokenResponse.getString("error"));
                    }
                }

                return Operations.addHeader(rawApi, key.toString(), value.toString());
            case "modify_header":
                String keyStr = key.toString();
                String valStr = value.toString();

                String ACCESS_ROLES_CONTEXT = "${roles_access_context.";
                if (keyStr.startsWith(ACCESS_ROLES_CONTEXT)) {

                    keyStr = keyStr.replace(ACCESS_ROLES_CONTEXT, "");
                    keyStr = keyStr.substring(0,keyStr.length()-1).trim();
                    TestRoles testRole = fetchOrFindTestRole(keyStr, false);
                    if (testRole == null) {
                        return new ExecutorSingleOperationResp(false, "Test Role " + keyStr +  " Doesn't Exist ");
                    }

                    // modifyAuthTokenInRawApi now locks internally, per role name - no need to wrap here.
                    ExecutorSingleOperationResp insertedAuthResp = modifyAuthTokenInRawApi(testRole, rawApi);
                    if (insertedAuthResp != null) {
                        return insertedAuthResp;
                    }

                    return new ExecutorSingleOperationResp(true, "Unable to match request headers " + key);
                } else {
                    return Operations.modifyHeader(rawApi, keyStr, valStr);
                }
            case "delete_header":
                return Operations.deleteHeader(rawApi, key.toString());
            case "add_query_param":
                return Operations.addQueryParam(rawApi, key.toString(), value);
            case "modify_query_param":
                return Operations.modifyQueryParam(rawApi, key.toString(), value);
            case "delete_query_param":
                return Operations.deleteQueryParam(rawApi, key.toString());
            case "modify_url":
                String newUrl = null;
                UrlModifierPayload urlModifierPayload = Utils.fetchUrlModifyPayload(key.toString());
                if (urlModifierPayload != null) {
                    newUrl = Utils.buildNewUrl(urlModifierPayload, rawApi.getRequest().getUrl());
                } else {
                    newUrl = key.toString();
                }
                return Operations.modifyUrl(rawApi, newUrl);
            case "modify_method":
                return Operations.modifyMethod(rawApi, key.toString());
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
                Location authLocation = Location.HEADER;
                if (authHeaders == null) {
                    return new ExecutorSingleOperationResp(false, "auth headers missing from var map");
                }
                if (authHeaders.size() == 0 || authHeaders.size() > 1){
                    if (authMechanism == null || authMechanism.getAuthParams() == null || authMechanism.getAuthParams().size() == 0) {
                        return new ExecutorSingleOperationResp(false, "auth headers missing");
                    }
                    authHeader = authMechanism.getAuthParams().get(0).getKey();
                    for (AuthParam authParam: authMechanism.getAuthParams()){
                        if (authParam.authTokenPresent(rawApi.getRequest())) {
                            authHeader = authParam.getKey(); // x-id-token
                            authLocation = authParam.getWhere();
                            break;
                        }
                    }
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
                    authVal = null;
                    if (authLocation.equals(Location.HEADER)) {
                        authVal = VariableResolver.resolveAuthContext(key, rawApi.getRequest().getHeaders(), authHeader);
                    }
                    if (authVal != null) {
                        ExecutorSingleOperationResp authMechanismContextResult = Operations.modifyHeader(rawApi, authHeader, authVal);
                        modifiedAtLeastOne = modifiedAtLeastOne || authMechanismContextResult.getSuccess();
                    }

                    for (CustomAuthType customAuthType : customAuthTypes) {
                        // resolve context for custom auth header keys
                        List<String> customAuthHeaderKeys = customAuthType.getHeaderKeys();
                        for (String customAuthHeaderKey: customAuthHeaderKeys) {
                            authVal = VariableResolver.resolveAuthContext(key.toString(), rawApi.getRequest().getHeaders(), customAuthHeaderKey);
                            if (authVal == null) continue;
                            ExecutorSingleOperationResp customAuthContextResult = Operations.modifyHeader(rawApi, customAuthHeaderKey, authVal);
                            modifiedAtLeastOne = modifiedAtLeastOne || customAuthContextResult.getSuccess();
                        }

                        // resolve context for custom auth body params
                        List<String> customAuthPayloadKeys = customAuthType.getPayloadKeys();
                        for (String customAuthPayloadKey: customAuthPayloadKeys) {
                            authVal = VariableResolver.resolveAuthContextForPayload(key, rawApi.getRequest().getBody(), authHeader);
                            //authVal = VariableResolver.resolveAuthContext(key.toString(), rawApi.getRequest().getHeaders(), customAuthPayloadKey);
                            if (authVal == null) continue;
                            ExecutorSingleOperationResp customAuthContextResult = Operations.modifyBodyParam(rawApi, customAuthPayloadKey, authVal);
                            modifiedAtLeastOne = modifiedAtLeastOne || customAuthContextResult.getSuccess();
                        }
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
                for (String k: rawApi.getRequest().getHeaders().keySet()) {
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

                    return Operations.modifyHeader(rawApi, k, String.join( " ", finalValue));
                }
                if (!modified) {
                    return new ExecutorSingleOperationResp(true, "");
                }
            default:
                return new ExecutorSingleOperationResp(false, "invalid operationType");

        }
    }

}
