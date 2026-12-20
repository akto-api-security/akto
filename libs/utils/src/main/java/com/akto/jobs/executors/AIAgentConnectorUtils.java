package com.akto.jobs.executors;

import okhttp3.HttpUrl;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static com.akto.jobs.executors.AIAgentConnectorConstants.*;

/**
 * Utility class for AI Agent Connector operations.
 * Provides common validation and helper methods for AI Agent Connectors.
 */
public final class AIAgentConnectorUtils {

    private AIAgentConnectorUtils() {
        // Prevent instantiation
    }

    private static final Map<String, String> CONNECTOR_TO_JOB_TYPE = new HashMap<>();

    static {
        // Connectors using default AI_AGENT_CONNECTOR job type
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_N8N, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_LANGCHAIN, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_COPILOT_STUDIO, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_DATABRICKS, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_AZURE_FOUNDRY, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_GCP_VERTEX_AI, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_SNOWFLAKE, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_NEW_RELIC, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_DATADOG, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_SALESFORCE, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_ANTHROPIC, JOB_TYPE_AI_AGENT_CONNECTOR);
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_OPENAI, JOB_TYPE_AI_AGENT_CONNECTOR);
        // Connectors with custom job types
        CONNECTOR_TO_JOB_TYPE.put(CONNECTOR_TYPE_VERTEX_AI_CUSTOM_DEPLOYED_MODEL, JOB_TYPE_VERTEX_AI_CUSTOM_DEPLOYED_MODEL_CONNECTOR);
    }

    private static final Set<String> VALID_CONNECTOR_TYPES =
            Collections.unmodifiableSet(new HashSet<>(CONNECTOR_TO_JOB_TYPE.keySet()));

    /**
     * Validates if the connector type is supported.
     *
     * @param connectorType The connector type to validate
     * @return true if the connector type is valid, false otherwise
     */
    public static boolean isValidConnectorType(String connectorType) {
        return connectorType != null && VALID_CONNECTOR_TYPES.contains(connectorType);
    }
    
    public static String getJobTypeForConnector(String connectorType) {
        return connectorType == null
                ? JOB_TYPE_AI_AGENT_CONNECTOR
                : CONNECTOR_TO_JOB_TYPE.getOrDefault(connectorType, JOB_TYPE_AI_AGENT_CONNECTOR);
    }

    public static HttpUrl getDataIngestionEndpoint(String url) {
        return ingestionEndpoint(url, "/api/ingestData");
    }

    /** The data ingestion service's guardrails-and-ingest endpoint, from the same base URL the user entered. */
    public static HttpUrl getHttpProxyEndpoint(String url) {
        return ingestionEndpoint(url, "/api/http-proxy");
    }

    private static HttpUrl ingestionEndpoint(String url, String endpointPath) {
        HttpUrl base = url == null ? null : HttpUrl.parse(url);
        if (base == null || !base.username().isEmpty() || !base.password().isEmpty()
                || base.query() != null || base.fragment() != null) {
            return null;
        }
        String path = base.encodedPath().replaceFirst("/+$", "");
        for (String known : new String[]{"/api/ingestData", "/api/http-proxy"}) {
            if (path.endsWith(known)) {
                path = path.substring(0, path.length() - known.length());
            }
        }
        return base.newBuilder().encodedPath(path + endpointPath).build();
    }
}
