package com.akto.utils.endpoint_vuln;

import com.akto.dto.monitoring.CveFinding;
import com.akto.util.AiAppCatalog;
import com.akto.util.CveSeverity;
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

    // OSV needs the ecosystem and package an app is published under, and a query by name alone matches nothing or an unrelated package, so only an app the reviewed AI app list knows as a package is asked about
    public static List<CveFinding> queryFindings(String appName, String version) throws IOException {
        String[] ecosystemAndPackage = AiAppCatalog.osvPackageOf(appName);
        if (ecosystemAndPackage == null) {
            return Collections.emptyList();
        }
        Map<String, Object> pkg = new HashMap<>();
        pkg.put("name", ecosystemAndPackage[1]);
        pkg.put("ecosystem", ecosystemAndPackage[0]);

        Map<String, Object> body = new HashMap<>();
        body.put("version", version);
        body.put("package", pkg);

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
            return extractFindings(responseMap);
        }
    }

    // an answer with no "vulns" is "nothing known", which OSV sends as an empty object
    @SuppressWarnings("unchecked")
    static List<CveFinding> extractFindings(Map<String, Object> response) {
        if (response == null || !(response.get("vulns") instanceof List)) {
            return Collections.emptyList();
        }
        List<CveFinding> findings = new ArrayList<>();
        for (Object vulnObj : (List<Object>) response.get("vulns")) {
            // a withdrawn advisory was found not to be a vulnerability
            if (vulnObj instanceof Map && ((Map<String, Object>) vulnObj).get("id") != null && ((Map<String, Object>) vulnObj).get("withdrawn") == null) {
                findings.add(CveSeverity.fromOsvVuln((Map<String, Object>) vulnObj));
            }
        }
        return findings;
    }
}
