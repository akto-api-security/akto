package com.akto.threat.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.akto.MongoBasedTest;
import com.akto.ProtoMessageUtils;
import com.akto.dao.MCollection;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailSkippedChecksResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailSkippedChecksResponse.SkippedCheckCount;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.GuardrailOverviewRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.TimeRangeFilter;
import com.akto.proto.generated.threat_detection.service.malicious_alert_service.v1.RecordSkippedChecksRequest;
import com.akto.proto.generated.threat_detection.service.malicious_alert_service.v1.RecordSkippedChecksRequest.SkippedCheck;
import com.akto.threat.backend.dao.GuardrailSkippedCheckDao;
import com.akto.threat.backend.dao.ThreatDetectionDaoInit;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

class GuardrailSkippedCheckServiceTest {
    private static final String ACCOUNT = String.valueOf(MongoBasedTest.ACCOUNT_ID);
    private static final int HOUR = (int) (System.currentTimeMillis() / 1000 / 3600 * 3600) - 3600;

    private MongoCollection<Document> stored;
    private GuardrailSkippedCheckService service;

    @BeforeAll
    static void startMongo() throws Exception {
        MongoBasedTest.beforeClass();
    }

    @AfterAll
    static void stopMongo() throws Exception {
        MongoBasedTest.afterClass();
    }

    @BeforeEach
    void setUp() {
        ThreatDetectionDaoInit.init(MCollection.clients[0]);
        stored = GuardrailSkippedCheckDao.instance.getCollection(ACCOUNT);
        stored.drop();
        service = new GuardrailSkippedCheckService(GuardrailSkippedCheckDao.instance);
    }

    private static SkippedCheck.Builder check(String policy, String rule, String reason, int count) {
        return SkippedCheck.newBuilder().setHourStart(HOUR).setContextSource("AGENTIC")
            .setPolicy(policy).setRule(rule).setReason(reason).setCount(count);
    }

    private void record(String instance, SkippedCheck.Builder... checks) {
        RecordSkippedChecksRequest.Builder request = RecordSkippedChecksRequest.newBuilder().setInstanceId(instance);
        for (SkippedCheck.Builder c : checks) {
            request.addChecks(c);
        }
        service.record(ACCOUNT, request.build());
    }

    private static GuardrailOverviewRequest.Builder range(int start, int end) {
        return GuardrailOverviewRequest.newBuilder().setFilter(ListMaliciousRequestsRequest.Filter.newBuilder()
            .setDetectedAtTimeRange(TimeRangeFilter.newBuilder().setStart(start).setEnd(end)));
    }

    private FetchGuardrailSkippedChecksResponse fetch(GuardrailOverviewRequest.Builder request) {
        return service.fetch(ACCOUNT, request.build(), "AGENTIC", null);
    }

    @Test
    void aResendChangesNothingAndALaterTotalReplacesAnEarlierOne() {
        record("pod-a", check("p", "pii", "scanner_error", 3));
        record("pod-a", check("p", "pii", "scanner_error", 3));
        assertEquals(3, fetch(range(HOUR, HOUR + 10)).getTotalChecks());

        record("pod-a", check("p", "pii", "scanner_error", 5));
        // A late, older batch must not lower the count.
        record("pod-a", check("p", "pii", "scanner_error", 4));
        assertEquals(5, fetch(range(HOUR, HOUR + 10)).getTotalChecks());
        // One row of counts and the last-report document.
        assertEquals(2, stored.countDocuments());
    }

    @Test
    void countsOfDifferentSendersAreAdded() {
        record("pod-a", check("p", "pii", "scanner_error", 3));
        record("pod-b", check("p", "pii", "scanner_error", 2));
        assertEquals(5, fetch(range(HOUR, HOUR + 10)).getTotalChecks());
    }

    @Test
    void neverReportedIsToldApartFromNothingSkipped() {
        assertEquals(0, fetch(range(0, 0)).getLastReportedAt());

        record("pod-a");

        FetchGuardrailSkippedChecksResponse quiet = fetch(range(0, 0));
        assertEquals(0, quiet.getTotalChecks());
        assertTrue(quiet.getLastReportedAt() >= HOUR);
    }

    @Test
    void indexesAppearWithTheFirstCountsAndRowsExpire() {
        record("pod-a");
        assertEquals(1, stored.listIndexes().into(new ArrayList<>()).size());

        record("pod-a", check("p", "pii", "deadline", 1));

        List<Document> indexes = stored.listIndexes().into(new ArrayList<>());
        assertEquals(3, indexes.size());
        assertTrue(indexes.stream().anyMatch(i -> i.containsKey("expireAfterSeconds")));
    }

    // The body guardrails-service posts (its reporter_test.go pins the same field names).
    @Test
    void readsWhatTheSenderPosts() {
        String body = "{\"instanceId\":\"pod-1\",\"checks\":[{\"hourStart\":" + HOUR
            + ",\"contextSource\":\"AGENTIC\",\"policy\":\"p\",\"rule\":\"r\",\"reason\":\"deadline\",\"count\":2}]}";

        RecordSkippedChecksRequest request = ProtoMessageUtils
            .<RecordSkippedChecksRequest>toProtoMessage(RecordSkippedChecksRequest.class, body).orElseThrow(AssertionError::new);
        service.record(ACCOUNT, request);

        FetchGuardrailSkippedChecksResponse stored = fetch(range(0, 0));
        assertEquals("deadline", stored.getRows(0).getReason());
        assertEquals(2, stored.getTotalChecks());
    }

    @Test
    void rowsAreRankedAndPagedAndTheTotalsCoverEveryRow() {
        record("pod-a",
            check("small", "pii", "deadline", 1),
            check("big", "secrets", "scanner_error", 9),
            check("mid", "llm", "model_error", 4));

        FetchGuardrailSkippedChecksResponse page = fetch(range(HOUR, HOUR + 10).setSkip(1).setLimit(1));

        assertEquals(1, page.getRowsCount());
        SkippedCheckCount row = page.getRows(0);
        assertEquals("mid", row.getPolicy());
        assertEquals("llm", row.getRule());
        assertEquals("model_error", row.getReason());
        assertEquals(HOUR, row.getLastHour());
        assertEquals(3, page.getTotalRows());
        assertEquals(14, page.getTotalChecks());
    }

    @Test
    void onlyTheAskedProductAndHoursAreCounted() {
        record("pod-a",
            check("p", "pii", "deadline", 2),
            check("p", "pii", "deadline", 7).setContextSource("ENDPOINT"),
            check("p", "pii", "deadline", 11).setHourStart(HOUR - 7200));

        // A start in the middle of an hour still includes that hour.
        assertEquals(2, fetch(range(HOUR + 100, HOUR + 200)).getTotalChecks());
        assertEquals(13, fetch(range(HOUR - 7200, HOUR + 10)).getTotalChecks());
    }

    @Test
    void uselessChecksAreDroppedAndUnknownReasonsAreKeptAsOther() {
        record("pod-a",
            check("p", "pii", "deadline", 0),
            check("", "", "deadline", 1),
            check("p", "pii", "deadline", 1).setHourStart(HOUR - 91 * 24 * 3600),
            check("p", "pii", "deadline", 1).setHourStart(HOUR + 3 * 3600),
            check("p", "pii", "made up", 2),
            check("p", "pii", "also made up", 3));

        FetchGuardrailSkippedChecksResponse all = fetch(range(0, 0));
        assertEquals(1, all.getRowsCount());
        assertEquals("other", all.getRows(0).getReason());
        assertEquals(5, all.getTotalChecks());
    }

    @Test
    void aRequestWithoutASenderIsInvalidAndAHostScopedReadIsRefused() {
        assertFalse(GuardrailSkippedCheckService.isValid(RecordSkippedChecksRequest.getDefaultInstance()));
        assertThrows(IllegalArgumentException.class,
            () -> service.fetch(ACCOUNT, range(0, 0).build(), "AGENTIC", new Document("host", "a")));
    }
}
