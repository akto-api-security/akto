package com.akto.utils.elasticsearch;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Works out the token counts and cost of a record from its payloads. Done here, on the way to Elasticsearch,
 * so that mini-runtime does not parse payloads while ingesting traffic.
 */
final class AgentUsage {
    private static final Encoding TOKENIZER = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE);
    private static final int MAX_TOKENIZED_CHARS = 200_000;

    private AgentUsage() {}

    /** Fills in the usage fields. A record without a usageKind (older mini-runtime, imported trace) keeps its own. */
    static void resolve(AgentQueryRecord record) {
        if (record.getUsageKind() == null) return;
        boolean fromHook = "HOOK".equals(record.getUsageKind());
        String request = record.getQueryPayload();
        String response = record.getResponsePayload();

        LlmUsage usage = fromHook ? LlmUsage.parse(response) : null;
        if (usage != null) {
            response = withoutCalls(response);
        } else {
            // A provider response's own usage block: real counts, cached parts and a cost from the price table.
            usage = LlmUsage.fromUsageBlock(response, fromHook ? record.getSessionModel() : null);
        }
        if (usage != null) {
            record.setInputTokens(usage.inputTokens);
            record.setOutputTokens(usage.outputTokens);
            record.setCachedInputTokens(usage.cachedInputTokens());
            record.setCalls(usage.calls);
            record.setCostUsd(usage.costUsd);
            record.setCostEstimated(usage.costUsd != null ? Boolean.FALSE : null);
            record.setTokensEstimated(false);
        } else {
            int reportedInput = parseUsageTokens(response, true);
            int reportedOutput = parseUsageTokens(response, false);
            record.setInputTokens(reportedInput >= 0 ? reportedInput : estimateTokens(textOf(request)));
            record.setOutputTokens(reportedOutput >= 0 ? reportedOutput : estimateTokens(textOf(response)));
            record.setTokensEstimated(reportedInput < 0 || reportedOutput < 0);
            // Price the estimate only on a model reply, which names its model: a hook's prompt and tool rows
            // have just the session's model, and pricing them too would count the turn twice.
            String model = modelOf(response);
            if (model == null && !fromHook) model = modelOf(request); // proxy traffic: one row per call
            Double cost = model == null ? null
                    : LlmUsage.estimatedCost(model.trim(), record.getInputTokens(), record.getOutputTokens());
            record.setCostUsd(cost);
            record.setCostEstimated(cost != null ? Boolean.TRUE : null);
        }
        // Added after counting, so it does not inflate the estimate.
        record.setResponsePayload(fromHook ? withModel(response, record.getSessionModel()) : response);
    }

    private static String withoutCalls(String payload) {
        try {
            JSONObject obj = new JSONObject(payload);
            obj.remove("calls");
            return obj.toString();
        } catch (JSONException e) {
            return payload;
        }
    }

    /** Sets responsePayload.model when the payload has none; a real value is never replaced. */
    private static String withModel(String payload, String model) {
        if (isBlankModel(model) || payload == null || payload.trim().isEmpty()) return payload;
        try {
            JSONObject obj = new JSONObject(payload);
            if (!obj.optString("model", "").isEmpty()) return payload;
            return obj.put("model", model.trim()).toString();
        } catch (JSONException e) {
            return payload;
        }
    }

    /** The top-level "model" of a JSON payload, else null. */
    private static String modelOf(String payload) {
        if (payload == null || !payload.contains("\"model\"")) return null;
        try {
            String model = new JSONObject(payload).optString("model", "");
            return isBlankModel(model) ? null : model;
        } catch (JSONException e) {
            return null;
        }
    }

    /** The Bedrock log processor's placeholder for a model it could not resolve is not a model. */
    private static boolean isBlankModel(String model) {
        return model == null || model.trim().isEmpty() || "unknown-model".equals(model.trim());
    }

    /**
     * Counts with OpenAI's tokenizer (close for other models). It sees visible text only, so it is under what
     * was really used. Very large text (tool output) is not worth tokenizing: about 4 characters a token there.
     */
    static int estimateTokens(String text) {
        return text.length() > MAX_TOKENIZED_CHARS ? text.length() / 4 : TOKENIZER.countTokensOrdinary(text);
    }

    /** Hooks wrap the text as {"body": ...}; anything else is counted whole. */
    private static String textOf(String payload) {
        if (payload == null || payload.trim().equals("{}")) return "";
        try {
            Object body = new JSONObject(payload).opt("body");
            return body == null ? payload : body.toString();
        } catch (JSONException e) {
            return payload;
        }
    }

    /** One reported count, for a response that has only one of the two. -1 when absent. */
    private static int parseUsageTokens(String json, boolean input) {
        if (json == null || json.isEmpty()) return -1;
        try {
            JSONObject obj = new JSONObject(json);
            if (obj.has("usage")) {
                int fromUsage = readTokenField(obj.getJSONObject("usage"), input);
                if (fromUsage >= 0) return fromUsage;
            }
            return readTokenField(obj, input);
        } catch (JSONException e) {
            return -1;
        }
    }

    private static int readTokenField(JSONObject obj, boolean input) throws JSONException {
        String name = input ? "input_tokens" : "output_tokens";
        if (obj.has(name)) return obj.getInt(name);
        name = input ? "prompt_tokens" : "completion_tokens";
        return obj.has(name) ? obj.getInt(name) : -1;
    }
}
