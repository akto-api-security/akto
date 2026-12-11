package com.akto.runtime.parser;

import static com.akto.runtime.utils.Utils.printL;
import static com.akto.runtime.utils.Utils.printUrlDebugLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.math.NumberUtils;

import com.akto.dao.context.Context;
import com.akto.dto.HttpRequestParams;
import com.akto.dto.HttpResponseParams;
import com.akto.dto.OriginalHttpRequest;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.TrafficProducerLog;
import com.akto.runtime.utils.Utils;
import com.akto.util.Constants;
import com.akto.util.HttpRequestResponseUtils;
import com.akto.util.JSONUtils;
import com.akto.utils.GzipUtils;
import com.alibaba.fastjson2.JSON;
import com.google.gson.Gson;

public class SampleParser {
    
    private static final Gson gson = new Gson();

    /**
     * Rewrites bot-name to the calling agent for Bedrock traffic that names one.
     *
     * Applications that invoke a model directly own no Bedrock Agent resource, so the pipeline
     * falls back to naming them after the IAM role they assumed. A role is shared by every
     * agent an application runs, which collapses all of them into one collection and one graph
     * node. requestMetadata.agent_name is the application telling us which agent made this
     * particular call, so it is the better identity whenever it is present.
     *
     * Done here rather than at each reader because bot-name has several consumers (collection
     * naming, the service graph) and the tag string this returns is the same one that becomes
     * both the record's tags and its injected headers - so they cannot disagree.
     *
     * Returns the original string unchanged for every other source, and whenever the tag is
     * absent, empty, or the JSON cannot be parsed.
     */
    static String normalizeAgenticTags(String tagsJson) {
        if (tagsJson == null || tagsJson.isEmpty()) {
            return tagsJson;
        }
        try {
            Map<String, String> tagsMap = gson.fromJson(tagsJson, Map.class);
            if (tagsMap == null) {
                return tagsJson;
            }
            String source = tagsMap.get(Constants.AI_AGENT_TAG_SOURCE);
            if (!Constants.AI_AGENT_SOURCE_AWS_BEDROCK.equals(source)) {
                return tagsJson;
            }
            String agentName = tagsMap.get(Constants.AI_AGENT_TAG_REQUEST_METADATA_AGENT_NAME);
            if (agentName == null || agentName.trim().isEmpty()) {
                return tagsJson;
            }
            tagsMap.put(Constants.AI_AGENT_TAG_BOT_NAME, agentName.trim());
            return gson.toJson(tagsMap);
        } catch (Exception e) {
            return tagsJson;
        }
    }

    /**
     * Carries Bedrock's conversation and turn identifiers into the x-akto-installer-* headers
     * that AgentQueryRecord reads, so Traces groups this traffic like every other agentic source.
     *
     * Sources installed on a machine (Claude CLI hooks, Copilot, the MCP shields) set those
     * headers on the request themselves. A pipeline that builds records from logs has no request
     * to attach headers to, so it delivers the same facts as a tag and a response id; this
     * bridges them without teaching AgentQueryRecord a second, source-specific lookup.
     *
     * Scoped to AWS_BEDROCK, AZURE_FOUNDRY and GCP_VERTEX_AI (whose x-request-id is the response id, tag
     * session-id the conversation id). Nothing else writes these values today, so the gate changes no
     * behaviour - it is there so a source that starts writing them later opts in deliberately
     * rather than by accident.
     */
    private static void injectAgenticIdentityHeaders(HttpRequestParams httpRequestParams, String tagsJson) {
        if (httpRequestParams == null || tagsJson == null || tagsJson.isEmpty()) {
            return;
        }
        try {
            Map<String, String> tagsMap = gson.fromJson(tagsJson, Map.class);
            String source = tagsMap == null ? null : tagsMap.get(Constants.AI_AGENT_TAG_SOURCE);
            if (!Constants.AI_AGENT_SOURCE_AWS_BEDROCK.equals(source)
                    && !Constants.AI_AGENT_SOURCE_AZURE_FOUNDRY.equals(source)
                    && !Constants.AI_AGENT_SOURCE_GCP_VERTEX_AI.equals(source)) {
                return;
            }
            Map<String, List<String>> headers = httpRequestParams.getHeaders();
            if (headers == null) {
                return;
            }

            // The conversation: already normalised by the producer from whichever spelling the
            // caller used (session_id, sessionId, conversationId, ...).
            setHeaderIfAbsent(headers, Constants.AI_AGENT_HEADER_INSTALLER_SESSION_ID,
                    tagsMap.get(Constants.AI_AGENT_TAG_SESSION_ID));

            // The turn: Bedrock emits one record per invocation, so its request id identifies
            // this exchange and nothing else.
            setHeaderIfAbsent(headers, Constants.AI_AGENT_HEADER_INSTALLER_MESSAGE_ID,
                    firstHeaderValue(headers, Constants.AI_AGENT_HEADER_BEDROCK_REQUEST_ID));
        } catch (Exception e) {
            // An identifier we cannot read is not worth failing an otherwise good record for.
        }
    }

    /**
     * Sets a header only when there is a real value and nothing has claimed the name already,
     * so a source that sets its own always wins over anything derived here.
     */
    private static void setHeaderIfAbsent(Map<String, List<String>> headers, String name, String value) {
        if (value == null || value.trim().isEmpty() || headers.containsKey(name)) {
            return;
        }
        List<String> values = new ArrayList<>();
        values.add(value.trim());
        headers.put(name, values);
    }

    /** First value of a header, or null when it is absent or empty. */
    private static String firstHeaderValue(Map<String, List<String>> headers, String name) {
        List<String> values = headers.get(name);
        return (values == null || values.isEmpty()) ? null : values.get(0);
    }

    private static void injectTagsInHeaders(HttpRequestParams httpRequestParams, String tagsJson){
        if(tagsJson == null || tagsJson.isEmpty()){
            return;
        }

        Map<String, String> tagsMap = gson.fromJson(tagsJson, Map.class);
        for (String tagName: tagsMap.keySet()){
            List<String> headerValues = new ArrayList<>();
            headerValues.add(tagsMap.get(tagName));
            httpRequestParams.getHeaders().put("x-akto-k8s-"+ tagName, headerValues);
        }
        if(Utils.printDebugUrlLog(httpRequestParams.getURL())) {
            printUrlDebugLog("Injecting K8 Pod Tags in Headers: " + tagsMap + " for URL: " + httpRequestParams.getURL());
        }
    }

    public static boolean isPossiblyIncompleteJson(String json) {
        if(json == null || json.isEmpty()) {
            return false;
        }

        if ((json.startsWith("{") && !json.endsWith("}")) || (json.startsWith("[") && !json.endsWith("]"))) {
            return true;
        }
        return false;
    }

    public static HttpResponseParams parseSampleMessage(String message) throws Exception {
                //convert java object to JSON format
        Map<String, Object> json = JSON.parseObject(message);

        String method = (String) json.get("method");
        String url = (String) json.get("path");
        String type = (String) json.get("type");
        Map<String,List<String>> requestHeaders = OriginalHttpRequest.buildHeadersMap(json, "requestHeaders");

        String rawRequestPayload = (String) json.get("requestPayload");
        String requestPayload = HttpRequestResponseUtils.rawToJsonString(rawRequestPayload,requestHeaders);

        List<String> contentTypeList = requestHeaders.getOrDefault("content-type", new ArrayList<>());

        String contentTypeHeader = "application/json";
        if (contentTypeList.size() > 0) {
            contentTypeHeader = contentTypeList.get(0);
        }
        if (contentTypeHeader.equals("application/json") && isPossiblyIncompleteJson(requestPayload)) {
            return null;
        }

        String apiCollectionIdStr = json.getOrDefault("akto_vxlan_id", "0").toString();
        int apiCollectionId = 0;
        if (NumberUtils.isDigits(apiCollectionIdStr)) {
            apiCollectionId = NumberUtils.toInt(apiCollectionIdStr, 0);
        }

        HttpRequestParams requestParams = new HttpRequestParams(
                method,url,type, requestHeaders, requestPayload, apiCollectionId
        );

        int statusCode = Integer.parseInt(json.get("statusCode").toString());
        String status = (String) json.get("status");
        Map<String,List<String>> responseHeaders = OriginalHttpRequest.buildHeadersMap(json, "responseHeaders");
        String payload = (String) json.get("responsePayload");
        payload = HttpRequestResponseUtils.rawToJsonString(payload, responseHeaders);
        payload = JSONUtils.parseIfJsonP(payload);
        payload = decodeIfGzipEncoding(payload, responseHeaders);
        /*
         * TODO: handle for other encodings if needed, 
         * Ref: https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Content-Encoding
         */
        int time;
        try {
            time = Integer.parseInt(json.get("time").toString());
        } catch (Exception e) {
            time = Context.now();
        }
        String accountId = (String) json.get("akto_account_id");
        String sourceIP = (String) json.get("ip");
        String destIP = (String) json.getOrDefault("destIp", "");
        String direction = (String) json.getOrDefault("direction", "");

        String isPendingStr = (String) json.getOrDefault("is_pending", "false");
        boolean isPending = !isPendingStr.toLowerCase().equals("false");
        String sourceStr = (String) json.getOrDefault("source", HttpResponseParams.Source.OTHER.name());
        HttpResponseParams.Source source = HttpResponseParams.Source.valueOf(sourceStr);

        // JSON string of K8 POD tags
        // Before anything reads it: this one string becomes the record's tags AND the
        // x-akto-k8s-* headers below, so normalising here keeps every consumer in agreement.
        String tags = normalizeAgenticTags((String) json.getOrDefault("tag", ""));
        List<String> parentMcpToolNames;
        try {
            parentMcpToolNames = (List<String>) json.get("parentMcpToolNames");
        } catch (Exception e) {
            parentMcpToolNames = new ArrayList<>();
        }
        HttpResponseParams httpResponseParams = new HttpResponseParams(
                type,statusCode, status, responseHeaders, payload, requestParams, time, accountId, isPending, source, message, sourceIP, destIP, direction, tags, parentMcpToolNames
        );

        Object tracesObj = json.get("_traces");
        String traces = tracesObj != null ? tracesObj.toString() : "";
        if (!traces.isEmpty()) {
            httpResponseParams.setTraces(traces);
        }

        Object guardrailObj = json.get("_guardrail");
        if (guardrailObj != null) {
            httpResponseParams.setGuardrailVerdict(guardrailObj.toString());
        }
        if(tags != null && !tags.isEmpty()){
            String tagLog = "K8 Pod Tags: " + tags + " Host: " + requestHeaders.getOrDefault("host", new ArrayList<>()) + " Url: " + url;
            printL(tagLog);
            if ((Utils.printDebugHostLog(httpResponseParams) != null) || Utils.printDebugUrlLog(url)) {
                printUrlDebugLog(tagLog);
            }
            injectTagsInHeaders(requestParams, tags);
            injectAgenticIdentityHeaders(requestParams, tags);
        }

        return httpResponseParams;

    }

    private static final String CONTENT_ENCODING_HEADER = "content-encoding";
    private static final String _GZIP = "gzip";

    private static List<String> getHeaderIgnoreCase(Map<String, List<String>> headers, String headerName) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(headerName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    public static String decodeIfGzipEncoding(String payload, Map<String, List<String>> headers) {
        try {
            if (payload == null || payload.isEmpty())
                return payload;
            List<String> contentEncoding = getHeaderIgnoreCase(headers, CONTENT_ENCODING_HEADER);
            if (contentEncoding != null) {
                for (String encoding : contentEncoding) {
                    if (_GZIP.equalsIgnoreCase(encoding)) {
                        String unzippedPayload = GzipUtils.unzipString(payload);
                        if (unzippedPayload != null) {
                            return unzippedPayload;
                        }
                    }
                }
            }
        } catch (Exception e) {
            printL("Failed to decompress gzip payload: " + e.getMessage());
        }
        return payload;
    }

    public static TrafficProducerLog parseLogMessage(String message) throws Exception {

        Map<String, Object> json = gson.fromJson(message, new com.google.gson.reflect.TypeToken<Map<String, Object>>(){}.getType());
        String logType = (String) json.getOrDefault("logType", "INFO");
        String source = (String) json.getOrDefault("source", "UNKNOWN");
        String logMessage = (String) json.getOrDefault("message", null);
        int time = Integer.parseInt(json.getOrDefault("time", Context.now()).toString());

        return new TrafficProducerLog(
                logMessage, source, logType, time);
    }

    public static ModuleInfo parseHeartbeatMessage(String message) throws Exception {
        Map<String, Object> json = gson.fromJson(message, new com.google.gson.reflect.TypeToken<Map<String, Object>>(){}.getType());

        String daemonId = (String) json.getOrDefault("daemonId", "daemon-0");
        String moduleTypeStr = (String) json.getOrDefault("moduleType", "TRAFFIC_COLLECTOR");
        String daemonPodName = (String) json.getOrDefault("daemonPodName", "akto-tc:pod-0:node-0");
        String imageVersion = (String) json.getOrDefault("imageVersion", "k8s-ebpf");
        int timestamp = Integer.parseInt(json.getOrDefault("timestamp", String.valueOf(Context.now())).toString());

        Map<String, Object> additionalData = null;
        if (json.containsKey("additionalData")) {
            String additionalDataStr = (String) json.get("additionalData");
            if (additionalDataStr != null && !additionalDataStr.isEmpty()) {
                try {
                    additionalData = gson.fromJson(additionalDataStr, new com.google.gson.reflect.TypeToken<Map<String, Object>>(){}.getType());
                } catch (Exception e) {
                    // If parsing fails, log and continue without additionalData
                }
            }
        }

        ModuleInfo moduleInfo = new ModuleInfo();
        moduleInfo.setId(daemonId);
        moduleInfo.setModuleType(ModuleInfo.ModuleType.valueOf(moduleTypeStr));
        moduleInfo.setName(daemonPodName);
        moduleInfo.setLastHeartbeatReceived(timestamp);
        moduleInfo.setStartedTs(timestamp);
        moduleInfo.setCurrentVersion(imageVersion);
        moduleInfo.setAdditionalData(additionalData);

        return moduleInfo;
    }

}