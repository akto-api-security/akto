package com.akto.utils.elasticsearch;

import java.util.Map;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class AgentQueryRecord {

    private String docId;
    private int accountId;
    private String serviceId;
    private String deviceId;
    private String userName;
    private String sessionIdentifier;
    private String queryPayload;
    private String responsePayload;
    private long timeStampMs;
    private int inputTokens;
    private int outputTokens;
    private String traceId;
    private String spanId;
    private boolean isAtlasTraffic;
    private boolean topicProcessed;
    private Map<String, Object> importedSpan;

    // Guardrail result added to the traffic by the ingestion gateway and sent here by mini-runtime.
    // These names match what Gson sends from there, so Struts can bind them directly. Null means
    // guardrails did not run on this traffic, which is not the same as running and finding nothing.
    private Boolean guardrailViolated;
    private String guardrailAction;
    private String guardrailPolicy;
    private String guardrailRule;
    private String guardrailReason;
    private String guardrailSeverity;

    // How AgentUsage must count this record: "HOOK" (a CLI hook's row) or "PROXY" (a model call). Null keeps
    // the counts as sent: older mini-runtimes and imported traces.
    private String usageKind;
    // The session's model, sent by CLI hooks on every row.
    private String sessionModel;

    // Real usage of the turn's model calls. calls is a JSON array. Set by AgentUsage, like the fields below.
    private String calls;
    private Double costUsd;
    // True when the token counts are a guess, false when they are real. Null when not worked out here.
    private Boolean tokensEstimated;
    // Cache reads and writes of the turn. inputTokens is uncached, so this is kept apart. Null when unknown.
    private Integer cachedInputTokens;
    // True when costUsd was worked out from estimated token counts. Null when there is no cost.
    private Boolean costEstimated;

    // Java Introspector maps JSON key "isAtlasTraffic" → setIsAtlasTraffic()
    public void setIsAtlasTraffic(boolean isAtlasTraffic) {
        this.isAtlasTraffic = isAtlasTraffic;
    }
}
