package com.akto.kafka;

import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Properties;

public class Kafka {
    private static final Logger logger = LoggerFactory.getLogger(Kafka.class);
    private KafkaProducer<String, String> producer;
    public boolean producerReady;

    public Kafka(String brokerIP, int lingerMS, int batchSize) {
        this(brokerIP, lingerMS, batchSize, null);
    }

    /**
     * @param maxRequestSize producer max.request.size in bytes; null keeps the Kafka default (1 MB).
     *                       The broker's message.max.bytes must be at least this large.
     */
    public Kafka(String brokerIP, int lingerMS, int batchSize, Integer maxRequestSize) {
        producerReady = false;
        try {
            setProducer(brokerIP, lingerMS, batchSize, maxRequestSize);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /** @return true when the record was handed to the producer, false when the producer is not ready. */
    public boolean send(String message,String topic) {
        if (!this.producerReady) return false;

        ProducerRecord<String, String> record = new ProducerRecord<>(topic,message);
        producer.send(record, new DemoProducerCallback());
        return true;
    }

    /** The underlying producer, e.g. to bind client metrics; null if creation failed. */
    public KafkaProducer<String, String> getProducer() {
        return producer;
    }

    public void close() {
        //this.producerReady = false;
        //producer.close(Duration.ofMillis(0)); // close immediately
    }

    private void setProducer(String brokerIP, int lingerMS, int batchSize, Integer maxRequestSize) {
        if (producer != null) close(); // close existing producer connection

        int requestTimeoutMs = 5000;
        Properties kafkaProps = new Properties();
        kafkaProps.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, brokerIP);
        kafkaProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        kafkaProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        kafkaProps.put(ProducerConfig.BATCH_SIZE_CONFIG, batchSize);
        kafkaProps.put(ProducerConfig.LINGER_MS_CONFIG, lingerMS);
        kafkaProps.put(ProducerConfig.RETRIES_CONFIG, 0);
        kafkaProps.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, requestTimeoutMs);
        kafkaProps.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, lingerMS + requestTimeoutMs);
        if (maxRequestSize != null) {
            kafkaProps.put(ProducerConfig.MAX_REQUEST_SIZE_CONFIG, maxRequestSize);
        }
        producer = new KafkaProducer<String, String>(kafkaProps);

        // test if connection successful by sending a test message in a blocking way
        // calling .get() blocks the thread till we receive a message
        // if any error then close the connection
        ProducerRecord<String, String> record = new ProducerRecord<>("akto.misc", "ping");
        try {
            producer.send(record).get();
            producerReady = true;
        } catch (Exception ignored) {
            close();
        }
    }

    private class DemoProducerCallback implements Callback {
        @Override
        public void onCompletion(RecordMetadata recordMetadata, Exception e) {
            if (e != null) {
                Kafka.this.close();
                logger.error("onCompletion error: " + e.getMessage());
            }
        }
    }

}


