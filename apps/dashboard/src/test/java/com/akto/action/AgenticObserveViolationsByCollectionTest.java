package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.akto.action.threat_detection.HostSeverityCount;
import com.akto.dto.ApiCollection;
import com.akto.service.insights.HostCollectionResolver;

public class AgenticObserveViolationsByCollectionTest {

    private static ApiCollection collection(int id, String hostName) {
        ApiCollection c = new ApiCollection();
        c.setId(id);
        c.setHostName(hostName);
        return c;
    }

    @Test
    public void drillDownUsesTheSameCollectionAliasesAsOverviewCounts() {
        HostCollectionResolver resolver = new HostCollectionResolver(Arrays.asList(
                collection(1, "dev.ai-agent.codex"), collection(2, "dev.ai-agent.codex-cli")));
        List<String> hosts = Arrays.asList("DEV.ai_agent.codex", "dev.ai-agent.codex-cli", "unmapped");
        assertEquals(Collections.singleton("DEV.ai_agent.codex"),
                AgenticObserveAction.matchingEventHosts(resolver, Collections.singleton(1), hosts, false));
        assertEquals(Collections.singleton("unmapped"),
                AgenticObserveAction.matchingEventHosts(resolver, Collections.emptySet(), hosts, true));
    }

    private static Map<String, Integer> counts(int critical, int high, int medium, int low) {
        Map<String, Integer> m = new HashMap<>();
        m.put("critical", critical);
        m.put("high", high);
        m.put("medium", medium);
        m.put("low", low);
        return m;
    }

    @Test
    public void hostCountsAreSummedPerCollectionAcrossHostsResolvingToIt() {
        HostCollectionResolver resolver = new HostCollectionResolver(Arrays.asList(
                collection(1, "dev.ai-agent.codex"), collection(2, "dev.cowork.workspace")));
        Map<String, Map<String, Integer>> byHost = new HashMap<>();
        byHost.put("dev.ai-agent.codex", counts(1, 0, 5, 0));
        byHost.put("dev.codex", counts(0, 2, 3, 1)); // 2-segment host: loose-joins to collection 1
        byHost.put("dev.cowork.workspace", counts(0, 0, 75, 0));
        byHost.put("unknown.ai-agent.nothing", counts(9, 9, 9, 9)); // matches no collection

        Map<String, Map<String, Integer>> out = AgenticObserveAction.attributeHostCounts(byHost, resolver);

        assertEquals(counts(1, 2, 8, 1), out.get("1"));
        assertEquals(counts(0, 0, 75, 0), out.get("2"));
        assertEquals(2, out.size());
    }

    @Test
    public void nullInputsAreSkippedNotFatal() {
        HostCollectionResolver resolver = new HostCollectionResolver(Collections.singletonList(collection(1, "a.b.c")));
        Map<String, Map<String, Integer>> byHost = new HashMap<>();
        byHost.put(null, counts(1, 1, 1, 1));
        byHost.put("a.b.c", null);
        assertTrue(AgenticObserveAction.attributeHostCounts(byHost, resolver).isEmpty());
        assertTrue(AgenticObserveAction.attributeHostCounts(null, resolver).isEmpty());
    }

    @Test
    public void limitedUserOnlySeesTheirOwnHosts() {
        List<HostSeverityCount> rows = Arrays.asList(
                new HostSeverityCount("mine.ai-agent.codex", 0, 0, 4, 0),
                new HostSeverityCount("theirs.ai-agent.codex", 0, 0, 100, 0));

        Map<String, Map<String, Integer>> limited = AgenticObserveAction.hostCountsFromRows(
                rows, new HashSet<>(Collections.singletonList("mine.ai-agent.codex")));
        assertEquals(1, limited.size());
        assertFalse(limited.containsKey("theirs.ai-agent.codex"));
        assertEquals(counts(0, 0, 4, 0), limited.get("mine.ai-agent.codex"));

        // a limited user with no visible hosts sees nothing (not everything)
        assertTrue(AgenticObserveAction.hostCountsFromRows(rows, Collections.emptySet()).isEmpty());
        // unrestricted users see all
        assertEquals(2, AgenticObserveAction.hostCountsFromRows(rows, null).size());
    }

    @Test
    public void rowsOfTheSameHostAreSummedAndBlankHostsDropped() {
        List<HostSeverityCount> rows = Arrays.asList(
                new HostSeverityCount("h.a.b", 1, 0, 2, 0),
                new HostSeverityCount("h.a.b", 0, 3, 0, 4),
                new HostSeverityCount(null, 5, 5, 5, 5));
        Map<String, Map<String, Integer>> out = AgenticObserveAction.hostCountsFromRows(rows, null);
        assertEquals(counts(1, 3, 2, 4), out.get("h.a.b"));
        assertNull(out.get(null));
    }
}
