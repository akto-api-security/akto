package com.akto.service.guardrails;

import com.akto.action.threat_detection.DashboardMaliciousEvent;
import java.util.Map;

public final class CountedOverviewEvent extends DashboardMaliciousEvent {
    private final int count;

    public CountedOverviewEvent(Map<String, Object> row) {
        count = Math.toIntExact(((Number) row.get("count")).longValue());
        if (count <= 0) throw new IllegalArgumentException("Invalid overview count");
        setHost((String) row.get("host"));
        setActor((String) row.get("actor"));
        setFilterId((String) row.get("filterId"));
        setUrl((String) row.get("latestApiEndpoint"));
        setTimestamp(((Number) row.get("detectedAt")).longValue());
        setSeverity(row.get("severity") == null ? "HIGH" : (String) row.get("severity"));
        setStatus(row.get("status") == null ? "ACTIVE" : (String) row.get("status"));
        setCaseOwner((String) row.get("caseOwner"));
        setBehaviour((String) row.get("behaviour"));
        setJiraTicketUrl(Boolean.TRUE.equals(row.get("ticketed")) ? "present" : "");
        Number firstTriagedAt = (Number) row.get("firstTriagedAt");
        setFirstTriagedAt(firstTriagedAt == null ? 0 : firstTriagedAt.longValue());
    }

    public static int occurrences(DashboardMaliciousEvent event) {
        return event instanceof CountedOverviewEvent ? ((CountedOverviewEvent) event).count : 1;
    }
}
