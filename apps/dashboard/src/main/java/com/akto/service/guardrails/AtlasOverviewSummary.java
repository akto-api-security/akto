package com.akto.service.guardrails;

import com.akto.action.threat_detection.DashboardMaliciousEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class AtlasOverviewSummary {
    private final List<DashboardMaliciousEvent> groups;
    private final Map<Long, Map<String, Long>> decisionsByDay;
    private final Long medianTriageSeconds;

    public static final AtlasOverviewSummary EMPTY = new AtlasOverviewSummary(Collections.emptyList(), Collections.emptyMap(), null);

    private AtlasOverviewSummary(List<DashboardMaliciousEvent> groups, Map<Long, Map<String, Long>> decisionsByDay, Long medianTriageSeconds) {
        this.groups = groups;
        this.decisionsByDay = decisionsByDay;
        this.medianTriageSeconds = medianTriageSeconds;
    }

    @SuppressWarnings("unchecked")
    public static AtlasOverviewSummary fromResponse(Map<String, Object> response) {
        List<DashboardMaliciousEvent> groups = new ArrayList<>();
        for (Object row : (List<Object>) response.get("groups")) {
            groups.add(new CountedOverviewEvent((Map<String, Object>) row));
        }
        Map<Long, Map<String, Long>> decisionsByDay = new HashMap<>();
        Object decisions = response.get("decisions");
        if (decisions instanceof List) {
            for (Object item : (List<Object>) decisions) {
                Map<String, Object> row = (Map<String, Object>) item;
                decisionsByDay.computeIfAbsent(((Number) row.get("day")).longValue(), k -> new HashMap<>())
                        .merge((String) row.get("decision"), ((Number) row.get("count")).longValue(), Long::sum);
            }
        }
        Number median = (Number) response.get("medianTriageSeconds");
        return new AtlasOverviewSummary(groups, decisionsByDay, median == null ? null : median.longValue());
    }

    public List<DashboardMaliciousEvent> getGroups() {
        return groups;
    }

    public Map<Long, Map<String, Long>> getDecisionsByDay() {
        return decisionsByDay;
    }

    public Long getMedianTriageSeconds() {
        return medianTriageSeconds;
    }
}
