package com.akto.utils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.akto.action.DbAction;
import com.akto.action.ESClientAction;
import com.akto.dao.context.Context;
import com.akto.listener.InfraMetricsListener;
import com.akto.metrics.CyborgMetricsConfig;
import com.akto.metrics.KafkaFlowMetrics;
import io.micrometer.core.instrument.binder.kafka.KafkaClientMetrics;
import com.akto.data_actor.DbLayer;
import com.akto.dto.LogsEndpointShield;
import com.akto.dto.bulk_updates.BulkUpdates;
import com.akto.kafka.Kafka;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import com.mongodb.BasicDBObject;

import java.util.concurrent.ConcurrentHashMap;

public class KafkaUtils {
    // Local cache for environment variables
    private static final Map<String, String> envCache = new ConcurrentHashMap<>();
    private static String getCachedEnv(String key) {
        return envCache.computeIfAbsent(key, System::getenv);
    }
    // Cached set of account IDs for topic routing
    final private static Set<String> accountIdSet = getAccountIdSetFromEnv();

    private static Set<String> getAccountIdSetFromEnv() {
        String accountIdsEnv = getCachedEnv("AKTO_KAFKA_ACCOUNT_ID");
        if (accountIdsEnv != null && !accountIdsEnv.isEmpty()) {
            String[] parts = accountIdsEnv.split(",");
            Set<String> accountIdSet = new HashSet<>();
            for (String part : parts) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    accountIdSet.add(trimmed);
                }
            }
            return accountIdSet;
        }
        return Collections.emptySet();
    }
    
    private final static ObjectMapper mapper = new ObjectMapper();
    private static final Gson gson = new Gson();
    private static final LoggerMaker loggerMaker = new LoggerMaker(KafkaUtils.class, LogDb.DB_ABS);
    private static final Logger logger = LoggerFactory.getLogger(KafkaUtils.class);
    private Consumer<String, String> consumer;
    private static Kafka kafkaProducer;
    long lastSyncOffset = 0;

    public static void main(String[] args) throws Exception {
        try {
            KafkaUtils kafkaUtils = new KafkaUtils();

            // Start Kafka producer if write enabled
            if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.initKafkaProducer();
            }

            // Start fast-discovery consumer if enabled
            if (kafkaUtils.isFastDiscoveryEnabled()) {
                String brokerUrl = getBrokerUrl();
                String topicName = getFastDiscoveryTopicName();
                String groupId = "fast-discovery-consumer";
                int maxPollRecords = Integer.parseInt(getCachedEnv("AKTO_KAFKA_MAX_POLL_RECORDS_CONFIG"));

                com.akto.FastDiscoveryKafkaConsumer fastDiscoveryConsumer =
                    new com.akto.FastDiscoveryKafkaConsumer(
                        brokerUrl,
                        topicName,
                        groupId,
                        maxPollRecords
                    );
                fastDiscoveryConsumer.start();
                loggerMaker.infoAndAddToDb("Fast-discovery consumer started on topic: " + topicName, LogDb.DB_ABS);
            }

            // Start main consumer if read enabled (this blocks)
            if (kafkaUtils.isReadEnabled()) {
                kafkaUtils.initKafkaConsumer();
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in main: " + e.toString(), LogDb.DB_ABS);
        }

    }

    public static String getReadTopicName() {
        try {
            String accountIdStr = getCachedEnv("AKTO_KAFKA_ACCOUNT_ID");
            if (accountIdStr != null && !accountIdStr.isEmpty()) {
                int accountId = Integer.parseInt(accountIdStr);
                return getTopicNameForAccount("AKTO_KAFKA_TOPIC_NAME", accountId);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in getReadTopicName: "+ e.toString());
        }
        return getCachedEnv("AKTO_KAFKA_TOPIC_NAME");
    }

    public void initKafkaConsumer() {
        System.out.println("kafka init consumer called");
        String topicName = getReadTopicName();
        String kafkaBrokerUrl = getCachedEnv("AKTO_KAFKA_BROKER_URL"); // kafka1:19092
        String isKubernetes = getCachedEnv("IS_KUBERNETES");
        if (isKubernetes != null && isKubernetes.equalsIgnoreCase("true")) {
            kafkaBrokerUrl = "127.0.0.1:29092";
        }
        String groupIdConfig =  getCachedEnv("AKTO_KAFKA_GROUP_ID_CONFIG");
        int maxPollRecordsConfig = Integer.parseInt(getCachedEnv("AKTO_KAFKA_MAX_POLL_RECORDS_CONFIG"));

        Properties properties = configProperties(kafkaBrokerUrl, groupIdConfig, maxPollRecordsConfig);
        this.consumer = new KafkaConsumer<>(properties);

        // Bind Kafka consumer metrics (lag, consume-rate, offsets) — only when metrics are enabled.
        if (CyborgMetricsConfig.isEnabled()) {
            try {
                new KafkaClientMetrics(this.consumer).bindTo(InfraMetricsListener.registry);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error binding main Kafka consumer metrics: " + e.toString());
            }
        }

        final Thread mainThread = Thread.currentThread();
        final AtomicBoolean exceptionOnCommitSync = new AtomicBoolean(false);


        Runtime.getRuntime().addShutdownHook(new Thread() {
            public void run() {
                consumer.wakeup();
                try {
                    if (!exceptionOnCommitSync.get()) {
                        mainThread.join();
                    }
                } catch (InterruptedException e) {
                    e.printStackTrace();
                } catch (Error e){
                    loggerMaker.errorAndAddToDb("Error in add shut down hook: "+ e.toString());
                }
            }
        });


        try {
            this.consumer.subscribe(Arrays.asList(topicName));
            loggerMaker.infoAndAddToDb("Kafka Consumer subscribed");
            // Reused across polls; accumulates endpoint-shield logs within a single poll and
            // is flushed as one batched insertMany per account at the end of each poll.
            Map<Integer, List<LogsEndpointShield>> shieldLogBuffer = new HashMap<>();
            while (true) {
                ConsumerRecords<String, String> records = this.consumer.poll(Duration.ofMillis(10000));
                try {
                    this.consumer.commitSync();
                } catch (Exception e) {
                    throw e;
                }

                shieldLogBuffer.clear();
                for (ConsumerRecord<String,String> r: records) {
                    try {
                        lastSyncOffset++;
                        if (lastSyncOffset % 100 == 0) {
                            logger.info("Committing offset at position: " + lastSyncOffset);
                        }

                        long processStart = System.nanoTime();
                        String type = null;
                        Object recordAccountId = null;
                        try {
                            Map<String, Object> json = gson.fromJson(r.value(), Map.class);
                            type = (String) json.get("triggerMethod");
                            Object acc = json.get("accountId");
                            recordAccountId = acc instanceof Number ? ((Number) acc).intValue() : acc;
                            triggerWrites(json, shieldLogBuffer);
                        } finally {
                            KafkaFlowMetrics.recordConsumed(KafkaFlowMetrics.KAFKA_MAIN, r.topic(), type, recordAccountId,
                                    System.nanoTime() - processStart, r.timestamp());
                        }
                    } catch (Exception e) {
                        loggerMaker.errorAndAddToDb(e, "Error in parseAndTriggerWrites " + e);
                        continue;
                    }
                }
                flushEndpointShieldLogs(shieldLogBuffer);
            }
        } catch (WakeupException ignored) {
          // nothing to catch. This exception is called from the shutdown hook.
        } catch (Exception e) {
            exceptionOnCommitSync.set(true);
            loggerMaker.errorAndAddToDb("Exception in init kafka consumer  " + e.toString());
            e.printStackTrace();
            System.exit(0);
        } finally {
            this.consumer.close();
        }
    }

    // unset or invalid -> null, which keeps the Kafka default (1 MB)
    static Integer parseOptionalPositiveInt(String value) {
        if (value == null || value.trim().isEmpty()) return null;
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException e) {
            logger.error("Invalid AKTO_KAFKA_PRODUCER_MAX_REQUEST_SIZE: " + value);
            return null;
        }
    }

    public void initKafkaProducer() {
        String kafkaBrokerUrl = getCachedEnv("AKTO_KAFKA_BROKER_URL");
        int batchSize = Integer.parseInt(getCachedEnv("AKTO_KAFKA_PRODUCER_BATCH_SIZE"));
        int kafkaLingerMS = Integer.parseInt(getCachedEnv("AKTO_KAFKA_PRODUCER_LINGER_MS"));
        Integer maxRequestSize = parseOptionalPositiveInt(getCachedEnv("AKTO_KAFKA_PRODUCER_MAX_REQUEST_SIZE"));
        kafkaProducer = new Kafka(kafkaBrokerUrl, kafkaLingerMS, batchSize, maxRequestSize);
        // Bind producer client metrics (record-send/error/byte rate per topic), like the consumer's.
        if (CyborgMetricsConfig.isEnabled() && kafkaProducer.getProducer() != null) {
            try {
                new KafkaClientMetrics(kafkaProducer.getProducer()).bindTo(InfraMetricsListener.registry);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error binding main Kafka producer metrics: " + e.toString());
            }
        }
        logger.info("Kafka Producer Init maxRequestSize=" + (maxRequestSize == null ? "default" : maxRequestSize) + " " + Context.now());
    }


    public static void parseAndTriggerWrites(String message) throws Exception {
        parseAndTriggerWrites(message, null);
    }

    public static void parseAndTriggerWrites(String message, Map<Integer, List<LogsEndpointShield>> shieldLogBuffer) throws Exception {
        Map<String, Object> json = gson.fromJson(message, Map.class);
        triggerWrites(json, shieldLogBuffer);
    }

    static void triggerWrites(Map<String, Object> json, Map<Integer, List<LogsEndpointShield>> shieldLogBuffer) throws Exception {
        DbAction dbAction = new DbAction();
        ESClientAction esClientAction = new ESClientAction();
        String triggerMethod = (String) json.get("triggerMethod");
        String payload = (String) json.get("payload");
        Double accIdDouble = (Double) json.get("accountId");
        int accountId = accIdDouble.intValue();
        Context.accountId.set(accountId);

        // Non-BulkUpdates payloads: handle before the List<BulkUpdates> parse below.
        // Endpoint-shield logs are shipped as a single LogsEndpointShield POJO. When a buffer
        // is supplied (main consumer loop) we accumulate per-account and flush one batched
        // insertMany per poll; otherwise (e.g. fast-discovery consumer) fall back to a single
        // w:1 insert. Either way this runs consumer-side, off the API request hot path.
        if ("insertEndpointShieldLog".equals(triggerMethod)) {
            LogsEndpointShield esLog = mapper.readValue(payload, LogsEndpointShield.class);
            if (shieldLogBuffer != null) {
                shieldLogBuffer.computeIfAbsent(accountId, k -> new ArrayList<>()).add(esLog);
            } else {
                DbLayer.insertEndpointShieldLog(esLog);
            }
            return;
        }

        if ("storeAgentQueryRecords".equals(triggerMethod)) {
            List<AgentQueryRecord> agentQueryRecords = mapper.readValue(payload, new TypeReference<List<AgentQueryRecord>>(){});
            esClientAction.setAgentQueryRecords(agentQueryRecords);
            esClientAction.storeAgentQueryRecords();
            return;
        }

        // TestingRunResult writes are raw-document inserts, not BulkUpdates filter+diff pairs, so
        // they carry their own payload shape too. Reuse DbAction's conversion logic (workflow node
        // remap, aiSummaryTraces placement, id conversions) by driving it through the same action
        // methods the live HTTP endpoints call, instead of re-parsing straight into TestingRunResult.
        if ("insertTestingRunResults".equals(triggerMethod)) {
            BasicDBObject raw = gson.fromJson(payload, BasicDBObject.class);
            dbAction.setTestingRunResult(raw);
            dbAction.insertTestingRunResults();
            return;
        }

        List<BulkUpdates> bulkWrites = mapper.readValue(payload, new TypeReference<List<BulkUpdates>>(){});


        switch (triggerMethod) {
            case "bulkWriteSti":
                dbAction.setWritesForSti(bulkWrites);
                dbAction.bulkWriteSti();
                break;

            case "bulkWriteSampleData":
                dbAction.setWritesForSampleData(bulkWrites);
                dbAction.bulkWriteSampleData();
                break;

            case "bulkWriteSensitiveSampleData":
                dbAction.setWritesForSensitiveSampleData(bulkWrites);
                dbAction.bulkWriteSensitiveSampleData();
                break;

            case "bulkWriteSensitiveParamInfo":
                dbAction.setWritesForSensitiveParamInfo(bulkWrites);
                dbAction.bulkWriteSensitiveParamInfo();
                break;

            case "bulkWriteTrafficInfo":
                dbAction.setWritesForTrafficInfo(bulkWrites);
                dbAction.bulkWriteTrafficInfo();
                break;

            case "bulkWriteTrafficMetrics":
                dbAction.setWritesForTrafficMetrics(bulkWrites);
                dbAction.bulkWriteTrafficMetrics();
                break;

            case "bulkWriteTestingRunIssues":
                dbAction.setWritesForTestingRunIssues(bulkWrites);
                dbAction.bulkWriteTestingRunIssues();
                break;

            case "bulkWriteSuspectSampleData":
                dbAction.setWritesForSuspectSampleData(bulkWrites);
                dbAction.bulkWriteSuspectSampleData();
                break;

            case "bulkWriteApiInfo":
                // Convert BulkUpdates to BasicDBObject list for api_info
                List<BasicDBObject> apiInfoList = convertToApiInfoList(bulkWrites);
                dbAction.setApiInfoList(apiInfoList);
                dbAction.bulkWriteApiInfo();
                break;

            default:
                break;
        }
    }

    /**
     * Flush the per-poll endpoint-shield log buffer: one batched, unordered, w:1 insertMany
     * per account. Called once at the end of each consumer poll so a poll's worth of logs
     * costs a single Mongo round trip instead of one insert per log.
     */
    public static void flushEndpointShieldLogs(Map<Integer, List<LogsEndpointShield>> shieldLogBuffer) {
        if (shieldLogBuffer == null || shieldLogBuffer.isEmpty()) {
            return;
        }
        if (DbAction.disableLogWrites) {
            // Drop already-queued logs too, so enabling the flag stops writes immediately.
            shieldLogBuffer.clear();
            return;
        }
        for (Map.Entry<Integer, List<LogsEndpointShield>> entry : shieldLogBuffer.entrySet()) {
            try {
                Context.accountId.set(entry.getKey());
                DbLayer.insertEndpointShieldLogs(entry.getValue());
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error flushing endpoint shield logs for account " + entry.getKey() + ": " + e);
            }
        }
        shieldLogBuffer.clear();
    }

    /**
     * Convert BulkUpdates to BasicDBObject list for api_info writes.
     * Extracts the _id filters and applies updates to build complete API info objects.
     */
    private static List<BasicDBObject> convertToApiInfoList(List<BulkUpdates> bulkWrites) {
        List<BasicDBObject> apiInfoList = new ArrayList<>();

        for (BulkUpdates write : bulkWrites) {
            BasicDBObject apiInfo = new BasicDBObject();
            Map<String, Object> filters = write.getFilters();

            // Extract _id
            if (filters.containsKey("_id")) {
                apiInfo.put("id", filters.get("_id"));
            }

            // Apply updates to create complete ApiInfo object
            for (String updateStr : write.getUpdates()) {
                try {
                    Map<String, Object> update = gson.fromJson(updateStr, Map.class);
                    String field = (String) update.get("field");
                    Object value = update.get("val");
                    if (field != null && value != null) {
                        // Convert numeric fields from Double to Integer if needed
                        if ((field.equals("discoveredTimestamp") || field.equals("lastSeen")) && value instanceof Number) {
                            value = ((Number) value).intValue();
                        }
                        // Convert collection IDs from List<Double> to List<Integer>
                        if (field.equals("collectionIds") && value instanceof List) {
                            List<Number> numList = (List<Number>) value;
                            List<Integer> intList = new ArrayList<>();
                            for (Number num : numList) {
                                intList.add(num.intValue());
                            }
                            value = intList;
                        }
                        apiInfo.put(field, value);
                    }
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Failed to parse update: " + updateStr);
                }
            }

            apiInfoList.add(apiInfo);
        }

        return apiInfoList;
    }

    public static Properties configProperties(String kafkaBrokerUrl, String groupIdConfig, int maxPollRecordsConfig) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaBrokerUrl);
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, maxPollRecordsConfig);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, groupIdConfig);
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);

        return properties;
    }

    public boolean isReadEnabled() {
        String readEnabled = getCachedEnv("KAFKA_READ_ENABLED");
        if (readEnabled == null) {
            return false;
        }
        return readEnabled.equalsIgnoreCase("true");
    }

    public boolean isWriteEnabled() {
        String writeEnabled = getCachedEnv("KAFKA_WRITE_ENABLED");
        if (writeEnabled == null) {
            return false;
        }
        return writeEnabled.equalsIgnoreCase("true");
    }

    /**
     * Check if fast-discovery Kafka topic is enabled.
     * Used by FastDiscoveryKafkaConsumer to determine if it should start.
     */
    public boolean isFastDiscoveryEnabled() {
        String fastDiscoveryEnabled = getCachedEnv("FAST_DISCOVERY_KAFKA_ENABLED");
        if (fastDiscoveryEnabled == null) {
            return false;  // Disabled by default
        }
        return fastDiscoveryEnabled.equalsIgnoreCase("true");
    }

    /**
     * Get the fast-discovery Kafka topic name.
     * Default: akto.fast-discovery.writes
     */
    public static String getFastDiscoveryTopicName() {
        String topicName = getCachedEnv("FAST_DISCOVERY_KAFKA_TOPIC_NAME");
        if (topicName == null || topicName.isEmpty()) {
            return "akto.fast-discovery.writes";  // Default topic name
        }
        return topicName;
    }

    /**
     * Get broker URL for Kafka connections.
     */
    public static String getBrokerUrl() {
        String kafkaBrokerUrl = getCachedEnv("AKTO_KAFKA_BROKER_URL");
        String isKubernetes = getCachedEnv("IS_KUBERNETES");
        if (isKubernetes != null && isKubernetes.equalsIgnoreCase("true")) {
            return "127.0.0.1:29092";
        }
        return kafkaBrokerUrl != null ? kafkaBrokerUrl : "localhost:9092";
    }

    /**
     * Insert data to fast-discovery Kafka topic.
     * Used by fastDiscoveryBulkWriteSti and fastDiscoveryBulkWriteApiInfo endpoints.
     */
    public void insertFastDiscoveryData(Object data, String triggerMethod, int accountId) {
        try {
            String topicName = getFastDiscoveryTopicName();
            String payloadStr = gson.toJson(data);
            BasicDBObject obj = new BasicDBObject();
            obj.put("triggerMethod", triggerMethod);
            obj.put("payload", payloadStr);
            obj.put("accountId", accountId);
            obj.put("source", "fast-discovery");  // Mark source for identification

            if (kafkaProducer.send(obj.toString(), topicName)) {
                KafkaFlowMetrics.recordPublished(KafkaFlowMetrics.KAFKA_MAIN, topicName, triggerMethod, accountId);
            }
            loggerMaker.infoAndAddToDb("Sent fast-discovery data to topic: " + topicName, LogDb.DB_ABS);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertFastDiscoveryData: " + e.toString(), LogDb.DB_ABS);
        }
    }

    /**
     * Start FastDiscoveryKafkaConsumer in a background thread.
     * Called from InitializerListener.contextInitialized() when web app starts.
     * This runs independently from the main Kafka consumer.
     */
    public void startFastDiscoveryConsumer() {
        try {
            String brokerUrl = getBrokerUrl();
            String topicName = getFastDiscoveryTopicName();
            String groupId = "fast-discovery-consumer";
            int maxPollRecords = Integer.parseInt(getCachedEnv("AKTO_KAFKA_MAX_POLL_RECORDS_CONFIG"));

            loggerMaker.infoAndAddToDb("Starting FastDiscoveryKafkaConsumer in background thread...", LogDb.DB_ABS);

            // Create and start consumer in background thread
            com.akto.FastDiscoveryKafkaConsumer fastDiscoveryConsumer =
                new com.akto.FastDiscoveryKafkaConsumer(
                    brokerUrl, topicName, groupId, maxPollRecords
                );

            fastDiscoveryConsumer.start();  // Spawns daemon thread
            loggerMaker.infoAndAddToDb("Fast-discovery consumer started on topic: " + topicName, LogDb.DB_ABS);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error starting FastDiscoveryKafkaConsumer: " + e.toString(), LogDb.DB_ABS);
        }
    }


    public static String getTopicNameForAccount(String defaultTopicEnvVar, int accountId) {
        String defaultTopic = getCachedEnv(defaultTopicEnvVar);
        return defaultTopic + "_" + accountId;
    }

    public void insertData(List<BulkUpdates> writes, String triggerMethod, int accountId) {
        try {
            if (accountIdSet != null && accountIdSet.contains(String.valueOf(accountId))) {
                String topicName = getTopicNameForAccount("AKTO_KAFKA_TOPIC_NAME", accountId);
                insertDataCore(writes, triggerMethod, accountId, "", topicName, "kafka insertData (custom topic)");
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertData: "+ e.toString());
        }

        insertDataCore(writes, triggerMethod, accountId, "AKTO_KAFKA_TOPIC_NAME", null, "kafka insertData");
    }

    /**
     * Ship a single endpoint-shield log to Kafka (producer side) instead of writing to Mongo
     * synchronously on the API request. The consumer service picks it up via
     * parseAndTriggerWrites() and writes it to Mongo asynchronously, decoupling log volume
     * from the request hot path and from Mongo write pressure. Routes to the same topic the
     * main consumer reads (per-account topic when configured, else AKTO_KAFKA_TOPIC_NAME).
     */
    public void insertEndpointShieldLog(LogsEndpointShield log, int accountId) {
        try {
            if (accountIdSet != null && accountIdSet.contains(String.valueOf(accountId))) {
                String topicName = getTopicNameForAccount("AKTO_KAFKA_TOPIC_NAME", accountId);
                insertDataCore(log, "insertEndpointShieldLog", accountId, "", topicName, "kafka insertEndpointShieldLog (custom topic)");
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertEndpointShieldLog: " + e.toString());
        }
        insertDataCore(log, "insertEndpointShieldLog", accountId, "AKTO_KAFKA_TOPIC_NAME", null, "kafka insertEndpointShieldLog");
    }

    public void insertDataSecondary(Object writes, String triggerMethod, int accountId) {
        String skipSecondaryData = getCachedEnv("SKIP_SECONDARY_DATA");
        if (skipSecondaryData != null && skipSecondaryData.equalsIgnoreCase("true")) {
            return;
        }
        insertDataCore(writes, triggerMethod, accountId, "AKTO_KAFKA_TOPIC_NAME_SECONDARY", "akto.secondary.trafficdata", "kafka insertDataSecondary");
    }

    /*
     * By default, traffic Metrics and traffic Info are sent to the same kafka topic.
     * In case of high load, we send them to a different topic
     * and add a separate consumer for the topic.
     */
    public void insertDataTraffic(List<BulkUpdates> writes, String triggerMethod, int accountId) {
        return;
        // insertDataCore(writes, triggerMethod, accountId, "AKTO_KAFKA_TOPIC_NAME_TRAFFIC", "akto.trafficdata", "kafka insertDataTraffic");
    }

    public void insertDataCore(Object writes, String triggerMethod, int accountId, String topicEnvVar, String defaultTopic, String errorContext) {
        try {
            // Retrieve topic name from local cache or use default if specified
            String topicName = getCachedEnv(topicEnvVar);
            if (topicName == null) {
                if (defaultTopic != null) {
                    topicName = defaultTopic;
                } else {
                    throw new Exception(topicEnvVar + " is null and no default topic provided");
                }
            }
            String payloadStr = gson.toJson(writes);
            BasicDBObject obj = new BasicDBObject();
            obj.put("triggerMethod", triggerMethod);
            obj.put("payload", payloadStr);
            obj.put("accountId", accountId);
            if (kafkaProducer.send(obj.toString(), topicName)) {
                KafkaFlowMetrics.recordPublished(KafkaFlowMetrics.KAFKA_MAIN, topicName, triggerMethod, accountId);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in " + errorContext + " " + e.toString());
        }
    }
}