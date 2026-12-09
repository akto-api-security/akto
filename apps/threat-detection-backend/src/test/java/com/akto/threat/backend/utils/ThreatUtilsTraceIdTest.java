package com.akto.threat.backend.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

public class ThreatUtilsTraceIdTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void readFromInstallerMessageIdHeader() throws Exception {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("x-akto-installer-akto_message_id", "msg_011ChQ3b3iJ2KPpQdWSWhbU9");
        headers.put("x-akto-installer-user_email", "[REDACTED]");
        assertEquals("msg_011ChQ3b3iJ2KPpQdWSWhbU9", ThreatUtils.traceId(envelope(headers)));
    }

    @Test
    public void headerNameIsCaseInsensitive() throws Exception {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("X-Akto-Installer-Akto_message_id", "turn_5ceac173");
        assertEquals("turn_5ceac173", ThreatUtils.traceId(envelope(headers)));
    }

    @Test
    public void nullWhenMissingEmptyOrUnparseable() throws Exception {
        Map<String, Object> noHeader = new LinkedHashMap<>();
        noHeader.put("host", "kingsgambit.ai-agent.claudecli");
        assertNull(ThreatUtils.traceId(envelope(noHeader)));

        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("x-akto-installer-akto_message_id", "");
        assertNull(ThreatUtils.traceId(envelope(empty)));

        Map<String, Object> truncated = new LinkedHashMap<>();
        truncated.put("requestHeaders", "{\"x-akto-installer-akto_message_id\":\"msg_1");
        assertNull(ThreatUtils.traceId(MAPPER.writeValueAsString(truncated)));

        Map<String, Object> headersAsObject = new LinkedHashMap<>();
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("x-akto-installer-akto_message_id", "msg_2");
        headersAsObject.put("requestHeaders", inner);
        assertNull(ThreatUtils.traceId(MAPPER.writeValueAsString(headersAsObject)));

        assertNull(ThreatUtils.traceId("not json"));
        assertNull(ThreatUtils.traceId("null"));
        assertNull(ThreatUtils.traceId(""));
        assertNull(ThreatUtils.traceId(null));
    }

    @Test
    public void nonStringHeaderValueIgnored() throws Exception {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("x-akto-installer-akto_message_id", 42);
        assertNull(ThreatUtils.traceId(envelope(headers)));
    }

    private static String envelope(Map<String, Object> headers) throws Exception {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("method", "POST");
        fields.put("path", "/v1/messages");
        fields.put("requestHeaders", MAPPER.writeValueAsString(headers));
        fields.put("requestPayload", "{\"body\":\"hello\"}");
        fields.put("responsePayload", "{}");
        return MAPPER.writeValueAsString(fields);
    }
}
