package com.akto.utils.endpoint_vuln;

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
    // CPE 2.3 field order: cpe:2.3:part:vendor:product:version:update:edition:language:sw_edition:target_sw:target_hw:other, so target_sw is index 10
    private static final int TARGET_SW_FIELD_INDEX = 10;
    // installed-app names carry noise the CPE dictionary will not match: bitness and edition qualifiers in brackets, and locale suffixes like "- en-us"
    private static final Pattern NOISE = Pattern.compile(
            "[\\(\\[][^\\)\\]]*[\\)\\]]|-\\s*[a-z]{2}-[a-z]{2}\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_TOKEN = Pattern.compile("^[\\d.\\-]+$");

    private static long lastRequestTs = 0L;

    // an app NVD has no confident product match for has no NVD CVEs, which is an empty list; only a failed call throws
    public static List<String> queryVulnerabilityIds(String appName, String version) throws IOException {
        String normalizedName = normalize(appName);
        if (normalizedName.isEmpty()) {
            return Collections.emptyList();
        }

        String[] vendorProduct = resolveVendorProduct(normalizedName);
        if (vendorProduct == null) {
            return Collections.emptyList();
        }

        String cpeName = "cpe:2.3:a:" + vendorProduct[0] + ":" + vendorProduct[1] + ":" + version + ":*:*:*:*:*:*:*";
        return queryCves(cpeName, vendorProduct[0], vendorProduct[1]);
    }

    static String normalize(String appName) {
        if (appName == null) {
            return "";
        }
        String cleaned = NOISE.matcher(appName).replaceAll(" ").trim().replaceAll("\\s+", " ");
        return cleaned.isEmpty() ? appName.trim() : cleaned;
    }

    // the first CPE dictionary result whose vendor and product cover a majority of the app name's significant words, or null for no confident match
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
            if (parts.length < 6) {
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
        int matches = 0;
        for (String word : significantWords) {
            if (lowerCandidate.contains(word)) {
                matches++;
            }
        }
        return matches * 2 >= significantWords.size();
    }

    @SuppressWarnings("unchecked")
    private static List<String> queryCves(String cpeName, String vendor, String product) throws IOException {
        HttpUrl url = HttpUrl.parse(NVD_CVE_URL).newBuilder().addQueryParameter("cpeName", cpeName).build();

        Map<String, Object> responseMap = get(url);
        if (!(responseMap.get("vulnerabilities") instanceof List)) {
            throw new IOException("NVD CVE answer has no vulnerabilities list");
        }

        List<String> ids = new ArrayList<>();
        for (Object entry : (List<Object>) responseMap.get("vulnerabilities")) {
            if (!(entry instanceof Map)) {
                continue;
            }
            Object cve = ((Map<String, Object>) entry).get("cve");
            if (!(cve instanceof Map)) {
                continue;
            }
            Map<String, Object> cveMap = (Map<String, Object>) cve;

            // NVD also matches a CVE that lists our CPE only as a platform context (vulnerable:false), so only a CVE that names our product as vulnerable counts
            if (!isVulnerableForProduct(cveMap, vendor, product)) {
                continue;
            }

            Object id = cveMap.get("id");
            if (id != null) {
                ids.add(id.toString());
            }
        }
        return ids;
    }

    @SuppressWarnings("unchecked")
    static boolean isVulnerableForProduct(Map<String, Object> cve, String vendor, String product) {
        String criteriaPrefix = "cpe:2.3:a:" + vendor + ":" + product + ":";
        Object configurations = cve.get("configurations");
        if (!(configurations instanceof List)) {
            return false;
        }

        for (Object configObj : (List<Object>) configurations) {
            if (!(configObj instanceof Map)) {
                continue;
            }
            Object nodes = ((Map<String, Object>) configObj).get("nodes");
            if (!(nodes instanceof List)) {
                continue;
            }

            for (Object nodeObj : (List<Object>) nodes) {
                if (!(nodeObj instanceof Map)) {
                    continue;
                }
                Object cpeMatches = ((Map<String, Object>) nodeObj).get("cpeMatch");
                if (!(cpeMatches instanceof List)) {
                    continue;
                }

                for (Object matchObj : (List<Object>) cpeMatches) {
                    if (!(matchObj instanceof Map)) {
                        continue;
                    }
                    Map<String, Object> match = (Map<String, Object>) matchObj;
                    Object criteria = match.get("criteria");
                    Object vulnerable = match.get("vulnerable");
                    if (criteria == null || !criteria.toString().startsWith(criteriaPrefix) || !Boolean.TRUE.equals(vulnerable)) {
                        continue;
                    }

                    // our query wildcards target_sw, so a plugin or extension edition with its own version track must not match a desktop install of the same product
                    String[] fields = criteria.toString().split(":");
                    String targetSw = fields.length > TARGET_SW_FIELD_INDEX ? fields[TARGET_SW_FIELD_INDEX] : "*";
                    if ("*".equals(targetSw)) {
                        return true;
                    }
                }
            }
        }
        return false;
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
