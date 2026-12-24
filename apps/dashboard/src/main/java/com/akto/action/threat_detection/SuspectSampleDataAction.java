package com.akto.action.threat_detection;

import static com.akto.service.TimedService.requestStep;

import com.akto.ProtoMessageUtils;
import com.akto.dao.RBACDao;
import com.akto.dao.UsersDao;
import com.akto.dao.context.Context;
import com.akto.dto.RBAC.Role;
import com.akto.dao.monitoring.FilterYamlTemplateDao;
import com.akto.dto.traffic.SuspectSampleData;
import com.akto.dto.type.URLMethods;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchAlertFiltersRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchAlertFiltersResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DeleteMaliciousEventsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DeleteMaliciousEventsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsRequest.Filter;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.TimeRangeFilter;
import com.akto.usage.UsageMetricCalculator;
import com.akto.util.DashboardMode;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;

import com.akto.action.AgenticObserveAction;
import com.akto.action.threat_detection.utils.ThreatDetectionHelper;
import com.akto.action.threat_detection.utils.ThreatsUtils;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.http_util.CoreHTTPClient;
import com.akto.utils.ArgusCollectionScope;
import com.akto.utils.TtlCache;
import com.mongodb.BasicDBObject;
import org.apache.commons.lang3.StringUtils;
import lombok.Getter;
import lombok.Setter;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import java.util.concurrent.TimeUnit;

public class SuspectSampleDataAction extends AbstractThreatDetectionAction {

  private static final String NO_MATCH_HOST = "__no_match__";
  // Hosts with events in a window, shared by every tool looked up in it and by a page's list, count and export calls.
  private static final long EVENT_HOSTS_TTL_MS = 60_000;
  private static final int EVENT_HOSTS_MAX_ENTRIES = 50;
  private static final int ATLAS_TOOL_KEY_MAX_LENGTH = 256;
  private static final TtlCache<String, List<String>> EVENT_HOSTS = new TtlCache<>(EVENT_HOSTS_TTL_MS, EVENT_HOSTS_MAX_ENTRIES);

  List<SuspectSampleData> sampleData;
  List<DashboardMaliciousEvent> maliciousEvents;
  int skip;
  int limit;
  static final int LIMIT = 50;
  List<String> ips;
  List<String> urls;
  List<Integer> apiCollectionIds;
  List<String> method;
  long total;
  Map<String, Integer> sort;
  List<String> severity;
  List<String> subCategory;
  int startTimestamp, endTimestamp;
  List<String> types;
  List<String> latestAttack;
  Boolean successfulExploit;
  @Getter @Setter String label;
  @Getter @Setter String eventId;
  @Getter @Setter String status;
  @Getter @Setter boolean updateSuccess;
  @Getter @Setter String updateMessage;
  @Getter @Setter String statusFilter;
  @Getter @Setter List<String> eventIds;
  @Getter @Setter int updatedCount;
  @Getter @Setter List<String> actors;
  @Getter @Setter String newStatus;
  @Getter @Setter boolean deleteSuccess;
  @Getter @Setter String deleteMessage;
  @Getter @Setter int deletedCount;
  @Getter @Setter List<String> hosts;
  // An Atlas discovered tool ("<rowType>|<groupKey>"); narrows the events to the hosts that tool runs on.
  @Getter @Setter String atlasToolKey;
  @Getter @Setter String latestApiOrigRegex;
  @Getter @Setter Boolean sortBySeverity;
  @Getter @Setter int backfilledGroupKeys;
  @Getter @Setter Boolean ungroupActivities; // one event per row, as before grouping
  @Getter @Setter String humanResponse;
  // ---- Agentic Assets flyout Violations tab server-side pagination/search ----
  @Getter @Setter String refId;
  @Getter @Setter String traceId;
  @Getter @Setter String searchText;
  @Getter @Setter List<String> searchUserHosts;
  @Getter @Setter List<String> looseHostKeys; // "<firstSegment> <lastSegment>" — see ViolationsTab.jsx's looseHostSet
  @Getter @Setter List<String> claudeDeviceIds;
  @Getter @Setter Boolean matchClaudeConfig;
  @Getter @Setter String riskScoreFilterType;
  @Getter @Setter Double riskScoreFilterValue;
  @Getter @Setter List<String> agenticTypes;
  @Getter @Setter List<String> behaviours;
  // Guardrail case management. Update: the new owner / notes ("" clears, null leaves as is).
  @Getter @Setter String caseOwner;
  @Getter @Setter String caseNotes;
  // Filter: owner logins ("__unassigned__" = no owner) and whether the event has notes.
  @Getter @Setter List<String> caseOwners;
  @Getter @Setter Boolean hasCaseNotes;

  // TODO: remove this, use API Executor.
  private final CloseableHttpClient httpClient;

  private final ObjectMapper objectMapper = new ObjectMapper();
  private static final LoggerMaker loggerMaker = new LoggerMaker(SuspectSampleDataAction.class, LogDb.DASHBOARD);
  private static final String AGENT_TRAFFIC_FEATURE_LABEL = "AGENT_TRAFFIC_LOGS";
  private static final String AGENT_TRAFFIC_ANALYZER_URL_ENV = "AGENT_TRAFFIC_ANALYZER_URL";
  private static final ExecutorService executorService = Executors.newFixedThreadPool(1);
  private static final OkHttpClient agentTrafficAnalyzerClient = CoreHTTPClient.client.newBuilder()
    .connectTimeout(30000, TimeUnit.MILLISECONDS)
    .readTimeout(30000, TimeUnit.MILLISECONDS)
    .writeTimeout(30000, TimeUnit.MILLISECONDS)
    .build();

  public SuspectSampleDataAction() {
    super();
    this.httpClient = HttpClients.createDefault();
  }

  public String fetchSampleData() {
    HttpPost post = new HttpPost(
        String.format("%s/api/dashboard/list_malicious_requests", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");
    addEvaluationModeHeaders(post);
    if (refId != null && !refId.isEmpty()) post.addHeader("x-event-ref-id", refId);
    if (traceId != null && !traceId.isEmpty()) post.addHeader("x-event-trace-id", traceId);
    if (this.humanResponse != null && !this.humanResponse.isEmpty()) {
      post.addHeader("x-human-response", this.humanResponse);
    }

    Map<String, Object> filter = new HashMap<>();
    if (this.ips != null && !this.ips.isEmpty()) {
      filter.put("ips", this.ips);
    }

    if (this.severity != null && !this.severity.isEmpty()) {
      filter.put("severity", this.severity);
    }

    if (this.subCategory != null && !this.subCategory.isEmpty()) {
      filter.put("subCategory", this.subCategory);
    }

    if (this.urls != null && !this.urls.isEmpty()) {
      filter.put("urls", this.urls);
    }

    if (this.apiCollectionIds != null && !this.apiCollectionIds.isEmpty()) {
      filter.put("apiCollectionId", this.apiCollectionIds);
    }

    if (this.method != null && !this.method.isEmpty()) {
      filter.put("method", this.method);
    }

    if(this.types != null && !this.types.isEmpty()){
      filter.put("types", this.types);
    }

    if (this.successfulExploit != null) {
      filter.put("successfulExploit", this.successfulExploit);
    }

    if (this.label != null && !this.label.isEmpty()) {
      filter.put("label", this.label);
    }

    List<String> scopedHosts;
    try {
      scopedHosts = hostsScopedToAtlasTool();
    } catch (Exception e) {
      // A failed lookup is an error, not "no events".
      loggerMaker.errorAndAddToDb("Atlas tool host lookup failed: " + e.getMessage());
      addActionError("Failed to scope the guardrail activity to the tool");
      return ERROR.toUpperCase();
    }
    if (scopedHosts != null && !scopedHosts.isEmpty()) {
      filter.put("hosts", scopedHosts);
    }

    if (this.latestApiOrigRegex != null && !this.latestApiOrigRegex.isEmpty()) {
      filter.put("latestApiOrigRegex", this.latestApiOrigRegex);
    }

    if (this.searchText != null && !this.searchText.isEmpty()) {
      filter.put("searchText", this.searchText);
      if (searchUserHosts != null && !searchUserHosts.isEmpty()) {
        filter.put("searchUserHosts", searchUserHosts);
      }
    }

    if (this.looseHostKeys != null && !this.looseHostKeys.isEmpty()) {
      filter.put("looseHostKeys", this.looseHostKeys);
    }

    if (this.claudeDeviceIds != null && !this.claudeDeviceIds.isEmpty()) {
      filter.put("claudeDeviceIds", this.claudeDeviceIds);
    }

    if (this.matchClaudeConfig != null) {
      filter.put("matchClaudeConfig", this.matchClaudeConfig);
    }

    // Atlas detail rows must use the same exact collection hosts as the severity counts.
    // Loose device matches are ORed with hosts and could include another collection.
    Set<String> allowedHosts = Context.contextSource.get() == CONTEXT_SOURCE.ENDPOINT
        ? ArgusCollectionScope.getRestrictedHosts(getSUser(), true) : null;
    if (allowedHosts != null) {
      scopedHosts = ArgusCollectionScope.scopeValues(scopedHosts, allowedHosts);
      filter.put("hosts", scopedHosts);
      filter.remove("looseHostKeys");
      filter.remove("claudeDeviceIds");
      filter.remove("matchClaudeConfig");
    }
    if (allowedHosts != null ? scopedHosts.isEmpty() : !ArgusCollectionScope.scopeActivityFilters(getSUser(), filter)) {
      this.maliciousEvents = new ArrayList<>();
      this.total = 0;
      return SUCCESS.toUpperCase();
    }

    filter.put("latestAttack", latestAttack);

    if (this.statusFilter != null) {
      filter.put("statusFilter", this.statusFilter);
    }

    if (this.sortBySeverity != null) {
      filter.put("sortBySeverity", this.sortBySeverity);
    }

    if (Boolean.TRUE.equals(this.ungroupActivities)) {
      filter.put("ungroupActivities", true);
    }

    if (this.riskScoreFilterType != null && !this.riskScoreFilterType.isEmpty()) {
      filter.put("riskScoreFilterType", this.riskScoreFilterType);
    }
    if (this.riskScoreFilterValue != null) {
      filter.put("riskScoreFilterValue", this.riskScoreFilterValue);
    }

    if (this.agenticTypes != null && !this.agenticTypes.isEmpty()) {
      filter.put("agenticTypes", this.agenticTypes);
    }

    if (this.behaviours != null && !this.behaviours.isEmpty()) {
      filter.put("behaviours", this.behaviours);
    }

    if (this.caseOwners != null && !this.caseOwners.isEmpty()) {
      filter.put("caseOwners", this.caseOwners);
    }

    if (this.hasCaseNotes != null) {
      filter.put("hasCaseNotes", this.hasCaseNotes);
    }

    Map<String, Integer> time_range = new HashMap<>();
    if (this.startTimestamp > 0) {
      time_range.put("start", this.startTimestamp);
    }

    if (this.endTimestamp > 0) {
      time_range.put("end", this.endTimestamp);
    }

    filter.put("detected_at_time_range", time_range);

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("skip", skip);
        put("limit", limit > 0 ? limit : LIMIT);
        put("sort", sort);
        put("filter", filter);
      }
    };
    String msg = objectMapper.valueToTree(body).toString();

    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = requestStep("threatHeaders", () -> this.httpClient.execute(post))) {
      String responseBody = requestStep("threatBody", () -> ThreatsUtils.readResponseBody(resp.getEntity()));

      requestStep("threatParse", () -> ProtoMessageUtils.<ListMaliciousRequestsResponse>toProtoMessage(
          ListMaliciousRequestsResponse.class, responseBody))
          .ifPresent(
              m -> {
                this.maliciousEvents = requestStep("threatMap", () -> m.getMaliciousEventsList().stream()
                    .map(
                        smr -> {
                            DashboardMaliciousEvent event = new DashboardMaliciousEvent(
                                smr.getId(),
                                smr.getActor(),
                                smr.getFilterId(),
                                smr.getEndpoint(),
                                URLMethods.Method.fromString(smr.getMethod()),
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
                                smr.getSessionId() != null && !smr.getSessionId().isEmpty() ? smr.getSessionId() : "");
                            event.setRemediation(smr.getRemediation());
                            event.setEvidenceLine(smr.getEvidenceLine());
                            event.setTraceId(smr.getTraceId());
                            event.setHumanResponse(smr.getHumanResponse());
                            event.setCaseOwner(smr.getCaseOwner());
                            event.setCaseNotes(smr.getCaseNotes());
                            event.setCaseTimeline(smr.getCaseTimelineList().stream()
                                .map(c -> new DashboardMaliciousEvent.CaseActivity(c.getTimestamp(), c.getUpdatedBy(), c.getActivityType(), c.getStatus(), c.getOwner(), c.getNotes()))
                                .collect(Collectors.toList()));
                            event.setGroupCount(smr.getGroupCount());
                            event.setGroupFirstDetectedAt(smr.getGroupFirstDetectedAt());
                            event.setGroupEventIds(smr.getGroupEventIdsList());
                            event.setGroupFilterIds(smr.getGroupFilterIdsList());
                            if (!smr.getOwaspCategoriesList().isEmpty()) {
                                event.setOwaspCategories(smr.getOwaspCategoriesList().stream()
                                    .map(o -> new DashboardMaliciousEvent.OwaspCategory(
                                        o.getId(), o.getName(), o.getSeverity(), o.getConfidence()))
                                    .collect(Collectors.toList()));
                            }
                            return event;
                        })
                    .collect(Collectors.toList()));
                this.total = m.getTotal();
              });
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  // Gives activities stored before grouping existed their group key, so repeated Bedrock prompts
  // group like new ones. Only events without a key are touched, so running it again is safe.
  public String backfillActivityGroupKeys() {
    if (RBACDao.getCurrentRoleForUser(getSUser().getId(), Context.accountId.get()) != Role.ADMIN) {
      addActionError("Only admins can group existing activities");
      return ERROR.toUpperCase();
    }
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/backfill_activity_group_keys", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.setEntity(new StringEntity("{}", ContentType.APPLICATION_JSON));
    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());
      if (resp.getStatusLine().getStatusCode() != 200) {
        addActionError("Failed to group existing activities");
        return ERROR.toUpperCase();
      }
      this.backfilledGroupKeys = objectMapper.readTree(responseBody).path("updated").asInt(0);
    } catch (Exception e) {
      addActionError("Failed to group existing activities");
      return ERROR.toUpperCase();
    }
    return SUCCESS.toUpperCase();
  }

  /*
   * For users limited to specific collections, narrows eventId/eventIds to their own events.
   * Filter-based (select all) changes cannot be narrowed by host, so they are refused.
   * Returns false if nothing the user owns is left to change.
   */
  private boolean keepOnlyOwnEventIds() {
    List<DashboardMaliciousEvent> ownEvents = fetchOwnEventsIfLimited();
    if (ownEvents == null) {
      return true;
    }
    Set<String> ownIds = ownEvents.stream().map(DashboardMaliciousEvent::getId).collect(Collectors.toSet());
    if (this.eventId != null && !this.eventId.isEmpty()) {
      return ownIds.contains(this.eventId);
    }
    if (this.eventIds != null && !this.eventIds.isEmpty()) {
      this.eventIds = this.eventIds.stream().filter(ownIds::contains).collect(Collectors.toList());
      return !this.eventIds.isEmpty();
    }
    return false;
  }

  // The tool's hosts that have events, matched to the event casing; narrowed by any hosts already picked.
  private List<String> hostsScopedToAtlasTool() {
    if (StringUtils.isBlank(this.atlasToolKey)) return this.hosts;
    Set<String> picked = this.hosts == null ? Collections.<String>emptySet() : new HashSet<>(this.hosts);
    List<String> scoped = atlasToolEventHosts().stream()
        .filter(host -> picked.isEmpty() || picked.contains(host)).collect(Collectors.toList());
    // An empty host list means "no host filter", so no match needs a value that matches nothing.
    return scoped.isEmpty() ? Collections.singletonList(NO_MATCH_HOST) : scoped;
  }

  private List<String> atlasToolEventHosts() {
    int split = this.atlasToolKey.indexOf('|');
    if (split <= 0 || this.atlasToolKey.length() > ATLAS_TOOL_KEY_MAX_LENGTH) return Collections.emptyList();
    Set<String> toolHosts = new AgenticObserveAction()
        .fetchAtlasToolHosts(this.atlasToolKey.substring(0, split), this.atlasToolKey.substring(split + 1))
        .stream().map(host -> host.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    // An unknown tool never costs a threat-backend call.
    if (toolHosts.isEmpty()) return Collections.emptyList();
    return eventHostsInWindow().stream()
        .filter(host -> toolHosts.contains(host.toLowerCase(Locale.ROOT))).collect(Collectors.toList());
  }

  private List<String> eventHostsInWindow() {
    // Minute buckets, so a window re-sent with slightly different times shares one entry.
    String cacheKey = Context.accountId.get() + "|" + Context.contextSource.get() + "|" + this.startTimestamp / 60 + "|" + this.endTimestamp / 60;
    List<String> cached = EVENT_HOSTS.get(cacheKey);
    if (cached != null) return cached;
    List<HostSeverityCount> counts = fetchHostSeverityCounts(this.startTimestamp, this.endTimestamp);
    List<String> hosts = (counts == null ? Collections.<HostSeverityCount>emptyList() : counts).stream()
        .map(HostSeverityCount::getHost).filter(host -> host != null).distinct().collect(Collectors.toList());
    // An empty result may be a failed call, so only a hit is cached.
    if (!hosts.isEmpty()) EVENT_HOSTS.put(cacheKey, hosts);
    return hosts;
  }

  public String fetchFilters() {
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/fetch_filters", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");

    int accountId = Context.accountId.get();
    CONTEXT_SOURCE source = Context.contextSource.get();

    try {
      // Build request with time range if provided
      FetchAlertFiltersRequest.Builder requestBuilder = FetchAlertFiltersRequest.newBuilder();

      if (this.startTimestamp > 0 || this.endTimestamp > 0) {
        TimeRangeFilter.Builder timeRangeBuilder = TimeRangeFilter.newBuilder();

        if (this.startTimestamp > 0) {
          timeRangeBuilder.setStart(this.startTimestamp);
        }

        if (this.endTimestamp > 0) {
          timeRangeBuilder.setEnd(this.endTimestamp);
        }

        requestBuilder.setDetectedAtTimeRange(timeRangeBuilder.build());
      }

      String requestBody = ProtoMessageUtils.toString(requestBuilder.build()).orElse("{}");
      StringEntity requestEntity = new StringEntity(requestBody, ContentType.APPLICATION_JSON);
      post.setEntity(requestEntity);

      try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
        String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

        ProtoMessageUtils.<FetchAlertFiltersResponse>toProtoMessage(
            FetchAlertFiltersResponse.class, responseBody)
            .ifPresent(
                msg -> {
                  this.ips = msg.getActorsList();
                  this.urls = msg.getUrlsList();
                  this.hosts = msg.getHostsList();
                  Set<String> allowedTemplates = FilterYamlTemplateDao.getContextTemplatesForAccount(accountId, source);
                  this.subCategory =
                      msg.getSubCategoryList().stream()
                          .filter(allowedTemplates::contains)
                          .collect(Collectors.toList());
                });
        // Users limited to specific collections only get filter values of their own agents.
        // Actors and urls cannot be narrowed by host here, so they are not offered.
        Set<String> allowedHosts = ArgusCollectionScope.getRestrictedHosts(getSUser());
        if (allowedHosts != null) {
          this.hosts = this.hosts == null ? new ArrayList<>() : this.hosts.stream().filter(allowedHosts::contains).collect(Collectors.toList());
          this.ips = new ArrayList<>();
          this.urls = new ArrayList<>();
        }
      }
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  public String deleteAllMaliciousEvents() {
    HttpPost post = new HttpPost(
            String.format("%s/api/dashboard/delete_all_malicious_events", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");

    Map<String, Object> body = new HashMap<>();
    String msg = objectMapper.valueToTree(body).toString();

    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  private Filter.Builder buildFilterFromParams() {
    Filter.Builder filterBuilder = Filter.newBuilder();

    if (this.actors != null && !this.actors.isEmpty()) {
      filterBuilder.addAllActors(this.actors);
    }
    if (this.urls != null && !this.urls.isEmpty()) {
      filterBuilder.addAllUrls(this.urls);
    }
    if (this.apiCollectionIds != null && !this.apiCollectionIds.isEmpty()) {
      filterBuilder.addAllApiCollectionId(this.apiCollectionIds);
    }
    if (this.method != null && !this.method.isEmpty()) {
      filterBuilder.addAllMethod(this.method);
    }
    if (this.types != null && !this.types.isEmpty()) {
      filterBuilder.addAllTypes(this.types);
    }
    // Always populate latestAttack, even if empty
    if (latestAttack != null && !latestAttack.isEmpty()) {
      filterBuilder.addAllLatestAttack(latestAttack);
    }
    if (this.statusFilter != null) {
      filterBuilder.setStatusFilter(this.statusFilter);
    }
    if (this.caseOwners != null && !this.caseOwners.isEmpty()) {
      filterBuilder.addAllCaseOwners(this.caseOwners);
    }
    if (this.hasCaseNotes != null) {
      filterBuilder.setHasCaseNotes(this.hasCaseNotes);
    }
    if (this.label != null && !this.label.isEmpty()) {
      filterBuilder.setLabel(this.label);
    }

    if (this.latestApiOrigRegex != null && !this.latestApiOrigRegex.isEmpty()) {
      filterBuilder.setLatestApiOrigRegex(this.latestApiOrigRegex);
    }

    if (this.hosts != null && !this.hosts.isEmpty()) {
      filterBuilder.addAllHosts(this.hosts);
    }

    if (this.startTimestamp > 0 || this.endTimestamp > 0) {
      TimeRangeFilter.Builder timeRangeBuilder = TimeRangeFilter.newBuilder();
      if (this.startTimestamp > 0) {
        timeRangeBuilder.setStart(this.startTimestamp);
      }
      if (this.endTimestamp > 0) {
        timeRangeBuilder.setEnd(this.endTimestamp);
      }
      filterBuilder.setDetectedAtTimeRange(timeRangeBuilder);
    }

    return filterBuilder;
  }

  public String updateMaliciousEventStatus() {
    // Users limited to specific collections can only change events of their own agents
    if (!keepOnlyOwnEventIds()) {
      this.updateSuccess = false;
      this.updateMessage = "Select specific events of your own agents";
      this.updatedCount = 0;
      return ERROR.toUpperCase();
    }
    String ownerError = caseOwnerError();
    if (ownerError != null) {
      this.updateSuccess = false;
      this.updateMessage = ownerError;
      this.updatedCount = 0;
      addActionError(ownerError);
      return ERROR.toUpperCase();
    }

    // Build filter if needed for filter-based updates
    Filter.Builder filterBuilder = null;
    if ((this.eventId == null || this.eventId.isEmpty()) &&
        (this.eventIds == null || this.eventIds.isEmpty())) {
      filterBuilder = buildFilterFromParams();
    }

    // Use the helper method to perform the update
    ThreatDetectionHelper.UpdateResult result =
        ThreatDetectionHelper.updateMaliciousEvent(
            this.httpClient,
            this.getBackendUrl(),
            this.getApiToken(),
            this.eventId,
            this.eventIds,
            filterBuilder,
            this.status,
            null,  // No Jira URL in this method
            this.humanResponse,
            this.caseOwner,
            this.caseNotes,
            getSUser() != null ? getSUser().getLogin() : null
        );

    // Set response fields from result
    this.updateSuccess = result.isSuccess();
    this.updateMessage = result.getMessage();
    this.updatedCount = result.getUpdatedCount();

    // If status update was successful and status is TRAINING, call agent-traffic-analyzer asynchronously
    if (this.updateSuccess && "TRAINING".equalsIgnoreCase(this.status)) {
      // Capture context and data before async execution
      final int accountId = Context.accountId.get();
      final String eventId = this.eventId;
      final List<String> eventIds = this.eventIds;
      
      submitTrainingDataToAnalyzer(accountId, eventId, eventIds);
    }

    return this.updateSuccess ? SUCCESS.toUpperCase() : ERROR.toUpperCase();
  }

  // Only Admin and Threat Engineer base roles (custom roles resolve to theirs) assign a case, and only to
  // someone with one of those roles, like guardrail policies.
  private static boolean isCaseOwnerRole(Role role) {
    return role == Role.ADMIN || role == Role.THREAT_ENGINEER;
  }

  // Roles are only enforced where roleAccessInterceptor enforces them: metered dashboards with the RBAC feature.
  private boolean caseRolesEnforced() {
    Integer accountId = Context.accountId.get();
    return accountId != null && getSUser() != null && DashboardMode.isMetered()
        && UsageMetricCalculator.isRbacFeatureAvailable(accountId);
  }

  // The account member with this login, or null. (The UI lists the choices from the existing getTeamData;
  // this is the server-side check behind it.)
  private static BasicDBObject findAccountMember(int accountId, String login) {
    for (Object member : UsersDao.instance.getAllUsersInfoForTheAccount(accountId)) {
      if (login.equalsIgnoreCase(((BasicDBObject) member).getString("login"))) {
        return (BasicDBObject) member;
      }
    }
    return null;
  }

  // The reason the owner can't be set, or null if it can. "" unassigns, null leaves the owner as it is.
  private String caseOwnerError() {
    if (this.caseOwner == null) {
      return null;
    }
    int accountId = Context.accountId.get();
    boolean enforced = caseRolesEnforced();
    if (enforced && !isCaseOwnerRole(RBACDao.getCurrentRoleForUser(getSUser().getId(), accountId))) {
      return "Only Admin and Threat Engineer roles can assign a case";
    }
    String owner = this.caseOwner.trim();
    if (owner.isEmpty()) {
      return null;
    }
    BasicDBObject member = findAccountMember(accountId, owner);
    if (member == null) {
      return "The owner must be a member of this account";
    }
    if (enforced && !isCaseOwnerRole(RBACDao.getCurrentRoleForUser(member.getInt("id"), accountId))) {
      return "The owner must have the Admin or Threat Engineer role";
    }
    return null;
  }

  /**
   * Submits training data to agent-traffic-analyzer for events marked for training.
   * Only processes if feature flag is enabled and we have event IDs.
   * Executes asynchronously after feature flag check.
   * 
   * @param accountId The account ID to use for context
   * @param eventId Single event ID (optional)
   * @param eventIds List of event IDs (optional)
   */
  private void submitTrainingDataToAnalyzer(int accountId, String eventId, List<String> eventIds) {
    // Check feature flag first before creating async task
    Organization organization = OrganizationsDao.instance.findOneByAccountId(accountId);
    if (organization == null || organization.getFeatureWiseAllowed() == null) {
      loggerMaker.infoAndAddToDb(
        String.format("Organization or featureWiseAllowed not found for account %d, skipping training data submission", accountId),
        LogDb.DASHBOARD
      );
      return;
    }

    FeatureAccess featureAccess = organization.getFeatureWiseAllowed().get(AGENT_TRAFFIC_FEATURE_LABEL);
    if (featureAccess == null || !featureAccess.getIsGranted()) {
      loggerMaker.infoAndAddToDb(
        String.format("Feature %s not granted for account %d, skipping training data submission", AGENT_TRAFFIC_FEATURE_LABEL, accountId),
        LogDb.DASHBOARD
      );
      return;
    }

    // Only create async task if feature flag is enabled
    executorService.submit(() -> {
      try {
        // Set context for async thread
        Context.accountId.set(accountId);
        submitTrainingDataToAnalyzerAsync(accountId, eventId, eventIds);
      } catch (Exception e) {
        loggerMaker.errorAndAddToDb(
          "Error in async submitTrainingDataToAnalyzer: " + e.getMessage(),
          LogDb.DASHBOARD
        );
      }
    });
  }

  /**
   * Async implementation of training data submission.
   * This method runs in a background thread after feature flag validation.
   * 
   * @param accountId The account ID to use for context
   * @param eventId Single event ID (optional)
   * @param eventIds List of event IDs (optional)
   */
  private void submitTrainingDataToAnalyzerAsync(int accountId, String eventId, List<String> eventIds) {
    try {

      // Get event IDs to process
      List<String> eventIdsToProcess = null;
      if (eventId != null && !eventId.isEmpty()) {
        eventIdsToProcess = Arrays.asList(eventId);
      } else if (eventIds != null && !eventIds.isEmpty()) {
        eventIdsToProcess = eventIds;
      }

      if (eventIdsToProcess == null || eventIdsToProcess.isEmpty()) {
        // For filter-based updates, we can't easily get event IDs here
        // The training data will be processed by the backend threat detection service or Kafka consumer
        loggerMaker.infoAndAddToDb(
          "No specific event IDs available for training data submission (filter-based update), skipping",
          LogDb.DASHBOARD
        );
        return;
      }

      // Get analyzer service URL
      String analyzerUrl = System.getenv(AGENT_TRAFFIC_ANALYZER_URL_ENV);
      if (StringUtils.isBlank(analyzerUrl)) {
        return;
      }

      // Submit feedback for each event
      // Note: We'll need to fetch event details to get the prompt/payload
      // For now, we submit with event ID - the analyzer can fetch details if needed
      for (String eventIdToProcess : eventIdsToProcess) {
        try {
          Map<String, Object> feedbackBody = new HashMap<>();
          feedbackBody.put("prompt", "Training data for event " + eventIdToProcess); // Placeholder - will be enhanced with actual prompt extraction
          feedbackBody.put("label", "false_positive"); // Training data is treated as false_positive
          feedbackBody.put("request_id", eventIdToProcess);
          Map<String, Object> metadata = new HashMap<>();
          metadata.put("event_id", eventIdToProcess);
          metadata.put("source", "training_data");
          feedbackBody.put("metadata", metadata);

          String url = analyzerUrl + "/feedback";
          String jsonBody = new BasicDBObject(feedbackBody).toJson();
          
          Request request = new Request.Builder()
            .url(url)
            .post(RequestBody.create(jsonBody, MediaType.parse("application/json")))
            .build();
          
          try (Response httpResponse = agentTrafficAnalyzerClient.newCall(request).execute()) {
            if (!httpResponse.isSuccessful()) {
              loggerMaker.errorAndAddToDb(
                String.format("Agent Guardrail Feedback request failed for event %s with code %d: %s", 
                  eventIdToProcess, httpResponse.code(), httpResponse.message()),
                LogDb.DASHBOARD
              );
            }
          }
        } catch (Exception e) {
          loggerMaker.errorAndAddToDb(
            String.format("Error submitting training data for event %s: %s", eventIdToProcess, e.getMessage()),
            LogDb.DASHBOARD
          );
          // Continue with other events
        }
      }
    } catch (Exception e) {
      loggerMaker.errorAndAddToDb(
        "Error in submitTrainingDataToAnalyzer: " + e.getMessage(),
        LogDb.DASHBOARD
      );
      // Don't fail the status update if training submission fails
    }
  }

  /**
   * Updates malicious event with Jira ticket URL using the shared helper
   */
  public String updateMaliciousEventJiraUrl(String eventId, String jiraTicketUrl) {
    ThreatDetectionHelper.UpdateResult result =
        ThreatDetectionHelper.updateMaliciousEventJiraUrl(
            this.httpClient,
            this.getBackendUrl(),
            this.getApiToken(),
            eventId,
            jiraTicketUrl
        );

    this.updateSuccess = result.isSuccess();
    this.updateMessage = result.getMessage();
    this.updatedCount = result.getUpdatedCount();

    return result.isSuccess() ? SUCCESS.toUpperCase() : ERROR.toUpperCase();
  }


  // Unified delete method that handles both eventIds and filter
  public String deleteMaliciousEvents() {
    // Users limited to specific collections can only delete events of their own agents
    if (!keepOnlyOwnEventIds()) {
      addActionError("Select specific events of your own agents");
      return ERROR.toUpperCase();
    }
    HttpPost post = new HttpPost(
            String.format("%s/api/dashboard/delete_malicious_events", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");

    DeleteMaliciousEventsRequest.Builder requestBuilder = DeleteMaliciousEventsRequest.newBuilder();

    if (this.eventId != null && !this.eventId.isEmpty()) {
      // Single event delete
      requestBuilder.addEventIds(this.eventId);
    } else if (this.eventIds != null && !this.eventIds.isEmpty()) {
      // Bulk delete by IDs
      requestBuilder.addAllEventIds(this.eventIds);
    } else {
      // Delete by filter
      Filter.Builder filterBuilder = buildFilterFromParams();
      requestBuilder.setFilter(filterBuilder);
    }

    DeleteMaliciousEventsRequest request = requestBuilder.build();

    String msg = ProtoMessageUtils.toString(request).orElse("{}");
    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

      if (resp.getStatusLine().getStatusCode() != 200) {
        this.deleteSuccess = false;
        this.deleteMessage = "Failed to delete events: " + responseBody;
        this.deletedCount = 0;
        return ERROR.toUpperCase();
      }

      Optional<DeleteMaliciousEventsResponse> responseOpt = ProtoMessageUtils.<DeleteMaliciousEventsResponse>toProtoMessage(
          DeleteMaliciousEventsResponse.class, responseBody);
      if (responseOpt.isPresent()) {
        DeleteMaliciousEventsResponse response = responseOpt.get();
        this.deleteSuccess = response.getSuccess();
        this.deletedCount = response.getDeletedCount();
        this.deleteMessage = response.getMessage();
      } else {
        this.deleteSuccess = false;
        this.deleteMessage = "Failed to delete events: Invalid response format";
        this.deletedCount = 0;
      }
    } catch (Exception e) {
      e.printStackTrace();
      this.deleteSuccess = false;
      this.deleteMessage = "Error deleting events: " + e.getMessage();
      this.deletedCount = 0;
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }


  public List<SuspectSampleData> getSampleData() {
    return sampleData;
  }

  public void setSampleData(List<SuspectSampleData> sampleData) {
    this.sampleData = sampleData;
  }

  public int getSkip() {
    return skip;
  }

  public void setSkip(int skip) {
    this.skip = skip;
  }

  public int getLimit() {
    return limit > 0 ? limit : LIMIT;
  }

  public void setLimit(int limit) {
    this.limit = limit;
  }


  public List<String> getIps() {
    return ips;
  }

  public void setIps(List<String> ips) {
    this.ips = ips;
  }

  public List<String> getUrls() {
    return urls;
  }

  public void setUrls(List<String> urls) {
    this.urls = urls;
  }

  public List<Integer> getApiCollectionIds() {
    return apiCollectionIds;
  }

  public void setApiCollectionIds(List<Integer> apiCollectionIds) {
    this.apiCollectionIds = apiCollectionIds;
  }

  public List<String> getMethod() {
    return method;
  }

  public void setMethod(List<String> method) {
    this.method = method;
  }

  public long getTotal() {
    return total;
  }

  public void setTotal(long total) {
    this.total = total;
  }

  public Map<String, Integer> getSort() {
    return sort;
  }

  public void setSort(Map<String, Integer> sort) {
    this.sort = sort;
  }

  public int getStartTimestamp() {
    return startTimestamp;
  }

  public void setStartTimestamp(int startTimestamp) {
    this.startTimestamp = startTimestamp;
  }

  public int getEndTimestamp() {
    return endTimestamp;
  }

  public void setEndTimestamp(int endTimestamp) {
    this.endTimestamp = endTimestamp;
  }

  public List<DashboardMaliciousEvent> getMaliciousEvents() {
    return maliciousEvents;
  }

  public void setMaliciousEvents(List<DashboardMaliciousEvent> maliciousRequests) {
    this.maliciousEvents = maliciousRequests;
  }

  public void setTypes(List<String> types) {
    this.types = types;
  }

  public List<String> getTypes() {
    return types;
  }

  public List<String> getSeverity() {
    return severity;
  }

  public void setSeverity(List<String> severity) {
    this.severity = severity;
  }

  public List<String> getSubCategory() {
    return subCategory;
  }

  public void setSubCategory(List<String> subCategory) {
    this.subCategory = subCategory;
  }

  public List<String> getLatestAttack() {
    return latestAttack;
  }

  public void setLatestAttack(List<String> latestAttack) {
    this.latestAttack = latestAttack;
  }

  public Boolean getSuccessfulExploit() {
    return successfulExploit;
  }

  public void setSuccessfulExploit(Boolean successfulExploit) {
    this.successfulExploit = successfulExploit;
  }
}
