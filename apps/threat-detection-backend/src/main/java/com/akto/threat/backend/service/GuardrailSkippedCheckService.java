package com.akto.threat.backend.service;

import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchGuardrailSkippedChecksResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.GuardrailOverviewRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.TimeRangeFilter;
import com.akto.proto.generated.threat_detection.service.malicious_alert_service.v1.RecordSkippedChecksRequest;
import com.akto.proto.generated.threat_detection.service.malicious_alert_service.v1.RecordSkippedChecksRequest.SkippedCheck;
import com.akto.threat.backend.dao.GuardrailSkippedCheckDao;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.WriteModel;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class GuardrailSkippedCheckService {

  private static final LoggerMaker logger = new LoggerMaker(GuardrailSkippedCheckService.class, LogDb.THREAT_DETECTION);

  private static final int MAX_CHECKS_PER_REQUEST = 1000;
  private static final int MAX_INSTANCE_ID = 128;
  private static final int MAX_POLICY = 256;
  private static final int MAX_RULE = 128;
  private static final int MAX_CONTEXT_SOURCE = 32;
  private static final long HOUR_SECONDS = 3600L;
  private static final long RETENTION_SECONDS = TimeUnit.DAYS.toSeconds(90);
  private static final int DEFAULT_PAGE = 20;
  private static final int MAX_PAGE = 200;
  private static final long MAX_TIME_MS = 30_000L;
  private static final String OTHER_REASON = "other";
  private static final Set<String> REASONS = new HashSet<>(Arrays.asList(
      "scanner_error", "scanner_overloaded", "capacity_limit", "deadline", "model_error", "invalid_model_response"));

  private final GuardrailSkippedCheckDao dao;

  public GuardrailSkippedCheckService(GuardrailSkippedCheckDao dao) {
    this.dao = dao;
  }

  public static boolean isValid(RecordSkippedChecksRequest request) {
    return StringUtils.isNotBlank(request.getInstanceId())
        && request.getInstanceId().length() <= MAX_INSTANCE_ID
        && request.getChecksCount() <= MAX_CHECKS_PER_REQUEST;
  }

  // Safe to repeat: each sender's count for an hour only ever moves up to the value it sends.
  public void record(String accountId, RecordSkippedChecksRequest request) {
    long start = System.currentTimeMillis();
    long now = start / 1000;
    Map<String, Document> rows = new LinkedHashMap<>();
    int dropped = 0;
    for (SkippedCheck check : request.getChecksList()) {
      Document row = toRow(request.getInstanceId(), check, now);
      if (row == null) {
        dropped++;
        continue;
      }
      // Two checks of one request that end up as the same row are added together.
      rows.merge(row.getString(GuardrailSkippedCheckDao.ID), row, (a, b) -> a.append(
          GuardrailSkippedCheckDao.COUNT, a.getLong(GuardrailSkippedCheckDao.COUNT) + b.getLong(GuardrailSkippedCheckDao.COUNT)));
    }

    if (!rows.isEmpty()) {
      List<WriteModel<Document>> writes = new ArrayList<>();
      for (Document row : rows.values()) {
        writes.add(upsert(row));
      }
      try {
        dao.createIndicesIfAbsent(accountId);
        dao.getCollection(accountId).bulkWrite(writes, new BulkWriteOptions().ordered(false));
      } catch (RuntimeException e) {
        logger.errorAndAddToDb(e, "[SkippedChecks] write failed, account " + accountId + " rows " + rows.size());
        throw e;
      }
    }
    // Written after the counts, so a failed write never looks like a healthy report.
    dao.getCollection(accountId).updateOne(
        Filters.eq(GuardrailSkippedCheckDao.ID, GuardrailSkippedCheckDao.LAST_REPORT_ID),
        Updates.max(GuardrailSkippedCheckDao.REPORTED_AT, now),
        new UpdateOptions().upsert(true));
    // Every sender reports each minute, mostly with nothing, so only the others are logged.
    if (request.getChecksCount() > 0) {
      logger.infoAndAddToDb("[SkippedChecks] recorded, account " + accountId + " rows " + rows.size()
          + " dropped " + dropped + " durationMs " + (System.currentTimeMillis() - start));
    }
  }

  // Null for a check that says nothing: nothing skipped, no policy or rule, or an hour outside what is kept.
  private static Document toRow(String instanceId, SkippedCheck check, long now) {
    long hour = hourStart(Integer.toUnsignedLong(check.getHourStart()));
    long count = Integer.toUnsignedLong(check.getCount());
    String policy = StringUtils.left(check.getPolicy(), MAX_POLICY);
    String rule = StringUtils.left(check.getRule(), MAX_RULE);
    if (count == 0 || (policy.isEmpty() && rule.isEmpty()) || hour < now - RETENTION_SECONDS || hour > now + HOUR_SECONDS) {
      return null;
    }
    String contextSource = StringUtils.left(
        StringUtils.defaultIfBlank(check.getContextSource(), CONTEXT_SOURCE.API.name()), MAX_CONTEXT_SOURCE).toUpperCase();
    String reason = REASONS.contains(check.getReason()) ? check.getReason() : OTHER_REASON;
    String id = DigestUtils.sha256Hex(String.join("\u0000", instanceId, String.valueOf(hour), contextSource, policy, rule, reason));

    return new Document(GuardrailSkippedCheckDao.ID, id)
        .append(GuardrailSkippedCheckDao.HOUR_START, hour)
        .append(GuardrailSkippedCheckDao.CONTEXT_SOURCE, contextSource)
        .append(GuardrailSkippedCheckDao.POLICY, policy)
        .append(GuardrailSkippedCheckDao.RULE, rule)
        .append(GuardrailSkippedCheckDao.REASON, reason)
        .append(GuardrailSkippedCheckDao.COUNT, count);
  }

  private static WriteModel<Document> upsert(Document row) {
    long hour = row.getLong(GuardrailSkippedCheckDao.HOUR_START);
    return new UpdateOneModel<>(
        Filters.eq(GuardrailSkippedCheckDao.ID, row.getString(GuardrailSkippedCheckDao.ID)),
        Updates.combine(
            Updates.setOnInsert(GuardrailSkippedCheckDao.HOUR_START, hour),
            Updates.setOnInsert(GuardrailSkippedCheckDao.CONTEXT_SOURCE, row.getString(GuardrailSkippedCheckDao.CONTEXT_SOURCE)),
            Updates.setOnInsert(GuardrailSkippedCheckDao.POLICY, row.getString(GuardrailSkippedCheckDao.POLICY)),
            Updates.setOnInsert(GuardrailSkippedCheckDao.RULE, row.getString(GuardrailSkippedCheckDao.RULE)),
            Updates.setOnInsert(GuardrailSkippedCheckDao.REASON, row.getString(GuardrailSkippedCheckDao.REASON)),
            Updates.setOnInsert(GuardrailSkippedCheckDao.EXPIRE_AT, new Date(TimeUnit.SECONDS.toMillis(hour + RETENTION_SECONDS))),
            Updates.max(GuardrailSkippedCheckDao.COUNT, row.getLong(GuardrailSkippedCheckDao.COUNT))),
        new UpdateOptions().upsert(true));
  }

  // Checks skipped in the range, per policy, rule and reason. A failed read throws, so it never looks
  // like "nothing was skipped".
  public FetchGuardrailSkippedChecksResponse fetch(
      String accountId, GuardrailOverviewRequest request, String contextSource, Document hostScopeMatch) {
    // Rows carry no host, so they cannot be narrowed to some agents. Refuse rather than answer account-wide.
    if (hostScopeMatch != null) {
      throw new IllegalArgumentException("Skipped checks cannot be scoped to hosts");
    }

    Document match = new Document(GuardrailSkippedCheckDao.CONTEXT_SOURCE, contextSource.toUpperCase());
    TimeRangeFilter range = request.getFilter().getDetectedAtTimeRange();
    Document hours = new Document("$gte", hourStart(range.getStart()));
    if (range.getEnd() > 0) {
      hours.append("$lte", (long) range.getEnd());
    }
    match.append(GuardrailSkippedCheckDao.HOUR_START, hours);

    int skip = request.hasSkip() ? request.getSkip() : 0;
    int limit = request.getLimit() <= 0 ? DEFAULT_PAGE : Math.min(request.getLimit(), MAX_PAGE);
    List<Document> pipeline = Arrays.asList(
        new Document("$match", match),
        new Document("$group", new Document("_id", new Document("policy", "$" + GuardrailSkippedCheckDao.POLICY)
                .append("rule", "$" + GuardrailSkippedCheckDao.RULE)
                .append("reason", "$" + GuardrailSkippedCheckDao.REASON))
            .append("count", new Document("$sum", "$" + GuardrailSkippedCheckDao.COUNT))
            .append("lastHour", new Document("$max", "$" + GuardrailSkippedCheckDao.HOUR_START))),
        new Document("$sort", new Document("count", -1).append("_id.policy", 1).append("_id.rule", 1).append("_id.reason", 1)),
        new Document("$facet", new Document("page", Arrays.asList(new Document("$skip", skip), new Document("$limit", limit)))
            .append("total", Collections.singletonList(new Document("$group", new Document("_id", null)
                .append("rows", new Document("$sum", 1))
                .append("checks", new Document("$sum", "$count")))))));

    FetchGuardrailSkippedChecksResponse.Builder response = FetchGuardrailSkippedChecksResponse.newBuilder();
    try (MongoCursor<Document> cursor =
        dao.getCollection(accountId).aggregate(pipeline).maxTime(MAX_TIME_MS, TimeUnit.MILLISECONDS).cursor()) {
      while (cursor.hasNext()) {
        Document result = cursor.next();
        for (Document row : result.getList("page", Document.class, Collections.emptyList())) {
          Document key = (Document) row.get("_id");
          response.addRows(FetchGuardrailSkippedChecksResponse.SkippedCheckCount.newBuilder()
              .setPolicy(key.getString("policy"))
              .setRule(key.getString("rule"))
              .setReason(key.getString("reason"))
              .setCount(((Number) row.get("count")).longValue())
              .setLastHour(((Number) row.get("lastHour")).intValue()));
        }
        for (Document total : result.getList("total", Document.class, Collections.emptyList())) {
          response.setTotalRows(((Number) total.get("rows")).intValue());
          response.setTotalChecks(((Number) total.get("checks")).longValue());
        }
      }
    }
    Document lastReport = dao.getCollection(accountId)
        .find(Filters.eq(GuardrailSkippedCheckDao.ID, GuardrailSkippedCheckDao.LAST_REPORT_ID))
        .maxTime(MAX_TIME_MS, TimeUnit.MILLISECONDS)
        .first();
    if (lastReport != null) {
      response.setLastReportedAt(((Number) lastReport.get(GuardrailSkippedCheckDao.REPORTED_AT)).intValue());
    }
    return response.build();
  }

  private static long hourStart(long epochSeconds) {
    return epochSeconds - (epochSeconds % HOUR_SECONDS);
  }
}
