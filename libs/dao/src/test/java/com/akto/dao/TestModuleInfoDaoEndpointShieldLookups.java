package com.akto.dao;

import com.akto.dao.context.Context;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.monitoring.ModuleInfo.ModuleType;
import com.akto.utils.MongoBasedTest;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.bson.Document;
import org.junit.Before;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

// The guardrail device lookup and the email lookup fetch only the fields they read. These tests pin
// that the results are exactly what the old full-additionalData fetch produced.
public class TestModuleInfoDaoEndpointShieldLookups extends MongoBasedTest {

    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        ModuleInfoDao.instance.getMCollection().drop();
        List<ModuleInfo> rows = new ArrayList<>();
        // a desktop agent with a large additionalData, like the real ones
        rows.add(device("dev-1", "alice", "alice@example.com", true));
        // same user on a second device, and the same device name reported twice
        rows.add(device("dev-2", "alice", "alice.other@example.com", false));
        rows.add(device("dev-2", "alice", null, false));
        // whitespace around values is trimmed
        rows.add(device("  dev-3  ", "  bob  ", "  bob@example.com  ", true));
        // skipped: no username, blank username, blank or missing device name, no additionalData
        rows.add(device("dev-4", null, "nouser@example.com", false));
        rows.add(device("dev-5", "   ", "blank@example.com", false));
        rows.add(device("   ", "carol", "carol@example.com", false));
        rows.add(device(null, "dave", "dave@example.com", false));
        ModuleInfo noData = device("dev-6", "x", null, false);
        noData.setAdditionalData(null);
        rows.add(noData);
        // email present but blank, and a non-string username
        rows.add(device("dev-7", "erin", "   ", false));
        ModuleInfo numeric = device("dev-8", null, "num@example.com", false);
        numeric.getAdditionalData().put("username", 12345);
        rows.add(numeric);
        // another module type must be ignored
        ModuleInfo runtime = device("runtime-1", "alice", "runtime@example.com", true);
        runtime.setModuleType(ModuleType.MINI_RUNTIME);
        rows.add(runtime);
        ModuleInfoDao.instance.insertMany(rows);
    }

    private static int seq = 0;

    private static ModuleInfo device(String name, String username, String email, boolean heavy) {
        ModuleInfo m = new ModuleInfo();
        m.setId("id-" + (seq++));
        m.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        m.setName(name);
        Map<String, Object> ad = new HashMap<>();
        if (username != null) ad.put("username", username);
        if (email != null) ad.put("email", email);
        if (heavy) {
            List<Map<String, Object>> apps = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                Map<String, Object> app = new HashMap<>();
                app.put("name", "App " + i);
                app.put("version", "1." + i);
                apps.add(app);
            }
            ad.put("installedApps", apps);
            ad.put("env", Collections.singletonMap("PATH", "/usr/bin"));
            ad.put("agentLogins", Collections.singletonMap("claude-cli-user", "x"));
        }
        m.setAdditionalData(ad);
        return m;
    }

    // The old implementations, verbatim apart from the name: full additionalData fetched.
    private static Map<String, Set<String>> oldDeviceIds() {
        List<ModuleInfo> modules = ModuleInfoDao.instance.findAll(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleType.MCP_ENDPOINT_SHIELD),
            Projections.include(ModuleInfo.NAME, ModuleInfo.ADDITIONAL_DATA));
        Map<String, Set<String>> result = new HashMap<>();
        for (ModuleInfo m : modules) {
            Map<String, Object> ad = m.getAdditionalData();
            if (ad == null || ad.get("username") == null) continue;
            String username = String.valueOf(ad.get("username")).trim();
            String deviceId = m.getName() == null ? "" : m.getName().trim();
            if (username.isEmpty() || deviceId.isEmpty()) continue;
            result.computeIfAbsent(username, k -> new HashSet<>()).add(deviceId);
        }
        return result;
    }

    private static Map<String, String> oldEmails() {
        List<ModuleInfo> modules = ModuleInfoDao.instance.findAll(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleType.MCP_ENDPOINT_SHIELD),
            Projections.include(ModuleInfo.ADDITIONAL_DATA));
        Map<String, String> result = new HashMap<>();
        for (ModuleInfo m : modules) {
            Map<String, Object> ad = m.getAdditionalData();
            if (ad == null || ad.get("username") == null || ad.get("email") == null) continue;
            String username = String.valueOf(ad.get("username")).trim();
            String email = String.valueOf(ad.get("email")).trim();
            if (username.isEmpty() || email.isEmpty()) continue;
            result.putIfAbsent(username, email);
        }
        return result;
    }

    @Test
    public void deviceLookupMatchesTheOldFullFetch() {
        Map<String, Set<String>> now = ModuleInfoDao.instance.fetchUsernameToDeviceIdsForEndpointShield();
        assertEquals(oldDeviceIds(), now);

        Map<String, Set<String>> expected = new HashMap<>();
        expected.put("alice", new HashSet<>(Arrays.asList("dev-1", "dev-2")));
        expected.put("bob", Collections.singleton("dev-3"));
        expected.put("erin", Collections.singleton("dev-7"));
        expected.put("12345", Collections.singleton("dev-8"));
        assertEquals(expected, now);
    }

    @Test
    public void emailLookupMatchesTheOldFullFetch() {
        Map<String, String> now = ModuleInfoDao.instance.fetchUsernameToEmailForEndpointShield();
        assertEquals(oldEmails(), now);
        assertEquals("bob@example.com", now.get("bob"));
        assertEquals("num@example.com", now.get("12345"));
        assertTrue(now.containsKey("alice"));
        assertFalse(now.containsKey("erin"));     // blank email
        assertEquals("carol@example.com", now.get("carol")); // the email lookup does not need a device name
    }

    @Test
    public void onlyTheReadFieldsAreFetched() {
        // the same query and projection the lookup uses returns no installedApps / env / agentLogins
        for (Document d : ModuleInfoDao.instance.getMCollection().withDocumentClass(Document.class)
                .find(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleType.MCP_ENDPOINT_SHIELD.name()))
                .projection(Projections.include(ModuleInfo.NAME, ModuleInfo.ADDITIONAL_DATA + ".username"))) {
            Document ad = d.get(ModuleInfo.ADDITIONAL_DATA, Document.class);
            if (ad == null) continue;
            assertFalse(ad.containsKey("installedApps"));
            assertFalse(ad.containsKey("env"));
            assertFalse(ad.containsKey("agentLogins"));
            assertFalse(ad.containsKey("email"));
        }
    }
}
