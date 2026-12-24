package com.akto.dto;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.akto.dto.type.RequestTemplate;
import com.mongodb.BasicDBList;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.BasicDBObject;

import lombok.Getter;
import lombok.Setter;

public class RawApi {

    private OriginalHttpRequest request;
    private OriginalHttpResponse response;
    private String originalMessage;
    static ObjectMapper om = new ObjectMapper();
    @Getter
    @Setter
    private List<String> conversationsList;

    public RawApi(OriginalHttpRequest request, OriginalHttpResponse response, String originalMessage) {
        this.request = request;
        this.response = response;
        this.originalMessage = originalMessage;
    }

    public static RawApi buildFromMessage(String message, boolean checkResponsePayloadParsing) {
        if(!checkResponsePayloadParsing){
            return buildFromMessage(message);
        }else{
            OriginalHttpRequest request = new OriginalHttpRequest();
            request.buildFromSampleMessage(message);
            OriginalHttpResponse response = new OriginalHttpResponse();
            response.buildFromSampleMessage(message, checkResponsePayloadParsing);

            return new RawApi(request, response, message);
        }
    }

    public static RawApi buildFromMessage(String message) {
        OriginalHttpRequest request = new OriginalHttpRequest();
        request.buildFromSampleMessage(message);

        OriginalHttpResponse response = new OriginalHttpResponse();
        response.buildFromSampleMessage(message);

        return new RawApi(request, response, message);
    }
    public static RawApi buildFromMessages(List<String> messages, boolean checkResponsePayloadParsing) {
        if (messages == null || messages.isEmpty()) return null;
        if (isWebSocketSampleList(messages)) {
            return buildFromWebSocketSamples(messages);
        }
        return buildFromMessage(messages.get(messages.size() - 1), checkResponsePayloadParsing);
    }

    private static boolean isWebSocketSampleList(List<String> messages) {
        for (String msg : messages) {
            if (msg != null && !msg.isEmpty()) {
                return msg.contains("\"WEBSOCKET\"");
            }
        }
        return false;
    }


    // a sample's responsePayload is its frame, except for a named event, whose frame is only in "events"
    private static BasicDBObject webSocketFrame(String responsePayload, String events) {
        if (responsePayload != null && responsePayload.startsWith("{")) {
            BasicDBObject frame = BasicDBObject.parse(responsePayload);
            if (frame.containsKey("direction") && frame.containsKey("payload")) return frame;
        }
        if (events == null || events.isEmpty()) return null;
        BasicDBList frames = (BasicDBList) BasicDBObject.parse("{\"frames\":" + events + "}").get("frames");
        return frames.isEmpty() ? null : (BasicDBObject) frames.get(0);
    }

    public static RawApi buildFromWebSocketSamples(List<String> messages) {
        if (messages == null || messages.isEmpty()) return null;

        String incomingSampleMsg = null;
        String incomingPayload  = null;
        String outgoingPayload  = null;

        for (String message : messages) {
            if (message == null || message.isEmpty()) continue;
            try {
                BasicDBObject json = BasicDBObject.parse(message);
                if (!OriginalHttpRequest.WEBSOCKET_TYPE.equalsIgnoreCase(json.getString("type"))) continue;

                String responsePayload = json.getString("responsePayload");
                BasicDBObject eventObj = webSocketFrame(responsePayload, json.getString("events"));
                if (eventObj == null) continue;
                String direction = eventObj.getString("direction");
                String payload   = eventObj.getString("payload");
                if (payload == null || payload.isEmpty()) continue;

                if (OriginalHttpRequest.WS_DIRECTION_INCOMING.equalsIgnoreCase(direction) && incomingPayload == null) {
                    incomingPayload  = payload;
                    incomingSampleMsg = message;
                } else if (OriginalHttpRequest.WS_DIRECTION_OUTGOING.equalsIgnoreCase(direction) && outgoingPayload == null) {
                    outgoingPayload = payload;
                }
            } catch (Exception ignored) {}

            if (incomingPayload != null && outgoingPayload != null) break;
        }

        // Use the incoming sample as the base (carries the correct headers/URL/auth).
        // Fall back to the last sample if no incoming frame was found.
        String baseMsg = incomingSampleMsg != null ? incomingSampleMsg : messages.get(messages.size() - 1);
        RawApi base = buildFromMessage(baseMsg, true);
        if (base == null) return null;

        if (incomingPayload != null) {
            base.getRequest().setBody(incomingPayload);
        }
        if (outgoingPayload != null && base.getResponse() != null) {
            base.getResponse().setBody(outgoingPayload);
            base.getResponse().setStatusCode(200);
        }

        // Patch originalMessage so stored test results reflect the merged bodies
        // rather than the raw sample's requestPayload:{} / responsePayload:<event-object>.
        try {
            BasicDBObject msgJson = BasicDBObject.parse(baseMsg);
            msgJson.put("requestPayload", incomingPayload != null ? incomingPayload : "{}");
            msgJson.put("responsePayload", outgoingPayload != null ? outgoingPayload : "{}");
            base.setOriginalMessage(msgJson.toJson());
        } catch (Exception ignored) {}

        return base;
    }

    public BasicDBObject fetchReqPayload() {
        OriginalHttpRequest req = this.getRequest();
        String reqBody = req.getBody();
        BasicDBObject payload;

        if (reqBody != null && reqBody.startsWith("[")) {
            reqBody = "{\"json\": "+reqBody+"}";
        }
        try {
            payload = BasicDBObject.parse(reqBody);
        } catch (Exception e) {
            payload = new BasicDBObject();
        }
        return payload;
    }

    public void modifyReqPayload(BasicDBObject payload) {
        OriginalHttpRequest req = this.getRequest();

        String payloadStr = payload.toJson();

        if (payload.size() == 1 && payload.containsKey("json")) {
            Object jsonValue = payload.get("json");
            if (jsonValue instanceof BasicDBList) {
                payloadStr = payload.get("json").toString();
            }
        }


        req.setBody(payloadStr);
        this.setRequest(req);
    }

    public void modifyUrl(String url) {
        OriginalHttpRequest req = this.getRequest();
        req.setUrl(url);
        this.setRequest(req);
    }

    public void modifyMethod(String method) {
        OriginalHttpRequest req = this.getRequest();
        req.setMethod(method);
        this.setRequest(req);
    }

    public Map<String, List<String>> fetchReqHeaders() {
        OriginalHttpRequest req = this.getRequest();
        return req.getHeaders();
    }

    public void modifyReqHeaders(Map<String, List<String>> headers) {
        OriginalHttpRequest req = this.getRequest();
        req.setHeaders(headers);
        this.setRequest(req);
    }

    public BasicDBObject fetchQueryParam() {
        OriginalHttpRequest req = this.getRequest();
        String queryParams = req.getQueryParams();
        String url = req.getUrl();
        BasicDBObject queryParamObj = RequestTemplate.getQueryJSON(url + "?" + queryParams);
        return queryParamObj;
    }

    public void modifyQueryParam(BasicDBObject payload) {
        OriginalHttpRequest req = this.getRequest();

        String queryParams = "";
        for (String key: payload.keySet()) {
            queryParams = queryParams + key + "=" + payload.get(key) + "&";
        }
        if (queryParams.length() > 0) {
            queryParams = queryParams.substring(0, queryParams.length() - 1);
        }

        // recheck
        req.setQueryParams(queryParams);
    }

    public boolean equals(RawApi compareWithRawApi) {
        String method = this.getRequest().getMethod();
        String compareWithMethod = compareWithRawApi.getRequest().getMethod();

        if(method != compareWithMethod) {
            return false;
        }
        
        String payload = this.getRequest().getBody().replaceAll("\\s+","");
        String compareWithPayload = compareWithRawApi.getRequest().getBody().replaceAll("\\s+","");
        
        if (!isPayloadEqual(payload, compareWithPayload)) {
            return false;
        }
        

        Map<String, List<String>> headers = this.getRequest().getHeaders();
        Map<String, List<String>> compareWithHeaders = compareWithRawApi.getRequest().getHeaders();
        if (headers.size() != compareWithHeaders.size()) {
            return false;
        }

        for (String k: headers.keySet()) {
            List<String> val = headers.get(k);
            List<String> cVal = compareWithHeaders.get(k);
            if (cVal == null || (cVal.size() != val.size())) {
                return false;
            }

            List<String> sourceList = new ArrayList<String>(val);
            List<String> destinationList = new ArrayList<String>(cVal);
            sourceList.removeAll(destinationList);
            if (sourceList.size() > 0) {
                return false;
            }
        }

        String url = this.getRequest().getFullUrlWithParams().trim();
        String cUrl = compareWithRawApi.getRequest().getFullUrlWithParams().trim();
        if (!url.equalsIgnoreCase(cUrl)) {
            return false;
        }

        return true;
    }

    public boolean isPayloadEqual(String payload, String compareWithPayload) {

        if (payload == null) {
            return compareWithPayload == null;
        }

        if (payload.equals("")) {
            return compareWithPayload.equals("");
        }

        boolean areBothJson = true;
        boolean areBothNonJson = true;
        Map<String, Object> m1 = new HashMap<>();
        Map<String, Object> m2 = new HashMap<>();
        try {
            m1 = (Map<String, Object>)(om.readValue(payload, Map.class));
            areBothNonJson = false;
        } catch (Exception e) {
            areBothJson = false;
        }

        try {
            m2 = (Map<String, Object>)(om.readValue(compareWithPayload, Map.class));
            areBothNonJson = false;
        } catch (Exception e) {
            areBothJson = false;
        }

        if (areBothNonJson && payload.equals(compareWithPayload)) {
            return true;
        }
       
        if (!areBothJson) {
            return false;
        }

        if (!m1.equals(m2)) {
            return false;
        }
        return true;
    }

    public void fillOriginalMessage(int akto_account_id, int time, String type, String source) throws Exception {
        String requestHeaders = convertHeaders(this.request.getHeaders());
        String responseHeaders = convertHeaders(this.response.getHeaders());

        String path = this.request.getFullUrlWithParams();
        List<String> contentTypeHeaderValues = this.request.getHeaders().get("content-type");
        String contentType = contentTypeHeaderValues != null && contentTypeHeaderValues.size() > 0 ? contentTypeHeaderValues.get(0) : null;

        Map<String,String> result = new HashMap<>();
        result.put("akto_account_id",akto_account_id+"");
        result.put("path",path);
        result.put("requestHeaders",requestHeaders);
        result.put("responseHeaders",responseHeaders);
        result.put("method", this.request.getMethod());
        result.put("requestPayload",this.request.getBody());
        result.put("responsePayload",this.response.getBody());
        result.put("ip", "");
        result.put("time",time+"");
        result.put("statusCode", this.response.getStatusCode()+"");
        result.put("type",type);
        result.put("status", null);
        result.put("contentType",contentType);
        result.put("source", source);

        this.originalMessage = om.writeValueAsString(result);
    }

    public static String convertHeaders(Map<String, List<String>> headers) {
        Map<String, String> headerMap = new HashMap<>();
        if (headers == null) return "{}";

        for (String h: headers.keySet()) {
            List<String> values = headers.get(h);
            if (values == null) continue;
            headerMap.put(h, String.join(";",values));
        }

        try {
            return om.writeValueAsString(headerMap);
        } catch (Exception e) {
            return "{}";
        }
    }

    public RawApi copy() {
        return new RawApi(this.request.copy(), this.response.copy(), this.originalMessage);
    }

    public RawApi() { }

    public OriginalHttpRequest getRequest() {
        return request;
    }

    public void setRequest(OriginalHttpRequest request) {
        this.request = request;
    }

    public OriginalHttpResponse getResponse() {
        return response;
    }

    public void setResponse(OriginalHttpResponse response) {
        this.response = response;
    }

    public String getOriginalMessage() {
        return originalMessage;
    }

    public void setOriginalMessage(String originalMessage) {
        this.originalMessage = originalMessage;
    }
}
