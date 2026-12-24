package com.akto.threat.backend.constants;

public class MongoDBCollection {
  public static class ThreatDetection {
    public static final String MALICIOUS_EVENTS = "malicious_events";
    public static final String ARCHIVED_MALICIOUS_EVENTS = "archived_malicious_events";
    public static final String THREAT_CONFIGURATION = "threat_configuration";
    public static final String AGGREGATE_SAMPLE_MALICIOUS_REQUESTS =
        "aggregate_sample_malicious_requests";
    public static final String SPLUNK_INTEGRATION_CONFIG =
        "splunk_integration_config";
    public static final String ACTOR_INFO =
        "actor_info";
    public static final String API_DISTRIBUTION_DATA =
      "api_distribution_data";
    public static final String API_RATE_LIMIT_BUCKET_STATISTICS =
      "api_rate_limit_bucket_statistics";
    public static final String SIEM_OUTBOX = "siem_outbox";
    public static final String GUARDRAIL_SKIPPED_CHECKS = "guardrail_skipped_checks";
    // common db
    public static final String SIEM_INTEGRATIONS = "siem_integrations";
    public static final String SIEM_FORWARDER_LOCK = "siem_forwarder_lock";
  }
}
