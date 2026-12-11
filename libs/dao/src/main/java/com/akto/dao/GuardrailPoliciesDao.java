package com.akto.dao;

import com.akto.dto.GuardrailPolicies;
import com.akto.dao.context.Context;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.bson.conversions.Bson;

import java.util.Collection;
import java.util.List;

public class GuardrailPoliciesDao extends AccountsContextDao<GuardrailPolicies> {
    public static final String COLLECTION_NAME = "guardrail_policies";
    public static final GuardrailPoliciesDao instance = new GuardrailPoliciesDao();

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

        String[] fieldNames = {"createdTimestamp"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{"updatedTimestamp"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);
        
        fieldNames = new String[]{"severity"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{"isActive"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{"contextSource", "updatedTimestamp"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{"name", "contextSource"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);
    }

    /** True if a policy in this context source was created by createdBy, or has any of the given names. */
    public boolean existsByCreatedByOrName(CONTEXT_SOURCE contextSource, String createdBy, Collection<String> names) {
        Bson filter = Filters.and(
                Filters.eq("contextSource", contextSource),
                Filters.or(Filters.eq("createdBy", createdBy), Filters.in("name", names)));
        return instance.findOne(filter, Projections.include("_id")) != null;
    }

    /** Removes the policies of this context source that were created by createdBy and carry one of the given names. */
    public void deleteByCreatedByAndName(CONTEXT_SOURCE contextSource, String createdBy, Collection<String> names) {
        instance.deleteAll(Filters.and(
                Filters.eq("contextSource", contextSource),
                Filters.eq("createdBy", createdBy),
                Filters.in("name", names)));
    }

    public List<GuardrailPolicies> findAllSortedByCreatedTimestamp(int skip, int limit) {
        Bson filter = contextSourceFilter();
        BasicDBObject sort = new BasicDBObject();
        sort.put("createdTimestamp", -1); // descending order (newest first)
        return instance.findAll(filter, skip, limit, sort);
    }

    public List<GuardrailPolicies> fetchAllGuardrailPoliciesName() {
        Bson filter = contextSourceFilter();
        return instance.findAll(filter, Projections.include("name"));
    }

    public long getTotalCount() {
        Bson filter = contextSourceFilter();
        return this.getMCollection().countDocuments(filter);
    }

    /** Same context-source scoping used by policies and drafts. */
    public static Bson contextSourceFilter() {
        CONTEXT_SOURCE contextSource = Context.contextSource.get();

        if (contextSource == null || contextSource == CONTEXT_SOURCE.AGENTIC) {
            return Filters.or(
                Filters.eq("contextSource", CONTEXT_SOURCE.AGENTIC),
                Filters.exists("contextSource", false)
            );
        } else {
            return Filters.eq("contextSource", contextSource);
        }
    }
}