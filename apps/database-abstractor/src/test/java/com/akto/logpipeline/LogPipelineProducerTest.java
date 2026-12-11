package com.akto.logpipeline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.Test;

public class LogPipelineProducerTest {

    /** Unset env => 10 MiB (below Mongo's 16 MB document limit). */
    @Test
    public void maxMessageBytesDefaultsTo10MiB() {
        assertEquals(10 * 1024 * 1024, LogPipelineConfig.MAX_MESSAGE_BYTES);
        assertTrue("must stay below Mongo's 16 MB document limit", LogPipelineConfig.MAX_MESSAGE_BYTES < 16 * 1000 * 1000);
        assertTrue("buffer memory must hold at least one max-size record",
                LogPipelineConfig.BUFFER_MEMORY_BYTES >= LogPipelineConfig.MAX_MESSAGE_BYTES);
    }

    @Test
    public void failureReasonClassification() {
        assertEquals(LogPipelineProducer.REASON_NO_PRODUCER, LogPipelineProducer.failureReason(null));
        assertEquals(LogPipelineProducer.REASON_TOO_LARGE,
                LogPipelineProducer.failureReason(new RecordTooLargeException("The message is 2000000 bytes")));
        assertEquals(LogPipelineProducer.REASON_TOO_LARGE,
                LogPipelineProducer.failureReason(new KafkaException("wrapped", new RecordTooLargeException("x"))));
        assertEquals(LogPipelineProducer.REASON_TIMEOUT,
                LogPipelineProducer.failureReason(new TimeoutException("metadata not available")));
        assertEquals(LogPipelineProducer.REASON_OTHER,
                LogPipelineProducer.failureReason(new IllegalStateException("boom")));
    }
}
