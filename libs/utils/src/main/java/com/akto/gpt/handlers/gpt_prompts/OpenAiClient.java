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

// OpenAI chat completions: the model's own URL (Agents page) when set, else Akto's default.
class OpenAiClient {

    // US data-residency host: keys from a US-residency project are rejected on api.openai.com.
    static final String DEFAULT_HOST = "us.api.openai.com";
    // Optional override of the default host, e.g. api.openai.com
    static final String HOST_ENV = "OPENAI_API_HOST";
    static final String URL = defaultUrl(System.getenv(HOST_ENV));

    static String defaultUrl(String host) {
        String h = isBlank(host) ? DEFAULT_HOST : host.trim().replaceFirst("(?i)^https?://", "").replaceAll("/+$", "");
        return "https://" + h + "/v1/chat/completions";
    }

    private static final MediaType JSON = MediaType.parse("application/json");

    private static final OkHttpClient CLIENT = CoreHTTPClient.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(100, TimeUnit.SECONDS)
            .build();

    static String call(Model target, String prompt) throws Exception {
        String apiKey = target.readApiKey();
        if (isBlank(apiKey) || isBlank(target.getModelName())) {
            throw LlmCallException.provider("openai entry needs a model and an apiKey");
        }
        // Only models from the Agents page carry a URL (llm_service_config entries have it stripped).
        String url = target.getParams().get(Model.PARAM_CHAT_COMPLETIONS_URL);
        if (isBlank(url)) {
            url = URL;
        } else {
            // a URL without a scheme gets https://; http:// is still refused
            url = Model.httpsUrl(url);
            if (url == null) throw LlmCallException.provider("chat completions URL must be https");
        }
        Request request = new Request.Builder()
                .url(url.trim())
                .post(RequestBody.create(buildRequest(target, prompt).toString(), JSON))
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
    // reasoning_effort is always "none", on every URL.
    static JSONObject buildRequest(Model target, String prompt) throws Exception {
        JSONObject request = new JSONObject()
                .put("model", target.getModelName())
                .put("store", false)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", prompt)))
                .put("reasoning_effort", "none");
        return request;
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
