package com.akto.action.settings;

import com.akto.MongoBasedTest;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dao.context.Context;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.monitoring.ModuleInfoConstants;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class TestModuleInfoEnvOverrides extends MongoBasedTest {

    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        ModuleInfoDao.instance.getMCollection().deleteMany(new BasicDBObject());
    }

    private static void device(String id, Map<String, Object> env) {
        ModuleInfo m = new ModuleInfo();
        m.setId(id);
        m.setName("device-" + id);
        m.setModuleType(ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD);
        Map<String, Object> additionalData = new HashMap<>();
        additionalData.put("env", env);
        m.setAdditionalData(additionalData);
        ModuleInfoDao.instance.insertOne(m);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> sub(String id, String key) {
        ModuleInfo m = ModuleInfoDao.instance.findOne(Filters.eq(ModuleInfoDao.ID, id));
        return (Map<String, Object>) m.getAdditionalData().get(key);
    }

    private static Map<String, String> envData(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    public void recordsOnlyRestorableKeysTheAdminSet() {
        Map<String, Object> env = new HashMap<>();
        env.put("ENABLE_SYSTEM_PROXY", "false");
        env.put("ENABLE_PROMPT_HOOKS_CLAUDE", "true");
        device("d-1", env);

        ModuleInfoAction action = new ModuleInfoAction();
        action.setModuleId("d-1");
        action.setEnvData(envData(
                "ENABLE_PROMPT_HOOKS_CLAUDE", "false",
                "ENABLE_AUTO_UPDATE", "true",
                "AKTO_API_TOKEN", "new-token",
                "DATABASE_ABSTRACTOR_SERVICE_URL", "https://abs.example",
                "AKTO_API_BASE_URL", "https://api.example",
                "UPDATE_TO_LATEST_VERSION", "true",
                "NOT_AN_ALLOWED_KEY", "x"));
        assertEquals("SUCCESS", action.updateModuleEnvAndReboot());

        Map<String, Object> overrides = sub("d-1", ModuleInfoConstants.ENV_OVERRIDES_KEY);
        assertEquals(2, overrides.size());
        assertEquals("false", overrides.get("ENABLE_PROMPT_HOOKS_CLAUDE"));
        assertEquals("true", overrides.get("ENABLE_AUTO_UPDATE"));

        // existing behaviour unchanged: allowed keys still go to env and the device is flagged
        Map<String, Object> storedEnv = sub("d-1", "env");
        assertEquals("false", storedEnv.get("ENABLE_PROMPT_HOOKS_CLAUDE"));
        assertEquals("new-token", storedEnv.get("AKTO_API_TOKEN"));
        assertEquals("true", storedEnv.get("UPDATE_TO_LATEST_VERSION"));
        assertEquals("false", storedEnv.get("ENABLE_SYSTEM_PROXY"));
        assertFalse(storedEnv.containsKey("NOT_AN_ALLOWED_KEY"));
        assertTrue(ModuleInfoDao.instance.findOne(Filters.eq(ModuleInfoDao.ID, "d-1")).isReboot());
    }

    @Test
    public void laterChangeReplacesTheRecordedValue() {
        device("d-2", new HashMap<>());
        ModuleInfoAction action = new ModuleInfoAction();
        action.setModuleId("d-2");
        action.setEnvData(envData("ENABLE_WSL", "false"));
        action.updateModuleEnvAndReboot();
        action.setEnvData(envData("ENABLE_WSL", "true"));
        action.updateModuleEnvAndReboot();

        assertEquals("true", sub("d-2", ModuleInfoConstants.ENV_OVERRIDES_KEY).get("ENABLE_WSL"));
    }

    @Test
    public void bulkUpdateRecordsOverridesForEveryDevice() {
        device("d-3", new HashMap<>());
        device("d-4", new HashMap<>());
        ModuleInfoAction action = new ModuleInfoAction();
        action.setModuleIds(Arrays.asList("d-3", "d-4"));
        action.setEnvData(envData("ENABLE_SYSTEM_PROXY", "true"));
        assertEquals("SUCCESS", action.bulkUpdateModuleEnvAndReboot());

        assertEquals("true", sub("d-3", ModuleInfoConstants.ENV_OVERRIDES_KEY).get("ENABLE_SYSTEM_PROXY"));
        assertEquals("true", sub("d-4", ModuleInfoConstants.ENV_OVERRIDES_KEY).get("ENABLE_SYSTEM_PROXY"));
    }

    @Test
    public void redactedTokenPlaceholderIsNeverRecorded() {
        device("d-5", new HashMap<>());
        ModuleInfoAction action = new ModuleInfoAction();
        action.setModuleId("d-5");
        action.setEnvData(envData("AKTO_API_TOKEN", ModuleInfoConstants.REDACTED_PLACEHOLDER, "ENABLE_SYSTEM_PROXY", "false"));
        action.updateModuleEnvAndReboot();

        Map<String, Object> overrides = sub("d-5", ModuleInfoConstants.ENV_OVERRIDES_KEY);
        assertEquals(1, overrides.size());
        assertEquals("false", overrides.get("ENABLE_SYSTEM_PROXY"));
    }

    @Test
    public void restorableKeyRules() {
        assertTrue(ModuleInfoConstants.isRestorableEndpointShieldEnvKey("ENABLE_PROMPT_HOOKS_CODEX"));
        for (String tool : Arrays.asList("CLAUDE", "CURSOR", "GEMINI", "CODEX", "GITHUB_CLI", "VSCODE_COPILOT", "KIRO_CLI", "OPENCODE", "PI")) {
            assertTrue(tool, ModuleInfoConstants.isRestorableEndpointShieldEnvKey("ENABLE_PROMPT_HOOKS_" + tool));
            assertTrue(tool, ModuleInfoConstants.isRestorableEndpointShieldEnvKey("ENABLE_MCP_HOOKS_" + tool));
        }
        assertTrue(ModuleInfoConstants.isRestorableEndpointShieldEnvKey("ENABLE_WSL"));
        assertFalse(ModuleInfoConstants.isRestorableEndpointShieldEnvKey("AKTO_API_TOKEN"));
        assertFalse(ModuleInfoConstants.isRestorableEndpointShieldEnvKey("AKTO_API_BASE_URL"));
        assertFalse(ModuleInfoConstants.isRestorableEndpointShieldEnvKey("DATABASE_ABSTRACTOR_SERVICE_URL"));
        assertFalse(ModuleInfoConstants.isRestorableEndpointShieldEnvKey("UPDATE_TO_LATEST_VERSION"));
        assertFalse("traffic collector key", ModuleInfoConstants.isRestorableEndpointShieldEnvKey("AKTO_LOG_LEVEL"));
        assertFalse(ModuleInfoConstants.isRestorableEndpointShieldEnvKey(null));
    }

    @Test
    public void persistsDescriptionOnlyForSelectedShieldAgentWithoutReboot() {
        device("first", new HashMap<>());
        device("other", new HashMap<>());
        ModuleInfoAction action = new ModuleInfoAction();
        action.setModuleId("first");
        action.setAgentDescription("  QA device  ");
        assertEquals("SUCCESS", action.updateEndpointShieldDescription());
        assertEquals("SUCCESS", action.fetchEndpointShieldAgents());
        assertEquals(2, action.getModuleInfos().size());
        for (ModuleInfo agent : action.getModuleInfos()) {
            assertEquals("first".equals(agent.getId()) ? "QA device" : null, agent.getAgentDescription());
            assertFalse(agent.isReboot());
        }
        action.setAgentDescription(String.join("", java.util.Collections.nCopies(65, "a")));
        assertEquals("ERROR", action.updateEndpointShieldDescription());
        assertEquals("QA device", ModuleInfoDao.instance.findOne(Filters.eq(ModuleInfoDao.ID, "first")).getAgentDescription());
        action.setAgentDescription("");
        assertEquals("SUCCESS", action.updateEndpointShieldDescription());
        assertNull(ModuleInfoDao.instance.findOne(Filters.eq(ModuleInfoDao.ID, "first")).getAgentDescription());
        action.setModuleId("missing");
        assertEquals("ERROR", action.updateEndpointShieldDescription());
    }
}
