package com.akto.action;

import com.akto.dao.context.Context;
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
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import com.opensymphony.xwork2.Action;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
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
    @Setter private String sourceType;
    @Setter private String usedFor;      // tab filter: AI_AGENT / MCP_SERVER; null = all
    @Setter private String lifecycle;    // EXPIRED / EXPIRING_SOON / NO_EXPIRY / HEALTHY; null = all
    @Setter private String ownerCategory; // enterprise / personal / unknown (no owner email or unclassified); null = all
    @Getter private long total;
    @Getter private Map<String, Map<String, Integer>> violationCounts; // hexId -> severity -> open violations, for the page
    @Getter private Map<String, List<String>> sharedAgents;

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
    @Getter private List<BasicDBObject> statByUsedFor; // [{_id: usedFor, count}]
    @Getter private List<BasicDBObject> statTopAgents; // [{_id: agentName, count}], top 5
    @Getter private long statExpiringSoon;            // expires within EXPIRING_SOON_SECONDS
    @Getter private List<NhiIdentity> expiringSoon;   // the soonest few of those
    @Getter private List<BasicDBObject> statViolationsBySeverity; // [{_id: severity, count}] of open violations
    @Getter private Map<String, Long> statLifecycle;   // lifecycle -> identities
    @Getter private Map<String, Long> statOwnerCategories; // enterprise / personal / unknown -> identities

    private static final int EXPIRING_SOON_SECONDS = 30 * 24 * 60 * 60;
    private static final int TOP_LIST_SIZE = 5;
    private static final List<String> CLOUD_SOURCE_TYPES = Arrays.asList("AWS_BEDROCK", "AWS_AGENTCORE", "AZURE_FOUNDRY");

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

    private static Bson disabledFilter() {
        return Filters.or(
                Filters.eq(NhiIdentity.STATUS, "INACTIVE"),
                Filters.in(NhiIdentity.METADATA + ".credentialStatus", "Inactive", "Removed"));
    }

    private static Bson enabledFilter() {
        return Filters.nor(disabledFilter());
    }

    private static Bson combineIdentityMatch(List<Bson> conditions) {
        if (conditions.isEmpty()) return Filters.empty();
        return conditions.size() == 1 ? conditions.get(0) : Filters.and(conditions);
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
            identities = NhiIdentityDao.instance.findAll(filter);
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
            if (StringUtils.isNotBlank(sourceType)) {
                matchConditions.add(Filters.eq(NhiIdentity.SOURCE_TYPE, sourceType));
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
                    matchConditions.add(enabledFilter());
                    matchConditions.add(Filters.or(Filters.lte(NhiIdentity.EXPIRY_DATE, 0), Filters.gte(NhiIdentity.EXPIRY_DATE, nowEpoch)));
                } else if ("Expired".equalsIgnoreCase(status)) {
                    int nowEpoch = (int) (System.currentTimeMillis() / 1000);
                    matchConditions.add(Filters.gt(NhiIdentity.EXPIRY_DATE, 0));
                    matchConditions.add(Filters.lt(NhiIdentity.EXPIRY_DATE, nowEpoch));
                } else if ("Disabled".equalsIgnoreCase(status)) {
                    matchConditions.add(disabledFilter());
                }
            }
            if (StringUtils.isNotBlank(queryValue)) {
                String q = Pattern.quote(queryValue.trim());
                matchConditions.add(Filters.or(
                        Filters.regex(NhiIdentity.IDENTITY_NAME, q, "i"),
                        Filters.regex(NhiIdentity.AGENT_NAME, q, "i")
                ));
            }
            Bson matchFilter = combineIdentityMatch(matchConditions);

            total = NhiIdentityDao.instance.count(matchFilter);

            String sortField = mapIdentitySortField(sortKey);
            int lim = (limit <= 0) ? 50 : Math.min(limit, 500);
            int sk = Math.max(skip, 0);

            List<Bson> pipeline = new ArrayList<>();
            pipeline.add(Aggregates.match(matchFilter));
            pipeline.add(Aggregates.sort((sortOrder < 0) ? Sorts.descending(sortField) : Sorts.ascending(sortField)));
            pipeline.add(Aggregates.skip(sk));
            pipeline.add(Aggregates.limit(lim));

            MongoCursor<NhiIdentity> cursor = NhiIdentityDao.instance.getMCollection()
                    .aggregate(pipeline, NhiIdentity.class).cursor();

            identities = new ArrayList<>();
            while (cursor.hasNext()) {
                identities.add(cursor.next());
            }
            violationCounts = openViolationCounts(identities);
            sharedAgents = agentsSharing(identities);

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
            statTotal = NhiIdentityDao.instance.count(baseFilter);

            int nowEpoch = (int) (System.currentTimeMillis() / 1000);
            List<Bson> expiredConditions = new ArrayList<>(baseConditions);
            expiredConditions.add(Filters.gt(NhiIdentity.EXPIRY_DATE, 0));
            expiredConditions.add(Filters.lt(NhiIdentity.EXPIRY_DATE, nowEpoch));
            statExpired = NhiIdentityDao.instance.count(combineIdentityMatch(expiredConditions));

            List<Bson> disabledConditions = new ArrayList<>(baseConditions);
            disabledConditions.add(disabledFilter());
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
            expiringConditions.add(enabledFilter());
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

    private static Map<String, List<String>> agentsSharing(List<NhiIdentity> page) {
        Map<String, List<String>> out = new HashMap<>();
        List<String> sources = new ArrayList<>();
        for (NhiIdentity identity : page) {
            if (CLOUD_SOURCE_TYPES.contains(identity.getSourceType())) sources.add(identity.getSource());
        }
        if (sources.isEmpty()) return out;
        List<Bson> pipeline = Arrays.asList(
                Aggregates.match(Filters.and(Filters.in(NhiIdentity.SOURCE, sources),
                        Filters.in(NhiIdentity.SOURCE_TYPE, CLOUD_SOURCE_TYPES), enabledFilter())),
                Aggregates.group("$" + NhiIdentity.SOURCE, Accumulators.addToSet("agents", "$" + NhiIdentity.AGENT_NAME)),
                Aggregates.match(Filters.exists("agents.1")));
        try (MongoCursor<BasicDBObject> cursor = NhiIdentityDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor()) {
            while (cursor.hasNext()) {
                BasicDBObject row = cursor.next();
                List<String> agents = new ArrayList<>();
                for (Object agent : (List<?>) row.get("agents")) agents.add(String.valueOf(agent));
                out.put(row.getString("_id"), agents);
            }
        }
        return out;
    }

    // [{_id: value, count}] of identities per value of field, most first; limit 0 = all values.
    private static List<BasicDBObject> countBy(Bson filter, String field, int limit) {
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(filter));
        pipeline.add(Aggregates.group("$" + field, Accumulators.sum("count", 1),
                Accumulators.first(NhiIdentity.SOURCE_TYPE, "$" + NhiIdentity.SOURCE_TYPE)));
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
