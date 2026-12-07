package com.akto.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class NvdCveFilterTest {

    private static Map<String, Object> match(String criteria, boolean vulnerable, String... rangeEntries) {
        Map<String, Object> match = new HashMap<>();
        match.put("criteria", criteria);
        match.put("vulnerable", vulnerable);
        for (int i = 0; i < rangeEntries.length; i += 2) {
            match.put(rangeEntries[i], rangeEntries[i + 1]);
        }
        return match;
    }

    private static Map<String, Object> cve(Map<String, Object>... matches) {
        Map<String, Object> node = Collections.singletonMap("cpeMatch", Arrays.asList(matches));
        Map<String, Object> configuration = Collections.singletonMap("nodes", Collections.singletonList(node));
        return Collections.singletonMap("configurations", Collections.singletonList(configuration));
    }

    @SafeVarargs
    private static boolean affects(String version, Map<String, Object>... matches) {
        return NvdCveFilter.affectsVersion(cve(matches), "docker", "desktop", version);
    }

    private static final String ANY = "cpe:2.3:a:docker:desktop:*:*:*:*:*:*:*:*";

    @Test
    public void compareVersions_numbersCompareAsNumbers() {
        assertTrue(NvdCveFilter.compareVersions("4.10.0", "4.6.0") > 0);
        assertTrue(NvdCveFilter.compareVersions("100.0", "99.9.9") > 0);
        assertEquals(0, NvdCveFilter.compareVersions("100.0", "100.0.0"));
        assertTrue(NvdCveFilter.compareVersions("3.0", "3.0.30") < 0);
        assertTrue(NvdCveFilter.compareVersions("v1.2.0", "1.10.0") < 0);
    }

    @Test
    public void compareVersions_aWordSortsBeforeItsRelease() {
        assertTrue(NvdCveFilter.compareVersions("1.0.0-beta", "1.0.0") < 0);
        assertTrue(NvdCveFilter.compareVersions("1.0.0", "1.0.0-rc1") > 0);
        assertEquals(0, NvdCveFilter.compareVersions("2.1 (build 77)", "2.1"));
    }

    @Test
    public void affectsVersion_aVersionAtOrAfterTheFixIsNotAffected() {
        Map<String, Object> fixedIn46 = match(ANY, true, "versionEndExcluding", "4.6.0");

        assertTrue(affects("4.5.9", fixedIn46));
        assertFalse(affects("4.6.0", fixedIn46));
        assertFalse(affects("4.10.0", fixedIn46));
    }

    @Test
    public void affectsVersion_inclusiveAndStartingBounds() {
        Map<String, Object> range = match(ANY, true, "versionStartIncluding", "2.0", "versionEndIncluding", "2.5");

        assertFalse(affects("1.9", range));
        assertTrue(affects("2.0", range));
        assertTrue(affects("2.5", range));
        assertFalse(affects("2.5.1", range));
        assertFalse(affects("2.0", match(ANY, true, "versionStartExcluding", "2.0")));
    }

    @Test
    public void affectsVersion_aListedVersionMatchesOnlyThatVersion() {
        Map<String, Object> exact = match("cpe:2.3:a:docker:desktop:4.10.0:*:*:*:*:*:*:*", true);

        assertTrue(affects("4.10.0", exact));
        assertFalse(affects("4.10.1", exact));
    }

    @Test
    public void affectsVersion_noVersionAndNoRange_coversEveryVersion() {
        assertTrue(affects("9.9.9", match(ANY, true)));
    }

    @Test
    public void affectsVersion_oneMatchInRangeIsEnough() {
        assertTrue(affects("4.10.0", match(ANY, true, "versionEndExcluding", "4.6.0"), match(ANY, true, "versionEndExcluding", "5.0")));
    }

    @Test
    public void affectsVersion_onlyTheNamedProductAsVulnerableCounts() {
        assertFalse(affects("1.0", match(ANY, false)));
        assertFalse(affects("1.0", match("cpe:2.3:a:other:product:*:*:*:*:*:*:*:*", true)));
        assertFalse(affects("1.0", match("cpe:2.3:a:docker:desktop:*:*:*:*:*:windows:*:*", true)));
        assertFalse(NvdCveFilter.affectsVersion(new HashMap<>(), "docker", "desktop", "1.0"));
    }

    @Test
    public void affectsVersion_aVersionThatCannotBeRead_leavesTheMatchToTheProduct() {
        assertTrue(affects("", match(ANY, true, "versionEndExcluding", "4.6.0")));
        assertTrue(NvdCveFilter.affectsVersion(cve(match(ANY, true, "versionEndExcluding", "4.6.0")), "docker", "desktop", null));
    }

    private static final String ANDROID = "cpe:2.3:o:google:android:-:*:*:*:*:*:*:*";
    private static final String IPHONE = "cpe:2.3:o:apple:iphone_os:-:*:*:*:*:*:*:*";
    private static final String WINDOWS = "cpe:2.3:o:microsoft:windows:-:*:*:*:*:*:*:*";
    private static final String MACOS = "cpe:2.3:o:apple:macos:-:*:*:*:*:*:*:*";

    @Test
    public void runsOnDesktop_aCveAboutOnlyTheMobileBuildDoesNotCountForADesktopApp() {
        assertFalse(NvdCveFilter.runsOnDesktop(cve(match(ANY, true), match(ANDROID, false))));
        assertFalse(NvdCveFilter.runsOnDesktop(cve(match(ANY, true), match(ANDROID, false), match(IPHONE, false))));
    }

    @Test
    public void runsOnDesktop_oneDesktopSystemAmongTheListedOnesIsEnough() {
        assertTrue(NvdCveFilter.runsOnDesktop(cve(match(ANY, true), match(ANDROID, false), match(WINDOWS, false))));
        assertTrue(NvdCveFilter.runsOnDesktop(cve(match(ANY, true), match(MACOS, false))));
    }

    @Test
    public void runsOnDesktop_aCveThatNamesNoSystemOrHasNoConfigurationIsKept() {
        assertTrue(NvdCveFilter.runsOnDesktop(cve(match(ANY, true))));
        assertTrue(NvdCveFilter.runsOnDesktop(new HashMap<>()));
    }

    @Test
    public void isRejected_byStatusOrByTheRejectNotice() {
        Map<String, Object> byStatus = new HashMap<>();
        byStatus.put("vulnStatus", "Rejected");
        Map<String, Object> byText = new HashMap<>();
        byText.put("descriptions", Collections.singletonList(descriptionOf("** REJECT ** DO NOT USE THIS CANDIDATE NUMBER.")));
        Map<String, Object> live = new HashMap<>();
        live.put("vulnStatus", "Analyzed");
        live.put("descriptions", Collections.singletonList(descriptionOf("A flaw in Ollama.")));

        assertTrue(NvdCveFilter.isRejected(byStatus));
        assertTrue(NvdCveFilter.isRejected(byText));
        assertFalse(NvdCveFilter.isRejected(live));
        assertFalse(NvdCveFilter.isRejected(new HashMap<>()));
    }

    private static Map<String, Object> descriptionOf(String text) {
        Map<String, Object> description = new HashMap<>();
        description.put("lang", "en");
        description.put("value", text);
        return description;
    }
}
