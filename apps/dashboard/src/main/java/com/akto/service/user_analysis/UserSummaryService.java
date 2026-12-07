package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.UserAnalysisData;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shapes a user's (app, device) documents into the per-app summary response of the People flyout.
 * Pure: the caller fetches the documents.
 *
 * The summary text keeps the visibility the stored aiSummary always had. The cited traces' titles
 * and summaries are prompt-derived, so they are only included for admins; everyone else gets ids and
 * times.
 */
public final class UserSummaryService {

    public static final int MAX_REFS_PER_APP = 5;

    private UserSummaryService() {}

    public static Map<String, Object> build(List<UserAnalysisData> docs, boolean includeContent) {
        List<Map<String, Object>> apps = new ArrayList<>();
        Map<String, Map<String, Integer>> topics = new LinkedHashMap<>();
        long inTokens = 0;
        long outTokens = 0;

        for (UserAnalysisData d : docs) {
            if (d.getId() == null) continue;
            inTokens += d.getTotalInputTokens();
            outTokens += d.getTotalOutputTokens();
            mergeTopics(topics, d.getTopicHierarchy());

            Map<String, Object> app = new LinkedHashMap<>();
            app.put("serviceId", d.getId().getServiceId());
            app.put("deviceId", d.getId().getDeviceId());
            app.put("summary", d.getAiSummary() == null ? "" : d.getAiSummary());
            app.put("summaryUpdatedAt", d.getSummaryUpdatedAt() > 0 ? d.getSummaryUpdatedAt() : d.getLastUpdatedAt());
            app.put("refs", refs(d.getSummaryRefs(), includeContent));
            apps.add(app);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("apps", apps);
        out.put("topicHierarchy", topics);
        out.put("totalInputTokens", inTokens);
        out.put("totalOutputTokens", outTokens);
        return out;
    }

    private static List<Map<String, Object>> refs(List<UserAnalysisData.SummaryRef> refs, boolean includeContent) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (refs == null) return out;
        List<UserAnalysisData.SummaryRef> sorted = new ArrayList<>(refs);
        sorted.sort(Comparator.comparingLong(UserAnalysisData.SummaryRef::getTimestampMs).reversed());
        Set<String> seen = new HashSet<>();
        for (UserAnalysisData.SummaryRef r : sorted) {
            if (r.getTraceId() == null || !seen.add(r.getTraceId())) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("traceId", r.getTraceId());
            m.put("sessionIdentifier", r.getSessionIdentifier());
            m.put("timestampMs", r.getTimestampMs());
            if (includeContent) {
                m.put("title", r.getTitle());
                m.put("summary", r.getSummary());
            }
            out.add(m);
            if (out.size() >= MAX_REFS_PER_APP) break;
        }
        return out;
    }

    private static void mergeTopics(Map<String, Map<String, Integer>> into, Map<String, Map<String, Integer>> from) {
        if (from == null) return;
        for (Map.Entry<String, Map<String, Integer>> e : from.entrySet()) {
            Map<String, Integer> subs = into.computeIfAbsent(e.getKey(), k -> new LinkedHashMap<>());
            if (e.getValue() == null) continue;
            for (Map.Entry<String, Integer> s : e.getValue().entrySet()) subs.merge(s.getKey(), s.getValue(), Integer::sum);
        }
    }
}
