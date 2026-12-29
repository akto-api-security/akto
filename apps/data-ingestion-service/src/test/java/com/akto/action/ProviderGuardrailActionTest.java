package com.akto.action;

import com.akto.action.guardrail.ClaudeAdapter;
import com.akto.action.guardrail.GrokBotAdapter;
import com.akto.action.guardrail.ParsedRequest;
import com.mongodb.BasicDBObject;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;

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

    private BasicDBObject metadata(ParsedRequest frame, ParsedRequest.ToolCall call, Map<String, Object> payload) {
        return BasicDBObject.parse((String) action.buildEnvelope(frame, call, payload, "{}", "trace").get("metadata"));
    }

    private static final String FIRST_ASK = "{'role':'user','content':[{'type':'text','text':'list PRs'}]}";
    private static final String TOOL_USE = "{'role':'assistant','content':[{'type':'tool_use','id':'t1',"
            + "'tool_name':'Bash','input':{'command':'gh pr list'}}]}";

    private static ParsedRequest frame(String type, String... messages) {
        return new ClaudeAdapter().parse(BasicDBObject.parse(
                "{'type':'" + type + "','messages':[" + String.join(",", messages) + "]}"));
    }

    @Test
    public void detectionCanTieACallAndItsResultToTheAsk() {
        action.setProvider("claude");
        ParsedRequest ask = frame("prompt", FIRST_ASK);
        ParsedRequest proposal = frame("tool_call", FIRST_ASK, TOOL_USE);
        ParsedRequest results = frame("prompt", FIRST_ASK, TOOL_USE, "{'role':'user','content':[{'type':'tool_result',"
                + "'tool_use_id':'t1','tool_name':'Bash','is_error':true,'content':'AccessDenied'}]}");

        BasicDBObject call = metadata(proposal, proposal.toolCalls.get(0), Collections.emptyMap());
        assertEquals(ask.turnKey, call.get("turn_key"));
        assertEquals("gh pr list", ((Map<?, ?>) call.get("tool_input")).get("command"));

        BasicDBObject answered = metadata(results, null, results.input);
        assertEquals(ask.turnKey, answered.get("turn_key"));
        assertEquals("t1", ((Map<?, ?>) ((List<?>) answered.get("tool_results")).get(0)).get("tool_use_id"));
        // Only the guardrails call about new input carries results, not the step ingested as traffic.
        assertFalse(metadata(results, null, results.step.request).containsKey("tool_results"));
    }

    @Test
    public void aNewAskCarriesThePreviousReplyAndItsOwnTurn() {
        action.setProvider("claude");
        String reply = "{'role':'assistant','content':'Shall I merge it?'}";
        String nextAsk = "{'role':'user','content':'yes, go ahead'}";
        ParsedRequest first = frame("prompt", FIRST_ASK);
        ParsedRequest second = frame("prompt", FIRST_ASK, reply, nextAsk);

        BasicDBObject meta = metadata(second, null, second.input);
        Map<?, ?> previous = (Map<?, ?>) meta.get("previous_turn");
        assertEquals("Shall I merge it?", previous.get("reply"));
        assertEquals(first.turnKey, previous.get("turn_key"));
        assertNotEquals(first.turnKey, meta.get("turn_key"));
        // After compaction the message count repeats; the text still tells the turns apart.
        assertNotEquals(first.turnKey, frame("prompt", nextAsk).turnKey);
    }
}
