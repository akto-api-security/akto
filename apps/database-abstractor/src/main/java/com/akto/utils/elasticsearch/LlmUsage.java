package com.akto.utils.elasticsearch;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The model calls of one turn, as sent by a CLI hook in the response payload:
 * {"calls":[{"callId","model","speed","inputTokens","cacheReadTokens","cacheWriteTokens","cacheWrite1hTokens","outputTokens","nanoAiu","costUsd"}]}
 * nanoAiu is what GitHub charged for a Copilot call, when known. costUsd is the call's cost as the agent itself
 * reported it (Cowork's OTel cost_usd), when known; either one is used instead of the price table. inputTokens is the uncached input only, and cachedInputTokens (cache reads and writes) is kept apart. The totals here follow the same split.
 * A provider response's own usage block is read the same way when there are no calls (see fromUsageBlock).
 */
final class LlmUsage {

    // USD per million tokens: input, cache read, output. Cache writes cost 1.25x input (5 minutes) or 2x (1 hour).
    // Source: https://platform.claude.com/docs/en/about-claude/pricing
    private static final Map<String, double[]> PRICES = new HashMap<>();
    static {
        PRICES.put("claude-fable-5-2",  new double[]{8, 0.20, 40});
        PRICES.put("claude-mythos-5-2", new double[]{8, 0.20, 40});
        PRICES.put("claude-fable-5-1",  new double[]{10, 0.25, 50});
        PRICES.put("claude-mythos-5-1", new double[]{10, 0.25, 50});
        PRICES.put("claude-fable-5",    new double[]{10, 1, 50});
        PRICES.put("claude-mythos-5",   new double[]{10, 1, 50});
        PRICES.put("claude-opus-5-6",   new double[]{4, 0.20, 20});
        PRICES.put("claude-opus-5-5",   new double[]{4, 0.20, 20});
        PRICES.put("claude-opus-5",     new double[]{5, 0.50, 25});
        PRICES.put("claude-opus-4-8",   new double[]{5, 0.50, 25});
        PRICES.put("claude-opus-4-7",   new double[]{5, 0.50, 25});
        PRICES.put("claude-opus-4-6",   new double[]{5, 0.50, 25});
        PRICES.put("claude-opus-4-5",   new double[]{5, 0.50, 25});
        PRICES.put("claude-sonnet-5-6", new double[]{2, 0.10, 10});
        PRICES.put("claude-sonnet-5-5", new double[]{2, 0.10, 10});
        PRICES.put("claude-sonnet-5",   new double[]{2, 0.20, 10});
        PRICES.put("claude-sonnet-4-6", new double[]{3, 0.30, 15});
        PRICES.put("claude-sonnet-4-5", new double[]{3, 0.30, 15});
        // Retired on the Claude API but still served on Bedrock or Google Cloud, so traffic can still name them.
        PRICES.put("claude-opus-4-1",   new double[]{15, 1.50, 75});
        PRICES.put("claude-opus-4",     new double[]{15, 1.50, 75});
        PRICES.put("claude-sonnet-4",   new double[]{3, 0.30, 15});
        PRICES.put("claude-haiku-5-5",  new double[]{0.10, 0.01, 0.50});
        PRICES.put("claude-haiku-4-5",  new double[]{1, 0.10, 5});
        // Source: https://developers.openai.com/api/docs/pricing
        PRICES.put("gpt-6.3-astra",   new double[]{8, 0.40, 40});
        PRICES.put("gpt-6.2-astra",   new double[]{8, 0.40, 40});
        PRICES.put("gpt-6-astra",     new double[]{10, 1, 50});
        PRICES.put("gpt-6.2-sol",     new double[]{2, 0.10, 10});
        PRICES.put("gpt-6.1-sol",     new double[]{2, 0.10, 10});
        PRICES.put("gpt-6-sol",       new double[]{2, 0.20, 10});
        PRICES.put("gpt-6.1-terra",   new double[]{1, 0.05, 5});
        PRICES.put("gpt-6-luna",      new double[]{0.10, 0.01, 0.50});
        PRICES.put("gpt-5.6-sol",     new double[]{5, 0.50, 30});
        PRICES.put("gpt-5.6-terra",   new double[]{2, 0.20, 12});
        PRICES.put("gpt-5.6-luna",    new double[]{0.20, 0.02, 1.20});
        PRICES.put("gpt-5.5",         new double[]{5, 0.50, 30});
        PRICES.put("gpt-5.5-pro",     new double[]{30, 30, 180}); // no cached-input price: pro models do not cache
        PRICES.put("gpt-5.4",         new double[]{2.50, 0.25, 15});
        PRICES.put("gpt-5.4-pro",     new double[]{30, 30, 180});
        PRICES.put("gpt-5.4-mini",    new double[]{0.75, 0.075, 4.50});
        PRICES.put("gpt-5.4-nano",    new double[]{0.20, 0.02, 1.25});
        PRICES.put("gpt-5.3-codex",   new double[]{1.75, 0.175, 14});
        PRICES.put("gpt-5.2",         new double[]{1.75, 0.175, 14});
        PRICES.put("gpt-5.2-pro",     new double[]{21, 21, 168});
        PRICES.put("gpt-5.1",         new double[]{1.25, 0.125, 10});
        PRICES.put("gpt-5.1-codex",   new double[]{1.25, 0.125, 10}); // no longer listed; it was priced as gpt-5.1
        PRICES.put("gpt-4.1",         new double[]{2, 0.50, 8});
        PRICES.put("gpt-4.1-mini",    new double[]{0.40, 0.10, 1.60});
        PRICES.put("gpt-4o",          new double[]{2.50, 1.25, 10});
        PRICES.put("gpt-4o-mini",     new double[]{0.15, 0.075, 0.60});
        // Source: https://aistudio.google.com/docs/pricing (3.8 and 3.6 Flash: prices from January 1, 2027)
        PRICES.put("gemini-4-carbon", new double[]{4, 0.20, 20});
        PRICES.put("gemini-4-neon", new double[]{3, 0.15, 15});
        PRICES.put("gemini-4-hydrogen", new double[]{1.50, 0.075, 7.50});
        PRICES.put("gemini-helium", new double[]{1.50, 0.075, 7.50});
        PRICES.put("gemini-3.8-flash", new double[]{1.50, 0.15, 7.50});
        PRICES.put("gemini-3.6-flash", new double[]{1.50, 0.15, 7.50});
        PRICES.put("gemini-3.5-flash-lite", new double[]{0.30, 0.03, 2.50});
        PRICES.put("gemini-3.1-pro-preview", new double[]{2, 0.20, 12});
        PRICES.put("gemini-3.1-pro-preview-customtools", new double[]{2, 0.20, 12});
        PRICES.put("gemini-3.1-flash-lite", new double[]{0.25, 0.025, 1.50});
        PRICES.put("gemini-3-flash-preview", new double[]{0.50, 0.05, 3});
        PRICES.put("gemini-2.5-flash-lite", new double[]{0.10, 0.01, 0.40});
        // Vertex AI only; the Gemini API now routes these two to newer models.
        // Source: https://cloud.google.com/vertex-ai/generative-ai/pricing
        PRICES.put("gemini-2.5-pro", new double[]{1.25, 0.125, 10});
        PRICES.put("gemini-2.5-flash", new double[]{0.30, 0.03, 2.50});
    }
    // OpenAI models the pricing page lists without a long-context (over 272K input) price.
    private static final Set<String> NO_LONG_RATE = new HashSet<>(Arrays.asList(
            "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.3-codex", "gpt-5.2", "gpt-5.2-pro", "gpt-5.1", "gpt-5.1-codex",
            "gpt-4.1", "gpt-4.1-mini", "gpt-4o", "gpt-4o-mini"));

    final String calls; // null when read from a provider's usage block
    final int inputTokens; // uncached input only
    final int outputTokens;
    final int cacheReadTokens; // not in inputTokens
    final int cacheWriteTokens; // not in inputTokens
    final Double costUsd; // null when the price of any call is unknown

    private LlmUsage(String calls, long inputTokens, long outputTokens, long cacheReadTokens, long cacheWriteTokens,
                     Double costUsd) {
        this.calls = calls;
        this.inputTokens = toInt(inputTokens);
        this.outputTokens = toInt(outputTokens);
        this.cacheReadTokens = toInt(cacheReadTokens);
        this.cacheWriteTokens = toInt(cacheWriteTokens);
        this.costUsd = costUsd;
    }

    /** Cached input (cache reads and writes), kept apart from inputTokens. */
    int cachedInputTokens() {
        return toInt((long) cacheReadTokens + cacheWriteTokens);
    }

    private static int toInt(long value) {
        return (int) Math.max(0, Math.min(value, Integer.MAX_VALUE));
    }

    /** Null when the payload carries no model calls. */
    static LlmUsage parse(String payload) {
        if (payload == null || !payload.contains("\"calls\"")) return null;
        try {
            JSONArray calls = new JSONObject(payload).getJSONArray("calls");
            if (calls.length() == 0) return null;
            JSONArray priced = new JSONArray();
            long totalInput = 0, totalOutput = 0, totalCacheRead = 0, totalCacheWrite = 0;
            Double totalCost = 0d;
            for (int i = 0; i < calls.length(); i++) {
                JSONObject call = calls.getJSONObject(i);
                String model = call.getString("model");
                long input = Math.max(0, call.getLong("inputTokens"));
                long cacheRead = Math.max(0, call.optLong("cacheReadTokens"));
                long cacheWrite = Math.max(0, call.optLong("cacheWriteTokens"));
                long cacheWrite1h = Math.max(0, call.optLong("cacheWrite1hTokens"));
                long output = Math.max(0, call.getLong("outputTokens"));
                long nanoAiu = call.optLong("nanoAiu"); // 1e9 = 1 GitHub AI credit = $0.01
                double reported = call.optDouble("costUsd", Double.NaN);
                Double cost = nanoAiu > 0 ? Double.valueOf(nanoAiu / 1e11)
                        : reported >= 0 ? Double.valueOf(reported)
                        : cost(model, "fast".equals(call.optString("speed")), input, cacheRead, cacheWrite, cacheWrite1h, output);

                JSONObject out = new JSONObject()
                        .put("callId", call.getString("callId"))
                        .put("model", model)
                        .put("inputTokens", input)
                        .put("cacheReadTokens", cacheRead)
                        .put("cacheWriteTokens", cacheWrite)
                        .put("outputTokens", output);
                if (cost != null) out.put("costUsd", cost.doubleValue());
                priced.put(out);
                totalInput += input;
                totalOutput += output;
                totalCacheRead += cacheRead;
                totalCacheWrite += cacheWrite;
                totalCost = totalCost == null || cost == null ? null : totalCost + cost;
            }
            return new LlmUsage(priced.toString(), totalInput, totalOutput, totalCacheRead, totalCacheWrite, totalCost);
        } catch (JSONException e) {
            return null;
        }
    }

    /**
     * The usage block of a provider response, priced with the response's model (else fallbackModel).
     * Null unless it reports both input and output counts. Reads the three shapes:
     * Anthropic usage {input_tokens (uncached), cache_read_input_tokens, cache_creation_input_tokens, output_tokens},
     * OpenAI usage {prompt_tokens or input_tokens (cached included), prompt_/input_tokens_details.cached_tokens,
     * completion_tokens or output_tokens}, Gemini usageMetadata {promptTokenCount (cached included),
     * cachedContentTokenCount, candidatesTokenCount, thoughtsTokenCount}.
     */
    static LlmUsage fromUsageBlock(String payload, String fallbackModel) {
        if (payload == null || !(payload.contains("\"usage\"") || payload.contains("\"usageMetadata\""))) return null;
        try {
            JSONObject obj = new JSONObject(payload);
            String model = obj.optString("model", obj.optString("modelVersion", ""));
            if (model.isEmpty()) model = fallbackModel;
            long input, cacheRead = 0, cacheWrite = 0, cacheWrite1h = 0, output;
            JSONObject usage = obj.optJSONObject("usage");
            JSONObject gemini = obj.optJSONObject("usageMetadata");
            if (usage != null) {
                output = usage.optLong("output_tokens", usage.optLong("completion_tokens", -1));
                if (usage.has("prompt_tokens") || usage.has("input_tokens_details")) {
                    // OpenAI: the input count includes the cached part.
                    long all = usage.optLong("prompt_tokens", usage.optLong("input_tokens", -1));
                    JSONObject details = usage.optJSONObject(usage.has("prompt_tokens") ? "prompt_tokens_details" : "input_tokens_details");
                    cacheRead = details != null ? details.optLong("cached_tokens", 0) : 0;
                    input = all < 0 ? -1 : all - cacheRead;
                } else {
                    // Anthropic: the cached parts come on top of input_tokens.
                    input = usage.optLong("input_tokens", -1);
                    cacheRead = usage.optLong("cache_read_input_tokens", 0);
                    cacheWrite = usage.optLong("cache_creation_input_tokens", 0);
                    JSONObject creation = usage.optJSONObject("cache_creation");
                    cacheWrite1h = creation != null ? creation.optLong("ephemeral_1h_input_tokens", 0) : 0;
                }
            } else if (gemini != null) {
                long all = gemini.optLong("promptTokenCount", -1);
                cacheRead = gemini.optLong("cachedContentTokenCount", 0);
                input = all < 0 ? -1 : all - cacheRead;
                long candidates = gemini.optLong("candidatesTokenCount", -1);
                output = candidates < 0 ? -1 : candidates + gemini.optLong("thoughtsTokenCount", 0);
            } else {
                return null;
            }
            if (input < 0 || output < 0 || cacheRead < 0 || cacheWrite < 0 || cacheWrite1h < 0) return null;
            Double cost = model == null || model.isEmpty() ? null
                    : cost(model, false, input, cacheRead, cacheWrite, cacheWrite1h, output);
            return new LlmUsage(null, input, output, cacheRead, cacheWrite, cost);
        } catch (JSONException e) {
            return null;
        }
    }

    /**
     * Cost of estimated token counts: no cache split is known, so all input is priced as uncached. Agents resend
     * their context with every call, so this is usually well under the real cost. Null for an unknown model.
     */
    static Double estimatedCost(String model, long inputTokens, long outputTokens) {
        return cost(model, false, Math.max(0, inputTokens), 0, 0, 0, Math.max(0, outputTokens));
    }

    private static Double cost(String model, boolean fast, long input, long cacheRead, long cacheWrite,
                               long cacheWrite1h, long output) {
        // Bedrock writes us.anthropic.claude-sonnet-4-5-20250929-v1:0, Vertex claude-sonnet-4-5@20250929.
        model = model.replaceFirst("^(?:[a-z]{2,6}\\.)?anthropic\\.", "").replaceFirst("-v\\d+(?::\\d+)?$", "")
                .replaceFirst("@\\d{8}$", "");
        if (model.startsWith("claude-")) model = model.replace('.', '-'); // Copilot writes claude-opus-4.8
        model = model.replaceFirst("-(?:\\d{8}|\\d{4}-\\d{2}-\\d{2})$", ""); // release date: Claude 20251001, OpenAI 2026-03-05
        double[] price = PRICES.get(model);
        if (price == null) return null;
        double multiplier = fast ? 2 : 1;
        if (model.startsWith("claude-haiku-5-5") && input + cacheRead + cacheWrite > 100_000) multiplier = 5;
        long prompt = input + cacheRead + cacheWrite;
        boolean longPrompt = model.startsWith("gpt-") && !NO_LONG_RATE.contains(model) && prompt > 272_000
                || (model.startsWith("gemini-3.1-pro") || model.equals("gemini-2.5-pro")) && prompt > 200_000; // 2x input, 1.5x output
        double writes = (cacheWrite - cacheWrite1h) * 1.25 + cacheWrite1h * 2;
        return multiplier * (((input + writes) * price[0] + cacheRead * price[1]) * (longPrompt ? 2 : 1)
                + output * price[2] * (longPrompt ? 1.5 : 1)) / 1_000_000;
    }
}
