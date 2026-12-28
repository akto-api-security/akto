package com.akto.threat.backend.tasks;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;

import com.akto.dao.context.Context;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.akto.util.DbNames;
import com.akto.util.http_util.CoreHTTPClient;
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
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.bson.BsonDocument;
import org.bson.BsonDocumentWriter;
import org.bson.BsonString;
import org.bson.Document;
import org.bson.codecs.EncoderContext;
import org.bson.conversions.Bson;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;

/**
 * Forwards malicious events to IBM QRadar. An http(s):// URL posts {"events":[...]} batches to an HTTP Receiver log
 * source; a tcp:// or tls:// URL writes one syslog line per event, in LEEF 2.0, to a TCP or TLS Syslog log source.
 *
 * Events are queued in the per-account siem_outbox collection before they are stored, and leave it only after
 * QRadar answers 2xx (syslog has no reply: after the batch is written and the connection closed cleanly), so a
 * QRadar outage or a pod restart never loses one. A batch keeps the same events across retries (pinned by batchId),
 * and one pod sends at a time (siem_forwarder_lock). A batch is resent only if we crash or lose QRadar's reply after
 * it accepted the batch; every event carries its _id so repeats are identifiable.
 */
public class QRadarForwarder {

  private static final LoggerMaker logger = new LoggerMaker(QRadarForwarder.class, LogDb.THREAT_DETECTION);

  private static final String DESTINATION = "qradar";
  private static final String PENDING = "PENDING", SENDING = "SENDING", FAILED = "FAILED";
  private static final int BATCH_SIZE = 200;
  // a full batch stays under 1 MB: 200 x 4900 bytes plus the {"events":[...]} wrapper
  private static final int MAX_EVENT_BYTES = 4900;
  // QRadar's default max TCP syslog payload is 4096 bytes; the LEEF part gets this, the syslog header the rest
  private static final int MAX_SYSLOG_EVENT_BYTES = 4000;
  private static final String SYSLOG_HEADER = "<134>1 %s akto akto-threat-detection - - - "; // RFC 5424, local0.info
  private static final String LEEF_HEADER = "LEEF:2.0|Akto|API Threat Detection|1.0|%s|^|"; // ^ separates attributes
  private static final String LEEF_TIME_FORMAT = "MMM dd yyyy HH:mm:ss.SSS z";
  private static final DateTimeFormatter LEEF_TIME =
      DateTimeFormatter.ofPattern(LEEF_TIME_FORMAT, Locale.ENGLISH).withZone(ZoneId.of("UTC"));
  // fields renamed to QRadar's LEEF keys (cat, src, url) or to clearer names; the rest keep their Mongo names
  private static final Map<String, String> LEEF_KEYS = Map.of(
      "category", "cat", "latestApiIp", "src", "latestApiEndpoint", "url", "latestApiMethod", "requestMethod",
      "host", "dstHost", "type", "detectionType", "_id", "eventId", "latestApiCollectionId", "apiCollectionId");
  private static final String TRUNCATED = "...[truncated]";
  private static final int MAX_ATTEMPTS = 3; // only for batches QRadar rejects; outages never use up attempts
  private static final int MAX_BATCHES_PER_TICK = 25;
  private static final int TICK_SECONDS = 5;
  private static final int LOCK_SECONDS = 60; // well above one send (callTimeout 15s), renewed before every batch
  private static final int PAUSE_SECONDS = 300;
  private static final int CONFIG_TTL_SECONDS = 60;
  private static final int OUTBOX_TTL_DAYS = 7; // bounds the outbox through a long outage or repeated rejections

  private static final MediaType JSON = MediaType.parse("application/json");
  private static final JsonWriterSettings RELAXED = JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build();
  private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder()
      .connectTimeout(5, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .callTimeout(15, TimeUnit.SECONDS)
      .build();
  // socket writes have no timeout, so a receiver that stops reading is cut off here, like the HTTP callTimeout
  private static final int SYSLOG_SEND_SECONDS = 15;
  private static final ScheduledExecutorService syslogDeadlines = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread t = new Thread(r, "qradar-syslog-deadline");
    t.setDaemon(true);
    return t;
  });
  private static final String OWNER = System.getenv().getOrDefault("HOSTNAME", "threat-backend") + ":" + UUID.randomUUID();

  private static MongoClient mongoClient;
  private static volatile Map<String, Document> enabledConfigs = Collections.emptyMap();
  private static volatile int configsFetchedAt = 0;
  private static final Set<String> indexedAccounts = ConcurrentHashMap.newKeySet();
  private static final Map<String, Integer> pausedUntil = new ConcurrentHashMap<>();

  public static void start(MongoClient client) {
    init(client);
    Executors.newSingleThreadScheduledExecutor()
        .scheduleWithFixedDelay(QRadarForwarder::tick, TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
  }

  /** Without the scheduler, so tests can call tick() themselves. */
  static void init(MongoClient client) {
    mongoClient = client;
  }

  /** Called before the event is stored. Never throws: a QRadar problem must not stop Akto storing the event. */
  public static void enqueue(String accountId, MaliciousEventDto event) {
    if (mongoClient == null) return;
    try {
      Document config = enabledConfigs().get(accountId);
      if (config == null) return;
      if (event.getId() == null) event.setId(UUID.randomUUID().toString()); // outbox key; same as the builder assigns
      ensureIndexes(accountId);
      outbox(accountId).insertOne(new Document("_id", event.getId() + ":" + DESTINATION)
          .append("destination", DESTINATION)
          .append("status", PENDING)
          .append("attempts", 0)
          .append("createdAt", new Date()) // a Date, so the TTL index can expire it
          .append("event", toSiemEvent(accountId, event, isSyslog(config.getString("url")))));
    } catch (MongoWriteException e) {
      if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) { // duplicate = already queued
        logger.errorAndAddToDb("QRadar: could not queue event " + event.getId() + " for account " + accountId + ": " + e.getMessage());
      }
    } catch (Exception e) {
      logger.errorAndAddToDb("QRadar: could not queue event " + event.getId() + " for account " + accountId + ": " + e.getMessage());
    }
  }

  // ---- settings, used by DashboardRouter ----

  public static Document fetchConfig(String accountId) {
    Document config = integrations().find(eq("_id", configId(accountId))).first();
    if (config == null) return new Document();
    config.remove("authToken");
    return config;
  }

  /** A blank authToken keeps the saved one, since fetchConfig never returns it. */
  public static void saveConfig(String accountId, String url, String authToken, boolean enabled) {
    List<Bson> updates = new ArrayList<>();
    updates.add(Updates.set("accountId", Integer.parseInt(accountId)));
    updates.add(Updates.set("type", DESTINATION));
    updates.add(Updates.set("url", url));
    updates.add(Updates.set("enabled", enabled));
    if (authToken != null && !authToken.isEmpty()) updates.add(Updates.set("authToken", authToken));
    integrations().updateOne(eq("_id", configId(accountId)), Updates.combine(updates), new UpdateOptions().upsert(true));
    if (!enabled) outbox(accountId).deleteMany(eq("destination", DESTINATION));
    configsFetchedAt = 0;
  }

  /** Sends one sample event; returns null on success, else the error. */
  public static String sendTestEvent(String accountId, String url, String authToken) {
    if (authToken == null || authToken.isEmpty()) {
      Document saved = integrations().find(eq("_id", configId(accountId))).first();
      authToken = saved != null ? saved.getString("authToken") : null;
    }
    MaliciousEventDto sample = MaliciousEventDto.newBuilder()
        .setFilterId("AktoTestEvent").setCategory("TEST").setSubCategory("TEST").setSeverity("LOW")
        .setActor("0.0.0.0").setLatestApiIp("0.0.0.0").setLatestApiEndpoint("/akto/test")
        .setDetectedAt(Context.now()).setStatus(MaliciousEventDto.Status.ACTIVE).build();
    return send(url, authToken, Collections.singletonList(toSiemEvent(accountId, sample, isSyslog(url)))).error;
  }

  // ---- forwarding loop ----

  static void tick() {
    try {
      Map<String, Document> configs = enabledConfigs();
      if (configs.isEmpty()) return;
      for (Map.Entry<String, Document> entry : configs.entrySet()) {
        if (Context.now() < pausedUntil.getOrDefault(entry.getKey(), 0)) continue;
        drain(entry.getKey(), entry.getValue());
      }
    } catch (Throwable t) {
      logger.errorAndAddToDb("QRadar forwarder tick failed: " + t.getMessage());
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

    List<Document> events = new ArrayList<>();
    for (Document item : items) events.add(item.get("event", Document.class));

    SendResult result = send(config.getString("url"), config.getString("authToken"), events);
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

  private static SendResult send(String url, String authToken, List<?> events) {
    return isSyslog(url) ? sendSyslog(URI.create(url), events) : post(url, authToken, toBody(events));
  }

  /** {"events":[...]}: the log source uses Event Parsing Method "Event Per JSON Array" with JSON Path /"events". */
  private static String toBody(List<?> events) {
    return new Document("events", events).toJson(RELAXED);
  }

  /**
   * One RFC 5424 line per event, with a LEEF body, on a connection opened for this batch. Syslog has no reply, so a
   * clean write and close counts as delivered; any failure is an outage and the same batch is resent later.
   */
  private static SendResult sendSyslog(URI uri, List<?> events) {
    Socket plain = new Socket();
    ScheduledFuture<?> deadline = syslogDeadlines.schedule(() -> closeQuietly(plain), SYSLOG_SEND_SECONDS, TimeUnit.SECONDS);
    try {
      plain.connect(new InetSocketAddress(uri.getHost(), uri.getPort()), 5000);
      plain.setSoTimeout(10000);
      Socket socket = plain;
      if ("tls".equalsIgnoreCase(uri.getScheme())) {
        SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
            .createSocket(plain, uri.getHost(), uri.getPort(), true);
        SSLParameters params = ssl.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS"); // check the certificate matches the host
        ssl.setSSLParameters(params);
        socket = ssl;
      }
      try (Writer out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
        // RFC 5424 allows at most 6 fractional digits; Instant.toString can print 9
        String header = String.format(SYSLOG_HEADER, Instant.now().truncatedTo(ChronoUnit.MILLIS));
        for (Object event : events) out.write(header + toLeef(asDocument(event)) + "\n");
      }
      return new SendResult(0, null);
    } catch (Exception e) {
      return new SendResult(-1, "QRadar unreachable: " + e.getMessage());
    } finally {
      deadline.cancel(false);
      closeQuietly(plain);
    }
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (Exception ignored) {
    }
  }

  /** LEEF 2.0; QRadar maps cat, sev, src, url and devTime to its own fields, and keeps the rest as custom keys. */
  private static String toLeef(Document event) {
    StringBuilder leef = new StringBuilder(String.format(LEEF_HEADER, String.valueOf(event.get("filterId")).replace("|", "\\|")));
    appendLeef(leef, "sev", severityScore(event.getString("severity")));
    if (event.get("detectedAt") instanceof Number) {
      appendLeef(leef, "devTime", LEEF_TIME.format(Instant.ofEpochSecond(((Number) event.get("detectedAt")).longValue())));
      appendLeef(leef, "devTimeFormat", LEEF_TIME_FORMAT);
    }
    for (Map.Entry<String, Object> field : event.entrySet()) {
      if (field.getKey().equals("filterId") || field.getKey().equals("detectedAt")) continue;
      appendLeef(leef, LEEF_KEYS.getOrDefault(field.getKey(), field.getKey()), field.getValue());
    }
    return leef.toString();
  }

  /** Skips empty values; escapes the ^ separator and line breaks so an event stays on one line. */
  private static void appendLeef(StringBuilder leef, String key, Object value) {
    if (value == null || value.toString().isEmpty()) return;
    String text = value.toString();
    if (value instanceof Document || value instanceof List) { // e.g. owaspCategories: as JSON, not Java's toString
      String json = new Document("v", value).toJson(RELAXED);
      text = json.substring(json.indexOf(':') + 1, json.length() - 1).trim();
    }
    String escaped = text.replace("^", "\\^").replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
    if (leef.charAt(leef.length() - 1) != '|') leef.append('^');
    leef.append(key).append('=').append(escaped);
  }

  private static Integer severityScore(String severity) {
    if (severity == null) return null;
    switch (severity) {
      case "CRITICAL": return 10;
      case "HIGH": return 8;
      case "MEDIUM": return 5;
      case "LOW": return 3;
      default: return null;
    }
  }

  private static Document asDocument(Object event) {
    return event instanceof BsonDocument ? Document.parse(((BsonDocument) event).toJson(RELAXED)) : (Document) event;
  }

  /** By prefix, not URI.create: http(s) URLs may hold characters URI rejects, and must keep working. */
  private static boolean isSyslog(String url) {
    return url.regionMatches(true, 0, "tcp://", 0, 6) || url.regionMatches(true, 0, "tls://", 0, 6);
  }

  private static SendResult post(String url, String authToken, String body) {
    Request.Builder request = new Request.Builder().url(url).post(RequestBody.create(body, JSON));
    if (authToken != null && !authToken.isEmpty()) request.addHeader("Authorization", authToken);
    try (Response response = httpClient.newCall(request.build()).execute()) {
      if (response.isSuccessful()) return new SendResult(response.code(), null);
      return new SendResult(response.code(), "QRadar responded " + response.code());
    } catch (Exception e) {
      return new SendResult(-1, "QRadar unreachable: " + e.getMessage());
    }
  }

  private static final class SendResult {
    final int status;
    final String error;

    SendResult(int status, String error) {
      this.status = status;
      this.error = error;
    }

    /** QRadar down, overloaded or rejecting our credentials: nothing is wrong with the batch itself. */
    boolean isOutage() {
      return status < 0 || status >= 500 || status == 401 || status == 403 || status == 408 || status == 429;
    }
  }

  // ---- helpers ----

  private static Map<String, Document> enabledConfigs() {
    if (Context.now() - configsFetchedAt >= CONFIG_TTL_SECONDS) {
      Map<String, Document> configs = new HashMap<>();
      for (Document config : integrations().find(and(eq("type", DESTINATION), eq("enabled", true)))) {
        configs.put(String.valueOf(config.getInteger("accountId")), config);
      }
      enabledConfigs = configs;
      configsFetchedAt = Context.now();
    }
    return enabledConfigs;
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
    logger.errorAndAddToDb("QRadar forwarding failed for account " + accountId + ": " + error);
  }

  /**
   * The document stored in malicious_events, encoded with the same codec MaliciousEventDao writes with.
   * Only latestApiOrig may be shortened, so the event as sent (JSON, or LEEF for syslog) fits; Mongo keeps the full copy.
   */
  private static BsonDocument toSiemEvent(String accountId, MaliciousEventDto event, boolean syslog) {
    int maxBytes = syslog ? MAX_SYSLOG_EVENT_BYTES : MAX_EVENT_BYTES;
    BsonDocument encoded = new BsonDocument();
    MaliciousEventDao.instance.getCollection(accountId).getCodecRegistry().get(MaliciousEventDto.class)
        .encode(new BsonDocumentWriter(encoded), event, EncoderContext.builder().build());
    // latestApiOrig holds the full request/response; it is the only field that can grow, so trim it to fit
    String orig = event.getLatestApiOrig();
    if (orig != null && sentBytes(encoded, syslog) > maxBytes) {
      // longest prefix that fits; escapes and non-ASCII make bytes != chars, so search rather than compute
      int lo = 0, hi = orig.length();
      while (lo < hi) {
        int mid = (lo + hi + 1) >>> 1;
        encoded.put("latestApiOrig", new BsonString(orig.substring(0, mid) + TRUNCATED));
        if (sentBytes(encoded, syslog) <= maxBytes) lo = mid; else hi = mid - 1;
      }
      if (lo > 0 && Character.isHighSurrogate(orig.charAt(lo - 1))) lo--; // don't split an emoji or similar
      encoded.put("latestApiOrig", new BsonString(orig.substring(0, lo) + TRUNCATED));
    }
    return encoded;
  }

  private static int sentBytes(BsonDocument doc, boolean syslog) {
    String json = doc.toJson(RELAXED);
    return (syslog ? toLeef(Document.parse(json)) : json).getBytes(StandardCharsets.UTF_8).length;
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
