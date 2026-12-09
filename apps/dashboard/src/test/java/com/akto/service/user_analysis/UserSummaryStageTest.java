package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.UserAnalysisDataDao;
import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.gpt.handlers.gpt_prompts.UserActivitySummarizer;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class UserSummaryStageTest {

    private static final Deadline OPEN = Deadline.afterMs(60_000);

    private static TraceSummary ts(String id, String svc, String dev, long latest) {
        TraceSummary s = new TraceSummary();
        s.setId(id); s.setServiceId(svc); s.setDeviceId(dev); s.setSessionIdentifier("sess-" + id);
        s.setTitle("title " + id); s.setSummary("summary " + id); s.setLatestTs(latest);
        return s;
    }

    private static UserActivitySummarizer.Result result(String summary, String... cited) {
        return new UserActivitySummarizer.Result(summary, Arrays.asList(cited));
    }

    @Test
    public void mapsCitedLabelsBackToTraceIdsNewestFirst() {
        UserSummaryStage stage = new UserSummaryStage(k -> new HashMap<>(),
            (existing, items) -> result("Works on auth.", "R2"));
        UserSummaryStage.Result r = stage.run(
            Arrays.asList(ts("old", "svc", "dev", 100), ts("new", "svc", "dev", 200)), OPEN);
        UserSummaryUpdate u = r.updates.get(new AggregateKey("svc", "dev"));
        assertEquals("Works on auth.", u.summary);
        assertEquals(1, u.refs.size());
        assertEquals("old", u.refs.get(0).getTraceId());   // R1 = newest ("new"), R2 = "old"
        assertEquals(100, u.refs.get(0).getTimestampMs());
    }

    @Test
    public void failedRollupProducesNoUpdateSoStoredSummaryIsKept() {
        UserSummaryStage.Result r = new UserSummaryStage(k -> new HashMap<>(), (e, i) -> null)
            .run(Arrays.asList(ts("a", "svc", "dev", 1)), OPEN);
        assertTrue(r.updates.isEmpty());
        assertEquals(1, r.llmFailed);
    }

    @Test
    public void passesTheExistingSummaryToTheRollup() {
        Map<String, String> existing = new HashMap<>();
        existing.put(UserAnalysisDataDao.keyOf("svc", "dev"), "previous summary");
        String[] seen = {null};
        new UserSummaryStage(k -> existing, (e, i) -> { seen[0] = e; return null; })
            .run(Arrays.asList(ts("a", "svc", "dev", 1)), OPEN);
        assertEquals("previous summary", seen[0]);
    }

    @Test
    public void existingLookupFailureSkipsRollupsRatherThanForgettingThePast() {
        int[] calls = {0};
        UserSummaryStage.Result r = new UserSummaryStage(k -> { throw new RuntimeException("down"); },
            (e, i) -> { calls[0]++; return null; }).run(Arrays.asList(ts("a", "svc", "dev", 1)), OPEN);
        assertTrue(r.existingLookupFailed);
        assertEquals(0, calls[0]);
    }

    @Test
    public void oneRollupPerAppDevicePairAndExpiredDeadlineSkips() {
        int[] calls = {0};
        UserSummaryStage stage = new UserSummaryStage(k -> new HashMap<>(), (e, i) -> { calls[0]++; return null; });
        stage.run(Arrays.asList(ts("a", "s1", "d", 1), ts("b", "s1", "d", 2), ts("c", "s2", "d", 3)), OPEN);
        assertEquals(2, calls[0]);

        calls[0] = 0;
        UserSummaryStage.Result r = stage.run(Arrays.asList(ts("a", "s1", "d", 1)), Deadline.afterMs(-1));
        assertEquals(0, calls[0]);
        assertEquals(1, r.skippedBudget);
    }

    @Test
    public void summariesWithoutAnAppOrDeviceAreIgnored() {
        List<TraceSummary> in = new ArrayList<>();
        in.add(ts("a", null, "dev", 1));
        assertEquals(0, new UserSummaryStage(k -> new HashMap<>(), (e, i) -> null).run(in, OPEN).keys);
    }
}
