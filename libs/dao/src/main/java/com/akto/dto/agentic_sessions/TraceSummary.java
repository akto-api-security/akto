package com.akto.dto.agentic_sessions;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * LLM-generated title and summary of one agent trace, written by UserAnalysisCron and read by the
 * LLM observe APIs and PeopleFlyout's Recent activity. _id is the traceId, so re-summarising a
 * trace overwrites its one document rather than adding another.
 *
 * title and summary are derived from prompt content, so they are only returned to admins.
 * firstTs / latestTs are event time in epoch milliseconds. expiresAt is a BSON Date on purpose:
 * Mongo's TTL index only fires on Date fields, never on a long epoch.
 *
 * guardrailViolated is set once a guardrail flagged any span of the trace and is never cleared. It
 * is written apart from the summary, so a trace whose summary failed or is still pending can still
 * be flagged: such a document has no title or summary. A document written before this field existed
 * reads as not flagged (false, no policies); it does not mean the trace was checked and clean.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class TraceSummary {

    public static final String SESSION_IDENTIFIER = "sessionIdentifier";
    public static final String SERVICE_ID = "serviceId";
    public static final String DEVICE_ID = "deviceId";
    public static final String USER_NAME = "userName";
    public static final String USER_NAME_LOWER = "userNameLower";
    public static final String ATLAS_TRAFFIC = "atlasTraffic";
    public static final String TITLE = "title";
    public static final String SUMMARY = "summary";
    public static final String TOPICS = "topics";
    public static final String FIRST_TS = "firstTs";
    public static final String LATEST_TS = "latestTs";
    public static final String SUMMARY_AT = "summaryAt";
    public static final String EXPIRES_AT = "expiresAt";
    public static final String GUARDRAIL_VIOLATED = "guardrailViolated";
    public static final String GUARDRAIL_POLICIES = "guardrailPolicies";

    public static final int MAX_TITLE_CHARS = 80;
    public static final int MAX_SUMMARY_CHARS = 500;
    public static final int MAX_TOPICS = 5;
    public static final int MAX_GUARDRAIL_POLICIES = 5;
    public static final int RETENTION_DAYS = 90;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Topic {
        public static final String TOPIC = "topic";
        public static final String SUB_TOPIC = "subTopic";

        private String topic;
        private String subTopic;
    }

    /** The traceId. */
    private String id;
    private String sessionIdentifier;
    private String serviceId;
    private String deviceId;
    private String userName;
    /** Lower-cased userName, so the per-user timeline matches regardless of how the source cased it. */
    private String userNameLower;
    /** Named without the "is" prefix: the POJO codec derives the stored property from the Lombok getter. */
    private boolean atlasTraffic;
    private String title;
    private String summary;
    private List<Topic> topics = new ArrayList<>();
    private long firstTs;
    private long latestTs;
    /** Wall-clock time the summary was generated, epoch milliseconds. */
    private long summaryAt;
    private Date expiresAt;
    /** True when a guardrail flagged any span of this trace. */
    private boolean guardrailViolated;
    /** Distinct names of the policies that fired; empty when none is recorded. */
    private List<String> guardrailPolicies = new ArrayList<>();
}
