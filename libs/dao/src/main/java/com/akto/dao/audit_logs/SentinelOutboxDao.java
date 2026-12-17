package com.akto.dao.audit_logs;

import com.akto.dao.MCollection;
import com.akto.util.DbNames;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import org.bson.Document;

import java.util.Date;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Mongo storage shared by the Sentinel producers and the dashboard sender. */
public final class SentinelOutboxDao {
    public static final String THREAT_DESTINATION = "sentinel";
    public static final String AUDIT_DESTINATION = "sentinel-audit";
    public static final String AUDIT_GENERATION = "auditGeneration";
    public static final String PENDING = "PENDING";
    public static final String SENT = "SENT";
    private static final long OUTBOX_TTL_DAYS = 7;
    private static final Set<String> indexedAccounts = ConcurrentHashMap.newKeySet();

    private SentinelOutboxDao() {}

    public static String configId(String accountId) {
        return accountId + "_" + THREAT_DESTINATION;
    }

    public static MongoCollection<Document> integrations() {
        return MCollection.getMCollection(DbNames.COMMON, "siem_integrations", Document.class)
            .withReadPreference(ReadPreference.primary());
    }

    public static MongoCollection<Document> outbox(String accountId) {
        return MCollection.getMCollection(accountId, "siem_outbox", Document.class)
            .withReadPreference(ReadPreference.primary());
    }

    static String auditGeneration(String accountId) {
        Document config = integrations().find(Filters.eq("_id", configId(accountId)))
            .projection(Projections.include("auditEnabled", "auditStreamName", AUDIT_GENERATION,
                "tenantId", "clientId", "clientSecret", "ingestionUrl", "dcrImmutableId")).first();
        if (!hasConnectionSettings(config) || !Boolean.TRUE.equals(config.get("auditEnabled"))
            || !isSet(config, "auditStreamName") || !isSet(config, AUDIT_GENERATION)) return null;
        return config.getString(AUDIT_GENERATION);
    }

    public static boolean hasConnectionSettings(Document config) {
        return config != null && isSet(config, "tenantId") && isSet(config, "clientId")
            && isSet(config, "clientSecret") && isSet(config, "ingestionUrl") && isSet(config, "dcrImmutableId");
    }

    private static boolean isSet(Document config, String field) {
        Object value = config.get(field);
        return value instanceof String && !((String) value).trim().isEmpty();
    }

    public static void enqueue(String accountId, String destination, String eventId, Document row, String generation) {
        MongoCollection<Document> collection = outbox(accountId);
        ensureIndexes(accountId, collection);
        Document item = new Document("_id", eventId + ":" + destination)
            .append("destination", destination)
            .append("status", PENDING)
            .append("attempts", 0)
            .append("createdAt", new Date())
            .append("event", row);
        if (generation != null) item.append(AUDIT_GENERATION, generation);
        try {
            collection.insertOne(item);
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw e;
        }
    }

    private static void ensureIndexes(String accountId, MongoCollection<Document> collection) {
        if (!indexedAccounts.add(accountId)) return;
        try {
            collection.createIndex(Indexes.ascending("destination", "status", "createdAt"));
            collection.createIndex(Indexes.ascending("batchId"));
            collection.createIndex(Indexes.ascending("createdAt"), new IndexOptions().expireAfter(OUTBOX_TTL_DAYS, TimeUnit.DAYS));
        } catch (RuntimeException e) {
            indexedAccounts.remove(accountId);
            throw e;
        }
    }
}
