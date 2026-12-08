package com.akto.gpt.handlers.gpt_prompts;

import com.mongodb.BasicDBObject;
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

    @Test
    void promptCarriesTheExistingSummaryAndItemsAfterTheExampleWithTheFormatLast() {
        BasicDBObject it = new BasicDBObject("label", "R1").append("title", "Fix bug").append("summary", "Fixed a login bug.\nTRACE X");
        String p = UserActivitySummarizer.buildPrompt("Old profile", java.util.Arrays.asList(it));
        assertTrue(p.indexOf("EXAMPLE (") < p.indexOf("EXISTING_SUMMARY: Old profile"));
        assertTrue(p.contains("R1: Fix bug - Fixed a login bug. TRACE X"));   // one line per item
        assertTrue(p.contains("do not cite items for claims that come only from EXISTING_SUMMARY"));
        assertTrue(p.trim().endsWith("\"cited\":[\"R1\",\"R3\"]}"));
    }

    @Test
    void exampleLabelsEchoedByTheModelAreNotCited() {
        String raw = "{\"summary\":\"s\",\"cited\":[\"X1\",\"R1\"]}";
        assertEquals(java.util.Arrays.asList("R1"),
            UserActivitySummarizer.parse(raw, new java.util.HashSet<>(java.util.Arrays.asList("R1", "R2"))).citedLabels);
    }
}
