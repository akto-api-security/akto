package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.akto.jobs.executors.AIAgentConnectorConfigMap;
import com.akto.jobs.executors.AIAgentConnectorConstants;
import com.akto.jobs.executors.AIAgentConnectorUtils;

public class AIAgentConnectorImportActionTest {

    @Test
    public void guidValidation() {
        assertTrue(AIAgentConnectorImportAction.isGuid("f80d09ec-3c81-495b-b492-5da2bbc9c659"));
        assertTrue(AIAgentConnectorImportAction.isGuid("F80D09EC-3C81-495B-B492-5DA2BBC9C659"));
        assertFalse(AIAgentConnectorImportAction.isGuid("f80d09ec3c81495bb4925da2bbc9c659"));
        assertFalse(AIAgentConnectorImportAction.isGuid("my-tenant.onmicrosoft.com"));
        assertFalse(AIAgentConnectorImportAction.isGuid(""));
        assertFalse(AIAgentConnectorImportAction.isGuid(null));
    }

    /** Job Info lists a job's config to the browser: the client secret and the saved state must not be in it. */
    @Test
    public void jobInfoShowsNoSecretOrState() {
        Map<String, Object> config = new HashMap<>();
        config.put("AZURE_TENANT_ID", "t");
        config.put("AZURE_CLIENT_ID", "c");
        config.put("AZURE_CLIENT_SECRET", "s3cret");
        config.put("AZURE_SUBSCRIPTION_IDS", "a,b");
        config.put("DATA_INGESTION_SERVICE_URL", "https://x");
        config.put("AKTO_STATE", "{\"v\":2}");
        config.put("JWT_TOKEN", "jwt");

        Map<String, Object> shown = AIAgentConnectorConfigMap.getPublicConfig("AZURE_FOUNDRY", config);

        assertEquals(4, shown.size());
        assertFalse(shown.containsKey("AZURE_CLIENT_SECRET"));
        assertFalse(shown.containsKey("AKTO_STATE"));
        assertFalse(shown.containsKey("JWT_TOKEN"));
    }

    // Not a real credential: the shape of a service-account key file (pretty printed, the PEM held as one escaped line).
    private static final String SA_KEY = "{\n"
        + "  \"type\": \"service_account\",\n"
        + "  \"project_id\": \"prod-433206\",\n"
        + "  \"private_key_id\": \"0123456789abcdef\",\n"
        + "  \"private_key\": \"test-only-not-a-key\\nline-two\\n\",\n"
        + "  \"client_email\": \"akto@prod-433206.iam.gserviceaccount.com\"\n"
        + "}\n";

    @Test
    public void gcpVertexAiIsAnAiAgentConnector() {
        assertEquals("GCP_VERTEX_AI", AIAgentConnectorConstants.CONNECTOR_TYPE_GCP_VERTEX_AI);
        assertEquals("vertex-shield", AIAgentConnectorConstants.BINARY_NAME_GCP_VERTEX_AI);
        assertTrue(AIAgentConnectorUtils.isValidConnectorType("GCP_VERTEX_AI"));
        assertEquals(AIAgentConnectorConstants.JOB_TYPE_AI_AGENT_CONNECTOR, AIAgentConnectorUtils.getJobTypeForConnector("GCP_VERTEX_AI"));
    }

    @Test
    public void foundryAndVertexRunEveryTenMinutesByDefault() {
        assertEquals(600, AIAgentConnectorImportAction.defaultIntervalSeconds("GCP_VERTEX_AI"));
        assertEquals(600, AIAgentConnectorImportAction.defaultIntervalSeconds("AZURE_FOUNDRY"));
        assertEquals(5, AIAgentConnectorImportAction.defaultIntervalSeconds("N8N"));
    }

    /** Job Info lists a job's config to the browser: the service-account key and the saved state must not be in it. */
    @Test
    public void jobInfoShowsNoGcpKeyOrState() {
        Map<String, Object> config = new HashMap<>();
        config.put("GCP_SERVICE_ACCOUNT_KEY", SA_KEY);
        config.put("GCP_PROJECT_IDS", "prod-433206");
        config.put("GCP_LOCATIONS", "us-central1");
        config.put("DATA_INGESTION_SERVICE_URL", "https://x");
        config.put("AKTO_STATE", "{\"v\":2}");
        config.put("AKTO_JWT_TOKEN", "jwt");

        Map<String, Object> shown = AIAgentConnectorConfigMap.getPublicConfig("GCP_VERTEX_AI", config);

        assertEquals(3, shown.size());
        assertEquals("prod-433206", shown.get("GCP_PROJECT_IDS"));
        assertEquals("us-central1", shown.get("GCP_LOCATIONS"));
        assertFalse(shown.containsKey("GCP_SERVICE_ACCOUNT_KEY"));
        assertFalse(shown.containsKey("AKTO_STATE"));
        assertFalse(shown.containsKey("AKTO_JWT_TOKEN"));
        assertFalse(shown.values().stream().anyMatch(v -> String.valueOf(v).contains("private_key")));
    }

    @Test
    public void gcpServiceAccountKeyIsTheOnlyPrivateKey() {
        assertEquals(java.util.Collections.singleton("GCP_SERVICE_ACCOUNT_KEY"), AIAgentConnectorConfigMap.getPrivateKeys("GCP_VERTEX_AI"));
        assertFalse(AIAgentConnectorConfigMap.getPublicKeys("GCP_VERTEX_AI").contains("GCP_SERVICE_ACCOUNT_KEY"));
    }

    /** The binary parses the key as the Google client library would: the multi-line JSON must reach the config untouched. */
    @Test
    public void gcpServiceAccountKeyIsStoredVerbatim() {
        for (String key : new String[]{SA_KEY, SA_KEY.replace("\n", "\r\n"), SA_KEY.trim(), "  " + SA_KEY, "{\"type\":\"external_account\"}"}) {
            Map<String, String> config = new HashMap<>();
            assertTrue(AIAgentConnectorImportAction.applyGcpVertexAiConfig(config, key, "prod-433206", "us-central1"));
            assertEquals(key, config.get("GCP_SERVICE_ACCOUNT_KEY"));
        }
    }

    @Test
    public void gcpProjectsAndLocationsAreOptionalAndNormalised() {
        Map<String, String> config = new HashMap<>();
        assertTrue(AIAgentConnectorImportAction.applyGcpVertexAiConfig(config, SA_KEY, null, null));
        assertEquals("", config.get("GCP_PROJECT_IDS"));
        assertEquals("", config.get("GCP_LOCATIONS"));

        config.clear();
        assertTrue(AIAgentConnectorImportAction.applyGcpVertexAiConfig(config, SA_KEY, " prod-433206 ,  my-project ", "us-central1 , europe-west4"));
        assertEquals("prod-433206,my-project", config.get("GCP_PROJECT_IDS"));
        assertEquals("us-central1,europe-west4", config.get("GCP_LOCATIONS"));
    }

    @Test
    public void gcpConfigWithoutAUsableKeyOrWithBadNamesIsRejected() {
        for (String key : new String[]{null, "", "   ", "not json", "[\"a\"]", "\"a string\"", "{\"type\":", "{} trailing", "/home/me/key.json"}) {
            Map<String, String> config = new HashMap<>();
            assertFalse("key: " + key, AIAgentConnectorImportAction.applyGcpVertexAiConfig(config, key, "", ""));
            assertTrue(config.isEmpty());
        }
        for (String projects : new String[]{"a/b", "p1,,p2", "p1,", "bad project", "p?x=1", "-leading"}) {
            Map<String, String> config = new HashMap<>();
            assertFalse("projects: " + projects, AIAgentConnectorImportAction.applyGcpVertexAiConfig(config, SA_KEY, projects, ""));
            assertTrue(config.isEmpty());
        }
        Map<String, String> config = new HashMap<>();
        assertFalse(AIAgentConnectorImportAction.applyGcpVertexAiConfig(config, SA_KEY, "", "us central1"));
        assertTrue(config.isEmpty());
    }

    @Test
    public void datadogIsAnAiAgentConnectorImportedEveryFiveMinutes() {
        assertTrue(AIAgentConnectorUtils.isValidConnectorType("DATADOG"));
        assertEquals(AIAgentConnectorConstants.JOB_TYPE_AI_AGENT_CONNECTOR, AIAgentConnectorUtils.getJobTypeForConnector("DATADOG"));
        assertEquals(300, AIAgentConnectorImportAction.defaultIntervalSeconds("DATADOG"));
    }

    /** Job Info lists a job's config to the browser: the Datadog keys, the job token and the cursor must not be in it. */
    @Test
    public void jobInfoShowsNoDatadogKeyTokenOrCursor() {
        Map<String, Object> config = new HashMap<>();
        config.put("DATADOG_API_KEY", "k1");
        config.put("DATADOG_APP_KEY", "k2");
        config.put("DATADOG_SITE", "datadoghq.eu");
        config.put("DATADOG_ML_APP", "support-copilot");
        config.put("DATADOG_CURSOR_MS", "1800000000000");
        config.put("DATA_INGESTION_SERVICE_URL", "https://x");
        config.put("AKTO_JWT_TOKEN", "t");

        Map<String, Object> shown = AIAgentConnectorConfigMap.getPublicConfig("DATADOG", config);

        assertEquals(3, shown.size());
        assertEquals("datadoghq.eu", shown.get("DATADOG_SITE"));
        assertFalse(shown.containsKey("DATADOG_API_KEY"));
        assertFalse(shown.containsKey("DATADOG_APP_KEY"));
        assertFalse(shown.containsKey("AKTO_JWT_TOKEN"));
        assertTrue(AIAgentConnectorConfigMap.getPrivateKeys("DATADOG").containsAll(
                java.util.Arrays.asList("DATADOG_API_KEY", "DATADOG_APP_KEY", "AKTO_JWT_TOKEN")));
    }

    /** The import posts to http-proxy; New Relic keeps posting to ingestData from the same user-entered URL. */
    @Test
    public void httpProxyEndpointIsDerivedFromTheIngestionUrl() {
        assertEquals("https://di.example.com/api/http-proxy", AIAgentConnectorUtils.getHttpProxyEndpoint("https://di.example.com").toString());
        assertEquals("https://di.example.com/api/http-proxy", AIAgentConnectorUtils.getHttpProxyEndpoint("https://di.example.com/api/ingestData/").toString());
        assertEquals("https://di.example.com/p/api/http-proxy", AIAgentConnectorUtils.getHttpProxyEndpoint("https://di.example.com/p/api/http-proxy").toString());
        assertEquals("https://di.example.com/api/ingestData", AIAgentConnectorUtils.getDataIngestionEndpoint("https://di.example.com/api/http-proxy").toString());
        assertEquals("https://di.example.com/api/ingestData", AIAgentConnectorUtils.getDataIngestionEndpoint("https://di.example.com").toString());
        String withLogin = "https://" + "a" + ":" + "b" + "@di.example.com";
        for (String bad : new String[]{null, "", "not a url", withLogin, "https://di.example.com?x=1", "https://di.example.com#f"}) {
            assertEquals(bad, null, AIAgentConnectorUtils.getHttpProxyEndpoint(bad));
        }
    }

    /** Datadog traces are imported after the fact, so they are tagged observe mode and can never be blocked. */
    @Test
    public void datadogIsAnObserveModeConnector() {
        assertTrue(AIAgentConnectorConstants.OBSERVE_MODE_CONNECTORS.contains("datadog"));
    }
}
