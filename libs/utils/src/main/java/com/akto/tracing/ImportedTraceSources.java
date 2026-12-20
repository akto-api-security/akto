package com.akto.tracing;

import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import com.akto.tracing.datadog.DatadogTraceParser;
import com.akto.tracing.newrelic.NewRelicTraceParser;
import com.akto.utils.elasticsearch.AgentQueryRecord;

import java.io.IOException;

/** Picks the parser for connectors that import whole traces (New Relic, Datadog) by their source tag. */
public final class ImportedTraceSources {

    private ImportedTraceSources() {}

    public static boolean isImported(String source) {
        return NewRelicTraceParser.SOURCE.equals(source) || DatadogTraceParser.SOURCE.equals(source);
    }

    /** Key of the envelope inside the response payload, or null when the source is not an imported-trace source. */
    public static String payloadKey(String source) {
        if (NewRelicTraceParser.SOURCE.equals(source)) return NewRelicTraceParser.PAYLOAD_KEY;
        if (DatadogTraceParser.SOURCE.equals(source)) return DatadogTraceParser.PAYLOAD_KEY;
        return null;
    }

    public static TraceParseResult parse(String source, String payload, int collectionId) throws IOException {
        if (NewRelicTraceParser.SOURCE.equals(source)) return NewRelicTraceParser.parse(payload, collectionId);
        if (DatadogTraceParser.SOURCE.equals(source)) return DatadogTraceParser.parse(payload, collectionId);
        throw new IOException("Unsupported imported trace source: " + source);
    }

    public static AgentQueryRecord toAgentQueryRecord(String source, Span span, Trace trace, int accountId,
                                                      String serviceId) throws IOException {
        if (NewRelicTraceParser.SOURCE.equals(source)) {
            return NewRelicTraceParser.toAgentQueryRecord(span, trace, accountId, serviceId);
        }
        if (DatadogTraceParser.SOURCE.equals(source)) {
            return DatadogTraceParser.toAgentQueryRecord(span, trace, accountId, serviceId);
        }
        throw new IOException("Unsupported imported trace source: " + source);
    }
}
