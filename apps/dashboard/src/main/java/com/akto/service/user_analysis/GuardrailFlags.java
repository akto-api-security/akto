package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.utils.elasticsearch.AgentQueryRecord;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the traces in one tick's spans that a guardrail flagged. Pure, so the rules are
 * unit-testable. It looks at every span the tick fetched, tool spans included: a blocked tool call
 * is exactly what a reviewer wants to see, and tool spans never reach the summary stage.
 *
 * A span counts only with an explicit guardrailViolated=true. Spans with no verdict were not
 * evaluated, which is not the same as clean, and are never flagged or cleared by this.
 */
public final class GuardrailFlags {

    private GuardrailFlags() {}

    /**
     * One identity-and-timing item per flagged trace, carrying the distinct policies that fired.
     * Spans without a traceId, service or device cannot be attributed to a person and are skipped.
     */
    public static List<TraceSummary> fromRecords(List<AgentQueryRecord> records) {
        Map<String, TraceSummary> byTrace = new LinkedHashMap<>();
        Map<String, Set<String>> policies = new LinkedHashMap<>();
        for (AgentQueryRecord rec : records) {
            if (!Boolean.TRUE.equals(rec.getGuardrailViolated())) continue;
            if (isBlank(rec.getTraceId()) || isBlank(rec.getServiceId()) || isBlank(rec.getDeviceId())) continue;

            TraceSummary t = byTrace.get(rec.getTraceId());
            if (t == null) {
                t = new TraceSummary();
                t.setId(rec.getTraceId());
                t.setSessionIdentifier(rec.getSessionIdentifier());
                t.setServiceId(rec.getServiceId());
                t.setDeviceId(rec.getDeviceId());
                t.setUserName(rec.getUserName());
                t.setAtlasTraffic(rec.getIsAtlasTraffic());
                t.setFirstTs(rec.getTimeStampMs());
                t.setLatestTs(rec.getTimeStampMs());
                byTrace.put(rec.getTraceId(), t);
                policies.put(rec.getTraceId(), new LinkedHashSet<>());
            }
            t.setFirstTs(Math.min(t.getFirstTs(), rec.getTimeStampMs()));
            t.setLatestTs(Math.max(t.getLatestTs(), rec.getTimeStampMs()));
            if (!isBlank(rec.getGuardrailPolicy())) policies.get(rec.getTraceId()).add(rec.getGuardrailPolicy().trim());
        }
        List<TraceSummary> out = new ArrayList<>();
        for (Map.Entry<String, TraceSummary> e : byTrace.entrySet()) {
            e.getValue().setGuardrailViolated(true);
            e.getValue().setGuardrailPolicies(new ArrayList<>(policies.get(e.getKey())));
            out.add(e.getValue());
        }
        return out;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
