package com.akto.action;

import com.akto.action.quick_start.QuickStartAction;
import com.akto.dao.context.Context;
import com.akto.dao.jobs.AccountJobDao;
import com.akto.datadog.DatadogLlmObsClient;
import com.akto.dto.jobs.AccountJob;
import com.akto.dto.jobs.JobStatus;
import com.akto.dto.jobs.ScheduleType;
import com.akto.jobs.exception.RetryableJobException;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.opensymphony.xwork2.Action;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.bson.conversions.Bson;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.akto.jobs.executors.AIAgentConnectorConstants.*;
import static com.akto.jobs.executors.AIAgentConnectorUtils.*;

/**
 * Unified action for importing AI Agent Connector data (N8N, Langchain, Copilot Studio).
 * This action schedules recurring jobs to sync data from various AI agent platforms.
 */
@Getter
@Setter
public class AIAgentConnectorImportAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(AIAgentConnectorImportAction.class, LogDb.DASHBOARD);
    private static final ObjectMapper STRICT_JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    // Action parameters
    private String connectorType;
    private String dataIngestionUrl;
    @Getter(AccessLevel.NONE)
    private String newRelicUserKey;
    private String newRelicAccountId;
    private String newRelicRegion;
    private boolean newRelicImportConfigured;
    @Setter(AccessLevel.NONE)
    private List<Map<String, String>> newRelicAccounts;
    @Getter(AccessLevel.NONE)
    private String datadogApiKey;
    @Getter(AccessLevel.NONE)
    private String datadogAppKey;
    private String datadogSite;
    private String datadogMlApp;
    private boolean datadogImportConfigured;
    // Last run of the Datadog import: jobStatus, finishedAt (epoch seconds, 0 before the first run) and error
    @Setter(AccessLevel.NONE)
    private Map<String, Object> datadogImportStatus;
    private String jobId;
    private Integer recurringIntervalSeconds;

    // N8N-specific parameters
    private String n8nUrl;
    private String n8nApiKey;

    // Langchain-specific parameters
    private String langsmithUrl;
    private String langsmithApiKey;

    // Copilot Studio-specific parameters (Dataverse API)
    private String dataverseEnvironmentUrl;
    private String dataverseTenantId;
    private String dataverseClientId;
    private String dataverseClientSecret;
    private String dataverseBotIds;

    // Snowflake-specific parameters
    private String snowflakeAccountUrl;
    private String snowflakeAuthType;
    private String snowflakeUsername;
    private String snowflakePassword;
    private String snowflakeToken;
    private String snowflakePrivateKey;
    private String snowflakePrivateKeyPassphrase;
    private String snowflakeWarehouse;
    private String snowflakeDatabase;
    private String snowflakeSchema;

    // Databricks-specific parameters
    private String databricksHost;
    private String databricksClientId;
    private String databricksClientSecret;
    private String databricksCatalog;
    private String databricksSchema;
    private String databricksPrefix;

    // Azure AI Foundry-specific parameters (Azure app registration)
    private String azureTenantId;
    private String azureClientId;
    private String azureClientSecret;
    private String azureSubscriptionIds;
    private String enableNhi;

    // Google Cloud Vertex AI-specific parameters (service-account JSON key)
    private String gcpServiceAccountKey;
    private String gcpProjectIds;
    private String gcpLocations;

    // Vertex AI Custom Deployed Model-specific parameters
    private String vertexAIProjectId;
    private String vertexAIBigQueryDataset;
    private String vertexAIBigQueryTable;
    private String vertexAIJsonAuthFilePath;

    // Salesforce-specific parameters
    private String salesforceUrl;
    private String salesforceConsumerKey;
    private String salesforceConsumerSecret;
    private String ingestionApiKey;

    // Anthropic connector parameters
    private String anthropicApiKey;
    private String anthropicApiBaseUrl;

    // OpenAI connector parameters
    private String openaiApiKey;
    private String openaiOrgId;
    private String openaiApiBaseUrl;

    /**
     * Unified method to initiate import for any AI Agent Connector.
     * The connector type is determined by the connectorType parameter.
     */
    public String initiateImport() {
        try {
            if (connectorType != null) {
                connectorType = connectorType.trim();
            }
            loggerMaker.info("Initiating import for connector type: " + connectorType, LogDb.DASHBOARD);

            // Validate connector type
            if (!isValidConnectorType(connectorType)) {
                loggerMaker.error("Invalid connector type: " + connectorType, LogDb.DASHBOARD);
                return Action.ERROR.toUpperCase();
            }

            // Build configuration based on connector type
            Map<String, String> config = buildConfig();
            if (config == null) {
                return Action.ERROR.toUpperCase();
            }

            // Determine recurring interval (use provided value or default)
            int interval = (recurringIntervalSeconds != null && recurringIntervalSeconds > 0)
                ? recurringIntervalSeconds
                : defaultIntervalSeconds(connectorType);

            if (CONNECTOR_TYPE_NEW_RELIC.equals(connectorType)) {
                interval = Math.max(DEFAULT_NEW_RELIC_INTERVAL_SECONDS, interval);
            }
            if (CONNECTOR_TYPE_DATADOG.equals(connectorType)) {
                interval = Math.max(DEFAULT_DATADOG_INTERVAL_SECONDS, interval);
            }

            String jobType = getJobTypeForConnector(connectorType);

            // Create entry in per-account jobs collection
            // Convert Map<String, String> config to Map<String, Object> for generic storage
            Map<String, Object> jobConfig = new HashMap<>(config);

            int now = Context.now();
            AccountJob accountJob = new AccountJob(
                Context.accountId.get(),        // accountId
                jobType,                        // jobType
                connectorType,                  // subType (N8N, LANGCHAIN, COPILOT_STUDIO, VERTEX_AI_CUSTOM_DEPLOYED_MODEL, etc.)
                jobConfig,                      // flexible config map
                interval,                       // recurringIntervalSeconds
                now,                            // createdAt
                now                             // lastUpdatedAt
            );

            // Set execution tracking fields for job scheduler
            accountJob.setJobStatus(JobStatus.SCHEDULED);
            accountJob.setScheduleType(ScheduleType.RECURRING);
            accountJob.setScheduledAt(now);  // Schedule immediately
            accountJob.setHeartbeatAt(0);
            accountJob.setStartedAt(0);
            accountJob.setFinishedAt(0);

            AccountJobDao.instance.insertOne(accountJob);
            this.jobId = accountJob.getId().toHexString();
            loggerMaker.info("Successfully created account-level job for " + connectorType + " connector with job ID: " + this.jobId + ", interval: " + interval + "s, status: SCHEDULED", LogDb.DASHBOARD);

            return Action.SUCCESS.toUpperCase();

        } catch (Exception e) {
            loggerMaker.error("Error creating account-level job for " + connectorType + " connector: " + e.getMessage(), LogDb.DASHBOARD);
            return Action.ERROR.toUpperCase();
        }
    }

    /**
     * Builds configuration map based on connector type.
     */
    private Map<String, String> buildConfig() {
        boolean strictUrl = CONNECTOR_TYPE_NEW_RELIC.equals(connectorType) || CONNECTOR_TYPE_DATADOG.equals(connectorType);
        String ingestionUrl = strictUrl ? trimToEmpty(dataIngestionUrl) : dataIngestionUrl;
        if (strictUrl && getDataIngestionEndpoint(ingestionUrl) == null) {
            addActionError("Enter a valid HTTP or HTTPS Data Ingestion Service URL without credentials, a query, or a fragment.");
            return null;
        }
        if (ingestionUrl == null || ingestionUrl.isEmpty()) {
            loggerMaker.error("Missing required Data Ingestion Service URL", LogDb.DASHBOARD);
            return null;
        }
        
        Map<String, String> config = new HashMap<>();
        config.put(CONFIG_DATA_INGESTION_SERVICE_URL, ingestionUrl);

        // create token here
        List<String> scopes = new ArrayList<>(List.of("GUARDRAIL"));
        String apiToken = QuickStartAction.createTokenForAuth(6, scopes);

        config.put(CONFIG_JWT_TOKEN, apiToken);

        switch (connectorType) {
            case CONNECTOR_TYPE_N8N:
                if (n8nUrl == null || n8nUrl.isEmpty() || n8nApiKey == null || n8nApiKey.isEmpty()) {
                    loggerMaker.error("Missing required N8N configuration", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_N8N_BASE_URL, n8nUrl);
                config.put(CONFIG_N8N_API_KEY, n8nApiKey);
                break;

            case CONNECTOR_TYPE_LANGCHAIN:
                if (langsmithUrl == null || langsmithUrl.isEmpty() || langsmithApiKey == null || langsmithApiKey.isEmpty()) {
                    loggerMaker.error("Missing required Langchain configuration", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_LANGSMITH_BASE_URL, langsmithUrl);
                config.put(CONFIG_LANGSMITH_API_KEY, langsmithApiKey);
                break;

            case CONNECTOR_TYPE_COPILOT_STUDIO:
                if (dataverseEnvironmentUrl == null || dataverseEnvironmentUrl.isEmpty() ||
                    dataverseTenantId == null || dataverseTenantId.isEmpty() ||
                    dataverseClientId == null || dataverseClientId.isEmpty() ||
                    dataverseClientSecret == null || dataverseClientSecret.isEmpty()) {
                    loggerMaker.error("Missing required Copilot Studio Dataverse configuration", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_DATAVERSE_ENVIRONMENT_URL, dataverseEnvironmentUrl);
                config.put(CONFIG_DATAVERSE_TENANT_ID, dataverseTenantId);
                config.put(CONFIG_DATAVERSE_CLIENT_ID, dataverseClientId);
                config.put(CONFIG_DATAVERSE_CLIENT_SECRET, dataverseClientSecret);
                if (dataverseBotIds != null && !dataverseBotIds.trim().isEmpty()) {
                    config.put(CONFIG_DATAVERSE_BOT_IDS, dataverseBotIds.trim());
                }
                break;

            case CONNECTOR_TYPE_NEW_RELIC:
                if (!applyNewRelicConfig(config)) {
                    return null;
                }
                break;

            case CONNECTOR_TYPE_DATADOG:
                if (!applyDatadogConfig(config)) {
                    return null;
                }
                break;

            case CONNECTOR_TYPE_SNOWFLAKE:
                if (snowflakeAccountUrl == null || snowflakeAccountUrl.isEmpty()) {
                    loggerMaker.error("Missing required Snowflake account URL", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_SNOWFLAKE_ACCOUNT_URL, snowflakeAccountUrl);

                // Determine auth type (default to PASSWORD for backward compatibility)
                String authType = (snowflakeAuthType != null && !snowflakeAuthType.isEmpty())
                    ? snowflakeAuthType
                    : SNOWFLAKE_AUTH_TYPE_PASSWORD;
                config.put(CONFIG_SNOWFLAKE_AUTH_TYPE, authType);

                // Validate and add auth-specific fields
                if (SNOWFLAKE_AUTH_TYPE_PASSWORD.equals(authType)) {
                    if (snowflakeUsername == null || snowflakeUsername.isEmpty() ||
                        snowflakePassword == null || snowflakePassword.isEmpty()) {
                        loggerMaker.error("Missing required Snowflake username/password for password authentication", LogDb.DASHBOARD);
                        return null;
                    }
                    config.put(CONFIG_SNOWFLAKE_USERNAME, snowflakeUsername);
                    config.put(CONFIG_SNOWFLAKE_PASSWORD, snowflakePassword);
                } else if (SNOWFLAKE_AUTH_TYPE_TOKEN.equals(authType)) {
                    if (snowflakeToken == null || snowflakeToken.isEmpty()) {
                        loggerMaker.error("Missing required Snowflake OAuth token", LogDb.DASHBOARD);
                        return null;
                    }
                    config.put(CONFIG_SNOWFLAKE_TOKEN, snowflakeToken);
                } else if (SNOWFLAKE_AUTH_TYPE_KEY_PAIR.equals(authType)) {
                    if (snowflakeUsername == null || snowflakeUsername.isEmpty() ||
                        snowflakePrivateKey == null || snowflakePrivateKey.isEmpty()) {
                        loggerMaker.error("Missing required Snowflake username/private key for key pair authentication", LogDb.DASHBOARD);
                        return null;
                    }
                    config.put(CONFIG_SNOWFLAKE_USERNAME, snowflakeUsername);
                    config.put(CONFIG_SNOWFLAKE_PRIVATE_KEY, snowflakePrivateKey);
                    if (snowflakePrivateKeyPassphrase != null && !snowflakePrivateKeyPassphrase.isEmpty()) {
                        config.put(CONFIG_SNOWFLAKE_PRIVATE_KEY_PASSPHRASE, snowflakePrivateKeyPassphrase);
                    }
                } else {
                    loggerMaker.error("Unsupported Snowflake authentication type: " + authType, LogDb.DASHBOARD);
                    return null;
                }

                // Optional fields
                if (snowflakeWarehouse != null && !snowflakeWarehouse.isEmpty()) {
                    config.put(CONFIG_SNOWFLAKE_WAREHOUSE, snowflakeWarehouse);
                }
                if (snowflakeDatabase != null && !snowflakeDatabase.isEmpty()) {
                    config.put(CONFIG_SNOWFLAKE_DATABASE, snowflakeDatabase);
                }
                if (snowflakeSchema != null && !snowflakeSchema.isEmpty()) {
                    config.put(CONFIG_SNOWFLAKE_SCHEMA, snowflakeSchema);
                }

                config.put(CONFIG_SNOWFLAKE_OBS_LOOKBACK_SECONDS, String.valueOf(DEFAULT_SNOWFLAKE_OBS_LOOKBACK_SECONDS));
                break;

            case CONNECTOR_TYPE_DATABRICKS:
                if (databricksHost == null || databricksHost.isEmpty() ||
                    databricksClientId == null || databricksClientId.isEmpty() ||
                    databricksClientSecret == null || databricksClientSecret.isEmpty()) {
                    loggerMaker.error("Missing required Databricks configuration", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_DATABRICKS_HOST, databricksHost);
                config.put(CONFIG_DATABRICKS_CLIENT_ID, databricksClientId);
                config.put(CONFIG_DATABRICKS_CLIENT_SECRET, databricksClientSecret);
                config.put(CONFIG_DATABRICKS_CATALOG, databricksCatalog != null ? databricksCatalog : "main");
                config.put(CONFIG_DATABRICKS_SCHEMA, databricksSchema != null ? databricksSchema : "default");
                config.put(CONFIG_DATABRICKS_PREFIX, databricksPrefix != null ? databricksPrefix : "");
                break;

            case CONNECTOR_TYPE_AZURE_FOUNDRY:
                azureTenantId = trimToEmpty(azureTenantId);
                azureClientId = trimToEmpty(azureClientId);
                azureClientSecret = trimToEmpty(azureClientSecret);
                azureSubscriptionIds = trimToEmpty(azureSubscriptionIds).replaceAll("\\s*,\\s*", ",");
                if (!isGuid(azureTenantId) || !isGuid(azureClientId) || azureClientSecret.isEmpty()) {
                    loggerMaker.error("Missing or invalid Azure AI Foundry configuration (tenant ID, client ID, client secret)", LogDb.DASHBOARD);
                    return null;
                }
                if (!azureSubscriptionIds.isEmpty() && !Arrays.stream(azureSubscriptionIds.split(",")).allMatch(AIAgentConnectorImportAction::isGuid)) {
                    loggerMaker.error("Invalid Azure AI Foundry subscription IDs", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_AZURE_TENANT_ID, azureTenantId);
                config.put(CONFIG_AZURE_CLIENT_ID, azureClientId);
                config.put(CONFIG_AZURE_CLIENT_SECRET, azureClientSecret);
                config.put(CONFIG_AZURE_SUBSCRIPTION_IDS, azureSubscriptionIds);
                if ("true".equals(enableNhi)) {
                    config.put(CONFIG_ENABLE_NHI, "true");
                }
                break;

            case CONNECTOR_TYPE_GCP_VERTEX_AI:
                boolean gcpConfigured = applyGcpVertexAiConfig(config, gcpServiceAccountKey, gcpProjectIds, gcpLocations);
                // This action is serialised back to the browser as the response; the key must not be echoed
                gcpServiceAccountKey = null;
                if (!gcpConfigured) {
                    return null;
                }
                break;

            case CONNECTOR_TYPE_VERTEX_AI_CUSTOM_DEPLOYED_MODEL:
                if (vertexAIProjectId == null || vertexAIProjectId.isEmpty() ||
                    vertexAIBigQueryDataset == null || vertexAIBigQueryDataset.isEmpty() ||
                    vertexAIBigQueryTable == null || vertexAIBigQueryTable.isEmpty()) {
                    loggerMaker.error("Missing required Vertex AI Custom Deployed Model configuration", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_VERTEX_AI_PROJECT_ID, vertexAIProjectId);
                config.put(CONFIG_VERTEX_AI_BIGQUERY_DATASET, vertexAIBigQueryDataset);
                config.put(CONFIG_VERTEX_AI_BIGQUERY_TABLE, vertexAIBigQueryTable);

                // Optional field
                if (vertexAIJsonAuthFilePath != null && !vertexAIJsonAuthFilePath.isEmpty()) {
                    config.put(CONFIG_VERTEX_AI_JSON_AUTH_FILE_PATH, vertexAIJsonAuthFilePath);
                }
                break;

            case CONNECTOR_TYPE_SALESFORCE:
                if (salesforceUrl == null || salesforceUrl.isEmpty() ||
                    salesforceConsumerKey == null || salesforceConsumerKey.isEmpty() ||
                    salesforceConsumerSecret == null || salesforceConsumerSecret.isEmpty() ||
                    ingestionApiKey == null || ingestionApiKey.isEmpty()) {
                    loggerMaker.error("Missing required Salesforce configuration", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_SALESFORCE_URL, salesforceUrl);
                config.put(CONFIG_SALESFORCE_CONSUMER_KEY, salesforceConsumerKey);
                config.put(CONFIG_SALESFORCE_CONSUMER_SECRET, salesforceConsumerSecret);
                config.put("INGESTION_API_KEY", ingestionApiKey);
                break;

            case CONNECTOR_TYPE_ANTHROPIC:
                if (anthropicApiKey == null || anthropicApiKey.isEmpty()) {
                    loggerMaker.error("Missing required Anthropic configuration (API key)", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_ANTHROPIC_API_KEY, anthropicApiKey);
                String baseUrl = (anthropicApiBaseUrl != null && !anthropicApiBaseUrl.isEmpty())
                    ? anthropicApiBaseUrl
                    : "https://api.anthropic.com";
                config.put(CONFIG_ANTHROPIC_API_BASE_URL, baseUrl);
                break;

            case CONNECTOR_TYPE_OPENAI:
                if (openaiApiKey == null || openaiApiKey.isEmpty() ||
                    openaiOrgId == null || openaiOrgId.isEmpty()) {
                    loggerMaker.error("Missing required OpenAI configuration (API key and organization ID)", LogDb.DASHBOARD);
                    return null;
                }
                config.put(CONFIG_OPENAI_API_KEY, openaiApiKey);
                config.put(CONFIG_OPENAI_ORG_ID, openaiOrgId);
                String openaiBaseUrl = (openaiApiBaseUrl != null && !openaiApiBaseUrl.isEmpty())
                    ? openaiApiBaseUrl
                    : "https://api.openai.com";
                config.put(CONFIG_OPENAI_API_BASE_URL, openaiBaseUrl);
                break;

            default:
                loggerMaker.error("Unsupported connector type: " + connectorType, LogDb.DASHBOARD);
                return null;
        }

        return config;
    }

    public String fetchNewRelicTraceImport() {
        newRelicImportConfigured = AccountJobDao.instance.findOne(
                newRelicJobsFilter(), Projections.include(AccountJob.ID)) != null;
        return Action.SUCCESS.toUpperCase();
    }

    public String removeNewRelicTraceImport() {
        AccountJobDao.instance.deleteAll(newRelicJobsFilter());
        return Action.SUCCESS.toUpperCase();
    }

    private static Bson newRelicJobsFilter() {
        return Filters.and(Filters.eq(AccountJob.JOB_TYPE, JOB_TYPE_AI_AGENT_CONNECTOR),
                Filters.eq(AccountJob.SUB_TYPE, CONNECTOR_TYPE_NEW_RELIC));
    }

    public String discoverNewRelicTraceAccounts() {
        try {
            NewRelicTraceAccounts discovered = NewRelicTraceAccounts.discover(trimToEmpty(newRelicUserKey), "");
            newRelicAccounts = discovered.accounts;
            newRelicRegion = discovered.region;
            return Action.SUCCESS.toUpperCase();
        } catch (IllegalArgumentException | IOException e) {
            addActionError("Could not find any accessible New Relic accounts. Check the User API key and its access.");
            return Action.ERROR.toUpperCase();
        }
    }

    private boolean applyNewRelicConfig(Map<String, String> config) {
        String key = trimToEmpty(newRelicUserKey);
        String selectedId = trimToEmpty(newRelicAccountId);
        try {
            NewRelicTraceAccounts discovered = NewRelicTraceAccounts.discover(key, trimToEmpty(newRelicRegion));
            String accountId = discovered.accounts.size() == 1 && selectedId.isEmpty()
                    ? discovered.accounts.get(0).get("id") : selectedId;
            if (discovered.accounts.stream().noneMatch(account -> accountId.equals(account.get("id")))) {
                addActionError("Select a New Relic account this User key can access.");
                return false;
            }
            config.put(CONFIG_NEW_RELIC_USER_KEY, key);
            config.put(CONFIG_NEW_RELIC_ACCOUNT_ID, accountId);
            config.put(CONFIG_NEW_RELIC_REGION, discovered.region);
            config.put(CONFIG_NEW_RELIC_CURSOR_MS, Long.toString(System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(6)));
            return true;
        } catch (IllegalArgumentException | IOException e) {
            addActionError("Could not verify access to the selected New Relic account.");
            return false;
        }
    }

    public String fetchDatadogTraceImport() {
        AccountJob job = AccountJobDao.instance.findOne(datadogJobsFilter(), Projections.include(
                AccountJob.ID, AccountJob.JOB_STATUS, AccountJob.FINISHED_AT, AccountJob.ERROR));
        datadogImportConfigured = job != null;
        if (job != null) {
            Map<String, Object> status = new HashMap<>();
            status.put("jobStatus", job.getJobStatus() == null ? null : job.getJobStatus().name());
            status.put("finishedAt", job.getFinishedAt());
            status.put("error", job.getError());
            datadogImportStatus = status;
        }
        return Action.SUCCESS.toUpperCase();
    }

    public String removeDatadogTraceImport() {
        AccountJobDao.instance.deleteAll(datadogJobsFilter());
        return Action.SUCCESS.toUpperCase();
    }

    private static Bson datadogJobsFilter() {
        return Filters.and(Filters.eq(AccountJob.JOB_TYPE, JOB_TYPE_AI_AGENT_CONNECTOR),
                Filters.eq(AccountJob.SUB_TYPE, CONNECTOR_TYPE_DATADOG));
    }

    /**
     * Checks the keys with a one-span search, so a wrong key fails here and not on the first scheduled run.
     * New data only: the cursor starts now, nothing before it is imported. Keys are never logged or echoed.
     */
    private boolean applyDatadogConfig(Map<String, String> config) {
        // Two jobs would import every trace twice (and run guardrails twice), so changing keys means remove, then add
        if (AccountJobDao.instance.findOne(datadogJobsFilter(), Projections.include(AccountJob.ID)) != null) {
            addActionError("A Datadog import is already scheduled. Remove it before adding another.");
            return false;
        }
        String apiKey = trimToEmpty(datadogApiKey);
        String appKey = trimToEmpty(datadogAppKey);
        String site = trimToEmpty(datadogSite).isEmpty() ? "datadoghq.com" : trimToEmpty(datadogSite);
        String mlApp = trimToEmpty(datadogMlApp);
        if (apiKey.isEmpty() || appKey.isEmpty()) {
            addActionError("Enter the Datadog API key and application key.");
            return false;
        }
        if (!DatadogLlmObsClient.isSupportedSite(site)) {
            addActionError("Select a supported Datadog site.");
            return false;
        }
        if (!mlApp.isEmpty() && !mlApp.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}")) {
            addActionError("The ML app name can only contain letters, digits and . _ : / -");
            return false;
        }
        long now = System.currentTimeMillis();
        try {
            new DatadogLlmObsClient(site, apiKey, appKey).search(now - TimeUnit.MINUTES.toMillis(1), now, mlApp, null, null, 1);
        } catch (RetryableJobException e) {
            addActionError("Datadog is not available right now. Try again in a few minutes.");
            return false;
        } catch (IOException | IllegalArgumentException e) {
            addActionError("Could not verify access to Datadog LLM Observability. Check the keys, the site and the application key's permissions.");
            return false;
        }
        config.put(CONFIG_DATADOG_API_KEY, apiKey);
        config.put(CONFIG_DATADOG_APP_KEY, appKey);
        config.put(CONFIG_DATADOG_SITE, site);
        if (!mlApp.isEmpty()) {
            config.put(CONFIG_DATADOG_ML_APP, mlApp);
        }
        config.put(CONFIG_DATADOG_CURSOR_MS, Long.toString(now));
        return true;
    }

    private static String trimToEmpty(String v) {
        return v == null ? "" : v.trim();
    }

    // Foundry and Google Cloud Vertex AI poll cloud control planes, so they default to 10 minutes; the rest to 5 seconds
    static int defaultIntervalSeconds(String connectorType) {
        if (CONNECTOR_TYPE_NEW_RELIC.equals(connectorType)) {
            return DEFAULT_NEW_RELIC_INTERVAL_SECONDS;
        }
        if (CONNECTOR_TYPE_DATADOG.equals(connectorType)) {
            return DEFAULT_DATADOG_INTERVAL_SECONDS;
        }
        if (CONNECTOR_TYPE_AZURE_FOUNDRY.equals(connectorType)) {
            return DEFAULT_AZURE_FOUNDRY_INTERVAL_SECONDS;
        }
        if (CONNECTOR_TYPE_GCP_VERTEX_AI.equals(connectorType)) {
            return DEFAULT_GCP_VERTEX_AI_INTERVAL_SECONDS;
        }
        return DEFAULT_RECURRING_INTERVAL_SECONDS;
    }

    /**
     * Puts the Google Cloud Vertex AI settings in the job config; false when they are unusable (nothing is logged from the key).
     * The service-account key is a multi-line JSON document: it is stored exactly as received (no trim, no re-serialisation),
     * it is only checked to be a JSON object. It is a secret: AIAgentConnectorConfigMap lists it as private.
     */
    static boolean applyGcpVertexAiConfig(Map<String, String> config, String serviceAccountKey, String projectIds, String locations) {
        String projects = trimToEmpty(projectIds).replaceAll("\\s*,\\s*", ",");
        String regions = trimToEmpty(locations).replaceAll("\\s*,\\s*", ",");
        if (!isJsonObject(serviceAccountKey)) {
            loggerMaker.error("Missing or invalid Google Cloud Vertex AI configuration (service account key must be a JSON object)", LogDb.DASHBOARD);
            return false;
        }
        if (!isGcpNameList(projects) || !isGcpNameList(regions)) {
            loggerMaker.error("Invalid Google Cloud Vertex AI project IDs or locations", LogDb.DASHBOARD);
            return false;
        }
        config.put(CONFIG_GCP_SERVICE_ACCOUNT_KEY, serviceAccountKey);
        config.put(CONFIG_GCP_PROJECT_IDS, projects);
        config.put(CONFIG_GCP_LOCATIONS, regions);
        return true;
    }

    // A service-account key is one JSON object (vertex-shield itself accepts only service_account keys that use Google's token endpoint)
    static boolean isJsonObject(String v) {
        if (v == null || v.trim().isEmpty()) {
            return false;
        }
        try {
            return STRICT_JSON.readTree(v).isObject();
        } catch (Exception e) {
            return false; // never log e: Jackson quotes a snippet of the input, which here is a secret
        }
    }

    // Empty, or comma separated project ids / locations (e.g. "prod-433206,my-project", "us-central1,europe-west4"); they end up in API URLs
    static boolean isGcpNameList(String v) {
        return v != null && (v.isEmpty() || Arrays.stream(v.split(",", -1)).allMatch(t -> t.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")));
    }

    // Azure tenant, client and subscription ids are GUIDs
    static boolean isGuid(String v) {
        return v != null && v.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
}
