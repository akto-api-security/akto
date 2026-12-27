package com.akto.gateway;

import com.akto.dao.context.Context;
import com.akto.data_actor.ClientActor;
import com.akto.dto.IngestDataBatch;
import com.akto.log.LoggerMaker;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.Map;


public class Gateway {

    private static final LoggerMaker loggerMaker = new LoggerMaker(Gateway.class, LoggerMaker.LogDb.DATA_INGESTION);
    private static final ObjectMapper objectMapper = new ObjectMapper();

    // The guardrail result travels with the traffic as its own field on the Kafka message, the same
    // way _traces already does. Keeping it out of requestHeaders matters: a recorded header becomes
    // part of the API's schema and its stored sample, and would be replayed during tests.
    private static final String GUARDRAIL_FIELD = "_guardrail";
    // Optional request payload to validate instead of requestPayload, e.g. only the newest user
    // turn of a long conversation. requestPayload is still what gets ingested.
    public static final String GUARDRAILS_REQUEST_PAYLOAD = "guardrailsRequestPayload";
    public static final String GUARDRAILS_RESPONSE_PAYLOAD = "guardrailsResponsePayload";
    // Optional comma-separated policy names the guardrails service narrows its policies to.
    public static final String GUARDRAILS_POLICY_NAME = "policyName";
    // The request side's result alone, next to the merged guardrailsResult, for callers that judge
    // a response after the fact and only record it: their allow/deny must not depend on it.
    public static final String REQUEST_GUARDRAILS_RESULT = "requestGuardrailsResult";
    // Marks traffic that was let through although a check could not run. The same variable turns on
    // skip reporting in guardrails-service. Not final so tests can set it.
    static boolean markSkippedChecks =
        "true".equalsIgnoreCase(System.getenv("GUARDRAILS_SKIP_REPORTING_ENABLED"));
    private static final String TOOL_FAILURE_HOOK_PATH = "/v1/hooks/PostToolUseFailure";
    private static Gateway instance;
    private final GuardrailsClient guardrailsClient;
    private DataPublisher dataPublisher;

    private Gateway() {
        this(new GuardrailsClient());
    }

    Gateway(GuardrailsClient guardrailsClient) {
        this.guardrailsClient = guardrailsClient;
    }

    public static synchronized Gateway getInstance() {
        if (instance == null) {
            instance = new Gateway();
        }
        return instance;
    }

    public Map<String, Object> processHttpProxy(Map<String, Object> requestData) {
        return processHttpProxy(requestData, new AgentGuardUsage());
    }

    public Map<String, Object> processHttpProxy(Map<String, Object> requestData, AgentGuardUsage usage) {
        loggerMaker.infoAndAddToDb(
            "Processing HTTP proxy request - path: {}, method: {}, guardrails: {}, response_guardrails: {}, ingest_data: {}, activityId: {}",
            requestData.get("path"),
            requestData.get("method"),
            requestData.get("guardrails"),
            requestData.get("response_guardrails"),
            requestData.get("ingest_data"),
            requestData.get("activityId"));

        String activityId = getStringField(requestData, "activityId");
        if (activityId != null && !activityId.isEmpty()) {
            return checkHumanApprovalStatus(activityId);
        }

        long start = System.currentTimeMillis();
        try {
            String requestPayload = getStringField(requestData, "requestPayload");
            if (requestPayload == null || requestPayload.isEmpty()) {
                requestPayload = "{}";
                requestData.put("requestPayload", requestPayload);
            }

            Map<String, Object> result = new HashMap<>();

            boolean runRequestGuardrails = "true".equalsIgnoreCase(getStringField(requestData, "guardrails"));
            boolean runResponseGuardrails = "true".equalsIgnoreCase(getStringField(requestData, "response_guardrails"));

            if (shouldForceGuardrailsForAccount(Context.accountId.get())
                || shouldForceGuardrailsForAccount(ClientActor.getAbstractorAccountIdFromEnvOrNull())) {
                runRequestGuardrails = true;
                runResponseGuardrails = true;
            }

            if (runRequestGuardrails || runResponseGuardrails) {
                long guardrailsStart = System.currentTimeMillis();
                Map<String, Object> guardrailsResult = null;

                if (runRequestGuardrails) {
                    Map<String, Object> requestResult = callGuardrails(requestData, false, usage);
                    result.put(REQUEST_GUARDRAILS_RESULT, requestResult);
                    guardrailsResult = mergeGuardrailsResults(guardrailsResult, requestResult);
                }
                if (runResponseGuardrails) {
                    guardrailsResult = mergeGuardrailsResults(guardrailsResult, callGuardrails(requestData, true, usage));
                }

                loggerMaker.infoAndAddToDb("Guardrails call(s) completed - path: {}, latencyMs: {}{}",
                    requestData.get("path"), System.currentTimeMillis() - guardrailsStart, usage.logSuffix());
                result.put("guardrailsResult", guardrailsResult);
                // Must run before ingestData below. Otherwise the result only goes back to the
                // caller, and the trace shows the prompt with no sign of whether it was an attack,
                // which policy was hit, or why it was blocked.
                recordGuardrailVerdict(requestData, guardrailsResult);
            } else if (TOOL_FAILURE_HOOK_PATH.equalsIgnoreCase(getStringField(requestData, "path"))) {
                // The hooks only ingest a failed tool call, and rogue-agent detection has to see the
                // denial. No rule reads it, so no verdict is recorded on the traffic.
                guardrailsClient.callValidateRequest(requestData);
            }

            String ingestData = getStringField(requestData, "ingest_data");
            if ("true".equalsIgnoreCase(ingestData)) {
                long kafkaStart = System.currentTimeMillis();
                ingestData(requestData);
                loggerMaker.infoAndAddToDb("Ingestion publish step completed - path: {}, latencyMs: {}",
                    requestData.get("path"), System.currentTimeMillis() - kafkaStart);
            }

            loggerMaker.infoAndAddToDb("processHttpProxy completed - path: {}, method: {}, totalLatencyMs: {}",
                requestData.get("path"), requestData.get("method"), System.currentTimeMillis() - start);
            result.put("success", true);
            result.put("message", "Request processed successfully");
            return result;

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error processing HTTP proxy request: {}, latencyMs: {}",
                e.getMessage(), System.currentTimeMillis() - start);
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", "Unexpected error: " + e.getMessage());
            error.put("error", e.getMessage());
            return error;
        }
    }

    /** Checks a pending Human Approval activity's status via the same /api/http-proxy path. */
    private Map<String, Object> checkHumanApprovalStatus(String activityId) {
        Map<String, Object> validateRequest = new HashMap<>();
        validateRequest.put("activityId", activityId);
        Map<String, Object> guardrailsResponse = guardrailsClient.callValidateRequest(validateRequest);

        Map<String, Object> result = new HashMap<>();
        result.put("success", true);
        result.put("message", "Approval status checked");
        result.put("guardrailsResult", guardrailsResponse);
        return result;
    }

    private static boolean shouldForceGuardrailsForAccount(Integer accountId) {
        return accountId != null && accountId == 1710118493;
    }

    private Map<String, Object> mergeGuardrailsResults(Map<String, Object> existing, Map<String, Object> incoming) {
        if (existing == null) return incoming;
        if (incoming == null) return existing;

        Map<String, Object> merged = new HashMap<>(existing);
        boolean allowed = isAllowed(existing) && isAllowed(incoming);
        merged.put("Allowed", allowed);
        merged.put("requestResult", existing);
        merged.put("responseResult", incoming);
        return merged;
    }

    private boolean isAllowed(Map<String, Object> result) {
        if (result == null) return false;
        Object val = result.get("Allowed");
        if (val == null) {
            val = result.get("allowed");
        }
        if (val instanceof Boolean) return (Boolean) val;
        if (val != null) return Boolean.parseBoolean(val.toString());
        return false;
    }

    /**
     * Records the guardrail result on the traffic we ingest, so the trace record mini-runtime builds
     * from it saves whether the prompt was an attack, which policy and rule were hit, what was done
     * about it, and why it was blocked.
     *
     * The violated flag is always written, even for clean traffic, so we can tell a checked prompt
     * apart from one that was never checked. The key names are the wire contract with mini-runtime.
     * Errors are only logged: a bad verdict must never stop traffic from being ingested.
     */
    /**
     * Ingests traffic whose guardrails verdict was reached outside processHttpProxy (validate/file),
     * so its trace carries that verdict as an http-proxy call that ran guardrails would.
     */
    public void ingestWithVerdict(Map<String, Object> requestData, Map<String, Object> verdict) {
        recordGuardrailVerdict(requestData, verdict);
        ingestData(requestData);
    }

    private void recordGuardrailVerdict(Map<String, Object> requestData, Map<String, Object> guardrailsResult) {
        if (requestData == null || guardrailsResult == null) return;
        try {
            Map<String, Object> verdict = effectiveVerdict(guardrailsResult);
            Map<String, Object> out = new HashMap<>();

            out.put("guardrailViolated", !isAllowed(guardrailsResult));
            if (markSkippedChecks && isAllowed(guardrailsResult) && hasSkippedCheck(guardrailsResult)) {
                out.put("guardrailSkipped", true);
            }
            putIfNotBlank(out, "guardrailAction", firstNonBlank(verdict, "behaviour", "Behaviour"));
            putIfNotBlank(out, "guardrailReason", firstNonBlank(verdict, "reason", "Reason"));
            putIfNotBlank(out, "guardrailSeverity", firstNonBlank(verdict, "severity", "Severity"));

            Object metaObj = verdict.get("Metadata") != null ? verdict.get("Metadata") : verdict.get("metadata");
            if (metaObj instanceof Map) {
                // guardrails-service writes these snake_case (types.ThreatMetadata); camelCase kept for older senders.
                @SuppressWarnings("unchecked")
                Map<String, Object> meta = (Map<String, Object>) metaObj;
                putIfNotBlank(out, "guardrailPolicy", firstNonBlank(meta, "policy_name", "policyName"));
                putIfNotBlank(out, "guardrailRule", firstNonBlank(meta, "rule_violated", "ruleViolated"));
            }

            requestData.put(GUARDRAIL_FIELD, objectMapper.writeValueAsString(out));
        } catch (Exception e) {
            loggerMaker.warnAndAddToDb("Could not record guardrail result on traffic: " + e.getMessage());
        }
    }

    /**
     * True when a check did not run on either side: guardrails-service says so with "incomplete", and
     * "failOpen" is set here when it could not be reached at all.
     */
    private boolean hasSkippedCheck(Map<String, Object> guardrailsResult) {
        for (Object side : new Object[] { guardrailsResult,
                guardrailsResult.get("requestResult"), guardrailsResult.get("responseResult") }) {
            if (side instanceof Map && (isTrue((Map<?, ?>) side, "incomplete") || isTrue((Map<?, ?>) side, "failOpen"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTrue(Map<?, ?> result, String key) {
        return "true".equalsIgnoreCase(String.valueOf(result.get(key)));
    }

    /**
     * When the request and response results are merged, the merged map only keeps the combined
     * Allowed flag, so the policy, rule and reason have to come from whichever side was violated.
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> effectiveVerdict(Map<String, Object> guardrailsResult) {
        for (String key : new String[] { "requestResult", "responseResult" }) {
            Object side = guardrailsResult.get(key);
            if (side instanceof Map && !isAllowed((Map<String, Object>) side)) {
                return (Map<String, Object>) side;
            }
        }
        return guardrailsResult;
    }

    private String firstNonBlank(Map<String, Object> source, String... keys) {
        for (String key : keys) {
            String val = asString(source.get(key));
            if (!val.isEmpty()) return val;
        }
        return "";
    }

    private String asString(Object val) {
        return val == null ? "" : val.toString().trim();
    }

    private void putIfNotBlank(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isEmpty()) target.put(key, value);
    }

    private Map<String, Object> callGuardrails(Map<String, Object> requestData, boolean isResponse, AgentGuardUsage usage) {
        Map<String, Object> validateRequest = new HashMap<>();
        Object verdictPayload = requestData.get(GUARDRAILS_REQUEST_PAYLOAD);
        validateRequest.put("requestPayload", verdictPayload != null ? verdictPayload : requestData.get("requestPayload"));
        validateRequest.put("contextSource", requestData.get("contextSource"));

        putIfNotNull(validateRequest, requestData, "path");
        putIfNotNull(validateRequest, requestData, "requestHeaders");
        putIfNotNull(validateRequest, requestData, "responseHeaders");
        putIfNotNull(validateRequest, requestData, "method");
        Object verdictResponse = requestData.get(GUARDRAILS_RESPONSE_PAYLOAD);
        if (verdictResponse != null) {
            validateRequest.put("responsePayload", verdictResponse);
        } else {
            putIfNotNull(validateRequest, requestData, "responsePayload");
        }
        putIfNotNull(validateRequest, requestData, "ip");
        putIfNotNull(validateRequest, requestData, "destIp");
        putIfNotNull(validateRequest, requestData, "time");
        putIfNotNull(validateRequest, requestData, "statusCode");
        putIfNotNull(validateRequest, requestData, "type");
        putIfNotNull(validateRequest, requestData, "status");
        putIfNotNull(validateRequest, requestData, "akto_account_id");
        putIfNotNull(validateRequest, requestData, "akto_vxlan_id");
        putIfNotNull(validateRequest, requestData, "is_pending");
        putIfNotNull(validateRequest, requestData, "source");
        putIfNotNull(validateRequest, requestData, "direction");
        putIfNotNull(validateRequest, requestData, "tag");
        putIfNotNull(validateRequest, requestData, "metadata");
        putIfNotNull(validateRequest, requestData, "fullRequest");
        putIfNotNull(validateRequest, requestData, GUARDRAILS_POLICY_NAME);

        String contextSource = getStringField(requestData, "contextSource");
        String endpoint = isResponse ? GuardrailsClient.VALIDATE_RESPONSE_ENDPOINT : GuardrailsClient.VALIDATE_REQUEST_ENDPOINT;
        loggerMaker.infoAndAddToDb("Calling guardrails {}, contextSource: {}", endpoint, contextSource);

        AgentGuardUsage side = new AgentGuardUsage();
        Map<String, Object> guardrailsResponse = guardrailsClient.callValidate(validateRequest, endpoint, side);
        usage.recordValidation(isResponse, side);

        loggerMaker.infoAndAddToDb("Guardrails response - allowed: {}",
            guardrailsResponse != null ? guardrailsResponse.get("Allowed") : "null");

        return guardrailsResponse;
    }

    private void ingestData(Map<String, Object> requestData) {
        IngestDataBatch batch = new IngestDataBatch();
        batch.setPath(getStringField(requestData, "path"));
        batch.setRequestHeaders(getStringField(requestData, "requestHeaders"));
        batch.setResponseHeaders(getStringField(requestData, "responseHeaders"));
        batch.setMethod(getStringField(requestData, "method"));
        batch.setRequestPayload(getStringField(requestData, "requestPayload"));
        batch.setResponsePayload(getStringField(requestData, "responsePayload"));
        batch.setIp(getStringField(requestData, "ip"));
        batch.setDestIp(getStringField(requestData, "destIp"));
        batch.setTime(getStringField(requestData, "time"));
        batch.setStatusCode(getStringField(requestData, "statusCode"));
        batch.setType(getStringField(requestData, "type"));
        batch.setStatus(getStringField(requestData, "status"));
        batch.setAkto_account_id(getStringField(requestData, "akto_account_id"));
        batch.setAkto_vxlan_id(getStringField(requestData, "akto_vxlan_id"));
        batch.setIs_pending(getStringField(requestData, "is_pending"));
        batch.setSource(getStringField(requestData, "source"));
        batch.setDirection(getStringField(requestData, "direction"));
        batch.setProcess_id(getStringField(requestData, "process_id"));
        batch.setSocket_id(getStringField(requestData, "socket_id"));
        batch.setDaemonset_id(getStringField(requestData, "daemonset_id"));
        batch.setEnabled_graph(getStringField(requestData, "enabled_graph"));
        batch.setTag(getStringField(requestData, "tag"));
        batch.set_guardrail(getStringField(requestData, GUARDRAIL_FIELD));
        batch.setRequest_guardrails(String.valueOf("true".equalsIgnoreCase(getStringField(requestData, "guardrails"))));
        batch.setResponse_guardrails(String.valueOf("true".equalsIgnoreCase(getStringField(requestData, "response_guardrails"))));

        if (dataPublisher != null) {
            try {
                dataPublisher.publish(batch);
                // Delivery outcome (queued vs dropped) is logged by the DataPublisher implementation.
                loggerMaker.infoAndAddToDb("Data handed to publisher - path: {}, method: {}",
                    requestData.get("path"), requestData.get("method"));
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error publishing data to Kafka: {}", e.getMessage());
                throw new RuntimeException("Failed to publish data: " + e.getMessage(), e);
            }
        } else {
            loggerMaker.warnAndAddToDb("DataPublisher not configured - data will not be published to Kafka");
        }
    }

    private String getStringField(Map<String, Object> data, String key) {
        Object val = data.get(key);
        return val != null ? val.toString() : null;
    }

    private void putIfNotNull(Map<String, Object> target, Map<String, Object> source, String key) {
        Object val = source.get(key);
        if (val != null) {
            target.put(key, val);
        }
    }

    public DataPublisher getDataPublisher() {
        return dataPublisher;
    }

    public void setDataPublisher(DataPublisher dataPublisher) {
        this.dataPublisher = dataPublisher;
    }
}
