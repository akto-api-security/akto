package com.akto.gateway;

import com.akto.dao.context.Context;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.apache.commons.lang3.StringUtils;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class EndpointObservationForwarderTest {
    private static final int ACCOUNT_ID = 42;
    private final List<Runnable> queued = new ArrayList<>();
    private final List<String> paths = new ArrayList<>();
    private final List<JsonNode> payloads = new ArrayList<>();
    private final List<String> authHeaders = new ArrayList<>();
    private final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
        paths.add(chain.request().url().encodedPath());
        authHeaders.add(chain.request().header("Authorization"));
        Buffer buffer = new Buffer();
        chain.request().body().writeTo(buffer);
        payloads.add(new ObjectMapper().readTree(buffer.readUtf8()));
        boolean observe = "/api/drift/observe".equals(chain.request().url().encodedPath());
        return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(observe ? 202 : 200).message("test")
                .body(ResponseBody.create(observe ? "{\"status\":\"observed\"}" : "{\"Allowed\":true}", MediaType.get("application/json")))
                .build();
    }).build();

    private final EndpointObservationForwarder forwarder =
            new EndpointObservationForwarder(ACCOUNT_ID, "deployment-token", "http://guardrails.test", queued::add, http);

    private Map<String, Object> hook(String event) {
        Map<String, Object> request = new HashMap<>();
        request.put("path", "/v1/hooks/" + event);
        request.put("client_hook", event);
        request.put("tag", "{\"ai-agent\":\"cursor\",\"hook\":\"" + event + "\",\"ignored\":\"private\"}");
        request.put("requestHeaders", "{\"x-akto-installer-akto_session_id\":\"session\",\"x-cursor-hook\":\""
                + event + "\",\"authorization\":\"private\",\"x-akto-installer-user_email\":\"private\"}");
        request.put("requestPayload", "{\"body\":{\"error\":\"Permission denied\"}}");
        request.put("time", "1760000000000");
        request.put("ip", "alice-laptop");
        request.put("method", "POST");
        request.put("akto_account_id", "untrusted-body-account");
        request.put("akto_connector", "untrusted-body-connector");
        request.put("ingest_data", "true");
        return request;
    }

    private Gateway gateway(EndpointObservationForwarder observer) {
        return new Gateway(new GuardrailsClient("http://guardrails.test", http, (k, v) -> {}), observer);
    }

    @Test public void ingestionOnlyHookQueuesWithoutWaitingForObservation() throws Exception {
        Gateway gateway = gateway(forwarder);
        gateway.setDataPublisher(batch -> {});
        Map<String, Object> request = hook("PostToolUseFailure");
        Map<String, Object> result = Context.withContext(ACCOUNT_ID, () -> gateway.processHttpProxy(request)).call();
        assertEquals(Boolean.TRUE, result.get("success"));
        assertFalse(result.containsKey("guardrailsResult"));
        assertEquals(1, queued.size());
        assertTrue(paths.isEmpty());
        request.put("tag", "changed after queueing");
        queued.remove(0).run();
        assertEquals(Collections.singletonList("/api/drift/observe"), paths);
        assertEquals(Collections.singletonList("deployment-token"), authHeaders);
        JsonNode payload = payloads.get(0);
        assertEquals("{\"ai-agent\":\"cursor\",\"hook\":\"PostToolUseFailure\"}", payload.get("tag").asText());
        assertEquals("{\"x-akto-installer-akto_session_id\":\"session\",\"x-cursor-hook\":\"PostToolUseFailure\"}",
                payload.get("requestHeaders").asText());
        assertFalse(payload.has("akto_account_id"));
        assertFalse(payload.has("akto_connector"));
        assertEquals("1760000000000", payload.get("time").asText());
        assertEquals("alice-laptop", payload.get("ip").asText());
        assertEquals("POST", payload.get("method").asText());
        assertEquals("/v1/hooks/PostToolUseFailure", payload.get("path").asText());
        assertTrue(payload.get("requestPayload").asText().contains("Permission denied"));
    }

    @Test public void inlineValidationDoesNotQueueShadowDelivery() throws Exception {
        Gateway gateway = gateway(forwarder);
        gateway.setDataPublisher(batch -> {});
        for (String flag : Arrays.asList("guardrails", "response_guardrails")) {
            Map<String, Object> request = hook("PreToolUse");
            request.put(flag, "true");
            assertEquals(Boolean.TRUE, Context.withContext(ACCOUNT_ID, () -> gateway.processHttpProxy(request)).call().get("success"));
        }
        assertEquals(Arrays.asList("/api/validate/request", "/api/validate/response"), paths);
        assertTrue(queued.isEmpty());
    }

    @Test public void skipsUnboundTenantAndUnrelatedTraffic() {
        forwarder.forward(hook("PreCompact"), null);
        forwarder.forward(hook("PreCompact"), ACCOUNT_ID + 1);
        forwarder.forward(hook("SessionStart"), ACCOUNT_ID);
        Map<String, Object> request = hook("PreCompact");
        request.put("path", null);
        forwarder.forward(request, ACCOUNT_ID);
        assertTrue(queued.isEmpty());
    }

    @Test public void compactionForwardsOnlyMetadata() {
        Map<String, Object> request = hook("PostCompact");
        request.put("requestPayload", StringUtils.repeat("oversized summary", 10_000));
        request.put("responsePayload", "summary response");
        forwarder.forward(request, ACCOUNT_ID);
        assertEquals(1, queued.size());
        queued.remove(0).run();
        assertFalse(payloads.get(0).has("requestPayload"));
        assertFalse(payloads.get(0).has("responsePayload"));
    }

    @Test public void encodedEnvelopeLimitStopsDelivery() {
        Map<String, Object> request = hook("PostToolUseFailure");
        request.put("requestPayload", StringUtils.repeat('"', 64 * 1024));
        forwarder.forward(request, ACCOUNT_ID);
        queued.remove(0).run();
        assertTrue(paths.isEmpty());
    }

    @Test public void queueRejectionLeavesIngestionSuccessful() throws Exception {
        EndpointObservationForwarder rejecting = new EndpointObservationForwarder(
                ACCOUNT_ID, "deployment-token", "http://guardrails.test",
                work -> { throw new RejectedExecutionException(); }, http);
        Gateway gateway = gateway(rejecting);
        List<String> published = new ArrayList<>();
        gateway.setDataPublisher(batch -> published.add(batch.getPath()));
        Map<String, Object> result = Context.withContext(ACCOUNT_ID, () -> gateway.processHttpProxy(hook("PreCompact"))).call();
        assertEquals(Boolean.TRUE, result.get("success"));
        assertEquals(Collections.singletonList("/v1/hooks/PreCompact"), published);
        assertTrue(paths.isEmpty());
    }

    @Test public void queueWaitCountsAgainstDeliveryBudget() {
        AtomicLong clock = new AtomicLong(System.nanoTime());
        EndpointObservationForwarder waiting = new EndpointObservationForwarder(
                ACCOUNT_ID, "deployment-token", "http://guardrails.test", queued::add, http, clock::get);
        waiting.forward(hook("PreCompact"), ACCOUNT_ID);
        clock.addAndGet(TimeUnit.SECONDS.toNanos(3));
        queued.remove(0).run();
        assertTrue(paths.isEmpty());
    }
}
