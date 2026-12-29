package com.akto.utils.elasticsearch;

import com.akto.dto.HttpRequestParams;
import com.akto.dto.HttpResponseParams;
import com.akto.util.Constants;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentQueryRecordClaudeCodeTest {

    @Test
    void stopEventCarriesModelInTheExistingAgentLogsPayload() throws Exception {
        HttpRequestParams request = new HttpRequestParams();
        request.setUrl("/v1/messages");
        request.setPayload("{\"body\":\"Question\"}");
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("host", Collections.singletonList("device.ai-agent.claudecli"));
        headers.put("x-claude-hook", Collections.singletonList("Stop"));
        headers.put(Constants.AI_AGENT_HEADER_INSTALLER_SESSION_ID, Collections.singletonList("session-1"));
        headers.put(Constants.AI_AGENT_HEADER_INSTALLER_MESSAGE_ID, Collections.singletonList("turn-1"));
        request.setHeaders(headers);

        HttpResponseParams response = new HttpResponseParams();
        response.setRequestParams(request);
        JSONObject responseBody = new JSONObject()
                .put("body", "Answer")
                .put("model", "claude-sonnet-test")
                .put("models", Arrays.asList("claude-sonnet-test", "claude-haiku-test"));
        response.setPayload(responseBody.toString());

        AgentQueryRecord record = AgentQueryRecord.fromHttpResponseParams(response,
                Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT),
                Collections.emptyMap());
        Gson gson = new Gson();
        JsonObject wireRecord = gson.toJsonTree(record).getAsJsonObject();
        JSONObject storedBody = new JSONObject(wireRecord.get("responsePayload").getAsString());

        org.junit.jupiter.api.Assertions.assertNull(record.getDocId());
        String key = "0123456789abcdef0123456789abcdef";
        headers.put("x-akto-installer-usage_id", Collections.singletonList(key));
        Map<String, String> tags = Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT);
        AgentQueryRecord stop = AgentQueryRecord.fromHttpResponseParams(response, tags,
                Collections.emptyMap()).withPayloads(null, null, null);
        assertEquals("claude-stop:" + key, stop.getDocId());
        // Estimate: only the text in "body" is counted, until the real usage replaces it.
        assertEquals(1, stop.getInputTokens());  // "Question"
        assertEquals(1, stop.getOutputTokens()); // "Answer"
        assertEquals(Boolean.TRUE, stop.getTokensEstimated());
        headers.put("x-claude-hook", Collections.singletonList("TranscriptUsage"));
        // Both costs are what Claude Code itself recorded for these calls.
        String haiku = "\"model\":\"claude-haiku-5-5\",\"cacheReadTokens\":28658,\"cacheWriteTokens\":6144,\"cacheWrite1hTokens\":6144,";
        response.setPayload("{\"calls\":[{\"callId\":\"a\"," + haiku + "\"inputTokens\":2,\"outputTokens\":4},"
                + "{\"callId\":\"b\"," + haiku + "\"inputTokens\":1210,\"outputTokens\":20}]}");
        AgentQueryRecord usage = AgentQueryRecord.fromHttpResponseParams(response, tags,
                Collections.emptyMap()).withPayloads(null, null, null);
        assertEquals("claude-usage:" + key, usage.getDocId());
        assertEquals(Boolean.FALSE, usage.getTokensEstimated());
        assertEquals(2 + 1210, usage.getInputTokens());
        assertEquals(Integer.valueOf(2 * (28658 + 6144)), usage.getCachedInputTokens());
        assertEquals(24, usage.getOutputTokens());
        assertEquals(0.00151758 + 0.00164638, usage.getCostUsd(), 1e-9);
        assertEquals(0.00151758, new org.json.JSONArray(usage.getCalls()).getJSONObject(0).getDouble("costUsd"), 1e-9);
        assertEquals("{}", usage.getResponsePayload());
        assertEquals(Integer.valueOf(2 * 28658), usage.getCacheReadTokens());
        assertEquals(Integer.valueOf(2 * 6144), usage.getCacheWriteTokens());
        org.junit.jupiter.api.Assertions.assertNull(stop.getCacheReadTokens()); // an estimate has no cached part
        assertEquals(Boolean.FALSE, usage.getCostEstimated());

        // No real usage but a model: the estimated counts are priced, all input as uncached, and marked as an estimate.
        headers.put("x-claude-hook", Collections.singletonList("Other"));
        response.setPayload("{\"model\":\"claude-opus-5-5\",\"content\":\"" + new String(new char[400]).replace('\0', 'a') + "\"}");
        AgentQueryRecord estimated = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals(Boolean.TRUE, estimated.getTokensEstimated());
        assertEquals(Boolean.TRUE, estimated.getCostEstimated());
        assertEquals((estimated.getInputTokens() * 4 + estimated.getOutputTokens() * 20) / 1e6, estimated.getCostUsd(), 1e-12);
        // A prompt or tool row has only the session's model header: no estimated cost, the turn's reply carries the cost.
        headers.put("x-akto-installer-model", Collections.singletonList("claude-opus-5-5"));
        response.setPayload("{\"body\":\"tool output\"}");
        AgentQueryRecord toolRow = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals("claude-opus-5-5", new JSONObject(toolRow.getResponsePayload()).getString("model"));
        org.junit.jupiter.api.Assertions.assertNull(toolRow.getCostUsd());
        org.junit.jupiter.api.Assertions.assertNull(toolRow.getCostEstimated());
        headers.remove("x-akto-installer-model");
        response.setPayload("{\"model\":\"some-unpriced-model\",\"content\":\"hi\"}");
        AgentQueryRecord unpriced = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        org.junit.jupiter.api.Assertions.assertNull(unpriced.getCostUsd());
        org.junit.jupiter.api.Assertions.assertNull(unpriced.getCostEstimated());
        headers.put("x-claude-hook", Collections.singletonList("TranscriptUsage"));

        // A provider response that reports both counts is real usage, not an estimate.
        headers.put("x-claude-hook", Collections.singletonList("Other"));
        response.setPayload("{\"usage\":{\"input_tokens\":12,\"output_tokens\":3}}");
        AgentQueryRecord reported = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals(12, reported.getInputTokens());
        assertEquals(Boolean.FALSE, reported.getTokensEstimated());
        assertEquals(Integer.valueOf(0), reported.getCacheReadTokens());
        org.junit.jupiter.api.Assertions.assertNull(reported.getCostUsd()); // no model to price it with

        // Usage blocks: Anthropic counts cached input on top of input_tokens, OpenAI and Gemini inside it.
        response.setPayload("{\"model\":\"claude-opus-5-5\",\"usage\":{\"input_tokens\":100,\"cache_read_input_tokens\":1000,"
                + "\"cache_creation_input_tokens\":200,\"cache_creation\":{\"ephemeral_1h_input_tokens\":200},\"output_tokens\":10}}");
        AgentQueryRecord anthropic = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals(100, anthropic.getInputTokens());
        assertEquals(Integer.valueOf(1200), anthropic.getCachedInputTokens());
        assertEquals(Integer.valueOf(1000), anthropic.getCacheReadTokens());
        assertEquals(Integer.valueOf(200), anthropic.getCacheWriteTokens());
        // (100 + 200 x 2) x $4 + 1000 x $0.20 + 10 x $20, per million
        assertEquals((500 * 4 + 1000 * 0.20 + 10 * 20) / 1e6, anthropic.getCostUsd(), 1e-12);
        org.junit.jupiter.api.Assertions.assertNull(anthropic.getCalls());
        assertEquals(Boolean.FALSE, anthropic.getTokensEstimated());

        response.setPayload("{\"model\":\"gpt-6.3-astra\",\"usage\":{\"prompt_tokens\":14452,"
                + "\"prompt_tokens_details\":{\"cached_tokens\":11008},\"completion_tokens\":93}}");
        AgentQueryRecord openai = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals(3444, openai.getInputTokens());
        assertEquals(Integer.valueOf(11008), openai.getCachedInputTokens());
        assertEquals(Integer.valueOf(11008), openai.getCacheReadTokens());
        assertEquals((3444 * 8 + 11008 * 0.40 + 93 * 40) / 1e6, openai.getCostUsd(), 1e-12);

        response.setPayload("{\"model\":\"gpt-6.3-astra\",\"usage\":{\"input_tokens\":14452,"
                + "\"input_tokens_details\":{\"cached_tokens\":11008},\"output_tokens\":93}}"); // Responses API
        assertEquals(Integer.valueOf(11008),
                AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap()).getCacheReadTokens());

        response.setPayload("{\"modelVersion\":\"gemini-3.1-pro-preview\",\"usageMetadata\":{\"promptTokenCount\":5000,"
                + "\"cachedContentTokenCount\":4000,\"candidatesTokenCount\":50,\"thoughtsTokenCount\":150}}");
        AgentQueryRecord gemini = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals(1000, gemini.getInputTokens());
        assertEquals(Integer.valueOf(4000), gemini.getCachedInputTokens());
        assertEquals(200, gemini.getOutputTokens());
        assertEquals(Integer.valueOf(4000), gemini.getCacheReadTokens());
        assertEquals((1000 * 2 + 4000 * 0.20 + 200 * 12) / 1e6, gemini.getCostUsd(), 1e-12);

        response.setPayload("{\"usage\":{\"input_tokens\":12}}"); // output count missing
        assertEquals(Boolean.TRUE, AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap()).getTokensEstimated());

        // Haiku 5.5 costs 5x above 100K prompt tokens; fast mode costs 2x; an unknown model has no cost.
        assertEquals(0.05005, LlmUsage.parse(call("claude-haiku-5-5", "standard", 100_001, 20)).costUsd, 1e-4);
        assertEquals(0.0084, LlmUsage.parse(call("claude-opus-5-6", "fast", 1000, 10)).costUsd, 1e-9);
        assertEquals(0.0011, LlmUsage.parse(call("claude-haiku-4-5-20251001", "standard", 1000, 20)).costUsd, 1e-9);
        assertEquals(0.0011, LlmUsage.parse(call("claude-haiku-4.5", "standard", 1000, 20)).costUsd, 1e-9); // Copilot's spelling
        assertEquals(0.025, LlmUsage.parse("{\"calls\":[{\"callId\":\"a\",\"model\":\"grok-4.7\",\"nanoAiu\":2500000000,"
                + "\"inputTokens\":1,\"outputTokens\":1}]}").costUsd, 1e-9); // 2.5 GitHub AI credits
        // GPT above 272K and Gemini 3.1 Pro above 200K input tokens: 2x input, 1.5x output.
        assertEquals(1.00018, LlmUsage.parse(call("gemini-3.1-pro-preview", "standard", 250_000, 10)).costUsd, 1e-9);
        assertEquals(0.0084, LlmUsage.parse(call("gpt-6.3-astra", "standard", 1000, 10)).costUsd, 1e-9);
        assertEquals(4.8006, LlmUsage.parse(call("gpt-6.3-astra", "standard", 300_000, 10)).costUsd, 1e-9);
        org.junit.jupiter.api.Assertions.assertNull(LlmUsage.parse(call("other", "standard", 1, 1)).costUsd);
        // Models without a long-context price stay at the base price above 272K.
        assertEquals((300_000 * 1.25 + 10 * 10) / 1e6, LlmUsage.parse(call("gpt-5.1-codex", "standard", 300_000, 10)).costUsd, 1e-9);
        assertEquals((1000 * 0.20 + 10 * 1.25) / 1e6, LlmUsage.parse(call("gpt-5.4-nano", "standard", 1000, 10)).costUsd, 1e-12);
        assertEquals((300_000 * 30 * 2 + 10 * 180 * 1.5) / 1e6, LlmUsage.parse(call("gpt-5.4-pro", "standard", 300_000, 10)).costUsd, 1e-9);
        // Bedrock and Vertex spell Claude ids their own way; the price is the same model's.
        assertEquals(0.0011, LlmUsage.parse(call("us.anthropic.claude-haiku-4-5-20251001-v1:0", "standard", 1000, 20)).costUsd, 1e-9);
        assertEquals(0.0011, LlmUsage.parse(call("anthropic.claude-haiku-4-5-20251001-v1:0", "standard", 1000, 20)).costUsd, 1e-9);
        assertEquals(0.0011, LlmUsage.parse(call("claude-haiku-4-5@20251001", "standard", 1000, 20)).costUsd, 1e-9);
        // A cost the agent reported (Cowork's cost_usd) is used as is, even for a model we have no price for.
        assertEquals(0.021, LlmUsage.parse("{\"calls\":[{\"callId\":\"p1-1\",\"model\":\"other\",\"costUsd\":0.021,"
                + "\"inputTokens\":1,\"outputTokens\":1}]}").costUsd, 1e-12);
        org.junit.jupiter.api.Assertions.assertNull(LlmUsage.parse("{\"calls\":[\"not usage\"]}"));
        assertEquals("session-1", wireRecord.get("sessionIdentifier").getAsString());
        assertEquals("turn-1", wireRecord.get("traceId").getAsString());
        assertEquals("claude-sonnet-test", storedBody.getString("model"));
        assertEquals("claude-haiku-test", storedBody.getJSONArray("models").getString(1));
    }

    @Test
    void promptRowTakesTheSessionModelFromTheInstallerHeader() throws Exception {
        HttpRequestParams request = new HttpRequestParams();
        request.setUrl("/v1/messages");
        request.setPayload("{\"body\":\"Question\"}");
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("host", Collections.singletonList("device.ai-agent.claudecli"));
        headers.put("x-claude-hook", Collections.singletonList("UserPromptSubmit"));
        headers.put(Constants.AI_AGENT_HEADER_INSTALLER_SESSION_ID, Collections.singletonList("session-1"));
        headers.put("x-akto-installer-model", Collections.singletonList("claude-sonnet-5-5"));
        request.setHeaders(headers);
        HttpResponseParams response = new HttpResponseParams();
        response.setRequestParams(request);
        response.setPayload("{}");
        Map<String, String> tags = Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT);

        AgentQueryRecord prompt = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals("claude-sonnet-5-5", new JSONObject(prompt.getResponsePayload()).getString("model"));
        assertEquals(0, prompt.getOutputTokens()); // "{}", counted before the model was added
        assertEquals(1, prompt.getInputTokens()); // "Question"
        assertEquals(Boolean.TRUE, prompt.getTokensEstimated());

        // A model already in the payload (the Stop row's, from the transcript) is kept.
        response.setPayload("{\"body\":\"Answer\",\"model\":\"claude-opus-5-5\"}");
        AgentQueryRecord stop = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals("claude-opus-5-5", new JSONObject(stop.getResponsePayload()).getString("model"));
    }

    @Test
    void estimateCountsTokensAndFallsBackToLengthForVeryLargeText() {
        assertEquals(2, AgentQueryRecord.estimateTokens("hello world"));
        assertEquals(0, AgentQueryRecord.estimateTokens(""));
        AgentQueryRecord.estimateTokens("<|endoftext|>"); // special tokens in user text must not throw
        assertEquals(75_000, AgentQueryRecord.estimateTokens(String.join("", java.util.Collections.nCopies(300_000, "a"))));
    }

    private static String call(String model, String speed, int input, int output) {
        return "{\"calls\":[{\"callId\":\"a\",\"model\":\"" + model + "\",\"speed\":\"" + speed
                + "\",\"inputTokens\":" + input + ",\"outputTokens\":" + output + "}]}";
    }
}
