package com.akto.threat.backend.service;

import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListThreatApiRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListThreatApiResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatSeverityWiseCountRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatSeverityWiseCountResponse;
import com.akto.threat.backend.cache.DashboardFilterCache;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.akto.threat.backend.utils.ThreatUtils;
import com.akto.log.LoggerMaker;
import com.akto.util.AgenticEventType;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.client.MongoCursor;


import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;


public class ThreatApiService {

  private static final LoggerMaker logger = new LoggerMaker(ThreatApiService.class, LoggerMaker.LogDb.THREAT_DETECTION);
  private final MaliciousEventDao maliciousEventDao;
  private static final DashboardFilterCache<ThreatCategoryWiseCountResponse> subCategoryCountCache = new DashboardFilterCache<>();

  public ThreatApiService(MaliciousEventDao maliciousEventDao) {
    this.maliciousEventDao = maliciousEventDao;
  }

  public ListThreatApiResponse listThreatApis(String accountId, ListThreatApiRequest request, String contextSource) {

    int skip = request.hasSkip() ? request.getSkip() : 0;
    int limit = request.getLimit();
    Map<String, Integer> sort = request.getSortMap();

    List<Document> base = new ArrayList<>();
    ListThreatApiRequest.Filter filter = request.getFilter();

    Document match = new Document();
    if (!filter.getMethodsList().isEmpty()) {
      match.append("latestApiMethod", new Document("$in", filter.getMethodsList()));
    }

    if (!filter.getUrlsList().isEmpty()) {
      match.append("latestApiEndpoint", new Document("$in", filter.getUrlsList()));
    }

    if (!filter.getLatestAttackList().isEmpty()) {
      match.append("filterId", new Document("$in", filter.getLatestAttackList()));
    }

    if (filter.hasDetectedAtTimeRange()) {
      long start = filter.getDetectedAtTimeRange().getStart();
      long end = filter.getDetectedAtTimeRange().getEnd();
      match.append("detectedAt", new Document("$gte", start).append("$lte", end));
    }

    // Apply simple context filter (only for ENDPOINT and AGENTIC)
    Document contextFilter = ThreatUtils.buildSimpleContextFilter(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      match.putAll(contextFilter);
    }
    match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));

    if (!match.isEmpty()) {
      base.add(new Document("$match", match));
    }
    ThreatUtils.addHostScope(base, request.hasHostScope() ? ThreatUtils.hostScopeMatch(request.getHostScope()) : null);
    Document hint = request.hasHostScope() ? null : ThreatUtils.coverIndexHint(accountId, match);

    base.add(
        new Document(
            "$group",
            new Document(
                    "_id",
                    new Document("endpoint", "$latestApiEndpoint")
                        .append("method", "$latestApiMethod")
                        .append("host", "$host"))
                .append("discoveredAt", new Document("$min", "$detectedAt"))
                .append("distinctActors", new Document("$addToSet", "$actor"))
                .append("requestsCount", new Document("$sum", 1))));
    base.add(
        new Document(
            "$addFields", new Document("actorsCount", new Document("$size", "$distinctActors"))));

    List<Document> countPipeline = new ArrayList<>(base);
    countPipeline.add(new Document("$count", "total"));

    Document result = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, countPipeline), hint).first();
    long total = result != null ? result.getInteger("total", 0) : 0;

    List<Document> pipeline = new ArrayList<>(base);

    pipeline.add(new Document("$project", new Document("distinctActors", 0)));
    pipeline.add(new Document("$skip", skip));
    pipeline.add(new Document("$limit", limit));
    // add sort
    pipeline.add(
        new Document(
            "$sort",
            new Document("discoveredAt", sort.getOrDefault("discoveredAt", -1))
                .append("requestsCount", sort.getOrDefault("requestsCount", -1))
                .append("actorsCount", sort.getOrDefault("actorsCount", -1))));

    List<ListThreatApiResponse.ThreatApi> apis = new ArrayList<>();
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), hint).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        Document agg = (Document) doc.get("_id");
        apis.add(
            ListThreatApiResponse.ThreatApi.newBuilder()
                .setEndpoint(agg.getString("endpoint"))
                .setMethod(agg.getString("method"))
                .setHost(agg.getString("host") != null ? agg.getString("host") : "")
                .setDiscoveredAt(doc.getLong("discoveredAt"))
                .setActorsCount(doc.getInteger("actorsCount", 0))
                .setRequestsCount(doc.getInteger("requestsCount", 0))
                .build());
      }
    } catch (Exception e) {
      e.printStackTrace();
    }

    return ListThreatApiResponse.newBuilder().addAllApis(apis).setTotal(total).build();
  }

  public ThreatCategoryWiseCountResponse getSubCategoryWiseCount(
    String accountId, ThreatCategoryWiseCountRequest req, String contextSource) {
    return cachedCount("subCategoryCount|get_subcategory_wise_count", accountId, req, contextSource, "",
        () -> computeSubCategoryWiseCount(accountId, req, contextSource));
  }

  public ThreatCategoryWiseCountResponse getTypeWiseCount(
    String accountId, ThreatCategoryWiseCountRequest req, String contextSource) {
    return getTypeWiseCount(accountId, req, contextSource, null, null);
  }

  /**
   * Events in the window by their type (AgenticEventType: Tool, Skill, Resource, Prompt, Config), derived from the endpoint the
   * same way as the Violations table's Type column and the agenticTypes filter. Same request as the subcategory count; the
   * response carries the type in `category` and an empty `subCategory`. skillEvalMode/configEvalMode ("only" | "exclude", Atlas
   * only) narrow the events like the Violations tabs and the severity count do, so a slice never counts rows its click-through
   * cannot show.
   */
  public ThreatCategoryWiseCountResponse getTypeWiseCount(
    String accountId, ThreatCategoryWiseCountRequest req, String contextSource, String skillEvalMode, String configEvalMode) {
    return cachedCount("typeCount|get_type_wise_count", accountId, req, contextSource,
        "|skill=" + (skillEvalMode == null ? "" : skillEvalMode) + "|config=" + (configEvalMode == null ? "" : configEvalMode),
        () -> computeTypeWiseCount(accountId, req, contextSource, skillEvalMode, configEvalMode));
  }

  // Both counts are cached the same way: per account, context, status, host scope and day-bucketed window.
  private ThreatCategoryWiseCountResponse cachedCount(String keyPrefix, String accountId, ThreatCategoryWiseCountRequest req,
      String contextSource, String extraKey, java.util.concurrent.Callable<ThreatCategoryWiseCountResponse> compute) {
    // Skip cache when latestAttackList is present — results are filter-specific
    if (!req.getLatestAttackList().isEmpty()) {
      try {
        return compute.call();
      } catch (RuntimeException e) {
        throw e;
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    String statusKey = (req.getStatus() != null && !req.getStatus().isEmpty()) ? req.getStatus() : "ALL";
    String cacheKey = keyPrefix + "|" + accountId + "|" + contextSource
        + "|" + DashboardFilterCache.bucketDay(req.getStartTs())
        + "|" + DashboardFilterCache.bucketDay(req.getEndTs())
        + "|" + statusKey
        + extraKey
        + (req.hasHostScope() ? "|" + req.getHostScope().toString() : "");

    return subCategoryCountCache.get(cacheKey, compute);
  }

  // The events a category/type count covers: the window, status, context and host scope, with misconfiguration re-detections collapsed.
  private static final class CountScope {
    final List<Document> pipeline = new ArrayList<>();
    Document hint;
  }

  private CountScope countScope(String accountId, ThreatCategoryWiseCountRequest req, String contextSource) {
    return countScope(accountId, req, contextSource, Collections.emptyList());
  }

  private CountScope countScope(String accountId, ThreatCategoryWiseCountRequest req, String contextSource, List<Document> evaluationModeConditions) {
    CountScope scope = new CountScope();
    Document match = new Document();

    if(!req.getLatestAttackList().isEmpty()) {
      match.append("filterId", new Document("$in", req.getLatestAttackList()));
    }

    if (req.getStatus() != null && !req.getStatus().isEmpty()) {
      match.append("status", req.getStatus());
    }

    // 1. Match on time range
    if (req.getStartTs() != 0 || req.getEndTs() != 0) {
      match.append("detectedAt", new Document("$gte", req.getStartTs()).append("$lte", req.getEndTs()));
    }

    // Apply simple context filter (only for ENDPOINT and AGENTIC)
    Document contextFilter = ThreatUtils.buildSimpleContextFilter(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      match.putAll(contextFilter);
    }
    match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));
    if (!evaluationModeConditions.isEmpty()) {
      match.append("$and", evaluationModeConditions);
    }
    scope.hint = req.hasHostScope() ? null : ThreatUtils.coverIndexHint(accountId, match);

    scope.pipeline.add(new Document("$match", match));
    ThreatUtils.addHostScope(scope.pipeline, req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null);

    // 3. Collapse misconfiguration re-detections.
    scope.pipeline.addAll(ThreatUtils.configScanDedupeStages(scope.pipeline, contextSource));
    return scope;
  }

  private ThreatCategoryWiseCountResponse computeSubCategoryWiseCount(
    String accountId, ThreatCategoryWiseCountRequest req, String contextSource) {

    CountScope scope = countScope(accountId, req, contextSource);
    List<Document> pipeline = scope.pipeline;

    // 4. Group by category and subCategory
    pipeline.add(new Document("$group",
        new Document("_id",
            new Document("category", "$category")
            .append("subCategory", "$subCategory"))
            .append("count", new Document("$sum", 1))));

    // 5. Sort by count descending
    pipeline.add(new Document("$sort", new Document("count", -1)));

    List<ThreatCategoryWiseCountResponse.SubCategoryCount> categoryWiseCounts = new ArrayList<>();

    // 5. Execute aggregation with controlled batch size
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), scope.hint).batchSize(1000).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        Document agg = (Document) doc.get("_id");

        categoryWiseCounts.add(
            ThreatCategoryWiseCountResponse.SubCategoryCount.newBuilder()
                .setCategory(agg.getString("category"))
                .setSubCategory(agg.getString("subCategory"))
                .setCount(doc.getInteger("count", 0))
                .build());
      }
    }

    return ThreatCategoryWiseCountResponse.newBuilder()
        .addAllCategoryWiseCounts(categoryWiseCounts)
        .build();
  }

  private ThreatCategoryWiseCountResponse computeTypeWiseCount(
    String accountId, ThreatCategoryWiseCountRequest req, String contextSource, String skillEvalMode, String configEvalMode) {

    long startedAt = System.currentTimeMillis();
    CountScope scope = countScope(accountId, req, contextSource,
        ThreatUtils.evaluationModeConditions(contextSource, skillEvalMode, configEvalMode));
    // Group by endpoint inside the database (a covered, index-keys-only scan), then type the few distinct endpoints here:
    // far cheaper than evaluating the type rules on every event.
    scope.pipeline.add(new Document("$group", new Document("_id", "$latestApiEndpoint").append("count", new Document("$sum", 1))));

    Map<String, Integer> countByType = new HashMap<>();
    int endpoints = 0;
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, scope.pipeline), scope.hint).batchSize(1000).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        endpoints++;
        countByType.merge(AgenticEventType.of(doc.getString("_id")), doc.getInteger("count", 0), Integer::sum);
      }
    }

    ThreatCategoryWiseCountResponse.Builder response = ThreatCategoryWiseCountResponse.newBuilder();
    countByType.entrySet().stream()
        .sorted((a, b) -> b.getValue() - a.getValue())
        .forEach(entry -> response.addCategoryWiseCounts(
            ThreatCategoryWiseCountResponse.SubCategoryCount.newBuilder()
                .setCategory(entry.getKey()).setSubCategory("").setCount(entry.getValue()).build()));
    logger.infoAndAddToDb("get_type_wise_count account=" + accountId + " context=" + contextSource + " endpoints=" + endpoints
        + " types=" + countByType.size() + " hinted=" + (scope.hint != null) + " durationMs=" + (System.currentTimeMillis() - startedAt));
    return response.build();
  }

  public ThreatSeverityWiseCountResponse getSeverityWiseCount(
    String accountId, ThreatSeverityWiseCountRequest req, String contextSource) {
    return getSeverityWiseCount(accountId, req, contextSource, null, null);
  }

  public ThreatSeverityWiseCountResponse getSeverityWiseCount(
    String accountId, ThreatSeverityWiseCountRequest req, String contextSource, String skillEvalMode, String configEvalMode) {

    List<ThreatSeverityWiseCountResponse.SeverityCount> categoryWiseCounts = new ArrayList<>();

    String[] severities = { "CRITICAL", "HIGH", "MEDIUM", "LOW" };

    // Build match document
    Document match = new Document()
        .append("detectedAt", new Document("$gte", req.getStartTs())
            .append("$lte", req.getEndTs()))
        .append("severity", new Document("$in", Arrays.asList(severities)));

    if (!req.getLatestAttackList().isEmpty()) {
        match.append("filterId", new Document("$in", req.getLatestAttackList()));
    }

    if (req.getStatus() != null && !req.getStatus().isEmpty()) {
        match.append("status", req.getStatus());
    }

      // Apply simple context filter (only for ENDPOINT and AGENTIC)
      Document contextFilter = ThreatUtils.buildSimpleContextFilter(contextSource, accountId);
      if (!contextFilter.isEmpty()) {
          match.putAll(contextFilter);
      }
      match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));
      List<Document> evaluationModeConditions = ThreatUtils.evaluationModeConditions(contextSource, skillEvalMode, configEvalMode);
      if (!evaluationModeConditions.isEmpty()) {
          match.append("$and", evaluationModeConditions);
      }

      List<Document> pipeline = new ArrayList<>();
      Document hint = req.hasHostScope() ? null : ThreatUtils.coverIndexHint(accountId, match);
      pipeline.add(new Document("$match", match));
      ThreatUtils.addHostScope(pipeline, req.hasHostScope() ? ThreatUtils.hostScopeMatch(req.getHostScope()) : null);
      // The dedupe only collapses /config/ events; with those excluded it is a sort+group over every event for nothing.
      if (!"exclude".equalsIgnoreCase(configEvalMode)) {
          pipeline.addAll(ThreatUtils.configScanDedupeStages(pipeline, contextSource));
      }
      pipeline.add(new Document("$group", new Document("_id", "$severity")
          .append("count", new Document("$sum", 1))));

    Map<String, Integer> severityToCount = new HashMap<>();
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), hint)
        .maxTime(evaluationModeConditions.isEmpty() ? 0 : ThreatUtils.REGEX_MAX_TIME_MS, java.util.concurrent.TimeUnit.MILLISECONDS).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        severityToCount.put(doc.getString("_id"), doc.getInteger("count", 0));
      }
    } catch (MongoExecutionTimeoutException e) {
      new LoggerMaker(ThreatApiService.class, LoggerMaker.LogDb.THREAT_DETECTION).errorAndAddToDb("Severity counts exceeded " + ThreatUtils.REGEX_MAX_TIME_MS + "ms, returning none: " + e.getMessage(), LoggerMaker.LogDb.THREAT_DETECTION);
    }

    for (String severity : severities) {
      Integer count = severityToCount.get(severity);
      if (count != null && count > 0) {
        categoryWiseCounts.add(
            ThreatSeverityWiseCountResponse.SeverityCount.newBuilder()
                .setSeverity(severity)
                .setCount(count)
                .build());
      }
    }

    return ThreatSeverityWiseCountResponse.newBuilder()
        .addAllCategoryWiseCounts(categoryWiseCounts)
        .build();
  }

}
