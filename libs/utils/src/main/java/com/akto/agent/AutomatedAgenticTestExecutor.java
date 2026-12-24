package com.akto.agent;

import com.akto.data_actor.ClientActor;
import com.akto.dto.OriginalHttpRequest;
import com.akto.dto.OriginalHttpResponse;
import com.akto.dto.RawApi;
import com.akto.dto.testing.AiSummaryEntry;
import com.akto.dto.testing.SmartAgentConfig;
import com.akto.dto.testing.SmartAgentKnowledgeFile;
import com.akto.dto.testing.TestResult;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.Constants;
import com.akto.util.http_util.CoreHTTPClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import okhttp3.*;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.akto.runtime.utils.Utils.convertOriginalReqRespToString;

public class AutomatedAgenticTestExecutor {

    private static final LoggerMaker loggerMaker = new LoggerMaker(AutomatedAgenticTestExecutor.class, LogDb.TESTING);
    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final Gson gson = new Gson();
    private static final Type STRING_MAP_TYPE = new TypeToken<Map<String, String>>() {}.getType();

    private static final String BASE_URL = Constants.AUTOMATED_AGENT_BASE_URL;
    private static final String EXECUTE_ENDPOINT = "/pentest";
    private static final String VERIFY_ENDPOINT = "/verify";

    private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.MINUTES)
            .build();

    // verifying one finding is a few requests and one validator call; must finish inside the 5 min per-test timeout
    private static final OkHttpClient verifyHttpClient = httpClient.newBuilder()
            .readTimeout(2, TimeUnit.MINUTES)
            .callTimeout(2, TimeUnit.MINUTES)
            .build();

    private final String baseUrl;

    public AutomatedAgenticTestExecutor() {
        this(BASE_URL);
    }

    // The smart testing service's address; tests point it at a local server.
    AutomatedAgenticTestExecutor(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public PentestExecutionResult executeAgenticTest(RawApi testReq, String testSubType) {
        return executeAgenticTest(testReq, testSubType, null);
    }

    /** userPrompt: the run's custom prompt for smart testing (values to use or to look up); null sends none. */
    public PentestExecutionResult executeAgenticTest(RawApi testReq, String testSubType, String userPrompt) {
        return executeAgenticTest(testReq, testSubType, userPrompt, null);
    }

    /** smartAgent: the run's smart agent (skills, knowledge base, ...); null sends none. */
    public PentestExecutionResult executeAgenticTest(RawApi testReq, String testSubType, String userPrompt, SmartAgentConfig smartAgent) {
        return executeAgenticTest(testReq, testSubType, userPrompt, smartAgent, null);
    }

    /**
     * runContext: which test run this call belongs to (see {@link #runContext}), so the service can show it live;
     * null or empty sends none.
     */
    public PentestExecutionResult executeAgenticTest(RawApi testReq, String testSubType, String userPrompt, SmartAgentConfig smartAgent,
                                                     Map<String, Object> runContext) {
        return executeAgenticTest(testReq, testSubType, userPrompt, smartAgent, runContext, null);
    }

    /** useMemory: the run's choice about memory of earlier scans; null sends nothing (smart testing's default). */
    public PentestExecutionResult executeAgenticTest(RawApi testReq, String testSubType, String userPrompt, SmartAgentConfig smartAgent,
                                                     Map<String, Object> runContext, Boolean useMemory) {
        return executeAgenticTest(testReq, testSubType, userPrompt, smartAgent, runContext, useMemory, null);
    }

    /** identities: other users' logins (see {@link #identity}) that access tests compare with the request's own; null sends none. */
    public PentestExecutionResult executeAgenticTest(RawApi testReq, String testSubType, String userPrompt, SmartAgentConfig smartAgent,
                                                     Map<String, Object> runContext, Boolean useMemory,
                                                     List<Map<String, Object>> identities) {
        try {
            String body = buildRequestBody(testReq, testSubType, userPrompt, smartAgent, runContext, useMemory, identities);
            RequestBody requestBody = RequestBody.create(body, MediaType.parse("application/json"));

            Request.Builder requestBuilder = new Request.Builder()
                    .url(baseUrl + EXECUTE_ENDPOINT)
                    .post(requestBody)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "application/json");
            String authToken = ClientActor.getAuthToken();
            if (authToken != null && !authToken.isEmpty()) {
                requestBuilder.addHeader(ClientActor.AUTHORIZATION, authToken);
            }
            Request request = requestBuilder.build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    String responseBody = response.body() != null ? response.body().string() : "";
                    loggerMaker.errorAndAddToDb("AutomatedAgenticTestExecutor: request failed with status " + response.code() + ", body: " + responseBody);
                    return new PentestExecutionResult(Collections.emptyList(), null);
                }
                String responseBody = response.body() != null ? response.body().string() : null;
                if (responseBody == null || responseBody.isEmpty()) {
                    return new PentestExecutionResult(Collections.emptyList(), null);
                }
                List<TestResult> results = new ArrayList<>();
                JsonNode root = objectMapper.readTree(responseBody);
                List<AiSummaryEntry> aiSummaryTraces = extractRootAiSummaryTraces(root);
                JsonNode arr = root.has("attempts") ? root.get("attempts") : root;
                for (JsonNode node : arr) {
                    TestResult result = new TestResult();
                    result.setMessage(buildAttemptMessageFromPentestEvidence(node));
                    result.setVulnerable(node.has("vulnerable") && node.get("vulnerable").asBoolean());
                    result.setPercentageMatch(node.has("percentageMatch") ? node.get("percentageMatch").asDouble() : 0.0);
                    TestResult.Confidence confidence = TestResult.Confidence.HIGH;
                    // get it from severity field
                    if (node.has("severity")) {
                        try { confidence = TestResult.Confidence.valueOf(node.get("severity").asText().toUpperCase());} catch (Exception ignored) {}
                    }
                    result.setConfidence(confidence);
                    List<String> errors = new ArrayList<>();
                    if (node.has("errors") && node.get("errors").isArray()) {
                        node.get("errors").forEach(e -> errors.add(e.asText()));
                    }
                    result.setErrors(errors);
                    result.setResultTypeAgentic(true);
                    results.add(result);
                }
                String skipReason = root.path("skipped").asBoolean(false) && root.hasNonNull("skipReason") ? root.get("skipReason").asText() : null;
                return new PentestExecutionResult(results, aiSummaryTraces, skipReason);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("AutomatedAgenticTestExecutor: error executing agentic test: " + e.getMessage());
            return new PentestExecutionResult(Collections.emptyList(), null);
        }
    }

    /**
     * POST /verify: the service runs its proof gate and validator on one attempt a YAML template reported
     * vulnerable. Empty results mean it couldn't judge it (skipped, error, timeout), so the template's verdict stands.
     */
    public PentestExecutionResult verifyFinding(RawApi original, RawApi finding, String testSubType) {
        return verifyFinding(original, finding, testSubType, null);
    }

    public PentestExecutionResult verifyFinding(RawApi original, RawApi finding, String testSubType, SmartAgentConfig smartAgent) {
        try {
            JsonNode payload = objectMapper.readTree(buildRequestBody(original, testSubType, null, smartAgent));
            JsonNode findingNode = objectMapper.readTree(buildRequestBody(finding, testSubType));
            ((ObjectNode) findingNode).remove("testSubType");
            ((ObjectNode) findingNode).remove("digestAuth");
            ((ObjectNode) payload).set("finding", findingNode);
            RequestBody requestBody = RequestBody.create(objectMapper.writeValueAsString(payload), MediaType.parse("application/json"));

            Request.Builder requestBuilder = new Request.Builder()
                    .url(baseUrl + VERIFY_ENDPOINT)
                    .post(requestBody)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "application/json");
            String authToken = ClientActor.getAuthToken();
            if (authToken != null && !authToken.isEmpty()) {
                requestBuilder.addHeader(ClientActor.AUTHORIZATION, authToken);
            }

            try (Response response = verifyHttpClient.newCall(requestBuilder.build()).execute()) {
                String responseBody = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    loggerMaker.errorAndAddToDb("AutomatedAgenticTestExecutor: verify failed with status " + response.code() + ", body: " + responseBody);
                    return new PentestExecutionResult(Collections.emptyList(), null);
                }
                JsonNode root = objectMapper.readTree(responseBody);
                if (root == null || !root.has("attempts")) {
                    return new PentestExecutionResult(Collections.emptyList(), null);
                }
                List<TestResult> results = new ArrayList<>();
                for (JsonNode node : root.get("attempts")) {
                    TestResult result = new TestResult();
                    result.setMessage(buildAttemptMessageFromPentestEvidence(node));
                    result.setVulnerable(node.has("vulnerable") && node.get("vulnerable").asBoolean());
                    results.add(result);
                }
                return new PentestExecutionResult(results, extractRootAiSummaryTraces(root));
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("AutomatedAgenticTestExecutor: error verifying finding: " + e.getMessage());
            return new PentestExecutionResult(Collections.emptyList(), null);
        }
    }

    private static List<AiSummaryEntry> extractRootAiSummaryTraces(JsonNode root) {
        if (root == null || !root.has("aiSummaryTraces") || !root.get("aiSummaryTraces").isArray()) {
            return null;
        }
        List<AiSummaryEntry> entries = new ArrayList<>();
        for (JsonNode item : root.get("aiSummaryTraces")) {
            if (item == null || item.isNull()) {
                continue;
            }
            AiSummaryEntry entry = new AiSummaryEntry();
            if (item.has("phase") && !item.get("phase").isNull()) {
                entry.setPhase(item.get("phase").asText());
            }
            if (item.has("attempt") && !item.get("attempt").isNull()) {
                entry.setAttempt(item.get("attempt").asInt());
            }
            if (item.has("content") && !item.get("content").isNull()) {
                entry.setContent(item.get("content").asText());
            }
            entries.add(entry);
        }
        return entries.isEmpty() ? null : entries;
    }

    /**
     * The /pentest run context: the testing run result summary it belongs to and the API under test.
     * Null when no summary id is known; null fields are left out.
     */
    public static Map<String, Object> runContext(String testingRunResultSummaryId, Integer apiCollectionId, String method, String url) {
        if (testingRunResultSummaryId == null || testingRunResultSummaryId.isEmpty()) {
            return null;
        }
        Map<String, Object> out = new HashMap<>();
        out.put("testingRunResultSummaryId", testingRunResultSummaryId);
        if (apiCollectionId != null) out.put("apiCollectionId", apiCollectionId);
        if (method != null) out.put("method", method);
        if (url != null) out.put("url", url);
        return out;
    }

    /**
     * Another user's login, as smart testing takes it: what a request carries once the role's credentials are on it.
     * Only what differs from the original request is sent. Null when nothing differs (the role adds no credential of
     * its own, or the same one).
     */
    public static Map<String, Object> identity(String name, String role, OriginalHttpRequest original, OriginalHttpRequest asRole) {
        if (original == null || asRole == null) {
            return null;
        }
        Map<String, String> before = flatHeaders(original.getHeaders());
        Map<String, String> headers = new HashMap<>();
        for (Map.Entry<String, String> header : flatHeaders(asRole.getHeaders()).entrySet()) {
            if (!header.getValue().isEmpty() && !header.getValue().equals(before.get(header.getKey()))) {
                headers.put(header.getKey(), header.getValue());
            }
        }
        Map<String, String> digestAuth = null;
        if (asRole.getDigestAuthUsername() != null && asRole.getDigestAuthPassword() != null
                && !asRole.getDigestAuthUsername().equals(original.getDigestAuthUsername())) {
            digestAuth = new HashMap<>();
            digestAuth.put("username", asRole.getDigestAuthUsername());
            digestAuth.put("password", asRole.getDigestAuthPassword());
        }
        if (headers.isEmpty() && digestAuth == null) {
            return null;
        }
        Map<String, Object> out = new HashMap<>();
        out.put("name", name);
        out.put("role", role);
        out.put("headers", headers);
        if (digestAuth != null) out.put("digestAuth", digestAuth);
        return out;
    }

    private static Map<String, String> flatHeaders(Map<String, List<String>> headers) {
        Map<String, String> out = new HashMap<>();
        if (headers == null) return out;
        for (Map.Entry<String, List<String>> header : headers.entrySet()) {
            if (header.getKey() == null || header.getValue() == null || header.getValue().isEmpty()) continue;
            out.put(header.getKey().toLowerCase(), String.join("; ", header.getValue()));
        }
        return out;
    }

    private String buildRequestBody(RawApi testReq, String testSubType) throws Exception {
        return buildRequestBody(testReq, testSubType, null, null);
    }

    private String buildRequestBody(RawApi testReq, String testSubType, String userPrompt, SmartAgentConfig smartAgent) throws Exception {
        return buildRequestBody(testReq, testSubType, userPrompt, smartAgent, null, null, null);
    }

    private String buildRequestBody(RawApi testReq, String testSubType, String userPrompt, SmartAgentConfig smartAgent,
                                    Map<String, Object> runContext, Boolean useMemory,
                                    List<Map<String, Object>> identities) throws Exception {
        OriginalHttpRequest req = testReq.getRequest();
        OriginalHttpResponse resp = testReq.getResponse();

        Map<String, Object> requestMap = new HashMap<>();
        requestMap.put("method", req.getMethod());
        requestMap.put("url", req.getUrl());
        requestMap.put("headers", flattenHeaders(req.getHeaders()));
        requestMap.put("body", parseBodyToObject(req.getBody()));
        requestMap.put("type", req.getType());
        requestMap.put("queryParams", req.getQueryParams());

        Map<String, Object> responseMap = new HashMap<>();
        if (resp != null) {
            responseMap.put("status_code", resp.getStatusCode());
            responseMap.put("headers", flattenHeaders(resp.getHeaders()));
            responseMap.put("body", parseBodyToObject(resp.getBody()));
        }

        Map<String, Object> payload = new HashMap<>();
        payload.put("testSubType", testSubType != null ? testSubType : "");
        payload.put("request", requestMap);
        payload.put("response", responseMap);

        // Digest credentials are kept outside the headers map (see DigestAuthParam): the Authorization
        // header only exists after the server's 401 challenge, so the service runs that exchange itself.
        if (req.getDigestAuthUsername() != null && req.getDigestAuthPassword() != null) {
            Map<String, String> digestAuth = new HashMap<>();
            digestAuth.put("username", req.getDigestAuthUsername());
            digestAuth.put("password", req.getDigestAuthPassword());
            payload.put("digestAuth", digestAuth);
        }
        if (userPrompt != null && !userPrompt.trim().isEmpty()) {
            payload.put("userPrompt", userPrompt.trim());
        }
        if (smartAgent != null) {
            payload.put("smartAgent", smartAgentOf(smartAgent));
        }
        if (runContext != null && !runContext.isEmpty()) {
            payload.put("runContext", runContext);
        }
        if (useMemory != null) {
            payload.put("useMemory", useMemory);
        }
        if (identities != null && !identities.isEmpty()) {
            payload.put("identities", identities);
        }

        return objectMapper.writeValueAsString(payload);
    }

    private static Map<String, Object> smartAgentOf(SmartAgentConfig agent) {
        Map<String, Object> out = new HashMap<>();
        out.put("profileId", agent.getProfileId());
        out.put("profileName", agent.getProfileName());
        out.put("skills", agent.getSkills() != null ? agent.getSkills() : Collections.emptyList());
        out.put("customSkills", named(agent.getCustomSkills()));
        out.put("allowCreateIdentities", agent.getAllowCreateIdentities());
        out.put("instructions", agent.getInstructions());
        out.put("knowledgeFiles", named(agent.getKnowledgeFiles()));
        out.put("knowledgeLinks", agent.getKnowledgeLinks() != null ? agent.getKnowledgeLinks() : Collections.emptyList());
        return out;
    }

    // a file kept in blob storage goes as its sha256 (smart testing reads it through cyborg), never its content
    private static List<Map<String, Object>> named(List<SmartAgentKnowledgeFile> items) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SmartAgentKnowledgeFile item : items != null ? items : Collections.<SmartAgentKnowledgeFile>emptyList()) {
            if (item == null || (item.getContent() == null && item.getSha256() == null)) continue;
            Map<String, Object> one = new HashMap<>();
            one.put("name", item.getName());
            if (item.getContent() != null) one.put("content", item.getContent());
            if (item.getSha256() != null) one.put("sha256", item.getSha256());
            one.put("size", item.getSize());
            out.add(one);
        }
        return out;
    }


    private String buildAttemptMessageFromPentestEvidence(JsonNode resultNode) {
        JsonNode evidence = extractMessageObject(resultNode);
        if (evidence != null && evidence.has("request")) {
            try {
                OriginalHttpRequest req = originalHttpRequestFromEvidence(evidence.get("request"));
                OriginalHttpResponse resp = originalHttpResponseFromEvidence(evidence.get("response"));
                return convertOriginalReqRespToString(req, resp);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("AutomatedAgenticTestExecutor: convertOriginalReqRespToString failed, using raw message: " + e.getMessage());
            }
        }
        return normalizeEvidenceMessageForUi(resultNode);
    }

    private JsonNode extractMessageObject(JsonNode resultNode) {
        if (resultNode == null || !resultNode.has("message")) {
            return null;
        }
        JsonNode m = resultNode.get("message");
        try {
            if (m.isObject()) {
                return m;
            }
            if (m.isTextual()) {
                String text = m.asText();
                if (text == null || text.isEmpty()) {
                    return null;
                }
                return objectMapper.readTree(text);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("AutomatedAgenticTestExecutor: could not parse message field: " + e.getMessage());
        }
        return null;
    }

    private static OriginalHttpRequest originalHttpRequestFromEvidence(JsonNode reqNode) {
        if (reqNode == null || !reqNode.isObject()) {
            return new OriginalHttpRequest("", "", "GET", "", new HashMap<>(), "HTTP/1.1");
        }
        String url = textOrEmpty(reqNode, "url");
        String queryParams = textOrEmpty(reqNode, "queryParams");
        String method = textOrEmpty(reqNode, "method");
        if (method.isEmpty()) {
            method = "GET";
        }
        String type = textOrEmpty(reqNode, "type");
        if (type.isEmpty()) {
            type = "HTTP/1.1";
        }
        String body = jsonNodeToBodyString(reqNode.get("body"));
        Map<String, List<String>> headers = jsonNodeToHeadersMap(reqNode.get("headers"));
        return new OriginalHttpRequest(url, queryParams, method, body, headers, type);
    }

    private static OriginalHttpResponse originalHttpResponseFromEvidence(JsonNode respNode) {
        if (respNode == null || !respNode.isObject()) {
            return new OriginalHttpResponse("", new HashMap<>(), 0);
        }
        int status = statusCodeFromEvidence(respNode);
        String body = jsonNodeToBodyString(respNode.get("body"));
        Map<String, List<String>> headers = jsonNodeToHeadersMap(respNode.get("headers"));
        return new OriginalHttpResponse(body, headers, status);
    }

    /** Pentest payloads often use {@code status_code}; Akto uses {@code statusCode}. */
    private static int statusCodeFromEvidence(JsonNode respNode) {
        if (respNode.has("statusCode") && !respNode.get("statusCode").isNull()) {
            return respNode.get("statusCode").asInt(0);
        }
        if (respNode.has("status_code") && !respNode.get("status_code").isNull()) {
            return respNode.get("status_code").asInt(0);
        }
        return 0;
    }

    private static String textOrEmpty(JsonNode node, String field) {
        JsonNode n = node.get(field);
        return n != null && !n.isNull() ? n.asText("") : "";
    }

    private static String jsonNodeToBodyString(JsonNode bodyNode) {
        if (bodyNode == null || bodyNode.isNull()) {
            return "";
        }
        if (bodyNode.isTextual()) {
            return bodyNode.asText();
        }
        try {
            return objectMapper.writeValueAsString(bodyNode);
        } catch (Exception e) {
            return bodyNode.toString();
        }
    }


    private static Map<String, List<String>> jsonNodeToHeadersMap(JsonNode headersNode) {
        Map<String, List<String>> out = new HashMap<>();
        if (headersNode == null || headersNode.isNull()) {
            return out;
        }
        try {
            if (headersNode.isTextual()) {
                Map<String, String> flat = gson.fromJson(headersNode.asText(), STRING_MAP_TYPE);
                if (flat != null) {
                    for (Map.Entry<String, String> e : flat.entrySet()) {
                        out.put(e.getKey().toLowerCase(), Collections.singletonList(e.getValue()));
                    }
                }
                return out;
            }
            if (headersNode.isObject()) {
                headersNode.fields().forEachRemaining(entry ->
                        out.put(entry.getKey().toLowerCase(), Collections.singletonList(entry.getValue().asText())));
            }
        } catch (Exception ignored) {
        }
        return out;
    }


    private String normalizeEvidenceMessageForUi(JsonNode resultNode) {
        if (resultNode == null || !resultNode.has("message")) {
            return null;
        }
        JsonNode m = resultNode.get("message");
        try {
            if (m.isObject() || m.isArray()) {
                return objectMapper.writeValueAsString(m);
            }
            if (m.isTextual()) {
                String text = m.asText();
                if (text == null || text.isEmpty()) {
                    return null;
                }
                JsonNode parsed = objectMapper.readTree(text);
                return objectMapper.writeValueAsString(parsed);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("AutomatedAgenticTestExecutor: could not normalize message for UI: " + e.getMessage());
        }
        if (m.isTextual()) {
            return m.asText();
        }
        return m.toString();
    }


    private Map<String, String> flattenHeaders(Map<String, List<String>> headers) {
        Map<String, String> flat = new HashMap<>();
        if (headers == null) return flat;
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                flat.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return flat;
    }

    private Object parseBodyToObject(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            return objectMapper.readValue(body, Object.class);
        } catch (Exception e) {
            return body;
        }
    }
}
