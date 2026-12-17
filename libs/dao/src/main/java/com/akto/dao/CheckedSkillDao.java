package com.akto.dao;

import com.akto.dto.CheckedSkill;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;

import java.util.concurrent.TimeUnit;

public class CheckedSkillDao extends CommonContextDao<CheckedSkill> {

    public static final CheckedSkillDao instance = new CheckedSkillDao();

    private CheckedSkillDao() {
    }

    /** Mongo deletes a row once its expiresAt has passed. */
    public void createIndicesIfAbsent() {
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
                Indexes.ascending(CheckedSkill.EXPIRES_AT),
                new IndexOptions().name(CheckedSkill.EXPIRES_AT + "_ttl").expireAfter(0L, TimeUnit.SECONDS));
    }

    @Override
    public String getCollName() {
        return "checked_skills";
    }

    @Override
    public Class<CheckedSkill> getClassT() {
        return CheckedSkill.class;
    }
}
