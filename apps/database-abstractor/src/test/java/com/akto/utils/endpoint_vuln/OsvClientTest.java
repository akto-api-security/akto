package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class OsvClientTest {

    @Test
    public void extractFindings_noVulns_meansNothingKnown() {
        assertTrue(OsvClient.extractFindings(new HashMap<>()).isEmpty());
        assertTrue(OsvClient.extractFindings(null).isEmpty());
    }

    @Test
    public void extractFindings_vulns_returnsTheirIdsAndSeverities() {
        Map<String, Object> vuln = new HashMap<>();
        vuln.put("id", "GHSA-1");
        vuln.put("database_specific", Collections.singletonMap("severity", "HIGH"));
        Map<String, Object> answer = Collections.singletonMap("vulns", Collections.singletonList(vuln));

        assertEquals("GHSA-1", OsvClient.extractFindings(answer).get(0).getId());
        assertEquals("HIGH", OsvClient.extractFindings(answer).get(0).getSeverity());
    }

    @Test
    public void extractFindings_advisoryWithACveAlias_isFiledUnderTheCveId() {
        Map<String, Object> vuln = new HashMap<>();
        vuln.put("id", "GHSA-2xf2-gjm6-g2c6");
        vuln.put("aliases", Arrays.asList("CVE-2024-37032", "PYSEC-1"));
        Map<String, Object> answer = Collections.singletonMap("vulns", Collections.singletonList(vuln));

        assertEquals("CVE-2024-37032", OsvClient.extractFindings(answer).get(0).getId());
    }

    @Test
    public void extractFindings_withdrawnAdvisory_isLeftOut() {
        Map<String, Object> withdrawn = new HashMap<>();
        withdrawn.put("id", "GHSA-gone");
        withdrawn.put("withdrawn", "2024-01-01T00:00:00Z");
        Map<String, Object> live = new HashMap<>();
        live.put("id", "GHSA-live");
        Map<String, Object> answer = Collections.singletonMap("vulns", Arrays.asList(withdrawn, live));

        assertEquals(1, OsvClient.extractFindings(answer).size());
        assertEquals("GHSA-live", OsvClient.extractFindings(answer).get(0).getId());
    }

    @Test
    public void queryFindings_appThatIsNotAKnownPackage_isEmptyWithoutAskingOsv() throws Exception {
        assertTrue(OsvClient.queryFindings("Slack", "4.35.0").isEmpty());
        assertTrue(OsvClient.queryFindings("Google Chrome", "115.0").isEmpty());
    }
}
