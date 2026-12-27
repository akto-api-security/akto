package com.akto.testing.kafka_utils;


import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.akto.dto.ApiCollection;
import com.akto.dto.testing.SmartAgentConfig;
import com.akto.dto.testing.TestingRun;
import com.akto.dto.ApiInfo;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.RawApi;
import com.akto.dto.test_editor.TestConfig;
import com.akto.dto.testing.TestingRunConfig;
import com.akto.dto.testing.TestingRunResult;
import com.akto.dto.testing.TestingRunResultSummary;
import com.akto.jsonrpc.McpToolDescriptionsRegistry;
import com.akto.store.TestingUtil;

public class TestingConfigurations {

    private static final TestingConfigurations instance = new TestingConfigurations();

    private TestingUtil testingUtil;
    private TestingRunConfig testingRunConfig;
    private boolean debug;
    private int maxConcurrentRequest;
    private List<TestingRunResult> testingRunResultList;
    private TestingRunResultSummary rerunTestingRunResultSummary;
    Map<String, TestConfig> testConfigMap;
    private  Map<ApiInfoKey, RawApi> rawApiMap = new HashMap<>();
    private boolean doNotMarkIssuesAsFixed;
    private int maxAgentTokens = -1;
    private final AtomicLong runningAgentTokenCount = new AtomicLong(0);
    private Map<String, String> mcpToolDescriptions = new HashMap<>();
    private Map<Integer, ApiCollection> apiCollectionMap = new HashMap<>();
    // smart testing, as in mini-testing: set per run from the TestingRun (off unless the run turns it on)
    private boolean runAutomatedTests;
    private String automatedTestsCustomPrompt;
    private Boolean useSmartTestingMemory;
    private SmartAgentConfig smartAgentConfig;
    private List<Map<String, Object>> agentModels;
    private String smartTestingNote; // shown on each smart test's steps (e.g. agent files that could not be read)
    // this run's smart tests, for the run's closing log line
    private final AtomicLong smartTests = new AtomicLong();
    private final AtomicLong smartTestsVulnerable = new AtomicLong();
    private final AtomicLong smartTestsSkipped = new AtomicLong();
    private final AtomicLong smartVerifications = new AtomicLong();

    private TestingConfigurations() {
    }

    public static TestingConfigurations getInstance() {
        return instance;
    }

    public synchronized void init(TestingUtil testingUtil, TestingRunConfig testingRunConfig, boolean debug, Map<String, TestConfig> testConfigMap, int maxConcurrentRequests, boolean doNotMarkIssuesAsFixed, int maxAgentTokens) {
        this.testingUtil = testingUtil;
        this.testingRunConfig = testingRunConfig;
        this.debug = debug;
        this.testConfigMap = testConfigMap;
        this.maxConcurrentRequest = maxConcurrentRequests == -1 ? 10 : maxConcurrentRequests;
        this.doNotMarkIssuesAsFixed = doNotMarkIssuesAsFixed;
        this.maxAgentTokens = maxAgentTokens;
        this.runningAgentTokenCount.set(0);
        this.mcpToolDescriptions = new HashMap<>();
    }

    public void addAgentTokens(int tokens) {
        runningAgentTokenCount.addAndGet(tokens);
    }

    public boolean isAgentTokenLimitExceeded() {
        return maxAgentTokens != -1 && runningAgentTokenCount.get() >= maxAgentTokens;
    }

    public boolean isDebug() {
        return debug;
    }

    public TestingRunConfig getTestingRunConfig() {
        return testingRunConfig;
    }

    public TestingUtil getTestingUtil() {
        return testingUtil;
    }

    public Map<String, TestConfig> getTestConfigMap() {
        return testConfigMap;
    }

    public int getMaxConcurrentRequest() {
        return maxConcurrentRequest;
    }

    public void setMaxConcurrentRequest(int maxConcurrentRequest) {
        this.maxConcurrentRequest = maxConcurrentRequest;
    }

    public Map<ApiInfoKey, RawApi> getRawApiMap() {
        return rawApiMap;
    }

    public void setRawApiMap(Map<ApiInfoKey, RawApi> rawApiMap) {
        this.rawApiMap = rawApiMap;
    }

    public List<TestingRunResult> getTestingRunResultList() {
        return testingRunResultList;
    }

    public void setTestingRunResultList(List<TestingRunResult> testingRunResultList) {
        this.testingRunResultList = testingRunResultList;
    }

    public TestingRunResult getTestingRunResultForApiKeyInfo(ApiInfo.ApiInfoKey apiInfoKey, String testSubCategory) {
        if (testingRunResultList == null || apiInfoKey == null || testSubCategory == null) {
            return null;
        }

        return testingRunResultList.stream()
                .filter(result -> apiInfoKey.equals(result.getApiInfoKey()) && testSubCategory.equals(result.getTestSubType()))
                .findFirst()
                .orElse(null);
    }

    public TestingRunResultSummary getRerunTestingRunResultSummary() {
        return rerunTestingRunResultSummary;
    }

    public void setRerunTestingRunResultSummary(TestingRunResultSummary rerunTestingRunResultSummary) {
        this.rerunTestingRunResultSummary = rerunTestingRunResultSummary;
    }

    public void insertRawApi(ApiInfoKey apiInfoKey, RawApi rawApi) {
        if (rawApi == null || apiInfoKey == null) return;
        instance.rawApiMap.put(apiInfoKey, rawApi);
    }

    public RawApi getRawApi(ApiInfoKey apiInfoKey) {
        if (apiInfoKey == null) return null;
        return instance.rawApiMap.get(apiInfoKey);
    }

    public boolean getDoNotMarkIssuesAsFixed() {
        return doNotMarkIssuesAsFixed;
    }

    public void setDoNotMarkIssuesAsFixed(boolean doNotMarkIssuesAsFixed) {
        this.doNotMarkIssuesAsFixed = doNotMarkIssuesAsFixed;
    }

    public Map<Integer, ApiCollection> getApiCollectionMap() {
        return apiCollectionMap;
    }

    public void setApiCollectionMap(Map<Integer, ApiCollection> apiCollectionMap) {
        this.apiCollectionMap = apiCollectionMap;
    }
    /** The run's smart testing settings; a run without them (or null) turns smart testing off and clears the rest. */
    public synchronized void setSmartTesting(TestingRun testingRun) {
        this.runAutomatedTests = testingRun != null && testingRun.getRunAutomatedTests();
        this.automatedTestsCustomPrompt = testingRun != null ? testingRun.getAutomatedTestsCustomPrompt() : null;
        this.useSmartTestingMemory = testingRun != null ? testingRun.getUseSmartTestingMemory() : null;
        this.smartAgentConfig = testingRun != null ? testingRun.getSmartAgentConfig() : null;
        this.agentModels = null;
        this.smartTestingNote = null;
        this.smartTests.set(0);
        this.smartTestsVulnerable.set(0);
        this.smartTestsSkipped.set(0);
        this.smartVerifications.set(0);
    }

    public void countSmartTest(boolean vulnerable, boolean skipped) {
        smartTests.incrementAndGet();
        if (vulnerable) smartTestsVulnerable.incrementAndGet();
        if (skipped) smartTestsSkipped.incrementAndGet();
    }

    public void countSmartVerification() {
        smartVerifications.incrementAndGet();
    }

    /** One line for the run's log: how its smart testing went. */
    public String smartTestingSummary() {
        return smartTests.get() + " smart test(s): " + smartTestsVulnerable.get() + " vulnerable, " + smartTestsSkipped.get()
                + " skipped; " + smartVerifications.get() + " template finding(s) verified by smart testing";
    }

    public String getSmartTestingNote() {
        return smartTestingNote;
    }

    public void setSmartTestingNote(String smartTestingNote) {
        this.smartTestingNote = smartTestingNote;
    }

    /** What this module read for the run's smart testing: the agent with its files' text, and the account's models. */
    public synchronized void setSmartTestingData(SmartAgentConfig smartAgentWithFiles, List<Map<String, Object>> agentModels) {
        this.smartAgentConfig = smartAgentWithFiles;
        this.agentModels = agentModels;
    }

    public List<Map<String, Object>> getAgentModels() {
        return agentModels;
    }

    public boolean isRunAutomatedTests() {
        return runAutomatedTests;
    }

    public void setRunAutomatedTests(boolean runAutomatedTests) {
        this.runAutomatedTests = runAutomatedTests;
    }

    public Boolean getUseSmartTestingMemory() {
        return useSmartTestingMemory;
    }

    public String getAutomatedTestsCustomPrompt() {
        return automatedTestsCustomPrompt;
    }

    public void setAutomatedTestsCustomPrompt(String automatedTestsCustomPrompt) {
        this.automatedTestsCustomPrompt = automatedTestsCustomPrompt;
    }

    public SmartAgentConfig getSmartAgentConfig() {
        return smartAgentConfig;
    }

    public void setSmartAgentConfig(SmartAgentConfig smartAgentConfig) {
        this.smartAgentConfig = smartAgentConfig;
    }

}
