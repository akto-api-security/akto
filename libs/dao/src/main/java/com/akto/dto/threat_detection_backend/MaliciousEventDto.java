package com.akto.dto.threat_detection_backend;

import com.akto.dto.type.URLMethods;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

public class MaliciousEventDto {

  private String id;
  private String filterId;
  private String actor;
  private String latestApiIp;
  private String latestApiEndpoint;
  private String country;
  private String destCountry;
  private URLMethods.Method latestApiMethod;
  private String latestApiOrig;
  private long detectedAt;
  private int latestApiCollectionId;
  private EventType eventType;
  private String category;
  private String subCategory;
  private String type;
  private String refId;
  private String severity;
  private String metadata;
  private String overviewBehaviour;
  private Boolean successfulExploit;
  private Status status;
  private Label label;
  private String host;
  private String jiraTicketUrl;
  private String contextSource;
  private String sessionId;
  private String traceId;
  private List<OwaspCategory> owaspCategories;
  private String remediation;
  private String evidenceLine;
  // Case management for events marked for review. Field names are the Mongo field names.
  public static final String CASE_OWNER = "caseOwner";
  public static final String CASE_NOTES = "caseNotes";
  public static final String CASE_TIMELINE = "caseTimeline";
  private String caseOwner;
  private String caseNotes;
  private List<CaseActivity> caseTimeline;
  public static final String FIRST_TRIAGED_AT = "firstTriagedAt";
  private Long firstTriagedAt;
  // Bedrock caller ARN + prompt hash: events with the same key close together in time are one activity.
  private String groupKey;
  public static final String EVAL_TYPE = "evalType";
  public static final String EVAL_TYPE_CONFIG = "CONFIG";
  public static final String EVAL_TYPE_SKILL = "SKILL";
  public static final String EVAL_TYPE_APP_VULN = "APP_VULN";
  public static final String DEDUPE_KEY = "dedupeKey";
  public static final String FIRST_DETECTED_AT = "firstDetectedAt";
  private String evalType;
  private String dedupeKey;
  private Long firstDetectedAt;
  // Set only by the grouped activity list (never stored): how many events are behind this row, the first
  // one's time, their ids, and the policies they tripped.
  private Integer groupCount;
  private Long groupFirstDetectedAt;
  private List<String> groupEventIds;
  private List<String> groupFilterIds;
  public static final String HUMAN_RESPONSE = "humanResponse";
  public static final String TRACE_ID = "traceId";
  @JsonProperty("humanResponse")
  private String humanResponse;

  public enum HumanResponse {
    PENDING,
    APPROVED,
    BLOCKED
  }

  public enum EventType {
    SINGLE,
    AGGREGATED
  }

  public enum Status {
    ACTIVE,
    UNDER_REVIEW,
    IGNORED,
    TRAINING,
    HUMAN_APPROVAL,
    FIXED
  }

  public enum Label {
    THREAT,
    GUARDRAIL
  }

  public static class OwaspCategory {
    private String id;
    private String name;
    private String severity;
    private String confidence;

    public OwaspCategory() {}

    public OwaspCategory(String id, String name, String severity, String confidence) {
      this.id = id;
      this.name = name;
      this.severity = severity;
      this.confidence = confidence;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getConfidence() { return confidence; }
    public void setConfidence(String confidence) { this.confidence = confidence; }
  }

  // One entry of the case history: who changed what, when. Appended by MaliciousEventService, never edited.
  public static class CaseActivity {
    // activityType says which of status, owner and notes the entry is about; the others are empty.
    // STATUS: status = the new status. OWNER: owner = the new owner (empty when unassigned).
    // NOTES: notes = the notes as saved (empty when cleared).
    public static final String ACTIVITY_TYPE_STATUS = "STATUS";
    public static final String ACTIVITY_TYPE_OWNER = "OWNER";
    public static final String ACTIVITY_TYPE_NOTES = "NOTES";
    // Mongo field names of an entry, which the service writes by name in its pipeline update.
    public static final String TIMESTAMP = "timestamp";
    public static final String UPDATED_BY = "updatedBy";
    public static final String ACTIVITY_TYPE = "activityType";
    public static final String STATUS = "status";
    public static final String OWNER = "owner";
    public static final String NOTES = "notes";

    private long timestamp;
    private String updatedBy;
    private String activityType;
    private String status;
    private String owner;
    private String notes;

    public CaseActivity() {}

    public CaseActivity(long timestamp, String updatedBy, String activityType, String status, String owner, String notes) {
      this.timestamp = timestamp;
      this.updatedBy = updatedBy;
      this.activityType = activityType;
      this.status = status;
      this.owner = owner;
      this.notes = notes;
    }

    public long getTimestamp() { return timestamp; }
    public void setTimestamp(long timestamp) { this.timestamp = timestamp; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public String getActivityType() { return activityType; }
    public void setActivityType(String activityType) { this.activityType = activityType; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getOwner() { return owner; }
    public void setOwner(String owner) { this.owner = owner; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
  }

  public MaliciousEventDto() {}

  private MaliciousEventDto(Builder builder) {
    this.id = UUID.randomUUID().toString();
    this.filterId = builder.filterId;
    this.actor = builder.actor;
    this.latestApiIp = builder.latestApiIp;
    this.country = builder.country;
    this.destCountry = builder.destCountry;
    this.latestApiEndpoint = builder.latestApiEndpoint;
    this.latestApiMethod = builder.latestApiMethod;
    this.latestApiOrig = builder.latestApiOrig;
    this.latestApiCollectionId = builder.latestApiCollectionId;
    this.detectedAt = builder.detectedAt;
    this.eventType = builder.eventType;
    this.category = builder.category;
    this.subCategory = builder.subCategory;
    this.severity = builder.severity;
    this.type = builder.type;
    this.refId = builder.refId;
    this.status = builder.status != null ? builder.status : Status.ACTIVE;
    this.successfulExploit = builder.successfulExploit;
    this.label = builder.label;
    this.host = builder.host;
    this.metadata = builder.metadata;
    this.overviewBehaviour = builder.overviewBehaviour;
    this.jiraTicketUrl = builder.jiraTicketUrl;
    this.contextSource = builder.contextSource;
    this.sessionId = builder.sessionId;
    this.traceId = builder.traceId;
    this.owaspCategories = builder.owaspCategories;
    this.remediation = builder.remediation;
    this.humanResponse = builder.humanResponse;
    this.evidenceLine = builder.evidenceLine;
    this.groupKey = builder.groupKey;
    this.evalType = builder.evalType;
    this.dedupeKey = builder.dedupeKey;
  }

  public static class Builder {
    public EventType eventType;
    private String filterId;
    private String actor;
    private String latestApiIp;
    private String country;
    private String destCountry;
    private String latestApiEndpoint;
    private URLMethods.Method latestApiMethod;
    private String latestApiOrig;
    private int latestApiCollectionId;
    private long detectedAt;
    private String category;
    private String subCategory;
    private String refId;
    private String type;
    private String severity;
    private String metadata;
    private String overviewBehaviour;
    private Status status;
    private Boolean successfulExploit;
    private Label label;
    private String host;
    private String jiraTicketUrl;
    private String contextSource;
    private String sessionId;
    private String traceId;
    private List<OwaspCategory> owaspCategories;
    private String remediation;
    private String humanResponse;
    private String evidenceLine;
    private String groupKey;
    private String evalType;
    private String dedupeKey;

    public Builder setFilterId(String filterId) {
      this.filterId = filterId;
      return this;
    }

    public Builder setActor(String actor) {
      this.actor = actor;
      return this;
    }

    public Builder setLatestApiIp(String ip) {
      this.latestApiIp = ip;
      return this;
    }

    public Builder setCountry(String country) {
      this.country = country;
      return this;
    }

    public Builder setDestCountry(String destCountry) {
      this.destCountry = destCountry;
      return this;
    }

    public Builder setLatestApiEndpoint(String latestApiEndpoint) {
      this.latestApiEndpoint = latestApiEndpoint;
      return this;
    }

    public Builder setLatestApiMethod(URLMethods.Method latestApiMethod) {
      this.latestApiMethod = latestApiMethod;
      return this;
    }

    public Builder setLatestApiOrig(String latestApiOrig) {
      this.latestApiOrig = latestApiOrig;
      return this;
    }

    public Builder setDetectedAt(long detectedAt) {
      this.detectedAt = detectedAt;
      return this;
    }

    public Builder setLatestApiCollectionId(int latestApiCollectionId) {
      this.latestApiCollectionId = latestApiCollectionId;
      return this;
    }

    public Builder setEventType(EventType eventType) {
      this.eventType = eventType;
      return this;
    }

    public Builder setCategory(String category) {
      this.category = category;
      return this;
    }

    public Builder setSubCategory(String subCategory) {
      this.subCategory = subCategory;
      return this;
    }

    public Builder setRefId(String refId) {
      this.refId = refId;
      return this;
    }

    public Builder setSeverity(String severity) {
      this.severity = severity;
      return this;
    }

    public Builder setType(String type) {
      this.type = type;
      return this;
    }

    public Builder setOverviewBehaviour(String overviewBehaviour) {
      this.overviewBehaviour = overviewBehaviour;
      return this;
    }

    public Builder setMetadata(String metadata) { 
      this.metadata = metadata;
      return this;
    }

    public Builder setSuccessfulExploit(Boolean successfulExploit) {
      this.successfulExploit = successfulExploit;
      return this;
    }

    public Builder setStatus(Status status) {
      this.status = status;
      return this;
    }

    public Builder setLabel(Label label) {
      this.label = label;
      return this;
    }

    public Builder setHost(String host) {
      this.host = host;
      return this;
    }

    public Builder setJiraTicketUrl(String jiraTicketUrl) {
      this.jiraTicketUrl = jiraTicketUrl;
      return this;
    }

    public Builder setContextSource(String contextSource) {
      this.contextSource = contextSource;
      return this;
    }

    public Builder setSessionId(String sessionId) {
      this.sessionId = sessionId;
      return this;
    }

    public Builder setTraceId(String traceId) {
      this.traceId = traceId;
      return this;
    }

    public Builder setRemediation(String remediation) {
      this.remediation = remediation;
      return this;
    }

    public Builder setGroupKey(String groupKey) {
      this.groupKey = groupKey;
      return this;
    }

    public Builder setEvalType(String evalType) {
      this.evalType = evalType;
      return this;
    }

    public Builder setDedupeKey(String dedupeKey) {
      this.dedupeKey = dedupeKey;
      return this;
    }

    public Builder setEvidenceLine(String evidenceLine) {
      this.evidenceLine = evidenceLine;
      return this;
    }

    public Builder setOwaspCategories(List<OwaspCategory> owaspCategories) {
      this.owaspCategories = owaspCategories;
      return this;
    }

    public Builder setHumanResponse(String humanResponse) {
      this.humanResponse = humanResponse;
      return this;
    }

    public MaliciousEventDto build() {
      return new MaliciousEventDto(this);
    }
  }

  public String getOverviewBehaviour() {
    return overviewBehaviour;
  }

  public void setOverviewBehaviour(String overviewBehaviour) {
    this.overviewBehaviour = overviewBehaviour;
  }

  public String getMetadata() {
    return metadata;
  }

  public void setMetadata(String metadata) {
    this.metadata = metadata;
  }

  public Boolean getSuccessfulExploit() {
    return successfulExploit;
  }

  public void setSuccessfulExploit(Boolean successfulExploit) {
    this.successfulExploit = successfulExploit;
  }

  public String getId() {
    return id;
  }

  public String getFilterId() {
    return filterId;
  }

  public String getActor() {
    return actor;
  }

  public String getLatestApiIp() {
    return latestApiIp;
  }

  public String getLatestApiEndpoint() {
    return latestApiEndpoint;
  }

  public String getCountry() {
    return country;
  }

  public String getDestCountry() {
    return destCountry;
  }

  public URLMethods.Method getLatestApiMethod() {
    return latestApiMethod;
  }

  public String getLatestApiOrig() {
    return latestApiOrig;
  }

  public long getDetectedAt() {
    return detectedAt;
  }

  public int getLatestApiCollectionId() {
    return latestApiCollectionId;
  }

  public EventType getEventType() {
    return eventType;
  }

  public static Builder newBuilder() {
    return new Builder();
  }

  public void setId(String id) {
    this.id = id;
  }

  public void setFilterId(String filterId) {
    this.filterId = filterId;
  }

  public void setActor(String actor) {
    this.actor = actor;
  }

  public void setLatestApiIp(String ip) {
    this.latestApiIp = ip;
  }

  public void setLatestApiEndpoint(String latestApiEndpoint) {
    this.latestApiEndpoint = latestApiEndpoint;
  }

  public void setCountry(String country) {
    this.country = country;
  }

  public void setDestCountry(String destCountry) {
    this.destCountry = destCountry;
  }

  public void setLatestApiMethod(URLMethods.Method latestApiMethod) {
    this.latestApiMethod = latestApiMethod;
  }

  public void setLatestApiOrig(String latestApiOrig) {
    this.latestApiOrig = latestApiOrig;
  }

  public void setDetectedAt(long detectedAt) {
    this.detectedAt = detectedAt;
  }

  public void setLatestApiCollectionId(int latestApiCollectionId) {
    this.latestApiCollectionId = latestApiCollectionId;
  }

  public void setEventType(EventType eventType) {
    this.eventType = eventType;
  }

  public String getCategory() {
    return category;
  }

  public void setCategory(String category) {
    this.category = category;
  }

  public String getSubCategory() {
    return subCategory;
  }

  public void setSubCategory(String subCategory) {
    this.subCategory = subCategory;
  }

  public String getType() {
    return type;
  }

  public void setType(String type) {
    this.type = type;
  }

  public String getRefId() {
    return refId;
  }

  public void setRefId(String refId) {
    this.refId = refId;
  }

  public String getSeverity() {
    return severity;
  }
  
  public void setSeverity(String severity) {
    this.severity = severity;
  }

  public Status getStatus() {
    return status != null ? status : Status.ACTIVE;
  }

  public void setStatus(Status status) {
    this.status = status;
  }

  public Label getLabel() {
    return label;
  }

  public void setLabel(Label label) {
    this.label = label;
  }

  public String getHost() {
    return host;
  }

  public void setHost(String host) {
    this.host = host;
  }

  public String getJiraTicketUrl() {
    return jiraTicketUrl;
  }

  public void setJiraTicketUrl(String jiraTicketUrl) {
    this.jiraTicketUrl = jiraTicketUrl;
  }

  public String getContextSource() {
    return contextSource;
  }

  public void setContextSource(String contextSource) {
    this.contextSource = contextSource;
  }

  public String getSessionId() {
    return sessionId;
  }

  public void setSessionId(String sessionId) {
    this.sessionId = sessionId;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getRemediation() {
    return remediation;
  }

  public void setRemediation(String remediation) {
    this.remediation = remediation;
  }

  public String getEvidenceLine() {
    return evidenceLine;
  }

  public void setEvidenceLine(String evidenceLine) {
    this.evidenceLine = evidenceLine;
  }

  public String getCaseOwner() {
    return caseOwner;
  }

  public void setCaseOwner(String caseOwner) {
    this.caseOwner = caseOwner;
  }

  public String getCaseNotes() {
    return caseNotes;
  }

  public void setCaseNotes(String caseNotes) {
    this.caseNotes = caseNotes;
  }

  public List<CaseActivity> getCaseTimeline() {
    return caseTimeline;
  }

  public void setCaseTimeline(List<CaseActivity> caseTimeline) {
    this.caseTimeline = caseTimeline;
  }

  public Long getFirstTriagedAt() {
    return firstTriagedAt;
  }

  public void setFirstTriagedAt(Long firstTriagedAt) {
    this.firstTriagedAt = firstTriagedAt;
  }

  public List<OwaspCategory> getOwaspCategories() {
    return owaspCategories;
  }

  public void setOwaspCategories(List<OwaspCategory> owaspCategories) {
    this.owaspCategories = owaspCategories;
  }

  public String getEvalType() {
    return evalType;
  }

  public void setEvalType(String evalType) {
    this.evalType = evalType;
  }

  public String getDedupeKey() {
    return dedupeKey;
  }

  public void setDedupeKey(String dedupeKey) {
    this.dedupeKey = dedupeKey;
  }

  public Long getFirstDetectedAt() {
    return firstDetectedAt;
  }

  public void setFirstDetectedAt(Long firstDetectedAt) {
    this.firstDetectedAt = firstDetectedAt;
  }

  public String getGroupKey() {
    return groupKey;
  }

  public void setGroupKey(String groupKey) {
    this.groupKey = groupKey;
  }

  public Integer getGroupCount() {
    return groupCount;
  }

  public void setGroupCount(Integer groupCount) {
    this.groupCount = groupCount;
  }

  public Long getGroupFirstDetectedAt() {
    return groupFirstDetectedAt;
  }

  public void setGroupFirstDetectedAt(Long groupFirstDetectedAt) {
    this.groupFirstDetectedAt = groupFirstDetectedAt;
  }

  public List<String> getGroupEventIds() {
    return groupEventIds;
  }

  public void setGroupEventIds(List<String> groupEventIds) {
    this.groupEventIds = groupEventIds;
  }

  public List<String> getGroupFilterIds() {
    return groupFilterIds;
  }

  public void setGroupFilterIds(List<String> groupFilterIds) {
    this.groupFilterIds = groupFilterIds;
  }

  public String getHumanResponse() {
    return humanResponse;
  }

  public void setHumanResponse(String humanResponse) {
    this.humanResponse = humanResponse;
  }

}
