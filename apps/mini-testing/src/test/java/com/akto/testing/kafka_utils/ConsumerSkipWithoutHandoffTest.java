package com.akto.testing.kafka_utils;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.mongodb.BasicDBObject;
import org.bson.types.ObjectId;
import org.junit.After;
import org.junit.Test;

public class ConsumerSkipWithoutHandoffTest {

    @After
    public void tearDown() {
        TestingStateStore.clear();
    }

    @Test
    public void consumerIsSkippedWhenProducerNeverHandedOff() {
        BasicDBObject state = new BasicDBObject();
        state.put(TestingStateStore.PRODUCER_RUNNING, true);
        state.put(TestingStateStore.CONSUMER_RUNNING, false);
        state.put(TestingStateStore.SUMMARY_ID, new ObjectId().toHexString());
        TestingStateStore.update(state);

        long start = System.currentTimeMillis();
        new ConsumerUtil().init(60);

        assertTrue("consumer should return immediately", System.currentTimeMillis() - start < 5_000);
        assertNull("state of the finished run is cleared", TestingStateStore.read());
    }
}
