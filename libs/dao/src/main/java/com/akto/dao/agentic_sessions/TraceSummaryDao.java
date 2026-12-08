package com.akto.dao.agentic_sessions;

import com.akto.dao.AccountsContextDao;
import com.akto.dao.AsyncIndexEnsurer;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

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

    private static final AsyncIndexEnsurer INDEXES =
        new AsyncIndexEnsurer("trace_summaries", () -> instance.createIndicesIfAbsent());

    /**
     * Makes sure this account's indexes exist without waiting for Mongo, for deployments where
     * DaoInit.createIndices() does not run for every account. Cheap after the first call.
     */
    public void ensureIndexesAsync(int accountId) {
        INDEXES.ensure(accountId);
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
     * point in the trace (latestTs strictly greater, or the stored row has no summary yet); firstTs
     * keeps the earliest value seen. Items with no id, or no summary text, are not written.
     */
    public WriteOutcome bulkUpsert(List<TraceSummary> items) {
        // The stale-write guard makes a no-longer-matching upsert collide on _id: that is the
        // intended "already have newer" outcome, not a failure.
        return writeAll(items, TraceSummaryDao::hasSummary, TraceSummaryDao::toUpsert, true);
    }

    /**
     * Records that a guardrail flagged these traces. Independent of the summary: creates a document
     * (identity and timing only, no title or summary) when the trace has none, and otherwise only
     * adds the flag and policies. The flag is never cleared, and the summary write guard is not
     * touched, so this is safe to repeat and to run before or after the summary. Items with no id
     * are skipped.
     */
    public WriteOutcome markGuardrail(List<TraceSummary> flagged) {
        return writeAll(flagged, ts -> true, TraceSummaryDao::toGuardrailUpsert, false);
    }

    /**
     * Builds one write per accepted item (an item with no id never is) and runs them unordered.
     * Nothing is dropped silently: whatever did not land is counted and its id returned.
     *
     * @param duplicateKeyMeansStale true for the summary write, whose guard turns "a newer row exists"
     *                               into a duplicate-key error; for any other write it is a failure
     */
    private WriteOutcome writeAll(List<TraceSummary> items, Predicate<TraceSummary> accept,
                                  Function<TraceSummary, WriteModel<TraceSummary>> toOp,
                                  boolean duplicateKeyMeansStale) {
        List<WriteModel<TraceSummary>> ops = new ArrayList<>();
        List<String> opIds = new ArrayList<>();
        if (items != null) {
            for (TraceSummary ts : items) {
                if (ts == null || ts.getId() == null || ts.getId().isEmpty() || !accept.test(ts)) continue;
                ops.add(toOp.apply(ts));
                opIds.add(ts.getId());
            }
        }
        if (ops.isEmpty()) return new WriteOutcome(0, 0, 0);

        try {
            bulkWrite(ops, new BulkWriteOptions().ordered(false));
            return new WriteOutcome(ops.size(), 0, 0);
        } catch (MongoBulkWriteException e) {
            int stale = 0;
            int failed = 0;
            Set<String> notWritten = new HashSet<>();
            for (BulkWriteError err : e.getWriteErrors()) {
                boolean duplicateKey = ErrorCategory.fromErrorCode(err.getCode()) == ErrorCategory.DUPLICATE_KEY;
                if (duplicateKey && duplicateKeyMeansStale) stale++;
                else failed++;
                notWritten.add(opIds.get(err.getIndex()));
            }
            return new WriteOutcome(ops.size() - stale - failed, stale, failed, notWritten);
        }
    }

    private static boolean hasSummary(TraceSummary ts) {
        return ts.getSummary() != null && !ts.getSummary().trim().isEmpty();
    }

    /** Who and where a trace belongs to: stored on every row, whichever write creates or updates it. */
    private static Map<String, Object> identityOf(TraceSummary ts) {
        String user = ts.getUserName() == null ? "" : ts.getUserName();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(TraceSummary.SESSION_IDENTIFIER, ts.getSessionIdentifier());
        m.put(TraceSummary.SERVICE_ID, ts.getServiceId());
        m.put(TraceSummary.DEVICE_ID, ts.getDeviceId());
        m.put(TraceSummary.USER_NAME, user);
        m.put(TraceSummary.USER_NAME_LOWER, user.toLowerCase());
        m.put(TraceSummary.ATLAS_TRAFFIC, ts.isAtlasTraffic());
        return m;
    }

    private static List<Bson> fieldUpdates(Map<String, Object> fields, BiFunction<String, Object, Bson> op) {
        List<Bson> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : fields.entrySet()) out.add(op.apply(e.getKey(), e.getValue()));
        return out;
    }

    private static Date expiryOf(long latestTs) {
        return new Date(latestTs + RETENTION_MS);
    }

    private static WriteModel<TraceSummary> toUpsert(TraceSummary ts) {
        // A document that only carries a guardrail flag has no summary yet, so any summary may fill it.
        Bson notAheadOfThis = Filters.or(
            Filters.exists(TraceSummary.LATEST_TS, false),
            Filters.exists(TraceSummary.SUMMARY, false),
            Filters.lt(TraceSummary.LATEST_TS, ts.getLatestTs()));
        Bson filter = Filters.and(Filters.eq("_id", ts.getId()), notAheadOfThis);

        List<TraceSummary.Topic> topics = ts.getTopics() == null ? new ArrayList<>()
            : ts.getTopics().subList(0, Math.min(ts.getTopics().size(), TraceSummary.MAX_TOPICS));

        List<Bson> updates = new ArrayList<>(fieldUpdates(identityOf(ts), Updates::set));
        updates.add(Updates.set(TraceSummary.TITLE, cap(ts.getTitle(), TraceSummary.MAX_TITLE_CHARS)));
        updates.add(Updates.set(TraceSummary.SUMMARY, cap(ts.getSummary(), TraceSummary.MAX_SUMMARY_CHARS)));
        updates.add(Updates.set(TraceSummary.TOPICS, topics));
        updates.add(Updates.min(TraceSummary.FIRST_TS, ts.getFirstTs()));
        updates.add(Updates.set(TraceSummary.LATEST_TS, ts.getLatestTs()));
        updates.add(Updates.set(TraceSummary.SUMMARY_AT, ts.getSummaryAt()));
        updates.add(Updates.set(TraceSummary.EXPIRES_AT, expiryOf(ts.getLatestTs())));
        return new UpdateOneModel<>(filter, Updates.combine(updates), new UpdateOptions().upsert(true));
    }

    private static WriteModel<TraceSummary> toGuardrailUpsert(TraceSummary ts) {
        List<Bson> updates = new ArrayList<>();
        updates.add(Updates.set(TraceSummary.GUARDRAIL_VIOLATED, true));
        List<String> policies = distinctPolicies(ts.getGuardrailPolicies());
        if (!policies.isEmpty()) updates.add(Updates.addEachToSet(TraceSummary.GUARDRAIL_POLICIES, policies));
        // Identity and timing only when this write creates the row: an existing row's summary owns them.
        updates.addAll(fieldUpdates(identityOf(ts), Updates::setOnInsert));
        updates.add(Updates.setOnInsert(TraceSummary.FIRST_TS, ts.getFirstTs()));
        updates.add(Updates.setOnInsert(TraceSummary.LATEST_TS, ts.getLatestTs()));
        updates.add(Updates.setOnInsert(TraceSummary.EXPIRES_AT, expiryOf(ts.getLatestTs())));
        return new UpdateOneModel<>(Filters.eq("_id", ts.getId()), Updates.combine(updates), new UpdateOptions().upsert(true));
    }

    private static List<String> distinctPolicies(List<String> policies) {
        List<String> out = new ArrayList<>();
        if (policies == null) return out;
        for (String p : policies) {
            String name = p == null ? "" : p.trim();
            if (!name.isEmpty() && !out.contains(name) && out.size() < TraceSummary.MAX_GUARDRAIL_POLICIES) out.add(name);
        }
        return out;
    }

    /**
     * One page of a user's summarised traces, newest first. The cursor is the (latestTs, id) of the
     * last row of the previous page; id breaks ties between traces with the same latestTs, so a page
     * boundary never skips or repeats a row. startMs inclusive, endMs exclusive.
     *
     * @param userNamesLower the lower-cased traffic usernames that stand for one person
     * @param atlasTraffic null = either, TRUE = Atlas (endpoint) traffic only, FALSE = non-Atlas only
     */
    public List<TraceSummary> findActivity(Collection<String> userNamesLower, String deviceId, Boolean atlasTraffic,
                                           long startMs, long endMs,
                                           Long cursorLatestTs, String cursorId, int limit) {
        if (userNamesLower == null || userNamesLower.isEmpty()) return new ArrayList<>();

        List<Bson> filters = new ArrayList<>();
        filters.add(Filters.in(TraceSummary.USER_NAME_LOWER, userNamesLower));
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
