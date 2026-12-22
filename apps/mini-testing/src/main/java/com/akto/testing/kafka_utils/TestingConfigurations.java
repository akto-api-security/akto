package com.akto.testing.kafka_utils;


import com.akto.dto.testing.SmartAgentConfig;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.akto.dto.ApiInfo;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.RawApi;
import com.akto.dto.test_editor.TestConfig;
import com.akto.dto.testing.TestingRunConfig;
import com.akto.dto.testing.TestingRunResult;
import com.akto.dto.testing.TestingRunResultSummary;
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
    private boolean runAutomatedTests;
    private String automatedTestsCustomPrompt;
    // the run's choice about memory of earlier scans (null: smart testing's default), sent with every smart test
    private Boolean useSmartTestingMemory;
    // the run's smart agent (null: none), sent with every smart test
    private SmartAgentConfig smartAgentConfig;
    private String dashboardContext;

    private TestingConfigurations() {
    }

    public static TestingConfigurations getInstance() {
        return instance;
    }

    public synchronized void init(TestingUtil testingUtil, TestingRunConfig testingRunConfig, boolean debug, Map<String, TestConfig> testConfigMap, int maxConcurrentRequests, boolean doNotMarkIssuesAsFixed, boolean runAutomatedTests) {
        // Scope ApiInfoMetaCache to one testing run, not the whole (long-lived) JVM - see its own
        // class doc for why apiAccessTypes/collectionIds can't be cached across runs like
        // ApiCollectionMetaCache's tags can.
        com.akto.util.ApiInfoMetaCache.clear();
        this.testingUtil = testingUtil;
        this.testingRunConfig = testingRunConfig;
        this.debug = debug;
        this.testConfigMap = testConfigMap;
        this.maxConcurrentRequest = maxConcurrentRequests == -1 ? 10 : maxConcurrentRequests;
        this.doNotMarkIssuesAsFixed = doNotMarkIssuesAsFixed;
        this.runAutomatedTests = runAutomatedTests;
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

    public TestingRunResultSummary getRerunTestingRunResultSummary() {
        return rerunTestingRunResultSummary;
    }

    public void setRerunTestingRunResultSummary(TestingRunResultSummary rerunTestingRunResultSummary) {
        this.rerunTestingRunResultSummary = rerunTestingRunResultSummary;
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



    public List<TestingRunResult> getTestingRunResultList() {
        return testingRunResultList;
    }

    public void setTestingRunResultList(List<TestingRunResult> testingRunResultList) {
        this.testingRunResultList = testingRunResultList;
    }

    public boolean getDoNotMarkIssuesAsFixed() {
        return doNotMarkIssuesAsFixed;
    }

    public void setDoNotMarkIssuesAsFixed(boolean doNotMarkIssuesAsFixed) {
        this.doNotMarkIssuesAsFixed = doNotMarkIssuesAsFixed;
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

    public void setUseSmartTestingMemory(Boolean useSmartTestingMemory) {
        this.useSmartTestingMemory = useSmartTestingMemory;
    }

    public SmartAgentConfig getSmartAgentConfig() {
        return smartAgentConfig;
    }

    public void setSmartAgentConfig(SmartAgentConfig smartAgentConfig) {
        this.smartAgentConfig = smartAgentConfig;
    }

    public String getAutomatedTestsCustomPrompt() {
        return automatedTestsCustomPrompt;
    }

    public void setAutomatedTestsCustomPrompt(String automatedTestsCustomPrompt) {
        this.automatedTestsCustomPrompt = automatedTestsCustomPrompt;
    }

    public String getDashboardContext() {
        return dashboardContext;
    }

    public void setDashboardContext(String dashboardContext) {
        this.dashboardContext = dashboardContext;
    }

}