package com.akto.logpipeline;

import com.google.gson.JsonParser;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class GuardrailsLogRedactorTest {
    @Test
    public void acceptsOnlyCompleteRedactionResults() {
        List<String> payloads = Arrays.asList("private first", "clean", "private third", "private fourth", "private fifth");
        String response = "{\"items\":["
            + "{\"id\":\"1\",\"request\":{\"status\":\"UNCHANGED\"}},"
            + "{\"id\":\"0\",\"request\":{\"status\":\"REDACTED\",\"payload\":\"[MASKED]\"}},"
            + "{\"id\":\"2\",\"request\":{\"status\":\"REDACTED_BASIC\",\"payload\":\"partial\"}},"
            + "{\"id\":\"3\",\"request\":{\"status\":\"UNAVAILABLE\",\"payload\":\"unexpected\"}}]}";

        assertEquals(Arrays.asList("[MASKED]", "clean", null, null, null),
            GuardrailsLogRedactor.readResults(payloads, new JsonParser().parse(response).getAsJsonObject()));
    }

    @Test
    public void rejectsAmbiguousAndUnchangedRedactedPayloads() {
        List<String> payloads = Arrays.asList("private first", "private second");
        String response = "{\"items\":["
            + "{\"id\":\"0\",\"request\":{\"status\":\"UNCHANGED\"}},"
            + "{\"id\":\"0\",\"request\":{\"status\":\"REDACTED\",\"payload\":\"[MASKED]\"}},"
            + "{\"id\":\"1\",\"request\":{\"status\":\"REDACTED\",\"payload\":\"private second\"}}]}";

        assertEquals(Collections.nCopies(2, null),
            GuardrailsLogRedactor.readResults(payloads, new JsonParser().parse(response).getAsJsonObject()));
    }

    @Test
    public void checksUtf8PayloadSizeAndMetadataBoundary() {
        String metadata = "route=/☕ request=😀";
        String message = metadata + " payload=user content";
        int metadataCodePoints = metadata.codePointCount(0, metadata.length());
        int metadataEnd = GuardrailsLogPublisher.metadataEnd(message, metadataCodePoints);

        assertEquals(metadata.length(), metadataEnd);
        assertEquals("payload=user content", GuardrailsLogRedactor.getPayload(message, metadataEnd + 1));
        assertEquals(-1, GuardrailsLogPublisher.metadataEnd(message, -1));
        assertEquals(-1, GuardrailsLogPublisher.metadataEnd(message, metadataCodePoints - 1));
        assertEquals(metadata.length(), GuardrailsLogPublisher.metadataEnd(metadata, metadataCodePoints));
        assertNull(GuardrailsLogRedactor.getPayload(String.join("", Collections.nCopies(8193, "é")), 0));
    }

    @Test
    public void retainsMetadataWhenPayloadIsOmitted() {
        assertEquals("requestId=1 [Log payload omitted: redaction unavailable]",
            GuardrailsLogPublisher.sanitizedMessage("requestId=1", null));
        assertEquals("[Log payload omitted: redaction unavailable]", GuardrailsLogPublisher.sanitizedMessage(null, null));
        assertEquals("requestId=1 payload=[MASKED]",
            GuardrailsLogPublisher.sanitizedMessage("requestId=1", "payload=[MASKED]"));
    }
}
