package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class NvdClientTest {

    private static Map<String, Object> cve(String criteria, boolean vulnerable) {
        Map<String, Object> match = new HashMap<>();
        match.put("criteria", criteria);
        match.put("vulnerable", vulnerable);
        Map<String, Object> node = Collections.singletonMap("cpeMatch", Collections.singletonList(match));
        Map<String, Object> configuration = Collections.singletonMap("nodes", Collections.singletonList(node));
        return Collections.singletonMap("configurations", Collections.singletonList(configuration));
    }

    @Test
    public void normalize_noiseInTheName_isRemoved() {
        assertEquals("Python 3.12.8", NvdClient.normalize("Python 3.12.8 (64-bit)"));
        assertEquals("Slack", NvdClient.normalize("Slack - en-us"));
        assertEquals("", NvdClient.normalize(null));
    }

    @Test
    public void significantWords_versionTokens_areNotCounted() {
        assertEquals(Arrays.asList("google", "chrome"), NvdClient.significantWords("Google Chrome 126.0.6478.127"));
    }

    @Test
    public void matchesSignificantWords_needsAMajorityOfTheBrandWords() {
        assertTrue(NvdClient.matchesSignificantWords("google chrome", Arrays.asList("google", "chrome")));
        assertFalse(NvdClient.matchesSignificantWords("plesk obsidian", Arrays.asList("google", "chrome")));
    }

    @Test
    public void isVulnerableForProduct_onlyWhenTheProductIsNamedVulnerable() {
        assertTrue(NvdClient.isVulnerableForProduct(cve("cpe:2.3:a:google:chrome:*:*:*:*:*:*:*:*", true), "google", "chrome"));
        assertFalse(NvdClient.isVulnerableForProduct(cve("cpe:2.3:a:google:chrome:*:*:*:*:*:*:*:*", false), "google", "chrome"));
        assertFalse(NvdClient.isVulnerableForProduct(cve("cpe:2.3:a:google:chrome:*:*:*:*:*:chrome:*:*", true), "google", "chrome"));
        assertFalse(NvdClient.isVulnerableForProduct(cve("cpe:2.3:a:other:product:*:*:*:*:*:*:*:*", true), "google", "chrome"));
    }
}
