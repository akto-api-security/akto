package com.akto.threat.backend.dao;

import com.akto.threat.backend.constants.MongoDBCollection;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import org.bson.Document;

import java.util.concurrent.TimeUnit;

// Hourly counts of guardrail checks that could not run. One document per sender, hour, product, policy,
// rule and reason.
public class GuardrailSkippedCheckDao extends AccountBasedDao<Document> {

    public static final GuardrailSkippedCheckDao instance = new GuardrailSkippedCheckDao();

    public static final String ID = "_id";
    public static final String HOUR_START = "hourStart";
    public static final String CONTEXT_SOURCE = "contextSource";
    public static final String POLICY = "policy";
    public static final String RULE = "rule";
    public static final String REASON = "reason";
    public static final String COUNT = "count";
    public static final String EXPIRE_AT = "expireAt";
    // The one document that is not a count: when a sender last reported. It has no expireAt, so it stays.
    public static final String LAST_REPORT_ID = "lastReport";
    public static final String REPORTED_AT = "reportedAt";

    private GuardrailSkippedCheckDao() {}

    @Override
    protected String getCollectionName() {
        return MongoDBCollection.ThreatDetection.GUARDRAIL_SKIPPED_CHECKS;
    }

    @Override
    protected Class<Document> getClassType() {
        return Document.class;
    }

    public MongoCollection<Document> getCollection(String accountId) {
        return super.getCollection(accountId);
    }

    // Called on write, so accounts that never report get no collection. Creating an existing index does nothing.
    public void createIndicesIfAbsent(String accountId) {
        MongoCollection<Document> collection = getCollection(accountId);
        collection.createIndex(Indexes.ascending(CONTEXT_SOURCE, HOUR_START));
        collection.createIndex(Indexes.ascending(EXPIRE_AT), new IndexOptions().expireAfter(0L, TimeUnit.SECONDS));
    }
}
