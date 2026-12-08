package com.akto.dao.agentic_sessions;

import com.akto.dao.context.Context;
import com.akto.dto.agentic_sessions.UserAnalysisData;
import com.akto.dto.agentic_sessions.UserAnalysisData.SummaryRef;
import com.akto.dto.agentic_sessions.UserAnalysisData.UserAnalysisDataKey;
import com.akto.utils.MongoBasedTest;
import com.mongodb.client.model.Filters;
import org.bson.Document;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TestUserAnalysisDataDao extends MongoBasedTest {

    private static final UserAnalysisDataDao DAO = UserAnalysisDataDao.instance;

    @Before
    public void reset() {
        Context.accountId.set(ACCOUNT_ID);
        DAO.getMCollection().drop();
    }

    private static SummaryRef ref(String traceId, long ts) {
        return new SummaryRef(traceId, "sess", ts, "title " + traceId, "summary " + traceId);
    }

    private static void upsert(String user, String summary, List<SummaryRef> refs, long now) {
        DAO.upsertAggregates("claudecli", "dev-1", user, new HashMap<>(), 1, 1, new HashMap<>(), summary, refs, now);
    }

    private static UserAnalysisData read() {
        return DAO.findOne(Filters.and(
            Filters.eq(UserAnalysisData.ID_SERVICE_ID, "claudecli"), Filters.eq(UserAnalysisData.ID_DEVICE_ID, "dev-1")));
    }

    @Test
    public void refsKeepTheNewestTwentyAcrossWrites() {
        List<SummaryRef> first = new ArrayList<>();
        for (int i = 0; i < 15; i++) first.add(ref("a" + i, 1000 + i));
        List<SummaryRef> second = new ArrayList<>();
        for (int i = 0; i < 15; i++) second.add(ref("b" + i, 2000 + i));

        upsert("alice", "s1", first, 1);
        upsert("alice", "s2", second, 2);

        List<SummaryRef> refs = read().getSummaryRefs();
        assertEquals(UserAnalysisData.MAX_SUMMARY_REFS, refs.size());
        assertEquals("b14", refs.get(0).getTraceId());
        for (int i = 1; i < refs.size(); i++) {
            assertTrue("newest first", refs.get(i - 1).getTimestampMs() >= refs.get(i).getTimestampMs());
        }
        // 15 from the second write plus the 5 newest of the first: the oldest ten are dropped.
        assertEquals("a14", refs.get(15).getTraceId());
        assertEquals("a10", refs.get(19).getTraceId());
    }

    @Test
    public void citingTheSameTraceAgainReplacesItsRefInsteadOfAddingACopy() {
        upsert("alice", "s1", Arrays.asList(ref("long-chat", 1000), ref("other", 900)), 1);
        upsert("alice", "s2", Arrays.asList(ref("long-chat", 2000)), 2);
        upsert("alice", "s3", Arrays.asList(ref("long-chat", 3000)), 3);

        List<SummaryRef> refs = read().getSummaryRefs();
        assertEquals(2, refs.size());
        assertEquals("long-chat", refs.get(0).getTraceId());
        assertEquals(3000, refs.get(0).getTimestampMs());
        assertEquals("other", refs.get(1).getTraceId());
    }

    @Test
    public void aWriteWithNoSummaryOrRefsLeavesThePreviousOnesUntouched() {
        upsert("alice", "kept summary", Arrays.asList(ref("t1", 100)), 10);

        // What the cron passes when the LLM rollup failed or every record was a cache hit.
        upsert("alice", null, null, 20);

        UserAnalysisData d = read();
        assertEquals("kept summary", d.getAiSummary());
        assertEquals(10L, d.getSummaryUpdatedAt());
        assertEquals(1, d.getSummaryRefs().size());
        assertEquals(20L, d.getLastUpdatedAt());
        assertEquals(2L, d.getTotalInputTokens());
    }

    @Test
    public void summaryUpdatedAtMovesOnlyWithANewSummary() {
        upsert("alice", "first", null, 10);
        upsert("alice", "second", null, 30);

        UserAnalysisData d = read();
        assertEquals("second", d.getAiSummary());
        assertEquals(30L, d.getSummaryUpdatedAt());
    }

    @Test
    public void theNineArgumentOverloadStillWorks() {
        DAO.upsertAggregates("claudecli", "dev-1", "alice", new HashMap<>(), 5, 6, new HashMap<>(), "old-style", 7);

        UserAnalysisData d = read();
        assertEquals("old-style", d.getAiSummary());
        assertTrue(d.getSummaryRefs().isEmpty());
        assertEquals(5L, d.getTotalInputTokens());
    }

    @Test
    public void findAiSummariesReturnsOnlyKeysThatHaveASummary() {
        DAO.upsertAggregates("claudecli", "dev-1", "alice", new HashMap<>(), 1, 1, new HashMap<>(), "S1", 1);
        DAO.upsertAggregates("cursor", "dev-1", "alice", new HashMap<>(), 1, 1, new HashMap<>(), null, 1);

        Map<String, String> got = DAO.findAiSummaries(Arrays.asList(
            new UserAnalysisDataKey("claudecli", "dev-1"),
            new UserAnalysisDataKey("cursor", "dev-1"),
            new UserAnalysisDataKey("nope", "dev-9")));

        assertEquals(Collections.singletonMap(UserAnalysisDataDao.keyOf("claudecli", "dev-1"), "S1"), got);
    }

    @Test
    public void findAiSummariesDoesNotDependOnTheFieldOrderOfTheStoredId() {
        // A document written with the _id fields in the opposite order to the codec's. An equality
        // match on the whole embedded _id would miss it; the dotted-path match must not.
        Document reversedId = new Document("_id", new Document("deviceId", "dev-r").append("serviceId", "svc-r"))
            .append("userName", "alice").append("aiSummary", "found it");
        DAO.getMCollection().withDocumentClass(Document.class).insertOne(reversedId);

        Map<String, String> got = DAO.findAiSummaries(Arrays.asList(new UserAnalysisDataKey("svc-r", "dev-r")));

        assertEquals("found it", got.get(UserAnalysisDataDao.keyOf("svc-r", "dev-r")));
    }

    @Test(expected = IllegalArgumentException.class)
    public void findAiSummariesRejectsMoreKeysThanTheCronProcessesPerTick() {
        List<UserAnalysisDataKey> keys = new ArrayList<>();
        for (int i = 0; i <= UserAnalysisDataDao.MAX_KEYS_PER_LOOKUP; i++) keys.add(new UserAnalysisDataKey("s" + i, "d"));
        DAO.findAiSummaries(keys);
    }

    @Test
    public void findSummariesForUserTakesTheGivenStoredNamesAndFiltersByDevice() {
        DAO.upsertAggregates("claudecli", "dev-1", "Alice@Example.com", new HashMap<>(), 1, 1, new HashMap<>(), "mixed-case user", 5);
        DAO.upsertAggregates("cursor", "dev-2", "alice@example.com", new HashMap<>(), 1, 1, new HashMap<>(), "lower-case user", 9);
        DAO.upsertAggregates("claudecli", "dev-3", "bob@example.com", new HashMap<>(), 1, 1, new HashMap<>(), "someone else", 9);

        List<String> alice = Arrays.asList("Alice@Example.com", "alice@example.com");
        List<UserAnalysisData> forAlice = DAO.findSummariesForUser(alice, null, 10);
        assertEquals(2, forAlice.size());
        assertEquals("lower-case user", forAlice.get(0).getAiSummary()); // most recently active first

        List<UserAnalysisData> oneDevice = DAO.findSummariesForUser(alice, "dev-1", 10);
        assertEquals(1, oneDevice.size());
        assertEquals("mixed-case user", oneDevice.get(0).getAiSummary());

        // Names are matched as stored: a case variant that was not given is not guessed.
        assertEquals(1, DAO.findSummariesForUser(Arrays.asList("Alice@Example.com"), null, 10).size());
        assertTrue(DAO.findSummariesForUser(new ArrayList<>(), null, 10).isEmpty());
        assertTrue(DAO.findSummariesForUser(null, null, 10).isEmpty());
        assertEquals(1, DAO.findSummariesForUser(alice, null, 1).size());
    }

    @Test
    public void distinctUserNamesListsEachStoredNameOnce() {
        DAO.upsertAggregates("claudecli", "dev-1", "alice@example.com", new HashMap<>(), 1, 1, new HashMap<>(), "a", 5);
        DAO.upsertAggregates("cursor", "dev-2", "alice@example.com", new HashMap<>(), 1, 1, new HashMap<>(), "b", 6);
        DAO.upsertAggregates("claudecli", "dev-3", "bob@example.com", new HashMap<>(), 1, 1, new HashMap<>(), "c", 7);

        List<String> names = DAO.distinctUserNames();
        assertEquals(2, names.size());
        assertTrue(names.contains("alice@example.com") && names.contains("bob@example.com"));
    }
}
