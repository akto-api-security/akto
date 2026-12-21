package com.akto.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImportedTraceSourcesTest {
    private static String payload(String key, String id) {
        ObjectNode root = new ObjectMapper().createObjectNode();
        ObjectNode trace = root.putObject(key);
        trace.put("id", id).put("rootSpanId", "root").put("agentName", "a");
        trace.putArray("spans").addObject().put("id", "root").put("timestamp", 100).put("startMs", 100);
        return root.toString();
    }

    @Test
    void recognisesOnlyImportedSources() {
        assertTrue(ImportedTraceSources.isImported("NEW_RELIC"));
        assertTrue(ImportedTraceSources.isImported("DATADOG"));
        assertFalse(ImportedTraceSources.isImported("SNOWFLAKE"));
        assertFalse(ImportedTraceSources.isImported(null));
        assertEquals("newRelicTrace", ImportedTraceSources.payloadKey("NEW_RELIC"));
        assertEquals("datadogTrace", ImportedTraceSources.payloadKey("DATADOG"));
        assertNull(ImportedTraceSources.payloadKey("SNOWFLAKE"));
    }

    @Test
    void routesToTheParserForTheSource() throws Exception {
        String nr = payload("newRelicTrace", "newrelic-452acac5-10bc-31fe-8eb4-d56078fd7a91");
        String dd = payload("datadogTrace", "datadog-452acac5-10bc-31fe-8eb4-d56078fd7a91");
        assertEquals("NEW_RELIC", ImportedTraceSources.parse("NEW_RELIC", nr, 1).getTrace().getMetadata().get("source"));
        assertEquals("DATADOG", ImportedTraceSources.parse("DATADOG", dd, 1).getTrace().getMetadata().get("source"));
        // A Datadog envelope is not accepted as New Relic and vice versa.
        assertThrows(IOException.class, () -> ImportedTraceSources.parse("NEW_RELIC", dd, 1));
        assertThrows(IOException.class, () -> ImportedTraceSources.parse("DATADOG", nr, 1));
        assertThrows(IOException.class, () -> ImportedTraceSources.parse("SNOWFLAKE", dd, 1));
    }
}
