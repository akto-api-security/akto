package com.akto.data_actor;

import com.akto.MongoBasedTest;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dao.context.Context;
import com.akto.dto.monitoring.ModuleInfo;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import java.util.HashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class TestModuleEnvOverrides extends MongoBasedTest {

    private static final ModuleInfo.ModuleType SHIELD = ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD;

    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        ModuleInfoDao.instance.getMCollection().deleteMany(new BasicDBObject());
    }

    // The agent's heartbeat: env is its local snapshot (installer defaults after a reinstall).
    private static void heartbeat(String moduleId, Map<String, Object> env) {
        ModuleInfo moduleInfo = new ModuleInfo();
        moduleInfo.setId(moduleId);
        moduleInfo.setName("device-" + moduleId);
        moduleInfo.setModuleType(SHIELD);
        moduleInfo.setLastHeartbeatReceived(Context.now());
        Map<String, Object> additionalData = new HashMap<>();
        additionalData.put("username", "user");
        if (env != null) {
            additionalData.put("env", env);
        }
        moduleInfo.setAdditionalData(additionalData);
        DbLayer.updateModuleInfo(moduleInfo);
    }

    // What the dashboard writes when an admin changes a value (ModuleInfoAction.buildEnvUpdates).
    private static void dashboardSet(String moduleId, String key, String value) {
        ModuleInfoDao.instance.updateOne(Filters.eq(ModuleInfoDao.ID, moduleId), Updates.combine(
                Updates.set(ModuleInfo.ADDITIONAL_DATA + ".env." + key, value),
                Updates.set(ModuleInfo.ADDITIONAL_DATA + "." + DbLayer.ENV_OVERRIDES + "." + key, value),
                Updates.set(ModuleInfo._REBOOT, true)));
    }

    private static Map<String, Object> env(String... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    public void returnsOnlyDashboardSetValues() {
        heartbeat("m-1", env("ENABLE_PROMPT_HOOKS_CLAUDE", "true", "ENABLE_SYSTEM_PROXY", "false",
                "AKTO_API_TOKEN", "device-token"));
        dashboardSet("m-1", "ENABLE_PROMPT_HOOKS_CLAUDE", "false");

        Map<String, String> got = DbLayer.fetchModuleEnvOverrides(SHIELD, "m-1");
        assertEquals(1, got.size());
        assertEquals("false", got.get("ENABLE_PROMPT_HOOKS_CLAUDE"));
        assertFalse("device-reported values must not be returned", got.containsKey("ENABLE_SYSTEM_PROXY"));
        assertFalse(got.containsKey("AKTO_API_TOKEN"));
    }

    @Test
    public void overridesSurviveTheReinstallSeedAndLaterHeartbeats() {
        heartbeat("m-2", env("ENABLE_PROMPT_HOOKS_CODEX", "true"));
        dashboardSet("m-2", "ENABLE_PROMPT_HOOKS_CODEX", "false");
        // reinstall: the new agent seeds its defaults, then heartbeats without env
        heartbeat("m-2", env("ENABLE_PROMPT_HOOKS_CODEX", "true"));
        heartbeat("m-2", null);

        assertEquals("false", DbLayer.fetchModuleEnvOverrides(SHIELD, "m-2").get("ENABLE_PROMPT_HOOKS_CODEX"));
        ModuleInfo stored = ModuleInfoDao.instance.findOne(Filters.eq(ModuleInfoDao.ID, "m-2"));
        @SuppressWarnings("unchecked")
        Map<String, Object> storedEnv = (Map<String, Object>) stored.getAdditionalData().get("env");
        assertEquals("seed still overwrites env (unchanged behaviour)", "true", storedEnv.get("ENABLE_PROMPT_HOOKS_CODEX"));
    }

    @Test
    public void readOnlyLeavesPendingRebootAlone() {
        heartbeat("m-3", env("ENABLE_SYSTEM_PROXY", "false"));
        dashboardSet("m-3", "ENABLE_SYSTEM_PROXY", "true");

        DbLayer.fetchModuleEnvOverrides(SHIELD, "m-3");

        ModuleInfo stored = ModuleInfoDao.instance.findOne(Filters.eq(ModuleInfoDao.ID, "m-3"));
        assertTrue("pending push must still be delivered by fetchAndUpdateModuleForReboot", stored.isReboot());
        assertEquals(1, DbLayer.fetchAndUpdateModuleForReboot(SHIELD, null, "m-3").size());
    }

    @Test
    public void emptyWhenNothingToReturn() {
        heartbeat("m-4", env("ENABLE_SYSTEM_PROXY", "false"));
        assertTrue("never changed on the dashboard", DbLayer.fetchModuleEnvOverrides(SHIELD, "m-4").isEmpty());
        assertTrue("unknown device", DbLayer.fetchModuleEnvOverrides(SHIELD, "missing").isEmpty());
        assertTrue("no id", DbLayer.fetchModuleEnvOverrides(SHIELD, "").isEmpty());
        assertTrue("no id", DbLayer.fetchModuleEnvOverrides(SHIELD, null).isEmpty());

        dashboardSet("m-4", "ENABLE_SYSTEM_PROXY", "true");
        assertTrue("other module types", DbLayer.fetchModuleEnvOverrides(ModuleInfo.ModuleType.THREAT_DETECTION, "m-4").isEmpty());
        assertTrue("no type", DbLayer.fetchModuleEnvOverrides(null, "m-4").isEmpty());
    }

    @Test
    public void nonStringValuesComeBackAsStrings() {
        heartbeat("m-5", null);
        ModuleInfoDao.instance.updateOne(Filters.eq(ModuleInfoDao.ID, "m-5"), Updates.combine(
                Updates.set(ModuleInfo.ADDITIONAL_DATA + "." + DbLayer.ENV_OVERRIDES + ".ENABLE_WSL", false),
                Updates.set(ModuleInfo.ADDITIONAL_DATA + "." + DbLayer.ENV_OVERRIDES + ".NULL_ONE", null)));

        Map<String, String> got = DbLayer.fetchModuleEnvOverrides(SHIELD, "m-5");
        assertEquals("false", got.get("ENABLE_WSL"));
        assertFalse(got.containsKey("NULL_ONE"));
    }
}
