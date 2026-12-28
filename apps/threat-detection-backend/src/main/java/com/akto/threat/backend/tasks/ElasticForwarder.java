package com.akto.threat.backend.tasks;

import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.threat.backend.db.ElasticConfig;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.util.http_util.CoreHTTPClient;
import com.mongodb.client.MongoClient;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;

/**
 * Forwards ENDPOINT and AGENTIC malicious events to an Elasticsearch data stream through the _bulk API.
 *
 * Elasticsearch answers 200 even when it refuses events, so each event's own result decides what happens to it. Every
 * event is created with its Akto id: a resend answers 409, except after the stream has rolled over, when it is stored
 * twice. Queueing, retries and dead-lettering are SiemOutbox's.
 */
public class ElasticForwarder {

  private static final LoggerMaker logger = new LoggerMaker(ElasticForwarder.class, LogDb.THREAT_DETECTION);

  static final String DEFAULT_DATA_STREAM = "logs-akto.guardrail-activity";
  private static final Pattern DATA_STREAM = Pattern.compile("logs-([a-z0-9_.]{1,100})-([a-z0-9_.]{1,100})");
  private static final Pattern API_KEY = Pattern.compile("[A-Za-z0-9+/=_-]{1,1024}"); // the key's "encoded" value
  private static final int MAX_URL_LENGTH = 2048;
  private static final int MAX_ERROR_LENGTH = 300;
  private static final String DESTINATION = "elastic";
  private static final int TICK_SECONDS = 30;
  private static final int MAX_AGE_SECONDS = 86_400;

  private static final MediaType NDJSON = MediaType.parse("application/x-ndjson");
  private static final JsonWriterSettings RELAXED = JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build();
  private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder()
      .connectTimeout(5, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .callTimeout(15, TimeUnit.SECONDS)
      .followRedirects(false) // a redirect could lead to an address the guard refuses
      .followSslRedirects(false)
      .build();

  static SiemUrlGuard urlGuard = SiemUrlGuard.fromEnv();

  private static final SiemOutbox<ElasticConfig> queue = new SiemOutbox<>(
      DESTINATION, "Elastic", ElasticConfig.class, ElasticForwarder::deliver, TICK_SECONDS, MAX_AGE_SECONDS);

  public static void start(MongoClient client) {
    queue.start(client);
  }

  static void init(MongoClient client) {
    queue.init(client);
  }

  static void tick() {
    queue.tick();
  }

  /** Called before the event is stored. Never throws: an Elastic problem must not stop Akto storing the event. */
  public static void enqueue(String accountId, MaliciousEventDto event) {
    try {
      if (!isForwarded(event.getContextSource()) || queue.enabledConfig(accountId) == null) return;
      if (event.getId() == null) event.setId(UUID.randomUUID().toString());
      queue.add(accountId, event.getId(), ElasticEventMapper.toDocument(event));
    } catch (Exception e) {
      logger.errorAndAddToDb("Elastic: could not queue event " + event.getId() + " for account " + accountId + ": " + e.getMessage());
    }
  }

  private static boolean isForwarded(String contextSource) {
    return CONTEXT_SOURCE.ENDPOINT.name().equalsIgnoreCase(contextSource)
        || CONTEXT_SOURCE.AGENTIC.name().equalsIgnoreCase(contextSource);
  }

  // ---- settings, used by DashboardRouter ----

  /** What the dashboard may see: never the API key, only whether one is saved. */
  public static Document fetchConfig(String accountId) {
    Document view = new Document("defaultDataStream", DEFAULT_DATA_STREAM);
    ElasticConfig config = queue.savedConfig(accountId);
    if (config == null) return view;
    return view.append("url", config.getUrl())
        .append("dataStream", Objects.toString(config.getDataStream(), ""))
        .append("enabled", config.isEnabled())
        .append("apiKeySet", StringUtils.isNotBlank(config.getApiKey()));
  }

  /**
   * Returns null once saved, else what is wrong. A null dataStream or enabled leaves it unchanged, a blank dataStream
   * means the default, and a blank apiKey keeps the saved one.
   */
  public static String saveConfig(String accountId, String url, String apiKey, String dataStream, Boolean enabled) {
    ElasticConfig saved = queue.savedConfig(accountId);
    String target = normalize(url);
    String invalid = validate(saved, target, apiKey, dataStream);
    if (invalid != null) return invalid;

    List<Bson> updates = new ArrayList<>();
    // With a blank key the URL is the saved one already; writing it could undo a concurrent change of both.
    if (StringUtils.isNotBlank(apiKey)) {
      updates.add(Updates.set("url", target));
      updates.add(Updates.set("apiKey", apiKey.trim()));
    }
    if (dataStream != null) updates.add(Updates.set("dataStream", dataStream.trim()));
    queue.saveConfig(accountId, enabled != null ? enabled : saved != null && saved.isEnabled(), updates);
    return null;
  }

  /** Sends one sample event with the given (unsaved) settings; returns null on success, else the error. */
  public static String sendTestEvent(String accountId, String url, String apiKey, String dataStream) {
    ElasticConfig saved = queue.savedConfig(accountId);
    String target = normalize(url);
    String invalid = validate(saved, target, apiKey, dataStream);
    if (invalid != null) return invalid;

    String key = StringUtils.isNotBlank(apiKey) ? apiKey.trim() : saved.getApiKey();
    String stream = dataStream != null || saved == null ? dataStream : saved.getDataStream();
    Reply reply = post(target, key, streamName(stream), Collections.singletonList(testDocument()));
    if (reply.failure != null) return reply.failure;
    ItemResult result = reply.results.get(0);
    return result.status < 300 ? null
        : StringUtils.abbreviate("Elastic refused the event: " + result.status + " " + result.type + ": " + result.reason,
            MAX_ERROR_LENGTH);
  }

  /** A blank apiKey reuses the saved one, but only for the saved URL, so a key can't be sent somewhere new. */
  private static String validate(ElasticConfig saved, String url, String apiKey, String dataStream) {
    if (url.length() > MAX_URL_LENGTH) return "The URL is too long";
    String rejected = urlGuard.reject(url);
    if (rejected != null) return rejected;
    if (StringUtils.isBlank(apiKey)) {
      if (saved == null || StringUtils.isBlank(saved.getApiKey())) return "API key is required";
      if (!url.equals(saved.getUrl())) return "Enter the API key again to change the URL";
    } else if (!API_KEY.matcher(apiKey.trim()).matches()) {
      return "Paste the API key's \"encoded\" value";
    }
    if (StringUtils.isNotBlank(dataStream) && !DATA_STREAM.matcher(dataStream.trim()).matches()) {
      return "Data stream name must look like logs-<dataset>-<namespace>, using lowercase letters, numbers, dots or underscores";
    }
    return null;
  }

  private static String normalize(String url) {
    return url == null ? "" : StringUtils.stripEnd(url.trim(), "/");
  }

  private static String streamName(String configured) {
    return StringUtils.isBlank(configured) ? DEFAULT_DATA_STREAM : configured.trim();
  }

  /** event.kind is not "alert", so a test never raises an alert or passes for a detection. */
  private static Document testDocument() {
    return new Document("@timestamp", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString())
        .append("event", new Document("kind", "event").append("id", UUID.randomUUID().toString()))
        .append("message", "Akto test event")
        .append("akto", new Document("test", true));
  }

  // ---- sending ----

  private static SiemOutbox.Outcome deliver(ElasticConfig config, List<Document> events) {
    Reply reply = post(config.getUrl(), config.getApiKey(), streamName(config.getDataStream()), events);
    if (reply.failure != null) return SiemOutbox.Outcome.outage(reply.failure);

    Set<Integer> rejected = new HashSet<>();
    String error = null;
    int duplicates = 0;
    for (int i = 0; i < reply.results.size(); i++) {
      ItemResult result = reply.results.get(i);
      if (result.status == 409) {
        duplicates++;
      } else if (result.isOutage()) {
        // The batch is kept whole; events already stored answer 409 when resent.
        return SiemOutbox.Outcome.outage("Elastic refused events: " + result.status + " " + result.type);
      } else if (result.status >= 300) {
        rejected.add(i);
        error = "Elastic rejected an event: " + result.status + " " + result.type; // the reason can quote the payload
      }
    }
    if (duplicates > 0) {
      logger.info("Elastic forward: account " + config.getAccountId() + " duplicate " + duplicates);
    }
    return rejected.isEmpty() ? SiemOutbox.Outcome.delivered() : SiemOutbox.Outcome.rejected(rejected, error);
  }

  private static Reply post(String url, String apiKey, String dataStream, List<Document> events) {
    String rejected = urlGuard.reject(url); // again: the name may resolve differently than when it was saved
    if (rejected != null) return Reply.failed(rejected);
    try {
      HttpUrl target = HttpUrl.get(url).newBuilder()
          .addPathSegment(dataStream).addPathSegment("_bulk")
          .addQueryParameter("filter_path", "items.*.status,items.*.error.type,items.*.error.reason")
          .build();
      Request request = new Request.Builder().url(target)
          .post(RequestBody.create(bulkBody(dataStream, events), NDJSON))
          .addHeader("Authorization", "ApiKey " + apiKey)
          .build();
      OkHttpClient guarded = httpClient.newBuilder().dns(urlGuard.dnsFor(target.host())).build();
      try (Response response = guarded.newCall(request).execute()) {
        if (!response.isSuccessful()) return Reply.failed("Elastic responded " + response.code());
        return Reply.parse(response.body() == null ? "" : response.body().string(), events.size());
      }
    } catch (Exception e) {
      return Reply.failed("Elastic unreachable: " + e.getMessage());
    }
  }

  /** One action line and one document line per event, adding the fields that depend on when and where it is sent. */
  private static String bulkBody(String dataStream, List<Document> events) {
    Matcher name = DATA_STREAM.matcher(dataStream);
    if (!name.matches()) throw new IllegalStateException("Invalid data stream name: " + dataStream);
    // Elastic's rule looks back minutes from ingestion time, so a delayed event still raises its alert
    String ingested = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    Document stream = new Document("type", "logs").append("dataset", name.group(1)).append("namespace", name.group(2));

    StringBuilder body = new StringBuilder();
    for (Document event : events) {
      Document fields = new Document(event.get("event", Document.class));
      Document action = new Document("create", new Document("_id", fields.getString("id")));
      Document document = new Document(event).append("data_stream", stream)
          .append("event", fields.append("ingested", ingested).append("dataset", name.group(1)));
      body.append(action.toJson(RELAXED)).append('\n').append(document.toJson(RELAXED)).append('\n');
    }
    return body.toString();
  }

  /** Either why the request as a whole failed, or one result per event. */
  private static final class Reply {
    final String failure;
    final List<ItemResult> results;

    private Reply(String failure, List<ItemResult> results) {
      this.failure = failure;
      this.results = results;
    }

    static Reply failed(String failure) {
      return new Reply(failure, Collections.emptyList());
    }

    /** A reply that can't be read in full is a failure, never a delivery. */
    static Reply parse(String body, int expected) {
      try {
        List<ItemResult> results = new ArrayList<>();
        for (Document item : Document.parse(body).getList("items", Document.class)) {
          Document result = item.get("create", Document.class);
          Document error = result.get("error", new Document());
          results.add(new ItemResult(((Number) result.get("status")).intValue(), error.getString("type"), error.getString("reason")));
        }
        if (results.size() == expected) return new Reply(null, results);
      } catch (RuntimeException e) {
        logger.debug("Elastic reply could not be parsed: " + e.getMessage());
      }
      return failed("Elastic sent an unreadable reply");
    }
  }

  private static final class ItemResult {
    final int status;
    final String type;
    final String reason;

    ItemResult(int status, String type, String reason) {
      this.status = status;
      this.type = type;
      this.reason = reason;
    }

    /** Elastic down, busy, refusing our key, or unable to create the stream: nothing is wrong with the event. */
    boolean isOutage() {
      return status >= 500 || status == 401 || status == 403 || status == 404 || status == 408 || status == 429;
    }
  }
}
