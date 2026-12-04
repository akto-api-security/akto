package com.akto.utils.endpoint_vuln;

import com.akto.dto.monitoring.CveFinding;
import com.akto.util.AiAppCatalog;
import com.akto.util.CveSeverity;
import com.akto.util.NvdCveFilter;
import com.akto.util.http_util.CoreHTTPClient;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The dashboard's NVD lookup (cyborg cannot depend on the dashboard), except that a failed lookup throws instead of returning no CVEs; NVD indexes by CPE, so a lookup is two calls: the app's vendor and product, then the CVEs for that vendor, product and version. */
public class NvdClient {

    private static final OkHttpClient httpClient = CoreHTTPClient.client.newBuilder().build();
    private static final Gson gson = new Gson();

    private static final String NVD_CPE_URL = "https://services.nvd.nist.gov/rest/json/cpes/2.0";
    private static final String NVD_CVE_URL = "https://services.nvd.nist.gov/rest/json/cves/2.0";
    private static final String NVD_API_KEY = System.getenv("NVD_API_KEY");
    // NVD allows 5 requests per 30s without a key and 50 with one, and a lookup makes 2 calls, so calls are spaced to stay under whichever applies
    private static final long MIN_INTERVAL_MILLIS = (NVD_API_KEY != null && !NVD_API_KEY.isEmpty()) ? 700 : 6500;
    private static final int CVES_PER_PAGE = 2000;
    // an app with more CVEs than this is cut off, which is far beyond what any real app has
    private static final int MAX_PAGES = 5;
    // installed-app names carry noise the CPE dictionary will not match: bitness and edition qualifiers in brackets, and locale suffixes like "- en-us"
    private static final Pattern NOISE = Pattern.compile(
            "[\\(\\[][^\\)\\]]*[\\)\\]]|-\\s*[a-z]{2}-[a-z]{2}\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_TOKEN = Pattern.compile("^[\\d.\\-]+$");

    private static long lastRequestTs = 0L;

    // an app NVD has no confident product match for has no NVD CVEs, which is an empty list; only a failed call throws
    public static List<CveFinding> queryFindings(String appName, String version) throws IOException {
        String normalizedName = normalize(appName);
        if (normalizedName.isEmpty()) {
            return Collections.emptyList();
        }

        // the reviewed AI app list says exactly which product an app is; only an app it does not cover is guessed from its name
        String[] vendorProduct = AiAppCatalog.nvdProductOf(appName);
        if (vendorProduct == null) {
            vendorProduct = resolveVendorProduct(normalizedName);
        }
        if (vendorProduct == null) {
            return Collections.emptyList();
        }

        String cpeName = "cpe:2.3:a:" + vendorProduct[0] + ":" + vendorProduct[1] + ":" + version + ":*:*:*:*:*:*:*";
        return queryCves(cpeName, vendorProduct[0], vendorProduct[1], version);
    }

    static String normalize(String appName) {
        if (appName == null) {
            return "";
        }
        String cleaned = NOISE.matcher(appName).replaceAll(" ").trim().replaceAll("\\s+", " ");
        return cleaned.isEmpty() ? appName.trim() : cleaned;
    }

    // the first application CPE dictionary result whose vendor and product cover every significant word of the app name, or null for no confident match
    @SuppressWarnings("unchecked")
    private static String[] resolveVendorProduct(String normalizedName) throws IOException {
        HttpUrl url = HttpUrl.parse(NVD_CPE_URL).newBuilder()
                .addQueryParameter("keywordSearch", normalizedName)
                .addQueryParameter("resultsPerPage", "5")
                .build();

        Map<String, Object> responseMap = get(url);
        if (!(responseMap.get("products") instanceof List)) {
            throw new IOException("NVD CPE answer has no products list");
        }

        List<String> significantWords = significantWords(normalizedName);
        if (significantWords.isEmpty()) {
            return null;
        }

        for (Object productObj : (List<Object>) responseMap.get("products")) {
            if (!(productObj instanceof Map)) {
                continue;
            }
            Object cpeObj = ((Map<String, Object>) productObj).get("cpe");
            if (!(cpeObj instanceof Map)) {
                continue;
            }
            Object cpeNameObj = ((Map<String, Object>) cpeObj).get("cpeName");
            if (cpeNameObj == null) {
                continue;
            }

            String[] parts = cpeNameObj.toString().split(":");
            // the dictionary also lists operating systems and hardware, which an installed app is not
            if (parts.length < 6 || !"a".equals(parts[2])) {
                continue;
            }
            String vendor = parts[3];
            String product = parts[4];

            if (matchesSignificantWords(vendor + " " + product.replace('_', ' '), significantWords)) {
                return new String[]{vendor, product};
            }
        }
        return null;
    }

    // version-like tokens carry no brand and never appear in a CPE vendor or product, so they are not counted
    static List<String> significantWords(String normalizedName) {
        List<String> words = new ArrayList<>();
        for (String word : normalizedName.toLowerCase().split("\\s+")) {
            if (word.length() > 2 && !NUMERIC_TOKEN.matcher(word).matches()) {
                words.add(word);
            }
        }
        return words;
    }

    static boolean matchesSignificantWords(String candidate, List<String> significantWords) {
        String lowerCandidate = candidate.toLowerCase();
        for (String word : significantWords) {
            if (!lowerCandidate.contains(word)) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static List<CveFinding> queryCves(String cpeName, String vendor, String product, String version) throws IOException {
        List<CveFinding> findings = new ArrayList<>();
        int startIndex = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            // noRejected: NVD would otherwise also send the CVEs it has since rejected
            HttpUrl url = HttpUrl.parse(NVD_CVE_URL).newBuilder()
                    .addQueryParameter("cpeName", cpeName)
                    .addQueryParameter("noRejected", null)
                    .addQueryParameter("resultsPerPage", String.valueOf(CVES_PER_PAGE))
                    .addQueryParameter("startIndex", String.valueOf(startIndex))
                    .build();

            Map<String, Object> responseMap = get(url);
            if (!(responseMap.get("vulnerabilities") instanceof List)) {
                throw new IOException("NVD CVE answer has no vulnerabilities list");
            }

            List<Object> entries = (List<Object>) responseMap.get("vulnerabilities");
            for (Object entry : entries) {
                if (!(entry instanceof Map)) {
                    continue;
                }
                Object cve = ((Map<String, Object>) entry).get("cve");
                if (!(cve instanceof Map)) {
                    continue;
                }
                Map<String, Object> cveMap = (Map<String, Object>) cve;

                // a CVE counts only when it is still valid, names this product as vulnerable at this very version, and is not about the mobile build alone
                if (cveMap.get("id") == null || NvdCveFilter.isRejected(cveMap) || !NvdCveFilter.affectsVersion(cveMap, vendor, product, version) || !NvdCveFilter.runsOnDesktop(cveMap)) {
                    continue;
                }
                findings.add(CveSeverity.fromNvdCve(cveMap));
            }

            startIndex += entries.size();
            Object total = responseMap.get("totalResults");
            if (entries.isEmpty() || !(total instanceof Number) || startIndex >= ((Number) total).intValue()) {
                break;
            }
        }
        return findings;
    }

    private static Map<String, Object> get(HttpUrl url) throws IOException {
        throttle();

        Request.Builder requestBuilder = new Request.Builder().url(url).get();
        if (NVD_API_KEY != null && !NVD_API_KEY.isEmpty()) {
            requestBuilder.addHeader("apiKey", NVD_API_KEY);
        }

        try (Response response = httpClient.newCall(requestBuilder.build()).execute()) {
            if (response.body() == null) {
                throw new IOException("NVD sent no body");
            }
            String jsonData = response.body().string();
            if (!response.isSuccessful()) {
                throw new IOException("NVD HTTP " + response.code());
            }

            Type type = new TypeToken<Map<String, Object>>() {}.getType();
            Map<String, Object> parsed = gson.fromJson(jsonData, type);
            if (parsed == null) {
                throw new IOException("NVD sent an empty answer");
            }
            return parsed;
        }
    }

    private static synchronized void throttle() {
        long waitMillis = MIN_INTERVAL_MILLIS - (System.currentTimeMillis() - lastRequestTs);
        if (waitMillis > 0) {
            try {
                Thread.sleep(waitMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lastRequestTs = System.currentTimeMillis();
    }
}
