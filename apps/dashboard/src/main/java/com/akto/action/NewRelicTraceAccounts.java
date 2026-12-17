package com.akto.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class NewRelicTraceAccounts {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).callTimeout(5, TimeUnit.SECONDS).build();
    private static final MediaType JSON_TYPE = MediaType.parse("application/json");
    // https://docs.newrelic.com/docs/apis/intro-apis/new-relic-api-keys/#user-key
    // https://docs.newrelic.com/docs/apis/nerdgraph/get-started/introduction-new-relic-nerdgraph/#endpoints
    private static final Map<String, String> ENDPOINTS = Map.of(
            "us", "https://api.newrelic.com/graphql",
            "eu", "https://api.eu.newrelic.com/graphql",
            "jp", "https://api.jp.newrelic.com/graphql");

    final String region;
    final List<Map<String, String>> accounts;

    private NewRelicTraceAccounts(String region, List<Map<String, String>> accounts) {
        this.region = region;
        this.accounts = accounts;
    }

    static NewRelicTraceAccounts discover(String key, String knownRegion) throws IOException {
        if (!key.matches("NRAK-[A-Za-z0-9]+")) {
            throw new IllegalArgumentException("Enter a New Relic User API key.");
        }
        List<String> regions = ENDPOINTS.containsKey(knownRegion) ? List.of(knownRegion) : List.of("us", "eu", "jp");
        for (String region : regions) {
            Request request = new Request.Builder().url(ENDPOINTS.get(region)).header("API-Key", key)
                    .post(RequestBody.create("{\"query\":\"{ actor { accounts { id name } } }\"}", JSON_TYPE)).build();
            try (Response response = HTTP.newCall(request).execute()) {
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null) continue;
                JsonNode payload = JSON.readTree(body.byteStream());
                if (payload == null) continue;
                JsonNode rows = payload.path("data").path("actor").path("accounts");
                if (!rows.isArray()) continue;
                List<Map<String, String>> accounts = new ArrayList<>();
                for (JsonNode row : rows) {
                    if (row.path("id").asInt() > 0) {
                        accounts.add(Map.of("id", row.path("id").asText(), "name", row.path("name").asText("")));
                    }
                }
                if (!accounts.isEmpty()) return new NewRelicTraceAccounts(region, accounts);
            } catch (IOException e) {
                if (regions.size() == 1) throw e;
            }
        }
        throw new IOException("New Relic returned no accessible accounts for this key.");
    }
}
