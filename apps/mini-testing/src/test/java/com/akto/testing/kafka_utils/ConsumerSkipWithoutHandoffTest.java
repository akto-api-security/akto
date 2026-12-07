package com.akto.testing.kafka_utils;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.akto.util.Constants;
import com.mongodb.BasicDBObject;
import java.io.File;
import org.bson.types.ObjectId;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ConsumerSkipWithoutHandoffTest {

    private final File stateDir = new File(Constants.TESTING_STATE_FOLDER_PATH);
    private boolean stateDirExisted;

    @Before
    public void setUp() {
        stateDirExisted = stateDir.exists();
    }

    @After
    public void tearDown() {
        TestingStateStore.clear();
        if (!stateDirExisted) {
            // don't leave the state file this test persisted in the working directory
            new File(stateDir, Constants.TESTING_STATE_FILE_NAME).delete();
            stateDir.delete();
        }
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
