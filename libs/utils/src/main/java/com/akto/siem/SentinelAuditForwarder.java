package com.akto.siem;

import static com.akto.dao.audit_logs.SentinelOutboxDao.AUDIT_DESTINATION;
import static com.akto.dao.audit_logs.SentinelOutboxDao.AUDIT_GENERATION;
import static com.akto.dao.audit_logs.SentinelOutboxDao.PENDING;
import static com.akto.dao.audit_logs.SentinelOutboxDao.SENT;
import static com.akto.dao.audit_logs.SentinelOutboxDao.configId;
import static com.akto.dao.audit_logs.SentinelOutboxDao.integrations;
import static com.akto.dao.audit_logs.SentinelOutboxDao.outbox;
import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;

import com.akto.dao.audit_logs.ApiAuditLogsDao;
import com.akto.dao.audit_logs.SentinelOutboxDao;
import com.akto.dao.context.Context;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.siem.SentinelLogsClient.SendResult;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.bson.Document;
import org.bson.conversions.Bson;

/** Drains dashboard audit events under the dashboard cron's Dibs lease. */
public final class SentinelAuditForwarder {
  private static final LoggerMaker logger = new LoggerMaker(SentinelAuditForwarder.class, LogDb.DASHBOARD);
  private static final String SENDING = "SENDING", FAILED = "FAILED";
  private static final int BATCH_SIZE = 200;
  private static final int MAX_ATTEMPTS = 3;
  private static final int MAX_BATCHES_PER_TICK = 25;
  private static final int PAUSE_SECONDS = 300;
  private static final Map<String, Integer> pausedUntil = new ConcurrentHashMap<>();

  private SentinelAuditForwarder() {}

  public static void runOnce(BooleanSupplier lease) {
    for (Document config : integrations().find(and(eq("type", SentinelOutboxDao.THREAT_DESTINATION), eq("auditEnabled", true)))) {
      if (!active(config)) continue;
      if (!lease.getAsBoolean()) return;
      String accountId = String.valueOf(config.getInteger("accountId"));
      try {
        ApiAuditLogsDao.instance.recoverPendingSentinel(accountId, config.getString(AUDIT_GENERATION));
        if (Context.now() < pausedUntil.getOrDefault(accountId, 0)) continue;
        drain(accountId, config, lease);
      } catch (RuntimeException e) {
        logger.errorAndAddToDb(e, "Sentinel audit forwarding failed for account " + accountId);
      }
    }
  }

  private static boolean active(Document config) {
    if (!SentinelOutboxDao.hasConnectionSettings(config) || !Boolean.TRUE.equals(config.get("auditEnabled"))) return false;
    String stream = config.getString("auditStreamName");
    return stream != null && !stream.trim().isEmpty() && config.getString(AUDIT_GENERATION) != null;
  }

  private static void drain(String accountId, Document config, BooleanSupplier lease) {
    Bson destination = and(eq("destination", AUDIT_DESTINATION), eq(AUDIT_GENERATION, config.getString(AUDIT_GENERATION)));
    for (int i = 0; i < MAX_BATCHES_PER_TICK && lease.getAsBoolean(); i++) {
      String batchId = claimBatch(accountId, destination);
      if (batchId == null || !sendBatch(accountId, config, batchId, lease)) return;
    }
  }

  /** Resumes an unfinished batch if there is one, else pins the oldest pending events to a new batchId. */
  private static String claimBatch(String accountId, Bson destination) {
    MongoCollection<Document> outbox = outbox(accountId);
    Document inFlight = outbox.find(and(destination, eq("status", SENDING)))
        .projection(Projections.include("batchId")).first();
    if (inFlight != null) return inFlight.getString("batchId");

    List<Object> ids = new ArrayList<>();
    outbox.find(and(destination, eq("status", PENDING)))
        .sort(Sorts.ascending("createdAt")).limit(BATCH_SIZE)
        .projection(Projections.include("_id"))
        .forEach(d -> ids.add(d.get("_id")));
    if (ids.isEmpty()) return null;

    String batchId = UUID.randomUUID().toString();
    outbox.updateMany(and(in("_id", ids), eq("status", PENDING)),
        Updates.combine(Updates.set("status", SENDING), Updates.set("batchId", batchId)));
    return batchId;
  }

  /** Returns true if the next batch can go out right away. */
  private static boolean sendBatch(String accountId, Document config, String batchId, BooleanSupplier lease) {
    MongoCollection<Document> outbox = outbox(accountId);
    List<Document> items = outbox.find(eq("batchId", batchId)).sort(Sorts.ascending("_id")).into(new ArrayList<>());
    if (items.isEmpty()) return true;

    List<Document> rows = new ArrayList<>();
    for (Document item : items) rows.add(item.get("event", Document.class));

    // Recheck on the primary after token acquisition, including when retrying an unfinished batch.
    SendResult result = SentinelLogsClient.send(config, config.getString("auditStreamName"), rows, () -> {
      if (!lease.getAsBoolean()) return false;
      Document current = integrations().find(eq("_id", configId(accountId))).first();
      return active(current) && config.equals(current)
          && outbox.find(eq("batchId", batchId)).projection(Projections.include("_id")).first() != null;
    });
    if (result == null) return false;
    if (result.error == null) {
      // A receipt prevents a retried producer from replacing an already delivered row.
      outbox.updateMany(eq("batchId", batchId), Updates.combine(Updates.set("status", SENT),
          Updates.set("sentAt", new Date()), Updates.unset("createdAt"), Updates.unset("event"),
          Updates.unset("batchId"), Updates.unset("attempts")));
      return true;
    }

    if (result.isOutage()) {
      pausedUntil.put(accountId, Context.now() + PAUSE_SECONDS);
      recordError(accountId, result.error);
      return false;
    }

    int attempts = items.get(0).getInteger("attempts", 0) + 1;
    if (attempts >= MAX_ATTEMPTS) {
      outbox.updateMany(eq("batchId", batchId), Updates.combine(Updates.set("attempts", attempts), Updates.set("status", FAILED)));
      recordError(accountId, result.error + " (" + items.size() + " events marked FAILED after " + attempts + " attempts)");
    } else {
      outbox.updateMany(eq("batchId", batchId), Updates.set("attempts", attempts));
      recordError(accountId, result.error);
    }
    return false;
  }

  private static void recordError(String accountId, String error) {
    logger.errorAndAddToDb("Sentinel audit forwarding failed for account " + accountId + ": " + error);
  }
}
