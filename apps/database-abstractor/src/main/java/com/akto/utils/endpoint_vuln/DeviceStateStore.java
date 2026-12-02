package com.akto.utils.endpoint_vuln;

import com.akto.dao.MCollection;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.EndpointVulnStateDao;
import com.akto.dto.monitoring.EndpointVulnState;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import java.util.List;

// What was last reported for a device. It has its own collection, so it does not depend on the lifetime of the device's heartbeat document.
public class DeviceStateStore {

    public static final class State {
        public final String hash, actor, host, endpoint;
        public final boolean vulnerable; // true while an open event exists for the device
        public final List<String> appNames; // the apps that event was raised for

        State(String hash, boolean vulnerable, String actor, String host, String endpoint, List<String> appNames) {
            this.hash = hash;
            this.vulnerable = vulnerable;
            this.actor = actor;
            this.host = host;
            this.endpoint = endpoint;
            this.appNames = appNames;
        }
    }

    public State get(String deviceId) {
        EndpointVulnState doc = EndpointVulnStateDao.instance.findOne(Filters.eq(MCollection.ID, deviceId));
        return doc == null ? null : new State(doc.getHash(), doc.isVulnerable(), doc.getActor(), doc.getHost(), doc.getEndpoint(), doc.getAppNames());
    }

    // upserts, so a device with no document yet is saved and a save is never silently dropped
    public void save(String deviceId, String hash, boolean vulnerable, String actor, String host, String endpoint, List<String> appNames) {
        EndpointVulnStateDao.instance.updateOne(Filters.eq(MCollection.ID, deviceId), Updates.combine(
                Updates.set(EndpointVulnState.HASH, hash), Updates.set(EndpointVulnState.VULNERABLE, vulnerable),
                Updates.set(EndpointVulnState.ACTOR, actor), Updates.set(EndpointVulnState.HOST, host),
                Updates.set(EndpointVulnState.ENDPOINT, endpoint), Updates.set(EndpointVulnState.APP_NAMES, appNames),
                Updates.set(EndpointVulnState.UPDATED_TS, Context.now())));
    }
}
