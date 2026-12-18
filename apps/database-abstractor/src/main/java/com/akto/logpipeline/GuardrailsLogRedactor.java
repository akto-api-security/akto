package com.akto.logpipeline;

import com.akto.data_actor.DbLayer;
import com.akto.dto.AccountSettings;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class GuardrailsLogRedactor {
    private static final String PATH = "/api/redact/payloads";
    private static final String OMITTED = "[Log payload omitted: redaction unavailable]";
    private static final String URL = LogPipelineConfig.env("LOG_GUARDRAILS_REDACTION_URL", null);
    private static final String TOKEN = LogPipelineConfig.env("LOG_GUARDRAILS_REDACTION_TOKEN", null);
    private static final int MAX_PAYLOAD_BYTES = 16 * 1024;
    private static final long SETTINGS_TTL = TimeUnit.SECONDS.toNanos(10);
    private static final Semaphore REQUESTS = new Semaphore(16);
    private static final Map<Integer, Setting> SETTINGS = new ConcurrentHashMap<>();
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build();

    private GuardrailsLogRedactor() {}

    public static String redact(int accountId, String message, Object metadataCodePoints) {
        Setting setting = SETTINGS.get(accountId);
        boolean cached = setting != null && System.nanoTime() - setting.loadedAt < SETTINGS_TTL;
        if (cached && !setting.enabled) {
            return message;
        }
        int end = metadataEnd(message, metadataCodePoints);
        if (message != null && end == message.length()) {
            return message;
        }
        String metadata = end < 0 ? "" : message.substring(0, end) + " ";
        if (!REQUESTS.tryAcquire()) {
            return metadata + OMITTED;
        }
        try {
            if (!cached && !loadSetting(accountId)) {
                return message;
            }
            if (URL != null && end >= 0 && message.length() - end <= MAX_PAYLOAD_BYTES + 1) {
                String payload = message.substring(end + 1);
                if (!payload.isEmpty() && payload.getBytes(StandardCharsets.UTF_8).length <= MAX_PAYLOAD_BYTES) {
                    String redacted = requestRedaction(payload);
                    if (redacted != null) {
                        return metadata + redacted;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(GuardrailsLogRedactor.class)
                .debug("Guardrails log redaction unavailable: {}", e.getClass().getSimpleName());
        } finally {
            REQUESTS.release();
        }
        return metadata + OMITTED;
    }

    private static boolean loadSetting(int accountId) {
        Setting setting = SETTINGS.get(accountId);
        if (setting != null && System.nanoTime() - setting.loadedAt < SETTINGS_TTL) {
            return setting.enabled;
        }
        AccountSettings account = DbLayer.fetchAccountSettings(accountId);
        boolean enabled = account != null && account.isRedactGuardrailsLogPayloads();
        if (setting != null || SETTINGS.size() < 4096) {
            SETTINGS.put(accountId, new Setting(enabled));
        }
        return enabled;
    }

    static int metadataEnd(String message, Object marker) {
        if (message == null || !(marker instanceof Number)) {
            return -1;
        }
        Number number = (Number) marker;
        int count = number.intValue();
        if (count <= 0 || count != number.doubleValue() || count > message.length()) {
            return -1;
        }
        try {
            int end = message.offsetByCodePoints(0, count);
            return end == message.length() || message.charAt(end) == ' ' ? end : -1;
        } catch (IndexOutOfBoundsException e) {
            return -1;
        }
    }

    private static String requestRedaction(String payload) throws IOException {
        JsonObject item = new JsonObject();
        item.addProperty("id", "log");
        item.addProperty("requestPayload", payload);
        JsonArray items = new JsonArray();
        items.add(item);
        JsonObject requestBody = new JsonObject();
        requestBody.add("items", items);
        Request.Builder request = new Request.Builder().url(URL.replaceFirst("/+$", "") + PATH)
            .post(RequestBody.create(MediaType.parse("application/json"), requestBody.toString()));
        if (TOKEN != null) {
            request.header("Authorization", TOKEN);
        }
        try (Response response = HTTP.newCall(request.build()).execute()) {
            ResponseBody body = response.body();
            return response.isSuccessful() && body != null && !body.source().request(128 * 1024 + 1L)
                ? redactedPayload(payload, new JsonParser().parse(body.string()).getAsJsonObject()) : null;
        }
    }

    static String redactedPayload(String payload, JsonObject body) {
        if (!body.has("items") || body.getAsJsonArray("items").size() != 1) {
            return null;
        }
        JsonObject item = body.getAsJsonArray("items").get(0).getAsJsonObject();
        JsonObject result = item.getAsJsonObject("request");
        if (!item.has("id") || !"log".equals(item.get("id").getAsString()) || result == null || !result.has("status")) {
            return null;
        }
        String status = result.get("status").getAsString();
        if ("UNCHANGED".equals(status)) {
            return payload;
        }
        if ("REDACTED".equals(status) && result.has("payload") && result.get("payload").isJsonPrimitive()) {
            String masked = result.get("payload").getAsString();
            return masked.equals(payload) ? null : masked;
        }
        return null;
    }

    private static final class Setting {
        final boolean enabled;
        final long loadedAt = System.nanoTime();

        Setting(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
