package com.akto.service.posture;

import com.akto.dto.ApiCollection;
import com.akto.dto.ApiCollectionStats.Tab;
import com.akto.dto.ApiInfo;
import com.akto.dto.GuardrailPolicies;
import com.akto.dto.nhi_governance.NhiIdentity;
import com.akto.dto.traffic.CollectionTags;
import com.akto.dto.type.URLMethods;
import com.akto.service.insights.InsightContext;
import com.akto.service.insights.InsightDataBundle;
import com.akto.util.Constants;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.BasicDBObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

// Pure: compose() takes everything it needs, so no Mongo is involved.
public class TestArgusInventoryService {

    private static final int NOW = 1_800_000_000;
    private static final int DAY = 86400;

    private static ApiCollection agent(int id, String host, double risk, int createdDaysAgo, String... tags) {
        ApiCollection c = new ApiCollection(id, host, NOW - createdDaysAgo * DAY, new HashSet<>(), host, 0, false, true);
        List<CollectionTags> tagList = new ArrayList<>();
        tagList.add(new CollectionTags(0, Constants.AKTO_GEN_AI_TAG, "AI Agent", CollectionTags.TagSource.KUBERNETES));
        for (int i = 0; i < tags.length; i += 2) tagList.add(new CollectionTags(0, tags[i], tags[i + 1], CollectionTags.TagSource.KUBERNETES));
        c.setTagsList(tagList);
        c.setPostureScore(risk);
        return c;
    }

    private static ApiInfo tool(int collectionId, String name, String capability) {
        ApiInfo info = new ApiInfo(collectionId, "/mcp/tools/call/" + name, URLMethods.Method.POST);
        info.setToolInfo(new ApiInfo.ToolInfo(capability, NOW));
        return info;
    }

    private static GuardrailPolicies policyForAll() {
        GuardrailPolicies p = new GuardrailPolicies();
        p.setApplyToAllServers(true);
        return p;
    }

    private static InsightDataBundle bundle(List<ApiCollection> collections, boolean withPolicy) {
        InsightContext ctx = new InsightContext(1_000_000, 1, CONTEXT_SOURCE.AGENTIC, 0, NOW);
        return new InsightDataBundle(ctx, collections, new HashMap<>(), new HashMap<>(), new HashMap<>(),
                new ArrayList<>(), withPolicy ? Collections.singletonList(policyForAll()) : new ArrayList<>(), new HashSet<>(), new HashMap<>(),
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                true, new ArrayList<>(), new HashMap<>(), null, null);
    }

    private static ArgusInventoryService inventory(List<ApiCollection> collections, boolean withPolicy,
                                                   Map<Integer, Integer> lastSeen, Map<Integer, List<ApiInfo>> tools) {
        InsightDataBundle bundle = bundle(collections, withPolicy);
        List<ArgusInventoryRow> rows = ArgusInventorySource.compose(ArgusDiscoveryService.assetsIn(collections), bundle, tools, ArgusInventoryDetails.builder().lastSeen(lastSeen).build(), NOW);
        return new ArgusInventoryService(rows, NOW);
    }

    private static Map<Integer, Integer> seenToday(int... ids) {
        Map<Integer, Integer> seen = new HashMap<>();
        for (int id : ids) seen.put(id, NOW - 100);
        return seen;
    }

    private static ArgusInventoryService.Query query() {
        ArgusInventoryService.Query q = new ArgusInventoryService.Query();
        q.setLimit(50);
        return q;
    }

    @SuppressWarnings("unchecked")
    private static List<String> names(BasicDBObject page) {
        return ((List<BasicDBObject>) page.get("agents")).stream().map(r -> r.getString("name")).collect(Collectors.toList());
    }

    @Test
    public void atRiskIsTheHighScoreWhetherOrNotItIsActive() {
        // 1: high and active, 2: high but quiet, 3: low and covered with traffic.
        List<ApiCollection> all = Arrays.asList(agent(1, "high-active", 80, 90), agent(2, "high-quiet", 80, 90), agent(3, "low-ok", 10, 90));
        BasicDBObject summary = inventory(all, true, seenToday(1, 3), new HashMap<>()).buildSummary();

        Map<String, Long> groups = new HashMap<>();
        ((List<BasicDBObject>) summary.get("posture")).forEach(g -> groups.put(g.getString("key"), g.getLong("count")));
        BasicDBObject counts = (BasicDBObject) summary.get("counts");
        assertEquals("a quiet high-risk asset still has access, so it is at risk", 2L, (long) groups.get("atRisk"));
        assertEquals("at risk is the Posture page's High-Risk Agents count", counts.getLong("high"), (long) groups.get("atRisk"));
        assertEquals(0L, (long) groups.get("attention"));
        assertEquals(1L, (long) groups.get("healthy"));
        assertEquals(1L, counts.getLong("dormant"));
    }

    @Test
    public void aLowScoreWithAWarningSignNeedsAttention() {
        List<ApiCollection> all = Arrays.asList(agent(1, "low-quiet", 10, 90), agent(2, "low-ok", 10, 90));
        BasicDBObject summary = inventory(all, true, seenToday(2), new HashMap<>()).buildSummary();

        Map<String, Long> groups = new HashMap<>();
        ((List<BasicDBObject>) summary.get("posture")).forEach(g -> groups.put(g.getString("key"), g.getLong("count")));
        assertEquals(0L, (long) groups.get("atRisk"));
        assertEquals(1L, (long) groups.get("attention"));
        assertEquals(1L, (long) groups.get("healthy"));
    }

    @Test
    public void teamsComeFromTagsAndNoTeamLeadsTheList() {
        List<ApiCollection> all = Arrays.asList(
                agent(1, "a", 80, 90, "team", "Payments"),
                agent(2, "b", 20, 90, "team", "Payments", "team", "Support"),
                agent(3, "c", 70, 90));
        BasicDBObject summary = inventory(all, true, seenToday(1, 2, 3), new HashMap<>()).buildSummary();

        @SuppressWarnings("unchecked")
        List<BasicDBObject> teams = (List<BasicDBObject>) summary.get("teams");
        assertEquals("No owning team", teams.get(0).getString("name"));
        assertEquals(1, teams.get(0).getInt("total"));
        assertEquals("Payments", teams.get(1).getString("name"));
        assertEquals("an agent with two owners counts for each", 2, teams.get(1).getInt("total"));
        assertEquals(1L, ((BasicDBObject) summary.get("counts")).getLong("noTeamHigh"));
    }

    @Test
    public void thePageFiltersSortsSearchesAndPages() {
        List<ApiCollection> all = Arrays.asList(
                agent(1, "refund-agent", 90, 90, "team", "Payments", "source", "N8N"),
                agent(2, "faq-bot", 30, 90, "source", "N8N"),
                agent(3, "ops-agent", 60, 3));
        Map<Integer, List<ApiInfo>> tools = new HashMap<>();
        tools.put(1, Arrays.asList(tool(1, "issue_refund", "CRITICAL_RESOURCE_WRITE"), tool(1, "get_order", "SAFE")));
        ArgusInventoryService inv = inventory(all, true, seenToday(1, 2, 3), tools);

        assertEquals("riskiest first by default", Arrays.asList("refund-agent", "ops-agent", "faq-bot"), names(inv.pageAgents(query())));

        ArgusInventoryService.Query noTeam = query();
        noTeam.setTeam("none");
        assertEquals(Arrays.asList("ops-agent", "faq-bot"), names(inv.pageAgents(noTeam)));

        ArgusInventoryService.Query newThisWeek = query();
        newThisWeek.setFlag("new");
        assertEquals(Collections.singletonList("ops-agent"), names(inv.pageAgents(newThisWeek)));

        ArgusInventoryService.Query platform = query();
        platform.setPlatforms(Collections.singletonList("n8n"));
        assertEquals(Arrays.asList("refund-agent", "faq-bot"), names(inv.pageAgents(platform)));

        ArgusInventoryService.Query byTool = query();
        byTool.setTool("issue_refund");
        assertEquals(Collections.singletonList("refund-agent"), names(inv.pageAgents(byTool)));

        ArgusInventoryService.Query search = query();
        search.setText("PAYMENTS");
        assertEquals("search covers the team", Collections.singletonList("refund-agent"), names(inv.pageAgents(search)));

        ArgusInventoryService.Query oldestFirst = query();
        oldestFirst.setSortKey("createdTs");
        oldestFirst.setSortOrder(-1);
        assertEquals("sortOrder -1 is descending", "ops-agent", names(inv.pageAgents(oldestFirst)).get(0));

        ArgusInventoryService.Query second = query();
        second.setSkip(1);
        second.setLimit(1);
        BasicDBObject page = inv.pageAgents(second);
        assertEquals(Collections.singletonList("ops-agent"), names(page));
        assertEquals("total is the whole match, not the page", 3, page.getInt("total"));
    }

    @Test
    public void toolsAreCountedAndOnlyNonSafeOnesArePrivileged() {
        Map<Integer, List<ApiInfo>> tools = new HashMap<>();
        tools.put(1, Arrays.asList(tool(1, "issue_refund", "CRITICAL_RESOURCE_WRITE"), tool(1, "get_order", "SAFE"),
                new ApiInfo(1, "/mcp/tools/list", URLMethods.Method.POST)));
        ArgusInventoryService inv = inventory(Collections.singletonList(agent(1, "a", 50, 90)), true, seenToday(1), tools);

        @SuppressWarnings("unchecked")
        BasicDBObject row = ((List<BasicDBObject>) inv.pageAgents(query()).get("agents")).get(0);
        assertEquals(3, row.getInt("tools"));
        assertEquals(1, row.getInt("privileged"));

        @SuppressWarnings("unchecked")
        List<String> toolNames = ((List<BasicDBObject>) inv.buildSummary().get("tools")).stream().map(t -> t.getString("name")).collect(Collectors.toList());
        assertTrue("privileged tools come first, and the MCP list method is not a tool name", toolNames.equals(Arrays.asList("issue_refund", "get_order")));
    }

    @Test
    public void recentCarriesWhetherAPolicyIsAttached() {
        BasicDBObject summary = inventory(Collections.singletonList(agent(1, "a", 10, 1)), false, seenToday(1), new HashMap<>()).buildSummary();

        @SuppressWarnings("unchecked")
        BasicDBObject recent = ((List<BasicDBObject>) summary.get("recent")).get(0);
        assertEquals(0, recent.getInt("policies"));
        assertEquals(1L, ((BasicDBObject) summary.get("counts")).getLong("noPolicy"));
    }

    @Test
    public void quietIdentitiesCarryWhatTheRowNeeds() {
        NhiIdentity identity = new NhiIdentity("svc-token", "API_KEY", "AGENTIC", "billing-agent");
        identity.setLastUsedAt(NOW - 60 * DAY);
        identity.setAccessLevel("write");

        BasicDBObject quiet = ArgusInventorySource.quietOf(7, Collections.singletonList(identity));

        assertEquals(7L, quiet.getLong("total"));
        @SuppressWarnings("unchecked")
        BasicDBObject item = ((List<BasicDBObject>) quiet.get("items")).get(0);
        assertEquals("svc-token", item.getString("name"));
        assertEquals("billing-agent", item.getString("agentName"));
        assertEquals(NOW - 60 * DAY, item.getInt("lastUsedTs"));
    }

    private static ArgusInventoryRow.ArgusInventoryRowBuilder row() {
        return ArgusInventoryRow.builder().teams(Collections.emptyList()).toolNames(Collections.emptyList()).policies(1);
    }

    @Test
    public void lastUsedBucketsFollowTheDaysSinceTraffic() {
        assertEquals("never", row().seenTs(0).build().lastUsed(NOW));
        assertEquals("today", row().seenTs(NOW - 100).build().lastUsed(NOW));
        assertEquals("w", row().seenTs(NOW - 7 * DAY).build().lastUsed(NOW));
        assertEquals("m", row().seenTs(NOW - 8 * DAY).build().lastUsed(NOW));
        assertEquals("q", row().seenTs(NOW - 90 * DAY).build().lastUsed(NOW));
        assertEquals("old", row().seenTs(NOW - 91 * DAY).build().lastUsed(NOW));
    }

    @Test
    public void everyFlagIsOneRuleOverTheRowsFacts() {
        ArgusInventoryRow shadowWithData = row().shadow(true).sensitive(true).build();
        assertTrue(shadowWithData.matchesFlag("comboShadow"));
        assertTrue("shadow alone is not the combination", !row().shadow(true).build().matchesFlag("comboShadow"));
        assertTrue(row().exposed(true).dangerous(true).build().matchesFlag("comboExposed"));
        assertTrue(row().dormant(true).privileged(2).build().matchesFlag("comboDormant"));
        assertTrue(row().unreviewed(true).privileged(2).build().matchesFlag("comboUnreviewed"));
        assertTrue(row().policies(0).build().matchesFlag("noPolicy"));
        assertTrue(row().build().matchesFlag("noTeam"));
        assertTrue(row().newTools(2).build().matchesFlag("newTools"));
        assertTrue(!row().build().matchesFlag("newTools"));
        assertTrue(row().newPrivilegedTools(1).build().matchesFlag("newPrivilegedTools"));
        assertTrue("an unknown flag matches nothing", !row().build().matchesFlag("nope"));
    }

    @Test
    public void postureIsAtRiskWithAHighScoreWhetherOrNotItHasTraffic() {
        assertEquals(ArgusInventoryRow.AT_RISK, row().risk(80).build().posture());
        assertEquals("a high score with no traffic still has access", ArgusInventoryRow.AT_RISK, row().risk(80).dormant(true).build().posture());
        assertEquals("a low score with no traffic needs attention", ArgusInventoryRow.ATTENTION, row().risk(10).dormant(true).build().posture());
        assertEquals("a warning sign needs attention", ArgusInventoryRow.ATTENTION, row().risk(10).exposed(true).build().posture());
        assertEquals("no policy needs attention", ArgusInventoryRow.ATTENTION, row().risk(10).policies(0).build().posture());
        assertEquals(ArgusInventoryRow.HEALTHY, row().risk(10).build().posture());
    }

    @Test
    public void thePostureFilterNarrowsAFlagSetOnThePage() {
        // 1: high and active, 2: low but quiet, 3: low and covered, 4: low and created this week.
        List<ApiCollection> all = Arrays.asList(agent(1, "high-active", 80, 90), agent(2, "low-quiet", 10, 90), agent(3, "low-ok", 10, 90), agent(4, "new-low", 10, 3));
        ArgusInventoryService inv = inventory(all, true, seenToday(1, 3, 4), new HashMap<>());

        ArgusInventoryService.Query attention = query();
        attention.setPosture("attention");
        assertEquals(Collections.singletonList("low-quiet"), names(inv.pageAgents(attention)));

        ArgusInventoryService.Query newAndHealthy = query();
        newAndHealthy.setFlag("new");
        newAndHealthy.setPosture("healthy");
        assertEquals("the flag and the posture both have to match", Collections.singletonList("new-low"), names(inv.pageAgents(newAndHealthy)));

        ArgusInventoryService.Query newAndAtRisk = query();
        newAndAtRisk.setFlag("new");
        newAndAtRisk.setPosture("atRisk");
        assertEquals(0, inv.pageAgents(newAndAtRisk).getInt("total"));
    }

    @Test
    public void anUnknownFlagOnThePageMatchesNothing() {
        ArgusInventoryService inv = inventory(Collections.singletonList(agent(1, "a", 50, 90)), true, seenToday(1), new HashMap<>());
        ArgusInventoryService.Query unknown = query();
        unknown.setFlag("nope");
        assertEquals(0, inv.pageAgents(unknown).getInt("total"));
    }

    private static ApiCollection serverAsset(int id, String host, double risk, String... tags) {
        ApiCollection c = new ApiCollection(id, host, NOW - 90 * DAY, new HashSet<>(), host, 0, false, true);
        List<CollectionTags> tagList = new ArrayList<>();
        tagList.add(new CollectionTags(0, Constants.AKTO_MCP_SERVER_TAG, "MCP Server", CollectionTags.TagSource.KUBERNETES));
        for (int i = 0; i < tags.length; i += 2) tagList.add(new CollectionTags(0, tags[i], tags[i + 1], CollectionTags.TagSource.KUBERNETES));
        c.setTagsList(tagList);
        c.setPostureScore(risk);
        return c;
    }

    private static ApiCollection withScore(ApiCollection c, String subScore, int value) {
        c.setPostureSubScores(new HashMap<>(Collections.singletonMap(subScore, value)));
        return c;
    }

    @Test
    public void everyTodoCountEqualsTheTableFilterItNames() {
        ApiCollection shadow = agent(1, "shadow-agent", 80, 90);
        ApiCollection exposedServer = withScore(serverAsset(2, "open-mcp", 60), "accessAuth", 100);
        ApiCollection exposedAgent = withScore(agent(3, "open-agent", 60, 90), "accessAuth", 100);
        ApiCollection malicious = serverAsset(4, "bad-mcp", 70, Constants.AKTO_MALICIOUS_MCP_SERVER_TAG, "true");
        ApiCollection dangerous = withScore(agent(5, "can-delete", 40, 90), "overprivilegedTools", 70);
        ApiCollection idle = agent(6, "idle", 10, 90);
        ApiCollection fresh = agent(7, "fresh-agent", 10, 2);
        ApiCollection observed = agent(8, "observed-agent", 10, 90, Constants.AKTO_GUARDRAIL_MODE, Constants.AKTO_GUARDRAIL_MODE_OBSERVE);
        List<ApiCollection> all = Arrays.asList(shadow, exposedServer, exposedAgent, malicious, dangerous, idle, fresh, observed);

        Map<Integer, List<String>> sensitive = new HashMap<>();
        sensitive.put(1, Collections.singletonList("EMAIL"));
        InsightContext ctx = new InsightContext(1_000_000, 1, CONTEXT_SOURCE.AGENTIC, 0, NOW);
        InsightDataBundle bundle = new InsightDataBundle(ctx, all, new HashMap<>(), new HashMap<>(), new HashMap<>(),
                new ArrayList<>(), new ArrayList<>(), new HashSet<>(), sensitive,
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                true, new ArrayList<>(), new HashMap<>(), null, null);
        Map<Integer, Integer> lastSeen = seenToday(1, 2, 3, 4, 5, 7, 8);
        lastSeen.put(6, NOW - 40 * DAY);
        List<ApiCollection> assets = ArgusDiscoveryService.assetsIn(all);

        List<ArgusInventoryRow> rows = ArgusInventorySource.compose(assets, bundle, new HashMap<>(), ArgusInventoryDetails.builder().lastSeen(lastSeen).build(), NOW);
        @SuppressWarnings("unchecked")
        List<BasicDBObject> todos = (List<BasicDBObject>) new ArgusDiscoveryService().compose(assets, bundle, lastSeen, 0, 0, NOW).get("todos");

        assertTrue("the data should produce every kind of to-do", todos.size() >= 6);
        for (BasicDBObject todo : todos) {
            String type = todo.getString("type");
            long listed = rows.stream().filter(r -> r.matchesFlag(todo.getString("flag")) && (type == null || r.getType().equals(type))).count();
            assertEquals(todo.getString("id") + " lists the same assets the Review button opens", todo.getInt("count"), listed);

            @SuppressWarnings("unchecked")
            List<String> chips = (List<String>) todo.get("chips");
            @SuppressWarnings("unchecked")
            List<BasicDBObject> chipFilters = (List<BasicDBObject>) todo.get("chipFilters");
            assertEquals("every chip names its filter", chips.size(), chipFilters.size());
            for (int i = 0; i < chips.size(); i++) {
                String chipType = chipFilters.get(i).getString("type");
                String chipFlag = chipFilters.get(i).getString("flag");
                long chipListed = rows.stream().filter(r -> r.matchesFlag(chipFlag) && (chipType == null || r.getType().equals(chipType))).count();
                assertEquals(todo.getString("id") + " chip '" + chips.get(i) + "' lists what it counts", Long.parseLong(chips.get(i).split(" ")[0]), chipListed);
            }
        }
        long chipCount = todos.stream().mapToLong(t -> ((List<?>) t.get("chips")).size()).sum();
        assertTrue("the data should produce several chips", chipCount >= 3);
    }

    @Test
    public void anEnvironmentScopesTheAssets() {
        ApiCollection prod = agent(1, "prod-agent", 80, 90);
        ApiCollection staging = agent(2, "staging-agent", 80, 90);
        staging.getTagsList().add(new CollectionTags(0, Constants.AKTO_ENV_TYPE_TAG, "STAGING", CollectionTags.TagSource.KUBERNETES));
        List<ApiCollection> all = Arrays.asList(prod, staging);

        assertEquals(2, ArgusDiscoveryService.assetsIn(all, "all").size());
        assertEquals(2, ArgusDiscoveryService.assetsIn(all, null).size());
        assertEquals(Collections.singletonList(1), ArgusDiscoveryService.assetsIn(all, "production").stream().map(ApiCollection::getId).collect(Collectors.toList()));
        assertEquals(Collections.singletonList(2), ArgusDiscoveryService.assetsIn(all, "staging").stream().map(ApiCollection::getId).collect(Collectors.toList()));
        assertEquals(0, ArgusDiscoveryService.assetsIn(all, "development").size());
    }

    private static InsightDataBundle bundleFor(List<ApiCollection> collections) {
        InsightContext ctx = new InsightContext(1_000_000, 1, CONTEXT_SOURCE.AGENTIC, 0, NOW);
        return new InsightDataBundle(ctx, collections, new HashMap<>(), new HashMap<>(), new HashMap<>(),
                new ArrayList<>(), Collections.singletonList(policyForAll()), new HashSet<>(), new HashMap<>(),
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                true, new ArrayList<>(), new HashMap<>(), null, null);
    }

    private static ArgusInventoryService withDetails(List<ApiCollection> all, ArgusInventoryDetails details) {
        List<ArgusInventoryRow> rows = ArgusInventorySource.compose(ArgusDiscoveryService.assetsIn(all), bundleFor(all), new HashMap<>(), details, NOW);
        return new ArgusInventoryService(rows, NOW);
    }

    @SuppressWarnings("unchecked")
    @Test
    public void theTableCarriesTheColumnsTheOldCollectionsPageHad() {
        ApiCollection c = agent(1, "refund-agent", 80, 90, "env-x", "y");
        c.setDescription("Refunds orders");
        c.setIsOutOfTestingScope(true);
        c.setAccessType("Public");
        Map<Integer, Map<String, Integer>> issues = new HashMap<>();
        issues.put(1, Collections.singletonMap("HIGH", 2));
        Map<Integer, List<String>> sensitive = new HashMap<>();
        sensitive.put(1, Collections.singletonList("EMAIL"));
        ArgusInventoryDetails details = ArgusInventoryDetails.builder().endpoints(Collections.singletonMap(1, 20)).tested(Collections.singletonMap(1, 7))
                .lastTested(Collections.singletonMap(1, NOW - 3 * DAY)).issues(issues).sensitive(sensitive).build();

        BasicDBObject row = ((List<BasicDBObject>) withDetails(Collections.singletonList(c), details).pageAgents(query()).get("agents")).get(0);

        assertEquals("Refunds orders", row.getString("description"));
        assertTrue(row.getBoolean("outOfTestingScope"));
        assertEquals("Public", row.getString("accessType"));
        assertTrue("every tag is listed", ((List<BasicDBObject>) row.get("tags")).stream().anyMatch(t -> "env-x".equals(t.getString("keyName")) && "y".equals(t.getString("value"))));
        assertEquals(Collections.singletonList("EMAIL"), row.get("sensitiveTypes"));
        assertEquals(2, ((Map<String, Integer>) row.get("issues")).get("HIGH").intValue());
        assertEquals(20, row.getInt("endpoints"));
        assertEquals(7, row.getInt("testedEndpoints"));
        assertEquals("7 of 20 endpoints is 35%", 35, row.getInt("coverage"));
        assertEquals(NOW - 3 * DAY, row.getInt("lastTestedTs"));
    }

    @Test
    public void coverageIsCappedAtAHundredAndNullWhenThereAreNoStats() {
        assertEquals(100, row().endpoints(5).testedEndpoints(9).build().coverage());
        assertEquals("no endpoints is no coverage", 0, row().endpoints(0).testedEndpoints(0).build().coverage());
        assertEquals(34, row().endpoints(3).testedEndpoints(1).build().coverage());

        List<ApiCollection> all = Collections.singletonList(agent(1, "a", 10, 90));
        BasicDBObject unknown = (BasicDBObject) ((List<?>) withDetails(all, ArgusInventoryDetails.builder().tested(Collections.singletonMap(1, 3)).build()).pageAgents(query()).get("agents")).get(0);
        assertEquals("a collection with no stats row has no endpoint count, so its coverage is unknown, not 0%", null, unknown.get("coverage"));
    }

    @Test
    public void theTableSortsByLastTestedAndCoverageAndSearchesDescriptionAndTags() {
        ApiCollection tested = agent(1, "tested-recently", 10, 90, "owner-tag", "alpha");
        tested.setDescription("handles refunds");
        ApiCollection stale = agent(2, "tested-long-ago", 20, 90);
        Map<Integer, Integer> lastTested = new HashMap<>();
        lastTested.put(1, NOW - DAY);
        lastTested.put(2, NOW - 60 * DAY);
        Map<Integer, Integer> endpoints = new HashMap<>();
        endpoints.put(1, 10);
        endpoints.put(2, 10);
        Map<Integer, Integer> testedCount = new HashMap<>();
        testedCount.put(1, 9);
        testedCount.put(2, 1);
        ArgusInventoryService inv = withDetails(Arrays.asList(tested, stale),
                ArgusInventoryDetails.builder().endpoints(endpoints).tested(testedCount).lastTested(lastTested).build());

        ArgusInventoryService.Query byTested = query();
        byTested.setSortKey("lastTestedTs");
        assertEquals(Arrays.asList("tested-recently", "tested-long-ago"), names(inv.pageAgents(byTested)));
        byTested.setSortOrder(1);
        assertEquals(Arrays.asList("tested-long-ago", "tested-recently"), names(inv.pageAgents(byTested)));

        ArgusInventoryService.Query byCoverage = query();
        byCoverage.setSortKey("coverage");
        assertEquals(Arrays.asList("tested-recently", "tested-long-ago"), names(inv.pageAgents(byCoverage)));

        ArgusInventoryService.Query bySearch = query();
        bySearch.setText("refunds");
        assertEquals("the description is searched", Collections.singletonList("tested-recently"), names(inv.pageAgents(bySearch)));
        bySearch.setText("owner-tag=alpha");
        assertEquals("a tag is searched", Collections.singletonList("tested-recently"), names(inv.pageAgents(bySearch)));
    }

    // Four assets with different coverage, issues, tags, sensitive data, scope and access type, to filter and sort on.
    private static ArgusInventoryService columnsFixture() {
        ApiCollection a = agent(1, "alpha", 90, 90, "env", "prod", "team", "Payments");
        ApiCollection b = agent(2, "bravo", 60, 90, "env", "staging");
        b.setIsOutOfTestingScope(true);
        b.setAccessType("Public");
        b.setDescription("zeta description");
        ApiCollection c = agent(3, "charlie", 30, 90);
        ApiCollection d = agent(4, "delta", 10, 90);
        Map<Integer, Integer> endpoints = new HashMap<>();
        endpoints.put(1, 10); endpoints.put(2, 40); endpoints.put(3, 5); endpoints.put(4, 0);
        Map<Integer, Integer> tested = new HashMap<>();
        tested.put(1, 10); tested.put(2, 30); tested.put(3, 0);
        Map<Integer, Integer> lastTested = new HashMap<>();
        lastTested.put(1, NOW - 2 * DAY); lastTested.put(2, NOW - 20 * DAY); lastTested.put(3, NOW - 90 * DAY);
        Map<Integer, Map<String, Integer>> issues = new HashMap<>();
        Map<String, Integer> alphaIssues = new HashMap<>();
        alphaIssues.put("CRITICAL", 1);
        issues.put(1, alphaIssues);
        issues.put(2, Collections.singletonMap("HIGH", 9));
        Map<Integer, List<String>> sensitive = new HashMap<>();
        sensitive.put(1, Arrays.asList("EMAIL", "SSN"));
        sensitive.put(2, Collections.singletonList("EMAIL"));
        return withDetails(Arrays.asList(a, b, c, d), ArgusInventoryDetails.builder().endpoints(endpoints).tested(tested).lastTested(lastTested).issues(issues).sensitive(sensitive).build());
    }

    private static List<String> filtered(ArgusInventoryService inv, java.util.function.Consumer<ArgusInventoryService.Query> narrow) {
        ArgusInventoryService.Query q = query();
        narrow.accept(q);
        return names(inv.pageAgents(q));
    }

    @Test
    public void everyTableFilterNarrowsOnItsOwnColumn() {
        ArgusInventoryService inv = columnsFixture();
        assertEquals(Collections.singletonList("alpha"), filtered(inv, q -> q.setTeams(Collections.singletonList("Payments"))));
        assertEquals("the no-team choice finds assets with no team", Arrays.asList("bravo", "charlie", "delta"), filtered(inv, q -> q.setTeams(Collections.singletonList("none"))).stream().sorted().collect(java.util.stream.Collectors.toList()));
        assertEquals(Collections.singletonList("bravo"), filtered(inv, q -> q.setTags(Collections.singletonList("env=staging"))));
        assertEquals(Arrays.asList("alpha", "bravo"), filtered(inv, q -> q.setSensitive(Collections.singletonList("EMAIL"))));
        assertEquals(Collections.singletonList("alpha"), filtered(inv, q -> q.setSensitive(Collections.singletonList("SSN"))));
        assertEquals(Collections.singletonList("alpha"), filtered(inv, q -> q.setSeverities(Collections.singletonList("CRITICAL"))));
        assertEquals(Arrays.asList("alpha", "bravo"), filtered(inv, q -> q.setSeverities(Arrays.asList("CRITICAL", "HIGH"))));
        assertEquals("the coverage bands", Collections.singletonList("alpha"), filtered(inv, q -> q.setCoverageBand("full")));
        assertEquals(Collections.singletonList("bravo"), filtered(inv, q -> q.setCoverageBand("high")));
        assertEquals(Arrays.asList("charlie", "delta"), filtered(inv, q -> q.setCoverageBand("none")).stream().sorted().collect(java.util.stream.Collectors.toList()));
        assertEquals(Collections.singletonList("alpha"), filtered(inv, q -> q.setTestedBand("week")));
        assertEquals(Collections.singletonList("bravo"), filtered(inv, q -> q.setTestedBand("month")));
        assertEquals(Collections.singletonList("charlie"), filtered(inv, q -> q.setTestedBand("older")));
        assertEquals(Collections.singletonList("delta"), filtered(inv, q -> q.setTestedBand("never")));
        assertEquals(Collections.singletonList("bravo"), filtered(inv, q -> q.setOutOfScope("yes")));
        assertEquals(3, filtered(inv, q -> q.setOutOfScope("no")).size());
        assertEquals(Collections.singletonList("bravo"), filtered(inv, q -> q.setAccessTypes(Collections.singletonList("Public"))));
        assertEquals("an asset with no access type is No Access Type", 3, filtered(inv, q -> q.setAccessTypes(Collections.singletonList("No Access Type"))).size());
        assertEquals("filters narrow each other", Collections.singletonList("alpha"), filtered(inv, q -> {
            q.setSensitive(Collections.singletonList("EMAIL"));
            q.setSeverities(Collections.singletonList("CRITICAL"));
        }));
    }

    @Test
    public void everyColumnSortsAndTotalComponentsIsEveryEndpoint() {
        ArgusInventoryService inv = columnsFixture();
        java.util.function.BiFunction<String, Integer, List<String>> sorted = (key, order) -> filtered(inv, q -> { q.setSortKey(key); q.setSortOrder(order); });
        assertEquals("total components, most first", Arrays.asList("bravo", "alpha", "charlie", "delta"), sorted.apply("endpoints", -1));
        assertEquals(Arrays.asList("delta", "charlie", "alpha", "bravo"), sorted.apply("endpoints", 1));
        assertEquals("issues rank critical above any number of high", Arrays.asList("alpha", "bravo"), sorted.apply("issues", -1).subList(0, 2));
        assertEquals(Arrays.asList("alpha", "bravo"), sorted.apply("sensitive", -1).subList(0, 2));
        assertEquals("a description sorts A to Z", "bravo", sorted.apply("description", -1).get(0));
        assertEquals("out of scope first", "bravo", sorted.apply("outOfScope", -1).get(0));
        assertEquals("A to Z: No Access Type first, Public last", "bravo", sorted.apply("accessType", 1).get(3));
        assertEquals(Arrays.asList("alpha", "bravo", "charlie", "delta"), sorted.apply("name", 1));
        assertEquals("a team A to Z, no team first", "alpha", sorted.apply("teams", 1).get(3));
        assertEquals("tags, most first", Arrays.asList("alpha", "bravo"), sorted.apply("tags", -1).subList(0, 2));

        @SuppressWarnings("unchecked")
        List<BasicDBObject> rows = (List<BasicDBObject>) inv.pageAgents(query()).get("agents");
        assertEquals("the table shows every endpoint as the total", 40, rows.stream().filter(r -> "bravo".equals(r.getString("name"))).findFirst().get().getInt("components"));
    }

    @Test
    public void totalComponentsFallsBackToToolsWhenEndpointsCouldNotBeRead() {
        assertEquals(12, row().endpoints(0).tools(12).build().components());
        assertEquals("all endpoints, not just the tools", 30, row().endpoints(30).tools(12).build().components());
    }

    @Test
    public void filterChoicesComeFromTheRows() {
        BasicDBObject choices = (BasicDBObject) columnsFixture().buildSummary().get("filterChoices");
        assertEquals(Collections.singletonList("AI Agent"), choices.get("types"));
        assertEquals(Collections.singletonList("Payments"), choices.get("teams"));
        assertEquals(Arrays.asList("EMAIL", "SSN"), choices.get("sensitive"));
        assertTrue(((List<?>) choices.get("tags")).contains("env=prod"));
        assertTrue(((List<?>) choices.get("accessTypes")).contains("Public"));
        assertTrue(((List<?>) choices.get("accessTypes")).contains("No Access Type"));
    }

    private static List<ApiCollection> oneOfEachTab() {
        ApiCollection custom = agent(2, "custom-agent", 20, 90);
        custom.setHostName(null);
        ApiCollection group = agent(3, "Unauthenticated MCP Tools", 0, 90);
        group.setHostName(null);
        group.setType(ApiCollection.Type.API_GROUP);
        ApiCollection deactivated = agent(4, "old-agent.example.com", 30, 90);
        deactivated.setDeactivated(true);
        return Arrays.asList(agent(1, "agent.example.com", 10, 90), custom, group, deactivated);
    }

    private static ArgusInventoryService tabbed(List<ApiCollection> collections) {
        InsightDataBundle bundle = bundle(collections, true);
        ArgusInventoryDetails details = ArgusInventoryDetails.builder().lastSeen(new HashMap<>()).build();
        List<ArgusInventoryRow> rows = ArgusInventorySource.compose(ArgusDiscoveryService.assetsIn(collections), bundle, new HashMap<>(), details, NOW);
        List<ArgusInventoryRow> tableRows = ArgusInventorySource.compose(collections, bundle, new HashMap<>(), details, NOW);
        return new ArgusInventoryService(rows, NOW, tableRows);
    }

    private static ArgusInventoryService.Query inTab(String tab) {
        ArgusInventoryService.Query q = query();
        q.setTab(tab);
        return q;
    }

    @Test
    public void eachTabFollowsTheCollectionsPageRule() {
        ArgusInventoryService inv = tabbed(oneOfEachTab());
        assertEquals(Collections.singletonList("agent.example.com"), names(inv.pageAgents(inTab(Tab.HOSTNAME.name()))));
        assertEquals(Collections.singletonList("custom-agent"), names(inv.pageAgents(inTab(Tab.CUSTOM.name()))));
        assertEquals(Collections.singletonList("Unauthenticated MCP Tools"), names(inv.pageAgents(inTab(Tab.GROUP.name()))));
        assertEquals("deactivated wins over a hostname", Collections.singletonList("old-agent.example.com"), names(inv.pageAgents(inTab(Tab.DEACTIVATED.name()))));
    }

    @Test
    public void allShowsEveryRowGroupsAndDeactivatedIncluded() {
        ArgusInventoryService inv = tabbed(oneOfEachTab());
        assertEquals(4, inv.pageAgents(inTab("ALL")).getInt("total"));
    }

    @Test
    public void noTabGivesTheActiveAgentsOnly() {
        ArgusInventoryService inv = tabbed(oneOfEachTab());
        assertEquals(Arrays.asList("custom-agent", "agent.example.com"), names(inv.pageAgents(inTab(null))));
    }

    @Test
    public void tabCountsMatchTheCollectionsPageAndIgnoreTheSelectedTab() {
        ArgusInventoryService inv = tabbed(oneOfEachTab());
        for (String tab : Arrays.asList("ALL", Tab.HOSTNAME.name(), Tab.GROUP.name())) {
            BasicDBObject counts = (BasicDBObject) inv.pageAgents(inTab(tab)).get("tabCounts");
            assertEquals(tab, 4, counts.getInt("all"));
            assertEquals(tab, 1L, counts.getLong("hostname"));
            assertEquals(tab, 1L, counts.getLong("groups"));
            assertEquals(tab, 1L, counts.getLong("custom"));
            assertEquals(tab, 1L, counts.getLong("deactivated"));
        }
    }

    @Test
    public void tabCountsFollowTheSearch() {
        ArgusInventoryService.Query search = inTab(Tab.GROUP.name());
        search.setText("agent.example");
        BasicDBObject page = tabbed(oneOfEachTab()).pageAgents(search);
        BasicDBObject counts = (BasicDBObject) page.get("tabCounts");
        assertEquals(0, page.getInt("total"));
        assertEquals(2, counts.getInt("all"));
        assertEquals(1L, counts.getLong("hostname"));
        assertEquals(1L, counts.getLong("deactivated"));
        assertEquals(0L, counts.getLong("groups"));
        assertEquals(0L, counts.getLong("custom"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void aGroupRowOpensItsCollectionAndADeactivatedRowIsMarked() {
        Map<String, BasicDBObject> byName = new HashMap<>();
        ((List<BasicDBObject>) tabbed(oneOfEachTab()).pageAgents(inTab("ALL")).get("agents")).forEach(r -> byName.put(r.getString("name"), r));
        assertTrue(byName.get("agent.example.com").getBoolean("agentPage"));
        assertTrue(byName.get("custom-agent").getBoolean("agentPage"));
        assertFalse(byName.get("Unauthenticated MCP Tools").getBoolean("agentPage"));
        assertTrue(byName.get("old-agent.example.com").getBoolean("deactivated"));
        assertFalse(byName.get("agent.example.com").getBoolean("deactivated"));
        assertEquals(Tab.GROUP.name(), byName.get("Unauthenticated MCP Tools").getString("tab"));
    }

    @Test
    public void theSummaryCountsAgentsOnlyNotGroupsOrDeactivated() {
        BasicDBObject summary = tabbed(oneOfEachTab()).buildSummary();
        assertEquals(2, ((BasicDBObject) summary.get("counts")).getInt("total"));
        @SuppressWarnings("unchecked")
        List<BasicDBObject> teams = (List<BasicDBObject>) summary.get("teams");
        assertEquals("No owning team", teams.get(0).getString("name"));
        assertEquals(2, teams.get(0).getInt("total"));
    }
}
