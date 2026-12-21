package com.akto.action;

import com.akto.dao.context.Context;
import com.akto.dao.testing.SmartTestingMemoryDao;
import com.akto.utils.MongoBasedTest;
import com.mongodb.BasicDBObject;
import com.opensymphony.xwork2.Action;
import org.apache.struts2.json.JSONPopulator;
import org.apache.struts2.json.JSONUtil;
import org.bson.Document;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * The smart-testing memory endpoints, with request bodies populated the way the Struts JSON interceptor populates
 * them, against Mongo.
 */
public class SmartTestingMemoryActionTest extends MongoBasedTest {

    private static final String SUCCESS = Action.SUCCESS.toUpperCase();
    private static final String ERROR = Action.ERROR.toUpperCase();
    private static final String HOST = "api.example.com";

    @Before
    public void empty() {
        Context.accountId.set(ACCOUNT_ID);
        SmartTestingMemoryDao.instance.getMCollection().deleteMany(new BasicDBObject());
        SmartTestingMemoryDao.instance.createIndicesIfAbsent();
    }

    private static DbAction action(String requestBody) throws Exception {
        DbAction action = new DbAction();
        new JSONPopulator().populateObject(action, (Map) JSONUtil.deserialize(requestBody));
        return action;
    }

    private static DbAction upsert(String... updates) throws Exception {
        DbAction action = action("{\"smartTestingMemoryUpdates\":[" + String.join(",", updates) + "]}");
        assertEquals(SUCCESS, action.upsertSmartTestingMemory());
        return action;
    }

    private static List<BasicDBObject> fetch(String body) throws Exception {
        DbAction action = action(body);
        assertEquals(SUCCESS, action.fetchSmartTestingMemory());
        return action.getSmartTestingMemory();
    }

    private static Document stored(String kind, String key) {
        return SmartTestingMemoryDao.instance.getMCollection().withDocumentClass(Document.class)
                .find(new BasicDBObject("host", HOST).append("kind", kind).append("key", key)).first();
    }

    private static int num(Document doc, String field) {
        return ((Number) doc.get(field)).intValue();
    }

    @Test
    public void insertThenUpdateKeepsCreatedAndCountsOutcomes() throws Exception {
        DbAction first = upsert("{\"host\":\"API.Example.com\",\"kind\":\"RECIPE\",\"key\":\"POST /plans/copy\",\"subject\":\"POST /plans/copy\","
                + "\"summary\":\"Copy works with a new id\",\"data\":{\"method\":\"POST\",\"path\":\"/plans/copy\",\"setup\":[{\"method\":\"GET\"}]},"
                + "\"evidence\":{\"statuses\":[200,201]},\"confidence\":0.6}");
        assertEquals(1, first.getUpserted());
        assertTrue(first.getRejected().isEmpty());

        Document doc = stored("RECIPE", "POST /plans/copy");
        assertNotNull("host is stored lowercase", doc);
        int created = num(doc, "createdTs");
        assertTrue(created > 0);
        assertEquals(0, num(doc, "uses"));
        assertEquals(0, num(doc, "successes"));
        assertEquals(0, num(doc, "failures"));
        assertEquals("ACTIVE", doc.getString("state"));
        assertEquals(0, num(doc, "expiresTs"));
        assertEquals(0.6, doc.getDouble("confidence"), 1e-9);
        assertEquals("/plans/copy", ((Document) doc.get("data")).getString("path"));

        Context.accountId.set(ACCOUNT_ID);
        upsert("{\"host\":\"api.example.com\",\"kind\":\"RECIPE\",\"key\":\"POST /plans/copy\",\"outcome\":\"WORKED\",\"confidence\":0.8}");
        upsert("{\"host\":\"api.example.com\",\"kind\":\"RECIPE\",\"key\":\"POST /plans/copy\",\"outcome\":\"WORKED\"}");
        upsert("{\"host\":\"api.example.com\",\"kind\":\"RECIPE\",\"key\":\"POST /plans/copy\",\"outcome\":\"FAILED\"}");

        assertEquals(1, SmartTestingMemoryDao.instance.getMCollection().countDocuments());
        doc = stored("RECIPE", "POST /plans/copy");
        assertEquals("createdTs is set on insert only", created, num(doc, "createdTs"));
        assertEquals(3, num(doc, "uses"));
        assertEquals(2, num(doc, "successes"));
        assertEquals(1, num(doc, "failures"));
        assertTrue(num(doc, "lastConfirmedTs") > 0);
        assertEquals(0.8, doc.getDouble("confidence"), 1e-9);
        assertEquals("fields not sent are kept", "Copy works with a new id", doc.getString("summary"));
    }

    @Test
    public void indexesAreCreated() {
        boolean unique = false, byTime = false;
        for (Document index : SmartTestingMemoryDao.instance.getMCollection().listIndexes()) {
            Document key = (Document) index.get("key");
            if (key.keySet().equals(new java.util.LinkedHashSet<>(java.util.Arrays.asList("host", "kind", "key")))) {
                unique = Boolean.TRUE.equals(index.get("unique"));
            }
            if (key.keySet().equals(new java.util.LinkedHashSet<>(java.util.Arrays.asList("host", "updatedTs")))) {
                byTime = ((Number) key.get("updatedTs")).intValue() == -1;
            }
        }
        assertTrue("unique (host, kind, key)", unique);
        assertTrue("(host, updatedTs desc)", byTime);
    }

    @Test
    public void firstWriteWithOutcomeStartsCountersFromIt() throws Exception {
        upsert("{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"name unique\",\"outcome\":\"FAILED\"}");
        Document doc = stored("RULE", "name unique");
        assertEquals(1, num(doc, "uses"));
        assertEquals(0, num(doc, "successes"));
        assertEquals(1, num(doc, "failures"));
        assertEquals(0, num(doc, "lastConfirmedTs"));
    }

    @Test
    public void badUpdatesAreRejectedOneByOne() throws Exception {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 17 * 1024; i++) big.append('x');
        StringBuilder longSummary = new StringBuilder();
        for (int i = 0; i < 1500; i++) longSummary.append('s');
        DbAction action = upsert(
                "{\"host\":\"api.example.com\",\"kind\":\"SECRET\",\"key\":\"k\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"big\",\"data\":{\"blob\":\"" + big + "\"}}",
                "{\"host\":\"\",\"kind\":\"RULE\",\"key\":\"k\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\" \"}",
                "{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"k\",\"state\":\"GONE\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"k\",\"outcome\":\"MAYBE\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"ok\",\"summary\":\"" + longSummary + "\"}");
        assertEquals(1, action.getUpserted());
        List<Integer> indexes = new ArrayList<>();
        for (BasicDBObject r : action.getRejected()) {
            indexes.add(r.getInt("index"));
            assertFalse(r.getString("reason").isEmpty());
        }
        assertEquals(java.util.Arrays.asList(0, 1, 2, 3, 4, 5), indexes);
        assertEquals("strings are cut, not rejected", 1000, stored("RULE", "ok").getString("summary").length());
        assertNull(stored("RULE", "big"));
    }

    @Test
    public void tooManyUpdatesFailsTheCall() throws Exception {
        List<String> updates = new ArrayList<>();
        for (int i = 0; i <= SmartTestingMemoryDao.MAX_UPDATES_PER_CALL; i++) {
            updates.add("{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"k" + i + "\"}");
        }
        DbAction action = action("{\"smartTestingMemoryUpdates\":[" + String.join(",", updates) + "]}");
        assertEquals(ERROR, action.upsertSmartTestingMemory());
        assertEquals(0, SmartTestingMemoryDao.instance.getMCollection().countDocuments());
    }

    @Test
    public void fetchFiltersByKindTimeExpiryAndState() throws Exception {
        int now = Context.now();
        upsert("{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"r1\",\"summary\":\"rule\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"REFUSAL\",\"key\":\"x1\",\"expiresTs\":" + (now + 3600) + "}",
                "{\"host\":\"api.example.com\",\"kind\":\"REFUSAL\",\"key\":\"x2\",\"expiresTs\":" + (now - 10) + "}",
                "{\"host\":\"api.example.com\",\"kind\":\"STACK\",\"key\":\"old\",\"state\":\"RETIRED\"}",
                "{\"host\":\"other.example.com\",\"kind\":\"RULE\",\"key\":\"r1\"}");

        List<BasicDBObject> all = fetch("{\"host\":\"api.example.com\"}");
        assertEquals("expired and retired facts are skipped", 2, all.size());
        for (BasicDBObject fact : all) {
            assertNull(fact.get("_id"));
            assertEquals(24, fact.getString("id").length());
            assertEquals(HOST, fact.getString("host"));
        }

        assertEquals(3, fetch("{\"host\":\"api.example.com\",\"includeExpired\":true}").size());

        List<BasicDBObject> rules = fetch("{\"host\":\"api.example.com\",\"kinds\":[\"RULE\"]}");
        assertEquals(1, rules.size());
        assertEquals("rule", rules.get(0).getString("summary"));

        assertEquals(0, fetch("{\"host\":\"api.example.com\",\"updatedAfter\":" + (now + 100) + "}").size());
        assertEquals(2, fetch("{\"host\":\"api.example.com\",\"updatedAfter\":" + (now - 100) + "}").size());
        assertEquals(1, fetch("{\"host\":\"api.example.com\",\"limit\":1}").size());

        assertEquals(ERROR, action("{}").fetchSmartTestingMemory());
    }

    @Test
    public void deleteByHostKindAndKey() throws Exception {
        upsert("{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"r1\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"r2\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"OWN_OBJECT\",\"key\":\"plans:p1\"}",
                "{\"host\":\"api.example.com\",\"kind\":\"STACK\",\"key\":\"server\"}",
                "{\"host\":\"other.example.com\",\"kind\":\"RULE\",\"key\":\"r1\"}");

        assertEquals(ERROR, action("{\"kind\":\"RULE\"}").deleteSmartTestingMemory());
        assertEquals(ERROR, action("{\"host\":\"api.example.com\",\"key\":\"r1\"}").deleteSmartTestingMemory());
        assertEquals(ERROR, action("{\"host\":\"api.example.com\",\"kind\":\"NOPE\"}").deleteSmartTestingMemory());

        DbAction one = action("{\"host\":\"api.example.com\",\"kind\":\"RULE\",\"key\":\"r1\"}");
        assertEquals(SUCCESS, one.deleteSmartTestingMemory());
        assertEquals(1, one.getDeleted());

        DbAction kind = action("{\"host\":\"api.example.com\",\"kind\":\"RULE\"}");
        assertEquals(SUCCESS, kind.deleteSmartTestingMemory());
        assertEquals(1, kind.getDeleted());

        DbAction host = action("{\"host\":\"API.example.com\"}");
        assertEquals(SUCCESS, host.deleteSmartTestingMemory());
        assertEquals(2, host.getDeleted());

        assertEquals("other hosts are untouched", 1, SmartTestingMemoryDao.instance.getMCollection().countDocuments());
    }
}
