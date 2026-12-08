package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.TraceSummary;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

@SuppressWarnings("unchecked")
public class UserActivityServiceTest {

    private static TraceSummary ts(String id, long latest) {
        TraceSummary s = new TraceSummary();
        s.setId(id); s.setLatestTs(latest); s.setTitle("title"); s.setSummary("summary");
        s.setTopics(List.of(new TraceSummary.Topic("technology", "backend")));
        return s;
    }

    private static List<TraceSummary> rows(int n) {
        List<TraceSummary> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(ts("t" + i, 1000 - i));
        return l;
    }

    @Test
    public void lookaheadRowProducesNextCursorAndIsNotReturned() {
        int[] asked = {0};
        Map<String, Object> out = UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> { asked[0] = limit; return rows(limit); },
            List.of("Alice"), null, true, 0, 5000, null, 3, true);
        assertEquals(4, asked[0]);                                  // limit + 1
        assertEquals(3, ((List<?>) out.get("entries")).size());
        assertNotNull(out.get("nextCursor"));
    }

    @Test
    public void lastPageHasNoCursor() {
        Map<String, Object> out = UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> rows(2),
            List.of("alice"), null, true, 0, 5000, null, 3, true);
        assertEquals(2, ((List<?>) out.get("entries")).size());
        assertNull(out.get("nextCursor"));
    }

    @Test
    public void cursorRoundTripsLatestTsAndIdForTheNextQuery() {
        Map<String, Object> first = UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> rows(limit),
            List.of("alice"), null, true, 0, 5000, null, 2, true);
        String cursor = (String) first.get("nextCursor");
        Object[] seen = new Object[2];
        UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> { seen[0] = ct; seen[1] = ci; return new ArrayList<>(); },
            List.of("alice"), null, true, 0, 5000, cursor, 2, true);
        assertEquals(999L, seen[0]);   // t1: the last row of the first page
        assertEquals("t1", seen[1]);
    }

    @Test
    public void cursorWithPipeInIdSurvives() {
        TraceSummary t = ts("a|b", 7);
        Object[] c = UserActivityService.decodeCursor(UserActivityService.encodeCursor(t));
        assertEquals(7L, c[0]);
        assertEquals("a|b", c[1]);
    }

    @Test(expected = IllegalArgumentException.class)
    public void tamperedCursorIsRejected() {
        UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> new ArrayList<>(),
            List.of("alice"), null, true, 0, 5000, "not-a-cursor!!", 2, true);
    }

    @Test
    public void nonAdminEntriesCarryNoTitleOrSummary() {
        Map<String, Object> out = UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> rows(1),
            List.of("alice"), null, true, 0, 5000, null, 5, false);
        Map<String, Object> entry = ((List<Map<String, Object>>) out.get("entries")).get(0);
        assertFalse(entry.containsKey("title"));
        assertFalse(entry.containsKey("summary"));
        assertEquals("t0", entry.get("traceId"));
    }

    @Test
    public void usernameIsMatchedLowerCasedAndLimitIsCapped() {
        Object[] user = {null};
        int[] asked = {0};
        UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> { user[0] = u; asked[0] = limit; return new ArrayList<>(); },
            List.of("Alice@Example.COM", "a.l@x.io"), null, true, 0, 5000, null, 500, true);
        assertEquals(List.of("alice@example.com", "a.l@x.io"), user[0]);
        assertEquals(UserActivityService.MAX_LIMIT + 1, asked[0]);
    }

    @Test
    public void guardrailFlagAndPoliciesAreReturnedToNonAdminsToo() {
        TraceSummary flagged = ts("t1", 1000);
        flagged.setGuardrailViolated(true);
        flagged.setGuardrailPolicies(List.of("A", "B"));
        Map<String, Object> out = UserActivityService.page((u, d, a, s, e, ct, ci, limit) -> List.of(flagged, ts("t2", 900)),
            List.of("alice"), null, true, 0, 5000, null, 5, false);
        List<Map<String, Object>> entries = (List<Map<String, Object>>) out.get("entries");
        assertEquals(true, entries.get(0).get("guardrailViolated"));
        assertEquals(List.of("A", "B"), entries.get(0).get("guardrailPolicies"));
        assertEquals(false, entries.get(1).get("guardrailViolated"));
        assertFalse(entries.get(0).containsKey("title"));          // prompt text still withheld
    }
}
