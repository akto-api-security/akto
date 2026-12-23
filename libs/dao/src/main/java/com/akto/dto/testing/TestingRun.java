package com.akto.dto.testing;

import org.bson.codecs.pojo.annotations.BsonIgnore;
import org.bson.types.ObjectId;

import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

import java.util.List;

import lombok.Getter;
import lombok.Setter;

public class TestingRun {

    private ObjectId id;
    public static final String SCHEDULE_TIMESTAMP = "scheduleTimestamp";
    private int scheduleTimestamp;
    public static final String PICKED_UP_TIMESTAMP = "pickedUpTimestamp";
    private int pickedUpTimestamp;
    public static final String END_TIMESTAMP = "endTimestamp";
    private int endTimestamp;
    public static final String STATE = "state";
    private State state;
    private String userEmail;
    public static final String _TESTING_ENDPOINTS = "testingEndpoints";
    private TestingEndpoints testingEndpoints;
    private int testIdConfig;
    public static final String PERIOD_IN_SECONDS = "periodInSeconds";
    private int periodInSeconds;
    private int testRunTime;
    private int maxConcurrentRequests;
    private String triggeredBy;
    public static final String TRIGGERED_BY = "triggeredBy";

    public static final String _API_COLLECTION_ID = "testingEndpoints.apiCollectionId";
    public static final String _API_COLLECTION_ID_IN_LIST = "testingEndpoints.apisList.apiCollectionId";

    @BsonIgnore
    private String hexId;
    @BsonIgnore
    private TestingRunConfig testingRunConfig;

    public static final String NAME = "name";
    private String name;

    public static final String MINI_TESTING_SERVICE_NAME = "miniTestingServiceName";
    public static final String ALLOWED_MINI_TESTING_SERVICE_NAMES = "allowedMiniTestingServiceNames";
    private String miniTestingServiceName;
    private List<String> allowedMiniTestingServiceNames;

    public static final String SELECTED_SLACK_CHANNEL_ID = "selectedSlackChannelId";
    @Getter
    @Setter
    private int selectedSlackChannelId;

    public enum TestingRunType{
        ONE_TIME, RECURRING, CI_CD, CONTINUOUS_TESTING
    }

    public static final String SEND_SLACK_ALERT = "sendSlackAlert";
    private boolean sendSlackAlert = false;

    public static final String SEND_MS_TEAMS_ALERT = "sendMsTeamsAlert";
    private boolean sendMsTeamsAlert = false;

    public static final String DO_NOT_MARK_ISSUES_AS_FIXED = "doNotMarkIssuesAsFixed";
    private boolean doNotMarkIssuesAsFixed = false;

    public static final String RUN_AUTOMATED_TESTS = "runAutomatedTests";
    private boolean runAutomatedTests = false;
    // Free text for smart testing (values to use, or to look up), sent with each smart test as userPrompt.
    public static final String AUTOMATED_TESTS_CUSTOM_PROMPT = "automatedTestsCustomPrompt";
    private String automatedTestsCustomPrompt;
    // Whether this run's smart testing reads and adds to memory of earlier scans of each host (sent as useMemory).
    // Null: smart testing's own default.
    public static final String USE_SMART_TESTING_MEMORY = "useSmartTestingMemory";
    private Boolean useSmartTestingMemory;
    // The smart agent chosen for this run's smart testing (a copy); mini-testing sends it with every smart test.
    // Null: smart testing exactly as before.
    private SmartAgentConfig smartAgentConfig;

    public static final String DASHBOARD_CONTEXT = "dashboardContext";
    private CONTEXT_SOURCE dashboardContext;


    public TestingRun() { }

    public TestingRun(int scheduleTimestamp, String userEmail, TestingEndpoints testingEndpoints, int testIdConfig, State state, int periodInSeconds, String name, String triggeredBy, boolean sendSlackAlert) {
        this.scheduleTimestamp = scheduleTimestamp;
        this.testRunTime = -1;
        this.maxConcurrentRequests = -1;
        this.endTimestamp = -1;
        this.pickedUpTimestamp = -1;
        this.userEmail = userEmail;
        this.testingEndpoints = testingEndpoints;
        this.testIdConfig = testIdConfig;
        this.state = state;
        this.periodInSeconds = periodInSeconds;
        this.name = name;
        this.triggeredBy = triggeredBy;
        this.sendSlackAlert = sendSlackAlert;
    }
    public TestingRun(int scheduleTimestamp, String userEmail, TestingEndpoints testingEndpoints, int testIdConfig, State state, int periodInSeconds, String name, int testRunTime, int maxConcurrentRequests, boolean sendSlackAlert, String miniTestingServiceName) {
        this.scheduleTimestamp = scheduleTimestamp;
        this.testRunTime = testRunTime;
        this.maxConcurrentRequests = maxConcurrentRequests;
        this.endTimestamp = -1;
        this.pickedUpTimestamp = -1;
        this.userEmail = userEmail;
        this.testingEndpoints = testingEndpoints;
        this.testIdConfig = testIdConfig;
        this.state = state;
        this.periodInSeconds = periodInSeconds;
        this.name = name;
        this.sendSlackAlert = sendSlackAlert;
        this.miniTestingServiceName = miniTestingServiceName;
    }

    public TestingRunConfig getTestingRunConfig() {
        return testingRunConfig;
    }

    public void setTestingRunConfig(TestingRunConfig testingRunConfig) {
        this.testingRunConfig = testingRunConfig;
    }

    public int getTestRunTime() {
        return testRunTime;
    }

    public void setTestRunTime(int testRunTime) {
        this.testRunTime = testRunTime;
    }

    public int getMaxConcurrentRequests() {
        return maxConcurrentRequests;
    }

    public void setMaxConcurrentRequests(int maxConcurrentRequests) {
        this.maxConcurrentRequests = maxConcurrentRequests;
    }

    // if u r adding anything here make sure to add to stopAllTests() method too
    public enum State {
        SCHEDULED, RUNNING, STOPPED, COMPLETED, FAILED
    }

    public ObjectId getId() {
        return id;
    }

    public void setId(ObjectId id) {
        this.id = id;
    }

    public int getScheduleTimestamp() {
        return scheduleTimestamp;
    }

    public void setScheduleTimestamp(int scheduleTimestamp) {
        this.scheduleTimestamp = scheduleTimestamp;
    }

    public int getEndTimestamp() {
        return endTimestamp;
    }

    public void setEndTimestamp(int endTimestamp) {
        this.endTimestamp = endTimestamp;
    }

    public String getUserEmail() {
        return userEmail;
    }

    public void setUserEmail(String userEmail) {
        this.userEmail = userEmail;
    }

    public TestingEndpoints getTestingEndpoints() {
        return testingEndpoints;
    }

    public void setTestingEndpoints(TestingEndpoints testingEndpoints) {
        this.testingEndpoints = testingEndpoints;
    }

    public int getTestIdConfig() {
        return testIdConfig;
    }

    public void setTestIdConfig(int testIdConfig) {
        this.testIdConfig = testIdConfig;
    }

    public int getPickedUpTimestamp() {
        return pickedUpTimestamp;
    }

    public void setPickedUpTimestamp(int pickedUpTimestamp) {
        this.pickedUpTimestamp = pickedUpTimestamp;
    }

    public int getPeriodInSeconds() {
        return this.periodInSeconds;
    }

    public void setPeriodInSeconds(int periodInSeconds) {
        this.periodInSeconds = periodInSeconds;
    }

    public State getState() {
        return this.state;
    }

    public void setState(State state) {
        this.state = state;
    }

    public String getHexId() {
        if (hexId == null) return this.id.toHexString();
        return this.hexId;
    }

    public String getName() {
        return this.name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getTriggeredBy() {
        return triggeredBy;
    }

    public void setTriggeredBy(String triggeredBy) {
        this.triggeredBy = triggeredBy;
    }

    public boolean isSendSlackAlert() {
        return sendSlackAlert;
    }

    public boolean getSendSlackAlert() {
        return sendSlackAlert;
    }

    public void setSendSlackAlert(boolean sendSlackAlert) {
        this.sendSlackAlert = sendSlackAlert;
    }

    public boolean isSendMsTeamsAlert() {
        return sendMsTeamsAlert;
    }

    public boolean getSendMsTeamsAlert() {
        return sendMsTeamsAlert;
    }

    public void setSendMsTeamsAlert(boolean sendMsTeamsAlert) {
        this.sendMsTeamsAlert = sendMsTeamsAlert;
    }

    public String getMiniTestingServiceName() {
        return miniTestingServiceName;
    }

    public void setMiniTestingServiceName(String miniTestingServiceName) {
        this.miniTestingServiceName = miniTestingServiceName;
    }

    public List<String> getAllowedMiniTestingServiceNames() {
        return allowedMiniTestingServiceNames;
    }

    public void setAllowedMiniTestingServiceNames(List<String> allowedMiniTestingServiceNames) {
        this.allowedMiniTestingServiceNames = allowedMiniTestingServiceNames;
    }

    public boolean getDoNotMarkIssuesAsFixed() {
        return doNotMarkIssuesAsFixed;
    }

    public void setDoNotMarkIssuesAsFixed(boolean doNotMarkIssuesAsFixed) {
        this.doNotMarkIssuesAsFixed = doNotMarkIssuesAsFixed;
    }

    public boolean getRunAutomatedTests() {
        return runAutomatedTests;
    }

    public void setRunAutomatedTests(boolean runAutomatedTests) {
        this.runAutomatedTests = runAutomatedTests;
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

    public Boolean getUseSmartTestingMemory() {
        return useSmartTestingMemory;
    }

    public void setUseSmartTestingMemory(Boolean useSmartTestingMemory) {
        this.useSmartTestingMemory = useSmartTestingMemory;
    }

    public CONTEXT_SOURCE getDashboardContext() {
        return dashboardContext;
    }

    public void setDashboardContext(CONTEXT_SOURCE dashboardContext) {
        this.dashboardContext = dashboardContext;
    }


    @Override
    public String toString() {
        return "{" +
            " id='" + getId() + "'" +
            ", scheduleTimestamp='" + getScheduleTimestamp() + "'" +
            ", pickedUpTimestamp='" + getPickedUpTimestamp() + "'" +
            ", endTimestamp='" + getEndTimestamp() + "'" +
            ", state='" + getState() + "'" +
            ", userEmail='" + getUserEmail() + "'" +
            ", testingEndpoints='" + getTestingEndpoints() + "'" +
            ", testIdConfig='" + getTestIdConfig() + "'" +
            ", periodInSeconds='" + getPeriodInSeconds() + "'" +
            ", name='" + getName() + "'" +
            "}";
    }

    public static String findTestType(TestingRun testingRun, TestingRunResultSummary trrs) {
        String testType = "ONE_TIME";
        if(testingRun.getPeriodInSeconds()>0) testType = "SCHEDULED DAILY";
        if (trrs.getMetadata() != null) testType = "CI_CD";
        return testType;
    }



}