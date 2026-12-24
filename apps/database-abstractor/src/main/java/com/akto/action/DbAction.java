package com.akto.action;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.akto.metrics.KafkaFlowMetrics;
import com.akto.dao.*;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.upload.SwaggerUploadLog;
import com.akto.dto.AccountConfig;
import com.akto.open_api.parser.Parser;
import com.akto.open_api.parser.ParserResult;
import com.akto.parsers.HttpCallParser;
import com.akto.runtime.APICatalogSync;
import io.swagger.parser.OpenAPIParser;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import com.akto.dao.context.Context;
import com.akto.dao.test_editor.CommonTemplateDao;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing.SmartTestingEventDao;
import com.akto.dao.testing.SmartTestingMemoryDao;
import com.akto.dao.testing.SmartTestingMessageDao;
import com.akto.dao.testing.SmartTestingRunDao;
import com.akto.dao.testing.TestRolesDao;
import com.akto.dao.testing.TestingRunConfigDao;
import com.akto.dao.testing.TestingRunDao;
import com.akto.dao.traffic_collector.TrafficCollectorInfoDao;
import com.akto.dao.traffic_collector.TrafficCollectorMetricsDao;
import com.akto.dao.ApiSequencesDao;
import com.akto.data_actor.DbLayer;
import com.akto.action.skill_validation_v3.SkillThreatReporterV3;
import com.akto.utils.endpoint_vuln.EndpointVulnReporter;
import com.akto.dto.*;
import com.akto.dto.notifications.CustomWebhook;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.billing.Organization;
import com.akto.dto.billing.Tokens;
import com.akto.dto.billing.UningestedApiOverage;
import com.akto.dto.bulk_updates.BulkUpdates;
import com.akto.dto.bulk_updates.UpdatePayload;
import com.akto.dto.dependency_flow.Node;
import com.akto.dto.filter.MergedUrls;
import com.akto.dto.graph.SvcToSvcGraphEdge;
import com.akto.dto.graph.SvcToSvcGraphNode;
import com.akto.dto.metrics.MetricData;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.agentic_sessions.AgentQueryData;
import com.akto.dto.agentic_sessions.SessionDocument;
import com.akto.dto.notifications.SlackWebhook;
import com.akto.dto.runtime_filters.RuntimeFilter;
import com.akto.dto.settings.ApiGatewayRoleRegions;
import com.akto.dto.settings.DataControlSettings;
import com.akto.dto.test_editor.TestingRunPlayground;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.test_run_findings.TestingIssuesId;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.testing.*;
import com.akto.dto.testing.config.TestScript;
import com.akto.dto.testing.sources.TestSourceConfig;
import com.akto.dto.threat_detection.ApiHitCountInfo;
import com.akto.dto.tracing.Span;
import com.akto.dto.tracing.Trace;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.traffic.SampleData;
import com.akto.dto.traffic.SensitiveDataCount;
import com.akto.dto.traffic.SuspectSampleData;
import com.akto.dto.traffic.TrafficInfo;
import com.akto.dto.traffic_collector.TrafficCollectorMetrics;
import com.akto.dto.traffic_metrics.TrafficMetrics;
import com.akto.dto.type.APICatalog;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.dto.type.URLMethods;
import com.akto.dto.type.URLMethods.Method;
import com.akto.dto.usage.MetricTypes;
import com.akto.dto.ApiSequences;
import com.akto.dto.SequenceCount;
import com.akto.dto.DeviceDomainConfig;
import com.akto.log.LoggerMaker;
import com.akto.logpipeline.LogPipeline;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.notifications.slack.APITestStatusAlert;
import com.akto.notifications.slack.NewIssuesModel;
import com.akto.notifications.slack.SlackAlerts;
import com.akto.notifications.slack.SlackSender;
import com.akto.notifications.slack.TestingFailureSlackCopy;
import com.akto.trafficFilter.HostFilter;
import com.akto.trafficFilter.ParamFilter;
import com.akto.usage.UsageMetricCalculator;
import com.akto.util.Constants;
import com.akto.util.DataInsertionPreChecks;
import com.akto.util.enums.GlobalEnums;
import com.akto.util.enums.GlobalEnums.TestErrorSource;
import com.akto.utils.CustomAuthUtil;
import com.akto.utils.KafkaUtils;
import com.akto.utils.RedactAlert;
import com.akto.utils.SampleDataLogs;
import com.akto.utils.StiCountAlert;
import com.akto.utils.TrafficCollectorAlert;
import com.akto.utils.EndpointShieldInstallAlert;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import com.mongodb.BasicDBList;
import com.mongodb.BasicDBObject;
import com.mongodb.WriteConcern;
import com.mongodb.client.model.*;
import org.apache.struts2.action.Action;
import org.apache.struts2.ActionSupport;


import org.apache.struts2.ServletActionContext;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import com.akto.dto.nhi_governance.NhiIdentity;
import lombok.Getter;
import lombok.Setter;

public class DbAction extends ActionSupport {
    static final ScheduledExecutorService service = Executors.newSingleThreadScheduledExecutor();
    private static final Set<String> IGNORED_SUB_TYPES = new HashSet<>(Arrays.asList(
        "GENERIC", "FLOAT", "NULL", "INTEGER_32", "FALSE", "TRUE", "INTEGER_64", "UUID", "DICT"
    ));
    // Accounts for which tagsList is filtered to only relevant keys
    private static final Set<Integer> TAGS_FILTER_ACCOUNTS = new HashSet<>(Arrays.asList(1736798101, 1718042191, 1759692400));
    private static final Set<String> ALLOWED_TAG_KEYS = new HashSet<>(Arrays.asList(
        "privatecloud.agoda.com/service",
        "privatecloud.agoda.com/environment",
        "catalog.agoda.com/component"
    ));

    // Cache for fetchAllApiCollectionsMeta (only for account 1736798101)
    private static final int CACHED_ACCOUNT_ID = 1736798101;
    private static final long CACHE_TTL_MS = 30 * 60 * 1000; // 30 minutes
    private static volatile List<ApiCollection> cachedApiCollections = null;
    private static volatile long cacheTimestamp = 0;
    private static final Object cacheLock = new Object();
    long count;
    List<CustomDataTypeMapper> customDataTypes;
    List<AktoDataType> aktoDataTypes;
    List<CustomAuthTypeMapper> customAuthTypes;
    AccountSettings accountSettings;
    Config.DatadogForwarderConfig datadogForwarderConfig;
    Config.AutomatedAiTestingKeyConfig modelApiKeyConfig;
    List<ApiInfo> apiInfos;
    APIConfig apiConfig;
    List<SingleTypeInfo> stis;
    List<Integer> apiCollectionIds;
    List<Map<String, Object>> collections;
    List<RuntimeFilter> runtimeFilters;
    List<SensitiveParamInfo> sensitiveParamInfos;
    Account account;
    int vxlanId;
    String name;
    List<String> cidrList;
    String deviceId;
    String domainKey;
    List<String> domainsToAdd;
    List<String> domainsToRemove;
    DeviceDomainConfig deviceDomainConfig;
    List<BasicDBObject> apiInfoList;
    List<ApiSequences> apiSequencesList;
    List<SequenceCount> sequenceCounts;
    List<BulkUpdates> writesForFilterSampleData;
    List<BulkUpdates> writesForSti;
    List<BulkUpdates> writesForSampleData;
    List<BulkUpdates> writesForSensitiveSampleData;
    List<BulkUpdates> writesForSensitiveParamInfo;
    List<BulkUpdates> writesForTrafficInfo;
    List<BulkUpdates> writesForTrafficMetrics;
    List<BulkUpdates> writesForTestingRunIssues;
    List<BulkUpdates> writesForSuspectSampleData;
    List<BulkUpdates> writesForOverageInfo;
    List<DependencyNode> dependencyNodeList;
    List<SensitiveDataCount> sensitiveDataCounts;
    String idempotencyKey;
    TestScript testScript;
    @Getter @Setter
    String testScriptType;
    String openApiSchema;
    @Getter @Setter
    private String importType;
    @Getter @Setter
    McpAuditInfo auditInfo;
    // MCP Recon fields
    @Getter @Setter
    private List<McpReconRequest> mcpReconRequests;
    
    @Getter @Setter
    private String requestId;
    
    @Getter @Setter
    private String newStatus;
    
    @Getter @Setter
    private int serversFound;
    
    @Getter @Setter
    private int startedAt;
    
    @Getter @Setter
    private int finishedAt;
    
    @Getter @Setter
    private List<McpReconResult> serverDataList;

    @Getter @Setter
    private ModuleInfo moduleInfo;

    @Getter @Setter
    private List<ModuleInfo> moduleInfoList;

    @Getter @Setter
    private ModuleInfo.ModuleType moduleType;

    @Getter @Setter
    private String miniRuntimeName;

    @Getter @Setter
    private String moduleId;

    @Getter @Setter
    private Map<String, String> envOverrides = new HashMap<>();

    @Getter @Setter
    private List<SessionDocument> sessionDocuments;

    @Getter @Setter
    private AgentQueryData agentQueryData;

    // Gemini/Vertex configuration + minted OAuth access token for internal worker calls.
    @Getter @Setter
    private String gemmaVertexSaKeyJson;

    @Getter @Setter
    private String gemmaVertexProject;

    @Getter @Setter
    private String gemmaVertexLocation;

    @Getter @Setter
    private String gemmaVertexEndpointId;

    @Getter @Setter
    private String gemmaVertexDedicatedDns;

    // Request-bound fields for structured Vertex/Gemma calls.
    @Getter @Setter
    private String gemmaVertexSystem;

    @Getter @Setter
    private String gemmaVertexUser;

    @Getter @Setter
    private Map<String, Object> gemmaVertexSchema;

    // Azure Foundry Gemma chat/completions payload binding (top-level `messages`).
    @Getter @Setter
    private List<Object> messages;

    @Getter @Setter
    private Map<String, Object> response;

    private static final LoggerMaker loggerMaker = new LoggerMaker(DbAction.class, LogDb.DB_ABS);

    // Scoped to the three Vet Partners MDM hosts from customer-issues/vetpartners/install*.log
    // (LT-VPP-ACAMPBEL, LT-VPP-CCAN, LT-VPP-CBURNS). Device name is what the agent sends as
    // moduleInfo.name / agentId; substring match covers the random suffix (e.g. -dce73faa).
    private static final String[] VETPARTNERS_DEBUG_DEVICE_MARKERS = {
            "lt-vpp-acampbel", "lt-vpp-ccan", "lt-vpp-cburns"
    };
    // Dashboard showed AlexCampbell on ACAMPBEL; MDM C:\Users also had VPP601 / iT1Local /
    // WsiAccount. Administrator and postgres are omitted — they would match unrelated tenants.
    private static final String[] VETPARTNERS_DEBUG_USER_MARKERS = {
            "alexcampbell", "vpp601", "it1local", "wsiaccount"
    };
    private static final int ENDPOINT_SHIELD_LOG_PREVIEW_CHARS = 240;

    private static boolean matchesVetPartnersDebug(String... values) {
        for (String value : values) {
            if (value == null || value.isEmpty()) {
                continue;
            }
            String lower = value.toLowerCase();
            for (String marker : VETPARTNERS_DEBUG_DEVICE_MARKERS) {
                if (lower.contains(marker)) {
                    return true;
                }
            }
            for (String marker : VETPARTNERS_DEBUG_USER_MARKERS) {
                if (lower.contains(marker)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String truncateForDebugLog(String value, int maxChars) {
        if (value == null) {
            return "null";
        }
        if (value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars) + "...";
    }

    private static Object additionalDataValue(ModuleInfo moduleInfo, String key) {
        if (moduleInfo == null || moduleInfo.getAdditionalData() == null) {
            return null;
        }
        return moduleInfo.getAdditionalData().get(key);
    }

    private void logEndpointShieldModuleIngest(String api, ModuleInfo moduleInfo) {
        // Heartbeat is what creates the dashboard row (lastHeartbeatReceived + username).
        // Skip every other Endpoint Shield agent — this is not a general ingest tracer.
        if (moduleInfo == null) {
            return;
        }
        Object username = additionalDataValue(moduleInfo, "username");
        Object deviceId = additionalDataValue(moduleInfo, "deviceId");
        if (!matchesVetPartnersDebug(
                moduleInfo.getName(),
                moduleInfo.getId(),
                username == null ? null : String.valueOf(username),
                deviceId == null ? null : String.valueOf(deviceId))) {
            return;
        }
        loggerMaker.infoAndAddToDb(
                api + " MCP_ENDPOINT_SHIELD"
                        + " accountId=" + Context.accountId.get()
                        + " id=" + moduleInfo.getId()
                        + " name=" + moduleInfo.getName()
                        + " lastHeartbeat=" + moduleInfo.getLastHeartbeatReceived()
                        + " username=" + username
                        + " installStatus=" + additionalDataValue(moduleInfo, "installStatus")
                        + " deviceId=" + deviceId,
                LogDb.DB_ABS);
    }

    public List<BulkUpdates> getWritesForTestingRunIssues() {
        return writesForTestingRunIssues;
    }

    public void setWritesForTestingRunIssues(List<BulkUpdates> writesForTestingRunIssues) {
        this.writesForTestingRunIssues = writesForTestingRunIssues;
    }

    public List<BulkUpdates> getWritesForOverageInfo() {
        return writesForOverageInfo;
    }

    public void setWritesForOverageInfo(List<BulkUpdates> writesForOverageInfo) {
        this.writesForOverageInfo = writesForOverageInfo;
    }

    String subType;

    public String getSubType() {
        return subType;
    }

    public void setSubType(String subType) {
        this.subType = subType;
    }

    TestSourceConfig testSourceConfig;

    public TestSourceConfig getTestSourceConfig() {
        return testSourceConfig;
    }

    public void setTestSourceConfig(TestSourceConfig testSourceConfig) {
        this.testSourceConfig = testSourceConfig;
    }

    String configName;
    int lastFetchTimestamp;
    String lastSeenObjectId;
    boolean resolveLoop;
    String fieldName;
    String version;
    String currentInstanceIp;
    List<ApiInfo.ApiInfoKey> endpoints;
    List<ApiCollection> apiCollections;
    private String miniTestingName;
    String host;
    int colId;
    int accountId;
    String serviceTagValue;
    List<String> hostNames;
    String hostName;
    BasicDBObject log;
    List<BasicDBObject> logs;
    // Live smart-testing runs (startSmartTestingRun / insertSmartTestingEvents / finishSmartTestingRun / fetchSmartTestingMessages)
    BasicDBObject smartTestingRun;
    String runKey;
    List<BasicDBObject> smartTestingEvents;
    String smartTestingRunStatus;
    String smartTestingRunStatusReason;
    int messagesAfter;
    String smartTestingSummaryId;
    List<BasicDBObject> smartTestingMessages;
    boolean isHybridSaas;
    Setup setup;
    Organization organization;
    String testingRunHexId;
    int start;
    int delta;
    int now;
    int testIdConfig;
    String testingRunId;
    List<String> urls;
    ApiInfo.ApiInfoKey apiInfoKey;
    int apiCollectionId;
    int startTimestamp;
    int endTimestamp;
    List<ApiInfo.ApiInfoKey> newEps;
    String logicalGroupName;
    BasicDBList issuesIds;
    List<YamlTemplate> activeAdvancedFilters;
    Set<MergedUrls> mergedUrls;
    List<TestingRunResultSummary> currentlyRunningTests;
    String state;
    int sinceTimestamp;

    String operator;

    public BasicDBList getIssuesIds() {
        return issuesIds;
    }

    public void setIssuesIds(BasicDBList issuesIds) {
        this.issuesIds = issuesIds;
    }

    String testingRunResultSummaryId;
    String summaryId;
    int limit;
    int skip;
    String param;
    int ts;
    Set<Integer> apiCollectionIdsSet;
    String url;
    private String urlType;
    URLMethods.Method method;
    String methodVal;
    String key;
    String roleFromTask;
    String roleId;
    Bson filterForRunResult;
    String organizationId;
    int workFlowTestId;
    boolean fetchOnlyActive;
    String apiCollectionName;
    List<String> apiCollectionNames;
    int responseCode;
    boolean isHeader;
    boolean isUrlParam;
    TestingRunResultSummary trrs;
    List<TestingRunResult> testingRunResults;
    WorkflowTestResult workflowTestResult;
    String taskId;
    int frequencyInSeconds;
    List<String> ret;
    Map<String, Integer> totalCountIssues;
    int testInitiatedCount;
    int testResultsCount;
    String leaseToken;
    int leaseSeconds;
    int reclaimAfterSeconds;
    // Domain outcome (APPLIED/REJECTED) named directly by the server, not a boolean the client has
    // to re-derive. No leaseHeld predecessor to stay compatible with - this contract and its only
    // client (feat/stateless-mini-testing) ship together, unreleased. Named leaseStatus, not
    // status - a distinct "status" field already exists on this action for crawler-run reporting.
    String leaseStatus;
    Map<String, String> metadata;
    Bson completedUpdate;
    int totalApiCount;
    boolean hybridTestingEnabled;
    TestingRun testingRun;
    TestingRunConfig testingRunConfig;
    Boolean exists;
    AccessMatrixUrlToRole accessMatrixUrlToRole;
    ApiCollection apiCollection;
    ApiInfo apiInfo;
    EndpointLogicalGroup endpointLogicalGroup;
    List<TestingRunIssues> testingRunIssues;
    @Getter @Setter
    List<CustomWebhook> customWebhooks;
    @Getter @Setter
    int webhookId;
    @Getter @Setter
    String userEmail;
    @Getter @Setter
    String message;
    @Getter @Setter
    List<String> errors;
    List<AccessMatrixTaskInfo> accessMatrixTaskInfos;
    List<SampleData> sampleDatas;
    SampleData sampleData;
    TestRoles testRole;
    List<TestRoles> testRoles;
    String newRefreshToken;
    Map<ObjectId, TestingRunResultSummary> testingRunResultSummaryMap;
    BasicDBObject testingRunResult;
    @Getter @Setter
    List<BasicDBObject> testingRunResultsForRecord;
    @Getter @Setter
    List<String> rerunDeleteIds;
    @Getter @Setter
    boolean doNotMarkIssuesAsFixed;
    Tokens token;
    WorkflowTest workflowTest;
    List<YamlTemplate> yamlTemplates;
    @Getter @Setter
    YamlTemplate commonTemplate;
    SingleTypeInfo sti;
    int scheduleTs;
    TestingRunPlayground testingRunPlayground;
    private String testingRunPlaygroundId;
    @Getter @Setter
    List<Map<String, Object>> agentProxyGuardrailEndpoints;
    
    // Fields for agent proxy guardrail endpoints (reusing updatedAfter from MCP)
    @Getter @Setter
    String appServerName;

    private static final Gson gson = new Gson();
    ObjectMapper objectMapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).configure(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE, false).configure(DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES, false);
    KafkaUtils kafkaUtils = new KafkaUtils();
    String endpointLogicalGroupId;
    String vpcId;
    @lombok.Getter
    @lombok.Setter
    List<CollectionTags> tagsList;

    @lombok.Getter
    @lombok.Setter
    boolean isLatestRagDetection;

    @lombok.Getter
    @lombok.Setter
    List<String> skills;

    @lombok.Getter
    @lombok.Setter
    String accessType;
    
    private TestingRunPlayground.TestingRunPlaygroundType testingRunPlaygroundType;
    private OriginalHttpResponse originalHttpResponse;
    String metricType;
    List<BasicDBObject> apiHitCountInfoList;

    public String getMetricType() {
        return metricType;
    }

    public void setMetricType(String metricType) {
        this.metricType = metricType;
    }

    int deltaUsage;

    public int getDeltaUsage() {
        return deltaUsage;
    }

    @Getter
    @Setter
    private String awsAccountIds;

    @Getter
    @Setter
    private String awsAccountId;

    @Getter
    @Setter
    private List<Map<String, Object>> accountMappings;

    // Per-role regions for the API Gateway connector. Returned next to
    // awsAccountIds, which older connectors still read on its own.
    @Getter
    @Setter
    private List<ApiGatewayRoleRegions> awsApiGConnectorRoleRegions;

    public String fetchAwsAccountIdsForApiGatewayLogging() {

        AccountSettings accountSettings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
        if (accountSettings != null && accountSettings.getAwsAccountIdsForApiGatewayLogging() != null) {
            awsAccountIds = accountSettings.getAwsAccountIdsForApiGatewayLogging();
        }
        if (accountSettings != null && accountSettings.getAwsApiGConnectorRoleRegions() != null) {
            awsApiGConnectorRoleRegions = accountSettings.getAwsApiGConnectorRoleRegions();
        }

        return Action.SUCCESS.toUpperCase();
    }

    public void setDeltaUsage(int deltaUsage) {
        this.deltaUsage = deltaUsage;
    }

    DataControlSettings dataControlSettings;
    BasicDBList metricsData;

    int deltaPeriodValue;
    String uuid;
    int currTime;
    OtpTestData otpTestData;
    RecordedLoginFlowInput recordedLoginFlowInput;
    LoginFlowStepsData loginFlowStepsData;
    int userId;
    Map<String, Object> valuesMap;
    String recordedLoginScreenshotRoleName;
    List<String> recordedLoginFlowScreenshotsBase64;
    Node node;
    List<Node> nodes;
    boolean removeZeroLevel;
    private List<MetricData> metricData;

    public String fetchDataControlSettings() {
        try {
            String prevCommand = "";
            String prevResult = "";
            if (dataControlSettings != null) {
                prevResult = dataControlSettings.getPostgresResult();
                prevCommand = dataControlSettings.getOldPostgresCommand();
            }
            dataControlSettings = DbLayer.fetchDataControlSettings(prevResult, prevCommand);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchDataControlSettings " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchCustomDataTypes() {
        try {
            List<CustomDataType> data = DbLayer.fetchCustomDataTypes();
            List<CustomDataTypeMapper> customDataTypeMappers = new ArrayList<>();
            for (CustomDataType customDataType: data) {
                customDataTypeMappers.add(new CustomDataTypeMapper(customDataType));
            }
            customDataTypes = customDataTypeMappers;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchCustomDataTypes " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAktoDataTypes() {
        try {
            aktoDataTypes = DbLayer.fetchAktoDataTypes();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchAktoDataTypes " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchCustomAuthTypes() {
        try {
            List<CustomAuthType> data = DbLayer.fetchCustomAuthTypes();
            List<CustomAuthTypeMapper> customAuthTypeMappers = new ArrayList<>();
            for (CustomAuthType customAuthType: data) {
                customAuthTypeMappers.add(new CustomAuthTypeMapper(customAuthType));
            }
            customAuthTypes = customAuthTypeMappers;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchCustomAuthTypes " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateApiCollectionNameForVxlan() {
        try {
            DbLayer.updateApiCollectionName(vxlanId, name);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateApiCollectionNameForVxlan " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateModuleInfo() {
        try {
            // Dashboard rows come from this heartbeat (lastHeartbeat + username), not from install logs.
            logEndpointShieldModuleIngest("updateModuleInfoForHeartbeat", moduleInfo);
            // read before DbLayer swaps moduleInfo for the stored document, which still holds installedApps from earlier heartbeats
            EndpointVulnReporter.DeviceApps deviceApps = EndpointVulnReporter.captureDeviceApps(moduleInfo);
            moduleInfo = DbLayer.updateModuleInfo(moduleInfo);
            EndpointVulnReporter.submitAppVulnerabilities(deviceApps, SkillThreatReporterV3.requestAuthToken());
            // TODO: in case of modules with fixed names, reset reboot value, if reboot true;
            StiCountAlert.checkStiCount();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateModuleInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkUpdateModuleInfo() {
        try {
            // a null list is an empty bulk here, as it is in DbLayer and the alerts below
            List<EndpointVulnReporter.DeviceApps> deviceApps = moduleInfoList == null ? Collections.emptyList()
                    : moduleInfoList.stream().map(EndpointVulnReporter::captureDeviceApps).filter(Objects::nonNull).collect(Collectors.toList());
            DbLayer.bulkUpdateModuleInfo(moduleInfoList);
            String authToken = SkillThreatReporterV3.requestAuthToken();
            deviceApps.forEach(device -> EndpointVulnReporter.submitAppVulnerabilities(device, authToken));
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in bulkUpdateModuleInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        TrafficCollectorAlert.checkOnHeartbeat(moduleInfoList);
        EndpointShieldInstallAlert.checkOnHeartbeat(moduleInfoList);
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAndUpdateModuleForReboot() {
        try {
            moduleInfoList = DbLayer.fetchAndUpdateModuleForReboot(moduleType, miniRuntimeName, moduleId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchAndUpdateModuleForReboot " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Endpoint Shield: the values an admin set for this device on the dashboard, and nothing else.
    // The agent reads them once at startup so a reinstall keeps the dashboard's settings.
    public String fetchModuleEnvOverrides() {
        try {
            envOverrides = DbLayer.fetchModuleEnvOverrides(moduleType, moduleId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchModuleEnvOverrides " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkUpdateAgenticSessionContext() {
        try {
            DbLayer.bulkUpsertAgenticSessionContext(sessionDocuments);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in bulkUpdateAgenticSessionContext " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }
    
    public String updateModuleInfoForHeartbeatV2() {
        try {
            logEndpointShieldModuleIngest("updateModuleInfoForHeartbeatV2", moduleInfo);
            EndpointVulnReporter.DeviceApps deviceApps = EndpointVulnReporter.captureDeviceApps(moduleInfo);
            moduleInfo = DbLayer.updateModuleInfoForHeartbeatV2(moduleInfo);
            EndpointVulnReporter.submitAppVulnerabilities(deviceApps, SkillThreatReporterV3.requestAuthToken());
            StiCountAlert.checkStiCount();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateModuleInfoForHeartbeat " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        TrafficCollectorAlert.checkOnHeartbeat(Collections.singletonList(moduleInfo));
        EndpointShieldInstallAlert.checkOnHeartbeat(Collections.singletonList(moduleInfo));
        return Action.SUCCESS.toUpperCase();
    }

    public String updateCidrList() {
        try {
            DbLayer.updateCidrList(cidrList);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateCidrList " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateDeviceDomainListDelta() {
        try {
            DbLayer.updateDeviceDomainListDelta(deviceId, domainKey, domainsToAdd, domainsToRemove);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateDeviceDomainListDelta " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateAccountDomains() {
        try {
            DbLayer.updateAccountDomainsDelta(domainKey, domainsToAdd, domainsToRemove);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateAccountDomains " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchDeviceDomainConfig() {
        try {
            deviceDomainConfig = DbLayer.fetchDeviceDomainConfig(deviceId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchDeviceDomainConfig " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAccountSettings() {
        try {
            int accountId = Context.accountId.get();
            accountSettings = DbLayer.fetchAccountSettings(accountId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchAccountSettings " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    EndpointShieldSettings endpointShieldSettings;

    public String fetchEndpointShieldSettings() {
        try {
            int accountId = Context.accountId.get();
            AccountSettings settings = DbLayer.fetchAccountSettings(accountId);
            endpointShieldSettings = settings != null ? settings.getEndpointShieldSettings() : null;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchEndpointShieldSettings " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public EndpointShieldSettings getEndpointShieldSettings() { return endpointShieldSettings; }
    public void setEndpointShieldSettings(EndpointShieldSettings endpointShieldSettings) { this.endpointShieldSettings = endpointShieldSettings; }

    public String fetchDatadogForwarderConfig() {
        try {
            int accountId = Context.accountId.get();
            String configId = Config.DatadogForwarderConfig.CONFIG_ID + "_" + accountId;
            datadogForwarderConfig = (Config.DatadogForwarderConfig) ConfigsDao.instance.findOne(
                com.mongodb.client.model.Filters.eq("_id", configId)
            );
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchDatadogForwarderConfig " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchModelApiKey() {
        try {
            modelApiKeyConfig = DbLayer.fetchModelApiKey();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchModelApiKey " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // If adding a new field to ApiInfo, exclude it in struts.xml excludeProperties if not needed in response
    public String fetchApiInfos() {
        try {
            loggerMaker.error("init fetchApiInfos account id: " + Context.accountId.get());
            apiInfos = DbLayer.fetchApiInfos();
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.error("fetchApiInfos account id: " + Context.accountId.get());
            loggerMaker.errorAndAddToDb(e, "error in fetchApiInfos " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    @Getter @Setter
    private ApiInfoKey lastApiInfoKey;
    @Getter @Setter
    List<ApiInfo> apiInfoRateLimits = new ArrayList<>();

    public String fetchApiRateLimits() {
        try {
            loggerMaker.info("init fetchApiRateLimits account id: " + Context.accountId.get());
            apiInfoRateLimits = DbLayer.fetchApiRateLimits(lastApiInfoKey);
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.error("fetchApiRateLimits account id: " + Context.accountId.get());
            loggerMaker.errorAndAddToDb(e, "error in fetchApiRateLimits" + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiInfosByCollection() {
        try {
            apiInfos = DbLayer.fetchApiInfosByCollection(apiCollectionId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchApiInfosByCollection " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchNonTrafficApiInfos() {
        try {
            apiInfos = DbLayer.fetchNonTrafficApiInfos();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchNonTrafficApiInfos " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchWebSocketApiInfos() {
        try {
            List<ApiInfo> allApiInfos = DbLayer.fetchApiInfosByCollection(apiCollectionId);
            apiInfos = allApiInfos.stream()
                .filter(ApiInfo::getIsConnectionString)
                .collect(Collectors.toList());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchWebSocketApiInfos " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    @Getter @Setter
    private Map<String, Object> webSocketInfoWithUrl;

    public String fetchWebSocketApiInfosWithUrls() {
        try {
            List<ApiInfo> allApiInfos = DbLayer.fetchApiInfosByCollection(apiCollectionId);
            List<ApiInfo> wsApiInfos = allApiInfos.stream()
                .filter(ApiInfo::getIsConnectionString)
                .collect(Collectors.toList());
            
            if (wsApiInfos.isEmpty()) {
                return Action.SUCCESS.toUpperCase();
            }
            
            ApiCollection apiCollection = DbLayer.fetchApiCollectionMeta(apiCollectionId);
            String hostName = apiCollection != null ? apiCollection.getHostName() : "";
            
            ApiInfo wsInfo = wsApiInfos.get(0);
            webSocketInfoWithUrl = new HashMap<>();
            webSocketInfoWithUrl.put("apiInfo", wsInfo);
            webSocketInfoWithUrl.put("url", wsInfo.getId().getUrl());
            webSocketInfoWithUrl.put("method", wsInfo.getId().getMethod());
            webSocketInfoWithUrl.put("apiCollectionId", wsInfo.getId().getApiCollectionId());
            
            String fullUrl = buildFullUrl(hostName, wsInfo.getId().getUrl());
            webSocketInfoWithUrl.put("connectionUrl", fullUrl);
            webSocketInfoWithUrl.put("hostName", hostName);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchWebSocketApiInfosWithUrls " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    private String buildFullUrl(String hostName, String path) {
        if (hostName == null || hostName.isEmpty()) {
            return path;
        }
        
        // Prefer wss:// (secure WebSocket) as default for localhost testing
        String protocol = "wss://";
        if (hostName.contains("https") || hostName.contains("wss")) {
            protocol = "wss://";
            hostName = hostName.replace("https://", "").replace("wss://", "");
        } else if (hostName.contains("http") || hostName.contains("ws://")) {
            // Only use ws:// if explicitly specified
            protocol = "ws://";
            hostName = hostName.replace("http://", "").replace("ws://", "");
        }
        
        return protocol + hostName + path;
    }

    TrafficCollectorMetrics trafficCollectorMetrics = null;
    public String updateTrafficCollectorMetrics() {
        if (trafficCollectorMetrics == null) {
            loggerMaker.errorAndAddToDb("trafficCollectorMetrics is null");
            return Action.SUCCESS.toUpperCase();
        }

        // update heartbeat
        try {
            TrafficCollectorInfoDao.instance.updateHeartbeat(trafficCollectorMetrics.getId(), trafficCollectorMetrics.getRuntimeId());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error while updating heartbeat: " + e);
        }

        // Heartbeat above is always kept; the metrics write below is skipped when DISABLE_LOG_WRITES is set.
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }

        // update metrics
        try {
            TrafficCollectorMetricsDao.instance.updateCount(trafficCollectorMetrics);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error while updating count of traffic collector metrics: " + e);
        }

        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteApiInfo() {
        int accountId = Context.accountId.get();
        try {
            List<ApiInfo> apiInfos = new ArrayList<>();
            for (BasicDBObject obj: apiInfoList) {
                String json = obj.toJson();
                //loggerMaker.infoAndAddToDb("Fast-discovery: Converting JSON to ApiInfo: " + json);
                ApiInfo apiInfo = objectMapper.readValue(json, ApiInfo.class);
                applyConnectionStringFlag(apiInfo, obj);
                //loggerMaker.infoAndAddToDb("Fast-discovery: ApiInfo after conversion - id=" + apiInfo.getId());
                ApiInfoKey id = apiInfo.getId();
                
                // Skip URLs based on validation rules (use 0 for response code as it's not available in ApiInfo)
                if (DataInsertionPreChecks.shouldSkipUrl(accountId, id.getUrl(), 0)) {
                    continue;
                }

                if (accountId != 1736798101 && UsageMetricCalculator.getDeactivated().contains(id.getApiCollectionId())) {
                    continue;
                }
                if (id.getApiCollectionId() == 0) {
                    continue;
                }
                if (URLMethods.Method.OPTIONS.equals(id.getMethod()) || URLMethods.Method.OTHER.equals(id.getMethod())) {
                    continue;
                }
                if (accountId == 1721887185 && (id.getApiCollectionId() == 1991121043 || id.getApiCollectionId() == -1134993740)  && !id.getMethod().equals(Method.OPTIONS))  {
                    loggerMaker.infoAndAddToDb("auth types for endpoint from runtime " + id.getUrl() + " " + id.getMethod() + " : " + apiInfo.getAllAuthTypesFound());
                }
                apiInfos.add(apiInfo);
            }
            if (apiInfos!=null && !apiInfos.isEmpty()) {
                SingleTypeInfo.fetchCustomAuthTypes(accountId);
                service.schedule(new Runnable() {
                    public void run() {
                        Context.accountId.set(accountId);
                        List<CustomAuthType> customAuthTypes = SingleTypeInfo.getCustomAuthType(accountId);
                        CustomAuthUtil.calcAuth(apiInfos, customAuthTypes, accountId == 1721887185);
                        DbLayer.bulkWriteApiInfo(apiInfos);
                    }
                }, 0, TimeUnit.SECONDS);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in bulkWriteApiInfo " + e.toString());
            if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.insertDataSecondary(apiInfoList, "bulkWriteApiInfo", Context.accountId.get());
            }
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    private void applyConnectionStringFlag(ApiInfo apiInfo, BasicDBObject obj) {
        if (apiInfo.getIsConnectionString()) {
            return;
        }

        String type = obj.getString("type");
        if (type == null || type.isEmpty()) {
            type = apiInfo.getApiType();
        }

        int statusCode = 0;
        Object statusCodeObj = obj.get("statusCode");
        if (statusCodeObj instanceof Number) {
            statusCode = ((Number) statusCodeObj).intValue();
        } else if (apiInfo.getResponseCodes() != null && apiInfo.getResponseCodes().contains(101)) {
            statusCode = 101;
        }

        String payload = obj.getString("payload");
        if (HttpResponseParams.isWebSocketHandshake(type, statusCode, payload)) {
            apiInfo.setIsConnectionString(true);
        }
    }

    public String writeApiSequences() {
        if (apiSequencesList == null || apiSequencesList.isEmpty()) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            List<WriteModel<ApiSequences>> writeModels = new ArrayList<>();
            for (ApiSequences seq : apiSequencesList) {
                Bson filter = Filters.and(
                        Filters.eq(ApiSequences.API_COLLECTION_ID, seq.getApiCollectionId()),
                        Filters.eq(ApiSequences.PATHS, seq.getPaths())
                );
                int now = Context.now();
                List<Bson> pipeline = Arrays.asList(
                        new Document("$set", new Document()
                                .append(ApiSequences.TRANSITION_COUNT, new Document("$add", Arrays.asList(
                                        new Document("$ifNull", Arrays.asList("$" + ApiSequences.TRANSITION_COUNT, 0)),
                                        seq.getTransitionCount()
                                )))
                                .append(ApiSequences.PREV_STATE_COUNT, new Document("$add", Arrays.asList(
                                        new Document("$ifNull", Arrays.asList("$" + ApiSequences.PREV_STATE_COUNT, 0)),
                                        seq.getPrevStateCount()
                                )))
                                .append(ApiSequences.LAST_STATE_COUNT, new Document("$add", Arrays.asList(
                                        new Document("$ifNull", Arrays.asList("$" + ApiSequences.LAST_STATE_COUNT, 0)),
                                        seq.getLastStateCount()
                                )))
                                .append(ApiSequences.LAST_UPDATED_AT, now)
                                .append(ApiSequences.CREATED_AT, new Document("$ifNull", Arrays.asList("$" + ApiSequences.CREATED_AT, now)))
                                .append(ApiSequences.IS_ACTIVE, new Document("$ifNull", Arrays.asList("$" + ApiSequences.IS_ACTIVE, true)))
                        ),
                        new Document("$set", new Document()
                                .append(ApiSequences.PROBABILITY,
                                        new Document("$cond", Arrays.asList(
                                                new Document("$gt", Arrays.asList("$" + ApiSequences.PREV_STATE_COUNT, 0)),
                                                new Document("$divide", Arrays.asList("$" + ApiSequences.TRANSITION_COUNT, "$" + ApiSequences.PREV_STATE_COUNT)),
                                                0
                                        )))
                                .append(ApiSequences.PRECEDENCE_SCORE,
                                        new Document("$cond", Arrays.asList(
                                                new Document("$gt", Arrays.asList("$" + ApiSequences.LAST_STATE_COUNT, 0)),
                                                new Document("$divide", Arrays.asList("$" + ApiSequences.TRANSITION_COUNT, "$" + ApiSequences.LAST_STATE_COUNT)),
                                                0
                                        )))
                        )
                );
                writeModels.add(new UpdateOneModel<>(filter, pipeline, new UpdateOptions().upsert(true)));
            }
            ApiSequencesDao.instance.getMCollection().bulkWrite(writeModels, new BulkWriteOptions().ordered(false));
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in writeApiSequences: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String writeSequenceCounts() {
        if (sequenceCounts == null || sequenceCounts.isEmpty()) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            ApiSequencesDao.instance.incrementSequences(sequenceCounts);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in writeSequenceCounts: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSequenceRules() {
        try {
            apiSequencesList = ApiSequencesDao.instance.findSequenceRules();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchSequenceRules: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Paging for fetchKnownSequenceSteps: rows of sequenceOrder after lastSeqKey; lastSeqKey comes back null after the last page
    @Getter @Setter
    private int sequenceOrder;
    @Getter @Setter
    private String lastSeqKey;

    public String fetchKnownSequenceSteps() {
        try {
            List<ApiSequences> page = ApiSequencesDao.instance.findKnownStepsPage(sequenceOrder, lastSeqKey);
            lastSeqKey = page.size() < ApiSequencesDao.KNOWN_STEPS_PAGE_SIZE ? null : page.get(page.size() - 1).getSeqKey();
            apiSequencesList = new ArrayList<>();
            for (ApiSequences row : page) {
                if (ApiSequencesDao.isKnownStep(row)) apiSequencesList.add(row);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchKnownSequenceSteps: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiSequences() {
        try {
            apiSequencesList = ApiSequencesDao.instance.findAll(new BasicDBObject(), skip, 1000, null);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchApiSequences: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteSti() {
        loggerMaker.infoAndAddToDb("bulkWriteSti called");
        int accId = Context.accountId.get();

        Set<Integer> ignoreHosts = new HashSet<>();
        try {
            ignoreHosts = HostFilter.getCollectionSet(accId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in getting ignore host ids " + e.toString());
        }
        if (ignoreHosts == null) {
            ignoreHosts = new HashSet<>();
        }

        if (kafkaUtils.isWriteEnabled()) {

            try {
                    Set<Integer> indicesToDelete = new HashSet<>();
                    int i = 0;
                    for (BulkUpdates bulkUpdate : writesForSti) {
                        boolean ignore = false;
                        int apiCollectionId = -1;
                        int responseCode = 0; // Default to 0 if not provided
                        String url = null, method = null, param = null;
                        Boolean isHeader = true;
                        String subType = null;
                        for (Map.Entry<String, Object> entry : bulkUpdate.getFilters().entrySet()) {
                            if (entry.getKey().equalsIgnoreCase(SingleTypeInfo._API_COLLECTION_ID)) {
                                String valStr = entry.getValue().toString();
                                int val = Integer.valueOf(valStr);
                                apiCollectionId = val;
                                if (ignoreHosts.contains(val)) {
                                    ignore = true;
                                }
                                if(accId != 1736798101 && UsageMetricCalculator.getDeactivated().contains(apiCollectionId)){
                                    ignore = true;
                                }
                                if(apiCollectionId == 0){
                                    ignore = true;
                                }
                            } else if(entry.getKey().equalsIgnoreCase(SingleTypeInfo._URL)){
                                url = entry.getValue().toString();
                            } else if(entry.getKey().equalsIgnoreCase(SingleTypeInfo._RESPONSE_CODE)){
                                String valStr = entry.getValue().toString();
                                responseCode = Integer.valueOf(valStr);
                            } else if(entry.getKey().equalsIgnoreCase(SingleTypeInfo._METHOD)){
                                method = entry.getValue().toString();
                                if ("OPTIONS".equals(method) || "CONNECT".equals(method)) {
                                    ignore = true;
                                }
                            } else if(entry.getKey().equalsIgnoreCase(SingleTypeInfo._PARAM)){
                                param = entry.getValue().toString();
                            } else if(entry.getKey().equalsIgnoreCase(SingleTypeInfo._IS_HEADER)){
                                isHeader = Boolean.valueOf(entry.getValue().toString());
                            } else if(entry.getKey().equalsIgnoreCase(SingleTypeInfo.SUB_TYPE)){
                                subType = entry.getValue().toString();
                            }
                        }

                        // Filter out ignored headers
                        if (isHeader && param != null && com.akto.util.filter.HeaderFilter.shouldIgnoreHeader(param)) {
                            ignore = true;
                        }

                        // Filter for account 1759386565: ignore template URLs
                        if (accId == Constants.MERGED_URLS_FILTER_ACCOUNT_ID && url != null && APICatalog.isStringTemplateUrl(url)) {
                            loggerMaker.infoAndAddToDb("skipping for 1759386565 " + url);
                            ignore = true;
                        }

                        // Filter for account 1736798101: ignore updates with isHeader=false and specific subTypes
                        if (accId == 1736798101 && !isHeader && subType != null) {
                            if (IGNORED_SUB_TYPES.contains(subType.toUpperCase())) {
                                ignore = true;
                            }
                        }
                        // Check URL skip rules after we have all the parameters
                        if (url != null && DataInsertionPreChecks.shouldSkipUrl(accId, url, responseCode)) {
                            ignore = true;
                        }
                        if (!ignore && apiCollectionId != -1 && url != null && method != null && param!=null) {
                            boolean isNew = ParamFilter.isNewEntry(accId, apiCollectionId, url, method, param);
                            if (!isNew) {
                                ignore = true;
                            }
                        }
                        if(ignore){
                            indicesToDelete.add(i);
                        }
                        i++;
                    }

                    if (writesForSti != null && !writesForSti.isEmpty() &&
                            indicesToDelete != null && !indicesToDelete.isEmpty()) {
                        int size = writesForSti.size();
                        List<BulkUpdates> tempWrites = new ArrayList<>();
                        for (int index = 0; index < size; index++) {
                            if (indicesToDelete.contains(index)) {
                                continue;
                            }
                            tempWrites.add(writesForSti.get(index));
                        }
                        writesForSti = tempWrites;
                        int newSize = writesForSti.size();
                        loggerMaker.infoAndAddToDb(String.format("Original writes: %d Final writes: %d", size, newSize));
                    }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "error in ignore STI updates " + e.toString());
                e.printStackTrace();
            }

            if (writesForSti != null && !writesForSti.isEmpty()) {
                kafkaUtils.insertData(writesForSti, "bulkWriteSti", accId);
            }

        } else {
            loggerMaker.infoAndAddToDb("Entering writes size: " + writesForSti.size());
            try {
                ArrayList<WriteModel<SingleTypeInfo>> writes = new ArrayList<>();
                int ignoreCount =0;
                for (BulkUpdates bulkUpdate: writesForSti) {
                    List<Bson> filters = new ArrayList<>();
                    boolean ignore = false;
                    String url = null;
                    int responseCode = 0; // Default to 0 if not provided
                    Boolean isHeader = true;
                    String subType = null;
                    for (Map.Entry<String, Object> entry : bulkUpdate.getFilters().entrySet()) {
                        if (entry.getKey().equalsIgnoreCase("isUrlParam")) {
                            continue;
                        }
                        if (entry.getKey().equalsIgnoreCase("url")) {
                            url = entry.getValue().toString();
                            filters.add(Filters.eq(entry.getKey(), entry.getValue()));
                        } else if (entry.getKey().equalsIgnoreCase("responseCode")) {
                            String valStr = entry.getValue().toString();
                            responseCode = Integer.valueOf(valStr);
                            filters.add(Filters.eq(entry.getKey(), responseCode));
                        } else if (entry.getKey().equalsIgnoreCase("apiCollectionId")) {
                            String valStr = entry.getValue().toString();
                            int val = Integer.valueOf(valStr);
                            if (ignoreHosts.contains(val)) {
                                ignore = true;
                                break;
                            }
                            if (val == 0) {
                                ignore = true;
                                break;
                            }
                            filters.add(Filters.eq(entry.getKey(), val));
                        } else if (entry.getKey().equalsIgnoreCase(SingleTypeInfo._IS_HEADER)) {
                            isHeader = Boolean.valueOf(entry.getValue().toString());
                            filters.add(Filters.eq(entry.getKey(), entry.getValue()));
                        } else if (entry.getKey().equalsIgnoreCase(SingleTypeInfo.SUB_TYPE)) {
                            subType = entry.getValue().toString();
                            filters.add(Filters.eq(entry.getKey(), entry.getValue()));
                        } else {
                            filters.add(Filters.eq(entry.getKey(), entry.getValue()));
                        }
                    }

                    // Filter for account 1759386565: ignore template URLs
                    if (accId == Constants.MERGED_URLS_FILTER_ACCOUNT_ID && url != null && APICatalog.isStringTemplateUrl(url)) {
                        loggerMaker.infoAndAddToDb("skipping for 1759386565 " + url);
                        ignore = true;
                    }

                    // Filter for account 1736798101: ignore updates with isHeader=false and specific subTypes
                    if (accId == 1736798101 && !isHeader && subType != null) {
                        if (IGNORED_SUB_TYPES.contains(subType.toUpperCase())) {
                            ignore = true;
                        }
                    }

                    // Check URL skip rules after processing
                    if (!ignore && url != null && DataInsertionPreChecks.shouldSkipUrl(accId, url, responseCode)) {
                        ignore = true;
                    }
                    if (ignore) {
                        ignoreCount++;
                        continue;
                    }
                    List<Boolean> urlParamQuery;
                    if ((Boolean) bulkUpdate.getFilters().get("isUrlParam") == true) {
                        urlParamQuery = Collections.singletonList(true);
                    } else {
                        urlParamQuery = Arrays.asList(false, null);
                    }
                    filters.add(Filters.in("isUrlParam", urlParamQuery));
                    List<String> updatePayloadList = bulkUpdate.getUpdates();
    
                    List<Bson> updates = new ArrayList<>();
                    boolean isDeleteWrite = false;
                    for (String payload: updatePayloadList) {
                        Map<String, Object> json = gson.fromJson(payload, Map.class);
                        String operation = (String) json.get("op");
                        if (operation.equalsIgnoreCase("delete")) {
                            isDeleteWrite = true;
                        } else {
                            String field = (String) json.get("field");
                            Double val = (Double) json.get("val");
                            if (field.equalsIgnoreCase("count")) {
                                updates.add(Updates.inc(field, val.intValue()));
                            } else if (field.equalsIgnoreCase("timestamp")) {
                                updates.add(Updates.setOnInsert(field, val.intValue()));
                            } else if (field.equalsIgnoreCase(SingleTypeInfo.LAST_SEEN)) {
                                updates.add(Updates.max(field, val.longValue()));
                            } else if (field.equalsIgnoreCase(SingleTypeInfo.MAX_VALUE)) {
                                updates.add(Updates.max(field, val.longValue()));
                            } else if (field.equalsIgnoreCase(SingleTypeInfo.MIN_VALUE)) {
                                updates.add(Updates.min(field, val.longValue()));
                            } else if (field.equalsIgnoreCase("collectionIds")) {
                                updates.add(Updates.setOnInsert(field, Arrays.asList(val.intValue())));
                            }
                        }
                    }

                    if (isDeleteWrite) {
                        writes.add(
                                new DeleteOneModel<>(Filters.and(filters), new DeleteOptions())
                        );
                    } else {
                        writes.add(
                                new UpdateOneModel<>(Filters.and(filters), Updates.combine(updates), new UpdateOptions().upsert(true))
                        );
                    }
                }

                loggerMaker.infoAndAddToDb(String.format("Consumer data: %d ignored: %d writes: %d", writesForSti.size(), ignoreCount, writes.size()));

                if (writes != null && !writes.isEmpty()) {
                    DbLayer.bulkWriteSingleTypeInfo(writes);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteSti " + e.toString());
                return Action.ERROR.toUpperCase();
            }
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteSampleData() {
        int accId = Context.accountId.get();
        if (kafkaUtils.isWriteEnabled()) {
            try {
                Set<Integer> indicesToDelete = new HashSet<>();
                int i = 0;
                for (BulkUpdates bulkUpdate : writesForSampleData) {
                    Map<String, Object> mObj = (Map) bulkUpdate.getFilters().get("_id");
                    if (mObj != null) {
                        int apiCollectionId = Integer.valueOf(mObj.get("apiCollectionId").toString());
                        String url = (String) mObj.get("url");
                        String method = (String) mObj.get("method");
                        if (url != null && method != null && !ParamFilter.isNewEntry(accId, apiCollectionId, url,
                                method, ParamFilter.BLOOM_PARAM_SAMPLE_DATA)) {
                            indicesToDelete.add(i);
                        }
                    }
                    i++;
                }
                if (writesForSampleData != null && !writesForSampleData.isEmpty() && !indicesToDelete.isEmpty()) {
                    int size = writesForSampleData.size();
                    List<BulkUpdates> tempWrites = new ArrayList<>();
                    for (int index = 0; index < size; index++) {
                        if (!indicesToDelete.contains(index)) {
                            tempWrites.add(writesForSampleData.get(index));
                        }
                    }
                    writesForSampleData = tempWrites;
                    loggerMaker.infoAndAddToDb(
                            String.format("Original writes: %d Final writes: %d", size, writesForSampleData.size()));
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "error in ignore sample data updates " + e.toString());
            }
            if (writesForSampleData != null && !writesForSampleData.isEmpty()) {
                kafkaUtils.insertData(writesForSampleData, "bulkWriteSampleData", accId);
            }
        } else {
            try {
                loggerMaker.infoAndAddToDb("bulkWriteSampleData called");
                ArrayList<WriteModel<SampleData>> writes = new ArrayList<>();
                for (BulkUpdates bulkUpdate: writesForSampleData) {
                    Map<String, Object> mObj = (Map) bulkUpdate.getFilters().get("_id");
                    String apiCollectionIdStr = mObj.get("apiCollectionId").toString();
                    int apiCollectionId = Integer.valueOf(apiCollectionIdStr);

                    if(accId != 1736798101 && UsageMetricCalculator.getDeactivated().contains(apiCollectionId)){
                        continue;
                    }

                    String bucketEndEpochStr = mObj.get("bucketEndEpoch").toString();
                    int bucketEndEpoch = Integer.valueOf(bucketEndEpochStr);

                    String bucketStartEpochStr = mObj.get("bucketStartEpoch").toString();
                    int bucketStartEpoch = Integer.valueOf(bucketStartEpochStr);

                    String responseCodeStr = mObj.get("responseCode").toString();
                    int responseCode = Integer.valueOf(responseCodeStr);

                    String url = (String) mObj.get("url");
                    String method = (String) mObj.get("method");

                    // Debug logging for specific collections and wallet APIs
                    if ((apiCollectionId == 1967507934 || apiCollectionId == -813289937) && url != null) {
                        loggerMaker.infoAndAddToDb("bulkWriteSampleData: Processing sample for apiCollectionId=" + apiCollectionId +
                            ", url=" + url + ", method=" + method + ", responseCode=" + responseCode);
                    }

                    // Skip URLs based on validation rules
                    if (DataInsertionPreChecks.shouldSkipUrl(accId, url, responseCode)) {
                        continue;
                    }

                    if ("OPTIONS".equals(method) || "CONNECT".equals(method)) {
                        continue;
                    }

                    Bson filters = Filters.and(Filters.eq("_id.apiCollectionId", apiCollectionId),
                            Filters.eq("_id.bucketEndEpoch", bucketEndEpoch),
                            Filters.eq("_id.bucketStartEpoch", bucketStartEpoch),
                            Filters.eq("_id.method", method),
                            Filters.eq("_id.responseCode", responseCode),
                            Filters.eq("_id.url", url));
                    List<String> updatePayloadList = bulkUpdate.getUpdates();
                    SampleDataLogs.printLog(apiCollectionId, method, url);

                    List<Bson> updates = new ArrayList<>();
                    for (String payload: updatePayloadList) {
                        Map<String, Object> json = gson.fromJson(payload, Map.class);
                        String field = (String) json.get("field");
                        UpdatePayload updatePayload;
                        if (field.equals("collectionIds")) {
                            List<Double> dVal = (List) json.get("val");
                            List<Integer> val = new ArrayList<>();
                            for (int i = 0; i < dVal.size(); i++) {
                                val.add(dVal.get(i).intValue());
                            }
                            updates.add(Updates.setOnInsert(field, val));
                        } else if(field.equals(SampleData.SAMPLES)){
                            List<String> dVal = (List) json.get("val");
                            RedactAlert.submitSampleDataForChecking(dVal, apiCollectionId, method, url);
                            SampleDataLogs.insertCount(apiCollectionId, method, url, dVal.size());

                            // Debug logging for wallet API samples
                            if ((apiCollectionId == 1967507934 || apiCollectionId == -813289937) && url != null) {
                                loggerMaker.infoAndAddToDb("bulkWriteSampleData: Adding " + dVal.size() + " samples for apiCollectionId=" +
                                    apiCollectionId + ", url=" + url + ", method=" + method);
                            }

                            updatePayload = new UpdatePayload((String) json.get("field"), dVal , (String) json.get("op"));
                            updates.add(Updates.pushEach(updatePayload.getField(), dVal, new PushOptions().slice(-10)));
                        } else {
                            List<String> dVal = (List) json.get("val");
                            updatePayload = new UpdatePayload((String) json.get("field"), dVal , (String) json.get("op"));
                            updates.add(Updates.pushEach(updatePayload.getField(), dVal, new PushOptions().slice(-10)));
                        }
                    }
                    writes.add(
                            new UpdateOneModel<>(filters, Updates.combine(updates), new UpdateOptions().upsert(true))
                    );
                }
                if(writes!=null && !writes.isEmpty()){
                    DbLayer.bulkWriteSampleData(writes);
                    loggerMaker.infoAndAddToDb("bulkWriteSampleData: Successfully wrote " + writes.size() + " sample updates to MongoDB");
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteSampleData " + e.toString());
                e.printStackTrace();
                return Action.ERROR.toUpperCase();
            }
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteSensitiveSampleData() {
        int accId = Context.accountId.get();
        if (kafkaUtils.isWriteEnabled()) {
            try {
                Set<Integer> indicesToDelete = new HashSet<>();
                int i = 0;
                for (BulkUpdates bulkUpdate : writesForSensitiveSampleData) {
                    boolean isDeleteWrite = false;
                    for (String payload : bulkUpdate.getUpdates()) {
                        Map<String, Object> json = gson.fromJson(payload, Map.class);
                        if ("delete".equalsIgnoreCase((String) json.get("op"))) {
                            isDeleteWrite = true;
                            break;
                        }
                    }
                    if (!isDeleteWrite) {
                        int apiCollectionId = 0;
                        String url = null;
                        String method = null;
                        for (Map.Entry<String, Object> entry : bulkUpdate.getFilters().entrySet()) {
                            if (entry.getKey().equalsIgnoreCase("_id.apiCollectionId")) {
                                apiCollectionId = Integer.valueOf(entry.getValue().toString());
                            } else if (entry.getKey().equalsIgnoreCase("_id.url")) {
                                url = entry.getValue().toString();
                            } else if (entry.getKey().equalsIgnoreCase("_id.method")) {
                                method = entry.getValue().toString();
                            }
                        }
                        if (url != null && method != null && apiCollectionId != 0 && !ParamFilter.isNewEntry(accId,
                                apiCollectionId, url, method, ParamFilter.BLOOM_PARAM_SENSITIVE_SAMPLE_DATA)) {
                            indicesToDelete.add(i);
                        }
                    }
                    i++;
                }
                if (writesForSensitiveSampleData != null && !writesForSensitiveSampleData.isEmpty()
                        && !indicesToDelete.isEmpty()) {
                    int size = writesForSensitiveSampleData.size();
                    List<BulkUpdates> tempWrites = new ArrayList<>();
                    for (int index = 0; index < size; index++) {
                        if (!indicesToDelete.contains(index)) {
                            tempWrites.add(writesForSensitiveSampleData.get(index));
                        }
                    }
                    writesForSensitiveSampleData = tempWrites;
                    loggerMaker.infoAndAddToDb(String.format("Original writes: %d Final writes: %d", size,
                            writesForSensitiveSampleData.size()));
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "error in ignore sensitive sample data updates " + e.toString());
            }
            if (writesForSensitiveSampleData != null && !writesForSensitiveSampleData.isEmpty()) {
                kafkaUtils.insertData(writesForSensitiveSampleData, "bulkWriteSensitiveSampleData", accId);
            }
        } else {
            try {
                loggerMaker.infoAndAddToDb("bulkWriteSensitiveSampleData called");
                ArrayList<WriteModel<SensitiveSampleData>> writes = new ArrayList<>();
                for (BulkUpdates bulkUpdate: writesForSensitiveSampleData) {
                    Bson filters = Filters.empty();
                    int apiCollectionId = 0;
                    boolean ignore = false;
                    String url = null;
                    for (Map.Entry<String, Object> entry : bulkUpdate.getFilters().entrySet()) {
                        if (entry.getKey().equalsIgnoreCase("_id.apiCollectionId") ) {
                            String valStr = entry.getValue().toString();
                            int val = Integer.valueOf(valStr);
                            apiCollectionId = val;
                            if(accId != 1736798101 && UsageMetricCalculator.getDeactivated().contains(apiCollectionId)){
                                ignore = true;
                                break;
                            }
                            filters = Filters.and(filters, Filters.eq(entry.getKey(), val));
                        } else if(entry.getKey().equalsIgnoreCase("_id.responseCode")) {
                            String valStr = entry.getValue().toString();
                            int val = Integer.valueOf(valStr);
                            filters = Filters.and(filters, Filters.eq(entry.getKey(), val));
                        } else if(entry.getKey().equalsIgnoreCase("_id.url")) {
                            url = entry.getValue().toString();
                            // Skip URLs based on validation rules (use 0 for response code)
                            if (DataInsertionPreChecks.shouldSkipUrl(accId, url, 0)) {
                                ignore = true;
                                break;
                            }
                            filters = Filters.and(filters, Filters.eq(entry.getKey(), entry.getValue()));
                        } else {
                            filters = Filters.and(filters, Filters.eq(entry.getKey(), entry.getValue()));
                            try {
                                String key = entry.getKey();
                                String value = (String) entry.getValue();
                                if ("_id.method".equals(key)
                                        && ("OPTIONS".equals(value) || "CONNECT".equals(value))) {
                                    ignore = true;
                                    break;
                                }
                            } catch (Exception e){
                            }
                        }
                    }

                    if(ignore){
                        continue;
                    }

                    List<String> updatePayloadList = bulkUpdate.getUpdates();
    
                    boolean isDeleteWrite = false;
                    List<Bson> updates = new ArrayList<>();
    
                    for (String payload: updatePayloadList) {
                        Map<String, Object> json = gson.fromJson(payload, Map.class);
                        String operation = (String) json.get("op");
                        if (operation.equalsIgnoreCase("delete")) {
                            isDeleteWrite = true;
                        } else {
                            String field = (String) json.get("field");
                            Bson bson;
                            if (field.equals("collectionIds")) {
                                List<Double> dVal = (List) json.get("val");
                                List<Integer> val = new ArrayList<>();
                                for (int i = 0; i < dVal.size(); i++) {
                                    val.add(dVal.get(i).intValue());
                                }
                                
                                bson = Updates.setOnInsert(field, val);
                            } else {
                                bson = Updates.pushEach((String) json.get("field"), (ArrayList) json.get("val"), new PushOptions().slice(-1 * SensitiveSampleData.cap));
                            }    
                            updates.add(bson);
                        }
                    }
    
                    if (isDeleteWrite) {
                        writes.add(
                            new DeleteOneModel<>(filters, new DeleteOptions())
                        );
                    } else {
                        RedactAlert.submitSensitiveSampleDataCall(apiCollectionId);
                        writes.add(
                            new UpdateOneModel<>(filters, Updates.combine(updates), new UpdateOptions().upsert(true))
                        );
                    }
                }
                if(writes!=null && !writes.isEmpty()){
                    DbLayer.bulkWriteSensitiveSampleData(writes);
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteSensitiveSampleData " + e.toString());
                return Action.ERROR.toUpperCase();
            }
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteTrafficInfo() {
        if (kafkaUtils.isWriteEnabled()) {
            int accId = Context.accountId.get();
            kafkaUtils.insertDataTraffic(writesForTrafficInfo, "bulkWriteTrafficInfo", accId);
        } else {
            try {
                loggerMaker.infoAndAddToDb("bulkWriteTrafficInfo called");
                ArrayList<WriteModel<TrafficInfo>> writes = new ArrayList<>();
                for (BulkUpdates bulkUpdate: writesForTrafficInfo) {
                    Bson filters = Filters.eq("_id", bulkUpdate.getFilters().get("_id"));
                    List<String> updatePayloadList = bulkUpdate.getUpdates();
    
                    List<Bson> updates = new ArrayList<>();                
                    for (String payload: updatePayloadList) {
                        Map<String, Object> json = gson.fromJson(payload, Map.class);
    
                        String field = (String) json.get("field");
                        if (field.equals("collectionIds")) {
                            List<Double> dVal = (List) json.get("val");
                            List<Integer> val = new ArrayList<>();
                            for (int i = 0; i < dVal.size(); i++) {
                                val.add(dVal.get(i).intValue());
                            }
                            updates.add(Updates.setOnInsert(field, val));
                        } else {
                            Double dVal = (Double) json.get("val");
                            UpdatePayload updatePayload = new UpdatePayload((String) json.get("field"), dVal.intValue() , (String) json.get("op"));
                            updates.add(Updates.inc(updatePayload.getField(), (Integer) updatePayload.getVal()));
                        }
                    }
    
                    writes.add(
                            new UpdateOneModel<>(filters, Updates.combine(updates), new UpdateOptions().upsert(true))
                    );
                }
                DbLayer.bulkWriteTrafficInfo(writes);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteTrafficInfo " + e.toString());
                return Action.ERROR.toUpperCase();
            }
        }
        return Action.SUCCESS.toUpperCase();
    }

    /**
     * log_write_seconds{type, path, account_id}: time this request spent on its log write.
     * type = the triggerMethod the record carries in Kafka, so it lines up with kafka_published_total{type}.
     */
    private static void logWrite(String type, String path, long writeStart) {
        KafkaFlowMetrics.recordLogWrite(type, path, Context.accountId.get(), writeStart);
    }

    public String bulkWriteTrafficMetrics() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        long writeStart = System.nanoTime();
        if (LogPipeline.isEnabledForCurrentAccount()) {
            LogPipeline.publishTrafficMetrics(Context.accountId.get(), writesForTrafficMetrics);
            logWrite(LogPipeline.TRAFFIC_METRICS, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
            return Action.SUCCESS.toUpperCase();
        }
        if (kafkaUtils.isWriteEnabled()) {
            // int accId = Context.accountId.get();
            // kafkaUtils.insertDataTraffic(writesForTrafficMetrics, "bulkWriteTrafficMetrics", accId);
        } else {
            try {
                loggerMaker.infoAndAddToDb("bulkWriteTrafficInfo called");
                ArrayList<WriteModel<TrafficMetrics>> writes = new ArrayList<>();
                for (BulkUpdates bulkUpdate: writesForTrafficMetrics) {
                    
                    Bson filters = Filters.empty();
                    for (Map.Entry<String, Object> entry : bulkUpdate.getFilters().entrySet()) {
                        if (entry.getKey().equalsIgnoreCase("_id.bucketStartEpoch") || entry.getKey().equalsIgnoreCase("_id.bucketEndEpoch") || entry.getKey().equalsIgnoreCase("_id.vxlanID")) {
                            String valStr = entry.getValue().toString();
                            int val = Integer.valueOf(valStr);
                            filters = Filters.and(filters, Filters.eq(entry.getKey(), val));
                        } else {
                            filters = Filters.and(filters, Filters.eq(entry.getKey(), entry.getValue()));
                        }
                    }
    
                    //Bson filters = Filters.eq("_id", bulkUpdate.getFilters().get("_id"));
                    List<String> updatePayloadList = bulkUpdate.getUpdates();
    
                    List<Bson> updates = new ArrayList<>();                
                    for (String payload: updatePayloadList) {
                        Map<String, Object> json = gson.fromJson(payload, Map.class);
                        Double dVal = (Double) json.get("val");
                        UpdatePayload updatePayload = new UpdatePayload((String) json.get("field"), dVal.intValue() , (String) json.get("op"));
                        updates.add(Updates.inc(updatePayload.getField(), (Integer) updatePayload.getVal()));
                    }
    
                    writes.add(
                            new UpdateOneModel<>(filters, Updates.combine(updates), new UpdateOptions().upsert(true))
                    );
                }
                DbLayer.bulkWriteTrafficMetrics(writes);
                logWrite(LogPipeline.TRAFFIC_METRICS, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteTrafficMetrics " + e.toString());
                return Action.ERROR.toUpperCase();
            }
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteSensitiveParamInfo() {
        if (kafkaUtils.isWriteEnabled()) {
            int accId = Context.accountId.get();
            kafkaUtils.insertData(writesForSensitiveParamInfo, "bulkWriteSensitiveParamInfo", accId);
        } else {
            try {
                ArrayList<WriteModel<SensitiveParamInfo>> writes = new ArrayList<>();
                for (BulkUpdates bulkUpdate: writesForSensitiveParamInfo) {
                    Bson filters = Filters.empty();
                    for (Map.Entry<String, Object> entry : bulkUpdate.getFilters().entrySet()) {
                        filters = Filters.and(filters, Filters.eq(entry.getKey(), entry.getValue()));
                    }
                    List<String> updatePayloadList = bulkUpdate.getUpdates();
    
                    List<Bson> updates = new ArrayList<>();
                    for (String payload: updatePayloadList) {
                        Map<String, Object> json = gson.fromJson(payload, Map.class);
    
                        String field = (String) json.get("field");
                        if (field.equals("collectionIds")) {
                            List<Double> dVal = (List) json.get("val");
                            List<Integer> val = new ArrayList<>();
                            for (int i = 0; i < dVal.size(); i++) {
                                val.add(dVal.get(i).intValue());
                            }
                            updates.add(Updates.setOnInsert(field, val));
                        } else {
                            boolean dVal = (boolean) json.get("val");
                            UpdatePayload updatePayload = new UpdatePayload((String) json.get("field"), dVal, (String) json.get("op"));
                            updates.add(Updates.set(updatePayload.getField(), dVal));
                        }
                    }
    
                    writes.add(
                            new UpdateOneModel<>(filters, updates, new UpdateOptions().upsert(true))
                    );
                }
                DbLayer.bulkWriteSensitiveParamInfo(writes);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteSensitiveParamInfo " + e.toString());
                return Action.ERROR.toUpperCase();
            }
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteTestingRunIssues() {
            try {
                ArrayList<WriteModel<TestingRunIssues>> writes = new ArrayList<>();
                for (BulkUpdates bulkUpdate: writesForTestingRunIssues) {
                    writes.add(DbLayer.convertBulkUpdateToTestingRunIssuesWrite(bulkUpdate));
                }
                DbLayer.bulkWriteTestingRunIssues(writes);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteTestingRunIssues " + e.toString());
                if (kafkaUtils.isWriteEnabled()) {
                    kafkaUtils.insertDataSecondary(writesForTestingRunIssues, "bulkWriteTestingRunIssues", Context.accountId.get());
                }
                return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteOverageInfo() {
        try {
            loggerMaker.infoAndAddToDb("bulkWriteOverageInfo called");
            ArrayList<WriteModel<UningestedApiOverage>> writes = new ArrayList<>();
            for (BulkUpdates bulkUpdate: writesForOverageInfo) {
                // Create filter for the document
                if (bulkUpdate.getFilters().get(UningestedApiOverage.METHOD) instanceof String) {
                    String method = (String) bulkUpdate.getFilters().get(UningestedApiOverage.METHOD);
                    if (Method.OPTIONS.name().equalsIgnoreCase(method) || "CONNECT".equalsIgnoreCase(method)) {
                        continue;
                    }
                }
                Bson filters = Filters.and(
                    Filters.eq(UningestedApiOverage.API_COLLECTION_ID, bulkUpdate.getFilters().get(UningestedApiOverage.API_COLLECTION_ID)),
                    Filters.eq(UningestedApiOverage.URL_TYPE, bulkUpdate.getFilters().get(UningestedApiOverage.URL_TYPE)),
                    Filters.eq(UningestedApiOverage.METHOD, bulkUpdate.getFilters().get(UningestedApiOverage.METHOD)),
                    Filters.eq(UningestedApiOverage.URL, bulkUpdate.getFilters().get(UningestedApiOverage.URL))
                );

                List<String> updatePayloadList = bulkUpdate.getUpdates();
                List<Bson> updates = new ArrayList<>();

                for (String payload: updatePayloadList) {
                    Map<String, Object> json = gson.fromJson(payload, Map.class);
                    String field = (String) json.get("field");
                    Object val = json.get("val");
                    String op = (String) json.get("op");

                    if ("setOnInsert".equals(op)) {
                        updates.add(Updates.setOnInsert(field, val));
                    } else if ("set".equals(op)) {
                        updates.add(Updates.set(field, val));
                    }
                }

                if (!updates.isEmpty()) {
                    writes.add(
                        new UpdateOneModel<>(filters, Updates.combine(updates), new UpdateOptions().upsert(true))
                    );
                }
            }
            DbLayer.bulkWriteOverageInfo(writes);
        } catch (Exception e) {
            String err = "Error: ";
            if (e != null && e.getStackTrace() != null && e.getStackTrace().length > 0) {
                err = String.format("Error: %s\nStackTrace: %s", e.getMessage(), e.getStackTrace()[0]);
            } else {
                err = String.format("Err msg: %s\nStackTrace not available", err);
                e.printStackTrace();
            }
            System.out.println(err);
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findTestSourceConfig(){
        try {
            testSourceConfig = DbLayer.findTestSourceConfig(subType);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findTestSourceConfig " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiConfig() {
        try {
            apiConfig = DbLayer.fetchApiconfig(configName);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchApiConfig " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public static List<SingleTypeInfo> fetchSti(Bson filterQ) {
        // add limit, offset
        return SingleTypeInfoDao.instance.findAll(filterQ, Projections.exclude(SingleTypeInfo._VALUES));
    }

//    public static List<SingleTypeInfo> fetchStiBasedOnId(ObjectId id) {
//        // add limit, offset
//        Bson filters = Filters.gt("_id", id);
//        Bson sort = Sorts.descending("_id") ;
//        return SingleTypeInfoDao.instance.findAll(filters, 0, 20000, sort, Projections.exclude(SingleTypeInfo._VALUES));
//    }

    private String lastStiId = null;
    // request input only (setter, no getter), so it is never echoed in responses. Clients that predate it do not send
    // it and get every STI, as before
    private int lastSeenGte = 0;
    public String fetchStiBasedOnHostHeaders() {
        long startTime = System.currentTimeMillis();
        try {
            ObjectId lastTsObjectId = lastStiId != null ? new ObjectId(lastStiId) : null;
            stis = DbLayer.fetchStiBasedOnHostHeaders(lastTsObjectId, lastSeenGte);

            long duration = System.currentTimeMillis() - startTime;
            if (duration > 5000) {
                Integer accountId = Context.accountId.get();
                String message = "fetchStiBasedOnHostHeaders took " + duration + "ms (threshold: 5000ms) - AccountId: " + accountId;
                loggerMaker.sendCyborgSlackAsync(message);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchStiBasedOnHostHeaders " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // -1 when the count can't be known cheaply, see DbLayer.countStiBasedOnHostHeaders
    public String fetchStiCountBasedOnHostHeaders() {
        try {
            count = DbLayer.countStiBasedOnHostHeaders();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchStiCountBasedOnHostHeaders " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchDeactivatedCollections() {
        try {
            apiCollectionIds = DbLayer.fetchDeactivatedCollections();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchDeactivatedCollections " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateUsage() {
        try {
            MetricTypes metric = MetricTypes.valueOf(metricType);
            DbLayer.updateUsage(metric, deltaUsage);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateUsage " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiCollectionIds() {
        try {
            apiCollectionIds = DbLayer.fetchApiCollectionIds();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchApiCollectionIds " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    /**
     * Fetch all API collections (id and hostName only).
     * Used by fast-discovery to pre-populate collection cache on startup.
     */
    public String fetchAllCollections() {
        try {
            List<ApiCollection> allCollections = ApiCollectionsDao.instance.findAll(
                new BasicDBObject(),
                Projections.include("_id", "hostName")
            );
            collections = new ArrayList<>();

            for (ApiCollection col : allCollections) {
                Map<String, Object> colData = new HashMap<>();
                colData.put("id", col.getId());
                colData.put("hostName", col.getHostName());
                collections.add(colData);
            }

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchAllCollections");
            return Action.ERROR.toUpperCase();
        }
    }

    private static final List<Integer> HIGHER_STI_LIMIT_ACCOUNT_IDS = Arrays.asList(1736798101, 1718042191);
    private static final int STI_LIMIT = 20_000_000;
    // When true, log-insert and metrics APIs return success without writing to Kafka/DB.
    public static final boolean disableLogWrites = Boolean.parseBoolean(System.getenv().getOrDefault("DISABLE_LOG_WRITES", "false"));
    private static final int higherStiLimit = Integer.parseInt(System.getenv().getOrDefault("HIGHER_STI_LIMIT", String.valueOf(5_000_000)));

    public String fetchEstimatedDocCount() {
        try {
            count = DbLayer.fetchEstimatedDocCount();
            if (HIGHER_STI_LIMIT_ACCOUNT_IDS.contains(Context.accountId.get())) {
                // Mini runtime skips traffic processing for more than 20M STIs, 
                // This will help allowing 20M more STIs to be processed.
                loggerMaker.infoAndAddToDb("HIGH STI customer fetchEstimatedDocCount:" + count + "subtractedCountSent: " + (count - higherStiLimit));
                count = count >= STI_LIMIT ? count - higherStiLimit: count;
            }
        } catch (Exception e){
            loggerMaker.errorAndAddToDb(e, "Error in fetchEstimatedDocCount " + e.toString());
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchRuntimeFilters() {
        try {
            runtimeFilters = DbLayer.fetchRuntimeFilters();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchRuntimeFilters " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchNonTrafficApiCollectionsIds() {
        try {
            apiCollectionIds = DbLayer.fetchNonTrafficApiCollectionsIds();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchNonTrafficApiCollectionsIds " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchStiOfCollections() {
        try {
            stis = DbLayer.fetchStiOfCollections();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchStiOfCollections " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchUnsavedSensitiveParamInfos() {
        try {
            sensitiveParamInfos = DbLayer.getUnsavedSensitiveParamInfos();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in getUnsavedSensitiveParamInfos " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSingleTypeInfo() {
        try {
            stis = DbLayer.fetchSingleTypeInfo(lastFetchTimestamp, lastSeenObjectId, resolveLoop);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSingleTypeInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAllSingleTypeInfo() {
        try {
            stis = DbLayer.fetchAllSingleTypeInfo();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchAllSingleTypeInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchActiveAccount() {
        try {
            account = DbLayer.fetchActiveAccount();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchActiveAccount " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateRuntimeVersion() {
        try {
            DbLayer.updateRuntimeVersion(fieldName, version);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateRuntimeVersion " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateKafkaIp() {
        try {
            DbLayer.updateKafkaIp(currentInstanceIp);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateKafkaIp " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchEndpointsInCollection() {
        try {
            endpoints = DbLayer.fetchEndpointsInCollection();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchEndpointsInCollection " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiCollections() {
        try {
            apiCollections = DbLayer.fetchApiCollections();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchApiCollections " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAllApiCollections() {
        try {
            apiCollections = DbLayer.fetchAllApiCollections();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchAllApiCollections " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiCollectionsByIds() {
        try {
            apiCollections = DbLayer.fetchApiCollectionsByIds(apiCollectionIds);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchApiCollectionsByIds " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String createCollectionSimple() {
        try {
            DbLayer.createCollectionSimple(vxlanId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in createCollectionSimple " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String createCollectionForHost() {
        try {
            DbLayer.createCollectionForHost(host, colId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in createCollectionForHost " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    /**
     * Fast-discovery endpoint to ensure api_collection entries exist for given collection IDs.
     * Creates missing collections with auto-generated names.
     * Called by fast-discovery flow to ensure collections exist before APIs are written.
     */
    private List<Integer> collectionIdsToEnsure;

    public String ensureApiCollections() {
        int accountId = Context.accountId.get();
        try {
            if (collectionIdsToEnsure == null || collectionIdsToEnsure.isEmpty()) {
                loggerMaker.infoAndAddToDb("ensureApiCollections: No collection IDs provided", LogDb.DB_ABS);
                return Action.SUCCESS.toUpperCase();
            }

            int ensuredCount = 0;
            for (Integer collectionId : collectionIdsToEnsure) {
                if (collectionId == null || collectionId == 0) {
                    continue;
                }

                // Check if collection already exists
                ApiCollection existing = ApiCollectionsDao.instance.findOne(Filters.eq("_id", collectionId));

                if (existing == null) {
                    // Create new collection using findOneAndUpdate with upsert (same pattern as DbLayer)
                    int now = Context.now();
                    String name = "Collection " + collectionId;

                    FindOneAndUpdateOptions updateOptions = new FindOneAndUpdateOptions();
                    updateOptions.upsert(true);
                    updateOptions.returnDocument(ReturnDocument.AFTER);

                    Bson updates = Updates.combine(
                        Updates.setOnInsert("_id", collectionId),
                        Updates.setOnInsert("name", name),
                        Updates.setOnInsert("displayName", name),
                        Updates.setOnInsert("startTs", now),
                        Updates.setOnInsert("urls", new HashSet<>()),
                        Updates.setOnInsert("vxlanId", collectionId),
                        Updates.setOnInsert("deactivated", false),
                        Updates.setOnInsert("redact", false),
                        Updates.setOnInsert("automated", false),
                        Updates.setOnInsert("dastCollection", false),
                        Updates.setOnInsert("genAICollection", false),
                        Updates.setOnInsert("guardRailCollection", false),
                        Updates.setOnInsert("isOutOfTestingScope", false),
                        Updates.setOnInsert("matchDependencyWithOtherCollections", false),
                        Updates.setOnInsert("mcpCollection", false),
                        Updates.setOnInsert("runDependencyAnalyser", false),
                        Updates.setOnInsert("sampleCollectionsDropped", true)
                    );

                    try {
                        ApiCollection result = ApiCollectionsDao.instance.getMCollection().findOneAndUpdate(
                            Filters.eq("_id", collectionId),
                            updates,
                            updateOptions
                        );
                        ensuredCount++;
                        loggerMaker.infoAndAddToDb("Fast-discovery: Created api_collection ID=" + collectionId +
                            ", name=" + name, LogDb.DB_ABS);
                    } catch (Exception insertEx) {
                        loggerMaker.errorAndAddToDb(insertEx, "Fast-discovery: Failed to create collection ID=" +
                            collectionId + ": " + insertEx.toString(), LogDb.DB_ABS);
                    }
                }
            }

            loggerMaker.infoAndAddToDb("ensureApiCollections: checked=" +
                collectionIdsToEnsure.size() + ", created=" + ensuredCount, LogDb.DB_ABS);

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in ensureApiCollections: " + e.toString(), LogDb.DB_ABS);
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public void setCollectionIdsToEnsure(List<Integer> collectionIdsToEnsure) {
        this.collectionIdsToEnsure = collectionIdsToEnsure;
    }

    public List<Integer> getCollectionIdsToEnsure() {
        return collectionIdsToEnsure;
    }

    // Added to stop ingestion of unwanted logs
    private static String ignoreDaemonLog = "Kafka write successful";
    private static String ignoreMiniRuntimeLog = "lastExecutedBatch sample";

    public String insertRuntimeLog() {
        try {
            if (disableLogWrites) {
                return Action.SUCCESS.toUpperCase();
            }
            int accId = Context.accountId.get();
            if (accId == 1733164172) {
                return Action.SUCCESS.toUpperCase();
            }
            
            if (HIGHER_STI_LIMIT_ACCOUNT_IDS.contains(accId)) {
                String message = log.getString("log") != null ? log.getString("log") : "";
                if (message.contains(ignoreDaemonLog) || message.contains(ignoreMiniRuntimeLog)) {
                    return Action.SUCCESS.toUpperCase();
                }
            }

            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                // Log pipeline on: hand off to Kafka (non-blocking, drops on failure). The consumer writes to the logs DB.
                LogPipeline.publishLog(LogPipeline.RUNTIME_LOG, accId, dbLog, shouldPersistRuntimeLog(dbLog));
                logWrite(LogPipeline.RUNTIME_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }

            DbLayer.insertRuntimeLog(dbLog);

            if(shouldPersistRuntimeLog(dbLog)){
                DbLayer.insertPersistentRuntimeLog(dbLog);
            }
            logWrite(LogPipeline.RUNTIME_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertRuntimeLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertEndpointShieldLog() {
        try {
            if (disableLogWrites) {
                return Action.SUCCESS.toUpperCase();
            }
            LogsEndpointShield dbLog = new LogsEndpointShield(
                log.getString("agentId"),
                log.getString("deviceId"),
                log.getString("key"),
                log.getString("level"),
                log.getString("log"),
                log.getInt("timestamp")
            );
            // Agent install/runtime lines for the same three hosts. Auth/Kafka traces were
            // dropped: the filter has no device identity, and Kafka consume just repeats this.
            if (matchesVetPartnersDebug(dbLog.getAgentId(), dbLog.getDeviceId(), dbLog.getLog())) {
                loggerMaker.infoAndAddToDb(
                        "insertEndpointShieldLog accountId=" + Context.accountId.get()
                                + " agentId=" + dbLog.getAgentId()
                                + " deviceId=" + dbLog.getDeviceId()
                                + " key=" + dbLog.getKey()
                                + " line=" + truncateForDebugLog(dbLog.getLog(), ENDPOINT_SHIELD_LOG_PREVIEW_CHARS),
                        LogDb.DB_ABS);
            }
            // Producer mode: hand off to Kafka and return immediately so the API request
            // isn't blocked on a Mongo insert. The consumer service writes it to Mongo async.
            // Non-Kafka mode: fall back to a direct (w:1) Mongo write.
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishEndpointShieldLog(Context.accountId.get(), dbLog);
                logWrite(LogPipeline.ENDPOINT_SHIELD_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
            } else if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.insertEndpointShieldLog(dbLog, Context.accountId.get());
                logWrite(LogPipeline.ENDPOINT_SHIELD_LOG, KafkaFlowMetrics.PATH_MAIN_KAFKA, writeStart);
            } else {
                DbLayer.insertEndpointShieldLog(dbLog);
                logWrite(LogPipeline.ENDPOINT_SHIELD_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertEndpointShieldLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Upper bound on entries accepted per bulk request. Endpoint-shield clients
    // send a few hundred lines at most (an install log, a diagnostic report, one
    // shipper batch); the cap stops a misbehaving client from turning one request
    // into an unbounded insert. Excess entries are rejected, not silently dropped,
    // so the client can split and retry.
    private static final int MAX_ENDPOINT_SHIELD_LOGS_PER_BULK = 2000;

    /**
     * Bulk counterpart of {@link #insertEndpointShieldLog()}: one request, many
     * log entries, each stored as its own row.
     *
     * Exists because the single-entry API forced clients to choose between one
     * HTTP round trip per log line (an installer diagnostic is ~1,000 lines, so
     * minutes at a few hundred ms per request) and concatenating many lines into
     * one record — which is what the agent's log shipper and the installers did,
     * and why the dashboard showed one timestamp and one level for up to 64 lines.
     *
     * Entries are inserted in request order: in Kafka mode they are produced in
     * order on the request thread; otherwise a single insertMany is used, whose
     * driver-assigned ObjectIds follow list order even though the write itself is
     * unordered. The dashboard sorts by _id, so lines read back in sequence.
     */
    public String bulkInsertEndpointShieldLogs() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        if (logs == null || logs.isEmpty()) {
            return Action.SUCCESS.toUpperCase();
        }
        if (logs.size() > MAX_ENDPOINT_SHIELD_LOGS_PER_BULK) {
            addActionError("too many logs in one request: " + logs.size() + " > " + MAX_ENDPOINT_SHIELD_LOGS_PER_BULK);
            return Action.ERROR.toUpperCase();
        }
        try {
            List<LogsEndpointShield> dbLogs = new ArrayList<>(logs.size());
            for (BasicDBObject entry : logs) {
                if (entry == null) {
                    continue;
                }
                LogsEndpointShield dbLog = new LogsEndpointShield(
                    entry.getString("agentId"),
                    entry.getString("deviceId"),
                    entry.getString("key"),
                    entry.getString("level"),
                    entry.getString("log"),
                    entry.getInt("timestamp")
                );
                // Same debug hook as the single-entry path, so a bulk sender is
                // not invisible to it.
                if (matchesVetPartnersDebug(dbLog.getAgentId(), dbLog.getDeviceId(), dbLog.getLog())) {
                    loggerMaker.infoAndAddToDb(
                            "bulkInsertEndpointShieldLogs accountId=" + Context.accountId.get()
                                    + " agentId=" + dbLog.getAgentId()
                                    + " deviceId=" + dbLog.getDeviceId()
                                    + " key=" + dbLog.getKey()
                                    + " line=" + truncateForDebugLog(dbLog.getLog(), ENDPOINT_SHIELD_LOG_PREVIEW_CHARS),
                            LogDb.DB_ABS);
                }
                dbLogs.add(dbLog);
            }
            if (dbLogs.isEmpty()) {
                return Action.SUCCESS.toUpperCase();
            }
            // Producer mode mirrors insertEndpointShieldLog: hand off to Kafka and
            // return; the consumer already batches these into one insertMany per
            // poll (KafkaUtils.flushEndpointShieldLogs). Otherwise write them in a
            // single round trip with the existing bulk DbLayer method.
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                int accountId = Context.accountId.get();
                for (LogsEndpointShield dbLog : dbLogs) {
                    LogPipeline.publishEndpointShieldLog(accountId, dbLog);
                }
                logWrite(LogPipeline.ENDPOINT_SHIELD_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
            } else if (kafkaUtils.isWriteEnabled()) {
                int accountId = Context.accountId.get();
                for (LogsEndpointShield dbLog : dbLogs) {
                    kafkaUtils.insertEndpointShieldLog(dbLog, accountId);
                }
                logWrite(LogPipeline.ENDPOINT_SHIELD_LOG, KafkaFlowMetrics.PATH_MAIN_KAFKA, writeStart);
            } else {
                DbLayer.insertEndpointShieldLogs(dbLogs);
                logWrite(LogPipeline.ENDPOINT_SHIELD_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in bulkInsertEndpointShieldLogs " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    private static boolean shouldPersistRuntimeLog(Log log) {
        try {
            String regex = System.getenv("PERSIST_RUNTIME_LOG_REGEX");

            if(HIGHER_STI_LIMIT_ACCOUNT_IDS.contains(Context.accountId.get())){
                regex = "adjustallotment|gethotelpayment|book_v3";
            }

            if(regex == null || log == null){
                return false;
            }

            String text = log.getLog();
            if (text == null || text.isEmpty()) {
                return false;
            }

            Pattern p = Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
            return p.matcher(text).find();

        } catch (Exception ignore) {
            loggerMaker.error("Failed to check logs persistence");
        }
        return false;
    }

    public String insertAnalyserLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            int accId = Context.accountId.get();
            if (accId == 1733164172) {
                return Action.SUCCESS.toUpperCase();
            }
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.ANALYSER_LOG, accId, dbLog, false);
                logWrite(LogPipeline.ANALYSER_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            DbLayer.insertAnalyserLog(dbLog);
            logWrite(LogPipeline.ANALYSER_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertAnalyserLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String modifyHybridSaasSetting() {
        try {
            DbLayer.modifyHybridSaasSetting(isHybridSaas);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in modifyHybridSaasSetting " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSetup() {
        try {
            setup = DbLayer.fetchSetup();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSetup " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchOrganization() {
        try {
            organization = DbLayer.fetchOrganization(accountId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchOrganization " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // testing apis

    public String createTRRSummaryIfAbsent() {
        try {
            trrs = DbLayer.createTRRSummaryIfAbsent(testingRunHexId, start, leaseToken, leaseSeconds);
            trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in createTRRSummaryIfAbsent " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    private void updateTestingRunApisList(TestingRun testingRun) {
        if(testingRun != null){
            if(testingRun.getTestingEndpoints() instanceof CollectionWiseTestingEndpoints){
                CollectionWiseTestingEndpoints ts = (CollectionWiseTestingEndpoints) testingRun.getTestingEndpoints();
                CustomTestingEndpoints endpoints = new CustomTestingEndpoints(ts.returnApis());
                testingRun.setTestingEndpoints(endpoints);
            }
            else if(testingRun.getTestingEndpoints() instanceof MultiCollectionTestingEndpoints){
                MultiCollectionTestingEndpoints ts = (MultiCollectionTestingEndpoints) testingRun.getTestingEndpoints();
                CustomTestingEndpoints endpoints = new CustomTestingEndpoints(ts.returnApis()); 
                testingRun.setTestingEndpoints(endpoints);
            }
        }
    }

    public String findPendingTestingRun() {
        try {
            testingRun = DbLayer.findPendingTestingRun(delta, miniTestingName);
            updateTestingRunApisList(testingRun);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findPendingTestingRun " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findPendingAgenticTestingRun() {
        try {
            testingRun = DbLayer.findPendingAgenticTestingRun(delta, miniTestingName);
            updateTestingRunApisList(testingRun);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findPendingTestingRun " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findPendingTestingRunResultSummary() {
        try {
            trrs = DbLayer.findPendingTestingRunResultSummary(now, delta, miniTestingName, leaseToken, leaseSeconds, reclaimAfterSeconds);
            if (trrs != null) {
                trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findPendingTestingRunResultSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findTestingRunConfig() {
        try {
            testingRunConfig = DbLayer.findTestingRunConfig(testIdConfig);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findTestingRunConfig " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findTestingRun() {
        try {
            testingRun = DbLayer.findTestingRun(testingRunId);
            updateTestingRunApisList(testingRun);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findTestingRun " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String apiInfoExists() {
        try {
            exists = DbLayer.apiInfoExists(apiCollectionIds, urls);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in apiInfoExists " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAccessMatrixUrlToRole() {
        try {
            accessMatrixUrlToRole = DbLayer.fetchAccessMatrixUrlToRole(apiInfoKey);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchAccessMatrixUrlToRole " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAllApiCollectionsMeta() {
        try {
           int accountId = Context.accountId.get();
           long startTime = System.currentTimeMillis();
           loggerMaker.error("init fetchAllApiCollectionsMeta account id: " + accountId);

           // Only cache for specific account
           if (accountId == CACHED_ACCOUNT_ID) {
               long currentTime = System.currentTimeMillis();

               // Check if cache is valid (within TTL)
               if (cachedApiCollections != null && (currentTime - cacheTimestamp) < CACHE_TTL_MS) {
                   apiCollections = cachedApiCollections;
                   loggerMaker.error("fetchAllApiCollectionsMeta served from cache for account id: " + accountId +
                       " cache age: " + (currentTime - cacheTimestamp) + "ms");
               } else {
                   // Cache miss or expired - use synchronization to prevent concurrent DB calls
                   synchronized (cacheLock) {
                       // Double-check after acquiring lock (another thread might have updated cache)
                       currentTime = System.currentTimeMillis();
                       if (cachedApiCollections != null && (currentTime - cacheTimestamp) < CACHE_TTL_MS) {
                           apiCollections = cachedApiCollections;
                           loggerMaker.error("fetchAllApiCollectionsMeta served from cache (double-check) for account id: " + accountId +
                               " cache age: " + (currentTime - cacheTimestamp) + "ms");
                       } else {
                           // Always fetch full data for cache
                           loggerMaker.error("fetchAllApiCollectionsMeta cache miss/expired, fetching from DB for account id: " + accountId);
                           apiCollections = DbLayer.fetchAllApiCollectionsMeta(true);
                           cachedApiCollections = apiCollections;
                           cacheTimestamp = System.currentTimeMillis();

                           long endTime = System.currentTimeMillis();
                           loggerMaker.error("finished fetchAllApiCollectionsMeta (DB fetch + cached) account id: " + accountId +
                               " duration: " + (endTime - startTime) + "ms");
                       }
                   }
               }
           } else {
               // For other accounts, fetch directly without caching
               apiCollections = DbLayer.fetchAllApiCollectionsMeta(includeTagsList);
               long endTime = System.currentTimeMillis();
               loggerMaker.error("finished fetchAllApiCollectionsMeta (no cache) account id: " + accountId +
                   " duration: " + (endTime - startTime) + "ms");
           }

           // When tagsList is not needed, skip cache and fetch without it (faster DB query)
           if (!includeTagsList) {
               apiCollections = DbLayer.fetchAllApiCollectionsMeta(false);
           } else if (TAGS_FILTER_ACCOUNTS.contains(accountId)) {
               for (ApiCollection c : apiCollections) {
                   if (c.getTagsList() != null) {
                       List<CollectionTags> filteredTags = new ArrayList<>();
                       for (CollectionTags tag : c.getTagsList()) {
                           if (tag != null && ALLOWED_TAG_KEYS.contains(tag.getKeyName())) {
                               filteredTags.add(tag);
                           }
                       }
                       c.setTagsList(filteredTags);
                   }
               }
           }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchAllApiCollectionsMeta " + e.toString() + " " + Context.accountId.get());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiCollectionMeta() {
        try {
            apiCollection = DbLayer.fetchApiCollectionMeta(apiCollectionId);
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.error("fetchApiCollectionMeta account id: " + accountId);
            loggerMaker.errorAndAddToDb(e, "Error in fetchApiCollectionMeta " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchApiInfo() {
        try {
            apiInfo = DbLayer.fetchApiInfo(apiInfoKey);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchApiInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchEndpointLogicalGroup() {
        try {
            endpointLogicalGroup = DbLayer.fetchEndpointLogicalGroup(logicalGroupName);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchEndpointLogicalGroup " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchEndpointLogicalGroupById() {
        try {
            endpointLogicalGroup = DbLayer.fetchEndpointLogicalGroupById(endpointLogicalGroupId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchEndpointLogicalGroupById " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchIssuesByIds() {
        try {
            Set<TestingIssuesId> ids = new HashSet<>();
            for (Object obj : issuesIds) {
                HashMap<String,Object> temp = (HashMap) obj;
                HashMap<String,Object> apiInfoKey = (HashMap) temp.get(TestingIssuesId.API_KEY_INFO);
                ApiInfoKey key = new ApiInfoKey(
                        (int)((long)apiInfoKey.get(ApiInfoKey.API_COLLECTION_ID)),
                        (String)apiInfoKey.get(ApiInfoKey.URL),
                        Method.valueOf((String)apiInfoKey.get(ApiInfoKey.METHOD)));
                TestingIssuesId id = new TestingIssuesId(key,
                        TestErrorSource.valueOf((String)temp.get(TestingIssuesId.TEST_ERROR_SOURCE)),
                        (String)temp.get(TestingIssuesId.TEST_SUB_CATEGORY));
                ids.add(id);
            }
            testingRunIssues = DbLayer.fetchIssuesByIds(ids);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchIssuesByIds " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchLatestTestingRunResult() {
        try {
            testingRunResults = DbLayer.fetchLatestTestingRunResult(testingRunResultSummaryId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchLatestTestingRunResult " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchLatestTestingRunResultBySummaryId() {
        try {
            testingRunResults = DbLayer.fetchLatestTestingRunResultBySummaryId(summaryId, limit, skip);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchLatestTestingRunResultBySummaryId " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchMatchParamSti() {
        try {
            stis = DbLayer.fetchMatchParamSti(apiCollectionId, param);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchMatchParamSti " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchOpenIssues() {
        try {
            testingRunIssues = DbLayer.fetchOpenIssues(summaryId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchOpenIssues " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchPendingAccessMatrixInfo() {
        try {
            accessMatrixTaskInfos = DbLayer.fetchPendingAccessMatrixInfo(ts);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchPendingAccessMatrixInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSampleData() {
        try {
            sampleDatas = DbLayer.fetchSampleData(apiCollectionIdsSet, skip);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSampleData " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSampleDataById() {
        try {
            sampleData = DbLayer.fetchSampleDataById(apiCollectionId, url, method);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSampleDataById " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSampleDataByIdMethod() {
        try {
            sampleData = DbLayer.fetchSampleDataByIdMethod(apiCollectionId, url, methodVal);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSampleDataByIdMethod " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchLatestAuthenticatedByApiCollectionId() {
        try {
            apiInfo = DbLayer.fetchLatestAuthenticatedByApiCollectionId(apiCollectionId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchLatestAuthenticatedByApiCollectionId " + e.toString());
            return Action.ERROR.toUpperCase();

        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTestRole() {
        try {
            testRole = DbLayer.fetchTestRole(key);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestRole " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }
    
    public String fetchTestRoles() {
        try {
            testRoles = DbLayer.fetchTestRoles();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestRoles " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTestRolesForRoleName() {
        try {
            testRoles = DbLayer.fetchTestRolesForRoleName(roleFromTask);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestRolesForRoleName " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTestRolesforId() {
        try {
            testRole = DbLayer.fetchTestRolesforId(roleId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestRolesforId " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateCopilotRefreshToken() {
        try {
            DbLayer.updateCopilotRefreshToken(roleId, newRefreshToken);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateCopilotRefreshToken " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTestingRunResultSummary() {
        try {
            trrs = DbLayer.fetchTestingRunResultSummary(testingRunResultSummaryId);
            trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestingRunResultSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findLatestTestingRunResultSummary() {
        try {
            trrs = DbLayer.findLatestTestingRunResultSummary(testingRunId);
            if (trrs != null) {
                trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findLatestTestingRunResultSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTestingRunResultSummaryMap() {
        try {
            testingRunResultSummaryMap = DbLayer.fetchTestingRunResultSummaryMap(testingRunId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestingRunResultSummaryMap " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTestingRunResults() {
        try {
            // testingRunResult = DbLayer.fetchTestingRunResults(filterForRunResult);
            loggerMaker.errorAndAddToDb("API called fetchTestingRunResults");
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestingRunResults " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchToken() {
        try {
            token = DbLayer.fetchToken(organizationId, accountId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchToken " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchWorkflowTest() {
        try {
            workflowTest = DbLayer.fetchWorkflowTest(workFlowTestId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchWorkflowTest " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchYamlTemplates() {
        try {
            yamlTemplates = DbLayer.fetchYamlTemplates(fetchOnlyActive, skip);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchYamlTemplates " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    List<String> ids;

    public String fetchYamlTemplatesWithIds() {
        try {
            yamlTemplates = DbLayer.fetchYamlTemplatesWithIds(ids, fetchOnlyActive);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchYamlTemplatesWithIds " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchCommonWordList() {
        try {
            commonTemplate = CommonTemplateDao.instance.findOne(Filters.empty());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchCommonWordList " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findApiCollectionByName() {
        try {
            apiCollection = DbLayer.findApiCollectionByName(apiCollectionName);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findApiCollectionByName " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findApiCollections() {
        try {
            apiCollections = DbLayer.findApiCollections(apiCollectionNames);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findApiCollections " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findSti() {
        try {
            sti = DbLayer.findSti(apiCollectionId, url, method);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findSti " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findStiByParam() {
        try {
            stis = DbLayer.findStiByParam(apiCollectionId, param);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findStiByParam " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String findStiWithUrlParamFilters() {
        try {
            sti = DbLayer.findStiWithUrlParamFilters(apiCollectionId, url, methodVal, responseCode, isHeader, param, isUrlParam);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findStiWithUrlParamFilters " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertActivity() {
        try {
            DbLayer.insertActivity((int) count);  
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertActivity " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertApiCollection() {
        try {
            DbLayer.insertApiCollection(apiCollectionId, apiCollectionName);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertApiCollection " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertTestingRunResultSummary() {
        try {
            // ObjectIds don't survive JSON binding; restore them from the hex strings sent by the client
            if (summaryId != null) {
                trrs.setId(new ObjectId(summaryId));
            }
            if (trrs.getTestingRunHexId() != null) {
                trrs.setTestingRunId(new ObjectId(trrs.getTestingRunHexId()));
            }
            if (trrs.getOriginalTestingRunResultSummaryHexId() != null) {
                trrs.setOriginalTestingRunResultSummaryId(new ObjectId(trrs.getOriginalTestingRunResultSummaryHexId()));
            }
            DbLayer.insertTestingRunResultSummary(trrs);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertTestingRunResultSummary " + e.toString());
            if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.insertDataSecondary(trrs, "insertTestingRunResultSummary", Context.accountId.get());
            }
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    /**
     * Converts a raw TestingRunResult payload (as received over HTTP) into a {@link TestingRunResult},
     * handling the workflow node details remap, aiSummaryTraces placement, testResults normalization
     * and hex-id -> ObjectId conversions. Shared by the single-insert and bulk-insert endpoints.
     */
    private TestingRunResult buildTestingRunResultFromPayload(BasicDBObject rawPayload) throws Exception {
        Map<String, WorkflowNodeDetails> data = new HashMap<>();
        try {
            if (rawPayload != null && rawPayload.get("workflowTest") != null) {
                Map<String, BasicDBObject> x = (Map) (((Map) rawPayload.get("workflowTest"))
                        .get("mapNodeIdToWorkflowNodeDetails"));
                if (x != null) {
                    for (String tmp : x.keySet()) {
                        ((Map) x.get(tmp)).remove("authMechanism");
                        ((Map) x.get(tmp)).remove("customAuthTypes");
                        data.put(tmp, objectMapper.convertValue(x.get(tmp), YamlNodeDetails.class));
                    }
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertTestingRunResults mapNodeIdToWorkflowNodeDetails" + e.toString());
            e.printStackTrace();
        }
        TestingRunResult testingRunResult = objectMapper.readValue(rawPayload.toJson(), TestingRunResult.class);
        applyAiSummaryTracesFromPayload(testingRunResult, rawPayload);

        try {
            if (!data.isEmpty()) {
                testingRunResult.getWorkflowTest().setMapNodeIdToWorkflowNodeDetails(data);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertTestingRunResults mapNodeIdToWorkflowNodeDetails2" + e.toString());
            e.printStackTrace();
        }

        if(testingRunResult.getSingleTestResults()!=null){
            testingRunResult.setTestResults(new ArrayList<>(testingRunResult.getSingleTestResults()));
        }else if(testingRunResult.getMultiExecTestResults() !=null){
            testingRunResult.setTestResults(new ArrayList<>(testingRunResult.getMultiExecTestResults()));
        }

        if (testingRunResult.getTestRunHexId() != null) {
            ObjectId id = new ObjectId(testingRunResult.getTestRunHexId());
            testingRunResult.setTestRunId(id);
        }

        if (testingRunResult.getTestRunResultSummaryHexId() != null) {
            ObjectId id = new ObjectId(testingRunResult.getTestRunResultSummaryHexId());
            testingRunResult.setTestRunResultSummaryId(id);
        }

        return testingRunResult;
    }

    public String insertTestingRunResults() {
        try {
            TestingRunResult testingRunResult = buildTestingRunResultFromPayload(this.testingRunResult);
            DbLayer.insertTestingRunResults(testingRunResult);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertTestingRunResults " + e.toString());
            if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.insertDataSecondary(testingRunResult, "insertTestingRunResults", Context.accountId.get());
            }
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    /**
     * Consolidated bulk endpoint: does the work of insertTestingRunResults + deleteTestingRunResults[rerun] +
     * updateTestResultsCountInTestSummary + the whole issue-creation flow (findTestSourceConfig +
     * fetchIssuesByIds + bulkWriteTestingRunIssues + updateIssueCountInSummary, ported from apps/mini-testing's
     * TestingIssuesHandler into DbLayer.recordIssuesForTestingRunResults) as ONE call, batched across N results.
     * This is intentionally a brand-new endpoint - the existing insertTestingRunResults endpoint and its
     * DbLayer/DataActor methods are untouched; only buildTestingRunResultFromPayload is reused (it already
     * existed as a shared helper).
     */
    public String bulkRecordTestingRunResults() {
        try {
            List<TestingRunResult> results = new ArrayList<>();
            for (BasicDBObject raw : testingRunResultsForRecord) {
                results.add(buildTestingRunResultFromPayload(raw));
            }
            leaseStatus = DbLayer.bulkRecordTestingRunResults(results, rerunDeleteIds, doNotMarkIssuesAsFixed, leaseToken, leaseSeconds)
                    ? "APPLIED" : "REJECTED";
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in bulkRecordTestingRunResults " + e.toString());
            if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.insertDataSecondary(testingRunResultsForRecord, "bulkRecordTestingRunResults", Context.accountId.get());
            }
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertWorkflowTestResult() {
        try {
            DbLayer.insertWorkflowTestResult(workflowTestResult);        
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertWorkflowTestResult " + e.toString());
            if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.insertDataSecondary(workflowTestResult, "insertWorkflowTestResult", Context.accountId.get());
            }
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String markTestRunResultSummaryFailed() {
        try {
            boolean hadPriorResults = false;
            try {
                hadPriorResults = DbLayer.hasAnyTestingRunResultForSummary(testingRunResultSummaryId);
            } catch (Exception ex) {
                loggerMaker.errorAndAddToDb(ex, "markTestRunResultSummaryFailed: could not load prior test results");
            }

            trrs = DbLayer.markTestRunResultSummaryFailed(testingRunResultSummaryId, leaseToken);
            if (trrs == null) {
                loggerMaker.errorAndAddToDb("No matching RUNNING summary found for markTestRunResultSummaryFailed, testingRunResultSummaryId=" + testingRunResultSummaryId);
                return Action.ERROR.toUpperCase();
            }
            trrs.setTestingRunHexId(trrs.getTestingRunHexId());
            int accountId = Context.accountId.get();
            String runHex = trrs.getTestingRunId() != null ? trrs.getTestingRunId().toHexString() : null;
            TestingFailureSlackCopy.TitleAndDetail slack = TestingFailureSlackCopy.forMarkTestRunSummaryFailed(
                    hadPriorResults, runHex, testingRunResultSummaryId);
            sendTestingFailureSlackAlertIfEnabled(
                    slack.title(),
                    slack.detail(),
                    trrs,
                    accountId,
                    "markTestRunResultSummaryFailed"
            );
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in markTestRunResultSummaryFailed " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateAccessMatrixInfo() {
        try {
            DbLayer.updateAccessMatrixInfo(taskId, frequencyInSeconds);        
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateAccessMatrixInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateAccessMatrixUrlToRoles() {
        try {
            DbLayer.updateAccessMatrixUrlToRoles(apiInfoKey, ret);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateAccessMatrixUrlToRoles " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateIssueCountInSummary() {
        try {
            ObjectId summaryObjectId = null;
            if (summaryId != null) {
                summaryObjectId = new ObjectId(summaryId);
            }
            if((operator == null || operator.isEmpty()) && summaryId != null){
                totalCountIssues = DbLayer.calcTotalCountIssuesExcludingIgnored(summaryObjectId);
                trrs = DbLayer.updateIssueCountInSummaryFenced(summaryId, totalCountIssues, leaseToken);
            }else{
                trrs = DbLayer.updateIssueCountInSummary(summaryId, totalCountIssues, operator);
            }
            if (trrs != null && trrs.getTestingRunId() != null) {
                trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
                if(trrs.getTestResultsCount() == 0){
                    String runHex = trrs.getTestingRunId() != null ? trrs.getTestingRunId().toHexString() : null;
                    String sumHex = trrs.getId() != null ? trrs.getId().toHexString() : summaryId;
                    TestingFailureSlackCopy.TitleAndDetail slack =
                            TestingFailureSlackCopy.forIssueCountInSummaryNoResults(runHex, sumHex);
                    sendTestingFailureSlackAlertIfEnabled(
                            slack.title(),
                            slack.detail(),
                            trrs,
                            Context.accountId.get(),
                            "updateIssueCountInSummary"
                    );
                }
            }

            
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.errorAndAddToDb(e, "Error in updateIssueCountInSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateIssueCountInTestSummary() {
        try {
            DbLayer.updateIssueCountInTestSummary(summaryId, totalCountIssues, false);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateIssueCountInTestSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateLastTestedField() {
        try {
            DbLayer.updateLastTestedField(apiCollectionId, url, methodVal);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateLastTestedField " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    Map<String, Integer> testedApisMap;

    public String bulkUpdateLastTestedField() {
        try {
            if (testedApisMap == null || testedApisMap.isEmpty()) {
                return Action.ERROR.toUpperCase();
            }

            Map<ApiInfoKey, Integer> apiInfoKeyIntegerMap = new HashMap<>();
            for(Map.Entry<String, Integer> entry : testedApisMap.entrySet()) {
                apiInfoKeyIntegerMap.put(ApiInfoKey.fromString(entry.getKey()), entry.getValue());
            }

            DbLayer.bulkUpdateLastTestedField(apiInfoKeyIntegerMap);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in bulkUpdateLastTestedField " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateTestInitiatedCountInTestSummary() {
        try {
            DbLayer.updateTestInitiatedCountInTestSummary(summaryId, testInitiatedCount);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTestInitiatedCountInTestSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateTestResultsCountInTestSummary() {
        try {
            leaseStatus = DbLayer.updateTestResultsCountInTestSummary(summaryId, testResultsCount, leaseToken, leaseSeconds)
                    ? "APPLIED" : "REJECTED";
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTestResultsCountInTestSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    /*
     * leaseHeld is deliberately carried in the response body rather than signalled with a non-2xx.
     * Losing a lease is a normal domain outcome, not a transport failure, and struts maps an action
     * ERROR to 422 - a client cannot tell that apart from the abstractor being unwell, which is
     * exactly the conflation that turned an earlier NPE here into an indefinitely stuck test run.
     */
    public String markProducerDone() {
        try {
            leaseStatus = DbLayer.markProducerDone(summaryId, leaseToken) ? "APPLIED" : "REJECTED";
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in markProducerDone " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateTestRunResultSummary() {
        try {
            DbLayer.updateTestRunResultSummary(summaryId);
            int accountId = Context.accountId.get();
            TestingRunResultSummary summaryForSlack = DbLayer.fetchTestingRunResultSummary(summaryId);
            String runHex = summaryForSlack != null && summaryForSlack.getTestingRunId() != null
                    ? summaryForSlack.getTestingRunId().toHexString()
                    : null;
            String sumHex = summaryId != null ? summaryId : (summaryForSlack != null && summaryForSlack.getId() != null
                    ? summaryForSlack.getId().toHexString()
                    : null);
            TestingFailureSlackCopy.TitleAndDetail slack = TestingFailureSlackCopy.forUsageLimitStoppedTest(runHex, sumHex);
            sendTestingFailureSlackAlertIfEnabled(
                    slack.title(),
                    slack.detail(),
                    summaryForSlack,
                    accountId,
                    "updateTestRunResultSummary"
            );
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTestRunResultSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateTestRunResultSummaryNoUpsert() {
        try {
            DbLayer.updateTestRunResultSummaryNoUpsert(testingRunResultSummaryId);
            int accountId = Context.accountId.get();
            TestingRunResultSummary summaryForSlack = DbLayer.fetchTestingRunResultSummary(testingRunResultSummaryId);
            String runHexStopped = summaryForSlack != null && summaryForSlack.getTestingRunId() != null
                    ? summaryForSlack.getTestingRunId().toHexString()
                    : null;
            TestingFailureSlackCopy.TitleAndDetail slack = TestingFailureSlackCopy.forStoppedTestRunSummary(
                    runHexStopped, testingRunResultSummaryId);
            sendTestingFailureSlackAlertIfEnabled(
                    slack.title(),
                    slack.detail(),
                    summaryForSlack,
                    accountId,
                    "updateTestRunResultSummaryNoUpsert"
            );
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTestRunResultSummaryNoUpsert " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateTestingRun() {
        try {
            DbLayer.updateTestingRun(testingRunId);
            }
         catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTestingRun " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String markTestingRunFailed() {
        try {
            DbLayer.markTestingRunFailed(testingRunId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in markTestingRunFailed " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateTestingRunAndMarkCompleted() {
        try {
            DbLayer.updateTestingRunAndMarkCompleted(testingRunId, scheduleTs);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTestingRunAndMarkCompleted " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTeamsWebhooksForTestResults() {
        try {
            customWebhooks = DbLayer.fetchTeamsWebhooksForTestResults();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTeamsWebhooksForTestResults " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String recordWebhookSendResult() {
        try {
            DbLayer.recordWebhookSendResult(webhookId, userEmail, timestamp, message, errors);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in recordWebhookSendResult " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateTotalApiCountInTestSummary() {
        try {
            DbLayer.updateTotalApiCountInTestSummary(summaryId, totalApiCount);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTotalApiCountInTestSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String modifyHybridTestingSetting() {
        try {
            DbLayer.modifyHybridTestingSetting(hybridTestingEnabled);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in modifyHybridTestingSetting " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String ingestMetricsData() {
        try {
            // Then ingest the new metrics
            // storage: legacy Mongo write, or Kafka -> logs DB when the log pipeline is on (DbLayer.metricsStoreOverride);
            // forwarding (New Relic / OTel) always runs here because it reads the integration settings from the main DB
            long writeStart = System.nanoTime();
            DbLayer.ingestMetricsData(metricData);
            logWrite(LogPipeline.METRICS_DATA,
                    LogPipeline.isEnabledForCurrentAccount() ? KafkaFlowMetrics.PATH_LOG_PIPELINE : KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in ingestMetricsData: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertTestingLog() {
        try {
            if (disableLogWrites) {
                return Action.SUCCESS.toUpperCase();
            }
            int accId = Context.accountId.get();
            if (accId == 1733164172) {
                return Action.SUCCESS.toUpperCase();
            }
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            dbLog.setActivityId(log.getString("activityId"));
            String activityTypeStr = log.getString("activityType");
            if (activityTypeStr != null) {
                try {
                    dbLog.setActivityType(Log.ActivityType.valueOf(activityTypeStr));
                } catch (IllegalArgumentException e) {
                    loggerMaker.errorAndAddToDb("Unknown activityType in insertTestingLog: " + activityTypeStr);
                }
            }

            // Skip writing cyborg call logs.
            if (dbLog.getLog().contains("ApiExecutor") &&
                    dbLog.getLog().contains("cyborg")) {
                return Action.SUCCESS.toUpperCase();
            }

            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.TESTING_LOG, accId, dbLog, false);
                logWrite(LogPipeline.TESTING_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            DbLayer.insertTestingLog(dbLog);
            logWrite(LogPipeline.TESTING_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertTestingLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertAgenticTestingLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.AGENTIC_TESTING_LOG, Context.accountId.get(), dbLog, false);
                logWrite(LogPipeline.AGENTIC_TESTING_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            DbLayer.insertAgenticTestingLog(dbLog);
            logWrite(LogPipeline.AGENTIC_TESTING_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertAgenticTestingLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }


    public String insertProtectionLog() {
        try {
            if (disableLogWrites) {
                return Action.SUCCESS.toUpperCase();
            }
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.PROTECTION_LOG, Context.accountId.get(), dbLog, false);
                logWrite(LogPipeline.PROTECTION_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            DbLayer.insertProtectionLog(dbLog);
            logWrite(LogPipeline.PROTECTION_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertProtectionLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkIncSensitiveDataCounts() {
        // Written straight to Mongo even when kafka write mode is on: it is a handful of small upserts
        // per runtime per minute, not the bulk volume that mode exists for.
        try {
            DbLayer.bulkIncSensitiveDataCounts(idempotencyKey, sensitiveDataCounts);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error bulkIncSensitiveDataCounts: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteDependencyNodes() {
        try {
            loggerMaker.infoAndAddToDb("bulkWriteDependencyNodes called");
            DbLayer.bulkWriteDependencyNodes(dependencyNodeList);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in bulkWriteDependencyNodes " + e.toString());
            if (kafkaUtils.isWriteEnabled()) {
                kafkaUtils.insertDataSecondary(dependencyNodeList, "bulkWriteDependencyNodes", Context.accountId.get());
            }
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchLatestEndpointsForTesting() {
        try {
            newEps = DbLayer.fetchLatestEndpointsForTesting(startTimestamp, endTimestamp, apiCollectionId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchLatestEndpointsForTesting " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertRuntimeMetricsData() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            DbLayer.insertRuntimeMetricsData(metricsData);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertRuntimeMetricsData " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteSuspectSampleData() {
        int accId = Context.accountId.get();
        if (kafkaUtils.isWriteEnabled()) {
            kafkaUtils.insertData(writesForSuspectSampleData, "bulkWriteSuspectSampleData", accId);
        } else {
            ArrayList<WriteModel<SuspectSampleData>> writes = new ArrayList<>();
            for (BulkUpdates update : writesForSuspectSampleData) {
                List<String> updates = update.getUpdates();
                try {
                    SuspectSampleData sd = objectMapper.readValue(
                            gson.toJson(gson.fromJson(updates.get(0), Map.class).get("val")), SuspectSampleData.class);
                    
                    // Use 0 for response code as it's not available in SuspectSampleData
                    if (DataInsertionPreChecks.shouldSkipUrl(accId, sd.getUrl(), 0)) {
                        continue;
                    }
                    
                    if (sd.getUrl() == null || sd.getUrl().isEmpty()) {
                        loggerMaker.errorAndAddToDb("Skipping SuspectSampleData insert due to null or empty URL: " + gson.toJson(sd));
                        continue;
                    }
                    
                    writes.add(new InsertOneModel<SuspectSampleData>(sd));
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Error in bulkWriteSuspectSampleData " + e.toString());
                }
            }
            try {
                DbLayer.bulkWriteSuspectSampleData(writes);
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "Error in bulkWriteSuspectSampleData " + e.toString());
            }
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchFilterYamlTemplates() {
        try {
            yamlTemplates = DbLayer.fetchFilterYamlTemplates();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchFilterYamlTemplates " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchActiveAdvancedFilters(){
        try {
            this.activeAdvancedFilters = DbLayer.fetchActiveFilterTemplates();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchActiveFilterTemplates " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchMergedUrls() {
        try {
            this.mergedUrls = DbLayer.fetchMergedUrls();
        } catch (Exception e) {
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchStatusOfTests(){
        try {
            this.currentlyRunningTests = DbLayer.fetchStatusOfTests();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchStatusOfTests " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateIssueCountAndStateInSummary() {
        try {
            if (summaryId != null) {
                ObjectId summaryObjectId = new ObjectId(summaryId);
                totalCountIssues = DbLayer.calcTotalCountIssuesExcludingIgnored(summaryObjectId);
            }
            trrs = DbLayer.updateIssueCountAndStateInSummary(summaryId, totalCountIssues, state);
            if (trrs != null && trrs.getTestingRunId() != null) {
                trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
            }
            if (trrs != null && trrs.getTestResultsCount() == 0) {
                String runHexState = trrs.getTestingRunId() != null ? trrs.getTestingRunId().toHexString() : null;
                String sumHexState = trrs.getId() != null ? trrs.getId().toHexString() : summaryId;
                Map<String, String> metadataForSlack = metadata != null && !metadata.isEmpty()
                        ? metadata
                        : trrs.getMetadata();
                TestingFailureSlackCopy.TitleAndDetail slack =
                        TestingFailureSlackCopy.forIssueCountAndStateNoResults(
                                state, runHexState, sumHexState, metadataForSlack);
                sendTestingFailureSlackAlertIfEnabled(
                        slack.title(),
                        slack.detail(),
                        trrs,
                        Context.accountId.get(),
                        "updateIssueCountAndStateInSummary"
                );
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateIssueCountAndStateInSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }

        if (trrs == null || trrs.getTestResultsCount() != 0) {
            try {
                int timeNow = Context.now();
                sendSlack(trrs, totalCountIssues, Context.accountId.get());
                loggerMaker.infoAndAddToDb("Slack alert sent successfully for trrs " + trrs.getId() + " accountId " + Context.accountId.get() + " time taken " + (Context.now() - timeNow));
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb(e, "error in sending slack alert for testing" + e);
            }
        }

        return Action.SUCCESS.toUpperCase();
    }

    public String updateMetadataInSummary() {
        try {
            trrs = DbLayer.updateMetadataInSummary(summaryId, metadata);
            if (trrs != null && trrs.getTestingRunId() != null) {
                trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateMetadataInSummary " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public static void sendSlack(TestingRunResultSummary trrs, Map<String, Integer> totalCountIssues, int accountId) {
        TestingRun testingRun = DbLayer.findTestingRun(trrs.getTestingRunId().toHexString());
        loggerMaker.infoAndAddToDb("Trying to send slack alert for trrs " + trrs.getId() + " accountId " + accountId);

        if (!testingRun.getSendSlackAlert()) {
            loggerMaker.infoAndAddToDb("Not sending slack alert for trrs " + trrs.getId());
            return;
        }

        String summaryId = trrs.getHexId();

        int totalApis = trrs.getTotalApis();
        String testType =  TestingRun.findTestType(testingRun,trrs);
        int countIssues = totalCountIssues.values().stream().mapToInt(Integer::intValue).sum();
        long nextTestRun = testingRun.getPeriodInSeconds() == 0 ? 0 : ((long) testingRun.getScheduleTimestamp() + (long) testingRun.getPeriodInSeconds());
        long scanTimeInSeconds = Math.abs(Context.now() - trrs.getStartTimestamp());

        String collectionName = null;
        TestingEndpoints testingEndpoints = testingRun.getTestingEndpoints();
        if(testingEndpoints != null && testingEndpoints.getType() != null && testingEndpoints.getType().equals(TestingEndpoints.Type.COLLECTION_WISE)) {
            CollectionWiseTestingEndpoints collectionWiseTestingEndpoints = (CollectionWiseTestingEndpoints) testingEndpoints;
            int apiCollectionId = collectionWiseTestingEndpoints.getApiCollectionId();
            ApiCollection apiCollection = DbLayer.fetchApiCollectionMeta(apiCollectionId);
            collectionName = apiCollection.getName();
        }
        if(testingEndpoints != null && testingEndpoints.getType() != null && testingEndpoints.getType().equals(TestingEndpoints.Type.MULTI_COLLECTION)) {
            MultiCollectionTestingEndpoints multiCollectionTestingEndpoints = (MultiCollectionTestingEndpoints) testingEndpoints;
            List<Integer> apiCollectionIds = multiCollectionTestingEndpoints.getApiCollectionIds();
            if (apiCollectionIds != null && !apiCollectionIds.isEmpty()) {
                ApiCollection apiCollection = DbLayer.fetchApiCollectionMeta(apiCollectionIds.get(0));
                collectionName = apiCollection.getName();
            }
        }
        
        int newIssues = 0;
        List<TestingRunIssues> testingRunIssuesList = DbLayer.fetchOpenIssues(summaryId);
        Map<String, Integer> apisAffectedCount = new HashMap<>();
        for (TestingRunIssues testingRunIssues: testingRunIssuesList) {
            String testSubCategory = testingRunIssues.getId().getTestSubCategory();
            int totalApisAffected = apisAffectedCount.getOrDefault(testSubCategory, 0)+1;
            apisAffectedCount.put(testSubCategory, totalApisAffected);
            if(testingRunIssues.getCreationTime() > trrs.getStartTimestamp()) newIssues++;
        }

        testingRunIssuesList.sort(Comparator.comparing(TestingRunIssues::getSeverity));

        List<NewIssuesModel> newIssuesModelList = new ArrayList<>();
        for(TestingRunIssues testingRunIssues : testingRunIssuesList) {
            if(testingRunIssues.getCreationTime() > trrs.getStartTimestamp()) {
                String testRunResultId;
                if(newIssuesModelList.size() <= 5) {
                    Bson filterForRunResult = Filters.and(
                            Filters.eq(TestingRunResult.TEST_RUN_RESULT_SUMMARY_ID, testingRunIssues.getLatestTestingRunSummaryId()),
                            Filters.eq(TestingRunResult.TEST_SUB_TYPE, testingRunIssues.getId().getTestSubCategory()),
                            Filters.eq(TestingRunResult.API_INFO_KEY, testingRunIssues.getId().getApiInfoKey())
                    );
                    TestingRunResult testingRunResult = DbLayer.fetchTestingRunResults(filterForRunResult);
                    testRunResultId = testingRunResult.getHexId();
                } else testRunResultId = "";

                String issueCategory = testingRunIssues.getId().getTestSubCategory();
                newIssuesModelList.add(new NewIssuesModel(
                        issueCategory,
                        testRunResultId,
                        apisAffectedCount.get(issueCategory),
                        testingRunIssues.getCreationTime()
                ));
            }
        }
        loggerMaker.infoAndAddToDb("Build slack payload successfully for trrs " + trrs.getId() + " slack channel id " + testingRun.getSelectedSlackChannelId());
        SlackAlerts apiTestStatusAlert = new APITestStatusAlert(
                testingRun.getName(),
                totalCountIssues.getOrDefault(GlobalEnums.Severity.CRITICAL.name(), 0),
                totalCountIssues.getOrDefault(GlobalEnums.Severity.HIGH.name(), 0),
                totalCountIssues.getOrDefault(GlobalEnums.Severity.MEDIUM.name(), 0),
                totalCountIssues.getOrDefault(GlobalEnums.Severity.LOW.name(), 0),
                countIssues,
                newIssues,
                totalApis,
                collectionName,
                scanTimeInSeconds,
                testType,
                nextTestRun,
                newIssuesModelList,
                testingRun.getHexId(),
                summaryId
        );
        SlackSender.sendAlert(accountId, apiTestStatusAlert, testingRun.getSelectedSlackChannelId());
    }

    /**
     * Sends a failure alert to the account's Slack webhooks when the parent {@link TestingRun} has
     * Slack notifications enabled, using the same channel selection as {@link #sendSlack(TestingRunResultSummary, Map, int)}.
     * Public so {@code TestingFailureSlackLocalHarness} can exercise the same path locally.
     */
    public static void sendTestingFailureSlackAlertIfEnabled(
            String title,
            String detailMessage,
            TestingRunResultSummary trrs,
            int accountId,
            String logContext
    ) {
        if (trrs == null || trrs.getTestingRunId() == null) {
            loggerMaker.infoAndAddToDb("Skipping testing failure slack (" + logContext + "): no summary or testingRunId");
            return;
        }
        TestingRun testingRun = DbLayer.findTestingRun(trrs.getTestingRunId().toHexString());
        if (testingRun == null) {
            loggerMaker.infoAndAddToDb("Skipping testing failure slack (" + logContext + "): testing run not found");
            return;
        }
        if (!testingRun.getSendSlackAlert()) {
            loggerMaker.infoAndAddToDb("Skipping testing failure slack (" + logContext + "): sendSlackAlert disabled for run " + testingRun.getHexId());
            return;
        }
        SlackSender.sendTestingFailureAlert(title, detailMessage, accountId, testingRun.getSelectedSlackChannelId());
    }

    private static AtomicInteger tagHitCount = new AtomicInteger(0);
    private static AtomicInteger tagMissCount = new AtomicInteger(0);

    private List<CollectionTags> checkTagsNeedUpdates(List<CollectionTags> tags, int apiCollectionId) {
        
        if(tags == null || tags.isEmpty()){
            return null;
        }

        StringBuilder combinedTags = new StringBuilder();
        tags.sort(Comparator.comparing(CollectionTags::getKeyName));

        for (CollectionTags ctag : tags) {
            if (combinedTags.length() > 0) {
                combinedTags.append(", ");
            }
            combinedTags.append(ctag.getKeyName()).append("=").append(ctag.getValue());

        }

        String singleTagString = combinedTags.toString();
        if (ParamFilter.isNewEntry(Context.accountId.get(), apiCollectionId, "", "", singleTagString)) {
            tagMissCount.incrementAndGet();
            loggerMaker.info("New tags found for apiCollectionId: " + apiCollectionId
                + " accountId: " + Context.accountId.get() + " Bloom filter tagMissCount: " + tagMissCount.get());
            return tags;
        }

        // Monitor bloom filter efficacy
        tagHitCount.incrementAndGet();
        loggerMaker.info("Skipping tags updates, already present for apiCollectionId: " + apiCollectionId
                + " accountId: " + Context.accountId.get() + " Bloom filter tagHitCount: " + tagHitCount.get());
        return null;
    }

    public String createCollectionSimpleForVpc() {
        try {
            if (!isLatestRagDetection && tagsList != null) {
                tagsList.removeIf(t -> t != null && Constants.AKTO_RAG_DATABASE_TAG.equals(t.getKeyName()));
            }
            DbLayer.createCollectionSimpleForVpc(vxlanId, vpcId, checkTagsNeedUpdates(tagsList, vxlanId), accessType);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in createCollectionSimpleForVpc " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String createCollectionForHostAndVpc() {
        try {
            if (!isLatestRagDetection && tagsList != null) {
                tagsList.removeIf(t -> t != null && Constants.AKTO_RAG_DATABASE_TAG.equals(t.getKeyName()));
            }
            DbLayer.createCollectionForHostAndVpc(host, colId, vpcId, checkTagsNeedUpdates(tagsList, colId), accessType, skills);
            boolean isMcpServer = tagsList != null
                && tagsList.stream().anyMatch(t -> Constants.AKTO_MCP_SERVER_TAG.equals(t.getKeyName()));
            if (isMcpServer) {
                try {
                    McpAuditInfo auditInfo = new McpAuditInfo(
                        Context.now(),
                        "",
                        Constants.AKTO_MCP_SERVER_TAG,
                        0,
                        host,
                        "",
                        null,
                        colId,
                        null,
                        null
                    );
                    DbLayer.insertMCPAuditDataLog(auditInfo);
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Error creating or inserting MCP audit info: " + e.toString());
                }
            }
            boolean isBrowserLlm = tagsList != null
                && tagsList.stream().anyMatch(t -> Constants.AKTO_BROWSER_LLM_TAG.equals(t.getKeyName()));
            if (isBrowserLlm) {
                insertBrowserLlmAuditInfo(host);
            }
            if (mcpServerCollectionInfo != null) {
                try {
                    DbLayer.upsertEndpointMcpConfig(mcpServerCollectionInfo);
                } catch (Exception e) {
                    loggerMaker.errorAndAddToDb(e, "Error upserting endpoint mcp config: " + e.toString());
                }
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in createCollectionForHostAndVpc " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Same grouping as the Agentic assets LLMs tab (AgenticObserveAction.extractServiceNameForGrouping), so both tabs list the same sites.
    private static final Set<String> BROWSER_LLM_SUFFIX_TLDS = new HashSet<>(Arrays.asList(
            "io", "com", "net", "org", "cloud", "dev", "app", "ai", "co"));

    private static String browserLlmSite(String hostName) {
        if (hostName == null || hostName.trim().isEmpty() || hostName.contains("not-attached")) return null;
        String host = hostName.toLowerCase();
        String[] parts = host.split("\\.");
        if (parts.length < 3 || BROWSER_LLM_SUFFIX_TLDS.contains(parts[2])) return host;
        return String.join(".", Arrays.copyOfRange(parts, 2, parts.length));
    }

    // One mcp_audit_info row per browser LLM site (<user>.<browser>.<site> -> site) for Audit Data -> LLMs.
    private void insertBrowserLlmAuditInfo(String host) {
        String site = browserLlmSite(host);
        if (site == null) return;
        try {
            McpAuditInfo auditInfo = new McpAuditInfo(Context.now(), "", Constants.AKTO_BROWSER_LLM_TAG, 0, site, "", null, 0, null, null);
            auditInfo.setContextSource(GlobalEnums.CONTEXT_SOURCE.ENDPOINT.name());
            DbLayer.insertMCPAuditDataLog(auditInfo);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error inserting browser LLM audit info for host " + host + ": " + e.toString());
        }
    }

    public String createCollectionForServiceTag() {
        try {
            if (!isLatestRagDetection && tagsList != null) {
                tagsList.removeIf(t -> t != null && Constants.AKTO_RAG_DATABASE_TAG.equals(t.getKeyName()));
            }
            DbLayer.createCollectionForServiceTag(colId, serviceTagValue, hostNames, tagsList, hostName, accessType);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in createCollectionForServiceTag " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String addHostNameToServiceTagCollection() {
        try {
            DbLayer.addHostNameToServiceTagCollection(colId, hostName);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in addHostNameToServiceTagCollection " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateServiceTagCollectionTags() {
        try {
            DbLayer.updateServiceTagCollectionTags(colId, checkTagsNeedUpdates(tagsList, colId));
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateServiceTagCollectionTags " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchEndpointsInCollectionUsingHost() {
        try {
            apiInfoList = DbLayer.fetchEndpointsInCollectionUsingHost(apiCollectionId, skip, deltaPeriodValue);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchEndpointsInCollectionUsingHost " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchOtpTestData() {
        try {
            otpTestData = DbLayer.fetchOtpTestData(uuid, currTime);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchOtpTestData " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchRecordedLoginFlowInput() {
        try {
            recordedLoginFlowInput = DbLayer.fetchRecordedLoginFlowInput();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchRecordedLoginFlowInput " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchLoginFlowStepsData() {
        try {
            loginFlowStepsData = DbLayer.fetchLoginFlowStepsData(userId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchLoginFlowStepsData " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateLoginFlowStepsData() {
        try {
            DbLayer.updateLoginFlowStepsData(userId, valuesMap);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateLoginFlowStepsData " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String persistRecordedLoginFlowScreenshots() {
        try {
            if (recordedLoginScreenshotRoleName == null) {
                return Action.ERROR.toUpperCase();
            }
            DbLayer.persistRecordedLoginFlowScreenshots(
                    recordedLoginScreenshotRoleName,
                    userId,
                    recordedLoginFlowScreenshotsBase64);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in persistRecordedLoginFlowScreenshots " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchDependencyFlowNodesByApiInfoKey() {
        try {
            node = DbLayer.fetchDependencyFlowNodesByApiInfoKey(apiCollectionId, url, methodVal);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchDependencyFlowNodesByApiInfoKey " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSampleDataForEndpoints() {
        try {
            sampleDatas = DbLayer.fetchSampleDataForEndpoints(endpoints);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSampleDataForEndpoints " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchNodesForCollectionIds() {
        try {
            nodes = DbLayer.fetchNodesForCollectionIds(apiCollectionIds,removeZeroLevel, skip);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchNodesForCollectionIds " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String countTestingRunResultSummaries() {
        try {
            count = DbLayer.countTestingRunResultSummaries(testingRunHexId, sinceTimestamp, TestingRun.State.valueOf(state));
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in countTestingRunResultSummaries " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkinsertApiHitCount() {

        try {
            List<ApiHitCountInfo> apiHitCountInfos = new ArrayList<>();
            for (BasicDBObject obj: apiHitCountInfoList) {
                ApiHitCountInfo apiHitCountInfo = objectMapper.readValue(obj.toJson(), ApiHitCountInfo.class);
                apiHitCountInfos.add(apiHitCountInfo);
            }
            DbLayer.bulkinsertApiHitCount(apiHitCountInfos);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in bulkinsertApiHitCount " + e.toString());
            return Action.ERROR.toUpperCase();
        }

        return Action.SUCCESS.toUpperCase();
    }

    public String overageApisExists() {
        try {
            exists = DbLayer.overageApisExists(apiCollectionId, this.urlType, method, url);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in overageApisExists " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    List<DependencyNode> dependencyNodes;

    public List<DependencyNode> getDependencyNodes() {
        return dependencyNodes;
    }

    public void setDependencyNodes(List<DependencyNode> dependencyNodes) {
        this.dependencyNodes = dependencyNodes;
    }

    String reqMethod;
    
    public String getReqMethod() {
        return reqMethod;
    }

    public void setReqMethod(String reqMethod) {
        this.reqMethod = reqMethod;
    }

    public String findDependencyNodes() {
        try {
            dependencyNodes = DbLayer.findDependencyNodes(apiCollectionId, url, methodVal, reqMethod);
        } catch(Exception e){
            e.printStackTrace();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchTestScript() {
        try {
            TestScript.Type type = null;
            if (testScriptType != null && !testScriptType.isEmpty()) {
                try {
                    type = TestScript.Type.valueOf(testScriptType);
                } catch (IllegalArgumentException e) {
                    loggerMaker.errorAndAddToDb(e, "Invalid testScriptType in fetchTestScript: " + testScriptType);
                    return Action.ERROR.toUpperCase();
                }
            }
            testScript = DbLayer.fetchTestScript(type);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestScript " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    @Setter
    String testScriptId;
    public String fetchTestScriptById() {
        if (testScriptId == null || testScriptId.isEmpty()) {
            addActionError("testScriptId is required");
            return Action.ERROR.toUpperCase();
        }
        try {
            testScript = DbLayer.fetchTestScriptById(testScriptId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestScriptById " + testScriptId);
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    List<String> testSuiteId;
    List<String> testSuiteTestSubCategories;
    public String findTestSubCategoriesByTestSuiteId() {
        try {
            testSuiteTestSubCategories = DbLayer.findTestSubCategoriesByTestSuiteId(testSuiteId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchTestSubCategoriesByTestSuiteId " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchCurrentTestingRunDetailsFromEditor(){
        try {
            testingRunPlayground = DbLayer.getCurrentTestingRunDetailsFromEditor(this.ts);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in getCurrentTestingRunDetailsFromEditor " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }


    public List<SvcToSvcGraphEdge> svcToSvcGraphEdges;
    public List<SvcToSvcGraphNode> svcToSvcGraphNodes;

    public String findSvcToSvcGraphNodes() {
        try {
            this.svcToSvcGraphNodes = DbLayer.findSvcToSvcGraphNodes(startTimestamp, endTimestamp, skip, limit);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findSvcToSvcGraphNodes " + e.toString());
            return Action.ERROR.toUpperCase();
        }

        return Action.SUCCESS.toUpperCase();

    }

    public String findSvcToSvcGraphEdges() {
        try {
            this.svcToSvcGraphEdges = DbLayer.findSvcToSvcGraphEdges(startTimestamp, endTimestamp, skip, limit);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in findSvcToSvcGraphEdges " + e.toString());
            return Action.ERROR.toUpperCase();
        }

        return Action.SUCCESS.toUpperCase();
    }

    public String updateSvcToSvcGraphEdges() {
        try {
            DbLayer.updateSvcToSvcGraphEdges(this.svcToSvcGraphEdges);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateSvcToSvcGraphEdges " + e.toString());
            return Action.ERROR.toUpperCase();
        }

        return Action.SUCCESS.toUpperCase();
    }

    public String updateSvcToSvcGraphNodes() {
        try {
            DbLayer.updateSvcToSvcGraphNodes(this.svcToSvcGraphNodes);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateSvcToSvcGraphNodes " + e.toString());
            return Action.ERROR.toUpperCase();
        }

        return Action.SUCCESS.toUpperCase();
    }

    public String updateTestingRunPlaygroundStateAndResult(){
        try {
            TestingRunPlayground.TestingRunPlaygroundType playgroundType = this.testingRunPlayground != null
                    ? this.testingRunPlayground.getTestingRunPlaygroundType()
                    : this.getTestingRunPlaygroundType();
            switch (playgroundType) {
                case TEST_EDITOR_PLAYGROUND:
                    Map<String, WorkflowNodeDetails> data = new HashMap<>();
                    try {
                        if (this.testingRunResult != null && this.testingRunResult.get("workflowTest") != null) {
                            Map<String, BasicDBObject> x = (Map) (((Map) this.testingRunResult.get("workflowTest"))
                                    .get("mapNodeIdToWorkflowNodeDetails"));
                            if (x != null) {
                                for (String tmp : x.keySet()) {
                                    ((Map) x.get(tmp)).remove("authMechanism");
                                    ((Map) x.get(tmp)).remove("customAuthTypes");
                                    data.put(tmp, objectMapper.convertValue(x.get(tmp), YamlNodeDetails.class));
                                }
                            }
                        }
                    } catch (Exception e) {
                        loggerMaker.errorAndAddToDb(e, "Error in insertTestingRunResults in testingRunPlayground mapNodeIdToWorkflowNodeDetails" + e.toString());
                        e.printStackTrace();
                    }
                    TestingRunResult testingRunResult = objectMapper.readValue(this.testingRunResult.toJson(), TestingRunResult.class);
                    applyAiSummaryTracesFromPayload(testingRunResult, this.testingRunResult);
                    if(testingRunResult.getSingleTestResults()!=null){
                        testingRunResult.setTestResults(new ArrayList<>(testingRunResult.getSingleTestResults()));
                    }else if(testingRunResult.getMultiExecTestResults() !=null){
                        testingRunResult.setTestResults(new ArrayList<>(testingRunResult.getMultiExecTestResults()));
                    }
                    applyAiSummaryTracesFromPayload(testingRunResult, this.testingRunResult);

                    try {
                        if (!data.isEmpty()) {
                            testingRunResult.getWorkflowTest().setMapNodeIdToWorkflowNodeDetails(data);
                        }
                    } catch (Exception e) {
                        loggerMaker.errorAndAddToDb(e, "Error in insertTestingRunResults testingRunPlayground mapNodeIdToWorkflowNodeDetails2" + e.toString());
                        e.printStackTrace();
                    }
                    DbLayer.updateTestingRunPlayground(new ObjectId(this.testingRunPlaygroundId), testingRunResult);
                    break;
                case POSTMAN_IMPORTS:
                    if (this.getOriginalHttpResponse() != null) {
                        DbLayer.updateTestingRunPlayground(new ObjectId(this.testingRunPlaygroundId), this.getOriginalHttpResponse());
                    }
                    break;
                case LOGIN_FLOW_TEST:
                case RECORDED_JSON_FLOW:
                    if (this.testingRunPlayground != null) {
                        DbLayer.updateTestingRunPlayground(this.testingRunPlayground);
                    }
                    break;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateTestingRunPlaygroundStateAndResult " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchOpenApiSchema() {
        try {
            openApiSchema = DbLayer.fetchOpenApiSchema(apiCollectionId);
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.errorAndAddToDb(e, "Error in fetchOpenApiSchema " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertDataIngestionLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.DATA_INGESTION_LOG, Context.accountId.get(), dbLog, false);
                logWrite(LogPipeline.DATA_INGESTION_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            DbLayer.insertDataIngestionLog(dbLog);
            logWrite(LogPipeline.DATA_INGESTION_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.errorAndAddToDb(e, "Error insertDataIngestionLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }



    public String insertMCPAuditDataLog() {
        try {
            DbLayer.insertMCPAuditDataLog(auditInfo);
        } catch (Exception e) {
            e.printStackTrace();
            loggerMaker.errorAndAddToDb(e, "Error insertMCPAuditDataLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateMcpAuditInfo() {
        try {
            DbLayer.updateMcpAuditInfo(auditInfo.getType(), auditInfo.getResourceName(), auditInfo.getMcpHost(), auditInfo.getComponentRiskAnalysis());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateMcpAuditInfo " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }
    
    // MCP Recon methods
    public String fetchPendingMcpReconRequests() {
        try {
            mcpReconRequests = DbLayer.fetchPendingMcpReconRequests();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchPendingMcpReconRequests " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }
    
    public String updateMcpReconRequestStatus() {
        try {
            DbLayer.updateMcpReconRequestStatus(new ObjectId(this.requestId), newStatus, serversFound);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateMcpReconRequestStatus " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    List<AgentConversationResult> conversationResults;

    public List<AgentConversationResult> getConversationResults() {
        return conversationResults;
    }

    public void setConversationResults(List<AgentConversationResult> conversationResults) {
        this.conversationResults = conversationResults;
    }

    @Getter
    List<String> docIds;

    public String storeConversationResults() {
        try {
            this.docIds = DbLayer.storeConversationResults(conversationResults);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in storeConversationResults " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    @Setter
    Map<String, Object> toolsMetadata;
    @Setter
    String docId;

    public String updateAgentConversationToolsMetadata(){
        try {
            DbLayer.updateAgentConversationToolsMetadata(docId, toolsMetadata);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateAgentConversationToolsMetadata " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String bulkWriteAgentTrafficLogs() {
        return Action.SUCCESS.toUpperCase();
    }
    
    public String storeMcpReconResultsBatch() {
        try {
            DbLayer.storeMcpReconResultsBatch(serverDataList);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in storeMcpReconResultsBatch " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertPuppeteerLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.PUPPETEER_LOG, Context.accountId.get(), dbLog, false);
                logWrite(LogPipeline.PUPPETEER_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            PupeteerLogsDao.instance.insertOne(dbLog, WriteConcern.W1);
            logWrite(LogPipeline.PUPPETEER_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertPuppeteerLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertSmartTestingLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.SMART_TESTING_LOG, Context.accountId.get(), dbLog, false);
                logWrite(LogPipeline.SMART_TESTING_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            SmartTestingLogsDao.instance.insertOne(dbLog, WriteConcern.W1);
            logWrite(LogPipeline.SMART_TESTING_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertSmartTestingLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    static final int MAX_SMART_TESTING_EVENTS_PER_CALL = 200;
    static final int MAX_SMART_TESTING_EVENT_CONTENT = 20000;
    static final int MAX_SMART_TESTING_STATUS_REASON = 1000;
    static final int MAX_SMART_TESTING_MESSAGES_PER_FETCH = 50;

    private static String cutTo(String value, int max) {
        if (value == null || value.length() <= max) return value;
        return value.substring(0, max);
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public String startSmartTestingRun() {
        try {
            String key = smartTestingRun == null ? null : smartTestingRun.getString(SmartTestingRun.RUN_KEY);
            if (isBlank(key)) {
                addActionError("smartTestingRun.runKey is required");
                return Action.ERROR.toUpperCase();
            }
            int now = Context.now();
            SmartTestingRunDao.instance.updateOne(
                Filters.eq(SmartTestingRun.RUN_KEY, key),
                Updates.combine(
                    Updates.set(SmartTestingRun.TESTING_RUN_RESULT_SUMMARY_ID, smartTestingRun.getString(SmartTestingRun.TESTING_RUN_RESULT_SUMMARY_ID)),
                    Updates.set("apiCollectionId", smartTestingRun.getInt("apiCollectionId", 0)),
                    Updates.set("method", smartTestingRun.getString("method")),
                    Updates.set("url", smartTestingRun.getString("url")),
                    Updates.set("testSubType", smartTestingRun.getString("testSubType")),
                    Updates.set(SmartTestingRun.STATUS, SmartTestingRun.Status.RUNNING.name()),
                    Updates.set(SmartTestingRun.STARTED_TS, now),
                    Updates.set(SmartTestingRun.UPDATED_TS, now)
                )
            );
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in startSmartTestingRun " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertSmartTestingEvents() {
        try {
            if (isBlank(runKey)) {
                addActionError("runKey is required");
                return Action.ERROR.toUpperCase();
            }
            if (smartTestingEvents != null && smartTestingEvents.size() > MAX_SMART_TESTING_EVENTS_PER_CALL) {
                addActionError("too many smartTestingEvents in one request: " + smartTestingEvents.size() + " > " + MAX_SMART_TESTING_EVENTS_PER_CALL);
                return Action.ERROR.toUpperCase();
            }
            int now = Context.now();
            List<SmartTestingEvent> events = new ArrayList<>();
            if (smartTestingEvents != null) {
                for (BasicDBObject obj : smartTestingEvents) {
                    if (obj == null) continue;
                    SmartTestingEvent event = new SmartTestingEvent();
                    event.setRunKey(runKey);
                    event.setSeq(obj.getInt(SmartTestingEvent.SEQ, 0));
                    event.setPhase(obj.getString(SmartTestingEvent.PHASE));
                    event.setAttempt(obj.getInt(SmartTestingEvent.ATTEMPT, 0));
                    event.setContent(cutTo(obj.getString(SmartTestingEvent.CONTENT), MAX_SMART_TESTING_EVENT_CONTENT));
                    event.setTimestamp(now); // stored time, not the sender's: the live view reads new events by this time
                    events.add(event);
                }
            }
            if (!events.isEmpty()) {
                try {
                    SmartTestingEventDao.instance.getMCollection().insertMany(events, new InsertManyOptions().ordered(false));
                } catch (com.mongodb.MongoBulkWriteException e) {
                    // A retried call re-sends events already stored (unique runKey+seq): those duplicates are fine.
                    for (com.mongodb.bulk.BulkWriteError error : e.getWriteErrors()) {
                        if (error.getCode() != 11000) throw e;
                    }
                }
            }
            SmartTestingRunDao.instance.updateOneNoUpsert(
                Filters.eq(SmartTestingRun.RUN_KEY, runKey),
                Updates.set(SmartTestingRun.UPDATED_TS, now)
            );
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertSmartTestingEvents " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String finishSmartTestingRun() {
        try {
            if (isBlank(runKey)) {
                addActionError("runKey is required");
                return Action.ERROR.toUpperCase();
            }
            SmartTestingRun.Status status;
            try {
                status = SmartTestingRun.Status.valueOf(smartTestingRunStatus);
            } catch (Exception e) {
                status = null;
            }
            if (status == null || status == SmartTestingRun.Status.RUNNING) {
                addActionError("unknown smartTestingRunStatus: " + smartTestingRunStatus);
                return Action.ERROR.toUpperCase();
            }
            int now = Context.now();
            SmartTestingRunDao.instance.updateOneNoUpsert(
                Filters.eq(SmartTestingRun.RUN_KEY, runKey),
                Updates.combine(
                    Updates.set(SmartTestingRun.STATUS, status.name()),
                    Updates.set("statusReason", cutTo(smartTestingRunStatusReason, MAX_SMART_TESTING_STATUS_REASON)),
                    Updates.set(SmartTestingRun.ENDED_TS, now),
                    Updates.set(SmartTestingRun.UPDATED_TS, now)
                )
            );
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in finishSmartTestingRun " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchSmartTestingMessages() {
        try {
            if (isBlank(runKey)) {
                addActionError("runKey is required");
                return Action.ERROR.toUpperCase();
            }
            List<SmartTestingMessage> found = SmartTestingMessageDao.instance.findAll(
                Filters.and(
                    // this run's own messages, and those sent to its whole test run
                    isBlank(smartTestingSummaryId)
                        ? Filters.eq(SmartTestingMessage.RUN_KEY, runKey)
                        : Filters.in(SmartTestingMessage.RUN_KEY, runKey, SmartTestingMessage.summaryRunKey(smartTestingSummaryId)),
                    Filters.gt(SmartTestingMessage.TIMESTAMP, messagesAfter)
                ),
                0, MAX_SMART_TESTING_MESSAGES_PER_FETCH, Sorts.ascending(SmartTestingMessage.TIMESTAMP)
            );
            smartTestingMessages = new ArrayList<>();
            for (SmartTestingMessage message : found) {
                BasicDBObject obj = new BasicDBObject();
                obj.put(SmartTestingMessage.KIND, message.getKind() == null ? null : message.getKind().name());
                obj.put(SmartTestingMessage.TEXT, message.getText());
                obj.put(SmartTestingMessage.TIMESTAMP, message.getTimestamp());
                smartTestingMessages.add(obj);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSmartTestingMessages " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Smart-testing memory: what the service learned about an API host, read at the start of a scan and written as it
    // learns. Request fields reused from other endpoints: host, key, limit, updatedAfter.
    List<String> kinds;
    boolean includeExpired;
    String kind;
    List<BasicDBObject> smartTestingMemoryUpdates;
    List<BasicDBObject> smartTestingMemory;
    int upserted;
    List<BasicDBObject> rejected;
    long deleted;

    public String fetchSmartTestingMemory() {
        try {
            if (isBlank(host)) {
                addActionError("host is required");
                return Action.ERROR.toUpperCase();
            }
            smartTestingMemory = SmartTestingMemoryDao.instance.fetch(host, kinds,
                updatedAfter == null ? 0 : updatedAfter, includeExpired, limit, Context.now());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSmartTestingMemory " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Accounts whose smart_testing_memory indexes were created or seen by this process: DaoInit.createIndices() does not
    // run for every existing account, and without the unique index two services writing the same new fact store it twice.
    private static final Set<Integer> smartTestingMemoryIndexesReady = ConcurrentHashMap.newKeySet();

    private static void ensureSmartTestingMemoryIndexes() {
        Integer accountId = Context.accountId.get();
        if (accountId == null || !smartTestingMemoryIndexesReady.add(accountId)) return;
        try {
            SmartTestingMemoryDao.instance.createIndicesIfAbsent();
        } catch (Exception e) {
            smartTestingMemoryIndexesReady.remove(accountId);
            loggerMaker.errorAndAddToDb(e, "Error creating smart_testing_memory indexes for accountId=" + accountId);
        }
    }

    public String upsertSmartTestingMemory() {
        try {
            if (smartTestingMemoryUpdates != null && smartTestingMemoryUpdates.size() > SmartTestingMemoryDao.MAX_UPDATES_PER_CALL) {
                addActionError("too many smartTestingMemoryUpdates in one request: " + smartTestingMemoryUpdates.size()
                    + " > " + SmartTestingMemoryDao.MAX_UPDATES_PER_CALL);
                return Action.ERROR.toUpperCase();
            }
            ensureSmartTestingMemoryIndexes();
            SmartTestingMemoryDao.UpsertResult result = SmartTestingMemoryDao.instance.upsert(smartTestingMemoryUpdates, Context.now());
            upserted = result.getUpserted();
            rejected = result.getRejected();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in upsertSmartTestingMemory " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String deleteSmartTestingMemory() {
        try {
            String error = SmartTestingMemoryDao.deleteRequestError(host, kind, key);
            if (error != null) {
                addActionError(error);
                return Action.ERROR.toUpperCase();
            }
            deleted = SmartTestingMemoryDao.instance.delete(host,
                isBlank(kind) ? null : SmartTestingMemoryDao.parseKind(kind), isBlank(key) ? null : key);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in deleteSmartTestingMemory " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public void setKinds(List<String> kinds) {
        this.kinds = kinds;
    }

    public void setIncludeExpired(boolean includeExpired) {
        this.includeExpired = includeExpired;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public void setSmartTestingMemoryUpdates(List<BasicDBObject> smartTestingMemoryUpdates) {
        this.smartTestingMemoryUpdates = smartTestingMemoryUpdates;
    }

    public List<BasicDBObject> getSmartTestingMemory() {
        return smartTestingMemory;
    }

    public int getUpserted() {
        return upserted;
    }

    public List<BasicDBObject> getRejected() {
        return rejected;
    }

    public long getDeleted() {
        return deleted;
    }

    // Tracks which accounts' dast_logs capped collection has already been verified/created in
    // this JVM's lifetime, so the (relatively expensive) existence check in createIndicesIfAbsent()
    // runs at most once per account per process instead of on every single log insert.
    private static final Set<Integer> dastLogsCappedCollectionReady = ConcurrentHashMap.newKeySet();

    public String insertDastLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            int accountId = Context.accountId.get();
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                // consumer creates the capped collection in the logs DB; nothing to ensure on the main DB
                LogPipeline.publishLog(LogPipeline.DAST_LOG, accountId,
                        new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp")), false);
                logWrite(LogPipeline.DAST_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            // Self-healing: guarantees dast_logs is created CAPPED (bounded size/doc count) before
            // the first write for this account, whether the account is brand new (also covered by
            // DaoInit.createIndices()) or predates this endpoint — an uncapped collection here would
            // grow without limit and risk taking down Mongo/cyborg over time.
            if (dastLogsCappedCollectionReady.add(accountId)) {
                try {
                    DastLogsDao.instance.createIndicesIfAbsent();
                } catch (Exception e) {
                    dastLogsCappedCollectionReady.remove(accountId);
                    loggerMaker.errorAndAddToDb(e, "Error ensuring dast_logs capped collection for accountId=" + accountId);
                }
            }
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            DastLogsDao.instance.insertOne(dbLog, WriteConcern.W1);
            logWrite(LogPipeline.DAST_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertDastLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Same once-per-account capped-collection guarantee as dast_logs, for the orchestrator's logs.
    private static final Set<Integer> miniTestingOrchestratorLogsReady = ConcurrentHashMap.newKeySet();

    public String insertMiniTestingOrchestratorLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            int accountId = Context.accountId.get();
            long writeStart = System.nanoTime();
            if (LogPipeline.isEnabledForCurrentAccount()) {
                LogPipeline.publishLog(LogPipeline.MINI_TESTING_ORCHESTRATOR_LOG, accountId,
                        new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp")), false);
                logWrite(LogPipeline.MINI_TESTING_ORCHESTRATOR_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
                return Action.SUCCESS.toUpperCase();
            }
            if (miniTestingOrchestratorLogsReady.add(accountId)) {
                try {
                    MiniTestingOrchestratorLogsDao.instance.createIndicesIfAbsent();
                } catch (Exception e) {
                    miniTestingOrchestratorLogsReady.remove(accountId);
                    loggerMaker.errorAndAddToDb(e, "Error ensuring logs_mini_testing_orchestrator capped collection for accountId=" + accountId);
                }
            }
            Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            MiniTestingOrchestratorLogsDao.instance.insertOne(dbLog, WriteConcern.W1);
            logWrite(LogPipeline.MINI_TESTING_ORCHESTRATOR_LOG, KafkaFlowMetrics.PATH_MONGO_DIRECT, writeStart);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertMiniTestingOrchestratorLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertAwsApiGatewayLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            // Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
            // AwsApiGatewayLogsDao.instance.insertOne(dbLog);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertAwsApiGatewayLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String insertGuardrailsServiceLog() {
        if (disableLogWrites) {
            return Action.SUCCESS.toUpperCase();
        }
        try {
            // Main-Mongo writes stay disabled (turned off in #5812). Only accounts routed to the log
            // pipeline get these logs, written by the log consumer into the logs Mongo.
            if (LogPipeline.isEnabledForCurrentAccount()) {
                long writeStart = System.nanoTime();
                Log dbLog = new Log(log.getString("log"), log.getString("key"), log.getInt("timestamp"));
                LogPipeline.publishLog(LogPipeline.GUARDRAILS_SERVICE_LOG, Context.accountId.get(), dbLog, false);
                logWrite(LogPipeline.GUARDRAILS_SERVICE_LOG, KafkaFlowMetrics.PATH_LOG_PIPELINE, writeStart);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertGuardrailsServiceLog " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }


    private List<CrawlerRun> crawlerRuns;
    private List<CrawlerRunDTO> crawlerRunsData;
    private String moduleName;
    private String crawlId;
    private String status;
    private String errorMessage;

    public String fetchPendingDastJobsV2() {
        try {
            crawlerRuns = CrawlerRunDao.instance.findAll(
                    Filters.and(
                            Filters.eq(CrawlerRun.MODULE_NAME, moduleName),
                            Filters.eq(CrawlerRun.STATUS, CrawlerRun.CrawlerRunStatus.PENDING.name())
                    ),
                    0, 1,
                    Sorts.ascending(CrawlerRun.START_TIMESTAMP)
            );
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchPendingDastJobsV2");
            return Action.ERROR.toUpperCase();
        }
    }

    public String fetchPendingDastJobs() {
        try {
            crawlerRuns = CrawlerRunDao.instance.findAll(
                    Filters.and(
                            Filters.eq(CrawlerRun.MODULE_NAME, moduleName),
                            Filters.eq(CrawlerRun.STATUS, CrawlerRun.CrawlerRunStatus.PENDING.name())
                    ),
                    0, 1,
                    Sorts.ascending(CrawlerRun.START_TIMESTAMP)
            );

            // Convert CrawlerRun objects to CrawlerRunDTO with only required fields
            crawlerRunsData = new ArrayList<>();
            for (CrawlerRun crawlerRun : crawlerRuns) {
                CrawlerRunDTO dto = CrawlerRunDTO.fromCrawlerRun(crawlerRun);
                crawlerRunsData.add(dto);
            }

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in fetchPendingDastJobs");
            return Action.ERROR.toUpperCase();
        }
    }

    public String updateDastJobStatus() {
        try {
            if (status == null || status.isEmpty()) {
                loggerMaker.errorAndAddToDb("updateDastJobStatus: missing status for crawlId=" + crawlId);
                return Action.ERROR.toUpperCase();
            }
            Bson updates = null;
            if (status.equals(CrawlerRun.CrawlerRunStatus.RUNNING.name())) {
                updates = Updates.combine(
                        Updates.set(CrawlerRun.STATUS, status),
                        Updates.set(CrawlerRun.START_TIMESTAMP, Context.now())
                );
            } else if (status.equals(CrawlerRun.CrawlerRunStatus.COMPLETED.name())) {
                updates = Updates.combine(
                        Updates.set(CrawlerRun.STATUS, status),
                        Updates.set(CrawlerRun.END_TIMESTAMP, Context.now())
                );
            } else if (status.equals(CrawlerRun.CrawlerRunStatus.FAILED.name())) {
                updates = Updates.combine(
                        Updates.set(CrawlerRun.STATUS, status),
                        Updates.set(CrawlerRun.END_TIMESTAMP, Context.now()),
                        Updates.set(CrawlerRun.ERROR_MESSAGE, errorMessage)
                );
            } else if (status.equals(CrawlerRun.CrawlerRunStatus.STOPPED.name())) {
                updates = Updates.combine(
                        Updates.set(CrawlerRun.STATUS, status),
                        Updates.set(CrawlerRun.END_TIMESTAMP, Context.now())
                );
            }

            // Fallback so an unrecognized status still persists, and we never
            // call updateOne with a null update (which would throw).
            if (updates == null) {
                updates = Updates.set(CrawlerRun.STATUS, status);
            }

            CrawlerRunDao.instance.updateOne(
                    Filters.eq(CrawlerRun.CRAWL_ID, crawlId),
                    updates
            );

            // Trigger tests after successful crawling completion
            if (status.equals(CrawlerRun.CrawlerRunStatus.COMPLETED.name())) {
                CrawlerRun crawlerRun = CrawlerRunDao.instance.findOne(
                        Filters.eq(CrawlerRun.CRAWL_ID, crawlId)
                );
                triggerTestsAfterCrawling(crawlerRun);
            }

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in updateDastJobStatus");
            return Action.ERROR.toUpperCase();
        }
    }

    /**
     * Returns the current status of a crawl by crawlId so the crawler can detect
     * a dashboard-issued STOP_REQUESTED while a job is running. Response shape:
     * { "status": "<CrawlerRunStatus>" }.
     */
    public String checkCrawlStatus() {
        try {
            CrawlerRun crawlerRun = CrawlerRunDao.instance.findOne(
                    Filters.eq(CrawlerRun.CRAWL_ID, crawlId)
            );
            this.status = (crawlerRun != null && crawlerRun.getStatus() != null)
                    ? crawlerRun.getStatus().name() : null;
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "error in checkCrawlStatus");
            return Action.ERROR.toUpperCase();
        }
    }

    private Trace trace;
    private List<Span> spans;
    private Map<String, ApiCollection.ServiceGraphEdgeInfo> serviceGraphEdges;

    public String storeTrace() {

        try {
            DbLayer.storeTrace(trace);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in storeTrace " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String upsertNewRelicTrace() {
        try {
            DbLayer.upsertNewRelicTrace(trace, spans);
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Could not upsert New Relic trace: " + e.getClass().getSimpleName());
            return Action.ERROR.toUpperCase();
        }
    }

    public String storeSpans() {
        try {
            DbLayer.storeSpans(spans);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in storeSpans " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    

    @Getter @Setter
    private Map<String, String> deviceUserMap;

    public String fetchDeviceUserMap() {
        try {
            deviceUserMap = DbLayer.fetchDeviceUserMap();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchDeviceUserMap " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    @Getter @Setter
    private Map<String, Map<String, Map<String, Object>>> deviceClaudeInfoMap;

    public String fetchDeviceClaudeInfoMap() {
        try {
            deviceClaudeInfoMap = DbLayer.fetchDeviceClaudeInfoMap();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchDeviceClaudeInfoMap " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // organizationUuid -> "<organizationName>__<organizationType>"
    @Getter @Setter
    private Map<String, String> endpointAgentOrganizationsMap;

    // Optional filter, eg "claude-cli". Left out, every agent's orgs are returned.
    @Getter @Setter
    private String agentType;

    public String fetchEndpointAgentOrganizations() {
        try {
            endpointAgentOrganizationsMap = DbLayer.fetchEndpointAgentOrganizations(agentType);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchEndpointAgentOrganizations " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    private TestingRunWebhook testingRunWebhook;

    public TestingRunWebhook getTestingRunWebhook() {
        return testingRunWebhook;
    }

    public void setTestingRunWebhook(TestingRunWebhook testingRunWebhook) {
        this.testingRunWebhook = testingRunWebhook;
    }

    public String storeTestingRunWebhook() {
        try {
            DbLayer.storeTestingRunWebhook(testingRunWebhook);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in storeTestingRunWebhook " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String updateServiceGraphEdges() {
        try {
            if (apiCollectionId == -1) {
                loggerMaker.errorAndAddToDb("Invalid API collection ID: " + apiCollectionId);
                return Action.ERROR.toUpperCase();
            }

            if (serviceGraphEdges == null) {
                loggerMaker.errorAndAddToDb("Service graph edges cannot be null");
                return Action.ERROR.toUpperCase();
            }

            org.bson.conversions.Bson filter = com.mongodb.client.model.Filters.eq(ApiCollection.ID, apiCollectionId);
            org.bson.conversions.Bson update = com.mongodb.client.model.Updates.set(ApiCollection.SERVICE_GRAPH_EDGES, serviceGraphEdges);
            com.mongodb.client.result.UpdateResult result = ApiCollectionsDao.instance.getMCollection().updateOne(filter, update);

            if (result.getMatchedCount() == 0) {
                loggerMaker.errorAndAddToDb("API Collection not found: " + apiCollectionId);
                return Action.ERROR.toUpperCase();
            }

            return Action.SUCCESS.toUpperCase();

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in updateServiceGraphEdges: " + e.toString());
            return Action.ERROR.toUpperCase();
        }
    }

    public String fetchAgentProxyGuardrailEndpoints() {
        try {
            // Validate updatedAfter (must be >= 0) - reusing existing MCP updatedAfter field
            if (updatedAfter != null && updatedAfter < 0) {
                loggerMaker.errorAndAddToDb("Invalid updatedAfter parameter: " + updatedAfter);
                return Action.ERROR.toUpperCase();
            }

            // Build query for ApiInfo where guardrails are enabled
            List<Bson> filters = new ArrayList<>();
            filters.add(Filters.eq(ApiInfo.AGENT_PROXY_GUARDRAIL_ENABLED, true));

            // Filter by updatedAt (lastSeen field in ApiInfo)
            // updatedAfter is in milliseconds from request, convert to seconds for ApiInfo.lastSeen
            if (updatedAfter != null && updatedAfter > 0) {
                // Convert milliseconds to seconds (ApiInfo.lastSeen is in seconds)
                int updatedAfterSeconds = (int) (updatedAfter / 1000);
                filters.add(Filters.gt(ApiInfo.LAST_SEEN, updatedAfterSeconds));
            }

            // Each agent proxy instance filters by its own host (appServerName), which uniquely identifies it

            Bson query = Filters.and(filters);

            // Fetch ApiInfo records
            List<ApiInfo> apiInfoList = ApiInfoDao.instance.findAll(query, 0, Integer.MAX_VALUE, Sorts.ascending(ApiInfo.LAST_SEEN));

            // Transform ApiInfo records to response format (return API info records directly)
            List<Map<String, Object>> results = new ArrayList<>();
            Set<Integer> collectionIds = new HashSet<>();
            
            // Collect unique collection IDs for batch lookup
            for (ApiInfo apiInfo : apiInfoList) {
                if (apiInfo.getId() != null && apiInfo.getId().getApiCollectionId() != 0) {
                    collectionIds.add(apiInfo.getId().getApiCollectionId());
                }
            }

            // Batch fetch ApiCollections for host names
            Map<Integer, String> collectionIdToHostName = new HashMap<>();
            if (!collectionIds.isEmpty()) {
                List<ApiCollection> apiCollections = ApiCollectionsDao.instance.findAll(
                    Filters.in("_id", new ArrayList<>(collectionIds)),
                    Projections.include(ApiCollection.ID, ApiCollection.HOST_NAME)
                );
                for (ApiCollection collection : apiCollections) {
                    collectionIdToHostName.put(collection.getId(), collection.getHostName());
                }
            }

            // Filter by appServerName if provided (after fetching host names)
            for (ApiInfo apiInfo : apiInfoList) {
                if (apiInfo.getId() == null) continue;

                String hostName = collectionIdToHostName.get(apiInfo.getId().getApiCollectionId());
                
                // Filter by appServerName if provided
                if (appServerName != null && !appServerName.isEmpty()) {
                    if (hostName == null || !hostName.equals(appServerName)) {
                        continue;
                    }
                }

                // Return API info record directly as map
                ApiInfo.ApiInfoKey apiInfoKey = apiInfo.getId();
                Map<String, Object> apiInfoMap = new HashMap<>();
                // Use ApiInfoKey string representation as ID
                String idString = apiInfoKey.getApiCollectionId() + " " + apiInfoKey.getUrl() + " " + apiInfoKey.getMethod().name();
                apiInfoMap.put("id", idString);
                apiInfoMap.put("_id", idString); // Same as id for compatibility
                apiInfoMap.put("method", apiInfoKey.getMethod().name());
                apiInfoMap.put("url", apiInfoKey.getUrl());
                apiInfoMap.put("host", hostName != null ? hostName : ""); // Ensure host is always present
                apiInfoMap.put("updatedAt", apiInfo.getLastSeen() * 1000L); // Convert seconds to milliseconds
                apiInfoMap.put("isDeleted", false); // ApiInfo doesn't have isDeleted field, default to false
                apiInfoMap.put("apiCollectionId", apiInfoKey.getApiCollectionId()); // Include collection ID
                apiInfoMap.put(ApiInfo.GUARDRAIL_SCHEMA, apiInfo.getGuardrailSchema());

                results.add(apiInfoMap);
            }

            agentProxyGuardrailEndpoints = results;
            loggerMaker.infoAndAddToDb("Fetched " + agentProxyGuardrailEndpoints.size() + " agent proxy guardrail endpoint selections from api_info");
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error fetching agent proxy guardrail endpoints: " + e.toString());
            return Action.ERROR.toUpperCase();
        }
    }

    private TestingRun triggerTestsAfterCrawling(CrawlerRun crawlerRun) {
        // Validate input
        if (crawlerRun == null || !crawlerRun.isRunTestAfterCrawling()) {
            return null;
        }

        try {
            // Validate collection ID
            Integer collectionId = crawlerRun.getCollectionId();
            if (collectionId == null || collectionId == 0) {
                loggerMaker.errorAndAddToDb("Cannot trigger tests: No collection ID found in crawler run");
                return null;
            }

            // Fetch authentication mechanism
            AuthMechanism authMechanism = TestRolesDao.instance.fetchAttackerToken(0);
            if (authMechanism == null) {
                loggerMaker.errorAndAddToDb("Cannot trigger tests: No authentication mechanism found");
                return null;
            }

            // Fetch only active test template IDs (efficient - no YAML parsing)
            Bson filter = Filters.or(
                Filters.exists(YamlTemplate.INACTIVE, false),
                Filters.eq(YamlTemplate.INACTIVE, false)
            );
            List<YamlTemplate> yamlTemplates = YamlTemplateDao.instance.findAll(
                filter,
                Projections.include("_id")
            );

            if (yamlTemplates == null || yamlTemplates.isEmpty()) {
                loggerMaker.errorAndAddToDb("Cannot trigger tests: No test templates found");
                return null;
            }

            // Extract test IDs
            List<String> selectedTests = new ArrayList<>();
            for (YamlTemplate template : yamlTemplates) {
                selectedTests.add(template.getId());
            }

            // Create TestingRunConfig with all available tests
            int testConfigId = UUID.randomUUID().hashCode() & 0xfffffff;
            TestingRunConfig testingRunConfig = new TestingRunConfig(
                testConfigId,                   // id
                null,                           // collectionWiseApiInfoKey (null for collection-wise)
                selectedTests,                  // testSubCategoryList (all active tests)
                authMechanism.getId(),          // authMechanismId
                null,                           // overriddenTestAppUrl
                "",                             // testRoleId
                false                           // cleanUp
            );
            testingRunConfig.setTestSuiteIds(new ArrayList<>());
            TestingRunConfigDao.instance.insertOne(testingRunConfig);

            // Create testing endpoints for the crawled collection
            CollectionWiseTestingEndpoints testingEndpoints = new CollectionWiseTestingEndpoints(collectionId);

            // Handle optional mini testing service
            String miniTestingServiceName = null;
            if (crawlerRun.getSelectedMiniTestingService() != null
                && !crawlerRun.getSelectedMiniTestingService().isEmpty()) {
                miniTestingServiceName = crawlerRun.getSelectedMiniTestingService();
            }

            // Create testing run
            String testName = "Auto-test after crawl: " + crawlerRun.getHostname();
            TestingRun testingRun = new TestingRun(
                Context.now(),                  // scheduleTimestamp
                crawlerRun.getStartedBy(),      // userEmail
                testingEndpoints,               // testingEndpoints
                testConfigId,                   // testIdConfig (links to TestingRunConfig)
                TestingRun.State.SCHEDULED,     // state
                0,                              // periodInSeconds (0 = one-time run)
                testName,                       // name
                -1,                             // testRunTime (-1 = use default)
                -1,                             // maxConcurrentRequests (-1 = use default)
                false,                          // sendSlackAlert
                miniTestingServiceName          // miniTestingServiceName (can be null)
            );

            testingRun.setTriggeredBy("DAST_CRAWLER_AUTO_TEST");
            TestingRunDao.instance.insertOne(testingRun);

            loggerMaker.infoAndAddToDb(
                "Successfully triggered tests after crawling. " +
                "CrawlId: " + crawlerRun.getCrawlId() +
                ", CollectionId: " + collectionId +
                ", TestingRunId: " + testingRun.getId().toHexString() +
                ", TestCount: " + selectedTests.size() +
                (miniTestingServiceName != null ? ", MiniTestingService: " + miniTestingServiceName : "")
            );

            return testingRun;

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error triggering tests after crawling for crawlId: " + crawlerRun.getCrawlId());
            return null;
        }
    }

    public String insertAwsAccountId() {
        try {
            int accountId = Context.accountId.get();

            // Find the org this account belongs to
            Organization org = OrganizationsDao.instance.findOneByAccountId(accountId);
            if (org == null) {
                addActionError("Organization not found for accountId: " + accountId);
                return Action.ERROR.toUpperCase();
            }

            // Admin account = smallest ID in org.accounts (oldest = admin)
            int adminAccountId = org.getAccounts().stream()
                    .mapToInt(Integer::intValue)
                    .min()
                    .orElse(accountId);

            long currentTime = Context.now();
            String accountTypeValue = AccountConfig.AccountType.AWS_ACCOUNTS.getValue();
            String docId = org.getId() + "_" + accountTypeValue;

            String accountKey = String.valueOf(accountId);
            String awsAccountIdsPath = AccountConfig.ACCOUNTS + "." + accountKey + "." + AccountConfig.AWS_ACCOUNT_IDS;
            String lastUpdatedPath = AccountConfig.ACCOUNTS + "." + accountKey + "." + AccountConfig.LAST_UPDATED_TIMESTAMP;
            String createdPath = AccountConfig.ACCOUNTS + "." + accountKey + "." + AccountConfig.CREATED_TIMESTAMP;
            String tokenPath = AccountConfig.ACCOUNTS + "." + accountKey + "." + AccountConfig.DATABASE_ABSTRACTOR_TOKEN;

            // Extract database abstractor token from Authorization header
            String databaseAbstractorToken = null;
            try {
                javax.servlet.http.HttpServletRequest request = ServletActionContext.getRequest();
                String authHeader = request.getHeader("Authorization");
                if (authHeader != null && !authHeader.isEmpty()) {
                    databaseAbstractorToken = authHeader;
                }
            } catch (Exception headerEx) {
                loggerMaker.errorAndAddToDb("Could not extract Authorization header: " + headerEx.getMessage());
            }

            // Use addToSet to append to array instead of overwriting
            // Prevents duplicates automatically
            // Note: updateOne() automatically upserts by default
            AccountConfigDao.instance.updateOne(
                Filters.eq(AccountConfig.ID, docId),
                Updates.combine(
                    Updates.setOnInsert(AccountConfig.ID, docId),
                    Updates.setOnInsert(AccountConfig.ORG_ID, org.getId()),
                    Updates.setOnInsert(AccountConfig.TYPE_FIELD, accountTypeValue),
                    Updates.setOnInsert(AccountConfig.ADMIN_EMAIL, org.getAdminEmail()),
                    Updates.setOnInsert(AccountConfig.ADMIN_ACCOUNT_ID, adminAccountId),
                    Updates.setOnInsert(createdPath, currentTime),
                    Updates.addToSet(awsAccountIdsPath, awsAccountId),  // Append to array, no duplicates
                    Updates.set(tokenPath, databaseAbstractorToken),    // Always update token
                    Updates.set(lastUpdatedPath, currentTime)
                )
            );

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in insertAwsAccountId: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String fetchAwsAccountIdMappings() {
        try {
            int accountId = Context.accountId.get();

            // Find the org this account belongs to
            Organization org = OrganizationsDao.instance.findOneByAccountId(accountId);
            if (org == null) {
                addActionError("Organization not found for accountId: " + accountId);
                return Action.ERROR.toUpperCase();
            }

            // Fetch the AWS account config for this org
            String accountTypeValue = AccountConfig.AccountType.AWS_ACCOUNTS.getValue();
            AccountConfig accountConfig = AccountConfigDao.instance.findByOrgIdAndType(org.getId(), accountTypeValue);
            if (accountConfig == null || accountConfig.getAccounts() == null) {
                accountMappings = new ArrayList<>();
                return Action.SUCCESS.toUpperCase();
            }

            // Build response list from accounts map
            accountMappings = new ArrayList<>();
            for (Map.Entry<String, Object> entry : accountConfig.getAccounts().entrySet()) {
                String aktoAccountIdStr = entry.getKey();
                Object accountConfigObj = entry.getValue();

                if (accountConfigObj instanceof Map) {
                    Map<String, Object> configMap = (Map<String, Object>) accountConfigObj;
                    int aktoId = Integer.parseInt(aktoAccountIdStr);

                    // Extract database abstractor token for this akto account
                    String token = null;
                    Object tokenObj = configMap.get(AccountConfig.DATABASE_ABSTRACTOR_TOKEN);
                    if (tokenObj instanceof String) {
                        token = (String) tokenObj;
                    }

                    // Read awsAccountIds array
                    Object awsAccountIdsObj = configMap.get(AccountConfig.AWS_ACCOUNT_IDS);
                    if (awsAccountIdsObj instanceof java.util.List) {
                        @SuppressWarnings("unchecked")
                        java.util.List<String> awsAccountIds = (java.util.List<String>) awsAccountIdsObj;
                        for (String awsId : awsAccountIds) {
                            if (awsId != null && !awsId.isEmpty()) {
                                Map<String, Object> mapping = new HashMap<>();
                                mapping.put("aktoAccountId", aktoId);
                                mapping.put("awsAccountId", awsId);
                                mapping.put("type", accountTypeValue);
                                if (token != null) {
                                    mapping.put("databaseAbstractorToken", token);
                                }
                                accountMappings.add(mapping);
                            }
                        }
                    }
                }
            }

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchAwsAccountIdMappings: " + e.getMessage());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public List<CustomDataTypeMapper> getCustomDataTypes() {
        return customDataTypes;
    }

    public void setCustomDataTypes(List<CustomDataTypeMapper> customDataTypes) {
        this.customDataTypes = customDataTypes;
    }

    public long getCount() {
        return count;
    }

    public void setCount(long count) {
        this.count = count;
    }

    public List<AktoDataType> getAktoDataTypes() {
        return aktoDataTypes;
    }

    public void setAktoDataTypes(List<AktoDataType> aktoDataTypes) {
        this.aktoDataTypes = aktoDataTypes;
    }

    public List<CustomAuthTypeMapper> getCustomAuthTypes() {
        return customAuthTypes;
    }

    public void setCustomAuthTypes(List<CustomAuthTypeMapper> customAuthTypes) {
        this.customAuthTypes = customAuthTypes;
    }

    public AccountSettings getAccountSettings() {
        return accountSettings;
    }

    public void setAccountSettings(AccountSettings accountSettings) {
        this.accountSettings = accountSettings;
    }

    public Config.DatadogForwarderConfig getDatadogForwarderConfig() {
        return datadogForwarderConfig;
    }

    public void setDatadogForwarderConfig(Config.DatadogForwarderConfig datadogForwarderConfig) {
        this.datadogForwarderConfig = datadogForwarderConfig;
    }

    public Config.AutomatedAiTestingKeyConfig getModelApiKeyConfig() {
        return modelApiKeyConfig;
    }

    public void setModelApiKeyConfig(Config.AutomatedAiTestingKeyConfig modelApiKeyConfig) {
        this.modelApiKeyConfig = modelApiKeyConfig;
    }

    public List<ApiInfo> getApiInfos() {
        return apiInfos;
    }

    public void setApiInfos(List<ApiInfo> apiInfos) {
        this.apiInfos = apiInfos;
    }

    public APIConfig getApiConfig() {
        return apiConfig;
    }

    public void setApiConfig(APIConfig apiConfig) {
        this.apiConfig = apiConfig;
    }

    public List<SingleTypeInfo> getStis() {
        return stis;
    }

    public void setStis(List<SingleTypeInfo> stis) {
        this.stis = stis;
    }

    public List<Integer> getApiCollectionIds() {
        return apiCollectionIds;
    }

    public void setApiCollectionIds(List<Integer> apiCollectionIds) {
        this.apiCollectionIds = apiCollectionIds;
    }

    public List<Map<String, Object>> getCollections() {
        return collections;
    }

    public void setCollections(List<Map<String, Object>> collections) {
        this.collections = collections;
    }

    public List<RuntimeFilter> getRuntimeFilters() {
        return runtimeFilters;
    }

    public void setRuntimeFilters(List<RuntimeFilter> runtimeFilters) {
        this.runtimeFilters = runtimeFilters;
    }

    public List<SensitiveParamInfo> getSensitiveParamInfos() {
        return sensitiveParamInfos;
    }

    public void setSensitiveParamInfos(List<SensitiveParamInfo> sensitiveParamInfos) {
        this.sensitiveParamInfos = sensitiveParamInfos;
    }

    public Account getAccount() {
        return account;
    }

    public void setAccount(Account account) {
        this.account = account;
    }

    public int getVxlanId() {
        return vxlanId;
    }

    public void setVxlanId(int vxlanId) {
        this.vxlanId = vxlanId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<String> getCidrList() {
        return cidrList;
    }

    public void setCidrList(List<String> cidrList) {
        this.cidrList = cidrList;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public String getDomainKey() {
        return domainKey;
    }

    public void setDomainKey(String domainKey) {
        this.domainKey = domainKey;
    }

    public List<String> getDomainsToAdd() {
        return domainsToAdd;
    }

    public void setDomainsToAdd(List<String> domainsToAdd) {
        this.domainsToAdd = domainsToAdd;
    }

    public List<String> getDomainsToRemove() {
        return domainsToRemove;
    }

    public void setDomainsToRemove(List<String> domainsToRemove) {
        this.domainsToRemove = domainsToRemove;
    }

    public DeviceDomainConfig getDeviceDomainConfig() {
        return deviceDomainConfig;
    }

    public void setDeviceDomainConfig(DeviceDomainConfig deviceDomainConfig) {
        this.deviceDomainConfig = deviceDomainConfig;
    }

    public List<BasicDBObject> getApiInfoList() {
        return apiInfoList;
    }

    public void setApiInfoList(List<BasicDBObject> apiInfoList) {
        this.apiInfoList = apiInfoList;
    }

    public String getConfigName() {
        return configName;
    }

    public void setConfigName(String configName) {
        this.configName = configName;
    }

    public List<BulkUpdates> getWritesForSti() {
        return writesForSti;
    }

    public void setWritesForSti(List<BulkUpdates> writesForSti) {
        this.writesForSti = writesForSti;
    }

    public List<BulkUpdates> getWritesForSampleData() {
        return writesForSampleData;
        
    }

    public void setWritesForSampleData(List<BulkUpdates> writesForSampleData) {
        this.writesForSampleData = writesForSampleData;
    }

    public List<BulkUpdates> getWritesForSensitiveSampleData() {
        return writesForSensitiveSampleData;
    }

    public void setWritesForSensitiveSampleData(List<BulkUpdates> writesForSensitiveSampleData) {
        this.writesForSensitiveSampleData = writesForSensitiveSampleData;
    }

    public List<BulkUpdates> getWritesForSensitiveParamInfo() {
        return writesForSensitiveParamInfo;
    }

    public void setWritesForSensitiveParamInfo(List<BulkUpdates> writesForSensitiveParamInfo) {
        this.writesForSensitiveParamInfo = writesForSensitiveParamInfo;
    }

    public List<BulkUpdates> getWritesForTrafficInfo() {
        return writesForTrafficInfo;
    }

    public void setWritesForTrafficInfo(List<BulkUpdates> writesForTrafficInfo) {
        this.writesForTrafficInfo = writesForTrafficInfo;
    }

    public List<BulkUpdates> getWritesForTrafficMetrics() {
        return writesForTrafficMetrics;
    }

    public void setWritesForTrafficMetrics(List<BulkUpdates> writesForTrafficMetrics) {
        this.writesForTrafficMetrics = writesForTrafficMetrics;
    }

    public int getLastFetchTimestamp() {
        return lastFetchTimestamp;
    }

    public void setLastFetchTimestamp(int lastFetchTimestamp) {
        this.lastFetchTimestamp = lastFetchTimestamp;
    }

    public String getLastSeenObjectId() {
        return lastSeenObjectId;
    }

    public void setLastSeenObjectId(String lastSeenObjectId) {
        this.lastSeenObjectId = lastSeenObjectId;
    }

    public boolean getResolveLoop() {
        return resolveLoop;
    }

    public void setResolveLoop(boolean resolveLoop) {
        this.resolveLoop = resolveLoop;
    }

    public String getFieldName() {
        return fieldName;
    }

    public void setFieldName(String fieldName) {
        this.fieldName = fieldName;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public List<BulkUpdates> getWritesForFilterSampleData() {
        return writesForFilterSampleData;
    }

    public void setWritesForFilterSampleData(List<BulkUpdates> writesForFilterSampleData) {
        this.writesForFilterSampleData = writesForFilterSampleData;
    }

    public String getCurrentInstanceIp() {
        return currentInstanceIp;
    }

    public void setCurrentInstanceIp(String currentInstanceIp) {
        this.currentInstanceIp = currentInstanceIp;
    }

    public List<ApiInfo.ApiInfoKey> getEndpoints() {
        return endpoints;
    }

    public void setEndpoints(List<ApiInfo.ApiInfoKey> endpoints) {
        this.endpoints = endpoints;
    }

    public List<ApiCollection> getApiCollections() {
        return apiCollections;
    }

    public void setApiCollections(List<ApiCollection> apiCollections) {
        this.apiCollections = apiCollections;
    }

    boolean includeTagsList = true;

    public boolean getIncludeTagsList() {
        return includeTagsList;
    }

    public void setIncludeTagsList(boolean includeTagsList) {
        this.includeTagsList = includeTagsList;
    }


    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getColId() {
        return colId;
    }

    public void setColId(int colId) {
        this.colId = colId;
    }

    public String getServiceTagValue() {
        return serviceTagValue;
    }

    public void setServiceTagValue(String serviceTagValue) {
        this.serviceTagValue = serviceTagValue;
    }

    public List<String> getHostNames() {
        return hostNames;
    }

    public void setHostNames(List<String> hostNames) {
        this.hostNames = hostNames;
    }

    public String getHostName() {
        return hostName;
    }

    public void setHostName(String hostName) {
        this.hostName = hostName;
    }

    public int getAccountId() {
        return accountId;
    }

    public void setAccountId(int accountId) {
        this.accountId = accountId;
    }

    public BasicDBObject getLog() {
        return log;
    }

    public void setLog(BasicDBObject log) {
        this.log = log;
    }

    public void setSmartTestingRun(BasicDBObject smartTestingRun) {
        this.smartTestingRun = smartTestingRun;
    }

    public void setRunKey(String runKey) {
        this.runKey = runKey;
    }

    public void setSmartTestingEvents(List<BasicDBObject> smartTestingEvents) {
        this.smartTestingEvents = smartTestingEvents;
    }

    public void setSmartTestingRunStatus(String smartTestingRunStatus) {
        this.smartTestingRunStatus = smartTestingRunStatus;
    }

    public void setSmartTestingRunStatusReason(String smartTestingRunStatusReason) {
        this.smartTestingRunStatusReason = smartTestingRunStatusReason;
    }

    public void setSmartTestingSummaryId(String smartTestingSummaryId) {
        this.smartTestingSummaryId = smartTestingSummaryId;
    }

    public void setMessagesAfter(int messagesAfter) {
        this.messagesAfter = messagesAfter;
    }

    public List<BasicDBObject> getSmartTestingMessages() {
        return smartTestingMessages;
    }

    public List<BasicDBObject> getLogs() {
        return logs;
    }

    public void setLogs(List<BasicDBObject> logs) {
        this.logs = logs;
    }

    public boolean getIsHybridSaas() {
        return isHybridSaas;
    }

    public void setIsHybridSaas(boolean isHybridSaas) {
        this.isHybridSaas = isHybridSaas;
    }

    public Setup getSetup() {
        return setup;
    }

    public void setSetup(Setup setup) {
        this.setup = setup;
    }

    public Organization getOrganization() {
        return organization;
    }

    public void setOrganization(Organization organization) {
        this.organization = organization;
    }

    public String getTestingRunHexId() {
        return testingRunHexId;
    }

    public void setTestingRunHexId(String testingRunHexId) {
        this.testingRunHexId = testingRunHexId;
    }

    public int getStart() {
        return start;
    }

    public void setStart(int start) {
        this.start = start;
    }

    public int getDelta() {
        return delta;
    }

    public void setDelta(int delta) {
        this.delta = delta;
    }

    public int getNow() {
        return now;
    }

    public void setNow(int now) {
        this.now = now;
    }

    public int getTestIdConfig() {
        return testIdConfig;
    }

    public void setTestIdConfig(int testIdConfig) {
        this.testIdConfig = testIdConfig;
    }

    public String getTestingRunId() {
        return testingRunId;
    }

    public void setTestingRunId(String testingRunId) {
        this.testingRunId = testingRunId;
    }

    public List<String> getUrls() {
        return urls;
    }

    public void setUrls(List<String> urls) {
        this.urls = urls;
    }

    public ApiInfo.ApiInfoKey getApiInfoKey() {
        return apiInfoKey;
    }

    public void setApiInfoKey(ApiInfo.ApiInfoKey apiInfoKey) {
        this.apiInfoKey = apiInfoKey;
    }

    public int getApiCollectionId() {
        return apiCollectionId;
    }

    public void setApiCollectionId(int apiCollectionId) {
        this.apiCollectionId = apiCollectionId;
    }

    public String getLogicalGroupName() {
        return logicalGroupName;
    }

    public void setLogicalGroupName(String logicalGroupName) {
        this.logicalGroupName = logicalGroupName;
    }


    public String getTestingRunResultSummaryId() {
        return testingRunResultSummaryId;
    }

    public void setTestingRunResultSummaryId(String testingRunResultSummaryId) {
        this.testingRunResultSummaryId = testingRunResultSummaryId;
    }

    public String getSummaryId() {
        return summaryId;
    }

    public void setSummaryId(String summaryId) {
        this.summaryId = summaryId;
    }

    public int getLimit() {
        return limit;
    }

    public void setLimit(int limit) {
        this.limit = limit;
    }

    public int getSkip() {
        return skip;
    }

    public void setSkip(int skip) {
        this.skip = skip;
    }

    public String getParam() {
        return param;
    }

    public void setParam(String param) {
        this.param = param;
    }

    public int getTs() {
        return ts;
    }

    public void setTs(int ts) {
        this.ts = ts;
    }

    public Set<Integer> getApiCollectionIdsSet() {
        return apiCollectionIdsSet;
    }

    public void setApiCollectionIdsSet(Set<Integer> apiCollectionIdsSet) {
        this.apiCollectionIdsSet = apiCollectionIdsSet;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public URLMethods.Method getMethod() {
        return method;
    }

    public void setMethod(URLMethods.Method method) {
        this.method = method;
    }

    public String getMethodVal() {
        return methodVal;
    }

    public void setMethodVal(String methodVal) {
        this.methodVal = methodVal;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getRoleFromTask() {
        return roleFromTask;
    }

    public void setRoleFromTask(String roleFromTask) {
        this.roleFromTask = roleFromTask;
    }

    public String getRoleId() {
        return roleId;
    }

    public void setRoleId(String roleId) {
        this.roleId = roleId;
    }

    public String getNewRefreshToken() {
        return newRefreshToken;
    }

    public void setNewRefreshToken(String newRefreshToken) {
        this.newRefreshToken = newRefreshToken;
    }

    public Bson getFilterForRunResult() {
        return filterForRunResult;
    }

    public void setFilterForRunResult(Bson filterForRunResult) {
        this.filterForRunResult = filterForRunResult;
    }

    public String getOrganizationId() {
        return organizationId;
    }

    public void setOrganizationId(String organizationId) {
        this.organizationId = organizationId;
    }

    public int getWorkFlowTestId() {
        return workFlowTestId;
    }

    public void setWorkFlowTestId(int workFlowTestId) {
        this.workFlowTestId = workFlowTestId;
    }

    public boolean isFetchOnlyActive() {
        return fetchOnlyActive;
    }

    public void setFetchOnlyActive(boolean fetchOnlyActive) {
        this.fetchOnlyActive = fetchOnlyActive;
    }

    public String getApiCollectionName() {
        return apiCollectionName;
    }

    public void setApiCollectionName(String apiCollectionName) {
        this.apiCollectionName = apiCollectionName;
    }

    public List<String> getApiCollectionNames() {
        return apiCollectionNames;
    }

    public void setApiCollectionNames(List<String> apiCollectionNames) {
        this.apiCollectionNames = apiCollectionNames;
    }

    public int getResponseCode() {
        return responseCode;
    }

    public void setResponseCode(int responseCode) {
        this.responseCode = responseCode;
    }

    public boolean isHeader() {
        return isHeader;
    }

    public void setHeader(boolean isHeader) {
        this.isHeader = isHeader;
    }

    public boolean isUrlParam() {
        return isUrlParam;
    }

    public void setUrlParam(boolean isUrlParam) {
        this.isUrlParam = isUrlParam;
    }

    public TestingRunResultSummary getTrrs() {
        return trrs;
    }

    public void setTrrs(TestingRunResultSummary trrs) {
        this.trrs = trrs;
    }

    public List<TestingRunResult> getTestingRunResults() {
        return testingRunResults;
    }

    public void setTestingRunResults(List<TestingRunResult> testingRunResults) {
        this.testingRunResults = testingRunResults;
    }

    public WorkflowTestResult getWorkflowTestResult() {
        return workflowTestResult;
    }

    public void setWorkflowTestResult(WorkflowTestResult workflowTestResult) {
        this.workflowTestResult = workflowTestResult;
    }

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

    public int getFrequencyInSeconds() {
        return frequencyInSeconds;
    }

    public void setFrequencyInSeconds(int frequencyInSeconds) {
        this.frequencyInSeconds = frequencyInSeconds;
    }

    public List<String> getRet() {
        return ret;
    }

    public void setRet(List<String> ret) {
        this.ret = ret;
    }

    public Map<String, Integer> getTotalCountIssues() {
        return totalCountIssues;
    }

    public void setTotalCountIssues(Map<String, Integer> totalCountIssues) {
        this.totalCountIssues = totalCountIssues;
    }

    public int getTestInitiatedCount() {
        return testInitiatedCount;
    }

    public void setTestInitiatedCount(int testInitiatedCount) {
        this.testInitiatedCount = testInitiatedCount;
    }

    public int getTestResultsCount() {
        return testResultsCount;
    }

    public void setTestResultsCount(int testResultsCount) {
        this.testResultsCount = testResultsCount;
    }

    public String getLeaseToken() {
        return leaseToken;
    }

    public void setLeaseToken(String leaseToken) {
        this.leaseToken = leaseToken;
    }

    public int getLeaseSeconds() {
        return leaseSeconds;
    }

    public void setLeaseSeconds(int leaseSeconds) {
        this.leaseSeconds = leaseSeconds;
    }

    public int getReclaimAfterSeconds() {
        return reclaimAfterSeconds;
    }

    public void setReclaimAfterSeconds(int reclaimAfterSeconds) {
        this.reclaimAfterSeconds = reclaimAfterSeconds;
    }

    public String getLeaseStatus() {
        return leaseStatus;
    }

    public Bson getCompletedUpdate() {
        return completedUpdate;
    }

    public void setCompletedUpdate(Bson completedUpdate) {
        this.completedUpdate = completedUpdate;
    }

    public int getTotalApiCount() {
        return totalApiCount;
    }

    public void setTotalApiCount(int totalApiCount) {
        this.totalApiCount = totalApiCount;
    }

    public boolean getHybridTestingEnabled() {
        return hybridTestingEnabled;
    }

    public void setHybridTestingEnabled(boolean hybridTestingEnabled) {
        this.hybridTestingEnabled = hybridTestingEnabled;
    }

    public TestingRun getTestingRun() {
        return testingRun;
    }

    public void setTestingRun(TestingRun testingRun) {
        this.testingRun = testingRun;
    }

    public TestingRunConfig getTestingRunConfig() {
        return testingRunConfig;
    }

    public void setTestingRunConfig(TestingRunConfig testingRunConfig) {
        this.testingRunConfig = testingRunConfig;
    }

    public Boolean getExists() {
        return exists;
    }

    public void setExists(Boolean exists) {
        this.exists = exists;
    }

    public AccessMatrixUrlToRole getAccessMatrixUrlToRole() {
        return accessMatrixUrlToRole;
    }

    public void setAccessMatrixUrlToRole(AccessMatrixUrlToRole accessMatrixUrlToRole) {
        this.accessMatrixUrlToRole = accessMatrixUrlToRole;
    }

    public ApiCollection getApiCollection() {
        return apiCollection;
    }

    public void setApiCollection(ApiCollection apiCollection) {
        this.apiCollection = apiCollection;
    }

    public ApiInfo getApiInfo() {
        return apiInfo;
    }

    public void setApiInfo(ApiInfo apiInfo) {
        this.apiInfo = apiInfo;
    }

    public EndpointLogicalGroup getEndpointLogicalGroup() {
        return endpointLogicalGroup;
    }

    public void setEndpointLogicalGroup(EndpointLogicalGroup endpointLogicalGroup) {
        this.endpointLogicalGroup = endpointLogicalGroup;
    }

    public List<TestingRunIssues> getTestingRunIssues() {
        return testingRunIssues;
    }

    public void setTestingRunIssues(List<TestingRunIssues> testingRunIssues) {
        this.testingRunIssues = testingRunIssues;
    }

    public List<AccessMatrixTaskInfo> getAccessMatrixTaskInfos() {
        return accessMatrixTaskInfos;
    }

    public void setAccessMatrixTaskInfos(List<AccessMatrixTaskInfo> accessMatrixTaskInfos) {
        this.accessMatrixTaskInfos = accessMatrixTaskInfos;
    }

    public List<SampleData> getSampleDatas() {
        return sampleDatas;
    }

    public void setSampleDatas(List<SampleData> sampleDatas) {
        this.sampleDatas = sampleDatas;
    }

    public SampleData getSampleData() {
        return sampleData;
    }

    public void setSampleData(SampleData sampleData) {
        this.sampleData = sampleData;
    }

    public TestRoles getTestRole() {
        return testRole;
    }

    public void setTestRole(TestRoles testRole) {
        this.testRole = testRole;
    }

    public List<TestRoles> getTestRoles() {
        return testRoles;
    }

    public void setTestRoles(List<TestRoles> testRoles) {
        this.testRoles = testRoles;
    }

    public Map<ObjectId, TestingRunResultSummary> getTestingRunResultSummaryMap() {
        return testingRunResultSummaryMap;
    }

    public void setTestingRunResultSummaryMap(Map<ObjectId, TestingRunResultSummary> testingRunResultSummaryMap) {
        this.testingRunResultSummaryMap = testingRunResultSummaryMap;
    }

    public BasicDBObject getTestingRunResult() {
        return testingRunResult;
    }

    public void setTestingRunResult(BasicDBObject testingRunResult) {
        this.testingRunResult = testingRunResult;
    }

    public Tokens getToken() {
        return token;
    }

    public void setToken(Tokens token) {
        this.token = token;
    }

    public WorkflowTest getWorkflowTest() {
        return workflowTest;
    }

    public void setWorkflowTest(WorkflowTest workflowTest) {
        this.workflowTest = workflowTest;
    }

    public List<YamlTemplate> getYamlTemplates() {
        return yamlTemplates;
    }

    public void setYamlTemplates(List<YamlTemplate> yamlTemplates) {
        this.yamlTemplates = yamlTemplates;
    }

    public SingleTypeInfo getSti() {
        return sti;
    }

    public void setSti(SingleTypeInfo sti) {
        this.sti = sti;
    }

    public int getScheduleTs() {
        return scheduleTs;
    }

    public void setScheduleTs(int scheduleTs) {
        this.scheduleTs = scheduleTs;
    }

    public String getEndpointLogicalGroupId() {
        return endpointLogicalGroupId;
    }

    public void setEndpointLogicalGroupId(String endpointLogicalGroupId) {
        this.endpointLogicalGroupId = endpointLogicalGroupId;
    }

    public void setDataControlSettings(DataControlSettings dataControlSettings) {
        this.dataControlSettings = dataControlSettings;
    }

    public DataControlSettings getDataControlSettings() {
        return this.dataControlSettings;
    }

    public void setLastStiId(String lastStiId) {
        this.lastStiId = lastStiId;
    }

    public void setLastSeenGte(int lastSeenGte) {
        this.lastSeenGte = lastSeenGte;
    }

    public List<DependencyNode> getDependencyNodeList() {
        return dependencyNodeList;
    }

    public void setDependencyNodeList(List<DependencyNode> dependencyNodeList) {
        this.dependencyNodeList = dependencyNodeList;
    }

    public List<SensitiveDataCount> getSensitiveDataCounts() {
        return sensitiveDataCounts;
    }

    public void setSensitiveDataCounts(List<SensitiveDataCount> sensitiveDataCounts) {
        this.sensitiveDataCounts = sensitiveDataCounts;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public int getStartTimestamp() {
        return startTimestamp;
    }

    public void setStartTimestamp(int startTimestamp) {
        this.startTimestamp = startTimestamp;
    }

    public int getEndTimestamp() {
        return endTimestamp;
    }

    public void setEndTimestamp(int endTimestamp) {
        this.endTimestamp = endTimestamp;
    }

    public List<ApiInfo.ApiInfoKey> getNewEps() {
        return newEps;
    }

    public void setNewEps(List<ApiInfo.ApiInfoKey> newEps) {
        this.newEps = newEps;
    }

    public BasicDBList getMetricsData() {
        return metricsData;
    }

    public void setMetricsData(BasicDBList metricsData) {
        this.metricsData = metricsData;
    }

    public void setTrafficCollectorMetrics(TrafficCollectorMetrics trafficCollectorMetrics) {
        this.trafficCollectorMetrics = trafficCollectorMetrics;
    }

    public List<BulkUpdates> getWritesForSuspectSampleData() {
        return writesForSuspectSampleData;
    }

    public void setWritesForSuspectSampleData(List<BulkUpdates> writesForSuspectSampleData) {
        this.writesForSuspectSampleData = writesForSuspectSampleData;
    }

    public List<YamlTemplate> getActiveAdvancedFilters() {
        return activeAdvancedFilters;
    }

    public void setActiveAdvancedFilters(List<YamlTemplate> activeAdvancedFilters) {
        this.activeAdvancedFilters = activeAdvancedFilters;
    }

    public Set<MergedUrls> getMergedUrls() {
        return mergedUrls;
    }

    public void setMergedUrls(Set<MergedUrls> mergedUrls) {
        this.mergedUrls = mergedUrls;
    }

    public List<TestingRunResultSummary> getCurrentlyRunningTests() {
        return currentlyRunningTests;
    }

    public void setCurrentlyRunningTests(List<TestingRunResultSummary> currentlyRunningTests) {
        this.currentlyRunningTests = currentlyRunningTests;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public Map<String, String> getMetadata() {
        return metadata;
    }

    public void setMetadata(Map<String, String> metadata) {
        this.metadata = metadata;
    }

    public String getVpcId() {
        return vpcId;
    }

    public void setVpcId(String vpcId) {
        this.vpcId = vpcId;
    }


    public int getDeltaPeriodValue() {
        return deltaPeriodValue;
    }

    public void setDeltaPeriodValue(int deltaPeriodValue) {
        this.deltaPeriodValue = deltaPeriodValue;
    }

    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        this.uuid = uuid;
    }

    public int getCurrTime() {
        return currTime;
    }

    public void setCurrTime(int currTime) {
        this.currTime = currTime;
    }

    public OtpTestData getOtpTestData() {
        return otpTestData;
    }

    public void setOtpTestData(OtpTestData otpTestData) {
        this.otpTestData = otpTestData;
    }

    public RecordedLoginFlowInput getRecordedLoginFlowInput() {
        return recordedLoginFlowInput;
    }

    public void setRecordedLoginFlowInput(RecordedLoginFlowInput recordedLoginFlowInput) {
        this.recordedLoginFlowInput = recordedLoginFlowInput;
    }

    public LoginFlowStepsData getLoginFlowStepsData() {
        return loginFlowStepsData;
    }

    public void setLoginFlowStepsData(LoginFlowStepsData loginFlowStepsData) {
        this.loginFlowStepsData = loginFlowStepsData;
    }

    public int getUserId() {
        return userId;
    }

    public void setUserId(int userId) {
        this.userId = userId;
    }

    public Map<String, Object> getValuesMap() {
        return valuesMap;
    }

    public void setValuesMap(Map<String, Object> valuesMap) {
        this.valuesMap = valuesMap;
    }

    public String getRecordedLoginScreenshotRoleName() {
        return recordedLoginScreenshotRoleName;
    }

    public void setRecordedLoginScreenshotRoleName(String recordedLoginScreenshotRoleName) {
        this.recordedLoginScreenshotRoleName = recordedLoginScreenshotRoleName;
    }

    public List<String> getRecordedLoginFlowScreenshotsBase64() {
        return recordedLoginFlowScreenshotsBase64;
    }

    public void setRecordedLoginFlowScreenshotsBase64(List<String> recordedLoginFlowScreenshotsBase64) {
        this.recordedLoginFlowScreenshotsBase64 = recordedLoginFlowScreenshotsBase64;
    }

    public Node getNode() {
        return node;
    }

    public void setNode(Node node) {
        this.node = node;
    }

    public List<Node> getNodes() {
        return nodes;
    }

    public void setNodes(List<Node> nodes) {
        this.nodes = nodes;
    }

    public boolean getRemoveZeroLevel() {
        return removeZeroLevel;
    }

    public void setRemoveZeroLevel(boolean removeZeroLevel) {
        this.removeZeroLevel = removeZeroLevel;
    }

    public int getSinceTimestamp() {
        return sinceTimestamp;
    }

    public void setSinceTimestamp(int sinceTimestamp) {
        this.sinceTimestamp = sinceTimestamp;
    }

    public TestScript getTestScript() {
        return testScript;
    }

    public String getOperator() {
        return operator;
    }

    public void setOperator(String operator) {
        this.operator = operator;
    }

    public void setTestSuiteId(List<String> testSuiteId) {
        this.testSuiteId = testSuiteId;
    }

    public List<String> getTestSuiteTestSubCategories() {
        return testSuiteTestSubCategories;
    }

    public TestingRunPlayground getTestingRunPlayground() {
        return testingRunPlayground;
    }

    public void setTestingRunPlayground(TestingRunPlayground testingRunPlayground) {
        this.testingRunPlayground = testingRunPlayground;
    }

    public List<SvcToSvcGraphEdge> getSvcToSvcGraphEdges() {
        return svcToSvcGraphEdges;
    }
    public void setSvcToSvcGraphEdges(List<SvcToSvcGraphEdge> svcToSvcGraphEdges) {
        this.svcToSvcGraphEdges = svcToSvcGraphEdges;
    }
    public List<SvcToSvcGraphNode> getSvcToSvcGraphNodes() {
        return svcToSvcGraphNodes;
    }
    public void setSvcToSvcGraphNodes(List<SvcToSvcGraphNode> svcToSvcGraphNodes) {
        this.svcToSvcGraphNodes = svcToSvcGraphNodes;
    }

    public String getTestingRunPlaygroundId() {
        return testingRunPlaygroundId;
    }

    public void setTestingRunPlaygroundId(String testingRunPlaygroundId) {
        this.testingRunPlaygroundId = testingRunPlaygroundId;
    }

    public List<BasicDBObject> getApiHitCountInfoList() {
        return apiHitCountInfoList;
    }

    public void setApiHitCountInfoList(List<BasicDBObject> apiHitCountInfoList) {
        this.apiHitCountInfoList = apiHitCountInfoList;
    }

    public List<String> getIds() {
        return ids;
    }

    public void setIds(List<String> ids) {
        this.ids = ids;
    }

    public String getOpenApiSchema() {
        return openApiSchema;
    }

    public void setOpenApiSchema(String openApiSchema) {
        this.openApiSchema = openApiSchema;
    }

    private String extractHostFromServers(OpenAPI openAPI) {
        if (openAPI.getServers() != null && !openAPI.getServers().isEmpty()) {
            String serverUrl = openAPI.getServers().get(0).getUrl();
            try {
                java.net.URL url = new java.net.URL(serverUrl);
                return url.getHost();
            } catch (Exception e) {
                return serverUrl;
            }
        }
        return null;
    }

    private int createCollectionForOpenApi(String hostName) throws Exception {
        int id = hostName.hashCode();

        FindOneAndUpdateOptions updateOptions = new FindOneAndUpdateOptions();
        updateOptions.upsert(true);

        for (int i = 0; i < 100; i++) {
            int candidateId = id + i;
            try {
                Bson updates = Updates.combine(
                    Updates.setOnInsert("_id", candidateId),
                    Updates.set(ApiCollection.HOST_NAME, hostName),
                    Updates.set(ApiCollection.NAME, hostName),
                    Updates.setOnInsert(ApiCollection.START_TS, Context.now()),
                    Updates.setOnInsert(ApiCollection.URLS_STRING, new HashSet<>())
                );
                ApiCollectionsDao.instance.getMCollection().findOneAndUpdate(
                    Filters.eq(ApiCollection.HOST_NAME, hostName), updates, updateOptions);
                loggerMaker.infoAndAddToDb("Using collectionId=" + candidateId + " for " + hostName);
                return candidateId;
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("Collision creating collection for host " + hostName + ", trying " + (i + 1));
            }
        }
        throw new Exception("Unable to create collection for host: " + hostName);
    }

    private static final long OPENAPI_IMPORT_TIMEOUT_MINUTES = 5;

    public String importOpenApiSpec() {
        int accountId = Context.accountId.get();

        if (openApiSchema == null || openApiSchema.isEmpty()) {
            loggerMaker.errorAndAddToDb("openApiSchema is null or empty in importOpenApiSpec");
            return Action.ERROR.toUpperCase();
        }

        loggerMaker.infoAndAddToDb("Starting import of OpenAPI spec for accountId=" + accountId);
        loggerMaker.infoAndAddToDb("OpenAPI spec: " + openApiSchema, LogDb.CYBORG);

        // Submit task to a separate executor with timeout
        new Thread(new Runnable() {
            public void run() {
                ExecutorService openApiExecutor = Executors.newSingleThreadExecutor();
                try {
                    // Submit the actual work
                    openApiExecutor.submit(new Runnable() {
                        public void run() {
                            Context.accountId.set(accountId);
                            try {
                                loggerMaker.infoAndAddToDb("importOpenApiSpec started accountId=" + accountId);
                                loggerMaker.sendCyborgSlackAsync("importOpenApiSpec started accountId=" + accountId);

                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " step=before_OpenAPI_parse");
                                ParseOptions options = new ParseOptions();
                                options.setResolve(true);
                                options.setResolveFully(true);
                                SwaggerParseResult result = new OpenAPIParser().readContents(openApiSchema, null, options);
                                OpenAPI openAPI = result.getOpenAPI();
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " step=after_OpenAPI_parse");
                                if (openAPI == null) {
                                    loggerMaker.errorAndAddToDb("Failed to parse OpenAPI spec in importOpenApiSpec");
                                    return;
                                }

                                // Extract title
                                String title = "OpenAPI ";
                                if (openAPI.getInfo() != null && openAPI.getInfo().getTitle() != null) {
                                    title += openAPI.getInfo().getTitle();
                                } else {
                                    title += Context.now();
                                }

                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " step=before_convertOpenApiToAkto");
                                ParserResult parsedResult = Parser.convertOpenApiToAkto(openAPI, null, true, new ArrayList<>());
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " step=after_convertOpenApiToAkto");
                                List<SwaggerUploadLog> uploadLogs = parsedResult.getUploadLogs();

                                // Filter based on importType
                                if ("ONLY_SUCCESSFUL_APIS".equals(importType)) {
                                    uploadLogs = uploadLogs.stream()
                                        .filter(log -> log.getErrors() == null || log.getErrors().isEmpty())
                                        .collect(Collectors.toList());
                                }

                                // Collect aktoFormat messages
                                List<String> msgs = uploadLogs.stream()
                                    .filter(log -> log.getAktoFormat() != null)
                                    .map(SwaggerUploadLog::getAktoFormat)
                                    .collect(Collectors.toList());

                                if (msgs.isEmpty()) {
                                    loggerMaker.infoAndAddToDb("No valid APIs found in OpenAPI spec");
                                    return;
                                }

                                // Extract hostName from OpenAPI servers section
                                String extractedHost = extractHostFromServers(openAPI);
                                if (extractedHost == null || extractedHost.isEmpty()) {
                                    extractedHost = title;
                                }

                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " step=before_createCollectionForOpenApi host=" + extractedHost);
                                int colId = createCollectionForOpenApi(extractedHost);
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " step=after_createCollectionForOpenApi colId=" + colId);

                                // Process through HttpCallParser (same as dashboard's skipKafka=true path)
                                List<HttpResponseParams> responses = new ArrayList<>();
                                for (String message : msgs) {
                                    HttpResponseParams responseParams = HttpCallParser.parseKafkaMessage(message);
                                    if (Method.OPTIONS.name().equalsIgnoreCase(responseParams.getRequestParams().getMethod())) {
                                        continue; // ignore OPTIONS APIs when uploading OpenAPI spec
                                    }
                                    responseParams.getRequestParams().setApiCollectionId(colId);
                                    responses.add(responseParams);
                                }

                                SingleTypeInfo.fetchCustomDataTypes(accountId);
                                HttpCallParser callParser = new HttpCallParser("userIdentifier", 1, 1, 1, false);
                                AccountSettings accountSettings = AccountSettingsDao.instance.findOne(
                                    AccountSettingsDao.generateFilter());
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=before_filterBasedOnHeaders apiCount=" + responses.size());
                                responses = com.akto.runtime.Main.filterBasedOnHeaders(responses, accountSettings);
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=after_filterBasedOnHeaders apiCount=" + responses.size());
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=before_syncFunction apiCount=" + responses.size());
                                callParser.syncFunction(responses, true, false, accountSettings);
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=after_syncFunction");
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=before_mergeUrlsAndSave");
                                APICatalogSync.mergeUrlsAndSave(colId, true, false,
                                    callParser.apiCatalogSync.existingAPIsInDb);
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=after_mergeUrlsAndSave");
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=before_buildFromDB");
                                callParser.apiCatalogSync.buildFromDB(false, false);
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=after_buildFromDB");
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=before_updateApiCollectionCount");
                                APICatalogSync.updateApiCollectionCount(
                                    callParser.apiCatalogSync.getDbState(colId), colId);
                                loggerMaker.infoAndAddToDb("importOpenApiSpec accountId=" + accountId + " colId=" + colId + " step=after_updateApiCollectionCount");

                                String message = "importOpenApiSpec completed accountId=" + accountId + " colId=" + colId + " apiCount=" + responses.size();
                                loggerMaker.infoAndAddToDb(message);
                                loggerMaker.sendCyborgSlackAsync(message);

                            } catch (Exception e) {
                                loggerMaker.errorAndAddToDb(e, "Error in importOpenApiSpec. accountId=" + accountId + ", error=" + e.toString());
                            }
                        }
                    });

                    // Wait with timeout
                    boolean completed = openApiExecutor.awaitTermination(OPENAPI_IMPORT_TIMEOUT_MINUTES, TimeUnit.MINUTES);
                    if (!completed) {
                        loggerMaker.errorAndAddToDb("importOpenApiSpec timeout accountId=" + accountId + " timeoutMinutes=" + OPENAPI_IMPORT_TIMEOUT_MINUTES + " task_cancelled");
                        openApiExecutor.shutdownNow();
                    }
                } catch (InterruptedException e) {
                    loggerMaker.errorAndAddToDb(e, "importOpenApiSpec interrupted: " + e.toString());
                    openApiExecutor.shutdownNow();
                } finally {
                    openApiExecutor.shutdown();
                }
            }
        }).start();

        return Action.SUCCESS.toUpperCase();
    }

    public TestingRunPlayground.TestingRunPlaygroundType getTestingRunPlaygroundType() {
        if (testingRunPlaygroundType == null) {
            return TestingRunPlayground.TestingRunPlaygroundType.TEST_EDITOR_PLAYGROUND;
        }
        return testingRunPlaygroundType;
    }

    public void setTestingRunPlaygroundType(TestingRunPlayground.TestingRunPlaygroundType testingRunPlaygroundType) {
        this.testingRunPlaygroundType = testingRunPlaygroundType;
    }

    public OriginalHttpResponse getOriginalHttpResponse() {
        return originalHttpResponse;
    }

    public void setOriginalHttpResponse(OriginalHttpResponse originalHttpResponse) {
        this.originalHttpResponse = originalHttpResponse;
    }

    public String getMiniTestingName() {
        return miniTestingName;
    }

    public void setMiniTestingName(String miniTestingName) {
        this.miniTestingName = miniTestingName;
    }

    public List<MetricData> getMetricData() {
        return metricData;
    }

    public void setMetricData(List<MetricData> metricData) {
        this.metricData = metricData;
    }

    public String deleteTestRunResultSummary() {
        try {
            DbLayer.deleteTestRunResultSummary(testingRunResultSummaryId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error in deleteTestRunResultSummary: " + e, LogDb.DB_ABS);
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public String deleteTestingRunResults() {
        try {
            DbLayer.deleteTestingRunResults(testingRunResultId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error in deleteTestingRunResults: " + e, LogDb.DB_ABS);
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public String updateStartTsTestRunResultSummary() {
        try {
            DbLayer.updateStartTsTestRunResultSummary(testingRunResultSummaryId, leaseToken);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error in updateStartTsTestRunResultSummary: " + e, LogDb.DB_ABS);
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public String fetchRerunTestingRunResult() {
        try {
            this.testingRunResults = DbLayer.fetchRerunTestingRunResult(testingRunResultSummaryId);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error in fetchRerunTestingRunResult: " + e, LogDb.DB_ABS);
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public String fetchRerunTestingRunResultSummary() {
        try {
            trrs = DbLayer.fetchRerunTestingRunResultSummary(testingRunResultSummaryId);
            if (trrs != null) {
                trrs.setTestingRunHexId(trrs.getTestingRunId().toHexString());
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error in fetchRerunTestingRunResultSummary: " + e, LogDb.DB_ABS);
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    @Getter
    List<SlackWebhook> slackWebhooks;

    public String fetchSlackWebhooks() {
        try {
            this.slackWebhooks = DbLayer.fetchSlackWebhooks();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error in fetchSlackWebhooks: " + e, LogDb.DB_ABS);
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    private String result;
    private String testingRunResultId;

    public String getResult() {
        return result;
    }

    public void setResult(String result) {
        this.result = result;
    }

    public String getTestingRunResultId() {
        return testingRunResultId;
    }

    public void setTestingRunResultId(String testingRunResultId) {
        this.testingRunResultId = testingRunResultId;
    }

    public void setUrlType(String urlType) {
        this.urlType = urlType;
    }

    // Fields for fetchMCPThreatProtectionTemplates API
    private List<YamlTemplate> mcpThreatProtectionTemplates;
    private Integer updatedAfter;

    public List<YamlTemplate> getMcpThreatProtectionTemplates() {
        return mcpThreatProtectionTemplates;
    }

    public void setMcpThreatProtectionTemplates(List<YamlTemplate> mcpThreatProtectionTemplates) {
        this.mcpThreatProtectionTemplates = mcpThreatProtectionTemplates;
    }

    public Integer getUpdatedAfter() {
        return updatedAfter;
    }

    public void setUpdatedAfter(Integer updatedAfter) {
        this.updatedAfter = updatedAfter;
    }

    public String fetchMCPThreatProtectionTemplates() {
        try {
            loggerMaker.infoAndAddToDb("Fetching MCP threat protection templates with updatedAfter: " + updatedAfter, LogDb.DB_ABS);
            this.mcpThreatProtectionTemplates = DbLayer.fetchMCPThreatProtectionTemplates(updatedAfter);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchMCPThreatProtectionTemplates: " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Fields for fetchMcpAuditInfo API
    private List<McpAuditInfo> mcpAuditInfoList;
    private List<String> remarksList;

    public List<McpAuditInfo> getMcpAuditInfoList() {
        return mcpAuditInfoList;
    }

    public void setMcpAuditInfoList(List<McpAuditInfo> mcpAuditInfoList) {
        this.mcpAuditInfoList = mcpAuditInfoList;
    }

    public List<String> getRemarksList() {
        return remarksList;
    }

    public void setRemarksList(List<String> remarksList) {
        this.remarksList = remarksList;
    }

    // Resolves a block's tags / devices to device ids like guardrail policies, and tags to emails for browser traffic.
    private static void resolveAuditScopes(List<McpAuditInfo> rows) {
        if (rows == null) return;
        // A server block cascades its scope to every tool row, so each distinct scope is resolved once.
        Map<List<Object>, McpAuditInfo> resolved = new HashMap<>();
        for (McpAuditInfo row : rows) {
            boolean hasTags = row.getTargetTags() != null && !row.getTargetTags().isEmpty();
            boolean hasDevices = row.getTargetDeviceIds() != null && !row.getTargetDeviceIds().isEmpty();
            if (!hasTags && !hasDevices) continue;
            List<Object> scopeKey = Arrays.asList(row.getTargetTags(), row.getNegatedTargetTags(), row.getTargetDeviceIds(), row.isNegatedTargetDeviceIds());
            McpAuditInfo same = resolved.get(scopeKey);
            if (same != null) {
                row.setApplyToDeviceIds(same.getApplyToDeviceIds());
                row.setApplyToUserEmails(same.getApplyToUserEmails());
                continue;
            }
            row.setApplyToDeviceIds(DbLayer.findDeviceIdsByTags(row.getTargetTags(), row.getNegatedTargetTags(), row.getTargetDeviceIds(), row.isNegatedTargetDeviceIds()));
            // Emails only for tag-only scopes, since picked devices narrow the tag match.
            row.setApplyToUserEmails(hasDevices ? new ArrayList<>() : DbLayer.findUserEmailsByTags(row.getTargetTags(), row.getNegatedTargetTags()));
            resolved.put(scopeKey, row);
        }
    }

    public String fetchMcpAuditInfo() {
        try {
            loggerMaker.infoAndAddToDb("Fetching MCP audit info with updatedAfter: " + updatedAfter + ", remarksList: " + remarksList, LogDb.DB_ABS);
            this.mcpAuditInfoList = DbLayer.fetchMcpAuditInfo(updatedAfter, remarksList);
            resolveAuditScopes(this.mcpAuditInfoList);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchMcpAuditInfo: " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    // Fields for fetchMcpAllowlist API
    private List<McpAllowlist> mcpAllowlist;
    private Integer timestamp;

    public List<McpAllowlist> getMcpAllowlist() {
        return mcpAllowlist;
    }

    public void setMcpAllowlist(List<McpAllowlist> mcpAllowlist) {
        this.mcpAllowlist = mcpAllowlist;
    }

    public Integer getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(Integer timestamp) {
        this.timestamp = timestamp;
    }

    public String fetchMcpAllowlist() {
        try {
            this.mcpAllowlist = DbLayer.fetchMcpAllowlist(timestamp);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchMcpAllowlist: " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    public Map<String, Integer> getTestedApisMap() {
        return testedApisMap;
    }

    public void setTestedApisMap(Map<String, Integer> testedApisMap) {
        this.testedApisMap = testedApisMap;
    }

    public List<CrawlerRun> getCrawlerRuns() {
        return crawlerRuns;
    }

    public List<CrawlerRunDTO> getCrawlerRunsData() {
        return crawlerRunsData;
    }

    public void setCrawlerRuns(List<CrawlerRun> crawlerRuns) {
        this.crawlerRuns = crawlerRuns;
    }

    public String getModuleName() {
        return moduleName;
    }

    public void setModuleName(String moduleName) {
        this.moduleName = moduleName;
    }

    public String getCrawlId() {
        return crawlId;
    }

    public void setCrawlId(String crawlId) {
        this.crawlId = crawlId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    // Fields for fetchApiIds API (Fast-Discovery Consumer)
    private List<Map<String, Object>> apiIds;

    public List<Map<String, Object>> getApiIds() {
        return apiIds;
    }

    public void setApiIds(List<Map<String, Object>> apiIds) {
        this.apiIds = apiIds;
    }

    // Fields for fetchSampleDataKeys API (Mini-Runtime Consumer)
    private List<Map<String, Object>> sampleDataKeys;

    public List<Map<String, Object>> getSampleDataKeys() {
        return sampleDataKeys;
    }

    public void setSampleDataKeys(List<Map<String, Object>> sampleDataKeys) {
        this.sampleDataKeys = sampleDataKeys;
    }

    /**
     * Fetch API IDs with cursor-based pagination for Bloom filter initialization in fast-discovery consumer.
     * Returns lightweight projection: apiCollectionId, url, method only.
     * Uses same pagination pattern as fetchApiRateLimits.
     * Endpoint: POST /api/fetchApiIds
     *
     * @return List of API IDs (max 1000 records per page)
     */
    public String fetchApiIds() {
        try {
            // Fetch paginated results using cursor
            this.apiIds = DbLayer.fetchAllApiInfoKeys(lastApiInfoKey);

            // Update lastApiInfoKey to the last record in the result for next page cursor
            if (apiIds != null && !apiIds.isEmpty()) {
                Map<String, Object> lastApiId = apiIds.get(apiIds.size() - 1);
                int apiCollectionId = (int) lastApiId.get("apiCollectionId");
                String url = (String) lastApiId.get("url");
                String methodStr = (String) lastApiId.get("method");
                URLMethods.Method method = URLMethods.Method.fromString(methodStr);
                this.lastApiInfoKey = new ApiInfoKey(apiCollectionId, url, method);
            }

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchApiIds: " + e.toString(), LogDb.DB_ABS);
            return Action.ERROR.toUpperCase();
        }
    }

    // Field for fetchSampleDataKeys pagination
    private String lastKeyId;

    public String getLastKeyId() {
        return lastKeyId;
    }

    public void setLastKeyId(String lastKeyId) {
        this.lastKeyId = lastKeyId;
    }

    /**
     * Fetch sample data keys for Bloom filter initialization in mini-runtime.
     * Returns lightweight projection: _id fields only (apiCollectionId, url, method, responseCode, isHeader, ts).
     * Endpoint: POST /api/fetchSampleDataKeys
     *
     * Supports pagination with lastKeyId parameter to handle large datasets.
     */
    public String fetchSampleDataKeys() {
        try {
            loggerMaker.infoAndAddToDb("Fetching sample data keys for Bloom filter initialization (lastKeyId: " + lastKeyId + ")", LogDb.DB_ABS);
            this.sampleDataKeys = DbLayer.fetchAllSampleDataKeysAsMaps();
            loggerMaker.infoAndAddToDb("Fetched " + sampleDataKeys.size() + " sample data keys", LogDb.DB_ABS);
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSampleDataKeys: " + e.toString(), LogDb.DB_ABS);
            return Action.ERROR.toUpperCase();
        }
    }

    /**
     * Fast-discovery bulk write to single_type_info collection.
     * Writes to dedicated fast-discovery Kafka topic: akto.fast-discovery.writes
     * Endpoint: POST /api/fastDiscoveryBulkWriteSti
     *
     * This endpoint is optimized for fast-discovery consumer which only sends
     * minimal data (host header entries) for quick API discovery.
     */
    public String fastDiscoveryBulkWriteSti() {
        try {
            int accountId = Context.accountId.get();
            loggerMaker.infoAndAddToDb("Fast-discovery bulkWriteSti: " + writesForSti.size() +
                " writes for account " + accountId, LogDb.DB_ABS);

            KafkaUtils kafkaUtils = new KafkaUtils();

            if (kafkaUtils.isWriteEnabled() && kafkaUtils.isFastDiscoveryEnabled()) {
                // Write to fast-discovery Kafka topic
                kafkaUtils.insertFastDiscoveryData(writesForSti, "bulkWriteSti", accountId);
                loggerMaker.infoAndAddToDb("Sent fast-discovery STI writes to Kafka topic: " +
                    KafkaUtils.getFastDiscoveryTopicName(), LogDb.DB_ABS);
            } else {
                // Direct DB write (fallback when Kafka disabled)
                loggerMaker.infoAndAddToDb("Kafka disabled, writing directly to DB", LogDb.DB_ABS);
                bulkWriteSti();  // Reuse existing logic
            }

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fastDiscoveryBulkWriteSti: " + e.toString(), LogDb.DB_ABS);
            return Action.ERROR.toUpperCase();
        }
    }

    /**
     * Fast-discovery bulk write to api_info collection.
     * Writes to dedicated fast-discovery Kafka topic: akto.fast-discovery.writes
     * Endpoint: POST /api/fastDiscoveryBulkWriteApiInfo
     *
     * This endpoint is optimized for fast-discovery consumer which only sends
     * minimal API info data for quick API discovery.
     */
    public String fastDiscoveryBulkWriteApiInfo() {
        try {
            int accountId = Context.accountId.get();
            loggerMaker.infoAndAddToDb("Fast-discovery bulkWriteApiInfo: " + apiInfoList.size() +
                " writes for account " + accountId, LogDb.DB_ABS);

            KafkaUtils kafkaUtils = new KafkaUtils();

            if (kafkaUtils.isWriteEnabled() && kafkaUtils.isFastDiscoveryEnabled()) {
                // Convert apiInfoList to BulkUpdates format for Kafka message
                List<BulkUpdates> bulkWrites = convertApiInfoToBulkUpdates(apiInfoList);

                // Write to fast-discovery Kafka topic
                kafkaUtils.insertFastDiscoveryData(bulkWrites, "bulkWriteApiInfo", accountId);
                loggerMaker.infoAndAddToDb("Sent fast-discovery API info writes to Kafka topic: " +
                    KafkaUtils.getFastDiscoveryTopicName(), LogDb.DB_ABS);
            } else {
                // Direct DB write (fallback when Kafka disabled)
                loggerMaker.infoAndAddToDb("Kafka disabled, writing directly to DB", LogDb.DB_ABS);
                bulkWriteApiInfo();  // Reuse existing logic
            }

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fastDiscoveryBulkWriteApiInfo: " + e.toString(), LogDb.DB_ABS);
            return Action.ERROR.toUpperCase();
        }
    }

    /**
     * Convert apiInfoList (BasicDBObject format) back to BulkUpdates format
     * for transmission via Kafka. This is needed because the fast-discovery
     * consumer expects BulkUpdates format in Kafka messages.
     *
     * Only converts specific fields needed by fast-discovery to avoid sending
     * unnecessary default values and ensure correct data types.
     */
    private List<BulkUpdates> convertApiInfoToBulkUpdates(List<BasicDBObject> apiInfoList) {
        List<BulkUpdates> bulkWrites = new ArrayList<>();

        for (BasicDBObject apiInfo : apiInfoList) {
            // Extract _id for filters
            Map<String, Object> filters = new HashMap<>();
            Object id = apiInfo.get("id");
            if (id != null) {
                filters.put("_id", id);
            }

            // Convert only specific fields to updates for fast-discovery
            ArrayList<String> updates = new ArrayList<>();

            // lastSeen: always set to current value
            if (apiInfo.containsKey("lastSeen")) {
                Map<String, Object> update = new HashMap<>();
                update.put("field", "lastSeen");
                update.put("val", apiInfo.get("lastSeen"));
                update.put("op", "set");
                updates.add(new Gson().toJson(update));
            }

            // discoveredTimestamp: only set on insert (if provided)
            if (apiInfo.containsKey("discoveredTimestamp")) {
                Map<String, Object> update = new HashMap<>();
                update.put("field", "discoveredTimestamp");
                update.put("val", apiInfo.get("discoveredTimestamp"));
                update.put("op", "setOnInsert");
                updates.add(new Gson().toJson(update));
            }

            // collectionIds: keep as array to match mini-runtime format
            if (apiInfo.containsKey("collectionIds")) {
                Map<String, Object> update = new HashMap<>();
                update.put("field", "collectionIds");
                update.put("val", apiInfo.get("collectionIds"));  // Send as array
                update.put("op", "setOnInsert");
                updates.add(new Gson().toJson(update));
            }

            if (apiInfo.containsKey("isConnectionString") && Boolean.TRUE.equals(apiInfo.get("isConnectionString"))) {
                Map<String, Object> update = new HashMap<>();
                update.put("field", "isConnectionString");
                update.put("val", true);
                update.put("op", "set");
                updates.add(new Gson().toJson(update));
            }

            bulkWrites.add(new BulkUpdates(filters, updates));
        }

        return bulkWrites;
    }

    public Trace getTrace() {
        return trace;
    }

    public void setTrace(Trace trace) {
        this.trace = trace;
    }

    public List<Span> getSpans() {
        return spans;
    }

    public void setSpans(List<Span> spans) {
        this.spans = spans;
    }

    public Map<String, ApiCollection.ServiceGraphEdgeInfo> getServiceGraphEdges() {
        return serviceGraphEdges;
    }

    public void setServiceGraphEdges(Map<String, ApiCollection.ServiceGraphEdgeInfo> serviceGraphEdges) {
        this.serviceGraphEdges = serviceGraphEdges;
    }

    public List<ApiSequences> getApiSequencesList() {
        return apiSequencesList;
    }

    public void setApiSequencesList(List<ApiSequences> apiSequencesList) {
        this.apiSequencesList = apiSequencesList;
    }

    public List<SequenceCount> getSequenceCounts() {
        return sequenceCounts;
    }

    public void setSequenceCounts(List<SequenceCount> sequenceCounts) {
        this.sequenceCounts = sequenceCounts;
    }

    McpServerCollectionInfo mcpServerCollectionInfo;

    public McpServerCollectionInfo getMcpServerCollectionInfo() {
        return mcpServerCollectionInfo;
    }

    public void setMcpServerCollectionInfo(McpServerCollectionInfo mcpServerCollectionInfo) {
        this.mcpServerCollectionInfo = mcpServerCollectionInfo;
    }

    private List<EndpointMcpConfig> endpointMcpConfigs;
    private String tempCollectionName;
    private Integer updatedDate;

    public List<EndpointMcpConfig> getEndpointMcpConfigs() {
        return endpointMcpConfigs;
    }

    public void setEndpointMcpConfigs(List<EndpointMcpConfig> endpointMcpConfigs) {
        this.endpointMcpConfigs = endpointMcpConfigs;
    }

    public String getTempCollectionName() {
        return tempCollectionName;
    }

    public void setTempCollectionName(String tempCollectionName) {
        this.tempCollectionName = tempCollectionName;
    }

    public Integer getUpdatedDate() {
        return updatedDate;
    }

    public void setUpdatedDate(Integer updatedDate) {
        this.updatedDate = updatedDate;
    }

    public String fetchEndpointMcpConfig() {
        try {
            this.endpointMcpConfigs = DbLayer.fetchEndpointMcpConfig(tempCollectionName, updatedDate);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchEndpointMcpConfig: " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    /**
     * Ensures {@code aiSummaryTraces} is stored on {@link TestingRunResult}, not nested under {@code testResults}.
     */
    private void applyAiSummaryTracesFromPayload(TestingRunResult testingRunResult, BasicDBObject rawPayload) {
        if (testingRunResult == null) {
            return;
        }
        if (testingRunResult.getAiSummaryTraces() != null && !testingRunResult.getAiSummaryTraces().isEmpty()) {
            return;
        }
        List<AiSummaryEntry> aiSummaryTraces = null;
        if (rawPayload != null && rawPayload.containsField(TestingRunResult.AI_SUMMARY_TRACES)) {
            aiSummaryTraces = parseAiSummaryTraces(rawPayload.get(TestingRunResult.AI_SUMMARY_TRACES));
        }
        if ((aiSummaryTraces == null || aiSummaryTraces.isEmpty()) && rawPayload != null) {
            aiSummaryTraces = extractAiSummaryTracesFromNestedTestResults(rawPayload);
        }
        if (aiSummaryTraces != null && !aiSummaryTraces.isEmpty()) {
            testingRunResult.setAiSummaryTraces(aiSummaryTraces);
        }
    }

    private List<AiSummaryEntry> parseAiSummaryTraces(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            return objectMapper.convertValue(raw, new TypeReference<List<AiSummaryEntry>>() {});
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error parsing aiSummaryTraces in insertTestingRunResults");
            return null;
        }
    }

    private List<AiSummaryEntry> extractAiSummaryTracesFromNestedTestResults(BasicDBObject rawPayload) {
        for (String key : new String[] { "singleTestResults", TestingRunResult.TEST_RESULTS }) {
            Object testResults = rawPayload.get(key);
            if (!(testResults instanceof List) || ((List<?>) testResults).isEmpty()) {
                continue;
            }
            Object first = ((List<?>) testResults).get(0);
            if (first instanceof BasicDBObject) {
                BasicDBObject firstResult = (BasicDBObject) first;
                List<AiSummaryEntry> aiSummaryTraces = parseAiSummaryTraces(
                        firstResult.get(TestingRunResult.AI_SUMMARY_TRACES));
                if (aiSummaryTraces != null && !aiSummaryTraces.isEmpty()) {
                    return aiSummaryTraces;
                }
            }
        }
        return null;
    }

    @Getter @Setter
    private NhiIdentity nhiIdentity;

    @Getter @Setter
    private List<NhiIdentity> nhiIdentities;

    @Getter @Setter
    private int nhiUpsertedCount;

    public String upsertNhiIdentity() {
        try {
            if (nhiIdentity == null) {
                addActionError("nhiIdentity is required");
                return Action.ERROR.toUpperCase();
            }
            DbLayer.upsertNhiIdentity(nhiIdentity);
            nhiUpsertedCount = 1;
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in upsertNhiIdentity: " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    @Setter
    private Map<String, Object> awsDiscovery;

    public String upsertNhiIdentities() {
        if (nhiIdentities == null || (awsDiscovery == null && nhiIdentities.isEmpty())) {
            addActionError("nhiIdentities is required");
            return Action.ERROR.toUpperCase();
        }
        if (awsDiscovery != null) {
            try {
                if (!DbLayer.linkAwsDiscovery(awsDiscovery, nhiIdentities)) {
                    addActionError("AWS discovery could not be linked to its collection");
                    return Action.ERROR.toUpperCase();
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("AWS discovery link failed: " + e.getClass().getSimpleName());
                return Action.ERROR.toUpperCase();
            }
        }
        // Per-record try/catch: one malformed identity must not fail the whole
        // batch. The scanner sends ~5-30 records per device per scan; losing
        // the batch means losing a whole device's data until the next tick.
        int ok = 0;
        int failed = 0;
        for (NhiIdentity i : nhiIdentities) {
            try {
                DbLayer.upsertNhiIdentity(i);
                ok++;
            } catch (Exception inner) {
                failed++;
                loggerMaker.errorAndAddToDb(inner, "upsertNhiIdentities: one record failed (continuing): " + inner.toString());
            }
        }
        nhiUpsertedCount = ok;
        if (failed > 0) {
            loggerMaker.errorAndAddToDb("upsertNhiIdentities: " + failed + "/" + nhiIdentities.size() + " records failed");
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String getGemmaResponse() {
        try {
            if (this.messages == null || this.messages.isEmpty()) {
                addActionError("Request field `messages` is required");
                return Action.ERROR.toUpperCase();
            }

            Map<String, Object> parsedJson = GemmaFoundryService.callGemma(this.messages);

            this.response = new HashMap<>();
            this.response.put("data", parsedJson);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in getGemmaResponse " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }

    @Getter @Setter
    private int testRateLimitUsageCount;

    @Getter @Setter
    private int globalRateLimit;

    @Getter @Setter
    private String contextSource;

    public String incrementAndGetTestRateLimitUsage() {
        try {
            testRateLimitUsageCount = DbLayer.incrementAndGetTestRateLimitUsage(globalRateLimit, contextSource);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in incrementAndGetTestRateLimitUsage " + e.toString());
            return Action.ERROR.toUpperCase();
        }
        return Action.SUCCESS.toUpperCase();
    }
}
