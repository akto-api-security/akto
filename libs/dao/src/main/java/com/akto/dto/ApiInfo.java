package com.akto.dto;

import com.akto.dao.context.Context;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.type.URLMethods;
import com.akto.util.Util;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.bson.codecs.pojo.annotations.BsonIgnore;

import java.util.*;

public class ApiInfo {
    // !!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!
    // WHENEVER NEW FIELD IS ADDED MAKE SURE TO UPDATE getUpdates METHOD OF AktoPolicy.java AND MERGE METHOD OF
    // ApiInfo.java
    // !!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!
    private ApiInfoKey id;
    public static final String ID_API_COLLECTION_ID = "_id." + ApiInfoKey.API_COLLECTION_ID;
    public static final String ID_URL = "_id." + ApiInfoKey.URL;
    public static final String ID_METHOD = "_id." + ApiInfoKey.METHOD;

    public static final String ALL_AUTH_TYPES_FOUND = "allAuthTypesFound";
    private Set<Set<String>> allAuthTypesFound;



    // this annotation makes sure that data is not stored in mongo
    @BsonIgnore
    private List<String> actualAuthType;

    public static final String API_ACCESS_TYPES = "apiAccessTypes";
    private Set<ApiAccessType> apiAccessTypes;
    public static final String VIOLATIONS = "violations";
    private Map<String, Integer> violations;
    public static final String LAST_SEEN = "lastSeen";
    public static final String LAST_TESTED = "lastTested";
    public static final String TOTAL_TESTED_COUNT = "totalTestedCount";
    private int lastSeen;
    private int lastTested;
    public static final String IS_SENSITIVE = "isSensitive";
    private boolean isSensitive;
    public static final String SEVERITY_SCORE = "severityScore";
    private float severityScore;
    public static final String COLLECTION_IDS = "collectionIds";
    private List<Integer> collectionIds;

    public static final String RISK_SCORE = "riskScore";
    private float riskScore;

    public static final String RISK_SCORE_FACTORS = "riskScoreFactors";
    private List<RiskScoreFactor> riskScoreFactors;

    public static final String RISK_SCORE_FACTORS_SCORE = "riskScoreFactorsScore";
    private float riskScoreFactorsScore;
    /** True when {@link #riskScoreFactorsScore} was present on the loaded document (vs default 0). */
    private transient boolean riskScoreFactorsScorePresent;

    public static final String LAST_CALCULATED_TIME = "lastCalculatedTime";
    private int lastCalculatedTime;

    private ApiType apiType;
    public static final String API_TYPE = "apiType";

    public static final String RESPONSE_CODES = "responseCodes";
    private List<Integer> responseCodes;

    public static final String DISCOVERED_TIMESTAMP = "discoveredTimestamp";
    private int discoveredTimestamp;

    public static final String SOURCES = "sources";
    Map<String, Object> sources;

    public static final String DESCRIPTION = "description";
    private String description;

    public static final String TAGS_STRING = "tagsList";
    private List<CollectionTags> tagsList;

    public static final String RATELIMITS = "rateLimits";
    private Map<String, Map<String, Integer>> rateLimits;

    public static final String RATE_LIMIT_CONFIDENCE = "rateLimitConfidence";
    private float rateLimitConfidence;

    public static final String PARENT_MCP_TOOL_NAMES = "parentMcpToolNames";
    private List<String> parentMcpToolNames;

    public static final String DETECTED_BASE_PROMPT = "detectedBasePrompt";
    private String detectedBasePrompt;

    private float threatScore;
    public static final String THREAT_SCORE = "threatScore";

    public static final String THREAT_ACTIVITY_NAMES = "threatActivityNames";
    private List<String> threatActivityNames;

    public static final String AGENT_PROXY_GUARDRAIL_ENABLED = "agentProxyGuardrailEnabled";
    private boolean agentProxyGuardrailEnabled;

    public static final String IS_SKILL_BLOCKED = "isSkillBlocked";
    private boolean isSkillBlocked;

    public static final String IS_CONNECTION_STRING = "isConnectionString";
    private boolean isConnectionString;

    public static final String TAGS_LIST = "tagsList";
    // private List<ApiInfoTag> tagsList;

    @Getter
    @Setter
    @AllArgsConstructor
    @NoArgsConstructor
    public static class ApiInfoTag {
        public static final String KEY = "key";
        public static final String VALUE = "value";

        private String key;
        private String value;
    }

    public static class RiskScoreFactor {
        private float points;
        private String label;
        private String detail;

        public RiskScoreFactor() {
        }

        public RiskScoreFactor(float points, String label, String detail) {
            this.points = points;
            this.label = label;
            this.detail = detail;
        }

        public float getPoints() {
            return points;
        }

        public void setPoints(float points) {
            this.points = points;
        }

        public String getLabel() {
            return label;
        }

        public void setLabel(String label) {
            this.label = label;
        }

        public String getDetail() {
            return detail;
        }

        public void setDetail(String detail) {
            this.detail = detail;
        }
    }

    public static class MessageFieldEntry {
        private String fieldPath;
        private String description;

        public MessageFieldEntry() {}

        public MessageFieldEntry(String fieldPath, String description) {
            this.fieldPath = fieldPath;
            this.description = description;
        }

        public String getFieldPath() { return fieldPath; }
        public void setFieldPath(String fieldPath) { this.fieldPath = fieldPath; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
    }

    public static class GuardrailSchema {
        private List<MessageFieldEntry> requestMessageFields;
        private List<MessageFieldEntry> responseMessageFields;
        private Integer blockedResponseCode;
        private String blockedResponseBody;
        private String blockedResponseContentType;

        public GuardrailSchema() {}

        public List<MessageFieldEntry> getRequestMessageFields() { return requestMessageFields; }
        public void setRequestMessageFields(List<MessageFieldEntry> requestMessageFields) { this.requestMessageFields = requestMessageFields; }

        public List<MessageFieldEntry> getResponseMessageFields() { return responseMessageFields; }
        public void setResponseMessageFields(List<MessageFieldEntry> responseMessageFields) { this.responseMessageFields = responseMessageFields; }

        public Integer getBlockedResponseCode() { return blockedResponseCode; }
        public void setBlockedResponseCode(Integer blockedResponseCode) { this.blockedResponseCode = blockedResponseCode; }

        public String getBlockedResponseBody() { return blockedResponseBody; }
        public void setBlockedResponseBody(String blockedResponseBody) { this.blockedResponseBody = blockedResponseBody; }

        public String getBlockedResponseContentType() { return blockedResponseContentType; }
        public void setBlockedResponseContentType(String blockedResponseContentType) { this.blockedResponseContentType = blockedResponseContentType; }
    }

    public static final String GUARDRAIL_SCHEMA = "guardrailSchema";
    private GuardrailSchema guardrailSchema;

    public static class ToolInfo {
        public static final String CAPABILITY = "capability";
        public static final String CALCULATED_AT = "calculatedAt";

        private String capability;
        private int calculatedAt;

        public ToolInfo() {}

        public ToolInfo(String capability, int calculatedAt) {
            this.capability = capability;
            this.calculatedAt = calculatedAt;
        }

        public String getCapability() { return capability; }
        public void setCapability(String capability) { this.capability = capability; }

        public int getCalculatedAt() { return calculatedAt; }
        public void setCalculatedAt(int calculatedAt) { this.calculatedAt = calculatedAt; }
    }

    public static final String TOOL_INFO = "toolInfo";
    public static final String TOOL_INFO_CAPABILITY = TOOL_INFO + "." + ToolInfo.CAPABILITY;
    public static final String TOOL_INFO_CALCULATED_AT = TOOL_INFO + "." + ToolInfo.CALCULATED_AT;
    private ToolInfo toolInfo;

    public enum ApiType {
        REST, GRAPHQL, GRPC, SOAP, WEBSOCKET
    }

    /**
     * Auth type constants - using String instead of enum for flexibility with custom types.
     * Standard auth types remain as constants, custom types use their CustomAuthType.name.
     * This allows dynamic auth type names from CustomAuthType configurations.
     */
    public static class AuthType {
        public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
        public static final String BASIC = "BASIC";
        public static final String AUTHORIZATION_HEADER = "AUTHORIZATION_HEADER";
        public static final String JWT = "JWT";
        public static final String API_TOKEN = "API_TOKEN";
        public static final String BEARER = "BEARER";
        public static final String CUSTOM = "CUSTOM";  // Kept for backward compatibility
        public static final String API_KEY = "API_KEY";
        public static final String MTLS = "MTLS";
        public static final String SESSION_TOKEN = "SESSION_TOKEN";

        private AuthType() {} // Prevent instantiation

        /**
         * Returns all standard auth type constants.
         * Used for testing and demo data generation.
         */
        public static String[] getAllStandardTypes() {
            return new String[]{
                UNAUTHENTICATED,
                BASIC,
                AUTHORIZATION_HEADER,
                JWT,
                API_TOKEN,
                BEARER,
                CUSTOM,
                API_KEY,
                MTLS,
                SESSION_TOKEN
            };
        }
    }

    public enum ApiAccessType {
        PUBLIC, PRIVATE, PARTNER, THIRD_PARTY
    }

    public static class ApiInfoKey {
        public static final String API_COLLECTION_ID = "apiCollectionId";
        int apiCollectionId;
        public static final String URL = "url";
        public String url;
        public static final String METHOD = "method";
        public URLMethods.Method method;

        public ApiInfoKey() {
        }

        public ApiInfoKey(int apiCollectionId, String url, URLMethods.Method method) {
            this.apiCollectionId = apiCollectionId;
            this.url = url;
            this.method = method;
        }

        public int getApiCollectionId() {
            return apiCollectionId;
        }

        public void setApiCollectionId(int apiCollectionId) {
            this.apiCollectionId = apiCollectionId;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public URLMethods.Method getMethod() {
            return method;
        }

        public void setMethod(URLMethods.Method method) {
            this.method = method;
        }

        @Override
        public int hashCode() {
            return Objects.hash(url, method, apiCollectionId);
        }

        @Override
        public boolean equals(Object o) {
            if (o == this)
                return true;
            if (!(o instanceof ApiInfoKey)) {
                return false;
            }
            ApiInfoKey apiInfoKey= (ApiInfoKey) o;
            return
                    url.equals(apiInfoKey.url) && method.equals(apiInfoKey.method)
                            && apiCollectionId == apiInfoKey.apiCollectionId;
        }


        @Override
        public String toString() {
            return apiCollectionId + " " + url + " " + method;
        }

    }


    public ApiInfo() { }

    public ApiInfo(int apiCollectionId, String url, URLMethods.Method method) {
        this(new ApiInfoKey(apiCollectionId, url, method));
    }

    public ApiInfo(ApiInfoKey apiInfoKey) {
        this.id = apiInfoKey;
        this.violations = new HashMap<>();

        // Initialize rate limits with -1 => no limits
        this.rateLimits = new HashMap<>();
        // Initialize with default structure for common time windows
        Map<String, Integer> defaultMetrics = new HashMap<>();
        defaultMetrics.put("p50", -1);
        defaultMetrics.put("p75", -1);
        defaultMetrics.put("p90", -1);
        defaultMetrics.put("max_requests", -1);
        
        // Initialize for 5, 15, and 30 minute windows
        this.rateLimits.put("5", new HashMap<>(defaultMetrics));
        this.rateLimits.put("15", new HashMap<>(defaultMetrics));
        this.rateLimits.put("30", new HashMap<>(defaultMetrics));

        this.apiAccessTypes = new HashSet<>();
        this.allAuthTypesFound = new HashSet<>();
        this.lastSeen = Context.now();
        this.lastTested = 0 ;
        this.isSensitive = false;
        this.severityScore = 0;
        this.riskScore = 0 ;
        this.lastCalculatedTime = 0;
        this.agentProxyGuardrailEnabled = false;
        if(apiInfoKey != null){
            this.collectionIds = Arrays.asList(apiInfoKey.getApiCollectionId());
        }
        this.responseCodes = new ArrayList<>();
    }

    public static boolean isRestContentType(String contentType) {
        return contentType.contains("application/json")
                || contentType.contains("application/x-www-form-urlencoded")
                || contentType.contains("multipart/form-data");
    }

    public static boolean isSoapContentType(String contentType) {
        return contentType.contains("soap") ||  contentType.contains("xml");
    }

    public static boolean isGrpcContentType(String contentType) {
        return contentType.contains("grpc");
    }

    public static ApiType findApiTypeFromResponseParams(HttpResponseParams responseParams) {
        if (HttpResponseParams.isGraphql(responseParams)) return ApiType.GRAPHQL;

        HttpRequestParams requestParams = responseParams.requestParams;
        Map<String, List<String>> requestHeaders = requestParams.getHeaders();
        List<String> contentTypes = requestHeaders.getOrDefault("content-type", new ArrayList<>());
        for (String contentType: contentTypes) {
            if (isRestContentType(contentType)) return ApiType.REST;
            if (isSoapContentType(contentType)) return ApiType.SOAP;
            if (isGrpcContentType(contentType)) return ApiType.GRPC;
        }

        return ApiType.REST;

        // String requestBody = requestParams.getPayload();
        // String responseBody = responseParams.getPayload();
        // boolean requestBodyIsJson = (requestBody.startsWith("{") && requestBody.endsWith("}")) || (requestBody.startsWith("[") && requestBody.endsWith("]"));
        // boolean responseBodyIsJson = (responseBody.startsWith("{") && responseBody.endsWith("}")) || (responseBody.startsWith("[") && responseBody.endsWith("]"));

        // if (requestBodyIsJson || responseBodyIsJson) return ApiType.REST;
        // return null;
    }

    public ApiInfo(HttpResponseParams httpResponseParams) {
        this(
                httpResponseParams.getRequestParams().getApiCollectionId(),
                httpResponseParams.getRequestParams().getURL(),
                URLMethods.Method.fromString(httpResponseParams.getRequestParams().getMethod())
        );
    }

    public Map<String, Integer> getViolations() {
        return violations;
    }

    public void updateCustomFields(Map<String, Integer> updatedFields) {
        for (String key: updatedFields.keySet()) {
            this.violations.put(key, updatedFields.get(key));
        }
    }

    public void merge(ApiInfo that) {
        // never merge id
        if (that.lastSeen > this.lastSeen) {
            this.lastSeen = that.lastSeen;
        }

        if((that.lastTested != 0) && that.lastTested > this.lastTested){
            this.lastTested = that.lastTested ;
        }
        this.isSensitive = that.isSensitive || this.isSensitive;
        this.severityScore = this.severityScore + that.severityScore;
        if (that.riskScore > this.riskScore) {
            this.riskScore = that.riskScore;
            this.riskScoreFactors = that.riskScoreFactors;
            this.riskScoreFactorsScore = that.riskScoreFactorsScore;
            this.riskScoreFactorsScorePresent = that.riskScoreFactorsScorePresent;
        }
        if (that.threatScore > this.threatScore) {
            this.threatScore = that.threatScore;
            this.threatActivityNames = that.threatActivityNames;
        } else {
            this.threatScore = Math.max(this.threatScore, that.threatScore);
        }

        if (that.lastCalculatedTime > this.lastCalculatedTime) {
            this.lastCalculatedTime = that.lastCalculatedTime;
        }

        for (String k: that.violations.keySet()) {
            if (this.violations.get(k) == null || that.violations.get(k) > this.violations.get(k)) {
                this.violations.put(k,that.violations.get(k));
            }
        }

        this.allAuthTypesFound.addAll(that.allAuthTypesFound);

        this.apiAccessTypes.addAll(that.getApiAccessTypes());

        // Merge rateLimits - for each time window, take the maximum value for each metric
        for (String timeWindow: that.rateLimits.keySet()) {
            Map<String, Integer> thatMetrics = that.rateLimits.get(timeWindow);
            Map<String, Integer> thisMetrics = this.rateLimits.get(timeWindow);
            
            if (thisMetrics == null) {
                this.rateLimits.put(timeWindow, new HashMap<>(thatMetrics));
            } else {
                for (String metric: thatMetrics.keySet()) {
                    Integer thatValue = thatMetrics.get(metric);
                    Integer thisValue = thisMetrics.get(metric);
                    if (thisValue == null || thatValue > thisValue) {
                        thisMetrics.put(metric, thatValue);
                    }
                }
            }
        }

        // Merge rateLimitConfidence - take the maximum confidence
        this.rateLimitConfidence = Math.max(this.rateLimitConfidence, that.rateLimitConfidence);

        this.isConnectionString = this.isConnectionString || that.isConnectionString;

        // Merge tagsList — union; compare on keyName+value only (ignore timestamp/source)
        if (that.tagsList != null && !that.tagsList.isEmpty()) {
            if (this.tagsList == null) {
                this.tagsList = new ArrayList<>(that.tagsList);
            } else {
                for (CollectionTags tag : that.tagsList) {
                    boolean alreadyPresent = this.tagsList.stream().anyMatch(t ->
                        java.util.Objects.equals(t.getKeyName(), tag.getKeyName()) &&
                        java.util.Objects.equals(t.getValue(), tag.getValue())
                    );
                    if (!alreadyPresent) {
                        this.tagsList.add(tag);
                    }
                }
            }
        }

    }

    public void setViolations(Map<String, Integer> violations) {
        this.violations = violations;
    }

    private static String mainKey(String url, URLMethods.Method method, int apiCollectionId) {
        return url + "," + method + "," + apiCollectionId;
    }

    public String key() {
        return mainKey(this.id.url, this.id.method, this.id.apiCollectionId);
    }

    public static String keyFromHttpResponseParams(HttpResponseParams httpResponseParams) {
        return mainKey(
                httpResponseParams.getRequestParams().getURL(),
                URLMethods.Method.fromString(httpResponseParams.getRequestParams().getMethod()),
                httpResponseParams.getRequestParams().getApiCollectionId()
        );
    }

    public void calculateActualAuth() {
        List<String> result = new ArrayList<>();
        Set<String> uniqueAuths = new HashSet<>();
        for (Set<String> authTypes: this.allAuthTypesFound) {
            if (authTypes.contains(AuthType.UNAUTHENTICATED)) {
                this.actualAuthType = Collections.singletonList(AuthType.UNAUTHENTICATED);
                uniqueAuths.add(AuthType.UNAUTHENTICATED);
                return;
            }
            if (authTypes.size() > 0) {
                uniqueAuths.addAll(authTypes);
            }
        }

        for (String authType: uniqueAuths) {
            result.add(authType);
        }

        this.actualAuthType = result;

    }

    public ApiAccessType findActualAccessType() {
        if (apiAccessTypes == null || apiAccessTypes.isEmpty()) return null;
        if (this.apiAccessTypes.contains(ApiAccessType.PUBLIC)) return ApiAccessType.PUBLIC;
        if (this.apiAccessTypes.contains(ApiAccessType.PARTNER)) return ApiAccessType.PARTNER;
        if (this.apiAccessTypes.contains(ApiAccessType.THIRD_PARTY)) return ApiAccessType.THIRD_PARTY;
        return new ArrayList<>(apiAccessTypes).get(0);
    }

    public void addStats(ApiStats apiStats) {
        this.calculateActualAuth();
        List<String> actualAuthTypes = this.actualAuthType;
        if (actualAuthTypes != null && !actualAuthTypes.isEmpty()) {
            String authType = actualAuthTypes.get(0);
            // Aggregate custom auth types as CUSTOM for statistics
            if (!isStandardAuthType(authType)) {
                apiStats.addAuthType(AuthType.CUSTOM);
            } else {
                apiStats.addAuthType(authType);
            }
        }

        apiStats.addRiskScore(Math.round(this.riskScore));

        apiStats.addAccessType(this.findActualAccessType());

        apiStats.addApiType(this.apiType);
    }

    /**
     * Checks if the given auth type is a standard predefined type.
     * Custom auth type names (from CustomAuthType.name) return false.
     */
    private boolean isStandardAuthType(String authType) {
        return authType.equals(AuthType.UNAUTHENTICATED) ||
               authType.equals(AuthType.BASIC) ||
               authType.equals(AuthType.AUTHORIZATION_HEADER) ||
               authType.equals(AuthType.JWT) ||
               authType.equals(AuthType.API_TOKEN) ||
               authType.equals(AuthType.BEARER) ||
               authType.equals(AuthType.API_KEY) ||
               authType.equals(AuthType.MTLS) ||
               authType.equals(AuthType.SESSION_TOKEN);
    }

    public String findSeverity() {
        if (this.severityScore >= 1000) return "CRITICAL";
        if (this.severityScore >= 100) return "HIGH";
        if (this.severityScore >= 10) return "MEDIUM";
        if (this.severityScore > 1) return "LOW";

        return null;
    }

    public static ApiInfoKey getApiInfoKeyFromString(String key) {
        String[] parts = key.split(" ");
        return new ApiInfoKey(Integer.parseInt(parts[0]), parts[1], URLMethods.Method.valueOf(parts[2]));
    }

    @Override
    public String toString() {
        return "{" +
                " id='" + getId() + "'" +
                ", allAuthTypesFound='" + getAllAuthTypesFound() + "'" +
                ", lastSeen='" + getLastSeen() + "'" +
                ", lastTested='" + getLastTested() + "'" +
                ", violations='" + getViolations() + "'" +
                ", accessTypes='" + getApiAccessTypes() + "'" +
                ", isSensitive='" + getIsSensitive() + "'" +
                ", severityScore='" + getSeverityScore() + "'" +
                ", riskScore='" + getRiskScore() + "'" +
                ", lastCalculatedTime='" + getLastCalculatedTime() + "'" +
                "}";
    }


    public ApiInfoKey getId() {
        return id;
    }

    public void setId(ApiInfoKey id) {
        this.collectionIds = Util.replaceElementInList(this.collectionIds, 
        id == null ? null : (Integer) id.getApiCollectionId(),
        this.id == null ? null : (Integer) this.id.getApiCollectionId());
        this.id = id;
    }

    public static String getNormalizedUrl(String url) {
        if (url == null) {
            return "";
        }
        if (url.contains("?")) {
            url = url.substring(0, url.indexOf("?"));
        }
        if (url.contains("#")) {
            url = url.substring(0, url.indexOf("#"));
        }

        if(url.startsWith("/")){
            url = url.substring(1);
        }
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }


    public static String getForwardNormalizedUrl(String url){
        url = getNormalizedUrl(url);
        if (url.startsWith("/")) {
            url = url.substring(1);
        }
        return url;
    }

    public Set<Set<String>> getAllAuthTypesFound() {
        return allAuthTypesFound;
    }

    public void setAllAuthTypesFound(Set<Set<String>> allAuthTypesFound) {
        this.allAuthTypesFound = allAuthTypesFound;
    }

    public Set<ApiAccessType> getApiAccessTypes() {
        return apiAccessTypes;
    }

    public void setApiAccessTypes(Set<ApiAccessType> apiAccessTypes) {
        this.apiAccessTypes = apiAccessTypes;
    }

    public List<String> getActualAuthType() {
        return actualAuthType;
    }

    public void setActualAuthType(List<String> actualAuthType) {
        this.actualAuthType = actualAuthType;
    }

    public int getLastSeen() {
        return lastSeen;
    }

    public void setLastSeen(int lastSeen) {
        this.lastSeen = lastSeen;
    }

     public int getLastTested() {
        return lastTested;
    }

    public void setLastTested(int lastTested) {
        this.lastTested = lastTested;
    }

    public boolean getIsSensitive() {
        return isSensitive;
    }

    public void setIsSensitive(boolean isSensitive) {
        this.isSensitive = isSensitive;
    }

    public float getSeverityScore() {
        return severityScore;
    }

    public void setSeverityScore(float severityScore) {
        this.severityScore = severityScore;
    }
    public List<Integer> getCollectionIds() {
        return collectionIds;
    }

    public void setCollectionIds(List<Integer> collectionIds) {
        this.collectionIds = collectionIds;
    }

    public float getRiskScore() {
        return riskScore;
    }

    public void setRiskScore(float riskScore) {
        this.riskScore = riskScore;
    }

    public List<RiskScoreFactor> getRiskScoreFactors() {
        return riskScoreFactors;
    }

    public void setRiskScoreFactors(List<RiskScoreFactor> riskScoreFactors) {
        this.riskScoreFactors = riskScoreFactors;
    }

    public float getRiskScoreFactorsScore() {
        return riskScoreFactorsScore;
    }

    public void setRiskScoreFactorsScore(float riskScoreFactorsScore) {
        this.riskScoreFactorsScore = riskScoreFactorsScore;
    }

    public boolean isRiskScoreFactorsScorePresent() {
        return riskScoreFactorsScorePresent;
    }

    public void setRiskScoreFactorsScorePresent(boolean riskScoreFactorsScorePresent) {
        this.riskScoreFactorsScorePresent = riskScoreFactorsScorePresent;
    }

    public int getLastCalculatedTime() {
        return lastCalculatedTime;
    }

    public void setLastCalculatedTime(int lastCalculatedTime) {
        this.lastCalculatedTime = lastCalculatedTime;
    }

    public ApiType getApiType() {
        return apiType;
    }

    public void setApiType(ApiType apiType) {
        this.apiType = apiType;
    }

    public List<Integer> getResponseCodes() {
        return responseCodes;
    }

    public void setResponseCodes(List<Integer> responseCodes) {
        this.responseCodes = responseCodes;
    }

    public int getDiscoveredTimestamp() {
        return discoveredTimestamp;
    }

    public void setDiscoveredTimestamp(int discoveredTimestamp) {
        this.discoveredTimestamp = discoveredTimestamp;
    }

    public Map<String, Object> getSources() {
        return this.sources;
    }

    public void setSources(Map<String, Object> sources) {
        this.sources = sources;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Map<String, Map<String, Integer>> getRateLimits() {
        return rateLimits;
    }

    public void setRateLimits(Map<String, Map<String, Integer>> rateLimits) {
        this.rateLimits = rateLimits;
    }

    public float getRateLimitConfidence() {
        return rateLimitConfidence;
    }

    public void setRateLimitConfidence(float rateLimitConfidence) {
        this.rateLimitConfidence = rateLimitConfidence;
    }

    public List<String> getParentMcpToolNames() {
        return parentMcpToolNames;
    }

    public void setParentMcpToolNames(List<String> parentMcpToolNames) {
        this.parentMcpToolNames = parentMcpToolNames;
    }

    public String getDetectedBasePrompt() {
        return detectedBasePrompt;
    }

    public void setDetectedBasePrompt(String detectedBasePrompt) {
        this.detectedBasePrompt = detectedBasePrompt;
    }

    public void setThreatScore(float threatScore) {
        this.threatScore = threatScore;
    }

    public float getThreatScore() {
        return threatScore;
    }

    public List<String> getThreatActivityNames() {
        return threatActivityNames;
    }

    public void setThreatActivityNames(List<String> threatActivityNames) {
        this.threatActivityNames = threatActivityNames;
    }

    public boolean isAgentProxyGuardrailEnabled() {
        return agentProxyGuardrailEnabled;
    }

    public void setAgentProxyGuardrailEnabled(boolean agentProxyGuardrailEnabled) {
        this.agentProxyGuardrailEnabled = agentProxyGuardrailEnabled;
    }

    public boolean getIsSkillBlocked() { return isSkillBlocked; }
    public void setIsSkillBlocked(boolean isSkillBlocked) { this.isSkillBlocked = isSkillBlocked; }

    public boolean getIsConnectionString() { return isConnectionString; }
    public void setIsConnectionString(boolean isConnectionString) { this.isConnectionString = isConnectionString; }

    public GuardrailSchema getGuardrailSchema() { return guardrailSchema; }
    public void setGuardrailSchema(GuardrailSchema guardrailSchema) { this.guardrailSchema = guardrailSchema; }

    public ToolInfo getToolInfo() { return toolInfo; }
    public void setToolInfo(ToolInfo toolInfo) { this.toolInfo = toolInfo; }

    public List<CollectionTags> getTagsList() {
        return tagsList;
    }

    public void setTagsList(List<CollectionTags> tagsList) {
        this.tagsList = tagsList;
    }
}
