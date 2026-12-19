package com.akto.threat.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import com.akto.MongoBasedTest;
import com.akto.dao.MCollection;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchMaliciousEventsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchMaliciousEventsResponse.MaliciousPayloadsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.HostScope;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ThreatActorServiceActivityScopeTest {
    private static final String ACCOUNT = String.valueOf(MongoBasedTest.ACCOUNT_ID);
    private ThreatActorService service;
    private MongoCollection<Document> events;

    private static Document attempt(String id, String product, String host, long ts) {
        return new Document("_id", id).append("contextSource", product).append("host", host)
            .append("actor", "shared").append("filterId", "policy").append("refId", "ref-" + id)
            .append("latestApiOrig", "{}").append("detectedAt", ts);
    }

    @BeforeAll
    static void startMongo() throws Exception {
        MongoBasedTest.beforeClass();
    }

    @AfterAll
    static void stopMongo() throws Exception {
        MongoBasedTest.afterClass();
    }

    @BeforeEach
    public void seed() {
        events = MCollection.clients[0].getDatabase(ACCOUNT).getCollection("activity_scope");
        events.drop();
        events.insertMany(Arrays.asList(
            attempt("a1", "AGENTIC", "one.example", 1),
            attempt("a2", "AGENTIC", "one.example", 2),
            attempt("b", "AGENTIC", "two.example", 3),
            attempt("atlas", "ENDPOINT", "one.example", 4)));
        MaliciousEventDao dao = mock(MaliciousEventDao.class);
        when(dao.getCollection(ACCOUNT)).thenReturn(events.withDocumentClass(MaliciousEventDto.class));
        service = new ThreatActorService(null, dao);
    }

    private FetchMaliciousEventsRequest.Builder scoped() {
        return FetchMaliciousEventsRequest.newBuilder().setContextSource("AGENTIC")
            .setHostScope(HostScope.newBuilder().addHosts("one.example"));
    }

    private List<String> ids(FetchMaliciousEventsRequest.Builder request) {
        return service.fetchAggregateMaliciousRequests(ACCOUNT, request.build())
            .getMaliciousPayloadsResponseList().stream().map(MaliciousPayloadsResponse::getEventId)
            .collect(Collectors.toList());
    }

    @Test
    public void aggregateScopesBothTheReferenceAndTheSharedActorAndPolicy() {
        FetchMaliciousEventsRequest.Builder request = scoped().setEventType("AGGREGATED")
            .setActor("shared").setFilterId("policy").setRefId("ref-a1");
        assertEquals(Arrays.asList("a2", "a1"), ids(request));
        assertEquals(Arrays.asList("a2", "a1"), ids(request.setRefId("ref-b")));
        assertEquals(Arrays.asList("atlas"), ids(request.clearHostScope().setContextSource("ENDPOINT")));
    }

    @Test
    public void mixedHostScopeAppliesBeforeTheAggregateLimit() {
        events.insertMany(Arrays.asList(
            attempt("loose", "AGENTIC", "dev.middle.svc", 5),
            attempt("config", "AGENTIC", "laptop.CLAUDE-settings", 6),
            attempt("other", "AGENTIC", "other.middle.svc", 7)));
        for (int i = 0; i < 10; i++) {
            events.insertOne(attempt("excluded" + i, "AGENTIC", "other.example", 10 + i));
        }
        FetchMaliciousEventsRequest.Builder request = scoped().setEventType("AGGREGATED")
            .setActor("shared").setFilterId("policy").setRefId("ref-other");
        request.getHostScopeBuilder().addLooseHostKeys("dev svc").addClaudeDeviceIds("laptop");
        assertEquals(Arrays.asList("config", "loose", "a2", "a1"), ids(request));
    }

    @Test
    public void groupedAttemptsKeepAllAuthorizedIdsOnly() {
        FetchMaliciousEventsRequest.Builder request = scoped().addEventIds("a1").addEventIds("a2");
        assertEquals(Arrays.asList("a2", "a1"), ids(request));
        assertEquals(Arrays.asList("a2", "a1"), ids(request.addEventIds("b").addEventIds("atlas")));
    }

    @Test
    public void singleAttemptsCheckProductAndHostsIncludingAnEmptyScope() {
        assertEquals(Arrays.asList("a1"), ids(scoped().setRefId("ref-a1")));
        assertEquals(0, ids(scoped().setRefId("ref-b")).size());
        assertEquals(0, ids(scoped().setRefId("ref-atlas")).size());
        assertEquals(0, ids(scoped().setRefId("ref-a1").setHostScope(HostScope.getDefaultInstance())).size());
    }
}
