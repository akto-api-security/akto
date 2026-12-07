package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;

import com.akto.action.DbAction;
import com.akto.dao.context.Context;
import com.akto.data_actor.DbLayer;
import com.akto.dao.monitoring.EndpointVulnStateDao;
import com.akto.dao.monitoring.InstalledAppVulnerabilityDao;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.monitoring.EndpointVulnState;
import com.akto.dto.monitoring.CveFinding;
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
        final List<String> asked = new ArrayList<>(); // "name#version" of the apps whose CVEs were asked for
        // the names that count as AI apps; null means every app does
        java.util.Set<String> aiNames;
        // true uses the real AI app list instead of aiNames
        boolean realAiFilter;
        boolean failSends, failResolves;

        FakeReporter() {
            super(new DeviceStateStore(), "abc");
        }

        @Override
        List<String[]> aiApps(java.util.Collection<String[]> apps) {
            if (realAiFilter) return super.aiApps(apps);
            List<String[]> ai = new ArrayList<>();
            for (String[] app : apps) if (aiNames == null || aiNames.contains(app[0])) ai.add(app);
            return ai;
        }

        @Override
        void requestChecks(int accountId, List<String[]> unchecked) {
            for (String[] app : unchecked) asked.add(app[0] + "#" + app[1]);
        }

        @Override
        void emit(Map<String, Object> event) {
            if (failSends) throw new RuntimeException("HTTP 500");
            emitted.add(event);
        }

        @Override
        void resolve(String actor, String endpoint) {
            if (failSends || failResolves) throw new RuntimeException("HTTP 500");
            resolved.add(actor + "|" + endpoint);
        }
    }

    private FakeReporter reporter;

    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        InstalledAppVulnerabilityDao.instance.getMCollection().drop();
        ModuleInfoDao.instance.getMCollection().drop();
        EndpointVulnStateDao.instance.getMCollection().drop();
        for (String id : new String[]{"d1", "d2"}) deviceModule(id);
        reporter = new FakeReporter();
        flag("Google Chrome#15.0", true, "CVE-1", "CVE-2");
        flag("Google Chrome#16.0", false);
        flag("Slack#4.1", false);
        flag("Python 3.12.8 (64-bit)#3.12.8150.0", true, "CVE-9");
    }

    // a document as the vulnerability checker leaves it: misconfiguredApp is the "vulnerable" flag
    private static void flag(String key, boolean vulnerable, String... cveIds) {
        InstalledAppVulnerabilityDao.instance.getMCollection().insertOne(new InstalledAppVulnerability(key, vulnerable, Arrays.asList(cveIds), Context.now()));
    }

    // a vulnerable verdict whose CVEs are written "ID:SEVERITY:SCORE"
    private static void flagRated(String key, String... rated) {
        List<String> ids = new ArrayList<>();
        List<CveFinding> findings = new ArrayList<>();
        for (String entry : rated) {
            String[] parts = entry.split(":");
            ids.add(parts[0]);
            findings.add(new CveFinding(parts[0], parts[1], Double.parseDouble(parts[2])));
        }
        InstalledAppVulnerability verdict = new InstalledAppVulnerability(key, true, ids, Context.now());
        verdict.setVulnerabilities(findings);
        InstalledAppVulnerabilityDao.instance.getMCollection().insertOne(verdict);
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

    private Stats run(DeviceApps device, boolean eventsBlocked) throws Exception {
        return reporter.process(device, eventsBlocked);
    }

    // the module_info document a heartbeat has already created for the device
    private static void deviceModule(String id) {
        ModuleInfo module = new ModuleInfo();
        module.setId(id);
        module.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        ModuleInfoDao.instance.getMCollection().insertOne(module);
    }

    // what was last reported for the device
    private static EndpointVulnState state(String id) {
        return EndpointVulnStateDao.instance.findOne(Filters.eq("_id", id));
    }

    // the endpoint of the nth event the reporter sent
    private String endpointOf(int n) {
        return (String) reporter.emitted.get(n).get("latestApiEndpoint");
    }

    @Test
    public void anAppListWithAVulnerableAppRaisesOneAlertWithTheRightShape() throws Exception {
        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Slack", "4.1"), false);

        assertEquals(1, stats.emitted);
        Map<String, Object> event = reporter.emitted.get(0);
        assertEquals("VulnerableInstalledApps", event.get("filterId"));
        assertEquals(EndpointVulnReporter.appEndpointOf("dev-1", "d1", "Google Chrome", "15.0"), event.get("latestApiEndpoint"));
        assertTrue(endpointOf(0), endpointOf(0).startsWith("/vulnerable-apps/dev-1/d1/google-chrome-15.0-"));
        assertTrue((String) event.get("refId"), ((String) event.get("refId")).startsWith("vulnapps|d1|google-chrome-15.0-"));
        assertEquals("dev-1.endpoint.installed-apps", event.get("host"));
        assertEquals("alice@x.com", event.get("actor"));
        assertEquals("ENDPOINT", event.get("contextSource"));
        assertEquals("MEDIUM", event.get("severity"));
        assertEquals("Google Chrome 15.0 (2 CVEs)", event.get("evidenceLine"));
        assertTrue(((String) event.get("latestApiPayload")).contains("CVE-1"));
        assertTrue(state("d1").isVulnerable());
        assertEquals(1, state("d1").getAppAlerts().size());
        assertEquals("Google Chrome#15.0", state("d1").getAppAlerts().get(0).getAppKey());
        assertEquals(endpointOf(0), state("d1").getAppAlerts().get(0).getEndpoint());
    }

    @Test
    public void theStateOutlivesTheDevicesHeartbeatDocumentThatV2PurgesWhenTheDeviceIsOffline() throws Exception {
        ModuleInfo offline = new ModuleInfo();
        offline.setId("offline-dev");
        offline.setName("offline");
        offline.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        offline.setLastHeartbeatReceived(Context.now() - 3600);
        ModuleInfoDao.instance.getMCollection().insertOne(offline);
        run(device("offline-dev", "dev-off", "alice@x.com", "Google Chrome", "15.0"), false);

        ModuleInfo other = new ModuleInfo();
        other.setId("other-dev");
        other.setName("other");
        other.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        other.setLastHeartbeatReceived(Context.now());
        DbLayer.updateModuleInfoForHeartbeatV2(other);

        assertNull(ModuleInfoDao.instance.findOne(Filters.eq("_id", "offline-dev")));
        assertTrue(state("offline-dev").isVulnerable());
        assertEquals(1, run(device("offline-dev", "dev-off", "alice@x.com", "Google Chrome", "16.0"), false).resolved);
    }

    @Test
    public void aDeviceWhoseHeartbeatDocumentIsGoneIsStillSavedAndNotReRaisedEveryInterval() throws Exception {
        ModuleInfoDao.instance.getMCollection().drop();

        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);
        Stats second = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(1, second.unchanged);
        assertEquals(1, reporter.emitted.size());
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
        assertTrue(endpointOf(1), endpointOf(1).startsWith("/vulnerable-apps/dev-2/d2/"));
    }

    @Test
    public void twoDevicesWithTheSameNameAndUserKeepSeparateEventsSoFixingOneLeavesTheOther() throws Exception {
        run(device("d1", "MacBook-Pro", "alice@x.com", "Google Chrome", "15.0"), false);
        run(device("d2", "MacBook-Pro", "alice@x.com", "Google Chrome", "15.0"), false);
        assertFalse(reporter.emitted.get(0).get("latestApiEndpoint").equals(reporter.emitted.get(1).get("latestApiEndpoint")));

        run(device("d1", "MacBook-Pro", "alice@x.com", "Google Chrome", "16.0"), false);

        assertEquals(Collections.singletonList("alice@x.com|" + endpointOf(0)), reporter.resolved);
        assertTrue(state("d2").isVulnerable());
        assertEquals(1, run(device("d2", "MacBook-Pro", "alice@x.com", "Google Chrome", "15.0"), false).unchanged);
    }

    @Test
    public void upgradingTheVulnerableAppResolvesTheEvent() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "16.0"), false);

        assertEquals(1, stats.resolved);
        assertEquals(Collections.singletonList("alice@x.com|" + endpointOf(0)), reporter.resolved);
        assertFalse(state("d1").isVulnerable());
        assertTrue(state("d1").getAppAlerts().isEmpty());
    }

    @Test
    public void everyVulnerableAppOfADeviceRaisesItsOwnAlert() throws Exception {
        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0", "Slack", "4.1"), false);

        assertEquals(2, stats.emitted);
        assertFalse(endpointOf(0).equals(endpointOf(1)));
        assertEquals(2, state("d1").getAppAlerts().size());
        assertEquals("dev-1.endpoint.installed-apps", reporter.emitted.get(0).get("host"));
        assertEquals("dev-1.endpoint.installed-apps", reporter.emitted.get(1).get("host"));
        List<Object> evidence = new ArrayList<>();
        for (Map<String, Object> event : reporter.emitted) evidence.add(event.get("evidenceLine"));
        assertTrue(evidence.toString(), evidence.contains("Google Chrome 15.0 (2 CVEs)"));
        assertTrue(evidence.toString(), evidence.contains("Python 3.12.8 (64-bit) 3.12.8150.0 (1 CVEs)"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void tenVulnerableAppsOnADeviceRaiseTenAlertsEachCarryingOnlyItsOwnApp() throws Exception {
        String[] nameVersion = new String[20];
        for (int i = 0; i < 10; i++) {
            flagRated("App" + i + "#1." + i, "CVE-" + i + ":HIGH:7.5");
            nameVersion[2 * i] = "App" + i;
            nameVersion[2 * i + 1] = "1." + i;
        }

        Stats stats = run(device("d1", "dev-1", "alice@x.com", nameVersion), false);

        assertEquals(10, stats.emitted);
        java.util.Set<Object> endpoints = new java.util.HashSet<>();
        for (Map<String, Object> event : reporter.emitted) {
            endpoints.add(event.get("latestApiEndpoint"));
            String request = (String) new com.google.gson.Gson().fromJson((String) event.get("latestApiPayload"), Map.class).get("requestPayload");
            assertEquals(1, ((List<Object>) new com.google.gson.Gson().fromJson(request, Map.class).get("apps")).size());
        }
        assertEquals(10, endpoints.size());
        assertEquals(10, state("d1").getAppAlerts().size());
        assertEquals(10, run(device("d1", "dev-1", "alice@x.com", nameVersion), false).unchanged);
        assertEquals(10, reporter.emitted.size());
    }

    @Test
    public void fixingOneAppClosesOnlyItsAlertAndLeavesTheOthersAlone() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false);
        String chromeEndpoint = EndpointVulnReporter.appEndpointOf("dev-1", "d1", "Google Chrome", "15.0");

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "9.9"), false);

        assertEquals(0, stats.emitted);
        assertEquals(1, stats.unchanged);
        assertEquals(1, stats.resolved);
        assertEquals(1, reporter.resolved.size());
        assertFalse(reporter.resolved.get(0).endsWith(chromeEndpoint));
        assertEquals(1, state("d1").getAppAlerts().size());
        assertEquals(chromeEndpoint, state("d1").getAppAlerts().get(0).getEndpoint());
        assertTrue(state("d1").isVulnerable());
    }

    @Test
    public void aChangedCveSetOfOneAppUpdatesThatAlertOnly() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false);
        InstalledAppVulnerabilityDao.instance.getMCollection().deleteOne(Filters.eq("_id", "Google Chrome#15.0"));
        flagRated("Google Chrome#15.0", "CVE-1:HIGH:7.5", "CVE-2:LOW:2.0", "CVE-3:LOW:1.0");

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false);

        assertEquals(1, stats.emitted);
        assertEquals(1, stats.unchanged);
        assertEquals(0, stats.resolved);
        assertEquals(EndpointVulnReporter.appEndpointOf("dev-1", "d1", "Google Chrome", "15.0"), endpointOf(2));
    }

    @Test
    public void aNewUserReRaisesEveryAlertAndClosesEveryOldOne() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false);

        Stats stats = run(device("d1", "dev-1", "bob@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false);

        assertEquals(2, stats.emitted);
        assertEquals(2, reporter.resolved.size());
        assertTrue(reporter.resolved.contains("alice@x.com|" + endpointOf(0)));
        assertTrue(reporter.resolved.contains("alice@x.com|" + endpointOf(1)));
        assertEquals("bob@x.com", state("d1").getActor());
    }

    @Test
    public void appsWhoseNamesCleanUpToTheSameTextStillGetDifferentAlerts() throws Exception {
        flag("A/B#1.0", true, "CVE-7");
        flag("A-B#1.0", true, "CVE-8");

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "A/B", "1.0", "A-B", "1.0"), false);

        assertEquals(2, stats.emitted);
        assertFalse(endpointOf(0).equals(endpointOf(1)));
        assertFalse(endpointOf(0).substring("/vulnerable-apps/dev-1/d1/".length()).contains("/"));
    }

    @Test
    public void aDeviceNeverHasMoreAlertsThanTheCapAndTheOnesBeyondItStayQuiet() throws Exception {
        String[] nameVersion = new String[104];
        for (int i = 0; i < 52; i++) {
            flagRated("Bulk" + i + "#1.0", "CVE-" + i + ":HIGH:7.5");
            nameVersion[2 * i] = "Bulk" + i;
            nameVersion[2 * i + 1] = "1.0";
        }

        Stats first = run(device("d1", "dev-1", "alice@x.com", nameVersion), false);
        Stats again = run(device("d1", "dev-1", "alice@x.com", nameVersion), false);

        assertEquals(50, first.emitted);
        assertEquals(50, again.unchanged);
        assertEquals(0, again.emitted);
        assertEquals(0, again.resolved);
        assertEquals(50, state("d1").getAppAlerts().size());
    }

    @Test
    public void onlyAppVersionsWithNoVerdictOrNoSeveritiesAreAskedFor() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Slack", "4.1", "Foo", "9.9", "Foo", "9.9"), false);

        // Chrome's verdict was stored without severities, Slack's is clean, Foo has none
        assertEquals(Arrays.asList("Google Chrome#15.0", "Foo#9.9"), reporter.asked);
    }

    @Test
    public void upgradingTheVulnerableAppClosesItsAlertEvenBeforeTheNewVersionIsChecked() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "99.0"), false);

        assertEquals(1, stats.resolved);
        assertEquals(Collections.singletonList("alice@x.com|" + endpointOf(0)), reporter.resolved);
        assertTrue(state("d1").getAppAlerts().isEmpty());
    }

    @Test
    public void anAppStillInstalledWithNoVerdictLeftKeepsItsAlertOpen() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);
        InstalledAppVulnerabilityDao.instance.getMCollection().deleteOne(Filters.eq("_id", "Google Chrome#15.0"));

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(1, stats.unchecked);
        assertEquals(0, stats.resolved);
        assertTrue(reporter.resolved.isEmpty());
        assertEquals(1, state("d1").getAppAlerts().size());
    }

    @Test
    public void theAlertClosesOnceTheVersionStillInstalledIsCheckedAsClean() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);
        InstalledAppVulnerabilityDao.instance.getMCollection().deleteOne(Filters.eq("_id", "Google Chrome#15.0"));
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        flag("Google Chrome#15.0", false);

        assertEquals(1, run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false).resolved);
    }

    @Test
    public void theOneEventOfTheVersionBeforeAlertsWerePerAppIsReplacedByPerAppAlerts() throws Exception {
        EndpointVulnStateDao.instance.getMCollection().insertOne(new EndpointVulnState("d1", "oldhash", true, "alice@x.com", "dev-1.endpoint.installed-apps", "/vulnerable-apps/dev-1/d1", Arrays.asList("Google Chrome"), null, 1));

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false);

        assertEquals(2, stats.emitted);
        assertEquals(1, stats.resolved);
        assertEquals(Collections.singletonList("alice@x.com|/vulnerable-apps/dev-1/d1"), reporter.resolved);
        assertEquals(2, state("d1").getAppAlerts().size());
        // closed once: the next heartbeat leaves it alone
        assertEquals(2, run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), false).unchanged);
        assertEquals(1, reporter.resolved.size());
    }

    @Test
    public void theOneEventOfTheVersionBeforeAlertsWerePerAppIsClosedWhenItsAppsAreFixed() throws Exception {
        EndpointVulnStateDao.instance.getMCollection().insertOne(new EndpointVulnState("d1", "oldhash", true, "alice@x.com", "dev-1.endpoint.installed-apps", "/vulnerable-apps/dev-1/d1", Arrays.asList("Google Chrome"), null, 1));

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "16.0"), false);

        assertEquals(1, stats.resolved);
        assertEquals(0, stats.emitted);
        assertEquals(Collections.singletonList("alice@x.com|/vulnerable-apps/dev-1/d1"), reporter.resolved);
        assertTrue(state("d1").getAppAlerts().isEmpty());
        assertFalse(state("d1").isVulnerable());
    }

    @Test
    public void theOneEventOfTheVersionBeforeAlertsWerePerAppStaysOpenWhileItsAppIsUnchecked() throws Exception {
        EndpointVulnStateDao.instance.getMCollection().insertOne(new EndpointVulnState("d1", "oldhash", true, "alice@x.com", "dev-1.endpoint.installed-apps", "/vulnerable-apps/dev-1/d1", Arrays.asList("Google Chrome"), null, 1));

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "99.0"), false);

        assertEquals(1, stats.unchecked);
        assertEquals(0, stats.resolved);
        assertTrue(reporter.resolved.isEmpty());
        assertNull(state("d1").getAppAlerts());
        assertTrue(state("d1").isVulnerable());
    }

    @Test
    public void anUncheckedAppThatTheEventIsNotAboutDoesNotHoldItOpen() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "16.0", "Some New App", "1.0"), false);

        assertEquals(1, stats.resolved);
    }

    @Test
    public void removingTheVulnerableAppClosesTheEventWhateverElseIsInstalled() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Some New App", "1.0"), false);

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
        assertTrue(state("d1").isVulnerable());
    }

    @Test
    public void aNewUserClosesThePreviousUsersEventAndOpensOne() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        run(device("d1", "dev-1", "bob@x.com", "Google Chrome", "15.0"), false);

        assertEquals(Collections.singletonList("alice@x.com|" + endpointOf(0)), reporter.resolved);
        assertEquals("bob@x.com", reporter.emitted.get(1).get("actor"));
        assertEquals("bob@x.com", state("d1").getActor());
    }

    @Test
    public void aFailedCloseOfThePreviousEventDoesNotHoldBackTheNewOneAndIsRetried() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        reporter.failResolves = true;
        try {
            run(device("d1", "dev-1", "bob@x.com", "Google Chrome", "15.0"), false);
            fail("a failed close must surface so it is retried");
        } catch (RuntimeException expected) {
            assertEquals("bob@x.com", reporter.emitted.get(1).get("actor"));
            assertEquals("alice@x.com", state("d1").getActor());
        }

        reporter.failResolves = false;
        run(device("d1", "dev-1", "bob@x.com", "Google Chrome", "15.0"), false);

        assertEquals(Collections.singletonList("alice@x.com|" + endpointOf(0)), reporter.resolved);
        assertEquals("bob@x.com", state("d1").getActor());
    }

    @Test
    public void blockedEventsSendAndStoreNothingAndLogADeviceOnlyWhenItsFindingsChange() throws Exception {
        Stats first = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), true);
        Stats again = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), true);
        Stats changed = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0"), true);

        assertEquals(1, first.wouldEmit);
        assertEquals(0, again.wouldEmit);
        // nothing is stored while blocked, so both apps count as new
        assertEquals(2, changed.wouldEmit);
        assertTrue(reporter.emitted.isEmpty());
        assertNull(state("d1"));
    }

    @Test
    public void deviceTextIsCappedAndCannotSplitTheEndpointPath() {
        String label = EndpointVulnReporter.pathSafe("a/b\\c?d#e​f\u0007" + new String(new char[200]).replace('\0', 'x'), 80);

        assertEquals(80, label.length());
        assertTrue(label, label.startsWith("a-b-c-d-ef"));
        assertEquals("/vulnerable-apps/dev/d-1", EndpointVulnReporter.endpointOf("dev", "d/1"));
        assertEquals("/vulnerable-apps/d1", EndpointVulnReporter.endpointOf("d1", "d1"));
        assertEquals("DOMAIN\\user", EndpointVulnReporter.capped("DOMAIN\\user​", 200));
    }

    @Test
    public void aQueuedDeviceIsStaleOnceItWaitedLongerThanTheInterval() {
        assertFalse(EndpointVulnReporter.expired(1000, 1300));
        assertTrue(EndpointVulnReporter.expired(1000, 1301));
    }

    @Test
    public void outcomesAreCountedAndDrainedOnce() {
        EndpointVulnReporter.drainOutcomes();

        EndpointVulnReporter.count("failed", 2);
        EndpointVulnReporter.count("failed", 1);
        EndpointVulnReporter.count("stale", 0);

        assertEquals(Collections.singletonMap("failed", 3), EndpointVulnReporter.drainOutcomes());
        assertTrue(EndpointVulnReporter.drainOutcomes().isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void anAppListedTwiceCountsOnceAndEscapedNamesMatchTheirKey() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Goo\\u0067le Chrome", "15.0", "Google Chrome", "15.0"), false);

        Map<String, Object> metadata = (Map<String, Object>) reporter.emitted.get(0).get("metadata");
        assertEquals("Google Chrome 15.0 has 2 known CVE(s)", metadata.get("reason"));
    }

    @Test
    public void captureIsNullUnlessItIsAnAppListHeartbeatOfAnEnabledAccount() {
        Map<String, Object> additionalData = new HashMap<>();
        additionalData.put("installedApps", Collections.singletonList(new HashMap<String, Object>()));
        ModuleInfo module = new ModuleInfo();
        module.setId("d1");
        module.setModuleType(ModuleType.MCP_ENDPOINT_SHIELD);
        module.setAdditionalData(additionalData);
        assertNotNull(EndpointVulnReporter.captureDeviceApps(module)); // ENDPOINT_VULN_APPS_ACCOUNTS is not set: every account is enabled by default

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
        assertTrue(state("d1").isVulnerable());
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
        assertFalse(EndpointVulnReporter.enabled(7, "none"));
        assertTrue(EndpointVulnReporter.enabled(7, ""));
        assertTrue(EndpointVulnReporter.enabled(7, null));
        assertEquals("https://tbs.akto.io/api/dashboard", EndpointVulnReporter.dashboardBase("https://tbs.akto.io/api/threat_detection/record_malicious_event"));
        try {
            EndpointVulnReporter.dashboardBase("https://tbs.akto.io/record");
            fail("a url without a threat_detection part must not silently build a wrong route");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("/threat_detection/"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void process_ratedCves_setTheEventSeverityAndAreLinkedWithTheirRating() throws Exception {
        flagRated("Claude#5.0", "CVE-LOW:LOW:2.1", "CVE-CRIT:CRITICAL:9.8", "CVE-HIGH:HIGH:7.5", "CVE-MED:MEDIUM:5.0");

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Claude", "5.0"), false);

        assertEquals(1, stats.emitted);
        Map<String, Object> event = reporter.emitted.get(0);
        assertEquals("CRITICAL", event.get("severity"));
        assertEquals("Claude 5.0 (4 CVEs, worst critical)", event.get("evidenceLine"));
        String request = (String) ((Map<String, Object>) new com.google.gson.Gson().fromJson((String) event.get("latestApiPayload"), Map.class)).get("requestPayload");
        Map<String, Object> app = (Map<String, Object>) ((List<Object>) new com.google.gson.Gson().fromJson(request, Map.class).get("apps")).get(0);
        assertEquals("CRITICAL", app.get("severity"));
        List<Map<String, Object>> cves = (List<Map<String, Object>>) app.get("cves");
        assertEquals("CVE-CRIT", cves.get(0).get("id"));
        assertEquals("LOW", cves.get(3).get("severity"));
        assertEquals(9.8, ((Number) cves.get(0).get("score")).doubleValue(), 0.001);
        assertEquals(1.0, ((Number) ((Map<String, Object>) app.get("severityCounts")).get("CRITICAL")).doubleValue(), 0.001);
    }

    @Test
    public void process_cvesWithoutAnyRating_keepTheDefaultSeverity() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals("MEDIUM", reporter.emitted.get(0).get("severity"));
    }

    @Test
    public void process_severitiesArriveForACveSetAlreadyReported_updateTheSameEvent() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);
        InstalledAppVulnerabilityDao.instance.getMCollection().drop();
        flagRated("Google Chrome#15.0", "CVE-1:HIGH:7.5", "CVE-2:LOW:2.0");

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(1, stats.emitted);
        assertEquals("HIGH", reporter.emitted.get(1).get("severity"));
    }

    @Test
    public void process_staleVerdict_isAskedForAgainButStillCounts() throws Exception {
        InstalledAppVulnerabilityDao.instance.getMCollection().drop();
        InstalledAppVulnerability old = new InstalledAppVulnerability("Google Chrome#15.0", true, Arrays.asList("CVE-1"), Context.now() - InstalledAppVulnerability.REFRESH_AFTER_SECONDS - 60);
        old.setVulnerabilities(Arrays.asList(new CveFinding("CVE-1", "HIGH", 7.5)));
        InstalledAppVulnerabilityDao.instance.getMCollection().insertOne(old);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(Collections.singletonList("Google Chrome#15.0"), reporter.asked);
        assertEquals(1, stats.emitted);
    }

    @Test
    public void process_freshVerdictMadeTheCurrentWay_isNotAskedForAgain() throws Exception {
        InstalledAppVulnerabilityDao.instance.getMCollection().drop();
        flagRated("Google Chrome#15.0", "CVE-1:HIGH:7.5");

        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertTrue(reporter.asked.isEmpty());
    }

    @Test
    public void process_vulnerableVerdictWithoutSeverities_isAskedForAgain() throws Exception {
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(Collections.singletonList("Google Chrome#15.0"), reporter.asked);
    }

    @Test
    public void process_appsThatAreNotAi_areNeitherAskedForNorReported() throws Exception {
        reporter.aiNames = new java.util.HashSet<>(Arrays.asList("Slack"));

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Slack", "4.1", "Foo", "9.9"), false);

        assertEquals(3, stats.appsDistinct);
        assertEquals(1, stats.aiApps);
        assertEquals(0, stats.emitted);
        assertTrue(reporter.emitted.isEmpty());
        assertTrue(reporter.asked.isEmpty());
    }

    // the real AI app list and the real reporter together: every app of a device is seen, but only AI apps raise alerts, however vulnerable the others are
    @Test
    public void process_withTheRealAiList_onlyAiAppsRaiseAlerts() throws Exception {
        reporter.realAiFilter = true;
        flagRated("Cursor#1.2.0", "CVE-7:HIGH:7.5");
        flagRated("Ollama#0.1.20", "CVE-8:CRITICAL:9.8");

        // Google Chrome 15.0 and Python are vulnerable in setUp, and are not AI apps
        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0", "Python 3.12.8 (64-bit)", "3.12.8150.0", "Cursor", "1.2.0", "Ollama", "0.1.20", "Slack", "4.1", "Safari", "26.5"), false);

        assertEquals(6, stats.appsDistinct);
        assertEquals(2, stats.aiApps);
        assertEquals(2, stats.emitted);
        List<String> evidence = new ArrayList<>();
        for (Map<String, Object> event : reporter.emitted) evidence.add(String.valueOf(event.get("evidenceLine")));
        assertEquals(Arrays.asList("Ollama 0.1.20 (1 CVEs, worst critical)", "Cursor 1.2.0 (1 CVEs, worst high)"), evidence);
        assertEquals(2, state("d1").getAppAlerts().size());
    }

    @Test
    public void process_appThatStopsBeingAi_hasItsAlertClosed() throws Exception {
        reporter.aiNames = new java.util.HashSet<>(Arrays.asList("Google Chrome"));
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);
        assertTrue(state("d1").isVulnerable());

        // the list no longer counts the app, as when a browser is taken off it
        reporter.aiNames = new java.util.HashSet<>();
        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        assertEquals(1, stats.resolved);
        assertFalse(state("d1").isVulnerable());
    }

    @Test
    public void process_deviceLosesItsOnlyVulnerableAiApp_closesTheEventEvenThoughNoAiAppIsLeft() throws Exception {
        reporter.aiNames = new java.util.HashSet<>(Arrays.asList("Google Chrome"));
        run(device("d1", "dev-1", "alice@x.com", "Google Chrome", "15.0"), false);

        Stats stats = run(device("d1", "dev-1", "alice@x.com", "Slack", "4.1"), false);

        assertEquals(1, stats.resolved);
        assertFalse(state("d1").isVulnerable());
    }

    @Test
    public void process_bundleIdOfAnApp_reachesTheClassifierAndTheEvent() throws Exception {
        List<Map<String, Object>> apps = new ArrayList<>();
        Map<String, Object> app = new HashMap<>();
        app.put("name", "Google Chrome");
        app.put("version", "15.0");
        app.put("bundleId", "com.google.Chrome");
        apps.add(app);

        run(new DeviceApps(ACCOUNT_ID, "d1", "dev-1", "alice@x.com", apps), false);

        assertTrue(((String) reporter.emitted.get(0).get("latestApiPayload")).contains("com.google.Chrome"));
    }
}
