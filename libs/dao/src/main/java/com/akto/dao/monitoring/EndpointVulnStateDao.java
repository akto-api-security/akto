package com.akto.dao.monitoring;

import com.akto.dao.AccountsContextDao;
import com.akto.dto.monitoring.EndpointVulnState;

// What the vulnerable-apps reporter last told the threat backend about a device; its own collection so it outlives the device's heartbeat document.
public class EndpointVulnStateDao extends AccountsContextDao<EndpointVulnState> {

    public static final EndpointVulnStateDao instance = new EndpointVulnStateDao();

    private EndpointVulnStateDao() {}

    @Override
    public String getCollName() {
        return "endpoint_vuln_state";
    }

    @Override
    public Class<EndpointVulnState> getClassT() {
        return EndpointVulnState.class;
    }
}
