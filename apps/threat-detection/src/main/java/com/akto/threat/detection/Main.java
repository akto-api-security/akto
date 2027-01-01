package com.akto.threat.detection;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.Metric;
import org.apache.kafka.common.MetricName;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import com.akto.data_actor.ClientActor;
import com.akto.DaoInit;
import com.akto.RuntimeMode;
import com.akto.dao.context.Context;
import com.akto.data_actor.DataActor;
import com.akto.data_actor.DataActorFactory;
import com.akto.dto.*;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.kafka.KafkaConfig;
import com.akto.kafka.KafkaConsumerConfig;
import com.akto.kafka.KafkaProducerConfig;
import com.akto.kafka.Serializer;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.metrics.AllMetrics;
import com.akto.metrics.ModuleInfoWorker;
import com.akto.threat.detection.constants.KafkaTopic;
import com.akto.threat.detection.hyperscan.HyperscanThreatMatcher;
import com.akto.threat.detection.hyperscan.PatternUpdateService;
import com.akto.threat.detection.crons.ApiCountInfoRelayCron;
import com.akto.threat.detection.ip_api_counter.CmsCounterLayer;
import com.akto.threat.detection.ip_api_counter.DistributionCalculator;
import com.akto.threat.detection.ip_api_counter.DistributionDataForwardLayer;
import com.akto.threat.detection.ip_api_counter.DistributionStreamConsumer;
import com.akto.threat.detection.tasks.ConfigPoller;
import com.akto.threat.detection.tasks.MaliciousTrafficDetectorTask;
import com.akto.threat.detection.tasks.SendGuardrailEventsToBackend;
import com.akto.threat.detection.tasks.SendMaliciousEventsToBackend;
import com.akto.threat.detection.kafka.KafkaProtoProducer;
import com.akto.threat.detection.utils.Utils;
import com.mongodb.ConnectionString;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.util.SecretUtils;

public class Main {

  private static final String CONSUMER_GROUP_ID = "akto.threat_detection";
  // Separate group so guardrail-forwarder lag is measured, scaled and rebalanced
  // independently of the traffic detector's.
  private static final String GUARDRAIL_CONSUMER_GROUP_ID = "akto.guardrails_threat_client";
  private static final List<String> KAFKA_NUMERIC_METRICS = Arrays.asList(
      "records-lag-max", "records-consumed-rate", "fetch-latency-avg", "bytes-consumed-rate");
  private static final LoggerMaker logger = new LoggerMaker(Main.class, LogDb.THREAT_DETECTION);
  private static boolean aggregationRulesEnabled = System.getenv().getOrDefault("AGGREGATION_RULES_ENABLED", "true").equals("true");

  static {
    DataActorFactory.setModuleType("THREAT_DETECTION");
  }

  private static final DataActor dataActor = DataActorFactory.fetchInstance();

  public static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);


  public static void main(String[] args) throws Exception {

    // Guardrail-forwarder mode drains the malicious-event buffer written by
    // guardrails-service and forwards it to the threat backend. It detects
    // nothing, so it deliberately skips the whole detector boot sequence:
    // no Mongo, no Redis, no Postgres, no Hyperscan, no ConfigPoller.
    //
    // It also skips validateAndInitializeDeployment() on purpose. In hybrid
    // deployments that blocks forever when cyborg is unreachable
    // (fetchOrganization returns null on any error, then sleeps and retries),
    // which would mean a cyborg outage stops the buffer from draining - the
    // exact failure this buffer exists to survive. Do not "restore" it here.
    if (isGuardrailForwarderMode()) {
      runGuardrailForwarder();
      return;
    }

    boolean isHybridDeployment = RuntimeMode.isHybridDeployment();
    validateAndInitializeDeployment(isHybridDeployment);

    RedisClient localRedis = null;

    logger.warnAndAddToDb("aggregation rules enabled " + aggregationRulesEnabled);
    ModuleInfoWorker.init(ModuleInfo.ModuleType.THREAT_DETECTION, dataActor);

    // Eagerly initialize Hyperscan so it's ready if Stigg flag switches to hyperscan mode at runtime
    try {
      HyperscanThreatMatcher matcher = HyperscanThreatMatcher.getInstance();
      boolean hsReady = matcher.initializeFromClasspath("threat-patterns-example.txt");
      if (hsReady) {
        logger.infoAndAddToDb("Hyperscan initialized eagerly with " + matcher.getPatternCount() + " patterns");
      } else {
        logger.warnAndAddToDb("Hyperscan initialization failed - hyperscan mode will be unavailable");
      }
    } catch (Exception e) {
      logger.warnAndAddToDb("Hyperscan initialization error (non-fatal): " + e.getMessage());
    }

    // Start PatternUpdateService for periodic pattern updates from public URL
    try {
      String patternFileUrl = "https://threatstorageacc.blob.core.windows.net/threat-pattern-config/threat-patterns.txt";
      String localPatternFile = System.getenv().getOrDefault("LOCAL_PATTERN_FILE", "threat-patterns-example.txt");

      PatternUpdateService patternUpdateService = new PatternUpdateService(
          localPatternFile,
          patternFileUrl
      );
      patternUpdateService.startPeriodicUpdates();
      logger.infoAndAddToDb("PatternUpdateService started - will check for pattern updates every 15 minutes from: " + patternFileUrl);
    } catch (Exception e) {
      logger.warnAndAddToDb("PatternUpdateService initialization error (non-fatal): " + e.getMessage());
    }

    int accountId = ClientActor.getAccountId();
    Context.accountId.set(accountId);
    String instanceId = ModuleInfoWorker.getModuleName(ModuleInfo.ModuleType.THREAT_DETECTION); 
    AllMetrics.instance.init(LogDb.THREAT_DETECTION, false, dataActor, accountId, instanceId, ModuleInfo.ModuleType.THREAT_DETECTION.name());

    if (aggregationRulesEnabled) {
        localRedis = createLocalRedisClient();
        if (localRedis != null) {
            triggerApiInfoRelayCron(localRedis);
        }
    }

    KafkaConfig trafficKafka = createKafkaConfig("AKTO_TRAFFIC_KAFKA_BOOTSTRAP_SERVER", 500, 100, 100 * 1024 * 1024);
    KafkaConfig internalKafka = createKafkaConfig("AKTO_INTERNAL_KAFKA_BOOTSTRAP_SERVER", 100, 100);

    startModuleConfigPoller(internalKafka.getBootstrapServers());

    initCustomDataTypeScheduler();

    CmsCounterLayer.initialize(localRedis);

    DistributionCalculator distributionCalculator = localRedis != null
        ? new DistributionCalculator(localRedis)
        : null;
    DistributionDataForwardLayer distributionDataForwardLayer = localRedis != null
        ? new DistributionDataForwardLayer(localRedis)
        : null;

    boolean apiDistributionEnabled = Utils.apiDistributionEnabled(localRedis != null, System.getenv().getOrDefault("API_DISTRIBUTION_ENABLED", "true").equals("true"));

    triggerDistributionDataForwardCron(apiDistributionEnabled, distributionDataForwardLayer);

    KafkaProtoProducer internalKafkaProducer =
        new KafkaProtoProducer(internalKafka);

    // Start threat stream consumers (background threads)
    if (localRedis != null && apiDistributionEnabled && distributionCalculator != null) {
        startDistributionStreamConsumers(localRedis, internalKafkaProducer, instanceId);
    }

    String currentTime = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yy-MM-dd HH:mm:ss"));
    logger.warnAndAddToDb("Initialization finished starting DetectorTask at " + currentTime);
    MaliciousTrafficDetectorTask detectorTask = new MaliciousTrafficDetectorTask(trafficKafka, internalKafka, localRedis, distributionCalculator, apiDistributionEnabled, instanceId);
    scheduleKafkaMetricsPoller(detectorTask);
    detectorTask.run();

    new SendMaliciousEventsToBackend(internalKafka, KafkaTopic.ThreatDetection.ALERTS).run();

  }

  private static boolean isGuardrailForwarderMode() {
    return "true".equalsIgnoreCase(
        System.getenv().getOrDefault("GUARDRAILS_THREAT_CLIENT_ENABLED", "false"));
  }

  private static void runGuardrailForwarder() {
    // Account id comes from the abstractor token in the environment, not from a
    // cyborg call, so this still resolves while cyborg is down.
    Context.accountId.set(ClientActor.getAccountId());

    String bootstrapServerEnvVar =
        System.getenv("GUARDRAILS_THREAT_CLIENT_KAFKA_BROKER_URL") != null
            ? "GUARDRAILS_THREAT_CLIENT_KAFKA_BROKER_URL"
            : "AKTO_INTERNAL_KAFKA_BOOTSTRAP_SERVER";

    String topic =
        System.getenv()
            .getOrDefault(
                "GUARDRAILS_THREAT_CLIENT_KAFKA_TOPIC", KafkaTopic.ThreatDetection.GUARDRAIL_EVENTS);
    String groupId =
        System.getenv()
            .getOrDefault("GUARDRAILS_THREAT_CLIENT_KAFKA_GROUP_ID", GUARDRAIL_CONSUMER_GROUP_ID);
    int batchSize =
        Integer.parseInt(
            System.getenv().getOrDefault("GUARDRAILS_THREAT_CLIENT_BATCH_SIZE", "100"));

    KafkaConfig kafkaConfig = createKafkaConfig(bootstrapServerEnvVar, batchSize, 100, 0, groupId);

    logger.warnAndAddToDb(
        "Starting guardrails threat client. topic=" + topic + " groupId=" + groupId);

    new SendGuardrailEventsToBackend(kafkaConfig, topic).run();
  }

    private static void startModuleConfigPoller(String internalKafkaBootstrapServers) {
      // Start config poller (polls Cyborg for env updates and restarts on changes)
      logger.infoAndAddToDb("Starting ConfigPoller for threat-detection");
      new Thread(() -> {
          try {
              ConfigPoller configPoller = new ConfigPoller(internalKafkaBootstrapServers);
              configPoller.run();
          } catch (Exception e) {
              logger.errorAndAddToDb(e, "Error in ConfigPoller");
          }
      }).start();
      logger.infoAndAddToDb("Started ConfigPoller for threat-detection");
    }

  public static void triggerApiInfoRelayCron(RedisClient localRedis) {
    if (localRedis == null) {
        return;
    }
    ApiCountInfoRelayCron apiCountInfoRelayCron = new ApiCountInfoRelayCron(localRedis);
    try {
        logger.info("Scheduling relayApiCountInfoCron at " + Context.now());
        apiCountInfoRelayCron.relayApiCountInfo();
    } catch (Exception e) {
        logger.errorAndAddToDb(e,"Error scheduling relayApiCountInfoCron : {} ");
    }
  }

  public static void triggerDistributionDataForwardCron(boolean apiDistributionEnabled, DistributionDataForwardLayer distributionDataForwardLayer) {
    if (!apiDistributionEnabled) {
      return;
    }
    try {
        distributionDataForwardLayer.sendLastFiveMinuteDistributionData();
    } catch (Exception e) {
        logger.errorAndAddToDb(e,"Error scheduling relayApiCountInfoCron : {} ");
    }
  }

  public static void startDistributionStreamConsumers(RedisClient redisClient,
      KafkaProtoProducer internalKafkaProducer, String instanceId) {
    java.util.concurrent.ExecutorService streamExecutor = Executors.newFixedThreadPool(1);
    streamExecutor.submit(new DistributionStreamConsumer(
        redisClient, instanceId, internalKafkaProducer));
    logger.infoAndAddToDb("Started threat stream consumer: " + instanceId);
  }

  public static RedisClient createLocalRedisClient() {
    RedisClient redisClient = RedisClient.create(System.getenv("AKTO_THREAT_DETECTION_LOCAL_REDIS_URI"));
    try {
      logger.infoAndAddToDb("Connecting to local redis");
      StatefulRedisConnection<String, String> connection = redisClient.connect();
      connection.sync().set("test", "test");
      connection.sync().get("test");
      connection.close();
    } catch (Exception e) {
      logger.errorAndAddToDb("Error connecting to local redis: " + e.getMessage());
      return null;
    }
    logger.infoAndAddToDb("Connected to local redis");
    return redisClient;
  }

  public static void initCustomDataTypeScheduler() {
    Account account = dataActor.fetchActiveAccount();
    scheduler.scheduleAtFixedRate(new Runnable() {
      public void run() {
        List<CustomDataType> customDataTypes = dataActor.fetchCustomDataTypes();
        logger.info("customData type " + customDataTypes.size());
        List<AktoDataType> aktoDataTypes = dataActor.fetchAktoDataTypes();
        SingleTypeInfo.fetchCustomDataTypes(account.getId(), customDataTypes, aktoDataTypes);

      }
    }, 0, 5, TimeUnit.MINUTES);
  }

  private static KafkaConfig createKafkaConfig(String bootstrapServerEnvVar, int maxPollRecords, int pollDurationMilli) {
    return createKafkaConfig(bootstrapServerEnvVar, maxPollRecords, pollDurationMilli, 0);
  }

  private static KafkaConfig createKafkaConfig(String bootstrapServerEnvVar, int maxPollRecords, int pollDurationMilli, int fetchMaxBytes) {
    return createKafkaConfig(bootstrapServerEnvVar, maxPollRecords, pollDurationMilli, fetchMaxBytes, CONSUMER_GROUP_ID);
  }

  private static KafkaConfig createKafkaConfig(String bootstrapServerEnvVar, int maxPollRecords, int pollDurationMilli, int fetchMaxBytes, String groupId) {
    return KafkaConfig.newBuilder()
        .setGroupId(groupId)
        .setBootstrapServers(System.getenv(bootstrapServerEnvVar))
        .setConsumerConfig(
            KafkaConsumerConfig.newBuilder()
                .setMaxPollRecords(maxPollRecords)
                .setPollDurationMilli(pollDurationMilli)
                .setFetchMaxBytes(fetchMaxBytes)
                .build())
        .setProducerConfig(
            KafkaProducerConfig.newBuilder().setBatchSize(16384).setLingerMs(100).build())
        .setKeySerializer(Serializer.STRING)
        .setValueSerializer(Serializer.BYTE_ARRAY)
        .build();
  }

  private static void scheduleKafkaMetricsPoller(MaliciousTrafficDetectorTask detectorTask) {
    scheduler.scheduleAtFixedRate(() -> {
      try {
        Consumer<String, byte[]> consumer = detectorTask.getKafkaConsumer();
        if (consumer == null) return;

        for (Map.Entry<MetricName, ? extends Metric> entry : consumer.metrics().entrySet()) {
          MetricName key = entry.getKey();
          Metric value = entry.getValue();

          if (key.tags().containsKey("partition") || key.tags().containsKey("topic")) {
            continue;
          }

          if (!KAFKA_NUMERIC_METRICS.contains(key.name())) {
            continue;
          }

          double metricValue = Double.isNaN((double) value.metricValue()) ? 0d : (double) value.metricValue();

          if (key.name().equals("records-lag-max")) {
            AllMetrics.instance.setKafkaRecordsLagMax((float) metricValue);
          } else if (key.name().equals("records-consumed-rate")) {
            AllMetrics.instance.setKafkaRecordsConsumedRate((float) metricValue);
          } else if (key.name().equals("fetch-latency-avg")) {
            AllMetrics.instance.setKafkaFetchAvgLatency((float) metricValue);
          } else if (key.name().equals("bytes-consumed-rate")) {
            AllMetrics.instance.setKafkaBytesConsumedRate((float) metricValue);
          }
        }
      } catch (Exception e) {
        logger.errorAndAddToDb("Failed to collect Kafka consumer metrics: " + e.getMessage());
      }
    }, 0, 1, TimeUnit.MINUTES);
  }

  private static void validateAndInitializeDeployment(boolean isHybridDeployment) throws Exception {
    if (isHybridDeployment) {
      waitForThreatDetectionFeatureAccess();
    } else {
      DaoInit.init(new ConnectionString(SecretUtils.readSecret("AKTO_MONGO_CONN")));
    }
  }

  private static void waitForThreatDetectionFeatureAccess() throws Exception {
    while (true) {
      int accountId = ClientActor.getAccountId();
      Context.accountId.set(accountId);

      Organization organization = dataActor.fetchOrganization(accountId);
      if (organization == null) {
        logger.errorAndAddToDb("Organization not found for account id: " + accountId);
        Thread.sleep(30000);
        continue;
      }

      HashMap<String, FeatureAccess> featureWiseAllowed = organization.getFeatureWiseAllowed();
      if (featureWiseAllowed == null || featureWiseAllowed.isEmpty()) {
        // case for on-prem customers without internet access
        break;
      }

      FeatureAccess allowed = featureWiseAllowed.getOrDefault("THREAT_DETECTION", FeatureAccess.noAccess);
      if (allowed.getIsGranted()) {
        break;
      }

      Thread.sleep(30000);
    }
  }

}