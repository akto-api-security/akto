package com.akto.logpipeline;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class GuardrailsLogRedactor {
    private static final Logger logger = LoggerFactory.getLogger(GuardrailsLogRedactor.class);
    private static final String PATH = "/api/redact/payloads";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final int MAX_PAYLOAD_BYTES = 16 * 1024;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;

    private final String url = LogPipelineConfig.env("LOG_GUARDRAILS_REDACTION_URL", null);
    private final String token = LogPipelineConfig.env("LOG_GUARDRAILS_REDACTION_TOKEN", null);
    private final OkHttpClient http = new OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build();

    private boolean warnedMissingUrl;

    static String getPayload(String message, int start) {
        int chars = message.length() - start;
        if (chars <= 0 || chars > MAX_PAYLOAD_BYTES) {
            return null;
        }
        String payload = message.substring(start);
        return payload.getBytes(StandardCharsets.UTF_8).length <= MAX_PAYLOAD_BYTES ? payload : null;
    }

    List<String> redact(List<String> payloads) {
        if (url == null) {
            if (!warnedMissingUrl) {
                logger.warn("LOG_GUARDRAILS_REDACTION_URL is unset. Guardrails Service log payloads will be omitted for accounts with log redaction enabled.");
                warnedMissingUrl = true;
            }
            return Collections.nCopies(payloads.size(), null);
        }
        JsonArray items = new JsonArray();
        for (int i = 0; i < payloads.size(); i++) {
            JsonObject item = new JsonObject();
            item.addProperty("id", Integer.toString(i));
            item.addProperty("requestPayload", payloads.get(i));
            items.add(item);
        }
        JsonObject body = new JsonObject();
        body.add("items", items);
        try {
            Request.Builder request = new Request.Builder()
                .url(url.replaceFirst("/+$", "") + PATH)
                .post(RequestBody.create(JSON, body.toString()));
            if (token != null) {
                request.header("Authorization", token);
            }
            try (Response response = http.newCall(request.build()).execute()) {
                ResponseBody result = response.body();
                if (response.isSuccessful() && result != null && !result.source().request(MAX_RESPONSE_BYTES + 1L)) {
                    return readResults(payloads, new JsonParser().parse(result.string()).getAsJsonObject());
                }
            }
        } catch (IOException | RuntimeException e) {
            return Collections.nCopies(payloads.size(), null);
        }
        return Collections.nCopies(payloads.size(), null);
    }

    static List<String> readResults(List<String> payloads, JsonObject body) {
        List<String> results = new ArrayList<>(Collections.nCopies(payloads.size(), null));
        boolean[] seen = new boolean[payloads.size()];
        for (JsonElement item : body.getAsJsonArray("items")) {
            JsonObject entry = item.getAsJsonObject();
            int i = entry.get("id").getAsInt();
            if (i < 0 || i >= results.size()) {
                continue;
            }
            if (seen[i]) {
                results.set(i, null);
                continue;
            }
            seen[i] = true;
            JsonObject side = entry.getAsJsonObject("request");
            if (side == null) {
                continue;
            }
            String status = side.get("status").getAsString();
            if ("UNCHANGED".equals(status)) {
                results.set(i, payloads.get(i));
            } else if ("REDACTED".equals(status) && side.has("payload") && side.get("payload").isJsonPrimitive()) {
                String masked = side.get("payload").getAsString();
                if (!masked.equals(payloads.get(i))) {
                    results.set(i, masked);
                }
            }
        }
        return results;
    }
}
