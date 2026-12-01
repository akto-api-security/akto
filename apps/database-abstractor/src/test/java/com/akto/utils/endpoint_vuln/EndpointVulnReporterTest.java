package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.Before;
import org.junit.Test;

import com.akto.action.DbAction;
import com.akto.dao.context.Context;
import com.akto.data_actor.DbLayer;
import com.akto.dao.monitoring.InstalledAppVulnerabilityDao;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.monitoring.InstalledAppVulnerability;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.monitoring.ModuleInfo.ModuleType;
import com.akto.utils.MongoBasedTest;
import com.akto.utils.endpoint_vuln.EndpointVulnReporter.DeviceApps;
import com.akto.utils.endpoint_vuln.EndpointVulnReporter.Stats;
import com.mongodb.client.model.Filters;

public class EndpointVulnReporterTest extends MongoBasedTest {

    // the reporter with its two calls to the threat backend recorded instead of sent
    private static class FakeReporter extends EndpointVulnReporter {
        final List<Map<String, Object>> emitted = new ArrayList<>();
        final List<String> resolved = new ArrayList<>(); // "actor|endpoint"
        boolean failSends;

        FakeReporter() {
            super(new DeviceStateStore(), "abc");
        }

        @Override
        void emit(Map<String, Object> event) {
            if (failSends) throw new RuntimeException("HTTP 500");
            emitted.add(event);
        }

        @Override
        void resolve(String actor, String endpoint) {
            if (failSends) throw new RuntimeException("HTTP 500");
            resolved.add(actor + "|" + endpoint);
        }
    }

    private FakeReporter reporter;

    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        InstalledAppVulnerabilityDao.instance.getMCollection().drop();
        ModuleInfoDao.instance.getMCollection().drop();
        for (String id : new String[]{"d1", "d2"}) deviceModule(id);
        reporter = new FakeReporter();
        flag("Google Chrome#15.0", true, "CVE-1", "CVE-2");
        flag("Google Chrome#16.0", false);
        flag("Slack#4.1", false);
        flag("Python 3.12.8 (64-bit)#3.12.8150.0", true, "CVE-9");
    }

    // a document as the vulnerability checker leaves it: misconfiguredApp is the "vulnerable" flag
    private static void flag(String key, boolean vulnerable, String... cveIds) {
        InstalledAppVulnerabilityDao.instance.getMCollection().insertOne(new InstalledAppVulnerability(key, vulnerable, Arrays.asList(cveIds), 1));
    }

    private static DeviceApps device(String id, String label, String actor, String... nameVersion) {
        List<Map<String, Object>> apps = new ArrayList<>();
        for (int i = 0; i < nameVersion.length; i += 2) {
            Map<String, Object> app = new HashMap<>();
            app.put("name", nameVersion[i]);
            app.put("version", nameVersion[i + 1]);
            apps.add(app);
        }
        return new DeviceApps(ACCOUNT_ID, id, label, actor, apps);
    }

    private Stats run(DeviceApps device, boolean dryRun) throws Exception {
        return reporter.process(device, dryRun);
    }

    // the module_info document a heartbeat has already created for the device
    private static void deviceModule(String id) {
        ModuleInfo module = new ModuleInfo();
        module.setId(id);
        module.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        ModuleInfoDao.instance.getMCollection().insertOne(module);
    }

    // what was last reported for the device, as stored at the top level of its module_info document
    private static Document state(String id) {
        Document module = ModuleInfoDao.instance.getMCollection().withDocumentClass(Document.class).find(Filters.eq("_id", id)).first();
        return module == null ? null : module.get(DeviceStateStore.STATE_FIELD, Document.class);
    }

    // a device that has already been reported on; the heartbeat that V2 and bulk would send for it next, with its additionalData replaced
    private ModuleInfo reportedDeviceAndItsNextHeartbeat() throws Exception {
        ModuleInfo module = new ModuleInfo();
        module.setId("hb-dev");
        module.setName("hb-device");
        module.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        module.setLastHeartbeatReceived(Context.now());
        ModuleInfoDao.instance.getMCollection().insertOne(module);
        reporter.process(device("hb-dev", "dev-hb", "alice@x.com", "Google Chrome", "15.0"), false);

        ModuleInfo heartbeat = new ModuleInfo();
        heartbeat.setId("hb-dev");
        heartbeat.setName("hb-device");
        heartbeat.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        heartbeat.setLastHeartbeatReceived(Context.now());
        heartbeat.setAdditionalData(new HashMap<>(Collections.singletonMap("username", "alice@x.com")));
        return heartbeat;
    }

    @Test
    public void anAppListWithVulnerableAppsRaisesOneEventWithTheRightShape() throws Exception {
        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Slack", "4.1"), false);

        assertEquals(1, stats.emitted);
        Map<String, Object> event = reporter.emitted.get(0);
        assertEquals("VulnerableInstalledApps", event.get("filterId"));
        assertEquals("/vulnerable-apps/dev-1", event.get("latestApiEndpoint"));
        assertEquals("dev-1.endpoint.installed-apps", event.get("host"));
        assertEquals("alice@x.com", event.get("actor"));
        assertEquals("ENDPOINT", event.get("contextSource"));
        assertEquals("MEDIUM", event.get("severity"));
        assertEquals("Google Chrome 15.0 (2 CVEs)", event.get("evidenceLine"));
        assertTrue(((String) event.get("latestApiPayload")).contains("CVE-1"));
        assertTrue(state("d1").getBoolean("vulnerable"));
    }

    @Test
    public void theStoredStateSurvivesTheDevicesNextHeartbeats() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        ModuleInfo heartbeat = new ModuleInfo();
        heartbeat.setId("d1");
        heartbeat.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        heartbeat.setLastHeartbeatReceived(Context.now());
        heartbeat.setAdditionalData(new HashMap<>(Collections.singletonMap("username", "alice@x.com")));
        DbLayer.updateModuleInfo(heartbeat);

        assertTrue(state("d1").getBoolean("vulnerable"));
        assertEquals("alice@x.com", state("d1").getString("actor"));
    }

    @Test
    public void theStoredStateSurvivesTheV2HeartbeatThatReplacesAdditionalData() throws Exception {
        ModuleInfo heartbeat = reportedDeviceAndItsNextHeartbeat();

        DbLayer.updateModuleInfoForHeartbeatV2(heartbeat);

        assertTrue(state("hb-dev").getBoolean("vulnerable"));
    }

    @Test
    public void theStoredStateSurvivesTheBulkHeartbeatThatReplacesAdditionalData() throws Exception {
        ModuleInfo heartbeat = reportedDeviceAndItsNextHeartbeat();

        DbLayer.bulkUpdateModuleInfo(Collections.singletonList(heartbeat));

        assertTrue(state("hb-dev").getBoolean("vulnerable"));
    }

    @Test
    public void aDeviceIsLookedAtOncePerIntervalHoweverOftenItBeats() {
        assertFalse(EndpointVulnReporter.tooSoon("throttle-1", 1000));
        assertTrue(EndpointVulnReporter.tooSoon("throttle-1", 1299));
        assertFalse(EndpointVulnReporter.tooSoon("throttle-1", 1300));
        assertFalse(EndpointVulnReporter.tooSoon("throttle-2", 1001));
    }

    @Test
    public void throttleEntriesOlderThanTheIntervalAreDroppedAsNewOnesComeIn() {
        EndpointVulnReporter.tooSoon("trim-old", 5000);

        EndpointVulnReporter.tooSoon("trim-new", 5400);

        assertFalse(EndpointVulnReporter.LAST_SUBMITTED.containsKey("trim-old"));
        assertTrue(EndpointVulnReporter.LAST_SUBMITTED.containsKey("trim-new"));
    }

    @Test
    public void aBulkHeartbeatWithNoListStillSucceeds() {
        DbAction action = new DbAction();

        action.setModuleInfoList(null);
        assertEquals("SUCCESS", action.bulkUpdateModuleInfo());

        action.setModuleInfoList(new ArrayList<>());
        assertEquals("SUCCESS", action.bulkUpdateModuleInfo());
    }

    @Test
    public void aCleanDeviceRaisesNothing() throws Exception {
        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "16.0", "Slack", "4.1"), false);

        assertEquals(0, stats.emitted);
        assertTrue(reporter.emitted.isEmpty());
        assertNull(state("d1"));
    }

    @Test
    public void anUnchangedDeviceIsNotReportedAgain() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats second = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(1, second.unchanged);
        assertEquals(1, reporter.emitted.size());
    }

    @Test
    public void everyDeviceWithTheSameVulnerableAppGetsItsOwnEvent() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);
        run(device("d2", "dev-2", "bob@x.com", "Google Chrome", "15.0"), false);

        assertEquals(2, reporter.emitted.size());
        assertEquals("/vulnerable-apps/dev-2", reporter.emitted.get(1).get("latestApiEndpoint"));
    }

    @Test
    public void upgradingTheVulnerableAppResolvesTheEvent() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "16.0"), false);

        assertEquals(1, stats.resolved);
        assertEquals(Collections.singletonList("alice@x.com|/vulnerable-apps/dev-1"), reporter.resolved);
        assertFalse(state("d1").getBoolean("vulnerable"));
    }

    @Test
    public void aChangedVulnerabilitySetUpdatesTheSameEventInsteadOfResolving() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(1, stats.emitted);
        assertEquals(0, stats.resolved);
        assertEquals(2, reporter.emitted.size());
    }

    @Test
    public void anAppWithNoDocumentIsNotVulnerableSoUpgradingToAnUncheckedVersionResolves() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "99.0"), false);

        assertEquals(1, stats.resolved);
    }

    @Test
    public void aDocumentNotFlaggedVulnerableIsIgnoredEvenWithIds() throws Exception {
        flag("Foo#1.0", false, "CVE-5");

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Foo", "1.0"), false);

        assertEquals(0, stats.emitted);
    }

    @Test
    public void anEmptyAppListNeverClosesAnEvent() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        run(device("d1", "dev-1", "alice@x.com"), false);

        assertTrue(reporter.resolved.isEmpty());
        assertTrue(state("d1").getBoolean("vulnerable"));
    }

    @Test
    public void aNewUserClosesThePreviousUsersEventAndOpensOne() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        run(device("d1", "dev-1", "bob@x.com", "Google Chrome", "15.0"), false);

        assertEquals(Collections.singletonList("alice@x.com|/vulnerable-apps/dev-1"), reporter.resolved);
        assertEquals("bob@x.com", reporter.emitted.get(1).get("actor"));
        assertEquals("bob@x.com", state("d1").getString("actor"));
    }

    @Test
    public void dryRunSendsAndStoresNothing() throws Exception {
        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), true);

        assertEquals(1, stats.wouldEmit);
        assertTrue(reporter.emitted.isEmpty());
        assertNull(state("d1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anAppListedTwiceCountsOnceAndEscapedNamesMatchTheirKey() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Goo\\u0067le Chrome", "15.0", "Google Chrome", "15.0"), false);

        Map<String, Object> metadata = (Map<String, Object>) reporter.emitted.get(0).get("metadata");
        assertEquals("1 installed app(s) with 2 known CVE(s)", metadata.get("reason"));
    }

    @Test
    public void captureIsNullUnlessItIsAnAppListHeartbeatOfAnEnabledAccount() {
        Map<String, Object> additionalData = new HashMap<>();
        additionalData.put("installedApps", Collections.singletonList(new HashMap<String, Object>()));
        ModuleInfo module = new ModuleInfo();
        module.setId("d1");
        module.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        module.setAdditionalData(additionalData);
        assertNull(EndpointVulnReporter.captureDeviceApps(module)); // ENDPOINT_VULN_APPS_ACCOUNTS is not set: off by default

        module.setModuleType(ModuleType.MINI_RUNTIME);
        assertNull(EndpointVulnReporter.captureDeviceApps(module));
        module.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        module.setAdditionalData(new HashMap<>());
        assertNull(EndpointVulnReporter.captureDeviceApps(module));
        assertNull(EndpointVulnReporter.captureDeviceApps(null));
    }

    @Test
    public void aFailedSendLeavesTheStateUnsavedSoTheDeviceRetriesOnItsNextHeartbeat() throws Exception {
        reporter.failSends = true;
        try {
            run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);
            fail("a failed send must not be treated as delivered");
        } catch (RuntimeException expected) {
            assertNull(state("d1"));
        }

        reporter.failSends = false;
        assertEquals(1, run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false).emitted);
        assertTrue(state("d1").getBoolean("vulnerable"));
    }

    @Test
    public void resolveMarksTheDevicesEventFixedByActorEndpointAndFilter() {
        String body = EndpointVulnReporter.resolveBody("alice@x.com", "/vulnerable-apps/dev-1");

        assertTrue(body, body.contains("\"actors\":[\"alice@x.com\"]"));
        assertTrue(body, body.contains("\"urls\":[\"/vulnerable-apps/dev-1\"]"));
        assertTrue(body, body.contains("\"latestAttack\":[\"VulnerableInstalledApps\"]"));
        assertTrue(body, body.contains("\"status\":\"FIXED\""));
        assertTrue(body, body.contains("\"updatedBy\":\"Akto vulnerability scan\""));
    }

    @Test
    public void enabledAccountsAndDashboardUrl() {
        assertTrue(EndpointVulnReporter.enabled(7, "*"));
        assertTrue(EndpointVulnReporter.enabled(7, "1, 7 ,9"));
        assertFalse(EndpointVulnReporter.enabled(7, "1,9"));
        assertFalse(EndpointVulnReporter.enabled(7, ""));
        assertFalse(EndpointVulnReporter.enabled(7, null));
        assertEquals("https://tbs.akto.io/api/dashboard", EndpointVulnReporter.dashboardBase("https://tbs.akto.io/api/threat_detection/record_malicious_event"));
    }
}
