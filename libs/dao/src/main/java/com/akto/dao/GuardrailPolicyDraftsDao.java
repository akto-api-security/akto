package com.akto.dao;

import com.akto.dto.GuardrailPolicies;
import com.akto.dao.context.Context;
import com.mongodb.BasicDBObject;
import org.bson.conversions.Bson;

import java.util.List;

public class GuardrailPolicyDraftsDao extends AccountsContextDao<GuardrailPolicies> {
    public static final String COLLECTION_NAME = "guardrail_policy_drafts";
    public static final GuardrailPolicyDraftsDao instance = new GuardrailPolicyDraftsDao();

    private static final int MAX_FETCH = 200;

    @Override
    public String getCollName() {
        return COLLECTION_NAME;
    }

    @Override
    public Class<GuardrailPolicies> getClassT() {
        return GuardrailPolicies.class;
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
    }

    public List<GuardrailPolicies> findAllSortedByUpdatedTimestamp() {
        Bson filter = GuardrailPoliciesDao.contextSourceFilter();
        BasicDBObject sort = new BasicDBObject();
        sort.put("updatedTimestamp", -1);
        return instance.findAll(filter, 0, MAX_FETCH, sort);
    }
}
