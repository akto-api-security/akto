package com.akto.gpt.handlers.gpt_prompts;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class UserActivitySummarizerTest {

    private static final Set<String> SENT = new HashSet<>(Arrays.asList("R1", "R2", "R3"));

    @Test
    void keepsOnlyCitedLabelsThatWereSent() {
        UserActivitySummarizer.Result r = UserActivitySummarizer.parse(
            "{\"summary\":\"Works on auth.\",\"cited\":[\"R2\",\"R7\",\"R1\"]}", SENT);
        assertEquals("Works on auth.", r.summary);
        assertEquals(Arrays.asList("R2", "R1"), r.citedLabels);
    }

    @Test
    void deduplicatesAndCapsCitations() {
        UserActivitySummarizer.Result r = UserActivitySummarizer.parse(
            "{\"summary\":\"s\",\"cited\":[\"R1\",\"R1\",\"R2\",\"R3\"]}", SENT);
        assertEquals(Arrays.asList("R1", "R2", "R3"), r.citedLabels);
    }

    @Test
    void summaryWithNoValidCitationsStillReturnedButCitesNothing() {
        UserActivitySummarizer.Result r = UserActivitySummarizer.parse("{\"summary\":\"s\",\"cited\":[\"R9\"]}", SENT);
        assertNotNull(r);
        assertTrue(r.citedLabels.isEmpty());
    }

    @Test
    void blankOrUnparseableSummaryIsNullSoOldSummaryIsKept() {
        assertNull(UserActivitySummarizer.parse("{\"summary\":\"  \",\"cited\":[\"R1\"]}", SENT));
        assertNull(UserActivitySummarizer.parse("not json", SENT));
        assertNull(UserActivitySummarizer.parse(null, SENT));
    }

    @Test
    void capsSummaryLength() {
        String longText = new String(new char[2000]).replace('\0', 'x');
        UserActivitySummarizer.Result r = UserActivitySummarizer.parse("{\"summary\":\"" + longText + "\"}", SENT);
        assertEquals(UserActivitySummarizer.MAX_ROLLUP_CHARS, r.summary.length());
    }
}
