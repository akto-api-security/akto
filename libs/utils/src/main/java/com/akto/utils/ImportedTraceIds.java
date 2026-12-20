package com.akto.utils;

import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;

import java.util.List;
import java.util.regex.Pattern;

/** Checks the ids of traces that connectors import whole (New Relic, Datadog) before they are stored. */
public final class ImportedTraceIds {

    static final String NEW_RELIC_PREFIX = "newrelic-";
    static final int MAX_SPANS_PER_TRACE = 2000;
    static final int MAX_SESSION_ID_LENGTH = 200;
    private static final Pattern TRACE_ID = Pattern.compile("(newrelic|datadog)-[a-f0-9-]{36}");

    private ImportedTraceIds() {}

    public static boolean isValidTraceId(String traceId) {
        return traceId != null && TRACE_ID.matcher(traceId).matches();
    }

    /**
     * New Relic records are grouped by their trace id. Datadog records are grouped by Datadog's own session id
     * (or the trace id when there is none), so only its presence and size are checked.
     */
    public static boolean isValidSessionIdentifier(String traceId, String sessionIdentifier) {
        if (!isValidTraceId(traceId) || sessionIdentifier == null || sessionIdentifier.isEmpty()) {
            return false;
        }
        return traceId.startsWith(NEW_RELIC_PREFIX)
                ? traceId.equals(sessionIdentifier)
                : sessionIdentifier.length() <= MAX_SESSION_ID_LENGTH;
    }

    /** Throws IllegalArgumentException unless the trace and every span belong together and are within limits. */
    public static void validateWrite(Trace trace, List<Span> spans) {
        if (trace == null || !isValidTraceId(trace.getId())
                || spans == null || spans.isEmpty() || spans.size() > MAX_SPANS_PER_TRACE) {
            throw new IllegalArgumentException("Invalid imported trace write");
        }
        for (Span span : spans) {
            if (span == null || !trace.getId().equals(span.getTraceId()) || span.getId() == null
                    || !span.getId().startsWith(trace.getId() + ":")) {
                throw new IllegalArgumentException("Invalid imported span write");
            }
        }
    }
}
