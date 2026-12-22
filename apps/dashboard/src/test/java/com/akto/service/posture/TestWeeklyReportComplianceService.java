package com.akto.service.posture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.mongodb.BasicDBObject;

public class TestWeeklyReportComplianceService {

    @Test
    public void frameworkLabelMergesSpellingsAndKeepsUnknownKeys() {
        assertEquals("ISO 27001", WeeklyReportComplianceService.frameworkLabel("ISO 27001"));
        assertEquals("CIS Controls", WeeklyReportComplianceService.frameworkLabel("CIS CONTROLS"));
        assertEquals("OWASP Agentic Top 10", WeeklyReportComplianceService.frameworkLabel("OWASP AGENTIC"));
        assertEquals("OWASP Agentic Top 10", WeeklyReportComplianceService.frameworkLabel("OWASP AGENTIC TOP 10"));
        assertEquals("Custom Framework", WeeklyReportComplianceService.frameworkLabel("Custom Framework"));
        assertNull(WeeklyReportComplianceService.frameworkLabel(" "));
    }

    @Test
    public void anIssueCountsOncePerFrameworkEvenWithSeveralClausesOrSpellings() {
        Map<String, List<String>> compliance = new LinkedHashMap<>();
        compliance.put("ISO 27001", Arrays.asList("A.5.15", "A.8.20"));
        compliance.put("OWASP AGENTIC", Collections.singletonList("Agentic01"));
        compliance.put("OWASP AGENTIC TOP 10", Collections.singletonList("Agentic02"));

        Set<String> frameworks = WeeklyReportComplianceService.frameworksOf(compliance);
        assertEquals(2, frameworks.size());
        assertTrue(frameworks.contains("ISO 27001"));
        assertTrue(frameworks.contains("OWASP Agentic Top 10"));
    }

    @Test
    public void rowsSortByThisWeekThenByAll() {
        Map<String, WeeklyReportComplianceService.Counts> counts = new HashMap<>();
        counts.put("SOC 2", counts(10, 1));
        counts.put("ISO 27001", counts(8, 4));
        counts.put("OWASP LLM", counts(8, 4));
        counts.put("Empty", counts(0, 0));

        List<BasicDBObject> rows = WeeklyReportComplianceService.rankedRows(counts, 0);
        assertEquals(Arrays.asList("ISO 27001", "OWASP LLM", "SOC 2"), labels(rows));
        assertEquals(4, rows.get(0).getInt("thisWeek"));
        assertEquals(10, rows.get(2).getInt("total"));
    }

    @Test
    public void rankedRowsCanKeepOnlyTheTopCategories() {
        Map<String, WeeklyReportComplianceService.Counts> counts = new HashMap<>();
        counts.put("MCP Security", counts(9, 2));
        counts.put("Tool Misuse", counts(4, 3));
        counts.put("Broken Auth", counts(1, 0));

        List<BasicDBObject> rows = WeeklyReportComplianceService.rankedRows(counts, 2);
        assertEquals(Arrays.asList("Tool Misuse", "MCP Security"), labels(rows));
    }

    private static WeeklyReportComplianceService.Counts counts(int total, int thisWeek) {
        WeeklyReportComplianceService.Counts counts = new WeeklyReportComplianceService.Counts();
        counts.total = total;
        counts.thisWeek = thisWeek;
        return counts;
    }

    private static List<String> labels(List<BasicDBObject> rows) {
        List<String> labels = new ArrayList<>();
        for (BasicDBObject row : rows) labels.add(row.getString("label"));
        return labels;
    }
}
