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
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** SIEM settings live in the threat backend, which does the forwarding; these actions proxy to it. */
public abstract class AbstractSiemAction extends AbstractThreatDetectionAction {

    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder()
        .readTimeout(20, TimeUnit.SECONDS) // a test event may take the backend 15s to send
        .build();

    /** Returns the backend's JSON response, or null after adding an action error. */
    protected Map<String, Object> callBackend(String path, Map<String, Object> body) {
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

    /** Sends the settings to the backend's test route, which answers with an error message or nothing. */
    protected String test(String path, Map<String, Object> body) {
        Map<String, Object> resp = callBackend(path, body);
        if (resp == null) return ERROR.toUpperCase();
        if (resp.get("error") != null) {
            addActionError(String.valueOf(resp.get("error")));
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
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
