package com.akto.action;

import com.akto.dao.AgentUsersDao;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.McpAllowlistDao;
import com.akto.dao.McpAuditInfoDao;
import com.akto.dao.context.Context;
import com.akto.dto.AgenticUsers;
import com.akto.dto.ApiCollection;
import com.akto.dto.McpAllowlist;
import com.akto.dto.McpAuditInfo;
import com.akto.mcp.McpRequestResponseUtils;
import com.akto.dto.User;
import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.Constants;
import com.akto.util.McpClientRegistry;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.ArgusCollectionScope;
import com.mongodb.BasicDBObject;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.Field;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.WriteModel;

import lombok.Getter;
import lombok.Setter;

import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import com.mongodb.BasicDBObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class AuditDataAction extends UserAction {
    private static final LoggerMaker loggerMaker = new LoggerMaker(AuditDataAction.class, LogDb.DASHBOARD);

    // Cap user-supplied search to keep regex matching bounded and avoid ReDoS-style abuse.
    private static final int MAX_SEARCH_LENGTH = 256;

    // Audit types with their own tabs, kept out of the All / MCP views.
    private static final List<String> NON_MCP_AUDIT_TYPES = Arrays.asList(McpAuditInfo.TYPE_AGENT_SKILL, Constants.AKTO_BROWSER_LLM_TAG, Constants.AKTO_AI_AGENT_TAG);

    /**
     * Escapes regex metacharacters in caller-supplied search input and caps its
     * length so it can be safely embedded in a $regex filter. Returns null when
     * the input is blank.
     */
    private static String sanitizeSearch(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > MAX_SEARCH_LENGTH) trimmed = trimmed.substring(0, MAX_SEARCH_LENGTH);
        return Pattern.quote(trimmed);
    }


    // Holds either List<McpAuditInfo> (non-merged path) or List<BasicDBObject> (merged path
    // — see runMergedAggregation / runChildrenForAgentServer). Both serialize to JSON objects,
    // so the frontend reads res.auditData uniformly and branches on the presence of merged-only
    // fields like agentName/serverName/groupedHexIds.
    @Getter
    private List<?> auditData;
    // Pagination and filtering parameters
    @Setter
    private String sortKey;
    @Setter
    private int sortOrder;
    @Setter
    private int limit;
    @Setter
    private int skip;
    @Setter
    private Map<String, List> filters;
    @Setter
    private Map<String, String> filterOperators;
    @Setter
    private String searchString;

    @Getter
    private long total;

    @Setter
    private int apiCollectionId = -1;

    // When true, fetchAuditData groups records by their (agent, server) canonical name —
    // i.e. resourceName with the leading "<device-id>." segment removed — so multiple
    // devices reporting the same MCP server collapse into one row. Used for parent rows.
    @Setter
    private boolean mergeMcpServers = false;

    // When both are set, fetchAuditData returns the unique tools/resources/prompts owned
    // by the (aiAgentName, mcpServerName) MCP server across every device that reported it.
    // The action resolves the parent collection ids server-side, so the caller does not
    // need to know about device-prefixed resourceNames or hostCollectionIds.
    @Setter
    private String aiAgentName;
    @Setter
    private String mcpServerName;

    @Getter
    @Setter
    private List<McpAuditInfo> mcpAuditInfoList;

    // Raw paginated AGENT_SKILL rows from mcp_audit_info — same shape as fetchAuditData
    // but scoped to type=AGENT_SKILL (which fetchAuditData explicitly excludes). Use this
    // when you want every (skill, mcpHost) detection record rather than the deduped
    // per-skill summary that fetchSkills returns.
    public String fetchSkillsData() {
        try {
            if (sortKey == null || sortKey.isEmpty()) {
                sortKey = McpAuditInfo.LAST_DETECTED;
            }
            int effectiveLimit = (limit <= 0) ? 20 : Math.min(limit, 1000);
            int effectiveSkip = Math.max(skip, 0);
            int effectiveSortOrder = (sortOrder == 1) ? 1 : -1;

            List<Bson> andFilters = new ArrayList<>();
            andFilters.add(Filters.eq(McpAuditInfo.TYPE, McpAuditInfo.TYPE_AGENT_SKILL));
            // Users limited to specific collections only see their own agents
            List<Integer> restrictedIds = ArgusCollectionScope.getRestrictedCollectionIds(getSUser());
            if (restrictedIds != null) {
                andFilters.add(Filters.in(McpAuditInfo.HOST_COLLECTION_ID, restrictedIds));
            }

            String safeSearch = sanitizeSearch(searchString);
            if (safeSearch != null) {
                andFilters.add(Filters.regex(McpAuditInfo.RESOURCE_NAME, safeSearch, "i"));
            }

            // Caller-supplied filters: pass-through equality / $in on top-level fields.
            // markedBy/remarks/mcpHost/contextSource are the common ones for audit-style UI.
            if (filters != null) {
                for (Map.Entry<String, List> e : filters.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) continue;
                    // Ignore client-side type override; AGENT_SKILL is hard-pinned for this endpoint.
                    if ("type".equals(e.getKey())) continue;
                    andFilters.add(Filters.in(e.getKey(), e.getValue()));
                }
            }

            Bson finalFilter = andFilters.size() == 1 ? andFilters.get(0) : Filters.and(andFilters);

            long totalCount = McpAuditInfoDao.instance.getMCollection().countDocuments(finalFilter);

            Bson sort = effectiveSortOrder == 1
                ? Sorts.ascending(sortKey)
                : Sorts.descending(sortKey);

            List<McpAuditInfo> rows = McpAuditInfoDao.instance.findAll(
                finalFilter, effectiveSkip, effectiveLimit, sort
            );

            this.auditData = rows;
            this.total = totalCount;
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching skills data: " + e.getMessage(), LogDb.DASHBOARD);
            addActionError("Error fetching skills data: " + e.getMessage());
            return ERROR.toUpperCase();
        }
    }

    @Getter
    @Setter
    private List<Integer> apiCollectionIds;

    @Getter
    private Map<String, List<McpAuditInfo>> mcpAuditInfoListByCollection;

    private static final int MCP_AUDIT_BATCH_CAP = 300;

    public String fetchMcpAuditInfoByCollection() {
        mcpAuditInfoList = new ArrayList<>();

        if (Context.contextSource.get() != null && Context.contextSource.get() != CONTEXT_SOURCE.ENDPOINT)  {
            mcpAuditInfoList = Collections.emptyList();
            return SUCCESS.toUpperCase();
        }

        if (apiCollectionIds != null && !apiCollectionIds.isEmpty()) {
            return fetchMcpAuditInfoByCollectionBatch();
        }

        try {
            if (apiCollectionId == -1) {
                addActionError("API Collection ID cannot be -1");
                return ERROR.toUpperCase();
            }
            ApiCollection apiCollection = ApiCollectionsDao.dashboardReads.findOne(
                    Filters.eq(Constants.ID, apiCollectionId),
                    Projections.include(ApiCollection.HOST_NAME)
            );
            if (apiCollection == null) {
                addActionError("No such collection exists");
                return ERROR.toUpperCase();
            }
            String mcpName = McpRequestResponseUtils.extractServiceNameFromHost(apiCollection.getHostName());
            if (StringUtils.isBlank(mcpName)) {
                loggerMaker.errorAndAddToDb("MCP server name is null or empty for collection: " + apiCollection.getHostName() + " id: " + apiCollectionId, LogDb.DASHBOARD);
                return SUCCESS.toUpperCase();
            }
            Bson filter = Filters.and(
                Filters.eq(McpAuditInfo.MCP_HOST, mcpName),
                Filters.ne(McpAuditInfo.TYPE, McpAuditInfo.TYPE_AGENT_SKILL)
            );
            mcpAuditInfoList = McpAuditInfoDao.dashboardReads.findAll(filter, 0, 1_000, null);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching McpAuditInfo by collection: " + e.getMessage(), LogDb.DASHBOARD);
            mcpAuditInfoList = Collections.emptyList();
            return ERROR.toUpperCase();
        }
    }

    // Batch variant for the Agentic Assets flyout (AgenticAssetFlyout.jsx), which previously fired
    // one fetchMcpAuditInfoByCollection request PER collection id in an asset group — a group can
    // span thousands of collections, so opening one flyout could fire thousands of concurrent
    // browser requests. Two queries total regardless of N: one to resolve hostName -> mcpName for
    // every requested collection, one $in query across all resulting mcpNames — then partitioned
    // back per collection id in Java.
    private String fetchMcpAuditInfoByCollectionBatch() {
        mcpAuditInfoListByCollection = new HashMap<>();
        List<Integer> ids = apiCollectionIds.size() > MCP_AUDIT_BATCH_CAP
                ? apiCollectionIds.subList(0, MCP_AUDIT_BATCH_CAP) : apiCollectionIds;
        try {
            List<ApiCollection> collections = ApiCollectionsDao.dashboardReads.findAll(
                    Filters.in(Constants.ID, ids),
                    Projections.include(Constants.ID, ApiCollection.HOST_NAME)
            );
            Map<Integer, String> mcpNameByCollectionId = new HashMap<>();
            Set<String> mcpNames = new HashSet<>();
            for (ApiCollection c : collections) {
                String mcpName = McpRequestResponseUtils.extractServiceNameFromHost(c.getHostName());
                if (StringUtils.isNotBlank(mcpName)) {
                    mcpNameByCollectionId.put(c.getId(), mcpName);
                    mcpNames.add(mcpName);
                }
            }
            Map<String, List<McpAuditInfo>> rowsByMcpName = new HashMap<>();
            if (!mcpNames.isEmpty()) {
                Bson filter = Filters.and(
                        Filters.in(McpAuditInfo.MCP_HOST, mcpNames),
                        Filters.ne(McpAuditInfo.TYPE, McpAuditInfo.TYPE_AGENT_SKILL)
                );
                List<McpAuditInfo> rows = McpAuditInfoDao.dashboardReads.findAll(filter, 0, 1_000 * mcpNames.size(), null);
                for (McpAuditInfo row : rows) {
                    rowsByMcpName.computeIfAbsent(row.getMcpHost(), k -> new ArrayList<>()).add(row);
                }
            }
            for (Integer id : ids) {
                String mcpName = mcpNameByCollectionId.get(id);
                mcpAuditInfoListByCollection.put(String.valueOf(id),
                        mcpName != null ? rowsByMcpName.getOrDefault(mcpName, Collections.emptyList()) : Collections.emptyList());
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching McpAuditInfo batch: " + e.getMessage(), LogDb.DASHBOARD);
        }
        return SUCCESS.toUpperCase();
    }

    @Getter
    private BasicDBObject auditFilterOptions;

    /**
     * Distinct filter-dropdown values for the Audit Data page (currently markedBy). Replaces the old
     * fillFilters approach that pulled up to 1000 full audit rows just to derive the distinct set.
     */
    public String fetchAuditDataFilterOptions() {
        try {
            Bson base = Filters.and(
                    Filters.nin(McpAuditInfo.TYPE, NON_MCP_AUDIT_TYPES),
                    Filters.or(
                            Filters.eq(McpAuditInfo.CONTEXT_SOURCE, Context.contextSource.get().name()),
                            Filters.exists(McpAuditInfo.CONTEXT_SOURCE, false)
                    )
            );
            // Users limited to specific collections only see their own agents
            List<Integer> restrictedIds = ArgusCollectionScope.getRestrictedCollectionIds(getSUser());
            if (restrictedIds != null) {
                base = Filters.and(base, Filters.in(McpAuditInfo.HOST_COLLECTION_ID, restrictedIds));
            }
            List<String> markedByUsers = new ArrayList<>();
            for (String m : McpAuditInfoDao.instance.getMCollection().distinct(McpAuditInfo.MARKED_BY, base, String.class)) {
                if (m != null && !m.isEmpty()) markedByUsers.add(m);
            }
            Collections.sort(markedByUsers);
            auditFilterOptions = new BasicDBObject();
            auditFilterOptions.put("markedBy", markedByUsers);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching audit filter options: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    public String fetchAuditData() {
        try {
            if (sortKey == null || sortKey.isEmpty()) {
                sortKey = "lastDetected";
            }
            if (limit <= 0) {
                limit = 20;
            }
            if (skip < 0) {
                skip = 0;
            }

            List<Integer> collectionsIds = UsersCollectionsList.getCollectionsIdForUser(Context.userId.get(),
                Context.accountId.get());

            // Skills now live in api_info (ApiInfo.isSkillBlocked); the audit-data table
            // shows MCP records only. Re-exclude AGENT_SKILL so legacy skill rows that may
            // still sit in mcp_audit_info do not double-surface on the All / MCP tabs.
            Bson filter = Filters.and(
                Filters.eq(McpAuditInfo.CONTEXT_SOURCE, Context.contextSource.get().name()),
                Filters.nin(McpAuditInfo.TYPE, NON_MCP_AUDIT_TYPES)
            );
            List<Bson> legacyParts = new ArrayList<>();
            legacyParts.add(Filters.exists(McpAuditInfo.CONTEXT_SOURCE, false));
            legacyParts.add(Filters.nin(McpAuditInfo.TYPE, NON_MCP_AUDIT_TYPES));
            if (collectionsIds != null) {
                legacyParts.add(Filters.in(McpAuditInfo.HOST_COLLECTION_ID, collectionsIds));
            }
            filter = Filters.or(filter, Filters.and(legacyParts));
            // Users limited to specific collections only see their own agents (applies to every row, not only legacy ones)
            List<Integer> restrictedIds = ArgusCollectionScope.getRestrictedCollectionIds(getSUser());
            if (restrictedIds != null) {
                filter = Filters.and(filter, Filters.in(McpAuditInfo.HOST_COLLECTION_ID, restrictedIds));
            }

            if (!StringUtils.isBlank(searchString)) {
                List<Bson> searchOrs = new ArrayList<>();
                searchOrs.add(Filters.regex(McpAuditInfo.REMARKS, searchString, "i"));
                searchOrs.add(Filters.regex(McpAuditInfo.RESOURCE_NAME, searchString, "i"));

                // Only the merged-server table needs to surface parents by their children's
                // names — Argus matches children directly via the resourceName regex, and the
                // children-by-name path is already scoped to a single (agent, server).
                if (mergeMcpServers) {
                    // hostCollectionId is the reliable shared key; mcpHost on children may
                    // differ from the parent's reconstructed resourceName for AI-agent traffic.
                    Bson childMatchFilter = Filters.and(
                        Filters.regex(McpAuditInfo.RESOURCE_NAME, searchString, "i"),
                        Filters.in(McpAuditInfo.TYPE, Arrays.asList("mcp-tool", "mcp-resource", "mcp-prompt"))
                    );
                    List<Integer> matchingCollectionIds = McpAuditInfoDao.instance.getMCollection()
                        .distinct(McpAuditInfo.HOST_COLLECTION_ID, childMatchFilter, Integer.class)
                        .into(new ArrayList<>());
                    if (!matchingCollectionIds.isEmpty()) {
                        searchOrs.add(Filters.in(McpAuditInfo.HOST_COLLECTION_ID, matchingCollectionIds));
                    }
                }

                filter = Filters.and(filter, Filters.or(searchOrs));
            }

            List<Bson> additionalFilters = prepareFilters(filters);
            if (!additionalFilters.isEmpty()) {
                filter = Filters.and(filter, Filters.and(additionalFilters));
            }

            Bson sort = sortOrder == 1 ? Sorts.ascending(sortKey) : Sorts.descending(sortKey);

            // Pull agent/server filters out of the generic filters map so they bypass
            // prepareFilters (they need to be applied to the derived _groupKey, not
            // any DB column).
            List<String> agentChoices = popListFilter(filters, "aiAgent");
            List<String> serverChoices = popListFilter(filters, "mcpServer");

            if (StringUtils.isNotBlank(aiAgentName) && StringUtils.isNotBlank(mcpServerName)) {
                runChildrenForAgentServer(filter, sort, skip, limit, aiAgentName.trim(), mcpServerName.trim());
            } else if (mergeMcpServers) {
                runMergedAggregation(filter, sort, skip, limit, agentChoices, serverChoices);
            } else {
                this.auditData = McpAuditInfoDao.instance.findAll(filter, skip, limit, sort);
                this.total = McpAuditInfoDao.instance.count(filter);
            }
            loggerMaker.info("Fetched " + auditData.size() + " audit records out of " + total + " total");

            try {
                List<McpAllowlist> allowlistEntries = McpAllowlistDao.instance.findAll(new BasicDBObject(), Projections.include(McpAllowlist.NAME));
                Set<String> allowlistNames = allowlistEntries.stream()
                        .map(McpAllowlist::getName)
                        .collect(Collectors.toSet());
                for (Object item : this.auditData) {
                    if (item instanceof BasicDBObject) {
                        BasicDBObject row = (BasicDBObject) item;
                        String serverName = row.getString("serverName");
                        if (serverName != null) {
                            row.put("verified", allowlistNames.contains(serverName));
                        }
                    }
                }
            } catch (Exception e) {
                loggerMaker.errorAndAddToDb("Error enriching audit data with allowlist: " + e.getMessage(), LogDb.DASHBOARD);
            }

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching audit data: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    private List<String> popListFilter(Map<String, List> filters, String key) {
        if (filters == null) return null;
        List raw = filters.remove(key);
        if (raw == null || raw.isEmpty()) return null;
        List<String> out = new ArrayList<>();
        for (Object o : raw) {
            if (o != null) out.add(o.toString());
        }
        return out.isEmpty() ? null : out;
    }

    private void runMergedAggregation(Bson matchFilter, Bson sort, int skip, int limit,
                                      List<String> agentChoices, List<String> serverChoices) {
        List<Bson> commonStages = new ArrayList<>();

        // At least 2 dots required (3+ segments). No trailing anchor — resourceNames
        // with more than 3 segments are still valid; we split on the first 2 dots only.
        commonStages.add(Aggregates.match(Filters.and(
            matchFilter,
            Filters.regex(McpAuditInfo.RESOURCE_NAME, "^[^.]+\\.[^.]+\\.[^.]+"),
            Filters.eq(McpAuditInfo.TYPE, "mcp-server")
        )));

        // Locate the first and second dot so we can slice the string without $split.
        // This lets serverName absorb any additional dots (e.g. "cloudapp.azure.com").
        commonStages.add(Aggregates.addFields(
            new Field<>("_firstDot", new BasicDBObject("$indexOfBytes",
                Arrays.asList("$" + McpAuditInfo.RESOURCE_NAME, ".")))
        ));
        commonStages.add(Aggregates.addFields(
            new Field<>("_secondDot", new BasicDBObject("$indexOfBytes",
                Arrays.asList("$" + McpAuditInfo.RESOURCE_NAME, ".",
                    new BasicDBObject("$add", Arrays.asList("$_firstDot", 1)))))
        ));

        // device  = before 1st dot  (not extracted — unused after grouping)
        // agent   = between 1st and 2nd dot
        // server  = everything after 2nd dot  (may itself contain dots)
        // _groupKey = agent.server  = everything after the 1st dot
        commonStages.add(Aggregates.addFields(Arrays.asList(
            new Field<>("agentName", new BasicDBObject("$substrBytes", Arrays.asList(
                "$" + McpAuditInfo.RESOURCE_NAME,
                new BasicDBObject("$add", Arrays.asList("$_firstDot", 1)),
                new BasicDBObject("$subtract", Arrays.asList("$_secondDot",
                    new BasicDBObject("$add", Arrays.asList("$_firstDot", 1))))
            ))),
            new Field<>("serverName", new BasicDBObject("$substrBytes", Arrays.asList(
                "$" + McpAuditInfo.RESOURCE_NAME,
                new BasicDBObject("$add", Arrays.asList("$_secondDot", 1)),
                -1
            ))),
            new Field<>("_groupKey", new BasicDBObject("$substrBytes", Arrays.asList(
                "$" + McpAuditInfo.RESOURCE_NAME,
                new BasicDBObject("$add", Arrays.asList("$_firstDot", 1)),
                -1
            )))
        )));

        // Optional agent/server filtering against the derived agent/server fields.
        List<Bson> groupKeyMatchOrs = new ArrayList<>();
        if (agentChoices != null && !agentChoices.isEmpty()) {
            groupKeyMatchOrs.add(Filters.in("agentName", agentChoices));
        }
        if (serverChoices != null && !serverChoices.isEmpty()) {
            groupKeyMatchOrs.add(Filters.in("serverName", serverChoices));
        }
        if (!groupKeyMatchOrs.isEmpty()) {
            commonStages.add(Aggregates.match(Filters.and(groupKeyMatchOrs)));
        }

        // Sort by lastDetected DESC before grouping so $first picks the most recent
        // record's componentRiskAnalysis / apiAccessTypes for the group leader.
        commonStages.add(Aggregates.sort(Sorts.descending(McpAuditInfo.LAST_DETECTED)));

        // Group
        commonStages.add(Aggregates.group("$_groupKey",
            Accumulators.first("agentName", "$agentName"),
            Accumulators.first("serverName", "$serverName"),
            Accumulators.max(McpAuditInfo.LAST_DETECTED, "$" + McpAuditInfo.LAST_DETECTED),
            Accumulators.max(McpAuditInfo.APPROVED_AT, "$" + McpAuditInfo.APPROVED_AT),
            Accumulators.max(McpAuditInfo.UPDATED_TIMESTAMP, "$" + McpAuditInfo.UPDATED_TIMESTAMP),
            Accumulators.first(McpAuditInfo.COMPONENT_RISK_ANALYSIS, "$" + McpAuditInfo.COMPONENT_RISK_ANALYSIS),
            Accumulators.first(McpAuditInfo.API_ACCESS_TYPES, "$" + McpAuditInfo.API_ACCESS_TYPES),
            Accumulators.addToSet("remarksArr", withScopeFields(new BasicDBObject()
                .append(McpAuditInfo.REMARKS, "$" + McpAuditInfo.REMARKS)
                .append(McpAuditInfo.MARKED_BY, "$" + McpAuditInfo.MARKED_BY)
                .append(McpAuditInfo.APPROVAL_CONDITIONS, "$" + McpAuditInfo.APPROVAL_CONDITIONS)
            )),
            Accumulators.addToSet("groupedHostCollectionIds", "$" + McpAuditInfo.HOST_COLLECTION_ID),
            Accumulators.addToSet("groupedHexIds", new BasicDBObject("$toString", "$_id")),
            Accumulators.sum("groupedCount", 1)
        ));

        // Total count: same pipeline up to group, then count groups
        List<Bson> countPipeline = new ArrayList<>(commonStages);
        countPipeline.add(Aggregates.count("count"));
        long groupTotal = 0;
        try (MongoCursor<BasicDBObject> cursor = McpAuditInfoDao.instance.getMCollection()
                .aggregate(countPipeline, BasicDBObject.class).cursor()) {
            if (cursor.hasNext()) {
                Number n = (Number) cursor.next().get("count");
                if (n != null) groupTotal = n.longValue();
            }
        }
        this.total = groupTotal;

        // Data pipeline: paginate + sort, return the BasicDBObject rows directly.
        List<Bson> dataPipeline = new ArrayList<>(commonStages);
        dataPipeline.add(Aggregates.sort(sort));
        dataPipeline.add(Aggregates.skip(skip));
        dataPipeline.add(Aggregates.limit(limit));

        List<BasicDBObject> rows = new ArrayList<>();
        try (MongoCursor<BasicDBObject> cursor = McpAuditInfoDao.instance.getMCollection()
                .aggregate(dataPipeline, BasicDBObject.class).cursor()) {
            while (cursor.hasNext()) {
                BasicDBObject row = cursor.next();
                collapseRemarksArr(row);
                rows.add(row);
            }
        }
        this.auditData = rows;
    }

    /**
     * Children-by-name path: given an (agent, server) pair, resolve every parent
     * mcp-server record's hostCollectionId, then return the unique tools/resources/prompts
     * owned by those collections — one row per resourceName, with the most-recent
     * componentRiskAnalysis/apiAccessTypes preserved as the "leader" record.
     */
    private void runChildrenForAgentServer(Bson matchFilter, Bson sort, int skip, int limit,
                                           String agentName, String serverName) {
        // Resolve parent collection ids for this (agent, server). Parent resourceNames are
        // "<device>.<agent>.<server>"; the regex below anchors agent + server.
        String agentEsc = java.util.regex.Pattern.quote(agentName);
        String serverEsc = java.util.regex.Pattern.quote(serverName);
        Bson parentMatch = Filters.and(
            Filters.eq(McpAuditInfo.TYPE, "mcp-server"),
            Filters.regex(McpAuditInfo.RESOURCE_NAME, "^[^.]+\\." + agentEsc + "\\." + serverEsc + "$")
        );
        List<Integer> parentCollectionIds = McpAuditInfoDao.instance.getMCollection()
            .distinct(McpAuditInfo.HOST_COLLECTION_ID, parentMatch, Integer.class)
            .into(new ArrayList<>());

        if (parentCollectionIds.isEmpty()) {
            this.auditData = new ArrayList<BasicDBObject>();
            this.total = 0;
            return;
        }

        List<Bson> commonStages = new ArrayList<>();
        commonStages.add(Aggregates.match(Filters.and(
            matchFilter,
            Filters.in(McpAuditInfo.HOST_COLLECTION_ID, parentCollectionIds),
            Filters.in(McpAuditInfo.TYPE, Arrays.asList("mcp-tool", "mcp-resource", "mcp-prompt"))
        )));

        // Sort by lastDetected DESC so $first picks the most-recent record's per-doc fields.
        commonStages.add(Aggregates.sort(Sorts.descending(McpAuditInfo.LAST_DETECTED)));

        commonStages.add(Aggregates.group("$" + McpAuditInfo.RESOURCE_NAME,
            Accumulators.first(McpAuditInfo.RESOURCE_NAME, "$" + McpAuditInfo.RESOURCE_NAME),
            Accumulators.first(McpAuditInfo.TYPE, "$" + McpAuditInfo.TYPE),
            Accumulators.max(McpAuditInfo.LAST_DETECTED, "$" + McpAuditInfo.LAST_DETECTED),
            Accumulators.max(McpAuditInfo.APPROVED_AT, "$" + McpAuditInfo.APPROVED_AT),
            Accumulators.max(McpAuditInfo.UPDATED_TIMESTAMP, "$" + McpAuditInfo.UPDATED_TIMESTAMP),
            Accumulators.first(McpAuditInfo.COMPONENT_RISK_ANALYSIS, "$" + McpAuditInfo.COMPONENT_RISK_ANALYSIS),
            Accumulators.first(McpAuditInfo.API_ACCESS_TYPES, "$" + McpAuditInfo.API_ACCESS_TYPES),
            Accumulators.addToSet("remarksArr", withScopeFields(new BasicDBObject()
                .append(McpAuditInfo.REMARKS, "$" + McpAuditInfo.REMARKS)
                .append(McpAuditInfo.MARKED_BY, "$" + McpAuditInfo.MARKED_BY)
                .append(McpAuditInfo.APPROVAL_CONDITIONS, "$" + McpAuditInfo.APPROVAL_CONDITIONS)
            )),
            Accumulators.addToSet("groupedHostCollectionIds", "$" + McpAuditInfo.HOST_COLLECTION_ID),
            Accumulators.addToSet("groupedHexIds", new BasicDBObject("$toString", "$_id")),
            Accumulators.sum("groupedCount", 1)
        ));

        // Total count
        List<Bson> countPipeline = new ArrayList<>(commonStages);
        countPipeline.add(Aggregates.count("count"));
        long groupTotal = 0;
        try (MongoCursor<BasicDBObject> cursor = McpAuditInfoDao.instance.getMCollection()
                .aggregate(countPipeline, BasicDBObject.class).cursor()) {
            if (cursor.hasNext()) {
                Number n = (Number) cursor.next().get("count");
                if (n != null) groupTotal = n.longValue();
            }
        }
        this.total = groupTotal;

        List<Bson> dataPipeline = new ArrayList<>(commonStages);
        dataPipeline.add(Aggregates.sort(sort));
        dataPipeline.add(Aggregates.skip(skip));
        dataPipeline.add(Aggregates.limit(limit));

        List<BasicDBObject> rows = new ArrayList<>();
        try (MongoCursor<BasicDBObject> cursor = McpAuditInfoDao.instance.getMCollection()
                .aggregate(dataPipeline, BasicDBObject.class).cursor()) {
            while (cursor.hasNext()) {
                BasicDBObject row = cursor.next();
                collapseRemarksArr(row);
                rows.add(row);
            }
        }
        this.auditData = rows;
    }

    static boolean isConditionalApprovalExpired(Object cond, long nowEpochSeconds) {
        if (!(cond instanceof Map)) return false;
        Object expiresAt = ((Map<?, ?>) cond).get("expiresAt");
        if (!(expiresAt instanceof Number)) return false;
        long exp = ((Number) expiresAt).longValue();
        return exp > 0 && nowEpochSeconds > exp;
    }

    // Priority: Rejected=0, ActiveConditional=1, Approved=2, ExpiredConditional=3, UnderReview=4, Pending=5
    // Expired conditional loses to both Rejected and Approved - reverts to null (Pending in UI).
    // Only "Conditionally Approved" entries are checked for expiry; McpAuditInfo.REMARKS_APPROVED with stale
    // approvalConditions in DB is still treated as Approved.
    // Also used by AgenticObserveAction for the AI inventory's Status column.
    static int remarksPriority(String r, Object cond, long nowEpochSeconds) {
        if (McpAuditInfo.REMARKS_REJECTED.equals(r)) return 0;
        if ("Conditionally Approved".equals(r)) {
            return isConditionalApprovalExpired(cond, nowEpochSeconds) ? 3 : 1;
        }
        if (McpAuditInfo.REMARKS_APPROVED.equals(r)) return 2;
        if (McpAuditInfo.REMARKS_UNDER_REVIEW.equals(r)) return 4;
        return 5;
    }

    @SuppressWarnings("unchecked")
    private static void collapseRemarksArr(BasicDBObject row) {
        if (row == null) return;
        Object raw = row.get("remarksArr");
        if (!(raw instanceof List)) {
            row.removeField("remarksArr");
            return;
        }
        long nowEpochSeconds = System.currentTimeMillis() / 1000L;
        int chosenPriority = Integer.MAX_VALUE;
        String displayRemarks = null;
        Object displayMarkedBy = null;
        Map<String, Object> displayEntry = null;
        Object activeConditionalCond = null; // approvalConditions from the active conditional entry, if any
        Object rejectedCond = null;          // non-expired approvalConditions from any Rejected entry

        for (Object o : (List<?>) raw) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> entry = (Map<String, Object>) o;
            String r = entry.get(McpAuditInfo.REMARKS) instanceof String
                    ? (String) entry.get(McpAuditInfo.REMARKS) : null;
            Object cond = entry.get(McpAuditInfo.APPROVAL_CONDITIONS);
            int p = remarksPriority(r, cond, nowEpochSeconds);
            if (p == 1) activeConditionalCond = cond;
            if (p == 0 && cond != null && !isConditionalApprovalExpired(cond, nowEpochSeconds)) {
                rejectedCond = cond; // pick up non-expired conditions from any Rejected entry
            }
            if (p < chosenPriority) {
                chosenPriority = p;
                displayRemarks = r;
                displayMarkedBy = entry.get(McpAuditInfo.MARKED_BY);
                displayEntry = entry;
            }
        }

        if (chosenPriority < Integer.MAX_VALUE) {
            if (chosenPriority == 3) displayRemarks = McpAuditInfo.REMARKS_REJECTED;
            row.put(McpAuditInfo.REMARKS, displayRemarks);
            row.put(McpAuditInfo.MARKED_BY, displayMarkedBy);
            // Expose approvalConditions for Rejected and active-conditional statuses only.
            // For Rejected: prefer active conditional's conditions (Scenario 5),
            // fall back to non-expired conditions from any Rejected entry in the group.
            // For active conditional: show its conditions directly.
            // Strip for Approved and all other statuses.
            Object condToExpose = null;
            if (chosenPriority == 0) {
                condToExpose = activeConditionalCond != null ? activeConditionalCond : rejectedCond;
            } else if (chosenPriority == 1) {
                condToExpose = activeConditionalCond;
            }
            if (condToExpose != null) {
                row.put(McpAuditInfo.APPROVAL_CONDITIONS, condToExpose);
            } else {
                row.removeField(McpAuditInfo.APPROVAL_CONDITIONS);
            }
            // A shown block carries its own scope, not that of a newer unblocked row in the group.
            if (chosenPriority == 0) {
                for (String field : SCOPE_FIELDS) row.put(field, displayEntry.get(field));
            }
        }
        row.removeField("remarksArr");
    }

    private static final List<String> SCOPE_FIELDS = Arrays.asList(McpAuditInfo.TARGET_TAGS, McpAuditInfo.NEGATED_TARGET_TAGS,
        McpAuditInfo.TARGET_DEVICE_IDS, McpAuditInfo.NEGATED_TARGET_DEVICE_IDS, McpAuditInfo.USER_METADATA, McpAuditInfo.NEGATED_TARGET_USER_NAMES);

    // Adds each row's block scope to its remarksArr entry.
    private static BasicDBObject withScopeFields(BasicDBObject entry) {
        for (String field : SCOPE_FIELDS) entry.append(field, "$" + field);
        return entry;
    }

    /**
     * Common function for handling filters
     */
    private List<Bson> prepareFilters(Map<String, List> filters) {
        List<Bson> filterList = new ArrayList<>();
        
        if (filters == null || filters.isEmpty()) {
            return filterList;
        }
        
        // Apply filters
        for(Map.Entry<String, List> entry: filters.entrySet()) {
            String key = entry.getKey();
            List value = entry.getValue();
            if (value == null || value.size() == 0) continue;

            switch (key) {
                case "markedBy":
                case "type":
                case "resourceName":
                case "hostCollectionId":
                case "mcpHost":
                    filterList.add(Filters.in(key, value));
                    break;
                case "lastDetected":
                    if (value.size() >= 2) {
                        filterList.add(Filters.gte(key, value.get(0)));
                        filterList.add(Filters.lte(key, value.get(1)));
                    }
                    break;
                case "apiAccessTypes":
                    // Handle API access types filtering
                    List<Bson> accessTypeFilters = new ArrayList<>();
                    for (Object accessType : value) {
                        accessTypeFilters.add(Filters.elemMatch("apiAccessTypes", Filters.eq("$eq", accessType)));
                    }
                    if (!accessTypeFilters.isEmpty()) {
                        filterList.add(Filters.or(accessTypeFilters));
                    }
                    break;
            }
        }

        return filterList;
    }

    @Setter
    String hexId;
    @Setter
    List<String> hexIds;
    @Setter
    String remarks;
    @Setter
    Map<String, Object> approvalData;
    // When non-empty, also apply the same update to all mcp-tool / mcp-resource /
    // mcp-prompt records belonging to these hostCollectionIds. Used by the UI when
    // a server-level decision should cascade to every component it owns. Tools
    // can still be overridden afterwards via a per-tool action on the child row.
    @Setter
    List<Integer> cascadeHostCollectionIds;
    // When set, the update applies to every mcp-server record whose resourceName
    // resolves to this server name across any AI agent (and to those servers'
    // children when cascading). E.g. value "akto-docs" matches "claudecli.akto-docs",
    // "cursor.akto-docs", and "<device>.cursor.akto-docs" alike.
    @Setter
    String mcpServerForAllAgents;
    private boolean isUnderReview() {
        return McpAuditInfo.REMARKS_UNDER_REVIEW.equals(remarks);
    }

    public String updateAuditData() {
        User user = getSUser();
        String markedBy = user.getLogin();

        try {
            // When the UI is in merged mode, the parent row represents N device-specific
            // records. The shield enforces "rejected wins" across all of them, so the
            // mutation must fan out to every member or the policies will diverge.
            List<ObjectId> targetIds = new ArrayList<>();
            if (hexIds != null && !hexIds.isEmpty()) {
                for (String h : hexIds) {
                    if (h != null && !h.isEmpty()) targetIds.add(new ObjectId(h));
                }
            } else if (hexId != null && !hexId.isEmpty()) {
                targetIds.add(new ObjectId(hexId));
            }

            // "For all agents" mode: discover every mcp-server record whose
            // resourceName matches the requested server (bare, agent-prefixed, or
            // device+agent-prefixed) and pull their hexIds/hostCollectionIds into
            // the update scope.
            List<Integer> allAgentsCollectionIds = new ArrayList<>();
            if (mcpServerForAllAgents != null && !mcpServerForAllAgents.trim().isEmpty()) {
                String escaped = java.util.regex.Pattern.quote(mcpServerForAllAgents.trim());
                Bson serverMatch = Filters.and(
                    Filters.eq(McpAuditInfo.TYPE, Constants.AKTO_MCP_SERVER_TAG),
                    Filters.regex(McpAuditInfo.RESOURCE_NAME, "(^|\\.)" + escaped + "$")
                );
                try (MongoCursor<McpAuditInfo> cursor = McpAuditInfoDao.instance.getMCollection()
                        .find(serverMatch).cursor()) {
                    while (cursor.hasNext()) {
                        McpAuditInfo rec = cursor.next();
                        if (rec.getId() != null && !targetIds.contains(rec.getId())) {
                            targetIds.add(rec.getId());
                        }
                        allAgentsCollectionIds.add(rec.getHostCollectionId());
                    }
                }
            }

            // Users limited to specific collections can only update records of their own agents
            List<Integer> restrictedIds = ArgusCollectionScope.getRestrictedCollectionIds(user);
            if (restrictedIds != null) {
                if (mcpServerForAllAgents != null && !mcpServerForAllAgents.trim().isEmpty()) {
                    addActionError("Not allowed to update this server for all agents");
                    return ERROR.toUpperCase();
                }
                if (!targetIds.isEmpty()) {
                    targetIds = McpAuditInfoDao.instance.getMCollection()
                        .distinct(Constants.ID, Filters.and(Filters.in(Constants.ID, targetIds),
                            Filters.in(McpAuditInfo.HOST_COLLECTION_ID, restrictedIds)), ObjectId.class)
                        .into(new ArrayList<>());
                }
                if (cascadeHostCollectionIds != null) {
                    cascadeHostCollectionIds = cascadeHostCollectionIds.stream()
                        .filter(restrictedIds::contains).collect(Collectors.toList());
                }
            }

            if (targetIds.isEmpty()) {
                addActionError("No record id provided");
                return ERROR.toUpperCase();
            }

            // Server-level only: no blockAll stamping and no cascade, tools keep their own decisions.
            if (isUnderReview()) {
                markUnderReview(Filters.in(Constants.ID, targetIds), markedBy);
                return SUCCESS.toUpperCase();
            }

            int currentTime = Context.now();
            List<Bson> updates = new ArrayList<>();

            if (approvalData != null) {
                updates.add(Updates.set("remarks", approvalData.get("remarks")));
                updates.add(Updates.set("markedBy", markedBy));
                updates.add(Updates.set("updatedTimestamp", currentTime));
                updates.add(Updates.set("approvedAt", currentTime));

                Map<String, Object> conditions = (Map<String, Object>) approvalData.get("conditions");
                if (conditions == null) {
                    conditions = new HashMap<>();
                }
                conditions.put("justification", approvalData.get("justification"));
                updates.add(Updates.set("approvalConditions", conditions));
            } else {
                updates.add(Updates.set("remarks", remarks));
                updates.add(Updates.set("markedBy", markedBy));
                updates.add(Updates.set("updatedTimestamp", currentTime));
                if (McpAuditInfo.REMARKS_APPROVED.equals(remarks)) {
                    updates.add(Updates.set("approvedAt", currentTime));
                }
                updates.add(Updates.unset(McpAuditInfo.APPROVAL_CONDITIONS));
            }
            // Same scope on the server rows and their cascaded tools; cleared unless blocking.
            updates.addAll(scopeUpdates());

            Bson combined = Updates.combine(updates);
            if (targetIds.size() == 1) {
                McpAuditInfoDao.instance.updateOne(Filters.eq(Constants.ID, targetIds.get(0)), combined);
            } else {
                McpAuditInfoDao.instance.updateMany(Filters.in(Constants.ID, targetIds), combined);
            }

            // When blocking for all agents, stamp blockAll=true on every matched server record
            // so newly arriving records for this server name are auto-blocked at ingest time.
            if (mcpServerForAllAgents != null && !mcpServerForAllAgents.trim().isEmpty()
                    && McpAuditInfo.REMARKS_REJECTED.equals(remarks)) {
                McpAuditInfoDao.instance.updateMany(
                    Filters.in(Constants.ID, targetIds),
                    Updates.set(McpAuditInfo.BLOCK_ALL, true)
                );
            }

            // When approving any server, clear blockAll=false on every mcp-server record
            // sharing that server name — derived server-side from the approved record's
            // resourceName so the UI doesn't need to send anything extra.
            if (McpAuditInfo.REMARKS_APPROVED.equals(remarks) && !targetIds.isEmpty()) {
                String approvedServerName = null;
                McpAuditInfo approvedRec = McpAuditInfoDao.instance.getMCollection()
                        .find(Filters.eq(Constants.ID, targetIds.get(0))).first();
                if (approvedRec != null && approvedRec.getResourceName() != null) {
                    String rn = approvedRec.getResourceName();
                    int secondDot = rn.indexOf('.', rn.indexOf('.') + 1);
                    if (secondDot > 0 && secondDot < rn.length() - 1) {
                        approvedServerName = rn.substring(secondDot + 1);
                    } else {
                        approvedServerName = rn;
                    }
                }
                if (approvedServerName != null && !approvedServerName.isEmpty()) {
                    String escaped = java.util.regex.Pattern.quote(approvedServerName);
                    Bson blockAllMatch = Filters.and(
                        Filters.eq(McpAuditInfo.TYPE, Constants.AKTO_MCP_SERVER_TAG),
                        Filters.regex(McpAuditInfo.RESOURCE_NAME, "(^|\\.)" + escaped + "$")
                    );
                    // Users limited to specific collections only clear it on their own agents
                    if (restrictedIds != null) {
                        blockAllMatch = Filters.and(blockAllMatch, Filters.in(McpAuditInfo.HOST_COLLECTION_ID, restrictedIds));
                    }
                    McpAuditInfoDao.instance.updateMany(
                        blockAllMatch,
                        Updates.set(McpAuditInfo.BLOCK_ALL, false)
                    );
                }
            }

            List<Integer> mergedCascade = new ArrayList<>();
            if (cascadeHostCollectionIds != null) mergedCascade.addAll(cascadeHostCollectionIds);
            for (Integer id : allAgentsCollectionIds) {
                if (id != null && !mergedCascade.contains(id)) mergedCascade.add(id);
            }
            if (!mergedCascade.isEmpty()) {
                Bson childFilter = Filters.and(
                    Filters.in(McpAuditInfo.HOST_COLLECTION_ID, mergedCascade),
                    Filters.in(McpAuditInfo.TYPE, Arrays.asList("mcp-tool", "mcp-resource", "mcp-prompt"))
                );
                McpAuditInfoDao.instance.updateMany(childFilter, combined);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error updating audit data: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }

        return SUCCESS.toUpperCase();
    }

    // LLMs / AI Agents tab: browser-llm (default) or ai-agent.
    @Setter
    private String auditType;
    // AI Agents tab: agents to mark, by name; they have no row until first marked.
    @Setter
    private List<String> resourceNames;
    // Who a block applies to, same fields as guardrail policies; none set = everyone.
    @Setter
    private Map<String, List<String>> targetTags;
    @Setter
    private Map<String, Boolean> negatedTargetTags;
    @Setter
    private List<String> targetDeviceIds;
    @Setter
    private boolean negatedTargetDeviceIds;
    @Setter
    private List<String> targetUserNames;
    @Setter
    private boolean negatedTargetUserNames;

    private String resolveAuditType() {
        return Constants.AKTO_AI_AGENT_TAG.equals(auditType) ? Constants.AKTO_AI_AGENT_TAG : Constants.AKTO_BROWSER_LLM_TAG;
    }

    // LLMs / AI Agents tab: fetchAuditData's flat path pinned to one type; not scoped by contextSource (endpoint-only).
    public String fetchLlmAuditData() {
        try {
            if (Constants.AKTO_AI_AGENT_TAG.equals(resolveAuditType())) {
                return fetchAiAgentAuditData();
            }
            if (sortKey == null || sortKey.isEmpty()) {
                sortKey = McpAuditInfo.LAST_DETECTED;
            }
            if (limit <= 0) {
                limit = 20;
            }
            if (skip < 0) {
                skip = 0;
            }

            Bson llmFilter = Filters.eq(McpAuditInfo.TYPE, resolveAuditType());
            Bson filter = llmFilter;

            String safeSearch = sanitizeSearch(searchString);
            if (safeSearch != null) {
                filter = Filters.and(filter, Filters.or(
                    Filters.regex(McpAuditInfo.REMARKS, safeSearch, "i"),
                    Filters.regex(McpAuditInfo.RESOURCE_NAME, safeSearch, "i")
                ));
            }

            // Remarks filter: Rejected = blocked, Under review as stored; Approved also covers
            // not-yet-audited rows, which the UI shows as Approved.
            List<String> remarksChoices = popListFilter(filters, McpAuditInfo.REMARKS);
            if (remarksChoices != null && !remarksChoices.isEmpty()) {
                List<Bson> byChoice = new ArrayList<>();
                for (String choice : remarksChoices) {
                    if (McpAuditInfo.REMARKS_REJECTED.equals(choice) || McpAuditInfo.REMARKS_UNDER_REVIEW.equals(choice)) {
                        byChoice.add(Filters.eq(McpAuditInfo.REMARKS, choice));
                    } else {
                        byChoice.add(Filters.nin(McpAuditInfo.REMARKS, Arrays.asList(McpAuditInfo.REMARKS_REJECTED, McpAuditInfo.REMARKS_UNDER_REVIEW)));
                    }
                }
                filter = Filters.and(filter, Filters.or(byChoice));
            }

            List<Bson> additionalFilters = prepareFilters(filters);
            if (!additionalFilters.isEmpty()) {
                filter = Filters.and(filter, Filters.and(additionalFilters));
            }

            Bson sort = sortOrder == 1 ? Sorts.ascending(sortKey) : Sorts.descending(sortKey);
            this.auditData = McpAuditInfoDao.instance.findAll(filter, skip, limit, sort);
            this.total = McpAuditInfoDao.instance.count(filter);

            List<String> markedByUsers = new ArrayList<>();
            for (String m : McpAuditInfoDao.instance.getMCollection().distinct(McpAuditInfo.MARKED_BY, llmFilter, String.class)) {
                if (m != null && !m.isEmpty()) markedByUsers.add(m);
            }
            Collections.sort(markedByUsers);
            auditFilterOptions = new BasicDBObject();
            auditFilterOptions.put("markedBy", markedByUsers);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching LLM audit data: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }
    }

    // LLMs / AI Agents tab: updateAuditData for the selected rows of one type, without MCP blockAll / cascade.
    public String updateLlmAuditData() {
        User user = getSUser();
        String markedBy = user.getLogin();

        try {
            // Only Allow / Block / Mark under review; guardrails enforces Rejected rows.
            if (!isUnderReview() && !McpAuditInfo.REMARKS_APPROVED.equals(remarks) && !McpAuditInfo.REMARKS_REJECTED.equals(remarks)) {
                addActionError("Invalid status");
                return ERROR.toUpperCase();
            }
            if (Constants.AKTO_AI_AGENT_TAG.equals(resolveAuditType())) {
                return updateAiAgentAuditData(markedBy);
            }
            List<ObjectId> targetIds = new ArrayList<>();
            if (hexIds != null) {
                for (String h : hexIds) {
                    if (h != null && !h.isEmpty()) targetIds.add(new ObjectId(h));
                }
            }

            // Users limited to specific collections can only update records of their own agents
            List<Integer> restrictedIds = ArgusCollectionScope.getRestrictedCollectionIds(user);
            if (restrictedIds != null && !targetIds.isEmpty()) {
                targetIds = McpAuditInfoDao.instance.getMCollection()
                    .distinct(Constants.ID, Filters.and(Filters.in(Constants.ID, targetIds),
                        Filters.in(McpAuditInfo.HOST_COLLECTION_ID, restrictedIds)), ObjectId.class)
                    .into(new ArrayList<>());
            }

            if (targetIds.isEmpty()) {
                addActionError("No record id provided");
                return ERROR.toUpperCase();
            }

            Bson match = Filters.and(Filters.in(Constants.ID, targetIds), Filters.eq(McpAuditInfo.TYPE, resolveAuditType()));
            if (isUnderReview()) {
                markUnderReview(match, markedBy);
            } else {
                McpAuditInfoDao.instance.updateMany(match, Updates.combine(decisionUpdates(markedBy)));
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error updating LLM audit data: " + e.getMessage(), LogDb.DASHBOARD);
            return ERROR.toUpperCase();
        }

        return SUCCESS.toUpperCase();
    }

    // Allow / Block fields shared by the LLMs and AI Agents tabs.
    private List<Bson> decisionUpdates(String markedBy) {
        int currentTime = Context.now();
        List<Bson> updates = new ArrayList<>();
        updates.add(Updates.set(McpAuditInfo.REMARKS, remarks));
        updates.add(Updates.set(McpAuditInfo.MARKED_BY, markedBy));
        updates.add(Updates.set(McpAuditInfo.UPDATED_TIMESTAMP, currentTime));
        if (McpAuditInfo.REMARKS_APPROVED.equals(remarks)) {
            updates.add(Updates.set(McpAuditInfo.APPROVED_AT, currentTime));
        }
        updates.add(Updates.unset(McpAuditInfo.APPROVAL_CONDITIONS));
        updates.addAll(scopeUpdates());
        return updates;
    }

    // Mark under review replaces an approval (never a block) with remarks "Under review".
    private List<Bson> underReviewUpdates(String markedBy) {
        List<Bson> updates = new ArrayList<>();
        updates.add(Updates.set(McpAuditInfo.REMARKS, McpAuditInfo.REMARKS_UNDER_REVIEW));
        updates.add(Updates.unset(McpAuditInfo.APPROVAL_CONDITIONS));
        updates.add(Updates.set(McpAuditInfo.MARKED_BY, markedBy));
        updates.add(Updates.set(McpAuditInfo.UPDATED_TIMESTAMP, Context.now()));
        updates.addAll(scopeUpdates());
        return updates;
    }

    // Blocked records are skipped, so marking under review can never unblock anything.
    private void markUnderReview(Bson match, String markedBy) {
        McpAuditInfoDao.instance.updateMany(
            Filters.and(match, Filters.ne(McpAuditInfo.REMARKS, McpAuditInfo.REMARKS_REJECTED)),
            Updates.combine(underReviewUpdates(markedBy)));
    }

    // A block keeps its scope; allowing clears it, so the row applies to everyone again.
    private List<Bson> scopeUpdates() {
        boolean blocked = McpAuditInfo.REMARKS_REJECTED.equals(remarks);
        List<Bson> updates = new ArrayList<>();
        updates.add(blocked && targetTags != null && !targetTags.isEmpty()
            ? Updates.set(McpAuditInfo.TARGET_TAGS, targetTags) : Updates.unset(McpAuditInfo.TARGET_TAGS));
        updates.add(blocked && negatedTargetTags != null && !negatedTargetTags.isEmpty()
            ? Updates.set(McpAuditInfo.NEGATED_TARGET_TAGS, negatedTargetTags) : Updates.unset(McpAuditInfo.NEGATED_TARGET_TAGS));
        updates.add(blocked && targetDeviceIds != null && !targetDeviceIds.isEmpty()
            ? Updates.set(McpAuditInfo.TARGET_DEVICE_IDS, targetDeviceIds) : Updates.unset(McpAuditInfo.TARGET_DEVICE_IDS));
        List<AgenticUsers> userMetadata = blocked ? AgentUsersDao.instance.resolveUserMetadata(targetUserNames) : Collections.emptyList();
        updates.add(userMetadata.isEmpty() ? Updates.unset(McpAuditInfo.USER_METADATA) : Updates.set(McpAuditInfo.USER_METADATA, userMetadata));
        updates.add(Updates.set(McpAuditInfo.NEGATED_TARGET_DEVICE_IDS, blocked && negatedTargetDeviceIds));
        updates.add(Updates.set(McpAuditInfo.NEGATED_TARGET_USER_NAMES, blocked && negatedTargetUserNames));
        return updates;
    }

    // AI Agents tab: Agentic assets' agents joined with their decisions; filtered, sorted and paged in memory.
    private String fetchAiAgentAuditData() {
        List<McpAuditInfo> agents = new AgenticObserveAction().fetchAiAgentAuditRows();
        Map<String, McpAuditInfo> decisions = aiAgentDecisions(agents);

        List<String> remarksChoices = popListFilter(filters, McpAuditInfo.REMARKS);
        List<String> markedByChoices = popListFilter(filters, McpAuditInfo.MARKED_BY);
        List<String> range = popListFilter(filters, McpAuditInfo.LAST_DETECTED);
        double from = range != null && range.size() == 2 ? Double.parseDouble(range.get(0)) : Double.NEGATIVE_INFINITY;
        double to = range != null && range.size() == 2 ? Double.parseDouble(range.get(1)) : Double.POSITIVE_INFINITY;
        String search = StringUtils.trimToEmpty(searchString).toLowerCase(Locale.ROOT);
        boolean onlyBlocked = remarksChoices != null && remarksChoices.size() == 1 && McpAuditInfo.REMARKS_REJECTED.equals(remarksChoices.get(0));
        boolean onlyAllowed = remarksChoices != null && remarksChoices.size() == 1 && !onlyBlocked;

        List<McpAuditInfo> rows = new ArrayList<>();
        Set<String> markedByUsers = new TreeSet<>();
        for (McpAuditInfo agent : agents) {
            McpAuditInfo row = decisions.getOrDefault(agent.getResourceName(), agent);
            row.setLastDetected(agent.getLastDetected());
            if (StringUtils.isNotBlank(row.getMarkedBy())) markedByUsers.add(row.getMarkedBy());
            boolean blocked = McpAuditInfo.REMARKS_REJECTED.equals(row.getRemarks());
            if ((onlyBlocked && !blocked) || (onlyAllowed && blocked)) continue;
            if (markedByChoices != null && !markedByChoices.contains(row.getMarkedBy())) continue;
            if (row.getLastDetected() < from || row.getLastDetected() > to) continue;
            if (!search.isEmpty() && !row.getResourceName().toLowerCase(Locale.ROOT).contains(search)
                    && !McpClientRegistry.formatDisplayName(row.getResourceName()).toLowerCase(Locale.ROOT).contains(search)) continue;
            rows.add(row);
        }

        Comparator<McpAuditInfo> order = McpAuditInfo.UPDATED_TIMESTAMP.equals(sortKey)
            ? Comparator.comparingInt(McpAuditInfo::getUpdatedTimestamp)
            : Comparator.comparingInt(McpAuditInfo::getLastDetected);
        rows.sort(sortOrder == 1 ? order : order.reversed());

        this.total = rows.size();
        int start = Math.min(Math.max(skip, 0), rows.size());
        this.auditData = rows.subList(start, Math.min(start + (limit > 0 ? limit : 20), rows.size()));
        auditFilterOptions = new BasicDBObject();
        auditFilterOptions.put("markedBy", new ArrayList<>(markedByUsers));
        return SUCCESS.toUpperCase();
    }

    // Decision rows of these agents; adds names picked up since marking so guardrails keeps matching them.
    private static Map<String, McpAuditInfo> aiAgentDecisions(List<McpAuditInfo> agents) {
        Map<String, List<String>> rawValuesByName = new HashMap<>();
        for (McpAuditInfo agent : agents) rawValuesByName.put(agent.getResourceName(), agent.getRawValues());
        Map<String, McpAuditInfo> decisions = new HashMap<>();
        List<WriteModel<McpAuditInfo>> writes = new ArrayList<>();
        for (McpAuditInfo d : McpAuditInfoDao.instance.findAll(Filters.and(
                Filters.eq(McpAuditInfo.TYPE, Constants.AKTO_AI_AGENT_TAG), Filters.in(McpAuditInfo.RESOURCE_NAME, rawValuesByName.keySet())))) {
            decisions.put(d.getResourceName(), d);
            List<String> raws = rawValuesByName.get(d.getResourceName());
            if (d.getRawValues() == null || !d.getRawValues().containsAll(raws)) {
                writes.add(new UpdateOneModel<>(Filters.eq(Constants.ID, d.getId()), Updates.addEachToSet(McpAuditInfo.RAW_VALUES, raws)));
            }
        }
        if (!writes.isEmpty()) {
            McpAuditInfoDao.instance.getMCollection().bulkWrite(writes, new BulkWriteOptions().ordered(false));
        }
        return decisions;
    }

    // AI Agents tab: upserts each selected agent's decision row; unknown names are ignored.
    private String updateAiAgentAuditData(String markedBy) {
        Set<String> selected = resourceNames == null ? Collections.emptySet() : new HashSet<>(resourceNames);
        List<WriteModel<McpAuditInfo>> writes = new ArrayList<>();
        List<Bson> decision = isUnderReview() ? underReviewUpdates(markedBy) : decisionUpdates(markedBy);
        // Under review never touches a blocked agent (same rule as markUnderReview).
        Set<String> blocked = isUnderReview()
            ? McpAuditInfoDao.instance.getMCollection().distinct(McpAuditInfo.RESOURCE_NAME, Filters.and(
                Filters.eq(McpAuditInfo.TYPE, Constants.AKTO_AI_AGENT_TAG),
                Filters.eq(McpAuditInfo.REMARKS, McpAuditInfo.REMARKS_REJECTED),
                Filters.in(McpAuditInfo.RESOURCE_NAME, selected)), String.class).into(new HashSet<>())
            : Collections.emptySet();
        for (McpAuditInfo agent : new AgenticObserveAction().fetchAiAgentAuditRows()) {
            if (!selected.contains(agent.getResourceName()) || blocked.contains(agent.getResourceName())) continue;
            List<Bson> updates = new ArrayList<>(decision);
            updates.add(Updates.max(McpAuditInfo.LAST_DETECTED, agent.getLastDetected()));
            updates.add(Updates.addEachToSet(McpAuditInfo.RAW_VALUES, agent.getRawValues()));
            updates.add(Updates.setOnInsert(McpAuditInfo.CONTEXT_SOURCE, CONTEXT_SOURCE.ENDPOINT.name()));
            writes.add(new UpdateOneModel<>(
                Filters.and(Filters.eq(McpAuditInfo.TYPE, Constants.AKTO_AI_AGENT_TAG), Filters.eq(McpAuditInfo.RESOURCE_NAME, agent.getResourceName())),
                Updates.combine(updates), new UpdateOptions().upsert(true)));
        }
        if (writes.isEmpty()) {
            addActionError("No AI agent selected");
            return ERROR.toUpperCase();
        }
        McpAuditInfoDao.instance.getMCollection().bulkWrite(writes, new BulkWriteOptions().ordered(false));
        return SUCCESS.toUpperCase();
    }

    @Override
    public String execute() throws Exception {
        return "";
    }
}
