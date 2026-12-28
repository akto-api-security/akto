package com.akto.threat.backend.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.dto.type.URLMethods;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.junit.jupiter.api.Test;

class ElasticEventMapperTest {

    @Test
    void mapsAnEventToEcsFields() {
        Document document = ElasticEventMapper.toDocument(event().build());

        assertEquals("2026-01-01T00:00:00Z", document.getString("@timestamp"));
        assertEquals("alert", at(document, "event").getString("kind"));
        assertEquals(Collections.singletonList("intrusion_detection"), at(document, "event").get("category"));
        assertEquals("Akto: PII on laptop-1", document.getString("message"));
        assertEquals("BlockPii", at(document, "rule").getString("id"));
        assertEquals("10.1.2.3", at(document, "source").getString("ip"));
        assertEquals("laptop-1", at(document, "host").getString("name"));
        assertEquals("POST", at(at(document, "http"), "request").getString("method"));
        assertEquals("ENDPOINT", at(document, "akto").getString("context_source"));
    }

    @Test
    void usesTheSeverityNumbersElasticMaps() {
        assertEquals(21, severityOf("LOW"));
        assertEquals(47, severityOf("MEDIUM"));
        assertEquals(73, severityOf("HIGH"));
        assertEquals(99, severityOf("CRITICAL"));
    }

    @Test
    void leavesOutAnUnknownSeverityAndEmptyFields() {
        Document document = ElasticEventMapper.toDocument(event().setSeverity("SEVERE").setHost("").build());

        assertFalse(at(document, "event").containsKey("severity"));
        assertFalse(document.containsKey("host"));
        assertEquals("Akto: PII", document.getString("message"));
        assertFalse(at(document, "akto").containsKey("session_id"));
    }

    @Test
    void sendsSourceIpOnlyForOnePlainAddress() {
        for (String notAnAddress : new String[] {"", "1", "user@corp.com", "10.0.0.0/8", "10.0.0.*", "fe80::1%en0",
                "999.1.1.1", "10.0.0.1:8080", "2001:db8::/32"}) {
            Document document = ElasticEventMapper.toDocument(event().setLatestApiIp(notAnAddress).build());
            assertFalse(document.containsKey("source"), notAnAddress);
        }
        Document document = ElasticEventMapper.toDocument(event().setLatestApiIp("2001:db8::1").build());
        assertEquals("2001:db8::1", at(document, "source").getString("ip"));
    }

    @Test
    void shortensOnlyTheRawRequestOfALargeEvent() {
        Document document = ElasticEventMapper.toDocument(event().setLatestApiOrig(StringUtils.repeat("é\"😀", 5000)).build());

        assertTrue(document.toJson().getBytes(StandardCharsets.UTF_8).length <= 11_000);
        assertTrue(at(document, "akto").getString("raw_request").endsWith("...[truncated]"));
        assertEquals("/v1/chat", at(document, "url").getString("original"));
    }

    @Test
    void shorteningNeverSplitsASurrogatePair() {
        String shortened = SiemPayload.shorten("😀😀😀", candidate -> candidate.length() <= "...[truncated]".length() + 3);

        assertEquals("😀...[truncated]", shortened);
    }

    private static int severityOf(String severity) {
        return at(ElasticEventMapper.toDocument(event().setSeverity(severity).build()), "event").getInteger("severity");
    }

    private static Document at(Document document, String key) {
        return document.get(key, Document.class);
    }

    private static MaliciousEventDto.Builder event() {
        return MaliciousEventDto.newBuilder()
            .setFilterId("BlockPii").setCategory("DATA").setSubCategory("PII").setSeverity("HIGH")
            .setActor("user-1").setLatestApiIp("10.1.2.3").setLatestApiEndpoint("/v1/chat").setHost("laptop-1")
            .setLatestApiMethod(URLMethods.Method.POST).setContextSource("ENDPOINT")
            .setDetectedAt(1767225600L).setStatus(MaliciousEventDto.Status.ACTIVE);
    }
}
