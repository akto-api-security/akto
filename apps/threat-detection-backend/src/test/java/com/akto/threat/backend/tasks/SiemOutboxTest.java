package com.akto.threat.backend.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.akto.MongoBasedTest;
import com.akto.dao.MCollection;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.threat.backend.db.QRadarConfig;
import com.akto.util.DbNames;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SiemOutboxTest {

    private static final AtomicInteger ACCOUNTS = new AtomicInteger(8_000_000);
    private static final String DESTINATION = "test-destination";
    private static final int ONE_DAY = 86_400;

    private String account;
    private SiemOutbox<QRadarConfig> queue;
    private SiemOutbox.Outcome outcome;
    private final List<List<Document>> sent = new ArrayList<>();

    @BeforeAll
    static void startMongo() throws Exception {
        MongoBasedTest.beforeClass();
    }

    @AfterAll
    static void stopMongo() throws Exception {
        MongoBasedTest.afterClass();
    }

    @BeforeEach
    void setUp() {
        account = String.valueOf(ACCOUNTS.incrementAndGet());
        database(DbNames.COMMON, MongoDBCollection.ThreatDetection.SIEM_INTEGRATIONS).drop();
        database(DbNames.COMMON, MongoDBCollection.ThreatDetection.SIEM_FORWARDER_LOCK).drop();
        outcome = SiemOutbox.Outcome.delivered();
        queue = new SiemOutbox<>(DESTINATION, "Test", QRadarConfig.class, (config, events) -> {
            sent.add(events);
            return outcome;
        }, 5, ONE_DAY);
        queue.init(MCollection.clients[0]);
        queue.saveConfig(account, true, new ArrayList<>());
    }

    @Test
    void onlyRejectedEventsAreRetriedAndThenMarkedFailed() {
        for (String id : new String[] {"a", "b", "c"}) add(id);
        outcome = SiemOutbox.Outcome.rejected(Collections.singleton(1), "bad event");

        queue.tick();

        assertEquals(1, outbox().countDocuments());
        assertEquals("b:" + DESTINATION, outbox().find().first().getString("_id"));

        outcome = SiemOutbox.Outcome.rejected(Collections.singleton(0), "bad event");
        queue.tick();
        queue.tick();
        queue.tick();

        assertEquals(3, sent.size(), "a failed event is not sent again");
        assertEquals("FAILED", outbox().find().first().getString("status"));
    }

    @Test
    void unsentEventsOlderThanTheMaximumAgeAreDroppedEvenWhilePaused() {
        outcome = SiemOutbox.Outcome.outage("down");
        add("old");
        queue.tick(); // pauses the account
        age("old:" + DESTINATION);
        add("fresh");
        outbox().insertOne(new Document("_id", "old:other").append("destination", "other").append("status", "PENDING")
            .append("createdAt", twoDaysAgo()));

        queue.tick();

        assertEquals(1, sent.size());
        assertEquals(0, outbox().countDocuments(Filters.eq("_id", "old:" + DESTINATION)));
        assertEquals(1, outbox().countDocuments(Filters.eq("_id", "fresh:" + DESTINATION)));
        assertEquals(1, outbox().countDocuments(Filters.eq("_id", "old:other")), "other destinations are left alone");
    }

    private void add(String id) {
        queue.add(account, id, new Document("_id", id));
    }

    private void age(String rowId) {
        outbox().updateOne(Filters.eq("_id", rowId), Updates.set("createdAt", twoDaysAgo()));
    }

    private static Date twoDaysAgo() {
        return new Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2));
    }

    private MongoCollection<Document> outbox() {
        return database(account, MongoDBCollection.ThreatDetection.SIEM_OUTBOX);
    }

    private static MongoCollection<Document> database(String name, String collection) {
        return MCollection.clients[0].getDatabase(name).getCollection(collection);
    }
}
