package com.akto.service.posture;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bson.conversions.Bson;

import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.dto.test_editor.Category;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.testing.ComplianceMapping;
import com.akto.usage.UsageMetricCalculator;
import com.akto.util.Constants;
import com.akto.util.compliance.ComplianceSubClauseCatalog;
import com.akto.util.enums.GlobalEnums;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;

/**
 * Compliance and red-team counts for the Argus weekly report: open test issues up to the end of
 * the report week, and how many were first found during the week, grouped once per framework the
 * test maps to and once per attack category.
 */
public final class WeeklyReportComplianceService {

    private static final int TOP_CATEGORIES = 5;

    private WeeklyReportComplianceService() {}

    public static BasicDBObject build(int weekStart, int weekEnd) {
        List<TestingRunIssues> issues = openIssues(weekEnd);
        Map<String, YamlTemplate> templates = templates(testIds(issues));

        Map<String, Counts> byFramework = new HashMap<>();
        Map<String, Counts> byCategory = new HashMap<>();
        int total = 0;
        int thisWeek = 0;
        for (TestingRunIssues issue : issues) {
            if (issue.getId() == null || issue.getId().getTestSubCategory() == null) continue;
            boolean week = issue.getCreationTime() >= weekStart;
            YamlTemplate template = templates.get(issue.getId().getTestSubCategory());
            Set<String> frameworks = frameworksOf(complianceMap(template));
            if (!frameworks.isEmpty()) {
                total++;
                if (week) thisWeek++;
            }
            for (String framework : frameworks) {
                byFramework.computeIfAbsent(framework, k -> new Counts()).add(week);
            }
            String category = categoryLabel(template, issue.getId().getTestSubCategory());
            if (category != null) byCategory.computeIfAbsent(category, k -> new Counts()).add(week);
        }

        BasicDBObject response = new BasicDBObject();
        response.put("total", total);
        response.put("thisWeek", thisWeek);
        response.put("frameworks", rankedRows(byFramework, 0));
        response.put("categories", rankedRows(byCategory, TOP_CATEGORIES));
        return response;
    }

    /** Rows sorted by this week, then by the all count, then by name. */
    static List<BasicDBObject> rankedRows(Map<String, Counts> counts, int limit) {
        List<BasicDBObject> rows = new ArrayList<>();
        if (counts == null) return rows;
        for (Map.Entry<String, Counts> e : counts.entrySet()) {
            Counts c = e.getValue();
            if (c == null || c.total <= 0) continue;
            rows.add(new BasicDBObject("label", e.getKey())
                    .append("total", c.total)
                    .append("thisWeek", c.thisWeek));
        }
        rows.sort((a, b) -> {
            int week = Integer.compare(b.getInt("thisWeek"), a.getInt("thisWeek"));
            if (week != 0) return week;
            int total = Integer.compare(b.getInt("total"), a.getInt("total"));
            if (total != 0) return total;
            return a.getString("label").compareToIgnoreCase(b.getString("label"));
        });
        if (limit > 0 && rows.size() > limit) return new ArrayList<>(rows.subList(0, limit));
        return rows;
    }

    /**
     * Display name for a framework key. Catalog names win, and "OWASP AGENTIC" is the same
     * framework as "OWASP Agentic Top 10". Unknown keys keep their own spelling.
     */
    static String frameworkLabel(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String canonical = ComplianceSubClauseCatalog.canonicalFramework(raw);
        if (canonical != null) return canonical;
        if ("owaspagentic".equals(normalize(raw))) return "OWASP Agentic Top 10";
        return raw.trim();
    }

    /** Distinct frameworks a test's compliance map names. */
    static Set<String> frameworksOf(Map<String, List<String>> complianceMap) {
        Set<String> labels = new LinkedHashSet<>();
        if (complianceMap == null) return labels;
        for (String key : complianceMap.keySet()) {
            String label = frameworkLabel(key);
            if (label != null) labels.add(label);
        }
        return labels;
    }

    static String categoryLabel(YamlTemplate template, String testId) {
        if (template != null && template.getInfo() != null && template.getInfo().getCategory() != null) {
            Category category = template.getInfo().getCategory();
            if (category.getDisplayName() != null && !category.getDisplayName().trim().isEmpty()) {
                return category.getDisplayName().trim();
            }
            if (category.getName() != null && !category.getName().trim().isEmpty()) {
                return category.getName().trim();
            }
        }
        return testId;
    }

    static final class Counts {
        int total;
        int thisWeek;

        void add(boolean week) {
            total++;
            if (week) thisWeek++;
        }
    }

    private static List<TestingRunIssues> openIssues(int weekEnd) {
        List<Bson> conditions = new ArrayList<>();
        conditions.add(Filters.eq(TestingRunIssues.TEST_RUN_ISSUES_STATUS, GlobalEnums.TestRunIssueStatus.OPEN.name()));
        conditions.add(Filters.lte(TestingRunIssues.CREATION_TIME, weekEnd));
        Set<Integer> deactivated = UsageMetricCalculator.getDeactivated();
        if (deactivated != null && !deactivated.isEmpty()) {
            conditions.add(Filters.nin(TestingRunIssues.ID_API_COLLECTION_ID, deactivated));
        }
        Bson filter = TestingRunIssuesDao.instance.addCollectionsFilterForDashboard(Filters.and(conditions));
        return TestingRunIssuesDao.instance.findAll(filter,
                Projections.include(Constants.ID, TestingRunIssues.CREATION_TIME));
    }

    private static Map<String, YamlTemplate> templates(Set<String> testIds) {
        Map<String, YamlTemplate> templates = new HashMap<>();
        if (testIds.isEmpty()) return templates;
        List<YamlTemplate> found = YamlTemplateDao.instance.findAll(
                Filters.in(Constants.ID, testIds), Projections.include(YamlTemplate.INFO));
        for (YamlTemplate template : found) {
            if (template != null && template.getId() != null) templates.put(template.getId(), template);
        }
        return templates;
    }

    private static Map<String, List<String>> complianceMap(YamlTemplate template) {
        ComplianceMapping compliance = template == null || template.getInfo() == null
                ? null : template.getInfo().getCompliance();
        return compliance == null ? null : compliance.getMapComplianceToListClauses();
    }

    private static Set<String> testIds(List<TestingRunIssues> issues) {
        Set<String> ids = new HashSet<>();
        for (TestingRunIssues issue : issues) {
            if (issue.getId() != null && issue.getId().getTestSubCategory() != null) {
                ids.add(issue.getId().getTestSubCategory());
            }
        }
        return ids;
    }

    private static String normalize(String raw) {
        return raw == null ? "" : raw.toLowerCase().replaceAll("[^a-z0-9]", "");
    }
}
