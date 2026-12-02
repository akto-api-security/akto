package com.akto.service.atlas;

import org.junit.Test;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TestAtlasChatPrompt {

    @Test
    public void eachPageGetsItsOwnGuidanceAheadOfItsData() {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("today", "2027-01-15");

        assertEquals(AtlasChatPrompt.OVERVIEW_GUIDANCE + "\n\n{\"today\":\"2027-01-15\"}", AtlasChatPrompt.of(context, false));
        assertTrue(AtlasChatPrompt.of(context, true).startsWith(AtlasChatPrompt.FLYOUT_GUIDANCE));
    }

    @Test
    public void theScopeMatchesTheOneThePageSends() {
        assertEquals("atlas_agentic_discovery", AtlasChatPrompt.SCOPE);
    }

    @Test
    public void anUnknownTimeZoneFallsBackToUtc() {
        assertEquals(ZoneId.of("Asia/Kolkata"), AtlasChatPrompt.zoneOf("Asia/Kolkata"));
        assertEquals(ZoneOffset.UTC, AtlasChatPrompt.zoneOf("Not/AZone"));
        assertEquals(ZoneOffset.UTC, AtlasChatPrompt.zoneOf(null));
    }
}
