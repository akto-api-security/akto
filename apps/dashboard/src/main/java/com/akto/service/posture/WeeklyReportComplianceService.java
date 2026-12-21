package com.akto.service.posture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bson.conversions.Bson;

import com.akto.dao.GuardrailPoliciesDao;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.dao.threat_detection.ComplianceClauseCoverageDao;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.testing.ComplianceMapping;
import com.akto.dto.threat_detection.ComplianceClauseCoverage;
import com.akto.dto.threat_detection.ComplianceClauseCoverage.ClauseHit;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.Constants;
import com.akto.util.compliance.ComplianceSubClauseCatalog;
import com.akto.util.compliance.ComplianceSubClauseCatalog.SubClause;
import com.akto.util.enums.GlobalEnums;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.CategoryWiseStatsUtils;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;

/**
 * Compliance numbers for the Atlas and Argus weekly reports, for one report week and the week before it.
 * Guardrail coverage comes from the clause hits the compliance scan stored. Argus also counts the
 * clauses its red-team tests exercised, mapped through each test's compliance clauses.
 * Clauses are keyed by their catalog label, which is what the scan stores.
 */
public final class WeeklyReportComplianceService {

    private static final LoggerMaker loggerMaker = new LoggerMaker(WeeklyReportComplianceService.class, LogDb.DASHBOARD);
    private static final int WEEK = 7 * 24 * 60 * 60;
    private static final int MAX_FRAMEWORKS = 6;
    private static final int TOP_ROWS = 5;
    private static final String REDTEAM_DASHBOARD_CATEGORY = "Agentic Security";

    private WeeklyReportComplianceService() {}

    public static BasicDBObject build(int weekStart, int weekEnd, CONTEXT_SOURCE contextSource) {
        int lastStart = weekStart - WEEK;
        int lastEnd = weekStart - 1;
        boolean argus = contextSource == CONTEXT_SOURCE.AGENTIC;

        List<ComplianceClauseCoverage> docs = ComplianceClauseCoverageDao.instance.findAllCoverage();
        Map<String, ComplianceClauseCoverage> docByFramework = new HashMap<>();
        int lastScannedAt = 0;
        for (ComplianceClauseCoverage doc : docs) {
            if (doc == null || doc.getId() == null) continue;
            docByFramework.put(doc.getId(), doc);
            lastScannedAt = Math.max(lastScannedAt, doc.getLastScannedAt());
        }

        RedTeam redTeam = argus ? redTeamClauses(weekStart, weekEnd) : null;
        RedTeam redTeamLast = argus ? redTeamClauses(lastStart, lastEnd) : null;

        List<BasicDBObject> rows = new ArrayList<>();
        for (String framework : ComplianceSubClauseCatalog.frameworks()) {
            int total = ComplianceSubClauseCatalog.totalClauses(framework);
            if (total <= 0) continue;
            ComplianceClauseCoverage doc = docByFramework.get(framework);
            Set<String> guardrail = guardrailCovered(doc, weekStart, weekEnd);
            Set<String> guardrailLast = guardrailCovered(doc, lastStart, lastEnd);
            // Same window rule as the posture page's framework readiness count.
            if (doc != null && (guardrail.size() != PostureService.countCoveredClauses(doc, weekStart, weekEnd)
                    || guardrailLast.size() != PostureService.countCoveredClauses(doc, lastStart, lastEnd))) {
                loggerMaker.warn("Weekly report compliance: covered clause count differs from posture for " + framework);
            }

            Set<String> covered = new LinkedHashSet<>(guardrail);
            Set<String> coveredLast = new LinkedHashSet<>(guardrailLast);
            BasicDBObject row = new BasicDBObject();
            row.put("framework", framework);
            row.put("totalClauses", total);
            if (argus) {
                Set<String> tested = redTeam.tested.getOrDefault(framework, Collections.<String>emptySet());
                Set<String> testedLast = redTeamLast.tested.getOrDefault(framework, Collections.<String>emptySet());
                covered.addAll(tested);
                coveredLast.addAll(testedLast);
                row.put("redTeamCovered", tested.size());
                row.put("lastRedTeamCovered", testedLast.size());
                row.put("redTeamFailed", redTeam.failed.getOrDefault(framework, Collections.<String>emptySet()).size());
            }
            if (covered.isEmpty() && coveredLast.isEmpty()) continue;
            row.put("covered", covered.size());
            row.put("lastCovered", coveredLast.size());
            row.put("coveredLabels", covered);
            rows.add(row);
        }
        rows.sort((a, b) -> Integer.compare(b.getInt("covered"), a.getInt("covered")));
        if (rows.size() > MAX_FRAMEWORKS) rows = new ArrayList<>(rows.subList(0, MAX_FRAMEWORKS));

        List<String> uncovered = new ArrayList<>();
        for (BasicDBObject row : rows) {
            @SuppressWarnings("unchecked")
            Set<String> covered = (Set<String>) row.remove("coveredLabels");
            uncovered.addAll(uncoveredIds(row.getString("framework"), covered));
        }

        BasicDBObject response = new BasicDBObject();
        response.put("frameworks", rows);
        response.put("uncovered", uncovered);
        response.put("lastScannedAt", lastScannedAt);
        response.put("mapped", mappedFrameworks(ComplianceClauseScanService.policyNamesByFramework(
                GuardrailPoliciesDao.instance.findAllSortedByCreatedTimestamp(0, 5000))));
        if (argus) {
            response.put("failing", failingClauses(weekEnd));
        } else {
            response.put("violated", violatedClauses(docs, weekStart, weekEnd));
        }
        return response;
    }

    /** Frameworks active policies are mapped to, whether or not a scan observed them. */
    static List<BasicDBObject> mappedFrameworks(Map<String, Set<String>> policyNamesByFramework) {
        List<BasicDBObject> mapped = new ArrayList<>();
        if (policyNamesByFramework == null) return mapped;
        for (Map.Entry<String, Set<String>> e : policyNamesByFramework.entrySet()) {
            int total = ComplianceSubClauseCatalog.totalClauses(e.getKey());
            if (total <= 0) continue;
            int policies = e.getValue() == null ? 0 : e.getValue().size();
            mapped.add(new BasicDBObject("framework", e.getKey())
                    .append("totalClauses", total)
                    .append("policies", policies));
        }
        mapped.sort((a, b) -> Integer.compare(b.getInt("policies"), a.getInt("policies")));
        return mapped;
    }

    /** Short ids of a framework's catalog clauses that are not in the covered set. */
    static List<String> uncoveredIds(String framework, Set<String> coveredLabels) {
        List<String> ids = new ArrayList<>();
        for (SubClause clause : ComplianceSubClauseCatalog.subClausesFor(framework)) {
            if (coveredLabels == null || !coveredLabels.contains(clause.label)) ids.add(clause.id);
        }
        return ids;
    }

    /** Catalog labels of a framework with at least one guardrail hit in the window. */
    static Set<String> guardrailCovered(ComplianceClauseCoverage doc, int startTs, int endTs) {
        Set<String> labels = new LinkedHashSet<>();
        if (doc == null || doc.getClauseHits() == null) return labels;
        for (Map.Entry<String, List<ClauseHit>> e : doc.getClauseHits().entrySet()) {
            if (e.getValue() == null) continue;
            for (ClauseHit hit : e.getValue()) {
                if (hit != null && hit.getTimestamp() >= startTs && hit.getTimestamp() <= endTs) {
                    labels.add(e.getKey());
                    break;
                }
            }
        }
        return labels;
    }

    /**
     * The catalog clause a test's compliance string names, or null. Tries the leading code
     * ("LLM01" in "LLM01: Prompt Injection") and then the whole string against the clause id and label,
     * ignoring case and punctuation.
     */
    static SubClause matchClause(String framework, String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String trimmed = raw.trim();
        int cut = trimmed.indexOf(" - ");
        int colon = trimmed.indexOf(':');
        if (colon >= 0 && (cut < 0 || colon < cut)) cut = colon;
        String code = cut > 0 ? trimmed.substring(0, cut).trim() : trimmed;
        SubClause byId = ComplianceSubClauseCatalog.findById(framework, code);
        if (byId != null) return byId;
        String normalized = normalize(trimmed);
        for (SubClause clause : ComplianceSubClauseCatalog.subClausesFor(framework)) {
            if (normalize(clause.label).equals(normalized) || normalize(clause.id).equals(normalized)) return clause;
        }
        return null;
    }

    /** Per framework: clauses whose tests ran, and clauses whose tests failed. */
    static final class RedTeam {
        final Map<String, Set<String>> tested = new HashMap<>();
        final Map<String, Set<String>> failed = new HashMap<>();
    }

    /** Adds one test's result to the frameworks and clauses its compliance map names. */
    static void addTestResult(RedTeam out, Map<String, List<String>> complianceMap, int pass, int fail, int[] unmatched) {
        if (complianceMap == null || pass + fail <= 0) return;
        for (Map.Entry<String, List<String>> e : complianceMap.entrySet()) {
            String framework = canonicalFramework(e.getKey());
            if (framework == null || e.getValue() == null) continue;
            for (String raw : e.getValue()) {
                SubClause clause = matchClause(framework, raw);
                if (clause == null) {
                    unmatched[0]++;
                    continue;
                }
                out.tested.computeIfAbsent(framework, k -> new LinkedHashSet<>()).add(clause.label);
                if (fail > 0) out.failed.computeIfAbsent(framework, k -> new LinkedHashSet<>()).add(clause.label);
            }
        }
    }

    /** Catalog framework for a compliance key. Test compliance files also spell the agentic framework "OWASP AGENTIC". */
    static String canonicalFramework(String raw) {
        String canonical = ComplianceSubClauseCatalog.canonicalFramework(raw);
        if (canonical != null) return canonical;
        return "owaspagentic".equals(normalize(raw)) ? "OWASP Agentic Top 10" : null;
    }

    private static RedTeam redTeamClauses(int startTs, int endTs) {
        RedTeam out = new RedTeam();
        List<Map<String, Object>> scores = CategoryWiseStatsUtils.getCategoryWiseScores(
                CategoryWiseStatsUtils.DataSource.REDTEAMING, startTs, endTs, REDTEAM_DASHBOARD_CATEGORY, null);
        Map<String, Map<String, List<String>>> maps = complianceMaps(testIds(scores));
        int[] unmatched = {0};
        for (Map<String, Object> score : scores) {
            String testId = String.valueOf(score.get("categoryName"));
            addTestResult(out, maps.get(testId), intOf(score.get("pass")), intOf(score.get("fail")), unmatched);
        }
        if (unmatched[0] > 0) {
            loggerMaker.info("Weekly report compliance: " + unmatched[0] + " test compliance clause(s) matched no catalog clause");
        }
        return out;
    }

    /** Open issues created before the week ended, per failing clause, highest severity, top 5. */
    private static List<BasicDBObject> failingClauses(int weekEnd) {
        Bson filter = TestingRunIssuesDao.instance.addCollectionsFilterForDashboard(Filters.and(
                Filters.eq(TestingRunIssues.TEST_RUN_ISSUES_STATUS, GlobalEnums.TestRunIssueStatus.OPEN.name()),
                Filters.lt(TestingRunIssues.CREATION_TIME, weekEnd + 1)));
        List<TestingRunIssues> issues = TestingRunIssuesDao.instance.findAll(filter,
                Projections.include(Constants.ID, TestingRunIssues.KEY_SEVERITY));

        Map<String, Integer> countByTest = new HashMap<>();
        Map<String, GlobalEnums.Severity> severityByTest = new HashMap<>();
        for (TestingRunIssues issue : issues) {
            if (issue.getId() == null || issue.getId().getTestSubCategory() == null) continue;
            String testId = issue.getId().getTestSubCategory();
            countByTest.merge(testId, 1, Integer::sum);
            severityByTest.merge(testId, issue.getSeverity(), WeeklyReportComplianceService::higher);
        }

        Map<String, Map<String, List<String>>> maps = complianceMaps(countByTest.keySet());
        Map<String, BasicDBObject> byClause = new LinkedHashMap<>();
        int[] unmatched = {0};
        for (Map.Entry<String, Integer> test : countByTest.entrySet()) {
            Map<String, List<String>> complianceMap = maps.get(test.getKey());
            if (complianceMap == null) continue;
            for (Map.Entry<String, List<String>> e : complianceMap.entrySet()) {
                String framework = canonicalFramework(e.getKey());
                if (framework == null || e.getValue() == null) continue;
                for (String raw : e.getValue()) {
                    SubClause clause = matchClause(framework, raw);
                    if (clause == null) {
                        unmatched[0]++;
                        continue;
                    }
                    String key = framework + "|" + clause.label;
                    BasicDBObject row = byClause.get(key);
                    if (row == null) {
                        row = new BasicDBObject("framework", framework).append("clause", clause.label)
                                .append("openIssues", 0).append("severity", (String) null);
                        byClause.put(key, row);
                    }
                    row.put("openIssues", row.getInt("openIssues") + test.getValue());
                    GlobalEnums.Severity severity = higher(severityOf(row.getString("severity")), severityByTest.get(test.getKey()));
                    row.put("severity", severity == null ? null : severity.name());
                }
            }
        }
        List<BasicDBObject> rows = new ArrayList<>(byClause.values());
        rows.sort(Comparator.comparingInt((BasicDBObject r) -> r.getInt("openIssues")).reversed());
        return rows.size() > TOP_ROWS ? new ArrayList<>(rows.subList(0, TOP_ROWS)) : rows;
    }

    /** Clauses with the most guardrail hits in the week, and how many policies raised them. */
    private static List<BasicDBObject> violatedClauses(List<ComplianceClauseCoverage> docs, int startTs, int endTs) {
        List<BasicDBObject> rows = new ArrayList<>();
        for (ComplianceClauseCoverage doc : docs) {
            if (doc == null || doc.getId() == null || doc.getClauseHits() == null) continue;
            for (Map.Entry<String, List<ClauseHit>> e : doc.getClauseHits().entrySet()) {
                int violations = 0;
                Set<String> policies = new HashSet<>();
                for (ClauseHit hit : e.getValue() == null ? Collections.<ClauseHit>emptyList() : e.getValue()) {
                    if (hit == null || hit.getTimestamp() < startTs || hit.getTimestamp() > endTs) continue;
                    violations++;
                    if (hit.getPolicyName() != null && !hit.getPolicyName().isEmpty()) policies.add(hit.getPolicyName());
                }
                if (violations == 0) continue;
                rows.add(new BasicDBObject("framework", doc.getId()).append("clause", e.getKey())
                        .append("violations", violations).append("policies", policies.size()));
            }
        }
        rows.sort(Comparator.comparingInt((BasicDBObject r) -> r.getInt("violations")).reversed());
        return rows.size() > TOP_ROWS ? new ArrayList<>(rows.subList(0, TOP_ROWS)) : rows;
    }

    private static Map<String, Map<String, List<String>>> complianceMaps(Set<String> testIds) {
        Map<String, Map<String, List<String>>> maps = new HashMap<>();
        if (testIds.isEmpty()) return maps;
        List<YamlTemplate> templates = YamlTemplateDao.instance.findAll(
                Filters.in(Constants.ID, testIds), Projections.include(YamlTemplate.INFO));
        for (YamlTemplate template : templates) {
            ComplianceMapping compliance = template.getInfo() == null ? null : template.getInfo().getCompliance();
            if (compliance != null && compliance.hasMappedClauses()) {
                maps.put(template.getId(), compliance.getMapComplianceToListClauses());
            }
        }
        return maps;
    }

    private static Set<String> testIds(List<Map<String, Object>> scores) {
        Set<String> ids = new HashSet<>();
        for (Map<String, Object> score : scores) {
            if (score.get("categoryName") != null) ids.add(String.valueOf(score.get("categoryName")));
        }
        return ids;
    }

    private static GlobalEnums.Severity higher(GlobalEnums.Severity a, GlobalEnums.Severity b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.ordinal() <= b.ordinal() ? a : b;
    }

    private static GlobalEnums.Severity severityOf(String name) {
        if (name == null) return null;
        try {
            return GlobalEnums.Severity.valueOf(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int intOf(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    private static String normalize(String raw) {
        return raw == null ? "" : raw.toLowerCase().replaceAll("[^a-z0-9]", "");
    }
}
