package com.akto.dao.audit_logs;

import com.akto.dao.AccountsContextDao;
import com.akto.dao.MCollection;
import com.akto.dao.context.Context;
import com.akto.dto.audit_logs.ApiAuditLogs;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import com.mongodb.client.result.InsertOneResult;
import org.bson.BsonDocument;
import org.bson.BsonDocumentWriter;
import org.bson.BsonObjectId;
import org.bson.BsonString;
import org.bson.Document;
import org.bson.codecs.EncoderContext;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ApiAuditLogsDao extends AccountsContextDao<ApiAuditLogs> {

    public static final ApiAuditLogsDao instance = new ApiAuditLogsDao();

    private ApiAuditLogsDao() {}

    private static final Logger logger = LoggerFactory.getLogger(ApiAuditLogsDao.class);
    private static final String PENDING_GENERATION = "sentinelAuditPendingGeneration";
    private static final int RECOVERY_BATCH_SIZE = 200;
    private static final Set<String> indexedAccounts = ConcurrentHashMap.newKeySet();

    /** Persist the audit row before handing it off to the Sentinel outbox. */
    @Override
    public InsertOneResult insertOne(ApiAuditLogs event) {
        String accountId = getDBName();
        String generation;
        try {
            generation = SentinelOutboxDao.auditGeneration(accountId);
        } catch (RuntimeException e) {
            logger.error("Could not look up Sentinel audit settings for account " + accountId, e);
            return super.insertOne(event);
        }
        if (generation == null) {
            return super.insertOne(event);
        }

        MongoCollection<ApiAuditLogs> source = getMCollection();
        ObjectId id = new ObjectId();
        BsonDocument document = new BsonDocument();
        source.getCodecRegistry().get(ApiAuditLogs.class)
            .encode(new BsonDocumentWriter(document), event, EncoderContext.builder().build());
        document.put("_id", new BsonObjectId(id));
        document.put(PENDING_GENERATION, new BsonString(generation));
        InsertOneResult result = source.withDocumentClass(BsonDocument.class).insertOne(document);

        try {
            Document row = toRow(id, event.getTimestamp(), event.getActionDescription(), event.getApiEndpoint(),
                event.getUserEmail(), event.getUserIpAddress());
            if (enqueueAuditLogs(accountId, generation, Collections.singletonList(row))) {
                clearMarker(source, generation, Collections.singletonList(id));
            }
        } catch (RuntimeException e) {
            logger.error("Sentinel audit event will be retried for account " + accountId, e);
        }
        return result;
    }

    public void recoverPendingSentinel(String accountId, String generation) {
        if (generation == null) return;
        MongoCollection<Document> source = MCollection.getMCollection(accountId, getCollName(), Document.class)
            .withReadPreference(ReadPreference.primary());
        if (indexedAccounts.add(accountId)) {
            try {
                source.createIndex(Indexes.ascending(PENDING_GENERATION, "_id"),
                    new IndexOptions().partialFilterExpression(Filters.exists(PENDING_GENERATION)));
            } catch (RuntimeException e) {
                indexedAccounts.remove(accountId);
                throw e;
            }
        }

        List<Document> events = source.find(Filters.eq(PENDING_GENERATION, generation))
            .sort(Sorts.ascending("_id"))
            .limit(RECOVERY_BATCH_SIZE).into(new ArrayList<>());
        if (events.isEmpty()) return;

        List<ObjectId> ids = new ArrayList<>();
        List<Document> rows = new ArrayList<>();
        for (Document event : events) {
            ObjectId id = event.getObjectId("_id");
            ids.add(id);
            rows.add(toRow(id, event.get(ApiAuditLogs.TIMESTAMP, Number.class).longValue(),
                event.getString(ApiAuditLogs.ACTION_DESCRIPTION), event.getString(ApiAuditLogs.API_ENDPOINT),
                event.getString(ApiAuditLogs.USER_EMAIL), event.getString(ApiAuditLogs.USER_IP_ADDRESS)));
        }
        if (enqueueAuditLogs(accountId, generation, rows)) clearMarker(source, generation, ids);
    }

    private static boolean enqueueAuditLogs(String accountId, String generation, List<Document> rows) {
        if (!generation.equals(SentinelOutboxDao.auditGeneration(accountId))) return false;
        for (Document row : rows) {
            SentinelOutboxDao.enqueue(accountId, SentinelOutboxDao.AUDIT_DESTINATION, row.getString("EventId"), row, generation);
        }
        return true;
    }

    private static void clearMarker(MongoCollection<?> source, String generation, List<ObjectId> ids) {
        source.updateMany(Filters.and(Filters.in("_id", ids), Filters.eq(PENDING_GENERATION, generation)),
            Updates.unset(PENDING_GENERATION));
    }

    private static Document toRow(ObjectId id, long timestamp, String action, String endpoint, String email, String ip) {
        return new Document("EventId", id.toHexString())
            .append("TimeGenerated", Instant.ofEpochSecond(timestamp).toString())
            .append("ActionDescription", truncate(action, 256))
            .append("ApiEndpoint", truncate(endpoint, 128))
            .append("UserEmail", truncate(email, 128))
            .append("UserIpAddress", truncate(ip, 64));
    }

    // Bound the encoded row even if each character requires a JSON escape.
    private static String truncate(String value, int limit) {
        if (value == null || value.length() <= limit) return value;
        int end = Character.isHighSurrogate(value.charAt(limit - 1)) ? limit - 1 : limit;
        return value.substring(0, end);
    }

    public void createIndicesIfAbsent() {

        boolean exists = false;
        for (String col: clients[0].getDatabase(Context.accountId.get()+"").listCollectionNames()){
            if (getCollName().equalsIgnoreCase(col)){
                exists = true;
                break;
            }
        };

        if (!exists) {
            clients[0].getDatabase(Context.accountId.get()+"").createCollection(getCollName());
        }

        String[] fieldNames = { ApiAuditLogs.TIMESTAMP };
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        fieldNames = new String[]{ApiAuditLogs.USER_EMAIL, ApiAuditLogs.USER_IP_ADDRESS, ApiAuditLogs.TIMESTAMP};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);
    }

    @Override
    public String getCollName() {
        return "api_audit_logs";
    }

    @Override
    public Class<ApiAuditLogs> getClassT() {
        return ApiAuditLogs.class;
    }
}
