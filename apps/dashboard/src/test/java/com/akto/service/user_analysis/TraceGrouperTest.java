package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import org.junit.Test;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class TraceGrouperTest {

    private static AgentQueryRecord rec(String trace, long ts, String q) {
        return new AgentQueryRecord("d" + ts, 1, "svc", "dev", "alice", "sess", q, "resp-" + ts, ts, 10, 5,
            trace, "span" + ts, true, "", "");
    }

    @Test
    public void groupsByTraceAndCountsRecordsWithoutTraceId() {
        List<AgentQueryRecord> recs = new ArrayList<>();
        recs.add(rec("t1", 100, "a"));
        recs.add(rec("t1", 200, "b"));
        recs.add(rec("t2", 300, "c"));
        recs.add(rec(null, 400, "orphan"));
        recs.add(rec("", 500, "orphan2"));
        TraceGrouper.Result r = TraceGrouper.group(recs, new IdentityHashMap<>(), 10);
        assertEquals(2, r.work.size());
        assertEquals(2, r.withoutTraceId);
        assertEquals("t2", r.work.get(0).traceId);   // newest first
        TraceWork t1 = r.work.get(1);
        assertEquals(100, t1.firstTs);
        assertEquals(200, t1.latestTs);
        assertEquals(2, t1.turns.size());
    }

    @Test
    public void keepsOnlyTheLastTurnsAndTruncatesThem() {
        List<AgentQueryRecord> recs = new ArrayList<>();
        String huge = new String(new char[5000]).replace('\0', 'q');
        for (int i = 1; i <= TraceGrouper.MAX_TURNS + 3; i++) recs.add(rec("t", i * 10L, huge));
        TraceWork w = TraceGrouper.group(recs, new IdentityHashMap<>(), 10).work.get(0);
        assertEquals(TraceGrouper.MAX_TURNS, w.turns.size());
        assertEquals(TraceGrouper.MAX_QUERY_CHARS, w.turns.get(0).query.length());
        assertEquals(10L, w.firstTs);                 // first/latest still span the whole trace
        assertEquals((TraceGrouper.MAX_TURNS + 3) * 10L, w.latestTs);
    }

    @Test
    public void capsTracesKeepingTheMostRecentAndReportsTheRest() {
        List<AgentQueryRecord> recs = new ArrayList<>();
        for (int i = 1; i <= 5; i++) recs.add(rec("t" + i, i * 100L, "x"));
        TraceGrouper.Result r = TraceGrouper.group(recs, new IdentityHashMap<>(), 2);
        assertEquals(2, r.work.size());
        assertEquals(3, r.overCap);
        assertEquals("t5", r.work.get(0).traceId);
        assertEquals("t4", r.work.get(1).traceId);
    }

    @Test
    public void attachesDistinctTopicsFromClassification() {
        AgentQueryRecord a = rec("t", 1, "a"), b = rec("t", 2, "b"), c = rec("t", 3, "c");
        Map<AgentQueryRecord, TraceSummary.Topic> topics = new IdentityHashMap<>();
        topics.put(a, new TraceSummary.Topic("technology", "backend"));
        topics.put(b, new TraceSummary.Topic("technology", "backend"));
        topics.put(c, new TraceSummary.Topic("security", "auth"));
        List<AgentQueryRecord> recs = new ArrayList<>(Arrays.asList(a, b, c));
        TraceWork w = TraceGrouper.group(recs, topics, 10).work.get(0);
        assertEquals(2, w.topics.size());
    }

    @Test
    public void takesOwnershipFromTheLatestRecord() {
        AgentQueryRecord first = new AgentQueryRecord("1", 1, "svcA", "devA", "alice", "s1", "q", "r", 1, 1, 1, "t", "a", true, "", "");
        AgentQueryRecord last = new AgentQueryRecord("2", 1, "svcB", "devB", "alice", "s2", "q", "r", 2, 1, 1, "t", "b", false, "", "");
        TraceWork w = TraceGrouper.group(new ArrayList<>(Arrays.asList(last, first)), new HashMap<>(), 10).work.get(0);
        assertEquals("svcB", w.serviceId);
        assertEquals("s2", w.sessionIdentifier);
        assertFalse(w.atlasTraffic);
    }
}
