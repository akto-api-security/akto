package com.akto.datadog;

import com.akto.jobs.exception.RetryableJobException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Reads spans from Datadog LLM Observability (POST /api/v2/llm-obs/v1/spans/events/search).
 * Shared by the connector's connect-time check (dashboard) and the import job (account-job-executor).
 * Error bodies are never logged or surfaced: Datadog may echo request details.
 */
public final class DatadogLlmObsClient {

    // The site is the only caller-supplied part of the URL, so it is an allow-list, not free text.
    public static final Set<String> SITES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "datadoghq.com", "us3.datadoghq.com", "us5.datadoghq.com", "datadoghq.eu",
            "ap1.datadoghq.com", "ap2.datadoghq.com", "ddog-gov.com")));
    public static final int MAX_PAGE_LIMIT = 1000;

    private static final String SEARCH_PATH = "/api/v2/llm-obs/v1/spans/events/search";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType JSON_TYPE = MediaType.parse("application/vnd.api+json");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).callTimeout(20, TimeUnit.SECONDS).build();

    private final HttpUrl url;
    private final String apiKey;
    private final String appKey;

    public DatadogLlmObsClient(String site, String apiKey, String appKey) {
        if (!isSupportedSite(site)) {
            throw new IllegalArgumentException("Unsupported Datadog site");
        }
        if (isBlank(apiKey) || isBlank(appKey)) {
            throw new IllegalArgumentException("Datadog API key and application key are required");
        }
        this.url = HttpUrl.parse("https://api." + site + SEARCH_PATH);
        this.apiKey = apiKey;
        this.appKey = appKey;
    }

    public static boolean isSupportedSite(String site) {
        return site != null && SITES.contains(site);
    }

    /** Spans (their `attributes`) in [fromMs, toMs], oldest first; mlApp, traceId and cursor are optional. */
    public Page search(long fromMs, long toMs, String mlApp, String traceId, String cursor, int limit)
            throws IOException, RetryableJobException {
        Request request = buildRequest(fromMs, toMs, mlApp, traceId, cursor, limit);
        try (Response response = HTTP.newCall(request).execute()) {
            int code = response.code();
            if (code == 429 || code >= 500) {
                throw new RetryableJobException("Datadog returned HTTP " + code);
            }
            if (code == 401 || code == 403) {
                throw new IOException("Datadog rejected the API key or application key (HTTP " + code + ")");
            }
            if (!response.isSuccessful()) {
                throw new IOException("Datadog returned HTTP " + code);
            }
            ResponseBody body = response.body();
            return parse(body == null ? null : JSON.readTree(body.byteStream()));
        }
    }

    Request buildRequest(long fromMs, long toMs, String mlApp, String traceId, String cursor, int limit)
            throws IOException {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("from", Long.toString(fromMs));
        filter.put("to", Long.toString(toMs));
        if (!isBlank(mlApp)) filter.put("ml_app", mlApp);
        if (!isBlank(traceId)) filter.put("trace_id", traceId);
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("limit", Math.max(1, Math.min(limit, MAX_PAGE_LIMIT)));
        if (!isBlank(cursor)) page.put("cursor", cursor);
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("filter", filter);
        attributes.put("page", page);
        attributes.put("sort", "timestamp");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "spans");
        data.put("attributes", attributes);

        return new Request.Builder().url(url)
                .header("DD-API-KEY", apiKey).header("DD-APPLICATION-KEY", appKey)
                .post(RequestBody.create(JSON.writeValueAsString(Collections.singletonMap("data", data)), JSON_TYPE))
                .build();
    }

    static Page parse(JsonNode root) throws IOException {
        if (root == null || !root.path("data").isArray() || root.hasNonNull("errors")) {
            throw new IOException("Datadog did not return a span list");
        }
        List<JsonNode> spans = new ArrayList<>();
        int malformed = 0;
        for (JsonNode event : root.path("data")) {
            JsonNode attributes = event.path("attributes");
            if (attributes.isObject()) {
                spans.add(attributes);
            } else {
                malformed++;
            }
        }
        String next = root.path("meta").path("page").path("after").asText("");
        return new Page(spans, next.isEmpty() ? null : next, malformed);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static final class Page {
        public final List<JsonNode> spans;
        public final String nextCursor;
        /** Events that carried no usable span attributes; counted by the caller so they are not lost silently. */
        public final int malformed;

        public Page(List<JsonNode> spans, String nextCursor, int malformed) {
            this.spans = spans;
            this.nextCursor = nextCursor;
            this.malformed = malformed;
        }
    }
}
