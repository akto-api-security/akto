package com.akto.account_job_executor.executor.executors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.akto.account_job_executor.executor.executors.SentinelOneScanDiscovery.Summary;
import com.akto.sentinelone.SentinelOneRemoteOps;
import com.akto.sentinelone.SentinelOneRemoteOps.Platform;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RunWith(Parameterized.class)
public class SentinelOneScanDiscoveryTest {
    @Parameterized.Parameters(name = "{0}")
    public static Platform[] platforms() {
        return Platform.values();
    }

    private final Platform platform;
    private final String script;

    public SentinelOneScanDiscoveryTest(Platform platform) {
        this.platform = platform;
        this.script = platform == Platform.MACOS ? "akto-discover-macos-1.2.3.sh" : "akto-discover-windows-1.2.3.ps1";
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SCRIPT_TEXT = "Write-Host scan";
    private static final String CREATE = "createCollectionForHostAndVpc";
    private static final String UPDATE = "updateModuleInfoForHeartbeat";
    private static final String OUTPUT = "{\"schemaVersion\":1,\"requests\":["
        + "{\"path\":\"" + CREATE + "\",\"body\":{\"n\":1}},"
        + "{\"path\":\"" + UPDATE + "\",\"body\":{\"n\":2}}],\"skills\":[{\"hash\":\"abc\"}]}";

    private HttpServer server;
    private String url;
    private final List<String> calls = new ArrayList<>();
    private String first = OUTPUT;
    private String second = OUTPUT;
    private boolean missing;
    private boolean offline;
    private boolean feedDown;
    private String sha256 = DigestUtils.sha256Hex(SCRIPT_TEXT);
    private String uploaded;
    private boolean failFirst;
    private boolean failAll;
    private final List<JsonNode> bodies = new ArrayList<>();
    private final List<String> validated = new ArrayList<>();
    private Set<String> checked = new HashSet<>();
    private String skillTexts;
    private final List<String> inputs = new ArrayList<>();
    private long skillBudgetMs = 5000;
    private int heartbeats;
    private volatile int executes;
    private volatile int fetches;
    private volatile int polls;
    private volatile boolean leaked;
    private volatile JsonNode executeBody;
    private volatile JsonNode fetched;
    private int fetchErrors;
    private int pollErrors;
    private int executeErrors;
    private boolean extraBatch;

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", this::handle);
    }

    @After
    public void stop() {
        server.stop(0);
    }

    private Summary runScan() {
        server.start();
        return new SentinelOneScanDiscovery(new SentinelOneRemoteOps(url, "secret"), platform, url + "/feed/latest.json",
            new SentinelOneScanDiscovery.Akto() {
                public void post(String path, Map<String, Object> body) throws IOException {
                    calls.add(path + body.get("n"));
                    bodies.add(MAPPER.valueToTree(body));
                    if (failAll || failFirst && calls.size() == 1) throw new IOException("replay failed");
                }

                public List<String> findUncheckedSkills(List<String> keys) throws IOException {
                    if (checked == null) throw new IOException("HTTP 404");
                    List<String> unchecked = new ArrayList<>(keys);
                    unchecked.removeAll(checked);
                    return unchecked;
                }

                public void validateSkill(Map<String, Object> skill) throws IOException {
                    synchronized (validated) {
                        validated.add(skill.get("collectionName") + "/" + skill.get("skillName"));
                        if ("broken".equals(skill.get("skillName"))) throw new IOException("LLM down");
                        checked.add((String) skill.get("skillKey"));
                    }
                }
            }, () -> heartbeats++, 1, offline ? 5 : 1000, 1, skillBudgetMs).run();
    }

    @Test
    public void scansBothPagesAndReplaysInOrderWithoutLeakingAuthorization() {
        first = "starting scanner\r\n" + OUTPUT;
        Summary s = runScan();
        assertEquals(2, s.devices);
        assertEquals(2, s.completed);
        assertEquals(0, s.failed);
        assertEquals(4, s.replayed);
        assertEquals(2, s.skills);
        assertEquals(Arrays.asList(CREATE + "1", UPDATE + "2", CREATE + "1", UPDATE + "2"), calls);
        assertEquals("latest", executeBody.path("data").path("scriptId").asText());
        assertEquals("SentinelCloud", executeBody.path("data").path("outputDestination").asText());
        assertEquals("[\"a\",\"b\"]", executeBody.path("filter").path("ids").toString());
        assertFalse(leaked);
        assertTrue(heartbeats > 0);
    }

    @Test
    public void dropsUnknownPathsAndNonObjectBodies() {
        first = OUTPUT.replace(CREATE, "deleteAccount").replace("{\"n\":2}", "[]");
        Summary s = runScan();
        assertEquals(2, s.dropped);
        assertEquals(Arrays.asList(CREATE + "1", UPDATE + "2"), calls);
    }

    @Test
    public void pendingDeviceDoesNotBlockCompletedDevice() {
        offline = true;
        Summary s = runScan();
        assertEquals(1, s.unfinished);
        assertEquals(1, s.completed);
        assertEquals(2, s.replayed);
        assertEquals("[\"ta\"]", fetched.toString());
    }

    @Test
    public void failedFeedFallsBackOnlyForItsPlatform() {
        feedDown = true;
        List<Platform> attempted = new ArrayList<>();
        Set<Platform> scanned = SentinelOneExecutor.scanPlatforms(true, os -> {
            attempted.add(os);
            if (os == platform) runScan();
        });
        assertEquals(Arrays.asList(Platform.WINDOWS, Platform.MACOS), attempted);
        for (Platform os : Platform.values()) {
            assertEquals(os == platform, SentinelOneExecutor.needsLegacyScan(os.osType, "", scanned));
        }
        assertTrue(SentinelOneExecutor.needsLegacyScan("linux", "", scanned));
    }

    @Test
    public void disabledScannerUsesLegacyScriptsWithoutContactingAFeed() {
        Set<Platform> scanned = SentinelOneExecutor.scanPlatforms(false, os -> fail("unexpected scan"));
        assertTrue(SentinelOneExecutor.needsLegacyScan(platform.osType, "", scanned));
        assertTrue(SentinelOneExecutor.needsLegacyScan("linux", "", scanned));
    }

    @Test
    public void uploadsTheScriptWhenTheLibraryHasOnlyOtherVersions() {
        missing = true;
        assertEquals(4, runScan().replayed);
        assertEquals("uploaded", executeBody.path("data").path("scriptId").asText());
        assertTrue(uploaded.contains(SCRIPT_TEXT));
        assertTrue(uploaded.contains(script));
        assertTrue(uploaded.contains("\r\n\r\n" + platform.osType + "\r\n"));
        assertTrue(executeBody.path("data").path("taskDescription").asText().contains(platform.label));
        assertFalse(leaked);
    }

    @Test
    public void doesNotUploadAgainWhenTheScriptIsThere() {
        runScan();
        assertEquals(null, uploaded);
    }

    @Test
    public void refusesAScriptWithTheWrongChecksum() {
        missing = true;
        sha256 = DigestUtils.sha256Hex("other");
        failsWith("checksum");
        assertEquals(null, uploaded);
        assertEquals(0, executes);
    }

    @Test
    public void failsWhenTheFeedIsUnavailable() {
        feedDown = true;
        failsWith("HTTP 503");
        assertEquals(0, executes);
    }

    private void failsWith(String message) {
        try {
            runScan();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(message));
            return;
        }
        fail("Expected: " + message);
    }

    @Test
    public void corruptZipDoesNotLoseOtherDevice() {
        first = null;
        Summary s = runScan();
        assertEquals(1, s.badOutput);
        assertEquals(1, s.failed);
        assertEquals(2, s.replayed);
    }

    @Test
    public void rejectsUnknownSchema() {
        first = OUTPUT.replace("Version\":1", "Version\":2");
        Summary s = runScan();
        assertEquals(1, s.failed);
        assertEquals(1, s.badOutput);
        assertEquals(1, s.skills);
        assertEquals(2, s.replayed);
    }

    @Test
    public void failsJobWhenNoOutputIsReadable() {
        first = null;
        second = "not JSON";
        try {
            runScan();
            fail("Expected unreadable output failure");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("readable"));
        }
    }

    @Test
    public void continuesAfterFailedReplay() {
        failFirst = true;
        Summary s = runScan();
        assertEquals(1, s.replayFailed);
        assertEquals(3, s.replayed);
        assertEquals(UPDATE + "2", calls.get(1));
    }

    @Test
    public void failsJobWhenAktoRejectsEverything() {
        failAll = true;
        try {
            runScan();
            fail("Expected rejected requests failure");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("rejected every request"));
        }
        assertEquals(4, calls.size());
    }

    @Test
    public void limitsRequestsPerDeviceAndKeepsHeartbeating() {
        StringBuilder json = new StringBuilder("{\"schemaVersion\":1,\"requests\":[");
        for (int i = 0; i < 2001; i++) {
            if (i > 0) json.append(',');
            json.append("{\"path\":\"").append(CREATE).append("\",\"body\":{}}");
        }
        first = json.append("]}").toString();
        Summary s = runScan();
        assertEquals(2002, s.replayed);
        assertEquals(1, s.dropped);
        assertTrue(heartbeats >= 80);
    }

    @Test
    public void startsNextBatchAfterExecuteFailure() {
        extraBatch = true;
        executeErrors = 1;
        Summary s = runScan();
        assertEquals(2, executes);
        assertEquals(152, s.devices);
        assertEquals(150, s.failed);
        assertEquals(4, s.replayed);
    }

    @Test
    public void failsJobIfNoBatchStarted() {
        executeErrors = 1;
        try {
            runScan();
            fail("Expected batch failure");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("failed to start"));
        }
        assertEquals(0, polls);
    }

    private static String skill(String device, String name, char hash, String text) {
        char[] full = new char[64];
        Arrays.fill(full, hash);
        return "{\"hash\":\"" + new String(full) + "\",\"request\":{\"skillName\":\"" + name + "\",\"skillContent\":\"" + text
            + "\",\"collectionName\":\"" + device + "\",\"filePath\":\"/" + name + "\"}}";
    }

    private static String scan(String... skills) {
        return "{\"schemaVersion\":1,\"requests\":[],\"skills\":[" + String.join(",", skills) + "]}";
    }

    @Test
    public void fetchesAndChecksOnlyTheTextsOfUncheckedSkills() {
        first = scan(skill("dev-a", "new", 'a', ""), skill("dev-a", "broken", 'b', ""));
        second = scan(skill("dev-b", "other", 'c', ""));
        // Every device gets the same list of hashes, so this answer also has skills of the other one.
        skillTexts = scan(skill("dev-a", "new", 'a', "text"), skill("dev-a", "broken", 'b', "text"),
            skill("dev-b", "other", 'c', "text"), skill("dev-a", "unasked", 'd', "text"));
        Summary s = runScan();
        assertEquals(new HashSet<>(Arrays.asList("dev-a/new", "dev-a/broken", "dev-b/other")), new HashSet<>(validated));
        assertEquals(3, validated.size());
        assertEquals(2, s.skillsChecked);
        assertEquals(1, s.skillsFailed);
        assertEquals(1, inputs.size());
        assertTrue(inputs.get(0), inputs.get(0).matches("-Skills ([abc])\\1{15}(,([abc])\\3{15}){2}"));
    }

    @Test
    public void nextJobAsksOnlyForWhatIsLeft() {
        first = second = scan(skill("dev", "new", 'a', ""));
        skillTexts = scan(skill("dev", "new", 'a', "text"));
        runScan();
        assertEquals(1, checked.size());
        int before = executes;
        inputs.clear();
        validated.clear();
        server.stop(0);
        try {
            start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        runScan();
        assertEquals(before + 1, executes);
        assertTrue(validated.isEmpty());
    }

    @Test
    public void withoutTheUncheckedSkillsApiTheRestStillWorks() {
        checked = null;
        first = OUTPUT.replace("\"abc\"", "\"" + DigestUtils.sha256Hex("x") + "\"");
        assertEquals(4, runScan().replayed);
        assertEquals(1, executes);
    }

    @Test
    public void stopsWhenDevicesSendNoTexts() {
        first = second = scan(skill("dev", "new", 'a', ""));
        Summary s = runScan(); // the second run returns the first output again
        assertEquals(2, executes);
        assertEquals(0, s.skillsChecked);
        assertTrue(validated.isEmpty());
    }

    @Test
    public void outOfTimeLeavesSkillsForTheNextJob() {
        skillBudgetMs = 0;
        first = second = scan(skill("dev", "new", 'a', ""));
        assertEquals(0, runScan().skillsChecked);
        assertEquals(1, executes);
    }

    @Test
    public void marksTheDeviceRecordAsSentinelOne() {
        first = OUTPUT.replace("{\"n\":2}", "{\"n\":2,\"moduleInfo\":{\"additionalData\":{\"reportedBy\":\"scan\"}}}");
        runScan();
        assertEquals("sentinelone", bodies.get(1).at("/moduleInfo/additionalData/reportedBy").asText());
    }

    @Test
    public void retriesPollAndFetch() {
        pollErrors = 1;
        fetchErrors = 2;
        assertEquals(4, runScan().replayed);
        assertEquals(2, polls);
        assertEquals(3, fetches);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (path.startsWith("/files/")) {
            if (auth != null) leaked = true;
            send(exchange, 200, zip(!inputs.isEmpty() && skillTexts != null ? skillTexts : path.endsWith("ta") ? first : second));
            return;
        }
        if (path.startsWith("/feed/")) {
            if (auth != null) leaked = true;
            String body = path.endsWith(script) ? SCRIPT_TEXT : "{\"version\":\"1.2.3\",\"discover\":{\"name\":\"" + script
                + "\",\"url\":\"" + url + "/feed/" + script + "\",\"sha256\":\"" + sha256 + "\"}}";
            send(exchange, feedDown ? 503 : 200, body.getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (!"ApiToken secret".equals(auth) || !path.startsWith("/web/api/v2.1/")) {
            send(exchange, 403, new byte[0]);
            return;
        }

        String query = exchange.getRequestURI().getRawQuery();
        boolean next = query != null && query.endsWith("&cursor=next%2Bpage");
        String json;
        switch (path.substring("/web/api/v2.1/".length())) {
            case "sites":
                json = "{\"data\":{\"sites\":[{\"id\":\"site\"}]}}";
                break;
            case "remote-scripts":
                if ("POST".equals(exchange.getRequestMethod())) {
                    ByteArrayOutputStream body = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    for (int n; (n = exchange.getRequestBody().read(buffer)) != -1; ) body.write(buffer, 0, n);
                    uploaded = body.toString("UTF-8");
                    json = "{\"data\":{\"id\":\"uploaded\"}}";
                    break;
                }
                if (!query.startsWith("scriptName=" + script + "&limit=1000")) throw new IOException();
                json = "{\"data\":[{\"id\":\"partial\",\"scriptName\":\"" + script + "-old\"}"
                    + (missing ? "" : ",{\"id\":\"old\",\"scriptName\":\"" + script + "\",\"updatedAt\":\"2025-01-01\"}"
                        + ",{\"id\":\"latest\",\"scriptName\":\"" + script + "\",\"updatedAt\":\"2026-01-01\"}"
                        + ",{\"id\":\"undated\",\"scriptName\":\"" + script + "\"}") + "]}";
                break;
            case "agents":
                if (!query.startsWith("osTypes=" + platform.osType + "&isActive=true&limit=1000")) throw new IOException();
                StringBuilder extra = new StringBuilder();
                if (extraBatch && !next) {
                    for (int i = 0; i < 150; i++) {
                        extra.append("{\"id\":\"").append(i).append("\",\"osType\":\"" + platform.osType + "\"},");
                    }
                }
                json = next ? "{\"data\":[{\"id\":\"b\",\"osType\":\"" + platform.label + "\"}]}"
                    : "{\"data\":[" + extra + "{\"id\":\"a\",\"osType\":\"" + platform.osType + "\",\"isActive\":true},"
                        + "{\"id\":\"x\",\"osType\":\"linux\"},{\"id\":\"y\",\"osType\":\"" + platform.osType + "\",\"isActive\":false}],"
                        + "\"pagination\":{\"nextCursor\":\"next+page\"}}";
                break;
            case "remote-scripts/execute":
                executes++;
                executeBody = MAPPER.readTree(exchange.getRequestBody());
                String input = executeBody.path("data").path("inputParams").asText("");
                if (!input.isEmpty()) inputs.add(input);
                if (executes <= executeErrors) {
                    send(exchange, 503, new byte[0]);
                    return;
                }
                json = "{\"data\":{\"parentTaskId\":\"parent\"}}";
                break;
            case "remote-scripts/status":
                if (!query.startsWith("parent_task_id=parent&limit=1000")) throw new IOException();
                if (!next && ++polls <= pollErrors) {
                    send(exchange, 503, new byte[0]);
                    return;
                }
                json = next ? "{\"data\":[{\"id\":\"tb\",\"agentId\":\"b\",\"status\":\""
                    + (offline ? "pending" : "completed") + "\"}]}"
                    : "{\"data\":[{\"id\":\"ta\",\"agentId\":\"a\",\"status\":\"Completed\"}],"
                        + "\"pagination\":{\"nextCursor\":\"next+page\"}}";
                break;
            case "remote-scripts/fetch-files":
                fetched = MAPPER.readTree(exchange.getRequestBody()).path("data").path("taskIds");
                if (++fetches <= fetchErrors) {
                    send(exchange, 503, new byte[0]);
                    return;
                }
                json = "{\"data\":{\"download_links\":[{\"taskId\":\"ta\",\"downloadUrl\":\"" + url + "/files/ta\"}"
                    + (fetched.size() == 2 ? ",{\"taskId\":\"tb\",\"downloadUrl\":\"" + url + "/files/tb\"}" : "")
                    + "]}}";
                break;
            default:
                send(exchange, 404, new byte[0]);
                return;
        }
        send(exchange, 200, json.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] zip(String stdout) throws IOException {
        if (stdout == null) return new byte[]{1, 2, 3};
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("output/stdout_123.txt"));
            zip.write(stdout.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    private static void send(HttpExchange exchange, int status, byte[] bytes) throws IOException {
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
