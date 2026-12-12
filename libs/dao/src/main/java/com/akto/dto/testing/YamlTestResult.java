package com.akto.dto.testing;

import java.util.List;

public class YamlTestResult {
    
    List<GenericTestResult> testResults;
    WorkflowTest workflowTest;
    List<AiSummaryEntry> aiSummaryTraces;
    // Black-box smart testing: the display template of the class the result proved, or null (not stored).
    String smartFindingTestSubType;

    public String getSmartFindingTestSubType() {
        return smartFindingTestSubType;
    }

    public void setSmartFindingTestSubType(String smartFindingTestSubType) {
        this.smartFindingTestSubType = smartFindingTestSubType;
    }

    public YamlTestResult() {
        
    }

    public YamlTestResult(List<GenericTestResult> testResults, WorkflowTest workflowTest) {
        this.testResults = testResults;
        this.workflowTest = workflowTest;
    }

    public List<GenericTestResult> getTestResults() {
        return testResults;
    }

    public void setTestResults(List<GenericTestResult> testResults) {
        this.testResults = testResults;
    }

    public WorkflowTest getWorkflowTest() {
        return workflowTest;
    }

    public void setWorkflowTest(WorkflowTest workflowTest) {
        this.workflowTest = workflowTest;
    }

    public List<AiSummaryEntry> getAiSummaryTraces() {
        return aiSummaryTraces;
    }

    public void setAiSummaryTraces(List<AiSummaryEntry> aiSummaryTraces) {
        this.aiSummaryTraces = aiSummaryTraces;
    }

}
