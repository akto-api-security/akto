package com.akto.action.siem;

import com.akto.action.threat_detection.AbstractThreatDetectionAction;
import com.akto.dao.context.Context;
import com.akto.util.http_util.CoreHTTPClient;
import com.akto.utils.threat_detection.ThreatDetectionBackendClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Microsoft Sentinel settings live in the threat backend, which does the forwarding; these actions proxy to it. */
public class SentinelAction extends AbstractThreatDetectionAction {

    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder().build();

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
        Map<String, Object> resp = callBackend("testSentinelIntegration", body);
        if (resp == null) return ERROR.toUpperCase();
        if (resp.get("error") != null) {
            addActionError(String.valueOf(resp.get("error")));
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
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

    /** Returns the backend's JSON response, or null after adding an action error. */
    private Map<String, Object> callBackend(String path, Map<String, Object> body) {
        try {
            Request request = new Request.Builder()
                .url(String.format("%s/api/dashboard/%s", getBackendUrl(), path))
                .post(RequestBody.create(objectMapper.writeValueAsString(body), MediaType.parse("application/json")))
                .addHeader("Authorization", "Bearer " + ThreatDetectionBackendClient.apiToken(Context.accountId.get()))
                .build();
            try (Response response = httpClient.newCall(request).execute()) {
                String responseBody = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    addActionError(backendError(response.code(), responseBody));
                    return null;
                }
                return responseBody.isEmpty()
                    ? new HashMap<>()
                    : objectMapper.readValue(responseBody, new TypeReference<Map<String, Object>>() {});
            }
        } catch (Exception e) {
            addActionError("Could not reach threat backend: " + e.getMessage());
            return null;
        }
    }

    private static String backendError(int status, String responseBody) {
        String fallback = "Threat backend returned HTTP " + status;
        try {
            var json = objectMapper.readTree(responseBody);
            return json == null ? fallback : json.path("errorMessage").asText(fallback);
        } catch (JsonProcessingException e) {
            return fallback;
        }
    }
}
