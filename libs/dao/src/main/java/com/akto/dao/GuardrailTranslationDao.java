package com.akto.dao;

import com.akto.dto.GuardrailTranslation;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import java.util.Arrays;
import java.util.Date;
import java.util.concurrent.TimeUnit;

public class GuardrailTranslationDao extends AccountsContextDao<GuardrailTranslation> {
    public static final GuardrailTranslationDao instance = new GuardrailTranslationDao();

    @Override
    public String getCollName() {
        return "guardrail_translations";
    }

    @Override
    public Class<GuardrailTranslation> getClassT() {
        return GuardrailTranslation.class;
    }

    public void createIndicesIfAbsent() {
        getMCollection().createIndexes(Arrays.asList(
                new IndexModel(Indexes.ascending("policyId", "messageHash"),
                        new IndexOptions().unique(true)),
                new IndexModel(Indexes.ascending("createdAt"),
                        new IndexOptions().name("translationExpiry").expireAfter(90L, TimeUnit.DAYS))));
    }

    private Bson key(ObjectId policyId, String messageHash) {
        return Filters.and(Filters.eq("policyId", policyId), Filters.eq("messageHash", messageHash));
    }

    public String fetchTranslation(ObjectId policyId, String messageHash, String language) {
        GuardrailTranslation row = getMCollection().find(key(policyId, messageHash))
                .projection(Projections.include("translations." + language)).first();
        return row == null || row.getTranslations() == null ? null : row.getTranslations().get(language);
    }

    public void saveTranslation(ObjectId policyId, String messageHash, String language, String message) {
        getMCollection().updateOne(key(policyId, messageHash),
                Updates.combine(Updates.set("translations." + language, message),
                        Updates.setOnInsert("createdAt", new Date())), new UpdateOptions().upsert(true));
    }
}
