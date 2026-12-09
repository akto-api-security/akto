package com.akto.dao;

import com.akto.dto.SkillValidationCache;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;

import java.util.concurrent.TimeUnit;

public class SkillValidationCacheDao extends CommonContextDao<SkillValidationCache> {

    public static final SkillValidationCacheDao instance = new SkillValidationCacheDao();

    private SkillValidationCacheDao() {
    }

    /** Mongo deletes a row once its expiresAt has passed. */
    public void createIndicesIfAbsent() {
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
                Indexes.ascending(SkillValidationCache.EXPIRES_AT),
                new IndexOptions().name(SkillValidationCache.EXPIRES_AT + "_ttl").expireAfter(0L, TimeUnit.SECONDS));
    }

    public SkillValidationCache findByHash(String hash) {
        return findOne(Filters.eq("_id", hash));
    }

    @Override
    public String getCollName() {
        return "skill_validation_cache";
    }

    @Override
    public Class<SkillValidationCache> getClassT() {
        return SkillValidationCache.class;
    }
}
