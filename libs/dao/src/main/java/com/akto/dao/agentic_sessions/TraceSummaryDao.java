package com.akto.dao.agentic_sessions;

import com.akto.dao.AccountsContextDao;
import com.akto.dao.MCollection;
import com.akto.dto.agentic_sessions.TraceSummary;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.WriteModel;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * LLM-generated trace titles and summaries, one document per traceId (see {@link TraceSummary}).
 *
 * Writes are idempotent and safe against overlapping runs: a document is only ever replaced by a
 * summary of a strictly later point in the trace, so re-running the same work, or an older run
 * landing after a newer one, changes nothing. TTL uses a Date field; the index creation must be
 * called from DaoInit.
 */
public class TraceSummaryDao extends AccountsContextDao<TraceSummary> {

    public static final TraceSummaryDao instance = new TraceSummaryDao();

    /** Matches the id lists callers build from a page of at most 500 trace rows. */
    public static final int MAX_IDS_PER_QUERY = 500;
    /** API page of 50 plus one lookahead row, so callers can tell whether another page exists. */
    public static final int MAX_ACTIVITY_PAGE = 51;

    static final String TTL_INDEX_NAME = "expiresAt_ttl";
    static final String USER_INDEX_NAME = "userNameLower_latestTs_id";

    private static final long RETENTION_MS = TimeUnit.DAYS.toMillis(TraceSummary.RETENTION_DAYS);

    private static final Bson LOOKUP_PROJECTION = Projections.include(
        TraceSummary.SESSION_IDENTIFIER, TraceSummary.TITLE, TraceSummary.SUMMARY, TraceSummary.TOPICS,
        TraceSummary.FIRST_TS, TraceSummary.LATEST_TS, TraceSummary.SUMMARY_AT);

    private static final Bson ACTIVITY_PROJECTION = Projections.exclude(
        TraceSummary.EXPIRES_AT, TraceSummary.USER_NAME_LOWER);

    private TraceSummaryDao() {}

    /** Outcome of a bulk write: nothing is silently dropped. */
    public static final class WriteOutcome {
        public final int written;
        /** Skipped because the stored summary already covers the same or a later point in the trace. */
        public final int stale;
        public final int failed;
        /** Ids of the items that were not stored (stale or failed), so callers never cite what is not there. */
        public final Set<String> notWrittenIds;

        public WriteOutcome(int written, int stale, int failed) {
            this(written, stale, failed, new HashSet<>());
        }

        public WriteOutcome(int written, int stale, int failed, Set<String> notWrittenIds) {
            this.written = written;
            this.stale = stale;
            this.failed = failed;
            this.notWrittenIds = notWrittenIds;
        }
    }

    public void createIndicesIfAbsent() {
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            Indexes.ascending(TraceSummary.EXPIRES_AT),
            new IndexOptions().name(TTL_INDEX_NAME).expireAfter(0L, TimeUnit.SECONDS));

        // Serves the per-user Recent activity timeline: equality on user, then newest first.
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            Indexes.compoundIndex(
                Indexes.ascending(TraceSummary.USER_NAME_LOWER),
                Indexes.descending(TraceSummary.LATEST_TS),
                Indexes.descending("_id")),
            new IndexOptions().name(USER_INDEX_NAME));
    }

    /**
     * Summaries for the given traceIds, keyed by traceId. Callers chunk to MAX_IDS_PER_QUERY: an
     * oversized list is rejected rather than quietly truncated, which would look like "no summary".
     */
    public Map<String, TraceSummary> findByIds(Collection<String> traceIds) {
        Map<String, TraceSummary> out = new HashMap<>();
        if (traceIds == null || traceIds.isEmpty()) return out;
        if (traceIds.size() > MAX_IDS_PER_QUERY) {
            throw new IllegalArgumentException("findByIds takes at most " + MAX_IDS_PER_QUERY + " ids, got " + traceIds.size());
        }
        for (TraceSummary ts : findAll(Filters.in("_id", traceIds), LOOKUP_PROJECTION)) {
            out.put(ts.getId(), ts);
        }
        return out;
    }

    /**
     * Upserts summaries by traceId. A document is replaced only when the new summary covers a later
     * point in the trace (latestTs strictly greater); firstTs keeps the earliest value seen. Items
     * with no id, or no summary text, are not written.
     */
    public WriteOutcome bulkUpsert(List<TraceSummary> items) {
        List<WriteModel<TraceSummary>> ops = new ArrayList<>();
        List<String> opIds = new ArrayList<>();
        if (items != null) {
            for (TraceSummary ts : items) {
                if (ts == null || ts.getId() == null || ts.getId().isEmpty()) continue;
                if (ts.getSummary() == null || ts.getSummary().trim().isEmpty()) continue;
                ops.add(toUpsert(ts));
                opIds.add(ts.getId());
            }
        }
        if (ops.isEmpty()) return new WriteOutcome(0, 0, 0);

        try {
            bulkWrite(ops, new BulkWriteOptions().ordered(false));
            return new WriteOutcome(ops.size(), 0, 0);
        } catch (MongoBulkWriteException e) {
            // The stale-write guard makes a no-longer-matching upsert collide on _id: that is the
            // intended "already have newer" outcome, not a failure.
            int stale = 0;
            int failed = 0;
            Set<String> notWritten = new HashSet<>();
            for (BulkWriteError err : e.getWriteErrors()) {
                if (ErrorCategory.fromErrorCode(err.getCode()) == ErrorCategory.DUPLICATE_KEY) stale++;
                else failed++;
                notWritten.add(opIds.get(err.getIndex()));
            }
            return new WriteOutcome(ops.size() - stale - failed, stale, failed, notWritten);
        }
    }

    private static WriteModel<TraceSummary> toUpsert(TraceSummary ts) {
        Bson notAheadOfThis = Filters.or(
            Filters.exists(TraceSummary.LATEST_TS, false),
            Filters.lt(TraceSummary.LATEST_TS, ts.getLatestTs()));
        Bson filter = Filters.and(Filters.eq("_id", ts.getId()), notAheadOfThis);

        String user = ts.getUserName() == null ? "" : ts.getUserName();
        List<TraceSummary.Topic> topics = ts.getTopics() == null ? new ArrayList<>()
            : ts.getTopics().subList(0, Math.min(ts.getTopics().size(), TraceSummary.MAX_TOPICS));

        Bson update = Updates.combine(
            Updates.set(TraceSummary.SESSION_IDENTIFIER, ts.getSessionIdentifier()),
            Updates.set(TraceSummary.SERVICE_ID, ts.getServiceId()),
            Updates.set(TraceSummary.DEVICE_ID, ts.getDeviceId()),
            Updates.set(TraceSummary.USER_NAME, user),
            Updates.set(TraceSummary.USER_NAME_LOWER, user.toLowerCase()),
            Updates.set(TraceSummary.ATLAS_TRAFFIC, ts.isAtlasTraffic()),
            Updates.set(TraceSummary.TITLE, cap(ts.getTitle(), TraceSummary.MAX_TITLE_CHARS)),
            Updates.set(TraceSummary.SUMMARY, cap(ts.getSummary(), TraceSummary.MAX_SUMMARY_CHARS)),
            Updates.set(TraceSummary.TOPICS, topics),
            Updates.min(TraceSummary.FIRST_TS, ts.getFirstTs()),
            Updates.set(TraceSummary.LATEST_TS, ts.getLatestTs()),
            Updates.set(TraceSummary.SUMMARY_AT, ts.getSummaryAt()),
            Updates.set(TraceSummary.EXPIRES_AT, new Date(ts.getLatestTs() + RETENTION_MS)));
        return new UpdateOneModel<>(filter, update, new UpdateOptions().upsert(true));
    }

    /**
     * One page of a user's summarised traces, newest first. The cursor is the (latestTs, id) of the
     * last row of the previous page; id breaks ties between traces with the same latestTs, so a page
     * boundary never skips or repeats a row. startMs inclusive, endMs exclusive.
     *
     * @param atlasTraffic null = either, TRUE = Atlas (endpoint) traffic only, FALSE = non-Atlas only
     */
    public List<TraceSummary> findActivity(String userNameLower, String deviceId, Boolean atlasTraffic,
                                           long startMs, long endMs,
                                           Long cursorLatestTs, String cursorId, int limit) {
        if (userNameLower == null || userNameLower.isEmpty()) return new ArrayList<>();

        List<Bson> filters = new ArrayList<>();
        filters.add(Filters.eq(TraceSummary.USER_NAME_LOWER, userNameLower));
        filters.add(Filters.gte(TraceSummary.LATEST_TS, startMs));
        filters.add(Filters.lt(TraceSummary.LATEST_TS, endMs));
        if (deviceId != null && !deviceId.isEmpty()) filters.add(Filters.eq(TraceSummary.DEVICE_ID, deviceId));
        if (atlasTraffic != null) filters.add(Filters.eq(TraceSummary.ATLAS_TRAFFIC, atlasTraffic));
        if (cursorLatestTs != null && cursorId != null) {
            filters.add(Filters.or(
                Filters.lt(TraceSummary.LATEST_TS, cursorLatestTs),
                Filters.and(Filters.eq(TraceSummary.LATEST_TS, cursorLatestTs), Filters.lt("_id", cursorId))));
        }

        int pageSize = Math.max(1, Math.min(limit, MAX_ACTIVITY_PAGE));
        return findAll(Filters.and(filters), 0, pageSize,
            Sorts.orderBy(Sorts.descending(TraceSummary.LATEST_TS), Sorts.descending("_id")),
            ACTIVITY_PROJECTION);
    }

    private static String cap(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    @Override
    public String getCollName() {
        return "trace_summaries";
    }

    @Override
    public Class<TraceSummary> getClassT() {
        return TraceSummary.class;
    }
}
