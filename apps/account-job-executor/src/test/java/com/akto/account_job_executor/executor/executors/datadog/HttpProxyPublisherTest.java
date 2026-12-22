package com.akto.account_job_executor.executor.executors.datadog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.akto.jobs.exception.RetryableJobException;
import com.sun.net.httpserver.HttpServer;
import okhttp3.HttpUrl;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

public class HttpProxyPublisherTest {

    private HttpServer server;
    private volatile int status;
    private volatile String responseBody;
    private final AtomicReference<String> query = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/http-proxy", exchange -> {
            query.set(exchange.getRequestURI().getRawQuery());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(read(exchange.getRequestBody()));
            byte[] out = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    @After
    public void stop() {
        server.stop(0);
    }

    private HttpProxyPublisher publisher() {
        return new HttpProxyPublisher(HttpUrl.parse("http://127.0.0.1:" + server.getAddress().getPort() + "/api/http-proxy"), "the-token");
    }

    private void publish(int httpStatus, String response) throws Exception {
        status = httpStatus;
        responseBody = response;
        publisher().publish(Collections.<String, Object>singletonMap("path", "/agent/run"));
    }

    @Test
    public void sendsGuardrailsAndIngestionFlagsAndTheJobToken() throws Exception {
        publish(200, "{\"success\":true}");
        // exact pairs: "guardrails=true" is also a substring of "response_guardrails=true"
        java.util.List<String> pairs = java.util.Arrays.asList(query.get().split("&"));
        for (String flag : new String[]{"guardrails=true", "response_guardrails=true", "ingest_data=true", "akto_connector=datadog"}) {
            assertTrue(flag, pairs.contains(flag));
        }
        assertEquals("the-token", authorization.get());
        assertTrue(body.get().contains("\"path\":\"/agent/run\""));
    }

    @Test
    public void aSuccessResponseThatDoesNotConfirmIsARejectionNotASuccess() throws Exception {
        for (String response : new String[]{"{\"success\":false}", "{}", "not json"}) {
            try {
                publish(200, response);
                fail("must not count as published: " + response);
            } catch (DatadogSpanImport.PublishRejectedException expected) {
                assertFalse(expected.getMessage().isEmpty());
            } catch (IOException expected) {
                // unparseable body is also a failure, never a success
            }
        }
    }

    @Test
    public void unprocessableTraceIsRejectedForThatTraceOnly() throws Exception {
        try {
            publish(422, "{\"success\":false}");
            fail("422 must be a rejection");
        } catch (DatadogSpanImport.PublishRejectedException expected) {
            assertTrue(expected.getMessage().contains("422"));
        }
    }

    @Test
    public void throttlingAndServerErrorsAreRetryable() throws Exception {
        for (int code : new int[]{429, 500, 503}) {
            try {
                publish(code, "{}");
                fail("must be retryable: " + code);
            } catch (RetryableJobException expected) {
                assertTrue(expected.getMessage().contains(Integer.toString(code)));
            }
        }
    }

    @Test
    public void aRejectedTokenFailsTheJobInsteadOfSkippingEveryTrace() throws Exception {
        for (int code : new int[]{401, 403}) {
            try {
                publish(code, "{}");
                fail("must fail the job: " + code);
            } catch (DatadogSpanImport.PublishRejectedException notExpected) {
                fail("an expired token would silently skip every trace");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("token"));
            }
        }
    }
}
