package com.akto.tracing.datadog;

import com.akto.dto.tracing.Span;
import com.akto.tracing.TraceParseResult;
import com.akto.utils.elasticsearch.AgentQueryRecord;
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
}
