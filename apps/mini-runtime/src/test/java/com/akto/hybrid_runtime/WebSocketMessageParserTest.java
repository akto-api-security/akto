package com.akto.hybrid_runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.akto.dto.HttpResponseParams;
import com.akto.dto.RawApi;
import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

public class WebSocketMessageParserTest {

    private static List<String> messageTypes(String path, String... payloads) {
        List<Map<String, Object>> frames = new ArrayList<>();
        for (String payload : payloads) {
            Map<String, Object> frame = new HashMap<>();
            frame.put("opcode", 1);
            frame.put("fin", true);
            frame.put("payload", payload);
            frames.add(frame);
        }
        Map<String, Object> message = new HashMap<>();
        message.put("path", path);
        message.put("events", JSON.toJSONString(frames));

        List<String> types = new ArrayList<>();
        for (WebSocketMessageParser.WebSocketEvent event : WebSocketMessageParser.parseWebSocketEvents(message)) {
            types.add(event.messageType);
        }
        return types;
    }

    @Test
    public void namedEventsAreNamedByTheirEvent() {
        assertEquals(Arrays.asList("processInput", "output", "finalPing"), messageTypes("/ws",
                "42[\"processInput\",{\"text\":\"helllo\",\"data\":null}]",
                "42[\"output\",{\"type\":\"output\",\"data\":{\"text\":\"Hello\"}}]",
                "42[\"finalPing\",{\"type\":\"regular\"}]"));
    }

    @Test
    public void namespaceAckIdAndBareArrayForms() {
        assertEquals(Arrays.asList("processInput", "processInput", "processInput"), messageTypes("/ws",
                "420[\"processInput\",{}]",
                "42/chat,12[\"processInput\",{}]",
                "[\n  \"processInput\",\n  {\"text\":\"hi\"}\n]"));
    }

    @Test
    public void truncatedEventFrameKeepsItsName() {
        assertEquals(Collections.singletonList("output"),
                messageTypes("/ws", "42[\"output\",{\"type\":\"reg"));
    }

    @Test
    public void protocolPacketsAreNotEndpoints() {
        assertEquals(Collections.emptyList(), messageTypes("/ws",
                "0{\"sid\":\"a\",\"pingInterval\":5000}", "40", "40{\"sid\":\"b\"}", "2", "3", "430[{\"ok\":true}]"));
    }

    @Test
    public void plainWebSocketFramesAreUnchanged() {
        assertEquals(Arrays.asList("chat", "data_frame", "data_frame"),
                messageTypes("/ws", "{\"type\":\"chat\"}", "hello", "[\"a\",\"b\"]"));
    }

    private static HttpResponseParams process(String direction, String payload) {
        Map<String, Object> frame = new HashMap<>();
        frame.put("opcode", 1);
        frame.put("fin", true);
        frame.put("payload", payload);
        frame.put("direction", direction);
        Map<String, Object> message = new HashMap<>();
        message.put("path", "/ws");
        message.put("responsePayload", "{\"stale\":1}");
        message.put("events", JSON.toJSONString(Collections.singletonList(frame)));
        return WebSocketEventProcessor.processWebSocketMessage(message).get(0);
    }

    @Test
    public void clientEventDataIsTheRequestBody() {
        HttpResponseParams params = process("incoming", "42[\"processInput\",{\"text\":\"hi\",\"data\":null}]");
        JSONObject request = JSON.parseObject(params.getRequestParams().getPayload());
        assertEquals("hi", request.getString("text"));
        assertEquals(true, request.containsKey("data"));
        assertEquals("{}", params.getPayload());
        JSONObject stored = JSON.parseObject(params.getOrig());
        assertEquals(params.getRequestParams().getPayload(), stored.getString("requestPayload"));
        assertEquals("{}", stored.getString("responsePayload"));
    }

    @Test
    public void serverEventDataIsTheResponseBody() {
        HttpResponseParams params = process("outgoing", "42[\"output\",{\"data\":{\"text\":\"Hello\"}}]");
        assertEquals("{\"data\":{\"text\":\"Hello\"}}", params.getPayload());
        assertEquals("", params.getRequestParams().getPayload());
        assertEquals(params.getPayload(), JSON.parseObject(params.getOrig()).getString("responsePayload"));
    }

    @Test
    public void undecodableFrameIsKeptRaw() {
        HttpResponseParams params = process("incoming", "42[\"output\",{\"data\":");
        assertEquals("42[\"output\",{\"data\":", JSON.parseObject(params.getPayload()).getString("payload"));
    }

    @Test
    public void typedFrameIsStoredAsTheFrame() {
        HttpResponseParams params = process("incoming", "{\"type\":\"chat\",\"text\":\"hi\"}");
        assertEquals("{\"type\":\"chat\",\"text\":\"hi\"}", JSON.parseObject(params.getPayload()).getString("payload"));
        assertEquals("", params.getRequestParams().getPayload());
        assertEquals("{\"stale\":1}", JSON.parseObject(params.getOrig()).getString("responsePayload"));
    }

    @Test
    public void namedEventSamplesStillReplayTheirFrames() {
        String sent = "42[\"processInput\",{\"text\":\"hi\"}]";
        String reply = "42[\"output\",{\"text\":\"Hello\"}]";
        RawApi rawApi = RawApi.buildFromMessages(Arrays.asList(
                process("incoming", sent).getOrig(), process("outgoing", reply).getOrig()), true);
        assertEquals(sent, rawApi.getRequest().getBody());
        assertEquals(reply, rawApi.getResponse().getBody());
    }
}
