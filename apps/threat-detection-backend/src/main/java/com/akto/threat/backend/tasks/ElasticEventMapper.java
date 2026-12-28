package com.akto.threat.backend.tasks;

import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;

/**
 * Turns a malicious event into the Elastic Common Schema document that is queued. Customers build rules on these field
 * names, so fields can be added but not renamed or retyped. ElasticForwarder adds the fields only known when sending.
 */
final class ElasticEventMapper {

  private static final int MAX_DOCUMENT_BYTES = 10_000;
  private static final JsonWriterSettings RELAXED = JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build();

  private ElasticEventMapper() {}

  static Document toDocument(MaliciousEventDto event) {
    String host = event.getHost();
    String method = event.getLatestApiMethod() == null ? null : event.getLatestApiMethod().name();
    Document akto = new Document("severity", event.getSeverity())
        .append("sub_category", event.getSubCategory())
        .append("actor", event.getActor())
        .append("country", event.getCountry())
        .append("dest_country", event.getDestCountry())
        .append("api_collection_id", event.getLatestApiCollectionId())
        .append("context_source", event.getContextSource())
        .append("label", event.getLabel() == null ? null : event.getLabel().name())
        .append("status", event.getStatus() == null ? null : event.getStatus().name())
        .append("successful_exploit", event.getSuccessfulExploit())
        .append("session_id", event.getSessionId())
        .append("trace_id", event.getTraceId())
        .append("raw_request", event.getLatestApiOrig());
    Document document = new Document("@timestamp", Instant.ofEpochSecond(event.getDetectedAt()).toString())
        .append("event", new Document("kind", "alert")
            .append("category", Collections.singletonList("intrusion_detection"))
            .append("id", event.getId())
            .append("severity", severity(event.getSeverity())))
        .append("message", message(event))
        .append("rule", new Document("id", event.getFilterId()).append("category", event.getCategory()))
        .append("source", new Document("ip", ipAddress(event.getLatestApiIp())))
        .append("url", new Document("original", event.getLatestApiEndpoint()).append("domain", host))
        .append("http", new Document("request", new Document("method", method)))
        .append("host", new Document("name", host))
        .append("observer", new Document("vendor", "Akto").append("product", "Akto Threat Detection"))
        .append("akto", akto);
    removeEmpty(document);

    String raw = event.getLatestApiOrig();
    if (raw != null && bytes(document) > MAX_DOCUMENT_BYTES) {
      akto.put("raw_request", SiemPayload.shorten(raw, candidate -> {
        akto.put("raw_request", candidate);
        return bytes(document) <= MAX_DOCUMENT_BYTES;
      }));
    }
    return document;
  }

  /** The numbers Elastic's External Alerts rule maps to its alert severities. */
  private static Integer severity(String severity) {
    if (severity == null) return null;
    switch (severity.toUpperCase()) {
      case "LOW": return 21;
      case "MEDIUM": return 47;
      case "HIGH": return 73;
      case "CRITICAL": return 99;
      default: return null;
    }
  }

  /** Elastic's rule uses the message as the alert name. */
  private static String message(MaliciousEventDto event) {
    String what = StringUtils.firstNonBlank(event.getSubCategory(), event.getCategory(), event.getFilterId());
    return "Akto: " + StringUtils.defaultString(what, "threat event")
        + (StringUtils.isBlank(event.getHost()) ? "" : " on " + event.getHost());
  }

  /** Null unless the text is one plain address: source.ip is typed, and Elastic refuses anything else. */
  private static String ipAddress(String value) {
    if (value == null || value.indexOf('%') >= 0) return null;
    if (value.indexOf(':') < 0 && !value.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return null;
    IPAddress address = new IPAddressString(value).getAddress();
    return address == null || address.isPrefixed() || address.isMultiple() ? null : value;
  }

  private static void removeEmpty(Document document) {
    for (Object value : document.values()) {
      if (value instanceof Document) removeEmpty((Document) value);
    }
    document.values().removeIf(v -> v == null || "".equals(v) || v instanceof Document && ((Document) v).isEmpty());
  }

  private static int bytes(Document document) {
    return document.toJson(RELAXED).getBytes(StandardCharsets.UTF_8).length;
  }
}
