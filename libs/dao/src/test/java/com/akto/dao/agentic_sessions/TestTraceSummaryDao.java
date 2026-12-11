package com.akto.dao.agentic_sessions;

import com.akto.dao.context.Context;
import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.utils.MongoBasedTest;
import org.bson.Document;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TestTraceSummaryDao extends MongoBasedTest {

    private static final TraceSummaryDao DAO = TraceSummaryDao.instance;
    private static final long T0 = 1_700_000_000_000L;

    @Before
    public void reset() {
        Context.accountId.set(ACCOUNT_ID);
        DAO.getMCollection().drop();
    }

    private static TraceSummary ts(String id, long firstTs, long latestTs, String summary) {
        TraceSummary t = new TraceSummary();
        t.setId(id);
        t.setSessionIdentifier("sess-1");
        t.setServiceId("claudecli");
        t.setDeviceId("dev-1");
        t.setUserName("Alice@Example.com");
        t.setAtlasTraffic(true);
        t.setTitle("Title " + id);
        t.setSummary(summary);
        t.setTopics(Arrays.asList(new TraceSummary.Topic("technology", "backend")));
        t.setFirstTs(firstTs);
        t.setLatestTs(latestTs);
        t.setSummaryAt(latestTs + 1);
        return t;
    }

    private static TraceSummary stored(String id) {
        return DAO.findOne(com.mongodb.client.model.Filters.eq("_id", id));
    }

    @Test
    public void rewritingTheSameSummaryIsANoOp() {
        TraceSummaryDao.WriteOutcome first = DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 100, "first")));
        TraceSummaryDao.WriteOutcome again = DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 100, "first")));

        assertEquals(1, first.written);
        assertEquals(0, again.written);
        assertEquals(1, again.stale);
        assertEquals(1, DAO.getMCollection().countDocuments());
    }

    @Test
    public void anOlderRunLandingLateDoesNotOverwriteANewerSummary() {
        DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 200, "newer")));
        TraceSummaryDao.WriteOutcome late = DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 100, "older")));

        assertEquals(1, late.stale);
        assertEquals("newer", stored("t1").getSummary());
        assertEquals(T0 + 200, stored("t1").getLatestTs());
    }

    @Test
    public void aLaterSummaryReplacesContentAndKeepsTheEarliestFirstTs() {
        DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 100, "early")));
        DAO.bulkUpsert(Arrays.asList(ts("t1", T0 + 150, T0 + 300, "later")));

        TraceSummary t = stored("t1");
        assertEquals("later", t.getSummary());
        assertEquals(T0, t.getFirstTs());
        assertEquals(T0 + 300, t.getLatestTs());
    }

    @Test
    public void aStaleItemDoesNotBlockTheRestOfTheBatch() {
        DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 200, "newer")));
        TraceSummaryDao.WriteOutcome mixed = DAO.bulkUpsert(Arrays.asList(
            ts("t1", T0, T0 + 100, "older"),
            ts("t2", T0, T0 + 100, "fresh")));

        assertEquals(1, mixed.written);
        assertEquals(1, mixed.stale);
        assertEquals(0, mixed.failed);
        assertEquals("fresh", stored("t2").getSummary());
        // callers must not cite the one that was not stored
        assertEquals(new java.util.HashSet<>(Arrays.asList("t1")), mixed.notWrittenIds);
    }

    @Test
    public void itemsWithoutAnIdOrSummaryAreNotWritten() {
        TraceSummaryDao.WriteOutcome out = DAO.bulkUpsert(Arrays.asList(
            ts("", T0, T0 + 1, "no id"),
            ts("t1", T0, T0 + 1, "   "),
            ts("t2", T0, T0 + 1, null)));

        assertEquals(0, out.written + out.stale + out.failed);
        assertEquals(0, DAO.getMCollection().countDocuments());
    }

    @Test
    public void expiresAtIsADateNinetyDaysAfterTheLatestSpan() {
        DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 100, "s")));

        Document raw = DAO.getMCollection().withDocumentClass(Document.class).find().first();
        Object expiresAt = raw.get(TraceSummary.EXPIRES_AT);
        assertTrue("TTL needs a Date, got " + (expiresAt == null ? null : expiresAt.getClass()), expiresAt instanceof Date);
        assertEquals(T0 + 100 + TimeUnit.DAYS.toMillis(90), ((Date) expiresAt).getTime());
    }

    @Test
    public void overlongTextAndTopicsAreCapped() {
        TraceSummary t = ts("t1", T0, T0 + 1, new String(new char[2000]).replace('\0', 's'));
        t.setTitle(new String(new char[500]).replace('\0', 't'));
        List<TraceSummary.Topic> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(new TraceSummary.Topic("d" + i, "s" + i));
        t.setTopics(many);
        DAO.bulkUpsert(Arrays.asList(t));

        TraceSummary back = stored("t1");
        assertEquals(TraceSummary.MAX_SUMMARY_CHARS, back.getSummary().length());
        assertEquals(TraceSummary.MAX_TITLE_CHARS, back.getTitle().length());
        assertEquals(TraceSummary.MAX_TOPICS, back.getTopics().size());
    }

    @Test
    public void indexesIncludeAWorkingTtlAndTheUserTimelineIndex() {
        DAO.createIndicesIfAbsent();

        Document ttl = null;
        boolean hasUserIndex = false;
        for (Document idx : DAO.getMCollection().withDocumentClass(Document.class).listIndexes()) {
            if ("expiresAt_ttl".equals(idx.getString("name"))) ttl = idx;
            if ("userNameLower_latestTs_id".equals(idx.getString("name"))) hasUserIndex = true;
        }
        assertTrue(ttl != null);
        assertEquals(0, ((Number) ttl.get("expireAfterSeconds")).intValue());
        assertTrue(hasUserIndex);
    }

    @Test
    public void findByIdsReturnsOnlyTheRequestedTraces() {
        DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 1, "a"), ts("t2", T0, T0 + 1, "b"), ts("t3", T0, T0 + 1, "c")));

        Map<String, TraceSummary> found = DAO.findByIds(Arrays.asList("t1", "t3", "missing"));

        assertEquals(new HashSet<>(Arrays.asList("t1", "t3")), found.keySet());
        assertEquals("a", found.get("t1").getSummary());
        assertEquals("sess-1", found.get("t1").getSessionIdentifier());
    }

    @Test(expected = IllegalArgumentException.class)
    public void findByIdsRejectsAnOversizedListInsteadOfTruncatingIt() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i <= TraceSummaryDao.MAX_IDS_PER_QUERY; i++) ids.add("t" + i);
        DAO.findByIds(ids);
    }

    @Test
    public void activityPagingNeverSkipsOrRepeatsRowsThatShareATimestamp() {
        List<TraceSummary> rows = new ArrayList<>();
        // Five traces share the same latestTs: only the id can order them across a page boundary.
        for (String id : Arrays.asList("a", "b", "c", "d", "e")) rows.add(ts(id, T0, T0 + 500, "same-" + id));
        rows.add(ts("older", T0, T0 + 100, "older"));
        rows.add(ts("newest", T0, T0 + 900, "newest"));
        DAO.bulkUpsert(rows);

        List<String> seen = new ArrayList<>();
        Long cursorTs = null;
        String cursorId = null;
        for (int page = 0; page < 10; page++) {
            List<TraceSummary> got = DAO.findActivity(Arrays.asList("alice@example.com"), null, null, 0, Long.MAX_VALUE, cursorTs, cursorId, 2);
            if (got.isEmpty()) break;
            for (TraceSummary t : got) seen.add(t.getId());
            TraceSummary last = got.get(got.size() - 1);
            cursorTs = last.getLatestTs();
            cursorId = last.getId();
        }

        assertEquals(Arrays.asList("newest", "e", "d", "c", "b", "a", "older"), seen);
    }

    @Test
    public void activityFiltersByUserDeviceTrafficAndWindow() {
        TraceSummary other = ts("other-user", T0, T0 + 500, "x");
        other.setUserName("bob@example.com");
        TraceSummary otherDevice = ts("other-device", T0, T0 + 500, "x");
        otherDevice.setDeviceId("dev-2");
        TraceSummary notAtlas = ts("not-atlas", T0, T0 + 500, "x");
        notAtlas.setAtlasTraffic(false);
        TraceSummary outside = ts("outside", T0, T0 + 5_000, "x");
        TraceSummary hit = ts("hit", T0, T0 + 500, "x");
        DAO.bulkUpsert(Arrays.asList(other, otherDevice, notAtlas, outside, hit));

        // hit, other-device and not-atlas are alice's inside the window; other-user and outside are not.
        assertEquals(new HashSet<>(Arrays.asList("hit", "other-device", "not-atlas")), new HashSet<>(ids(
            DAO.findActivity(Arrays.asList("alice@example.com"), null, null, T0, T0 + 1_000, null, null, 50))));
        assertEquals(Collections.singletonList("hit"), ids(
            DAO.findActivity(Arrays.asList("alice@example.com"), "dev-1", true, T0, T0 + 1_000, null, null, 50)));
        assertEquals(Collections.singletonList("not-atlas"), ids(
            DAO.findActivity(Arrays.asList("alice@example.com"), "dev-1", false, T0, T0 + 1_000, null, null, 50)));
        assertTrue(DAO.findActivity(Arrays.asList(""), null, null, 0, Long.MAX_VALUE, null, null, 50).isEmpty());
    }

    @Test
    public void activityCoversEveryTrafficNameOfOnePersonAndNobodyElse() {
        TraceSummary upper = ts("as-mixed-case", T0, T0 + 100, "x");
        upper.setUserName("Alice@Example.com");
        TraceSummary lower = ts("as-lower-case", T0, T0 + 200, "x");
        TraceSummary other = ts("someone-else", T0, T0 + 300, "x");
        other.setUserName("bob@example.com");
        DAO.bulkUpsert(Arrays.asList(upper, lower, other));

        assertEquals(Arrays.asList("as-lower-case", "as-mixed-case"), ids(
            DAO.findActivity(Arrays.asList("alice@example.com", "alice@other.io"), null, null, 0, Long.MAX_VALUE, null, null, 50)));
        assertTrue(DAO.findActivity(new ArrayList<>(), null, null, 0, Long.MAX_VALUE, null, null, 50).isEmpty());
        assertTrue(DAO.findActivity(null, null, null, 0, Long.MAX_VALUE, null, null, 50).isEmpty());
    }

    @Test
    public void activityPageSizeIsCapped() {
        List<TraceSummary> rows = new ArrayList<>();
        for (int i = 0; i < TraceSummaryDao.MAX_ACTIVITY_PAGE + 10; i++) rows.add(ts("t" + i, T0, T0 + i, "s"));
        DAO.bulkUpsert(rows);

        assertEquals(TraceSummaryDao.MAX_ACTIVITY_PAGE,
            DAO.findActivity(Arrays.asList("alice@example.com"), null, null, 0, Long.MAX_VALUE, null, null, 100_000).size());
    }

    private static List<String> ids(List<TraceSummary> rows) {
        List<String> out = new ArrayList<>();
        for (TraceSummary t : rows) out.add(t.getId());
        return out;
    }

    private static TraceSummary flag(String id, long ts, String... policies) {
        TraceSummary t = new TraceSummary();
        t.setId(id);
        t.setSessionIdentifier("sess-1");
        t.setServiceId("claudecli");
        t.setDeviceId("dev-1");
        t.setUserName("Alice@Example.com");
        t.setAtlasTraffic(true);
        t.setFirstTs(ts);
        t.setLatestTs(ts);
        t.setGuardrailViolated(true);
        t.setGuardrailPolicies(Arrays.asList(policies));
        return t;
    }

    @Test
    public void flaggingATraceWithNoSummaryCreatesARowWithoutSummaryText() {
        TraceSummaryDao.WriteOutcome out = DAO.markGuardrail(Arrays.asList(flag("g1", T0 + 50, "Prompt injection")));
        assertEquals(1, out.written);
        TraceSummary s = stored("g1");
        assertTrue(s.isGuardrailViolated());
        assertEquals(Arrays.asList("Prompt injection"), s.getGuardrailPolicies());
        assertEquals("alice@example.com", s.getUserNameLower());
        assertEquals(T0 + 50, s.getLatestTs());
        assertEquals(null, s.getSummary());
        assertNotNull(s.getExpiresAt());
    }

    @Test
    public void flagIsNeverClearedAndPoliciesAccumulateWithoutDuplicates() {
        DAO.markGuardrail(Arrays.asList(flag("g1", T0, "A")));
        DAO.markGuardrail(Arrays.asList(flag("g1", T0 + 10, "B", "A")));
        TraceSummary clean = flag("g1", T0 + 20);
        clean.setGuardrailViolated(false);
        clean.setGuardrailPolicies(new ArrayList<>());
        DAO.markGuardrail(Arrays.asList(clean));   // a later clean batch must not clear it (flag is only ever set)
        TraceSummary s = stored("g1");
        assertTrue(s.isGuardrailViolated());
        assertEquals(new HashSet<>(Arrays.asList("A", "B")), new HashSet<>(s.getGuardrailPolicies()));
        assertEquals(2, s.getGuardrailPolicies().size());
        assertEquals(T0, s.getLatestTs());           // identity and timing are written only on insert
    }

    @Test
    public void aSummaryWrittenAfterAFlagKeepsTheFlagAndFillsTheFlagOnlyRow() {
        // The flagged tool span is newer than the LLM span that gets summarised later.
        DAO.markGuardrail(Arrays.asList(flag("g1", T0 + 500, "A")));
        TraceSummaryDao.WriteOutcome out = DAO.bulkUpsert(Arrays.asList(ts("g1", T0, T0 + 100, "the summary")));
        assertEquals(1, out.written);
        assertEquals(0, out.stale);
        TraceSummary s = stored("g1");
        assertEquals("the summary", s.getSummary());
        assertTrue(s.isGuardrailViolated());
        assertEquals(Arrays.asList("A"), s.getGuardrailPolicies());
    }

    @Test
    public void flaggingASummarisedTraceKeepsItsSummary() {
        DAO.bulkUpsert(Arrays.asList(ts("g1", T0, T0 + 100, "kept")));
        DAO.markGuardrail(Arrays.asList(flag("g1", T0 + 999, "A")));
        TraceSummary s = stored("g1");
        assertEquals("kept", s.getSummary());
        assertEquals(T0 + 100, s.getLatestTs());      // the flag did not move the summary's point in the trace
        assertTrue(s.isGuardrailViolated());
    }

    @Test
    public void aSummaryOfTheSamePointStillCannotReplaceANewerSummary() {
        DAO.bulkUpsert(Arrays.asList(ts("g1", T0, T0 + 100, "newer")));
        DAO.markGuardrail(Arrays.asList(flag("g1", T0, "A")));
        TraceSummaryDao.WriteOutcome out = DAO.bulkUpsert(Arrays.asList(ts("g1", T0, T0 + 50, "older")));
        assertEquals(1, out.stale);
        assertEquals("newer", stored("g1").getSummary());
    }

    @Test
    public void flaggingIgnoresItemsWithoutAnIdAndEmptyInput() {
        assertEquals(0, DAO.markGuardrail(null).written);
        assertEquals(0, DAO.markGuardrail(new ArrayList<>()).written);
        TraceSummary noId = flag("x", T0, "A");
        noId.setId("");
        assertEquals(0, DAO.markGuardrail(Arrays.asList(noId)).written);
    }

    @Test
    public void activityPagesCarryTheFlag() {
        DAO.bulkUpsert(Arrays.asList(ts("t1", T0, T0 + 100, "s")));
        DAO.markGuardrail(Arrays.asList(flag("t1", T0 + 100, "A")));
        List<TraceSummary> page = DAO.findActivity(Arrays.asList("alice@example.com"), null, null, 0, T0 * 2, null, null, 10);
        assertEquals(1, page.size());
        assertTrue(page.get(0).isGuardrailViolated());
        assertEquals(Arrays.asList("A"), page.get(0).getGuardrailPolicies());
    }
}
