package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.TraceSummaryDao;
import com.akto.dto.agentic_sessions.TraceSummary;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class TraceSummaryServiceTest {

    private static Map<String, Object> row(String traceId) {
        Map<String, Object> m = new HashMap<>();
        if (traceId != null) m.put("traceId", traceId);
        return m;
    }

    private static TraceSummary stored(String id) {
        TraceSummary s = new TraceSummary();
        s.setId(id); s.setTitle("A title"); s.setSummary("A summary"); s.setSummaryAt(42);
        return s;
    }

    @Test
    public void attachesTitleAndSummaryForAdmins() {
        TraceSummaryService svc = new TraceSummaryService(ids -> Map.of("t1", stored("t1")));
        List<Map<String, Object>> rows = List.of(row("t1"), row("t2"), row(null));
        svc.attach(rows, true);
        assertEquals("ready", rows.get(0).get("traceSummaryStatus"));
        assertEquals("A title", rows.get(0).get("traceTitle"));
        assertEquals("none", rows.get(1).get("traceSummaryStatus"));
        assertFalse(rows.get(2).containsKey("traceSummaryStatus"));   // rows with no trace are untouched
    }

    @Test
    public void nonAdminsGetNoPromptDerivedText() {
        TraceSummaryService svc = new TraceSummaryService(ids -> Map.of("t1", stored("t1")));
        List<Map<String, Object>> rows = List.of(row("t1"));
        svc.attach(rows, false);
        assertEquals("restricted", rows.get(0).get("traceSummaryStatus"));
        assertFalse(rows.get(0).containsKey("traceTitle"));
        assertFalse(rows.get(0).containsKey("traceSummary"));
    }

    @Test
    public void failedLookupMarksRowsUnavailableAndDoesNotThrow() {
        TraceSummaryService svc = new TraceSummaryService(ids -> { throw new RuntimeException("mongo down"); });
        List<Map<String, Object>> rows = List.of(row("t1"));
        svc.attach(rows, true);
        assertEquals("unavailable", rows.get(0).get("traceSummaryStatus"));
    }

    @Test
    public void anUnexpectedFailureStillMarksTheUsableRowsUnavailable() {
        TraceSummaryService svc = new TraceSummaryService(ids -> new HashMap<>());
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(null);                 // a malformed row breaks the pass over the rows
        rows.add(row("t1"));
        svc.attach(rows, true);
        assertEquals("unavailable", rows.get(1).get("traceSummaryStatus"));
    }

    @Test
    public void chunksLookupsToTheDaoLimit() {
        List<Integer> sizes = new ArrayList<>();
        TraceSummaryService svc = new TraceSummaryService(ids -> { sizes.add(ids.size()); return new HashMap<>(); });
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < TraceSummaryDao.MAX_IDS_PER_QUERY + 1; i++) rows.add(row("t" + i));
        svc.attach(rows, true);
        assertEquals(2, sizes.size());
        assertEquals(TraceSummaryDao.MAX_IDS_PER_QUERY, (int) sizes.get(0));
    }

    @Test
    public void noRowsMeansNoLookup() {
        int[] calls = {0};
        new TraceSummaryService(ids -> { calls[0]++; return new HashMap<>(); }).attach(new ArrayList<>(), true);
        new TraceSummaryService(ids -> { calls[0]++; return new HashMap<>(); }).attach(List.of(row(null)), true);
        assertEquals(0, calls[0]);
    }

    @Test
    public void aRowThatOnlyCarriesAGuardrailFlagReadsAsNoSummary() {
        TraceSummary flagOnly = new TraceSummary();
        flagOnly.setId("t1"); flagOnly.setGuardrailViolated(true);
        TraceSummaryService svc = new TraceSummaryService(ids -> Map.of("t1", flagOnly));
        List<Map<String, Object>> rows = List.of(row("t1"));
        svc.attach(rows, true);
        assertEquals("none", rows.get(0).get("traceSummaryStatus"));
        assertFalse(rows.get(0).containsKey("traceTitle"));
    }
}
