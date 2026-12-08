package com.akto.gpt.handlers.gpt_prompts;

import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONObject;

import com.akto.dto.agents.Model;
import com.akto.util.http_util.CoreHTTPClient;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

class AnthropicMessagesClient {

    static final String URL = "https://api.anthropic.com/v1/messages";
    static final String API_VERSION = "2023-06-01";

    private static final MediaType JSON = MediaType.parse("application/json");

    // Built from the shared client on purpose: it verifies TLS, unlike the Azure one.
    private static final OkHttpClient CLIENT = CoreHTTPClient.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build();

    // For calls that think before answering, which take longer than a plain answer.
    private static final OkHttpClient THINKING_CLIENT = CLIENT.newBuilder()
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(100, TimeUnit.SECONDS)
            .build();

    static String call(Model target, String prompt, int maxTokens) throws Exception {
        return call(target, prompt, maxTokens, null);
    }

    /**
     * @param thinkingEffort null for no thinking (the default for every handler); otherwise the
     *                       effort ("low" to "max") for a handler that opted into thinking
     */
    static String call(Model target, String prompt, int maxTokens, String thinkingEffort) throws Exception {
        String apiKey = target.readApiKey();
        if (isBlank(apiKey) || isBlank(target.getModelName())) {
            throw LlmCallException.provider("anthropic entry needs a model and an apiKey");
        }
        Request request = new Request.Builder()
                .url(URL)
                .post(RequestBody.create(buildRequest(target, prompt, maxTokens, thinkingEffort).toString(), JSON))
                .addHeader("x-api-key", apiKey)
                .addHeader("anthropic-version", API_VERSION)
                .build();
        OkHttpClient client = thinkingEffort == null ? CLIENT : THINKING_CLIENT;
        try (Response response = client.newCall(request).execute()) {
            String body = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) throw httpError(response.code(), body);
            return parseResponse(body);
        }
    }

    static JSONObject buildRequest(Model target, String prompt, int maxTokens) throws Exception {
        return buildRequest(target, prompt, maxTokens, null);
    }

    // No temperature/top_p (rejected by Haiku 5.5). Without a thinking effort, thinking is off so
    // max_tokens is all answer. With one, the model's default adaptive thinking runs at that effort;
    // max_tokens then covers the thinking too, and parseResponse keeps only the text blocks.
    static JSONObject buildRequest(Model target, String prompt, int maxTokens, String thinkingEffort) throws Exception {
        JSONObject request = new JSONObject()
                .put("model", target.getModelName())
                .put("max_tokens", maxTokens);
        if (thinkingEffort == null) {
            request.put("thinking", new JSONObject().put("type", "disabled"));
        } else {
            request.put("output_config", new JSONObject().put("effort", thinkingEffort));
        }
        return request.put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", prompt)));
    }

    static String parseResponse(String body) throws LlmCallException {
        JSONObject json;
        try {
            json = new JSONObject(body);
        } catch (Exception e) {
            throw LlmCallException.provider("unparseable response");
        }
        String stopReason = json.optString("stop_reason", "");
        if ("max_tokens".equals(stopReason) || "refusal".equals(stopReason)) {
            throw LlmCallException.request("stop_reason " + stopReason);
        }
        StringBuilder text = new StringBuilder();
        JSONArray content = json.optJSONArray("content");
        for (int i = 0; content != null && i < content.length(); i++) {
            JSONObject block = content.optJSONObject(i);
            if (block != null && "text".equals(block.optString("type"))) text.append(block.optString("text", ""));
        }
        if (text.toString().trim().isEmpty()) throw LlmCallException.request("empty content");
        return text.toString();
    }

    // Only 413 is about this input; anything else (auth, 400, 429, 5xx) is a provider problem.
    static LlmCallException httpError(int code, String body) {
        String snippet = body == null ? "" : body.substring(0, Math.min(body.length(), 200));
        String message = "HTTP " + code + " " + snippet;
        return code == 413 ? LlmCallException.request(message) : LlmCallException.provider(message);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
