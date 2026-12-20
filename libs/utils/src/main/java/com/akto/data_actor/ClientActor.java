package com.akto.data_actor;

import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.akto.DaoInit;
import com.akto.dao.context.Context;
import com.akto.dto.*;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.akto.dto.billing.Organization;
import com.akto.dto.notifications.CustomWebhook;
import com.akto.dto.billing.Tokens;
import com.akto.dto.bulk_updates.BulkUpdates;
import com.akto.dto.data_types.*;
import com.akto.dto.data_types.Conditions.Operator;
import com.akto.dto.dependency_flow.Node;
import com.akto.dto.filter.MergedUrls;
import com.akto.dto.jobs.*;
import com.akto.dto.metrics.MetricData;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.notifications.SlackWebhook;
import com.akto.dto.runtime_filters.FieldExistsFilter;
import com.akto.dto.runtime_filters.ResponseCodeRuntimeFilter;
import com.akto.dto.runtime_filters.RuntimeFilter;
import com.akto.dto.settings.DataControlSettings;
import com.akto.dto.test_editor.TestingRunPlayground;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.test_run_findings.TestingIssuesId;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.testing.*;
import com.akto.dto.testing.config.TestScript;
import com.akto.dto.testing.sources.TestSourceConfig;
import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.traffic.SampleData;
import com.akto.dto.traffic.SensitiveDataCount;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.dto.type.URLMethods;
import com.akto.dto.usage.MetricTypes;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.testing.ApiExecutor;
import com.akto.util.Constants;
import com.akto.util.JSONUtils;
import com.akto.util.SecretUtils;
import com.auth0.jwt.JWT;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.akto.dto.claude_identity.ClaudeDesktopInfo;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.mongodb.BasicDBList;
import com.mongodb.BasicDBObject;

import org.bson.BsonReader;
import org.bson.Document;
import org.bson.codecs.Codec;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.configuration.CodecRegistry;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;
import org.json.JSONObject;

public class ClientActor extends DataActor {

    private static final int batchWriteLimit = 8;
    private static final LoggerMaker loggerMaker = new LoggerMaker(ClientActor.class);
    private static final String url = buildDbAbstractorUrl();
    private static final int maxConcurrentBatchWrites = 150;
    private static final Gson gson = new Gson();
    private static final CodecRegistry codecRegistry = DaoInit.createCodecRegistry();
    public static final String CYBORG_URL = "https://cyborg.akto.io";
    public static final String ULTRON_URL = "https://ultron.akto.io";
    private static final String PARAM_TEST_SCRIPT_TYPE = "testScriptType";
    private static final String PARAM_TEST_SCRIPT_ID = "testScriptId";
    private static ExecutorService threadPool = Executors.newFixedThreadPool(maxConcurrentBatchWrites);
    private static ExecutorService sequenceThreadPool = Executors.newFixedThreadPool(maxConcurrentBatchWrites);
        
    /**
     * Dedicated thread pool for agent traffic log HTTP writes.
     * Separate from general threadPool to isolate agent log writes from other operations.
     * Low volume (5 threads sufficient), follows same pattern as threadPool.
     */
    private static final int maxAgentTrafficLogWrites = 5;
    private static ExecutorService agentTrafficLogThreadPool = Executors.newFixedThreadPool(maxAgentTrafficLogWrites);

    private static final int AGENT_QUERY_BATCH_SIZE = 100;
    private static final List<AgentQueryRecord> agentQueryRecordBuffer = new ArrayList<>();
    private static final ScheduledExecutorService agentQueryFlushScheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "agent-query-flush");
                t.setDaemon(true);
                return t;
            });

    static {
        agentQueryFlushScheduler.scheduleAtFixedRate(
                ClientActor::flushAgentQueryRecords, 5, 5, TimeUnit.SECONDS);
    }

    private static AccountSettings accSettings;

    ObjectMapper objectMapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).configure(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE, false).configure(DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES, false);

    public static String buildDbAbstractorUrl() {
        String dbAbsHost = ULTRON_URL;
        String dbAbsHostFromEnv = System.getenv("DATABASE_ABSTRACTOR_SERVICE_URL");
        boolean isHighTrafficAccount = checkAccountHighTraffic();
        String overrideDbAbsHost = System.getenv("OVERRIDE_DATABASE_ABSTRACTOR_SERVICE_URL");
        boolean useOverrideDbAbsHost = overrideDbAbsHost != null && !overrideDbAbsHost.isEmpty() && overrideDbAbsHost.equalsIgnoreCase("true");
        if (isHighTrafficAccount) {
            dbAbsHost = CYBORG_URL;
        } else if (checkAccount() || (useOverrideDbAbsHost && dbAbsHostFromEnv != null
                && !dbAbsHostFromEnv.isEmpty()
                && (CYBORG_URL.equals(dbAbsHostFromEnv) || ULTRON_URL.equals(dbAbsHostFromEnv)))) {
            dbAbsHost = dbAbsHostFromEnv;
        }
        if (dbAbsHost == null || dbAbsHost.isEmpty()) {
            dbAbsHost = ULTRON_URL;
        }
        loggerMaker.warn("dbHost value " + dbAbsHost);
        if (dbAbsHost.endsWith("/")) {
            dbAbsHost = dbAbsHost.substring(0, dbAbsHost.length() - 1);
        }
        return dbAbsHost + "/api";
    }

    public Config.DatadogForwarderConfig fetchDatadogForwarderConfig() {
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchDatadogForwarderConfig", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchDatadogForwarderConfig", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {
                BasicDBObject payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBObject configObj = (BasicDBObject) payloadObj.get("datadogForwarderConfig");
                if (configObj == null) return null;
                return objectMapper.readValue(configObj.toJson(), Config.DatadogForwarderConfig.class);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error parsing fetchDatadogForwarderConfig response: " + e, LoggerMaker.LogDb.RUNTIME);
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchDatadogForwarderConfig: " + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public AccountSettings fetchAccountSettings() {
        AccountSettings acc = null;
        for (int i=0; i < 5; i++) {
            acc = fetchAccountSettingsRetry();
            if (acc != null) {
                break;
            }
        }
        if (acc == null) {
            return accSettings;
        } else {
            accSettings = acc;
            return acc;
        }
        
    }

    public AccountSettings fetchAccountSettingsRetry() {
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAccountSettings", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchAccountSettings", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject accountSettingsObj = (BasicDBObject) payloadObj.get("accountSettings");
                accountSettingsObj.put("telemetrySettings", null);
                accountSettingsObj.put("defaultPayloads", null);
                AccountSettings ac = objectMapper.readValue(accountSettingsObj.toJson(), AccountSettings.class);
                accSettings = ac;
                return ac;
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error in fetchAccountSettings" + e, LoggerMaker.LogDb.RUNTIME);
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAccountSettings" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public long fetchEstimatedDocCount() {
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchEstimatedDocCount", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchEstimatedDocCount", LoggerMaker.LogDb.RUNTIME);
                return 0;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                int cnt = Integer.parseInt((String) payloadObj.get("count").toString());
                return Long.valueOf(cnt);
            } catch(Exception e) {
                return 0;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchEstimatedDocCount" + e, LoggerMaker.LogDb.RUNTIME);
            return 0;
        }
    }

    public void updateCidrList(List<String> cidrList) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("cidrList", cidrList);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateCidrList", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateCidrList", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateCidrList" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public void updateApiCollectionNameForVxlan(int vxlanId, String name) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("vxlanId", vxlanId);
        obj.put("name", name);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateApiCollectionNameForVxlan", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateApiCollectionNameForVxlan", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error updating api collection name for vxlan" + e + " vxlanId " + vxlanId
                    + " name" + name, LoggerMaker.LogDb.RUNTIME);
        }
    }

    @Override
    public ModuleInfo updateModuleInfo(ModuleInfo moduleInfo) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("moduleInfo", moduleInfo);

        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateModuleInfoForHeartbeat", "", "POST", gson.toJson(obj), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateModuleInfoForHeartbeat", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject moduleInfoObj = (BasicDBObject) payloadObj.get("moduleInfo");
                ModuleInfo moduleInfoResp = objectMapper.readValue(moduleInfoObj.toJson(), ModuleInfo.class);
                return moduleInfoResp;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error updating heartbeat for :" + moduleInfo.getModuleType().name(), LoggerMaker.LogDb.RUNTIME);
        }
        return null;
    }

    @Override
    public void bulkUpdateModuleInfo(List<ModuleInfo> moduleInfoList) {
        if (moduleInfoList == null || moduleInfoList.isEmpty()) {
            return;
        }

        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("moduleInfoList", moduleInfoList);

        OriginalHttpRequest request = new OriginalHttpRequest(url + "/bulkUpdateModuleInfoForHeartbeat", "", "POST", gson.toJson(obj), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in bulkUpdateModuleInfoForHeartbeat", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error bulk updating heartbeats", LoggerMaker.LogDb.RUNTIME);
        }
    }

    @Override
    public List<ModuleInfo> fetchAndUpdateModuleForReboot(ModuleInfo.ModuleType moduleType, String miniRuntimeName) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("moduleType", moduleType != null ? moduleType.name() : null);
        obj.put("miniRuntimeName", miniRuntimeName);

        String requestPayload = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAndUpdateModuleForReboot", "", "POST", requestPayload, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();

            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchAndUpdateModuleForReboot: " + response.getStatusCode(), LoggerMaker.LogDb.RUNTIME);
                return new ArrayList<>();
            }

            try {
                ModuleInfo[] moduleInfoArray = objectMapper.readValue(responsePayload, ModuleInfo[].class);
                if (moduleInfoArray == null) {
                    return new ArrayList<>();
                }
                return Arrays.asList(moduleInfoArray);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "error parsing module info list from cyborg response", LoggerMaker.LogDb.RUNTIME);
                return new ArrayList<>();
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error fetching and updating module for reboot", LoggerMaker.LogDb.RUNTIME);
        }
        return new ArrayList<>();
    }

    public APIConfig fetchApiConfig(String configName) {
        Map<String, List<String>> headers = buildHeaders();
        String queryParams = "?configName="+configName;
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchApiConfig", queryParams, "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchApiConfig, configName" + configName, LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject apiConfigObj = (BasicDBObject) payloadObj.get("apiConfig");
                return objectMapper.readValue(apiConfigObj.toJson(), APIConfig.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error fetching api config" + e + " configName " + configName,
                    LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }


    public void bulkWrite(List<Object> bulkWrites, String path, String key) {
        ArrayList<BulkUpdates> writes = new ArrayList<>();
        for (int i = 0; i < bulkWrites.size(); i++) {
            writes.add((BulkUpdates) bulkWrites.get(i));
            if (writes.size() % batchWriteLimit == 0) {
                List<BulkUpdates> finalWrites = writes;
                threadPool.submit(
                        () -> writeBatch(finalWrites, path, key)
                );
                writes = new ArrayList<>();
            }
        }
        if (writes.size() > 0) {
            List<BulkUpdates> finalWrites = writes;
            threadPool.submit(
                    () -> writeBatch(finalWrites, path, key)
            );
        }
    }

    public void writeBatch(List<BulkUpdates> writesForSti, String path, String key) {
        BasicDBObject obj = new BasicDBObject();
        obj.put(key, writesForSti);
        Map<String, List<String>> headers = buildHeaders();
        String objString = gson.toJson(obj);

        OriginalHttpRequest request = new OriginalHttpRequest(url + path, "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in writeBatch", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in writeBatch" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public void bulkWriteSingleTypeInfo(List<Object> writesForSti) {
        bulkWrite(writesForSti, "/bulkWriteSti", "writesForSti");
    }

    public void bulkWriteSensitiveParamInfo(List<Object> writesForSensitiveParamInfo) {
        bulkWrite(writesForSensitiveParamInfo, "/bulkWriteSensitiveParamInfo", "writesForSensitiveParamInfo");
    }
    public void bulkWriteSampleData(List<Object> writesForSampleData) {
        bulkWrite(writesForSampleData, "/bulkWriteSampleData", "writesForSampleData");

    }
    public void bulkWriteSensitiveSampleData(List<Object> writesForSensitiveSampleData) {
        bulkWrite(writesForSensitiveSampleData, "/bulkWriteSensitiveSampleData", "writesForSensitiveSampleData");
    }
    public void bulkWriteTrafficInfo(List<Object> writesForTrafficInfo) {
        bulkWrite(writesForTrafficInfo, "/bulkWriteTrafficInfo", "writesForTrafficInfo");
    }
    public void bulkWriteTrafficMetrics(List<Object> writesForTrafficMetrics) {
        bulkWrite(writesForTrafficMetrics, "/bulkWriteTrafficMetrics", "writesForTrafficMetrics");
    }

    public void bulkWriteTestingRunIssues(List<Object> writesForTestingRunIssues) {
        bulkWrite(writesForTestingRunIssues, "/bulkWriteTestingRunIssues", "writesForTestingRunIssues");
    }

    public void bulkWriteOverageInfo(List<Object> writesForOverageInfo) {
        bulkWrite(writesForOverageInfo, "/bulkWriteOverageInfo", "writesForOverageInfo");
    }

    public boolean overageApisExists(int apiCollectionId, String urlType, URLMethods.Method method, String url) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("urlType", urlType);
        obj.put("method", method.name());
        obj.put("url", url);
        OriginalHttpRequest request = new OriginalHttpRequest(ClientActor.url + "/overageApisExists", "", "GET", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in overageApisExists", LoggerMaker.LogDb.RUNTIME);
                return false;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                return payloadObj.getBoolean("exists", false);
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in overageApisExists" + e, LoggerMaker.LogDb.RUNTIME);
                return false;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in overageApisExists" + e, LoggerMaker.LogDb.RUNTIME);
            return false;
        }
    }

    public List<Integer> fetchDeactivatedCollections(){
        List<Integer> ids = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchDeactivatedCollections", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchDeactivatedCollections", LoggerMaker.LogDb.RUNTIME);
                return ids;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("apiCollectionIds");
                for (Object obj: objList) {
                    int obj2 = (Integer) obj;
                    ids.add(obj2);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchDeactivatedCollections" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchDeactivatedCollections" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return ids;
    };

    public void updateUsage(MetricTypes metricType, int deltaUsage){
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("metricType", metricType.name());
        obj.put("deltaUsage", deltaUsage);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateUsage", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in updateUsage", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateUsage " + e, LoggerMaker.LogDb.RUNTIME);
        }
        return;
    };

    @Override
    public void ingestMetricData(List<MetricData> metricData){
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("metricData", metricData);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/ingestMetricsData", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in updateUsage", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in ingestMetricData " + e, LoggerMaker.LogDb.RUNTIME);
        }
        return;
    };

    public TestSourceConfig findTestSourceConfig(String subType) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("subType", subType);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findTestSourceConfig", "", "GET", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findTestSourceConfig", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject testSourceConfigObj = (BasicDBObject) payloadObj.get("testSourceConfig");
                return objectMapper.readValue(testSourceConfigObj.toJson(), TestSourceConfig.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in findTestSourceConfig" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<SingleTypeInfo> fetchStiOfCollections(int batchCount, int lastStiFetchTs) {
        List<SingleTypeInfo> allStis = fetchStiInBatches(batchCount, lastStiFetchTs);
        Set<String> stiObjIds = new HashSet<>();
        List<SingleTypeInfo> uniqueStis = new ArrayList<>();

        for (SingleTypeInfo sti: allStis) {
            if (stiObjIds.contains(sti.getId().toString())) {
                continue;
            }
            uniqueStis.add(sti);
            stiObjIds.add(sti.getId().toString());
        }

        return uniqueStis;

        // List<SingleTypeInfo> allStis = new ArrayList<>();

        // Map<String, List<String>> headers = buildHeaders();
        // OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchStiOfCollections", "", "GET", null, headers, "");
        // try {
        //     String responsePayload = response.getBody();
        //     if (response.getStatusCode() != 200 || responsePayload == null) {
        //         loggerMaker.errorAndAddToDb("invalid response in fetchStiOfCollections", LoggerMaker.LogDb.RUNTIME);
        //     }
        //     BasicDBObject payloadObj;
        //     try {
        //         payloadObj =  BasicDBObject.parse(responsePayload);
        //         BasicDBList stiList = (BasicDBList) payloadObj.get("stis");

        //         for (Object obj: stiList) {
        //             BasicDBObject obj2 = (BasicDBObject) obj;
        //             obj2.put("id", obj2.get("strId"));
        //             BasicDBObject subType = (BasicDBObject) obj2.get("subType");
        //             obj2.remove("subType");
        //             SingleTypeInfo s = objectMapper.readValue(obj2.toJson(), SingleTypeInfo.class);
        //             s.setSubType(SingleTypeInfo.subTypeMap.get(subType.get("name")));
        //             allStis.add(s);
        //         }

        //     } catch(Exception e) {
        //         loggerMaker.errorAndAddToDb("error extracting response in fetchStiOfCollections" + e, LoggerMaker.LogDb.RUNTIME);
        //     }
        // } catch (Exception e) {
        //     loggerMaker.errorAndAddToDb("error in fetchStiOfCollections" + e, LoggerMaker.LogDb.RUNTIME);
        // }
    }

    // see HostStiSync, DISABLE_INCREMENTAL_STI_FETCH=true always does the full fetch
    private static final boolean INCREMENTAL_STI_FETCH_DISABLED = "true".equalsIgnoreCase(System.getenv("DISABLE_INCREMENTAL_STI_FETCH"));
    private static final int HOST_STI_MAX_PAGES = 80;

    private final Map<Integer, HostStiSync> hostStiSyncByAccountId = new HashMap<>();
    private final HostStiSync.Source hostStiSource = new HostStiSync.Source() {
        @Override
        public HostStiSync.FullFetch fetchAll() {
            return fetchAllStisFull(true);
        }

        @Override
        public Map<String, String> fetchSeenSince(int lastSeenGte) {
            return fetchRawHostStis(null, lastSeenGte);
        }

        @Override
        public Map<String, String> fetchCreatedAfter(String lastStiId) {
            return fetchRawHostStis(lastStiId, 0);
        }

        @Override
        public long countStis() {
            return fetchHostStiCount();
        }

        @Override
        public List<SingleTypeInfo> parseStis(Collection<String> rawStis) {
            return parseRawStis(rawStis);
        }
    };

    public List<SingleTypeInfo> fetchAllStis() {
        if (INCREMENTAL_STI_FETCH_DISABLED) {
            return fetchAllStisFull(false).stis;
        }
        Integer accountId = Context.accountId.get();
        HostStiSync hostStiSync;
        synchronized (hostStiSyncByAccountId) {
            hostStiSync = hostStiSyncByAccountId.computeIfAbsent(accountId == null ? 0 : accountId, key -> new HostStiSync(hostStiSource, Context::now));
        }
        return hostStiSync.fetch();
    }

    private HostStiSync.FullFetch fetchAllStisFull(boolean keepRawStis) {
        Map<String, List<String>> headers = buildHeaders();
        List<SingleTypeInfo> allStis = new ArrayList<>();
        Map<String, String> rawStis = new HashMap<>();
        boolean complete = false;
        String lastStiId = null;

        for (int i = 0; i < HOST_STI_MAX_PAGES; i++) {
            BasicDBObject obj = new BasicDBObject();
            obj.put("lastStiId", lastStiId);
            OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchStiBasedOnHostHeaders", "", "POST",  obj.toString(), headers, "");
            try {
                OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
                String responsePayload = response.getBody();
                if (response.getStatusCode() != 200 || responsePayload == null) {
                    loggerMaker.errorAndAddToDb("invalid response in fetchAllStis", LoggerMaker.LogDb.RUNTIME);
                    return new HostStiSync.FullFetch(allStis, rawStis, false);
                }
                BasicDBObject payloadObj;
                try {
                    payloadObj =  BasicDBObject.parse(responsePayload);
                    BasicDBList stiList = (BasicDBList) payloadObj.get("stis");
                    if (stiList.isEmpty()) {
                        complete = true;
                        break;
                    }

                    for (Object stiObj: stiList) {
                        BasicDBObject stiDoc = (BasicDBObject) stiObj;
                        String rawSti = keepRawStis ? stiDoc.toJson() : null;
                        SingleTypeInfo sti = JSONUtils.parseSingleTypeInfo(stiDoc, objectMapper);
                        allStis.add(sti);
                        lastStiId = sti.getId().toHexString();
                        if (keepRawStis) {
                            rawStis.put(lastStiId, rawSti);
                        }
                    }
                } catch(Exception e) {
                    loggerMaker.errorAndAddToDb("error extracting response in fetchAllStis" + e, LoggerMaker.LogDb.RUNTIME);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error in fetchAllStis" + e, LoggerMaker.LogDb.RUNTIME);
            }
        }

        return new HostStiSync.FullFetch(allStis, rawStis, complete);
    }

    // raw JSON of the host-header STIs after the _id afterStiId (null = from the start), seen at or after lastSeenGte (0 = any time)
    private Map<String, String> fetchRawHostStis(String afterStiId, int lastSeenGte) {
        Map<String, List<String>> headers = buildHeaders();
        Map<String, String> rawStis = new HashMap<>();
        String lastStiId = afterStiId;

        for (int i = 0; i < HOST_STI_MAX_PAGES; i++) {
            BasicDBObject requestBody = new BasicDBObject();
            requestBody.put("lastStiId", lastStiId);
            if (lastSeenGte > 0) {
                requestBody.put("lastSeenGte", lastSeenGte);
            }
            OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchStiBasedOnHostHeaders", "", "POST", requestBody.toString(), headers, "");
            try {
                OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
                String responsePayload = response.getBody();
                if (response.getStatusCode() != 200 || responsePayload == null) {
                    loggerMaker.errorAndAddToDb("invalid response in fetchRawHostStis", LoggerMaker.LogDb.RUNTIME);
                    return null;
                }
                BasicDBList stiList = (BasicDBList) BasicDBObject.parse(responsePayload).get("stis");
                if (stiList.isEmpty()) {
                    return rawStis;
                }
                for (Object stiObj: stiList) {
                    BasicDBObject hostSti = (BasicDBObject) stiObj;
                    lastStiId = hostSti.getString("strId");
                    if (lastStiId == null) {
                        return null;
                    }
                    rawStis.put(lastStiId, hostSti.toJson());
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error in fetchRawHostStis " + e, LoggerMaker.LogDb.RUNTIME);
                return null;
            }
        }

        // page limit reached, there may be more
        return null;
    }

    // -1 if the count is not available, e.g. on a database-abstractor without this endpoint
    private long fetchHostStiCount() {
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchStiCountBasedOnHostHeaders", "", "POST", new BasicDBObject().toString(), buildHeaders(), "");
        try {
            // no retries, a missing endpoint would only wait out the backoff
            OriginalHttpResponse response = ApiExecutor.sendRequest(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                return -1;
            }
            Object stiCount = BasicDBObject.parse(responsePayload).get("count");
            return stiCount instanceof Number ? ((Number) stiCount).longValue() : -1;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchHostStiCount " + e, LoggerMaker.LogDb.RUNTIME);
            return -1;
        }
    }

    List<SingleTypeInfo> parseRawStis(Collection<String> rawStis) {
        List<SingleTypeInfo> parsedStis = new ArrayList<>(rawStis.size());
        try {
            for (String rawSti: rawStis) {
                parsedStis.add(JSONUtils.parseSingleTypeInfo(BasicDBObject.parse(rawSti), objectMapper));
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error parsing host STIs " + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return parsedStis;
    }

    public List<SingleTypeInfo> fetchStiInBatches(int batchCount, int lastStiFetchTs) {
        Map<String, List<String>> headers = buildHeaders();
        List<SingleTypeInfo> allStis = new ArrayList<>();
        List<SingleTypeInfo> stiBatch = new ArrayList<>();
        int ts1, ts2;
        boolean objectIdRequired = false;
        String objId = null;
        BasicDBObject obj = new BasicDBObject();
        ObjectMapper objectMapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        for (int i = 0; i < batchCount; i++) {

            obj.put("lastFetchTimestamp", lastStiFetchTs);
            obj.put("lastSeenObjectId", objId);
            obj.put("resolveLoop", objectIdRequired);
            stiBatch = new ArrayList<>();
            OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchSingleTypeInfo", "", "POST", obj.toString(), headers, "");
            try {
                OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
                String responsePayload = response.getBody();
                if (response.getStatusCode() != 200 || responsePayload == null) {
                    loggerMaker.errorAndAddToDb("invalid response in fetchAllStis", LoggerMaker.LogDb.RUNTIME);
                    continue;
                }
                BasicDBObject payloadObj;
                try {
                    payloadObj =  BasicDBObject.parse(responsePayload);

                    BasicDBList stiList = (BasicDBList) payloadObj.get("stis");

                    for (Object stiObj: stiList) {
                        BasicDBObject obj2 = (BasicDBObject) stiObj;
                        obj2.put("id", obj2.get("strId"));
                        BasicDBObject subType = (BasicDBObject) obj2.get("subType");
                        obj2.remove("subType");
                        SingleTypeInfo s = objectMapper.readValue(obj2.toJson(), SingleTypeInfo.class);
                        s.setSubType(SingleTypeInfo.subTypeMap.get(subType.get("name")));
                        stiBatch.add(s);
                    }

                } catch(Exception e) {
                    loggerMaker.errorAndAddToDb("error extracting fetchAllStis response " + e, LoggerMaker.LogDb.RUNTIME);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error in fetchAllStis " + e, LoggerMaker.LogDb.RUNTIME);
            }

            if (stiBatch.size() < 1000) {
                allStis.addAll(stiBatch);
                if (!objectIdRequired) {
                    break;
                } else {
                    objId = null;
                    lastStiFetchTs = lastStiFetchTs + 1;
                    objectIdRequired = false;
                    continue;
                }
            }
            ts1 = stiBatch.get(0).getTimestamp();
            ts2 = stiBatch.get(stiBatch.size() - 1).getTimestamp();

            if (ts1 == ts2) {
                if (objectIdRequired) {
                    allStis.addAll(stiBatch);
                    objId = stiBatch.get(stiBatch.size() - 1).getStrId();
                }
                objectIdRequired = true;
            } else {
                objectIdRequired = false;
                allStis.addAll(stiBatch);
            }
            lastStiFetchTs = ts2;

            if (!objectIdRequired) {
                objId = null;
            }

        }
        return allStis;
    }

    public List<SensitiveParamInfo> getUnsavedSensitiveParamInfos() {
        List<SensitiveParamInfo> sensitiveParamInfos = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/getUnsavedSensitiveParamInfos", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in getUnsavedSensitiveParamInfos", LoggerMaker.LogDb.RUNTIME);
                return sensitiveParamInfos;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("sensitiveParamInfos");
                for (Object obj: objList) {
                    BasicDBObject obj2 = (BasicDBObject) obj;
                    sensitiveParamInfos.add(objectMapper.readValue(obj2.toJson(), SensitiveParamInfo.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in getUnsavedSensitiveParamInfos" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in getUnsavedSensitiveParamInfos" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return sensitiveParamInfos;
    }

    // public static void main(String[] args) throws Exception {
    //     DaoInit.init(new ConnectionString("mongodb://localhost:27017/admini"));
    //     Context.accountId.set(1_000_000);
    //     List<CustomDataType> customDataTypes = new ArrayList<>();

    //     Map<String, List<String>> headers = buildHeaders();
    //     OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchCustomDataTypes", "", "GET", null, headers, "");
    //     try {
    //         String responsePayload = response.getBody();
    //         if (response.getStatusCode() != 200 || responsePayload == null) {
    //             loggerMaker.errorAndAddToDb("invalid response in fetchCustomDataTypes", LoggerMaker.LogDb.RUNTIME);
    //         }
    //         BasicDBObject payloadObj;
    //         ObjectMapper objectMapper = new ObjectMapper();
    //         try {
    //             payloadObj =  BasicDBObject.parse(responsePayload);
    //             BasicDBList objList = (BasicDBList) payloadObj.get("customDataTypes");
    //             for (Object obj: objList) {
    //                 BasicDBObject obj2 = (BasicDBObject) obj;
    //                 BasicDBObject kConditions = (BasicDBObject) obj2.get("keyConditions");
    //                 BasicDBList predicates = (BasicDBList) kConditions.get("predicates");
    //                 RegexPredicate regexPredicate = objectMapper.readValue(((BasicDBObject) predicates.get(0)).toJson(), RegexPredicate.class);
    //                 //customDataTypes.add(objectMapper.readValue(obj2.toJson(), CustomDataType.class));
    //             }
    //         } catch(Exception e) {
    //             loggerMaker.errorAndAddToDb("error extracting response in fetchCustomAuthTypes" + e, LoggerMaker.LogDb.RUNTIME);
    //         }
    //     } catch (Exception e) {
    //         loggerMaker.errorAndAddToDb("error in fetchCustomDataTypes" + e, LoggerMaker.LogDb.RUNTIME);
    //     }
    // }

    public List<CustomDataType> fetchCustomDataTypes() {
        List<CustomDataType> customDataTypes = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchCustomDataTypes", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchCustomDataTypes", LoggerMaker.LogDb.RUNTIME);
                return customDataTypes;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("customDataTypes");

                for (Object obj: objList) {
                    BasicDBObject obj2 = (BasicDBObject) obj;
                    String id = (String) obj2.get("id");
                    BasicDBObject kConditions = (BasicDBObject) obj2.get("keyConditions");
                    BasicDBList predicates = null;
                    Conditions keyConditions = null;
                    if (kConditions != null) {
                        predicates = (BasicDBList) kConditions.get("predicates");
                        
                        List<Predicate> predicateList = new ArrayList<>();
                        if (predicates != null) {
                            for (Object predicate: predicates) {
                                String type = (String) ((BasicDBObject) predicate).get("type");
                                switch(type){
                                    case "REGEX":
                                        RegexPredicate regexPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), RegexPredicate.class);
                                        predicateList.add(regexPredicate);
                                        break;
                                    case "STARTS_WITH":
                                        StartsWithPredicate startsWithPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), StartsWithPredicate.class);
                                        predicateList.add(startsWithPredicate);
                                        break;
                                    case "ENDS_WITH":
                                        EndsWithPredicate endsWithPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), EndsWithPredicate.class);
                                        predicateList.add(endsWithPredicate);
                                        break;
                                    case "IS_NUMBER":
                                        IsNumberPredicate isNumberPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), IsNumberPredicate.class);
                                        predicateList.add(isNumberPredicate);
                                        break;
                                    case "EQUALS_TO":
                                        EqualsToPredicate equalsToPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), EqualsToPredicate.class);
                                        predicateList.add(equalsToPredicate);
                                        break;
                                    case "CONTAINS":
                                        ContainsPredicate containsPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(),  ContainsPredicate.class);
                                        predicateList.add(containsPredicate);
                                        break;
                                    case "BELONGS_TO":
                                        BelongsToPredicate belongsToPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), BelongsToPredicate.class);
                                        predicateList.add(belongsToPredicate);
                                        break;
                                    case "NOT_BELONGS_TO":
                                        NotBelongsToPredicate notBelongsToPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), NotBelongsToPredicate.class);
                                        predicateList.add(notBelongsToPredicate);
                                        break;

                                    default:
                                        loggerMaker.errorAndAddToDb("error resolving predicate type", LogDb.RUNTIME);
                                        break;
                                }
                                
                            }
                        }
                        Operator op;
                        if (((String)kConditions.get("operator")).equalsIgnoreCase("or")) {
                            op = Operator.OR;
                        } else {
                            op = Operator.AND;
                        }
                        keyConditions = new Conditions(predicateList, op);
                    }
                    
                    BasicDBObject vConditions = (BasicDBObject) obj2.get("valueConditions");
                    BasicDBList vPredicates = null;
                    Conditions valueConditions = null;
                    if (vConditions != null) {
                        vPredicates = (BasicDBList) vConditions.get("predicates");
                        List<Predicate> vPredicateList = new ArrayList<>();
                        if (vPredicates != null) {
                            for (Object predicate: vPredicates) {
                                RegexPredicate regexPredicate = objectMapper.readValue(((BasicDBObject) predicate).toJson(), RegexPredicate.class);
                                vPredicateList.add(regexPredicate);
                            }
                        }
                        Operator op;
                        if (((String)vConditions.get("operator")).equalsIgnoreCase("or")) {
                            op = Operator.OR;
                        } else {
                            op = Operator.AND;
                        }
                        valueConditions = new Conditions(vPredicateList, op);
                    } 
                    
                    obj2.put("id", null);
                    obj2.put("keyConditions", null);
                    obj2.put("valueConditions", null);

                    CustomDataTypeMapper customDataTypeMapper = objectMapper.readValue(obj2.toJson(), CustomDataTypeMapper.class);

                    CustomDataType customDataType = CustomDataTypeMapper.buildCustomDataType(customDataTypeMapper, id, keyConditions, valueConditions);
                    customDataTypes.add(customDataType);
                }

            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchCustomDataTypes" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchCustomDataTypes" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return customDataTypes;
    }

    public List<AktoDataType> fetchAktoDataTypes() {
        List<AktoDataType> aktoDataTypes = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAktoDataTypes", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchAktoDataTypes", LoggerMaker.LogDb.RUNTIME);
                return aktoDataTypes;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("aktoDataTypes");
                for (Object obj: objList) {
                    BasicDBObject obj2 = (BasicDBObject) obj;
                    aktoDataTypes.add(objectMapper.readValue(obj2.toJson(), AktoDataType.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchAktoDataTypes" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAktoDataTypes" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return aktoDataTypes;
    }

    public List<CustomAuthType> fetchCustomAuthTypes() {
        List<CustomAuthType> customAuthTypes = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchCustomAuthTypes", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchCustomAuthTypes", LoggerMaker.LogDb.RUNTIME);
                return customAuthTypes;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("customAuthTypes");
                for (Object obj: objList) {
                    BasicDBObject obj2 = (BasicDBObject) obj;
                    String id = (String) obj2.get("id");
                    obj2.put("id", null);
                    // CustomAuthTypeMapper customAuthTypeMapper = objectMapper.readValue(obj2.toJson(), CustomAuthTypeMapper.class);
                    CustomAuthType customAuthType = objectMapper.readValue(obj2.toJson(), CustomAuthType.class);
                    customAuthTypes.add(customAuthType);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchCustomAuthTypes" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchCustomAuthTypes" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return customAuthTypes;
    }

    public List<ApiInfo> fetchApiInfos() {
        List<ApiInfo> apiInfos = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchApiInfos", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchApiInfos", LoggerMaker.LogDb.RUNTIME);
                return apiInfos;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("apiInfos");
                for (Object obj: objList) {
                    BasicDBObject obj2 = (BasicDBObject) obj;
                    apiInfos.add(objectMapper.readValue(obj2.toJson(), ApiInfo.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchApiInfos" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchApiInfos" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return apiInfos;
    }

    public List<ApiInfo> fetchNonTrafficApiInfos() {
        List<ApiInfo> apiInfos = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchNonTrafficApiInfos", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchNonTrafficApiInfos", LoggerMaker.LogDb.RUNTIME);
                return apiInfos;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("apiInfos");
                for (Object obj: objList) {
                    BasicDBObject obj2 = (BasicDBObject) obj;
                    apiInfos.add(objectMapper.readValue(obj2.toJson(), ApiInfo.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchNonTrafficApiInfos" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchNonTrafficApiInfos" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return apiInfos;
    }

    public void bulkWriteApiInfo(List<ApiInfo> apiInfoList) {
        bulkWriteApiInfoWithPath(apiInfoList, "/bulkWriteApiInfo");
    }

    private void bulkWriteApiInfoWithPath(List<ApiInfo> apiInfoList, String path) {
        List<ApiInfo> apiInfoBatch = new ArrayList<>();
        for (int i = 0; i < apiInfoList.size(); i++) {
            apiInfoBatch.add(apiInfoList.get(i));
            if (apiInfoBatch.size() % batchWriteLimit == 0) {
                List<ApiInfo> finalWrites = apiInfoBatch;
                threadPool.submit(
                        () -> writeApiInfoBatch(finalWrites, path)
                );
                apiInfoBatch = new ArrayList<>();
            }
        }
        if (apiInfoBatch.size() > 0) {
            List<ApiInfo> finalWrites = apiInfoBatch;
            threadPool.submit(
                    () -> writeApiInfoBatch(finalWrites, path)
            );
        }
    }

    private void writeApiInfoBatch(List<ApiInfo> writesForApiInfo, String path) {
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiInfoList", writesForApiInfo);

        String objString = gson.toJson(obj);
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + path, "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in " + path, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in " + path + ": " + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public void fastDiscoveryBulkWriteSingleTypeInfo(List<Object> writesForSti) {
        bulkWrite(writesForSti, "/fastDiscoveryBulkWriteSti", "writesForSti");
    }

    public void fastDiscoveryBulkWriteApiInfo(List<ApiInfo> apiInfoList) {
        bulkWriteApiInfoWithPath(apiInfoList, "/fastDiscoveryBulkWriteApiInfo");
    }


    /**
     * Fetch API IDs with cursor-based pagination for Bloom filter initialization.
     * Uses same pagination pattern as fetchApiRateLimits.
     * @return List of all API IDs (fetched across multiple paginated calls)
     */
    public List<ApiInfo.ApiInfoKey> fetchApiIds() {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiInfo.ApiInfoKey> allApiIds = new ArrayList<>();
        ApiInfo.ApiInfoKey lastApiInfoKey = null;

        for (int i = 0; i < 100; i++) {
            try {
                // Build request body with cursor
                BasicDBObject requestObj = new BasicDBObject();
                if (lastApiInfoKey != null) {
                    BasicDBObject cursorObj = new BasicDBObject();
                    cursorObj.put("apiCollectionId", lastApiInfoKey.getApiCollectionId());
                    cursorObj.put("method", lastApiInfoKey.getMethod().name());
                    cursorObj.put("url", lastApiInfoKey.getUrl());
                    requestObj.put("lastApiInfoKey", cursorObj);
                }
                String requestBody = gson.toJson(requestObj);

                OriginalHttpRequest request = new OriginalHttpRequest(
                    url + "/fetchApiIds",
                    "",
                    "POST",
                    requestBody,
                    headers,
                    ""
                );

                OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);

                if (response == null || response.getBody() == null || response.getStatusCode() != 200) {
                    loggerMaker.errorAndAddToDb("Error fetching API IDs: invalid response", LoggerMaker.LogDb.RUNTIME);
                    break;
                }

                JsonObject responseObj = gson.fromJson(response.getBody(), JsonObject.class);
                JsonArray apiIdsPage = responseObj.getAsJsonArray("apiIds");

                if (apiIdsPage == null || apiIdsPage.size() == 0) {
                    break;
                }

                // Convert to ApiInfo.ApiInfoKey objects
                for (JsonElement elem : apiIdsPage) {
                    try {
                        JsonObject apiIdObj = elem.getAsJsonObject();
                        int apiCollectionId = apiIdObj.get("apiCollectionId").getAsInt();
                        String urlStr = apiIdObj.get("url").getAsString();
                        String methodStr = apiIdObj.get("method").getAsString();
                        URLMethods.Method method = URLMethods.Method.fromString(methodStr);

                        ApiInfo.ApiInfoKey apiInfoKey = new ApiInfo.ApiInfoKey(apiCollectionId, urlStr, method);
                        allApiIds.add(apiInfoKey);
                        lastApiInfoKey = apiInfoKey;
                    } catch (Exception e) {
                        loggerMaker.errorAndAddToDb("Error parsing API ID: " + e.getMessage(), LoggerMaker.LogDb.RUNTIME);
                    }
                }

            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("Error fetching API IDs: " + e.getMessage(), LoggerMaker.LogDb.RUNTIME);
                break;
            }
        }

        loggerMaker.infoAndAddToDb("Loaded " + allApiIds.size() + " API IDs", LoggerMaker.LogDb.RUNTIME);
        return allApiIds;
    }


    public List<RuntimeFilter> fetchRuntimeFilters() {
        List<RuntimeFilter> runtimeFilters = new ArrayList<>();

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchRuntimeFilters", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchRuntimeFilters", LoggerMaker.LogDb.RUNTIME);
                return runtimeFilters;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList objList = (BasicDBList) payloadObj.get("runtimeFilters");
                for (Object obj: objList) {
                    BasicDBObject obj2 = (BasicDBObject) obj;
                    BasicDBList customFilterList = (BasicDBList) obj2.get("customFilterList");
                    List<CustomFilter> customFilters = new ArrayList<>();
                    if (customFilterList != null) {
                        for (Object customFilter: customFilterList) {
                            BasicDBObject customFilterObj = (BasicDBObject) customFilter;
                            CustomFilter cf;
                            if (customFilterObj.containsField("startValue") || customFilterObj.containsField("endValue")) {
                                cf = objectMapper.readValue(customFilterObj.toJson(), ResponseCodeRuntimeFilter.class);
                            } else {
                                cf = objectMapper.readValue(customFilterObj.toJson(), FieldExistsFilter.class);
                            }
                            customFilters.add(cf);
                        }
                    }
                    obj2.put("customFilterList", null);
                    RuntimeFilter filter = objectMapper.readValue(obj2.toJson(), RuntimeFilter.class);
                    filter.setCustomFilterList(customFilters);
                    runtimeFilters.add(filter);
                    
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchRuntimeFilters" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchRuntimeFilters" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return runtimeFilters;
    }

    public void updateRuntimeVersion(String fieldName, String version) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("fieldName", fieldName);
        obj.put("version", version);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateRuntimeVersion", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateRuntimeVersion", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateRuntimeVersion" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public Account fetchActiveAccount() {
        Map<String, List<String>> headers = buildHeaders();
        Account account = null;
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchActiveAccount", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchActiveAccount", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject accountObj = (BasicDBObject) payloadObj.get("account");
                account = objectMapper.readValue(accountObj.toJson(), Account.class);
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchActiveAccount" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchActiveAccount" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return account;
    }

    public void updateKafkaIp(String currentInstanceIp) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("currentInstanceIp", currentInstanceIp);
        loggerMaker.infoAndAddToDb("updateKafkaIp api called " + currentInstanceIp, LoggerMaker.LogDb.RUNTIME);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateKafkaIp", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateKafkaIp", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateKafkaIp" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public List<ApiInfo.ApiInfoKey> fetchEndpointsInCollection() {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiInfo.ApiInfoKey> endpoints = new ArrayList<>();
        loggerMaker.infoAndAddToDb("fetchEndpointsInCollection api called ", LoggerMaker.LogDb.RUNTIME);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchEndpointsInCollection", "", "POST", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchEndpointsInCollection", LoggerMaker.LogDb.RUNTIME);
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);

                BasicDBList endpointList = (BasicDBList) payloadObj.get("endpoints");

                for (Object obj: endpointList) {
                    BasicDBObject eObj = (BasicDBObject) obj;
                    ApiInfo.ApiInfoKey s = objectMapper.readValue(eObj.toJson(), ApiInfo.ApiInfoKey.class);
                    endpoints.add(s);
                }

            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchEndpointsInCollection" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchEndpointsInCollection" + e, LoggerMaker.LogDb.RUNTIME);
        }
        loggerMaker.infoAndAddToDb("fetchEndpointsInCollection api called, endpoints size " + endpoints.size(), LoggerMaker.LogDb.RUNTIME);
        return endpoints;
    }

    public List<ApiCollection> fetchApiCollections() {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiCollection> apiCollections = new ArrayList<>();
        loggerMaker.infoAndAddToDb("fetchApiCollections api called ", LoggerMaker.LogDb.RUNTIME);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchApiCollections", "", "POST", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchApiCollections", LoggerMaker.LogDb.RUNTIME);
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);

                BasicDBList apiCollectionList = (BasicDBList) payloadObj.get("apiCollections");

                for (Object obj: apiCollectionList) {
                    BasicDBObject aObj = (BasicDBObject) obj;
                    aObj.remove("displayName");
                    aObj.remove("urlsCount");
                    aObj.remove("envType");
                    ApiCollection col = objectMapper.readValue(aObj.toJson(), ApiCollection.class);
                    apiCollections.add(col);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchApiCollections" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchApiCollections" + e, LoggerMaker.LogDb.RUNTIME);
        }
        loggerMaker.infoAndAddToDb("fetchApiCollections api called size " + apiCollections.size(), LoggerMaker.LogDb.RUNTIME);
        return apiCollections;
    }

    public List<ApiCollection> fetchAllApiCollections() {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiCollection> apiCollections = new ArrayList<>();
        loggerMaker.infoAndAddToDb("fetchAllApiCollections api called ", LoggerMaker.LogDb.RUNTIME);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAllApiCollections", "", "POST", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchAllApiCollections", LoggerMaker.LogDb.RUNTIME);
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);

                BasicDBList apiCollectionList = (BasicDBList) payloadObj.get("apiCollections");

                for (Object obj: apiCollectionList) {
                    BasicDBObject aObj = (BasicDBObject) obj;
                    aObj.remove("displayName");
                    aObj.remove("urlsCount");
                    aObj.remove("envType");
                    ApiCollection col = objectMapper.readValue(aObj.toJson(), ApiCollection.class);
                    apiCollections.add(col);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchAllApiCollections" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAllApiCollections" + e, LoggerMaker.LogDb.RUNTIME);
        }
        loggerMaker.infoAndAddToDb("fetchAllApiCollections api called size " + apiCollections.size(), LoggerMaker.LogDb.RUNTIME);
        return apiCollections;
    }

    public List<ApiCollection> fetchApiCollectionsByIds(List<Integer> apiCollectionIds, LogDb logDb) {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiCollection> apiCollections = new ArrayList<>();
        loggerMaker.infoAndAddToDb("fetchApiCollectionsByIds api called ", logDb);
        BasicDBObject requestBody = new BasicDBObject("apiCollectionIds", apiCollectionIds);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchApiCollectionsByIds", "", "POST", requestBody.toJson(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchApiCollectionsByIds", logDb);
                return apiCollections;
            }
            try {
                BasicDBObject payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList apiCollectionList = (BasicDBList) payloadObj.get("apiCollections");
                for (Object obj : apiCollectionList) {
                    BasicDBObject aObj = (BasicDBObject) obj;
                    aObj.remove("displayName");
                    aObj.remove("urlsCount");
                    aObj.remove("envType");
                    ApiCollection col = objectMapper.readValue(aObj.toJson(), ApiCollection.class);
                    apiCollections.add(col);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchApiCollectionsByIds" + e, logDb);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchApiCollectionsByIds" + e, logDb);
        }
        loggerMaker.infoAndAddToDb("fetchApiCollectionsByIds api called size " + apiCollections.size(), logDb);
        return apiCollections;
    }

    public List<ApiCollection> fetchAllCollections() {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiCollection> apiCollections = new ArrayList<>();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAllCollections", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchAllCollections", LoggerMaker.LogDb.RUNTIME);
                return apiCollections;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList collectionsList = (BasicDBList) payloadObj.get("collections");

                for (Object obj : collectionsList) {
                    BasicDBObject colObj = (BasicDBObject) obj;
                    int id = colObj.getInt("id");
                    String hostName = colObj.getString("hostName");

                    ApiCollection col = new ApiCollection(id, null, 0, null, null, 0, false, true);
                    col.setHostName(hostName);
                    apiCollections.add(col);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchAllCollections" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAllCollections" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return apiCollections;
    }

    public void createCollectionForHost(String host, int colId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("colId", colId);
        obj.put("host", host);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/createCollectionForHost", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in createCollectionForHost", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in createCollectionForHost" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public void createCollectionSimple(int vxlanId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("vxlanId", vxlanId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/createCollectionSimple", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in createCollectionSimple", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in createCollectionSimple" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void createCollectionForHostAndVpc(String host, int colId, String vpcId, List<CollectionTags> tags, String accessType, boolean isLatestRagDetection) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("colId", colId);
        obj.put("host", host);
        obj.put("vpcId", vpcId);
        obj.put("tagsList", tags);
        obj.put("accessType", accessType);
        obj.put("isLatestRagDetection", isLatestRagDetection);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/createCollectionForHostAndVpc", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in createCollectionForHostAndVpc", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in createCollectionForHostAndVpc" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public void createCollectionSimpleForVpc(int vxlanId, String vpcId, List<CollectionTags> tags, String accessType, boolean isLatestRagDetection) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("vxlanId", vxlanId);
        obj.put("vpcId", vpcId);
        obj.put("tagsList", tags);
        obj.put("accessType", accessType);
        obj.put("isLatestRagDetection", isLatestRagDetection);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/createCollectionSimpleForVpc", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in createCollectionSimpleForVpc", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in createCollectionSimpleForVpc" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void insertRuntimeLog(Log log) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        BasicDBObject logObj = new BasicDBObject();
        logObj.put("key", log.getKey());
        logObj.put("log", log.getLog());
        logObj.put("timestamp", log.getTimestamp());
        obj.put("log", logObj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertRuntimeLog", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.info("non 2xx response in insertRuntimeLog");
                return;
            }
        } catch (Exception e) {
            loggerMaker.error("error in insertRuntimeLog" + e);
            return;
        }
    }

    public void insertAnalyserLog(Log log) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("log", log);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertAnalyserLog", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertAnalyserLog", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertAnalyserLog" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void modifyHybridSaasSetting(boolean isHybridSaas) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("isHybridSaas", isHybridSaas);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/modifyHybridSaasSetting", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in modifyHybridSaasSetting", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in modifyHybridSaasSetting" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public Setup fetchSetup() {
        Map<String, List<String>> headers = buildHeaders();
        Setup setup = null;
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchSetup", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload;
            try {
                responsePayload = response.getBody();
            } catch (Exception e) {
                responsePayload = "";
                loggerMaker.errorAndAddToDb(e, "error getting response payload in fetchSetup " + e, LoggerMaker.LogDb.RUNTIME);
            }
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchSetup", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject accountObj = (BasicDBObject) payloadObj.get("setup");
                setup = objectMapper.readValue(accountObj.toJson(), Setup.class);
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb(e, "error extracting response in fetchSetup " + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchSetup" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return setup;
    }

    public Organization fetchOrganization(int accountId) {
        Map<String, List<String>> headers = buildHeaders();
        Organization organization = null;
        BasicDBObject obj = new BasicDBObject();
        obj.put("accountId", accountId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchOrganization", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchOrganization", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject accountObj = (BasicDBObject) payloadObj.get("organization");
                organization = objectMapper.readValue(accountObj.toJson(), Organization.class);
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb(e, "error extracting response in fetchOrganization " + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchOrganization" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return organization;
    }

    public AccountSettings fetchAccountSettingsForAccount(int accountId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("accountId", accountId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAccountSettings", "", "GET", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchAccountSettingsForAccount", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject accountSettingsObj = (BasicDBObject) payloadObj.get("accountSettings");
                return objectMapper.readValue(accountSettingsObj.toJson(), AccountSettings.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAccountSettingsForAccount" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    // testing queries

    // ObjectId fields (id, testingRunId) don't survive a Struts2 JSON response -> plain Jackson round
    // trip intact: Struts2 bean-introspects ObjectId into {"timestamp":N,"date":"..."}, and Jackson
    // can't bind that shape back onto an ObjectId field, so it silently constructs a brand-new,
    // unrelated one via ObjectId's no-arg constructor instead of throwing or leaving it null. Strip
    // the raw field before Jackson sees it, then rebuild it from the plain-String hex mirror field
    // (hexId/testingRunHexId), which round-trips correctly.
    private TestingRunResultSummary parseTestingRunResultSummary(BasicDBObject raw) throws Exception {
        if (raw == null) return null;
        raw.remove("id");
        raw.remove("testingRunId");
        TestingRunResultSummary res = objectMapper.readValue(raw.toJson(), TestingRunResultSummary.class);
        res.setId(new ObjectId(raw.getString("hexId")));
        res.setTestingRunId(new ObjectId(raw.getString("testingRunHexId")));
        return res;
    }

    private TestingRunResultSummary parseTestingRunResultSummaryFromResponsePayload(String responsePayload) {
        try {
            BasicDBObject payloadObj = BasicDBObject.parse(responsePayload);
            return parseTestingRunResultSummary((BasicDBObject) payloadObj.get("trrs"));
        } catch (Exception e) {
            return null;
        }
    }

    public TestingRunResultSummary createTRRSummaryIfAbsent(String testingRunHexId, int start) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunHexId", testingRunHexId);
        obj.put("start", start);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/createTRRSummaryIfAbsent", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in createTRRSummaryIfAbsent", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in createTRRSummaryIfAbsent" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    private void fillTestingEndpointsType(String type, Document testingRun) {
        switch (type) {
            case "CUSTOM":
                ((Document) testingRun.get("testingEndpoints")).put("_t", "com.akto.dto.testing.CustomTestingEndpoints");
                break;
            case "COLLECTION_WISE":
                ((Document) testingRun.get("testingEndpoints")).put("_t", "com.akto.dto.testing.CollectionWiseTestingEndpoints");
                break;
            case "WORKFLOW":
                ((Document) testingRun.get("testingEndpoints")).put("_t", "com.akto.dto.testing.WorkflowTestingEndpoints");
                break;
            case "ALL":
                ((Document) testingRun.get("testingEndpoints")).put("_t", "com.akto.dto.testing.AllTestingEndpoints");
                break;
            case "LOGICAL_GROUP":
                ((Document) testingRun.get("testingEndpoints")).put("_t", "com.akto.dto.testing.LogicalGroupTestingEndpoint");
                break;
            case "REGEX":
                ((Document) testingRun.get("testingEndpoints")).put("_t", "com.akto.dto.testing.RegexTestingEndpoints");
                break;
            case "RISK_SCORE":
                ((Document) testingRun.get("testingEndpoints")).put("_t", "com.akto.dto.testing.RiskScoreTestingEndpoints");
                break;
            default:
                loggerMaker.errorAndAddToDb("unsupported testingEndpoints type " + type
                        + ", testing run cannot be decoded by this module", LoggerMaker.LogDb.RUNTIME);
                break;
        }
    }

    private void logTestingRunDecodeFailure(String apiName, Document testingRun, Exception e) {
        String hexId = null;
        String endpointsType = null;
        Object dashboardContext = null;
        if (testingRun != null) {
            hexId = testingRun.getString("hexId");
            dashboardContext = testingRun.get("dashboardContext");
            Object endpoints = testingRun.get("testingEndpoints");
            if (endpoints instanceof Document) {
                endpointsType = ((Document) endpoints).getString("type");
            }
        }
        loggerMaker.errorAndAddToDb("failed to decode testing run in " + apiName
                + ", testingRunId: " + hexId
                + ", testingEndpoints.type: " + endpointsType
                + ", dashboardContext: " + dashboardContext
                + ", error: " + e, LoggerMaker.LogDb.RUNTIME);
    }

    public TestingRun findPendingTestingRun(int delta, String miniTestingName) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("delta", delta);
        obj.put("miniTestingName", miniTestingName);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findPendingTestingRun", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findPendingTestingRun", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            Document testingRun = null;
            try {
                Document doc = Document.parse(responsePayload);
                testingRun = (Document) doc.get("testingRun");
                if (testingRun == null) {
                    // nothing pending, the common case for this once-per-second poll. stay quiet.
                    return null;
                }
                Codec<TestingRun> apiInfoKeyCodec = codecRegistry.get(TestingRun.class);
                String type = ((Document) testingRun.get("testingEndpoints")).getString("type");
                fillTestingEndpointsType(type, testingRun);
                String hexId = testingRun.getString("hexId");
                testingRun.put("id", hexId);
                TestingRun res = decode(apiInfoKeyCodec, testingRun);
                res.setId(new ObjectId(hexId));
                return res;
            } catch(Exception e) {
                // the run has already been marked RUNNING server side by the claim query, so a
                // silent failure here leaves it stuck with nothing executing it.
                logTestingRunDecodeFailure("findPendingTestingRun", testingRun, e);
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findPendingTestingRun" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public static <T> T decode(Codec<T> codec, Document doc){
        BsonReader bsonReader = doc.toBsonDocument().asBsonReader();
        return codec.decode(bsonReader, DecoderContext.builder().build());
    }

    public TestingRunResultSummary findPendingTestingRunResultSummary(int now, int delta, String miniTestingName) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("now", now);
        obj.put("delta", delta);
        obj.put("miniTestingName", miniTestingName);
        obj.put("reclaimAfterSeconds", Constants.TRRS_RECLAIM_AFTER_SECONDS);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findPendingTestingRunResultSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findPendingTestingRunResultSummary", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findPendingTestingRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public TestingRunConfig findTestingRunConfig(int testIdConfig) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testIdConfig", testIdConfig);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findTestingRunConfig", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findTestingRunConfig", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {

                Document doc = Document.parse(responsePayload);
                Document testingRunConfig = (Document) doc.get("testingRunConfig");
                Codec<TestingRunConfig> apiInfoKeyCodec = codecRegistry.get(TestingRunConfig.class);
                testingRunConfig.remove("authMechanismId");
                TestingRunConfig res = decode(apiInfoKeyCodec, testingRunConfig);
                try {
                    if (testingRunConfig.getString("strAuthMechanismId") != null) {
                        res.setAuthMechanismId(new ObjectId());
                    }
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Unable to set auth in testingRunConfig", LoggerMaker.LogDb.TESTING);
                }
                return res;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findTestingRunConfig" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public TestingRun findTestingRun(String testingRunId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunId", testingRunId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findTestingRun", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findTestingRun", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            Document testingRun = null;
            try {
                Document doc = Document.parse(responsePayload);
                testingRun = (Document) doc.get("testingRun");
                Codec<TestingRun> apiInfoKeyCodec = codecRegistry.get(TestingRun.class);
                String type = ((Document) testingRun.get("testingEndpoints")).getString("type");
                fillTestingEndpointsType(type, testingRun);
                String hexId = testingRun.getString("hexId");
                testingRun.put("id", hexId);
                TestingRun res = decode(apiInfoKeyCodec, testingRun);
                res.setId(new ObjectId(hexId));
                return res;
            } catch(Exception e) {
                logTestingRunDecodeFailure("findTestingRun", testingRun, e);
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findTestingRun" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public void updateTestRunResultSummaryNoUpsert(String testingRunResultSummaryId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", testingRunResultSummaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTestRunResultSummaryNoUpsert", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTestRunResultSummaryNoUpsert", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTestRunResultSummaryNoUpsert" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void updateTestRunResultSummary(String summaryId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTestRunResultSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTestRunResultSummary", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTestRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    @Override
    public void deleteTestRunResultSummary(String summaryId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", summaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/deleteTestRunResultSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in deleteTestRunResultSummary", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in deleteTestRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    @Override
    public void deleteTestingRunResults(String testingRunResultId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultId", testingRunResultId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/deleteTestingRunResults", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in deleteTestingRunResults", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in deleteTestingRunResults" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    @Override
    public void updateStartTsTestRunResultSummary(String summaryId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", summaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateStartTsTestRunResultSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateStartTsTestRunResultSummary", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateStartTsTestRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }


    @Override
    public List<TestingRunResult> fetchRerunTestingRunResult(String testingRunResultSummaryId) {
        Map<String, List<String>> headers = buildHeaders();
        List<TestingRunResult> results = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", testingRunResultSummaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchRerunTestingRunResult", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchRerunTestingRunResult", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList testingRunResults = (BasicDBList) payloadObj.get("testingRunResults");
                for (Object testingRunResult: testingRunResults) {
                    BasicDBObject obj2 = (BasicDBObject) testingRunResult;
                    TestingRunResult s = objectMapper.readValue(obj2.toJson(), TestingRunResult.class);
                    results.add(s);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchRerunTestingRunResult" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchRerunTestingRunResult" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return results;
    }

    public void updateTestingRun(String testingRunId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunId", testingRunId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTestingRun", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTestingRun", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTestingRun" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void markTestingRunFailed(String testingRunId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunId", testingRunId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/markTestingRunFailed", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in markTestingRunFailed", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in markTestingRunFailed" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public Map<ObjectId, TestingRunResultSummary> fetchTestingRunResultSummaryMap(String testingRunId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunId", testingRunId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchTestingRunResultSummaryMap", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchTestingRunResultSummaryMap", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject testingRunResultSummaryMap = (BasicDBObject) payloadObj.get("testingRunResultSummaryMap");
                Map<ObjectId, TestingRunResultSummary> summaryMap = new HashMap<>();
                for (String key : testingRunResultSummaryMap.keySet()) {
                    BasicDBObject rawSummary = (BasicDBObject) testingRunResultSummaryMap.get(key);
                    summaryMap.put(new ObjectId(key), parseTestingRunResultSummary(rawSummary));
                }
                return summaryMap;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchTestingRunResultSummaryMap" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<TestingRunResult> fetchLatestTestingRunResult(String testingRunResultSummaryId) {
        Map<String, List<String>> headers = buildHeaders();
        List<TestingRunResult> results = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", testingRunResultSummaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchLatestTestingRunResult", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchLatestTestingRunResult", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList testingRunResults = (BasicDBList) payloadObj.get("testingRunResults");
                for (Object testingRunResult: testingRunResults) {
                    BasicDBObject obj2 = (BasicDBObject) testingRunResult;
                    TestingRunResult s = objectMapper.readValue(obj2.toJson(), TestingRunResult.class);
                    results.add(s);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb(e, "error extracting response in fetchLatestTestingRunResult " + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchLatestTestingRunResult" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return results;
    }

    public TestingRunResultSummary fetchTestingRunResultSummary(String testingRunResultSummaryId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", testingRunResultSummaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchTestingRunResultSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchTestingRunResultSummary", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchTestingRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public TestingRunResultSummary fetchRerunTestingRunResultSummary(String testingRunResultSummaryId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", testingRunResultSummaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchRerunTestingRunResultSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchRerunTestingRunResultSummary", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchRerunTestingRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public TestingRunResultSummary markTestRunResultSummaryFailed(String testingRunResultSummaryId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultSummaryId", testingRunResultSummaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/markTestRunResultSummaryFailed", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in markTestRunResultSummaryFailed", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in markTestRunResultSummaryFailed" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public int incrementAndGetTestRateLimitUsage(int limit, String dashboardContext) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("globalRateLimit", limit);
        obj.put("contextSource", dashboardContext);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/incrementAndGetTestRateLimitUsage", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in incrementTestRateLimitUsage", LoggerMaker.LogDb.RUNTIME);
                return 0;
            }
            try {
                BasicDBObject payloadObj = BasicDBObject.parse(responsePayload);
                return Integer.parseInt(payloadObj.get("testRateLimitUsageCount").toString());
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error parsing response in incrementTestRateLimitUsage" + e, LoggerMaker.LogDb.RUNTIME);
                return 0;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in incrementTestRateLimitUsage" + e, LoggerMaker.LogDb.RUNTIME);
            return 0;
        }
    }

    static String buildInsertTrrsPayload(TestingRunResultSummary trrs) {
        BasicDBObject obj = new BasicDBObject();
        trrs.setTestingRunHexId(trrs.getTestingRunHexId());
        trrs.setOriginalTestingRunResultSummaryHexId(trrs.getOriginalTestingRunResultSummaryHexId());
        obj.put("trrs", trrs);
        obj.put("summaryId", trrs.getHexId());
        return gson.toJson(obj);
    }

    public void insertTestingRunResultSummary(TestingRunResultSummary trrs) {
        Map<String, List<String>> headers = buildHeaders();
        String objString = buildInsertTrrsPayload(trrs);

        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertTestingRunResultSummary", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertTestingRunResultSummary", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertTestingRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void updateTestingRunAndMarkCompleted(String testingRunId, int scheduleTs) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunId", testingRunId);
        obj.put("scheduleTs", scheduleTs);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTestingRunAndMarkCompleted", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTestingRunAndMarkCompleted", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTestingRunAndMarkCompleted " + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public List<CustomWebhook> fetchTeamsWebhooksForTestResults() {
        Map<String, List<String>> headers = buildHeaders();
        List<CustomWebhook> webhookList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchTeamsWebhooksForTestResults", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchTeamsWebhooksForTestResults", LoggerMaker.LogDb.RUNTIME);
                return webhookList;
            }
            try {
                BasicDBObject payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList webhooks = (BasicDBList) payloadObj.get("customWebhooks");
                if (webhooks != null) {
                    for (Object w : webhooks) {
                        BasicDBObject obj2 = (BasicDBObject) w;
                        webhookList.add(objectMapper.readValue(obj2.toJson(), CustomWebhook.class));
                    }
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchTeamsWebhooksForTestResults" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchTeamsWebhooksForTestResults" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return webhookList;
    }

    public void recordWebhookSendResult(int webhookId, String userEmail, int timestamp, String message, List<String> errors) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("webhookId", webhookId);
        obj.put("userEmail", userEmail);
        obj.put("timestamp", timestamp);
        obj.put("message", message);
        obj.put("errors", errors);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/recordWebhookSendResult", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            loggerMaker.infoAndAddToDb("recordWebhookSendResult: callback for webhookId=" + webhookId
                    + " statusCode=" + response.getStatusCode() + " responseBody=" + responsePayload, LoggerMaker.LogDb.RUNTIME);
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in recordWebhookSendResult", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in recordWebhookSendResult " + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public List<TestingRunIssues> fetchOpenIssues(String summaryId) {
        Map<String, List<String>> headers = buildHeaders();
        List<TestingRunIssues> issueList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchOpenIssues", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchOpenIssues", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList testingRunIssues = (BasicDBList) payloadObj.get("testingRunIssues");
                for (Object issue: testingRunIssues) {
                    BasicDBObject obj2 = (BasicDBObject) issue;
                    issueList.add(objectMapper.readValue(obj2.toJson(), TestingRunIssues.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchOpenIssues" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchOpenIssues" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return issueList;
    }

    public TestingRunResult fetchTestingRunResults(Bson filterForRunResult) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("filterForRunResult", filterForRunResult);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/filterForRunResult", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in filterForRunResult", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject testingRunResult = (BasicDBObject) payloadObj.get("testingRunResult");
                return objectMapper.readValue(testingRunResult.toJson(), TestingRunResult.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in filterForRunResult" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public ApiCollection fetchApiCollectionMeta(int apiCollectionId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchApiCollectionMeta", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchApiCollectionMeta", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject apiCollection = (BasicDBObject) payloadObj.get("apiCollection");
                apiCollection.remove("displayName");
                apiCollection.remove("urlsCount");
                apiCollection.remove("envType");
                apiCollection.remove("conditions");
                return objectMapper.readValue(apiCollection.toJson(), ApiCollection.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchApiCollectionMeta" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<ApiCollection> fetchAllApiCollectionsMeta(boolean includeTagsList) {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiCollection> apiCollections = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("includeTagsList", includeTagsList);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAllApiCollectionsMeta", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchAllApiCollectionsMeta", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList collections = (BasicDBList) payloadObj.get("apiCollections");
                for (Object collection: collections) {
                    BasicDBObject obj2 = (BasicDBObject) collection;
                    obj2.remove("displayName");
                    obj2.remove("urlsCount");
                    obj2.remove("envType");
                    apiCollections.add(objectMapper.readValue(obj2.toJson(), ApiCollection.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchAllApiCollectionsMeta" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAllApiCollectionsMeta" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return apiCollections;
    }

    public WorkflowTest fetchWorkflowTest(int workFlowTestId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("workFlowTestId", workFlowTestId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchWorkflowTest", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchWorkflowTest", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject workflowTest = (BasicDBObject) payloadObj.get("workflowTest");
                return objectMapper.readValue(workflowTest.toJson(), WorkflowTest.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchWorkflowTest" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public void insertWorkflowTestResult(WorkflowTestResult workflowTestResult) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("workflowTestResult", workflowTestResult);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertWorkflowTestResult", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertWorkflowTestResult", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertWorkflowTestResult" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void updateIssueCountInTestSummary(String summaryId, Map<String, Integer> totalCountIssues) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("totalCountIssues", totalCountIssues);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateIssueCountInTestSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateIssueCountInTestSummary", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateIssueCountInTestSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void updateTestInitiatedCountInTestSummary(String summaryId, int testInitiatedCount) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("testInitiatedCount", testInitiatedCount);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTestInitiatedCountInTestSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTestInitiatedCountInTestSummary", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTestInitiatedCountInTestSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public List<YamlTemplate> fetchYamlTemplates(boolean fetchOnlyActive, int skip) {
        Map<String, List<String>> headers = buildHeaders();
        List<YamlTemplate> templates = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("fetchOnlyActive", fetchOnlyActive);
        obj.put("skip", skip);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchYamlTemplates", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchYamlTemplates", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList yamlTemplates = (BasicDBList) payloadObj.get("yamlTemplates");
                for (Object template: yamlTemplates) {
                    BasicDBObject obj2 = (BasicDBObject) template;
                    templates.add(objectMapper.readValue(obj2.toJson(), YamlTemplate.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchYamlTemplates" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchYamlTemplates" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return templates;
    }

    public List<YamlTemplate> fetchYamlTemplatesWithIds(List<String> ids, boolean fetchOnlyActive){
        Map<String, List<String>> headers = buildHeaders();
        List<YamlTemplate> templates = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();

        obj.put("fetchOnlyActive", fetchOnlyActive);
        obj.put("ids", ids);

        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchYamlTemplatesWithIds", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchYamlTemplatesWithIds", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList yamlTemplates = (BasicDBList) payloadObj.get("yamlTemplates");
                for (Object template: yamlTemplates) {
                    BasicDBObject obj2 = (BasicDBObject) template;
                    templates.add(objectMapper.readValue(obj2.toJson(), YamlTemplate.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchYamlTemplatesWithIds" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchYamlTemplatesWithIds" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return templates;
    }

    public void updateTestResultsCountInTestSummary(String summaryId, int testResultsCount) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("testResultsCount", testResultsCount);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTestResultsCountInTestSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTestResultsCountInTestSummary", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTestResultsCountInTestSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void updateLastTestedField(int apiCollectionId, String urlVal, String method) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("url", urlVal);
        obj.put("methodVal", method);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateLastTestedField", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateLastTestedField", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateLastTestedField" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    @Override
    public void bulkUpdateLastTestedField(Map<ApiInfo.ApiInfoKey, Integer> testedApisMap) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        Map<String, Integer> testedApisMapObj = new HashMap<>();
        for (Map.Entry<ApiInfo.ApiInfoKey, Integer> entry : testedApisMap.entrySet()) {
            testedApisMapObj.put(entry.getKey().toString(), entry.getValue());
        }
        obj.put("testedApisMap", testedApisMapObj);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/bulkUpdateLastTestedField", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in bulkUpdateLastTestedField", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in bulkUpdateLastTestedField: " + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void insertTestingRunResults(TestingRunResult testingRunResult) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResult", testingRunResult);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertTestingRunResults", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response == null) {
                loggerMaker.errorAndAddToDb("null response (all retries failed) in insertTestingRunResults", LoggerMaker.LogDb.TESTING);
                return;
            }
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertTestingRunResults: status=" + response.getStatusCode() + " body=" + responsePayload, LoggerMaker.LogDb.TESTING);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertTestingRunResults" + e, LoggerMaker.LogDb.TESTING);
            return;
        }
    }

    public void bulkRecordTestingRunResults(List<TestingRunResult> testingRunResults, List<String> rerunDeleteIds, boolean doNotMarkIssuesAsFixed) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunResultsForRecord", testingRunResults);
        obj.put("rerunDeleteIds", rerunDeleteIds);
        obj.put("doNotMarkIssuesAsFixed", doNotMarkIssuesAsFixed);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/bulkRecordTestingRunResults", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response == null) {
                loggerMaker.errorAndAddToDb("null response (all retries failed) in bulkRecordTestingRunResults", LoggerMaker.LogDb.TESTING);
                return;
            }
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in bulkRecordTestingRunResults: status=" + response.getStatusCode() + " body=" + responsePayload, LoggerMaker.LogDb.TESTING);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in bulkRecordTestingRunResults" + e, LoggerMaker.LogDb.TESTING);
            return;
        }
    }

    public void updateTotalApiCountInTestSummary(String summaryId, int totalApiCount) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("totalApiCount", totalApiCount);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTotalApiCountInTestSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTotalApiCountInTestSummary", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTotalApiCountInTestSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public TestingRunResultSummary updateMetadataInSummary(String summaryId, Map<String, String> metadata) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("metadata", metadata);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateMetadataInSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateMetadataInSummary", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj = BasicDBObject.parse(responsePayload);
            return gson.fromJson(payloadObj.get("trrs").toString(), TestingRunResultSummary.class);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateMetadataInSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public void insertActivity(int count) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("count", count);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertActivity", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertActivity", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertActivity" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    private  TestingRunResultSummary getUpdatedSummaryAfterCount(String summaryId, Map<String, Integer> totalCountIssues, String operator){
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("totalCountIssues", totalCountIssues);
        if(operator != null && !operator.isEmpty()){
            obj.put("operator", operator);
        }
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateIssueCountInSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateIssueCountInSummary", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateIssueCountInSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public TestingRunResultSummary updateIssueCountInSummary(String summaryId, Map<String, Integer> totalCountIssues, String operator) {
        return getUpdatedSummaryAfterCount(summaryId, totalCountIssues, operator);
    }

    public TestingRunResultSummary updateIssueCountInSummary(String summaryId, Map<String, Integer> totalCountIssues) {
        return getUpdatedSummaryAfterCount(summaryId, totalCountIssues, null);
    }

    public TestingRunResultSummary updateIssueCountAndStateInSummary(String summaryId, Map<String, Integer> totalCountIssues, String state) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("state", state);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateIssueCountAndStateInSummary", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateIssueCountAndStateInSummary", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateIssueCountAndStateInSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<TestingRunResult> fetchLatestTestingRunResultBySummaryId(String summaryId, int limit, int skip) {
        Map<String, List<String>> headers = buildHeaders();
        List<TestingRunResult> testingRunResultList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("summaryId", summaryId);
        obj.put("limit", limit);
        obj.put("skip", skip);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchLatestTestingRunResultBySummaryId", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchLatestTestingRunResultBySummaryId", LoggerMaker.LogDb.RUNTIME);
                return testingRunResultList;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList testingRunResults = (BasicDBList) payloadObj.get("testingRunResults");
                for (Object testingRunResult: testingRunResults) {
                    BasicDBObject obj2 = (BasicDBObject) testingRunResult;
                    TestingRunResult temp = new TestingRunResult();
                    obj2.get("testResults");
                    testingRunResultList.add(objectMapper.readValue(obj2.toJson(), TestingRunResult.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb(e, "error extracting response in fetchLatestTestingRunResultBySummaryId " + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchLatestTestingRunResultBySummaryId" + e, LoggerMaker.LogDb.RUNTIME);
            return testingRunResultList;
        }
        return testingRunResultList;
    }

    public List<TestRoles> fetchTestRoles() {
        Map<String, List<String>> headers = buildHeaders();
        List<TestRoles> roleList = new ArrayList<>();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchTestRoles", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchTestRoles", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {
                Document respDoc = Document.parse(responsePayload);
                List<Document> roleDocs = (List<Document>) respDoc.get("testRoles");
                for (Document roleDoc: roleDocs) {
                    roleList.add(parseTestRole(roleDoc));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchTestRoles" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchTestRoles" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return roleList;
    }

    public boolean updateCopilotRefreshToken(String roleId, String newRefreshToken) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("roleId", roleId);
        obj.put("newRefreshToken", newRefreshToken);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateCopilotRefreshToken", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateCopilotRefreshToken", LoggerMaker.LogDb.RUNTIME);
                return false;
            }
            return true;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateCopilotRefreshToken " + e, LoggerMaker.LogDb.RUNTIME);
            return false;
        }
    }

    public List<SampleData> fetchSampleData(Set<Integer> apiCollectionIds, int skip) {
        Map<String, List<String>> headers = buildHeaders();
        List<SampleData> sampleDataList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionIdsSet", apiCollectionIds);
        obj.put("skip", skip);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchSampleData", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchSampleData", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList sampleDatas = (BasicDBList) payloadObj.get("sampleDatas");
                for (Object sampleData: sampleDatas) {
                    BasicDBObject obj2 = (BasicDBObject) sampleData;
                    sampleDataList.add(objectMapper.readValue(obj2.toJson(), SampleData.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchSampleData " + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchSampleData" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return sampleDataList;
    }

    public TestRoles fetchTestRole(String key) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("key", key);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchTestRole", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchTestRole", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {
                Document doc = Document.parse(responsePayload);
                Document testRole = (Document) doc.get("testRole");
                TestRoles res = parseTestRole(testRole);
                return res;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchTestRole" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public TestRoles parseTestRole(Document testRole) {
        Codec<TestRoles> testRoleCodec = codecRegistry.get(TestRoles.class);
        List<Document> authWithCondList = (List<Document>) testRole.get("authWithCondList");
        for (int i = 0; i < authWithCondList.size(); i++) {
            Document authWithCond = (Document) authWithCondList.get(i);
            Document authMechanism = (Document) authWithCond.get("authMechanism");
            authMechanism.put("_t", "com.akto.dto.testing.AuthMechanism");
            String type = authMechanism.getString("type");
            List<Document> authParams = (List<Document>) authMechanism.get("authParams");
            for (Document authParam: authParams) {
                switch (type) {
                    case "HardCoded":
                    case "HARDCODED":
                        authParam.put("_t", "com.akto.dto.testing.HardcodedAuthParam");
                        break;
                    case "LOGIN_REQUEST":
                        authParam.put("_t", "com.akto.dto.testing.LoginRequestAuthParam");
                        break;
                    case "TLS_AUTH":
                        authParam.put("_t", "com.akto.dto.testing.TLSAuthParam");
                        break;
                    case "DIGEST_AUTH":
                        authParam.put("_t", "com.akto.dto.testing.DigestAuthParam");
                        break;
                    case "COPILOT_OAUTH":
                        authParam.put("_t", "com.akto.dto.testing.CopilotOAuthAuthParam");
                    default:
                        break;
                }
            }
        }
        Document defaultAuthMechanism = (Document) testRole.get("defaultAuthMechanism");
        if (defaultAuthMechanism != null) {
            defaultAuthMechanism.put("_t", "com.akto.dto.testing.HardcodedAuthParam");
            String type = defaultAuthMechanism.getString("type");
            List<Document> defaultAuthParams = (List<Document>) defaultAuthMechanism.get("authParams");
            for (Document defaultAuthParam: defaultAuthParams) {
                switch (type) {
                    case "HardCoded":
                    case "HARDCODED":
                        defaultAuthParam.put("_t", "com.akto.dto.testing.HardcodedAuthParam");
                        break;
                    case "LOGIN_REQUEST":
                        defaultAuthParam.put("_t", "com.akto.dto.testing.LoginRequestAuthParam");
                        break;
                    case "TLS_AUTH":
                        defaultAuthParam.put("_t", "com.akto.dto.testing.TLSAuthParam");
                        break;
                    case "DIGEST_AUTH":
                        defaultAuthParam.put("_t", "com.akto.dto.testing.DigestAuthParam");
                        break;
                    case "COPILOT_OAUTH":
                        defaultAuthParam.put("_t", "com.akto.dto.testing.CopilotOAuthAuthParam");
                    default:
                        break;
                }
            }
        }
        testRole.put("endpointLogicalGroupId", new ObjectId(testRole.getString("endpointLogicalGroupIdHexId")));
        TestRoles res = decode(testRoleCodec, testRole);
        return res;
    }
    
    public TestRoles fetchTestRolesforId(String roleId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("roleId", roleId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchTestRolesforId", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchTestRolesforId", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {
                Document doc = Document.parse(responsePayload);
                Document testRole = (Document) doc.get("testRole");
                TestRoles res = parseTestRole(testRole);
                return res;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchTestRolesforId" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public Tokens fetchToken(String organizationId, int accountId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("organizationId", organizationId);
        obj.put("accountId", accountId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchToken", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchToken", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject token = (BasicDBObject) payloadObj.get("token");
                return objectMapper.readValue(token.toJson(), Tokens.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchToken" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<ApiCollection> findApiCollections(List<String> apiCollectionNames) {
        Map<String, List<String>> headers = buildHeaders();
        List<ApiCollection> collectionList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionNames", apiCollectionNames);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findApiCollections", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findApiCollections", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList apiCollections = (BasicDBList) payloadObj.get("apiCollections");
                for (Object apiCollection: apiCollections) {
                    BasicDBObject obj2 = (BasicDBObject) apiCollection;
                    obj2.remove("displayName");
                    obj2.remove("urlsCount");
                    obj2.remove("envType");
                    collectionList.add(objectMapper.readValue(obj2.toJson(), ApiCollection.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in findApiCollections" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findApiCollections" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return collectionList;
    }

    public boolean apiInfoExists(List<Integer> apiCollectionIds, List<String> urls) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionIds", apiCollectionIds);
        obj.put("urls", urls);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/apiInfoExists", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in apiInfoExists", LoggerMaker.LogDb.RUNTIME);
                return false;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                Boolean exists = (Boolean) payloadObj.get("exists");
                return exists;
            } catch(Exception e) {
                return false;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in apiInfoExists" + e, LoggerMaker.LogDb.RUNTIME);
            return false;
        }
    }

    public ApiCollection findApiCollectionByName(String apiCollectionName) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionName", apiCollectionName);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findApiCollectionByName", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findApiCollectionByName", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject apiCollection = (BasicDBObject) payloadObj.get("apiCollection");
                apiCollection.remove("displayName");
                apiCollection.remove("urlsCount");
                apiCollection.remove("envType");
                return objectMapper.readValue(apiCollection.toJson(), ApiCollection.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findApiCollectionByName" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public void insertApiCollection(int apiCollectionId, String apiCollectionName) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("apiCollectionName", apiCollectionName);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertApiCollection", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertApiCollection", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertApiCollection" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void createCollectionForServiceTag(int id, String serviceTagValue, List<String> hostNames, List<CollectionTags> tags, String hostName, String accessType, boolean isLatestRagDetection) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("colId", id);
        obj.put("serviceTagValue", serviceTagValue);
        obj.put("hostNames", hostNames);
        obj.put("tagsList", tags);
        obj.put("hostName", hostName);
        obj.put("accessType", accessType);
        obj.put("isLatestRagDetection", isLatestRagDetection);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/createCollectionForServiceTag", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in createCollectionForServiceTag", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in createCollectionForServiceTag" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public void addHostNameToServiceTagCollection(int collectionId, String hostName) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("colId", collectionId);
        obj.put("hostName", hostName);
        String objString = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/addHostNameToServiceTagCollection", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in addHostNameToServiceTagCollection", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in addHostNameToServiceTagCollection" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public List<TestingRunIssues> fetchIssuesByIds(Set<TestingIssuesId> issuesIds) {
        Map<String, List<String>> headers = buildHeaders();
        List<TestingRunIssues> issueList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        BasicDBList list = new BasicDBList();
        for(TestingIssuesId id: issuesIds){
            BasicDBObject temp = new BasicDBObject();
            BasicDBObject temp2 = new BasicDBObject();
            ApiInfoKey key = id.getApiInfoKey();
            temp2.put(ApiInfoKey.API_COLLECTION_ID, key.getApiCollectionId());
            temp2.put(ApiInfoKey.METHOD, key.getMethod().name());
            temp2.put(ApiInfoKey.URL, key.getUrl());
            temp.put(TestingIssuesId.API_KEY_INFO, temp2);
            temp.put(TestingIssuesId.TEST_SUB_CATEGORY, id.getTestSubCategory());
            temp.put(TestingIssuesId.TEST_ERROR_SOURCE, id.getTestErrorSource().name());
            list.add(temp);
        }
        obj.put("issuesIds", list);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchIssuesByIds", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchIssuesByIds", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList testingRunIssues = (BasicDBList) payloadObj.get("testingRunIssues");
                for (Object testingRunIssue: testingRunIssues) {
                    BasicDBObject obj2 = (BasicDBObject) testingRunIssue;
                    issueList.add(objectMapper.readValue(obj2.toJson(), TestingRunIssues.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchIssuesByIds" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchIssuesByIds" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return issueList;
    }
    
    public List<SingleTypeInfo> findStiByParam(int apiCollectionId, String param) {
        Map<String, List<String>> headers = buildHeaders();
        List<SingleTypeInfo> stiList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("param", param);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findStiByParam", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findStiByParam", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList stis = (BasicDBList) payloadObj.get("stis");
                for (Object sti: stis) {
                    BasicDBObject obj2 = (BasicDBObject) sti;
                    stiList.add(objectMapper.readValue(obj2.toJson(), SingleTypeInfo.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in findStiByParam" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findStiByParam" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return stiList;
    }

    public SingleTypeInfo findSti(int apiCollectionId, String urlVal, URLMethods.Method method) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("url", urlVal);
        obj.put("method", method.name());
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findSti", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findSti", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject stiObj = (BasicDBObject) payloadObj.get("sti");
                stiObj.put("id", stiObj.get("strId"));
                BasicDBObject subType = (BasicDBObject) stiObj.get("subType");
                stiObj.remove("subType");
                SingleTypeInfo s = objectMapper.readValue(stiObj.toJson(), SingleTypeInfo.class);
                s.setSubType(SingleTypeInfo.subTypeMap.get(subType.get("name")));
                return s;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findSti" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public AccessMatrixUrlToRole fetchAccessMatrixUrlToRole(ApiInfo.ApiInfoKey apiInfoKey) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        BasicDBObject obj2 = new BasicDBObject();
        obj2.put("apiCollectionId", apiInfoKey.getApiCollectionId());
        obj2.put("url", apiInfoKey.getUrl());
        obj2.put("method", apiInfoKey.getMethod().name());
        obj.put("apiInfoKey", obj2);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchAccessMatrixUrlToRole", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchAccessMatrixUrlToRole", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject accessMatrixUrlToRole = (BasicDBObject) payloadObj.get("accessMatrixUrlToRole");
                return objectMapper.readValue(accessMatrixUrlToRole.toJson(), AccessMatrixUrlToRole.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAccessMatrixUrlToRole" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public ApiInfo fetchApiInfo(ApiInfo.ApiInfoKey apiInfoKey) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();

        BasicDBObject temp2 = new BasicDBObject();
        ApiInfoKey key = apiInfoKey;
        temp2.put(ApiInfoKey.API_COLLECTION_ID, key.getApiCollectionId());
        temp2.put(ApiInfoKey.METHOD, key.getMethod().name());
        temp2.put(ApiInfoKey.URL, key.getUrl());

        obj.put("apiInfoKey", temp2);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchApiInfo", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchApiInfo", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject apiInfo = (BasicDBObject) payloadObj.get("apiInfo");
                return objectMapper.readValue(apiInfo.toJson(), ApiInfo.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchApiInfo" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public SampleData fetchSampleDataById(int apiCollectionId, String urlVal, URLMethods.Method method) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("url", urlVal);
        obj.put("method", method.name());
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchSampleDataById", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchSampleDataById", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject sampleData = (BasicDBObject) payloadObj.get("sampleData");
                return objectMapper.readValue(sampleData.toJson(), SampleData.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchSampleDataById" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public SingleTypeInfo findStiWithUrlParamFilters(int apiCollectionId, String urlVal, String method, int responseCode, boolean isHeader, String param, boolean isUrlParam) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("url", urlVal);
        obj.put("methodVal", method);
        obj.put("responseCode", responseCode);
        obj.put("isHeader", isHeader);
        obj.put("param", param);
        obj.put("isUrlParam", isUrlParam);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findStiWithUrlParamFilters", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findStiWithUrlParamFilters", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject stiObj = (BasicDBObject) payloadObj.get("sti");
                stiObj.put("id", stiObj.get("strId"));
                BasicDBObject subType = (BasicDBObject) stiObj.get("subType");
                stiObj.remove("subType");
                SingleTypeInfo s = objectMapper.readValue(stiObj.toJson(), SingleTypeInfo.class);
                s.setSubType(SingleTypeInfo.subTypeMap.get(subType.get("name")));
                return s;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findStiWithUrlParamFilters" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<TestRoles> fetchTestRolesForRoleName(String roleFromTask) {
        Map<String, List<String>> headers = buildHeaders();
        List<TestRoles> roleList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("roleFromTask", roleFromTask);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchTestRolesForRoleName", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchTestRolesForRoleName", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {
                Document respDoc = Document.parse(responsePayload);
                List<Document> roleDocs = (List<Document>) respDoc.get("testRoles");
                for (Document roleDoc: roleDocs) {
                    roleList.add(parseTestRole(roleDoc));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchTestRolesForRoleName" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchTestRolesForRoleName" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return roleList;
    }

    public List<AccessMatrixTaskInfo> fetchPendingAccessMatrixInfo(int ts) {
        Map<String, List<String>> headers = buildHeaders();
        List<AccessMatrixTaskInfo> infoList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("ts", ts);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchPendingAccessMatrixInfo", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchPendingAccessMatrixInfo", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList accessMatrixTaskInfos = (BasicDBList) payloadObj.get("accessMatrixTaskInfos");
                for (Object accessMatrixTaskInfo: accessMatrixTaskInfos) {
                    BasicDBObject obj2 = (BasicDBObject) accessMatrixTaskInfo;
                    infoList.add(objectMapper.readValue(obj2.toJson(), AccessMatrixTaskInfo.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchPendingAccessMatrixInfo" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchPendingAccessMatrixInfo" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return infoList;
    }

    public void updateAccessMatrixInfo(String taskId, int frequencyInSeconds) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("taskId", taskId);
        obj.put("frequencyInSeconds", frequencyInSeconds);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateAccessMatrixInfo", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateAccessMatrixInfo", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateAccessMatrixInfo" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public EndpointLogicalGroup fetchEndpointLogicalGroup(String logicalGroupName) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("logicalGroupName", logicalGroupName);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchEndpointLogicalGroup", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchEndpointLogicalGroup", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {
                return decodeEndpointLogicalGroup(responsePayload);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchEndpointLogicalGroup" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public EndpointLogicalGroup fetchEndpointLogicalGroupById(String endpointLogicalGroupId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("endpointLogicalGroupId", endpointLogicalGroupId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchEndpointLogicalGroupById", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchEndpointLogicalGroupById", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            try {
                return decodeEndpointLogicalGroup(responsePayload);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchEndpointLogicalGroupById" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    private EndpointLogicalGroup decodeEndpointLogicalGroup(String responsePayload){
        Document doc = Document.parse(responsePayload);
        Document endpointLogicalGroup = (Document) doc.get("endpointLogicalGroup");
        Codec<EndpointLogicalGroup> codec = codecRegistry.get(EndpointLogicalGroup.class);
        String type = ((Document) endpointLogicalGroup.get("testingEndpoints")).getString("type");
        switch (type) {
            case "CUSTOM":
                ((Document) endpointLogicalGroup.get("testingEndpoints")).put("_t", "com.akto.dto.testing.CustomTestingEndpoints");
                break;
            case "COLLECTION_WISE":
                ((Document) endpointLogicalGroup.get("testingEndpoints")).put("_t", "com.akto.dto.testing.CollectionWiseTestingEndpoints");
                break;
            case "WORKFLOW":
                ((Document) endpointLogicalGroup.get("testingEndpoints")).put("_t", "com.akto.dto.testing.WorkflowTestingEndpoints");
                break;
            case "ALL":
                ((Document) endpointLogicalGroup.get("testingEndpoints")).put("_t", "com.akto.dto.testing.AllTestingEndpoints");
                break;
            case "LOGICAL_GROUP":
                ((Document) endpointLogicalGroup.get("testingEndpoints")).put("_t", "com.akto.dto.testing.LogicalGroupTestingEndpoint");
                break;
            default:
                break;
        }
        endpointLogicalGroup.put("id", null);
        Document cond = (Document) ((Document) endpointLogicalGroup.get("testingEndpoints")).get("orConditions");
        if (cond != null) {
            cond.put("_t", "com.akto.dto.data_types.Conditions");
            List<Document> predicateList = (List) cond.get("predicates");
            for (Document predicate: predicateList) {
                String predType = (String) predicate.get("type");
                switch (predType) {
                    case "REGEX":
                        predicate.put("_t", "com.akto.dto.data_types.RegexPredicate");
                        break;
                    case "STARTS_WITH":
                        predicate.put("_t", "com.akto.dto.data_types.StartsWithPredicate");
                        break;
                    case "ENDS_WITH":
                        predicate.put("_t", "com.akto.dto.data_types.ENDSWithPredicate");
                        break;
                    case "IS_NUMBER":
                        predicate.put("_t", "com.akto.dto.data_types.IsNumberWithPredicate");
                        break;
                    case "EQUALS_TO":
                        predicate.put("_t", "com.akto.dto.data_types.EqualsToWithPredicate");
                        break;
                    case "CONTAINS":
                        predicate.put("_t", "com.akto.dto.data_types.ContainsPredicate");
                        break;
                    case "BELONGS_TO":
                        predicate.put("_t", "com.akto.dto.data_types.BelongsToPredicate");
                        break;
                    case "NOT_BELONGS_TO":
                        predicate.put("_t", "com.akto.dto.data_types.NotBelongsToPredicate");
                        break;
                    default:
                        break;
                }
            }
        }

        cond = (Document) ((Document) endpointLogicalGroup.get("testingEndpoints")).get("andConditions");
        if (cond != null) {
            cond.put("_t", "com.akto.dto.data_types.Conditions");
            List<Document> predicateList = (List) cond.get("predicates");
            for (Document predicate: predicateList) {
                String predType = (String) predicate.get("type");
                switch (predType) {
                    case "REGEX":
                        predicate.put("_t", "com.akto.dto.data_types.RegexPredicate");
                        break;
                    case "STARTS_WITH":
                        predicate.put("_t", "com.akto.dto.data_types.StartsWithPredicate");
                        break;
                    case "ENDS_WITH":
                        predicate.put("_t", "com.akto.dto.data_types.ENDSWithPredicate");
                        break;
                    case "IS_NUMBER":
                        predicate.put("_t", "com.akto.dto.data_types.IsNumberWithPredicate");
                        break;
                    case "EQUALS_TO":
                        predicate.put("_t", "com.akto.dto.data_types.EqualsToWithPredicate");
                        break;
                    case "CONTAINS":
                        predicate.put("_t", "com.akto.dto.data_types.ContainsPredicate");
                        break;
                    case "BELONGS_TO":
                        predicate.put("_t", "com.akto.dto.data_types.BelongsToPredicate");
                        break;
                    case "NOT_BELONGS_TO":
                        predicate.put("_t", "com.akto.dto.data_types.NotBelongsToPredicate");
                        break;
                    default:
                        break;
                }
            }
        }

        EndpointLogicalGroup res = decode(codec, endpointLogicalGroup);
        return res;
    }

    public void updateAccessMatrixUrlToRoles(ApiInfo.ApiInfoKey apiInfoKey, List<String> ret) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        BasicDBObject obj2 = new BasicDBObject();
        obj2.put("apiCollectionId", apiInfoKey.getApiCollectionId());
        obj2.put("url", apiInfoKey.getUrl());
        obj2.put("method", apiInfoKey.getMethod().name());
        obj.put("apiInfoKey", obj2);
        obj.put("ret", ret);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateAccessMatrixUrlToRoles", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateAccessMatrixUrlToRoles", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateAccessMatrixUrlToRoles" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public List<SingleTypeInfo> fetchMatchParamSti(int apiCollectionId, String param) {
        Map<String, List<String>> headers = buildHeaders();
        List<SingleTypeInfo> stiList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("param", param);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchMatchParamSti", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchMatchParamSti", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList stis = (BasicDBList) payloadObj.get("stis");
                for (Object sti: stis) {
                    BasicDBObject obj2 = (BasicDBObject) sti;
                    stiList.add(objectMapper.readValue(obj2.toJson(), SingleTypeInfo.class));
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchMatchParamSti" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchMatchParamSti" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return stiList;
    }

    public DataControlSettings fetchDataControlSettings(String prevResult, String prevCommand) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject("dataControlSettings", new BasicDBObject("postgresResult", prevResult).append("oldPostgresCommand", prevCommand));

        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchDataControlSettings", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchDataControlSettings", LoggerMaker.LogDb.RUNTIME);
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject dataControlSettings = (BasicDBObject) payloadObj.get("dataControlSettings");
                if (dataControlSettings == null) return null;
                return objectMapper.readValue(dataControlSettings.toJson(), DataControlSettings.class);
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchDataControlSettings" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchDataControlSettings" + e, LoggerMaker.LogDb.RUNTIME);
        }

        return null;
    }

    public SampleData fetchSampleDataByIdMethod(int apiCollectionId, String urlVal, String method) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("url", urlVal);
        obj.put("methodVal", method);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchSampleDataByIdMethod", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchSampleDataByIdMethod", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject sampleData = (BasicDBObject) payloadObj.get("sampleData");
                return objectMapper.readValue(sampleData.toJson(), SampleData.class);
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchSampleDataByIdMethod" + e, LoggerMaker.LogDb.RUNTIME);

                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchSampleDataByIdMethod" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public void modifyHybridTestingSetting(boolean hybridTestingEnabled) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("hybridTestingEnabled", hybridTestingEnabled);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/modifyTestingSetting", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in modifyTestingSetting", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in modifyTestingSetting" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void insertTestingLog(Log log) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        BasicDBObject logObj = new BasicDBObject();
        logObj.put("key", log.getKey());
        logObj.put("log", log.getLog());
        logObj.put("timestamp", log.getTimestamp());
        if (log.getActivityId() != null) {
            logObj.put("activityId", log.getActivityId());
        }
        if (log.getActivityType() != null) {
            logObj.put("activityType", log.getActivityType().name());
        }
        obj.put("log", logObj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertTestingLog", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.info("non 2xx response in insertTestingLog");
                return;
            }
        } catch (Exception e) {
            loggerMaker.error("error in insertTestingLog " + e);
            return;
        }
    }

    public void insertAgenticTestingLog(Log log) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        BasicDBObject logObj = new BasicDBObject();
        logObj.put("key", log.getKey());
        logObj.put("log", log.getLog());
        logObj.put("timestamp", log.getTimestamp());
        obj.put("log", logObj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertAgenticTestingLog", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.info("non 2xx response in insertAgenticTestingLog");
                return;
            }
        } catch (Exception e) {
            loggerMaker.error("error in insertAgenticTestingLog " + e);
            return;
        }
    }

    public void bulkWriteDependencyNodes(List<DependencyNode> dependencyNodeList) {
        BasicDBObject obj = new BasicDBObject();
        obj.put("dependencyNodeList", dependencyNodeList);

        String objString = gson.toJson(obj);

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/bulkWriteDependencyNodes", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in bulkWriteDependencyNodes", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in bulkWriteDependencyNodes" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public boolean bulkIncSensitiveDataCounts(String idempotencyKey, List<SensitiveDataCount> increments) {
        // The body, key included, is built once: backoff retries resend it unchanged, so the
        // abstractor can recognise a retry of a request it already applied.
        BasicDBObject obj = new BasicDBObject();
        obj.put("idempotencyKey", idempotencyKey);
        obj.put("sensitiveDataCounts", increments);

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/bulkIncSensitiveDataCounts", "", "POST", gson.toJson(obj), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in bulkIncSensitiveDataCounts: " + response.getStatusCode(), LoggerMaker.LogDb.RUNTIME);
                return false;
            }
            return true;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in bulkIncSensitiveDataCounts " + e, LoggerMaker.LogDb.RUNTIME);
            return false;
        }
    }

    public static Map<String, List<String>> buildHeaders() {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put(AUTHORIZATION, Collections.singletonList(getAuthToken()));
        return headers;
    }

    public static final String AUTHORIZATION = "Authorization";

    static final long TOKEN_EXCHANGE_INITIAL_RETRY_DELAY_MS = 5_000L;
    static final long TOKEN_EXCHANGE_MAX_RETRY_DELAY_MS = 5 * 60_000L;

    private static volatile String exchangedAuthToken;
    private static volatile String pendingModuleType;
    // First attempt finished (whatever its outcome). Until then every caller waits for it, see ensureModuleTypeExchanged.
    private static volatile boolean firstExchangeDone = false;
    // Nothing left to try: either the exchange succeeded or the backend refused it in a way a retry will not change
    // (e.g. a legacy token that cannot be exchanged), so the raw token is kept for good.
    private static volatile boolean exchangeSettled = false;
    private static volatile long nextExchangeAttemptAtMs = 0;
    private static volatile long exchangeRetryDelayMs = TOKEN_EXCHANGE_INITIAL_RETRY_DELAY_MS;
    // Guards against two exchanges at once, and against re-entry from a logger that writes through this actor.
    private static final AtomicBoolean exchangeInFlight = new AtomicBoolean(false);
    private static final Object EXCHANGE_LOCK = new Object();

    // Test seams: the request that performs the exchange, and the clock used to schedule retries.
    interface TokenExchangeTransport {
        OriginalHttpResponse send(OriginalHttpRequest request) throws Exception;
    }
    static volatile TokenExchangeTransport tokenExchangeTransport = request ->
            ApiExecutor.sendRequestBackOff(request, true, null, false, null, ClientActor::isTransientExchangeStatus);
    static volatile LongSupplier exchangeClock = System::currentTimeMillis;

    enum ExchangeOutcome { EXCHANGED, REFUSED, TRANSIENT_FAILURE }

    // Called from Main's static init to record which scope this service should exchange for.
    // Deliberately NOT triggering the actual exchange here: fetchInstance()/ClientActor construction
    // can be forced arbitrarily early by unrelated static initializers (e.g. LoggerMaker itself calls
    // DataActorFactory.fetchInstance()), so anything hooked into construction time can run before
    // this is even set. Triggering lazily from getAuthToken() instead guarantees this has already
    // been set, since real API calls can't happen before Main's own static init completes.
    public static void setPendingModuleType(String moduleType) {
        pendingModuleType = moduleType;
    }

    public static String getAuthToken() {
        ensureModuleTypeExchanged();
        if (exchangedAuthToken != null) {
            return exchangedAuthToken;
        }
        return SecretUtils.readSecret("DATABASE_ABSTRACTOR_SERVICE_TOKEN");
    }

    private static void ensureModuleTypeExchanged() {
        String moduleType = pendingModuleType;
        if (moduleType == null || exchangeSettled) {
            return;
        }
        if (firstExchangeDone) {
            // A previous attempt failed for a reason that may pass (backend down, 5xx, timeout). One caller retries
            // once the backoff has elapsed; everyone else carries on with the token currently in use rather than
            // waiting on the network.
            if (exchangeClock.getAsLong() < nextExchangeAttemptAtMs || !exchangeInFlight.compareAndSet(false, true)) {
                return;
            }
            try {
                recordExchangeOutcome(tryExchangeToken(moduleType));
            } finally {
                exchangeInFlight.set(false);
            }
            return;
        }
        // Deliberately no unsynchronized fast-path for the first attempt: a second thread must not race ahead
        // with the still-unexchanged token while the first exchange is in flight. Every caller acquires this
        // lock, so a concurrent caller blocks until the first attempt has fully finished (success or failure).
        synchronized (EXCHANGE_LOCK) {
            if (firstExchangeDone || !exchangeInFlight.compareAndSet(false, true)) {
                return;
            }
            try {
                recordExchangeOutcome(tryExchangeToken(moduleType));
            } finally {
                firstExchangeDone = true;
                exchangeInFlight.set(false);
            }
        }
    }

    private static void recordExchangeOutcome(ExchangeOutcome outcome) {
        if (outcome != ExchangeOutcome.TRANSIENT_FAILURE) {
            exchangeSettled = true;
            return;
        }
        long delay = exchangeRetryDelayMs;
        nextExchangeAttemptAtMs = exchangeClock.getAsLong() + delay;
        exchangeRetryDelayMs = Math.min(delay * 2, TOKEN_EXCHANGE_MAX_RETRY_DELAY_MS);
        loggerMaker.warn("Token exchange for moduleType " + pendingModuleType + " will be retried in " + (delay / 1000) + "s");
    }

    // A 5xx, a timeout or a rate limit may pass, so the exchange is tried again later. Any other non-200 status is a
    // refusal that the same token would get again.
    static boolean isTransientExchangeStatus(int status) {
        return status >= 500 || status == 408 || status == 429;
    }

    // Trades the raw provisioned token for one scoped to moduleType, if the raw token supports it.
    // Any failure (legacy/unscoped token, network error, etc.) is swallowed and the raw token keeps being used as-is.
    public static void initModuleType(String moduleType) {
        tryExchangeToken(moduleType);
    }

    static ExchangeOutcome tryExchangeToken(String moduleType) {
        try {
            loggerMaker.warn("Attempting database abstractor token exchange for moduleType " + moduleType);
            Map<String, List<String>> headers = new HashMap<>();
            headers.put(AUTHORIZATION, Collections.singletonList(SecretUtils.readSecret("DATABASE_ABSTRACTOR_SERVICE_TOKEN")));

            BasicDBObject obj = new BasicDBObject();
            obj.put("moduleType", moduleType);

            OriginalHttpRequest request = new OriginalHttpRequest(url + "/exchangeToken", "", "POST", obj.toString(), headers, "");
            OriginalHttpResponse response = tokenExchangeTransport.send(request);
            if (response == null || response.getStatusCode() != 200 || response.getBody() == null) {
                loggerMaker.warn("Token exchange for moduleType " + moduleType + " not applied (status "
                        + (response == null ? "null" : response.getStatusCode()) + "); continuing with raw token");
                boolean transientFailure = response == null || isTransientExchangeStatus(response.getStatusCode());
                return transientFailure ? ExchangeOutcome.TRANSIENT_FAILURE : ExchangeOutcome.REFUSED;
            }

            String newToken = BasicDBObject.parse(response.getBody()).getString("token");
            if (newToken != null && !newToken.isEmpty()) {
                exchangedAuthToken = newToken;
                loggerMaker.warn("Database abstractor token exchanged successfully for moduleType " + moduleType);
                return ExchangeOutcome.EXCHANGED;
            }
            loggerMaker.warn("Token exchange for moduleType " + moduleType + " returned no token; continuing with raw token");
            return ExchangeOutcome.REFUSED;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error exchanging database abstractor token for moduleType " + moduleType + ": " + e, LoggerMaker.LogDb.RUNTIME);
            return ExchangeOutcome.TRANSIENT_FAILURE;
        }
    }

    // Tests only: forget every exchange made so far.
    static void resetTokenExchangeForTests() {
        synchronized (EXCHANGE_LOCK) {
            exchangedAuthToken = null;
            pendingModuleType = null;
            firstExchangeDone = false;
            exchangeSettled = false;
            nextExchangeAttemptAtMs = 0;
            exchangeRetryDelayMs = TOKEN_EXCHANGE_INITIAL_RETRY_DELAY_MS;
            exchangeInFlight.set(false);
        }
    }

    public static boolean checkAccount() {
        return checkAccount(Arrays.asList(1000000, 1752722331));
    }

    public static boolean checkAccount(List<Integer> allowedAccountIds) {
        try {
            String token = getAuthToken();
            DecodedJWT jwt = JWT.decode(token);
            String payload = jwt.getPayload();
            loggerMaker.warn("Token expires at " + (jwt.getExpiresAt()!=null ? jwt.getExpiresAt().getTime() : "never"));
            byte[] decodedBytes = Base64.getUrlDecoder().decode(payload);
            String decodedPayload = new String(decodedBytes);
            BasicDBObject basicDBObject = BasicDBObject.parse(decodedPayload);
            int accId = (int) basicDBObject.getInt("accountId");
            loggerMaker.warn("checkAccount accountId log " + accId);
            return allowedAccountIds.contains(accId);
        } catch (Exception e) {
            loggerMaker.error("checkAccount error" + e.getStackTrace());
        }
        return false;
    }

    public static boolean checkAccountHighTraffic() {
        return checkAccount(Arrays.asList(1718042191, 1736798101));
    }

    public List<ApiInfo.ApiInfoKey> fetchLatestEndpointsForTesting(int startTimestamp, int endTimestamp, int apiCollectionId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        List<ApiInfo.ApiInfoKey> respList = new ArrayList<>();

        obj.put("startTimestamp", startTimestamp);
        obj.put("endTimestamp", endTimestamp);
        obj.put("apiCollectionId", apiCollectionId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchLatestEndpointsForTesting", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchLatestEndpointsForTesting", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList newEps = (BasicDBList) payloadObj.get("newEps");
                for (Object endpoint: newEps) {
                    BasicDBObject epObj = (BasicDBObject) endpoint;
                    ApiInfo.ApiInfoKey s = objectMapper.readValue(epObj.toJson(), ApiInfo.ApiInfoKey.class);
                    respList.add(s);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchLatestEndpointsForTesting" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchLatestEndpointsForTesting" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return respList;
    }

    public List<YamlTemplate> fetchActiveAdvancedFilters(){
        Map<String, List<String>> headers = buildHeaders();

        List<YamlTemplate> respList = new ArrayList<>();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchActiveAdvancedFilters", "", "POST", "", headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchActiveAdvancedFilters", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;

            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList newTemplates = (BasicDBList) payloadObj.get("activeAdvancedFilters");
                for (Object template: newTemplates) {
                    BasicDBObject templateObject = (BasicDBObject) template;
                    YamlTemplate yamlTemplate = objectMapper.readValue(templateObject.toJson(), YamlTemplate.class);
                    respList.add(yamlTemplate);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchActiveAdvancedFilters" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetching filter yaml templates" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return respList;
    }

    public Set<MergedUrls> fetchMergedUrls() {
        Map<String, List<String>> headers = buildHeaders();

        List<MergedUrls> respList = new ArrayList<>();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchMergedUrls", "", "POST", "", headers, "");

        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchMergedUrls", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;

            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList newUrls = (BasicDBList) payloadObj.get("mergedUrls");
                for (Object url: newUrls) {
                    BasicDBObject urlObj = (BasicDBObject) url;
                    MergedUrls mergedUrl = objectMapper.readValue(urlObj.toJson(), MergedUrls.class);
                    respList.add(mergedUrl);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchMergedUrls" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetching merged urls: " + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }

        return new HashSet<>(respList);
    }
    

    public List<TestingRunResultSummary> fetchStatusOfTests() {
        Map<String, List<String>> headers = buildHeaders();
        List<TestingRunResultSummary> result = new ArrayList<>();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchStatusOfTests", "", "GET", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchStatusOfTests", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList tests = (BasicDBList) payloadObj.get("currentlyRunningTests");
                for (Object test: tests) {
                    BasicDBObject obj = (BasicDBObject) test;
                    obj.remove("id");
                    obj.remove("testingRunId");
                    TestingRunResultSummary res = objectMapper.readValue(obj.toJson(), TestingRunResultSummary.class);
                    res.setId(new ObjectId(obj.getString("hexId")));
                    res.setTestingRunId(new ObjectId(obj.getString("testingRunHexId")));
                    result.add(res);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchStatusOfTests" + e, LoggerMaker.LogDb.RUNTIME);
            }

            return result;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchStatusOfTests" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<BasicDBObject> fetchEndpointsInCollectionUsingHost(int apiCollectionId, int skip, int deltaPeriodValue) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("skip", skip);
        obj.put("deltaPeriodValue", deltaPeriodValue);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchEndpointsInCollectionUsingHost", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchEndpointsInCollectionUsingHost", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                return (List<BasicDBObject>) payloadObj.get("apiInfoList");
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchEndpointsInCollectionUsingHost" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public OtpTestData fetchOtpTestData(String uuid, int curTime) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("uuid", uuid);
        obj.put("currTime", curTime);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchOtpTestData", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchOtpTestData", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject otpTestDataObj = (BasicDBObject) payloadObj.get("otpTestData");
                OtpTestData otpTestData = objectMapper.readValue(otpTestDataObj.toJson(), OtpTestData.class);
                return otpTestData;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchOtpTestData" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public RecordedLoginFlowInput fetchRecordedLoginFlowInput() {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchRecordedLoginFlowInput", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchRecordedLoginFlowInput", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject recordedLoginFlowInputObj = (BasicDBObject) payloadObj.get("recordedLoginFlowInput");
                RecordedLoginFlowInput recordedLoginFlowInput = objectMapper.readValue(recordedLoginFlowInputObj.toJson(), RecordedLoginFlowInput.class);
                return recordedLoginFlowInput;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchRecordedLoginFlowInput" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public LoginFlowStepsData fetchLoginFlowStepsData(int userId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("userId", userId);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchLoginFlowStepsData", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchLoginFlowStepsData", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject loginFlowStepsDataObj = (BasicDBObject) payloadObj.get("loginFlowStepsData");
                LoginFlowStepsData loginFlowStepsData = objectMapper.readValue(loginFlowStepsDataObj.toJson(), LoginFlowStepsData.class);
                return loginFlowStepsData;
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchLoginFlowStepsData" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public void updateLoginFlowStepsData(int userId, Map<String, Object> valuesMap) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("userId", userId);
        obj.put("valuesMap", valuesMap);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateLoginFlowStepsData", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateLoginFlowStepsData", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateLoginFlowStepsData" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void persistRecordedLoginFlowScreenshots(String roleName, int userId, List<String> screenshotsBase64) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("recordedLoginScreenshotRoleName", roleName);
        obj.put("userId", userId);
        obj.put("recordedLoginFlowScreenshotsBase64", screenshotsBase64);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/persistRecordedLoginFlowScreenshots", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in persistRecordedLoginFlowScreenshots", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in persistRecordedLoginFlowScreenshots" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public Node fetchDependencyFlowNodesByApiInfoKey(int apiCollectionId, String urlVar, String method) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("url", urlVar);
        obj.put("methodVal", method);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchDependencyFlowNodesByApiInfoKey", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchDependencyFlowNodesByApiInfoKey", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject data = (BasicDBObject) payloadObj.get("node");
                return objectMapper.readValue(data.toJson(), Node.class);
            } catch(Exception e) {
                return null;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchDependencyFlowNodesByApiInfoKey" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    public List<SampleData> fetchSampleDataForEndpoints(List<ApiInfo.ApiInfoKey> endpoints) {
        Map<String, List<String>> headers = buildHeaders();
        List<SampleData> sampleDataList = new ArrayList<>();
        BasicDBObject obj = new BasicDBObject();
        BasicDBList list = new BasicDBList();
        for (ApiInfoKey apiInfoKey : endpoints) {
            BasicDBObject obj2 = new BasicDBObject();
            obj2.put("apiCollectionId", apiInfoKey.getApiCollectionId());
            obj2.put("url", apiInfoKey.getUrl());
            obj2.put("method", apiInfoKey.getMethod().name());
            list.add(obj2);
        }
        obj.put("endpoints", list);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchSampleDataForEndpoints", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchSampleDataForEndpoints", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList sampleDatas = (BasicDBList) payloadObj.get("sampleDatas");
                for (Object sampleData: sampleDatas) {
                    BasicDBObject obj2 = (BasicDBObject) sampleData;
                    sampleDataList.add(objectMapper.readValue(obj2.toJson(), SampleData.class));
                }
            } catch(Exception e) {
                return sampleDataList;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchSampleDataForEndpoints" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return sampleDataList;
    }

    public List<Node> fetchNodesForCollectionIds(List<Integer> apiCollectionsIds, boolean removeZeroLevel, int skip) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionIds", apiCollectionsIds);
        obj.put("removeZeroLevel", removeZeroLevel);
        obj.put("skip", skip);
        List<Node> nodeList = new ArrayList<>();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchNodesForCollectionIds", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchNodesForCollectionIds", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBList datas = (BasicDBList) payloadObj.get("nodes");
                for (Object data: datas) {
                    BasicDBObject obj2 = (BasicDBObject) data;
                    nodeList.add(objectMapper.readValue(obj2.toJson(), Node.class));
                }
            } catch(Exception e) {
                return nodeList;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchNodesForCollectionIds" + e, LoggerMaker.LogDb.RUNTIME);
        }
        return nodeList;
    }

    public long countTestingRunResultSummaries(String testingRunHexId, int sinceTimestamp, TestingRun.State state) {
        try {
            BasicDBObject obj = new BasicDBObject();
            obj.put("testingRunHexId", testingRunHexId);
            obj.put("sinceTimestamp", sinceTimestamp);
            obj.put("state", state.toString());
            Map<String, List<String>> headers = buildHeaders();
            OriginalHttpRequest request = new OriginalHttpRequest(url + "/countTestingRunResultSummaries", "", "POST",  obj.toString(), headers, "");
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in countTestingRunResultSummaries", LoggerMaker.LogDb.TESTING);
                return 0;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                int cnt = Integer.parseInt((String) payloadObj.get("count").toString());
                return Long.valueOf(cnt);
            } catch(Exception e) {
                return 0;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in countTestingRunResultSummaries" + e, LoggerMaker.LogDb.RUNTIME);
            return 0;
        }
    }

    public TestScript fetchTestScript(TestScript.Type type){
        BasicDBObject obj = new BasicDBObject();
        obj.put(PARAM_TEST_SCRIPT_TYPE, type != null ? type.name() : null);
        return requestTestScript("/fetchTestScript", obj);
    }

    public TestScript fetchTestScriptById(String id){
        BasicDBObject obj = new BasicDBObject();
        obj.put(PARAM_TEST_SCRIPT_ID, id);
        return requestTestScript("/fetchTestScriptById", obj);
    }

    /**
     * null when the database-abstractor has no such script (a normal outcome: most accounts have none);
     * throws when the script could not be read, so callers never cache a failure as "no script".
     */
    private TestScript requestTestScript(String path, BasicDBObject body) {
        OriginalHttpRequest request = new OriginalHttpRequest(url + path, "", "POST", body.toString(), buildHeaders(), "");
        OriginalHttpResponse response;
        try {
            response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
        } catch (Exception e) {
            throw new IllegalStateException("error calling " + path, e);
        }
        if (response == null || response.getStatusCode() != 200 || response.getBody() == null) {
            throw new IllegalStateException("invalid response from " + path + ": " + (response == null ? "null" : response.getStatusCode()));
        }
        try {
            BasicDBObject payloadObj = BasicDBObject.parse(response.getBody());
            BasicDBObject testScriptObj = (BasicDBObject) payloadObj.get("testScript");
            return testScriptObj == null ? null : objectMapper.readValue(testScriptObj.toJson(), TestScript.class);
        } catch (Exception e) {
            throw new IllegalStateException("error parsing response from " + path, e);
        }
    }

    public List<DependencyNode> findDependencyNodes(int apiCollectionId, String urlVar, String method, String reqMethod) {
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiCollectionId", apiCollectionId);
        obj.put("url", urlVar);
        obj.put("methodVal", method);
        obj.put("reqMethod", reqMethod);
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findDependencyNodes", "", "POST",  obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findDependencyNodes", LoggerMaker.LogDb.TESTING);
                return new ArrayList<>();
            }
            BasicDBObject payloadObj;
            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList dependencyNodesObj = (BasicDBList) payloadObj.get("dependencyNodes");
                List<DependencyNode> dependencyNodes = new ArrayList<>();
                for (Object nodeObj : dependencyNodesObj) {
                    BasicDBObject obj2 = (BasicDBObject) nodeObj;
                    dependencyNodes.add(objectMapper.readValue(obj2.toJson(), DependencyNode.class));
                }
                return dependencyNodes;
            } catch (Exception e) {
                return new ArrayList<>();
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findDependencyNodes" + e, LoggerMaker.LogDb.TESTING);
            return new ArrayList<>();
        }
    }

    public TestingRunResultSummary findLatestTestingRunResultSummary(String testingRunId) {
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunId", testingRunId);
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findLatestTestingRunResultSummary", "", "POST",  obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findLatestTestingRunResultSummary", LoggerMaker.LogDb.TESTING);
                return null;
            }
            return parseTestingRunResultSummaryFromResponsePayload(responsePayload);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findLatestTestingRunResultSummary" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
    }

    @Override
    public void scheduleAutoCreateTicketsJob(int accountId, JobParams params, JobExecutorType jobExecutorType) {
        Map<String, List<String>> headers = buildHeaders();

        int now = Context.now();
        Job job = new Job(accountId,
            ScheduleType.RUN_ONCE,
            JobStatus.SCHEDULED,
            params,
            jobExecutorType,
            now,
            0,
            0,
            0,
            now
        );

        String objString = gson.toJson(new BasicDBObject("job", job));
        loggerMaker.debug(objString);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertJob", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertJob", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertJob" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public List<String> findTestSubCategoriesByTestSuiteId(List<String> testSuiteId) {
        BasicDBObject obj = new BasicDBObject();
        obj.put("testSuiteId", testSuiteId);
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/findTestSubCategoriesByTestSuiteId", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in findTestSubCategoriesByTestSuiteId", LogDb.RUNTIME);
                return new ArrayList<>();
            }
            BasicDBObject payloadObj;
            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList testSubCategoriesObj = (BasicDBList) payloadObj.get("testSuiteTestSubCategories");
                List<String> testSubCategories = new ArrayList<>();
                for (Object nodeObj : testSubCategoriesObj) {
                    testSubCategories.add(String.valueOf(nodeObj));
                }
                return testSubCategories;
            } catch (Exception e) {
                return new ArrayList<>();
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in findTestSubCategoriesByTestSuiteId" + e, LoggerMaker.LogDb.RUNTIME);
            return new ArrayList<>();
        }
    }
    public TestingRunPlayground getCurrentTestingRunDetailsFromEditor(int timestamp){
        BasicDBObject obj = new BasicDBObject();
        obj.put("ts", timestamp);

        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchEditorTest", "", "POST",  obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchEditorTest", LoggerMaker.LogDb.TESTING);
                return null;
            }
            BasicDBObject payloadObj;
            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBObject testingRunPlaygroundObj = (BasicDBObject) payloadObj.getOrDefault("testingRunPlayground", null);
                if (testingRunPlaygroundObj == null) {
                    return null;
                }
                return objectMapper.readValue(testingRunPlaygroundObj.toJson(), TestingRunPlayground.class);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchEditorTest " + e, LoggerMaker.LogDb.TESTING);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchEditorTest " + e, LoggerMaker.LogDb.TESTING);
        }
        return null;
    }

    public void updateTestingRunPlayground(TestingRunPlayground testingRunPlayground) {
        Map<String, List<String>> headers = buildHeaders();
        Map<String, Object> body = new HashMap<>();
        body.put("testingRunPlayground", testingRunPlayground);
        switch (testingRunPlayground.getTestingRunPlaygroundType()) {
            case TEST_EDITOR_PLAYGROUND:
                body.put("testingRunPlaygroundId", testingRunPlayground.getHexId());
                body.put("testingRunPlaygroundType", TestingRunPlayground.TestingRunPlaygroundType.TEST_EDITOR_PLAYGROUND);
                body.put("testingRunResult", testingRunPlayground.getTestingRunResult());
                break;
            case POSTMAN_IMPORTS:
                body.put("testingRunPlaygroundId", testingRunPlayground.getHexId());
                body.put("testingRunPlaygroundType", TestingRunPlayground.TestingRunPlaygroundType.POSTMAN_IMPORTS);
                body.put("originalHttpResponse", testingRunPlayground.getOriginalHttpResponse());
                break;
            default:
                break;
        }
        String jsonString = gson.toJson(body);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateTestingRunPlaygroundStateAndResult", "", "POST",  jsonString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateTestingRunPlaygroundStateAndResult", LoggerMaker.LogDb.TESTING);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateTestingRunPlaygroundStateAndResult" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    @Override
    public String getLLMPromptResponse(JSONObject promptPayload) {
        try {
            JSONObject requestJson = new JSONObject();
            requestJson.put("llmPayload", promptPayload);

            OriginalHttpRequest request = new OriginalHttpRequest(
                url + "/getLLMResponse",
                "",
                "POST",
                requestJson.toString(),
                buildHeaders(),
                ""
            );

            loggerMaker.debug("Sending request to LLM server: {}", requestJson);

            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);

            if (response == null) {
                loggerMaker.errorAndAddToDb("Response object is null from LLM server", LoggerMaker.LogDb.TESTING);
                return null;
            }

            String responsePayload = response.getBody();

            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("Non-2xx response in getLLMResponse: " + response.getStatusCode(), LoggerMaker.LogDb.TESTING);
                return null;
            }

            if (responsePayload == null || responsePayload.trim().isEmpty()) {
                loggerMaker.errorAndAddToDb("Empty or null response body from LLM server", LoggerMaker.LogDb.TESTING);
                return null;
            }

            loggerMaker.debug("Received response from LLM server: {}", responsePayload);
            return responsePayload;

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Exception in getLLMResponse." , LoggerMaker.LogDb.TESTING);
        }
        return null;
    }

    @Override
    public String getLLMResponseV2(JSONObject promptPayload) {
        try {
            JSONObject requestJson = new JSONObject();
            requestJson.put("llmPayload", promptPayload);

            OriginalHttpRequest request = new OriginalHttpRequest(
                url + "/getLLMResponseV2",
                "",
                "POST",
                requestJson.toString(),
                buildHeaders(),
                ""
            );

            loggerMaker.debug("Sending request to LLM server: {}", requestJson);

            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);

            if (response == null) {
                loggerMaker.errorAndAddToDb("Response object is null from LLM server", LoggerMaker.LogDb.TESTING);
                return null;
            }

            String responsePayload = response.getBody();

            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("Non-2xx response in getLLMResponse: " + response.getStatusCode(), LoggerMaker.LogDb.TESTING);
                return null;
            }

            if (responsePayload == null || responsePayload.trim().isEmpty()) {
                loggerMaker.errorAndAddToDb("Empty or null response body from LLM server", LoggerMaker.LogDb.TESTING);
                return null;
            }

            loggerMaker.debug("Received response from LLM server: {}", responsePayload);
            return responsePayload;

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Exception in getLLMResponse." , LoggerMaker.LogDb.TESTING);
        }
        return null;
    }

    public List<SlackWebhook> fetchSlackWebhooks() {
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/getSlackWebhooks", "", "POST",  "", headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchSlackWebhooks", LoggerMaker.LogDb.TESTING);
                return new ArrayList<>();
            }
            BasicDBObject payloadObj;
            try {
                payloadObj = BasicDBObject.parse(responsePayload);
                BasicDBList webhooksList = (BasicDBList) payloadObj.get("slackWebhooks");
                List<SlackWebhook> slackWebhooks = new ArrayList<>();
                for (Object webhookObj : webhooksList) {
                    BasicDBObject obj2 = (BasicDBObject) webhookObj;
                    SlackWebhook slackWebhook = objectMapper.readValue(obj2.toJson(), SlackWebhook.class);
                    slackWebhooks.add(slackWebhook);
                }
                return slackWebhooks;  
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error in fetchSlackWebhooks" + e, LoggerMaker.LogDb.TESTING);
                return new ArrayList<>();
            }
        }catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchSlackWebhooks" + e, LoggerMaker.LogDb.TESTING);
            return new ArrayList<>();
        }
    }

    public void insertMCPAuditDataLog(McpAuditInfo auditInfo) {
        Map<String, List<String>> headers = buildHeaders();
        Document d = new Document()
            .append(McpAuditInfo.LAST_DETECTED, auditInfo.getLastDetected())
            .append(McpAuditInfo.MARKED_BY, auditInfo.getMarkedBy())
            .append(McpAuditInfo.TYPE, auditInfo.getType())
            .append(McpAuditInfo.UPDATED_TIMESTAMP, auditInfo.getUpdatedTimestamp())
            .append(McpAuditInfo.RESOURCE_NAME, auditInfo.getResourceName())
            .append(McpAuditInfo.REMARKS, auditInfo.getRemarks())
            .append(McpAuditInfo.API_ACCESS_TYPES, auditInfo.getApiAccessTypes())
            .append(McpAuditInfo.HOST_COLLECTION_ID, auditInfo.getHostCollectionId())
            .append(McpAuditInfo.MCP_HOST, auditInfo.getMcpHost());

        Document wrapper = new Document("auditInfo", d);
        String jsonBody = wrapper.toJson();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/insertMCPAuditDataLog", "", "POST", jsonBody, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in insertMCPAuditDataLog", LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in insertMCPAuditDataLog" + e, LogDb.RUNTIME);
            return;
        }
    }

    public List<McpReconRequest> fetchPendingMcpReconRequests() {
        Map<String, List<String>> headers = buildHeaders();
        List<McpReconRequest> mcpReconRequests = new ArrayList<>();
        loggerMaker.infoAndAddToDb("fetchPendingMcpReconRequests api called ", LoggerMaker.LogDb.RUNTIME);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchPendingMcpReconRequests", "", "POST", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("invalid response in fetchPendingMcpReconRequests", LoggerMaker.LogDb.RUNTIME);
            }
            BasicDBObject payloadObj;
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);

                BasicDBList pendingMcpReconRequests = (BasicDBList) payloadObj.get("mcpReconRequests");

                for (Object obj: pendingMcpReconRequests) {
                    BasicDBObject aObj = (BasicDBObject) obj;
                    McpReconRequest col = objectMapper.readValue(aObj.toJson(), McpReconRequest.class);
                    mcpReconRequests.add(col);
                }
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchPendingMcpReconRequests" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchPendingMcpReconRequests" + e, LoggerMaker.LogDb.RUNTIME);
        }
        loggerMaker.infoAndAddToDb("fetchPendingMcpReconRequests api called size " + mcpReconRequests.size(), LoggerMaker.LogDb.RUNTIME);
        return mcpReconRequests;
    }

    /**
     * Update MCP recon request status
     */
    public void updateMcpReconRequestStatus(String requestId, String status, int serversFound) {
        Map<String, List<String>> headers = buildHeaders();
        loggerMaker.infoAndAddToDb("updateMcpReconRequestStatus api called for requestId: " + requestId + " status: " + status + " serversFound: " + serversFound, LoggerMaker.LogDb.RUNTIME);
        
        BasicDBObject obj = new BasicDBObject();
        obj.put("requestId", requestId);
        obj.put("newStatus", status);
        obj.put("serversFound", serversFound);
        
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateMcpReconRequestStatus", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateMcpReconRequestStatus", LoggerMaker.LogDb.RUNTIME);
                return;
            }
            loggerMaker.infoAndAddToDb("Successfully updated MCP recon request status for requestId: " + requestId, LoggerMaker.LogDb.RUNTIME);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateMcpReconRequestStatus" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    /**
     * Batch store MCP recon results
     */
    public void storeMcpReconResultsBatch(List<McpReconResult> serverDataList) {
        Map<String, List<String>> headers = buildHeaders();
        loggerMaker.infoAndAddToDb("storeMcpReconResultsBatch api called with " + serverDataList.size() + " servers", LoggerMaker.LogDb.RUNTIME);

        // Convert McpReconResult objects to BasicDBObject for JSON serialization
        List<Document> docs = new ArrayList<>();
        for (McpReconResult r : serverDataList) {
            Document d = new Document()
                    .append("mcpReconRequestId", r.getMcpReconRequestId())
                    .append("ip", r.getIp())
                    .append("port", r.getPort())
                    .append("url", r.getUrl())
                    .append("verified", r.isVerified())
                    .append("detectionMethod", r.getDetectionMethod())
                    .append("timestamp", r.getTimestamp())
                    .append("type", r.getType())
                    .append("endpoint", r.getEndpoint())
                    .append("protocolVersion", r.getProtocolVersion())
                    .append("serverInfo", r.getServerInfo())
                    .append("capabilities", r.getCapabilities())
                    .append("tools", r.getTools())
                    .append("resources", r.getResources())
                    .append("prompts", r.getPrompts())
                    .append("discoveredAt", r.getDiscoveredAt())
                    .append("accountId", r.getAccountId());

            docs.add(d);
        }

        Document wrapper = new Document("serverDataList", docs);
        String jsonBody = wrapper.toJson();

        
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/storeMcpReconResultsBatch", "", "POST", jsonBody, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in storeMcpReconResultsBatch", LoggerMaker.LogDb.RUNTIME);
                return;
            }
            loggerMaker.infoAndAddToDb("Successfully stored " + serverDataList.size() + " MCP recon results in batch", LoggerMaker.LogDb.RUNTIME);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in storeMcpReconResultsBatch" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    @Override
    public List<String> storeConversationResults(List<AgentConversationResult> conversationResults) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("conversationResults", conversationResults);
        String jsonBody = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/storeConversationResults", "", "POST", jsonBody, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in storeConversationResults", LoggerMaker.LogDb.RUNTIME);
                return new ArrayList<>();
            }
            BasicDBObject payloadObj = BasicDBObject.parse(responsePayload);
            Object docIdsArr = payloadObj.get("docIds");
            List<String> docIds = gson.fromJson(gson.toJson(docIdsArr), new TypeToken<List<String>>(){}.getType());
            return docIds != null ? docIds : new ArrayList<>();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in storeConversationResults" + e, LoggerMaker.LogDb.RUNTIME);
            return new ArrayList<>();
        }
    }

    @Override
    public void updateAgentConversationToolsMetadata(String docId, Map<String, Object> toolsMetadata) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("docId", docId);
        obj.put("toolsMetadata", toolsMetadata);
        String jsonBody = gson.toJson(obj);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateAgentConversationToolsMetadata", "", "POST", jsonBody, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateAgentConversationToolsMetadata", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateAgentConversationToolsMetadata" + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    @Override
    public void bulkWriteAgentTrafficLogs(List<Object> trafficLogs) {
        // Submit async task to dedicated thread pool to avoid blocking caller
        agentTrafficLogThreadPool.submit(() -> {
            try {
                // Convert List<Object> to List<AgentTrafficLog>
                List<AgentTrafficLog> agentTrafficLogs = new ArrayList<>();
                for (Object obj : trafficLogs) {
                    agentTrafficLogs.add((AgentTrafficLog) obj);
                }
                
                BasicDBObject obj = new BasicDBObject();
                obj.put("agentTrafficLogs", agentTrafficLogs);
                
                String objString = gson.toJson(obj);
                
                Map<String, List<String>> headers = buildHeaders();
                OriginalHttpRequest request = new OriginalHttpRequest(url + "/bulkWriteAgentTrafficLogs", "", "POST", objString, headers, "");
                
                OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
                if (response.getStatusCode() != 200) {
                    loggerMaker.errorAndAddToDb("non 2xx response in bulkWriteAgentTrafficLogs", LoggerMaker.LogDb.RUNTIME);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("error in bulkWriteAgentTrafficLogs task: " + e, LoggerMaker.LogDb.RUNTIME);
            }
        });
    }
    
    public YamlTemplate fetchCommonWordList() {
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchCommonWordList", "", "POST", null, headers, "");
        YamlTemplate yamlTemplate = null;
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in fetchCommonWordList", LoggerMaker.LogDb.RUNTIME);
                return null;
            }
            BasicDBObject payloadObj;
            
            try {
                payloadObj =  BasicDBObject.parse(responsePayload);
                BasicDBObject yamlTemplateObj = (BasicDBObject) payloadObj.get("commonTemplate");
                yamlTemplate = objectMapper.readValue(yamlTemplateObj.toJson(), YamlTemplate.class);
            } catch(Exception e) {
                loggerMaker.errorAndAddToDb("error extracting response in fetchCommonWordList" + e, LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchCommonWordList" + e, LoggerMaker.LogDb.RUNTIME);
            return null;
        }
        return yamlTemplate;
    }

    public void storeTrace(Trace trace) {
        Map<String, List<String>> headers = buildHeaders();
        // Use HashMap instead of BasicDBObject to avoid MongoDB codec issues with POJOs
        Map<String, Object> payload = new HashMap<>();
        payload.put("trace", trace);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/storeTrace", "", "POST", gson.toJson(payload), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequest(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in storeTrace", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in storeTrace" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    public void storeSpans(List<Span> spans) {
        Map<String, List<String>> headers = buildHeaders();
        // Use HashMap instead of BasicDBObject to avoid MongoDB codec issues with POJOs
        Map<String, Object> payload = new HashMap<>();
        payload.put("spans", spans);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/storeSpans", "", "POST", gson.toJson(payload), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequest(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in storeSpans", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in storeSpans" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    @Override
    public void upsertNewRelicTrace(Trace trace, List<Span> spans) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("trace", trace);
        payload.put("spans", spans);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/upsertNewRelicTrace", "", "POST",
                gson.toJson(payload), buildHeaders(), "");
        OriginalHttpResponse response = ApiExecutor.sendRequest(request, true, null, false, null);
        if (response.getStatusCode() != 200) {
            throw new IllegalStateException("New Relic trace write failed with status " + response.getStatusCode());
        }
    }

    public boolean updateServiceGraphEdges(int apiCollectionId, Map<String, ApiCollection.ServiceGraphEdgeInfo> serviceGraphEdges) {
        Map<String, List<String>> headers = buildHeaders();
        Map<String, Object> payload = new HashMap<>();
        payload.put("apiCollectionId", apiCollectionId);
        payload.put("serviceGraphEdges", serviceGraphEdges);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/updateServiceGraphEdges", "", "POST", gson.toJson(payload), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequest(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb("non 2xx response in updateServiceGraphEdges: " + response.getStatusCode(), LoggerMaker.LogDb.RUNTIME);
                return false;
            }
            loggerMaker.infoAndAddToDb("Successfully updated service graph edges for collection: " + apiCollectionId, LoggerMaker.LogDb.RUNTIME);
            return true;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in updateServiceGraphEdges: " + e.getMessage(), LoggerMaker.LogDb.RUNTIME);
            return false;
        }
    }

    @Override
    public void storeTestingRunWebhook(TestingRunWebhook testingRunWebhook) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("testingRunWebhook", testingRunWebhook);
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/storeTestingRunWebhook", "", "POST", obj.toString(), headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequest(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in storeTestingRunWebhook", LoggerMaker.LogDb.RUNTIME);
                return;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in storeTestingRunWebhook" + e, LoggerMaker.LogDb.RUNTIME);
            return;
        }
    }

    int sequenceBatchLimit = 100;
    @Override
    public void writeApiSequences(List<ApiSequences> sequences) {
        if (sequences == null || sequences.isEmpty()) return;
        List<ApiSequences> batch = new ArrayList<>();
        for (int i = 0; i < sequences.size(); i++) {
            batch.add(sequences.get(i));
            if (batch.size() % sequenceBatchLimit == 0) {
                List<ApiSequences> finalBatch = batch;
                sequenceThreadPool.submit(() -> writeApiSequencesBatch(finalBatch));
                batch = new ArrayList<>();
            }
        }
        if (!batch.isEmpty()) {
            List<ApiSequences> finalBatch = batch;
            sequenceThreadPool.submit(() -> writeApiSequencesBatch(finalBatch));
        }
    }

    private void writeApiSequencesBatch(List<ApiSequences> sequences) {
        BasicDBObject obj = new BasicDBObject();
        obj.put("apiSequencesList", sequences);
        String objString = gson.toJson(obj);
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/writeApiSequences", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb(null, "non 2xx response in writeApiSequences", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in writeApiSequences: " + e, LoggerMaker.LogDb.RUNTIME);
        }
    }
    int sequenceCountBatchLimit = 1000;
    public void writeSequenceCounts(List<SequenceCount> sequenceCounts) {
        if (sequenceCounts == null || sequenceCounts.isEmpty()) return;
        List<SequenceCount> batch = new ArrayList<>();
        for (SequenceCount sequenceCount : sequenceCounts) {
            batch.add(sequenceCount);
            if (batch.size() == sequenceCountBatchLimit) {
                List<SequenceCount> finalBatch = batch;
                sequenceThreadPool.submit(() -> writeSequenceCountsBatch(finalBatch));
                batch = new ArrayList<>();
            }
        }
        if (!batch.isEmpty()) {
            List<SequenceCount> finalBatch = batch;
            sequenceThreadPool.submit(() -> writeSequenceCountsBatch(finalBatch));
        }
    }

    private void writeSequenceCountsBatch(List<SequenceCount> sequenceCounts) {
        BasicDBObject obj = new BasicDBObject();
        obj.put("sequenceCounts", sequenceCounts);
        String objString = gson.toJson(obj);
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/writeSequenceCounts", "", "POST", objString, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            if (response.getStatusCode() != 200) {
                loggerMaker.errorAndAddToDb(null, "non 2xx response in writeSequenceCounts", LoggerMaker.LogDb.RUNTIME);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in writeSequenceCounts: " + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    public Map<String, String> fetchDeviceUserMap() {
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchDeviceUserMap", "", "POST", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String body = response.getBody();
            if (response.getStatusCode() != 200 || body == null) {
                return new HashMap<>();
            }
            Map<String, String> result = gson.fromJson(body, Map.class);
            return result != null ? result : new HashMap<>();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchDeviceUserMap: " + e, LoggerMaker.LogDb.RUNTIME);
            return new HashMap<>();
        }
    }

    /**
     * deviceId -> what cyborg knows about that device's Claude Desktop install (org, account,
     * email). Refreshed far more often than the device->user map because a user can switch org
     * inside Desktop at any moment, while the user behind a device effectively never changes.
     */
    public Map<String, Map<String, ClaudeDesktopInfo>> fetchDeviceClaudeDesktopInfoMap() {
        Map<String, List<String>> headers = buildHeaders();
        OriginalHttpRequest request = new OriginalHttpRequest(url + "/fetchDeviceClaudeDesktopInfoMap", "", "POST", null, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String body = response.getBody();
            if (response.getStatusCode() != 200 || body == null) {
                return new HashMap<>();
            }
            Map<String, Map<String, ClaudeDesktopInfo>> result = gson.fromJson(
                    body, new TypeToken<Map<String, Map<String, ClaudeDesktopInfo>>>() {}.getType());
            return result != null ? result : new HashMap<>();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchDeviceClaudeDesktopInfoMap: " + e, LoggerMaker.LogDb.RUNTIME);
            return new HashMap<>();
        }
    }

    public void storeAgentQueryData(AgentQueryRecord agentQueryRecord) {
        boolean shouldFlush;
        synchronized (agentQueryRecordBuffer) {
            agentQueryRecordBuffer.add(agentQueryRecord);
            shouldFlush = agentQueryRecordBuffer.size() >= AGENT_QUERY_BATCH_SIZE;
        }
        if (shouldFlush) {
            agentTrafficLogThreadPool.submit(ClientActor::flushAgentQueryRecords);
        }
    }

    private static void flushAgentQueryRecords() {
        List<AgentQueryRecord> batch;
        synchronized (agentQueryRecordBuffer) {
            if (agentQueryRecordBuffer.isEmpty()) return;
            batch = new ArrayList<>(agentQueryRecordBuffer);
            agentQueryRecordBuffer.clear();
        }
        loggerMaker.infoAndAddToDb("Flushing agent query records: " + batch.size(), LoggerMaker.LogDb.RUNTIME);
        try {
            Map<String, List<String>> headers = buildHeaders();
            BasicDBObject obj = new BasicDBObject();
            obj.put("agentQueryRecords", batch);
            String jsonBody = gson.toJson(obj);
            String urlFinal = Constants.AGENT_QUERY_LOGS_SERVICE_URL.length() > 0 ? Constants.AGENT_QUERY_LOGS_SERVICE_URL + "/api": url;
            OriginalHttpRequest request = new OriginalHttpRequest(
                urlFinal + "/storeAgentQueryData", "", "POST", jsonBody, headers, "");
            ApiExecutor.sendRequestBackOff(request, true, null, false, null);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in flushAgentQueryRecords: " + e, LoggerMaker.LogDb.RUNTIME);
        }
    }

    @Override
    public String fetchWebSocketConnectionUrl(int collectionId) throws Exception {
        try {
            Map<String, List<String>> headers = buildHeaders();
            BasicDBObject obj = new BasicDBObject();
            obj.put("apiCollectionId", collectionId);
            OriginalHttpRequest request = new OriginalHttpRequest(
                    url + "/fetchWebSocketApiInfosWithUrls", "", "POST", obj.toString(), headers, "");
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responseBody = response.getBody();
            if (response.getStatusCode() != 200 || responseBody == null) {
                loggerMaker.errorAndAddToDb("fetchWebSocketConnectionUrl: non 2xx response, status: " + response.getStatusCode() + ", body: " + responseBody, LoggerMaker.LogDb.TESTING);
                return null;
            }
            responseBody = responseBody.trim();
            if (responseBody.isEmpty() || "null".equals(responseBody)) {
                loggerMaker.infoAndAddToDb("fetchWebSocketConnectionUrl: empty or null body, no WS connection URL found for collectionId: " + collectionId, LoggerMaker.LogDb.TESTING);
                return null;
            }
            BasicDBObject responseObj = BasicDBObject.parse(responseBody);
            Object urlObj = responseObj.get("connectionUrl");
            if (urlObj != null) {
                return urlObj.toString();
            }
            loggerMaker.errorAndAddToDb("fetchWebSocketConnectionUrl: connectionUrl not found in response body: " + responseBody, LoggerMaker.LogDb.TESTING);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("fetchWebSocketConnectionUrl: error - " + e.getMessage(), LoggerMaker.LogDb.TESTING);
            throw e;
        }
        return null;
    }
    
    public List<AgentQueryRecord> fetchAgentQueryRecords(String messageId) {
        Map<String, List<String>> headers = buildHeaders();
        BasicDBObject obj = new BasicDBObject();
        obj.put("messageId", messageId);
        String jsonBody = gson.toJson(obj);
        String urlFinal = Constants.AGENT_QUERY_LOGS_SERVICE_URL.length() > 0 ? Constants.AGENT_QUERY_LOGS_SERVICE_URL + "/api": url;
        OriginalHttpRequest request = new OriginalHttpRequest(
            urlFinal + "/getAgentTracesForMessageId", "", "POST", jsonBody, headers, "");
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(request, true, null, false, null);
            String responsePayload = response.getBody();
            if (response.getStatusCode() != 200 || responsePayload == null) {
                loggerMaker.errorAndAddToDb("non 2xx response in getAgentTracesForMessageId", LoggerMaker.LogDb.RUNTIME);
                return new ArrayList<>();
            }
            List<AgentQueryRecord> records = gson.fromJson(responsePayload, new TypeToken<List<AgentQueryRecord>>(){}.getType());
            return records != null ? records : new ArrayList<>();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in getAgentTracesForMessageId: " + e, LoggerMaker.LogDb.RUNTIME);
            return new ArrayList<>();
        }
    }

    @Override
    public List<Map<String, Object>> fetchAgentModels() {
        try {
            OriginalHttpResponse response = ApiExecutor.sendRequestBackOff(buildFetchAgentModelsRequest(), true, null, false, null);
            return parseAgentModels(response.getStatusCode(), response.getBody());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in fetchAgentModels: " + e, LoggerMaker.LogDb.TESTING);
            return null;
        }
    }

    @Override
    public OriginalHttpResponse relayRedteamLearnings(String apiName, String requestJson) {
        try {
            // A 4xx is the abstractor refusing this body (validation, auth); sending it again gets the same answer, so only
            // an unreachable abstractor, 429 and 5xx are retried. The writes behind these APIs are idempotent.
            return ApiExecutor.sendRequestBackOff(buildRelayRedteamLearningsRequest(apiName, requestJson), true, null, false, null,
                    ClientActor::isRetryableRelayStatus);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("error in relayRedteamLearnings " + apiName + ": " + e, LoggerMaker.LogDb.TESTING);
            return null;
        }
    }

    static boolean isRetryableRelayStatus(int status) {
        return status == 429 || status >= 500;
    }

    static OriginalHttpRequest buildRelayRedteamLearningsRequest(String apiName, String requestJson) {
        if (!REDTEAM_LEARNING_APIS.contains(apiName)) {
            throw new IllegalArgumentException("not a red-team learning API: " + apiName);
        }
        return new OriginalHttpRequest(url + "/" + apiName, "", "POST", requestJson, buildHeaders(), "");
    }

    static OriginalHttpRequest buildFetchAgentModelsRequest() {
        return new OriginalHttpRequest(url + "/fetchAgentModels", "", "POST", "{}", buildHeaders(), "");
    }

    // null on a non-200 / empty response, so callers can tell an outage apart from "none saved"
    static List<Map<String, Object>> parseAgentModels(int statusCode, String responsePayload) {
        if (statusCode != 200 || responsePayload == null) {
            loggerMaker.errorAndAddToDb("non 2xx response in fetchAgentModels: " + statusCode, LoggerMaker.LogDb.TESTING);
            return null;
        }
        List<Map<String, Object>> models = gson.fromJson(responsePayload, new TypeToken<List<Map<String, Object>>>(){}.getType());
        return models != null ? models : new ArrayList<>();
    }

}
