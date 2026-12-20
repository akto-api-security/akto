package com.akto.utils;

import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ImportedTraceIdsTest {

    private static final String UUID = "b7e0990c-ea33-333f-8842-ddae99f593ec";
    private static final String DATADOG = "datadog-" + UUID;
    private static final String NEW_RELIC = "newrelic-" + UUID;

    private static Trace trace(String id) {
        return Trace.builder().id(id).build();
    }

    private static Span span(String traceId, String id) {
        return Span.builder().id(id).traceId(traceId).build();
    }

    @Test
    public void acceptsNewRelicAndDatadogTraceIds() {
        assertTrue(ImportedTraceIds.isValidTraceId(NEW_RELIC));
        assertTrue(ImportedTraceIds.isValidTraceId(DATADOG));
    }

    @Test
    public void rejectsOtherTraceIds() {
        assertFalse(ImportedTraceIds.isValidTraceId(null));
        assertFalse(ImportedTraceIds.isValidTraceId(""));
        assertFalse(ImportedTraceIds.isValidTraceId("other-" + UUID));
        assertFalse(ImportedTraceIds.isValidTraceId("datadog-short"));
        assertFalse(ImportedTraceIds.isValidTraceId(DATADOG + "x"));
        assertFalse(ImportedTraceIds.isValidTraceId("x" + DATADOG));
    }

    @Test
    public void newRelicSessionMustBeItsTraceId() {
        assertTrue(ImportedTraceIds.isValidSessionIdentifier(NEW_RELIC, NEW_RELIC));
        assertFalse(ImportedTraceIds.isValidSessionIdentifier(NEW_RELIC, "some-session"));
    }

    @Test
    public void datadogSessionIsItsOwnSessionOrTheTraceId() {
        assertTrue(ImportedTraceIds.isValidSessionIdentifier(DATADOG, "03ec0a81-46b2-466d-94dd-41a1f1789a0b"));
        assertTrue(ImportedTraceIds.isValidSessionIdentifier(DATADOG, DATADOG));
    }

    @Test
    public void sessionIdentifierIsRequiredAndBounded() {
        assertFalse(ImportedTraceIds.isValidSessionIdentifier(DATADOG, null));
        assertFalse(ImportedTraceIds.isValidSessionIdentifier(DATADOG, ""));
        assertFalse(ImportedTraceIds.isValidSessionIdentifier(DATADOG,
                String.join("", Collections.nCopies(ImportedTraceIds.MAX_SESSION_ID_LENGTH + 1, "s"))));
        assertFalse(ImportedTraceIds.isValidSessionIdentifier("other-" + UUID, "s"));
    }

    @Test
    public void validatesADatadogWrite() {
        ImportedTraceIds.validateWrite(trace(DATADOG), Arrays.asList(span(DATADOG, DATADOG + ":1"), span(DATADOG, DATADOG + ":2")));
    }

    @Test
    public void rejectsABadWrite() {
        List<Span> good = Collections.singletonList(span(DATADOG, DATADOG + ":1"));
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(null, good));
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(trace("other-" + UUID), good));
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(trace(DATADOG), null));
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(trace(DATADOG), new ArrayList<>()));
        // a span of another trace, or one whose id does not start with its trace id, is never written under this trace
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(trace(DATADOG),
                Collections.singletonList(span(NEW_RELIC, NEW_RELIC + ":1"))));
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(trace(DATADOG),
                Collections.singletonList(span(DATADOG, "1"))));
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(trace(DATADOG),
                Collections.singletonList(null)));
    }

    @Test
    public void rejectsMoreSpansThanTheLimit() {
        List<Span> spans = new ArrayList<>();
        for (int i = 0; i <= ImportedTraceIds.MAX_SPANS_PER_TRACE; i++) {
            spans.add(span(DATADOG, DATADOG + ":" + i));
        }
        assertThrows(IllegalArgumentException.class, () -> ImportedTraceIds.validateWrite(trace(DATADOG), spans));
    }
}
