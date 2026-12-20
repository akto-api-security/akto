package com.akto.datadog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

import java.io.IOException;

public class DatadogLlmObsClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    public void parsesSpansAndTheNextCursor() throws Exception {
        DatadogLlmObsClient.Page page = DatadogLlmObsClient.parse(JSON.readTree(
                "{\"data\":[{\"id\":\"1\",\"type\":\"span\",\"attributes\":{\"span_id\":\"a\"}},"
                        + "{\"id\":\"2\",\"type\":\"span\"}],\"meta\":{\"page\":{\"after\":\"cur\"}}}"));
        assertEquals(1, page.spans.size());
        assertEquals("a", page.spans.get(0).path("span_id").asText());
        assertEquals("cur", page.nextCursor);
        assertEquals(1, page.malformed);
    }

    @Test
    public void lastPageHasNoCursor() throws Exception {
        assertNull(DatadogLlmObsClient.parse(JSON.readTree("{\"data\":[],\"meta\":{\"page\":{}}}")).nextCursor);
        assertNull(DatadogLlmObsClient.parse(JSON.readTree("{\"data\":[]}")).nextCursor);
    }

    @Test
    public void anUnexpectedBodyIsAnErrorNotAnEmptyList() throws Exception {
        for (String body : new String[]{"{}", "{\"data\":{}}", "{\"data\":[],\"errors\":[\"bad\"]}", "[]"}) {
            try {
                DatadogLlmObsClient.parse(JSON.readTree(body));
                fail("must fail for " + body);
            } catch (IOException expected) {
                // a failed read must never look like "no spans"
            }
        }
        try {
            DatadogLlmObsClient.parse(null);
            fail("a missing body must fail");
        } catch (IOException expected) {
            // same rule for a missing body
        }
    }

    @Test
    public void onlyKnownSitesAreAccepted() {
        assertTrue(DatadogLlmObsClient.isSupportedSite("datadoghq.com"));
        assertTrue(DatadogLlmObsClient.isSupportedSite("datadoghq.eu"));
        for (String bad : new String[]{null, "", "evil.com", "datadoghq.com.evil.com", "datadoghq.com/", "api.datadoghq.com"}) {
            assertFalse(String.valueOf(bad), DatadogLlmObsClient.isSupportedSite(bad));
        }
    }

    @Test
    public void constructorRefusesAnUnknownSiteAndBlankKeys() {
        for (String[] args : new String[][]{{"evil.com", "a", "b"}, {"datadoghq.com", "", "b"}, {"datadoghq.com", "a", " "}}) {
            try {
                new DatadogLlmObsClient(args[0], args[1], args[2]);
                fail("must refuse " + args[0]);
            } catch (IllegalArgumentException expected) {
                // refused
            }
        }
    }

    @Test
    public void requestUsesTheDocumentedHeadersAndContentType() throws Exception {
        okhttp3.Request request = new DatadogLlmObsClient("datadoghq.com", "api-key", "app-key")
                .buildRequest(1000L, 2000L, "my-app", "trace-1", "cur", 5000);
        assertEquals("api-key", request.header("DD-API-KEY"));
        assertEquals("app-key", request.header("DD-APPLICATION-KEY"));
        assertEquals("application/vnd.api+json", request.body().contentType().toString().split(";")[0]);
        assertEquals("https://api.datadoghq.com/api/v2/llm-obs/v1/spans/events/search", request.url().toString());
        okio.Buffer body = new okio.Buffer();
        request.body().writeTo(body);
        com.fasterxml.jackson.databind.JsonNode attributes = JSON.readTree(body.readUtf8()).path("data").path("attributes");
        assertEquals("1000", attributes.path("filter").path("from").asText());
        assertEquals("trace-1", attributes.path("filter").path("trace_id").asText());
        assertEquals("cur", attributes.path("page").path("cursor").asText());
        assertEquals(1000, attributes.path("page").path("limit").asInt());
    }
}
