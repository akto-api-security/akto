package com.akto.dao.audit_logs;

import com.akto.dao.AccountsContextDao;
import com.akto.dao.MCollection;
import com.akto.dao.context.Context;
import com.akto.dto.audit_logs.ApiAuditLogs;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.result.InsertOneResult;
import org.bson.BsonDocument;
import org.bson.BsonDocumentWriter;
import org.bson.BsonObjectId;
import org.bson.Document;
import org.bson.codecs.EncoderContext;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;

public class ApiAuditLogsDao extends AccountsContextDao<ApiAuditLogs> {

    public static final ApiAuditLogsDao instance = new ApiAuditLogsDao();

    private ApiAuditLogsDao() {}

    private static final Logger logger = LoggerFactory.getLogger(ApiAuditLogsDao.class);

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
        InsertOneResult result = source.withDocumentClass(BsonDocument.class).insertOne(document);

        try {
            if (generation.equals(SentinelOutboxDao.auditGeneration(accountId))) {
                String eventId = id.toHexString();
                SentinelOutboxDao.enqueue(accountId, SentinelOutboxDao.AUDIT_DESTINATION, eventId,
                    toRow(eventId, event), generation);
            }
        } catch (RuntimeException e) {
            logger.error("Could not queue Sentinel audit event " + id + " for account " + accountId, e);
        }
        return result;
    }

    private static Document toRow(String eventId, ApiAuditLogs event) {
        return new Document("EventId", eventId)
            .append("TimeGenerated", Instant.ofEpochSecond(event.getTimestamp()).toString())
            .append("ActionDescription", truncate(event.getActionDescription(), 256))
            .append("ApiEndpoint", truncate(event.getApiEndpoint(), 128))
            .append("UserEmail", truncate(event.getUserEmail(), 128))
            .append("UserIpAddress", truncate(event.getUserIpAddress(), 64));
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
