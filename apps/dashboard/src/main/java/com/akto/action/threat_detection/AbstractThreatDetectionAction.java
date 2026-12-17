package com.akto.action.threat_detection;

import com.akto.utils.threat_detection.AgentDetailTiming;
import com.akto.ProtoMessageUtils;
import com.akto.action.UserAction;
import com.akto.dao.context.Context;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsResponse;
import com.akto.util.http_util.CoreHTTPClient;
import com.akto.utils.ArgusCollectionScope;
import com.akto.utils.threat_detection.ThreatDetectionBackendClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.http.HttpMessage;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import okhttp3.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class AbstractThreatDetectionAction extends UserAction {

  // Skills Evaluations / Misconfigured Settings partition modes ("only" | "exclude"), sent to
  // the threat backend as headers.
  @Getter @Setter String skillEvaluationMode;
  @Getter @Setter String configEvaluationMode;

  private Map<Integer, String> tokens = new HashMap<>();
  private static final ObjectMapper objectMapper = new ObjectMapper();
  private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder().build();

  // fetchAllMaliciousReq's own cache — a raw-event fetch this heavy (up to MAX_THREAT_FETCH_LIMIT
  // events, full payload/metadata per row) is routinely called more than once for the same
  // account/window/filters within a few seconds of each other (e.g. SecurityPostureAction's
  // fetchPostureSummary and fetchRiskScoreBreakdown both fetch the identical current-window
  // allThreats when someone opens the risk score flyout right after the page loads). 2 minutes,
  // per accountId+params, same tradeoff InsightService's own 60s bundle cache already accepts for
  // "this account's data can be a couple minutes stale on a dashboard read".
  private static final long MALICIOUS_EVENTS_CACHE_TTL_MS = 120_000;
  private static final Map<String, CachedMaliciousEventResponse> maliciousEventsCache = new ConcurrentHashMap<>();

  private static final class CachedMaliciousEventResponse {
    final CompletableFuture<MaliciousEventResponse> response;
    final long loadedAtMs;
    CachedMaliciousEventResponse(CompletableFuture<MaliciousEventResponse> response, long loadedAtMs) {
      this.response = response;
      this.loadedAtMs = loadedAtMs;
    }
  }

  public AbstractThreatDetectionAction() {
    super();
  }

  public String getApiToken() {
    int accountId = Context.accountId.get();
    if (tokens.containsKey(accountId)) {
      return tokens.get(accountId);
    }
    try {
      String token = ThreatDetectionBackendClient.apiToken(accountId);
      tokens.put(accountId, token);
      return token;
    } catch (Exception e) {
      System.out.println(e);
      return "";
    }
  }

  public String getBackendUrl() {
    return ThreatDetectionBackendClient.backendUrl();
  }

  /**
   * POSTs a JSON body to one of the threat backend's dashboard endpoints and parses its proto
   * response. Null when the call fails, or when the backend does not have the endpoint (an older
   * backend answers 404), so a caller can tell "no data" apart from "no answer".
   */
  protected <T extends com.google.protobuf.Message> T postDashboardApi(String path, Map<String, Object> body, Class<T> responseClass) {
    try {
      String contextSourceValue = Context.contextSource.get() != null ? Context.contextSource.get().toString() : "";
      Request request = new Request.Builder()
          .url(String.format("%s/api/dashboard/%s", this.getBackendUrl(), path))
          .post(RequestBody.create(objectMapper.valueToTree(body).toString(), MediaType.parse("application/json; charset=utf-8")))
          .addHeader("Authorization", "Bearer " + this.getApiToken())
          .addHeader("Content-Type", "application/json")
          .addHeader("x-context-source", contextSourceValue)
          .build();
      try (Response resp = httpClient.newCall(request).execute()) {
        if (!resp.isSuccessful()) {
          return null;
        }
        String responseBody = resp.body() != null ? resp.body().string() : "";
        return ProtoMessageUtils.toProtoMessage(responseClass, responseBody).orElse(null);
      }
    } catch (Exception e) {
      return null;
    }
  }

  /**
   * Fetch malicious events from threat-backend service
   * @param startTimestamp Start timestamp for time range filter (0 or negative to skip)
   * @param endTimestamp End timestamp for time range filter (0 or negative to skip)
   * @param limit Maximum number of events to fetch
   * @param additionalFilters Optional additional filters to add to the request (can be null or empty)
   * @return List of DashboardMaliciousEvent objects
   */
  public List<DashboardMaliciousEvent> fetchAllMaliciousEvents(
      int startTimestamp,
      int endTimestamp,
      int limit,
      Map<String, Object> additionalFilters) {
      MaliciousEventResponse dbObject = fetchAllMaliciousReq(startTimestamp, endTimestamp, limit, additionalFilters, null);
      return dbObject.getEvents();
  }

  public long getTotalEvents(int startTimestamp,int endTimestamp, Map<String, Object> additionalFilters){
    MaliciousEventResponse dbObject = fetchAllMaliciousReq(startTimestamp, endTimestamp, 1, additionalFilters, null);
    return dbObject.getTotalEvent();
  }

  /**
   * Same as the 4-arg overload, plus the "x-skill-eval-mode" header the backend reads to
   * partition Skills Evaluations traffic (see MaliciousEventService's listMaliciousRequests):
   * this is a request header, NOT a filter-body field, so it can't be passed via
   * additionalFilters. "only" narrows to just /skills/&lt;name&gt; events; "exclude" (or null)
   * behaves like the header was never sent.
   */

  @Getter 
  @Setter 
  @AllArgsConstructor 
  @NoArgsConstructor 
  private class MaliciousEventResponse {
    private List<DashboardMaliciousEvent> events;
    private long totalEvent;
  }

  public List<DashboardMaliciousEvent> fetchAllMaliciousEvents(
    int startTimestamp,
    int endTimestamp,
    int limit,
    Map<String, Object> additionalFilters,
    String skillEvalMode
  ){
    MaliciousEventResponse res = fetchAllMaliciousReq(startTimestamp, endTimestamp, limit, additionalFilters, skillEvalMode);
    return res.getEvents();
  }

  /**
   * Same as the 5-arg overload, plus minimalFields — true drops payload/metadata/
   * owaspCategories/remediation/evidenceLine/humanResponse from each event (see
   * ThreatDetectionBackendClient#listMaliciousRequests's minimalFields doc). For a caller like
   * SecurityPostureAction that only reads filterId/category/host off these events, not one that
   * displays them (e.g. a violations table), which should keep using the 4/5-arg overloads.
   */
  public List<DashboardMaliciousEvent> fetchAllMaliciousEvents(
    int startTimestamp,
    int endTimestamp,
    int limit,
    Map<String, Object> additionalFilters,
    String skillEvalMode,
    boolean minimalFields
  ){
    MaliciousEventResponse res = fetchAllMaliciousReq(startTimestamp, endTimestamp, limit, additionalFilters, skillEvalMode, minimalFields);
    return res.getEvents();
  }

  public MaliciousEventResponse fetchAllMaliciousReq(
      int startTimestamp,
      int endTimestamp,
      int limit,
      Map<String, Object> additionalFilters,
      String skillEvalMode) {
    return fetchAllMaliciousReq(startTimestamp, endTimestamp, limit, additionalFilters, skillEvalMode, false);
  }

  public MaliciousEventResponse fetchAllMaliciousReq(
      int startTimestamp,
      int endTimestamp,
      int limit,
      Map<String, Object> additionalFilters,
      String skillEvalMode,
      boolean minimalFields) {
    // Users limited to specific collections only see activity of their own agents. Applied before the
    // cache key, so the key carries the user's hosts and one user's results are never served to another.
    if (isLimitedToOwnAgents()) {
      Map<String, Object> scopedFilters = additionalFilters == null ? new HashMap<>() : new HashMap<>(additionalFilters);
      if (!ArgusCollectionScope.scopeActivityFilters(getSUser(), scopedFilters)) {
        return new MaliciousEventResponse(new ArrayList<>(), 0);
      }
      additionalFilters = scopedFilters;
    }
    String cacheKey = maliciousEventsCacheKey(startTimestamp, endTimestamp, limit, additionalFilters, skillEvalMode, minimalFields);
    long now = System.currentTimeMillis();
    CachedMaliciousEventResponse mine = new CachedMaliciousEventResponse(new CompletableFuture<>(), now);
    CachedMaliciousEventResponse entry = maliciousEventsCache.compute(cacheKey,
        (k, existing) -> existing != null && now - existing.loadedAtMs < MALICIOUS_EVENTS_CACHE_TTL_MS ? existing : mine);
    AgentDetailTiming.mark("scopeAndCache");
    AgentDetailTiming.field("responseCacheHit", entry != mine);
    if (entry != mine) {
      MaliciousEventResponse shared = entry.response.join();
      AgentDetailTiming.mark("sharedWait");
      return shared != null ? shared : new MaliciousEventResponse(new ArrayList<>(), 0);
    }
    maliciousEventsCache.entrySet().removeIf(e -> now - e.getValue().loadedAtMs >= MALICIOUS_EVENTS_CACHE_TTL_MS);
    MaliciousEventResponse fresh = null;
    try {
      fresh = fetchAllMaliciousReqUncached(startTimestamp, endTimestamp, limit, additionalFilters, skillEvalMode, minimalFields);
    } finally {
      if (fresh == null) {
        maliciousEventsCache.remove(cacheKey, mine);
      }
      mine.response.complete(fresh);
    }
    return fresh != null ? fresh : new MaliciousEventResponse(new ArrayList<>(), 0);
  }

  /** Users limited to specific collections (Argus) - see ArgusCollectionScope. */
  protected boolean isLimitedToOwnAgents() {
    return ArgusCollectionScope.isLimited(getSUser());
  }

  protected static final int OWN_EVENTS_LIMIT = 100_000;

  // when an older threat backend last rejected the host scope field (400); limited users then use their own events
  // for a while and the field is tried again after HOST_SCOPE_RETRY_SECONDS, so an upgraded backend is picked up
  private static volatile int hostScopeRejectedAt = 0;
  private static final int HOST_SCOPE_RETRY_SECONDS = 10 * 60;

  private static boolean backendAcceptsHostScope() {
    return hostScopeRejectedAt == 0 || Context.now() - hostScopeRejectedAt > HOST_SCOPE_RETRY_SECONDS;
  }

  /*
   * Host scope for a user limited to specific collections, so the threat backend counts only their agents.
   * Null when the user isn't limited, sees nothing, or the backend doesn't accept the field yet.
   */
  protected Map<String, Object> backendHostScope() {
    if (!backendAcceptsHostScope() || !isLimitedToOwnAgents()) {
      return null;
    }
    Map<String, Object> scope = new HashMap<>();
    return ArgusCollectionScope.scopeActivityFilters(getSUser(), scope) ? scope : null;
  }

  /** True when an older threat backend rejected the host scope; remembered for a while, so the caller (and later requests) use own events. */
  protected static boolean hostScopeRejected(Map<String, Object> hostScope, int statusCode) {
    if (hostScope != null && statusCode == 400) {
      hostScopeRejectedAt = Context.now();
      return true;
    }
    return false;
  }

  /**
   * All-time events of the user's own agents (host-scoped, minimal fields, cached), or null if the
   * user is not limited to specific collections. Used to check that an event opened or changed by id
   * belongs to the user.
   */
  protected List<DashboardMaliciousEvent> fetchOwnEventsIfLimited() {
    if (!isLimitedToOwnAgents()) {
      return null;
    }
    return fetchAllMaliciousEvents(0, 0, OWN_EVENTS_LIMIT, null, null, true);
  }

  /** accountId (the cache is static/shared across every action instance) + every param that
   *  changes the query, so two different windows/filters never collide. additionalFilters'
   *  Map#toString() is good enough here — every current caller passes either null or a small,
   *  literal-keyed map, not something where key-order instability would matter. minimalFields is
   *  part of the key too — a minimal-fields response must never be served to a caller that asked
   *  for full rows (or vice versa: caching a full response wouldn't be wrong, just wasteful). */
  private static String maliciousEventsCacheKey(int startTimestamp, int endTimestamp, int limit,
                                                 Map<String, Object> additionalFilters, String skillEvalMode,
                                                 boolean minimalFields) {
    return Context.accountId.get() + "|" + Context.contextSource.get() + "|" + startTimestamp + "|" + endTimestamp + "|" + limit
        + "|" + additionalFilters + "|" + skillEvalMode + "|" + minimalFields;
  }

  private MaliciousEventResponse fetchAllMaliciousReqUncached(
      int startTimestamp,
      int endTimestamp,
      int limit,
      Map<String, Object> additionalFilters,
      String skillEvalMode,
      boolean minimalFields) {
    final List<DashboardMaliciousEvent> result = new ArrayList<>();
    long total = 0;
    try {
      String contextSourceValue = Context.contextSource.get() != null ? Context.contextSource.get().toString() : "";
      ListMaliciousRequestsResponse m = ThreatDetectionBackendClient.listMaliciousRequests(
          Context.accountId.get(), startTimestamp, endTimestamp, limit, additionalFilters,
          contextSourceValue, skillEvalMode, minimalFields);

      AgentDetailTiming.field("responseValid", m != null);
      if (m != null) {
        total = m.getTotal();
        result.addAll(m.getMaliciousEventsList().stream()
            .map(smr -> {
              DashboardMaliciousEvent event = new DashboardMaliciousEvent(
                smr.getId(),
                smr.getActor(),
                smr.getFilterId(),
                smr.getEndpoint(),
                com.akto.dto.type.URLMethods.Method.fromString(smr.getMethod()),
                smr.getApiCollectionId(),
                smr.getIp(),
                smr.getCountry(),
                smr.getDestCountry(),
                smr.getDetectedAt(),
                smr.getType(),
                smr.getRefId(),
                smr.getCategory(),
                smr.getSubCategory(),
                smr.getEventTypeVal(),
                smr.getPayload(),
                smr.getMetadata(),
                smr.getSuccessfulExploit(),
                smr.getStatus(),
                smr.getLabel(),
                smr.getHost(),
                smr.getJiraTicketUrl(),
                smr.getSeverity(),
                smr.getSessionId() != null && !smr.getSessionId().isEmpty() ? smr.getSessionId() : ""
              );
              event.setRemediation(smr.getRemediation());
              event.setHumanResponse(smr.getHumanResponse());
              event.setCaseOwner(smr.getCaseOwner());
              event.setBehaviour(smr.getBehaviour());
              event.setFirstTriagedAt(smr.getFirstTriagedAt());
              return event;
            })
            .collect(Collectors.toList())
        );
      }
      AgentDetailTiming.mark("mapEvents");
    } catch (Exception e) {
      AgentDetailTiming.field("eventError", e.getClass().getSimpleName());
      AgentDetailTiming.mark("eventFailure");
      // null tells the caller the fetch failed, so the failure is not cached as "no events"
      return null;
    }
    return new MaliciousEventResponse(result, total);
  }
  /**
   * Per-month violation totals, bucketed server-side by the threat-detection-backend (a single
   * cheap $bucket aggregation, not a raw-event fetch) — lets a caller build a trend sparkline
   * without pulling every malicious-event doc to compute it locally.
   * @param monthBoundaries ascending epoch-second month-start boundaries (see AgenticObserveAction's
   *     buildWindowSlots) — index i of the returned list is the count for boundary i.
   * @param hostFilter optional — when non-empty, scopes the trend to just these hosts (e.g. one
   *     asset's hostNames) instead of the whole account.
   * @return one count per monthBoundaries entry, or an empty list on any error/empty input.
   */
  protected void addEvaluationModeHeaders(HttpMessage request) {
    if (this.skillEvaluationMode != null && !this.skillEvaluationMode.isEmpty()) {
      request.addHeader("x-skill-eval-mode", this.skillEvaluationMode);
    }
    if (this.configEvaluationMode != null && !this.configEvaluationMode.isEmpty()) {
      request.addHeader("x-config-eval-mode", this.configEvaluationMode);
    }
  }

  protected List<Integer> fetchViolationsMonthlyTotals(
      int startTimestamp, int endTimestamp, List<Integer> monthBoundaries, List<String> hostFilter) {
    if (monthBoundaries == null || monthBoundaries.isEmpty()) return new ArrayList<>();
    try {
      String url = String.format("%s/api/dashboard/get_host_severity_counts", this.getBackendUrl());
      MediaType JSON = MediaType.parse("application/json; charset=utf-8");

      Map<String, Object> body = new HashMap<String, Object>() {
        {
          put("start_ts", startTimestamp);
          put("end_ts", endTimestamp);
          put("month_boundaries", monthBoundaries);
          if (hostFilter != null && !hostFilter.isEmpty()) put("host_filter", hostFilter);
        }
      };
      String msg = objectMapper.valueToTree(body).toString();
      String contextSourceValue = Context.contextSource.get() != null ? Context.contextSource.get().toString() : "";

      RequestBody requestBody = RequestBody.create(msg, JSON);
      Request request = new Request.Builder()
          .url(url)
          .post(requestBody)
          .addHeader("Authorization", "Bearer " + this.getApiToken())
          .addHeader("Content-Type", "application/json")
          .addHeader("x-context-source", contextSourceValue)
          .build();

      try (Response resp = httpClient.newCall(request).execute()) {
        String responseBody = resp.body() != null ? resp.body().string() : "";
        return ProtoMessageUtils.<com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchHostSeverityCountsResponse>toProtoMessage(
            com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchHostSeverityCountsResponse.class,
            responseBody
        ).map(m -> new ArrayList<>(m.getMonthlyTotalsList())).orElse(new ArrayList<>());
      }
    } catch (Exception e) {
      return new ArrayList<>();
    }
  }

  /**
   * Per-host critical/high/medium/low violation counts for the window (not bucketed by
   * month — see fetchViolationsMonthlyTotals for the trend version). Shared by
   * ThreatApiAction.fetchHostSeverityCounts (Struts-bound, sets an instance field) and
   * any plain caller that just wants the list back directly.
   */
  protected List<com.akto.action.threat_detection.HostSeverityCount> fetchHostSeverityCounts(int startTimestamp, int endTimestamp) {
    try {
      return fetchHostSeverityCountsOrThrow(startTimestamp, endTimestamp);
    } catch (Exception e) {
      return new ArrayList<>();
    }
  }

  /**
   * Same call as fetchHostSeverityCounts, but a failure (network error, non-2xx, unparseable body)
   * throws instead of coming back as an empty list, so a caller can tell "the threat backend
   * failed" apart from "no violations" (InsightDataLoader turns the throw into threatBackendAvailable=false).
   */
  protected List<com.akto.action.threat_detection.HostSeverityCount> fetchHostSeverityCountsOrThrow(int startTimestamp, int endTimestamp) throws IOException {
    String url = String.format("%s/api/dashboard/get_host_severity_counts", this.getBackendUrl());
    MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTimestamp);
        put("end_ts", endTimestamp);
      }
    };
    String msg = objectMapper.valueToTree(body).toString();
    String contextSourceValue = Context.contextSource.get() != null ? Context.contextSource.get().toString() : "";

    RequestBody requestBody = RequestBody.create(msg, JSON);
    Request request = new Request.Builder()
        .url(url)
        .post(requestBody)
        .addHeader("Authorization", "Bearer " + this.getApiToken())
        .addHeader("Content-Type", "application/json")
        .addHeader("x-context-source", contextSourceValue)
        .build();

    try (Response resp = httpClient.newCall(request).execute()) {
      if (!resp.isSuccessful()) {
        throw new IOException("get_host_severity_counts returned HTTP " + resp.code());
      }
      String responseBody = resp.body() != null ? resp.body().string() : "";
      return ProtoMessageUtils.<com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchHostSeverityCountsResponse>toProtoMessage(
          com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchHostSeverityCountsResponse.class,
          responseBody
      ).orElseThrow(() -> new IOException("get_host_severity_counts returned an unparseable body"))
          .getHostCountsList().stream()
          .map(smr -> new com.akto.action.threat_detection.HostSeverityCount(
              smr.getHost(), smr.getCritical(), smr.getHigh(), smr.getMedium(), smr.getLow()))
          .collect(Collectors.toList());
    }
  }

  /**
   * (category, subCategory) -> count for the window — a single cheap, backend-cached
   * aggregation (get_subcategory_wise_count). category/subCategory are returned raw
   * here; ThreatApiAction.fetchThreatCategoryCount layers its own display-name mapping
   * on top for the UI. latestAttack/statusFilter are optional server-side narrowing
   * filters (same shape as ThreatApiAction's own fields) — pass null for the
   * unfiltered account-wide count.
   */
  protected List<com.akto.action.threat_detection.ThreatCategoryCount> fetchSubcategoryWiseCounts(
      int startTimestamp, int endTimestamp, List<String> latestAttack, String statusFilter) {
    return fetchSubcategoryWiseCounts(startTimestamp, endTimestamp, latestAttack, statusFilter, null);
  }

  /**
   * Events by type (Tool, Skill, Resource, Prompt, Config) for the window: get_type_wise_count, derived from each event's endpoint
   * like the Violations table's Type column. category carries the type, subCategory is empty. Null when the backend rejected the
   * host scope. Unlike fetchSubcategoryWiseCounts, a failure (network error, non-2xx such as a backend without this route, or an
   * unparseable body) throws, so the caller can show "unavailable" instead of an empty chart.
   */
  protected List<com.akto.action.threat_detection.ThreatCategoryCount> fetchTypeWiseCountsOrThrow(
      int startTimestamp, int endTimestamp, List<String> latestAttack, String statusFilter, Map<String, Object> hostScope) throws IOException {
    String url = String.format("%s/api/dashboard/get_type_wise_count", this.getBackendUrl());
    MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTimestamp);
        put("end_ts", endTimestamp);
        put("latestAttack", latestAttack);
        if (statusFilter != null && !statusFilter.isEmpty()) put("status", statusFilter);
        if (hostScope != null) put("hostScope", hostScope);
      }
    };
    String msg = objectMapper.valueToTree(body).toString();
    String contextSourceValue = Context.contextSource.get() != null ? Context.contextSource.get().toString() : "";

    Request.Builder request = new Request.Builder()
        .url(url)
        .post(RequestBody.create(msg, JSON))
        .addHeader("Authorization", "Bearer " + this.getApiToken())
        .addHeader("Content-Type", "application/json")
        .addHeader("x-context-source", contextSourceValue);
    // Skills Evaluations / Misconfigured Settings partitions (Atlas), as on the other counts (see addEvaluationModeHeaders).
    if (this.skillEvaluationMode != null && !this.skillEvaluationMode.isEmpty()) {
      request.addHeader("x-skill-eval-mode", this.skillEvaluationMode);
    }
    if (this.configEvaluationMode != null && !this.configEvaluationMode.isEmpty()) {
      request.addHeader("x-config-eval-mode", this.configEvaluationMode);
    }

    try (Response resp = httpClient.newCall(request.build()).execute()) {
      if (hostScopeRejected(hostScope, resp.code())) {
        return null;
      }
      if (!resp.isSuccessful()) {
        throw new IOException("get_type_wise_count returned HTTP " + resp.code());
      }
      String responseBody = resp.body() != null ? resp.body().string() : "";
      return ProtoMessageUtils.<com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountResponse>toProtoMessage(
          com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountResponse.class,
          responseBody
      ).orElseThrow(() -> new IOException("get_type_wise_count returned an unparseable body"))
          .getCategoryWiseCountsList().stream()
          .map(c -> new com.akto.action.threat_detection.ThreatCategoryCount(c.getCategory(), c.getSubCategory(), c.getCount()))
          .collect(Collectors.toList());
    }
  }

  // hostScope: see backendHostScope(); null counts the whole account. Null result when the backend rejected the host scope.
  protected List<com.akto.action.threat_detection.ThreatCategoryCount> fetchSubcategoryWiseCounts(
      int startTimestamp, int endTimestamp, List<String> latestAttack, String statusFilter, Map<String, Object> hostScope) {
    try {
      String url = String.format("%s/api/dashboard/get_subcategory_wise_count", this.getBackendUrl());
      MediaType JSON = MediaType.parse("application/json; charset=utf-8");

      Map<String, Object> body = new HashMap<String, Object>() {
        {
          put("start_ts", startTimestamp);
          put("end_ts", endTimestamp);
          put("latestAttack", latestAttack);
          if (statusFilter != null && !statusFilter.isEmpty()) put("status", statusFilter);
          if (hostScope != null) put("hostScope", hostScope);
        }
      };
      String msg = objectMapper.valueToTree(body).toString();
      String contextSourceValue = Context.contextSource.get() != null ? Context.contextSource.get().toString() : "";

      RequestBody requestBody = RequestBody.create(msg, JSON);
      Request request = new Request.Builder()
          .url(url)
          .post(requestBody)
          .addHeader("Authorization", "Bearer " + this.getApiToken())
          .addHeader("Content-Type", "application/json")
          .addHeader("x-context-source", contextSourceValue)
          .build();

      try (Response resp = httpClient.newCall(request).execute()) {
        if (hostScopeRejected(hostScope, resp.code())) {
          return null;
        }
        String responseBody = resp.body() != null ? resp.body().string() : "";
        return ProtoMessageUtils.<com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountResponse>toProtoMessage(
            com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountResponse.class,
            responseBody
        ).map(m -> m.getCategoryWiseCountsList().stream()
            .map(smr -> new com.akto.action.threat_detection.ThreatCategoryCount(smr.getCategory(), smr.getSubCategory(), smr.getCount()))
            .collect(Collectors.toList()))
         .orElse(new ArrayList<>());
      }
    } catch (Exception e) {
      return new ArrayList<>();
    }
  }

  /**
   * Per-skill-name critical/high/medium/low evaluation counts for the window — the skill-name
   * equivalent of fetchHostSeverityCounts above, since skill invocations aren't attributable by
   * host/collection (a skill's declaring collection is shared with whatever agent/device invoked
   * it). Same free-aggregation shape as fetchSubcategoryWiseCounts, and the same swallow-to-empty
   * convention as every other method in this class.
   */
  public List<SkillSeverityCount> fetchSkillSeverityCounts(int startTimestamp, int endTimestamp) {
    try {
      String url = String.format("%s/api/dashboard/get_skill_severity_counts", this.getBackendUrl());
      MediaType JSON = MediaType.parse("application/json; charset=utf-8");

      Map<String, Object> body = new HashMap<>();
      body.put("start_ts", startTimestamp);
      body.put("end_ts", endTimestamp);

      String msg = objectMapper.valueToTree(body).toString();
      String contextSourceValue = Context.contextSource.get() != null ? Context.contextSource.get().toString() : "";

      RequestBody requestBody = RequestBody.create(msg, JSON);
      Request request = new Request.Builder()
          .url(url)
          .post(requestBody)
          .addHeader("Authorization", "Bearer " + this.getApiToken())
          .addHeader("Content-Type", "application/json")
          .addHeader("x-context-source", contextSourceValue)
          .build();

      try (Response resp = httpClient.newCall(request).execute()) {
        String responseBody = resp.body() != null ? resp.body().string() : "";
        return ProtoMessageUtils.<com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchSkillSeverityCountsResponse>toProtoMessage(
            com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchSkillSeverityCountsResponse.class,
            responseBody
        ).map(m -> m.getSkillCountsList().stream()
            .map(row -> new SkillSeverityCount(row.getSkillName(), row.getCritical(), row.getHigh(), row.getMedium(), row.getLow()))
            .collect(Collectors.toList()))
         .orElse(new ArrayList<>());
      }
    } catch (Exception e) {
      return new ArrayList<>();
    }
  }
}
