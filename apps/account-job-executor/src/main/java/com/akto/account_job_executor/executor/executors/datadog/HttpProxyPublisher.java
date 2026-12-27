package com.akto.account_job_executor.executor.executors.datadog;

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
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Sends one trace record to the data ingestion service's /api/http-proxy with request and response
 * guardrails on and ingestion on, so the verdict is stored with the trace.
 */
final class HttpProxyPublisher implements DatadogSpanImport.TracePublisher {

    static final String CONNECTOR_NAME = "datadog";
    // Longer than the guardrails client's own timeout (two sequential calls) plus the Kafka publish.
    private static final long CALL_TIMEOUT_SECONDS = 60;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType JSON_TYPE = MediaType.parse("application/json");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build();

    private final HttpUrl url;
    private final String token;

    HttpProxyPublisher(HttpUrl proxyEndpoint, String token) {
        this.url = proxyEndpoint.newBuilder()
                .setQueryParameter("guardrails", "true")
                .setQueryParameter("response_guardrails", "true")
                .setQueryParameter("ingest_data", "true")
                .setQueryParameter("akto_connector", CONNECTOR_NAME)
                .build();
        this.token = token;
    }

    @Override
    public void publish(Map<String, Object> record) throws IOException, RetryableJobException {
        Request request = new Request.Builder().url(url).header("Authorization", token)
                .post(RequestBody.create(JSON.writeValueAsString(record), JSON_TYPE)).build();
        try (Response response = HTTP.newCall(request).execute()) {
            int code = response.code();
            if (code == 429 || code >= 500) {
                throw new RetryableJobException("Akto ingestion returned HTTP " + code);
            }
            if (code == 401 || code == 403) {
                // The job's token is wrong or expired for every trace, so this is a job failure, not a bad trace.
                throw new IOException("Akto ingestion rejected the job token (HTTP " + code + ")");
            }
            if (!response.isSuccessful()) {
                throw new DatadogSpanImport.PublishRejectedException("Akto ingestion returned HTTP " + code);
            }
            ResponseBody body = response.body();
            JsonNode result = body == null ? null : JSON.readTree(body.byteStream());
            if (result == null || !result.path("success").asBoolean(false)) {
                throw new DatadogSpanImport.PublishRejectedException("Akto ingestion did not confirm the trace");
            }
        }
    }
}
