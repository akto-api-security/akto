package com.akto.threat.backend.tasks;

import static com.mongodb.client.model.Filters.*;
import com.akto.dao.context.Context;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.threat.backend.db.SiemConfig;
import com.akto.util.DbNames;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.conversions.Bson;

/**
 * One destination's delivery queue. Events wait in the per-account siem_outbox collection and leave it only when the
 * sender reports them delivered. A batch keeps the same events across retries (pinned by batchId) and one pod sends at
 * a time (siem_forwarder_lock), so an event is resent only after a crash or a lost reply.
 */
final class SiemOutbox<Config extends SiemConfig> {

  private static final LoggerMaker logger = new LoggerMaker(SiemOutbox.class, LogDb.THREAT_DETECTION);

  private static final String PENDING = "PENDING", SENDING = "SENDING", FAILED = "FAILED";
  private static final int BATCH_SIZE = 200;
  private static final int MAX_ATTEMPTS = 3; // only for events the destination rejects; outages never use up attempts
  private static final int MAX_BATCHES_PER_TICK = 25;
  private static final int LOCK_SECONDS = 60; // must stay well above one send; renewed before every batch
  private static final int PAUSE_SECONDS = 300;
  private static final int CONFIG_TTL_SECONDS = 60;
  private static final int OUTBOX_TTL_DAYS = 7; // bounds the outbox through a long outage or repeated rejections
  private static final String OWNER = System.getenv().getOrDefault("HOSTNAME", "threat-backend") + ":" + UUID.randomUUID();

  /** Delivers one batch. A problem with the destination is an outage; a problem with an event is a rejection. */
  interface Sender<Config extends SiemConfig> {
    Outcome send(Config config, List<Document> events);
  }

  static final class Outcome {
    private final String error;
    private final boolean outage;
    private final Set<Integer> rejected;

    private Outcome(String error, boolean outage, Set<Integer> rejected) {
      this.error = error;
      this.outage = outage;
      this.rejected = rejected;
    }

    static Outcome delivered() {
      return new Outcome(null, false, Collections.emptySet());
    }

    static Outcome outage(String error) {
      return new Outcome(error, true, Collections.emptySet());
    }

    /** The events at these positions were refused; every other event in the batch was delivered. */
    static Outcome rejected(Set<Integer> positions, String error) {
      return new Outcome(error, false, positions);
    }
  }

  private final String destination;
  private final String displayName;
  private final Class<Config> configType;
  private final Sender<Config> sender;
  private final int tickSeconds;
  private final int maxAgeSeconds;

  private MongoClient mongoClient;
  private volatile Map<String, Config> enabledConfigs = Collections.emptyMap();
  private volatile int configsFetchedAt = 0;
  private final Set<String> indexedAccounts = ConcurrentHashMap.newKeySet();
  private final Map<String, Integer> pausedUntil = new ConcurrentHashMap<>();

  /** maxAgeSeconds drops unsent events older than that; 0 keeps them until the collection's TTL index does. */
  SiemOutbox(String destination, String displayName, Class<Config> configType, Sender<Config> sender, int tickSeconds,
      int maxAgeSeconds) {
    this.destination = destination;
    this.displayName = displayName;
    this.configType = configType;
    this.sender = sender;
    this.tickSeconds = tickSeconds;
    this.maxAgeSeconds = maxAgeSeconds;
  }

  void start(MongoClient client) {
    init(client);
    Executors.newSingleThreadScheduledExecutor()
        .scheduleWithFixedDelay(this::tick, tickSeconds, tickSeconds, TimeUnit.SECONDS);
  }

  /** Without the scheduler, so tests can call tick() themselves. */
  void init(MongoClient client) {
    mongoClient = client;
  }

  // ---- settings ----

  /** The account's settings if forwarding is on (cached for a minute), else null. */
  Config enabledConfig(String accountId) {
    return mongoClient == null ? null : enabledConfigs().get(accountId);
  }

  Config savedConfig(String accountId) {
    return integrations().find(eq("_id", configId(accountId))).first();
  }

  void saveConfig(String accountId, boolean enabled, List<Bson> fields) {
    List<Bson> updates = new ArrayList<>(fields);
    updates.add(Updates.set("accountId", Integer.parseInt(accountId)));
    updates.add(Updates.set("type", destination));
    updates.add(Updates.set("enabled", enabled));
    integrations().updateOne(eq("_id", configId(accountId)), Updates.combine(updates), new UpdateOptions().upsert(true));
    if (!enabled) outbox(accountId).deleteMany(eq("destination", destination));
    configsFetchedAt = 0;
  }

  private Map<String, Config> enabledConfigs() {
    if (Context.now() - configsFetchedAt >= CONFIG_TTL_SECONDS) {
      Map<String, Config> configs = new LinkedHashMap<>();
      for (Config config : integrations().find(and(eq("type", destination), eq("enabled", true)))) {
        configs.put(String.valueOf(config.getAccountId()), config);
      }
      enabledConfigs = configs;
      configsFetchedAt = Context.now();
    }
    return enabledConfigs;
  }

  // ---- queueing ----

  /** Queueing an event that is already queued does nothing. */
  void add(String accountId, String eventId, Bson event) {
    ensureIndexes(accountId);
    try {
      outbox(accountId).insertOne(new Document("_id", eventId + ":" + destination)
          .append("destination", destination)
          .append("status", PENDING)
          .append("attempts", 0)
          .append("createdAt", new Date()) // a Date, so the TTL index can expire it
          .append("event", event));
    } catch (MongoWriteException e) {
      if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw e;
    }
  }

  // ---- forwarding loop ----

  void tick() {
    try {
      for (Map.Entry<String, Config> entry : enabledConfigs().entrySet()) {
        forward(entry.getKey(), entry.getValue());
      }
    } catch (Throwable t) {
      logger.errorAndAddToDb(displayName + " forwarder tick failed: " + t.getMessage());
    }
  }

  /** One account's failure must not stop the accounts after it. */
  private void forward(String accountId, Config config) {
    try {
      dropExpired(accountId);
      if (Context.now() < pausedUntil.getOrDefault(accountId, 0)) return;
      for (int i = 0; i < MAX_BATCHES_PER_TICK && acquireLock(); i++) {
        String batchId = claimBatch(accountId);
        if (batchId == null || !sendBatch(accountId, config, batchId)) return;
      }
    } catch (Exception e) {
      pause(accountId);
      recordError(accountId, e.toString());
    }
  }

  private void dropExpired(String accountId) {
    if (maxAgeSeconds <= 0) return;
    Date cutoff = new Date(System.currentTimeMillis() - TimeUnit.SECONDS.toMillis(maxAgeSeconds));
    long dropped = outbox(accountId).deleteMany(and(
        eq("destination", destination), in("status", PENDING, SENDING), lt("createdAt", cutoff))).getDeletedCount();
    if (dropped > 0) recordError(accountId, "dropped " + dropped + " events not delivered within " + maxAgeSeconds + "s");
  }

  /** Resumes an unfinished batch if there is one, else pins the oldest pending events to a new batchId. */
  private String claimBatch(String accountId) {
    MongoCollection<Document> outbox = outbox(accountId);
    Document inFlight = outbox.find(and(eq("destination", destination), eq("status", SENDING)))
        .projection(Projections.include("batchId")).first();
    if (inFlight != null) return inFlight.getString("batchId");

    List<Object> ids = new ArrayList<>();
    outbox.find(and(eq("destination", destination), eq("status", PENDING)))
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
  private boolean sendBatch(String accountId, Config config, String batchId) {
    MongoCollection<Document> outbox = outbox(accountId);
    List<Document> items = outbox.find(and(eq("batchId", batchId), eq("status", SENDING)))
        .sort(Sorts.ascending("_id")).into(new ArrayList<>());
    if (items.isEmpty()) return true;

    List<Document> events = new ArrayList<>();
    for (Document item : items) events.add(item.get("event", Document.class));

    long start = System.currentTimeMillis();
    Outcome outcome = sender.send(config, events);
    long durationMs = System.currentTimeMillis() - start;
    if (outcome.outage) {
      pause(accountId);
      recordError(accountId, outcome.error + " (" + items.size() + " events kept, durationMs " + durationMs + ")");
      return false;
    }

    List<Object> delivered = new ArrayList<>();
    List<Object> rejected = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      (outcome.rejected.contains(i) ? rejected : delivered).add(items.get(i).get("_id"));
    }
    if (!delivered.isEmpty()) outbox.deleteMany(in("_id", delivered));
    logger.info(displayName + " forward: account " + accountId + " sent " + delivered.size()
        + " rejected " + rejected.size() + " durationMs " + durationMs);
    if (rejected.isEmpty()) return true;
    countAttempt(accountId, rejected, outcome.error);
    return false;
  }

  private void countAttempt(String accountId, List<Object> ids, String error) {
    MongoCollection<Document> outbox = outbox(accountId);
    outbox.updateMany(in("_id", ids), Updates.inc("attempts", 1));
    long failed = outbox.updateMany(and(in("_id", ids), gte("attempts", MAX_ATTEMPTS)), Updates.set("status", FAILED))
        .getModifiedCount();
    recordError(accountId, failed == 0 ? error
        : error + " (" + failed + " events marked FAILED after " + MAX_ATTEMPTS + " attempts)");
  }

  // ---- helpers ----

  private void pause(String accountId) {
    pausedUntil.put(accountId, Context.now() + PAUSE_SECONDS);
  }

  /** The upsert inserts the lock when it's free; a duplicate key means another pod holds it. */
  private boolean acquireLock() {
    int now = Context.now();
    try {
      common(MongoDBCollection.ThreatDetection.SIEM_FORWARDER_LOCK).updateOne(
          and(eq("_id", destination), Filters.or(Filters.lt("expiresAt", now), eq("owner", OWNER))),
          Updates.combine(Updates.set("owner", OWNER), Updates.set("expiresAt", now + LOCK_SECONDS)),
          new UpdateOptions().upsert(true));
      return true;
    } catch (MongoWriteException e) {
      if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) return false;
      throw e;
    }
  }

  private void ensureIndexes(String accountId) {
    if (!indexedAccounts.add(accountId)) return;
    try {
      outbox(accountId).createIndex(Indexes.ascending("destination", "status", "createdAt"));
      outbox(accountId).createIndex(Indexes.ascending("batchId"));
      outbox(accountId).createIndex(Indexes.ascending("createdAt"), new IndexOptions().expireAfter((long) OUTBOX_TTL_DAYS, TimeUnit.DAYS));
    } catch (Exception e) {
      indexedAccounts.remove(accountId);
      throw e;
    }
  }

  private void recordError(String accountId, String error) {
    logger.errorAndAddToDb(displayName + " forwarding failed for account " + accountId + ": " + error);
  }

  private String configId(String accountId) {
    return accountId + "_" + destination;
  }

  private MongoCollection<Config> integrations() {
    return mongoClient.getDatabase(DbNames.COMMON)
        .getCollection(MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS, configType)
        .withReadPreference(ReadPreference.primary());
  }

  private MongoCollection<Document> common(String collection) {
    return mongoClient.getDatabase(DbNames.COMMON).getCollection(collection).withReadPreference(ReadPreference.primary());
  }

  // Primary reads: the client defaults to secondaries, and a lagging read of a just-claimed batch would send part
  // of it and then delete all of it.
  private MongoCollection<Document> outbox(String accountId) {
    return mongoClient.getDatabase(accountId).getCollection(MongoDBCollection.ThreatDetection.SIEM_OUTBOX)
        .withReadPreference(ReadPreference.primary());
  }
}
