package com.akto.siem;

import com.akto.dao.context.Context;
import com.akto.util.http_util.CoreHTTPClient;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;

/** The Azure Monitor transport shared by the threat forwarder and audit cron. */
public final class SentinelLogsClient {
  private SentinelLogsClient() {}

  private static final String API_VERSION = "2023-01-01"; // the Logs Ingestion API's only GA version
  private static final String SCOPE = "https://monitor.azure.com/.default";
  private static final String LOGIN_URL = System.getenv().getOrDefault("SENTINEL_LOGIN_URL", "https://login.microsoftonline.com");
  private static final MediaType JSON = MediaType.parse("application/json");
  private static final JsonWriterSettings RELAXED = JsonWriterSettings.builder().outputMode(JsonMode.RELAXED).build();
  private static final Map<String, Token> tokens = new ConcurrentHashMap<>();
  private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder()
      .connectTimeout(5, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .callTimeout(15, TimeUnit.SECONDS)
      .build();


  public static SendResult send(Document config, String streamName, List<Document> rows, BooleanSupplier canSend) {
    String tokenKey = config.getString("tenantId") + ":" + config.getString("clientId") + ":" + config.getString("clientSecret").hashCode();
    String token;
    try {
      token = token(tokenKey, config);
    } catch (TokenException e) {
      return new SendResult(e.status, e.getMessage());
    }

    String url = config.getString("ingestionUrl") + "/dataCollectionRules/" + config.getString("dcrImmutableId")
        + "/streams/" + streamName + "?api-version=" + API_VERSION;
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

  public static final class SendResult {
    final int status;
    public final String error;

    SendResult(int status, String error) {
      this.status = status;
      this.error = error;
    }

    /** Azure down, throttling, or rejecting our credentials or role: nothing is wrong with the batch itself. */
    public boolean isOutage() {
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

}
