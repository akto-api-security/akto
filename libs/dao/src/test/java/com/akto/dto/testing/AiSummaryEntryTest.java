package com.akto.dto.testing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.Test;

/** Smart testing's traces as stored on TestingRunResult.aiSummaryTraces: {phase, attempt, content}. */
public class AiSummaryEntryTest {

    @Test
    public void noTracesStayNull() {
        assertNull(AiSummaryEntry.toMaps(null));
    }

    @Test
    public void emptyTracesStayEmpty() {
        assertTrue(AiSummaryEntry.toMaps(Collections.<AiSummaryEntry>emptyList()).isEmpty());
    }

    @Test
    public void entriesKeepTheirOrderAndFields() {
        List<Map<String, Object>> maps = AiSummaryEntry.toMaps(Arrays.asList(
                new AiSummaryEntry("plan", 1, "Read another user's object"),
                new AiSummaryEntry("validation", null, "Vulnerable: ...")));
        assertEquals(2, maps.size());
        assertEquals("plan", maps.get(0).get(AiSummaryEntry.PHASE));
        assertEquals(1, maps.get(0).get(AiSummaryEntry.ATTEMPT));
        assertEquals("Read another user's object", maps.get(0).get(AiSummaryEntry.CONTENT));
        assertEquals("validation", maps.get(1).get("phase"));
        assertNull(maps.get(1).get("attempt"));
        assertEquals(3, maps.get(0).size());
    }

    @Test
    public void nullEntriesAreDropped() {
        List<Map<String, Object>> maps = AiSummaryEntry.toMaps(Arrays.asList(null, new AiSummaryEntry("action", 2, "GET /x"), null));
        assertEquals(1, maps.size());
        assertEquals("action", maps.get(0).get("phase"));
    }
}
