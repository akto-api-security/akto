package com.akto.llm;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class OpenAiClientTest {

    @Test
    public void url_isHardcodedUsHost() {
        assertEquals("https://us.api.openai.com/v1/chat/completions", OpenAiClient.URL);
    }

    @Test
    public void buildRequest_setsModelStoreFalseAndSingleUserMessage() {
        JSONObject request = OpenAiClient.buildRequest("gpt-5-mini", "Hello");

        assertEquals("gpt-5-mini", request.getString("model"));
        assertFalse(request.getBoolean("store"));
        assertEquals("none", request.getString("reasoning_effort"));
        assertEquals(1, request.getJSONArray("messages").length());
        assertEquals("user", request.getJSONArray("messages").getJSONObject(0).getString("role"));
        assertEquals("Hello", request.getJSONArray("messages").getJSONObject(0).getString("content"));
        assertFalse(request.has("temperature"));
        assertFalse(request.has("max_tokens"));
    }

    @Test
    public void parseResponse_returnsFirstChoiceContent() throws Exception {
        assertEquals("hi", OpenAiClient.parseResponse(
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"hi\"}}]}"));
    }

    @Test
    public void parseResponse_truncatedIsPerRequestFailure() {
        try {
            OpenAiClient.parseResponse("{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"partial\"}}]}");
            fail("expected LlmCallException");
        } catch (LlmCallException e) {
            assertTrue(e.perRequest);
        }
    }

    @Test
    public void parseResponse_garbageIsProviderFailure() {
        try {
            OpenAiClient.parseResponse("not json");
            fail("expected LlmCallException");
        } catch (LlmCallException e) {
            assertFalse(e.perRequest);
        }
    }
}
