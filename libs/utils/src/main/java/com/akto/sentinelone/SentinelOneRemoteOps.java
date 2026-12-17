package com.akto.sentinelone;

import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.entity.mime.MultipartEntityBuilder;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** SentinelOne RemoteOps: puts Akto's scripts in the customer's script library, runs them and reads their output. */
public class SentinelOneRemoteOps {
    public enum Platform {
        WINDOWS("windows", "Windows", "ps1", "AKTO_SENTINELONE_FEED_URL"),
        MACOS("macos", "macOS", "sh", "AKTO_SENTINELONE_MACOS_FEED_URL");

        public final String osType;
        public final String label;
        public final String extension;
        public final String feed;

        Platform(String osType, String label, String extension, String variable) {
            this.osType = osType;
            this.label = label;
            this.extension = extension;
            this.feed = System.getenv().getOrDefault(variable,
                "https://akto-endpoint-agents.s3.us-east-1.amazonaws.com/atlas-installers/sentinelone-"
                + osType + "/latest.json");
        }
    }

    // Keep the existing Windows dashboard API until it supports both platforms.
    public static final String FEED = Platform.WINDOWS.feed;

    private static final LoggerMaker logger = new LoggerMaker(SentinelOneRemoteOps.class, LogDb.DASHBOARD);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_ENTRY_BYTES = 16 * 1024 * 1024;
    private static final RequestConfig CONFIG = RequestConfig.custom()
        .setConnectTimeout(30_000).setSocketTimeout(60_000).setRedirectsEnabled(false).build();

    private final String api;
    private final String apiToken;

    public SentinelOneRemoteOps(String consoleUrl, String apiToken) {
        this.api = consoleUrl.replaceFirst("/$", "") + "/web/api/v2.1/";
        this.apiToken = apiToken;
    }

    public static class Agent {
        public final String id;
        public final String computerName;

        Agent(JsonNode node) {
            id = node.path("id").asText();
            computerName = node.path("computerName").asText();
        }
    }

    public static class Task {
        public final String id;
        public final String agentId;
        public final String agentComputerName;
        public final String status;
        public final String detailedStatus;

        Task(JsonNode node) {
            id = node.path("id").asText("");
            agentId = node.path("agentId").asText("");
            agentComputerName = node.path("agentComputerName").asText("");
            status = node.path("status").asText("");
            detailedStatus = node.path("detailedStatus").asText("");
        }
    }

    public List<Agent> listWindowsAgents(boolean onlyActive) throws IOException {
        return listAgents(Platform.WINDOWS, onlyActive);
    }

    public List<Agent> listAgents(Platform platform, boolean onlyActive) throws IOException {
        List<Agent> agents = new ArrayList<>();
        for (JsonNode node : pages("agents", "osTypes=" + platform.osType + (onlyActive ? "&isActive=true" : ""))) {
            if (platform.osType.equalsIgnoreCase(node.path("osType").asText())
                    && (!onlyActive || node.path("isActive").asBoolean(true))
                    && !node.path("id").asText("").isEmpty()) {
                agents.add(new Agent(node));
            }
        }
        return agents;
    }

    /**
     * The feed's current script ("discover" or "hooks") in the customer's script library; uploaded first
     * when it is not there yet. FileNotFoundException when Akto has not published the package.
     */
    public String deliverWindowsScript(String feed, String part) throws IOException {
        return deliverScript(Platform.WINDOWS, feed, part);
    }

    public String deliverScript(Platform platform, String feed, String part) throws IOException {
        JsonNode script = MAPPER.readTree(downloadPublic(feed)).path(part);
        String name = script.path("name").asText("");
        if (!name.matches("akto-" + part + "-" + platform.osType + "-[A-Za-z0-9._+-]+\\." + platform.extension)) {
            throw new IOException("Unexpected " + part + " script in " + feed);
        }
        String id = findScriptId(name);
        if (id != null) return id;
        byte[] content = downloadPublic(script.path("url").asText(""));
        if (!DigestUtils.sha256Hex(content).equals(script.path("sha256").asText())) {
            throw new IOException("Wrong checksum for " + name);
        }
        id = uploadScript(platform, name, content);
        logger.info("SentinelOne: uploaded " + name, LogDb.DASHBOARD);
        return id;
    }

    public String findScriptId(String name) throws IOException {
        String id = null;
        String latest = "";
        for (JsonNode script : pages("remote-scripts", "scriptName=" + encode(name))) {
            String scriptName = script.path("scriptName").asText(script.path("name").asText());
            String updated = script.path("updatedAt").asText("");
            String candidate = script.path("id").asText("");
            if (name.equals(scriptName) && !candidate.isEmpty() && (id == null || updated.compareTo(latest) > 0)) {
                id = candidate;
                latest = updated;
            }
        }
        return id;
    }

    /** Same fields as the existing upload of the discovery scripts in SentinelOneExecutor. */
    private String uploadScript(Platform platform, String name, byte[] content) throws IOException {
        JsonNode sites = request("sites", new HttpGet(api + "sites?limit=1")).path("data").path("sites");
        String siteId = sites.path(0).path("id").asText("");
        if (siteId.isEmpty()) throw new IOException("No sites found in SentinelOne");
        HttpPost post = new HttpPost(api + "remote-scripts");
        post.setEntity(MultipartEntityBuilder.create()
            .addTextBody("scriptName", name)
            .addTextBody("scriptType", "action")
            .addTextBody("scopeLevel", "site")
            .addTextBody("scopeId", siteId)
            .addTextBody("inputRequired", "false")
            .addTextBody("osTypes", platform.osType)
            .addBinaryBody("file", content, ContentType.TEXT_PLAIN, name)
            .build());
        String id = request("remote-scripts", post).path("data").path("id").asText("");
        if (id.isEmpty()) throw new IOException("SentinelOne returned no id for " + name);
        return id;
    }

    /** A small file from Akto's release feed. Sent without the SentinelOne token. */
    public byte[] downloadPublic(String url) throws IOException {
        try (CloseableHttpClient client = client(); CloseableHttpResponse response = client.execute(new HttpGet(url))) {
            int status = response.getStatusLine().getStatusCode();
            // S3 answers 403 for a file that does not exist.
            if (status == 403 || status == 404) throw new FileNotFoundException("HTTP " + status + " for " + url);
            if (status != 200) throw new IOException("HTTP " + status + " for " + url);
            return EntityUtils.toByteArray(response.getEntity());
        }
    }

    /** inputParams is put after the script's name on its command line; "" for none. */
    public String execute(String scriptId, List<String> agentIds, String description, String inputParams) throws IOException {
        ObjectNode body = MAPPER.createObjectNode();
        ObjectNode data = body.putObject("data").put("scriptId", scriptId).put("outputDestination", "SentinelCloud")
            .put("taskDescription", description);
        if (!inputParams.isEmpty()) data.put("inputParams", inputParams);
        body.putObject("filter").set("ids", MAPPER.valueToTree(agentIds));
        String parent = post("remote-scripts/execute", body).path("parentTaskId").asText("");
        if (parent.trim().isEmpty()) throw new IOException("SentinelOne execute returned no parentTaskId");
        return parent;
    }

    public List<Task> taskStatuses(String parentTaskId) throws IOException {
        List<Task> tasks = new ArrayList<>();
        for (JsonNode node : pages("remote-scripts/status", "parent_task_id=" + encode(parentTaskId))) {
            tasks.add(new Task(node));
        }
        return tasks;
    }

    public Map<String, String> fetchStdout(List<String> taskIds) throws IOException {
        ObjectNode body = MAPPER.createObjectNode();
        body.putObject("data").set("taskIds", MAPPER.valueToTree(taskIds));
        JsonNode links = post("remote-scripts/fetch-files", body).path("download_links");
        if (!links.isArray()) throw new IOException("SentinelOne fetch-files returned no download links");

        Map<String, String> outputs = new HashMap<>();
        try (CloseableHttpClient client = client()) {
            for (JsonNode link : links) {
                String id = link.path("taskId").asText("");
                if (!taskIds.contains(id)) continue;
                try {
                    String stdout = download(client, link.path("downloadUrl").asText(""));
                    if (stdout != null) outputs.put(id, stdout);
                } catch (IOException | RuntimeException ignored) {
                    // Missing output is counted per task. Download errors may contain signed URLs.
                }
            }
        }
        return outputs;
    }

    private String download(CloseableHttpClient client, String url) throws IOException {
        HttpGet get = new HttpGet(url);
        String scheme = get.getURI().getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !("http".equalsIgnoreCase(scheme) && api.startsWith("http://"))) {
            throw new IOException("Invalid download protocol");
        }
        try (CloseableHttpResponse response = client.execute(get)) {
            checkStatus("download", response);
            try (ZipInputStream zip = new ZipInputStream(response.getEntity().getContent())) {
                byte[] buffer = new byte[8192];
                String stdout = null;
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    name = name.substring(name.lastIndexOf('/') + 1);
                    boolean output = name.equals("stdout") || name.equals("stdout.txt") || name.startsWith("stdout_");
                    ByteArrayOutputStream bytes = output ? new ByteArrayOutputStream() : null;
                    int total = 0;
                    int n;
                    while ((n = zip.read(buffer, 0, Math.min(buffer.length, MAX_ENTRY_BYTES - total + 1))) != -1) {
                        total += n;
                        if (total > MAX_ENTRY_BYTES) throw new IOException("ZIP entry exceeds 16 MB");
                        if (output) bytes.write(buffer, 0, n);
                    }
                    if (output) stdout = bytes.toString("UTF-8");
                }
                return stdout;
            }
        }
    }

    private List<JsonNode> pages(String path, String query) throws IOException {
        List<JsonNode> rows = new ArrayList<>();
        String url = api + path + "?" + query + "&limit=1000";
        String cursor = "";
        do {
            HttpGet get = new HttpGet(url + (cursor.isEmpty() ? "" : "&cursor=" + encode(cursor)));
            JsonNode page = request(path, get);
            JsonNode data = page.path("data");
            if (!data.isArray()) throw new IOException("Invalid SentinelOne " + path + " response");
            data.forEach(rows::add);
            cursor = page.path("pagination").path("nextCursor").asText("");
        } while (!cursor.isEmpty());
        return rows;
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8");
    }

    private JsonNode post(String path, ObjectNode body) throws IOException {
        HttpPost post = new HttpPost(api + path);
        post.setEntity(new StringEntity(body.toString(), ContentType.APPLICATION_JSON));
        return request(path, post).path("data");
    }

    private static CloseableHttpClient client() {
        return HttpClients.custom().setDefaultRequestConfig(CONFIG).disableAutomaticRetries().build();
    }

    private JsonNode request(String path, HttpRequestBase request) throws IOException {
        request.setHeader("Authorization", "ApiToken " + apiToken);
        try (CloseableHttpClient client = client();
             CloseableHttpResponse response = client.execute(request)) {
            checkStatus(path, response);
            if (response.getEntity() == null) throw new IOException("Empty SentinelOne " + path + " response");
            return MAPPER.readTree(response.getEntity().getContent());
        }
    }

    private static void checkStatus(String call, CloseableHttpResponse response) throws IOException {
        int status = response.getStatusLine().getStatusCode();
        if (status < 200 || status >= 300) {
            char[] body = new char[300];
            int length = 0;
            if (response.getEntity() != null) {
                Reader reader = new InputStreamReader(response.getEntity().getContent(), StandardCharsets.UTF_8);
                int n;
                while (length < body.length && (n = reader.read(body, length, body.length - length)) != -1) {
                    length += n;
                }
            }
            throw new IOException("SentinelOne " + call + " HTTP " + status + ": " + new String(body, 0, length));
        }
    }
}
