package com.akto.utils.endpoint_vuln;

import com.akto.dao.MCollection;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.EndpointVulnStateDao;
import com.akto.dto.monitoring.EndpointVulnState;
import com.akto.dto.monitoring.EndpointVulnState.AppAlert;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import java.util.List;

// What was last reported for a device. It has its own collection, so it does not depend on the lifetime of the device's heartbeat document.
public class DeviceStateStore {

    public static final class State {
        public final String actor, host, endpoint;
        public final boolean vulnerable; // true while an open alert exists for the device
        public final List<String> appNames; // before alerts were per app: the apps the device's one event was raised for
        public final List<AppAlert> appAlerts; // the open alert of each vulnerable app; null when the device was last saved before alerts were per app

        State(boolean vulnerable, String actor, String host, String endpoint, List<String> appNames, List<AppAlert> appAlerts) {
            this.vulnerable = vulnerable;
            this.actor = actor;
            this.host = host;
            this.endpoint = endpoint;
            this.appNames = appNames;
            this.appAlerts = appAlerts;
        }

        // true for a device that still has the single per-device event of the version before alerts were per app
        public boolean hasPerDeviceEvent() {
            return vulnerable && appAlerts == null;
        }
    }

    public State get(String deviceId) {
        EndpointVulnState doc = EndpointVulnStateDao.instance.findOne(Filters.eq(MCollection.ID, deviceId));
        return doc == null ? null : new State(doc.isVulnerable(), doc.getActor(), doc.getHost(), doc.getEndpoint(), doc.getAppNames(), doc.getAppAlerts());
    }

    // upserts, so a device with no document yet is saved and a save is never silently dropped
    public void save(String deviceId, String actor, String host, List<AppAlert> appAlerts) {
        EndpointVulnStateDao.instance.updateOne(Filters.eq(MCollection.ID, deviceId), Updates.combine(
                Updates.set(EndpointVulnState.VULNERABLE, !appAlerts.isEmpty()),
                Updates.set(EndpointVulnState.ACTOR, actor), Updates.set(EndpointVulnState.HOST, host),
                Updates.set(EndpointVulnState.APP_ALERTS, appAlerts),
                Updates.set(EndpointVulnState.UPDATED_TS, Context.now())));
    }
}
