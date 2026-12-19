package com.akto.listener;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.servlet.ServletContextListener;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.akto.DaoInit;
import com.akto.dao.AccountsDao;
import com.akto.dao.BrowserExtensionConfigCommonDao;
import com.akto.dao.DashboardLogsDao;
import com.akto.dao.GuardrailTranslationDao;
import com.akto.dao.SkillValidationCacheDao;
import com.akto.dao.TestingRunWebhookDao;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.data_actor.DbLayer;
import com.akto.log.LoggerMaker;
import com.akto.logpipeline.LogPipeline;
import com.akto.logpipeline.LogPipelineConfig;
import com.akto.logpipeline.LogPipelineConsumerMain;
import com.akto.merging.Cron;
import com.akto.metrics.AllMetrics;
import com.akto.metrics.CyborgMetricsConfig;
import com.akto.util.AccountTask;
import com.akto.util.filter.DictionaryFilter;
import com.akto.utils.KafkaUtils;
import com.akto.utils.EndpointRemoteCommandCleanupCron;
import com.akto.utils.SkillWatchCron;
import com.akto.utils.TagMismatchCron;
import com.akto.utils.TokenBlocklistCron;
import com.mongodb.WriteConcern;
import com.mongodb.ConnectionString;
import io.micrometer.core.instrument.binder.mongodb.MongoMetricsConnectionPoolListener;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;


public class InitializerListener implements ServletContextListener {
    
    public static boolean connectedToMongo = false;
    private final ScheduledExecutorService executorService = Executors.newSingleThreadScheduledExecutor();
    private static final Logger logger = LoggerFactory.getLogger(InitializerListener.class);


    @Override
    public void contextInitialized(javax.servlet.ServletContextEvent sce) {
        if (LogPipelineConfig.CONSUMER_MODE) {
            startLogConsumerMode();
            return;
        }

        DictionaryFilter.readDictionaryBinary();

        if (LogPipeline.isEnabled()) {
            // log pipeline on (LOG_KAFKA_BROKER_URL set): metrics_data goes via Kafka -> logs DB for every account.
            // A thread with no account cannot be routed and is stored as before.
            DbLayer.metricsStoreOverride = m -> {
                if (LogPipeline.isEnabledForCurrentAccount()) {
                    LogPipeline.publishMetricsData(Context.accountId.get(), m);
                } else {
                    DbLayer.storeMetricsDataDirect(m);
                }
            };
            // cyborg's own logs (logs_cyborg) follow the same route
            DbLayer.cyborgLogOverride = log -> {
                if (LogPipeline.isEnabledForCurrentAccount()) {
                    LogPipeline.publishLog(LogPipeline.CYBORG_LOG, Context.accountId.get(), log, false);
                } else {
                    DbLayer.insertCyborgLogDirect(log);
                }
            };
            // and so do LogDb.DASHBOARD rows written by cyborg code (logs_dashboard)
            LoggerMaker.dashboardLogOverride = log -> {
                if (LogPipeline.isEnabledForCurrentAccount()) {
                    LogPipeline.publishLog(LogPipeline.DASHBOARD_LOG, Context.accountId.get(), log, false);
                } else {
                    DashboardLogsDao.instance.insertOne(log, WriteConcern.W1);
                }
            };
        }

        String mongoURI = System.getenv("AKTO_MONGO_CONN");
        String triggerMergingCron = System.getenv("TRIGGER_MERGING_CRON");

        executorService.schedule(new Runnable() {
            public void run() {
                boolean calledOnce = false;
                do {
                    try {
                        if (!calledOnce) {
                            // Attach Micrometer Mongo connection-pool metrics ONLY when the metrics
                            // feature is enabled — a deployment that doesn't want metrics gets a plain
                            // Mongo client with no extra listeners. Listener implements the Mongo driver
                            // interface, so libs/dao stays metrics-agnostic.
                            // NOTE: the command listener is intentionally NOT attached — Micrometer
                            // 1.17's MongoMetricsCommandListener calls CommandEvent.getDatabaseName(),
                            // which this project's older Mongo driver lacks (NoSuchMethodError).
                            if (CyborgMetricsConfig.isEnabled()) {
                                DaoInit.init(new ConnectionString(mongoURI),
                                        null,
                                        Collections.singletonList(
                                                new MongoMetricsConnectionPoolListener(InfraMetricsListener.registry)));
                            } else {
                                DaoInit.init(new ConnectionString(mongoURI));
                            }
                            TestingRunWebhookDao.instance.createIndicesIfAbsent();
                            ModuleInfoDao.instance.createIndicesIfAbsent();
                            BrowserExtensionConfigCommonDao.instance.createIndicesIfAbsent();
                            SkillValidationCacheDao.instance.createIndicesIfAbsent();
                            try {
                                AccountTask.instance.executeTask(
                                        account -> GuardrailTranslationDao.instance.createIndicesIfAbsent(),
                                        "guardrailTranslationIndexes");
                            } finally {
                                Context.accountId.remove();
                            }
                            calledOnce = true;
                        }
                        checkMongoConnection();

                        if (triggerMergingCron != null && triggerMergingCron.equalsIgnoreCase("false")) {
                            logger.info("skipping triggering merging cron");
                        } else {
                            Cron cron = new Cron();
                            logger.info("triggering merging cron for db abstractor " + Context.now());
                            cron.cron(true);
                            TagMismatchCron tagsMismatchCron = new TagMismatchCron();
                            logger.info("triggering tags mismatch cron for db abstractor " + Context.now());
                            tagsMismatchCron.runCron();
                            TokenBlocklistCron tokenBlocklistCron = new TokenBlocklistCron();
                            logger.info("triggering token blocklist cron for db abstractor " + Context.now());
                            tokenBlocklistCron.runCron();
                            EndpointRemoteCommandCleanupCron endpointRemoteCommandCleanupCron = new EndpointRemoteCommandCleanupCron();
                            logger.info("triggering endpoint remote command cleanup cron for db abstractor " + Context.now());
                            endpointRemoteCommandCleanupCron.runCron();
                        }
                        // Disabled for now — uncomment to re-enable. Deliberately outside the
                        // TRIGGER_MERGING_CRON gate above (must run regardless of that flag's
                        // value on this instance) when it IS enabled.
                        // SkillWatchCron skillWatchCron = new SkillWatchCron();
                        // logger.info("triggering skill watch cron for db abstractor " + Context.now());
                        // skillWatchCron.runCron();
                        AllMetrics.instance.ingestTcMetrics();
                    } catch (Exception e) {
                        logger.error("error running initializer method for db abstractor", e);
                    } finally {
                        try {
                            Thread.sleep(1000);
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    }
                } while (!connectedToMongo);
            }
        }, 0, TimeUnit.SECONDS);

        KafkaUtils kafkaUtils = new KafkaUtils();
        logger.info("trying to init kafka consumer and producer");
        if (kafkaUtils.isWriteEnabled()) {
            logger.info("init kafka producer");
            kafkaUtils.initKafkaProducer();
        }

        if (kafkaUtils.isReadEnabled()) {
            logger.info("init kafka consumer");
            // Run the (blocking) poll loop on its own thread so contextInitialized can return and
            // Jetty finishes starting (serving /metrics, health, /api, etc.) while the consumer
            // polls in the background. Same pattern startFastDiscoveryConsumer() already uses.
            // initKafkaConsumer() keeps its own shutdown hook (consumer.wakeup() + join) for a
            // graceful stop, and calls System.exit() on a fatal Exception.
            Thread mainConsumerThread = new Thread(kafkaUtils::initKafkaConsumer, "kafka-main-consumer");
            mainConsumerThread.setDaemon(false);
            // A fatal Error that escapes the loop must not leave a silently-dead consumer inside a
            // live JVM — take the process down so the container restarts (restart: always).
            mainConsumerThread.setUncaughtExceptionHandler((t, e) -> {
                logger.error("fatal error in {}, exiting JVM for restart", t.getName(), e);
                System.exit(1);
            });
            mainConsumerThread.start();
        }

        // Start fast-discovery consumer in background thread (if enabled)
        if (kafkaUtils.isFastDiscoveryEnabled()) {
            logger.info("Starting fast-discovery consumer in background thread");
            kafkaUtils.startFastDiscoveryConsumer();
        }
    }

    /**
     * LOG_CONSUMER_MODE=true: this instance only moves logs/metrics from Kafka into the logs Mongo
     * (AKTO_MONGO_CONN must point at the logs DB). Nothing else in contextInitialized runs. If the consumer
     * cannot start, or its workers stop, the JVM exits so the container restarts instead of serving a
     * healthy-looking web app that consumes nothing.
     */
    private static void startLogConsumerMode() {
        logger.info("LOG_CONSUMER_MODE=true: running as log pipeline consumer only (no crons, no other kafka consumers)");
        // workers stop on a normal JVM shutdown too: that must not be treated as a failure
        final AtomicBoolean shuttingDown = new AtomicBoolean(false);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> shuttingDown.set(true)));
        Thread starter = new Thread(() -> {
            List<Thread> workers;
            try {
                workers = LogPipelineConsumerMain.start();
            } catch (Throwable t) {
                logger.error("log consumer failed to start, exiting JVM for restart", t);
                System.exit(1);
                return;
            }
            for (Thread w : workers) {
                try {
                    w.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (!shuttingDown.get()) {
                logger.error("all log consumer workers stopped, exiting JVM for restart");
                System.exit(1);
            }
        }, "log-consumer-supervisor");
        starter.setDaemon(true);
        starter.start();
    }

    private static void checkMongoConnection() throws Exception {
        // ping (privilege-free) instead of getStats/serverStatus, which DocumentDB rejects
        // with "Authorization failure" for non-admin users. Works on MongoDB and DocumentDB.
        AccountsDao.instance.pingDb();
        connectedToMongo = true;
    }

    @Override
    public void contextDestroyed(javax.servlet.ServletContextEvent sce) {
        // override
    }

}
