package com.akto.threat.backend.tasks;

import static com.akto.dao.audit_logs.SentinelOutboxDao.AUDIT_DESTINATION;
import static com.akto.dao.audit_logs.SentinelOutboxDao.AUDIT_GENERATION;
import static com.akto.dao.audit_logs.SentinelOutboxDao.SENT;
import static com.akto.dao.audit_logs.SentinelOutboxDao.configId;
import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;

import com.akto.dao.audit_logs.SentinelOutboxDao;
import com.akto.dao.context.Context;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.siem.SentinelLogsClient;
import com.akto.siem.SentinelLogsClient.SendResult;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.util.DbNames;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadPreference;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import org.bson.types.ObjectId;

/**
 * Forwards malicious events to Microsoft Sentinel through the Azure Monitor Logs Ingestion API: batches of rows are
 * POSTed as a JSON array to {ingestionUrl}/dataCollectionRules/{dcrImmutableId}/streams/{streamName}, with an Entra
 * ID token for the customer's app registration (client credentials). The app needs the Monitoring Metrics Publisher
 * role on the DCR, and the DCR's stream must declare the columns in {@link #toRow}.
 *
 * This worker sends threat events. The dashboard cron sends audit logs using the same integration settings.
 */
public class SentinelForwarder {

  private static final LoggerMaker logger = new LoggerMaker(SentinelForwarder.class, LogDb.THREAT_DETECTION);

  private static final String DESTINATION = "sentinel";
  private static final String PENDING = "PENDING", SENDING = "SENDING", FAILED = "FAILED";
  private static final int BATCH_SIZE = 200;
  // the API takes at most 1 MB per call: 200 rows x 4900 bytes plus the array brackets and commas
  private static final int MAX_ROW_BYTES = 4900;
  private static final String TRUNCATED = "...[truncated]";
  private static final int MAX_ATTEMPTS = 3; // only for batches Azure rejects; outages never use up attempts
  private static final int MAX_BATCHES_PER_TICK = 25;
  private static final int TICK_SECONDS = 5;
  private static final int LOCK_SECONDS = 60; // well above one send (callTimeout 15s), renewed before every batch
  private static final int PAUSE_SECONDS = 300;

  private enum Stream {
    THREATS("enabled", "streamName"),
    AUDIT("auditEnabled", "auditStreamName");

    final String enabledKey;
    final String nameKey;

    Stream(String enabledKey, String nameKey) {
      this.enabledKey = enabledKey;
      this.nameKey = nameKey;
    }

    static Stream fromKey(String key) {
      if ("threats".equals(key)) return THREATS;
      if ("audit".equals(key)) return AUDIT;
      return null;
    }

    String nameIn(Document config) {
      String name = config.getString(nameKey);
      return name == null ? "" : name.trim();
    }

    boolean active(Document config) {
      return config != null && Boolean.TRUE.equals(config.get(enabledKey)) && !nameIn(config).isEmpty();
    }
  }
  private static final int OUTBOX_TTL_DAYS = 7;

  private static final JsonWriterSettings RELAXED = JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build();
  private static final String OWNER = System.getenv().getOrDefault("HOSTNAME", "threat-backend") + ":" + UUID.randomUUID();

  private static MongoClient mongoClient;
  private static final Set<String> indexedAccounts = ConcurrentHashMap.newKeySet();
  private static final Map<String, Integer> pausedUntil = new ConcurrentHashMap<>();
  public static void start(MongoClient client) {
    mongoClient = client;
    Executors.newSingleThreadScheduledExecutor()
        .scheduleWithFixedDelay(SentinelForwarder::tick, TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
  }

  /** Called before the event is stored. Never throws: a Sentinel problem must not stop Akto storing the event. */
  public static void enqueue(String accountId, MaliciousEventDto event) {
    if (mongoClient == null) return;
    try {
      if (!Stream.THREATS.active(effectiveConfig(accountId))) return;
      if (event.getId() == null) event.setId(UUID.randomUUID().toString());
      enqueueRow(accountId, event.getId(), toRow(event));
    } catch (Exception e) {
      logger.errorAndAddToDb("Sentinel: could not queue event " + event.getId() + " for account " + accountId + ": " + e.getMessage());
    }
  }

  private static void enqueueRow(String accountId, String eventId, Document row) {
    ensureIndexes(accountId);
    try {
      outbox(accountId).insertOne(new Document("_id", eventId + ":" + DESTINATION)
          .append("destination", DESTINATION)
          .append("status", PENDING)
          .append("attempts", 0)
          .append("createdAt", new Date())
          .append("event", row));
    } catch (MongoWriteException e) {
      if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw e;
    }
  }

  // ---- settings, used by DashboardRouter ----

  /** What the dashboard may see: never the client secret, only whether one is saved. */
  public static Document fetchConfig(String accountId) {
    Bson id = eq("_id", configId(accountId));
    Document config = effectiveConfig(accountId);
    if (Stream.AUDIT.active(config) && config.getString(AUDIT_GENERATION) == null) {
      writableConfig(accountId);
      integrations().updateOne(and(id, eq("auditEnabled", true), eq(AUDIT_GENERATION, null)), newAuditGeneration());
      config = integrations().find(id).first();
    }
    return configView(config);
  }

  private static Document configView(Document config) {
    if (config == null) return new Document();
    Document view = new Document();
    for (String key : new String[] {"tenantId", "clientId", "ingestionUrl", "dcrImmutableId"}) {
      if (config.containsKey(key)) view.append(key, config.get(key));
    }
    for (Stream stream : Stream.values()) {
      view.put(stream.nameKey, stream.nameIn(config));
      view.put(stream.enabledKey, stream.active(config));
    }
    view.append("clientSecretSet", !isBlank(config.getString("clientSecret")));
    return view;
  }

  /** Returns null if the settings look valid, else what is wrong. A blank clientSecret falls back to the saved one. */
  public static String validate(String accountId, Document req) {
    if (isBlank(req.getString("tenantId"))) return "Tenant ID is required";
    if (isBlank(req.getString("clientId"))) return "Client ID is required";
    if (isBlank(secretOrSaved(accountId, req.getString("clientSecret")))) return "Client secret is required";
    String url = req.getString("ingestionUrl");
    if (url == null || !url.matches("(?i)^https://\\S+$")) return "A valid https:// logs ingestion URL is required";
    String dcr = req.getString("dcrImmutableId");
    if (dcr == null || !dcr.trim().startsWith("dcr-")) return "DCR immutable ID is required (it starts with dcr-)";
    String threats = Stream.THREATS.nameIn(req);
    String audit = Stream.AUDIT.nameIn(req);
    if (Boolean.TRUE.equals(req.get("enabled")) && threats.isEmpty()) return "Threat events stream name is required";
    if (Boolean.TRUE.equals(req.get("auditEnabled")) && audit.isEmpty()) return "Audit logs stream name is required";
    if (!audit.isEmpty() && audit.equalsIgnoreCase(threats)) {
      return "Threat events and audit logs require different stream names";
    }
    return null;
  }

  /** A quick toggle must never overwrite another stream or credentials from a stale dashboard tab. */
  public static String toggleStream(String accountId, String key, boolean enabled) {
    Stream stream = Stream.fromKey(key);
    if (stream == null) return "Unknown Sentinel stream";

    Bson id = eq("_id", configId(accountId));
    Document config = writableConfig(accountId);
    if (config == null) return "Save the Sentinel integration first";
    if (enabled && stream.nameIn(config).isEmpty()) return "Save a stream name before enabling forwarding";
    if (enabled && Stream.AUDIT.nameIn(config).equalsIgnoreCase(Stream.THREATS.nameIn(config))) {
      return "Threat events and audit logs require different stream names";
    }
    Bson unchanged = enabled
        ? and(id, unchangedName(config, Stream.THREATS), unchangedName(config, Stream.AUDIT))
        : id;
    List<Bson> updates = new ArrayList<>();
    updates.add(Updates.set(stream.enabledKey, enabled));
    if (stream == Stream.AUDIT) {
      unchanged = and(unchanged, eq(AUDIT_GENERATION, config.getString(AUDIT_GENERATION)));
      if (enabled != Stream.AUDIT.active(config) || !enabled && Boolean.TRUE.equals(config.get("auditEnabled"))) {
        updates.add(newAuditGeneration());
      }
    }
    if (integrations().updateOne(unchanged, Updates.combine(updates)).getMatchedCount() == 0) {
      return "Stream settings changed. Refresh and try again.";
    }
    if (!enabled && stream == Stream.AUDIT) discardAuditRows(accountId, config.getString(AUDIT_GENERATION));
    if (!enabled && stream == Stream.THREATS) outbox(accountId).deleteMany(eq("destination", DESTINATION));
    return null;
  }

  private static Bson unchangedName(Document config, Stream stream) {
    return config.containsKey(stream.nameKey)
        ? eq(stream.nameKey, config.get(stream.nameKey))
        : Filters.exists(stream.nameKey, false);
  }

  public static Document saveConfig(String accountId, Document req, boolean enabled) {
    List<Bson> updates = new ArrayList<>();
    updates.add(Updates.set("accountId", Integer.parseInt(accountId)));
    updates.add(Updates.set("type", DESTINATION));
    updates.add(Updates.set("tenantId", req.getString("tenantId").trim()));
    updates.add(Updates.set("clientId", req.getString("clientId").trim()));
    updates.add(Updates.set("ingestionUrl", trimSlash(req.getString("ingestionUrl"))));
    updates.add(Updates.set("dcrImmutableId", req.getString("dcrImmutableId").trim()));
    updates.add(Updates.set("streamName", Stream.THREATS.nameIn(req)));
    updates.add(Updates.set("enabled", enabled));
    if (req.containsKey("auditStreamName")) {
      updates.add(Updates.set("auditStreamName", Stream.AUDIT.nameIn(req)));
    }
    if (req.containsKey("auditEnabled")) {
      updates.add(Updates.set("auditEnabled", Boolean.TRUE.equals(req.get("auditEnabled"))));
    }
    String secret = req.getString("clientSecret");
    if (!isBlank(secret)) updates.add(Updates.set("clientSecret", secret.trim()));
    Bson id = eq("_id", configId(accountId));
    Document current = writableConfig(accountId);
    String previousGeneration = current == null ? null : current.getString(AUDIT_GENERATION);
    String previousStream = current == null ? "" : Stream.AUDIT.nameIn(current);
    boolean wasEnabled = current != null && Boolean.TRUE.equals(current.get("auditEnabled"));
    boolean auditEnabled = req.containsKey("auditEnabled") ? Boolean.TRUE.equals(req.get("auditEnabled")) : wasEnabled;
    String auditStream = req.containsKey("auditStreamName") ? Stream.AUDIT.nameIn(req) : previousStream;
    boolean auditDestinationChanged = current != null
        && (!trimSlash(req.getString("ingestionUrl")).equals(current.getString("ingestionUrl"))
            || !req.getString("dcrImmutableId").trim().equals(current.getString("dcrImmutableId")));
    boolean auditChanged = wasEnabled != auditEnabled || !Objects.equals(previousStream, auditStream) || auditDestinationChanged;
    if (auditChanged || auditEnabled && previousGeneration == null) updates.add(newAuditGeneration());

    Document saved = integrations().findOneAndUpdate(and(id, eq(AUDIT_GENERATION, previousGeneration)), Updates.combine(updates),
        new FindOneAndUpdateOptions().upsert(current == null).returnDocument(ReturnDocument.AFTER));
    if (saved == null) return null;
    if (!enabled) outbox(accountId).deleteMany(eq("destination", DESTINATION));
    if (auditChanged) discardAuditRows(accountId, previousGeneration);
    return configView(saved);
  }

  private static Bson newAuditGeneration() {
    return Updates.set(AUDIT_GENERATION, UUID.randomUUID().toString());
  }

  private static void discardAuditRows(String accountId, String generation) {
    SentinelOutboxDao.outbox(accountId).deleteMany(and(eq("destination", AUDIT_DESTINATION), eq(AUDIT_GENERATION, generation),
        Filters.ne("status", SENT)));
  }

  /** Sends one sample row with the given (unsaved) settings; returns null on success, else the error. */
  public static String sendTestEvent(String accountId, Document req) {
    Stream stream = req.containsKey("testStream") ? Stream.fromKey(req.getString("testStream")) : Stream.THREATS;
    if (stream == null) return "Unknown Sentinel stream";
    if (stream.nameIn(req).isEmpty()) return "Enter a stream name before sending a test event";
    Document config = new Document("tenantId", req.getString("tenantId").trim())
        .append("clientId", req.getString("clientId").trim())
        .append("clientSecret", secretOrSaved(accountId, req.getString("clientSecret")).trim())
        .append("ingestionUrl", trimSlash(req.getString("ingestionUrl")))
        .append("dcrImmutableId", req.getString("dcrImmutableId").trim())
        .append(stream.nameKey, stream.nameIn(req));
    Document row = stream == Stream.AUDIT ? testAuditRow() : testThreatRow();
    return SentinelLogsClient.send(config, stream.nameIn(config), Collections.singletonList(row), () -> true).error;
  }

  private static Document testAuditRow() {
    return new Document("TimeGenerated", Instant.now().toString())
        .append("EventId", new ObjectId().toHexString())
        .append("ActionDescription", "Akto test audit event")
        .append("ApiEndpoint", "/api/testSentinelIntegration")
        .append("UserEmail", "sentinel-test@example.com")
        .append("UserIpAddress", "192.0.2.1");
  }

  private static Document testThreatRow() {
    MaliciousEventDto sample = MaliciousEventDto.newBuilder()
        .setFilterId("AktoTestEvent").setCategory("TEST").setSubCategory("TEST").setSeverity("LOW")
        .setActor("0.0.0.0").setLatestApiIp("0.0.0.0").setLatestApiEndpoint("/akto/test")
        .setDetectedAt(Context.now()).setStatus(MaliciousEventDto.Status.ACTIVE).build();
    return toRow(sample);
  }

  // ---- forwarding loop ----

  private static void tick() {
    try {
      Map<String, Document> configs = new LinkedHashMap<>();
      for (Document config : legacyIntegrations().find(and(eq("type", DESTINATION), eq("enabled", true)))) {
        configs.put(config.getString("_id"), config);
      }
      for (Document config : integrations().find(eq("type", DESTINATION))) {
        configs.put(config.getString("_id"), config);
      }
      for (Document config : configs.values()) {
        if (!Stream.THREATS.active(config)) continue;
        String accountId = String.valueOf(config.getInteger("accountId"));
        if (Context.now() < pausedUntil.getOrDefault(accountId, 0)) continue;
        drain(accountId, config);
      }
    } catch (Throwable t) {
      logger.errorAndAddToDb("Sentinel forwarder tick failed: " + t.getMessage());
    }
  }

  private static void drain(String accountId, Document config) {
    for (int i = 0; i < MAX_BATCHES_PER_TICK && acquireLock(); i++) {
      String batchId = claimBatch(accountId);
      if (batchId == null || !sendBatch(accountId, config, batchId)) return;
    }
  }

  /** Resumes an unfinished batch if there is one, else pins the oldest pending events to a new batchId. */
  private static String claimBatch(String accountId) {
    MongoCollection<Document> outbox = outbox(accountId);
    Document inFlight = outbox.find(and(eq("destination", DESTINATION), eq("status", SENDING)))
        .projection(Projections.include("batchId")).first();
    if (inFlight != null) return inFlight.getString("batchId");

    List<Object> ids = new ArrayList<>();
    outbox.find(and(eq("destination", DESTINATION), eq("status", PENDING)))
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
  private static boolean sendBatch(String accountId, Document config, String batchId) {
    MongoCollection<Document> outbox = outbox(accountId);
    List<Document> items = outbox.find(eq("batchId", batchId)).sort(Sorts.ascending("_id")).into(new ArrayList<>());
    if (items.isEmpty()) return true;

    List<Document> rows = new ArrayList<>();
    for (Document item : items) rows.add(item.get("event", Document.class));

    // Recheck on the primary after token acquisition, including when retrying an unfinished batch.
    SendResult result = SentinelLogsClient.send(config, Stream.THREATS.nameIn(config), rows, () -> {
      Document current = effectiveConfig(accountId);
      return Stream.THREATS.active(current) && config.equals(current)
          && outbox.find(eq("batchId", batchId)).projection(Projections.include("_id")).first() != null;
    });
    if (result == null) return false;
    if (result.error == null) {
      outbox.deleteMany(eq("batchId", batchId));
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

  /**
   * One row of the Sentinel table. The DCR stream must declare these columns (TimeGenerated: datetime,
   * ApiCollectionId: int, SuccessfulExploit: boolean, the rest: string); columns it doesn't declare are dropped.
   * RawRequest (the full request/response) is shortened so the row fits; Mongo keeps the full copy.
   */
  static Document toRow(MaliciousEventDto event) {
    Document row = new Document()
        .append("TimeGenerated", Instant.ofEpochSecond(event.getDetectedAt()).toString())
        .append("EventId", event.getId())
        .append("FilterId", event.getFilterId())
        .append("Category", event.getCategory())
        .append("SubCategory", event.getSubCategory())
        .append("Severity", event.getSeverity())
        .append("DetectionType", event.getType())
        .append("Actor", event.getActor())
        .append("SourceIp", event.getLatestApiIp())
        .append("Country", event.getCountry())
        .append("DestCountry", event.getDestCountry())
        .append("Host", event.getHost())
        .append("Endpoint", event.getLatestApiEndpoint())
        .append("Method", event.getLatestApiMethod() == null ? null : event.getLatestApiMethod().name())
        .append("ApiCollectionId", event.getLatestApiCollectionId())
        .append("Status", event.getStatus() == null ? null : event.getStatus().name())
        .append("SuccessfulExploit", event.getSuccessfulExploit())
        .append("ContextSource", event.getContextSource())
        .append("SessionId", event.getSessionId())
        .append("TraceId", event.getTraceId())
        .append("RawRequest", event.getLatestApiOrig());
    row.values().removeIf(v -> v == null); // a missing value and an empty column look the same in Sentinel

    String raw = event.getLatestApiOrig();
    if (raw != null && bytes(row) > MAX_ROW_BYTES) {
      // longest prefix that fits; escapes and non-ASCII make bytes != chars, so search rather than compute
      int lo = 0, hi = raw.length();
      while (lo < hi) {
        int mid = (lo + hi + 1) >>> 1;
        row.put("RawRequest", raw.substring(0, mid) + TRUNCATED);
        if (bytes(row) <= MAX_ROW_BYTES) lo = mid; else hi = mid - 1;
      }
      if (lo > 0 && Character.isHighSurrogate(raw.charAt(lo - 1))) lo--; // don't split an emoji or similar
      row.put("RawRequest", raw.substring(0, lo) + TRUNCATED);
    }
    return row;
  }

  // ---- helpers ----

  /** The upsert inserts the lock when it's free; a duplicate key means another pod holds it. */
  private static boolean acquireLock() {
    int now = Context.now();
    try {
      common(MongoDBCollection.ThreatDetection.SIEM_FORWARDER_LOCK).updateOne(
          and(eq("_id", DESTINATION), Filters.or(Filters.lt("expiresAt", now), eq("owner", OWNER))),
          Updates.combine(Updates.set("owner", OWNER), Updates.set("expiresAt", now + LOCK_SECONDS)),
          new UpdateOptions().upsert(true));
      return true;
    } catch (MongoWriteException e) {
      if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) return false;
      throw e;
    }
  }

  /** Same indexes QRadarForwarder creates on the shared outbox; creating an existing index is a no-op. */
  private static void ensureIndexes(String accountId) {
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

  private static void recordError(String accountId, String error) {
    logger.errorAndAddToDb("Sentinel forwarding failed for account " + accountId + ": " + error);
  }

  private static String secretOrSaved(String accountId, String secret) {
    if (!isBlank(secret)) return secret;
    Document saved = effectiveConfig(accountId);
    return saved != null && saved.getString("clientSecret") != null ? saved.getString("clientSecret") : "";
  }

  private static String trimSlash(String url) {
    String trimmed = url.trim();
    while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
    return trimmed;
  }

  private static int bytes(Document row) {
    return row.toJson(RELAXED).getBytes(StandardCharsets.UTF_8).length;
  }

  private static boolean isBlank(String s) {
    return s == null || s.trim().isEmpty();
  }

  private static MongoCollection<Document> integrations() {
    return SentinelOutboxDao.integrations();
  }

  private static MongoCollection<Document> legacyIntegrations() {
    return common(MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS);
  }

  private static Document effectiveConfig(String accountId) {
    Bson id = eq("_id", configId(accountId));
    Document config = integrations().find(id).first();
    return config == null ? legacyIntegrations().find(id).first() : config;
  }

  /** Existing installs can keep their settings and saved secret when creating the shared config. */
  private static Document writableConfig(String accountId) {
    Bson id = eq("_id", configId(accountId));
    Document config = integrations().find(id).first();
    if (config != null) return config;

    Document legacy = legacyIntegrations().find(id).first();
    if (legacy == null) return null;
    legacy.remove("_id");
    try {
      integrations().updateOne(id, new Document("$setOnInsert", legacy), new UpdateOptions().upsert(true));
    } catch (MongoWriteException e) {
      if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw e;
    }
    return integrations().find(id).first();
  }

  private static MongoCollection<Document> common(String collection) {
    return mongoClient.getDatabase(DbNames.COMMON).getCollection(collection).withReadPreference(ReadPreference.primary());
  }

  // Primary reads: the client defaults to secondaries, and a lagging read of a just-claimed batch would send part
  // of it and then delete all of it.
  private static MongoCollection<Document> outbox(String accountId) {
    return mongoClient.getDatabase(accountId).getCollection(MongoDBCollection.ThreatDetection.SIEM_OUTBOX)
        .withReadPreference(ReadPreference.primary());
  }
}
