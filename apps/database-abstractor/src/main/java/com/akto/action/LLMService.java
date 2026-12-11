package com.akto.action;

import com.akto.llm.AnthropicMessagesClient;
import com.akto.llm.LlmCallException;
import com.akto.llm.LlmServiceChains;
import com.akto.llm.ModelTier;
import com.akto.llm.OpenAiClient;
import com.akto.llm.ServiceKey;
import com.akto.dao.agents.AgentModelDao;
import com.akto.dao.context.Context;
import com.akto.dto.agents.Model;
import com.akto.dto.type.URLMethods.Method;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.http_util.CoreHTTPClient;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.collections.MapUtils;

/**
 * Shared LLM invocation logic consumed by LLMAction and SkillValidationAction.
 */
public class LLMService {

    private static final LoggerMaker logger = new LoggerMaker(LLMService.class, LogDb.DB_ABS);
    private static final Gson gson = new Gson();
    private static final OkHttpClient client = CoreHTTPClient.client.newBuilder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build();

    private static final String AZURE_OPENAI_HOST = System.getenv().getOrDefault("AZURE_OPENAI_HOST", "");
    private static final String AZURE_OPENAI_API_KEY = System.getenv().getOrDefault("AZURE_OPENAI_API_KEY", "");

    /**
     * Key {@link #callLLM} adds to its response when Akto's chain answered: which model did, as
     * {@link LlmServiceChains#modelId}. Absent when the account's own model answered.
     */
    public static final String SERVED_BY = "servedBy";

    private LLMService() {}

    /**
     * Calls an LLM for the given service with the given OpenAI-chat-completions-shaped payload
     * ({@code messages}, {@code max_tokens}, {@code temperature}, ...) and returns a response Map
     * shaped the same way ({@code choices[0].message.content}), regardless of which provider actually
     * served it. The Azure dispatch forwards {@code llmPayload} (and whatever {@code max_tokens} the
     * caller put in it) unchanged, as it always has; the Anthropic dispatch has no payload to read a
     * token budget from (its request shape has no such field), so it uses
     * {@code serviceKey.getMaxTokens()} instead.
     *
     * <p>Resolution order, all through {@link LlmServiceChains} (circuit breaker across entries):
     * <ol>
     *   <li>The account's own model in {@link AgentModelDao} saved under the service key's category
     *       ({@link LlmServiceChains#categoryOf}: insights-analysis / guardrails).</li>
     *   <li>Otherwise the llm_service_config chain whose _id is the service key: its OPENAI entries if
     *       any, else its ANTHROPIC entries, then its Azure entries.</li>
     *   <li>Either way, the env-configured Azure {@code tier} as the backup.</li>
     * </ol>
     *
     * @throws Exception if the request fails or the response cannot be parsed
     */
    public static Map<String, Object> callLLM(Map<String, Object> llmPayload, ServiceKey serviceKey, ModelTier tier) throws Exception {
        if (llmPayload == null || llmPayload.isEmpty()) {
            throw new IllegalArgumentException("LLM payload is empty or null");
        }

        // The chain returns the first non-blank answer, so the last entry to give one is the one that answered.
        String[] servedBy = new String[1];
        String content = LlmServiceChains.call(serviceKey.getKey(), tier, target -> {
            String answer = dispatch(target, llmPayload, serviceKey.getMaxTokens());
            if (answer != null && !answer.trim().isEmpty() && !LlmServiceChains.isAccountModel(target)) {
                servedBy[0] = LlmServiceChains.modelId(target);
            }
            return answer;
        });
        Map<String, Object> response = wrapAsChoices(content);
        if (response != null && servedBy[0] != null) response.put(SERVED_BY, servedBy[0]);
        return response;
    }

    /**
     * True when the current account has its own model for this service's category, which
     * {@link #callLLM} then calls ahead of Akto's chain. Replies shared across accounts must not come
     * from or go to such a model.
     */
    public static boolean hasAccountModel(ServiceKey serviceKey) {
        return LlmServiceChains.accountModelFor(Context.accountId.get(),
                LlmServiceChains.categoryOf(serviceKey.getKey())) != null;
    }

    /**
     * V3: a plain prompt in, plain content out — no OpenAI-shaped payload for the caller to build,
     * no choices/message wrapper in the response. Builds the one-message payload internally from
     * {@code serviceKey}'s own temperature/max_tokens (the caller has no say over either). Unlike
     * {@link #callLLM}, never wraps the chain path's result into {@code choices} shape just to
     * unwrap it again here — the chain already returns a plain string, so that's returned directly.
     *
     * @throws Exception if the request fails or the response cannot be parsed
     */
    public static String callLLMSimple(String prompt, ServiceKey serviceKey, ModelTier tier) throws Exception {
        Map<String, Object> message = new HashMap<>();
        message.put("role", "user");
        message.put("content", prompt);
        Map<String, Object> payload = new HashMap<>();
        payload.put("messages", Collections.singletonList(message));
        payload.put("temperature", serviceKey.getTemperature());
        payload.put("max_tokens", serviceKey.getMaxTokens());

        return LlmServiceChains.call(serviceKey.getKey(), tier, target -> dispatch(target, payload, serviceKey.getMaxTokens()));
    }

    private static String dispatch(Model target, Map<String, Object> llmPayload, int maxTokens) throws Exception {
        switch (target.getType()) {
            case ANTHROPIC:
                return AnthropicMessagesClient.call(target, extractPrompt(llmPayload), maxTokens);
            case OPENAI:
                return OpenAiClient.call(target, extractPrompt(llmPayload));
            case AZURE_OPENAI:
                return callAzureTier(target, llmPayload);
            default:
                throw LlmCallException.provider("unsupported provider " + target.getType());
        }
    }

    // AnthropicMessagesClient.call takes a plain prompt (same as master's version); every caller of
    // this class builds llmPayload with exactly one user message, so that's the prompt.
    @SuppressWarnings("unchecked")
    // package-private (not private) so LLMServiceTest can exercise it directly
    static String extractPrompt(Map<String, Object> llmPayload) {
        Object rawMessages = llmPayload.get("messages");
        if (!(rawMessages instanceof List) || ((List<?>) rawMessages).isEmpty()) {
            throw new IllegalArgumentException("llmPayload has no messages");
        }
        Object firstMessage = ((List<?>) rawMessages).get(0);
        if (!(firstMessage instanceof Map)) {
            throw new IllegalArgumentException("llmPayload message is not an object");
        }
        Object content = ((Map<String, Object>) firstMessage).get("content");
        return content == null ? null : content.toString();
    }

    // The caller's own env-tier Azure deployment — used both as the sole default chain entry and for
    // any admin-configured AZURE_OPENAI chain entry. Returns just the extracted content string (not
    // the raw map) so it fits LlmServiceChains' Call contract; null signals a failed attempt so the
    // circuit breaker can skip this entry for a while.
    private static String callAzureTier(Model target, Map<String, Object> llmPayload) {
        ModelTier tier = LlmServiceChains.tierOf(target);
        if (tier == null) return null;
        try {
            String endpoint = tier.buildAzureOpenAIUrl(AZURE_OPENAI_HOST);
            Map<String, String> headers = new HashMap<>();
            headers.put("api-key", AZURE_OPENAI_API_KEY);
            headers.put("authorization", AZURE_OPENAI_API_KEY);
            Map<String, Object> raw = executeRequest(endpoint, headers, null, llmPayload);
            return extractContent(raw);
        } catch (Exception e) {
            logger.error("Azure tier call failed: " + e.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    // package-private (not private) so LLMServiceTest can exercise it directly
    static String extractContent(Map<String, Object> raw) {
        if (raw == null) return null;
        Object choicesObj = raw.get("choices");
        if (!(choicesObj instanceof List) || ((List<?>) choicesObj).isEmpty()) return null;
        Object firstChoice = ((List<?>) choicesObj).get(0);
        if (!(firstChoice instanceof Map)) return null;
        Object messageObj = ((Map<String, Object>) firstChoice).get("message");
        if (!(messageObj instanceof Map)) return null;
        Object content = ((Map<String, Object>) messageObj).get("content");
        return content == null ? null : content.toString();
    }

    // package-private (not private) so LLMServiceTest can exercise it directly
    static Map<String, Object> wrapAsChoices(String content) {
        if (content == null) return null;
        Map<String, Object> message = new HashMap<>();
        message.put("role", "assistant");
        message.put("content", content);
        Map<String, Object> choice = new HashMap<>();
        choice.put("message", message);
        Map<String, Object> response = new HashMap<>();
        response.put("choices", Collections.singletonList(choice));
        return response;
    }

    private static Map<String, Object> executeRequest(String endpoint, Map<String, String> extraHeaders,
                                                       String modelName, Map<String, Object> llmPayload) throws Exception {
        Map<String, Object> payloadMap = new LinkedHashMap<>(llmPayload);
        if (modelName != null && !modelName.isEmpty()) {
            payloadMap.put("model", modelName);
        }
        String payloadJson = gson.toJson(payloadMap);
        RequestBody body = RequestBody.create(payloadJson, MediaType.parse("application/json"));

        Request.Builder builder = new Request.Builder()
                .url(endpoint)
                .method(Method.POST.name(), body)
                .addHeader("Content-Type", "application/json");

        if (MapUtils.isNotEmpty(extraHeaders)) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                builder.addHeader(e.getKey(), e.getValue());
            }
        }

        try (Response response = client.newCall(builder.build()).execute()) {
            if (!response.isSuccessful()) {
                String errBody = response.body() != null ? response.body().string() : "null";
                throw new RuntimeException("LLM request failed: status=" + response.code() + " body=" + errBody);
            }
            ResponseBody responseBody = response.body();
            if (responseBody == null) throw new RuntimeException("LLM response body is null");
            String raw = responseBody.string();
            Map<String, Object> result = gson.fromJson(raw, new TypeToken<Map<String, Object>>(){}.getType());
            logger.debug("LLM response: {}", result);
            return result;
        }
    }
}
