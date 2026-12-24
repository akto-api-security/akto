package com.akto.action;

import com.akto.dao.ApiCollectionsDao;
import com.akto.dao.context.Context;
import com.akto.dto.ApiCollection;
import com.akto.util.Constants;
import com.akto.util.enums.GlobalEnums;
import com.akto.dao.nhi_governance.NhiIdentityDao;
import com.akto.dao.nhi_governance.NhiViolationDao;
import com.akto.dto.nhi_governance.NhiIdentity;
import com.akto.dto.nhi_governance.NhiViolation;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.mongodb.client.MongoCursor;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Facet;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import com.opensymphony.xwork2.Action;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public class NhiGovernanceIdentitiesAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(NhiGovernanceIdentitiesAction.class, LogDb.DASHBOARD);

    @Getter
    private List<NhiIdentity> identities;

    @Getter
    private boolean success = false;

    @Setter
    private String identityId;

    @Setter
    private List<String> identityIds;

    @Setter
    private int startTimestamp;

    @Setter
    private int endTimestamp;

    // ---- Server-side pagination for fetchAllNhiIdentities (ATLAS NHI Governance) ----
    @Setter private int skip;
    @Setter private int limit;
    @Setter private String sortKey;
    @Setter private int sortOrder;      // 1 asc, -1 desc (Mongo convention)
    @Setter private String queryValue;  // search on identityName / agentName
    @Setter private String status;      // "Active" / "Expired" / "Disabled" / null-or-"All"
    @Setter private String identityType; // e.g. "OAuth Token"; null = all types
    @Setter private List<String> sourceTypes;
    @Setter private String usedFor;      // tab filter: AI_AGENT / MCP_SERVER; null = all
    @Setter private String lifecycle;    // EXPIRED / EXPIRING_SOON / NO_EXPIRY / HEALTHY; null = all
    @Setter private String ownerCategory; // enterprise / personal / unknown (no owner email or unclassified); null = all
    @Getter private long total;
    @Getter private Map<String, Map<String, Integer>> violationCounts; // hexId -> severity -> open violations, for the page

    // ---- Lightweight counts for fetchNhiIdentitiesStats (summary cards / tab badges) ----
    @Setter private List<String> violatingIdentityIds; // hex ids known to have violations (from the
                                                        // already-fetched, cheap
                                                        // fetchViolationCountsByIdentity) — NOT
                                                        // identityName, which isn't unique across
                                                        // identities.
    @Getter private long statTotal;
    @Getter private long statExpired;
    @Getter private long statDisabled;
    @Getter private long statWithViolations;
    @Getter private List<BasicDBObject> statByType;   // [{_id: identityType, count}]
    @Getter private List<BasicDBObject> statBySource;
    @Getter private List<BasicDBObject> statByUsedFor; // [{_id: usedFor, count}]
    @Getter private List<BasicDBObject> statTopAgents; // [{_id: agentName, count}], top 5
    @Getter private long statExpiringSoon;            // expires within EXPIRING_SOON_SECONDS
    @Getter private List<NhiIdentity> expiringSoon;   // the soonest few of those
    @Getter private List<BasicDBObject> statViolationsBySeverity; // [{_id: severity, count}] of open violations
    @Getter private Map<String, Long> statLifecycle;   // lifecycle -> identities
    @Getter private Map<String, Long> statOwnerCategories; // enterprise / personal / unknown -> identities

    private static final int EXPIRING_SOON_SECONDS = 30 * 24 * 60 * 60;
    private static final int TOP_LIST_SIZE = 5;

    // NhiIdentityDao extends the plain AccountsContextDao (not AccountsContextDaoWithContextSource
    // like NhiViolationDao), so contextSource is applied explicitly here, mirroring
    // NhiGovernanceViolationsAction.buildBaseMatchConditions.
    private List<Bson> buildIdentityMatchConditions() {
        List<Bson> matchConditions = new ArrayList<>();
        if (Context.contextSource.get() != null) {
            matchConditions.add(Filters.eq(NhiIdentity.CONTEXT_SOURCE, Context.contextSource.get().name()));
        }
        if (startTimestamp > 0 && endTimestamp > 0) {
            matchConditions.add(Filters.gte(NhiIdentity.CREATED_AT, startTimestamp));
            matchConditions.add(Filters.lte(NhiIdentity.CREATED_AT, endTimestamp));
        }
        return matchConditions;
    }

    private static Bson combineIdentityMatch(List<Bson> conditions) {
        if (conditions.isEmpty()) return Filters.empty();
        return conditions.size() == 1 ? conditions.get(0) : Filters.and(conditions);
    }

    private static void joinDiscovery(List<Bson> pipeline, boolean details) {
        if (Context.contextSource.get() != GlobalEnums.CONTEXT_SOURCE.AGENTIC) return;
        Document fields = new Document("resourceName", 1).append("resourceArn", 1).append("resourceType", 1);
        if (details) {
            for (String field : Arrays.asList("ownership", "creator", "foundationModel", "executionRoleArn", "gatewayTargets",
                    "gateways", "runtimeArn", "actionGroups", "remoteMcpServers", "resourceType", "discoveryWarnings")) {
                fields.append(field, 1);
            }
        }
        Document lookup = new Document("from", ApiCollectionsDao.instance.getCollName())
                .append("let", new Document("collection", "$agentCollectionId").append("resource", "$deviceId").append("seen", "$metadata.observedAt"))
                .append("pipeline", Arrays.asList(
                        new Document("$match", new Document("$expr", new Document("$eq", Arrays.asList("$_id", "$$collection")))
                                .append(ApiCollection._DEACTIVATED, new Document("$ne", true))
                                .append(ApiCollection._TYPE, new Document("$ne", ApiCollection.Type.API_GROUP.name()))
                                .append("tagsList.keyName", new Document("$in", Arrays.asList(Constants.AKTO_GEN_AI_TAG, Constants.AKTO_MCP_SERVER_TAG)))
                                .append("tagsList", new Document("$not", new Document("$elemMatch", new Document("keyName",
                                        Constants.AKTO_ENDPOINT_SOURCE_TAG).append("value", Constants.AKTO_ENDPOINT_SOURCE_VALUE))))),
                        new Document("$project", new Document("awsDiscovery.observedAt", 1).append("details", new Document("$mergeObjects",
                                Arrays.asList("$awsDiscovery", "$awsDiscoveryPartial")))),
                        new Document("$match", new Document("details.resourceType", new Document("$in", Arrays.asList("AGENT", "HARNESS", "RUNTIME")))
                                .append("$expr", new Document("$and", Arrays.asList(
                                        new Document("$eq", Arrays.asList("$details.resourceArn", "$$resource")),
                                        new Document("$gte", Arrays.asList("$$seen", "$awsDiscovery.observedAt")))))),
                        new Document("$replaceRoot", new Document("newRoot", "$details")),
                        new Document("$project", fields)))
                .append("as", "joinedDiscovery");
        pipeline.add(new Document("$lookup", lookup));
        pipeline.add(Aggregates.match(Filters.or(
                Filters.nin(NhiIdentity.SOURCE_TYPE, "AWS_BEDROCK", "AWS_AGENTCORE"),
                Filters.exists("joinedDiscovery.0"))));
        Document additions = new Document(NhiIdentity.AGENT_NAME, new Document("$ifNull", Arrays.asList(
                new Document("$arrayElemAt", Arrays.asList("$joinedDiscovery.resourceName", 0)), "$agentName")));
        if (details) additions.append("metadata.discovery", new Document("$arrayElemAt", Arrays.asList("$joinedDiscovery", 0)));
        pipeline.add(new Document("$addFields", additions));
        pipeline.add(new Document("$project", new Document("joinedDiscovery", 0)));
    }

    private static void groupWorkloadLinks(List<Bson> pipeline) {
        Document key = new Document("$cond", Arrays.asList(
                new Document("$in", Arrays.asList("$sourceType", Arrays.asList("AWS_BEDROCK", "AWS_AGENTCORE"))),
                "$source", "$_id"));
        pipeline.add(Aggregates.sort(Sorts.ascending("_id")));
        pipeline.add(Aggregates.group(key, Accumulators.first("row", "$$ROOT"),
                Accumulators.push("links", new Document("id", "$agentCollectionId").append("name", "$agentName")
                        .append("identityId", new Document("$toString", "$_id")))));
        pipeline.add(new Document("$set", new Document("row.metadata.workloads", "$links")));
        pipeline.add(new Document("$replaceRoot", new Document("newRoot", "$row")));
    }

    private static String mapIdentitySortField(String key) {
        if (key == null) return NhiIdentity.CREATED_AT;
        switch (key) {
            case "identityName": return NhiIdentity.IDENTITY_NAME;
            case "expiryDate": return NhiIdentity.EXPIRY_DATE;
            case "lastUsedAt": return NhiIdentity.LAST_USED_AT;
            case "createdAt":
            default: return NhiIdentity.CREATED_AT;
        }
    }

    // Unpaginated — feeds IdentityOverviewGraph's topology graph, which needs every identity
    // (grouped by agent) to fan out correctly, not just one page. Mirrors DeviceEndpoints.jsx's
    // fetchDeviceChildren keeping a separate full-fetch alongside its own paginated grid.
    public String fetchNhiIdentities() {
        try {
            Bson filter = combineIdentityMatch(buildIdentityMatchConditions());
            List<Bson> pipeline = new ArrayList<>();
            pipeline.add(Aggregates.match(filter));
            joinDiscovery(pipeline, false);
            identities = NhiIdentityDao.instance.getMCollection().aggregate(pipeline).into(new ArrayList<>());
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching NHI identities: " + e.getMessage());
            addActionError(e.getMessage());
            return Action.ERROR.toUpperCase();
        }
    }

    /**
     * Server-side paginated identities list (ATLAS NHI Governance Identities page). Replaces the
     * old load-all-then-paginate-client-side behaviour for the table itself — fetchNhiIdentities()
     * above still exists unpaginated for the topology graph, which genuinely needs every row.
     * Default sort is createdAt descending (most recently discovered first) rather than the old
     * client-side "most violations first" ranking — replicating that server-side would need a
     * $lookup into nhi_violations (identities don't carry a denormalized violation count).
     */
    public String fetchAllNhiIdentities() {
        try {
            List<Bson> matchConditions = buildIdentityMatchConditions();
            if (Context.contextSource.get() == GlobalEnums.CONTEXT_SOURCE.AGENTIC && sourceTypes != null && !sourceTypes.isEmpty()) {
                matchConditions.add(Filters.in(NhiIdentity.SOURCE_TYPE, sourceTypes));
            }
            if (StringUtils.isNotBlank(usedFor)) {
                matchConditions.add(Filters.eq(NhiIdentity.USED_FOR, usedFor));
            }
            if ("unknown".equalsIgnoreCase(ownerCategory)) {
                matchConditions.add(Filters.nin(NhiIdentity.OWNER_EMAIL_CATEGORY, "enterprise", "personal"));
            } else if (StringUtils.isNotBlank(ownerCategory)) {
                matchConditions.add(Filters.eq(NhiIdentity.OWNER_EMAIL_CATEGORY, ownerCategory));
            }
            Bson lifecycleFilter = lifecycleFilter(lifecycle, (int) (System.currentTimeMillis() / 1000));
            if (lifecycleFilter != null) {
                matchConditions.add(lifecycleFilter);
            }
            if (StringUtils.isNotBlank(identityType)) {
                matchConditions.add(Filters.eq(NhiIdentity.IDENTITY_TYPE, identityType));
            }
            if (StringUtils.isNotBlank(status) && !"All".equalsIgnoreCase(status)) {
                if ("Active".equalsIgnoreCase(status)) {
                    int nowEpoch = (int) (System.currentTimeMillis() / 1000);
                    matchConditions.add(Filters.ne(NhiIdentity.STATUS, "INACTIVE"));
                    matchConditions.add(Filters.or(Filters.lte(NhiIdentity.EXPIRY_DATE, 0), Filters.gte(NhiIdentity.EXPIRY_DATE, nowEpoch)));
                } else if ("Expired".equalsIgnoreCase(status)) {
                    int nowEpoch = (int) (System.currentTimeMillis() / 1000);
                    matchConditions.add(Filters.gt(NhiIdentity.EXPIRY_DATE, 0));
                    matchConditions.add(Filters.lt(NhiIdentity.EXPIRY_DATE, nowEpoch));
                } else if ("Disabled".equalsIgnoreCase(status)) {
                    matchConditions.add(Filters.eq(NhiIdentity.STATUS, "INACTIVE"));
                }
            }
            boolean argus = Context.contextSource.get() == GlobalEnums.CONTEXT_SOURCE.AGENTIC;
            Bson search = null;
            if (StringUtils.isNotBlank(queryValue)) {
                String q = Pattern.quote(queryValue.trim());
                search = Filters.or(Filters.regex(NhiIdentity.IDENTITY_NAME, q, "i"),
                        Filters.regex(argus ? "metadata.workloads.name" : NhiIdentity.AGENT_NAME, q, "i"));
            }
            if (search != null && !argus) matchConditions.add(search);
            Bson matchFilter = combineIdentityMatch(matchConditions);
            List<Bson> pipeline = new ArrayList<>();
            pipeline.add(Aggregates.match(matchFilter));
            if (argus) {
                joinDiscovery(pipeline, false);
                groupWorkloadLinks(pipeline);
                if (search != null) pipeline.add(Aggregates.match(search));
                List<Bson> counts = new ArrayList<>(pipeline);
                counts.add(Aggregates.count());
                Document count = NhiIdentityDao.instance.getMCollection().aggregate(counts, Document.class).first();
                total = count == null ? 0 : ((Number) count.get("count")).intValue();
            } else {
                total = NhiIdentityDao.instance.count(matchFilter);
            }

            String sortField = mapIdentitySortField(sortKey);
            int lim = (limit <= 0) ? 50 : Math.min(limit, 500);
            int sk = Math.max(skip, 0);

            pipeline.add(Aggregates.sort((sortOrder < 0) ? Sorts.descending(sortField) : Sorts.ascending(sortField)));
            pipeline.add(Aggregates.skip(sk));
            pipeline.add(Aggregates.limit(lim));
            joinDiscovery(pipeline, true);

            MongoCursor<NhiIdentity> cursor = NhiIdentityDao.instance.getMCollection()
                    .aggregate(pipeline, NhiIdentity.class).cursor();

            identities = new ArrayList<>();
            while (cursor.hasNext()) {
                identities.add(cursor.next());
            }
            violationCounts = openViolationCounts(identities);

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching paginated NHI identities: " + e.getMessage());
            addActionError(e.getMessage());
            return Action.ERROR.toUpperCase();
        }
    }

    /**
     * Cheap counts-only companion to fetchAllNhiIdentities — feeds the Identities page's summary
     * cards and tab badges without pulling the full account's identity documents over the wire
     * (that used to happen via the old unpaginated fetchNhiIdentities(), which returns 13.8k+ docs
     * on the Atlas Scale Test account just to compute four numbers). Four independent count()
     * calls rather than one $facet — simplest correct fix; revisit as a single $facet if profiling
     * shows the round trips matter.
     */
    public String fetchNhiIdentitiesStats() {
        try {
            List<Bson> baseConditions = buildIdentityMatchConditions();
            Bson baseFilter = combineIdentityMatch(baseConditions);
            if (Context.contextSource.get() == GlobalEnums.CONTEXT_SOURCE.AGENTIC) {
                return workloadStats(baseFilter);
            }
            statTotal = NhiIdentityDao.instance.count(baseFilter);

            int nowEpoch = (int) (System.currentTimeMillis() / 1000);
            List<Bson> expiredConditions = new ArrayList<>(baseConditions);
            expiredConditions.add(Filters.gt(NhiIdentity.EXPIRY_DATE, 0));
            expiredConditions.add(Filters.lt(NhiIdentity.EXPIRY_DATE, nowEpoch));
            statExpired = NhiIdentityDao.instance.count(combineIdentityMatch(expiredConditions));

            List<Bson> disabledConditions = new ArrayList<>(baseConditions);
            disabledConditions.add(Filters.eq(NhiIdentity.STATUS, "INACTIVE"));
            statDisabled = NhiIdentityDao.instance.count(combineIdentityMatch(disabledConditions));

            if (violatingIdentityIds != null && !violatingIdentityIds.isEmpty()) {
                List<ObjectId> objectIds = new ArrayList<>();
                for (String hexId : violatingIdentityIds) {
                    try {
                        objectIds.add(new ObjectId(hexId));
                    } catch (IllegalArgumentException ignored) {
                        // skip malformed ids rather than failing the whole stats call
                    }
                }
                List<Bson> withViolationsConditions = new ArrayList<>(baseConditions);
                withViolationsConditions.add(Filters.in(NhiIdentity.ID, objectIds));
                statWithViolations = NhiIdentityDao.instance.count(combineIdentityMatch(withViolationsConditions));
            } else {
                statWithViolations = 0;
            }

            List<Bson> openViolations = new ArrayList<>();
            if (Context.contextSource.get() != null) {
                openViolations.add(Filters.eq(NhiViolation.CONTEXT_SOURCE, Context.contextSource.get().name()));
            }
            openViolations.add(Filters.ne(NhiViolation.STATUS, "Fixed"));
            if (startTimestamp > 0 && endTimestamp > 0) {
                openViolations.add(Filters.gte(NhiViolation.DISCOVERED_AT, startTimestamp));
                openViolations.add(Filters.lte(NhiViolation.DISCOVERED_AT, endTimestamp));
            }
            statViolationsBySeverity = new ArrayList<>();
            try (MongoCursor<BasicDBObject> cursor = NhiViolationDao.instance.getMCollection().aggregate(Arrays.asList(
                    Aggregates.match(Filters.and(openViolations)),
                    Aggregates.group("$" + NhiViolation.SEVERITY, Accumulators.sum("count", 1))), BasicDBObject.class).cursor()) {
                while (cursor.hasNext()) statViolationsBySeverity.add(cursor.next());
            }

            statLifecycle = new HashMap<>();
            for (String state : LIFECYCLE_STATES) {
                List<Bson> conditions = new ArrayList<>(baseConditions);
                conditions.add(lifecycleFilter(state, nowEpoch));
                statLifecycle.put(state, NhiIdentityDao.instance.count(combineIdentityMatch(conditions)));
            }

            statOwnerCategories = new HashMap<>();
            for (BasicDBObject row : countBy(baseFilter, NhiIdentity.OWNER_EMAIL_CATEGORY, 0)) {
                Object value = row.get("_id");
                String category = "enterprise".equals(value) || "personal".equals(value) ? (String) value : "unknown";
                statOwnerCategories.merge(category, ((Number) row.get("count")).longValue(), Long::sum);
            }

            statByType = countBy(baseFilter, NhiIdentity.IDENTITY_TYPE, 0);
            statByUsedFor = countBy(baseFilter, NhiIdentity.USED_FOR, 0);
            statTopAgents = countBy(baseFilter, NhiIdentity.AGENT_NAME, TOP_LIST_SIZE);

            List<Bson> expiringConditions = new ArrayList<>(baseConditions);
            expiringConditions.add(Filters.gte(NhiIdentity.EXPIRY_DATE, nowEpoch));
            expiringConditions.add(Filters.lte(NhiIdentity.EXPIRY_DATE, nowEpoch + EXPIRING_SOON_SECONDS));
            expiringConditions.add(Filters.ne(NhiIdentity.STATUS, "INACTIVE"));
            Bson expiringFilter = combineIdentityMatch(expiringConditions);
            statExpiringSoon = NhiIdentityDao.instance.count(expiringFilter);
            expiringSoon = NhiIdentityDao.instance.findAll(expiringFilter, 0, TOP_LIST_SIZE, Sorts.ascending(NhiIdentity.EXPIRY_DATE));

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error fetching NHI identities stats: " + e.getMessage());
            addActionError(e.getMessage());
            return Action.ERROR.toUpperCase();
        }
    }

    private static List<BasicDBObject> buckets(Document stats, String key) {
        List<BasicDBObject> rows = new ArrayList<>();
        for (Document bucket : stats.getList(key, Document.class)) rows.add(new BasicDBObject(bucket));
        return rows;
    }

    private static long countFacet(Document stats, String key) {
        List<Document> rows = stats.getList(key, Document.class);
        return rows.isEmpty() ? 0 : ((Number) rows.get(0).get("count")).longValue();
    }

    private String workloadStats(Bson filter) {
        int now = Context.now();
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(filter));
        joinDiscovery(pipeline, false);
        groupWorkloadLinks(pipeline);
        List<Facet> facets = new ArrayList<>();
        for (String field : Arrays.asList(NhiIdentity.IDENTITY_TYPE, NhiIdentity.SOURCE_TYPE, NhiIdentity.USED_FOR)) {
            facets.add(new Facet(field, Aggregates.sortByCount("$" + field)));
        }
        facets.add(new Facet("agents", Aggregates.unwind("$metadata.workloads"),
                Aggregates.sortByCount("$metadata.workloads.name"), Aggregates.limit(TOP_LIST_SIZE)));
        facets.add(new Facet("owners", Aggregates.sortByCount("$" + NhiIdentity.OWNER_EMAIL_CATEGORY)));
        facets.add(new Facet("disabled", Aggregates.match(Filters.eq(NhiIdentity.STATUS, "INACTIVE")), Aggregates.count()));
        facets.add(new Facet("total", Aggregates.count()));
        for (String state : LIFECYCLE_STATES) {
            facets.add(new Facet(state, Aggregates.match(lifecycleFilter(state, now)), Aggregates.count()));
        }
        Bson soon = Aggregates.match(Filters.and(lifecycleFilter("EXPIRING_SOON", now), Filters.ne(NhiIdentity.STATUS, "INACTIVE")));
        facets.add(new Facet("soon", soon, Aggregates.count()));
        facets.add(new Facet("violating", Aggregates.match(Filters.in("metadata.workloads.identityId",
                violatingIdentityIds == null ? new ArrayList<String>() : violatingIdentityIds)), Aggregates.count()));
        List<Bson> violations = new ArrayList<>();
        violations.add(Aggregates.unwind("$metadata.workloads"));
        violations.add(new Document("$set", new Document("linkId", new Document("$toObjectId", "$metadata.workloads.identityId"))));
        violations.add(Aggregates.lookup(NhiViolationDao.instance.getCollName(), "linkId", "identities._id", "issues"));
        violations.add(Aggregates.unwind("$issues"));
        violations.add(Aggregates.match(Filters.and(Filters.eq("issues.contextSource", "AGENTIC"), Filters.ne("issues.status", "Fixed"))));
        if (startTimestamp > 0 && endTimestamp > 0) {
            violations.add(Aggregates.match(Filters.and(Filters.gte("issues.discoveredAt", startTimestamp),
                    Filters.lte("issues.discoveredAt", endTimestamp))));
        }
        violations.add(Aggregates.group("$issues._id", Accumulators.first("severity", "$issues.severity")));
        violations.add(Aggregates.sortByCount("$severity"));
        facets.add(new Facet("issues", violations));
        List<Bson> statsPipeline = new ArrayList<>(pipeline);
        statsPipeline.add(Aggregates.facet(facets));
        Document stats = NhiIdentityDao.instance.getMCollection().aggregate(statsPipeline, Document.class).first();
        statTotal = countFacet(stats, "total");
        statDisabled = countFacet(stats, "disabled");
        statWithViolations = countFacet(stats, "violating");
        statByType = buckets(stats, NhiIdentity.IDENTITY_TYPE);
        statBySource = buckets(stats, NhiIdentity.SOURCE_TYPE);
        statByUsedFor = buckets(stats, NhiIdentity.USED_FOR);
        statTopAgents = buckets(stats, "agents");
        statViolationsBySeverity = buckets(stats, "issues");
        statOwnerCategories = new HashMap<>();
        for (BasicDBObject row : buckets(stats, "owners")) {
            String category = row.getString("_id");
            if (!"enterprise".equals(category) && !"personal".equals(category)) category = "unknown";
            statOwnerCategories.merge(category, row.getLong("count"), Long::sum);
        }
        statLifecycle = new HashMap<>();
        for (String state : LIFECYCLE_STATES) statLifecycle.put(state, countFacet(stats, state));
        statExpired = statLifecycle.get("EXPIRED");
        statExpiringSoon = countFacet(stats, "soon");
        expiringSoon = new ArrayList<>();
        if (statExpiringSoon > 0) {
            pipeline.add(soon);
            pipeline.add(Aggregates.sort(Sorts.ascending(NhiIdentity.EXPIRY_DATE)));
            pipeline.add(Aggregates.limit(TOP_LIST_SIZE));
            NhiIdentityDao.instance.getMCollection().aggregate(pipeline).into(expiringSoon);
        }
        return Action.SUCCESS.toUpperCase();
    }

    private static final String[] LIFECYCLE_STATES = {"EXPIRED", "EXPIRING_SOON", "NO_EXPIRY", "HEALTHY"};

    // The four expiry states never overlap and together cover every identity: no expiry recorded,
    // expired, expiring within EXPIRING_SOON_SECONDS, or later than that. Null for any other value.
    private static Bson lifecycleFilter(String state, int now) {
        if (state == null) return null;
        switch (state) {
            case "EXPIRED": return Filters.and(Filters.gt(NhiIdentity.EXPIRY_DATE, 0), Filters.lt(NhiIdentity.EXPIRY_DATE, now));
            case "EXPIRING_SOON": return Filters.and(Filters.gte(NhiIdentity.EXPIRY_DATE, now), Filters.lte(NhiIdentity.EXPIRY_DATE, now + EXPIRING_SOON_SECONDS));
            case "NO_EXPIRY": return Filters.or(Filters.lte(NhiIdentity.EXPIRY_DATE, 0), Filters.exists(NhiIdentity.EXPIRY_DATE, false));
            case "HEALTHY": return Filters.gt(NhiIdentity.EXPIRY_DATE, now + EXPIRING_SOON_SECONDS);
            default: return null;
        }
    }

    // Open violations per severity of each identity on a page, keyed by the identity's hex id.
    private static Map<String, Map<String, Integer>> openViolationCounts(List<NhiIdentity> page) {
        Map<String, Map<String, Integer>> out = new HashMap<>();
        List<ObjectId> ids = new ArrayList<>();
        for (NhiIdentity identity : page) {
            if (identity.getId() != null) ids.add(identity.getId());
        }
        if (ids.isEmpty()) return out;
        String idField = NhiViolation.IDENTITIES + "._id";
        List<Bson> pipeline = Arrays.asList(
                Aggregates.match(Filters.and(Filters.in(idField, ids), Filters.ne(NhiViolation.STATUS, "Fixed"))),
                Aggregates.unwind("$" + NhiViolation.IDENTITIES),
                Aggregates.match(Filters.in(idField, ids)),
                Aggregates.group(new BasicDBObject("id", "$" + idField).append("severity", "$" + NhiViolation.SEVERITY),
                        Accumulators.sum("count", 1)));
        try (MongoCursor<BasicDBObject> cursor = NhiViolationDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor()) {
            while (cursor.hasNext()) {
                BasicDBObject row = cursor.next();
                BasicDBObject key = (BasicDBObject) row.get("_id");
                out.computeIfAbsent(String.valueOf(key.get("id")), k -> new HashMap<>())
                        .put(String.valueOf(key.get("severity")), row.getInt("count"));
            }
        }
        return out;
    }

    // [{_id: value, count}] of identities per value of field, most first; limit 0 = all values.
    private static List<BasicDBObject> countBy(Bson filter, String field, int limit) {
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(filter));
        pipeline.add(Aggregates.group("$" + field, Accumulators.sum("count", 1)));
        pipeline.add(Aggregates.sort(Sorts.descending("count")));
        if (limit > 0) pipeline.add(Aggregates.limit(limit));
        List<BasicDBObject> out = new ArrayList<>();
        try (MongoCursor<BasicDBObject> cursor = NhiIdentityDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor()) {
            while (cursor.hasNext()) out.add(cursor.next());
        }
        return out;
    }

    public String disableNhiIdentity() {
        try {
            long currentTime = System.currentTimeMillis() / 1000;

            if (identityId == null || identityId.isEmpty()) {
                addActionError("Identity ID is required");
                success = false;
                return Action.ERROR.toUpperCase();
            }

            Bson filter = Filters.eq(NhiIdentity.ID, new ObjectId(identityId));
            Bson update = Updates.combine(
                Updates.set(NhiIdentity.STATUS, "INACTIVE"),
                Updates.set(NhiIdentity.UPDATED_AT, (int)currentTime),
                Updates.set(NhiIdentity.UPDATED_BY, getSUser().getLogin())
            );

            NhiIdentityDao.instance.updateOne(filter, update);

            success = true;
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error disabling NHI identity: " + e.getMessage());
            addActionError(e.getMessage());
            success = false;
            return Action.ERROR.toUpperCase();
        }
    }

    public String deleteNhiIdentities() {
        try {
            if (identityIds == null || identityIds.isEmpty()) {
                addActionError("Identity IDs are required");
                success = false;
                return Action.ERROR.toUpperCase();
            }

            List<ObjectId> objectIds = new ArrayList<>();
            for (String id : identityIds) {
                objectIds.add(new ObjectId(id));
            }

            Bson filter = Filters.in(NhiIdentity.ID, objectIds);
            NhiIdentityDao.instance.deleteAll(filter);

            loggerMaker.infoAndAddToDb("Deleted " + identityIds.size() + " NHI identities by user: " + getSUser().getLogin());

            success = true;
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Error deleting NHI identities: " + e.getMessage());
            addActionError(e.getMessage());
            success = false;
            return Action.ERROR.toUpperCase();
        }
    }
}
