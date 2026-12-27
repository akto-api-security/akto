package com.akto.gateway;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.search.MeterNotFoundException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import okhttp3.*;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * Verifies the akto.guardrails.validations counter GuardrailsClient records on every callValidate.
 * A fresh SimpleMeterRegistry is added to the global registry per test so the counters
 * GuardrailsClient registers on Metrics.globalRegistry are observable and isolated.
 */
public class GuardrailsDecisionMetricTest {

    private static final String METRIC = GuardrailsClient.GUARDRAILS_VALIDATIONS_METRIC;
    private static final String ENDPOINT = "/api/validate/request";

    private SimpleMeterRegistry registry;

    @Before
    public void setUp() {
        registry = new SimpleMeterRegistry();
        Metrics.addRegistry(registry);
    }

    @After
    public void tearDown() {
        Metrics.removeRegistry(registry);
        registry.close();
    }

    @Test
    public void sumsOnlyReportedAgentGuardUsageAcrossValidations() {
        OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain ->
            new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("test")
                .header("X-Akto-Model-Calls", "2")
                .header("X-Akto-Model-Calls-With-Usage", "1")
                .header("X-Akto-Input-Tokens", "15")
                .header("X-Akto-Output-Tokens", "2")
                .body(ResponseBody.create("{\"Allowed\":true}", MediaType.get("application/json"))).build()
        ).build();
        GuardrailsClient client = new GuardrailsClient("http://guardrails.test", http, (key, message) -> { });
        AgentGuardUsage usage = new AgentGuardUsage();

        AgentGuardUsage request = new AgentGuardUsage();
        assertEquals(Collections.singletonMap("Allowed", true),
                client.callValidate(new HashMap<>(), ENDPOINT, request));
        usage.recordValidation(false, request);
        AgentGuardUsage response = new AgentGuardUsage();
        client.callValidate(new HashMap<>(), GuardrailsClient.VALIDATE_RESPONSE_ENDPOINT, response);
        usage.recordValidation(true, response);
        usage.countReceivedTokens("a", "abc", String::length);
        Map<String, Object> result = new HashMap<>();
        usage.addToResponse(result, 42L);
        assertEquals(42L, result.get("latencyMs"));
        Map<?, ?> metrics = (Map<?, ?>) result.get("metrics");
        assertFalse(metrics.containsKey("latencyMs"));
        assertEquals(30L, metrics.get("agentGuardInputTokens"));
        assertEquals(4L, metrics.get("agentGuardOutputTokens"));
        assertEquals(34L, metrics.get("agentGuardTotalTokens"));
        assertFalse(metrics.containsKey("modelCalls"));
        assertFalse(((Map<?, ?>) metrics.get("requestValidation")).containsKey("modelCalls"));
        assertFalse(((Map<?, ?>) metrics.get("responseValidation")).containsKey("modelCalls"));
        assertEquals(2L, metrics.get("modelCallsWithUsage"));
        assertEquals(4L, metrics.get("dataIngestionTotalTokens"));
        assertEquals(1L, ((Map<?, ?>) metrics.get("requestValidation")).get("dataIngestionTokens"));
        assertEquals(3L, ((Map<?, ?>) metrics.get("responseValidation")).get("dataIngestionTokens"));
    }

    @Test
    public void onlyCountsTheValidatedSideEvenWhenCached() {
        AgentGuardUsage usage = new AgentGuardUsage();
        AgentGuardUsage response = new AgentGuardUsage();
        response.add(Headers.of("X-Akto-Model-Calls", "0", "X-Akto-Model-Calls-With-Usage", "0"));
        usage.recordValidation(true, response);
        usage.countReceivedTokens("ignored", "abc", String::length);
        assertFalse(usage.metrics().containsKey("requestValidation"));
        assertEquals(3L, usage.metrics().get("dataIngestionTotalTokens"));
        assertEquals(0L, ((Map<?, ?>) usage.metrics().get("responseValidation")).get("agentGuardTotalTokens"));
    }

    @Test
    public void distinguishesCachedVerdictsFromUnreportedUsage() {
        AgentGuardUsage usage = new AgentGuardUsage();
        usage.add(Headers.of("X-Akto-Model-Calls", "0", "X-Akto-Model-Calls-With-Usage", "0"));
        assertEquals(Long.valueOf(0), usage.metrics().get("agentGuardTotalTokens"));
        usage.add(Headers.of("X-Akto-Model-Calls", "1", "X-Akto-Model-Calls-With-Usage", "0",
                "X-Akto-Input-Tokens", "10", "X-Akto-Output-Tokens", "bad"));
        assertEquals(", modelCallsWithUsage: 0", usage.logSuffix());
        usage.markUnavailable();
        assertEquals("", usage.logSuffix());
    }

    /** {@code failure} non-null makes the call throw before any response arrives. */
    private void call(int status, String body, IOException failure) {
        OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
            if (failure != null) throw failure;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("test")
                    .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
        }).build();
        GuardrailsClient client = new GuardrailsClient("http://guardrails.test", http, (key, message) -> { });
        Map<String, Object> request = new HashMap<>();
        request.put("akto_account_id", "untrusted-request-account");
        client.callValidateRequest(request);
    }

    private double count(String decision) {
        try {
            return registry.get(METRIC).tag("endpoint", ENDPOINT).tag("decision", decision).counter().count();
        } catch (MeterNotFoundException e) {
            return 0.0;
        }
    }

    @Test
    public void allowedVerdictIsCounted() {
        double before = count("allowed");
        call(200, "{\"allowed\":true}", null);
        assertEquals(before + 1, count("allowed"), 0.0);
    }

    @Test
    public void blockedVerdictIsCounted() {
        double before = count("blocked");
        call(200, "{\"allowed\":false}", null);
        assertEquals(before + 1, count("blocked"), 0.0);
    }

    @Test
    public void answeredWithoutVerdictIsUnknownNotAllowed() {
        double beforeUnknown = count("unknown");
        double beforeAllowed = count("allowed");
        call(200, "{}", null); // real 200 answer, but no allowed/Allowed field
        assertEquals(beforeUnknown + 1, count("unknown"), 0.0);
        assertEquals(beforeAllowed, count("allowed"), 0.0);
    }

    @Test
    public void failOpenPathsAreCounted() {
        double before = count("fail_open");
        call(0, null, new SocketTimeoutException("timed out")); // transport timeout
        call(500, "{}", null);                                  // non-2xx
        call(200, "broken json", null);                         // unparseable body
        assertEquals(before + 3, count("fail_open"), 0.0);
    }

    @Test
    public void redactionIsCountedViaModifiedTag() {
        double before = count("allowed", true);
        // allowed through, but the payload was redacted
        call(200, "{\"allowed\":true,\"Modified\":true}", null);
        assertEquals(before + 1, count("allowed", true), 0.0);
    }

    private double count(String decision, boolean modified) {
        try {
            return registry.get(METRIC)
                    .tag("endpoint", ENDPOINT).tag("decision", decision)
                    .tag("modified", Boolean.toString(modified)).counter().count();
        } catch (MeterNotFoundException e) {
            return 0.0;
        }
    }
}
