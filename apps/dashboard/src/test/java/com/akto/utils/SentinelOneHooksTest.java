package com.akto.utils;

import com.akto.MongoBasedTest;
import com.akto.action.SentinelOneIntegrationAction;
import com.akto.dao.AuthTokensDao;
import com.akto.dao.ConfigsDao;
import com.akto.dao.SentinelOneIntegrationDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config;
import com.akto.dto.sentinelone_integration.SentinelOneHooksRun;
import com.akto.dto.sentinelone_integration.SentinelOneHooksRun.Device;
import com.akto.dto.sentinelone_integration.SentinelOneIntegration;
import com.akto.sentinelone.SentinelOneRemoteOps;
import com.akto.sentinelone.SentinelOneRemoteOps.Platform;
import com.akto.util.AuthTokenIds;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Updates;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SentinelOneHooksTest extends MongoBasedTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SCRIPT = "Write-Host hooks";

    private HttpServer server;
    private String url;
    private SentinelOneRemoteOps remote;
    private final Map<String, String> statuses = new HashMap<>();  // agent -> SentinelOne's status
    private final Map<String, String> outputs = new HashMap<>();   // agent -> stdout
    private boolean published = true;
    private boolean includeMac;
    private boolean macPublished = true;
    private final Map<String, JsonNode> executions = new HashMap<>();
    private JsonNode executed;

    @Before
    public void setup() throws Exception {
        Context.accountId.set(ACCOUNT_ID);
        AuthTokensDao.instance.getMCollection().drop();
        SentinelOneIntegrationDao.instance.getMCollection().drop();
        SentinelOneIntegrationDao.instance.updateOne(new BasicDBObject(),
            Updates.set(SentinelOneIntegration.DATA_INGESTION_URL, "https://1-guardrails.akto.io/"));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        ConfigsDao.instance.getMCollection().drop();
        ConfigsDao.instance.insertOne(new Config.HybridSaasConfig(
            Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
            Base64.getEncoder().encodeToString(pair.getPublic().getEncoded())));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", this::handle);
        server.start();
        remote = new SentinelOneRemoteOps(url, "secret");
    }

    @After
    public void stop() {
        server.stop(0);
    }

    private SentinelOneIntegration saved() {
        return SentinelOneIntegrationDao.instance.findOne(new BasicDBObject());
    }

    private SentinelOneHooksRun install(List<String> agentIds, String... types) throws IOException {
        return SentinelOneHooks.start(remote, saved(), Arrays.asList(types), agentIds, false, this::feed);
    }

    private String feed(Platform platform) {
        return url + (platform == Platform.MACOS ? "/mac" : "/feed");
    }

    private static Device device(SentinelOneHooksRun run, String agentId) {
        return run.getDevices().stream().filter(d -> d.getAgentId().equals(agentId)).findFirst().get();
    }

    @Test
    public void oneRunForAllTools_andSelectedWindowsDevicesOnly() throws Exception {
        assertEquals(2, install(null, "cursor-hooks").getDevices().size());
        install(Arrays.asList("a", "linux"), "cursor-hooks", "claude-cli-hooks");

        assertEquals("[\"a\"]", executed.at("/filter/ids").toString());
        String input = executed.at("/data/inputParams").asText();
        assertTrue(input.startsWith("-ApiToken " + saved().getAktoApiToken() + " -BaseUrl https://1-guardrails.akto.io -Flags "));
        assertFalse(input.contains("CURSOR") || input.contains("CLAUDE"));
        assertTrue(input.contains("ENABLE_PROMPT_HOOKS_GEMINI=false,ENABLE_MCP_HOOKS_GEMINI=false"));
        assertNull(install(Collections.singletonList("linux"), "cursor-hooks"));
    }

    @Test
    public void mixedRunUsesSeparateFlagsAndReportsCodexTrust() throws Exception {
        includeMac = true;
        SentinelOneHooksRun run = install(null, "codex-hooks", "kiro-cli-hooks");
        assertEquals(3, run.getDevices().size());
        assertEquals(2, run.getParentTaskIds().size());
        String windows = executions.get("a").at("/data/inputParams").asText();
        String mac = executions.get("m").at("/data/inputParams").asText();
        assertTrue(windows.contains("VSCODE_COPILOT") && !windows.contains("KIRO_CLI") && !windows.contains("_PI="));
        assertTrue(mac.contains("HOOKS_PI=false") && !mac.contains("VSCODE_COPILOT") && !mac.contains("KIRO_CLI"));
        assertTrue(mac.contains(saved().getAktoApiToken()) && windows.contains(saved().getAktoApiToken()));
        assertFalse(MAPPER.writeValueAsString(run).contains(saved().getAktoApiToken()));
        statuses.put("m", "completed");
        outputs.put("m", "{\"schemaVersion\":1,\"action\":\"install\",\"needsTrust\":[\"u/codex\"]}");
        SentinelOneHooks.refresh(remote, run);
        Device device = device(saved().getHooksRun(), "m");
        assertEquals("macOS", device.getPlatform());
        assertEquals(Device.NEEDS_TRUST, device.getStatus());
        assertEquals(Collections.singletonList("u/codex"), device.getNeedsTrust());
        run = SentinelOneHooks.start(remote, saved(), Collections.emptyList(), null, true, this::feed);
        assertEquals(3, run.getDevices().size());
        assertEquals("-Uninstall", executions.get("m").at("/data/inputParams").asText());
        assertEquals("-Uninstall", executions.get("a").at("/data/inputParams").asText());
    }

    @Test
    public void integrationResponseExcludesBothCredentials() throws IOException {
        SentinelOneIntegrationDao.instance.updateOne(new BasicDBObject(),
            Updates.set(SentinelOneIntegration.API_TOKEN, "fixture-console-key"));
        includeMac = true;
        install(null, "cursor-hooks");
        SentinelOneIntegrationAction action = new SentinelOneIntegrationAction();
        action.fetchSentinelOneIntegration();
        SentinelOneIntegration response = action.getSentinelOneIntegration();
        assertNull(response.getApiToken());
        assertNull(response.getAktoApiToken());
        String json = MAPPER.writeValueAsString(response);
        assertFalse(json.contains(saved().getAktoApiToken()));
        assertFalse(json.contains("fixture-console-key"));
    }

    @Test
    public void macOnlyToolsNeverReconfigureWindows() throws Exception {
        includeMac = true;
        assertEquals(1, install(null, "pi-hooks").getDevices().size());
        assertEquals(Collections.singleton("m"), executions.keySet());
    }

    @Test
    public void unpublishedMacFeedLeavesWindowsCovered() throws Exception {
        includeMac = true;
        macPublished = false;
        assertEquals(2, install(null, "cursor-hooks").getDevices().size());
        assertFalse(executions.containsKey("m"));
    }

    @Test
    public void theTokenIsReusedUntilItIsRevoked() {
        String input = SentinelOneHooks.aktoToken(saved());
        String token = saved().getAktoApiToken();
        assertTrue(input.equals(SentinelOneHooks.aktoToken(saved())));
        assertTrue(AuthTokenService.revoke(AuthTokenIds.idOf(token), "", ""));
        // Cross a full second before minting. The database round trip can itself
        // cross a second boundary, so an immediate collision is not guaranteed.
        await(1100);
        assertFalse(input.equals(SentinelOneHooks.aktoToken(saved())));
    }

    @Test
    public void aUrlThatIsNotPlainHttpsIsRefused() {
        SentinelOneIntegration integration = new SentinelOneIntegration();
        for (String bad : new String[]{null, "http://a.io", "https://a.io -Uninstall", "https://a.io/;calc", "https://a.io/$(x)"}) {
            integration.setDataIngestionUrl(bad);
            for (Platform platform : Platform.values()) {
                assertThrows(bad, IllegalArgumentException.class, () -> SentinelOneHooks.origin(integration, platform));
            }
        }
    }

    @Test
    public void nothingIsSavedWhenThePackageIsNotPublished() {
        published = false;
        assertThrows(FileNotFoundException.class, () -> install(null, "cursor-hooks"));
        assertNull(saved().getHooksRun());
        assertNull(saved().getAktoApiToken());
    }

    @Test
    public void refreshReadsWhatTheScriptDid() throws Exception {
        install(null, "cursor-hooks");
        SentinelOneHooksRun run = saved().getHooksRun();
        statuses.put("a", "completed");
        outputs.put("a", "{\"schemaVersion\":1,\"action\":\"install\",\"profiles\":[\"u\"],\"hooks\":[\"u/cursor\"],\"failed\":[]}");
        SentinelOneHooks.refresh(remote, run);
        run = saved().getHooksRun();
        assertEquals(Device.INSTALLED, device(run, "a").getStatus());
        assertEquals(Collections.singletonList("u/cursor"), device(run, "a").getHooks());
        assertEquals(Device.WAITING, device(run, "b").getStatus());
        assertTrue(SentinelOneHooks.isRunning(run));

        // SentinelOne says failed because the script exits 1, but its output says what failed.
        statuses.put("b", "failed");
        SentinelOneHooks.refresh(remote, run);
        assertEquals("output not there yet", Device.WAITING, device(saved().getHooksRun(), "b").getStatus());
        outputs.put("b", "{\"schemaVersion\":1,\"action\":\"install\",\"hooks\":[\"u/codex\"],\"failed\":[\"u/cursor\"],\"errors\":[\"u/cursor: no disk space\"]}");
        SentinelOneHooks.refresh(remote, run);
        assertEquals(Device.FAILED, device(saved().getHooksRun(), "b").getStatus());
        assertEquals("u/cursor: no disk space", device(saved().getHooksRun(), "b").getMessage());
        assertEquals(Collections.singletonList("u/cursor"), device(saved().getHooksRun(), "b").getFailed());
        assertFalse(SentinelOneHooks.isRunning(saved().getHooksRun()));
    }

    @Test
    public void otherOutcomes() throws Exception {
        install(null, "cursor-hooks");
        SentinelOneHooksRun run = saved().getHooksRun();
        statuses.put("a", "completed");
        statuses.put("b", "completed");
        outputs.put("a", "{\"schemaVersion\":1,\"action\":\"skipped: the Akto agent is installed\",\"hooks\":[],\"failed\":[]}");
        outputs.put("b", "{\"schemaVersion\":1,\"action\":\"install\",\"hooks\":[],\"failed\":[]}");
        SentinelOneHooks.refresh(remote, run);
        assertEquals(Device.SKIPPED, device(run, "a").getStatus());
        assertEquals(Device.NO_TOOLS, device(run, "b").getStatus());

        run = SentinelOneHooks.start(remote, saved(), Collections.emptyList(), null, true, this::feed);
        assertEquals("-Uninstall", executed.at("/data/inputParams").asText());
        statuses.put("a", "expired");
        SentinelOneHooks.refresh(remote, run);
        assertEquals(Device.FAILED, device(run, "a").getStatus());
        assertEquals(Device.REMOVED, device(run, "b").getStatus());
    }

    @Test
    public void anOldRunDoesNotReplaceANewerOne() throws Exception {
        SentinelOneHooksRun old = install(null, "cursor-hooks");
        old.setStartedTs(old.getStartedTs() - 10);
        statuses.put("a", "expired");
        SentinelOneHooks.refresh(remote, old);
        assertEquals(Device.WAITING, device(saved().getHooksRun(), "a").getStatus());
    }

    private static void await(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        JsonNode body = "POST".equals(exchange.getRequestMethod()) && !path.endsWith("/remote-scripts")
            ? MAPPER.readTree(exchange.getRequestBody()) : null;
        byte[] response;
        int code = 200;
        if (path.equals("/feed") || path.equals("/mac")) {
            boolean mac = path.equals("/mac");
            if (!published || mac && !macPublished) code = 403;
            String script = mac ? "akto-hooks-macos-1.sh" : "akto-hooks-windows-1.ps1";
            response = ("{\"hooks\":{\"name\":\"" + script + "\",\"url\":\"" + url + "/script\",\"sha256\":\""
                + DigestUtils.sha256Hex(SCRIPT) + "\"}}").getBytes(StandardCharsets.UTF_8);
        } else if (path.equals("/script")) {
            response = SCRIPT.getBytes(StandardCharsets.UTF_8);
        } else if (path.startsWith("/zip/")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                zip.putNextEntry(new ZipEntry("stdout_1.txt"));
                zip.write(outputs.get(path.substring(6)).getBytes(StandardCharsets.UTF_8));
            }
            response = bytes.toByteArray();
        } else {
            response = ("{\"data\":" + console(exchange.getRequestMethod() + path, body) + "}").getBytes(StandardCharsets.UTF_8);
        }
        exchange.sendResponseHeaders(code, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }

    private String console(String path, JsonNode body) {
        if (path.endsWith("/agents")) {
            String mac = includeMac ? "{\"id\":\"m\",\"computerName\":\"M\",\"osType\":\"macos\"}," : "";
            return "[" + mac + "{\"id\":\"a\",\"computerName\":\"A\",\"osType\":\"windows\"},{\"id\":\"b\",\"computerName\":\"B\","
                + "\"osType\":\"windows\",\"isActive\":false},{\"id\":\"linux\",\"osType\":\"linux\"}]";
        }
        if (path.endsWith("/sites")) return "{\"sites\":[{\"id\":\"s\"}]}";
        if (path.endsWith("/remote-scripts")) return path.startsWith("POST") ? "{\"id\":\"script\"}" : "[]";
        if (path.endsWith("/execute")) {
            executed = body;
            executions.put(body.at("/filter/ids/0").asText(), body);
            return "{\"parentTaskId\":\"p\"}";
        }
        if (path.endsWith("/status")) {
            StringBuilder tasks = new StringBuilder();
            for (String agent : new String[]{"a", "b", "m"}) {
                tasks.append(tasks.length() == 0 ? "" : ",").append("{\"id\":\"t").append(agent).append("\",\"agentId\":\"")
                    .append(agent).append("\",\"status\":\"").append(statuses.getOrDefault(agent, "pending")).append("\"}");
            }
            return "[" + tasks + "]";
        }
        StringBuilder links = new StringBuilder(); // fetch-files
        for (JsonNode id : body.at("/data/taskIds")) {
            if (!outputs.containsKey(id.asText().substring(1))) continue;
            links.append(links.length() == 0 ? "" : ",").append("{\"taskId\":\"").append(id.asText())
                .append("\",\"downloadUrl\":\"").append(url).append("/zip/").append(id.asText()).append("\"}");
        }
        return "{\"download_links\":[" + links + "]}";
    }
}
