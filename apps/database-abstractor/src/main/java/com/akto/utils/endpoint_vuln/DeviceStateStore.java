package com.akto.utils.endpoint_vuln;

import com.akto.dao.MCollection;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.monitoring.ModuleInfo;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Updates;
import org.bson.Document;

import java.util.Map;

// What was last reported for a device, kept on its own module_info document so no extra collection is needed.
public class DeviceStateStore {

    static final String STATE_FIELD = "vulnReport";
    private static final String STATE_PATH = ModuleInfo.ADDITIONAL_DATA + "." + STATE_FIELD;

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
        ModuleInfo module = ModuleInfoDao.instance.findOne(Filters.eq(MCollection.ID, deviceId), Projections.include(STATE_PATH));
        Object stored = module == null || module.getAdditionalData() == null ? null : module.getAdditionalData().get(STATE_FIELD);
        if (!(stored instanceof Map)) return null;
        Map<?, ?> doc = (Map<?, ?>) stored;
        return new State(text(doc, "hash"), Boolean.TRUE.equals(doc.get("vulnerable")), text(doc, "actor"), text(doc, "host"), text(doc, "endpoint"));
    }

    // no upsert: the heartbeat that triggered this has already created the module_info document
    public void save(String deviceId, String hash, boolean vulnerable, String actor, String host, String endpoint) {
        ModuleInfoDao.instance.updateOneNoUpsert(Filters.eq(MCollection.ID, deviceId), Updates.set(STATE_PATH,
                new Document("hash", hash).append("vulnerable", vulnerable).append("actor", actor)
                        .append("host", host).append("endpoint", endpoint).append("updatedTs", Context.now())));
    }

    private static String text(Map<?, ?> doc, String key) {
        Object value = doc.get(key);
        return value instanceof String ? (String) value : null;
    }
}
