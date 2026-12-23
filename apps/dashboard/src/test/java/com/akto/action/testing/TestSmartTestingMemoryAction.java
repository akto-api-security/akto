package com.akto.action.testing;

import com.akto.MongoBasedTest;
import com.akto.dao.context.Context;
import com.akto.dao.testing.SmartTestingMemoryDao;
import com.mongodb.BasicDBObject;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class TestSmartTestingMemoryAction extends MongoBasedTest {

    @Before
    public void clean() {
        Context.accountId.set(ACCOUNT_ID);
        SmartTestingMemoryDao.instance.getMCollection().drop();
        SmartTestingMemoryDao.instance.createIndicesIfAbsent();
    }

    private static BasicDBObject fact(String host, String kind, String key) {
        return new BasicDBObject("host", host).append("kind", kind).append("key", key).append("summary", key + " summary");
    }

    private static void store(int now, BasicDBObject... facts) {
        List<BasicDBObject> updates = new ArrayList<>();
        Collections.addAll(updates, facts);
        SmartTestingMemoryDao.UpsertResult result = SmartTestingMemoryDao.instance.upsert(updates, now);
        assertTrue(result.getRejected().toString(), result.getRejected().isEmpty());
    }

    @Test
    public void hostsCountActiveFactsByKind() {
        store(1000, fact("a.example.com", "RULE", "r1"), fact("a.example.com", "RULE", "r2"),
                fact("a.example.com", "STACK", "server"), fact("a.example.com", "STACK", "old").append("state", "RETIRED"));
        store(2000, fact("b.example.com", "OUTCOME", "BOLA"));

        SmartTestingMemoryAction action = new SmartTestingMemoryAction();
        assertEquals("SUCCESS", action.fetchSmartTestingMemoryHosts());
        List<BasicDBObject> hosts = action.getSmartTestingMemoryHosts();
        assertEquals(2, hosts.size());
        assertEquals("b.example.com", hosts.get(0).getString("host"));
        BasicDBObject a = hosts.get(1);
        assertEquals("a.example.com", a.getString("host"));
        assertEquals(3, a.getInt("facts"));
        assertEquals(2, ((BasicDBObject) a.get("byKind")).getInt("RULE"));
        assertEquals(1, ((BasicDBObject) a.get("byKind")).getInt("STACK"));
        assertEquals(1000, a.getInt("updatedTs"));
    }

    @Test
    public void factsOfAHostIncludeExpiredOnes() {
        int now = Context.now();
        store(now, fact("a.example.com", "REFUSAL", "x").append("expiresTs", now - 5), fact("a.example.com", "RULE", "r1"));

        SmartTestingMemoryAction action = new SmartTestingMemoryAction();
        assertEquals("ERROR", action.fetchSmartTestingMemory());

        action = new SmartTestingMemoryAction();
        action.setHost("a.example.com");
        assertEquals("SUCCESS", action.fetchSmartTestingMemory());
        assertEquals(2, action.getSmartTestingMemory().size());

        action = new SmartTestingMemoryAction();
        action.setHost("a.example.com");
        action.setKinds(Collections.singletonList("RULE"));
        assertEquals("SUCCESS", action.fetchSmartTestingMemory());
        assertEquals(1, action.getSmartTestingMemory().size());
        assertNotNull(action.getSmartTestingMemory().get(0).getString("id"));
    }

    @Test
    public void forgetOneFactOrAHost() {
        store(1000, fact("a.example.com", "RULE", "r1"), fact("a.example.com", "RULE", "r2"), fact("b.example.com", "RULE", "r1"));

        SmartTestingMemoryAction action = new SmartTestingMemoryAction();
        action.setHost("a.example.com");
        action.setKey("r1");
        assertEquals("key without kind is refused", "ERROR", action.forgetSmartTestingMemory());

        action = new SmartTestingMemoryAction();
        action.setHost("a.example.com");
        action.setKind("RULE");
        action.setKey("r1");
        assertEquals("SUCCESS", action.forgetSmartTestingMemory());
        assertEquals(1, action.getDeleted());

        action = new SmartTestingMemoryAction();
        action.setHost("a.example.com");
        assertEquals("SUCCESS", action.forgetSmartTestingMemory());
        assertEquals(1, action.getDeleted());
        assertEquals(1, SmartTestingMemoryDao.instance.getMCollection().countDocuments());
    }
}
