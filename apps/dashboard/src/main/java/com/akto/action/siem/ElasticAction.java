package com.akto.action.siem;

import java.util.HashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;

public class ElasticAction extends AbstractSiemAction {

    @Setter private String url;
    @Setter private String apiKey;
    // null leaves these unchanged, so they are not primitives
    @Setter private String dataStream;
    @Setter private Boolean enabled;
    @Getter private Map<String, Object> elasticIntegration;

    public String fetchElasticIntegration() {
        elasticIntegration = callBackend("fetchElasticIntegration", new HashMap<>());
        return elasticIntegration == null ? ERROR.toUpperCase() : SUCCESS.toUpperCase();
    }

    public String saveElasticIntegration() {
        Map<String, Object> body = settings();
        body.put("enabled", enabled);
        return callBackend("saveElasticIntegration", body) == null ? ERROR.toUpperCase() : SUCCESS.toUpperCase();
    }

    public String testElasticIntegration() {
        return test("testElasticIntegration", settings());
    }

    private Map<String, Object> settings() {
        Map<String, Object> body = new HashMap<>();
        body.put("url", url);
        body.put("apiKey", apiKey);
        body.put("dataStream", dataStream);
        return body;
    }
}
