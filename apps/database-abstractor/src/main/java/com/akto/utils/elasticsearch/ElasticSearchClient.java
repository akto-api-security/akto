package com.akto.utils.elasticsearch;

import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.utils.ImportedTraceIds;
import com.akto.util.http_util.CoreHTTPClient;
import com.akto.util.SecretUtils;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * ES REST client for agentic query records.
 * Configured by env vars: ES_HOST, ES_USERNAME, ES_PASSWORD, ES_INDEX_AGENT_QUERY.
 * If unset, isConfigured() returns false and all operations silently no-op.
 */
public class ElasticSearchClient {

    private static final LoggerMaker logger = new LoggerMaker(ElasticSearchClient.class, LogDb.DB_ABS);

    private static final String ES_HOST = SecretUtils.readSecret("ES_HOST");
    private static final String ES_API_KEY = SecretUtils.readSecret("ES_API_KEY");
    private static final String ES_INDEX = System.getenv("ES_INDEX_AGENT_QUERY");

    private static final int MAX_QUERY_RESULTS = 500;
    private static final MediaType JSON_MEDIA = MediaType.parse("application/json");
    private static final MediaType NDJSON_MEDIA = MediaType.parse("application/x-ndjson");

    private static final ElasticSearchClient INSTANCE = new ElasticSearchClient();
    public static ElasticSearchClient instance() { return INSTANCE; }

    private final OkHttpClient http;

    private ElasticSearchClient() {
        this.http = CoreHTTPClient.client.newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build();
    }

    public boolean isConfigured() {
        return ES_HOST != null && !ES_HOST.isEmpty()
            && ES_INDEX != null && !ES_INDEX.isEmpty();
    }

    /**
     * Bulk-indexes a batch of agent query records into ES.
     * Maps timeStampMs → timestamp at write time. Fire-and-forget; errors are logged only.
     */
    public void bulkIndexAgentQueryRecords(List<AgentQueryRecord> records) {
        if (records == null || records.isEmpty()) return;
        logger.info("Bulk indexing agent query records: " + records.size());
        if (!isConfigured()) {
            logger.error("ElasticSearchClient not configured, skipping bulk index. ES_HOST set: "
                + (ES_HOST != null && !ES_HOST.isEmpty()) + ", ES_INDEX_AGENT_QUERY set: "
                + (ES_INDEX != null && !ES_INDEX.isEmpty()));
            return;
        }
        StringBuilder ndjson = new StringBuilder();
        for (AgentQueryRecord r : records) {
            try {
                JSONObject doc = new JSONObject()
                    .put("accountId",         r.getAccountId())
                    .put("serviceId",         r.getServiceId())
                    .put("deviceId",          r.getDeviceId())
                    .put("userName",          r.getUserName())
                    .put("sessionIdentifier", r.getSessionIdentifier())
                    .put("queryPayload",      r.getQueryPayload())
                    .put("responsePayload",   r.getResponsePayload())
                    .put("timestamp",         r.getTimeStampMs())
                    .put("inputTokens",       r.getInputTokens())
                    .put("outputTokens",      r.getOutputTokens())
                    .put("isAtlasTraffic",    r.isAtlasTraffic())
                    .put("traceId",           r.getTraceId())
                    .put("spanId",            r.getSpanId());

                // Guardrail result: whether a policy was hit, which policy and rule, what was done
                // about it, and why. Saved on the trace so an investigation does not have to look up
                // the threat event separately. Written only when guardrails actually ran - otherwise
                // the trace would claim a clean result for a prompt that was never checked.
                if (r.getGuardrailViolated() != null) {
                    doc.put("guardrailViolated", r.getGuardrailViolated())
                       .put("guardrailAction",   emptyIfNull(r.getGuardrailAction()))
                       .put("guardrailPolicy",   emptyIfNull(r.getGuardrailPolicy()))
                       .put("guardrailRule",     emptyIfNull(r.getGuardrailRule()))
                       .put("guardrailReason",   emptyIfNull(r.getGuardrailReason()))
                       .put("guardrailSeverity", emptyIfNull(r.getGuardrailSeverity()));
                }
                if (r.getImportedSpan() == null) {
                    ndjson.append("{\"index\":{}}\n").append(doc.put("topicProcessed", false)).append('\n');
                } else if (validImportedSpan(r)) {
                    JSONObject importedSpan = new JSONObject(r.getImportedSpan());
                    if (!importedSpan.has("parentSpanId")) importedSpan.put("parentSpanId", JSONObject.NULL);
                    doc.put("importedSpan", importedSpan);
                    JSONObject action = new JSONObject().put("update", new JSONObject()
                            .put("_id", r.getDocId()).put("retry_on_conflict", 3));
                    JSONObject update = new JSONObject().put("doc", doc)
                            .put("upsert", new JSONObject(doc.toString()).put("topicProcessed", false));
                    ndjson.append(action).append('\n').append(update).append('\n');
                } else {
                    logger.error("Invalid imported span: traceId=" + r.getTraceId() + " spanId=" + r.getSpanId());
                }
            } catch (JSONException e) {
                logger.error("Failed to serialize AgentQueryRecord: " + e.getMessage());
            }
        }

        if (ndjson.length() == 0) return;

        String url = trimTrailingSlash(ES_HOST) + "/" + ES_INDEX + "/_bulk";
        logger.info("ES bulk index request: url=" + url + ", docs=" + records.size());
        Request.Builder rb = new Request.Builder()
            .url(url)
            .method("POST", RequestBody.create(ndjson.toString(), NDJSON_MEDIA))
            .addHeader("Content-Type", "application/x-ndjson");
        addAuthHeader(rb);

        try (Response resp = http.newCall(rb.build()).execute()) {
            ResponseBody respBody = resp.body();
            String bodyText = respBody != null ? respBody.string() : "";

            if (!resp.isSuccessful()) {
                logger.error("ES bulk index failed (" + resp.code() + ") for " + url + ": " + bodyText);
                return;
            }

            try {
                JSONObject bulkResponse = new JSONObject(bodyText);
                if (bulkResponse.optBoolean("errors", false)) {
                    logger.error("ES bulk index had per-item errors for " + url + ": " + bodyText);
                } else {
                    logger.info("ES bulk index successful for " + url + ", took=" + bulkResponse.optInt("took", -1) + "ms");
                }
            } catch (JSONException e) {
                logger.error("ES bulk index response was not valid JSON for " + url + ": " + bodyText);
            }
        } catch (Exception e) {
            logger.error("ES bulk index error for " + url + ": " + e, e);
        }
    }

    private static boolean validImportedSpan(AgentQueryRecord record) {
        String traceId = record.getTraceId();
        String spanId = record.getSpanId();
        return ImportedTraceIds.isValidTraceId(traceId) && spanId != null
                && spanId.startsWith(traceId + ":") && spanId.length() <= 180
                && ImportedTraceIds.isValidSessionIdentifier(traceId, record.getSessionIdentifier()) && !record.isAtlasTraffic()
                && (record.getAccountId() + ":" + spanId).equals(record.getDocId());
    }

    public List<AgentQueryRecord> scrollQueryData(int accountId, String spanId) {
        List<AgentQueryRecord> res = new ArrayList<>();
        if (!isConfigured() || spanId == null || spanId.isEmpty()) return res;

        try {
            String body = buildQuery(accountId, spanId).toString();
            String url = trimTrailingSlash(ES_HOST) + "/" + ES_INDEX + "/_search";
            JSONObject response = httpPost(url, body);
            if (response == null) return res;

            JSONArray hits = extractHits(response);
            if (hits == null) return res;

            for (int i = 0; i < hits.length(); i++) {
                AgentQueryRecord rec = parseHit(hits.getJSONObject(i));
                if (rec != null) {
                    res.add(rec);
                }
            }
        } catch (Exception e) {
            logger.error("Error querying ES for accountId " + accountId + ", spanId " + spanId + ": " + e.getMessage());
        }
        return res;
    }

    private JSONObject buildQuery(int accountId, String spanId) throws JSONException {
        JSONArray must = new JSONArray()
            .put(new JSONObject().put("term", new JSONObject().put("accountId", accountId)))
            .put(new JSONObject().put("term", new JSONObject().put("spanId.keyword", spanId)));

        JSONObject query = new JSONObject().put("bool", new JSONObject().put("must", must));

        return new JSONObject()
            .put("size", MAX_QUERY_RESULTS)
            .put("sort", new JSONArray().put(new JSONObject().put("timestamp", new JSONObject().put("order", "desc"))))
            .put("query", query);
    }

    private JSONArray extractHits(JSONObject response) {
        JSONObject outer = response.optJSONObject("hits");
        if (outer == null) return null;
        return outer.optJSONArray("hits");
    }

    private AgentQueryRecord parseHit(JSONObject hit) {
        JSONObject source = hit.optJSONObject("_source");
        if (source == null) return null;

        String queryPayload = source.optString("queryPayload", "");
        if (queryPayload.isEmpty()) return null;

        return new AgentQueryRecord(
            hit.optString("_id", ""),
            source.optInt("accountId", 0),
            source.optString("serviceId", ""),
            source.optString("deviceId", ""),
            source.optString("userName", ""),
            source.optString("sessionIdentifier", ""),
            queryPayload,
            source.optString("responsePayload", ""),
            source.optLong("timestamp", 0L),
            source.optInt("inputTokens", 0),
            source.optInt("outputTokens", 0),
            source.optString("traceId", ""),
            source.optString("spanId", ""),
            source.optBoolean("isAtlasTraffic", false),
            source.optBoolean("topicProcessed", false),
            null,
            source.has("guardrailViolated") ? source.optBoolean("guardrailViolated") : null,
            source.optString("guardrailAction", ""),
            source.optString("guardrailPolicy", ""),
            source.optString("guardrailRule", ""),
            source.optString("guardrailReason", ""),
            source.optString("guardrailSeverity", "")
        );
    }

    private JSONObject httpPost(String url, String body) {
        Request.Builder rb = new Request.Builder()
            .url(url)
            .method("POST", RequestBody.create(body, JSON_MEDIA))
            .addHeader("Content-Type", "application/json");
        addAuthHeader(rb);

        try (Response resp = http.newCall(rb.build()).execute()) {
            if (!resp.isSuccessful()) {
                logger.error("ES request failed (" + resp.code() + ") for " + url);
                return null;
            }
            ResponseBody rbody = resp.body();
            if (rbody == null) return null;
            return new JSONObject(rbody.string());
        } catch (Exception e) {
            logger.error("ES request error for " + url + ": " + e.getMessage());
            return null;
        }
    }

    private void addAuthHeader(Request.Builder rb) {
        if (ES_API_KEY != null && !ES_API_KEY.isEmpty()) {
            rb.addHeader("Authorization", "ApiKey " + ES_API_KEY);
        }
    }

    private static String trimTrailingSlash(String s) {
        if (s == null) return "";
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    // org.json throws on a null value, so missing guardrail fields have to be saved as "".
    private static String emptyIfNull(String s) {
        return s == null ? "" : s;
    }
}
