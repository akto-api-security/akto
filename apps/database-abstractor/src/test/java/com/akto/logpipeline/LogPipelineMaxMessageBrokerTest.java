package com.akto.logpipeline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.time.Duration;
import java.util.Collections;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.Test;

/**
 * Runs only against a real broker: set LOG_KAFKA_BROKER_URL and LOG_PIPELINE_IT_TOPIC_BIG (topic with
 * max.message.bytes >= 10 MiB) and LOG_PIPELINE_IT_TOPIC_SMALL (topic left at the 1 MiB default).
 * Skipped otherwise (CI).
 */
public class LogPipelineMaxMessageBrokerTest {

    private static final String BIG = System.getenv("LOG_PIPELINE_IT_TOPIC_BIG");
    private static final String SMALL = System.getenv("LOG_PIPELINE_IT_TOPIC_SMALL");

    @Test
    public void recordsUpToTheLimitAreDeliveredAndConsumed() throws Exception {
        assumeTrue(LogPipelineConfig.BROKER_URL != null && BIG != null && SMALL != null);

        String threeMb = payload(3 * 1024 * 1024, 'a');
        String twelveMb = payload(12 * 1024 * 1024, 'b');

        LogPipelineProducer p = LogPipelineProducer.getInstance();
        assertTrue(p.offer(BIG, "insertRuntimeLog", 1, threeMb));   // under the 10 MiB limit: delivered
        assertTrue(p.offer(BIG, "insertRuntimeLog", 1, twelveMb));  // over: rejected by the producer (too_large)
        assertTrue(p.offer(SMALL, "insertRuntimeLog", 1, threeMb)); // topic still at 1 MiB: rejected by the broker (compressed size > 1 MiB)
        Thread.sleep(5000);

        assertEquals("only the 3 MiB record reaches the big topic", 1, consumeSizes(BIG, 3 * 1024 * 1024));
        assertEquals("nothing reaches the 1 MiB topic", 0, consumeSizes(SMALL, -1));
    }

    private static int consumeSizes(String topic, int expectedLen) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, LogPipelineConfig.BROKER_URL);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, LogPipelineConfig.MAX_MESSAGE_BYTES);
        int n = 0;
        try (KafkaConsumer<String, String> c = new KafkaConsumer<>(props)) {
            c.subscribe(Collections.singletonList(topic));
            long end = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < end) {
                for (ConsumerRecord<String, String> r : c.poll(Duration.ofMillis(500))) {
                    if (expectedLen >= 0) {
                        assertEquals(expectedLen, r.value().length());
                    }
                    n++;
                }
            }
        }
        return n;
    }

    /** Random alphanumerics: barely compressible, so lz4 cannot shrink it under the broker limit. */
    private static String payload(int len, char seed) {
        java.util.Random r = new java.util.Random(seed);
        String abc = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        char[] c = new char[len];
        for (int i = 0; i < len; i++) {
            c[i] = abc.charAt(r.nextInt(abc.length()));
        }
        return new String(c);
    }
}
