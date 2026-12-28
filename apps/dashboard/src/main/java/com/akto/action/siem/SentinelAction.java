package com.akto.action.siem;

import java.util.HashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;

/** Microsoft Sentinel settings live in the threat backend, which does the forwarding; these actions proxy to it. */
public class SentinelAction extends AbstractSiemAction {

    @Setter private String tenantId;
    @Setter private String clientId;
    @Setter private String clientSecret;
    @Setter private String ingestionUrl;
    @Setter private String dcrImmutableId;
    @Setter private String streamName;
    @Setter private boolean enabled;
    @Setter private String auditStreamName;
    @Setter private Boolean auditEnabled;
    @Setter private String toggleStream;
    @Setter private String testStream;
    @Getter private Map<String, Object> sentinelIntegration;

    public String fetchSentinelIntegration() {
        return loadIntegration("fetchSentinelIntegration", new HashMap<>());
    }

    public String saveSentinelIntegration() {
        if (toggleStream != null) {
            Map<String, Object> toggle = new HashMap<>();
            toggle.put("toggleStream", toggleStream);
            toggle.put("enabled", enabled);
            return loadIntegration("saveSentinelIntegration", toggle);
        }
        Map<String, Object> body = settings();
        body.put("enabled", enabled);
        if (auditEnabled != null) {
            body.put("auditEnabled", auditEnabled);
        }
        return loadIntegration("saveSentinelIntegration", body);
    }

    private String loadIntegration(String path, Map<String, Object> body) {
        sentinelIntegration = callBackend(path, body);
        if (sentinelIntegration != null) sentinelIntegration.remove("clientSecret");
        return sentinelIntegration == null ? ERROR.toUpperCase() : SUCCESS.toUpperCase();
    }

    public String testSentinelIntegration() {
        Map<String, Object> body = settings();
        if (testStream != null) body.put("testStream", testStream);
        return test("testSentinelIntegration", body);
    }

    private Map<String, Object> settings() {
        Map<String, Object> body = new HashMap<>();
        body.put("tenantId", tenantId);
        body.put("clientId", clientId);
        body.put("clientSecret", clientSecret);
        body.put("ingestionUrl", ingestionUrl);
        body.put("dcrImmutableId", dcrImmutableId);
        body.put("streamName", streamName);
        if (auditStreamName != null) body.put("auditStreamName", auditStreamName);
        return body;
    }
}
