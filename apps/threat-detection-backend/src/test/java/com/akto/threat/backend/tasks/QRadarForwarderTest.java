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
import com.akto.threat.backend.dao.ThreatDetectionDaoInit;
import com.akto.util.DbNames;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QRadarForwarderTest {

    // A new account per test: the forwarder keeps paused and indexed accounts in static fields.
    private static final AtomicInteger ACCOUNTS = new AtomicInteger(7_000_000);
    private static final String TOKEN = "SEC-token";

    private String account;
    private HttpServer server;
    private volatile int status;
    private final List<String> bodies = new ArrayList<>();
    private final List<String> authorizations = new ArrayList<>();

    @BeforeAll
    static void startMongo() throws Exception {
        MongoBasedTest.beforeClass();
        ThreatDetectionDaoInit.init(MCollection.clients[0]);
        QRadarForwarder.init(MCollection.clients[0]);
    }

    @AfterAll
    static void stopMongo() throws Exception {
        QRadarForwarder.init(null); // later test classes must not queue into a stopped Mongo
        MongoBasedTest.afterClass();
    }

    @BeforeEach
    void setUp() throws IOException {
        account = String.valueOf(ACCOUNTS.incrementAndGet());
        common(MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS).drop();
        common(MongoDBCollection.ThreatDetection.SIEM_FORWARDER_LOCK).drop();
        status = 200;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            bodies.add(read(exchange.getRequestBody()));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void nothingIsQueuedUntilTheIntegrationIsEnabled() {
        QRadarForwarder.enqueue(account, event("never-configured"));
        configure(httpUrl(), false);
        QRadarForwarder.enqueue(account, event("disabled"));

        assertEquals(0, outbox().countDocuments());
    }

    @Test
    void deliversQueuedEventsAndRemovesThem() {
        configure(httpUrl(), true);
        QRadarForwarder.enqueue(account, event("e1"));
        QRadarForwarder.enqueue(account, event("e2"));

        QRadarForwarder.tick();

        assertEquals(1, bodies.size());
        assertEquals(2, sentIds(0).size());
        assertTrue(sentIds(0).contains("e1") && sentIds(0).contains("e2"));
        assertEquals(TOKEN, authorizations.get(0));
        assertEquals(0, outbox().countDocuments());
    }

    @Test
    void queueingTheSameEventTwiceKeepsOneRow() {
        configure(httpUrl(), true);
        QRadarForwarder.enqueue(account, event("e1"));
        QRadarForwarder.enqueue(account, event("e1"));

        assertEquals(1, outbox().countDocuments());
    }

    @Test
    void anOutageKeepsTheBatchWithoutUsingUpAttemptsAndPausesTheAccount() {
        for (int outage : new int[] {401, 403, 408, 429, 500, 503}) {
            account = String.valueOf(ACCOUNTS.incrementAndGet());
            common(MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS).drop();
            bodies.clear();
            status = outage;
            configure(httpUrl(), true);
            QRadarForwarder.enqueue(account, event("e1"));

            QRadarForwarder.tick();
            int requests = bodies.size(); // OkHttp itself resends once on 408
            QRadarForwarder.tick();

            assertTrue(requests >= 1, "sent on " + outage);
            assertEquals(requests, bodies.size(), "no resend while paused after " + outage);
            Document row = outbox().find().first();
            assertEquals("SENDING", row.getString("status"), "status after " + outage);
            assertEquals(0, row.getInteger("attempts"), "attempts after " + outage);
        }
    }

    @Test
    void aRejectedBatchIsMarkedFailedAfterThreeAttempts() {
        status = 400;
        configure(httpUrl(), true);
        QRadarForwarder.enqueue(account, event("e1"));

        for (int i = 0; i < 4; i++) QRadarForwarder.tick();

        assertEquals(3, bodies.size());
        Document row = outbox().find().first();
        assertEquals("FAILED", row.getString("status"));
        assertEquals(3, row.getInteger("attempts"));
    }

    @Test
    void anUnfinishedBatchIsResentBeforeNewerEvents() {
        status = 400;
        configure(httpUrl(), true);
        QRadarForwarder.enqueue(account, event("e1"));
        QRadarForwarder.tick();
        QRadarForwarder.enqueue(account, event("e2"));
        status = 200;

        QRadarForwarder.tick();

        assertEquals(3, bodies.size());
        assertEquals(List.of("e1"), sentIds(1));
        assertEquals(List.of("e2"), sentIds(2));
        assertEquals(0, outbox().countDocuments());
    }

    @Test
    void sendsAtMostTwoHundredEventsPerRequest() {
        configure(httpUrl(), true);
        for (int i = 0; i < 201; i++) QRadarForwarder.enqueue(account, event("e" + i));

        QRadarForwarder.tick();

        assertEquals(2, bodies.size());
        assertEquals(200, sentIds(0).size());
        assertEquals(1, sentIds(1).size());
    }

    @Test
    void doesNotSendWhileAnotherPodHoldsTheLease() {
        configure(httpUrl(), true);
        QRadarForwarder.enqueue(account, event("e1"));
        MongoCollection<Document> locks = common(MongoDBCollection.ThreatDetection.SIEM_FORWARDER_LOCK);
        locks.insertOne(new Document("_id", "qradar").append("owner", "another-pod").append("expiresAt", Context.now() + 60));

        QRadarForwarder.tick();
        assertEquals(0, bodies.size());

        locks.updateOne(Filters.eq("_id", "qradar"), new Document("$set", new Document("expiresAt", Context.now() - 1)));
        QRadarForwarder.tick();
        assertEquals(1, bodies.size());
    }

    @Test
    void oneFailingAccountDoesNotStopTheOthers() {
        configure("not a url", true); // throws while the request is built
        QRadarForwarder.enqueue(account, event("e1"));
        account = String.valueOf(ACCOUNTS.incrementAndGet());
        configure(httpUrl(), true);
        QRadarForwarder.enqueue(account, event("e2"));

        QRadarForwarder.tick();

        assertEquals(1, bodies.size());
        assertEquals(List.of("e2"), sentIds(0));
    }

    @Test
    void disablingDiscardsQueuedEvents() {
        configure(httpUrl(), true);
        QRadarForwarder.enqueue(account, event("e1"));

        configure(httpUrl(), false);

        assertEquals(0, outbox().countDocuments());
    }

    @Test
    void theSavedTokenIsKeptWhenBlankAndNeverReturned() {
        configure(httpUrl(), true);
        QRadarForwarder.saveConfig(account, httpUrl(), "", true);
        Document config = QRadarForwarder.fetchConfig(account);

        assertEquals(httpUrl(), config.getString("url"));
        assertNull(config.get("authToken"));
        assertNull(QRadarForwarder.sendTestEvent(account, httpUrl(), ""));
        assertEquals(TOKEN, authorizations.get(0));
    }

    @Test
    void aFailedTestEventReturnsTheError() {
        status = 500;

        assertEquals("QRadar responded 500", QRadarForwarder.sendTestEvent(account, httpUrl(), TOKEN));
    }

    @Test
    void shortensOnlyThePayloadOfALargeEvent() {
        configure(httpUrl(), true);
        MaliciousEventDto event = event("e1");
        event.setLatestApiOrig("é\"\\".repeat(5000));

        QRadarForwarder.enqueue(account, event);

        Document sent = outbox().find().first().get("event", Document.class);
        assertTrue(sent.toJson().getBytes(StandardCharsets.UTF_8).length <= 5100);
        assertTrue(sent.getString("latestApiOrig").endsWith("...[truncated]"));
        assertEquals("/login", sent.getString("latestApiEndpoint"));
    }

    @Test
    void writesOneLeefLinePerEventToASyslogReceiver() throws Exception {
        try (ServerSocket receiver = new ServerSocket(0)) {
            CompletableFuture<String> line = CompletableFuture.supplyAsync(() -> firstLine(receiver));
            configure("tcp://127.0.0.1:" + receiver.getLocalPort(), true);
            QRadarForwarder.enqueue(account, event("e1"));

            QRadarForwarder.tick();

            String sent = line.get(10, TimeUnit.SECONDS);
            assertTrue(sent.contains("LEEF:2.0|Akto|API Threat Detection|1.0|SQLInjection|^|"), sent);
            assertTrue(sent.contains("eventId=e1"), sent);
            assertEquals(0, outbox().countDocuments());
        }
    }

    @Test
    void anUnreachableSyslogReceiverKeepsTheEvent() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        configure("tcp://127.0.0.1:" + closedPort, true);
        QRadarForwarder.enqueue(account, event("e1"));

        QRadarForwarder.tick();

        Document row = outbox().find().first();
        assertNotNull(row);
        assertEquals(0, row.getInteger("attempts"));
    }

    private void configure(String url, boolean enabled) {
        QRadarForwarder.saveConfig(account, url, TOKEN, enabled);
    }

    private String httpUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static MaliciousEventDto event(String id) {
        MaliciousEventDto event = MaliciousEventDto.newBuilder()
            .setFilterId("SQLInjection").setCategory("INJECTION").setSubCategory("SQLI").setSeverity("HIGH")
            .setActor("1.2.3.4").setLatestApiIp("1.2.3.4").setLatestApiEndpoint("/login")
            .setDetectedAt(Context.now()).setStatus(MaliciousEventDto.Status.ACTIVE).build();
        event.setId(id == null ? UUID.randomUUID().toString() : id);
        return event;
    }

    private List<String> sentIds(int request) {
        List<String> ids = new ArrayList<>();
        for (Document event : Document.parse(bodies.get(request)).getList("events", Document.class)) {
            ids.add(event.getString("_id"));
        }
        return ids;
    }

    private MongoCollection<Document> outbox() {
        return MCollection.clients[0].getDatabase(account).getCollection(MongoDBCollection.ThreatDetection.SIEM_OUTBOX);
    }

    private static MongoCollection<Document> common(String collection) {
        return MCollection.clients[0].getDatabase(DbNames.COMMON).getCollection(collection);
    }

    private static String firstLine(ServerSocket receiver) {
        try (Socket socket = receiver.accept();
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
            return in.readLine();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) out.write(buffer, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
