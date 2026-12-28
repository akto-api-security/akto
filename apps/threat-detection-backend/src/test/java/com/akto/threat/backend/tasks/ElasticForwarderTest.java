package com.akto.threat.backend.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.akto.MongoBasedTest;
import com.akto.dao.MCollection;
import com.akto.dao.context.Context;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.util.DbNames;
import com.mongodb.client.MongoCollection;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ElasticForwarderTest {

    private static final AtomicInteger ACCOUNTS = new AtomicInteger(9_000_000);
    private static final String KEY = "a2V5OnNlY3JldA==";
    private static final SiemUrlGuard REAL_GUARD = ElasticForwarder.urlGuard;

    private String account;
    private HttpServer server;
    private volatile int status;
    private volatile String reply; // null answers 201 for every event
    private final List<String> paths = new ArrayList<>();
    private final List<String> bodies = new ArrayList<>();
    private final List<String> authorizations = new ArrayList<>();

    @BeforeAll
    static void startMongo() throws Exception {
        MongoBasedTest.beforeClass();
        ElasticForwarder.init(MCollection.clients[0]);
    }

    @AfterAll
    static void stopMongo() throws Exception {
        ElasticForwarder.init(null);
        MongoBasedTest.afterClass();
    }

    @BeforeEach
    void setUp() throws IOException {
        // the local test server is exactly what the real guard refuses
        ElasticForwarder.urlGuard = new SiemUrlGuard(true) {
            @Override
            String reject(String url) {
                return null;
            }

            @Override
            boolean blocked(InetAddress address) {
                return false;
            }
        };
        account = String.valueOf(ACCOUNTS.incrementAndGet());
        common(MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS).drop();
        common(MongoDBCollection.ThreatDetection.SIEM_FORWARDER_LOCK).drop();
        status = 200;
        reply = null;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = read(exchange.getRequestBody());
            paths.add(exchange.getRequestURI().getPath());
            bodies.add(body);
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            if (status == 302) exchange.getResponseHeaders().add("Location", "/elsewhere");
            byte[] out = (reply != null ? reply : items(body.split("\n").length / 2, 201)).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        ElasticForwarder.urlGuard = REAL_GUARD;
    }

    @Test
    void queuesOnlyEndpointAndAgenticEvents() {
        configure(null);
        for (String source : new String[] {"API", "MCP", "GEN_AI", "DAST", "", null}) {
            ElasticForwarder.enqueue(account, event("skip-" + source, source));
        }
        assertEquals(0, outbox().countDocuments());

        ElasticForwarder.enqueue(account, event("a", "ENDPOINT"));
        ElasticForwarder.enqueue(account, event("b", "agentic"));
        assertEquals(2, outbox().countDocuments());
    }

    @Test
    void createsEventsInTheDefaultStreamWithTheirAktoId() {
        configure(null);
        ElasticForwarder.enqueue(account, event("e1", "ENDPOINT"));

        ElasticForwarder.tick();

        assertEquals("/logs-akto.guardrail-activity/_bulk", paths.get(0));
        assertEquals("ApiKey " + KEY, authorizations.get(0));
        String[] lines = bodies.get(0).split("\n");
        assertEquals("e1", Document.parse(lines[0]).get("create", Document.class).getString("_id"));
        Document sent = Document.parse(lines[1]);
        Document stream = sent.get("data_stream", Document.class);
        assertEquals("akto.guardrail", stream.getString("dataset"));
        assertEquals("activity", stream.getString("namespace"));
        assertNotNull(sent.get("event", Document.class).getString("ingested"));
        assertTrue(bodies.get(0).endsWith("\n"));
        assertEquals(0, outbox().countDocuments());
    }

    @Test
    void usesACustomStreamName() {
        configure("logs-acme.security-prod");
        ElasticForwarder.enqueue(account, event("e1", "ENDPOINT"));

        ElasticForwarder.tick();

        assertEquals("/logs-acme.security-prod/_bulk", paths.get(0));
        Document sent = Document.parse(bodies.get(0).split("\n")[1]);
        assertEquals("acme.security", sent.get("data_stream", Document.class).getString("dataset"));
        assertEquals("prod", sent.get("data_stream", Document.class).getString("namespace"));
        assertEquals("acme.security", sent.get("event", Document.class).getString("dataset"));
    }

    @Test
    void decidesEachEventByItsOwnResult() {
        configure(null);
        for (String id : new String[] {"a", "b", "c"}) ElasticForwarder.enqueue(account, event(id, "ENDPOINT"));
        reply = "{\"items\":[" + item(201) + "," + item(409) + "," + item(400) + "]}";

        ElasticForwarder.tick();

        assertEquals(1, outbox().countDocuments());
        Document left = outbox().find().first();
        assertEquals("c:elastic", left.getString("_id"));
        assertEquals(1, left.getInteger("attempts"));
    }

    @Test
    void keepsTheBatchWhenElasticRefusesEventsBecauseOfTheDestination() {
        for (int refused : new int[] {401, 403, 404, 429, 500}) {
            assertKept(200, items(1, refused), "item " + refused);
        }
    }

    @Test
    void keepsTheBatchWhenTheRequestFailsOrTheReplyCannotBeRead() {
        for (int failed : new int[] {400, 401, 404, 413, 503}) assertKept(failed, "{}", "HTTP " + failed);
        for (String unreadable : new String[] {"", "<html>", "{}", "{\"items\":[]}", "{\"items\":[{}]}"}) {
            assertKept(200, unreadable, "reply " + unreadable);
        }
    }

    @Test
    void doesNotFollowARedirect() {
        assertKept(302, items(1, 201), "redirect");

        assertFalse(paths.contains("/elsewhere"));
    }

    @Test
    void changingTheUrlNeedsTheKeyAgain() {
        configure(null);

        assertEquals("Enter the API key again to change the URL",
            ElasticForwarder.saveConfig(account, "https://other.example.com", "", null, true));
        assertEquals("Enter the API key again to change the URL",
            ElasticForwarder.sendTestEvent(account, "https://other.example.com", "", null));
        assertNull(ElasticForwarder.saveConfig(account, url() + "/", "", null, true));
        assertEquals(url(), ElasticForwarder.fetchConfig(account).getString("url"));
    }

    @Test
    void refusesABadStreamNameOrKey() {
        for (String name : new String[] {"akto", "logs-akto", "logs-Akto-a", "logs-a-b-c", "metrics-a-b", "logs-a/b-c"}) {
            assertNotNull(ElasticForwarder.saveConfig(account, url(), KEY, name, true), name);
        }
        assertNotNull(ElasticForwarder.saveConfig(account, url(), "not a key\n", null, true));
        assertEquals("API key is required", ElasticForwarder.saveConfig(account, url(), "", null, true));
        assertFalse(ElasticForwarder.fetchConfig(account).containsKey("url"), "nothing was saved");
    }

    @Test
    void appliesTheRealGuardWhenSaving() {
        ElasticForwarder.urlGuard = REAL_GUARD;

        assertNotNull(ElasticForwarder.saveConfig(account, url(), KEY, null, true));
        assertNotNull(ElasticForwarder.sendTestEvent(account, url(), KEY, null));
        assertEquals(0, paths.size());
    }

    @Test
    void neverReturnsTheKeyAndLeavesAbsentSettingsUnchanged() {
        configure("logs-acme-prod");

        ElasticForwarder.saveConfig(account, url(), "", null, null);
        Document view = ElasticForwarder.fetchConfig(account);

        assertFalse(view.toJson().contains(KEY));
        assertTrue(view.getBoolean("apiKeySet"));
        assertTrue(view.getBoolean("enabled"));
        assertEquals("logs-acme-prod", view.getString("dataStream"));

        ElasticForwarder.saveConfig(account, url(), "", "", null);
        assertEquals("", ElasticForwarder.fetchConfig(account).getString("dataStream"));
    }

    @Test
    void theTestEventIsNotAnAlertAndReportsARefusal() {
        assertNull(ElasticForwarder.sendTestEvent(account, url(), KEY, null));
        Document sent = Document.parse(bodies.get(0).split("\n")[1]);
        assertEquals("event", sent.get("event", Document.class).getString("kind"));

        reply = items(1, 403);
        String error = ElasticForwarder.sendTestEvent(account, url(), KEY, null);
        assertTrue(error.contains("403") && error.contains("security_exception"), error);
    }

    private void assertKept(int httpStatus, String response, String label) {
        account = String.valueOf(ACCOUNTS.incrementAndGet());
        common(MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS).drop();
        status = 200;
        reply = null;
        configure(null);
        ElasticForwarder.enqueue(account, event("e1", "ENDPOINT"));
        status = httpStatus;
        reply = response;

        ElasticForwarder.tick();

        Document row = outbox().find().first();
        assertNotNull(row, label);
        assertEquals("SENDING", row.getString("status"), label);
        assertEquals(0, row.getInteger("attempts"), label);
    }

    private void configure(String dataStream) {
        assertNull(ElasticForwarder.saveConfig(account, url(), KEY, dataStream, true));
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static String item(int status) {
        String error = status < 300 ? "" : ",\"error\":{\"type\":\"security_exception\",\"reason\":\"no\"}";
        return "{\"create\":{\"status\":" + status + error + "}}";
    }

    private static String items(int count, int status) {
        StringBuilder items = new StringBuilder("{\"items\":[");
        for (int i = 0; i < count; i++) items.append(i == 0 ? "" : ",").append(item(status));
        return items.append("]}").toString();
    }

    private static MaliciousEventDto event(String id, String contextSource) {
        MaliciousEventDto event = MaliciousEventDto.newBuilder()
            .setFilterId("BlockPii").setCategory("DATA").setSubCategory("PII").setSeverity("HIGH")
            .setActor("user-1").setLatestApiEndpoint("/v1/chat").setContextSource(contextSource)
            .setDetectedAt(Context.now()).setStatus(MaliciousEventDto.Status.ACTIVE).build();
        event.setId(id);
        return event;
    }

    private MongoCollection<Document> outbox() {
        return MCollection.clients[0].getDatabase(account).getCollection(MongoDBCollection.ThreatDetection.SIEM_OUTBOX);
    }

    private static MongoCollection<Document> common(String collection) {
        return MCollection.clients[0].getDatabase(DbNames.COMMON).getCollection(collection);
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) out.write(buffer, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
