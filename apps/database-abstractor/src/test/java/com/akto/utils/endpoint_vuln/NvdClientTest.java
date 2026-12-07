package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

public class NvdClientTest {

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
    public void matchesSignificantWords_needsEveryBrandWord() {
        assertTrue(NvdClient.matchesSignificantWords("google chrome", Arrays.asList("google", "chrome")));
        assertFalse(NvdClient.matchesSignificantWords("plesk obsidian", Arrays.asList("google", "chrome")));
        assertFalse(NvdClient.matchesSignificantWords("microsoft windows", Arrays.asList("windows", "app")));
    }

    @Test
    public void queryFindings_appWithNoNvdProductInTheCatalog_isNotGuessedFromItsNameAndNvdIsNotAsked() throws Exception {
        assertTrue(NvdClient.queryFindings("Trae", "1.0").isEmpty());
        assertTrue(NvdClient.queryFindings("Jan", "0.5.0").isEmpty());
        assertTrue(NvdClient.queryFindings("Copilot", "23.9.431024003").isEmpty());
        assertTrue(NvdClient.queryFindings("Google Chrome", "115.0").isEmpty());
        assertTrue(NvdClient.queryFindings("   ", "1.0").isEmpty());
    }
}
