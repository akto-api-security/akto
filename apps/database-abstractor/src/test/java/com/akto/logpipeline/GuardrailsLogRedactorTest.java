package com.akto.logpipeline;

import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class GuardrailsLogRedactorTest {
    @Test
    public void acceptsOnlyCompleteResultsForTheLogItem() {
        assertEquals("[MASKED]", result("{\"id\":\"log\",\"request\":{\"status\":\"REDACTED\",\"payload\":\"[MASKED]\"}}"));
        assertEquals("input", result("{\"id\":\"log\",\"request\":{\"status\":\"UNCHANGED\"}}"));
        assertNull(result("{\"id\":\"log\",\"request\":{\"status\":\"REDACTED_BASIC\",\"payload\":\"partial\"}}"));
        assertNull(result("{\"id\":\"log\",\"request\":{\"status\":\"UNAVAILABLE\"}}"));
        assertNull(result("{\"id\":\"other\",\"request\":{\"status\":\"UNCHANGED\"}}"));
        assertNull(result("{\"id\":\"log\",\"request\":{\"status\":\"REDACTED\",\"payload\":\"input\"}}"));
    }

    @Test
    public void validatesTheUnicodeMetadataBoundary() {
        String metadata = "route=/☕ request=😀";
        String message = metadata + " payload=user content";
        int codePoints = metadata.codePointCount(0, metadata.length());

        assertEquals(metadata.length(), GuardrailsLogRedactor.metadataEnd(message, codePoints));
        assertEquals(metadata.length(), GuardrailsLogRedactor.metadataEnd(metadata, codePoints));
        assertEquals(-1, GuardrailsLogRedactor.metadataEnd(message, codePoints - 1));
        assertEquals(-1, GuardrailsLogRedactor.metadataEnd(message, codePoints + 0.5));
        assertEquals(-1, GuardrailsLogRedactor.metadataEnd(message, null));
    }

    private static String result(String item) {
        return GuardrailsLogRedactor.redactedPayload("input",
            new JsonParser().parse("{\"items\":[" + item + "]}").getAsJsonObject());
    }
}
