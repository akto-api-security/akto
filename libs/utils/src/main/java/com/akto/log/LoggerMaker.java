package com.akto.log;

import com.akto.RuntimeMode;
import com.akto.dao.*;
import com.akto.dao.context.Context;
import com.akto.data_actor.DataActor;
import com.akto.data_actor.DataActorFactory;
import com.akto.dto.AccountSettings;
import com.akto.dto.Config;
import com.akto.dto.Log;
import com.akto.util.Constants;
import com.mongodb.BasicDBList;
import com.mongodb.BasicDBObject;
import com.mongodb.WriteConcern;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.bson.conversions.Bson;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.slack.api.Slack;

public class LoggerMaker  {

    public static final int LOG_SAVE_INTERVAL = 60*60; // 1 hour

    public final Logger logger;
    private final Class<?> aClass;

    private static String slackWebhookUrl;
    private static String slackCyborgWebhookUrl;

    public static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
    private static final ExecutorService service = Executors.newFixedThreadPool(1);
    private static final DataActor dataActor = DataActorFactory.fetchInstance();

    protected static final Logger internalLogger = LoggerFactory.getLogger(LoggerMaker.class);

    static {
        scheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                try {

                    if(RuntimeMode.isHybridDeployment()){
                        return;
                    }

                    Config config = ConfigsDao.instance.findOne("_id", Config.SlackAlertConfig.CONFIG_ID);
                    if (config == null) {
                        return;
                    }

                    Config.SlackAlertConfig slackAlertConfig = (Config.SlackAlertConfig) config;
                    slackWebhookUrl = slackAlertConfig.getSlackWebhookUrl();
                } catch (Exception e) {
                    internalLogger.error("error in getting slack config: " + e.toString());
                }
            }
        }, 0, 1, TimeUnit.MINUTES);

        scheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                try {
                    if (slackCyborgWebhookUrl != null) {
                        return;
                    }
                    Config config = ConfigsDao.instance.findOne(Constants.ID, Config.SlackAlertCyborgConfig.CONFIG_ID);
                    if (config != null) {
                        Config.SlackAlertCyborgConfig slackCyborgWebhook = (Config.SlackAlertCyborgConfig) config;
                        if (slackCyborgWebhook != null && slackCyborgWebhook.getSlackWebhookUrl() != null
                                && !slackCyborgWebhook.getSlackWebhookUrl().isEmpty()) {
                            slackCyborgWebhookUrl = slackCyborgWebhook.getSlackWebhookUrl();
                            internalLogger.info("found slack cyborg config");
                        }
                    }
                } catch (Exception e) {
                    internalLogger.error("error in getting slack cyborg config: " + e.toString());
                }
            }
        }, 2, 15, TimeUnit.MINUTES);
    }

    private static int logCount = 0;
    private static int logCountResetTimestamp = Context.now();
    private static final int oneMinute = 60; 

    private LogDb db;

    /**
     * Set by cyborg at startup when the log pipeline is enabled: sends LogDb.DASHBOARD rows to the logs Mongo
     * (via Kafka). Null (the default) = legacy behaviour: write logs_dashboard in this process's own Mongo.
     */
    public static volatile java.util.function.Consumer<Log> dashboardLogOverride = null;

    public enum LogDb {
        TESTING,RUNTIME,DASHBOARD,BILLING, ANALYSER, DB_ABS, THREAT_DETECTION, DATA_INGESTION, CYBORG, PUPPETEER, AGENTIC_TESTING, GUARDRAILS_SERVICE
    }

    private static AccountSettings accountSettings = null;

    private static final ScheduledExecutorService scheduler2 = Executors.newScheduledThreadPool(1);

    static {
        scheduler2.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                String cliTestIds = System.getenv("TEST_IDS");
                if(cliTestIds==null && Context.accountId.get() == 1_000_000){
                    updateAccountSettings();
                }
            }
        }, 0, 2, TimeUnit.MINUTES);
    }


    private static void updateAccountSettings() {
        try {
            internalLogger.info("Running updateAccountSettings....................................");
            Context.accountId.set(1_000_000);
            accountSettings = dataActor.fetchAccountSettingsForAccount(1_000_000);
        } catch (Exception e) {
            e.printStackTrace();
        }

    }


    @Deprecated
    public LoggerMaker(Class<?> c) {
        aClass = c;
        logger = LoggerFactory.getLogger(c);
    }

    public LoggerMaker(Class<?> c, LogDb db) {
        aClass = c;
        logger = LoggerFactory.getLogger(c);
        this.db = db;
    }

    public static void sendToSlack(String slackWebhookUrl, String message){
        if (slackWebhookUrl != null) {
            try {
                Slack slack = Slack.getInstance();
                BasicDBList sectionsList = new BasicDBList();
                BasicDBObject textObj = new BasicDBObject("type", "mrkdwn").append("text", message + "\n");
                BasicDBObject section = new BasicDBObject("type", "section").append("text", textObj);
                sectionsList.add(section);
                BasicDBObject ret = new BasicDBObject("blocks", sectionsList);
                slack.send(slackWebhookUrl, ret.toJson());

            } catch (Exception e) {
                internalLogger.error("Can't send to Slack: " + e.getMessage(), e);
            }
        }
    }

    protected static void sendToSlack(String err) {
        sendToSlack(slackWebhookUrl, err);
    }

    protected static void sendToCyborgSlack(String err){
        sendToSlack(slackCyborgWebhookUrl, err);
    }

    public void sendCyborgSlackAsync(String message) {
        service.submit(() -> {
            try {
                sendToCyborgSlack(message);
            } catch (Exception e){
                internalLogger.error("Error in sending cyborg logs to Slack: " + e.getMessage());
            }
        });
    }

    private String formatWithAccountId(String msg) {
        Integer accountId = Context.accountId.get();
        if (accountId != null) {
            return "accountId: " + accountId + " " + msg;
        }
        return msg;
    }

    public void debug(String msg, Object... vars){
        String formattedMsg = formatWithAccountId(msg);
        logger.debug(formattedMsg, vars);
    }

    public void info(String msg, Object... vars){
        String formattedMsg = formatWithAccountId(msg);
        logger.info(formattedMsg, vars);
    }

    public void warn(String msg, Object... vars){
        String formattedMsg = formatWithAccountId(msg);
        logger.warn(formattedMsg, vars);
    }

    protected String basicError(String err, LogDb db) {
        String formattedErr = formatWithAccountId(err);
        logger.error(formattedErr);
        try{
            insert(formattedErr, "error", db);
        } catch (Exception e){

        }
        return formattedErr;
    }

    public void errorAndAddToDb(String err, LogDb db) {
        try {
            String finalError = basicError(err, db);

            if (db.equals(LogDb.BILLING) || db.equals(LogDb.DASHBOARD)) {
                sendToSlack(finalError);
            } else if(LogDb.DB_ABS.equals(db)){
                sendCyborgSlackAsync(finalError);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void errorAndAddToDb(Exception e, String err) {
        errorAndAddToDb(e, err, this.db);
    }

    public void debugInfoAddToDb(String info) {
        debugInfoAddToDb(info, this.db);
    }

    public void debugInfoAddToDb(String info, LogDb db) {
        if (accountSettings == null || !accountSettings.isEnableDebugLogs()) return;
        infoAndAddToDb(info, db);
    }

    public void warnAndAddToDb(String info, LogDb db) {
        String accountId = Context.accountId.get() != null ? Context.accountId.get().toString() : "NA";
        String infoMessage = "acc: " + accountId + ", " + info;
        logger.info(infoMessage);
        try{
            insert(infoMessage, "warn",db);
        } catch (Exception e){
        }
    }

    public void warnAndAddToDb(String info) {
        warnAndAddToDb(info, this.db);
    }

    public void errorAndAddToDb(Exception e, String err, LogDb db) {
        try {
            if (e != null && e.getStackTrace() != null && e.getStackTrace().length > 0) {
                StackTraceElement stackTraceElement = e.getStackTrace()[0];
                err = String.format("Err msg: %s\nClass: %s\nFile: %s\nLine: %d", err, stackTraceElement.getClassName(), stackTraceElement.getFileName(), stackTraceElement.getLineNumber());
            } else {
                err = String.format("Err msg: %s\nStackTrace not available", err);
                if (e != null) {
                    e.printStackTrace();
                }
            }
            errorAndAddToDb(err, db);
        } catch (Exception e1) {
            e1.printStackTrace();
        }
    }

    public void infoAndAddToDb(String info, LogDb db) {
        String infoMessage = formatWithAccountId(info);
        logger.info(infoMessage);
        try{
            insert(infoMessage, "info",db);
        } catch (Exception e){

        }
    }

    public void errorAndAddToDb(String err) {
        errorAndAddToDb(err, this.db);
    }

    public void infoAndAddToDb(String info) {
        infoAndAddToDb(info, this.db);
    }

    private Boolean checkUpdate(){
        if(logCount>=1000){
            if((logCountResetTimestamp + oneMinute) >= Context.now()){
                return false;
            } else {
                logCount = 0;
                logCountResetTimestamp = Context.now();
            }
        }
        return true;
    }
    
    /**
     * Stamps the current thread's activity context onto the log only when both the type and a
     * non-empty id are present. Leaves the fields unset otherwise so null is never persisted/printed.
     */
    private static void applyActivityContext(Log log) {
        Log.ActivityType type = Context.activityType.get();
        String id = Context.activityId.get();
        if (type != null && id != null && !id.isEmpty()) {
            log.setActivityId(id);
            log.setActivityType(type);
        }
    }

    private void insert(String info, String key, LogDb db) {
        String text = aClass + " : " + info;
        Log log = new Log(text, key, Context.now());
        applyActivityContext(log);

        if(checkUpdate() && db!=null){
            switch(db){
                case TESTING:
                    dataActor.insertTestingLog(log);
                    break;
                case RUNTIME: 
                    dataActor.insertRuntimeLog(log);
                    break;
                case DASHBOARD: 
                    java.util.function.Consumer<Log> dashboardOverride = dashboardLogOverride;
                    if (dashboardOverride != null) {
                        dashboardOverride.accept(log);
                    } else {
                        DashboardLogsDao.instance.insertOne(log, WriteConcern.W1);
                    }
                    break;
                case DATA_INGESTION:
                    dataActor.insertDataIngestionLog(log);
                    break;
                case ANALYSER:
                    dataActor.insertAnalyserLog(log);
                    break;
                case BILLING:
                    BillingLogsDao.instance.insertOne(log, WriteConcern.W1);
                    break;
                // Add db for db-abs
                case THREAT_DETECTION:
                    dataActor.insertProtectionLog(log);
                    break;
                case CYBORG:
                    dataActor.insertCyborgLog(log);
                    break;
                case AGENTIC_TESTING:
                    dataActor.insertAgenticTestingLog(log);
                    break;
                case GUARDRAILS_SERVICE:
                    dataActor.insertGuardrailsServiceLog(log);
                    break;
                default:
                    break;
            }
            logCount++;
        }
    }

    public List<Log> fetchLogRecords(int logFetchStartTime, int logFetchEndTime, LogDb db) {

        List<Log> logs = new ArrayList<>();

        if( logFetchStartTime > logFetchEndTime){
            return logs;
        }
        
        Bson filters = Filters.and(
            Filters.gte(Log.TIMESTAMP, logFetchStartTime),
            Filters.lt(Log.TIMESTAMP, logFetchEndTime)
        );
        switch(db){
            case TESTING: 
                logs = LogsDao.instance.findAll(filters, Projections.include("log", Log.TIMESTAMP));
                break;
            case RUNTIME: 
                logs = RuntimeLogsDao.instance.findAll(filters, Projections.include("log", Log.TIMESTAMP));
                break;
            case DASHBOARD: 
                logs = DashboardLogsDao.instance.findAll(filters, Projections.include("log", Log.TIMESTAMP));
                break;
            case DATA_INGESTION:
                logs = DataIngestionLogsDao.instance.findAll(filters, Projections.include("log", Log.TIMESTAMP));
                break;
            case ANALYSER:
                logs = AnalyserLogsDao.instance.findAll(filters, Projections.include("log", Log.TIMESTAMP));
                break;
            case BILLING:
                logs = BillingLogsDao.instance.findAll(filters, Projections.include("log", Log.TIMESTAMP));
                break;
            default:
                break;
        }
        return logs;
    }

    public void error(String message, Object... vars) {
        String formattedMsg = formatWithAccountId(message);
        logger.error(formattedMsg, vars);
    }
}
