package com.akto.service.atlas;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.Test;

import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.monitoring.ModuleInfo;

/*
 * A Claude Compliance module is named after a person ("Ronnie Swafford") while its collections and events carry the host
 * label as device id ("ronnie-swafford"). These cover every place that has to join the two.
 */
public class TestAtlasComplianceDevices {

    private static ModuleInfo module(String id, String name, String email, String provider) {
        Map<String, Object> additionalData = new HashMap<>();
        if (email != null) additionalData.put("email", email);
        if (provider != null) additionalData.put("provider", provider);
        return ModuleInfo.builder().id(id).name(name).additionalData(additionalData).build();
    }

    private static Document complianceRow(String name, String email) {
        return new Document("deviceName", name).append("moduleId", "user_" + name).append("username", email)
                .append("provider", "claude").append("lastHeartbeatReceived", 100).append("currentVersion", "1.0.0");
    }

    private static AtlasPeopleService.Snapshot snapshotOf(Document... rows) {
        return new AtlasPeopleService().build(Arrays.asList(rows), null, Collections.emptyMap(), 200, 0, 0, null);
    }

    // --- Agentic assets flyout: username of a device id taken from a collection host ---

    @Test
    public void complianceUserIsFoundByTheHostLabelOfItsName() {
        Map<String, String> map = ModuleInfoDao.buildUsernameLookupMap(Arrays.asList(
                module("user_1", "Ronnie Swafford", "ronnie.swafford@wowinc.com", "claude")));

        assertEquals("ronnie.swafford@wowinc.com", map.get("__deviceId__ronnie-swafford"));
        assertEquals("ronnie.swafford@wowinc.com", map.get("__deviceId__ronnie swafford")); // the key that already existed
    }

    @Test
    public void aLabelTwoPeopleShareIsNotGuessed() {
        Map<String, String> map = ModuleInfoDao.buildUsernameLookupMap(Arrays.asList(
                module("user_1", "John Smith", "john.smith@a.com", "claude"),
                module("user_2", "John  Smith", "jsmith@b.com", "claude")));

        assertNull(map.get("__deviceId__john-smith"));
    }

    @Test
    public void aSamePersonTwiceStillResolves() {
        Map<String, String> map = ModuleInfoDao.buildUsernameLookupMap(Arrays.asList(
                module("user_1", "Jane Doe", "jane.doe@a.com", "claude"),
                module("user_2", "Jane Doe", "JANE.DOE@a.com", "claude")));

        assertEquals("jane.doe@a.com", map.get("__deviceId__jane-doe"));
    }

    @Test
    public void anActualDeviceKeepsItsOwnKeyAndNonComplianceModulesGetNoLabel() {
        Map<String, String> map = ModuleInfoDao.buildUsernameLookupMap(Arrays.asList(
                module("m-1", "ronnie-swafford", "real.owner@a.com", null),          // a real device named like the label
                module("user_1", "Ronnie Swafford", "ronnie.swafford@a.com", "claude"),
                module("m-2", "Some Laptop", "laptop.owner@a.com", null)));

        assertEquals("real.owner@a.com", map.get("__deviceId__ronnie-swafford"));
        assertNull(map.get("__deviceId__some-laptop")); // only compliance modules get the label key
    }

    // --- Users page: the device the flyout is opened for ---

    @Test
    public void complianceDeviceOpensByTheDeviceIdItsCollectionsCarry() {
        AtlasPeopleService.Snapshot snapshot = snapshotOf(complianceRow("Ronnie Swafford", "ronnie.swafford@wowinc.com"));

        Map<String, Object> byLabel = new AtlasPeopleService().detail(snapshot, "device", "ronnie-swafford");
        Map<String, Object> byName = new AtlasPeopleService().detail(snapshot, "device", "ronnie swafford");

        assertNotNull("opening by the collection device id must not be a 'Not found'", byLabel);
        assertEquals(byName.get("name"), byLabel.get("name"));
    }

    @Test
    public void anAmbiguousLabelIsNotOpenedAsEitherPerson() {
        AtlasPeopleService.Snapshot snapshot = snapshotOf(
                complianceRow("John Smith", "john.smith@a.com"),
                complianceRow("John  Smith", "jsmith@b.com"));

        assertNull(new AtlasPeopleService().detail(snapshot, "device", "john-smith"));
    }

    @Test
    public void onlyComplianceDevicesAreKeyedByLabel() {
        Document managed = new Document("deviceName", "Work-Mac").append("moduleId", "m-1").append("username", "a@b.com")
                .append("lastHeartbeatReceived", 100).append("currentVersion", "1.2.3");
        AtlasPeopleService.Snapshot snapshot = snapshotOf(managed, complianceRow("Ronnie Swafford", "r@a.com"));

        assertEquals(1, snapshot.complianceByHostLabel.size());
        assertTrue(snapshot.complianceByHostLabel.containsKey("ronnie-swafford"));
    }

    // --- Violations and tools: which device a collection host / event host belongs to ---

    @Test
    public void eventAndCollectionHostsJoinTheComplianceDeviceByLabel() {
        AtlasPeopleService.Snapshot snapshot = snapshotOf(complianceRow("Ronnie Swafford", "r@a.com"));
        AtlasPeopleService.DeviceRow expected = snapshot.complianceByHostLabel.get("ronnie-swafford");

        assertSame(expected, AtlasPeopleService.deviceForHost("ronnie-swafford.ai-agent.claude",
                snapshot.devicesByLowerName, snapshot.devicesByHost, snapshot.complianceByHostLabel));
        assertSame(expected, AtlasPeopleService.deviceForDeviceId("ronnie-swafford", snapshot.devicesByLowerName, snapshot.complianceByHostLabel));
        assertNull(AtlasPeopleService.deviceForDeviceId("someone-else", snapshot.devicesByLowerName, snapshot.complianceByHostLabel));
    }

    @Test
    public void aRealDeviceWinsOverAComplianceLabel() {
        Document managed = new Document("deviceName", "ronnie-swafford").append("moduleId", "m-1").append("username", "owner@a.com")
                .append("lastHeartbeatReceived", 100).append("currentVersion", "1.2.3");
        AtlasPeopleService.Snapshot snapshot = snapshotOf(managed, complianceRow("Ronnie Swafford", "r@a.com"));

        AtlasPeopleService.DeviceRow found = AtlasPeopleService.deviceForDeviceId("ronnie-swafford", snapshot.devicesByLowerName, snapshot.complianceByHostLabel);

        assertEquals("owner@a.com", found.username);
    }

    @Test
    public void hostLabelMovedToModuleInfoStillFollowsTheGatewaySanitiser() {
        assertEquals("jane-van-der-doe", ModuleInfo.hostLabel("Jane van der Doe"));
        assertEquals(AtlasPeopleService.hostLabel("  User  One_Two! "), ModuleInfo.hostLabel("  User  One_Two! "));
    }
}
