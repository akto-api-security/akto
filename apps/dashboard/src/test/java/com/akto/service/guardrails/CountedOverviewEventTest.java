package com.akto.service.guardrails;

import com.akto.action.threat_detection.DashboardMaliciousEvent;
import com.akto.dto.ApiCollection;
import com.akto.dto.threat_detection_backend.MaliciousEventDto.Status;
import com.akto.service.insights.HostCollectionResolver;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class CountedOverviewEventTest {
    private CountedOverviewEvent event(String endpoint, long timestamp, int count, String status) {
        Map<String, Object> row = new HashMap<>();
        row.put("host", "device.ai-agent.claude");
        row.put("actor", "user");
        row.put("filterId", "policy");
        row.put("latestApiEndpoint", endpoint);
        row.put("detectedAt", timestamp);
        row.put("status", status);
        row.put("count", count);
        return new CountedOverviewEvent(row);
    }

    @Test
    public void statusCountsUseEventOccurrencesRatherThanGroupCount() {
        List<DashboardMaliciousEvent> events = Arrays.asList(event("/chat", 100, 50, "ACTIVE"), event("/chat", 101, 7, "IGNORED"));
        assertEquals(57L, AtlasGuardrailUtils.eventCount(events));
        assertEquals(7L, AtlasGuardrailUtils.countWithStatus(events, Status.IGNORED));
    }

    @Test
    public void repeatedConfigReportsRemainOneLatestFinding() {
        List<DashboardMaliciousEvent> events = Arrays.asList(event("/claude/config/a", 100, 20, "ACTIVE"), event("/claude/config/a", 200, 5, "ACTIVE"));
        List<DashboardMaliciousEvent> collapsed = AtlasGuardrailUtils.collapseConfigFindings(events);
        assertEquals(1, collapsed.size());
        assertEquals(200L, collapsed.get(0).getTimestamp());
        assertEquals(1L, AtlasGuardrailUtils.eventCount(collapsed));
    }

    @Test
    public void collectionAttributionPreservesCountsAndOldCallersKeepUnitCounts() {
        ApiCollection collection = new ApiCollection();
        collection.setId(1);
        collection.setHostName("device.ai-agent.claude");
        HostCollectionResolver resolver = new HostCollectionResolver(Collections.singletonList(collection));
        List<DashboardMaliciousEvent> events = Collections.singletonList(event("/chat", 100, 50, "ACTIVE"));
        assertEquals(Integer.valueOf(50), resolver.countByCollection(events, e -> "current", AtlasGuardrailUtils::eventCount).get(1).get("current"));
        assertEquals(Integer.valueOf(1), resolver.countByCollection(events, e -> "current").get(1).get("current"));
    }
}
