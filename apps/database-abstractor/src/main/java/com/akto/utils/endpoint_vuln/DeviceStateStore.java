package com.akto.utils.endpoint_vuln;

import com.akto.dao.MCollection;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Updates;
import org.bson.Document;

import java.util.Map;

// What was last reported for a device, kept on its own module_info document so no extra collection is needed.
// It sits at the top level, not in additionalData: the V2 and bulk heartbeats replace additionalData wholesale but only set their own fields on the document.
public class DeviceStateStore {

    static final String STATE_FIELD = "vulnReport";

    public static final class State {
        public final String hash, actor, host, endpoint;
        public final boolean vulnerable; // true while an open event exists for the device

        State(String hash, boolean vulnerable, String actor, String host, String endpoint) {
            this.hash = hash;
            this.vulnerable = vulnerable;
            this.actor = actor;
            this.host = host;
            this.endpoint = endpoint;
        }
    }

    public State get(String deviceId) {
        // read as a plain document: the field is not part of the ModuleInfo DTO
        Document module = ModuleInfoDao.instance.getMCollection().withDocumentClass(Document.class)
                .find(Filters.eq(MCollection.ID, deviceId)).projection(Projections.include(STATE_FIELD)).first();
        Object stored = module == null ? null : module.get(STATE_FIELD);
        if (!(stored instanceof Map)) return null;
        Map<?, ?> doc = (Map<?, ?>) stored;
        return new State(text(doc, "hash"), Boolean.TRUE.equals(doc.get("vulnerable")), text(doc, "actor"), text(doc, "host"), text(doc, "endpoint"));
    }

    // no upsert: the heartbeat that triggered this has already created the module_info document
    public void save(String deviceId, String hash, boolean vulnerable, String actor, String host, String endpoint) {
        ModuleInfoDao.instance.updateOneNoUpsert(Filters.eq(MCollection.ID, deviceId), Updates.set(STATE_FIELD,
                new Document("hash", hash).append("vulnerable", vulnerable).append("actor", actor)
                        .append("host", host).append("endpoint", endpoint).append("updatedTs", Context.now())));
    }

    private static String text(Map<?, ?> doc, String key) {
        Object value = doc.get(key);
        return value instanceof String ? (String) value : null;
    }
}
