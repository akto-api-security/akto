package com.akto.action.monitoring;

import static com.akto.interceptor.RoleAccessInterceptor.FORBIDDEN;

import com.akto.action.UserAction;
import com.akto.audit_logs_util.Audit;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dto.RBAC.Role;
import com.akto.dto.audit_logs.Operation;
import com.akto.dto.audit_logs.Resource;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.user_analysis.TraceSummaryService;
import com.akto.service.user_analysis.TrafficUserNames;
import com.akto.service.user_analysis.UserActivityService;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.ArgusCollectionScope;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import com.akto.utils.search.SearchClient;
import com.akto.utils.search.SearchClientFactory;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thin orchestrator over {@link SearchClient}: resolves request-level filters/context, calls the
 * matching semantic method on whichever backend {@link SearchClientFactory} selects, and assigns
 * the result onto the getters the frontend already expects. All aggregation-building/parsing
 * logic lives in the SearchClient implementations, not here.
 */
public class LLMObservabilityAction extends UserAction {

    private static final LoggerMaker logger = new LoggerMaker(LLMObservabilityAction.class, LogDb.DASHBOARD);

    @Setter private int          startTime;
    @Setter private int          endTime;
    @Setter private String       searchString;
    @Setter private int          skip        = 0;
    @Setter private int          limit       = 20;
    @Setter private String       sortKey     = AgentQueryRecord.F_TIMESTAMP;
    @Setter private int          sortOrder   = 1;
    @Getter @Setter private String       traceId;
    @Setter private String       searchAfterJson;
    @Setter private String       sessionsAfterKey;
    @Setter private int          sessionsLimit    = 20;
    @Setter private String       cursor;

    // Single-value fields kept for backward-compat (session drill-down in SessionsView)
    @Getter @Setter private String       sessionId;
    @Setter private String       userName;
    @Setter private String       deviceId;
    @Setter private String       serviceId;

    // Multi-value filter lists (used by MessagesView / PromptsView ag-grid set filters)
    @Setter private List<String> userNames      = new ArrayList<>();
    @Setter private List<String> serviceIds     = new ArrayList<>();
    @Setter private List<String> sessionIds     = new ArrayList<>();
    @Setter private List<String> topicFilters    = new ArrayList<>();
    @Setter private List<String> subTopicFilters = new ArrayList<>();
    @Setter private List<String> guardrailFilters = new ArrayList<>();
    @Setter private List<String> guardrailPolicyFilters = new ArrayList<>();

    @Getter private String       nextAfterKey;
    @Getter private long         totalSessions    = 0;
    @Getter private Map<String, Object> userActivity = new HashMap<>();

    @Getter private List<Map<String, Object>>  sessions      = new ArrayList<>();
    @Getter private List<Map<String, Object>>  messages      = new ArrayList<>();
    @Getter private List<Map<String, Object>>  prompts       = new ArrayList<>();
    @Getter private List<Map<String, Object>>  spans         = new ArrayList<>();
    @Getter private Map<String, List<String>>  filterChoices = new HashMap<>();
    @Getter private long                       total         = 0;

    // Aggregated stats (fetchSessionAggStats)
    @Getter private long                       aggTotalSessions   = 0;
    @Getter private long                       aggInputTokens     = 0;
    @Getter private long                       aggOutputTokens    = 0;
    @Getter private List<Map<String, Object>>  aggTopUsers        = new ArrayList<>();
    @Getter private List<Map<String, Object>>  aggTopModels       = new ArrayList<>();
    @Getter private List<Map<String, Object>>  aggUserBreakdown   = new ArrayList<>();
    @Getter private List<Long>                 aggSessionSpark      = new ArrayList<>();
    @Getter private List<Long>                 aggSessionSparkTs    = new ArrayList<>();
    @Getter private List<Long>                 aggSessionTokenSpark = new ArrayList<>();

    // Argus aggregated stats (fetchArgusStats)
    @Getter private long                       aggTotalSpans      = 0;
    @Getter private List<Map<String, Object>>  aggTopApps         = new ArrayList<>();
    @Getter private List<Map<String, Object>>  aggAppBreakdown    = new ArrayList<>();
    @Getter private List<Map<String, Object>>  aggTopTraces       = new ArrayList<>();
    @Getter private List<Long>                 aggTraceSpark      = new ArrayList<>();
    @Getter private List<Long>                 aggTokenSpark      = new ArrayList<>();
    @Getter private List<Long>                 aggTraceSparkTs    = new ArrayList<>();

    // Unified Argus view — rows of both kinds in one time-ordered page.
    @Getter private List<Map<String, Object>>  unifiedRows  = new ArrayList<>();
    @Getter private long                       unifiedTotal = 0;

    private long startMs() { return (long) startTime * 1000L; }
    private long endMs()   { return (long) endTime   * 1000L; }

    // ── Per-session view ──────────────────────────────────────────────────────

    public String fetchSessions() {
        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured()) return SUCCESS.toUpperCase();
            int accountId = Context.accountId.get();

            SearchClient.SessionsResult result = client.fetchSessions(
                accountId, startMs(), endMs(), searchString,
                buildMultiFilters(true), resolveContextAtlasFilter(),
                // The search client allows deeper pages for the unified view's internal merge;
                // this public endpoint keeps the 100-row ceiling it always had.
                Math.min(sessionsLimit, 100), sessionsAfterKey, isUserRoleAdmin());

            sessions      = result.sessions;
            nextAfterKey  = result.nextAfterKey;
            totalSessions = result.totalSessions;
        } catch (Exception e) {
            logger.error("fetchSessions error: " + e.getMessage());
            sessions = new ArrayList<>();
        }
        return SUCCESS.toUpperCase();
    }

    @Audit(description = "User viewed prompt content in Traces",
           resource = Resource.TRACES_CONTENT,
           operation = Operation.READ,
           metadataGenerators = {"getSessionId"})
    public String fetchMessages() {
        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured()) return SUCCESS.toUpperCase();
            int accountId = Context.accountId.get();

            messages = client.fetchMessages(accountId, startMs(), endMs(),
                buildMultiFilters(true), resolveContextAtlasFilter());
            // One indexed lookup; never fails the request (rows are marked unavailable instead).
            TraceSummaryService.instance.attach(messages, isUserRoleAdmin());
        } catch (Exception e) {
            logger.error("fetchMessages error: " + e.getMessage());
            messages = new ArrayList<>();
        }
        return SUCCESS.toUpperCase();
    }

    // ── Session-level aggregated stats (accurate cardinality + token sums) ──────

    public String fetchSessionAggStats() {
        if (!resolveContextAtlasFilter()) return FORBIDDEN;

        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured()) return SUCCESS.toUpperCase();
            int accountId = Context.accountId.get();

            SearchClient.SessionAggStats stats = client.fetchSessionAggStats(
                accountId, startMs(), endMs(), buildMultiFilters(true), Boolean.TRUE);

            aggTotalSessions     = stats.totalSessions;
            aggInputTokens       = stats.inputTokens;
            aggOutputTokens      = stats.outputTokens;
            aggTopUsers          = stats.topUsers;
            aggTopModels         = stats.topModels;
            aggUserBreakdown     = stats.userBreakdown;
            aggSessionSpark      = stats.sessionSpark;
            aggSessionSparkTs    = stats.sessionSparkTs;
            aggSessionTokenSpark = stats.sessionTokenSpark;
        } catch (Exception e) {
            logger.error("fetchSessionAggStats error: " + e.getMessage());
        }
        return SUCCESS.toUpperCase();
    }

    // ── Argus aggregated stats (total spans + token sums + top apps/traces + sparklines) ──

    public String fetchArgusStats() {
        if (!ArgusCollectionScope.isArgusContext()) return FORBIDDEN;

        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured()) return SUCCESS.toUpperCase();
            // Users limited to specific collections only see stats of their own agents
            Map<String, List<String>> ownAgentFilters = null;
            if (ArgusCollectionScope.isLimited(getSUser())) {
                ownAgentFilters = new HashMap<>();
                List<String> services = buildMultiFilters(false).get(AgentQueryRecord.F_SERVICE_ID_KW);
                ownAgentFilters.put(AgentQueryRecord.F_SERVICE_ID_KW, services);
            }
            int accountId = Context.accountId.get();

            // Argus view always reports non-Atlas (agent) traffic so the total here matches
            // what the Argus paginated table reports; "false" also covers docs that predate
            // this field and were never Atlas-tagged.
            SearchClient.ArgusStats stats = client.fetchArgusStats(accountId, startMs(), endMs(), ownAgentFilters, Boolean.FALSE, isUserRoleAdmin());

            aggTotalSpans   = stats.totalSpans;
            aggInputTokens  = stats.inputTokens;
            aggOutputTokens = stats.outputTokens;
            aggTopApps      = stats.topApps;
            aggAppBreakdown = stats.appBreakdown;
            aggTopTraces    = stats.topTraces;
            aggTraceSpark   = stats.traceSpark;
            aggTokenSpark   = stats.tokenSpark;
            aggTraceSparkTs = stats.traceSparkTs;
        } catch (Exception e) {
            logger.error("fetchArgusStats error: " + e.getMessage());
        }
        return SUCCESS.toUpperCase();
    }

    // ── Spans for a single message/trace ──────────────────────────────────────

    @Audit(description = "User viewed prompt content in Traces",
           resource = Resource.TRACES_CONTENT,
           operation = Operation.READ,
           metadataGenerators = {"getTraceId"})
    public String fetchTraceDetail() {
        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured() || traceId == null || traceId.trim().isEmpty())
                return SUCCESS.toUpperCase();
            int accountId = Context.accountId.get();

            Boolean atlasFilter = resolveContextAtlasFilter();
            // Preserve the legacy unfiltered lookup only for admins outside Atlas.
            if (!atlasFilter && isUserRoleAdmin()) atlasFilter = null;
            spans = client.fetchTraceDetail(accountId, traceId, atlasFilter);

            // Users limited to specific collections only see traces of their own agents
            Set<String> allowedHosts = ArgusCollectionScope.getRestrictedHosts(getSUser(), true);
            if (allowedHosts != null && spans != null) {
                if (Boolean.TRUE.equals(atlasFilter)) {
                    Map<String, List<String>> devices = SearchClient.atlasDevicesByService(allowedHosts);
                    spans = spans.stream().filter(span -> devices.getOrDefault(span.get(AgentQueryRecord.F_SERVICE_ID), Collections.emptyList())
                            .contains(span.get(AgentQueryRecord.F_DEVICE_ID))).collect(java.util.stream.Collectors.toList());
                } else {
                    boolean ownTrace = spans.stream().anyMatch(span -> span.get(AgentQueryRecord.F_SERVICE_ID) != null)
                        && spans.stream().allMatch(span -> span.get(AgentQueryRecord.F_SERVICE_ID) == null
                            || allowedHosts.contains(span.get(AgentQueryRecord.F_SERVICE_ID).toString()));
                    if (!ownTrace) spans = new ArrayList<>();
                }
            }
        } catch (Exception e) {
            spans = new ArrayList<>();
        }
        return SUCCESS.toUpperCase();
    }

    // ── Recent activity: a user's summarised traces, newest first ─────────────

    /**
     * Backs the People flyout's Recent activity tab. A read failure is an error response, not an empty
     * page: "no activity" and "could not load" must look different to the person reading it.
     */
    @Audit(description = "User viewed prompt-derived trace summaries in Recent activity",
           resource = Resource.TRACES_CONTENT,
           operation = Operation.READ,
           metadataGenerators = {"getAuditUserName"})
    public String fetchUserActivity() {
        if (userName == null || userName.trim().isEmpty() || userName.length() > MAX_USERNAME_CHARS) {
            addActionError("A username of up to " + MAX_USERNAME_CHARS + " characters is required");
            return ERROR.toUpperCase();
        }
        long end = endTime > 0 ? endMs() : System.currentTimeMillis();
        long start = startTime > 0 ? startMs() : end - UserActivityService.DEFAULT_WINDOW_MS;
        long diff = Context.accountId.get() == 1669322524 ? UserActivityService.DEMO_ACCOUNT_TS : UserActivityService.MAX_WINDOW_MS;
        if (start >= end || end - start > diff) {
            addActionError("The time window must be positive and at most 30 days");
            return ERROR.toUpperCase();
        }

        // Users limited to specific collections (Argus): users and devices are not attributable to their collections
        if (ArgusCollectionScope.getRestrictedCollectionIds(getSUser(), true) != null) {
            userActivity = emptyActivity();
            return SUCCESS.toUpperCase();
        }

        try {
            userActivity = UserActivityService.page(UserActivityService.DAO_FINDER, TrafficUserNames.lookup(userName),
                deviceId == null || deviceId.trim().isEmpty() ? null : deviceId.trim(),
                resolveContextAtlasFilter(), start, end, cursor, limit, isUserRoleAdmin());
        } catch (IllegalArgumentException e) {
            addActionError(e.getMessage());
            return ERROR.toUpperCase();
        } catch (Exception e) {
            logger.error("fetchUserActivity error: " + e.getMessage());
            addActionError("Could not load recent activity");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    private static Map<String, Object> emptyActivity() {
        Map<String, Object> m = new HashMap<>();
        m.put("entries", new ArrayList<>());
        m.put("nextCursor", null);
        return m;
    }

    /** Audit metadata: which user's activity was read. */
    public String getAuditUserName() { return userName; }

    private static final int MAX_USERNAME_CHARS = 256;

    // ── Filter choices (distinct values for column filters) ───────────────────

    public String fetchPromptFilters() {
        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured()) return SUCCESS.toUpperCase();
            int accountId = Context.accountId.get();

            // The Atlas sessions table must not offer users, devices or services from Argus.
            Boolean product = isUserRoleAdmin() ? null : resolveContextAtlasFilter();
            filterChoices = client.fetchPromptFilters(accountId, startMs(), endMs(), product);

            // Users limited to specific collections only get filter values of their own agents.
            // Users and devices cannot be narrowed by agent here, so they are not offered.
            Set<String> allowedHosts = ArgusCollectionScope.getRestrictedHosts(getSUser(), true);
            if (allowedHosts != null && filterChoices != null) {
                if (resolveContextAtlasFilter()) allowedHosts = SearchClient.atlasDevicesByService(allowedHosts).keySet();
                List<String> services = filterChoices.getOrDefault(AgentQueryRecord.F_SERVICE_ID, new ArrayList<>());
                filterChoices.put(AgentQueryRecord.F_SERVICE_ID,
                    services.stream().filter(allowedHosts::contains).collect(java.util.stream.Collectors.toList()));
                filterChoices.put(AgentQueryRecord.F_USER_NAME, new ArrayList<>());
                filterChoices.put(AgentQueryRecord.F_DEVICE_ID, new ArrayList<>());
            }
        } catch (Exception e) {
            filterChoices = new HashMap<>();
        }
        return SUCCESS.toUpperCase();
    }

    // ── Unified view: conversations and lone invocations in one list ──────────

    /**
     * Backs the Argus traces table, where a conversation is one row and an invocation that
     * carries no session is a row of its own. The merge itself is in {@link SearchClient},
     * which owns the row shapes being merged.
     */
    public String fetchSessionsAndTraces() {
        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured()) return SUCCESS.toUpperCase();

            SearchClient.UnifiedResult result = client.fetchSessionsAndTraces(
                Context.accountId.get(), startMs(), endMs(), searchString,
                buildMultiFilters(true), resolveContextAtlasFilter(),
                skip, Math.min(limit, 100), isUserRoleAdmin());

            unifiedRows  = result.rows;
            unifiedTotal = result.total;
        } catch (Exception e) {
            logger.error("fetchSessionsAndTraces error: " + e.getMessage());
            unifiedRows  = new ArrayList<>();
            unifiedTotal = 0;
        }
        return SUCCESS.toUpperCase();
    }

    // ── Paginated flat prompt search ───────────────────────────────────────────

    public String searchPrompts() {
        try {
            SearchClient client = SearchClientFactory.instance();
            if (!client.isConfigured()) return SUCCESS.toUpperCase();
            int accountId = Context.accountId.get();

            SearchClient.SearchResult result = client.searchPrompts(
                accountId, startMs(), endMs(), skip, Math.min(limit, 100),
                sortKey, sortOrder == -1, searchAfterJson,
                buildMultiFilters(true), resolveContextAtlasFilter(), searchString, isUserRoleAdmin());

            prompts = result.hits;
            total   = result.total;
        } catch (Exception e) {
            prompts = new ArrayList<>();
            total   = 0;
        }
        return SUCCESS.toUpperCase();
    }

    // Only admins get inline previews. Other roles reveal content through audited detail actions.
    private boolean isUserRoleAdmin() {
        return RBACDao.getCurrentRoleForUser(getSUser().getId(), Context.accountId.get()) == Role.ADMIN;
    }

    // ── Shared helpers ────────────────────────────────────────────────────────

    /** Atlas (endpoint) traffic in ENDPOINT context, agent traffic otherwise — never null. */
    private Boolean resolveContextAtlasFilter() {
        return CONTEXT_SOURCE.ENDPOINT.equals(Context.contextSource.get());
    }

    /** Merges single-value fields and multi-value lists into one Map for the SearchClient contract. */
    private static final String NO_ACCESS_SERVICE_ID = "__akto_no_access__";

    private Map<String, List<String>> buildMultiFilters(boolean includeSession) {
        Map<String, List<String>> f = new HashMap<>();
        // Session filter: prefer multi-value list, fall back to single field
        if (includeSession) {
            List<String> sessionList = nonEmpty(sessionIds);
            if (sessionList.isEmpty() && sessionId != null && !sessionId.trim().isEmpty())
                sessionList = Collections.singletonList(sessionId.trim());
            if (!sessionList.isEmpty()) f.put(AgentQueryRecord.F_SESSION_IDENTIFIER_KW, sessionList);
        }
        // userName
        List<String> users = nonEmpty(userNames);
        if (users.isEmpty() && userName != null && !userName.trim().isEmpty())
            users = Collections.singletonList(userName.trim());
        if (!users.isEmpty()) f.put(AgentQueryRecord.F_USER_NAME_KW, users);
        // serviceId
        List<String> services = nonEmpty(serviceIds);
        if (services.isEmpty() && serviceId != null && !serviceId.trim().isEmpty())
            services = Collections.singletonList(serviceId.trim());
        // Users limited to specific collections only see traces of their own agents
        Set<String> allowedHosts = ArgusCollectionScope.getRestrictedHosts(getSUser(), true);
        if (allowedHosts != null && resolveContextAtlasFilter()) {
            f.put(SearchClient.ATLAS_COLLECTION_HOSTS, new ArrayList<>(allowedHosts));
        } else if (allowedHosts != null) {
            services = ArgusCollectionScope.scopeValues(services, allowedHosts);
            // nothing visible: filter on a value no trace has, so the query returns nothing
            if (services.isEmpty()) services = Collections.singletonList(NO_ACCESS_SERVICE_ID);
        }
        if (!services.isEmpty()) f.put(AgentQueryRecord.F_SERVICE_ID_KW, services);
        // deviceId (single-value only; no ag-grid filter for this field)
        if (deviceId != null && !deviceId.trim().isEmpty())
            f.put(AgentQueryRecord.F_DEVICE_ID_KW, Collections.singletonList(deviceId.trim()));
        // traceId — used when scoping Messages tab to a specific trace
        if (traceId != null && !traceId.trim().isEmpty())
            f.put(AgentQueryRecord.F_TRACE_ID_KW, Collections.singletonList(traceId.trim()));
        // topic / subTopic filters
        List<String> topics = nonEmpty(topicFilters);
        if (!topics.isEmpty()) f.put(AgentQueryRecord.F_TOPIC_KW, topics);
        List<String> subTopics = nonEmpty(subTopicFilters);
        if (!subTopics.isEmpty()) f.put(AgentQueryRecord.F_SUB_TOPIC_KW, subTopics);
        // hasActiveGuardrail: "true"/"false" values selected on the Guardrail column's set filter
        List<String> guardrails = nonEmpty(guardrailFilters);
        if (!guardrails.isEmpty()) f.put(AgentQueryRecord.F_GUARDRAIL_VIOLATED, guardrails);
        // Guardrail Policy: which policy name(s) were triggered
        List<String> guardrailPolicies = nonEmpty(guardrailPolicyFilters);
        if (!guardrailPolicies.isEmpty()) f.put(AgentQueryRecord.F_GUARDRAIL_POLICY_KW, guardrailPolicies);
        return f;
    }

    private static List<String> nonEmpty(List<String> list) {
        List<String> out = new ArrayList<>();
        if (list == null) return out;
        for (String s : list) { if (s != null && !s.trim().isEmpty()) out.add(s.trim()); }
        return out;
    }
}
