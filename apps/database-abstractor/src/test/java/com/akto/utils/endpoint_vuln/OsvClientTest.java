package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class OsvClientTest {

    @Test
    public void extractVulnIds_noVulns_meansNothingKnown() {
        assertTrue(OsvClient.extractVulnIds(new HashMap<>()).isEmpty());
        assertTrue(OsvClient.extractVulnIds(null).isEmpty());
    }

    @Test
    public void extractVulnIds_vulns_returnsTheirIds() {
        Map<String, Object> answer = Collections.singletonMap("vulns", Collections.singletonList(Collections.singletonMap("id", "GHSA-1")));

        assertEquals(Collections.singletonList("GHSA-1"), OsvClient.extractVulnIds(answer));
    }
}
