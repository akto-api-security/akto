package com.akto.service.user_analysis;

import com.akto.dto.agentic_sessions.UserAnalysisData;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

@SuppressWarnings("unchecked")
public class UserSummaryServiceTest {

    private static UserAnalysisData doc(String svc, String dev, String summary, List<UserAnalysisData.SummaryRef> refs) {
        UserAnalysisData d = new UserAnalysisData();
        d.setId(new UserAnalysisData.UserAnalysisDataKey(svc, dev));
        d.setAiSummary(summary);
        d.setSummaryRefs(refs);
        d.setTotalInputTokens(10);
        d.setTotalOutputTokens(5);
        d.setLastUpdatedAt(99);
        Map<String, Map<String, Integer>> th = new HashMap<>();
        th.put("technology", new HashMap<>(Map.of("backend", 2)));
        d.setTopicHierarchy(th);
        return d;
    }

    private static UserAnalysisData.SummaryRef ref(String id, long ts) {
        return new UserAnalysisData.SummaryRef(id, "sess", ts, "title " + id, "summary " + id);
    }

    @Test
    public void oneBlockPerAppWithMergedTokensAndTopics() {
        Map<String, Object> out = UserSummaryService.build(List.of(
            doc("cursor", "d1", "A", new ArrayList<>()), doc("claude", "d1", "B", new ArrayList<>())), true);
        assertEquals(2, ((List<?>) out.get("apps")).size());
        assertEquals(20L, out.get("totalInputTokens"));
        assertEquals(10L, out.get("totalOutputTokens"));
        Map<String, Map<String, Integer>> topics = (Map<String, Map<String, Integer>>) out.get("topicHierarchy");
        assertEquals(4, (int) topics.get("technology").get("backend"));
    }

    @Test
    public void refsAreDeduplicatedNewestFirstAndCapped() {
        List<UserAnalysisData.SummaryRef> refs = new ArrayList<>();
        for (int i = 1; i <= 8; i++) refs.add(ref("t" + i, i));
        refs.add(ref("t8", 100));   // duplicate id
        Map<String, Object> out = UserSummaryService.build(List.of(doc("s", "d", "A", refs)), true);
        List<Map<String, Object>> r = (List<Map<String, Object>>) ((Map<String, Object>) ((List<?>) out.get("apps")).get(0)).get("refs");
        assertEquals(UserSummaryService.MAX_REFS_PER_APP, r.size());
        assertEquals("t8", r.get(0).get("traceId"));
        assertEquals(100L, r.get(0).get("timestampMs"));
        long seenT8 = r.stream().filter(m -> "t8".equals(m.get("traceId"))).count();
        assertEquals(1, seenT8);
    }

    @Test
    public void nonAdminGetsIdsAndTimesButNoPromptDerivedRefText() {
        Map<String, Object> out = UserSummaryService.build(
            List.of(doc("s", "d", "A", List.of(ref("t1", 1)))), false);
        Map<String, Object> r = ((List<Map<String, Object>>) ((Map<String, Object>) ((List<?>) out.get("apps")).get(0)).get("refs")).get(0);
        assertEquals("t1", r.get("traceId"));
        assertFalse(r.containsKey("title"));
        assertFalse(r.containsKey("summary"));
    }

    @Test
    public void documentsWrittenByOlderBuildsHaveNoRefsAndStillRender() {
        UserAnalysisData old = doc("s", "d", "legacy sentence", null);
        Map<String, Object> out = UserSummaryService.build(List.of(old), true);
        Map<String, Object> app = (Map<String, Object>) ((List<?>) out.get("apps")).get(0);
        assertEquals("legacy sentence", app.get("summary"));
        assertTrue(((List<?>) app.get("refs")).isEmpty());
        assertEquals(99L, app.get("summaryUpdatedAt"));   // falls back to lastUpdatedAt
    }

    @Test
    public void noDocumentsIsAnEmptyShapeNotAnError() {
        Map<String, Object> out = UserSummaryService.build(new ArrayList<>(), true);
        assertTrue(((List<?>) out.get("apps")).isEmpty());
    }
}
