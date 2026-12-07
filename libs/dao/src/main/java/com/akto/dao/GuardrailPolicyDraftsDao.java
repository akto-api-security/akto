package com.akto.dao;

import com.akto.dto.GuardrailPolicies;
import com.akto.dao.context.Context;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import org.bson.conversions.Bson;

import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class GuardrailPolicyDraftsDao extends AccountsContextDao<GuardrailPolicies> {
    public static final String COLLECTION_NAME = "guardrail_policy_drafts";
    public static final GuardrailPolicyDraftsDao instance = new GuardrailPolicyDraftsDao();

    public static final int MAX_FETCH = 200;
    public static final int TTL_DAYS = 30;
    public static final String EXPIRE_AT_TTL_INDEX = "expireAt_ttl";

    @Override
    public String getCollName() {
        return COLLECTION_NAME;
    }

    @Override
    public Class<GuardrailPolicies> getClassT() {
        return GuardrailPolicies.class;
    }

    /** Absolute expiry used by the TTL index (Mongo only honours BSON Date). */
    public static Date expireAtFromNow() {
        return new Date(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(TTL_DAYS));
    }

    public void createIndicesIfAbsent() {
        boolean exists = false;
        for (String col: clients[0].getDatabase(Context.accountId.get()+"").listCollectionNames()){
            if (getCollName().equalsIgnoreCase(col)){
                exists = true;
                break;
            }
        }

        if (!exists) {
            clients[0].getDatabase(Context.accountId.get()+"").createCollection(getCollName());
        }

        String[] fieldNames = {"updatedTimestamp"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{"contextSource", "updatedTimestamp"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        MCollection.createIndexIfAbsent(
            getDBName(),
            getCollName(),
            Indexes.ascending(GuardrailPolicies.EXPIRE_AT),
            new IndexOptions().name(EXPIRE_AT_TTL_INDEX).expireAfter(0L, TimeUnit.SECONDS)
        );
    }

    public long countMatchingContext() {
        return instance.getMCollection().countDocuments(GuardrailPoliciesDao.contextSourceFilter());
    }

    public List<GuardrailPolicies> findAllSortedByUpdatedTimestamp() {
        Bson filter = GuardrailPoliciesDao.contextSourceFilter();
        BasicDBObject sort = new BasicDBObject();
        sort.put("updatedTimestamp", -1);
        return instance.findAll(filter, 0, MAX_FETCH, sort);
    }
}
