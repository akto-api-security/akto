package com.akto.testing;

import static org.junit.Assert.assertEquals;

import com.akto.testing.TestExecutor.KafkaHandoff;
import org.junit.Test;

public class KafkaHandoffDecisionTest {

    @Test
    public void stoppedRunSkipsHandoff() {
        assertEquals(KafkaHandoff.STOPPED, TestExecutor.decideKafkaHandoff(false, 10, 0));
        assertEquals(KafkaHandoff.STOPPED, TestExecutor.decideKafkaHandoff(false, 0, 0));
    }

    @Test
    public void nothingQueuedIsNotAKafkaFailure() {
        assertEquals(KafkaHandoff.NOTHING_QUEUED, TestExecutor.decideKafkaHandoff(true, 0, 0));
    }

    @Test
    public void allRecordsUnsentIsAKafkaFailure() {
        assertEquals(KafkaHandoff.KAFKA_FAILED, TestExecutor.decideKafkaHandoff(true, 66, 66));
    }

    @Test
    public void sentRecordsAreHandedOff() {
        assertEquals(KafkaHandoff.HANDED_OFF, TestExecutor.decideKafkaHandoff(true, 66, 0));
        assertEquals(KafkaHandoff.HANDED_OFF, TestExecutor.decideKafkaHandoff(true, 66, 5));
    }
}
