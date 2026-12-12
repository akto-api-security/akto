package com.akto.dto.testing;

import java.util.List;

public class YamlTestResult {
    
    List<GenericTestResult> testResults;
    WorkflowTest workflowTest;
    List<AiSummaryEntry> aiSummaryTraces;
    // Black-box smart testing: the vulnerability class the result proved (e.g. SQL_INJECTION), or null (not stored).
    String smartFindingClass;

    public String getSmartFindingClass() {
        return smartFindingClass;
    }

    public void setSmartFindingClass(String smartFindingClass) {
        this.smartFindingClass = smartFindingClass;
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
