package com.akto.utils.endpoint_vuln;

import com.akto.util.http_util.CoreHTTPClient;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The dashboard's OSV.dev lookup (cyborg cannot depend on the dashboard), except that a failed lookup throws instead of returning no CVEs. */
public class OsvClient {

    private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder().build();
    private static final Gson gson = new Gson();

    private static final String OSV_QUERY_URL = "https://api.osv.dev/v1/query";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    // no ecosystem is sent: installed app names span arbitrary desktop software, so this is a best-effort name match across every ecosystem OSV knows
    public static List<String> queryVulnerabilityIds(String appName, String version) throws IOException {
        Map<String, Object> body = new HashMap<>();
        body.put("version", version);
        body.put("package", Collections.singletonMap("name", appName));

        Request request = new Request.Builder().url(OSV_QUERY_URL).post(RequestBody.create(gson.toJson(body), JSON)).build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (response.body() == null) {
                throw new IOException("OSV.dev sent no body for " + appName + "#" + version);
            }
            String jsonData = response.body().string();
            if (!response.isSuccessful()) {
                throw new IOException("OSV.dev HTTP " + response.code());
            }

            Type type = new TypeToken<Map<String, Object>>() {}.getType();
            Map<String, Object> responseMap = gson.fromJson(jsonData, type);
            return extractVulnIds(responseMap);
        }
    }

    // an answer with no "vulns" is "nothing known", which OSV sends as an empty object
    @SuppressWarnings("unchecked")
    static List<String> extractVulnIds(Map<String, Object> response) {
        if (response == null || !(response.get("vulns") instanceof List)) {
            return Collections.emptyList();
        }
        List<String> ids = new ArrayList<>();
        for (Object vulnObj : (List<Object>) response.get("vulns")) {
            if (vulnObj instanceof Map) {
                Object id = ((Map<String, Object>) vulnObj).get("id");
                if (id != null) {
                    ids.add(id.toString());
                }
            }
        }
        return ids;
    }
}
