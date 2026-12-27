package com.akto.gateway;

import com.akto.dao.context.Context;
import com.akto.dto.IngestDataBatch;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class GatewayToolFailureHookTest {
    private final List<String> called = new ArrayList<>();
    private final List<IngestDataBatch> published = new ArrayList<>();
    private final OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
        called.add(chain.request().url().encodedPath());
        return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body(ResponseBody.create("{\"Allowed\":true}", MediaType.get("application/json"))).build();
    }).build();

    private Map<String, Object> ingestHook(String hook) throws Exception {
        Gateway gateway = new Gateway(new GuardrailsClient("http://guardrails.test", http, (k, v) -> {}));
        gateway.setDataPublisher(published::add);
        Map<String, Object> request = new HashMap<>();
        request.put("path", "/v1/hooks/" + hook);
        request.put("requestPayload", "{\"body\":{\"tool_name\":\"Bash\",\"error\":\"AccessDenied\"}}");
        request.put("ingest_data", "true");
        return Context.withContext(42, () -> gateway.processHttpProxy(request)).call();
    }

    // Installed hooks send a failed call for ingestion only, in either spelling.
    @Test public void guardrailsSeesAFailedToolCallWithoutStampingAVerdict() throws Exception {
        for (String hook : new String[] {"PostToolUseFailure", "postToolUseFailure"}) {
            called.clear();
            published.clear();
            Map<String, Object> result = ingestHook(hook);
            assertEquals(Collections.singletonList("/api/validate/request"), called);
            assertFalse(result.containsKey("guardrailsResult"));
            assertEquals(1, published.size());
            assertTrue(published.get(0).get_guardrail() == null || published.get(0).get_guardrail().isEmpty());
        }
    }

    @Test public void otherIngestionOnlyHooksAreNotSent() throws Exception {
        ingestHook("SessionStart");
        assertTrue(called.isEmpty());
        assertEquals(1, published.size());
    }
}
