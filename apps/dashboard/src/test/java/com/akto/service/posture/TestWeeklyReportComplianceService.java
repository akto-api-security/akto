package com.akto.service.posture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.akto.dto.threat_detection.ComplianceClauseCoverage;
import com.akto.dto.threat_detection.ComplianceClauseCoverage.ClauseHit;
import com.akto.util.compliance.ComplianceSubClauseCatalog.SubClause;

public class TestWeeklyReportComplianceService {

    @Test
    public void guardrailCoveredCountsClausesHitInTheWindowOnly() {
        ComplianceClauseCoverage doc = new ComplianceClauseCoverage();
        Map<String, List<ClauseHit>> hits = new HashMap<>();
        hits.put("LLM01 - Prompt Injection", Arrays.asList(hit(150), hit(50)));
        hits.put("LLM02 - Sensitive Information Disclosure", Collections.singletonList(hit(50)));
        hits.put("LLM06 - Excessive Agency", Collections.<ClauseHit>emptyList());
        doc.setClauseHits(hits);

        Set<String> covered = WeeklyReportComplianceService.guardrailCovered(doc, 100, 200);
        assertEquals(Collections.singleton("LLM01 - Prompt Injection"), covered);
        assertEquals(1, PostureService.countCoveredClauses(doc, 100, 200));
        assertTrue(WeeklyReportComplianceService.guardrailCovered(null, 100, 200).isEmpty());
    }

    @Test
    public void matchClauseAcceptsIdCodeAndLabel() {
        SubClause byCode = WeeklyReportComplianceService.matchClause("OWASP LLM", "LLM01: Prompt Injection");
        assertEquals("LLM01 - Prompt Injection", byCode.label);

        SubClause byLabel = WeeklyReportComplianceService.matchClause("OWASP LLM", "llm01 - prompt injection");
        assertEquals("LLM01", byLabel.id);

        SubClause byId = WeeklyReportComplianceService.matchClause("NIST AI Risk Management Framework", "Govern");
        assertEquals("GOVERN - AI risk governance and culture", byId.label);

        assertNull(WeeklyReportComplianceService.matchClause("OWASP LLM", "LLM"));
        assertNull(WeeklyReportComplianceService.matchClause("OWASP LLM", ""));
    }

    @Test
    public void redTeamMarksTestedAndFailedClauses() {
        WeeklyReportComplianceService.RedTeam out = new WeeklyReportComplianceService.RedTeam();
        int[] unmatched = {0};

        Map<String, List<String>> passing = new LinkedHashMap<>();
        passing.put("OWASP LLM", Collections.singletonList("LLM01 - Prompt Injection"));
        WeeklyReportComplianceService.addTestResult(out, passing, 4, 0, unmatched);

        Map<String, List<String>> failing = new LinkedHashMap<>();
        failing.put("owasp llm", Arrays.asList("LLM01", "LLM02", "not a clause"));
        failing.put("OWASP AGENTIC", Collections.singletonList("Agentic01"));
        WeeklyReportComplianceService.addTestResult(out, failing, 1, 2, unmatched);

        // A test that did not run covers nothing.
        WeeklyReportComplianceService.addTestResult(out, passing, 0, 0, unmatched);

        assertEquals(setOf("LLM01 - Prompt Injection", "LLM02 - Sensitive Information Disclosure"),
                out.tested.get("OWASP LLM"));
        assertEquals(setOf("LLM01 - Prompt Injection", "LLM02 - Sensitive Information Disclosure"),
                out.failed.get("OWASP LLM"));
        assertEquals(Collections.singleton("Agentic01 - Agent Goal Manipulation"),
                out.tested.get("OWASP Agentic Top 10"));
        assertEquals(1, unmatched[0]);
    }

    @Test
    public void uncoveredListsCatalogIdsNotInTheCoveredSet() {
        List<String> uncovered = WeeklyReportComplianceService.uncoveredIds(
                "NIST AI Risk Management Framework",
                Collections.singleton("GOVERN - AI risk governance and culture"));
        assertEquals(Arrays.asList("MAP", "MEASURE", "MANAGE"), uncovered);
    }

    @Test
    public void combinedCoverageIsTheUnionOfGuardrailAndRedTeamClauses() {
        Set<String> guardrail = WeeklyReportComplianceService.guardrailCovered(coverageDoc(
                "LLM01 - Prompt Injection", 150), 100, 200);
        Set<String> redTeam = setOf("LLM01 - Prompt Injection", "LLM06 - Excessive Agency");
        Set<String> combined = new java.util.LinkedHashSet<>(guardrail);
        combined.addAll(redTeam);
        assertEquals(2, combined.size());
    }

    private static ComplianceClauseCoverage coverageDoc(String label, int ts) {
        ComplianceClauseCoverage doc = new ComplianceClauseCoverage();
        Map<String, List<ClauseHit>> hits = new HashMap<>();
        hits.put(label, Collections.singletonList(hit(ts)));
        doc.setClauseHits(hits);
        return doc;
    }

    private static ClauseHit hit(int ts) {
        return new ClauseHit("ref", ts, "policy");
    }

    private static Set<String> setOf(String... values) {
        return new java.util.LinkedHashSet<>(Arrays.asList(values));
    }
}
