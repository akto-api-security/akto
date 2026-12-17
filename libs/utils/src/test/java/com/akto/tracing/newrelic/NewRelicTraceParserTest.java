package com.akto.tracing.newrelic;

import com.akto.dto.tracing.Span;
import com.akto.tracing.TraceParseResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NewRelicTraceParserTest {
    @Test
    void usesSpanAndOperationNamesWhenOptionalFieldsAreNull() throws Exception {
        ObjectNode payload = new ObjectMapper().createObjectNode();
        ObjectNode trace = payload.putObject("newRelicTrace");
        trace.put("id", "newrelic-452acac5-10bc-31fe-8eb4-d56078fd7a91");
        trace.put("rootSpanId", "root");
        trace.put("agentName", "weather");
        ArrayNode spans = trace.putArray("spans");
        spans.addObject().put("id", "root").put("timestamp", 100)
                .put("name", "invoke_agent weather").putNull("gen_ai.tool.name");
        spans.addObject().put("id", "model").put("timestamp", 101).put("parent.id", "root")
                .putNull("name").put("gen_ai.operation.name", "chat");
        spans.addObject().put("id", "tool").put("timestamp", 102).put("parent.id", "root")
                .put("name", "execute_tool get_weather").put("gen_ai.operation.name", "execute_tool")
                .put("gen_ai.tool.name", "get_weather");

        TraceParseResult result = NewRelicTraceParser.parse(payload.toString(), 1);

        assertEquals(Arrays.asList("invoke_agent weather", "chat", "get_weather"),
                result.getSpans().stream().map(Span::getName).collect(Collectors.toList()));
        assertEquals(result.getTrace().getRootSpanId(), result.getSpans().get(2).getParentSpanId());
    }
}
