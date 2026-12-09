package com.akto.action.threat_detection;

import com.akto.utils.ArgusCollectionScope;
import com.akto.ProtoMessageUtils;
import com.akto.action.threat_detection.utils.ThreatsUtils;
import com.akto.dao.context.Context;
import com.akto.dao.metrics.MetricDataDao;
import com.akto.dao.monitoring.FilterYamlTemplateDao;
import com.akto.dto.metrics.MetricData;
import com.akto.dto.monitoring.FilterConfig;
import com.akto.dto.test_editor.Category;
import com.akto.dto.test_editor.Info;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.type.URLMethods;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DailyActorsCountResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListThreatApiResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatActivityTimelineResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatSeverityWiseCountResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DailyActorsCountResponse.ActorsCount;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchTopNDataResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchDashboardTopDataResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchSkillSeverityCountsResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.bson.Document;
import lombok.Getter;

public class ThreatApiAction extends AbstractThreatDetectionAction {

  List<DashboardThreatApi> apis;
  private static final com.akto.log.LoggerMaker loggerMaker = new com.akto.log.LoggerMaker(ThreatApiAction.class, com.akto.log.LoggerMaker.LogDb.DASHBOARD);

  List<ThreatCategoryCount> categoryCounts;
  List<DailyActorsCount> actorsCounts;
  List<ThreatActivityTimeline> threatActivityTimelines;
  int skip;
  static final int LIMIT = 50;
  long total;
  Map<String, Integer> sort;
  List<String> latestAttack;
  int startTs;
  int endTs;
  String severityStatusFilter;
  boolean topHostsOnly;

  @Getter int totalAnalysed;
  @Getter int totalAttacks;
  @Getter int totalCriticalActors;
  @Getter int totalActiveStatus;
  @Getter int totalIgnoredStatus;
  @Getter int totalUnderReviewStatus;
  @Getter int activeActorsCount;

  @Getter List<TopApiData> topApis;
  @Getter List<TopHostData> topHosts;
  @Getter List<HostSeverityCount> hostSeverityCounts;
  @Getter List<SkillSeverityCount> skillSeverityCounts;

  @Getter List<DashboardTopActorData> dashboardTopActors;
  @Getter List<DashboardTopApiData> dashboardTopApis;
  @Getter int recentMaliciousCount;
  @Getter long totalKafkaRecords;

  // TODO: remove this, use API Executor.
  private final CloseableHttpClient httpClient;

  private final ObjectMapper objectMapper = new ObjectMapper();

  public ThreatApiAction() {
    super();
    this.httpClient = HttpClients.createDefault();
  }

  private Map<String, String> getCategoryDisplayNames() {
    Map<String, String> categoryDisplayNames = new HashMap<>();
    List<YamlTemplate> templates = FilterYamlTemplateDao.instance.findAll(new Document());

    Map<String, FilterConfig> filterConfigs = FilterYamlTemplateDao.fetchFilterConfig(false, templates, false);
    for (Map.Entry<String, FilterConfig> entry : filterConfigs.entrySet()) {
      Info info = entry.getValue().getInfo();
      if (info == null) {
        continue;
      }

      Category category = info.getCategory();
      if (category == null) {
        continue;
      }

      String name = category.getName();
      if (name == null) {
        continue;
      }

      String displayName = category.getDisplayName();
      if (displayName == null) {
        continue;
      }

      categoryDisplayNames.put(category.getName(), displayName);
    }

    return categoryDisplayNames;
  }

  /* Own events (host-scoped by fetchAllMaliciousReq) for users limited to specific collections, same filters as the backend aggregations */
  private OwnAgentThreatStats ownAgentStats() {
    Map<String, Object> filters = new HashMap<>();
    if (latestAttack != null && !latestAttack.isEmpty()) {
      filters.put("latestAttack", latestAttack);
    }
    List<DashboardMaliciousEvent> events = fetchAllMaliciousEvents(startTs, endTs, OWN_EVENTS_LIMIT, filters, getSkillEvaluationMode(), true);
    if (events != null && severityStatusFilter != null && !severityStatusFilter.isEmpty()) {
      events = events.stream().filter(e -> severityStatusFilter.equalsIgnoreCase(e.getStatus())).collect(Collectors.toList());
    }
    return new OwnAgentThreatStats(events);
  }

  public String fetchThreatCategoryCount() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      this.categoryCounts = ownAgentStats().subCategoryCounts(getCategoryDisplayNames());
      return SUCCESS.toUpperCase();
    }
    Map<String, String> categoryDisplayNames = getCategoryDisplayNames();
    List<ThreatCategoryCount> counts = fetchSubcategoryWiseCounts(startTs, endTs, latestAttack, severityStatusFilter, hostScope);
    if (counts == null) {
      return fetchThreatCategoryCount(); // the backend rejected the host scope
    }
    this.categoryCounts = counts.stream()
        .map(c -> new ThreatCategoryCount(
            categoryDisplayNames.getOrDefault(c.getCategory(), c.getCategory()),
            c.getSubCategory(), c.getCount()))
        .collect(Collectors.toList());
    return SUCCESS.toUpperCase();
  }

  // Violations by type for the Violations page's pie: the same type as each row's Type column. A failure is an error (422), not an empty chart.
  public String fetchThreatTypeCount() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      this.categoryCounts = ownAgentStats().typeCounts();
      return SUCCESS.toUpperCase();
    }
    long startedAt = System.currentTimeMillis();
    try {
      List<ThreatCategoryCount> counts = fetchTypeWiseCountsOrThrow(startTs, endTs, latestAttack, severityStatusFilter, hostScope);
      if (counts == null) {
        return fetchThreatTypeCount(); // the backend rejected the host scope
      }
      this.categoryCounts = counts;
      return SUCCESS.toUpperCase();
    } catch (Exception e) {
      loggerMaker.errorAndAddToDb("fetchThreatTypeCount failed after " + (System.currentTimeMillis() - startedAt) + "ms: " + e.getMessage());
      addActionError("Unable to load violations by type");
      return ERROR.toUpperCase();
    }
  }

  public String fetchCountBySeverity() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      this.categoryCounts = ownAgentStats().severityCounts();
      return SUCCESS.toUpperCase();
    }
    HttpPost post = new HttpPost(
        String.format("%s/api/dashboard/get_severity_wise_count", this.getBackendUrl()));

    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");
    addEvaluationModeHeaders(post);

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTs);
        put("end_ts", endTs);
        put("latestAttack", latestAttack);
        if (severityStatusFilter != null && !severityStatusFilter.isEmpty()) {
          put("status", severityStatusFilter);
        }
        if (hostScope != null) {
          put("hostScope", hostScope);
        }
      }
    };
    String msg = objectMapper.valueToTree(body).toString();
    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      if (hostScopeRejected(hostScope, resp.getStatusLine().getStatusCode())) {
        return fetchCountBySeverity();
      }
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

      ProtoMessageUtils.<ThreatSeverityWiseCountResponse>toProtoMessage(
        ThreatSeverityWiseCountResponse.class, responseBody)
          .ifPresent(
              m -> {
                this.categoryCounts = m.getCategoryWiseCountsList().stream()
                    .map(
                        smr -> {
                          return new ThreatCategoryCount("", smr.getSeverity(), smr.getCount());
                        })
                    .collect(Collectors.toList());
              });
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  public String getDailyThreatActorsCount() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      OwnAgentThreatStats stats = ownAgentStats();
      this.actorsCounts = stats.dailyActors();
      this.totalAnalysed = stats.getEvents().size();
      this.totalAttacks = stats.successfulExploits();
      this.totalCriticalActors = stats.totalCriticalActors(this.actorsCounts);
      this.totalActiveStatus = stats.countByStatus("ACTIVE");
      this.totalIgnoredStatus = stats.countByStatus("IGNORED");
      this.totalUnderReviewStatus = stats.countByStatus("UNDER_REVIEW");
      this.activeActorsCount = stats.activeActors();
      return SUCCESS.toUpperCase();
    }
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/get_daily_actor_count", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTs);
        put("end_ts", endTs);
        put("latestAttack", latestAttack);
        if (hostScope != null) {
          put("hostScope", hostScope);
        }
      }
    };
    String msg = objectMapper.valueToTree(body).toString();

    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      if (hostScopeRejected(hostScope, resp.getStatusLine().getStatusCode())) {
        return getDailyThreatActorsCount();
      }
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

      ProtoMessageUtils.<DailyActorsCountResponse>toProtoMessage(
        DailyActorsCountResponse.class, responseBody)
          .ifPresent(
              m -> {
                this.actorsCounts = m.getActorsCountsList().stream()
                    .map(
                        smr -> {
                          return new DailyActorsCount(smr.getTs(), smr.getTotalActors(), smr.getCriticalActors());
                        })
                    .collect(Collectors.toList());
                
                // Set summary counts
                this.totalAnalysed = m.getTotalAnalysed();
                this.totalAttacks = m.getTotalAttacks();
                this.totalCriticalActors = m.getCriticalActorsCount();
                this.totalActiveStatus = m.getTotalActive();
                this.totalIgnoredStatus = m.getTotalIgnored();
                this.totalUnderReviewStatus = m.getTotalUnderReview();
                this.activeActorsCount = m.getActiveActorsCount();
              });
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  public String getThreatActivityTimeline() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      this.threatActivityTimelines = ownAgentStats().activityTimeline();
      return SUCCESS.toUpperCase();
    }
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/get_threat_activity_timeline", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTs);
        put("end_ts", endTs);
        put("latestAttack", latestAttack);
        if (hostScope != null) {
          put("hostScope", hostScope);
        }
      }
    };
    String msg = objectMapper.valueToTree(body).toString();

    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      if (hostScopeRejected(hostScope, resp.getStatusLine().getStatusCode())) {
        return getThreatActivityTimeline();
      }
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

      ProtoMessageUtils.<ThreatActivityTimelineResponse>toProtoMessage(
        ThreatActivityTimelineResponse.class, responseBody)
          .ifPresent(
              m -> {
                this.threatActivityTimelines = m.getThreatActivityTimelineList().stream()
                    .map(
                        smr -> {
                          //System.out.print(smr);
                          
                          return new ThreatActivityTimeline(smr.getTs(),
                          smr.getSubCategoryWiseDataList().stream()
                          .map(subData -> new SubCategoryWiseData(subData.getSubCategory(), subData.getActivityCount()))
                          .collect(Collectors.toList()));
                        })
                    .collect(Collectors.toList());
              });
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  public String fetchThreatApis() {
    // Users limited to specific collections: the backend lists only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      List<DashboardThreatApi> ownApis = ownAgentStats().threatApis();
      this.total = ownApis.size();
      this.apis = new ArrayList<>(ownApis.subList(Math.min(skip, ownApis.size()), Math.min(skip + LIMIT, ownApis.size())));
      return SUCCESS.toUpperCase();
    }
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/list_threat_apis", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");

    Map<String, Object> filters = new HashMap<>();

    filters.put("latestAttack", latestAttack);

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("skip", skip);
        put("limit", LIMIT);
        put("sort", sort);
        if(!filters.isEmpty()) {
          put("filter", filters);
        }
        if (hostScope != null) {
          put("hostScope", hostScope);
        }
      }
    };
    String msg = objectMapper.valueToTree(body).toString();

    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      if (hostScopeRejected(hostScope, resp.getStatusLine().getStatusCode())) {
        return fetchThreatApis();
      }
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

      ProtoMessageUtils.<ListThreatApiResponse>toProtoMessage(
          ListThreatApiResponse.class, responseBody)
          .ifPresent(
              m -> {
                this.apis = m.getApisList().stream()
                    .map(
                        smr -> new DashboardThreatApi(
                            smr.getEndpoint(),
                            URLMethods.Method.fromString(smr.getMethod()),
                            smr.getActorsCount(),
                            smr.getRequestsCount(),
                            smr.getDiscoveredAt(),
                            smr.getHost()))
                    .collect(Collectors.toList());

                this.total = m.getTotal();
              });
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  public String fetchThreatTopNData() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      OwnAgentThreatStats stats = ownAgentStats();
      this.topApis = topHostsOnly ? new ArrayList<>() : stats.topApis(8);
      this.topHosts = stats.topHosts(8);
      return SUCCESS.toUpperCase();
    }
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/get_top_n_data", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");
    addEvaluationModeHeaders(post);
    if (topHostsOnly) {
      post.addHeader("x-top-hosts-only", "true");
    }

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTs);
        put("end_ts", endTs);
        put("latestAttack", latestAttack);
        put("limit", 8);
        if (severityStatusFilter != null && !severityStatusFilter.isEmpty()) {
          put("status", severityStatusFilter);
        }
        if (hostScope != null) {
          put("hostScope", hostScope);
        }
      }
    };
    String msg = objectMapper.valueToTree(body).toString();

    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      if (hostScopeRejected(hostScope, resp.getStatusLine().getStatusCode())) {
        return fetchThreatTopNData();
      }
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

      ProtoMessageUtils.<FetchTopNDataResponse>toProtoMessage(
        FetchTopNDataResponse.class, responseBody)
          .ifPresent(
              m -> {
                this.topApis = m.getTopApisList().stream()
                    .map(
                        smr -> new TopApiData(
                            smr.getEndpoint(),
                            smr.getMethod(),
                            smr.getAttacks(),
                            smr.getSeverity()))
                    .collect(Collectors.toList());
                this.topHosts = m.getTopHostsList().stream()
                    .map(smr -> new TopHostData(
                        smr.getHost(),
                        smr.getAttacks()
                    )).collect(Collectors.toList());
              });
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }


    return SUCCESS.toUpperCase();
  }

  // Per-host severity counts for the whole date range (every host, not top-N) — lets a caller attribute
  // violation counts to its own asset/device groupings via the host join key without pulling every raw
  // malicious-event doc (up to the 100k cap, tens of MB) to the browser to run a per-row severity tally.
  public String fetchHostSeverityCounts() {
    // Shared with the insights backend (InsightsThreatBackendAccess) — see
    // AbstractThreatDetectionAction.fetchHostSeverityCounts, the single place this
    // request/response shape is built.
    this.hostSeverityCounts = fetchHostSeverityCounts(startTs, endTs);
    // Users limited to specific collections only see their own agents
    Set<String> allowedHosts = ArgusCollectionScope.getRestrictedHosts(getSUser());
    if (allowedHosts != null && this.hostSeverityCounts != null) {
      this.hostSeverityCounts = this.hostSeverityCounts.stream()
          .filter(h -> allowedHosts.contains(h.getHost())).collect(Collectors.toList());
    }
    return SUCCESS.toUpperCase();
  }

  // Per-skill-name severity counts for the whole date range — the skill-name equivalent of
  // fetchHostSeverityCounts above. Skill invocations aren't attributable by host/collection (a
  // skill's declaring collection is shared with the agent/device that invoked it), so this is
  // keyed by the skill name extracted server-side from the /skills/<name> endpoint instead.
  public String fetchSkillSeverityCounts() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    if (hostScope == null && isLimitedToOwnAgents()) {
      this.skillSeverityCounts = ownAgentStats().skillSeverityCounts();
      return SUCCESS.toUpperCase();
    }
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/get_skill_severity_counts", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");

    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTs);
        put("end_ts", endTs);
        if (hostScope != null) {
          put("hostScope", hostScope);
        }
      }
    };
    String msg = objectMapper.valueToTree(body).toString();

    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
      if (hostScopeRejected(hostScope, resp.getStatusLine().getStatusCode())) {
        return fetchSkillSeverityCounts();
      }
      String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

      ProtoMessageUtils.<FetchSkillSeverityCountsResponse>toProtoMessage(
        FetchSkillSeverityCountsResponse.class, responseBody)
          .ifPresent(
              m -> this.skillSeverityCounts = m.getSkillCountsList().stream()
                  .map(smr -> new SkillSeverityCount(
                      smr.getSkillName(),
                      smr.getCritical(),
                      smr.getHigh(),
                      smr.getMedium(),
                      smr.getLow()
                  )).collect(Collectors.toList()));
    } catch (Exception e) {
      e.printStackTrace();
      return ERROR.toUpperCase();
    }

    return SUCCESS.toUpperCase();
  }

  // Explicit getters/setters required by JSON serialization and frontend usage
  public Map<String, Integer> getSort() {
    return sort;
  }

  public void setSort(Map<String, Integer> sort) {
    this.sort = sort;
  }

  public List<ThreatCategoryCount> getCategoryCounts() {
    return categoryCounts;
  }

  public void setCategoryCounts(List<ThreatCategoryCount> categoryCounts) {
    this.categoryCounts = categoryCounts;
  }

  public List<DailyActorsCount> getActorsCounts() {
    return actorsCounts;
  }

  public void setActorsCounts(List<DailyActorsCount> actorsCounts) {
    this.actorsCounts = actorsCounts;
  }

  public int getStartTs() {
    return startTs;
  }

  public int getSkip() {
    return skip;
  }

  public void setSkip(int skip) {
    this.skip = skip;
  }

  public long getTotal() {
    return total;
  }

  public void setTotal(long total) {
    this.total = total;
  }

  public List<DashboardThreatApi> getApis() {
    return apis;
  }

  public void setApis(List<DashboardThreatApi> apis) {
    this.apis = apis;
  }

  public List<ThreatActivityTimeline> getThreatActivityTimelines() {
    return threatActivityTimelines;
  }

  public void setStartTs(int startTs) {
    this.startTs = startTs;
  }

  public void setEndTs(int endTs) {
    this.endTs = endTs;
  }

  public void setLatestAttack(List<String> latestAttack) {
    this.latestAttack = latestAttack;
  }

  public void setTopHostsOnly(boolean topHostsOnly) {
    this.topHostsOnly = topHostsOnly;
  }

  public void setSeverityStatusFilter(String severityStatusFilter) {
    this.severityStatusFilter = severityStatusFilter;
  }

  public String fetchDashboardTopData() {
    // Users limited to specific collections: the backend counts only their agents (from their own events if it cannot)
    Map<String, Object> hostScope = backendHostScope();
    boolean ownEvents = hostScope == null && isLimitedToOwnAgents();
    HttpPost post = new HttpPost(String.format("%s/api/dashboard/get_dashboard_top_data", this.getBackendUrl()));
    post.addHeader("Authorization", "Bearer " + this.getApiToken());
    post.addHeader("Content-Type", "application/json");
    post.addHeader("x-context-source", Context.contextSource.get() != null ? Context.contextSource.get().toString() : "");

    int limit = 5;
    Map<String, Object> body = new HashMap<String, Object>() {
      {
        put("start_ts", startTs);
        put("end_ts", endTs);
        put("limit", limit);
        if (hostScope != null) {
          put("hostScope", hostScope);
        }
      }
    };
    String msg = objectMapper.valueToTree(body).toString();
    StringEntity requestEntity = new StringEntity(msg, ContentType.APPLICATION_JSON);
    post.setEntity(requestEntity);

    if (ownEvents) {
      OwnAgentThreatStats stats = ownAgentStats();
      this.dashboardTopActors = stats.dashboardTopActors(limit);
      this.dashboardTopApis = stats.dashboardTopApis(limit);
      this.recentMaliciousCount = stats.countSince(Context.now() - 300);
    } else {
      try (CloseableHttpResponse resp = this.httpClient.execute(post)) {
        if (hostScopeRejected(hostScope, resp.getStatusLine().getStatusCode())) {
          return fetchDashboardTopData();
        }
        String responseBody = ThreatsUtils.readResponseBody(resp.getEntity());

        ProtoMessageUtils.<FetchDashboardTopDataResponse>toProtoMessage(
            FetchDashboardTopDataResponse.class, responseBody)
            .ifPresent(m -> {
              this.dashboardTopActors = m.getTopActorsList().stream()
                  .map(a -> new DashboardTopActorData(
                      a.getActor(), a.getAttackCount(), a.getCountry(), a.getLatestAttack()))
                  .collect(Collectors.toList());
              this.dashboardTopApis = m.getTopApisList().stream()
                  .map(a -> new DashboardTopApiData(
                      a.getEndpoint(), a.getMethod(), a.getHost(), a.getRequestsCount(), a.getActorsCount()))
                  .collect(Collectors.toList());
              this.recentMaliciousCount = m.getRecentMaliciousCount();
            });
      } catch (Exception e) {
        e.printStackTrace();
        return ERROR.toUpperCase();
      }
    }

    // Query metrics_data for TD_KAFKA_RECORD_COUNT in last 5 mins (dashboard mongo)
    try {
      int now = Context.now();
      int fiveMinAgo = now - 300;
      List<MetricData> metrics = MetricDataDao.instance.getMetricsForModule(
          fiveMinAgo, now, "THREAT_DETECTION");
      this.totalKafkaRecords = 0;
      for (MetricData md : metrics) {
        if ("TD_KAFKA_RECORD_COUNT".equals(md.getMetricId())) {
          this.totalKafkaRecords += (long) md.getValue();
        }
      }
    } catch (Exception e) {
      // keep default 0
    }

    return SUCCESS.toUpperCase();
  }

}

