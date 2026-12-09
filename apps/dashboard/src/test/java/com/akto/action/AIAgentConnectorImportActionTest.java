package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.akto.jobs.executors.AIAgentConnectorConfigMap;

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
}
