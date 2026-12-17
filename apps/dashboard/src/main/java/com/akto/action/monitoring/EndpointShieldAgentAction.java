package com.akto.action.monitoring;

import com.akto.utils.ArgusCollectionScope;
import com.akto.dao.RBACDao;
import com.akto.dto.RBAC.Role;
import com.akto.service.user_analysis.TrafficUserNames;
import com.akto.service.user_analysis.UserSummaryService;
import com.akto.action.UserAction;
import com.akto.dao.agentic_sessions.UserAnalysisDataDao;
import com.akto.dao.monitoring.EndpointShieldLogsDao;
import com.akto.dao.monitoring.ModuleInfoDao;
import com.akto.dto.agentic_sessions.UserAnalysisData;
import com.akto.dto.monitoring.EndpointShieldServer;
import com.akto.dto.monitoring.EndpointShieldLog;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.dto.Log;
import com.akto.dao.context.Context;
import com.akto.utils.search.SearchClientFactory;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class EndpointShieldAgentAction extends UserAction {
    private static final LoggerMaker loggerMaker = new LoggerMaker(EndpointShieldAgentAction.class, LogDb.DASHBOARD);
    private static final int MAX_LOGS_LIMIT = 10000;
    private static final int MAX_EXPORT_LIMIT = 100_000;

    private String agentId;
    private String deviceId;
    private List<EndpointShieldServer> mcpServers;
    private List<Log> agentLogs;
    private int startTime;
    private int endTime;
    private String logKey; // optional filter: "agent-logs", "proxy-logs", "system-proxy-logs", "installation-logs", etc.
    // optional filter: MINIMUM severity — "critical", "error", "warn", "info" or
    // "debug" (or empty/"all" for no filter). "error" returns error + critical rows:
    // a failed install's Install tab is 1-2.5k rows, and the lines that explain the
    // failure are a handful of them.
    private String level;
    private String afterId;  // ObjectId hex cursor — fetch logs older than this document
    private int pageSize;    // number of logs per page; defaults to DEFAULT_PAGE_SIZE
    private long totalCount; // total matching logs (without cursor), for display
    private boolean hasMore; // whether older logs exist beyond the current page

    @Getter
    private UserAnalysisData userAnalysis;

    @Getter
    private List<UserAnalysisData> userAnalysisList = new ArrayList<>();

    public String fetchUserAnalysisList() {
        // Users limited to specific collections (Argus): devices/users are not attributable to their collections, so none are shown
        if (ArgusCollectionScope.isLimited(getSUser())) {
            userAnalysisList = new ArrayList<>();
            return SUCCESS.toUpperCase();
        }
        // startTime > 0 means a real range was picked (endTime is always nonzero, even for "All
        // time" — see AgenticAssetsPage.jsx), so branch on startTime alone to keep "All time" on
        // the cheap lifetime-counter path below instead of an on-the-fly query.
        if (startTime > 0) {
            long startMs = startTime > 0 ? startTime * 1000L : 0L;
            long endMs = endTime > 0 ? endTime * 1000L : System.currentTimeMillis();
            long t0 = System.currentTimeMillis();
            userAnalysisList = SearchClientFactory.instance()
                    .fetchUserAnalysisTokenTotals(Context.accountId.get(), startMs, endMs);
            loggerMaker.warnAndAddToDb("[fetchUserAnalysisList-timing] on-the-fly query TOTAL="
                    + (System.currentTimeMillis() - t0) + "ms, rows=" + userAnalysisList.size()
                    + ", rangeMs=" + (endMs - startMs));
        } else {
            userAnalysisList = UserAnalysisDataDao.dashboardReads.findAll(Filters.empty(),
                    Projections.include(UserAnalysisData.USER_NAME, UserAnalysisData.LAST_UPDATED_AT,
                            UserAnalysisData.TOTAL_INPUT_TOKENS,
                            UserAnalysisData.TOTAL_OUTPUT_TOKENS, UserAnalysisData.AI_SUMMARY,
                            UserAnalysisData.HARMFUL_TOPICS));
        }
        return SUCCESS.toUpperCase();
    }

    public String getMcpServersByAgent() {
        mcpServers = new ArrayList<>();
        
        List<ModuleInfo> moduleInfoList;
        if (agentId != null) {
            // agentId corresponds to _id in module_info
            moduleInfoList = ModuleInfoDao.instance.findAll(Filters.and(
                Filters.eq("_id", agentId),
                Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD)
            ));
        } else if (deviceId != null) {
            // deviceId corresponds to name in module_info
            moduleInfoList = ModuleInfoDao.instance.findAll(Filters.and(
                Filters.eq("name", deviceId),
                Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD)
            ));
        } else {
            // Get all MCP_ENDPOINT_SHIELD modules
            moduleInfoList = ModuleInfoDao.instance.findAll(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD));
        }
        
        for (ModuleInfo moduleInfo : moduleInfoList) {
            if (moduleInfo.getAdditionalData() != null) {
                Map<String, Object> additionalData = moduleInfo.getAdditionalData();
                Object mcpServersObj = additionalData.get("mcpServers");
                
                if (mcpServersObj instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> mcpServersMap = (Map<String, Object>) mcpServersObj;
                    
                    for (Map.Entry<String, Object> entry : mcpServersMap.entrySet()) {
                        String serverName = entry.getKey();
                        Object serverDataObj = entry.getValue();
                        
                        if (serverDataObj instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> serverData = (Map<String, Object>) serverDataObj;
                            
                            EndpointShieldServer server = new EndpointShieldServer();
                            server.setAgentId(moduleInfo.getId());
                            server.setDeviceId(moduleInfo.getName());
                            server.setServerName(serverName);
                            
                            // Set lastSeen from updatedTs
                            Object updatedTsObj = serverData.get("updatedTs");
                            if (updatedTsObj instanceof Number) {
                                server.setLastSeen(((Number) updatedTsObj).intValue());
                            }
                            
                            // Set serverUrl - either from url field or construct from command+args
                            Object urlObj = serverData.get("url");
                            if (urlObj instanceof String) {
                                server.setServerUrl((String) urlObj);
                            } else {
                                Object commandObj = serverData.get("command");
                                Object argsObj = serverData.get("args");
                                
                                if (commandObj instanceof String && argsObj instanceof List) {
                                    @SuppressWarnings("unchecked")
                                    List<String> args = (List<String>) argsObj;
                                    StringBuilder urlBuilder = new StringBuilder((String) commandObj);
                                    for (String arg : args) {
                                        urlBuilder.append(" ").append(arg);
                                    }
                                    server.setServerUrl(urlBuilder.toString());
                                }
                            }
                            
                            // Set collectionName - priority order:
                            // 1. Check if collectionName exists in serverData (additionalInfo)
                            // 2. Fallback to constructed name based on server type
                            Object collectionNameObj = serverData.get("collectionName");
                            String collectionName;

                            if (collectionNameObj instanceof String && !((String) collectionNameObj).isEmpty()) {
                                // Priority 1: Use collection name from additionalInfo
                                collectionName = (String) collectionNameObj;
                            } else {
                                // Priority 2: Construct collection name based on server type
                                String deviceId = moduleInfo.getName();
                                String serverUrl = server.getServerUrl();

                                // Check if it's a streamable case (contains URL pattern)
                                if (serverUrl != null && (serverUrl.startsWith("http://") || serverUrl.startsWith("https://"))) {
                                    // Streamable case: extract hostname from URL
                                    try {
                                        java.net.URL url = new java.net.URL(serverUrl);
                                        String hostname = url.getHost();
                                        collectionName = deviceId + "." + hostname;
                                    } catch (Exception e) {
                                        // If URL parsing fails, fallback to serverName
                                        collectionName = deviceId + "." + serverName;
                                    }
                                } else {
                                    // Stdio case: use deviceID.serverName
                                    collectionName = deviceId + "." + serverName;
                                }
                            }

                            server.setCollectionName(collectionName.toLowerCase());
                            
                            // Set detected as true since server exists
                            server.setDetected(true);
                            
                            mcpServers.add(server);
                        }
                    }
                }
            }
        }
        
        return SUCCESS.toUpperCase();
    }

    public String getAgentId() {
        return agentId;
    }

    public void setAgentId(String agentId) {
        this.agentId = agentId;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public void setDeviceId(String deviceId) {
        this.deviceId = deviceId;
    }

    public List<EndpointShieldServer> getMcpServers() {
        return mcpServers;
    }

    public void setMcpServers(List<EndpointShieldServer> mcpServers) {
        this.mcpServers = mcpServers;
    }

    public String fetchAgentLogs() {
        try {
            if (agentId == null || agentId.trim().isEmpty()) {
                addActionError("Agent ID is required");
                return ERROR.toUpperCase();
            }

            // If startTime and endTime are not provided, default to last 24 hours
            if (startTime == 0 && endTime == 0) {
                int now = (int) (System.currentTimeMillis() / 1000);
                endTime = now;
                startTime = now - (24 * 60 * 60); // 24 hours ago
            }

            // pageSize==0 means caller didn't send the field (Java int default); fall back to MAX_LOGS_LIMIT
            // to preserve the pre-pagination behaviour for callers that don't paginate.
            int effectivePageSize = (pageSize > 0) ? Math.min(pageSize, MAX_LOGS_LIMIT) : MAX_LOGS_LIMIT;

            // Base filter (no cursor) — used for totalCount
            Bson baseFilter = Filters.and(
                Filters.eq(EndpointShieldLog.AGENT_ID, agentId),
                Filters.gte(Log.TIMESTAMP, startTime),
                Filters.lte(Log.TIMESTAMP, endTime)
            );
            if (logKey != null && !logKey.isEmpty()) {
                baseFilter = Filters.and(baseFilter, Filters.eq("key", logKey));
            }
            baseFilter = withLevelFilter(baseFilter);

            // Add ObjectId cursor for paged requests — _id < afterId fetches older logs.
            // Using _id instead of timestamp avoids skipping logs that share the same second.
            Bson pagedFilter = baseFilter;
            if (afterId != null && !afterId.isEmpty()) {
                pagedFilter = Filters.and(baseFilter, Filters.lt("_id", new ObjectId(afterId)));
            }

            // Sort descending by _id (newest ObjectId = newest log)
            Bson sort = Sorts.descending("_id");
            Bson projection = Projections.include("log", "timestamp", "key", "agentId", "deviceId", "level");

            // Let the planner pick the index. The compound {agentId, key, _id} index serves this
            // query (agentId+key equality, _id sort/range) with no in-memory sort. We intentionally
            // do NOT force a hint: a forced hint hard-fails ("hint does not correspond to an existing
            // index") whenever that index is momentarily absent — e.g. right after the collection is
            // converted to capped, which drops all non-_id indexes until they are rebuilt. Without a
            // hint the query degrades to a slower plan instead of erroring.
            List<EndpointShieldLog> fetched = new ArrayList<>();
            EndpointShieldLogsDao.instance.getMCollection()
                .find(pagedFilter)
                .projection(projection)
                .sort(sort)
                .limit(effectivePageSize + 1)
                .maxTime(30, java.util.concurrent.TimeUnit.SECONDS)
                .into(fetched);

            hasMore = fetched.size() > effectivePageSize;
            if (hasMore) {
                fetched = fetched.subList(0, effectivePageSize);
            }

            agentLogs = new ArrayList<>(fetched);
            // Only count on the first page — subsequent pages discard the value anyway.
            // Rides on the {agentId, key, _id} index: agentId+key are bounded by equality and the
            // timestamp range is applied as a residual filter over that (small, capped) partition.
            // No forced hint (see the find above) so a missing index degrades to a scan rather than
            // throwing. Display-only and non-fatal: on timeout totalCount = -1, which the UI renders
            // as "unknown" while pagination still works.
            if (afterId == null || afterId.isEmpty()) {
                try {
                    totalCount = EndpointShieldLogsDao.instance.getMCollection()
                        .countDocuments(baseFilter, new com.mongodb.client.model.CountOptions()
                            .maxTime(10, java.util.concurrent.TimeUnit.SECONDS));
                } catch (Exception countErr) {
                    loggerMaker.errorAndAddToDb("Error counting endpoint shield logs: " + countErr.getMessage());
                    totalCount = -1;
                }
            }

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            addActionError("Error fetching agent logs: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    public String exportAgentLogs() {
        try {
            if (agentId == null || agentId.trim().isEmpty()) {
                addActionError("Agent ID is required");
                return ERROR.toUpperCase();
            }

            if (startTime == 0 && endTime == 0) {
                endTime = Context.now();
                startTime = endTime - (24 * 60 * 60);
            }

            Bson filter = Filters.and(
                Filters.eq(EndpointShieldLog.AGENT_ID, agentId),
                Filters.gte(Log.TIMESTAMP, startTime),
                Filters.lte(Log.TIMESTAMP, endTime)
            );
            if (logKey != null && !logKey.isEmpty()) {
                filter = Filters.and(filter, Filters.eq("key", logKey));
            }
            filter = withLevelFilter(filter);

            Bson sort = Sorts.descending("_id");
            Bson projection = Projections.include("log", "timestamp", "key", "agentId", "deviceId", "level");

            agentLogs = new ArrayList<>(EndpointShieldLogsDao.instance.findAll(
                filter, 0, MAX_EXPORT_LIMIT, sort, projection
            ));

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            addActionError("Error exporting agent logs: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    // Additional getters and setters
    public List<Log> getAgentLogs() {
        return agentLogs;
    }

    public void setAgentLogs(List<Log> agentLogs) {
        this.agentLogs = agentLogs;
    }

    public int getStartTime() {
        return startTime;
    }

    public void setStartTime(int startTime) {
        this.startTime = startTime;
    }

    public int getEndTime() {
        return endTime;
    }

    public void setEndTime(int endTime) {
        this.endTime = endTime;
    }

    // Severity order, lowest first. Each entry lists the spellings senders use for
    // that level ("warn" from the Go logger, "warning" elsewhere).
    private static final String[][] LEVELS_BY_SEVERITY = {
        {"debug"}, {"info"}, {"warn", "warning"}, {"error"}, {"critical"}
    };
    private static final int INFO_SEVERITY = 1; // index of {"info"} above

    // Rank of any spelling of a level, or -1 for one we do not rank.
    private static int severityOf(String name) {
        for (int i = 0; i < LEVELS_BY_SEVERITY.length; i++) {
            for (String spelling : LEVELS_BY_SEVERITY[i]) {
                if (spelling.equals(name)) return i;
            }
        }
        return -1;
    }

    // Spellings ranked strictly below minLevel. Null = nothing to exclude, so no filter.
    static List<String> levelsBelow(String minLevel) {
        if (minLevel == null) return null;
        String wanted = minLevel.trim().toLowerCase();
        if (wanted.isEmpty() || wanted.equals("all")) return null;
        int from = severityOf(wanted);
        if (from <= 0) return null; // unknown threshold, or "debug" with nothing below it
        List<String> out = new ArrayList<>();
        for (int i = 0; i < from; i++) {
            out.addAll(Arrays.asList(LEVELS_BY_SEVERITY[i]));
        }
        return out;
    }

    // Keep rows at or above minLevel by excluding what ranks below it, rather than
    // matching an allowlist: a level we do not rank ("fatal", "panic", "SEVERE")
    // then stays visible instead of silently disappearing from both the page and
    // totalCount. Matching is case-insensitive, since senders differ ("ERROR" from
    // the agent, "error" from the installers).
    private Bson withLevelFilter(Bson filter) {
        List<String> below = levelsBelow(level);
        if (below == null) return filter;
        List<Bson> clauses = new ArrayList<>();
        clauses.add(filter);
        clauses.add(Filters.not(Filters.regex("level", "^(" + String.join("|", below) + ")$", "i")));
        if (severityOf(level.trim().toLowerCase()) > INFO_SEVERITY) {
            // The UI labels a row with no level as INFO, so from "warn" up it has to
            // drop out too — $not above keeps unset fields, which is right only while
            // INFO itself is still wanted.
            clauses.add(Filters.ne("level", null));
            clauses.add(Filters.ne("level", ""));
        }
        return Filters.and(clauses);
    }

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
    }

    public String getLogKey() {
        return logKey;
    }

    public void setLogKey(String logKey) {
        this.logKey = logKey;
    }

    public String getAfterId() {
        return afterId;
    }

    public void setAfterId(String afterId) {
        this.afterId = afterId;
    }

    public int getPageSize() {
        return pageSize;
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    public long getTotalCount() {
        return totalCount;
    }

    public boolean isHasMore() {
        return hasMore;
    }

    @Setter
    String username;

    public String fetchUserAnalysis() {
        if (this.username == null || this.username.isEmpty()) {
            addActionError("Username is required");
            return ERROR.toUpperCase();
        }
        // Users limited to specific collections (Argus): devices/users are not attributable to their collections, so none are shown
        if (ArgusCollectionScope.isLimited(getSUser())) {
            userAnalysis = null;
            return SUCCESS.toUpperCase();
        }

        // summaryRefs hold prompt-derived titles and summaries, which only fetchUserSummaries releases (to admins).
        userAnalysis = UserAnalysisDataDao.instance.findOne(
            Filters.and(
                Filters.eq(UserAnalysisData.USER_NAME, this.username)
            ),
            Projections.exclude(UserAnalysisData.SUMMARY_REFS)
        );

        return SUCCESS.toUpperCase();
    }

    @Getter
    private Map<String, Object> userSummaries;

    /**
     * Per-app summaries of one user for the People flyout, each with the traces it cites. The summary
     * text keeps the visibility the stored summary always had; the cited traces' text is admin-only.
     */
    public String fetchUserSummaries() {
        if (this.username == null || this.username.trim().isEmpty() || this.username.length() > 256) {
            addActionError("A username of up to 256 characters is required");
            return ERROR.toUpperCase();
        }
        // Users limited to specific collections (Argus): devices/users are not attributable to their collections, so none are shown
        if (ArgusCollectionScope.isLimited(getSUser())) {
            userSummaries = UserSummaryService.build(new ArrayList<>(), false);
            return SUCCESS.toUpperCase();
        }
        try {
            boolean admin = RBACDao.getCurrentRoleForUser(getSUser().getId(), Context.accountId.get()) == Role.ADMIN;
            List<UserAnalysisData> docs = UserAnalysisDataDao.instance.findSummariesForUser(
                TrafficUserNames.lookup(this.username), deviceId == null || deviceId.isEmpty() ? null : deviceId,
                UserAnalysisDataDao.MAX_SUMMARY_DOCS_PER_USER);
            userSummaries = UserSummaryService.build(docs, admin);
        } catch (Exception e) {
            loggerMaker.error("fetchUserSummaries error: " + e.getMessage());
            addActionError("Could not load user summaries");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

}
