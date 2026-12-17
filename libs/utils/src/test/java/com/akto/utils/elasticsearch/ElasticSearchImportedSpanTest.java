package com.akto.utils.elasticsearch;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ElasticSearchImportedSpanTest {
    @Test
    void decodesImportedSpanMetadataForTheTraceGraph() throws Exception {
        Map<String, Object> row = new HashMap<>();
        row.put("spanId", "trace:tool");
        row.put("importedSpan", new JSONObject()
                .put("name", "get_weather")
                .put("spanKind", "tool")
                .put("parentSpanId", "trace:agent")
                .put("depth", 1));

        ElasticSearchClient.decodeImportedSpan(row);
        Object metadata = row.get("importedSpan");

        assertEquals("trace:tool", row.get("spanId"));
        assertTrue(metadata instanceof Map);
        Map<?, ?> span = (Map<?, ?>) metadata;
        assertEquals("get_weather", span.get("name"));
        assertEquals("tool", span.get("spanKind"));
        assertEquals("trace:agent", span.get("parentSpanId"));
        assertEquals(1, span.get("depth"));

        ElasticSearchClient.decodeImportedSpan(row);
        assertSame(metadata, row.get("importedSpan"));
    }

    @Test
    void leavesLegacyTraceRowsUnchanged() {
        Map<String, Object> row = new HashMap<>();
        row.put("spanId", "legacy-span");
        row.put("traceId", "legacy-trace");
        row.put("guardrailViolated", true);
        Map<String, Object> expected = new HashMap<>(row);

        ElasticSearchClient.decodeImportedSpan(row);

        assertEquals(expected, row);
    }
}
