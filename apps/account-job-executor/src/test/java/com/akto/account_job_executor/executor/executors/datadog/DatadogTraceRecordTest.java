package com.akto.account_job_executor.executor.executors.datadog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.akto.account_job_executor.executor.executors.datadog.DatadogTraceRecord.Built;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class DatadogTraceRecordTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long START_MS = 1_800_000_000_000L;

    static ObjectNode span(String traceId, String spanId, String parentId, long startMs, String name) {
        ObjectNode span = JSON.createObjectNode();
        span.put("trace_id", traceId).put("span_id", spanId).put("parent_id", parentId).put("name", name);
        span.put("span_kind", "workflow").put("ml_app", "support-copilot");
        span.put("start_ns", startMs * 1_000_000L).put("duration", 2_500_000_000L);
        return span;
    }

    @Test
    public void rootWithoutInputCarriesTheFirstPromptBelowIt() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "triage_ticket");
        ObjectNode late = span("t1", "c2", "root", START_MS + 300, "later");
        late.putObject("input").put("value", "second question");
        ObjectNode early = span("t1", "c1", "root", START_MS + 100, "earlier");
        early.putObject("input").put("value", "first question");
        ObjectNode noInput = span("t1", "c0", "root", START_MS + 50, "no input");
        ObjectNode tool = span("t1", "c9", "root", START_MS + 10, "a tool");
        tool.put("span_kind", "tool");
        tool.putObject("input").put("value", "{\"tool\":\"args\"}");

        Built built = DatadogTraceRecord.build(42, "datadoghq.com", "t1", Arrays.<JsonNode>asList(late, noInput, tool, root, early));
        assertEquals("first question", JSON.readTree((String) built.record.get("requestPayload")).path("prompt").asText());

        ObjectNode own = span("t2", "root", "undefined", START_MS, "triage_ticket");
        own.putObject("input").put("value", "own question");
        Built withOwn = DatadogTraceRecord.build(42, "datadoghq.com", "t2", Arrays.<JsonNode>asList(own, early));
        assertEquals("own question", JSON.readTree((String) withOwn.record.get("requestPayload")).path("prompt").asText());

        Built none = DatadogTraceRecord.build(42, "datadoghq.com", "t3", Arrays.<JsonNode>asList(span("t3", "root", "undefined", START_MS, "x")));
        assertEquals("", JSON.readTree((String) none.record.get("requestPayload")).path("prompt").asText());
    }

    @Test
    public void agentRegistryThreadIsTheSessionWhenDatadogHasNone() throws Exception {
        String thread = "3f2b8c1a-1111-2222-3333-444455556666";
        ObjectNode root = span("t1", "root", "undefined", START_MS, "x");
        ObjectNode child = span("t1", "c1", "root", START_MS + 1, "y");
        child.putObject("input").put("value", "{\"agent_registry_thread_id\": \"" + thread + "\"}");
        assertEquals(thread, details(DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root, child))).path("sessionId").asText());

        child.putObject("input").put("value", "agent_registry_thread_id=" + thread + " agent_id=None");
        assertEquals(thread, details(DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root, child))).path("sessionId").asText());

        root.put("session_id", "datadog-says");
        assertEquals("datadog-says", details(DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root, child))).path("sessionId").asText());

        root.remove("session_id");
        child.putObject("input").put("value", "agent_registry_thread_id=None");
        assertTrue(details(DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root, child))).path("sessionId").isMissingNode());
    }

    @Test
    public void convertsTimeUnitsByMagnitude() {
        assertEquals(START_MS, DatadogTraceRecord.toEpochMillis(START_MS * 1_000_000L));
        assertEquals(START_MS, DatadogTraceRecord.toEpochMillis(START_MS * 1_000L));
        assertEquals(START_MS, DatadogTraceRecord.toEpochMillis(START_MS));
        assertEquals(START_MS, DatadogTraceRecord.toEpochMillis(START_MS / 1000L) / 1000L * 1000L);
        assertEquals(0, DatadogTraceRecord.toEpochMillis(0));
        assertEquals(0, DatadogTraceRecord.toEpochMillis(-5));
    }

    @Test
    public void buildsEnvelopeWithNormalisedTimes() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "triage_ticket");
        root.putObject("input").put("value", "Where is my order?");
        root.putObject("output").put("value", "It ships tomorrow.");
        ObjectNode child = span("t1", "c1", "root", START_MS + 100, "openai.request");
        List<JsonNode> spans = Arrays.<JsonNode>asList(child, root);

        Built built = DatadogTraceRecord.build(42, "datadoghq.com", "t1", spans);

        JsonNode payload = JSON.readTree((String) built.record.get("responsePayload"));
        JsonNode trace = payload.path(DatadogTraceRecord.ENVELOPE_KEY);
        assertTrue(trace.path("id").asText().matches("datadog-[a-f0-9-]{36}"));
        assertEquals("root", trace.path("rootSpanId").asText());
        assertEquals("support-copilot", trace.path("agentName").asText());
        assertEquals("It ships tomorrow.", payload.path("response").asText());
        assertEquals(2, trace.path("spans").size());
        assertEquals(START_MS, trace.path("spans").get(1).path("startMs").asLong());
        assertEquals(2500d, trace.path("spans").get(1).path("durationMs").asDouble(), 0.001);
        assertEquals("Where is my order?", JSON.readTree((String) built.record.get("requestPayload")).path("prompt").asText());
        assertEquals(Long.toString(START_MS / 1000), built.record.get("time"));
        assertEquals("42", built.record.get("akto_account_id"));
        assertTrue(((String) built.record.get("requestHeaders")).contains(".dd-42.datadoghq.com"));
        JsonNode tags = JSON.readTree((String) built.record.get("tag"));
        assertEquals("DATADOG", tags.path("source").asText());
        assertEquals("Datadog", tags.path("gen-ai").asText());
    }

    @Test
    public void idsAreDeterministicAndPerTrace() throws Exception {
        List<JsonNode> a = Arrays.<JsonNode>asList(span("t1", "root", "undefined", START_MS, "wf"));
        List<JsonNode> b = Arrays.<JsonNode>asList(span("t2", "root", "undefined", START_MS, "wf"));
        String first = id(DatadogTraceRecord.build(1, "datadoghq.com", "t1", a));
        assertEquals(first, id(DatadogTraceRecord.build(1, "datadoghq.com", "t1", a)));
        assertTrue(!first.equals(id(DatadogTraceRecord.build(1, "datadoghq.com", "t2", b))));
        assertTrue(!first.equals(id(DatadogTraceRecord.build(2, "datadoghq.com", "t1", a))));
    }

    @Test
    public void usesLastMessageContentWhenThereIsNoValue() throws Exception {
        ObjectNode root = span("t1", "root", "", START_MS, "wf");
        root.putObject("input").putArray("messages").addObject().put("role", "system").put("content", "be nice");
        ((com.fasterxml.jackson.databind.node.ArrayNode) root.path("input").path("messages")).addObject()
                .put("role", "user").put("content", "hi there");
        assertEquals("hi there", DatadogTraceRecord.inputText(root));
        assertEquals("", DatadogTraceRecord.outputText(root));
    }

    @Test
    public void rejectsTraceWithoutRootSpan() {
        List<JsonNode> spans = Arrays.<JsonNode>asList(span("t1", "c1", "root", START_MS, "child"));
        try {
            DatadogTraceRecord.build(1, "datadoghq.com", "t1", spans);
            fail("a trace with no root span must not be published");
        } catch (DatadogTraceRecord.UnpublishableTraceException expected) {
            assertTrue(expected.getMessage().contains("root"));
        } catch (Exception other) {
            fail(other.toString());
        }
    }

    @Test
    public void dropsSpansWithoutIdOrStartTime() throws Exception {
        ObjectNode noId = span("t1", "", "root", START_MS, "x");
        ObjectNode noStart = span("t1", "s2", "root", START_MS, "y");
        noStart.put("start_ns", 0);
        Built built = DatadogTraceRecord.build(1, "datadoghq.com", "t1",
                Arrays.<JsonNode>asList(span("t1", "root", "undefined", START_MS, "wf"), noId, noStart));
        JsonNode spans = JSON.readTree((String) built.record.get("responsePayload")).path(DatadogTraceRecord.ENVELOPE_KEY).path("spans");
        assertEquals(1, spans.size());
    }

    @Test
    public void truncatesLongTextButKeepsTheTrace() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "wf");
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < DatadogTraceRecord.MAX_TEXT_CHARS + 500; i++) big.append('a');
        root.putObject("input").put("value", big.toString());
        Built built = DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root));
        JsonNode input = JSON.readTree((String) built.record.get("responsePayload"))
                .path(DatadogTraceRecord.ENVELOPE_KEY).path("spans").get(0).path("input").path("value");
        assertTrue(input.asText().endsWith("...[truncated]"));
        assertEquals(DatadogTraceRecord.MAX_TEXT_CHARS + "...[truncated]".length(), input.asText().length());
    }

    private static List<JsonNode> traceWithBigChildren(int children, int chars) {
        List<JsonNode> spans = new ArrayList<>();
        spans.add(span("t1", "root", "undefined", START_MS, "wf"));
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < chars; i++) text.append('b');
        for (int i = 0; i < children; i++) {
            ObjectNode child = span("t1", "c" + i, "root", START_MS + i, "llm");
            child.putObject("output").put("value", text.toString());
            child.putObject("meta").putObject("output").put("value", text.toString());
            spans.add(child);
        }
        return spans;
    }

    private static int payloadBytes(Built built) {
        return built.record.get("responsePayload").toString().length() + built.record.get("requestPayload").toString().length();
    }

    @Test
    public void oversizedTraceIsShrunkToFitInsteadOfDropped() throws Exception {
        // 80 spans x 2 copies x ~16k chars is ~2.5 MB: far over the limit, but the ids, times and session survive
        Built built = DatadogTraceRecord.build(1, "datadoghq.com", "t1", traceWithBigChildren(80, DatadogTraceRecord.MAX_TEXT_CHARS - 10));

        assertTrue(payloadBytes(built) <= DatadogTraceRecord.MAX_PAYLOAD_BYTES);
        assertTrue("the text cap actually applied must be reported", built.textCap < DatadogTraceRecord.MAX_TEXT_CHARS);
        JsonNode trace = JSON.readTree((String) built.record.get("responsePayload")).path(DatadogTraceRecord.ENVELOPE_KEY);
        assertEquals(81, trace.path("spans").size());
        assertTrue(trace.path("spans").get(1).path("output").path("value").asText().endsWith("...[truncated]"));
    }

    @Test
    public void aTraceThatFitsIsNotShrunk() throws Exception {
        Built built = DatadogTraceRecord.build(1, "datadoghq.com", "t1", traceWithBigChildren(2, 100));
        assertEquals(DatadogTraceRecord.MAX_TEXT_CHARS, built.textCap);
    }

    @Test
    public void aTraceThatCannotShrinkEnoughIsStillRefused() {
        try {
            DatadogTraceRecord.build(1, "datadoghq.com", "t1", traceWithBigChildren(2000, 20_000));
            fail("a trace that does not fit even with the smallest text cap must be refused");
        } catch (DatadogTraceRecord.UnpublishableTraceException expected) {
            assertTrue(expected.getMessage().contains("limit"));
        } catch (Exception other) {
            fail(other.toString());
        }
    }

    private static String host(Built built) throws Exception {
        return JSON.readTree((String) built.record.get("requestHeaders")).path("host").asText();
    }

    private static String tag(Built built, String key) throws Exception {
        return JSON.readTree((String) built.record.get("tag")).path(key).asText();
    }

    private static Built buildNamed(String name, String mlApp) throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, name);
        if (mlApp == null) root.remove("ml_app"); else root.put("ml_app", mlApp);
        return DatadogTraceRecord.build(42, "us3.datadoghq.com", "t1", Arrays.<JsonNode>asList(root));
    }

    @Test
    public void mlAppIsTheDisplayNameAndTheServiceIdAsIs() throws Exception {
        Built built = buildNamed("Agent Registry thread", "chatbot.agentregistry.runsv2.consumer");
        assertEquals("chatbot.agentregistry.runsv2.consumer.dd-42.us3.datadoghq.com", host(built));
        assertEquals("chatbot.agentregistry.runsv2.consumer", tag(built, "agent"));
        assertEquals("chatbot.agentregistry.runsv2.consumer", tag(built, "bot-name"));
        JsonNode trace = JSON.readTree((String) built.record.get("responsePayload")).path(DatadogTraceRecord.ENVELOPE_KEY);
        assertEquals("chatbot.agentregistry.runsv2.consumer", trace.path("agentName").asText());
        assertEquals("chatbot.agentregistry.runsv2.consumer", built.label);
    }

    @Test
    public void aLongMlAppIsNotCutOrHashed() throws Exception {
        StringBuilder mlApp = new StringBuilder("app");
        for (int i = 0; i < 120; i++) mlApp.append('x');
        assertEquals(mlApp + ".dd-42.us3.datadoghq.com", host(buildNamed("n", mlApp.toString())));
    }

    @Test
    public void withoutAnMlAppTheRootSpanNameIsUsed() throws Exception {
        Built named = buildNamed("OpenAI.createResponse", null);
        assertEquals("OpenAI.createResponse.dd-42.us3.datadoghq.com", host(named));
        assertEquals("OpenAI.createResponse", tag(named, "agent"));
        assertEquals("OpenAI.createResponse", buildNamed("OpenAI.createResponse", "").label);
    }

    @Test
    public void withNeitherAnMlAppNorANameItIsDatadogAgent() throws Exception {
        assertEquals("datadog-agent.dd-42.us3.datadoghq.com", host(buildNamed("", null)));
    }

    @Test
    public void namingNeverChangesTheStoredTraceId() throws Exception {
        // pinned: ids stored before the host naming change must be reproduced so a re-import updates them in place
        assertEquals("datadog-4b694a45-85d3-3092-b6f4-6dc7da746d75",
                id(DatadogTraceRecord.build(42, "datadoghq.com", "t1",
                        Arrays.<JsonNode>asList(span("t1", "root", "undefined", START_MS, "triage_ticket")))));
    }

    private static String id(Built built) throws Exception {
        return JSON.readTree((String) built.record.get("responsePayload")).path(DatadogTraceRecord.ENVELOPE_KEY).path("id").asText();
    }

    @Test
    public void spanFieldsUnderMetaAreHoistedToTheTopLevel() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "wf");
        root.remove("span_kind");
        root.putObject("meta").put("span.kind", "agent");
        root.with("meta").putObject("input").put("value", "hi");
        root.with("meta").putObject("output").put("value", "hello");
        ObjectNode tool = span("t1", "tool1", "root", START_MS + 10, "mcp__github__create_issue");
        tool.remove("span_kind");
        tool.putObject("meta").putObject("span").put("kind", "tool");
        tool.with("meta").putObject("metrics").put("input_tokens", 3);
        tool.with("meta").put("model_name", "m1");

        Built built = DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root, tool));
        JsonNode spans = JSON.readTree((String) built.record.get("responsePayload")).path(DatadogTraceRecord.ENVELOPE_KEY).path("spans");

        assertEquals("agent", spans.get(0).path("span_kind").asText());
        assertEquals("hello", spans.get(0).path("output").path("value").asText());
        assertEquals("tool", spans.get(1).path("span_kind").asText());
        assertEquals(3, spans.get(1).path("metrics").path("input_tokens").asInt());
        assertEquals("m1", spans.get(1).path("model_name").asText());
        assertEquals("hi", JSON.readTree((String) built.record.get("requestPayload")).path("prompt").asText());
    }

    @Test
    public void aTopLevelValueWinsOverMeta() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "wf");
        root.putObject("meta").put("span.kind", "tool");
        Built built = DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root));
        JsonNode spans = JSON.readTree((String) built.record.get("responsePayload")).path(DatadogTraceRecord.ENVELOPE_KEY).path("spans");
        assertEquals("workflow", spans.get(0).path("span_kind").asText());
    }

    private static JsonNode details(Built built) throws Exception {
        return JSON.readTree((String) built.record.get("responsePayload")).path(DatadogTraceRecord.ENVELOPE_KEY);
    }

    @Test
    public void sessionIdComesFromTheRootTagOrField() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "wf");
        root.putArray("tags").add("ml_app:x").add("session_id:s-123");
        assertEquals("s-123", details(DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root))).path("sessionId").asText());

        ObjectNode field = span("t2", "root", "undefined", START_MS, "wf");
        field.put("session_id", "from-field");
        field.putArray("tags").add("session_id:from-tag");
        assertEquals("from-field", details(DatadogTraceRecord.build(1, "datadoghq.com", "t2", Arrays.<JsonNode>asList(field))).path("sessionId").asText());
    }

    @Test
    public void sessionIdFallsBackToAnotherSpanAndIsOmittedWhenAbsent() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "wf");
        ObjectNode child = span("t1", "c1", "root", START_MS + 5, "llm");
        child.putArray("tags").add("session_id:only-on-child");
        assertEquals("only-on-child", details(DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root, child))).path("sessionId").asText());

        Built none = DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root));
        assertTrue(details(none).path("sessionId").isMissingNode());
    }

    @Test
    public void sessionIdIsCapped() throws Exception {
        ObjectNode root = span("t1", "root", "undefined", START_MS, "wf");
        root.putArray("tags").add("session_id:" + new String(new char[1000]).replace('\0', 'a'));
        assertEquals(DatadogTraceRecord.MAX_SESSION_ID_CHARS,
                details(DatadogTraceRecord.build(1, "datadoghq.com", "t1", Arrays.<JsonNode>asList(root))).path("sessionId").asText().length());
    }
}
