package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.TraceSummary;

import java.util.List;

/** What the cron knows about one trace this tick: who, where, when, and its latest turns (truncated). */
public final class TraceWork {

    /** One user turn and the agent's reply, already truncated for the prompt. */
    public static final class Turn {
        public final String query;
        public final String response;

        public Turn(String query, String response) {
            this.query = query;
            this.response = response;
        }
    }

    public final String traceId;
    public final String sessionIdentifier;
    public final String serviceId;
    public final String deviceId;
    public final String userName;
    public final boolean atlasTraffic;
    public final List<Turn> turns;
    public final List<TraceSummary.Topic> topics;
    public final long firstTs;
    public final long latestTs;

    public TraceWork(String traceId, String sessionIdentifier, String serviceId, String deviceId, String userName,
                     boolean atlasTraffic, List<Turn> turns, List<TraceSummary.Topic> topics,
                     long firstTs, long latestTs) {
        this.traceId = traceId;
        this.sessionIdentifier = sessionIdentifier;
        this.serviceId = serviceId;
        this.deviceId = deviceId;
        this.userName = userName;
        this.atlasTraffic = atlasTraffic;
        this.turns = turns;
        this.topics = topics;
        this.firstTs = firstTs;
        this.latestTs = latestTs;
    }
}
