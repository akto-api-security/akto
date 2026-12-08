package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.TraceSummaryDao;
import com.akto.dto.agentic_sessions.TraceSummary;
import com.mongodb.BasicDBObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class TraceSummaryStageTest {

    private static final Deadline OPEN = Deadline.afterMs(60_000);

    private static TraceWork work(String id, long first, long latest) {
        return new TraceWork(id, "sess", "svc", "dev", "alice", true,
            List.of(new TraceWork.Turn("q", "r")), new ArrayList<>(), first, latest);
    }

    private static TraceSummary stored(String id, long first, long latest) {
        TraceSummary s = new TraceSummary();
        s.setId(id); s.setTitle("old title"); s.setSummary("old summary"); s.setFirstTs(first); s.setLatestTs(latest);
        return s;
    }

    private static Map<String, BasicDBObject> answerAll(List<BasicDBObject> inputs) {
        Map<String, BasicDBObject> out = new HashMap<>();
        for (BasicDBObject in : inputs) {
            out.put(in.getString("label"), new BasicDBObject("title", "T-" + in.getString("label")).append("summary", "S"));
        }
        return out;
    }

    private static TraceSummaryStage stage(Map<String, TraceSummary> prior, TraceSummaryStage.Summarizer sm,
                                           List<List<TraceSummary>> written) {
        return new TraceSummaryStage(
            ids -> { Map<String, TraceSummary> m = new HashMap<>(); for (String i : ids) if (prior.containsKey(i)) m.put(i, prior.get(i)); return m; },
            sm,
            batch -> { written.add(new ArrayList<>(batch)); return new TraceSummaryDao.WriteOutcome(batch.size(), 0, 0); },
            () -> 999L, 2);
    }

    @Test
    public void summarisesAndWritesEveryBatch() {
        List<List<TraceSummary>> written = new ArrayList<>();
        TraceSummaryStage.Result r = stage(new HashMap<>(), TraceSummaryStageTest::answerAll, written)
            .run(List.of(work("a", 1, 10), work("b", 2, 20), work("c", 3, 30)), OPEN);
        assertEquals(3, r.summarised);
        assertEquals(3, r.written);
        assertEquals(2, written.size());              // batch size 2 -> saved after each call
        assertEquals(999L, written.get(0).get(0).getSummaryAt());
    }

    @Test
    public void skipsTheLlmWhenStoredSummaryAlreadyCoversTheTrace() {
        int[] calls = {0};
        Map<String, TraceSummary> prior = new HashMap<>();
        prior.put("a", stored("a", 1, 10));
        TraceSummaryStage.Result r = stage(prior, in -> { calls[0]++; return answerAll(in); }, new ArrayList<>())
            .run(List.of(work("a", 1, 10)), OPEN);
        assertEquals(0, calls[0]);
        assertEquals(1, r.alreadyCovered);
        assertEquals(0, r.summarised);
    }

    @Test
    public void newerSpansResummariseWithPriorContextAndKeepEarliestFirstTs() {
        List<BasicDBObject> seen = new ArrayList<>();
        Map<String, TraceSummary> prior = new HashMap<>();
        prior.put("a", stored("a", 5, 10));
        List<List<TraceSummary>> written = new ArrayList<>();
        stage(prior, in -> { seen.addAll(in); return answerAll(in); }, written).run(List.of(work("a", 8, 20)), OPEN);
        assertEquals("old summary", seen.get(0).getString("priorSummary"));
        assertEquals(5, written.get(0).get(0).getFirstTs());
        assertEquals(20, written.get(0).get(0).getLatestTs());
    }

    @Test
    public void failedCallIsCountedAndWritesNothing() {
        List<List<TraceSummary>> written = new ArrayList<>();
        TraceSummaryStage.Result r = stage(new HashMap<>(), in -> null, written)
            .run(List.of(work("a", 1, 10), work("b", 2, 20)), OPEN);
        assertEquals(2, r.llmFailed);
        assertTrue(written.isEmpty());
        assertTrue(r.summaries.isEmpty());
    }

    @Test
    public void unusableAnswerForOneTraceDoesNotDropItsNeighbours() {
        TraceSummaryStage.Result r = stage(new HashMap<>(), in -> {
            Map<String, BasicDBObject> m = answerAll(in);
            m.remove("T2");
            return m;
        }, new ArrayList<>()).run(List.of(work("a", 1, 10), work("b", 2, 20)), OPEN);
        assertEquals(1, r.summarised);
        assertEquals(1, r.unusableAnswer);
    }

    @Test
    public void expiredDeadlineSkipsWorkAndCountsIt() {
        Deadline expired = Deadline.afterMs(-1);
        int[] calls = {0};
        TraceSummaryStage.Result r = stage(new HashMap<>(), in -> { calls[0]++; return answerAll(in); }, new ArrayList<>())
            .run(List.of(work("a", 1, 10), work("b", 2, 20), work("c", 3, 30)), expired);
        assertEquals(0, calls[0]);
        assertEquals(3, r.skippedBudget);
    }

    @Test
    public void writeFailureIsCountedAndTheTraceIsNotCitedLater() {
        TraceSummaryStage s = new TraceSummaryStage(ids -> new HashMap<>(), TraceSummaryStageTest::answerAll,
            batch -> { throw new RuntimeException("mongo down"); }, () -> 1L, 5);
        TraceSummaryStage.Result r = s.run(List.of(work("a", 1, 10)), OPEN);
        assertEquals(1, r.writeFailed);
        assertTrue(r.summaries.isEmpty());
    }

    @Test
    public void priorLookupFailureSkipsTheWorkSoAFullerStoredSummaryIsNeverReplacedByAPartialOne() {
        int[] calls = {0};
        List<List<TraceSummary>> written = new ArrayList<>();
        TraceSummaryStage s = new TraceSummaryStage(ids -> { throw new RuntimeException("down"); },
            in -> { calls[0]++; return answerAll(in); },
            batch -> { written.add(batch); return new TraceSummaryDao.WriteOutcome(batch.size(), 0, 0); }, () -> 1L, 5);
        TraceSummaryStage.Result r = s.run(List.of(work("a", 1, 10), work("b", 2, 20)), OPEN);
        assertTrue(r.priorLookupFailed);
        assertEquals(0, calls[0]);
        assertTrue(written.isEmpty());
        assertEquals(2, r.skippedPriorLookup);
        assertEquals("down", r.firstError);
    }

    @Test
    public void tracesWhoseWriteDidNotLandAreNotHandedToTheUserRollup() {
        TraceSummaryStage s = new TraceSummaryStage(ids -> new HashMap<>(), TraceSummaryStageTest::answerAll,
            batch -> new TraceSummaryDao.WriteOutcome(1, 0, 1, new java.util.HashSet<>(List.of("b"))), () -> 1L, 5);
        TraceSummaryStage.Result r = s.run(List.of(work("a", 1, 10), work("b", 2, 20)), OPEN);
        assertEquals(1, r.summaries.size());
        assertEquals("a", r.summaries.get(0).getId());
        assertEquals(1, r.writeFailed);
    }

    @Test
    public void summarizerExceptionIsTreatedAsFailedCall() {
        TraceSummaryStage.Result r = stage(new HashMap<>(), in -> { throw new RuntimeException("boom"); }, new ArrayList<>())
            .run(List.of(work("a", 1, 10)), OPEN);
        assertEquals(1, r.llmFailed);
    }

    @Test
    public void aStoredRowThatOnlyCarriesAGuardrailFlagDoesNotCountAsCovered() {
        TraceSummary flagOnly = new TraceSummary();
        flagOnly.setId("a"); flagOnly.setLatestTs(500); flagOnly.setGuardrailViolated(true);   // no summary text
        List<List<TraceSummary>> written = new ArrayList<>();
        TraceSummaryStage.Result r = stage(new HashMap<>(Map.of("a", flagOnly)), TraceSummaryStageTest::answerAll, written)
            .run(List.of(work("a", 1, 100)), OPEN);
        assertEquals(0, r.alreadyCovered);
        assertEquals(1, r.summarised);
    }
}
