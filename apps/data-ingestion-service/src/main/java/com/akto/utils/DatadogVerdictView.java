package com.akto.utils;

import com.akto.gateway.Gateway;
import com.mongodb.BasicDBObject;

import java.util.Map;

/**
 * Limits what the guardrails judge for an imported Datadog trace to the run's prompt and final answer.
 *
 * The Datadog import sends the whole trace (every span, with its system prompts and tool output) as the
 * response payload so it can be stored. Judging that blob would flag the agent's own instructions on
 * every run, the same problem LitellmVerdictView solves for long LiteLLM conversations. Only the verdict
 * copies are narrowed (Gateway.GUARDRAILS_REQUEST_PAYLOAD / GUARDRAILS_RESPONSE_PAYLOAD); the full
 * payloads are still ingested.
 */
public final class DatadogVerdictView {

    static final String DATADOG_CONNECTOR = "datadog";

    private DatadogVerdictView() {}

    public static void apply(Map<String, Object> requestData) {
        if (!DATADOG_CONNECTOR.equalsIgnoreCase(asString(requestData.get("akto_connector")))) {
            return;
        }
        if (!"true".equalsIgnoreCase(asString(requestData.get("guardrails")))
            && !"true".equalsIgnoreCase(asString(requestData.get("response_guardrails")))) {
            return;
        }
        String prompt = field(asString(requestData.get("requestPayload")), "prompt");
        String response = field(asString(requestData.get("responsePayload")), "response");
        // If either payload is not the shape the import sends, judge everything as sent rather than judge nothing.
        if (prompt == null || response == null) {
            return;
        }
        requestData.put(Gateway.GUARDRAILS_REQUEST_PAYLOAD, new BasicDBObject("body", prompt).toJson());
        requestData.put(Gateway.GUARDRAILS_RESPONSE_PAYLOAD, new BasicDBObject("body", response).toJson());
    }

    private static String field(String json, String name) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            Object value = BasicDBObject.parse(json).get(name);
            return value instanceof String ? (String) value : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String asString(Object o) {
        return o != null ? o.toString() : null;
    }
}
