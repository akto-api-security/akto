package com.akto.crons;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.akto.dto.testing.TestingRun;
import org.bson.types.ObjectId;
import org.junit.After;
import org.junit.Test;

public class GetRunningTestsStatusTest {

    private final GetRunningTestsStatus status = GetRunningTestsStatus.getRunningTests();
    private final ObjectId summaryId = new ObjectId();

    @After
    public void tearDown() {
        status.getCurrentRunningTestsMap().remove(summaryId);
    }

    private boolean runningWhenCached(TestingRun.State state) {
        status.getCurrentRunningTestsMap().put(summaryId, state);
        return status.isTestRunning(summaryId);
    }

    @Test
    public void unknownRunIsRunning() {
        assertTrue(status.isTestRunning(summaryId));
    }

    @Test
    public void queuedRunPickedUpBeforeRefreshIsRunning() {
        // cache still holds the pre-pickup SCHEDULED state for up to 10s
        assertTrue(runningWhenCached(TestingRun.State.SCHEDULED));
    }

    @Test
    public void runningRunIsRunning() {
        assertTrue(runningWhenCached(TestingRun.State.RUNNING));
    }

    @Test
    public void stoppedFailedOrCompletedRunIsNotRunning() {
        assertFalse(runningWhenCached(TestingRun.State.STOPPED));
        assertFalse(runningWhenCached(TestingRun.State.FAILED));
        assertFalse(runningWhenCached(TestingRun.State.COMPLETED));
    }
}
