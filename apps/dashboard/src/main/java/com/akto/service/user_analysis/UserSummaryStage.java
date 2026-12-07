package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.UserAnalysisDataDao;
import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.dto.agentic_sessions.UserAnalysisData;
import com.akto.gpt.handlers.gpt_prompts.PromptText;
import com.akto.gpt.handlers.gpt_prompts.UserActivitySummarizer;
import com.mongodb.BasicDBObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Turns this tick's new trace summaries into, per (app, device), an updated user summary that cites
 * the traces it is based on. The model cites labels; labels are mapped back to trace ids here, and
 * the summarizer already dropped labels it was not sent. A failed rollup yields no update, so the
 * stored summary and refs are kept.
 */
public final class UserSummaryStage {

    /** Existing aiSummary per key (keyed by UserAnalysisDataDao.keyOf); at most 50 keys per call. */
    public interface Rollup {
        UserActivitySummarizer.Result rollup(String existingSummary, List<BasicDBObject> items);
    }

    public static final int MAX_KEYS = UserAnalysisDataDao.MAX_KEYS_PER_LOOKUP;
    public static final int MAX_REF_SUMMARY_CHARS = 300;

    public static final class Result {
        public final Map<AggregateKey, UserSummaryUpdate> updates = new LinkedHashMap<>();
        public int keys;
        public int updated;
        public int llmFailed;
        public int noCitations;
        public int skippedBudget;
        public boolean existingLookupFailed;
        public String firstError;

        public String toLogString() {
            return "keys=" + keys + " updated=" + updated + " llmFailed=" + llmFailed
                + " noCitations=" + noCitations + " skippedBudget=" + skippedBudget
                + " existingLookupFailed=" + existingLookupFailed
                + (firstError == null ? "" : " firstError=" + firstError);
        }
    }

    private final Function<Collection<UserAnalysisData.UserAnalysisDataKey>, Map<String, String>> existingLookup;
    private final Rollup rollup;

    public UserSummaryStage(Function<Collection<UserAnalysisData.UserAnalysisDataKey>, Map<String, String>> existingLookup,
                            Rollup rollup) {
        this.existingLookup = existingLookup;
        this.rollup = rollup;
    }

    public Result run(List<TraceSummary> summaries, Deadline deadline) {
        Result res = new Result();
        Map<AggregateKey, List<TraceSummary>> byKey = new HashMap<>();
        for (TraceSummary s : summaries) {
            if (s.getServiceId() == null || s.getDeviceId() == null) continue;
            byKey.computeIfAbsent(new AggregateKey(s.getServiceId(), s.getDeviceId()), k -> new ArrayList<>()).add(s);
        }
        res.keys = byKey.size();
        if (byKey.isEmpty()) return res;

        List<Map.Entry<AggregateKey, List<TraceSummary>>> ordered = new ArrayList<>(byKey.entrySet());
        for (Map.Entry<AggregateKey, List<TraceSummary>> e : ordered) {
            e.getValue().sort(Comparator.comparingLong(TraceSummary::getLatestTs).reversed());
        }
        ordered.sort(Comparator.comparingLong(
            (Map.Entry<AggregateKey, List<TraceSummary>> e) -> e.getValue().get(0).getLatestTs()).reversed());
        if (ordered.size() > MAX_KEYS) {
            res.skippedBudget += ordered.size() - MAX_KEYS;
            ordered = ordered.subList(0, MAX_KEYS);
        }

        Map<String, String> existing = lookupExisting(ordered, res);
        if (existing == null) return res;

        for (int i = 0; i < ordered.size(); i++) {
            if (deadline.expired()) {
                res.skippedBudget += ordered.size() - i;
                break;
            }
            AggregateKey key = ordered.get(i).getKey();
            roll(key, ordered.get(i).getValue(), existing.getOrDefault(UserAnalysisDataDao.keyOf(key.serviceId, key.deviceId), ""), res);
        }
        return res;
    }

    private Map<String, String> lookupExisting(List<Map.Entry<AggregateKey, List<TraceSummary>>> ordered, Result res) {
        List<UserAnalysisData.UserAnalysisDataKey> keys = new ArrayList<>();
        for (Map.Entry<AggregateKey, List<TraceSummary>> e : ordered) {
            keys.add(new UserAnalysisData.UserAnalysisDataKey(e.getKey().serviceId, e.getKey().deviceId));
        }
        try {
            return existingLookup.apply(keys);
        } catch (Exception e) {
            // Rolling up without the old summary would replace it with one that forgets the past.
            res.existingLookupFailed = true;
            res.firstError = e.getMessage();
            return null;
        }
    }

    private void roll(AggregateKey key, List<TraceSummary> traces, String existing, Result res) {
        List<TraceSummary> used = traces.subList(0, Math.min(traces.size(), UserActivitySummarizer.MAX_ITEMS));
        Map<String, TraceSummary> byLabel = new LinkedHashMap<>();
        List<BasicDBObject> items = new ArrayList<>();
        for (int i = 0; i < used.size(); i++) {
            String label = "R" + (i + 1);
            byLabel.put(label, used.get(i));
            items.add(new BasicDBObject(UserActivitySummarizer.LABEL, label)
                .append(UserActivitySummarizer.TITLE, Objects.toString(used.get(i).getTitle(), ""))
                .append(UserActivitySummarizer.SUMMARY, Objects.toString(used.get(i).getSummary(), "")));
        }

        UserActivitySummarizer.Result r;
        try {
            r = rollup.rollup(existing, items);
        } catch (Exception e) {
            if (res.firstError == null) res.firstError = e.getMessage();
            r = null;
        }
        if (r == null) { res.llmFailed++; return; }

        List<UserAnalysisData.SummaryRef> refs = new ArrayList<>();
        for (String label : r.citedLabels) {
            TraceSummary t = byLabel.get(label);
            if (t == null) continue;
            refs.add(new UserAnalysisData.SummaryRef(t.getId(), t.getSessionIdentifier(), t.getLatestTs(),
                Objects.toString(t.getTitle(), ""), PromptText.truncate(t.getSummary(), MAX_REF_SUMMARY_CHARS)));
        }
        if (refs.isEmpty()) res.noCitations++;
        res.updates.put(key, new UserSummaryUpdate(r.summary, refs));
        res.updated++;
    }
}
