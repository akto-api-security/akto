package com.akto.action;

import com.akto.action.guardrail.ClaudeAdapter;
import com.akto.action.guardrail.GrokBotAdapter;
import com.akto.action.guardrail.ParsedRequest;
import com.mongodb.BasicDBObject;
import org.junit.Test;

import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class ProviderGuardrailActionTest {
    private final ProviderGuardrailAction action = new ProviderGuardrailAction();

    private BasicDBObject tags(ParsedRequest frame, ParsedRequest.ToolCall call) {
        Map<String, Object> input = frame.input == null ? Collections.singletonMap("body", frame.prompt) : frame.input;
        Map<String, Object> envelope = action.buildEnvelope(frame, call, input, "{}", "trace");
        assertEquals(frame.eventType, BasicDBObject.parse((String) envelope.get("metadata")).get("event_type"));
        return BasicDBObject.parse((String) envelope.get("tag"));
    }

    @Test
    public void tagsPromptAcrossProviders() {
        for (ClaudeAdapter adapter : new ClaudeAdapter[]{new ClaudeAdapter(), new GrokBotAdapter()}) {
            action.setProvider(adapter.name());
            ParsedRequest frame = adapter.parse(BasicDBObject.parse(
                    "{'type':'prompt','messages':[{'role':'user','content':'hello'}]}"));
            assertEquals("user_prompt", tags(frame, null).get("event_type"));
        }
    }

    @Test
    public void identifiesToolEventsEvenWithoutAStructuredCall() {
        action.setProvider("claude");
        ParsedRequest frame = new ParsedRequest();
        frame.eventType = "tool_call";
        frame.prompt = "tool invocation";
        assertEquals("tool_call", tags(frame, null).get("event_type"));

        ParsedRequest.ToolCall call = new ParsedRequest.ToolCall();
        call.name = "Read";
        assertEquals("tool_call", tags(frame, call).get("event_type"));

        // A prior step's tool call is ingested under a prompt frame.
        frame.eventType = "prompt";
        call.name = "mcp__docs__search";
        BasicDBObject mcp = tags(frame, call);
        assertEquals("tool_call", mcp.get("event_type"));
        assertEquals("docs", mcp.get("mcp_server_name"));
    }

    @Test
    public void completedStepUsesItsOwnRequestAndKeepsResponseSeparate() {
        action.setProvider("claude");
        ParsedRequest frame = new ClaudeAdapter().parse(BasicDBObject.parse(
                "{'type':'prompt','messages':[{'role':'user','content':'question'},"
                        + "{'role':'assistant','content':'answer'},"
                        + "{'role':'user','content':[{'type':'tool_result','content':'output'}]}]}"));
        Map<String, Object> step = action.buildEnvelope(frame, null, frame.step.request, "{\"text\":\"answer\"}", "trace");
        assertEquals("user_prompt", BasicDBObject.parse((String) step.get("tag")).get("event_type"));
        assertEquals("question", BasicDBObject.parse((String) step.get("requestPayload")).get("text"));
        assertEquals("answer", BasicDBObject.parse((String) step.get("responsePayload")).get("text"));
        assertFalse(tags(frame, null).containsKey("event_type"));
    }

    @Test
    public void toolResultsAreNotUserPrompts() {
        action.setProvider("claude");
        for (String extra : new String[]{"", ",{'type':'text','text':'summarize'}"}) {
            ParsedRequest frame = new ClaudeAdapter().parse(BasicDBObject.parse(
                    "{'type':'prompt','messages':[{'role':'user','content':["
                            + "{'type':'tool_result','content':'external output'}" + extra + "]}]}"));
            assertFalse(tags(frame, null).containsKey("event_type"));
        }
    }
}
