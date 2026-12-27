package com.akto.dao.testing;

import com.akto.dao.AccountsContextDao;
import com.akto.dao.MCollection;
import com.akto.dto.testing.SmartTestingMemory;
import com.mongodb.BasicDBObject;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.WriteModel;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Facts the smart-testing service remembers per API host (collection smart_testing_memory). The read, upsert and
 * delete logic lives here so cyborg (written by the service) and the dashboard (read and forgotten by people) behave
 * the same.
 */
public class SmartTestingMemoryDao extends AccountsContextDao<SmartTestingMemory> {

    public static final SmartTestingMemoryDao instance = new SmartTestingMemoryDao();

    public static final int MAX_UPDATES_PER_CALL = 200;
    public static final int DEFAULT_FETCH_LIMIT = 2000;
    public static final int MAX_FETCH_LIMIT = 5000;

    public static final String OUTCOME = "outcome";

    @Override
    public String getCollName() {
        return "smart_testing_memory";
    }

    @Override
    public Class<SmartTestingMemory> getClassT() {
        return SmartTestingMemory.class;
    }

    public void createIndicesIfAbsent() {
        MCollection.createUniqueIndex(getDBName(), getCollName(),
                new String[]{SmartTestingMemory.HOST, SmartTestingMemory.KIND, SmartTestingMemory.KEY}, true);
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
                Indexes.compoundIndex(Indexes.ascending(SmartTestingMemory.HOST), Indexes.descending(SmartTestingMemory.UPDATED_TS)),
                new IndexOptions().name("host_1_updatedTs_-1"));
    }

    private MongoCollection<Document> raw() {
        return getMCollection().withDocumentClass(Document.class);
    }

    public static String normalizeHost(String host) {
        return host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
    }

    public static SmartTestingMemory.Kind parseKind(Object kind) {
        if (!(kind instanceof String)) return null;
        try {
            return SmartTestingMemory.Kind.valueOf((String) kind);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static SmartTestingMemory.State parseState(Object state) {
        if (!(state instanceof String)) return null;
        try {
            return SmartTestingMemory.State.valueOf((String) state);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String cutTo(String value, int max) {
        if (value == null || value.length() <= max) return value;
        return value.substring(0, max);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /** Size of a map serialised as JSON, or -1 when it cannot be serialised. */
    static int serialisedBytes(Map<?, ?> map) {
        try {
            return new BasicDBObject(new HashMap<String, Object>(castMap(map))).toJson().getBytes(StandardCharsets.UTF_8).length;
        } catch (Exception e) {
            return -1;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    // ---------------------------------------------------------------- read

    /**
     * ACTIVE facts of a host, newest first, as the contract's JSON (no _id, "id" as hex). kinds null/empty = all kinds.
     */
    public List<BasicDBObject> fetch(String host, Collection<String> kinds, int updatedAfter, boolean includeExpired, int limit, int now) {
        List<Bson> filters = new ArrayList<>();
        filters.add(Filters.eq(SmartTestingMemory.HOST, normalizeHost(host)));
        filters.add(Filters.eq(SmartTestingMemory.STATE, SmartTestingMemory.State.ACTIVE.name()));
        if (kinds != null && !kinds.isEmpty()) {
            filters.add(Filters.in(SmartTestingMemory.KIND, new ArrayList<>(kinds)));
        }
        if (updatedAfter > 0) {
            filters.add(Filters.gt(SmartTestingMemory.UPDATED_TS, updatedAfter));
        }
        if (!includeExpired) {
            filters.add(Filters.or(
                    Filters.exists(SmartTestingMemory.EXPIRES_TS, false),
                    Filters.lte(SmartTestingMemory.EXPIRES_TS, 0),
                    Filters.gt(SmartTestingMemory.EXPIRES_TS, now)));
        }
        int cap = limit <= 0 ? DEFAULT_FETCH_LIMIT : Math.min(limit, MAX_FETCH_LIMIT);
        List<BasicDBObject> out = new ArrayList<>();
        try (MongoCursor<Document> cursor = raw().find(Filters.and(filters))
                .sort(Sorts.descending(SmartTestingMemory.UPDATED_TS)).limit(cap).iterator()) {
            while (cursor.hasNext()) {
                out.add(toJson(cursor.next()));
            }
        }
        return out;
    }

    static BasicDBObject toJson(Document doc) {
        BasicDBObject obj = new BasicDBObject();
        Object id = doc.get(SmartTestingMemory.ID);
        obj.put("id", id instanceof ObjectId ? ((ObjectId) id).toHexString() : (id == null ? null : id.toString()));
        for (Map.Entry<String, Object> entry : doc.entrySet()) {
            if (SmartTestingMemory.ID.equals(entry.getKey())) continue;
            obj.put(entry.getKey(), entry.getValue());
        }
        return obj;
    }

    /** One row per host with ACTIVE facts: {host, facts, byKind: {KIND: n}, updatedTs}, most recently updated first. */
    public List<BasicDBObject> fetchHosts() {
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(Filters.eq(SmartTestingMemory.STATE, SmartTestingMemory.State.ACTIVE.name())));
        pipeline.add(Aggregates.group(
                new Document(SmartTestingMemory.HOST, "$" + SmartTestingMemory.HOST).append(SmartTestingMemory.KIND, "$" + SmartTestingMemory.KIND),
                Accumulators.sum("count", 1),
                Accumulators.max(SmartTestingMemory.UPDATED_TS, "$" + SmartTestingMemory.UPDATED_TS)));
        List<BasicDBObject> out = new ArrayList<>();
        Map<String, BasicDBObject> byHost = new HashMap<>();
        try (MongoCursor<Document> cursor = raw().aggregate(pipeline).iterator()) {
            while (cursor.hasNext()) {
                Document row = cursor.next();
                Document groupId = (Document) row.get(SmartTestingMemory.ID);
                String host = groupId.getString(SmartTestingMemory.HOST);
                String kind = String.valueOf(groupId.get(SmartTestingMemory.KIND));
                int count = ((Number) row.get("count")).intValue();
                Object updated = row.get(SmartTestingMemory.UPDATED_TS);
                int updatedTs = updated instanceof Number ? ((Number) updated).intValue() : 0;
                BasicDBObject hostRow = byHost.get(host);
                if (hostRow == null) {
                    hostRow = new BasicDBObject(SmartTestingMemory.HOST, host).append("facts", 0)
                            .append("byKind", new BasicDBObject()).append(SmartTestingMemory.UPDATED_TS, 0);
                    byHost.put(host, hostRow);
                    out.add(hostRow);
                }
                hostRow.put("facts", hostRow.getInt("facts") + count);
                ((BasicDBObject) hostRow.get("byKind")).put(kind, count);
                hostRow.put(SmartTestingMemory.UPDATED_TS, Math.max(hostRow.getInt(SmartTestingMemory.UPDATED_TS), updatedTs));
            }
        }
        out.sort((a, b) -> Integer.compare(b.getInt(SmartTestingMemory.UPDATED_TS), a.getInt(SmartTestingMemory.UPDATED_TS)));
        return out;
    }

    // ---------------------------------------------------------------- write

    public static class UpsertResult {
        private int upserted;
        private final List<BasicDBObject> rejected = new ArrayList<>();

        public int getUpserted() { return upserted; }
        public List<BasicDBObject> getRejected() { return rejected; }

        void reject(int index, String reason) {
            rejected.add(new BasicDBObject("index", index).append("reason", reason));
        }
    }

    /**
     * Builds the upsert for one update, or returns the reason it is rejected. Pure, so it is unit-testable.
     */
    static Object buildUpsert(Object item, int now) {
        if (!(item instanceof Map)) return "update must be an object";
        Map<?, ?> update = (Map<?, ?>) item;

        Object hostValue = update.get(SmartTestingMemory.HOST);
        String host = hostValue instanceof String ? normalizeHost((String) hostValue) : "";
        if (host.isEmpty()) return "host is required";
        Object keyValue = update.get(SmartTestingMemory.KEY);
        String key = keyValue instanceof String ? (String) keyValue : null;
        if (isBlank(key)) return "key is required";
        key = cutTo(key, SmartTestingMemory.MAX_KEY);
        SmartTestingMemory.Kind kind = parseKind(update.get(SmartTestingMemory.KIND));
        if (kind == null) return "unknown kind: " + update.get(SmartTestingMemory.KIND);

        List<Bson> sets = new ArrayList<>();
        Set<String> setFields = new HashSet<>();

        if (update.containsKey(SmartTestingMemory.STATE)) {
            SmartTestingMemory.State state = parseState(update.get(SmartTestingMemory.STATE));
            if (state == null) return "unknown state: " + update.get(SmartTestingMemory.STATE);
            sets.add(Updates.set(SmartTestingMemory.STATE, state.name()));
            setFields.add(SmartTestingMemory.STATE);
        }

        SmartTestingMemory.Outcome outcome = null;
        Object outcomeValue = update.get(OUTCOME);
        if (outcomeValue != null) {
            try {
                outcome = SmartTestingMemory.Outcome.valueOf(String.valueOf(outcomeValue));
            } catch (IllegalArgumentException e) {
                return "unknown outcome: " + outcomeValue;
            }
        }

        for (String field : new String[]{SmartTestingMemory.DATA, SmartTestingMemory.EVIDENCE}) {
            if (!update.containsKey(field)) continue;
            Object value = update.get(field);
            if (value == null) {
                sets.add(Updates.set(field, null));
                setFields.add(field);
                continue;
            }
            if (!(value instanceof Map)) return field + " must be an object";
            int max = SmartTestingMemory.DATA.equals(field) ? SmartTestingMemory.MAX_DATA_BYTES : SmartTestingMemory.MAX_EVIDENCE_BYTES;
            int bytes = serialisedBytes((Map<?, ?>) value);
            if (bytes < 0) return field + " cannot be stored";
            if (bytes > max) return field + " is too large: " + bytes + " bytes > " + max;
            sets.add(Updates.set(field, new BasicDBObject(castMap((Map<?, ?>) value))));
            setFields.add(field);
        }

        if (update.containsKey(SmartTestingMemory.SUBJECT)) {
            Object value = update.get(SmartTestingMemory.SUBJECT);
            sets.add(Updates.set(SmartTestingMemory.SUBJECT, value == null ? "" : cutTo(String.valueOf(value), SmartTestingMemory.MAX_SUBJECT)));
            setFields.add(SmartTestingMemory.SUBJECT);
        }
        if (update.containsKey(SmartTestingMemory.SUMMARY)) {
            Object value = update.get(SmartTestingMemory.SUMMARY);
            sets.add(Updates.set(SmartTestingMemory.SUMMARY, value == null ? "" : cutTo(String.valueOf(value), SmartTestingMemory.MAX_SUMMARY)));
            setFields.add(SmartTestingMemory.SUMMARY);
        }
        if (update.get(SmartTestingMemory.CONFIDENCE) != null) {
            Object value = update.get(SmartTestingMemory.CONFIDENCE);
            if (!(value instanceof Number)) return "confidence must be a number";
            double confidence = Math.max(0d, Math.min(1d, ((Number) value).doubleValue()));
            if (Double.isNaN(confidence)) return "confidence must be a number";
            sets.add(Updates.set(SmartTestingMemory.CONFIDENCE, confidence));
            setFields.add(SmartTestingMemory.CONFIDENCE);
        }
        for (String field : new String[]{SmartTestingMemory.EXPIRES_TS, SmartTestingMemory.LAST_CONFIRMED_TS}) {
            Object value = update.get(field);
            if (value == null) continue;
            if (!(value instanceof Number)) return field + " must be a number";
            if (SmartTestingMemory.LAST_CONFIRMED_TS.equals(field) && outcome == SmartTestingMemory.Outcome.WORKED) continue; // set to now below
            sets.add(Updates.set(field, Math.max(0, ((Number) value).intValue())));
            setFields.add(field);
        }

        sets.add(Updates.set(SmartTestingMemory.UPDATED_TS, now));
        List<Bson> parts = new ArrayList<>(sets);
        Set<String> incremented = new HashSet<>();
        if (outcome != null) {
            parts.add(Updates.inc(SmartTestingMemory.USES, 1));
            incremented.add(SmartTestingMemory.USES);
            if (outcome == SmartTestingMemory.Outcome.WORKED) {
                parts.add(Updates.inc(SmartTestingMemory.SUCCESSES, 1));
                incremented.add(SmartTestingMemory.SUCCESSES);
                parts.add(Updates.set(SmartTestingMemory.LAST_CONFIRMED_TS, now));
                setFields.add(SmartTestingMemory.LAST_CONFIRMED_TS);
            } else {
                parts.add(Updates.inc(SmartTestingMemory.FAILURES, 1));
                incremented.add(SmartTestingMemory.FAILURES);
            }
        }

        // a new fact starts with the full shape; a field written or incremented by this update is left to that write
        parts.add(Updates.setOnInsert(SmartTestingMemory.CREATED_TS, now));
        for (String counter : new String[]{SmartTestingMemory.USES, SmartTestingMemory.SUCCESSES, SmartTestingMemory.FAILURES}) {
            if (!incremented.contains(counter)) parts.add(Updates.setOnInsert(counter, 0));
        }
        Object[][] defaults = {
                {SmartTestingMemory.SUBJECT, ""}, {SmartTestingMemory.SUMMARY, ""},
                {SmartTestingMemory.DATA, new BasicDBObject()}, {SmartTestingMemory.EVIDENCE, new BasicDBObject()},
                {SmartTestingMemory.CONFIDENCE, 0d}, {SmartTestingMemory.EXPIRES_TS, 0},
                {SmartTestingMemory.LAST_CONFIRMED_TS, 0}, {SmartTestingMemory.STATE, SmartTestingMemory.State.ACTIVE.name()}};
        for (Object[] def : defaults) {
            if (!setFields.contains((String) def[0])) parts.add(Updates.setOnInsert((String) def[0], def[1]));
        }

        Bson filter = Filters.and(
                Filters.eq(SmartTestingMemory.HOST, host),
                Filters.eq(SmartTestingMemory.KIND, kind.name()),
                Filters.eq(SmartTestingMemory.KEY, key));
        return new UpdateOneModel<Document>(filter, Updates.combine(parts), new UpdateOptions().upsert(true));
    }

    /**
     * One unordered bulk write of upserts on (host, kind, key). An invalid update is rejected on its own; the others
     * are still written. The caller checks the per-call limit.
     */
    @SuppressWarnings("unchecked")
    public UpsertResult upsert(List<?> updates, int now) {
        UpsertResult result = new UpsertResult();
        if (updates == null || updates.isEmpty()) return result;
        List<WriteModel<Document>> models = new ArrayList<>();
        List<Integer> modelIndex = new ArrayList<>();
        for (int i = 0; i < updates.size(); i++) {
            Object built = buildUpsert(updates.get(i), now);
            if (built instanceof String) {
                result.reject(i, (String) built);
            } else {
                models.add((WriteModel<Document>) built);
                modelIndex.add(i);
            }
        }
        if (models.isEmpty()) return result;
        try {
            raw().bulkWrite(models, new BulkWriteOptions().ordered(false));
            result.upserted = models.size();
        } catch (MongoBulkWriteException e) {
            int failed = 0;
            for (BulkWriteError error : e.getWriteErrors()) {
                int position = error.getIndex();
                // two writers inserting the same new fact at once: the loser's upsert succeeds when retried
                if (error.getCode() == 11000) {
                    try {
                        UpdateOneModel<Document> model = (UpdateOneModel<Document>) models.get(position);
                        raw().updateOne(model.getFilter(), model.getUpdate(), model.getOptions());
                        continue;
                    } catch (Exception retryError) {
                        // reported below
                    }
                }
                failed++;
                result.reject(modelIndex.get(position), "not stored: " + cutTo(error.getMessage(), 200));
            }
            result.upserted = models.size() - failed;
        }
        return result;
    }

    /** Deletes a host's facts, of one kind, or one fact (key needs kind). Returns how many were deleted. */
    public long delete(String host, SmartTestingMemory.Kind kind, String key) {
        List<Bson> filters = new ArrayList<>();
        filters.add(Filters.eq(SmartTestingMemory.HOST, normalizeHost(host)));
        if (kind != null) filters.add(Filters.eq(SmartTestingMemory.KIND, kind.name()));
        if (key != null) filters.add(Filters.eq(SmartTestingMemory.KEY, cutTo(key, SmartTestingMemory.MAX_KEY))); // stored keys are cut the same way
        return getMCollection().deleteMany(Filters.and(filters)).getDeletedCount();
    }

    /** Checks a delete request; returns the reason it is refused or null. */
    public static String deleteRequestError(String host, String kind, String key) {
        if (normalizeHost(host).isEmpty()) return "host is required";
        if (!isBlank(kind) && parseKind(kind) == null) return "unknown kind: " + kind;
        if (!isBlank(key) && isBlank(kind)) return "key requires kind";
        return null;
    }
}
