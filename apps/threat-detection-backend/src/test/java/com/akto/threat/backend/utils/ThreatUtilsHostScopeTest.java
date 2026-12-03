package com.akto.threat.backend.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.HostScope;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatSeverityWiseCountRequest;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.akto.threat.backend.service.ThreatApiService;
import com.mongodb.client.AggregateIterable;
import com.mongodb.client.MongoCursor;

public class ThreatUtilsHostScopeTest {

    @Test
    public void testHostAttributionMatch() {
        assertNull(ThreatUtils.hostAttributionMatch(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), false));

        Document hostsOnly = ThreatUtils.hostAttributionMatch(Collections.singletonList("agent.example.com"), Collections.emptyList(), Collections.emptyList(), false);
        assertEquals(new Document("host", new Document("$in", Collections.singletonList("agent.example.com"))), hostsOnly);

        // several conditions are ORed
        Document all = ThreatUtils.hostAttributionMatch(Collections.singletonList("agent.example.com"), Collections.singletonList("agent com"),
                Collections.singletonList("laptop1"), false);
        assertEquals(3, ((List<?>) all.get("$or")).size());
    }

    // The former $expr compared "<first segment> <last segment>" of the host to the key.
    private static boolean matchedByOldLooseKey(String host, String key) {
        String[] parts = host.split("\\.");
        return (parts[0] + " " + parts[parts.length - 1]).equals(key);
    }

    private static boolean matchedByNewLooseKey(String host, String key) {
        for (Document condition : ThreatUtils.looseHostKeyConditions(Collections.singletonList(key))) {
            if (((Pattern) condition.get("host")).matcher(host).find()) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void testLooseKeyRegexMatchesExactlyWhatTheKeyComparisonMatched() {
        List<String> hosts = Arrays.asList("dev.codex", "dev.ai-agent.codex", "dev.a.b.codex", "dev.codex.x", "dev2.ai-agent.codex",
                "xdev.ai-agent.codex", "dev.ai-agent.codex2", "dev.Codex", "dev-1.ai-agent.claude-cli", "a.b.c.d", "dev");
        List<String> keys = Arrays.asList("dev codex", "dev2 codex", "dev-1 claude-cli", "a d", "dev x", "dev.x codex");
        for (String host : hosts) {
            for (String key : keys) {
                assertEquals(matchedByOldLooseKey(host, key), matchedByNewLooseKey(host, key), host + " vs '" + key + "'");
            }
        }
    }

    @Test
    public void testLooseKeysAreGroupedPerDeviceAndMalformedKeysAreIgnored() {
        List<Document> conditions = ThreatUtils.looseHostKeyConditions(Arrays.asList("d1 a", "d1 b", "d2 a", "nospace", " lead", "trail "));
        assertEquals(2, conditions.size());
        assertEquals(0, ThreatUtils.looseHostKeyConditions(Collections.emptyList()).size());
    }

    @Test
    public void testDeviceWithRegexCharactersIsMatchedLiterally() {
        Pattern p = (Pattern) ThreatUtils.looseHostKeyConditions(Collections.singletonList("a.b+c codex")).get(0).get("host");
        assertTrue(p.matcher("a.b+c.ai-agent.codex").find());
        assertFalse(p.matcher("aXb+c.ai-agent.codex").find());
        assertFalse(p.matcher("a.bbc.ai-agent.codex").find());
    }

    @Test
    public void testClaudeConfigDeviceMatchesServicePartInAnyCaseButNotOtherDevices() {
        Pattern p = (Pattern) ThreatUtils.claudeConfigDeviceConditions(Collections.singletonList("laptop1")).get(0).get("host");
        assertTrue(p.matcher("laptop1.claude").find());
        assertTrue(p.matcher("laptop1.Claude").find());
        assertTrue(p.matcher("laptop1.claude-settings").find());
        assertFalse(p.matcher("laptop2.claude").find());
        assertFalse(p.matcher("laptop1.x.claude").find());
        assertFalse(p.matcher("laptop1.codex").find());
        assertEquals(0, ThreatUtils.claudeConfigDeviceConditions(Arrays.asList("", null)).size());
    }

    @Test
    public void testHostAttributionNeverUsesExpr() {
        Document match = ThreatUtils.hostAttributionMatch(Collections.singletonList("h.a.b"), Collections.singletonList("h b"),
                Collections.singletonList("laptop1"), false);
        assertFalse(match.toJson().contains("$expr"));
        assertTrue(ThreatUtils.hasHostAttributionOr(match));
        assertTrue(ThreatUtils.hasHostAttributionOr(new Document("$and", Arrays.asList(new Document("detectedAt", 1), match))));
        // a search-text $or (not host-only) is not a host attribution
        assertFalse(ThreatUtils.hasHostAttributionOr(new Document("$or", Arrays.asList(new Document("filterId", "x"), new Document("host", "y")))));
    }

    @Test
    public void testHostHintIsNotUsedUntilTheAccountsIndexesAreEnsured() {
        Document match = new Document("$and", Arrays.asList(
                new Document("$and", Arrays.asList(new Document(), ThreatUtils.hostAttributionMatch(
                        Collections.singletonList("h.a.b"), Collections.singletonList("h b"), Collections.emptyList(), false))),
                new Document("contextSource", "ENDPOINT")));
        assertNull(ThreatUtils.hostAttributionHint("account-never-indexed", match));
    }

    @Test
    public void testHostScopeWithNothingMatchesNothing() {
        Document match = ThreatUtils.hostScopeMatch(HostScope.newBuilder().build());
        assertEquals(new Document("host", new Document("$in", Collections.emptyList())), match);
    }

    @Test
    public void testAndHostScopeKeepsExistingConditions() {
        Document existing = new Document("x", 1);
        Document match = new Document("detectedAt", 5).append("$and", new ArrayList<>(Collections.singletonList(existing)));
        Document scope = new Document("host", "a");
        ThreatUtils.andHostScope(match, scope);
        assertEquals(Arrays.asList(existing, scope), match.get("$and"));
        assertEquals(5, match.get("detectedAt"));

        Document untouched = new Document("detectedAt", 5);
        ThreatUtils.andHostScope(untouched, null);
        assertEquals(new Document("detectedAt", 5), untouched);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testSeverityCountsUseTheHostScope() {
        MaliciousEventDao maliciousEventDao = mock(MaliciousEventDao.class);
        AggregateIterable<Document> aggregateIterable = mock(AggregateIterable.class);
        MongoCursor<Document> cursor = mock(MongoCursor.class);
        when(maliciousEventDao.aggregateRaw(eq("1000"), anyList())).thenReturn(aggregateIterable);
        when(aggregateIterable.maxTime(anyLong(), any(TimeUnit.class))).thenReturn(aggregateIterable);
        when(aggregateIterable.cursor()).thenReturn(cursor);
        ThreatApiService service = new ThreatApiService(maliciousEventDao);

        ThreatSeverityWiseCountRequest req = ThreatSeverityWiseCountRequest.newBuilder().setStartTs(1).setEndTs(2)
                .setHostScope(HostScope.newBuilder().addHosts("agent.example.com")).build();
        service.getSeverityWiseCount("1000", req, "AGENTIC");

        ArgumentCaptor<List<Document>> pipeline = ArgumentCaptor.forClass(List.class);
        verify(maliciousEventDao).aggregateRaw(eq("1000"), pipeline.capture());
        Document first = pipeline.getValue().get(0);
        assertEquals(new Document("$match", new Document("host", new Document("$in", Collections.singletonList("agent.example.com")))), first);

        // without a host scope the pipeline is unchanged (whole account)
        ThreatSeverityWiseCountRequest unscoped = ThreatSeverityWiseCountRequest.newBuilder().setStartTs(1).setEndTs(2).build();
        service.getSeverityWiseCount("1000", unscoped, "AGENTIC");
        verify(maliciousEventDao, org.mockito.Mockito.times(2)).aggregateRaw(eq("1000"), pipeline.capture());
        assertTrue(pipeline.getValue().stream().noneMatch(stage -> stage.toJson().contains("agent.example.com")));
    }
}
