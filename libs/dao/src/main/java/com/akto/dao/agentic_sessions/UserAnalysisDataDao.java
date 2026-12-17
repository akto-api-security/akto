package com.akto.dao.agentic_sessions;

import com.mongodb.ReadPreference;
import com.akto.dao.AccountsContextDao;
import com.akto.dao.MCollection;
import com.akto.dto.agentic_sessions.UserAnalysisData;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.PushOptions;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class UserAnalysisDataDao extends AccountsContextDao<UserAnalysisData> {

    public static final UserAnalysisDataDao instance = new UserAnalysisDataDao();
    public static final UserAnalysisDataDao dashboardReads = new UserAnalysisDataDao(ReadPreference.secondaryPreferred());

    public UserAnalysisDataDao() {}

    private UserAnalysisDataDao(ReadPreference preference) {
        super(preference);
    }

    public void createIndicesIfAbsent() {
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            new String[]{UserAnalysisData.LAST_UPDATED_AT}, false);

        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            new String[]{UserAnalysisData.USER_NAME}, false);
    }

    /** Max (app, device) keys one findAiSummaries call accepts; the cron's per-tick cap. */
    public static final int MAX_KEYS_PER_LOOKUP = 50;
    public static final int MAX_SUMMARY_DOCS_PER_USER = 10;

    private static final Bson SUMMARY_READ_PROJECTION = Projections.include(
        UserAnalysisData.USER_NAME, UserAnalysisData.AI_SUMMARY, UserAnalysisData.SUMMARY_REFS,
        UserAnalysisData.SUMMARY_UPDATED_AT, UserAnalysisData.LAST_UPDATED_AT,
        UserAnalysisData.TOPIC_HIERARCHY, UserAnalysisData.TOTAL_INPUT_TOKENS, UserAnalysisData.TOTAL_OUTPUT_TOKENS);

    public void upsertAggregates(String serviceId, String deviceId, String userName,
                                  Map<String, Map<String, Integer>> topicHierarchyDeltas,
                                  long inputTokensDelta, long outputTokensDelta,
                                  Map<String, Object> harmfulMerge,
                                  String aiSummary,
                                  long now) {
        upsertAggregates(serviceId, deviceId, userName, topicHierarchyDeltas, inputTokensDelta,
            outputTokensDelta, harmfulMerge, aiSummary, null, now);
    }

    /**
     * newRefs: traces the summary was based on. Merged into summaryRefs by one atomic
     * push-sort-slice, so the document keeps its newest MAX_SUMMARY_REFS refs without a
     * read-modify-write. Null or empty leaves the stored refs untouched.
     */
    public void upsertAggregates(String serviceId, String deviceId, String userName,
                                  Map<String, Map<String, Integer>> topicHierarchyDeltas,
                                  long inputTokensDelta, long outputTokensDelta,
                                  Map<String, Object> harmfulMerge,
                                  String aiSummary,
                                  List<UserAnalysisData.SummaryRef> newRefs,
                                  long now) {
        Bson filter = Filters.and(
            Filters.eq(UserAnalysisData.ID_SERVICE_ID, serviceId),
            Filters.eq(UserAnalysisData.ID_DEVICE_ID, deviceId)
        );

        Bson update = Updates.combine(
            Updates.setOnInsert(UserAnalysisData.ID_SERVICE_ID, serviceId),
            Updates.setOnInsert(UserAnalysisData.ID_DEVICE_ID, deviceId),
            Updates.set(UserAnalysisData.USER_NAME, userName),
            Updates.set(UserAnalysisData.LAST_UPDATED_AT, now),
            Updates.inc(UserAnalysisData.TOTAL_INPUT_TOKENS, inputTokensDelta),
            Updates.inc(UserAnalysisData.TOTAL_OUTPUT_TOKENS, outputTokensDelta)
        );

        // Only overwrite the summary when we have a freshly generated one; null means
        // no AI classification ran this tick (all-cache-hit), so preserve existing value.
        if (aiSummary != null) {
            update = Updates.combine(update,
                Updates.set(UserAnalysisData.AI_SUMMARY, aiSummary),
                Updates.set(UserAnalysisData.SUMMARY_UPDATED_AT, now));
        }

        if (newRefs != null && !newRefs.isEmpty()) {
            PushOptions newestFirst = new PushOptions()
                .sortDocument(new Document(UserAnalysisData.SummaryRef.TIMESTAMP_MS, -1))
                .slice(UserAnalysisData.MAX_SUMMARY_REFS);
            update = Updates.combine(update, Updates.pushEach(UserAnalysisData.SUMMARY_REFS, newRefs, newestFirst));
        }

        if (topicHierarchyDeltas != null) {
            for (Map.Entry<String, Map<String, Integer>> domainEntry : topicHierarchyDeltas.entrySet()) {
                String safeDomain = sanitizeKey(domainEntry.getKey());
                if (safeDomain.isEmpty() || domainEntry.getValue() == null) continue;
                for (Map.Entry<String, Integer> subEntry : domainEntry.getValue().entrySet()) {
                    String safeSubDomain = sanitizeKey(subEntry.getKey());
                    if (safeSubDomain.isEmpty()) continue;
                    update = Updates.combine(update, Updates.inc(
                        UserAnalysisData.TOPIC_HIERARCHY + "." + safeDomain + "." + safeSubDomain,
                        subEntry.getValue()
                    ));
                }
            }
        }
        if (harmfulMerge != null) {
            for (Map.Entry<String, Object> e : harmfulMerge.entrySet()) {
                String safeKey = sanitizeKey(e.getKey());
                if (safeKey.isEmpty()) continue;
                update = Updates.combine(update, Updates.set(UserAnalysisData.HARMFUL_TOPICS + "." + safeKey, e.getValue()));
            }
        }

        // A trace that is re-summarised every tick would otherwise fill all the slots with copies of
        // itself. Drop its older refs first; the pull and the push touch one field, so they cannot share
        // an update. Each step is idempotent: a crash in between loses that trace's old ref until it is
        // cited again, never duplicates it.
        if (newRefs != null && !newRefs.isEmpty()) {
            List<String> ids = new ArrayList<>();
            for (UserAnalysisData.SummaryRef r : newRefs) ids.add(r.getTraceId());
            instance.updateOneNoUpsert(filter, Updates.pull(UserAnalysisData.SUMMARY_REFS,
                new Document(UserAnalysisData.SummaryRef.TRACE_ID, new Document("$in", ids))));
        }

        instance.updateOne(filter, update);
    }

    /**
     * Every distinct traffic username with analysis data. Served from the userName index alone, so it
     * stays cheap; callers use it to work out which stored names stand for one person.
     */
    public List<String> distinctUserNames() {
        return instance.getMCollection().distinct(UserAnalysisData.USER_NAME, String.class).into(new ArrayList<>());
    }

    /**
     * The (app, device) documents of the given traffic usernames (exactly as stored), most recently
     * active first, with only the fields the summary views read.
     */
    public List<UserAnalysisData> findSummariesForUser(Collection<String> usernames, String deviceId, int limit) {
        if (usernames == null || usernames.isEmpty()) return new ArrayList<>();
        Set<String> names = new LinkedHashSet<>(usernames);

        List<Bson> filters = new ArrayList<>();
        filters.add(Filters.in(UserAnalysisData.USER_NAME, names));
        if (deviceId != null && !deviceId.isEmpty()) filters.add(Filters.eq(UserAnalysisData.ID_DEVICE_ID, deviceId));

        int pageSize = Math.max(1, Math.min(limit, MAX_SUMMARY_DOCS_PER_USER));
        return findAll(Filters.and(filters), 0, pageSize,
            Sorts.descending(UserAnalysisData.LAST_UPDATED_AT), SUMMARY_READ_PROJECTION);
    }

    /**
     * Current aiSummary for each (app, device) key, keyed by {@link #keyOf}. Keys with no document
     * or no summary are absent. Matches on the dotted _id paths, not on the embedded _id document,
     * so it does not depend on the field order the document was written with.
     */
    public Map<String, String> findAiSummaries(Collection<UserAnalysisData.UserAnalysisDataKey> keys) {
        Map<String, String> out = new HashMap<>();
        if (keys == null || keys.isEmpty()) return out;
        if (keys.size() > MAX_KEYS_PER_LOOKUP) {
            throw new IllegalArgumentException("findAiSummaries takes at most " + MAX_KEYS_PER_LOOKUP + " keys, got " + keys.size());
        }
        List<Bson> perKey = new ArrayList<>();
        for (UserAnalysisData.UserAnalysisDataKey k : keys) {
            perKey.add(Filters.and(
                Filters.eq(UserAnalysisData.ID_SERVICE_ID, k.getServiceId()),
                Filters.eq(UserAnalysisData.ID_DEVICE_ID, k.getDeviceId())));
        }
        for (UserAnalysisData doc : findAll(Filters.or(perKey), Projections.include(UserAnalysisData.AI_SUMMARY))) {
            if (doc.getId() == null || doc.getAiSummary() == null || doc.getAiSummary().isEmpty()) continue;
            out.put(keyOf(doc.getId().getServiceId(), doc.getId().getDeviceId()), doc.getAiSummary());
        }
        return out;
    }

    public static String keyOf(String serviceId, String deviceId) {
        return serviceId + '\0' + deviceId;
    }

    // Argus (AGENTIC) observability no longer reads this DAO at all — UserAnalysisDataDao's own
    // Mongo collection is a lifetime counter maintained by UserAnalysisCron (see its own javadoc),
    // not scoped to the dashboard's date range, which is exactly the "must bucket over the page's
    // own range" trap this file's sibling posture code warns about elsewhere. The AGENTIC read
    // goes straight to SearchClientFactory.instance().fetchAgenticServiceObservability(...)
    // instead (see SearchClient's own javadoc) — a real, date-ranged ES/ADX aggregation, the same
    // pattern fetchUserAnalysisTokenTotals already established for ENDPOINT.

    private static String sanitizeKey(String raw) {
        if (raw == null) return "";
        return raw.replace('.', '_').replace('$', '_').trim();
    }

    @Override
    public String getCollName() {
        return "user_analysis_data";
    }

    @Override
    public Class<UserAnalysisData> getClassT() {
        return UserAnalysisData.class;
    }
}
