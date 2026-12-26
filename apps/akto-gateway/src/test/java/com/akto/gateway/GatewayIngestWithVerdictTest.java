package com.akto.gateway;

import com.akto.dto.IngestDataBatch;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class GatewayIngestWithVerdictTest {

    private final Gateway gateway = Gateway.getInstance();
    private final DataPublisher previous = gateway.getDataPublisher();
    private final List<IngestDataBatch> published = new ArrayList<>();

    private final boolean previousMarkSkipped = Gateway.markSkippedChecks;

    @After public void restorePublisher() {
        gateway.setDataPublisher(previous);
        Gateway.markSkippedChecks = previousMarkSkipped;
    }

    private Map<String, Object> ingest(Map<String, Object> verdict) throws Exception {
        gateway.setDataPublisher(published::add);
        Map<String, Object> requestData = new HashMap<>();
        requestData.put("path", "/model/m/converse");
        requestData.put("requestPayload", "{\"files\":[{\"name\":\"a.png\",\"contentType\":\"image/png\",\"size\":1024}]}");
        requestData.put("statusCode", "403");
        gateway.ingestWithVerdict(requestData, verdict);
        assertEquals(1, published.size());
        IngestDataBatch batch = published.get(0);
        assertEquals("/model/m/converse", batch.getPath());
        assertEquals("403", batch.getStatusCode());
        assertTrue(batch.getRequestPayload().contains("a.png"));
        @SuppressWarnings("unchecked")
        Map<String, Object> guardrail = new ObjectMapper().readValue(batch.get_guardrail(), Map.class);
        return guardrail;
    }

    // A file verdict (lowercase keys, snake_case metadata as guardrails-service writes it) becomes the
    // trace's guardrail result, policy and rule included.
    @Test public void recordsTheFileVerdictOnTheTrace() throws Exception {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("policy_name", "Block harmful files");
        metadata.put("rule_violated", "Harmful content");
        Map<String, Object> verdict = new HashMap<>();
        verdict.put("allowed", false);
        verdict.put("reason", "harmful content in attachment");
        verdict.put("behaviour", "block");
        verdict.put("metadata", metadata);

        Map<String, Object> guardrail = ingest(verdict);
        assertEquals(Boolean.TRUE, guardrail.get("guardrailViolated"));
        assertEquals("block", guardrail.get("guardrailAction"));
        assertEquals("harmful content in attachment", guardrail.get("guardrailReason"));
        assertEquals("Block harmful files", guardrail.get("guardrailPolicy"));
        assertEquals("Harmful content", guardrail.get("guardrailRule"));
    }

    @Test public void recordsAnAllow() throws Exception {
        Map<String, Object> verdict = new HashMap<>();
        verdict.put("allowed", true);
        Map<String, Object> guardrail = ingest(verdict);
        assertEquals(Boolean.FALSE, guardrail.get("guardrailViolated"));
        assertNull(guardrail.get("guardrailPolicy"));
    }

    private static Map<String, Object> verdict(boolean allowed, String flag) {
        Map<String, Object> verdict = new HashMap<>();
        verdict.put("Allowed", allowed);
        if (flag != null) verdict.put(flag, true);
        return verdict;
    }

    private Object skippedMark(Map<String, Object> verdict) throws Exception {
        published.clear();
        return ingest(verdict).get("guardrailSkipped");
    }

    @Test public void marksAnAllowOnWhichACheckDidNotRun() throws Exception {
        Gateway.markSkippedChecks = true;
        assertEquals(Boolean.TRUE, skippedMark(verdict(true, "incomplete")));
        assertEquals(Boolean.TRUE, skippedMark(verdict(true, "failOpen")));
        assertNull(skippedMark(verdict(true, null)));
    }

    // With both sides checked, the flag sits on the side it happened on.
    @Test public void marksASkipOnEitherSideOfAMergedResult() throws Exception {
        Gateway.markSkippedChecks = true;
        for (String side : new String[] { "requestResult", "responseResult" }) {
            Map<String, Object> merged = verdict(true, null);
            merged.put(side, verdict(true, "incomplete"));
            assertEquals(Boolean.TRUE, skippedMark(merged));
        }
    }

    @Test public void doesNotMarkBlockedTraffic() throws Exception {
        Gateway.markSkippedChecks = true;
        Map<String, Object> merged = verdict(false, null);
        merged.put("requestResult", verdict(true, "incomplete"));
        merged.put("responseResult", verdict(false, null));
        assertNull(skippedMark(merged));
    }

    @Test public void marksNothingWhenTheFlagIsOff() throws Exception {
        Gateway.markSkippedChecks = false;
        assertNull(skippedMark(verdict(true, "incomplete")));
        assertNull(skippedMark(verdict(true, "failOpen")));
    }

    // The http-proxy path's shape (PascalCase verdict, camelCase metadata) still reads.
    @Test public void stillReadsCamelCaseMetadata() throws Exception {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("policyName", "PII");
        Map<String, Object> verdict = new HashMap<>();
        verdict.put("Allowed", false);
        verdict.put("Metadata", metadata);
        assertEquals("PII", ingest(verdict).get("guardrailPolicy"));
    }
}
