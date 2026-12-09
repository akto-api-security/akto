package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.TraceSummaryDao;
import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Attaches stored trace titles and summaries to trace rows already fetched for the Traces table, with
 * one indexed lookup. Never fails the request: if the lookup fails the rows are marked "unavailable"
 * so the UI can say so, rather than showing "no summary".
 */
public final class TraceSummaryService {

    public static final String ROW_TRACE_ID = "traceId";
    public static final String STATUS = "traceSummaryStatus";
    public static final String TITLE = "traceTitle";
    public static final String SUMMARY = "traceSummary";
    public static final String SUMMARY_AT = "traceSummaryAt";

    /** A summary is attached. */
    public static final String READY = "ready";
    /** The lookup worked and this trace has no summary (yet, or ever). */
    public static final String NONE = "none";
    /** A summary exists but the caller may not see prompt-derived text. */
    public static final String RESTRICTED = "restricted";
    /** The lookup failed. */
    public static final String UNAVAILABLE = "unavailable";

    private static final LoggerMaker logger = new LoggerMaker(TraceSummaryService.class, LogDb.DASHBOARD);

    public static final TraceSummaryService instance = new TraceSummaryService(TraceSummaryDao.instance::findByIds);

    private final Function<Collection<String>, Map<String, TraceSummary>> finder;

    TraceSummaryService(Function<Collection<String>, Map<String, TraceSummary>> finder) {
        this.finder = finder;
    }

    /** @param includeContent false for callers who may not see prompt-derived text (non-admins) */
    public void attach(List<Map<String, Object>> rows, boolean includeContent) {
        if (rows == null || rows.isEmpty()) return;
        try {
            Set<String> ids = new LinkedHashSet<>();
            for (Map<String, Object> row : rows) {
                String id = traceId(row);
                if (id != null) ids.add(id);
            }
            if (ids.isEmpty()) return;

            Map<String, TraceSummary> found = new HashMap<>();
            List<String> all = new ArrayList<>(ids);
            try {
                for (int i = 0; i < all.size(); i += TraceSummaryDao.MAX_IDS_PER_QUERY) {
                    found.putAll(finder.apply(all.subList(i, Math.min(i + TraceSummaryDao.MAX_IDS_PER_QUERY, all.size()))));
                }
            } catch (Exception e) {
                logger.error("TraceSummaryService: lookup failed for " + ids.size() + " traces: " + e.getMessage());
                for (Map<String, Object> row : rows) {
                    if (traceId(row) != null) row.put(STATUS, UNAVAILABLE);
                }
                return;
            }

            for (Map<String, Object> row : rows) {
                String id = traceId(row);
                if (id == null) continue;
                TraceSummary s = found.get(id);
                // A row with no summary only carries a guardrail flag: there is nothing to show yet.
                if (s == null || s.getSummary() == null || s.getSummary().trim().isEmpty()) { row.put(STATUS, NONE); continue; }
                if (!includeContent) { row.put(STATUS, RESTRICTED); continue; }
                row.put(STATUS, READY);
                row.put(TITLE, s.getTitle());
                row.put(SUMMARY, s.getSummary());
                row.put(SUMMARY_AT, s.getSummaryAt());
            }
        } catch (Exception e) {
            // Whatever went wrong, the rows must say so rather than look like "no trace".
            logger.error("TraceSummaryService: attach failed: " + e.getMessage());
            for (Map<String, Object> row : rows) markUnavailable(row);
        }
    }

    private static void markUnavailable(Map<String, Object> row) {
        try {
            if (row != null && traceId(row) != null) row.put(STATUS, UNAVAILABLE);
        } catch (Exception ignored) {
            // an immutable or malformed row cannot be marked; the request still succeeds
        }
    }

    private static String traceId(Map<String, Object> row) {
        Object v = row.get(ROW_TRACE_ID);
        if (v == null) return null;
        String s = v.toString();
        return s.isEmpty() ? null : s;
    }
}
