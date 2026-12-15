package com.akto.threat.backend.tasks;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;

import com.akto.dao.context.Context;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.util.DbNames;
import com.akto.util.http_util.CoreHTTPClient;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;

/**
 * Forwards malicious events to Microsoft Sentinel through the Azure Monitor Logs Ingestion API: batches of rows are
 * POSTed as a JSON array to {ingestionUrl}/dataCollectionRules/{dcrImmutableId}/streams/{streamName}, with an Entra
 * ID token for the customer's app registration (client credentials). The app needs the Monitoring Metrics Publisher
 * role on the DCR, and the DCR's stream must declare the columns in {@link #toRow}.
 *
 * Each stream has its own outbox destination. Existing Sentinel settings and rows belong to threats.
 */
public class SentinelForwarder {

  private static final LoggerMaker logger = new LoggerMaker(SentinelForwarder.class, LogDb.THREAT_DETECTION);

  private static final String DESTINATION = "sentinel";
  private static final String PENDING = "PENDING", SENDING = "SENDING", FAILED = "FAILED";
  private static final String API_VERSION = "2023-01-01"; // the Logs Ingestion API's only GA version
  private static final String SCOPE = "https://monitor.azure.com/.default";
  // Overridable only to point local tests at a mock Entra ID.
  private static final String LOGIN_URL = System.getenv().getOrDefault("SENTINEL_LOGIN_URL", "https://login.microsoftonline.com");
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
    THREATS(DESTINATION, "enabled", "streamName"),
    AUDIT("sentinel-audit", "auditEnabled", "auditStreamName");

    final String destination;
    final String enabledKey;
    final String nameKey;

    Stream(String destination, String enabledKey, String nameKey) {
      this.destination = destination;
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

  private static final MediaType JSON = MediaType.parse("application/json");
  private static final JsonWriterSettings RELAXED = JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build();
  private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder()
      .connectTimeout(5, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .callTimeout(15, TimeUnit.SECONDS)
      .build();
  private static final String OWNER = System.getenv().getOrDefault("HOSTNAME", "threat-backend") + ":" + UUID.randomUUID();

  private static MongoClient mongoClient;
  private static final Set<String> indexedAccounts = ConcurrentHashMap.newKeySet();
  private static final Map<String, Integer> pausedUntil = new ConcurrentHashMap<>();
  // Entra tokens live ~1 hour; keyed by tenant, client and secret so a changed secret gets a new token
  private static final Map<String, Token> tokens = new ConcurrentHashMap<>();

  public static void start(MongoClient client) {
    mongoClient = client;
    Executors.newSingleThreadScheduledExecutor()
        .scheduleWithFixedDelay(SentinelForwarder::tick, TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
  }

  /** Called before the event is stored. Never throws: a Sentinel problem must not stop Akto storing the event. */
  public static void enqueue(String accountId, MaliciousEventDto event) {
    if (mongoClient == null) return;
    try {
      if (!isEnabled(accountId, Stream.THREATS)) return;
      if (event.getId() == null) event.setId(UUID.randomUUID().toString());
      enqueueRow(accountId, Stream.THREATS, event.getId(), toRow(event));
    } catch (Exception e) {
      logger.errorAndAddToDb("Sentinel: could not queue event " + event.getId() + " for account " + accountId + ": " + e.getMessage());
    }
  }

  /** The audit producer supplies a stable ID and a row matching its own DCR schema. */
  public static boolean enqueueAuditLog(String accountId, String eventId, Document row) {
    if (!isEnabled(accountId, Stream.AUDIT)) return false;
    if (isBlank(eventId) || row == null || bytes(row) > MAX_ROW_BYTES) {
      throw new IllegalArgumentException("Audit logs require an ID and a row of at most " + MAX_ROW_BYTES + " bytes");
    }
    enqueueRow(accountId, Stream.AUDIT, eventId, row);
    return true;
  }

  private static boolean isEnabled(String accountId, Stream stream) {
    Document config = integrations().find(eq("_id", configId(accountId)))
        .projection(Projections.include(stream.enabledKey, stream.nameKey)).first();
    return stream.active(config);
  }

  private static void enqueueRow(String accountId, Stream stream, String eventId, Document row) {
    ensureIndexes(accountId);
    try {
      outbox(accountId).insertOne(new Document("_id", eventId + ":" + stream.destination)
          .append("destination", stream.destination)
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
    return configView(integrations().find(eq("_id", configId(accountId))).first());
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
    Document config = integrations().find(id).projection(Projections.include("streamName", "auditStreamName")).first();
    if (config == null) return "Save the Sentinel integration first";
    if (enabled && stream.nameIn(config).isEmpty()) return "Save a stream name before enabling forwarding";
    if (enabled && Stream.AUDIT.nameIn(config).equalsIgnoreCase(Stream.THREATS.nameIn(config))) {
      return "Threat events and audit logs require different stream names";
    }
    Bson unchanged = enabled
        ? and(id, unchangedName(config, Stream.THREATS), unchangedName(config, Stream.AUDIT))
        : id;
    if (integrations().updateOne(unchanged, Updates.set(stream.enabledKey, enabled)).getMatchedCount() == 0) {
      return "Stream settings changed. Refresh and try again.";
    }
    if (!enabled) outbox(accountId).deleteMany(eq("destination", stream.destination));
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
    Document saved = integrations().findOneAndUpdate(eq("_id", configId(accountId)), Updates.combine(updates),
        new FindOneAndUpdateOptions().upsert(true).returnDocument(ReturnDocument.AFTER));
    if (!enabled) outbox(accountId).deleteMany(eq("destination", DESTINATION));
    if (Boolean.FALSE.equals(req.get("auditEnabled"))) {
      outbox(accountId).deleteMany(eq("destination", Stream.AUDIT.destination));
    }
    return configView(saved);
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
    return send(config, stream, Collections.singletonList(row), () -> true).error;
  }

  private static Document testAuditRow() {
    return new Document("TimeGenerated", Instant.now().toString())
        .append("ActionDescription", "Akto test audit event")
        .append("ApiEndpoint", "/api/testSentinelIntegration")
        .append("UserEmail", "sentinel-test@example.com")
        .append("UserIpAddress", "192.0.2.1")
        .append("Resource", "CONFIGS")
        .append("Operation", "READ");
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
      Bson active = Filters.or(eq("enabled", true), eq("auditEnabled", true));
      for (Document config : integrations().find(and(eq("type", DESTINATION), active))) {
        String accountId = String.valueOf(config.getInteger("accountId"));
        for (Stream stream : Stream.values()) {
          if (!stream.active(config)) continue;
          if (Context.now() < pausedUntil.getOrDefault(accountId + ":" + stream.destination, 0)) continue;
          drain(accountId, stream, config);
        }
      }
    } catch (Throwable t) {
      logger.errorAndAddToDb("Sentinel forwarder tick failed: " + t.getMessage());
    }
  }

  private static void drain(String accountId, Stream stream, Document config) {
    for (int i = 0; i < MAX_BATCHES_PER_TICK && acquireLock(); i++) {
      String batchId = claimBatch(accountId, stream);
      if (batchId == null || !sendBatch(accountId, stream, config, batchId)) return;
    }
  }

  /** Resumes an unfinished batch if there is one, else pins the oldest pending events to a new batchId. */
  private static String claimBatch(String accountId, Stream stream) {
    MongoCollection<Document> outbox = outbox(accountId);
    Document inFlight = outbox.find(and(eq("destination", stream.destination), eq("status", SENDING)))
        .projection(Projections.include("batchId")).first();
    if (inFlight != null) return inFlight.getString("batchId");

    List<Object> ids = new ArrayList<>();
    outbox.find(and(eq("destination", stream.destination), eq("status", PENDING)))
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
  private static boolean sendBatch(String accountId, Stream stream, Document config, String batchId) {
    MongoCollection<Document> outbox = outbox(accountId);
    List<Document> items = outbox.find(eq("batchId", batchId)).sort(Sorts.ascending("_id")).into(new ArrayList<>());
    if (items.isEmpty()) return true;

    List<Document> rows = new ArrayList<>();
    for (Document item : items) rows.add(item.get("event", Document.class));

    // Recheck on the primary after token acquisition, including when retrying an unfinished batch.
    SendResult result = send(config, stream, rows, () -> {
      Document current = integrations().find(eq("_id", configId(accountId))).first();
      return stream.active(current) && config.equals(current)
          && outbox.find(eq("batchId", batchId)).projection(Projections.include("_id")).first() != null;
    });
    if (result == null) return false;
    if (result.error == null) {
      outbox.deleteMany(eq("batchId", batchId));
      return true;
    }

    if (result.isOutage()) {
      pausedUntil.put(accountId + ":" + stream.destination, Context.now() + PAUSE_SECONDS);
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

  private static SendResult send(Document config, Stream stream, List<Document> rows, BooleanSupplier canSend) {
    String tokenKey = config.getString("tenantId") + ":" + config.getString("clientId") + ":" + config.getString("clientSecret").hashCode();
    String token;
    try {
      token = token(tokenKey, config);
    } catch (TokenException e) {
      return new SendResult(e.status, e.getMessage());
    }

    String url = config.getString("ingestionUrl") + "/dataCollectionRules/" + config.getString("dcrImmutableId")
        + "/streams/" + config.getString(stream.nameKey) + "?api-version=" + API_VERSION;
    StringBuilder body = new StringBuilder("[");
    for (Document row : rows) body.append(body.length() > 1 ? "," : "").append(row.toJson(RELAXED));
    body.append(']');

    Request request = new Request.Builder().url(url)
        .post(RequestBody.create(body.toString(), JSON))
        .addHeader("Authorization", "Bearer " + token)
        .build();
    if (!canSend.getAsBoolean()) return null;
    try (Response response = httpClient.newCall(request).execute()) {
      if (response.isSuccessful()) return new SendResult(response.code(), null);
      if (response.code() == 401) tokens.remove(tokenKey); // revoked or expired early: fetch a fresh one next time
      return new SendResult(response.code(), "Sentinel responded " + response.code() + ": " + bodySnippet(response));
    } catch (Exception e) {
      return new SendResult(-1, "Sentinel unreachable: " + e.getMessage());
    }
  }

  /** Client-credentials token from Entra ID, cached until 5 minutes before it expires. */
  private static String token(String key, Document config) throws TokenException {
    Token cached = tokens.get(key);
    if (cached != null && Context.now() < cached.expiresAt) return cached.value;

    Request request = new Request.Builder()
        .url(LOGIN_URL + "/" + config.getString("tenantId") + "/oauth2/v2.0/token")
        .post(new FormBody.Builder()
            .add("grant_type", "client_credentials")
            .add("client_id", config.getString("clientId"))
            .add("client_secret", config.getString("clientSecret"))
            .add("scope", SCOPE)
            .build())
        .build();
    try (Response response = httpClient.newCall(request).execute()) {
      String body = response.body() != null ? response.body().string() : "";
      if (!response.isSuccessful()) {
        // bad tenant, client or secret: shown as 401 so the batch is kept and retried after the pause
        throw new TokenException(401, "Azure login failed (" + response.code() + "): " + truncate(body, 300));
      }
      Document json = Document.parse(body);
      Token token = new Token(json.getString("access_token"),
          Context.now() + ((Number) json.get("expires_in")).intValue() - 300);
      tokens.put(key, token);
      return token.value;
    } catch (TokenException e) {
      throw e;
    } catch (Exception e) {
      throw new TokenException(-1, "Azure login unreachable: " + e.getMessage());
    }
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

  private static final class SendResult {
    final int status;
    final String error;

    SendResult(int status, String error) {
      this.status = status;
      this.error = error;
    }

    /** Azure down, throttling, or rejecting our credentials or role: nothing is wrong with the batch itself. */
    boolean isOutage() {
      return status < 0 || status >= 500 || status == 401 || status == 403 || status == 408 || status == 429;
    }
  }

  private static final class Token {
    final String value;
    final int expiresAt;

    Token(String value, int expiresAt) {
      this.value = value;
      this.expiresAt = expiresAt;
    }
  }

  private static final class TokenException extends Exception {
    final int status;

    TokenException(int status, String message) {
      super(message);
      this.status = status;
    }
  }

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
    Document saved = integrations().find(eq("_id", configId(accountId))).first();
    return saved != null && saved.getString("clientSecret") != null ? saved.getString("clientSecret") : "";
  }

  private static String trimSlash(String url) {
    String trimmed = url.trim();
    while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
    return trimmed;
  }

  private static String bodySnippet(Response response) {
    try {
      return response.body() != null ? truncate(response.body().string(), 300) : "";
    } catch (Exception e) {
      return "";
    }
  }

  private static String truncate(String s, int max) {
    return s.length() <= max ? s : s.substring(0, max) + "...";
  }

  private static int bytes(Document row) {
    return row.toJson(RELAXED).getBytes(StandardCharsets.UTF_8).length;
  }

  private static boolean isBlank(String s) {
    return s == null || s.trim().isEmpty();
  }

  private static String configId(String accountId) {
    return accountId + "_" + DESTINATION;
  }

  private static MongoCollection<Document> integrations() {
    return common(MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS);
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
