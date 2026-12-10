package com.akto.metrics;

import com.akto.listener.InfraMetricsListener;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;


import static org.junit.Assert.*;

public class KafkaFlowMetricsTest {

    private static final String SCRAPE_TYPE = "text/plain; version=0.0.4; charset=utf-8";

    @Before
    public void enable() {
        CyborgMetricsConfig.setEnabledForTest(true);
    }

    @After
    public void reset() {
        CyborgMetricsConfig.setEnabledForTest(false);
    }

    @Test
    public void accountLabel_isTheRecordsAccountId() {
        assertEquals("1726615470", KafkaFlowMetrics.accountLabelFor(1726615470));
        assertEquals("unknown", KafkaFlowMetrics.accountLabelFor(null));
    }

    @Test
    public void recordPublished_emitsCounterWithKafkaTopicType() {
        KafkaFlowMetrics.recordPublished(KafkaFlowMetrics.KAFKA_MAIN, "akto.trafficdata", "bulkWriteSti", 1000000);

        String out = InfraMetricsListener.registry.scrape(SCRAPE_TYPE);
        assertTrue(lineExists(out, "kafka_published_total",
                "kafka=\"main\"", "topic=\"akto.trafficdata\"", "type=\"bulkWriteSti\"", "account_id=\"1000000\""));
    }

    @Test
    public void recordConsumed_emitsCounterProcessAndEndToEnd() {
        long publishedAt = System.currentTimeMillis() - 2_000;
        KafkaFlowMetrics.recordConsumed(KafkaFlowMetrics.KAFKA_LOGS, "akto.logs", "insertTestingLog", 1000000,
                3_000_000L, publishedAt);

        String out = InfraMetricsListener.registry.scrape(SCRAPE_TYPE);
        assertTrue(lineExists(out, "kafka_consumed_total", "kafka=\"logs\"", "topic=\"akto.logs\"", "type=\"insertTestingLog\""));
        assertTrue(lineExists(out, "kafka_process_seconds_count", "kafka=\"logs\"", "type=\"insertTestingLog\""));
        assertTrue(lineExists(out, "kafka_end_to_end_seconds_count", "kafka=\"logs\"", "type=\"insertTestingLog\""));
    }

    @Test
    public void recordConsumed_noTimestamp_skipsEndToEnd() {
        KafkaFlowMetrics.recordConsumed(KafkaFlowMetrics.KAFKA_MAIN, "akto.trafficdata", "noTsType", 1, 1L, -1L);

        String out = InfraMetricsListener.registry.scrape(SCRAPE_TYPE);
        assertTrue(lineExists(out, "kafka_process_seconds_count", "type=\"noTsType\""));
        assertFalse(lineExists(out, "kafka_end_to_end_seconds_count", "type=\"noTsType\""));
    }

    @Test
    public void recordLogWrite_emitsTimerByTypeAndPath() {
        KafkaFlowMetrics.recordLogWrite("insertRuntimeLog", KafkaFlowMetrics.PATH_MONGO_DIRECT, 1, System.nanoTime());

        String out = InfraMetricsListener.registry.scrape(SCRAPE_TYPE);
        assertTrue(lineExists(out, "log_write_seconds_count", "type=\"insertRuntimeLog\"", "path=\"mongo_direct\""));
    }

    @Test
    public void disabled_recordsNothing() {
        CyborgMetricsConfig.setEnabledForTest(false);
        KafkaFlowMetrics.recordPublished(KafkaFlowMetrics.KAFKA_MAIN, "t", "disabledType", 1);

        String out = InfraMetricsListener.registry.scrape(SCRAPE_TYPE);
        assertFalse(out.contains("type=\"disabledType\""));
    }

    private static boolean lineExists(String scrape, String metricPrefix, String... tags) {
        for (String line : scrape.split("\n")) {
            if (!line.startsWith(metricPrefix)) {
                continue;
            }
            boolean all = true;
            for (String t : tags) {
                if (!line.contains(t)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return true;
            }
        }
        return false;
    }
}
