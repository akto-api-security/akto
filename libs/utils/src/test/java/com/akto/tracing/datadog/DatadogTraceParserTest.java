package com.akto.tracing.datadog;

import com.akto.dto.tracing.Span;
import com.akto.tracing.TraceParseResult;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatadogTraceParserTest {
    private static final String TRACE_ID = "datadog-452acac5-10bc-31fe-8eb4-d56078fd7a91";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode envelope(String id, String agent, String rootId) {
        ObjectNode payload = MAPPER.createObjectNode();
        ObjectNode trace = payload.putObject("datadogTrace");
        trace.put("id", id);
        trace.put("rootSpanId", rootId);
        trace.put("agentName", agent);
        trace.put("sourceTraceId", "123");
        trace.putArray("spans");
        return payload;
    }

    private static ObjectNode addSpan(ObjectNode payload, String id, String parent, String kind, long startMs) {
        ObjectNode span = ((ArrayNode) payload.path("datadogTrace").path("spans")).addObject();
        span.put("id", id).put("parent_id", parent).put("span_kind", kind).put("startMs", startMs)
                .put("durationMs", 10.4).put("name", id);
        return span;
    }

    private static ObjectNode happyPayload() {
        ObjectNode payload = envelope(TRACE_ID, "support-copilot", "root");
        ObjectNode rootSpan = addSpan(payload, "root", "undefined", "workflow", 100).put("status", "ok");
        rootSpan.putObject("output").put("value", "refund issued");
        // Only llm spans count toward token totals; Datadog also rolls tokens up onto parents.
        rootSpan.putObject("metrics").put("input_tokens", 100).put("output_tokens", 100);
        ObjectNode llm = addSpan(payload, "llm", "root", "llm", 101).put("model_name", "gpt-4o");
        llm.putObject("metrics").put("input_tokens", 7).put("output_tokens", 3);
        llm.putObject("input").putArray("messages").addObject().put("role", "user").put("content", "hi");
        ObjectNode tool = addSpan(payload, "tool", "llm", "tool", 102).put("status", "error");
        tool.putObject("input").put("value", "{\"order\":1}");
        addSpan(payload, "rag", "root", "retrieval", 103);
        return payload;
    }

    @Test
    void parsesTreeKindsTokensAndStatus() throws Exception {
        TraceParseResult result = DatadogTraceParser.parse(happyPayload().toString(), 5);

        assertEquals(Arrays.asList("agent", "llm", "tool", "rag"),
                result.getSpans().stream().map(Span::getSpanKind).collect(Collectors.toList()));
        assertEquals(Arrays.asList(0, 1, 2, 1),
                result.getSpans().stream().map(Span::getDepth).collect(Collectors.toList()));
        assertNull(result.getSpans().get(0).getParentSpanId());
        assertEquals(TRACE_ID + ":llm", result.getSpans().get(2).getParentSpanId());
        assertEquals(TRACE_ID + ":root", result.getTrace().getRootSpanId());
        assertEquals(7, result.getTrace().getTotalInputTokens());
        assertEquals(3, result.getTrace().getTotalOutputTokens());
        assertEquals("error", result.getTrace().getStatus());
        assertEquals("error", result.getSpans().get(2).getStatus());
        assertEquals("gpt-4o", result.getSpans().get(1).getModelName());
        assertEquals(110, result.getSpans().get(0).getEndTimeMillis());
        assertEquals("refund issued", result.getTrace().getRootOutput().get("messages"));
        assertEquals("{\"order\":1}", result.getSpans().get(2).getInput().get("tool"));
        assertEquals("DATADOG", result.getTrace().getMetadata().get("source"));
        assertEquals(5, result.getTrace().getApiCollectionId());
    }

    @Test
    void agentQueryRecordCarriesRootFlagAndTokens() throws Exception {
        TraceParseResult result = DatadogTraceParser.parse(happyPayload().toString(), 5);
        AgentQueryRecord llm = DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(1), result.getTrace(), 9, "host");
        AgentQueryRecord root = DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(0), result.getTrace(), 9, "host");
        assertEquals(7, llm.getInputTokens());
        assertEquals(false, llm.getImportedSpan().get("root"));
        assertEquals(true, root.getImportedSpan().get("root"));
    }

    @Test
    void sessionIdBecomesTheSessionIdentifierOfEverySpan() throws Exception {
        ObjectNode payload = happyPayload();
        ((ObjectNode) payload.path("datadogTrace")).put("sessionId", "conv-42");
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 5);
        assertEquals("conv-42", result.getTrace().getMetadata().get("sessionId"));
        for (Span span : result.getSpans()) {
            assertEquals("conv-42", DatadogTraceParser.toAgentQueryRecord(span, result.getTrace(), 9, "host").getSessionIdentifier());
            assertEquals(TRACE_ID, DatadogTraceParser.toAgentQueryRecord(span, result.getTrace(), 9, "host").getTraceId());
        }
    }

    @Test
    void withoutASessionIdEachTraceIsItsOwnSession() throws Exception {
        TraceParseResult result = DatadogTraceParser.parse(happyPayload().toString(), 5);
        assertNull(result.getTrace().getMetadata().get("sessionId"));
        assertEquals(TRACE_ID, DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(0), result.getTrace(), 9, "host").getSessionIdentifier());
        ObjectNode blank = happyPayload();
        ((ObjectNode) blank.path("datadogTrace")).put("sessionId", "  ");
        TraceParseResult blankResult = DatadogTraceParser.parse(blank.toString(), 5);
        assertEquals(TRACE_ID, DatadogTraceParser.toAgentQueryRecord(blankResult.getSpans().get(0), blankResult.getTrace(), 9, "host").getSessionIdentifier());
    }

    @Test
    void rejectsInvalidTraceId() {
        ObjectNode payload = envelope("datadog-not-a-uuid", "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        assertThrows(IOException.class, () -> DatadogTraceParser.parse(payload.toString(), 1));
        ObjectNode newRelicId = envelope("newrelic-452acac5-10bc-31fe-8eb4-d56078fd7a91", "a", "root");
        addSpan(newRelicId, "root", "undefined", "agent", 100);
        assertThrows(IOException.class, () -> DatadogTraceParser.parse(newRelicId.toString(), 1));
    }

    @Test
    void rejectsEmptyAgentName() {
        ObjectNode payload = envelope(TRACE_ID, "", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        assertThrows(IOException.class, () -> DatadogTraceParser.parse(payload.toString(), 1));
    }

    @Test
    void rejectsSpansThatAreNotAnArray() {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        ((ObjectNode) payload.path("datadogTrace")).put("spans", "oops");
        assertThrows(IOException.class, () -> DatadogTraceParser.parse(payload.toString(), 1));
    }

    @Test
    void rejectsSpansGivenAsObject() {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        ObjectNode spans = ((ObjectNode) payload.path("datadogTrace")).putObject("spans");
        spans.putObject("x").put("id", "root").put("startMs", 100).put("parent_id", "undefined");
        assertThrows(IOException.class, () -> DatadogTraceParser.parse(payload.toString(), 1));
    }

    @Test
    void childrenOfSelfParentedSpanStayUnderIt() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        addSpan(payload, "self", "self", "tool", 101);
        addSpan(payload, "kid", "self", "tool", 102);
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 1);
        assertEquals(1, result.getSpans().get(2).getDepth());
        assertEquals(TRACE_ID + ":self", result.getSpans().get(2).getParentSpanId());
    }

    @Test
    void childrenOfOrphanStayUnderIt() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        addSpan(payload, "orphan", "missing", "tool", 101);
        addSpan(payload, "kid", "orphan", "tool", 102);
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 1);
        assertEquals(1, result.getSpans().get(2).getDepth());
    }

    @Test
    void rejectsMissingRootSpan() {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "other", "undefined", "agent", 100);
        assertThrows(IOException.class, () -> DatadogTraceParser.parse(payload.toString(), 1));
    }

    @Test
    void rootWithoutPositiveStartIsTreatedAsMissing() {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 0);
        assertThrows(IOException.class, () -> DatadogTraceParser.parse(payload.toString(), 1));
    }

    @Test
    void skipsSpansWithoutStartTime() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        addSpan(payload, "bad", "root", "tool", 0);
        addSpan(payload, "neg", "root", "tool", -5);
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 1);
        assertEquals(1, result.getSpans().size());
        assertEquals(1, result.getTrace().getTotalSpans());
    }

    @Test
    void selfParentAndCyclesDoNotLoop() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        addSpan(payload, "self", "self", "tool", 101);
        addSpan(payload, "c1", "c2", "tool", 102);
        addSpan(payload, "c2", "c1", "tool", 103);
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 1);
        assertEquals(4, result.getSpans().size());
        assertTrue(result.getSpans().stream().allMatch(s -> s.getDepth() == 0 && s.getParentSpanId() == null));
    }

    @Test
    void orphanSpanBecomesRootLevel() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        addSpan(payload, "orphan", "missing", "tool", 101);
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 1);
        assertEquals(0, result.getSpans().get(1).getDepth());
    }

    @Test
    void usesFallbackNamesWhenNameMissing() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "support", "root");
        addSpan(payload, "root", "undefined", "agent", 100).remove("name");
        addSpan(payload, "child", "root", "llm", 101).remove("name");
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 1);
        assertEquals(Arrays.asList("support", "Span"),
                result.getSpans().stream().map(Span::getName).collect(Collectors.toList()));
    }

    private static JsonNode request(ObjectNode payload, int spanIndex) throws Exception {
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 5);
        AgentQueryRecord record = DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(spanIndex), result.getTrace(), 9, "host");
        return MAPPER.readTree(record.getQueryPayload());
    }

    private static ObjectNode withInput(ObjectNode span, String value) {
        span.putObject("input").put("value", value);
        return span;
    }

    @Test
    void messageListInputBecomesRoleContentMessages() throws Exception {
        JsonNode body = request(happyPayload(), 1);
        assertEquals("user", body.path("messages").get(0).path("role").asText());
        assertEquals("hi", body.path("messages").get(0).path("content").asText());
        assertTrue(body.path("prompt").isMissingNode(), "the raw JSON string under prompt is gone");
    }

    @Test
    void messagesStoredAsJsonStringInValueAreParsed() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        withInput(addSpan(payload, "root", "undefined", "agent", 100),
                "{\"messages\": [[\"user\", \"find the refund policy\"]]}");
        JsonNode body = request(payload, 0);
        assertEquals(1, body.path("messages").size());
        assertEquals("user", body.path("messages").get(0).path("role").asText());
        assertEquals("find the refund policy", body.path("messages").get(0).path("content").asText());
    }

    @Test
    void textThatIsNotAMessageListStaysOneUserMessageUnchanged() throws Exception {
        // the content check below uses the text as given, so a trailing newline would show if it were trimmed
        assertEquals("spaced\n", DatadogMessages.requestMessages("spaced\n").get(0).path("content").asText());
        for (String text : new String[]{"plain question", "{\"llmCallName\": \"x\", \"Id\": 7}", "{\"a\": 1}", "[1, 2, 3]", "[]", "[broken"}) {
            ObjectNode payload = envelope(TRACE_ID, "a", "root");
            withInput(addSpan(payload, "root", "undefined", "agent", 100), text);
            JsonNode body = request(payload, 0);
            assertEquals(1, body.path("messages").size(), text);
            assertEquals("user", body.path("messages").get(0).path("role").asText(), text);
            assertEquals(text, body.path("messages").get(0).path("content").asText(), text);
        }
    }

    @Test
    void rootWithoutInputShowsTheFirstPromptBelowIt() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "workflow", 100);
        withInput(addSpan(payload, "late", "root", "agent", 300), "second");
        withInput(addSpan(payload, "early", "root", "agent", 200), "first");
        addSpan(payload, "tool", "root", "tool", 150).putObject("input").put("value", "{\"x\":1}");
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 5);
        AgentQueryRecord root = DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(0), result.getTrace(), 9, "host");
        assertEquals("first", MAPPER.readTree(root.getQueryPayload()).path("messages").get(0).path("content").asText());
        assertEquals(TRACE_ID + ":early", root.getImportedSpan().get("promptFromSpanId"));
        assertEquals("first", result.getTrace().getRootInput().get("messages"));
    }

    @Test
    void rootsOwnInputWinsOverAChildsAndIsNotMarked() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        withInput(addSpan(payload, "root", "undefined", "workflow", 100), "own");
        withInput(addSpan(payload, "child", "root", "agent", 101), "child's");
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 5);
        AgentQueryRecord root = DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(0), result.getTrace(), 9, "host");
        assertEquals("own", MAPPER.readTree(root.getQueryPayload()).path("messages").get(0).path("content").asText());
        assertNull(root.getImportedSpan().get("promptFromSpanId"));
    }

    @Test
    void childPromptIsNotMarkedAndRootWithNothingBelowStaysEmpty() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "workflow", 100);
        addSpan(payload, "tool", "root", "tool", 101).putObject("input").put("value", "{\"x\":1}");
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 5);
        AgentQueryRecord root = DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(0), result.getTrace(), 9, "host");
        assertEquals("", root.getQueryPayload());
        assertNull(root.getImportedSpan().get("promptFromSpanId"));
    }

    @Test
    void assistantMessagesBecomePlainReplyText() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        ObjectNode llm = addSpan(payload, "llm", "root", "llm", 101);
        ArrayNode out = llm.putObject("output").putArray("messages");
        out.addObject().put("role", "assistant").put("content", "Refund issued.");
        TraceParseResult result = DatadogTraceParser.parse(payload.toString(), 5);
        JsonNode body = MAPPER.readTree(DatadogTraceParser.toAgentQueryRecord(result.getSpans().get(1), result.getTrace(), 9, "host").getResponsePayload());
        assertEquals("Refund issued.", body.path("message").asText());
        assertTrue(body.path("raw").asText().contains("\"role\":\"assistant\""), "the stored turns are kept");
        assertEquals("a reply as plain text", DatadogMessages.responseText("a reply as plain text"));
        assertEquals("one\ntwo", DatadogMessages.responseText("[{\"role\":\"assistant\",\"content\":\"one\"},{\"role\":\"tool\",\"content\":\"skip\"},{\"role\":\"assistant\",\"content\":\"two\"}]"));
        assertEquals("[{\"role\":\"assistant\",\"content\":null}]", DatadogMessages.responseText("[{\"role\":\"assistant\",\"content\":null}]"));
    }

    @Test
    void toolSpansKeepTheirShapeAndRoleNamesAreNormalised() throws Exception {
        ObjectNode payload = happyPayload();
        JsonNode tool = request(payload, 2);
        assertEquals("tool", tool.path("toolName").asText());
        assertEquals("{\"order\":1}", tool.path("toolArgs").asText());
        ArrayNode messages = DatadogMessages.requestMessages("[[\"human\", \"q\"], [\"ai\", \"a\"]]");
        assertEquals("user", messages.get(0).path("role").asText());
        assertEquals("assistant", messages.get(1).path("role").asText());
    }

    private static JsonNode shown(String input) {
        return DatadogMessages.requestMessages(input).get(0);
    }

    @Test
    void structuredInputShowsItsReadableFieldAndKeepsTheRecord() {
        String record = "{\"agent_id\": \"a\", \"order_prompt_data\": {\"content\": \"Ship 4 pallets\"}}";
        assertEquals("Ship 4 pallets", shown(record).path("content").asText());
        assertEquals(record, shown(record).path("raw").asText());
        assertEquals("Re: order 5\n\nPlease ship", shown("{\"subject\": \"Re: order 5\", \"body\": \"Please ship\"}").path("content").asText());
        assertEquals("from a list", shown("[{\"email_chain\": \"from a list\"}]").path("content").asText());
        assertEquals("two\nlines", shown("{\"MessageContent\": \"two\nlines\"}").path("content").asText());
        assertEquals("nested", shown("{\"email_convos\": [{\"email_content\": \"nested\"}]}").path("content").asText());
        assertEquals("specific", shown("{\"content\": \"generic\", \"UserQuery\": \"specific\"}").path("content").asText());
    }

    @Test
    void invalidOrCutOffRecordsStillShowTheirText() {
        assertEquals("sig \\[x] \"q\"", shown("{\"content\": \"sig \\[x] \\\"q\\\"\", \"a\": 1}").path("content").asText());
        JsonNode cut = shown("[{\"content\": \"You are a scenario agent...[truncated]");
        assertEquals("You are a scenario agent...[truncated]", cut.path("content").asText());
        assertEquals("unknown", cut.path("role").asText());
        assertEquals("user", shown("{\"content\": \"cut here...[truncated]").path("role").asText());
    }

    @Test
    void aLongCutOffRecordDoesNotOverflowTheStack() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 200_000; i++) text.append(i % 50 == 0 ? "\\n" : "x");
        String content = shown("[{\"content\": \"" + text + "...[truncated]").path("content").asText();
        assertEquals(200_000 + "...[truncated]".length(), content.length());
        assertEquals('\n', content.charAt(0));
    }

    @Test
    void theShownUserMessageOfAListIsMadeReadableToo() {
        ArrayNode list = DatadogMessages.requestMessages("[{\"role\":\"system\",\"content\":\"s\"},{\"role\":\"user\",\"content\":\"{\\\"MessageContent\\\": \\\"hello\\\"}\"}]");
        assertEquals("hello", list.get(1).path("content").asText());
        assertEquals("s", list.get(0).path("content").asText());
        assertEquals("{\"MessageContent\": \"hello\"}", list.get(1).path("raw").asText());
    }

    @Test
    void toolCallingTurnsWithoutContentDoNotHideTheReply() {
        String turns = "[{\"role\":\"assistant\",\"tool_calls\":[{\"name\":\"t\"}]},{\"content\":\"all done\",\"role\":\"assistant\"}]";
        assertEquals("all done", DatadogMessages.responseText(turns));
        ArrayNode kept = DatadogMessages.requestMessages(turns);
        assertEquals(2, kept.size());
        assertEquals("", kept.get(0).path("content").asText());
        assertEquals("t", kept.get(0).path("tool_calls").get(0).path("name").asText());
    }

    @Test
    void recordsThatOnlyHaveARoleFieldAreNotMessages() {
        for (String record : new String[]{"[{\"role\":\"manager\",\"name\":\"a\"}]", "[{\"role\":\"assistant\"},{\"role\":\"assistant\"}]",
                "[{\"role\":\"manager\",\"name\":\"a\"},{\"role\":\"user\",\"content\":\"x\"}]"}) {
            assertEquals(record, DatadogMessages.responseText(record));
        }
    }

    private static String display(String... userContents) {
        ArrayNode messages = MAPPER.createArrayNode();
        messages.addObject().put("role", "system").put("content", "be helpful");
        for (String content : userContents) messages.addObject().put("role", "user").put("content", content);
        return DatadogMessages.displayPrompt(messages);
    }

    @Test
    void theInstructionIsShownWhenTheLastUserMessageIsDataOrContext() {
        assertEquals("Please format the results.", display("Current Time: 2026-12-28T06:27:28Z", "# Glossary\n\n", "Please format the results.", "{\"a\": 1}"));
        assertEquals("Check this order", display("Check this order", "Current Time: 2026-12-28T06:27:28Z"));
        assertNull(display("first question", "second question"));
        assertNull(display("Current Time: x", "Please do it"));
        assertNull(display("{\"a\": 1}"));
        assertNull(display("# Glossary", "[1, 2]"));
    }

    @Test
    void displayPromptTravelsWithTheMessagesInTheirOriginalOrder() throws Exception {
        ObjectNode payload = envelope(TRACE_ID, "a", "root");
        addSpan(payload, "root", "undefined", "agent", 100);
        ArrayNode in = addSpan(payload, "llm", "root", "llm", 101).putObject("input").putArray("messages");
        in.addObject().put("role", "user").put("content", "Summarise it");
        in.addObject().put("role", "user").put("content", "{\"rows\": 2}");
        JsonNode body = request(payload, 1);
        assertEquals("Summarise it", body.path("displayPrompt").asText());
        assertEquals("{\"rows\": 2}", body.path("messages").get(1).path("content").asText());
    }
}

