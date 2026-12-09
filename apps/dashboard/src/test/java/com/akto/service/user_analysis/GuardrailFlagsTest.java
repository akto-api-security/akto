package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.TraceSummary;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class GuardrailFlagsTest {

    private static AgentQueryRecord span(String traceId, String service, String device, long ts, Boolean violated, String policy) {
        AgentQueryRecord r = new AgentQueryRecord("d" + ts, 1, service, device, "Alice", "sess", "q", "r",
            ts, 0, 0, traceId, "sp" + ts, true, "", "");
        if (violated != null) r.withGuardrail(violated, policy);
        return r;
    }

    @Test
    public void aFlaggedToolSpanFlagsItsTraceEvenWhenNoOtherSpanIsFlagged() {
        List<TraceSummary> out = GuardrailFlags.fromRecords(List.of(
            span("t1", "claude", "dev", 100, null, null),
            span("t1", "claude", "dev", 200, true, "Prompt injection")));
        assertEquals(1, out.size());
        assertEquals("t1", out.get(0).getId());
        assertTrue(out.get(0).isGuardrailViolated());
        assertEquals(List.of("Prompt injection"), out.get(0).getGuardrailPolicies());
        assertEquals(200, out.get(0).getLatestTs());
    }

    @Test
    public void spansWithoutAVerdictOrWithAnAllowedVerdictAreNeverFlagged() {
        assertTrue(GuardrailFlags.fromRecords(List.of(
            span("t1", "claude", "dev", 100, null, null),
            span("t2", "claude", "dev", 100, false, "A"))).isEmpty());
    }

    @Test
    public void policiesAreDistinctPerTraceAndTimingSpansTheFlaggedSpans() {
        List<TraceSummary> out = GuardrailFlags.fromRecords(List.of(
            span("t1", "claude", "dev", 300, true, "B"),
            span("t1", "claude", "dev", 100, true, "A"),
            span("t1", "claude", "dev", 200, true, "A"),
            span("t2", "claude", "dev", 50, true, "")));
        assertEquals(2, out.size());
        assertEquals(List.of("B", "A"), out.get(0).getGuardrailPolicies());
        assertEquals(100, out.get(0).getFirstTs());
        assertEquals(300, out.get(0).getLatestTs());
        assertTrue(out.get(1).getGuardrailPolicies().isEmpty());   // flagged, policy name unknown
        assertTrue(out.get(1).isGuardrailViolated());
    }

    @Test
    public void spansThatCannotBeAttributedAreSkipped() {
        assertTrue(GuardrailFlags.fromRecords(List.of(
            span("", "claude", "dev", 100, true, "A"),
            span("t1", "", "dev", 100, true, "A"),
            span("t1", "claude", "", 100, true, "A"))).isEmpty());
    }
}
