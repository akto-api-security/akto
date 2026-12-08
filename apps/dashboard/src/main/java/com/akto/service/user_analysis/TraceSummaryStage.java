package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.TraceSummaryDao;
import com.akto.dto.agentic_sessions.TraceSummary;
import com.mongodb.BasicDBObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Writes the title and summary of each trace and stores them, a few traces per LLM call. Results are
 * saved after every call, so a deadline or a crash keeps what was finished. A trace whose stored
 * summary already covers its latest span is skipped without an LLM call.
 *
 * Nothing here throws on a bad model answer: a failed call or an unusable answer for a trace is
 * counted and that trace simply has no (new) summary. Stored summaries are never overwritten by a
 * failure.
 */
public final class TraceSummaryStage {

    /** label -> {title, summary}; null when the call failed. */
    public interface Summarizer {
        Map<String, BasicDBObject> summarize(List<BasicDBObject> traces);
    }

    public static final class Result {
        /** Summaries handed to the store this run; the user rollup cites from these. */
        public final List<TraceSummary> summaries = new ArrayList<>();
        public int traces;
        public int alreadyCovered;
        public int summarised;
        public int llmFailed;
        public int unusableAnswer;
        public int skippedBudget;
        public int skippedPriorLookup;
        public int written;
        public int stale;
        public int writeFailed;
        public boolean priorLookupFailed;
        /** First exception message seen, so a run that only logged counters still says why. */
        public String firstError;

        public String toLogString() {
            return "traces=" + traces + " alreadyCovered=" + alreadyCovered + " summarised=" + summarised
                + " llmFailed=" + llmFailed + " unusableAnswer=" + unusableAnswer
                + " skippedBudget=" + skippedBudget
                + " skippedPriorLookup=" + skippedPriorLookup + " written=" + written + " stale=" + stale
                + " writeFailed=" + writeFailed + " priorLookupFailed=" + priorLookupFailed
                + (firstError == null ? "" : " firstError=" + firstError);
        }
    }

    private final Function<Collection<String>, Map<String, TraceSummary>> priorLookup;
    private final Summarizer summarizer;
    private final Function<List<TraceSummary>, TraceSummaryDao.WriteOutcome> writer;
    private final LongSupplier clock;
    private final int batchSize;

    public TraceSummaryStage(Function<Collection<String>, Map<String, TraceSummary>> priorLookup,
                             Summarizer summarizer,
                             Function<List<TraceSummary>, TraceSummaryDao.WriteOutcome> writer,
                             LongSupplier clock, int batchSize) {
        this.priorLookup = priorLookup;
        this.summarizer = summarizer;
        this.writer = writer;
        this.clock = clock;
        this.batchSize = batchSize;
    }

    public Result run(List<TraceWork> work, Deadline deadline) {
        Result res = new Result();
        res.traces = work.size();
        if (work.isEmpty()) return res;

        Map<String, TraceSummary> prior = lookupPrior(work, res);
        if (res.priorLookupFailed) {
            // Without the stored summaries a trace can neither be skipped as covered nor continued from
            // its earlier summary: a summary of only this tick's turns would replace a fuller one.
            // Better to leave what is stored and count the work as skipped.
            res.skippedPriorLookup = work.size();
            return res;
        }

        List<TraceWork> todo = new ArrayList<>();
        for (TraceWork w : work) {
            TraceSummary p = prior.get(w.traceId);
            // A stored row with no summary only carries a guardrail flag: it covers nothing.
            if (p != null && hasSummary(p) && p.getLatestTs() >= w.latestTs) res.alreadyCovered++;
            else todo.add(w);
        }

        for (int i = 0; i < todo.size(); i += batchSize) {
            if (deadline.expired()) {
                res.skippedBudget += todo.size() - i;
                break;
            }
            summariseBatch(todo.subList(i, Math.min(i + batchSize, todo.size())), prior, res);
        }
        return res;
    }

    private static boolean hasSummary(TraceSummary t) {
        return t.getSummary() != null && !t.getSummary().trim().isEmpty();
    }

    private Map<String, TraceSummary> lookupPrior(List<TraceWork> work, Result res) {
        List<String> ids = new ArrayList<>();
        for (TraceWork w : work) ids.add(w.traceId);
        Map<String, TraceSummary> out = new HashMap<>();
        try {
            for (int i = 0; i < ids.size(); i += TraceSummaryDao.MAX_IDS_PER_QUERY) {
                out.putAll(priorLookup.apply(ids.subList(i, Math.min(i + TraceSummaryDao.MAX_IDS_PER_QUERY, ids.size()))));
            }
        } catch (Exception e) {
            res.priorLookupFailed = true;
            res.firstError = e.getMessage();
            return new HashMap<>();
        }
        return out;
    }

    private void summariseBatch(List<TraceWork> batch, Map<String, TraceSummary> prior, Result res) {
        Map<String, TraceWork> byLabel = new LinkedHashMap<>();
        List<BasicDBObject> inputs = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            TraceWork w = batch.get(i);
            String label = "T" + (i + 1);
            byLabel.put(label, w);
            inputs.add(toInput(label, w, prior.get(w.traceId)));
        }

        Map<String, BasicDBObject> answers;
        try {
            answers = summarizer.summarize(inputs);
        } catch (Exception e) {
            if (res.firstError == null) res.firstError = e.getMessage();
            answers = null;
        }
        if (answers == null) {
            res.llmFailed += batch.size();
            return;
        }

        List<TraceSummary> toWrite = new ArrayList<>();
        for (Map.Entry<String, TraceWork> e : byLabel.entrySet()) {
            BasicDBObject a = answers.get(e.getKey());
            if (a == null) { res.unusableAnswer++; continue; }
            toWrite.add(toSummary(e.getValue(), a, prior.get(e.getValue().traceId)));
        }
        if (toWrite.isEmpty()) return;

        try {
            TraceSummaryDao.WriteOutcome out = writer.apply(toWrite);
            res.written += out.written;
            res.stale += out.stale;
            res.writeFailed += out.failed;
            res.summarised += toWrite.size();
            // Only what is actually stored may be cited later: a stale or failed item has no row
            // (or an older one) in the store.
            for (TraceSummary t : toWrite) {
                if (!out.notWrittenIds.contains(t.getId())) res.summaries.add(t);
            }
        } catch (Exception e) {
            if (res.firstError == null) res.firstError = e.getMessage();
            res.writeFailed += toWrite.size();
        }
    }

    private static BasicDBObject toInput(String label, TraceWork w, TraceSummary prior) {
        List<BasicDBObject> turns = new ArrayList<>();
        for (TraceWork.Turn t : w.turns) {
            turns.add(new BasicDBObject("query", t.query).append("response", t.response));
        }
        BasicDBObject in = new BasicDBObject("label", label).append("turns", turns);
        if (prior != null && prior.getSummary() != null) {
            in.append("priorTitle", prior.getTitle() == null ? "" : prior.getTitle())
              .append("priorSummary", prior.getSummary());
        }
        return in;
    }

    private TraceSummary toSummary(TraceWork w, BasicDBObject answer, TraceSummary prior) {
        TraceSummary s = new TraceSummary();
        s.setId(w.traceId);
        s.setSessionIdentifier(w.sessionIdentifier);
        s.setServiceId(w.serviceId);
        s.setDeviceId(w.deviceId);
        s.setUserName(w.userName);
        s.setAtlasTraffic(w.atlasTraffic);
        s.setTitle(answer.getString("title", ""));
        s.setSummary(answer.getString("summary", ""));
        s.setTopics(w.topics);
        s.setFirstTs(prior != null && prior.getFirstTs() > 0 ? Math.min(prior.getFirstTs(), w.firstTs) : w.firstTs);
        s.setLatestTs(w.latestTs);
        s.setSummaryAt(clock.getAsLong());
        return s;
    }
}
