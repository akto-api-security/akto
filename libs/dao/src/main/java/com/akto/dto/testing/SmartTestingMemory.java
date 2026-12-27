package com.akto.dto.testing;

import org.bson.types.ObjectId;

import java.util.Map;

/**
 * One fact the smart-testing service learned about an API host (a request recipe that worked, a rule, an object it
 * made, a refusal, a past result, …), kept so the next scan of the same host starts from it. Unique per
 * (host, kind, key). The service computes confidence and writes data/evidence; Akto treats data as opaque.
 */
public class SmartTestingMemory {

    public enum Kind { RECIPE, RULE, OWN_OBJECT, REFUSAL, OUTCOME, STEERING, ACCESS, STACK }

    public enum State { ACTIVE, RETIRED }

    /** Reported by the service after relying on a fact. */
    public enum Outcome { WORKED, FAILED }

    public static final int MAX_KEY = 500;
    public static final int MAX_SUBJECT = 300;
    public static final int MAX_SUMMARY = 1000;
    public static final int MAX_DATA_BYTES = 16 * 1024;
    public static final int MAX_EVIDENCE_BYTES = 2 * 1024;

    public static final String ID = "_id";
    private ObjectId id;

    public static final String HOST = "host";
    private String host; // lowercase host[:port]
    public static final String KIND = "kind";
    private Kind kind;
    public static final String KEY = "key";
    private String key;
    public static final String SUBJECT = "subject";
    private String subject; // METHOD /path/{param}, a collection, or "" for the whole host
    public static final String SUMMARY = "summary";
    private String summary;
    public static final String DATA = "data";
    private Map<String, Object> data;
    public static final String EVIDENCE = "evidence";
    private Map<String, Object> evidence;
    public static final String CONFIDENCE = "confidence";
    private double confidence;
    public static final String USES = "uses";
    private int uses;
    public static final String SUCCESSES = "successes";
    private int successes;
    public static final String FAILURES = "failures";
    private int failures;
    public static final String CREATED_TS = "createdTs";
    private int createdTs;
    public static final String UPDATED_TS = "updatedTs";
    private int updatedTs;
    public static final String LAST_CONFIRMED_TS = "lastConfirmedTs";
    private int lastConfirmedTs;
    public static final String EXPIRES_TS = "expiresTs";
    private int expiresTs; // 0 = no expiry
    public static final String STATE = "state";
    private State state;

    public SmartTestingMemory() { }

    public ObjectId getId() { return id; }
    public void setId(ObjectId id) { this.id = id; }

    public String getHost() { return host; }
    public void setHost(String host) { this.host = host; }

    public Kind getKind() { return kind; }
    public void setKind(Kind kind) { this.kind = kind; }

    public String getKey() { return key; }
    public void setKey(String key) { this.key = key; }

    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }

    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }

    public Map<String, Object> getData() { return data; }
    public void setData(Map<String, Object> data) { this.data = data; }

    public Map<String, Object> getEvidence() { return evidence; }
    public void setEvidence(Map<String, Object> evidence) { this.evidence = evidence; }

    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }

    public int getUses() { return uses; }
    public void setUses(int uses) { this.uses = uses; }

    public int getSuccesses() { return successes; }
    public void setSuccesses(int successes) { this.successes = successes; }

    public int getFailures() { return failures; }
    public void setFailures(int failures) { this.failures = failures; }

    public int getCreatedTs() { return createdTs; }
    public void setCreatedTs(int createdTs) { this.createdTs = createdTs; }

    public int getUpdatedTs() { return updatedTs; }
    public void setUpdatedTs(int updatedTs) { this.updatedTs = updatedTs; }

    public int getLastConfirmedTs() { return lastConfirmedTs; }
    public void setLastConfirmedTs(int lastConfirmedTs) { this.lastConfirmedTs = lastConfirmedTs; }

    public int getExpiresTs() { return expiresTs; }
    public void setExpiresTs(int expiresTs) { this.expiresTs = expiresTs; }

    public State getState() { return state; }
    public void setState(State state) { this.state = state; }
}
