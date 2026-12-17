package com.akto.action;

import com.akto.utils.threat_detection.AgentDetailTiming;
import com.akto.action.threat_detection.DashboardMaliciousEvent;
import com.akto.dao.context.Context;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dao.testing.AgentConversationResultDao;
import com.akto.dao.testing.VulnerableTestingRunResultDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.dto.agentic_sessions.UserAnalysisData;
import com.akto.dto.insights.agentic.AgentFindingGroup;
import com.akto.dto.testing.AgentConversationResult;
import com.akto.dto.test_editor.Info;
import com.akto.dao.AgenticPostureScoreHistoryDao;
import com.akto.dto.AgenticPostureScoreHistory;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.insights.InsightContext;
import com.akto.service.insights.InsightDataBundle;
import com.akto.service.insights.InsightService;
import com.akto.service.posture.AgentDetailResult;
import com.akto.service.posture.ArgusAgentPostureDrillService;
import com.akto.service.posture.ArgusDiscoveryService;
import com.akto.service.posture.ArgusPostureChangesService;
import com.akto.service.posture.ArgusPostureService;
import com.akto.service.posture.ArgusPostureUtils;
import com.akto.service.posture.PostureDrillNarrativeService;
import com.akto.service.posture.PostureDrillResult;
import com.akto.util.Constants;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.search.SearchClientFactory;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.akto.utils.crons.ArgusPostureRegenerator;
import com.mongodb.client.model.Sorts;

import lombok.Getter;
import lombok.Setter;

import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class ArgusPostureAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(ArgusPostureAction.class, LogDb.DASHBOARD);

    // Malicious/guardrail events: a capped raw-row fetch (no server-side {policy,agent}
    // aggregation exists on the threat-detection-backend), same limit SecurityPostureAction's own
    // trendWindowEventsFuture already uses.
    private static final int MAX_THREAT_FETCH_LIMIT = 100000;
    private static final int URLS_PER_ISSUE_GROUP_CAP = 3;
    private static final int TOPICS_CAP = 5;
    private static final int SUB_TOPICS_CAP = 5;
    private static final int ATTACK_FLOW_ISSUE_COUNT = 2;
    private static final int CONVERSATION_IDS_PER_ISSUE_CAP = 3;

    // The 4 independent card-data reads (+ the attack-flow conversation chain, which only depends
    // on the first of them) run concurrently here rather than one after another — none of them
    // depends on another's result except that one chain, so there is no reason for this to be a
    // waterfall.
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(6);
    private static final int FETCH_TIMEOUT_SECONDS = 20;
    private static final int TREND_WINDOW_SECONDS = 30 * 86400;
    private static final int TREND_MAX_POINTS = 500;
    private static final int DELTA_LOOKBACK_SECONDS = 7 * 86400;

    // Drills whose only input is the insight bundle — no issue/event/observability fetch.
    private static final Set<String> BUNDLE_ONLY_DRILLS = new HashSet<>(Arrays.asList(
            ArgusAgentPostureDrillService.DRILL_POSTURE_SCORE,
            ArgusAgentPostureDrillService.DRILL_HIGH_RISK_AGENTS,
            ArgusPostureService.DRILL_PROTECTION_COVERAGE,
            ArgusPostureService.DRILL_PRIVILEGED_TOOLS,
            ArgusPostureService.DRILL_SENSITIVE_DATA,
            ArgusPostureService.DRILL_GUARDRAIL_VIOLATIONS));

    private final ArgusPostureService argusPostureService = new ArgusPostureService();
    private final ArgusAgentPostureDrillService agentPostureDrillService = new ArgusAgentPostureDrillService();
    private final ArgusPostureChangesService changesService = new ArgusPostureChangesService();
    private final ArgusDiscoveryService discoveryService = new ArgusDiscoveryService();
    private final InsightService insightService = new InsightService();

    @Getter @Setter private int startTimestamp;
    @Getter @Setter private int endTimestamp;
    // Optional: the posture score as it was at this time (the weekly report). 0 = now (the posture page).
    @Setter private int asOf;
    @Getter @Setter private String environment;
    @Getter @Setter private String drillId;
    @Getter @Setter private String path;
    @Getter @Setter private int skip;
    @Getter @Setter private int limit;

    @Getter @Setter private int collectionId;
    @Getter @Setter private String finding;

    @Getter private BasicDBObject response = new BasicDBObject();
    @Getter private List<BasicDBObject> insights = new ArrayList<>();
    @Getter private Map<String, BasicDBObject> insightSummaries;
    @Getter private PostureDrillResult postureDrill;
    @Getter private AgentDetailResult agentDetail;

    public String fetchArgusPostureSummary() {
        try {
            InsightContext ctx = buildCtx();
            InsightDataBundle bundle = insightService.getOrLoadBundle(ctx);

            this.response = argusPostureService.buildSummary(bundle, environment);
            response.put("postureScore", asOf > 0
                    ? fetchPostureScoreAsOf(argusPostureService, Math.min(asOf, Context.now()))
                    : fetchPostureScore());
            response.put("highestRiskAgents", argusPostureService.buildHighestRiskAgents(bundle, environment));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Argus posture summary: " + e.getMessage());
            addActionError("Failed to build Argus posture summary");
            return ERROR.toUpperCase();
        }
    }

    /**
     * The 5 Argus posture insight cards (red-team breakdown, attack-flow analysis, guardrail
     * breakdown/hotspot, observability) — fast, Java/aggregation-only data, no LLM call. See
     * fetchArgusPostureInsightSummaries for the AI write-up half, fetched separately so a slow/
     * cold-cache LLM call never blocks this card data from rendering.
     */
    public String fetchArgusPostureInsights() {
        try {
            if (endTimestamp == 0) endTimestamp = Context.now();
            InsightContext ctx = buildCtx();
            this.insights = buildCards(ctx);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Argus posture insights: " + e.getMessage());
            addActionError("Failed to build Argus posture insights");
            return ERROR.toUpperCase();
        }
    }

    /** Meant to be called asynchronously, after fetchArgusPostureInsights has already rendered its
     *  fast card data — this one does a real LLM call per card (in parallel — see
     *  ArgusPostureService#buildInsightCardSummaries) on a cache miss, so it must never block the
     *  cards themselves. Recomputes the same cards (cheap, no LLM) so it stays a standalone call
     *  the frontend can fire independently. */
    public String fetchArgusPostureInsightSummaries() {
        try {
            if (endTimestamp == 0) endTimestamp = Context.now();
            InsightContext ctx = buildCtx();
            List<BasicDBObject> cards = buildCards(ctx);
            this.insightSummaries = argusPostureService.buildInsightCardSummaries(ctx, cards, false);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Argus posture insight summaries: " + e.getMessage());
            addActionError("Failed to build Argus posture insight summaries");
            return ERROR.toUpperCase();
        }
    }

    /**
     * Every Argus flyout drill, dispatched by drillId: the posture-score breakdown and the
     * highest-risk-agents list (both agent-level, environment-scoped, handled by
     * ArgusAgentPostureDrillService — see PostureScoreCard/KpiGrid's own onOpenDrill wiring) or
     * one of the 5 insight cards' own drilldowns (red-team issues / guardrail events /
     * observability — see ArgusPostureService's "insight card drilldowns" section). The card
     * drills fetch only what the requested drillId actually needs, not all 4 card-data reads
     * buildCards makes — a red-team drill has no reason to also hit ElasticSearch for
     * observability, and vice versa. Both families reuse the same
     * PostureDrillFlyout/PostureDrillResult/PostureDrillNarrativeService mechanism.
     */
    public String fetchArgusPostureDrill() {
        try {
            if (endTimestamp == 0) endTimestamp = Context.now();
            InsightContext ctx = buildCtx();

            final int accountId = ctx.getAccountId();
            final Integer userId = ctx.getUserId();
            final CONTEXT_SOURCE contextSource = ctx.getContextSource();
            final long startMs = startTimestamp * 1000L;
            final long endMs = endTimestamp * 1000L;

            if (BUNDLE_ONLY_DRILLS.contains(drillId)) {
                InsightDataBundle bundle = getOrEmpty(EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                        () -> insightService.getOrLoadBundle(ctx))), null, "bundle");
                String envScopeKey = "env=" + ArgusPostureUtils.environmentKey(environment);
                switch (drillId) {
                    case ArgusAgentPostureDrillService.DRILL_POSTURE_SCORE:
                        postureDrill = agentPostureDrillService.fetchPostureScoreDrill(bundle, path, skip, limit);
                        break;
                    case ArgusAgentPostureDrillService.DRILL_HIGH_RISK_AGENTS:
                        postureDrill = agentPostureDrillService.fetchHighRiskAgentsDrill(bundle, environment, path, skip, limit);
                        break;
                    case ArgusPostureService.DRILL_PROTECTION_COVERAGE:
                        postureDrill = argusPostureService.fetchProtectionCoverageDrill(bundle, environment, skip, limit);
                        break;
                    case ArgusPostureService.DRILL_PRIVILEGED_TOOLS:
                        postureDrill = argusPostureService.fetchPrivilegedToolsDrill(bundle, environment, skip, limit);
                        break;
                    case ArgusPostureService.DRILL_GUARDRAIL_VIOLATIONS:
                        postureDrill = argusPostureService.fetchGuardrailViolationsDrill(bundle, environment);
                        break;
                    default:
                        postureDrill = argusPostureService.fetchSensitiveDataDrill(bundle, environment, skip, limit);
                        break;
                }
                PostureDrillNarrativeService.attachNarrative(postureDrill, ctx, drillId, path, envScopeKey);
                return SUCCESS.toUpperCase();
            }

            boolean needsIssues = ArgusPostureService.DRILL_RED_TEAM_ISSUES.equals(drillId);
            boolean needsEvents = ArgusPostureService.DRILL_GUARDRAIL_EVENTS.equals(drillId);
            boolean needsObservability = ArgusPostureService.DRILL_OBSERVABILITY.equals(drillId);

            Future<InsightDataBundle> bundleFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                    () -> insightService.getOrLoadBundle(ctx)));
            Future<List<AgentFindingGroup>> openIssueGroupsFuture = needsIssues
                    ? EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                            () -> TestingRunIssuesDao.instance.openIssueGroupsForDashboard(startTimestamp, endTimestamp, URLS_PER_ISSUE_GROUP_CAP)))
                    : null;
            Future<List<DashboardMaliciousEvent>> maliciousEventsFuture = needsEvents
                    ? EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                            () -> insightService.fetchArgusMaliciousEvents(ctx, MAX_THREAT_FETCH_LIMIT)))
                    : null;
            Future<List<UserAnalysisData>> serviceObservabilityFuture = needsObservability
                    ? EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                            () -> SearchClientFactory.instance().fetchAgenticServiceObservability(accountId, startMs, endMs, TOPICS_CAP)))
                    : null;

            InsightDataBundle bundle = getOrEmpty(bundleFuture, null, "bundle");
            List<AgentFindingGroup> openIssueGroups = needsIssues
                    ? getOrEmpty(openIssueGroupsFuture, new ArrayList<>(), "openIssueGroups") : new ArrayList<>();

            Future<Map<String, Info>> testInfoFuture = needsIssues
                    ? EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                            () -> fetchTestInfo(openIssueGroups)))
                    : null;

            List<DashboardMaliciousEvent> maliciousEvents = needsEvents
                    ? getOrEmpty(maliciousEventsFuture, new ArrayList<>(), "maliciousEvents") : new ArrayList<>();
            List<UserAnalysisData> serviceObservability = needsObservability
                    ? getOrEmpty(serviceObservabilityFuture, new ArrayList<>(), "serviceObservability") : new ArrayList<>();
            Map<String, Info> testInfoByType = needsIssues
                    ? getOrEmpty(testInfoFuture, new HashMap<>(), "testInfoByType") : new HashMap<>();

            postureDrill = argusPostureService.fetchDrill(drillId, skip, limit,
                    openIssueGroups, testInfoByType, maliciousEvents, serviceObservability, bundle);
            PostureDrillNarrativeService.attachNarrative(postureDrill, ctx, drillId, path);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Argus posture drill: " + e.getMessage());
            addActionError("Failed to build Argus posture drill");
            return ERROR.toUpperCase();
        }
    }

    public String fetchArgusAgentDetail() {
        AgentDetailTiming.field("accountId", Context.accountId.get());
        AgentDetailTiming.field("collectionId", collectionId);
        AgentDetailTiming.mark("beforeAction");
        try {
            InsightContext ctx = buildCtx();
            InsightDataBundle bundle = AgentDetailTiming.section("bundle", () -> insightService.getOrLoadBundle(ctx));
            agentDetail = AgentDetailTiming.section("detail",
                    () -> agentPostureDrillService.fetchAgentDetail(bundle, collectionId, finding));
            AgentDetailTiming.field("found", agentDetail != null);
            if (agentDetail == null) {
                addActionError("Agent not found");
                return ERROR.toUpperCase();
            }
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            AgentDetailTiming.field("error", e.getClass().getSimpleName());
            loggerMaker.errorAndAddToDb("Error building Argus agent detail: " + e.getMessage());
            addActionError("Failed to build Argus agent detail");
            return ERROR.toUpperCase();
        } finally {
            AgentDetailTiming.mark("finishAction");
        }
    }

    private InsightContext buildCtx() {
        if (endTimestamp == 0) endTimestamp = Context.now();
        return new InsightContext(Context.accountId.get(), Context.userId.get(), Context.contextSource.get(),
                startTimestamp, endTimestamp);
    }

    /**
     * Fetches everything the 5 cards need, in parallel: the bundle load (collections/policies),
     * red-team open issues, guardrail/malicious events, and the two ElasticSearch observability
     * calls all run concurrently. The attack-flow card's real-conversation grounding is fetched
     * right after openIssueGroups resolves (it needs to know which issues are most critical
     * first), but that chain itself still runs concurrently with the other three independent
     * fetches, not after them.
     */
    private List<BasicDBObject> buildCards(InsightContext ctx) {
        final int accountId = ctx.getAccountId();
        final Integer userId = ctx.getUserId();
        final CONTEXT_SOURCE contextSource = ctx.getContextSource();
        long startMs = startTimestamp * 1000L;
        long endMs = endTimestamp * 1000L;

        Future<InsightDataBundle> bundleFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                () -> insightService.getOrLoadBundle(ctx)));
        Future<List<AgentFindingGroup>> openIssueGroupsFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                () -> TestingRunIssuesDao.instance.openIssueGroupsForDashboard(startTimestamp, endTimestamp, URLS_PER_ISSUE_GROUP_CAP)));
        Future<List<DashboardMaliciousEvent>> maliciousEventsFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                () -> insightService.fetchArgusMaliciousEvents(ctx, MAX_THREAT_FETCH_LIMIT)));
        Future<List<UserAnalysisData>> serviceObservabilityFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                () -> SearchClientFactory.instance().fetchAgenticServiceObservability(accountId, startMs, endMs, TOPICS_CAP)));
        Future<Map<String, Map<String, Integer>>> globalTopicsFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                () -> SearchClientFactory.instance().fetchAgenticGlobalTopicHierarchy(accountId, startMs, endMs, TOPICS_CAP, SUB_TOPICS_CAP)));

        List<AgentFindingGroup> openIssueGroups = getOrEmpty(openIssueGroupsFuture, new ArrayList<>(), "openIssueGroups");
        // Both of these only depend on openIssueGroups, not on each other or on anything above —
        // submitted together so they run concurrently, not one after the other.
        Future<Map<String, AgentConversationResult>> criticalConversationsFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                () -> fetchCriticalIssueConversations(openIssueGroups)));
        Future<Map<String, Info>> testInfoFuture = EXECUTOR.submit(Context.withContext(accountId, userId, contextSource,
                () -> fetchTestInfo(openIssueGroups)));

        InsightDataBundle bundle = getOrEmpty(bundleFuture, null, "bundle");
        List<DashboardMaliciousEvent> maliciousEvents = getOrEmpty(maliciousEventsFuture, new ArrayList<>(), "maliciousEvents");
        List<UserAnalysisData> serviceObservability = getOrEmpty(serviceObservabilityFuture, new ArrayList<>(), "serviceObservability");
        Map<String, Map<String, Integer>> globalTopics = getOrEmpty(globalTopicsFuture, new HashMap<>(), "globalTopics");
        Map<String, AgentConversationResult> criticalConversations = getOrEmpty(criticalConversationsFuture, new HashMap<>(), "criticalConversations");
        Map<String, Info> testInfoByType = getOrEmpty(testInfoFuture, new HashMap<>(), "testInfoByType");

        return argusPostureService.buildInsightCards(bundle, openIssueGroups, criticalConversations, testInfoByType,
                maliciousEvents, serviceObservability, globalTopics);
    }

    /** The real validated conversations behind the account's most critical open issues — the
     *  "attack flow" card's grounding. A handful of conversationIds per issue, then one batched
     *  findValidatedSummaries call (never per-issue), same "never send an empty/unscoped $in"
     *  discipline the rest of this read chain already follows. */
    private Map<String, AgentConversationResult> fetchCriticalIssueConversations(List<AgentFindingGroup> openIssueGroups) {
        List<AgentFindingGroup> topCritical = argusPostureService.pickTopCriticalIssues(openIssueGroups, ATTACK_FLOW_ISSUE_COUNT);
        List<String> conversationIds = new ArrayList<>();
        for (AgentFindingGroup g : topCritical) {
            conversationIds.addAll(VulnerableTestingRunResultDao.instance
                    .conversationIdsForIssue(g.getCollectionId(), g.getType(), CONVERSATION_IDS_PER_ISSUE_CAP));
        }
        Map<String, AgentConversationResult> byId = new HashMap<>();
        if (conversationIds.isEmpty()) return byId;
        for (AgentConversationResult c : AgentConversationResultDao.instance.findValidatedSummaries(conversationIds)) {
            byId.put(c.getConversationId(), c);
        }
        return byId;
    }

    /** The real, human-written name/description/impact/remediation behind every distinct vuln
     *  type in this window's open issues — an AgentFindingGroup's own "type" is just the test's id
     *  (e.g. an enum-shaped string), not something an AI summary can explain the severity of on
     *  its own. One indexed batch lookup (YamlTemplateDao's own {@code _id} index), never one
     *  query per type. */
    private Map<String, Info> fetchTestInfo(List<AgentFindingGroup> openIssueGroups) {
        Set<String> types = new HashSet<>();
        for (AgentFindingGroup g : openIssueGroups) {
            if (g != null && g.getType() != null) types.add(g.getType());
        }
        if (types.isEmpty()) return new HashMap<>();
        return YamlTemplateDao.instance.fetchTestInfoMap(Filters.in(Constants.ID, new ArrayList<>(types)));
    }

    private <T> T getOrEmpty(Future<T> future, T empty, String label) {
        try {
            return future.get(FETCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("ArgusPostureAction: " + label + " future failed/timed out: " + e.getMessage());
            return empty;
        }
    }

    // Latest cron-written history row is the current score; the 30-day window feeds the trend.
    private BasicDBObject fetchPostureScore() {
        int now = Context.now();
        List<AgenticPostureScoreHistory> trend = AgenticPostureScoreHistoryDao.instance.findAll(
                Filters.gte(AgenticPostureScoreHistory.COMPUTED_AT, now - TREND_WINDOW_SECONDS),
                0, TREND_MAX_POINTS, Sorts.ascending(AgenticPostureScoreHistory.COMPUTED_AT));
        List<AgenticPostureScoreHistory> weekAgo = AgenticPostureScoreHistoryDao.instance.findAll(
                Filters.lte(AgenticPostureScoreHistory.COMPUTED_AT, now - DELTA_LOOKBACK_SECONDS),
                0, 1, Sorts.descending(AgenticPostureScoreHistory.COMPUTED_AT));
        AgenticPostureScoreHistory latest = trend.isEmpty() ? null : trend.get(trend.size() - 1);
        return argusPostureService.buildPostureScore(latest, trend, weekAgo.isEmpty() ? null : weekAgo.get(0));
    }

    // Weekly report only (asOf set): the score as it was at asOf, the last history row at or before it, and the
    // 30 days before it for the trend. The newest rows of that window are read, so the score is the one at asOf.
    static BasicDBObject fetchPostureScoreAsOf(ArgusPostureService service, int asOf) {
        List<AgenticPostureScoreHistory> trend = new ArrayList<>(AgenticPostureScoreHistoryDao.instance.findAll(
                Filters.and(
                        Filters.gte(AgenticPostureScoreHistory.COMPUTED_AT, asOf - TREND_WINDOW_SECONDS),
                        Filters.lte(AgenticPostureScoreHistory.COMPUTED_AT, asOf)),
                0, TREND_MAX_POINTS, Sorts.descending(AgenticPostureScoreHistory.COMPUTED_AT)));
        Collections.reverse(trend);
        List<AgenticPostureScoreHistory> weekAgo = AgenticPostureScoreHistoryDao.instance.findAll(
                Filters.lte(AgenticPostureScoreHistory.COMPUTED_AT, asOf - DELTA_LOOKBACK_SECONDS),
                0, 1, Sorts.descending(AgenticPostureScoreHistory.COMPUTED_AT));
        AgenticPostureScoreHistory latest = trend.isEmpty() ? null : trend.get(trend.size() - 1);
        return service.buildPostureScore(latest, trend, weekAgo.isEmpty() ? null : weekAgo.get(0));
    }

    public String fetchArgusPostureChanges() {
        try {
            InsightContext ctx = buildCtx();
            this.response = changesService.fetchChanges(ctx.getAccountId(), ctx.getUserId(), environment,
                    () -> insightService.getOrLoadBundle(ctx));
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Argus posture changes: " + e.getMessage());
            addActionError("Failed to build Argus posture changes");
            return ERROR.toUpperCase();
        }
    }

    // A point-in-time inventory. The page sends the same window as its changes call, so both share one bundle load.
    public String fetchArgusDiscoveryOverview() {
        try {
            this.response = discoveryService.build(insightService.getOrLoadBundle(buildCtx()), Context.now(), environment);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error building Argus discovery overview: " + e.getMessage());
            addActionError("Failed to build Argus discovery overview");
            return ERROR.toUpperCase();
        }
    }

    public String triggerArgusPostureRegenerate() {
        boolean started = ArgusPostureRegenerator.trigger();
        this.response = new BasicDBObject("status", started ? "STARTED" : "ALREADY_RUNNING");
        return SUCCESS.toUpperCase();
    }

    public String fetchArgusPostureRegenerateStatus() {
        this.response = ArgusPostureRegenerator.status(Context.accountId.get());
        return SUCCESS.toUpperCase();
    }

    @Override
    public String execute() {
        return SUCCESS.toUpperCase();
    }
}
