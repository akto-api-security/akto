package com.akto.action.siem;

import java.util.HashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;

/** QRadar settings live in the threat backend, which does the forwarding; these actions proxy to it. */
public class QRadarAction extends AbstractSiemAction {

    @Setter private String url;
    @Setter private String authToken;
    @Setter private boolean enabled;
    @Getter private Map<String, Object> qradarIntegration;

    public String fetchQRadarIntegration() {
        qradarIntegration = callBackend("fetchQRadarIntegration", new HashMap<>());
        return qradarIntegration == null ? ERROR.toUpperCase() : SUCCESS.toUpperCase();
    }

    public String saveQRadarIntegration() {
        Map<String, Object> body = new HashMap<>();
        body.put("url", url);
        body.put("authToken", authToken);
        body.put("enabled", enabled);
        return callBackend("saveQRadarIntegration", body) == null ? ERROR.toUpperCase() : SUCCESS.toUpperCase();
    }

    public String testQRadarIntegration() {
        Map<String, Object> body = new HashMap<>();
        body.put("url", url);
        body.put("authToken", authToken);
        return test("testQRadarIntegration", body);
    }
}
