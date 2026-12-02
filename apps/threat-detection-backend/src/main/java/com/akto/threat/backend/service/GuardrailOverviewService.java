package com.akto.threat.backend.service;

import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailActionCountsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailActionCountsResponse.ActionCounts;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailActionCountsResponse.DayCounts;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailHostPolicyCountsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailPolicyCountsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailTriageTimeResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.GuardrailOverviewRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.HostScope;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListMaliciousRequestsResponse;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.dto.threat_detection_backend.MaliciousEventDto.CaseActivity;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.akto.threat.backend.utils.ThreatUtils;
import com.akto.util.ThreatDetectionConstants;
import com.mongodb.client.MongoCursor;
import org.bson.Document;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

// Aggregations behind the Guardrail overview page. Each panel filters with the violations list's own
// query builder, so its numbers match the list it links to.
public class GuardrailOverviewService {

  private static final long DAY_SECONDS = 86400L;
  // Never build more day buckets than a year of data, whatever range the caller sends.
  private static final int MAX_DAYS = 366;
  private static final int DEFAULT_PAGE = 20;
  private static final int MAX_PAGE = 200;
  // Host and policy pairs kept for the heatmap, most events first; the long tail is dropped.
  private static final int MAX_HOST_POLICY_ROWS = 10000;
  // Triaged events the median is taken over.
  private static final int MAX_TRIAGE_SAMPLE = 100000;
  private static final int MAX_OVERVIEW_GROUPS = 100000;
  private static final long STALE_EXACT_WINDOW_SECONDS = 600L;
  private static final String ATLAS_OVERVIEW_INDEX = "idx_atlas_overview_v1";
  private static final String CONFIG_ENDPOINT_SEGMENT = "/config/";
  private static final long OVERVIEW_MAX_TIME_MS = 30_000L;
  private static final String DETAIL_DAY = "detailDay";
  private static final String DETAIL_DECISION = "detailDecision";
  private static final String DETAIL_EXACT_TIME = "exactDetectedAt";
  private static final String BEHAVIOUR_BLOCK = "block";
  private static final String BEHAVIOUR_APPROVAL = "approval";

  private static final String BLOCKED = "blocked";
  private static final String ALERTED = "alerted";
  private static final String FLAGGED = "flagged";
  // Counts of an action list are kept in this order: blocked, alerted, flagged.
  private static final int ACTIONS = 3;

  private final MaliciousEventDao maliciousEventDao;
  private final MaliciousEventService maliciousEventService;

  public GuardrailOverviewService(MaliciousEventDao maliciousEventDao, MaliciousEventService maliciousEventService) {
    this.maliciousEventDao = maliciousEventDao;
    this.maliciousEventService = maliciousEventService;
  }

  public Document fetchAtlasEventGroups(String accountId, ListMaliciousRequestsRequest.Filter filter, String contextSource, boolean detailed, boolean includeBehaviour,
      long periodStart, long staleBefore) {
    Document match = maliciousEventService.buildListFilterQuery(accountId, filter, contextSource);
    Document hint = overviewHint(accountId, contextSource, detailed ? ATLAS_OVERVIEW_INDEX : ThreatUtils.EVAL_TYPE_COVER_INDEX);
    boolean covered = hint != null;
    Document key = new Document();
    for (String field : Arrays.asList("host", "actor", "filterId", "latestApiEndpoint", "detectedAt", "severity", "status")) {
      key.append(field, "$" + field);
    }
    if (detailed) {
      key.append("caseOwner", "$caseOwner").append("firstTriagedAt", "$firstTriagedAt");
      if (includeBehaviour) {
        key.append("behaviour", behaviourKey(covered));
      }
      key.append("ticketed", ticketedExpr());
    }
    if (periodStart > 0) {
      bucketEventTime(key, detailed, periodStart, staleBefore);
    }
    List<Document> groups = new ArrayList<>();
    if (detailed && includeBehaviour && covered) {
      Document saved = new Document("$and", Arrays.asList(match, new Document("overviewBehaviour", new Document("$type", "string"))));
      appendAtlasEventGroups(accountId, saved, key, hint, groups);
      Document legacy = new Document("$and", Arrays.asList(match, new Document("overviewBehaviour", new Document("$not", new Document("$gte", "")))));
      appendAtlasEventGroups(accountId, legacy, new Document(key).append("behaviour", behaviourExpr()), hint, groups);
    } else {
      appendAtlasEventGroups(accountId, match, key, hint, groups);
    }
    return new Document("groups", groups);
  }

  public Document fetchAtlasOverviewSummary(String accountId, ListMaliciousRequestsRequest.Filter filter, String contextSource,
      boolean includeBehaviour, long periodStart, long staleBefore) {
    Document match = maliciousEventService.buildListFilterQuery(accountId, filter, contextSource);
    Document hint = overviewHint(accountId, contextSource, ATLAS_OVERVIEW_INDEX);
    Document evalTypeHint = hint == null ? null : ThreatUtils.evalTypeIndexHint(accountId);
    boolean byEvalType = evalTypeHint != null;
    Document config = configUrlExpr();
    Document key = new Document();
    for (String field : Arrays.asList("host", "actor", "filterId", "severity", "status", "caseOwner")) {
      key.append(field, "$" + field);
    }
    key.append("ticketed", ticketedExpr());
    List<Object> exactTime = new ArrayList<>();
    if (!byEvalType) {
      key.append("latestApiEndpoint", new Document("$cond", Arrays.asList(new Document("$or", Arrays.asList(config, skillUrlExpr())), "$latestApiEndpoint", null)))
          .append("firstTriagedAt", new Document("$cond", Arrays.asList(config, "$firstTriagedAt", null)));
      exactTime.add(config);
    }
    if (staleBefore > 0) {
      exactTime.add(new Document("$and", Arrays.asList(new Document("$gte", Arrays.asList("$detectedAt", staleBefore)),
          new Document("$lt", Arrays.asList("$detectedAt", staleBefore + STALE_EXACT_WINDOW_SECONDS)))));
    }
    Document bucket = new Document("current", new Document("$gte", Arrays.asList("$detectedAt", periodStart)))
        .append("stale", new Document("$lt", Arrays.asList("$detectedAt", staleBefore)));
    key.append("detectedAt", exactTime.isEmpty() ? bucket : new Document("$cond", Arrays.asList(new Document("$or", exactTime), "$detectedAt", bucket)));

    Map<Document, long[]> groups = new LinkedHashMap<>();
    Map<String, Long> decisions = new LinkedHashMap<>();
    if (!includeBehaviour) {
      collectGroups(accountId, match, key, hint, groups);
    } else if (hint != null) {
      Document saved = new Document("$and", Arrays.asList(match, new Document("overviewBehaviour", new Document("$type", "string"))));
      collectGroups(accountId, saved, new Document(key).append("behaviour", behaviourKey(true)), hint, groups);
      appendDecisions(accountId, saved, behaviourKey(true), hint, periodStart, !byEvalType, decisions);
      Document legacy = new Document("$and", Arrays.asList(match, new Document("overviewBehaviour", new Document("$not", new Document("$gte", "")))));
      collectGroups(accountId, legacy, new Document(key).append("behaviour", behaviourExpr()), hint, groups);
      appendDecisions(accountId, legacy, behaviourExpr(), hint, periodStart, !byEvalType, decisions);
    } else {
      collectGroups(accountId, match, new Document(key).append("behaviour", behaviourKey(false)), null, groups);
      appendDecisions(accountId, match, behaviourKey(false), null, periodStart, true, decisions);
    }

    Map<Document, long[]> details = new LinkedHashMap<>();
    List<Long> configRawWaits = new ArrayList<>();
    if (byEvalType) {
      Document special = new Document("$and", Arrays.asList(match, new Document(MaliciousEventDto.EVAL_TYPE,
          new Document("$in", Arrays.asList(MaliciousEventDto.EVAL_TYPE_CONFIG, MaliciousEventDto.EVAL_TYPE_SKILL)))));
      Document isConfig = new Document("$eq", Arrays.asList("$" + MaliciousEventDto.EVAL_TYPE, MaliciousEventDto.EVAL_TYPE_CONFIG));
      List<String> baseFields = new ArrayList<>(key.keySet());
      if (includeBehaviour) baseFields.add("behaviour");
      Document specialKey = new Document(key);
      if (includeBehaviour) {
        specialKey.append("behaviour", behaviourKey(false))
            .append(DETAIL_DAY, new Document("$cond", Arrays.asList(isConfig, dayExpr(), null)))
            .append(DETAIL_DECISION, decisionExpr(behaviourKey(false)));
      }
      specialKey.append(MaliciousEventDto.EVAL_TYPE, "$" + MaliciousEventDto.EVAL_TYPE)
          .append("latestApiEndpoint", "$latestApiEndpoint")
          .append("firstTriagedAt", new Document("$cond", Arrays.asList(isConfig, "$firstTriagedAt", null)))
          .append(DETAIL_EXACT_TIME, new Document("$cond", Arrays.asList(isConfig, "$detectedAt", null)));
      forEachGroup(accountId, special, specialKey, evalTypeHint, row -> {
        Document id = row.get("_id", Document.class);
        long count = ((Number) row.get("count")).longValue();
        Document base = groupKey(id, baseFields);
        long[] main = groups.get(base);
        if (main != null) main[0] -= Math.min(main[0], count);
        Document detail = new Document(base).append("latestApiEndpoint", id.get("latestApiEndpoint")).append("firstTriagedAt", id.get("firstTriagedAt"));
        Number exact = (Number) id.get(DETAIL_EXACT_TIME);
        if (exact != null) detail.put("detectedAt", exact.longValue());
        addGroup(details, detail, count, ((Number) row.get("firstDetectedAt")).longValue());
        if (exact == null || exact.longValue() < periodStart) return;
        if (includeBehaviour) {
          decisions.computeIfPresent(((Number) id.get(DETAIL_DAY)).longValue() + "|" + id.getString(DETAIL_DECISION), (k, v) -> v > count ? v - count : null);
        }
        Number firstTriagedAt = (Number) id.get("firstTriagedAt");
        if (firstTriagedAt != null && firstTriagedAt.longValue() > 0 && firstTriagedAt.longValue() >= exact.longValue()) {
          for (long i = 0; i < count; i++) configRawWaits.add(firstTriagedAt.longValue() - exact.longValue());
        }
      });
    }

    List<Document> rows = new ArrayList<>();
    for (Map<Document, long[]> source : Arrays.asList(groups, details)) {
      for (Map.Entry<Document, long[]> entry : source.entrySet()) {
        if (entry.getValue()[0] <= 0) continue;
        Document row = new Document(entry.getKey()).append("count", entry.getValue()[0]);
        if (!(row.get("detectedAt") instanceof Number) || source == groups) row.put("detectedAt", entry.getValue()[1]);
        rows.add(row);
      }
    }
    Document result = new Document("groups", rows);
    if (!includeBehaviour) {
      return result.append("medianTriageSeconds", medianTriageSeconds(accountId, match, hint, periodStart, rows, !byEvalType, configRawWaits));
    }
    List<Document> decisionRows = new ArrayList<>();
    for (Map.Entry<String, Long> entry : decisions.entrySet()) {
      String[] dayAndDecision = entry.getKey().split("\\|", 2);
      decisionRows.add(new Document("day", Long.parseLong(dayAndDecision[0])).append("decision", dayAndDecision[1]).append("count", entry.getValue()));
    }
    return result.append("decisions", decisionRows);
  }

  private static Document dayExpr() {
    return new Document("$subtract", Arrays.asList("$detectedAt", new Document("$mod", Arrays.asList("$detectedAt", DAY_SECONDS))));
  }

  private static Document decisionExpr(Document behaviour) {
    Document lower = new Document("$toLower", behaviour);
    return new Document("$switch", new Document("branches", Arrays.asList(
        new Document("case", new Document("$eq", Arrays.asList(lower, BEHAVIOUR_BLOCK))).append("then", BLOCKED),
        new Document("case", new Document("$eq", Arrays.asList(lower, BEHAVIOUR_APPROVAL))).append("then", BEHAVIOUR_APPROVAL)))
        .append("default", ALERTED));
  }

  private void appendDecisions(String accountId, Document match, Document behaviour, Document hint, long periodStart, boolean excludeConfigUrl,
      Map<String, Long> decisions) {
    Document decision = decisionExpr(behaviour);
    Document current = new Document("$and", Arrays.asList(match, new Document("detectedAt", new Document("$gte", periodStart))));
    List<Document> pipeline = Arrays.asList(new Document("$match", current),
        new Document("$group", new Document("_id", new Document("day", dayExpr()).append("decision",
            excludeConfigUrl ? new Document("$cond", Arrays.asList(configUrlExpr(), null, decision)) : decision))
            .append("count", new Document("$sum", 1))));
    try (MongoCursor<Document> cursor = overviewCursor(accountId, pipeline, hint)) {
      while (cursor.hasNext()) {
        Document row = cursor.next();
        Document id = row.get("_id", Document.class);
        if (id.getString("decision") == null) continue;
        decisions.merge(((Number) id.get("day")).longValue() + "|" + id.getString("decision"), ((Number) row.get("count")).longValue(), Long::sum);
      }
    }
  }

  private Long medianTriageSeconds(String accountId, Document match, Document hint, long periodStart, List<Document> groups, boolean excludeConfigUrl,
      List<Long> removedWaits) {
    List<Long> configWaits = configTriageWaits(groups, periodStart);
    Collections.sort(configWaits);
    Collections.sort(removedWaits);
    Document triaged = new Document("$and", Arrays.asList(match, new Document("detectedAt", new Document("$gte", periodStart)),
        new Document("firstTriagedAt", new Document("$gt", 0))));
    Document project = new Document("_id", 0).append("wait", new Document("$subtract", Arrays.asList("$firstTriagedAt", "$detectedAt")));
    Document kept = new Document("wait", new Document("$gte", 0));
    if (excludeConfigUrl) {
      project.append("config", configUrlExpr());
      kept.append("config", false);
    }
    List<Document> waits = Arrays.asList(new Document("$match", triaged), new Document("$project", project), new Document("$match", kept));
    List<Document> countPipeline = new ArrayList<>(waits);
    countPipeline.add(new Document("$count", "n"));
    long counted = 0;
    try (MongoCursor<Document> cursor = overviewCursor(accountId, countPipeline, hint)) {
      if (cursor.hasNext()) counted = ((Number) cursor.next().get("n")).longValue();
    }
    long total = counted - removedWaits.size() + configWaits.size();
    if (total <= 0) return null;
    long lower = (total - 1) / 2;
    long upper = total / 2;
    long[] window = medianWindow(lower, upper, counted, removedWaits.size(), configWaits.size());
    List<Long> slice = new ArrayList<>();
    if (window[1] >= window[0]) {
      List<Document> slicePipeline = new ArrayList<>(waits);
      slicePipeline.add(new Document("$sort", new Document("wait", 1)));
      slicePipeline.add(new Document("$skip", window[0]));
      slicePipeline.add(new Document("$limit", window[1] - window[0] + 1));
      try (MongoCursor<Document> cursor = overviewCursor(accountId, slicePipeline, hint)) {
        while (cursor.hasNext()) slice.add(((Number) cursor.next().get("wait")).longValue());
      }
    }
    return Math.round(orderStatistic(lower, window[0], slice, removedWaits, configWaits) / 2.0
        + orderStatistic(upper, window[0], slice, removedWaits, configWaits) / 2.0);
  }

  static long[] medianWindow(long lower, long upper, long counted, int removed, int extra) {
    return new long[] {Math.max(0, lower - extra), Math.min(counted - 1, upper + removed + 1)};
  }

  static long orderStatistic(long rank, long skipped, List<Long> slice, List<Long> removed, List<Long> extra) {
    List<Long> candidates = new ArrayList<>(slice);
    for (Long value : extra) {
      if (skipped == 0 || slice.isEmpty() || value >= slice.get(0)) candidates.add(value);
    }
    Collections.sort(candidates);
    for (Long value : candidates) {
      if (skipped + countAtOrBelow(slice, value) - countAtOrBelow(removed, value) + countAtOrBelow(extra, value) > rank) return value;
    }
    throw new IllegalStateException("Median rank " + rank + " outside triage waits");
  }

  private static int countAtOrBelow(List<Long> sorted, long value) {
    int low = 0;
    int high = sorted.size();
    while (low < high) {
      int mid = (low + high) >>> 1;
      if (sorted.get(mid) <= value) low = mid + 1;
      else high = mid;
    }
    return low;
  }

  private static List<Long> configTriageWaits(List<Document> groups, long periodStart) {
    Map<String, Document> latest = new LinkedHashMap<>();
    for (Document row : groups) {
      String url = row.getString("latestApiEndpoint");
      long detectedAt = ((Number) row.get("detectedAt")).longValue();
      if (url == null || !url.contains(CONFIG_ENDPOINT_SEGMENT) || detectedAt < periodStart) continue;
      String key = row.getString("host") + "|" + row.getString("actor") + "|" + url;
      Document kept = latest.get(key);
      if (kept == null || detectedAt > ((Number) kept.get("detectedAt")).longValue()) latest.put(key, row);
    }
    List<Long> waits = new ArrayList<>();
    for (Document row : latest.values()) {
      Number firstTriagedAt = (Number) row.get("firstTriagedAt");
      long detectedAt = ((Number) row.get("detectedAt")).longValue();
      if (firstTriagedAt != null && firstTriagedAt.longValue() > 0 && firstTriagedAt.longValue() >= detectedAt) {
        waits.add(firstTriagedAt.longValue() - detectedAt);
      }
    }
    return waits;
  }

  private Document overviewHint(String accountId, String contextSource, String indexName) {
    if (!"ENDPOINT".equals(ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId).get("contextSource"))) return null;
    try (MongoCursor<Document> indexes = maliciousEventDao.getCollection(accountId).listIndexes().iterator()) {
      while (indexes.hasNext()) {
        Document index = indexes.next();
        if (indexName.equals(index.getString("name"))) return index.get("key", Document.class);
      }
    }
    return null;
  }

  private static Document behaviourKey(boolean covered) {
    return covered ? new Document("$ifNull", Arrays.asList("$overviewBehaviour", ""))
        : new Document("$cond", Arrays.asList(new Document("$eq", Arrays.asList(new Document("$type", "$overviewBehaviour"), "string")), "$overviewBehaviour", behaviourExpr()));
  }

  private static Document ticketedExpr() {
    return new Document("$ne", Arrays.asList(new Document("$ifNull", Arrays.asList("$jiraTicketUrl", "")), ""));
  }

  private static Document configUrlExpr() {
    return new Document("$gte", Arrays.asList(new Document("$indexOfCP", Arrays.asList(new Document("$ifNull", Arrays.asList("$latestApiEndpoint", "")), CONFIG_ENDPOINT_SEGMENT)), 0));
  }

  private static Document skillUrlExpr() {
    return new Document("$eq", Arrays.asList(new Document("$indexOfCP", Arrays.asList(new Document("$ifNull", Arrays.asList("$latestApiEndpoint", "")), "/skills/")), 0));
  }

  private static void bucketEventTime(Document key, boolean detailed, long periodStart, long staleBefore) {
    Document config = configUrlExpr();
    key.put("latestApiEndpoint", new Document("$cond", Arrays.asList(new Document("$or", Arrays.asList(config, skillUrlExpr())), "$latestApiEndpoint", null)));
    List<Object> exactTime = new ArrayList<>(Collections.singletonList(config));
    if (detailed) {
      exactTime.add(new Document("$gt", Arrays.asList(new Document("$ifNull", Arrays.asList("$firstTriagedAt", 0)), 0)));
    }
    if (staleBefore > 0) {
      exactTime.add(new Document("$and", Arrays.asList(new Document("$gte", Arrays.asList("$detectedAt", staleBefore)),
          new Document("$lt", Arrays.asList("$detectedAt", staleBefore + STALE_EXACT_WINDOW_SECONDS)))));
    }
    Document bucket = new Document("day", new Document("$subtract", Arrays.asList("$detectedAt", new Document("$mod", Arrays.asList("$detectedAt", DAY_SECONDS)))))
        .append("current", new Document("$gte", Arrays.asList("$detectedAt", periodStart)))
        .append("stale", new Document("$lt", Arrays.asList("$detectedAt", staleBefore)));
    key.put("detectedAt", new Document("$cond", Arrays.asList(new Document("$or", exactTime), "$detectedAt", bucket)));
  }

  private void appendAtlasEventGroups(String accountId, Document match, Document key, Document hint, List<Document> groups) {
    forEachGroup(accountId, match, key, hint, row -> {
      if (groups.size() >= MAX_OVERVIEW_GROUPS) {
        throw new IllegalStateException("Atlas overview exceeded " + MAX_OVERVIEW_GROUPS + " groups");
      }
      groups.add(new Document(row.get("_id", Document.class)).append("detectedAt", row.get("firstDetectedAt")).append("count", row.get("count")));
    });
  }

  private void collectGroups(String accountId, Document match, Document key, Document hint, Map<Document, long[]> groups) {
    List<String> fields = new ArrayList<>(key.keySet());
    forEachGroup(accountId, match, key, hint, row -> addGroup(groups, groupKey(row.get("_id", Document.class), fields), ((Number) row.get("count")).longValue(),
        ((Number) row.get("firstDetectedAt")).longValue()));
  }

  private static Document groupKey(Document id, List<String> fields) {
    Document key = new Document();
    for (String field : fields) key.append(field, id.get(field));
    return key;
  }

  private static void addGroup(Map<Document, long[]> groups, Document key, long count, long firstDetectedAt) {
    long[] group = groups.get(key);
    if (group == null) {
      if (groups.size() >= MAX_OVERVIEW_GROUPS) {
        throw new IllegalStateException("Atlas overview exceeded " + MAX_OVERVIEW_GROUPS + " groups");
      }
      groups.put(key, new long[] {count, firstDetectedAt});
      return;
    }
    group[0] += count;
    group[1] = Math.min(group[1], firstDetectedAt);
  }

  private void forEachGroup(String accountId, Document match, Document key, Document hint, Consumer<Document> onRow) {
    List<Document> pipeline = Arrays.asList(new Document("$match", match),
        new Document("$group", new Document("_id", key).append("count", new Document("$sum", 1))
            .append("firstDetectedAt", new Document("$min", "$detectedAt"))));
    try (MongoCursor<Document> cursor = overviewCursor(accountId, pipeline, hint)) {
      while (cursor.hasNext()) {
        onRow.accept(cursor.next());
      }
    }
  }

  private MongoCursor<Document> overviewCursor(String accountId, List<Document> pipeline, Document hint) {
    return ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), hint)
        .allowDiskUse(true).maxTime(OVERVIEW_MAX_TIME_MS, java.util.concurrent.TimeUnit.MILLISECONDS).cursor();
  }

  // The filtered events of the request, as the violations list would match them.
  private Document eventsMatch(String accountId, GuardrailOverviewRequest request, String contextSource, Document hostScopeMatch) {
    Document match = maliciousEventService.buildListFilterQuery(accountId, request.getFilter(), contextSource);
    // Same partition the list's Active tab applies, so Atlas skill and config findings stay out.
    List<Document> partitions = ThreatUtils.evaluationModeConditions(contextSource, "exclude", "exclude");
    if (!partitions.isEmpty()) {
      List<Document> and = new ArrayList<>();
      and.add(match);
      and.addAll(partitions);
      match = new Document("$and", and);
    }
    ThreatUtils.andHostScope(match, hostScopeMatch);
    return match;
  }

  // Behaviour is written into the event metadata text, e.g. `behaviour: "block"` (the same text the
  // list's behaviour filter matches). Read once per event; anything but block / alert (warn, approval,
  // none recorded) counts as Flagged.
  private static Document behaviourExpr() {
    Document found = new Document("$regexFind", new Document("input", new Document("$ifNull", Arrays.asList("$metadata", "")))
        .append("regex", "behaviour\"?\\s*:\\s*\"([a-z_]+)\"").append("options", "i"));
    Document behaviour = new Document("$let", new Document("vars", new Document("m", found))
        .append("in", new Document("$arrayElemAt", Arrays.asList(new Document("$ifNull", Arrays.asList("$$m.captures", Collections.emptyList())), 0))));
    return new Document("$ifNull", Arrays.asList(behaviour, ""));
  }

  private static Document actionExpr() {
    return new Document("$let", new Document("vars", new Document("b", behaviourExpr()))
        .append("in", new Document("$switch", new Document("branches", Arrays.asList(
            new Document("case", new Document("$eq", Arrays.asList("$$b", "block"))).append("then", BLOCKED),
            new Document("case", new Document("$eq", Arrays.asList("$$b", "alert"))).append("then", ALERTED)))
            .append("default", FLAGGED))));
  }

  // Events per day and action over the filter's time range.
  public FetchGuardrailActionCountsResponse fetchActionCounts(
      String accountId, GuardrailOverviewRequest request, String contextSource, Document hostScopeMatch) {

    Document match = eventsMatch(accountId, request, contextSource, hostScopeMatch);
    // UTC day start, in seconds, by plain arithmetic on detectedAt.
    Document dayExpr = new Document("$subtract", Arrays.asList("$detectedAt", new Document("$mod", Arrays.asList("$detectedAt", DAY_SECONDS))));

    List<Document> pipeline = Arrays.asList(
        new Document("$match", match),
        new Document("$group", new Document("_id", new Document("day", dayExpr).append("action", actionExpr()))
            .append("count", new Document("$sum", 1))));

    Map<Long, long[]> byDay = new HashMap<>();
    forEachRow(accountId, pipeline, doc -> {
      Document id = (Document) doc.get("_id");
      Number day = (Number) id.get("day");
      if (day == null) return;
      long[] counts = byDay.computeIfAbsent(day.longValue(), d -> new long[ACTIONS]);
      counts[actionIndex(id.getString("action"))] += ((Number) doc.get("count")).longValue();
    });

    return buildActionCounts(byDay, request);
  }

  private static int pageSkip(GuardrailOverviewRequest request) {
    return request.hasSkip() ? request.getSkip() : 0;
  }

  private static int pageSize(GuardrailOverviewRequest request) {
    int limit = request.hasLimit() ? request.getLimit() : 0;
    return limit <= 0 ? DEFAULT_PAGE : Math.min(limit, MAX_PAGE);
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }

  // Runs the pipeline over the account's events and hands each result row on, as the cursor yields it.
  private void forEachRow(String accountId, List<Document> pipeline, Consumer<Document> onRow) {
    forEachRow(accountId, pipeline, null, onRow);
  }

  private void forEachRow(String accountId, List<Document> pipeline, Document hint, Consumer<Document> onRow) {
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), hint).cursor()) {
      while (cursor.hasNext()) {
        onRow.accept(cursor.next());
      }
    }
  }

  // Policies ranked by their number of events, one page of them plus how many there are.
  public FetchGuardrailPolicyCountsResponse fetchPolicyCounts(
      String accountId, GuardrailOverviewRequest request, String contextSource, Document hostScopeMatch) {

    List<Document> pipeline = Arrays.asList(
        new Document("$match", eventsMatch(accountId, request, contextSource, hostScopeMatch)),
        new Document("$group", new Document("_id", "$filterId").append("count", new Document("$sum", 1))),
        new Document("$sort", new Document("count", -1).append("_id", 1)),
        new Document("$facet", new Document("page", Arrays.asList(
                new Document("$skip", pageSkip(request)), new Document("$limit", pageSize(request))))
            .append("total", Collections.singletonList(new Document("$count", "n")))));

    FetchGuardrailPolicyCountsResponse.Builder resp = FetchGuardrailPolicyCountsResponse.newBuilder();
    // The $facet gives one row: the page and the total.
    forEachRow(accountId, pipeline, doc -> {
      for (Document row : doc.getList("page", Document.class, Collections.emptyList())) {
        resp.addPolicies(FetchGuardrailPolicyCountsResponse.PolicyCount.newBuilder()
            .setPolicy(orEmpty(row.getString("_id"))).setCount(((Number) row.get("count")).intValue()));
      }
      List<Document> total = doc.getList("total", Document.class, Collections.emptyList());
      resp.setTotal(total.isEmpty() ? 0 : ((Number) total.get(0).get("n")).intValue());
    });
    return resp.build();
  }

  // Events per host and policy. A host is not an agent: the dashboard knows which collection a host
  // belongs to, so it does the grouping into agents and the paging over them.
  public FetchGuardrailHostPolicyCountsResponse fetchHostPolicyCounts(
      String accountId, GuardrailOverviewRequest request, String contextSource, Document hostScopeMatch) {

    List<Document> pipeline = Arrays.asList(
        new Document("$match", eventsMatch(accountId, request, contextSource, hostScopeMatch)),
        new Document("$group", new Document("_id", new Document("host", "$host").append("policy", "$filterId"))
            .append("count", new Document("$sum", 1))),
        new Document("$sort", new Document("count", -1)),
        new Document("$limit", MAX_HOST_POLICY_ROWS));

    FetchGuardrailHostPolicyCountsResponse.Builder resp = FetchGuardrailHostPolicyCountsResponse.newBuilder();
    forEachRow(accountId, pipeline, doc -> {
      Document id = (Document) doc.get("_id");
      resp.addRows(FetchGuardrailHostPolicyCountsResponse.HostPolicyCount.newBuilder()
          .setHost(orEmpty(id.getString("host"))).setPolicy(orEmpty(id.getString("policy")))
          .setCount(((Number) doc.get("count")).intValue()));
    });
    return resp.build();
  }

  // Median time from detection to the first status or owner change of the case, over the triaged events.
  public FetchGuardrailTriageTimeResponse fetchTriageTime(
      String accountId, GuardrailOverviewRequest request, String contextSource, Document hostScopeMatch) {

    List<String> pickedUp = Arrays.asList(CaseActivity.ACTIVITY_TYPE_STATUS, CaseActivity.ACTIVITY_TYPE_OWNER);
    Document hasTriage = new Document("caseTimeline",
        new Document("$elemMatch", new Document(CaseActivity.ACTIVITY_TYPE, new Document("$in", pickedUp))));
    Document pickedUpEntries = new Document("$filter", new Document("input", "$caseTimeline").append("as", "c")
        .append("cond", new Document("$in", Arrays.asList("$$c." + CaseActivity.ACTIVITY_TYPE, pickedUp))));
    Document firstPickup = new Document("$min", new Document("$map", new Document("input", pickedUpEntries)
        .append("as", "c").append("in", "$$c." + CaseActivity.TIMESTAMP)));

    List<Document> pipeline = Arrays.asList(
        new Document("$match", new Document("$and", Arrays.asList(
            eventsMatch(accountId, request, contextSource, hostScopeMatch), hasTriage))),
        new Document("$project", new Document("elapsed", new Document("$subtract", Arrays.asList(firstPickup, "$detectedAt")))),
        new Document("$match", new Document("elapsed", new Document("$gte", 0))),
        new Document("$limit", MAX_TRIAGE_SAMPLE),
        new Document("$group", new Document("_id", null).append("elapsed", new Document("$push", "$elapsed"))));

    List<Long> elapsed = new ArrayList<>();
    // The last $group gives one row holding every elapsed time.
    forEachRow(accountId, pipeline, ThreatUtils.caseTimelineIndexHint(accountId), doc -> {
      for (Number n : doc.getList("elapsed", Number.class, Collections.emptyList())) {
        elapsed.add(n.longValue());
      }
    });
    Collections.sort(elapsed);
    int size = elapsed.size();
    long median = size == 0 ? 0 : (elapsed.get((size - 1) / 2) + elapsed.get(size / 2)) / 2;
    return FetchGuardrailTriageTimeResponse.newBuilder().setMedianSeconds((int) median).setTriaged(size).build();
  }

  // The active events, worst severity first, one page of them: the cases nobody has picked up yet. It is
  // the violations list's own query (Active tab), so grouping, ordering and the total behave as they do
  // there. The host scope replaces any host filter of the caller, so a limited user can never widen their
  // view with one.
  public ListMaliciousRequestsResponse fetchNeedsAttention(
      String accountId, GuardrailOverviewRequest request, String contextSource) {

    ListMaliciousRequestsRequest.Filter.Builder filter = request.getFilter().toBuilder()
        .setStatusFilter(ThreatDetectionConstants.ACTIVE)
        .setSortBySeverity(true);
    if (request.hasHostScope()) {
      HostScope scope = request.getHostScope();
      if (scope.getHostsCount() == 0 && scope.getLooseHostKeysCount() == 0 && scope.getClaudeDeviceIdsCount() == 0) {
        return ListMaliciousRequestsResponse.getDefaultInstance();
      }
      filter.clearHosts().clearLooseHostKeys().clearClaudeDeviceIds().clearMatchClaudeConfig()
          .addAllHosts(scope.getHostsList())
          .addAllLooseHostKeys(scope.getLooseHostKeysList())
          .addAllClaudeDeviceIds(scope.getClaudeDeviceIdsList());
    }
    ListMaliciousRequestsRequest list = ListMaliciousRequestsRequest.newBuilder()
        .setSkip(pageSkip(request))
        .setLimit(pageSize(request))
        .setFilter(filter)
        .build();
    return maliciousEventService.listMaliciousRequests(accountId, list, contextSource, "exclude", "exclude");
  }

  private static int actionIndex(String action) {
    switch (action) {
      case BLOCKED: return 0;
      case ALERTED: return 1;
      default: return 2;
    }
  }

  private static ActionCounts toActionCounts(long[] c) {
    return ActionCounts.newBuilder().setBlocked((int) c[0]).setAlerted((int) c[1]).setFlagged((int) c[2]).build();
  }

  // One entry per day of the range, so a chart gets a continuous series. The total covers every event.
  private static FetchGuardrailActionCountsResponse buildActionCounts(Map<Long, long[]> byDay, GuardrailOverviewRequest request) {
    long[] total = new long[ACTIONS];
    for (long[] counts : byDay.values()) {
      for (int i = 0; i < ACTIONS; i++) total[i] += counts[i];
    }

    long start = request.getFilter().getDetectedAtTimeRange().getStart();
    long end = request.getFilter().getDetectedAtTimeRange().getEnd();
    FetchGuardrailActionCountsResponse.Builder resp = FetchGuardrailActionCountsResponse.newBuilder().setTotal(toActionCounts(total));
    if (byDay.isEmpty() && (start <= 0 || end <= 0)) {
      return resp.build();
    }
    long lastDay = end > 0 ? end - (end % DAY_SECONDS) : Collections.max(byDay.keySet());
    // "All time" ends a year ahead. Counted back from a day that far out, the window would hold no events, so it stops today.
    long now = System.currentTimeMillis() / 1000;
    lastDay = Math.min(lastDay, now - (now % DAY_SECONDS));
    long firstDay = start > 0 ? start - (start % DAY_SECONDS) : Collections.min(byDay.keySet());
    firstDay = Math.max(firstDay, lastDay - (MAX_DAYS - 1) * DAY_SECONDS);

    for (long day = firstDay; day <= lastDay; day += DAY_SECONDS) {
      resp.addDays(DayCounts.newBuilder().setTs((int) day).setCounts(toActionCounts(byDay.getOrDefault(day, new long[ACTIONS]))).build());
    }
    return resp.build();
  }
}
