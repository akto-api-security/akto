package com.akto.dao;

import com.akto.dao.context.Context;
import com.akto.dto.AgentSkill;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadPreference;
import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Updates;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.bson.Document;
import org.bson.conversions.Bson;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Indexes.ascending;
import static com.mongodb.client.model.Indexes.descending;

public final class AgentSkillsDao extends AccountsContextDao<AgentSkill> {
    public static final AgentSkillsDao instance = new AgentSkillsDao();
    private final Map<Integer, Boolean> indexed = new ConcurrentHashMap<>();

    private AgentSkillsDao() {}
    @Override public String getCollName() { return "agent_skills"; }
    @Override public Class<AgentSkill> getClassT() { return AgentSkill.class; }

    // Initialize on first use in each account, including accounts created after Cyborg started.
    public void ensureIndexes() {
        indexed.computeIfAbsent(Context.accountId.get(), account -> {
            getMCollection().createIndexes(Arrays.asList(
                    new IndexModel(ascending("collectionName", "skillName", "filePath"), new IndexOptions().unique(true)),
                    new IndexModel(ascending("skillName", "deviceLabel")),
                    new IndexModel(ascending("deviceLabel", "agentName")),
                    new IndexModel(ascending("contentHash")),
                    new IndexModel(descending("lastModified"))));
            return true;
        });
    }

    public AgentSkill current(String id) {
        return getMCollection().withReadPreference(ReadPreference.primary()).find(eq(ID, id))
                .projection(Projections.exclude("versionHistory")).first();
    }

    /** False if another request installed or changed this skill first. Reread before retrying. */
    public boolean save(AgentSkill current, AgentSkill next) {
        if (current == null) {
            try {
                insertOne(next);
                return true;
            } catch (MongoWriteException e) {
                if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) return false;
                throw e;
            }
        }

        // A successful blob retry can change the document without changing the version.
        Bson expected = and(eq(ID, current.getId()), eq("version", current.getVersion()),
                eq("contentHash", current.getContentHash()), eq("blobName", current.getBlobName()));
        Bson update = Updates.max("lastSeen", next.getLastSeen());
        if (!Objects.equals(current.getBlobName(), next.getBlobName())
                || current.getBlobUploadStatus() != next.getBlobUploadStatus()) {
            update = Updates.combine(update,
                    Updates.set("blobName", next.getBlobName()),
                    Updates.set("blobUploadStatus", next.getBlobUploadStatus().name()));
        }
        if (!current.getContentHash().equals(next.getContentHash())) {
            // Keep blobName explicitly null if this version's upload failed.
            Document revision = new Document("version", current.getVersion())
                    .append("blobName", current.getBlobName())
                    .append("createdAt", current.getLastModified());
            update = Updates.combine(update,
                    Updates.push("versionHistory", revision),
                    Updates.inc("version", 1),
                    Updates.set("skillDescription", next.getSkillDescription()),
                    Updates.set("skillContentHash", next.getSkillContentHash()),
                    Updates.set("contentHash", next.getContentHash()),
                    Updates.set("referencedFiles", next.getReferencedFiles()),
                    Updates.set("lastModified", next.getLastModified()));
        }
        return getMCollection().updateOne(expected, update).getMatchedCount() == 1;
    }
}
