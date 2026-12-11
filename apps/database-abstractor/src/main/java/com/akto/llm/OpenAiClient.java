package com.akto.llm;

import java.util.Map;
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

// OpenAI chat completions for OPENAI entries of an llm_service_config chain. Always Akto's hardcoded
// URL: a URL in the config is never used.
public class OpenAiClient {

    // US data-residency host: keys from a US-residency project are rejected on api.openai.com.
    static final String URL = "https://us.api.openai.com/v1/chat/completions";

    private static final MediaType JSON = MediaType.parse("application/json");

    private static final OkHttpClient CLIENT = CoreHTTPClient.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(100, TimeUnit.SECONDS)
            .build();

    private OpenAiClient() {
    }

    public static String call(Model target, String prompt) throws Exception {
        Map<String, String> params = target.getParams();
        String apiKey = params != null ? params.get(Model.PARAM_API_KEY) : null;
        String modelName = params != null ? params.get(Model.PARAM_MODEL) : null;
        if (isBlank(apiKey) || isBlank(modelName)) {
            throw LlmCallException.provider("openai entry needs a model and an apiKey");
        }
        Request request = new Request.Builder()
                .url(URL)
                .post(RequestBody.create(buildRequest(modelName.trim(), prompt).toString(), JSON))
                .addHeader("Authorization", "Bearer " + apiKey)
                .build();
        try (Response response = CLIENT.newCall(request).execute()) {
            String body = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) throw AnthropicMessagesClient.httpError(response.code(), body);
            return parseResponse(body);
        }
    }

    // No max tokens / temperature: reasoning models (gpt-5) reject temperature and spend the token
    // cap on hidden reasoning, so a handler-sized cap would truncate the answer.
    // store=false: OpenAI must not keep the prompt or the completion.
    // reasoning_effort=none: no thinking, like the Anthropic path (thinking disabled).
    static JSONObject buildRequest(String modelName, String prompt) {
        return new JSONObject()
                .put("model", modelName)
                .put("store", false)
                .put("reasoning_effort", "none")
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", prompt)));
    }

    static String parseResponse(String body) throws LlmCallException {
        JSONObject choice;
        try {
            choice = new JSONObject(body).getJSONArray("choices").getJSONObject(0);
        } catch (Exception e) {
            throw LlmCallException.provider("unparseable response");
        }
        String finish = choice.optString("finish_reason", "");
        if ("length".equals(finish) || "content_filter".equals(finish)) {
            throw LlmCallException.request("finish_reason " + finish);
        }
        JSONObject message = choice.optJSONObject("message");
        String text = message == null ? "" : message.optString("content", "");
        if (text.trim().isEmpty()) throw LlmCallException.request("empty content");
        return text;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
