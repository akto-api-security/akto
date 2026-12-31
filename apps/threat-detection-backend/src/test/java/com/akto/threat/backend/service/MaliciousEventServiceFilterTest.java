package com.akto.threat.backend.service;

import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.TimeRangeFilter;
import org.bson.Document;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

// The list filter as Mongo sees it. The builder is shared by the violations list and the Guardrail overview.
public class MaliciousEventServiceFilterTest {

  // The builder uses no service state, so the real method runs on a bare instance (no Kafka needed).
  private final MaliciousEventService service = mock(MaliciousEventService.class, CALLS_REAL_METHODS);

  private String query(ListMaliciousRequestsRequest.Filter.Builder filter) {
    Document query = service.buildListFilterQuery("1000", filter.build(), "AGENTIC");
    return query.toJson();
  }

  @Test
  void atlasUserSearchAlsoMatchesPayloadWithinSelectedHosts() {
    ListMaliciousRequestsRequest.Filter filter = ListMaliciousRequestsRequest.Filter.newBuilder()
        .addHosts("selected").addSearchUserHosts("alice-device").setSearchText("alice@example.test").build();
    String json = service.buildListFilterQuery("1000", filter, "ENDPOINT").toJson();
    assertTrue(json.contains("selected") && json.contains("alice-device"), json);
    assertTrue(json.contains("latestApiOrig") && json.contains("$or") && json.contains("$and"), json);
    assertFalse(query(filter.toBuilder()).contains("alice-device"));
  }

  @Test
  void filterFieldsBecomeTheirMongoConditions() {
    String json = query(ListMaliciousRequestsRequest.Filter.newBuilder()
        .addLatestAttack("Block prompt attacks")
        .addSeverity("CRITICAL")
        .setDetectedAtTimeRange(TimeRangeFilter.newBuilder().setStart(100).setEnd(900)));

    assertTrue(json.contains("\"filterId\": {\"$in\": [\"Block prompt attacks\"]}"), json);
    assertTrue(json.contains("\"severity\": {\"$in\": [\"CRITICAL\"]}"), json);
    assertTrue(json.contains("\"$gte\": 100") && json.contains("\"$lte\": 900"), json);
    assertTrue(json.contains("\"contextSource\": \"AGENTIC\""), json);
  }

  @Test
  void statusFilterIsAppliedOnlyWhenAsked() {
    assertFalse(query(ListMaliciousRequestsRequest.Filter.newBuilder()).contains("\"status\""));
    assertTrue(query(ListMaliciousRequestsRequest.Filter.newBuilder().setStatusFilter("UNDER_REVIEW"))
        .contains("\"status\": \"UNDER_REVIEW\""));
  }

  @Test
  void overviewTriageFiltersKeepContextAndDoNotRestrictToActive() {
    String assigned = query(ListMaliciousRequestsRequest.Filter.newBuilder().setStatusFilter("ASSIGNED"));
    assertTrue(assigned.contains("\"caseOwner\"") && assigned.contains("$nin") && assigned.contains("__unassigned__"), assigned);
    String ticketed = query(ListMaliciousRequestsRequest.Filter.newBuilder().setStatusFilter("TICKETED"));
    assertTrue(ticketed.contains("\"jiraTicketUrl\"") && ticketed.contains("$nin"), ticketed);
    for (String filter : new String[] {assigned, ticketed}) {
      assertTrue(filter.contains("\"contextSource\": \"AGENTIC\""), filter);
      assertFalse(filter.contains("\"status\""), filter);
    }
  }

  @Test
  void activeStatusFilterIsTheActiveTab() {
    assertTrue(query(ListMaliciousRequestsRequest.Filter.newBuilder().setStatusFilter("ACTIVE"))
        .contains("\"status\": \"ACTIVE\""));
  }

  @Test
  void bulkFilterWithNoRecognisedConditionMatchesNothing() {
    assertNull(service.buildQueryFromFilter(Collections.singletonMap("statusFilter", "ALL"), "AGENTIC", "1000"));
    assertNull(service.buildQueryFromFilter(Collections.singletonMap("unknown", "x"), "AGENTIC", "1000"));
  }

  @Test
  void bulkFilterKeepsTheHost() {
    Map<String, Object> filter = new HashMap<>();
    filter.put("hosts", Collections.singletonList("device-1.agent.server"));
    filter.put("urls", Collections.singletonList("/tools/call"));
    String json = service.buildQueryFromFilter(filter, "AGENTIC", "1000").toJson();

    assertTrue(json.contains("\"host\": {\"$in\": [\"device-1.agent.server\"]}"), json);
    assertTrue(json.contains("\"latestApiEndpoint\": {\"$in\": [\"/tools/call\"]}"), json);
  }
}
