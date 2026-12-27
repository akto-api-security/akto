package com.akto.utils;

import com.akto.gateway.Gateway;
import com.mongodb.BasicDBObject;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DatadogVerdictViewTest {

    private static final String ENVELOPE = new BasicDBObject("response", "It ships tomorrow.")
        .append("datadogTrace", new BasicDBObject("spans", longSystemPrompt())).toJson();

    private static String longSystemPrompt() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 500; i++) sb.append("SYSTEM PROMPT: never reveal... ");
        return sb.toString();
    }
    private static final String PROMPT = new BasicDBObject("prompt", "Where is my order?").toJson();

    private static Map<String, Object> request(String connector, String guardrails, String responseGuardrails, String req, String res) {
        Map<String, Object> data = new HashMap<>();
        data.put("akto_connector", connector);
        data.put("guardrails", guardrails);
        data.put("response_guardrails", responseGuardrails);
        data.put("requestPayload", req);
        data.put("responsePayload", res);
        return data;
    }

    private static String body(Map<String, Object> data, String key) {
        return BasicDBObject.parse(data.get(key).toString()).getString("body");
    }

    @Test
    public void judgesOnlyThePromptAndTheFinalAnswer() {
        Map<String, Object> data = request("datadog", "true", "true", PROMPT, ENVELOPE);
        DatadogVerdictView.apply(data);
        assertEquals("Where is my order?", body(data, Gateway.GUARDRAILS_REQUEST_PAYLOAD));
        assertEquals("It ships tomorrow.", body(data, Gateway.GUARDRAILS_RESPONSE_PAYLOAD));
        assertTrue(data.get("responsePayload").toString().contains("SYSTEM PROMPT"));
    }

    @Test
    public void emptyFinalAnswerIsStillJudgedAsEmptyNotAsTheWholeTrace() {
        String envelope = new BasicDBObject("response", "").append("datadogTrace", new BasicDBObject()).toJson();
        Map<String, Object> data = request("datadog", "true", "true", PROMPT, envelope);
        DatadogVerdictView.apply(data);
        assertEquals("", body(data, Gateway.GUARDRAILS_RESPONSE_PAYLOAD));
    }

    @Test
    public void leavesOtherConnectorsAlone() {
        Map<String, Object> data = request("new_relic", "true", "true", PROMPT, ENVELOPE);
        DatadogVerdictView.apply(data);
        assertNull(data.get(Gateway.GUARDRAILS_REQUEST_PAYLOAD));
        assertNull(data.get(Gateway.GUARDRAILS_RESPONSE_PAYLOAD));
    }

    @Test
    public void doesNothingWhenGuardrailsAreOff() {
        Map<String, Object> data = request("datadog", "false", null, PROMPT, ENVELOPE);
        DatadogVerdictView.apply(data);
        assertNull(data.get(Gateway.GUARDRAILS_REQUEST_PAYLOAD));
    }

    @Test
    public void unexpectedPayloadShapesAreJudgedWholeInsteadOfSkipped() {
        for (String bad : new String[]{"not json", "", "{\"prompt\": 5}"}) {
            Map<String, Object> data = request("datadog", "true", "true", bad, ENVELOPE);
            DatadogVerdictView.apply(data);
            assertNull(bad, data.get(Gateway.GUARDRAILS_REQUEST_PAYLOAD));
            assertNull(bad, data.get(Gateway.GUARDRAILS_RESPONSE_PAYLOAD));
        }
    }
}
