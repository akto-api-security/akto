package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.utils.elasticsearch.AgentQueryRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Groups one tick's LLM records into per-trace work. Pure: no I/O, so the grouping rules are
 * unit-testable. Records without a traceId cannot be summarised (there is nothing to key the
 * summary on) and are only counted.
 */
public final class TraceGrouper {

    public static final int MAX_TURNS = 8;
    public static final int MAX_QUERY_CHARS = 600;
    public static final int MAX_RESPONSE_CHARS = 400;

    private TraceGrouper() {}

    public static final class Result {
        public final List<TraceWork> work;
        public final int withoutTraceId;
        /** Traces beyond the per-tick cap; they are not summarised this tick. */
        public final int overCap;

        Result(List<TraceWork> work, int withoutTraceId, int overCap) {
            this.work = work;
            this.withoutTraceId = withoutTraceId;
            this.overCap = overCap;
        }
    }

    /**
     * @param topics classification of each record (may lack entries), used to attach topics to the trace
     * @param maxTraces most recently active traces kept
     */
    public static Result group(List<AgentQueryRecord> records, Map<AgentQueryRecord, TraceSummary.Topic> topics,
                               int maxTraces) {
        Map<String, List<AgentQueryRecord>> byTrace = new LinkedHashMap<>();
        int withoutTraceId = 0;
        for (AgentQueryRecord rec : records) {
            String id = rec.getTraceId();
            if (id == null || id.isEmpty()) { withoutTraceId++; continue; }
            byTrace.computeIfAbsent(id, k -> new ArrayList<>()).add(rec);
        }

        List<TraceWork> all = new ArrayList<>();
        for (Map.Entry<String, List<AgentQueryRecord>> e : byTrace.entrySet()) {
            all.add(toWork(e.getKey(), e.getValue(), topics));
        }
        all.sort(Comparator.comparingLong((TraceWork w) -> w.latestTs).reversed());

        int overCap = Math.max(0, all.size() - maxTraces);
        List<TraceWork> kept = overCap == 0 ? all : new ArrayList<>(all.subList(0, maxTraces));
        return new Result(kept, withoutTraceId, overCap);
    }

    private static TraceWork toWork(String traceId, List<AgentQueryRecord> recs,
                                    Map<AgentQueryRecord, TraceSummary.Topic> topics) {
        recs.sort(Comparator.comparingLong(AgentQueryRecord::getTimeStampMs));
        AgentQueryRecord latest = recs.get(recs.size() - 1);

        List<TraceWork.Turn> turns = new ArrayList<>();
        for (AgentQueryRecord r : recs.subList(Math.max(0, recs.size() - MAX_TURNS), recs.size())) {
            turns.add(new TraceWork.Turn(
                truncate(r.getQueryPayload(), MAX_QUERY_CHARS),
                truncate(r.getResponsePayload(), MAX_RESPONSE_CHARS)));
        }

        Set<String> seen = new LinkedHashSet<>();
        List<TraceSummary.Topic> traceTopics = new ArrayList<>();
        for (AgentQueryRecord r : recs) {
            TraceSummary.Topic t = topics.get(r);
            if (t == null || t.getTopic() == null || t.getTopic().isEmpty()) continue;
            String sub = t.getSubTopic() == null ? "" : t.getSubTopic();
            if (seen.add(t.getTopic() + '\0' + sub) && traceTopics.size() < TraceSummary.MAX_TOPICS) {
                traceTopics.add(new TraceSummary.Topic(t.getTopic(), sub));
            }
        }

        return new TraceWork(traceId, latest.getSessionIdentifier(), latest.getServiceId(), latest.getDeviceId(),
            latest.getUserName(), latest.getIsAtlasTraffic(), turns, traceTopics,
            recs.get(0).getTimeStampMs(), latest.getTimeStampMs());
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
