package com.akto.threat.backend.service;

import com.akto.dto.HttpResponseParams;
import com.akto.dto.threat_detection_backend.MaliciousEventDto;
import com.akto.log.LoggerMaker;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.DailyActorsCountResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchMaliciousEventsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchMaliciousEventsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListThreatActorResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ListThreatActorsRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ModifyThreatActorStatusRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ModifyThreatActorStatusResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.BulkModifyThreatActorStatusRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.BulkModifyThreatActorStatusResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ParamEnumerationConfig;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.RatelimitConfig;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatConfiguration;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.Actor;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ActorId;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchDashboardTopDataResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.SplunkIntegrationRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.SplunkIntegrationRespone;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatActivityTimelineResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatActorByCountryRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatActorByCountryResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchThreatsForActorRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchThreatsForActorResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchTopNDataResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchHostSeverityCountsResponse;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.FetchSkillSeverityCountsResponse;
import com.akto.threat.backend.constants.MongoDBCollection;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.akto.threat.backend.utils.ThreatUtils;
import com.akto.threat.backend.db.ActorInfoModel;
import com.akto.threat.backend.dto.ParamEnumerationConfigDTO;
import com.akto.threat.backend.dto.RateLimitConfigDTO;
import com.akto.util.ThreatDetectionConstants;
import com.akto.threat.backend.db.SplunkIntegrationModel;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.client.*;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.CountOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.WriteModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import org.apache.commons.lang3.StringUtils;
import java.util.Map;

import org.bson.Document;
import org.bson.conversions.Bson;

public class ThreatActorService {

  private final MongoClient mongoClient;
  private final MaliciousEventDao maliciousEventDao;
  private final com.akto.threat.backend.dao.ThreatConfigurationDao threatConfigurationDao = com.akto.threat.backend.dao.ThreatConfigurationDao.instance;
  private final com.akto.threat.backend.dao.SplunkIntegrationDao splunkIntegrationDao = com.akto.threat.backend.dao.SplunkIntegrationDao.instance;
  private final com.akto.threat.backend.dao.ActorInfoDao actorInfoDao = com.akto.threat.backend.dao.ActorInfoDao.instance;
  private static final LoggerMaker loggerMaker = new LoggerMaker(ThreatActorService.class, LoggerMaker.LogDb.THREAT_DETECTION);
  // Attempts shown for a grouped activity row: its latest events, so a long agent loop stays quick to open.
  private static final int MAX_GROUP_ATTEMPTS = 50;

  private static final boolean USE_ACTOR_INFO_TABLE = Boolean.parseBoolean(
      System.getenv().getOrDefault("USE_ACTOR_INFO_TABLE", "false")
  );

  public ThreatActorService(MongoClient mongoClient, MaliciousEventDao maliciousEventDao) {
    this.mongoClient = mongoClient;
    this.maliciousEventDao = maliciousEventDao;
  }

  public ThreatConfiguration fetchThreatConfiguration(String accountId) {
    ThreatConfiguration.Builder builder = ThreatConfiguration.newBuilder();
    MongoCollection<Document> coll = this.threatConfigurationDao.getCollection(accountId);
    Document doc = coll.find().first();
    if (doc != null) {
        // Handle actor configuration
        Object actorIdObj = doc.get("actor");
        if (actorIdObj instanceof List) {
            List<?> actorIdList = (List<?>) actorIdObj;
            Actor.Builder actorBuilder = Actor.newBuilder();
            for (Object idObj : actorIdList) {
                if (idObj instanceof Document) {
                    Document actorIdDoc = (Document) idObj;
                    ActorId.Builder actorIdBuilder = ActorId.newBuilder();
                    if (actorIdDoc.getString("type") != null) actorIdBuilder.setType(actorIdDoc.getString("type"));
                    if (actorIdDoc.getString("key") != null) actorIdBuilder.setKey(actorIdDoc.getString("key"));
                    if (actorIdDoc.getString("kind") != null) actorIdBuilder.setKind(actorIdDoc.getString("kind"));
                    if (actorIdDoc.getString("pattern") != null) actorIdBuilder.setPattern(actorIdDoc.getString("pattern"));
                    actorBuilder.addActorId(actorIdBuilder);
                }
            }
            builder.setActor(actorBuilder);
        }
        
        // Handle ratelimit configuration using DTO
        RatelimitConfig rateLimitConfig = RateLimitConfigDTO.parseFromDocument(doc);
        if (rateLimitConfig != null) {
            builder.setRatelimitConfig(rateLimitConfig);
        }
        
        // Handle archivalDays
        Object archivalDaysObj = doc.get("archivalDays");
        if (archivalDaysObj instanceof Number) {
            int archivalDays = ((Number) archivalDaysObj).intValue();
            builder.setArchivalDays(archivalDays);
        }

        // Handle archivalEnabled
        Object archivalEnabledObj = doc.get("archivalEnabled");
        if (archivalEnabledObj instanceof Boolean) {
            boolean archivalEnabled = (Boolean) archivalEnabledObj;
            builder.setArchivalEnabled(archivalEnabled);
        }

        // Handle paramEnumerationConfig using DTO
        ParamEnumerationConfig paramEnumConfig = ParamEnumerationConfigDTO.parseFromDocument(doc);
        if (paramEnumConfig != null) {
            builder.setParamEnumerationConfig(paramEnumConfig);
        }
    }
    return builder.build();
}

  public ThreatConfiguration modifyThreatConfiguration(String accountId, ThreatConfiguration updatedConfig) {
    ThreatConfiguration.Builder builder = ThreatConfiguration.newBuilder();
    MongoCollection<Document> coll = this.threatConfigurationDao.getCollection(accountId);

    Document newDoc = new Document();

    // Prepare a list of actorId documents
    if (updatedConfig.hasActor()) {
        List<Document> actorIdDocs = new ArrayList<>();
        Actor actor = updatedConfig.getActor();
        for (ActorId actorId : actor.getActorIdList()) {
            Document actorIdDoc = new Document();
            if (!actorId.getType().isEmpty()) actorIdDoc.append("type", actorId.getType());
            if (!actorId.getKey().isEmpty()) actorIdDoc.append("key", actorId.getKey());
            if (!actorId.getKind().isEmpty()) actorIdDoc.append("kind", actorId.getKind());
            if (!actorId.getPattern().isEmpty()) actorIdDoc.append("pattern", actorId.getPattern());
            actorIdDocs.add(actorIdDoc);
        }
        newDoc.append("actor", actorIdDocs);
    }

    // Prepare rate limit config documents using DTO
    if (updatedConfig.hasRatelimitConfig()) {
        Document ratelimitConfigDoc = RateLimitConfigDTO.toDocument(updatedConfig.getRatelimitConfig());
        if (ratelimitConfigDoc != null) {
            newDoc.append("ratelimitConfig", ratelimitConfigDoc.get("ratelimitConfig"));
        }
    }

    // Handle archivalDays - only update if explicitly set (> 0)
    if (updatedConfig.getArchivalDays() > 0) {
        newDoc.append("archivalDays", updatedConfig.getArchivalDays());
    }

    // Handle paramEnumerationConfig using DTO
    if (updatedConfig.hasParamEnumerationConfig()) {
        Document paramEnumConfigDoc = ParamEnumerationConfigDTO.toDocument(updatedConfig.getParamEnumerationConfig());
        if (paramEnumConfigDoc != null) {
            newDoc.append("paramEnumerationConfig", paramEnumConfigDoc.get("paramEnumerationConfig"));
        }
    }

    // Note: archivalEnabled is now handled by separate endpoint /toggle_archival_enabled
    // This prevents other config updates from accidentally resetting it

    Document existingDoc = coll.find().first();

    if (existingDoc != null) {
        Document updateDoc = new Document("$set", newDoc);
        coll.updateOne(new Document("_id", existingDoc.getObjectId("_id")), updateDoc);
    } else {
        coll.insertOne(newDoc);
    }

    // Set the actor, ratelimitConfig, paramEnumerationConfig in the returned proto
    if (updatedConfig.hasActor()) {
        builder.setActor(updatedConfig.getActor());
    }
    if (updatedConfig.hasRatelimitConfig()) {
        builder.setRatelimitConfig(updatedConfig.getRatelimitConfig());
    }
    if (updatedConfig.hasParamEnumerationConfig()) {
        builder.setParamEnumerationConfig(updatedConfig.getParamEnumerationConfig());
    }
    // Read archivalDays from the saved document to return the current value
    Document savedDoc = coll.find().first();
    if (savedDoc != null) {
        Object archivalDaysObj = savedDoc.get("archivalDays");
        if (archivalDaysObj instanceof Number) {
            int archivalDays = ((Number) archivalDaysObj).intValue();
            builder.setArchivalDays(archivalDays);
        }
        // archivalEnabled is handled by separate endpoint, but include in response for frontend
        Object archivalEnabledObj = savedDoc.get("archivalEnabled");
        if (archivalEnabledObj instanceof Boolean) {
            boolean archivalEnabled = (Boolean) archivalEnabledObj;
            builder.setArchivalEnabled(archivalEnabled);
        }
    }
    return builder.build();
}

  public com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ToggleArchivalEnabledResponse toggleArchivalEnabled(
      String accountId,
      com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ToggleArchivalEnabledRequest request) {

    MongoCollection<Document> coll = this.threatConfigurationDao.getCollection(accountId);
    boolean enabled = request.getEnabled();

    Document existingDoc = coll.find().first();
    Document updateDoc = new Document("$set", new Document("archivalEnabled", enabled));

    if (existingDoc != null) {
        coll.updateOne(new Document("_id", existingDoc.getObjectId("_id")), updateDoc);
    } else {
        // Create new document with just archivalEnabled
        Document newDoc = new Document("archivalEnabled", enabled);
        coll.insertOne(newDoc);
    }

    return com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ToggleArchivalEnabledResponse.newBuilder()
        .setEnabled(enabled)
        .build();
  }

    public void deleteAllMaliciousEvents(String accountId) {
        loggerMaker.infoAndAddToDb("Deleting all malicious events for accountId: " + accountId);
        maliciousEventDao.getCollection(accountId).drop();
        ThreatUtils.createIndexIfAbsent(accountId, maliciousEventDao);
        loggerMaker.infoAndAddToDb("Deleted all malicious events for accountId: " + accountId);
    }


    public ListThreatActorResponse listThreatActors(String accountId, ListThreatActorsRequest request, String contextSource) {
        if (USE_ACTOR_INFO_TABLE) {
            return listThreatActorsFromActorInfo(accountId, request, contextSource);
        } else {
            return listThreatActorsFromAggregation(accountId, request, contextSource);
        }
    }

    /**
     * ObjectId-based cursor pagination.
     * - First page: skip=0, returns first 'limit' results
     * - Subsequent pages: skip=last_seen_ObjectId (as uint32 timestamp), filter by _id > ObjectId(timestamp, 0, 0)
     */
    private ListThreatActorResponse listThreatActorsFromActorInfo(
            String accountId,
            ListThreatActorsRequest request,
            String contextSource) {

        long startTime = System.currentTimeMillis();

        int limit = request.getLimit();
        Map<String, Integer> sort = request.getSortMap();
        ListThreatActorsRequest.Filter filter = request.getFilter();

        // Sort by _id first (primary) for efficient cursor pagination, discoveredAt is embedded in _id timestamp
        // MongoDB ObjectId has timestamp in first 4 bytes, so sorting by _id gives us time-based ordering
        int sortOrder = sort.getOrDefault("discoveredAt", -1);
        Bson sortBson = sortOrder == 1 ? Sorts.ascending("_id") : Sorts.descending("_id");

        // Build base query filter
        Document match = buildActorInfoQueryFilter(filter, request, contextSource, accountId);

        // Always count total BEFORE applying cursor filter (to get consistent total across pages)
        long total = countActors(accountId, match);

        // Cursor-based pagination: use _id > cursor for efficient navigation
        String cursor = request.hasCursor() ? request.getCursor() : null;
        int skipValue = request.hasSkip() ? request.getSkip() : 0;
        boolean useCursor = (cursor != null && !cursor.isEmpty());
        boolean useSkip = (!useCursor && skipValue > 0);

        if (useCursor) {
            // Apply cursor filter AFTER counting to maintain consistent total
            try {
                org.bson.types.ObjectId lastSeenId = new org.bson.types.ObjectId(cursor);
                // For descending sort: _id < cursor, for ascending: _id > cursor
                String operator = sortOrder == 1 ? "$gt" : "$lt";
                match.append("_id", new Document(operator, lastSeenId));
            } catch (IllegalArgumentException e) {
                loggerMaker.errorAndAddToDb("Invalid cursor ObjectId: " + cursor, LoggerMaker.LogDb.THREAT_DETECTION);
                throw new RuntimeException("Invalid cursor format: " + cursor, e);
            }
        }

        List<ListThreatActorResponse.ThreatActor> actors = fetchPaginatedActors(
            accountId, match, sortBson, useSkip ? skipValue : 0, limit
        );

        long duration = System.currentTimeMillis() - startTime;
        loggerMaker.infoAndAddToDb(
            String.format("listThreatActorsFromActorInfo completed in %dms (cursor=%d, total=%d, returned=%d)",
                duration, skipValue, total, actors.size()),
            LoggerMaker.LogDb.THREAT_DETECTION
        );

        return ListThreatActorResponse.newBuilder()
            .addAllActors(actors)
            .setTotal(total)
            .build();
    }

    /**
     * Builds the MongoDB query filter for actor_info collection.
     * Applies filters in order: timestamp (first for index efficiency), then other filters.
     *
     * Filter order matters for MongoDB query performance:
     * 1. Timestamp range filter (FIRST - helps narrow dataset immediately)
     * 2. Equality filters (country, filterId, host)
     * 3. IP filter (usually less selective)
     * 4. Context filter (additional filtering)
     */
    private Document buildActorInfoQueryFilter(
            ListThreatActorsRequest.Filter filter,
            ListThreatActorsRequest request,
            String contextSource,
            String accountId) {

        Document match = new Document();

        // 1. Timestamp Range Filter - ALWAYS FIRST for optimal index usage
        addTimestampFilter(match, filter, request);

        // 2. Attack Type Filter (filterId)
        if (!filter.getLatestAttackList().isEmpty()) {
            match.append("filterId", new Document("$in", filter.getLatestAttackList()));
        }

        // 3. Country Filter
        if (!filter.getCountryList().isEmpty()) {
            match.append("country", new Document("$in", filter.getCountryList()));
        }

        // 4. Host Filter
        if (!filter.getHostsList().isEmpty()) {
            match.append("host", new Document("$in", filter.getHostsList()));
        }

        // 5. IP Filter - deduplicate actors and latestIps lists
        addIpFilter(match, filter);

        // 6. Context Filter
        Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
        if (!contextFilter.isEmpty()) {
            match.putAll(contextFilter);
            loggerMaker.infoAndAddToDb(
                "Applied context filter: " + contextSource,
                LoggerMaker.LogDb.THREAT_DETECTION
            );
        }

        return match;
    }

    /**
     * Adds actor ID filter to query, merging and deduplicating actors and latestIps lists.
     */
    private void addIpFilter(Document match, ListThreatActorsRequest.Filter filter) {
        // Use HashSet for automatic deduplication
        java.util.Set<String> uniqueIps = new java.util.HashSet<>();

        if (!filter.getActorsList().isEmpty()) {
            uniqueIps.addAll(filter.getActorsList());
        }
        if (!filter.getLatestIpsList().isEmpty()) {
            uniqueIps.addAll(filter.getLatestIpsList());
        }

        if (!uniqueIps.isEmpty()) {
            match.append("actorId", new Document("$in", new ArrayList<>(uniqueIps)));
        }
    }

    /**
     * Adds timestamp range filter using request-level timestamps.
     * Note: filter.detected_at_time_range is never used by UI/dashboard.
     */
    private void addTimestampFilter(
            Document match,
            ListThreatActorsRequest.Filter filter,
            ListThreatActorsRequest request) {

        // UI always sends timestamps at request level (not filter level)
        Long startTs = request.getStartTs() != 0 ? (long) request.getStartTs() : null;
        Long endTs = request.getEndTs() != 0 ? (long) request.getEndTs() : null;

        if (startTs != null || endTs != null) {
            Document tsFilter = new Document();
            if (startTs != null) {
                tsFilter.append("$gte", startTs);
            }
            if (endTs != null) {
                tsFilter.append("$lte", endTs);
            }
            match.append("lastAttackTs", tsFilter);
        }
    }


    /**
     * Counts matching actors with proper error handling.
     * Throws exception on failure to ensure data consistency.
     */
    private long countActors(String accountId, Document match) {
        try {
            return actorInfoDao.getCollection(accountId).countDocuments(match);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(
                "Error counting actor_info documents: " + e.getMessage(),
                LoggerMaker.LogDb.THREAT_DETECTION
            );
            // Throw exception to fail fast - don't return incorrect count
            throw new RuntimeException("Failed to count threat actors from actor_info", e);
        }
    }

    /**
     * Fetches paginated actor results.
     * NEW FLOW (cursor): skip=0, filtering via _id in match Document
     * OLD FLOW (skip): skip>0, uses .skip() for backward compatibility
     */
    private List<ListThreatActorResponse.ThreatActor> fetchPaginatedActors(
            String accountId,
            Document match,
            Bson sortBson,
            int skip,
            int limit) {

        long queryStartTime = System.currentTimeMillis();
        List<ListThreatActorResponse.ThreatActor> actors = new ArrayList<>();

        try (MongoCursor<ActorInfoModel> cursor = actorInfoDao.getCollection(accountId)
                .find(match)
                .sort(sortBson)
                .skip(skip)  // 0 for cursor-based, >0 for old skip-based
                .limit(limit)
                .cursor()) {

            while (cursor.hasNext()) {
                ActorInfoModel actorInfo = cursor.next();
                actors.add(buildThreatActorResponse(actorInfo));
            }

            long queryTime = System.currentTimeMillis() - queryStartTime;
            loggerMaker.infoAndAddToDb(
                String.format("fetchPaginatedActors completed - Fetched: %d docs | Query+Iteration: %dms | skip: %d, limit: %d",
                    actors.size(), queryTime, skip, limit),
                LoggerMaker.LogDb.THREAT_DETECTION
            );

            return actors;

        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(
                "Error fetching actor_info: " + e.getMessage() +
                " | Filter: " + match.toJson() +
                " | skip: " + skip +
                " | Partial results: " + actors.size(),
                LoggerMaker.LogDb.THREAT_DETECTION
            );

            throw new RuntimeException("Failed to fetch threat actors from actor_info", e);
        }
    }

    /**
     * Builds ThreatActor response from ActorInfoModel with proper null handling.
     */
    private ListThreatActorResponse.ThreatActor buildThreatActorResponse(ActorInfoModel actorInfo) {
        String actorId = actorInfo.getActorId() != null ? actorInfo.getActorId() : "";
        String objectId = actorInfo.getId() != null ? actorInfo.getId().toHexString() : "";
        return ListThreatActorResponse.ThreatActor.newBuilder()
            .setId(actorId)
            .setObjectId(objectId)
            .setLatestApiEndpoint(actorInfo.getUrl() != null ? actorInfo.getUrl() : "")
            .setLatestApiMethod(actorInfo.getMethod() != null ? actorInfo.getMethod() : "")
            .setLatestApiIp(actorId)
            .setLatestApiHost(actorInfo.getHost() != null ? actorInfo.getHost() : "")
            .setDiscoveredAt(actorInfo.getDiscoveredAt())
            .setCountry(actorInfo.getCountry() != null ? actorInfo.getCountry() : "")
            .setLatestSubcategory(actorInfo.getFilterId() != null ? actorInfo.getFilterId() : "")
            .setLatestMetadata(actorInfo.getLatestMetadata() != null ? actorInfo.getLatestMetadata() : "")
            .setStatus(actorInfo.getStatus() != null ? actorInfo.getStatus() : ThreatDetectionConstants.ACTIVE)
            .build();
    }

    /**
     * OLD METHOD - Uses aggregation on malicious_events (slower but stable)
     */
    private ListThreatActorResponse listThreatActorsFromAggregation(String accountId, ListThreatActorsRequest request, String contextSource) {
        int skip = request.hasSkip() ? request.getSkip() : 0;
        int limit = request.getLimit();
        Map<String, Integer> sort = request.getSortMap();

        boolean isAgenticOrEndpoint = ThreatUtils.isAgenticOrEndpointContext(contextSource);

        ListThreatActorsRequest.Filter filter = request.getFilter();
        Document match = new Document();

        // Apply filters
        if (!filter.getActorsList().isEmpty()) match.append("actor", new Document("$in", filter.getActorsList()));
        if (!filter.getLatestIpsList().isEmpty()) match.append("latestApiIp", new Document("$in", filter.getLatestIpsList()));
        if (!filter.getLatestAttackList().isEmpty()) match.append("filterId", new Document("$in", filter.getLatestAttackList()));
        if (!filter.getCountryList().isEmpty()) match.append("country", new Document("$in", filter.getCountryList()));
        if (filter.hasDetectedAtTimeRange()) {
            match.append("detectedAt", new Document("$gte", filter.getDetectedAtTimeRange().getStart()).append("$lte", filter.getDetectedAtTimeRange().getEnd()));
        }
        if (request.getStartTs() != 0 && request.getEndTs() != 0) {
            match.append("detectedAt", new Document("$gte", request.getStartTs()).append("$lte", request.getEndTs()));
        }

        // Apply simple context filter (only for ENDPOINT and AGENTIC)
        Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
        if (!contextFilter.isEmpty()) {
            match.putAll(contextFilter);
        }
        match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));

        List<Document> pipeline = new ArrayList<>();
        if (!match.isEmpty()) pipeline.add(new Document("$match", match));

        // Sort first for $first to work
        pipeline.add(new Document("$sort", new Document("detectedAt", -1)));

        Document groupDoc = new Document("_id", "$actor")
            .append("latestApiEndpoint", new Document("$first", "$latestApiEndpoint"))
            .append("latestApiMethod", new Document("$first", "$latestApiMethod"))
            .append("latestApiIp", new Document("$first", "$latestApiIp"))
            .append("latestApiHost", new Document("$first", "$host"))
            .append("country", new Document("$first", "$country"))
            .append("discoveredAt", new Document("$first", "$detectedAt"))
            .append("latestSubCategory", new Document("$first", "$filterId"));

        // Only add metadata field for AGENTIC or ENDPOINT contexts
        if (isAgenticOrEndpoint) {
            groupDoc.append("latestMetadata", new Document("$first", "$metadata"));
        }

        pipeline.add(new Document("$group", groupDoc));

        if (!filter.getHostsList().isEmpty()) {
            pipeline.add(new Document("$match", new Document("latestApiHost", new Document("$in", filter.getHostsList()))));
        }

        // Facet: count and paginated result
        List<Document> facetStages = Arrays.asList(
            new Document("$sort", new Document("discoveredAt", sort.getOrDefault("discoveredAt", -1))),
            new Document("$skip", skip),
            new Document("$limit", limit)
        );

        pipeline.add(new Document("$facet", new Document()
            .append("paginated", facetStages)
            .append("count", Arrays.asList(new Document("$count", "total")))
        ));

        Document result = maliciousEventDao.aggregateRaw(accountId, pipeline).first();
        List<Document> paginated = result.getList("paginated", Document.class, Collections.emptyList());
        List<Document> countList = result.getList("count", Document.class, Collections.emptyList());
        long total = countList.isEmpty() ? 0 : countList.get(0).getInteger("total");

        Map<String, String> actorStatuses = fetchActorStatuses(accountId, paginated);

        List<ListThreatActorResponse.ThreatActor> actors = new ArrayList<>();
        for (Document doc : paginated) {
            String actorId = doc.getString("_id");

            ListThreatActorResponse.ThreatActor.Builder actorBuilder = ListThreatActorResponse.ThreatActor.newBuilder()
                .setStatus(actorStatuses.getOrDefault(actorId, ThreatDetectionConstants.ACTIVE))
                .setId(actorId)
                .setLatestApiEndpoint(doc.getString("latestApiEndpoint"))
                .setLatestApiMethod(doc.getString("latestApiMethod"))
                .setLatestApiIp(doc.getString("latestApiIp"))
                .setLatestApiHost(doc.getString("latestApiHost") != null ? doc.getString("latestApiHost") : "")
                .setDiscoveredAt(doc.getLong("discoveredAt"))
                .setCountry(doc.getString("country"))
                .setLatestSubcategory(doc.getString("latestSubCategory"));

            // Only add metadata field for AGENTIC or ENDPOINT contexts
            if (isAgenticOrEndpoint) {
                actorBuilder.setLatestMetadata(ThreatUtils.fetchMetadataString(doc.getString("latestMetadata")));
            }

            actors.add(actorBuilder.build());
        }

        return ListThreatActorResponse.newBuilder().addAllActors(actors).setTotal(total).build();
    }

    private Map<String, String> fetchActorStatuses(String accountId, List<Document> actorDocs) {
        List<String> actorIds = new ArrayList<>();
        for (Document doc : actorDocs) {
            actorIds.add(doc.getString("_id"));
        }

        Map<String, String> statuses = new HashMap<>();
        if (actorIds.isEmpty()) {
            return statuses;
        }

        for (ActorInfoModel actorInfo : actorInfoDao.getCollection(accountId).find(Filters.in("actorId", actorIds))) {
            if (actorInfo.getStatus() != null) {
                statuses.put(actorInfo.getActorId(), actorInfo.getStatus());
            }
        }
        return statuses;
    }

  // hostScopeMatch: only some agents' events (users limited to specific collections); null for the whole account
  public DailyActorsCountResponse getDailyActorCounts(String accountId, long startTs, long endTs, List<String> latestAttackList, String contextSource, Document hostScopeMatch) {

    // Use optimized actor_info table if feature flag is enabled (it has no host, so not for host-scoped requests)
    if (USE_ACTOR_INFO_TABLE && hostScopeMatch == null) {
      return getDailyActorCountsFromActorInfo(accountId, startTs, endTs, latestAttackList, contextSource);
    }

    List<DailyActorsCountResponse.ActorsCount> actors = new ArrayList<>();
        List<Document> pipeline = new ArrayList<>();


      Document matchConditions = new Document();

    if(latestAttackList != null && !latestAttackList.isEmpty()) {
        matchConditions.append("filterId", new Document("$in", latestAttackList));
    }

      matchConditions.append("detectedAt", new Document("$lte", endTs));
        if (startTs > 0) {
            matchConditions.get("detectedAt", Document.class).append("$gte", startTs);
        }

    // Apply simple context filter (only for ENDPOINT and AGENTIC)
    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
        matchConditions.putAll(contextFilter);
    }
    matchConditions.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));
    ThreatUtils.andHostScope(matchConditions, hostScopeMatch);

        pipeline.add(new Document("$match", matchConditions));
    
        pipeline.add(new Document("$group", 
            new Document("_id", 
                new Document("dayStart", ThreatUtils.utcDayStart())
                    .append("actor", "$actor"))
            .append("severity", new Document("$max", 
            new Document("$switch", 
                new Document("branches", Arrays.asList(
                    new Document("case", new Document("$eq", Arrays.asList("$severity", "CRITICAL"))).append("then", 4),
                    new Document("case", new Document("$eq", Arrays.asList("$severity", "HIGH"))).append("then", 3),
                    new Document("case", new Document("$eq", Arrays.asList("$severity", "MEDIUM"))).append("then", 2),
                    new Document("case", new Document("$eq", Arrays.asList("$severity", "LOW"))).append("then", 1)))
                .append("default", 0))))));

        pipeline.add(new Document("$project", 
            new Document("dayStart", "$_id.dayStart")
                .append("severity", 
                    new Document("$switch", 
                        new Document("branches", Arrays.asList(
                            new Document("case", new Document("$eq", Arrays.asList("$severity", 4))).append("then", "CRITICAL"),
                            new Document("case", new Document("$eq", Arrays.asList("$severity", 3))).append("then", "HIGH"),
                            new Document("case", new Document("$eq", Arrays.asList("$severity", 2))).append("then", "MEDIUM"),
                            new Document("case", new Document("$eq", Arrays.asList("$severity", 1))).append("then", "LOW")))
                        .append("default", "UNKNOWN")))));

        pipeline.add(new Document("$group", 
            new Document("_id", "$dayStart")
                .append("totalActors", new Document("$sum", 1))
                .append("severityActors", 
                    new Document("$sum", 
                        new Document("$cond", 
                            Arrays.asList(
                                new Document("$eq", Arrays.asList("$severity", "CRITICAL")),
                                1,
                                0))))));

        Document hint = ThreatUtils.coverIndexHint(accountId, matchConditions);
        try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), hint).cursor()) {
            while (cursor.hasNext()) {
                Document doc = cursor.next();
                long dayStartEpochSeconds = ((Number) doc.get("_id")).longValue();
                int totalActors = doc.getInteger("totalActors");
                int highSeverityActors = doc.getInteger("severityActors");
                loggerMaker.debug("Daily actors ts={} total={} critical={}", dayStartEpochSeconds, totalActors, highSeverityActors);
                actors.add(
                    DailyActorsCountResponse.ActorsCount.newBuilder()
                        .setTs((int) dayStartEpochSeconds)
                        .setTotalActors(doc.getInteger("totalActors"))
                        .setCriticalActors(doc.getInteger("severityActors"))
                        .build());
            }
        }

        // Summary counts, deduped like the category breakdown.
        List<Document> dedupedEventsPipeline = new ArrayList<>();
        if (!matchConditions.isEmpty()) {
            dedupedEventsPipeline.add(new Document("$match", matchConditions));
        }
        dedupedEventsPipeline.addAll(ThreatUtils.configScanDedupeStages(dedupedEventsPipeline, contextSource));

        List<Document> totalAnalysedPipeline = new ArrayList<>(dedupedEventsPipeline);
        totalAnalysedPipeline.add(new Document("$count", "total"));
        long totalAnalysed = 0;
        try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, totalAnalysedPipeline), hint).cursor()) {
            if (cursor.hasNext()) {
                totalAnalysed = cursor.next().getInteger("total", 0);
            }
        }

        // Total attacks
        List<Document> totalAttacksPipeline = new ArrayList<>(dedupedEventsPipeline);
        totalAttacksPipeline.add(new Document("$match", new Document("successfulExploit", true)));
        totalAttacksPipeline.add(new Document("$count", "total"));
        long totalAttacks = 0;
        try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, totalAttacksPipeline), hint).cursor()) {
            if (cursor.hasNext()) {
                totalAttacks = cursor.next().getInteger("total", 0);
            }
        }

        int criticalActorsCount = 0;
        for (DailyActorsCountResponse.ActorsCount ac : actors) {
            criticalActorsCount += ac.getCriticalActors();
        }
        // Status counts
        List<Document> statusPipeline = new ArrayList<>(dedupedEventsPipeline);
        statusPipeline.add(new Document("$group",
            new Document("_id", "$status").append("count", new Document("$sum", 1))));

        int totalActive = 0;
        int totalIgnored = 0;
        int totalUnderReview = 0;
        try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, statusPipeline), hint).cursor()) {
            while (cursor.hasNext()) {
                Document d = cursor.next();
                String status = d.getString("_id");
                int c = d.getInteger("count", 0);
                if ("ACTIVE".equalsIgnoreCase(status)) {
                    totalActive = c;
                } else if (ThreatDetectionConstants.IGNORED.equalsIgnoreCase(status)) {
                    totalIgnored = c;
                } else if ("UNDER_REVIEW".equalsIgnoreCase(status)) {
                    totalUnderReview = c;
                }
            }
        }

        return DailyActorsCountResponse.newBuilder()
            .addAllActorsCounts(actors)
            .setTotalAnalysed((int) totalAnalysed)
            .setTotalAttacks((int) totalAttacks)
            .setCriticalActorsCount(criticalActorsCount)
            .setTotalActive(totalActive)
            .setTotalIgnored(totalIgnored)
            .setTotalUnderReview(totalUnderReview)
            .build();
  }

  /**
   * NEW METHOD - Get actor counts from actor_info table (much more efficient)
   * Returns Critical Actors (isCritical=true) and Active Actors (status=ACTIVE)
   */
  private DailyActorsCountResponse getDailyActorCountsFromActorInfo(
      String accountId, long startTs, long endTs, List<String> latestAttackList, String contextSource) {

    long methodStartTime = System.currentTimeMillis();

    // Build time range filter (reused for both actor_info and malicious_events queries)
    Document tsFilter = null;
    if (startTs > 0 || endTs > 0) {
      tsFilter = new Document();
      if (startTs > 0) {
        tsFilter.append("$gte", startTs);
      }
      if (endTs > 0) {
        tsFilter.append("$lte", endTs);
      }
    }

    Document match = new Document();
    if (tsFilter != null) {
      match.append("lastAttackTs", tsFilter);
    }

    // Filter by filterId if provided
    if (latestAttackList != null && !latestAttackList.isEmpty()) {
      match.append("filterId", new Document("$in", latestAttackList));
    }

    // Apply context filter
    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      match.putAll(contextFilter);
    }

    // Count Critical Actors (isCritical = true)
    long criticalQueryStart = System.currentTimeMillis();
    Document criticalMatch = new Document(match);
    criticalMatch.append("isCritical", true);
    // Use aggregation for index-only count (no document fetch)
    List<Bson> criticalPipeline = Arrays.asList(
        Aggregates.match(criticalMatch),
        Aggregates.count("total")
    );
    MongoCollection<Document> rawCollection = actorInfoDao.getCollection(accountId)
        .withDocumentClass(Document.class);
    Document criticalCountResult = rawCollection
        .aggregate(criticalPipeline)
        .hint(new Document("lastAttackTs", 1).append("contextSource", 1).append("isCritical", 1))
        .first();
    long criticalActorsCount = criticalCountResult != null ? criticalCountResult.getInteger("total", 0) : 0;
    long criticalQueryTime = System.currentTimeMillis() - criticalQueryStart;

    // Count Active Actors (status = ACTIVE)
    long activeQueryStart = System.currentTimeMillis();
    Document activeMatch = new Document(match);
    activeMatch.append("status", "ACTIVE");
    // Use aggregation for index-only count (no document fetch)
    List<Bson> activePipeline = Arrays.asList(
        Aggregates.match(activeMatch),
        Aggregates.count("total")
    );
    Document activeCountResult = rawCollection
        .aggregate(activePipeline)
        .hint(new Document("lastAttackTs", 1).append("contextSource", 1).append("status", 1))
        .first();
    long activeActorsCount = activeCountResult != null ? activeCountResult.getInteger("total", 0) : 0;
    long activeQueryTime = System.currentTimeMillis() - activeQueryStart;

    long totalMethodTime = System.currentTimeMillis() - methodStartTime;

    loggerMaker.infoAndAddToDb(
        String.format("getDailyActorCountsFromActorInfo completed - Critical: %d (%dms), Active: %d (%dms) | Total: %dms | Filter: %s",
            criticalActorsCount, criticalQueryTime, activeActorsCount, activeQueryTime, totalMethodTime, match.toJson()),
        LoggerMaker.LogDb.THREAT_DETECTION
    );

    // Build base filter for malicious_events queries (time range + context)
    Document eventsMatch = new Document();
    if (tsFilter != null) {
      eventsMatch.append("detectedAt", tsFilter);
    }
    if (!contextFilter.isEmpty()) {
      eventsMatch.putAll(contextFilter);
    }
    eventsMatch.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));

    // Daily actor counts from malicious_events (for chart daily breakdown)
    List<DailyActorsCountResponse.ActorsCount> dailyActors = new ArrayList<>();
    List<Document> dailyPipeline = new ArrayList<>();
    if (!eventsMatch.isEmpty()) {
      dailyPipeline.add(new Document("$match", eventsMatch));
    }
    dailyPipeline.add(new Document("$group",
        new Document("_id",
            new Document("dayStart", ThreatUtils.utcDayStart()).append("actor", "$actor"))
            .append("severity", new Document("$max",
                new Document("$switch",
                    new Document("branches", Arrays.asList(
                        new Document("case", new Document("$eq", Arrays.asList("$severity", "CRITICAL"))).append("then", 4),
                        new Document("case", new Document("$eq", Arrays.asList("$severity", "HIGH"))).append("then", 3),
                        new Document("case", new Document("$eq", Arrays.asList("$severity", "MEDIUM"))).append("then", 2),
                        new Document("case", new Document("$eq", Arrays.asList("$severity", "LOW"))).append("then", 1)))
                    .append("default", 0))))));
    dailyPipeline.add(new Document("$group",
        new Document("_id", "$_id.dayStart")
            .append("totalActors", new Document("$sum", 1))
            .append("severityActors",
                new Document("$sum",
                    new Document("$cond",
                        Arrays.asList(
                            new Document("$gte", Arrays.asList("$severity", 3)),
                            1, 0))))));
    Document hint = ThreatUtils.coverIndexHint(accountId, eventsMatch);
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, dailyPipeline), hint).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        long dayStartEpochSeconds = ((Number) doc.get("_id")).longValue();
        dailyActors.add(
            DailyActorsCountResponse.ActorsCount.newBuilder()
                .setTs((int) dayStartEpochSeconds)
                .setTotalActors(doc.getInteger("totalActors"))
                .setCriticalActors(doc.getInteger("severityActors"))
                .build());
      }
    }

    // Total analysed - all events in time range
    long totalAnalysed = maliciousEventDao.getCollection(accountId).countDocuments(eventsMatch, new CountOptions().hint(hint));

    // Total attacks - successful exploits in time range
    Document attackMatch = new Document(eventsMatch);
    attackMatch.append("successfulExploit", true);
    long totalAttacks = maliciousEventDao.getCollection(accountId).countDocuments(attackMatch, new CountOptions().hint(hint));

    // Status aggregation on malicious_events
    List<Document> statusPipeline = new ArrayList<>();
    if (!eventsMatch.isEmpty()) {
        statusPipeline.add(new Document("$match", eventsMatch));
    }
    statusPipeline.add(new Document("$group",
        new Document("_id", "$status").append("count", new Document("$sum", 1))));

    int totalActive = 0;
    int totalIgnored = 0;
    int totalUnderReview = 0;
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, statusPipeline), hint).cursor()) {
        while (cursor.hasNext()) {
            Document d = cursor.next();
            String status = d.getString("_id");
            int c = d.getInteger("count", 0);
            if ("ACTIVE".equalsIgnoreCase(status)) {
                totalActive = c;
            } else if (ThreatDetectionConstants.IGNORED.equalsIgnoreCase(status)) {
                totalIgnored = c;
            } else if ("UNDER_REVIEW".equalsIgnoreCase(status)) {
                totalUnderReview = c;
            }
        }
    }

    return DailyActorsCountResponse.newBuilder()
        .addAllActorsCounts(dailyActors)
        .setTotalActive(totalActive)
        .setCriticalActorsCount((int) criticalActorsCount)
        .setTotalAnalysed((int) totalAnalysed)
        .setTotalAttacks((int) totalAttacks)
        .setTotalIgnored(totalIgnored)
        .setTotalUnderReview(totalUnderReview)
        .setActiveActorsCount((int) activeActorsCount)
        .build();
  }

  public ThreatActivityTimelineResponse getThreatActivityTimeline(String accountId, long startTs, long endTs, List<String> latestAttackList, String contextSource, Document hostScopeMatch) {

        List<ThreatActivityTimelineResponse.ActivityTimeline> timeline = new ArrayList<>();
        // long sevenDaysInSeconds = TimeUnit.DAYS.toSeconds(7);
        // if (startTs < endTs - sevenDaysInSeconds) {
        //     startTs = endTs - sevenDaysInSeconds;
        // }

      Document match = new Document();

    if(latestAttackList != null && !latestAttackList.isEmpty()) {
        match.append("filterId", new Document("$in", latestAttackList));
    }

      // Stage 1: Match documents within the startTs and endTs range
      match.append("detectedAt", new Document("$gte", startTs).append("$lte", endTs));

    // Apply simple context filter (only for ENDPOINT and AGENTIC)
    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
        match.putAll(contextFilter);
    }
    match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));
    ThreatUtils.andHostScope(match, hostScopeMatch);

      List<Document> pipeline = new ArrayList<>();
      pipeline.add(new Document("$match", match));
      pipeline.addAll(ThreatUtils.configScanDedupeStages(pipeline, contextSource));
      pipeline.addAll(Arrays.asList(

        // Stage 3: Group by dayStart and subCategory, count occurrences
        new Document("$group", new Document("_id",
            new Document("dayStart", ThreatUtils.utcDayStart()).append("subCategory", "$subCategory"))
            .append("count", new Document("$sum", 1))),

        // Stage 4: Reshape the output to group counts by day
        new Document("$group", new Document("_id", "$_id.dayStart")
            .append("subCategoryCounts", 
                new Document("$push", new Document("subCategory", "$_id.subCategory").append("count", "$count"))))
        ));

        try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), ThreatUtils.coverIndexHint(accountId, match)).cursor()) {
            while (cursor.hasNext()) {
                Document doc = cursor.next();
                loggerMaker.debug("Threat activity timeline bucket {}", doc);
                
                String subCategory;
                int count;
                long ts = ((Number) doc.get("_id")).longValue();

                List<ThreatActivityTimelineResponse.SubCategoryData> subCategoryData = new ArrayList<>();
                try {
                    List<Document> countDocs = (List<Document>) doc.get("subCategoryCounts");
                    for (Document val: countDocs) {
                        subCategory = val.getString("subCategory");
                        count = val.getInteger("count");
                        subCategoryData.add(
                            ThreatActivityTimelineResponse.SubCategoryData.newBuilder()
                            .setActivityCount(count)
                            .setSubCategory(subCategory)
                            .build()
                        );
                    }
                } catch (Exception e) {
                    continue;
                }
                if (subCategoryData.size() > 0) {
                    timeline.add(
                        ThreatActivityTimelineResponse.ActivityTimeline.newBuilder()
                        .setTs((int) ts)
                        .addAllSubCategoryWiseData(subCategoryData)
                        .build()
                    );
                }                
            }
        }

        return ThreatActivityTimelineResponse.newBuilder().addAllThreatActivityTimeline(timeline).build();
  }

  private static String nullToEmpty(String value) {
    return value != null ? value : "";
  }

  private List<FetchMaliciousEventsResponse.MaliciousPayloadsResponse> fetchMaliciousPayloadsResponse(FindIterable<MaliciousEventDto> respList){
    if (respList == null) {
      return Collections.emptyList();
    }
    List<FetchMaliciousEventsResponse.MaliciousPayloadsResponse> maliciousPayloadsResponse = new ArrayList<>();
    for (MaliciousEventDto event: respList) {
        maliciousPayloadsResponse.add(
            FetchMaliciousEventsResponse.MaliciousPayloadsResponse.newBuilder().
            setOrig(HttpResponseParams.getSampleStringFromProtoString(event.getLatestApiOrig())).
            setMetadata(ThreatUtils.fetchMetadataString(event.getMetadata() != null ? event.getMetadata() : "")).
            setTs(event.getDetectedAt()).
            setEventId(nullToEmpty(event.getId())).
            setRefId(nullToEmpty(event.getRefId())).
            setFilterId(nullToEmpty(event.getFilterId())).
            setSeverity(nullToEmpty(event.getSeverity())).
            setEndpoint(nullToEmpty(event.getLatestApiEndpoint())).
            setMethod(event.getLatestApiMethod() != null ? event.getLatestApiMethod().name() : "").
            setEvidenceLine(nullToEmpty(event.getEvidenceLine())).
            setRemediation(nullToEmpty(event.getRemediation())).
            setCaseOwner(nullToEmpty(event.getCaseOwner())).
            setCaseNotes(nullToEmpty(event.getCaseNotes())).
            addAllCaseTimeline(ThreatUtils.caseActivities(event)).
            setStatus(event.getStatus() != null ? event.getStatus().name() : "").build());
    }
    return maliciousPayloadsResponse;
  } 

  public FetchMaliciousEventsResponse fetchAggregateMaliciousRequests(
      String accountId, FetchMaliciousEventsRequest request) {

    long t0 = System.currentTimeMillis();
    loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests START ts=" + t0 + " refId=" + request.getRefId() + " eventType=" + request.getEventType(), LoggerMaker.LogDb.THREAT_DETECTION);

    List<FetchMaliciousEventsResponse.MaliciousPayloadsResponse> maliciousPayloadsResponse = new ArrayList<>();
    String refId = request.getRefId();
    Bson filters = Filters.eq("refId", refId);
    FindIterable<MaliciousEventDto> respList;

    if (request.getEventIdsCount() > 0) {
        // A grouped activity row: its events, newest first, as the attempts to page through.
        respList = maliciousEventDao.getCollection(accountId).find(Filters.in("_id", request.getEventIdsList()))
            .sort(Sorts.descending("detectedAt")).limit(MAX_GROUP_ATTEMPTS);
        maliciousPayloadsResponse.addAll(this.fetchMaliciousPayloadsResponse(respList));
    } else if (request.getEventType().equalsIgnoreCase(MaliciousEventDto.EventType.AGGREGATED.name())) {
        loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests BEFORE_FIND (AGGREGATED) elapsed=" + (System.currentTimeMillis() - t0) + "ms", LoggerMaker.LogDb.THREAT_DETECTION);
        Bson matchConditions = Filters.and(
            Filters.eq("actor", request.getActor()),
            Filters.eq("filterId", request.getFilterId())
        );
        matchConditions = Filters.or(
            matchConditions,
            filters
        );
        respList = maliciousEventDao.getCollection(accountId).find(matchConditions).sort(Sorts.descending("detectedAt")).limit(10);
        loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests AFTER_FIND (AGGREGATED) elapsed=" + (System.currentTimeMillis() - t0) + "ms", LoggerMaker.LogDb.THREAT_DETECTION);
        maliciousPayloadsResponse.addAll(this.fetchMaliciousPayloadsResponse(respList));
        loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests AFTER_PAYLOAD_RESPONSE (AGGREGATED) elapsed=" + (System.currentTimeMillis() - t0) + "ms", LoggerMaker.LogDb.THREAT_DETECTION);
        // TODO: Handle case where aggregate was satisfied only once.
    } else {
        loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests BEFORE_FIND (SINGLE) elapsed=" + (System.currentTimeMillis() - t0) + "ms", LoggerMaker.LogDb.THREAT_DETECTION);
        respList = maliciousEventDao.getCollection(accountId).find(filters);
        loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests AFTER_FIND (SINGLE) elapsed=" + (System.currentTimeMillis() - t0) + "ms", LoggerMaker.LogDb.THREAT_DETECTION);
        maliciousPayloadsResponse = this.fetchMaliciousPayloadsResponse(respList);
        loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests AFTER_PAYLOAD_RESPONSE (SINGLE) elapsed=" + (System.currentTimeMillis() - t0) + "ms", LoggerMaker.LogDb.THREAT_DETECTION);
    }
    loggerMaker.warnAndAddToDb("fetchAggregateMaliciousRequests END totalElapsed=" + (System.currentTimeMillis() - t0) + "ms", LoggerMaker.LogDb.THREAT_DETECTION);
    return FetchMaliciousEventsResponse.newBuilder().addAllMaliciousPayloadsResponse(maliciousPayloadsResponse).build();
  }

  public ThreatActorByCountryResponse getThreatActorByCountry(
      String accountId, ThreatActorByCountryRequest request, String contextSource) {

    // Use optimized actor_info table if feature flag is enabled (it has no host, so not for host-scoped requests)
    if (USE_ACTOR_INFO_TABLE && !request.hasHostScope()) {
      return getThreatActorByCountryFromActorInfo(accountId, request, contextSource);
    } else {
      return getThreatActorByCountryFromMaliciousEvents(accountId, request, contextSource);
    }
  }

  /**
   * NEW METHOD - Uses actor_info table (much more efficient)
   */
  private ThreatActorByCountryResponse getThreatActorByCountryFromActorInfo(
      String accountId, ThreatActorByCountryRequest request, String contextSource) {

    long methodStartTime = System.currentTimeMillis();

    Document match = new Document();

    // Filter by time range using lastAttackTs (most recent attack timestamp)
    if (request.getStartTs() != 0 || request.getEndTs() != 0) {
      Document tsFilter = new Document();
      if (request.getStartTs() != 0) {
        tsFilter.append("$gte", request.getStartTs());
      }
      if (request.getEndTs() != 0) {
        tsFilter.append("$lte", request.getEndTs());
      }
      match.append("lastAttackTs", tsFilter);
    }

    // Filter by filterId (latest attack subcategory)
    if (!request.getLatestAttackList().isEmpty()) {
      match.append("filterId", new Document("$in", request.getLatestAttackList()));
    }

    // Apply context filter (for ENDPOINT and AGENTIC)
    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      match.putAll(contextFilter);
    }

    // Build aggregation pipeline - single query to group by country and count
    List<Document> pipeline = new ArrayList<>();
    pipeline.add(new Document("$match", match));

    // Group by country and count actors (each doc is one actor, so just sum 1)
    pipeline.add(new Document("$group",
        new Document("_id", "$country")
            .append("count", new Document("$sum", 1))));

    // Execute aggregation and build response
    long aggregationStart = System.currentTimeMillis();
    List<ThreatActorByCountryResponse.CountryCount> actorsByCountryCount = new ArrayList<>();

    MongoCollection<Document> rawCollection = actorInfoDao.getCollection(accountId)
        .withDocumentClass(Document.class);

    // Force MongoDB to use the optimal compound index (prevents choosing pagination index)
    com.mongodb.client.AggregateIterable<Document> aggregateResult = rawCollection.aggregate(pipeline)
        .hint(new Document("lastAttackTs", 1).append("contextSource", 1).append("country", 1))
        .allowDiskUse(true);

    for (Document doc : aggregateResult) {
      String country = doc.getString("_id");
      if (country != null && !country.isEmpty()) {
        actorsByCountryCount.add(
            ThreatActorByCountryResponse.CountryCount.newBuilder()
                .setCode(country)
                .setCount(doc.getInteger("count", 0))
                .build());
      }
    }

    long aggregationTime = System.currentTimeMillis() - aggregationStart;
    long totalMethodTime = System.currentTimeMillis() - methodStartTime;

    loggerMaker.infoAndAddToDb(
        String.format("getThreatActorByCountryFromActorInfo completed - Countries: %d | Aggregation: %dms, Total: %dms | Filter: %s",
            actorsByCountryCount.size(), aggregationTime, totalMethodTime, match.toJson()),
        LoggerMaker.LogDb.THREAT_DETECTION
    );

    return ThreatActorByCountryResponse.newBuilder().addAllCountries(actorsByCountryCount).build();
  }

  /**
   * OLD METHOD - Uses malicious_events aggregation (slower but stable)
   */
  private ThreatActorByCountryResponse getThreatActorByCountryFromMaliciousEvents(
      String accountId, ThreatActorByCountryRequest request, String contextSource) {

      List<Document> pipeline = new ArrayList<>();

      Document match = new Document();

      if (!request.getLatestAttackList().isEmpty()) {
          match.append("filterId", new Document("$in", request.getLatestAttackList()));
      }

    // 1. Match on time range
    if (request.getStartTs() != 0 || request.getEndTs() != 0) {

          match.append("detectedAt",
              new Document("$gte", request.getStartTs())
                  .append("$lte", request.getEndTs()));
    }

    // Apply simple context filter (only for ENDPOINT and AGENTIC)
    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
        match.putAll(contextFilter);
    }
    match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));
    ThreatUtils.andHostScope(match, request.hasHostScope() ? ThreatUtils.hostScopeMatch(request.getHostScope()) : null);

  pipeline.add(new Document("$match", match));

    // 2. Project only necessary fields
    pipeline.add(new Document("$project", new Document("country", 1).append("actor", 1)));

    // 3. Group by country and collect distinct actors
    pipeline.add(new Document("$group",
        new Document("_id", "$country")
            .append("distinctActorsCount", new Document("$addToSet", "$actor"))));

    // 4. Project the size of the distinct actors set
    pipeline.add(new Document("$project",
        new Document("distinctActorsCount", new Document("$size", "$distinctActorsCount"))));

    List<ThreatActorByCountryResponse.CountryCount> actorsByCountryCount = new ArrayList<>();

    try (MongoCursor<Document> cursor = maliciousEventDao.aggregateRaw(accountId, pipeline).batchSize(1000).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        actorsByCountryCount.add(
            ThreatActorByCountryResponse.CountryCount.newBuilder()
                .setCode(doc.getString("_id"))
                .setCount(doc.getInteger("distinctActorsCount", 0))
                .build());
      }
    }

    return ThreatActorByCountryResponse.newBuilder().addAllCountries(actorsByCountryCount).build();
  }

  public SplunkIntegrationRespone addSplunkIntegration(
      String accountId, SplunkIntegrationRequest req) {

        int accId = Integer.parseInt(accountId);
        MongoCollection<SplunkIntegrationModel> coll = this.splunkIntegrationDao.getCollection(accountId);

        Bson filters = Filters.eq("accountId", accId);
        long cnt = coll.countDocuments(filters);
        if (cnt > 0) {
            Bson updates = Updates.combine(
                Updates.set("splunkUrl", req.getSplunkUrl()),
                Updates.set("splunkToken", req.getSplunkToken())
            );
            this.mongoClient
            .getDatabase(accountId + "")
            .getCollection(MongoDBCollection.ThreatDetection.SPLUNK_INTEGRATION_CONFIG, Document.class)
            .updateOne(filters, updates);
        } else {
            SplunkIntegrationModel splunkIntegrationModel = SplunkIntegrationModel.newBuilder().setAccountId(accId).setSplunkToken(req.getSplunkToken()).setSplunkUrl(req.getSplunkUrl()).build();
            this.splunkIntegrationDao.getCollection(accountId).insertOne(splunkIntegrationModel);
        }
        
        return SplunkIntegrationRespone.newBuilder().build();
        

    }

    public ModifyThreatActorStatusResponse modifyThreatActorStatus(
      String accountId, ModifyThreatActorStatusRequest request) {

        MongoCollection<ActorInfoModel> coll = this.actorInfoDao.getCollection(accountId);
        String actorIp = request.getIp();

        Bson filters = Filters.eq("actorId", actorIp);
        long cnt = coll.countDocuments(filters);
        if (cnt > 0) {
            Bson updates = Updates.combine(
                Updates.set("updatedTs", request.getUpdatedTs()),
                Updates.set("status", request.getStatus())
            );
            this.mongoClient
            .getDatabase(accountId + "")
            .getCollection(MongoDBCollection.ThreatDetection.ACTOR_INFO, Document.class)
            .updateOne(filters, updates);
        } else {
            ActorInfoModel actorInfoModel = ActorInfoModel.builder()
                .actorId(actorIp)
                .status(request.getStatus())
                .updatedAt(request.getUpdatedTs())
                .build();
            this.actorInfoDao.getCollection(accountId).insertOne(actorInfoModel);
        }


        return ModifyThreatActorStatusResponse.newBuilder().build();
      }

  public BulkModifyThreatActorStatusResponse bulkModifyThreatActorStatus(
      String accountId, BulkModifyThreatActorStatusRequest request) {

    if (request.getIpsList().isEmpty()) {
      return BulkModifyThreatActorStatusResponse.newBuilder().build();
    }

    MongoCollection<Document> coll = this.mongoClient
        .getDatabase(accountId)
        .getCollection(MongoDBCollection.ThreatDetection.ACTOR_INFO, Document.class);

    List<WriteModel<Document>> bulkOps = new ArrayList<>();
    for (String ip : request.getIpsList()) {
      bulkOps.add(new UpdateOneModel<>(
          Filters.eq("actorId", ip),
          Updates.combine(
              Updates.set("updatedTs", request.getUpdatedTs()),
              Updates.set("status", request.getStatus()),
              Updates.setOnInsert("actorId", ip)
          ),
          new UpdateOptions().upsert(true)
      ));
    }

    coll.bulkWrite(bulkOps);
    return BulkModifyThreatActorStatusResponse.newBuilder().build();
  }

  public FetchThreatsForActorResponse fetchThreatsForActor(
      String accountId, FetchThreatsForActorRequest request, String contextSource) {

    String actor = request.getActor();
    int limit = request.getLimit() > 0 ? request.getLimit() : 20;

    boolean isAgenticOrEndpoint = ThreatUtils.isAgenticOrEndpointContext(contextSource);

    Document activityQuery = new Document("actor", actor);

    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      activityQuery.putAll(contextFilter);
    }

    List<FetchThreatsForActorResponse.ActivityData> activities = new ArrayList<>();

    List<MaliciousEventDto> events = new ArrayList<>();
    if ("ENDPOINT".equalsIgnoreCase(contextSource)) {
      Document nonConfigQuery = new Document(activityQuery)
          .append("latestApiEndpoint", new Document("$not", ThreatUtils.CONFIG_ENDPOINT_PATTERN));
      maliciousEventDao.getCollection(accountId)
          .find(nonConfigQuery)
          .sort(Sorts.descending("detectedAt"))
          .limit(limit)
          .into(events);

      List<Document> configPipeline = new ArrayList<>();
      configPipeline.add(new Document("$match",
          new Document(activityQuery).append("latestApiEndpoint", ThreatUtils.CONFIG_ENDPOINT_PATTERN)));
      configPipeline.addAll(ThreatUtils.configScanLatestDocStages(contextSource));
      configPipeline.add(new Document("$limit", limit));
      maliciousEventDao.getCollection(accountId)
          .aggregate(configPipeline)
          .allowDiskUse(true)
          .into(events);

      events.sort((x, y) -> Long.compare(y.getDetectedAt(), x.getDetectedAt()));
      if (events.size() > limit) {
        events = new ArrayList<>(events.subList(0, limit));
      }
    } else {
      maliciousEventDao.getCollection(accountId)
          .find(activityQuery)
          .sort(Sorts.descending("detectedAt"))
          .limit(limit)
          .into(events);
    }

    for (MaliciousEventDto event : events) {
      FetchThreatsForActorResponse.ActivityData.Builder activityBuilder = FetchThreatsForActorResponse.ActivityData.newBuilder()
          .setUrl(event.getLatestApiEndpoint())
          .setDetectedAt(event.getDetectedAt())
          .setSubCategory(event.getFilterId())
          .setSeverity(event.getSeverity())
          .setMethod(event.getLatestApiMethod().name())
          .setHost(event.getHost() != null ? event.getHost() : "");

      if (isAgenticOrEndpoint) {
        activityBuilder.setMetadata(ThreatUtils.fetchMetadataString(event.getMetadata()));
      }

      activities.add(activityBuilder.build());
    }

    return FetchThreatsForActorResponse.newBuilder().addAllActivities(activities).build();
  }

  // status / skillEvalMode / configEvalMode narrow the top hosts to exactly what the Guardrails
  // Activity table shows for the same tab, so a click-through on a host always finds its rows.
  // All three are optional; without them this counts every event (the Guardrails Dashboard view).
  public FetchTopNDataResponse fetchTopNData(
      String accountId, long startTs, long endTs, List<String> latestAttackList, int limit, String contextSource,
      String status, String skillEvalMode, String configEvalMode, Document hostScopeMatch) {

    return fetchTopNData(accountId, startTs, endTs, latestAttackList, limit, contextSource, status, skillEvalMode, configEvalMode, hostScopeMatch, false);
  }

  public FetchTopNDataResponse fetchTopNData(
      String accountId, long startTs, long endTs, List<String> latestAttackList, int limit, String contextSource,
      String status, String skillEvalMode, String configEvalMode, Document hostScopeMatch, boolean topHostsOnly) {

    List<Document> pipeline = new ArrayList<>();

        // Match stage (only apply time range filter; ignore latestAttackList)
        Document match = new Document();
        
        if (latestAttackList != null && !latestAttackList.isEmpty()) {
            match.append("filterId", new Document("$in", latestAttackList));
        }

        if (startTs > 0 || endTs > 0) {
            Document tsRange = new Document();
            if (startTs > 0) tsRange.append("$gte", startTs);
            if (endTs > 0) tsRange.append("$lte", endTs);
            match.append("detectedAt", tsRange);
        }

        // Apply simple context filter (only for ENDPOINT and AGENTIC)
        Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
        if (!contextFilter.isEmpty()) {
            match.putAll(contextFilter);
        }
        match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));
        ThreatUtils.andHostScope(match, hostScopeMatch);
        Document hint = ThreatUtils.coverIndexHint(accountId, match);

        if (!match.isEmpty()) {
            pipeline.add(new Document("$match", match));
        }

    // Group by endpoint, method, and severity to get separate rows per severity level
    // First, add a stage to normalize severity (handle null, case-insensitive)
    pipeline.add(new Document("$addFields",
        new Document("normalizedSeverity",
            new Document("$ifNull", Arrays.asList(
                new Document("$toUpper", "$severity"),
                "UNKNOWN"
            ))
        )
    ));
    
    // Group by endpoint, method, and severity to get count per severity
    pipeline.add(new Document("$group",
        new Document("_id", new Document("endpoint", "$latestApiEndpoint")
            .append("method", "$latestApiMethod")
            .append("severity", "$normalizedSeverity"))
            .append("attacks", new Document("$sum", 1))));

    // Project to flatten the structure
    pipeline.add(new Document("$project",
        new Document("endpoint", "$_id.endpoint")
            .append("method", "$_id.method")
            .append("attacks", 1)
            .append("severity", "$_id.severity")));

    // Sort by attacks descending
    pipeline.add(new Document("$sort", new Document("attacks", -1)));

    // Limit results
    pipeline.add(new Document("$limit", limit > 0 ? limit : 5));

    List<FetchTopNDataResponse.TopApiData> topApis = new ArrayList<>();

    if (!topHostsOnly) {
      try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), hint).cursor()) {
        while (cursor.hasNext()) {
          Document doc = cursor.next();
          topApis.add(
              FetchTopNDataResponse.TopApiData.newBuilder()
                  .setEndpoint(doc.getString("endpoint"))
                  .setMethod(doc.getString("method"))
                  .setAttacks(doc.getInteger("attacks"))
                  .setSeverity(doc.getString("severity"))
                  .build());
        }
      }
    }

    // Build pipeline for top hosts based on 'host' field
    List<Document> hostPipeline = new ArrayList<>();
    if (!match.isEmpty()) {
      hostPipeline.add(new Document("$match", match));
    }
    if (status != null && !status.isEmpty()) {
      hostPipeline.add(new Document("$match", new Document("status", status)));
    }
    List<Document> evaluationModeConditions = ThreatUtils.evaluationModeConditions(contextSource, skillEvalMode, configEvalMode);
    if (!evaluationModeConditions.isEmpty()) {
      hostPipeline.add(new Document("$match", new Document("$and", evaluationModeConditions)));
    }
    // Only consider documents where host exists and is not empty
    hostPipeline.add(new Document("$match", new Document("host", new Document("$ne", null))));
    hostPipeline.add(new Document("$match", new Document("host", new Document("$ne", ""))));
    // Misconfigured Settings lists each misconfiguration once, so count it once here too.
    if ("only".equalsIgnoreCase(configEvalMode)) {
      hostPipeline.addAll(ThreatUtils.configScanDedupeStages(hostPipeline, contextSource));
    }

    hostPipeline.add(new Document("$group",
        new Document("_id", "$host")
            .append("attacks", new Document("$sum", 1))));

    hostPipeline.add(new Document("$project",
        new Document("host", "$_id")
            .append("attacks", 1)));

    hostPipeline.add(new Document("$sort", new Document("attacks", -1)));
    hostPipeline.add(new Document("$limit", limit > 0 ? limit : 5));

    List<FetchTopNDataResponse.TopHostData> topHosts = new ArrayList<>();
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, hostPipeline), hint)
        .maxTime(evaluationModeConditions.isEmpty() ? 0 : ThreatUtils.REGEX_MAX_TIME_MS, java.util.concurrent.TimeUnit.MILLISECONDS).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        topHosts.add(
            FetchTopNDataResponse.TopHostData.newBuilder()
                .setHost(doc.getString("host"))
                .setAttacks(doc.getInteger("attacks", 0))
                .build());
      }
    } catch (MongoExecutionTimeoutException e) {
      loggerMaker.errorAndAddToDb("Top hosts exceeded " + ThreatUtils.REGEX_MAX_TIME_MS + "ms, returning none: " + e.getMessage(), LoggerMaker.LogDb.THREAT_DETECTION);
    }

    return FetchTopNDataResponse.newBuilder()
        .addAllTopApis(topApis)
        .addAllTopHosts(topHosts)
        .build();
  }

  // Per-host severity counts for the whole date range — every host, not just a top-N. Lets a caller
  // (e.g. the agentic-assets pages) attribute violation counts to their own asset/device groupings via
  // the host join key, without pulling every raw event doc (up to the 100k cap, tens of MB) to the
  // browser just to run a per-row severity tally. Mirrors fetchTopNData's hostPipeline above, but groups
  // by {host, severity} instead of host alone, and has no result-count limit.
  public FetchHostSeverityCountsResponse fetchHostSeverityCounts(
      String accountId, long startTs, long endTs, String contextSource, List<Integer> monthBoundaries) {
    return fetchHostSeverityCounts(accountId, startTs, endTs, contextSource, monthBoundaries, Collections.emptyList());
  }

  public FetchHostSeverityCountsResponse fetchHostSeverityCounts(
      String accountId, long startTs, long endTs, String contextSource, List<Integer> monthBoundaries,
      List<String> hostFilter) {

    Document match = new Document();
    if (startTs > 0 || endTs > 0) {
      Document tsRange = new Document();
      if (startTs > 0) tsRange.append("$gte", startTs);
      if (endTs > 0) tsRange.append("$lte", endTs);
      match.append("detectedAt", tsRange);
    }
    if (hostFilter != null && !hostFilter.isEmpty()) {
      match.append("host", new Document("$in", hostFilter));
    }

    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      match.putAll(contextFilter);
    }
    match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));

    List<Document> pipeline = new ArrayList<>();
    if (!match.isEmpty()) {
      pipeline.add(new Document("$match", match));
    }
    pipeline.add(new Document("$match", new Document("host", new Document("$nin", Arrays.asList(null, "")))));
    pipeline.add(new Document("$addFields",
        new Document("normalizedSeverity",
            new Document("$ifNull", Arrays.asList(new Document("$toUpper", "$severity"), "UNKNOWN")))));
    pipeline.add(new Document("$group",
        new Document("_id", new Document("host", "$host").append("severity", "$normalizedSeverity"))
            .append("count", new Document("$sum", 1))));

    Map<String, FetchHostSeverityCountsResponse.HostSeverityCount.Builder> byHost = new HashMap<>();
    try (MongoCursor<Document> cursor = maliciousEventDao.aggregateRaw(accountId, pipeline).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        Document id = (Document) doc.get("_id");
        String host = id.getString("host");
        String severity = id.getString("severity");
        int count = doc.getInteger("count", 0);

        FetchHostSeverityCountsResponse.HostSeverityCount.Builder b =
            byHost.computeIfAbsent(host, h -> FetchHostSeverityCountsResponse.HostSeverityCount.newBuilder().setHost(h));
        switch (severity) {
          case "CRITICAL": b.setCritical(b.getCritical() + count); break;
          case "HIGH":     b.setHigh(b.getHigh() + count); break;
          case "MEDIUM":   b.setMedium(b.getMedium() + count); break;
          case "LOW":      b.setLow(b.getLow() + count); break;
          default: break; // UNKNOWN severity isn't surfaced in any of the 4 buckets the UI renders
        }
      }
    }

    FetchHostSeverityCountsResponse.Builder resp = FetchHostSeverityCountsResponse.newBuilder();
    for (FetchHostSeverityCountsResponse.HostSeverityCount.Builder b : byHost.values()) {
      resp.addHostCounts(b.build());
    }

    if (monthBoundaries != null && !monthBoundaries.isEmpty()) {
      // Boundary value -> index, keyed as long so lookups below aren't tripped up by Integer/Long
      // autoboxing mismatches against the bucket ids Mongo hands back.
      Map<Long, Integer> boundaryIndex = new HashMap<>();
      List<Long> bucketBoundaries = new ArrayList<>();
      for (int i = 0; i < monthBoundaries.size(); i++) {
        long boundary = monthBoundaries.get(i).longValue();
        boundaryIndex.put(boundary, i);
        bucketBoundaries.add(boundary);
      }
      // One extra boundary past the last month-start so $bucket's exclusive upper bound still
      // captures events landing on endTs itself, keeping this a single cheap aggregation instead of
      // pulling per-event timestamps to compute the trend client- or dashboard-side.
      bucketBoundaries.add(Math.max(endTs + 1, bucketBoundaries.get(bucketBoundaries.size() - 1) + 1));

      List<Document> bucketPipeline = new ArrayList<>();
      if (!match.isEmpty()) {
        bucketPipeline.add(new Document("$match", match));
      }
      bucketPipeline.add(new Document("$bucket",
          new Document("groupBy", "$detectedAt")
              .append("boundaries", bucketBoundaries)
              .append("default", "__out_of_range__")));

      int[] monthlyCounts = new int[monthBoundaries.size()];
      try (MongoCursor<Document> cursor = maliciousEventDao.aggregateRaw(accountId, bucketPipeline).cursor()) {
        while (cursor.hasNext()) {
          Document doc = cursor.next();
          Object bucketId = doc.get("_id");
          if (!(bucketId instanceof Number)) continue; // "__out_of_range__" default bucket
          Integer idx = boundaryIndex.get(((Number) bucketId).longValue());
          if (idx != null) monthlyCounts[idx] = doc.getInteger("count", 0);
        }
      }
      for (int count : monthlyCounts) resp.addMonthlyTotals(count);
    }

    return resp.build();
  }

  // Per-skill-name severity counts for the whole date range — the skill-name equivalent of
  // fetchHostSeverityCounts, but grouped by the skill name extracted from the /skills/<name>
  // latestApiEndpoint (skill invocations aren't attributable by host: a skill's declaring
  // collection is shared with the agent/device that invoked it, so host/collection-based
  // attribution can't give a skill its own count - see excludeSkillEndpointFilter's own comment).
  // ENDPOINT (Atlas) context only, matching that same existing convention - empty for other
  // contexts, since skill invocations only exist there.
  public FetchSkillSeverityCountsResponse fetchSkillSeverityCounts(
      String accountId, long startTs, long endTs, String contextSource, Document hostScopeMatch) {

    FetchSkillSeverityCountsResponse.Builder resp = FetchSkillSeverityCountsResponse.newBuilder();
    if (!ThreatUtils.isAgenticOrEndpointContext(contextSource)) {
      return resp.build();
    }

    Document match = new Document();
    if (startTs > 0 || endTs > 0) {
      Document tsRange = new Document();
      if (startTs > 0) tsRange.append("$gte", startTs);
      if (endTs > 0) tsRange.append("$lte", endTs);
      match.append("detectedAt", tsRange);
    }
    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      match.putAll(contextFilter);
    }
    Document hint = "ENDPOINT".equalsIgnoreCase(contextSource) ? ThreatUtils.evalTypeIndexHint(accountId) : null;
    if (hint != null) {
      match.append(MaliciousEventDto.EVAL_TYPE, MaliciousEventDto.EVAL_TYPE_SKILL);
    } else {
      match.append("latestApiEndpoint", ThreatUtils.SKILLS_ENDPOINT_PATTERN);
    }
    ThreatUtils.andHostScope(match, hostScopeMatch);

    List<Document> pipeline = new ArrayList<>();
    pipeline.add(new Document("$match", match));
    pipeline.add(new Document("$addFields",
        new Document("normalizedSeverity",
            new Document("$ifNull", Arrays.asList(new Document("$toUpper", "$severity"), "UNKNOWN")))
            .append("skillName",
                new Document("$substrCP", Arrays.asList(
                    "$latestApiEndpoint",
                    ThreatUtils.SKILLS_ENDPOINT_PREFIX_LENGTH,
                    new Document("$subtract", Arrays.asList(
                        new Document("$strLenCP", "$latestApiEndpoint"),
                        ThreatUtils.SKILLS_ENDPOINT_PREFIX_LENGTH)))))));
    pipeline.add(new Document("$group",
        new Document("_id", new Document("skillName", "$skillName").append("severity", "$normalizedSeverity"))
            .append("count", new Document("$sum", 1))));

    Map<String, FetchSkillSeverityCountsResponse.SkillSeverityCount.Builder> bySkill = new HashMap<>();
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, pipeline), hint).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        Document id = (Document) doc.get("_id");
        String skillName = id.getString("skillName");
        String severity = id.getString("severity");
        int count = doc.getInteger("count", 0);
        if (StringUtils.isBlank(skillName)) continue;

        FetchSkillSeverityCountsResponse.SkillSeverityCount.Builder b =
            bySkill.computeIfAbsent(skillName, s -> FetchSkillSeverityCountsResponse.SkillSeverityCount.newBuilder().setSkillName(s));
        switch (severity) {
          case "CRITICAL": b.setCritical(b.getCritical() + count); break;
          case "HIGH":     b.setHigh(b.getHigh() + count); break;
          case "MEDIUM":   b.setMedium(b.getMedium() + count); break;
          case "LOW":      b.setLow(b.getLow() + count); break;
          default: break;
        }
      }
    }

    for (FetchSkillSeverityCountsResponse.SkillSeverityCount.Builder b : bySkill.values()) {
      resp.addSkillCounts(b.build());
    }
    return resp.build();
  }

  public FetchDashboardTopDataResponse fetchDashboardTopData(
      String accountId, long startTs, long endTs, int limit, String contextSource, Document hostScopeMatch) {

    if (limit <= 0) limit = 5;

    // Build shared match filter
    Document match = new Document();
    if (startTs > 0 || endTs > 0) {
      Document tsRange = new Document();
      if (startTs > 0) tsRange.append("$gte", startTs);
      if (endTs > 0) tsRange.append("$lte", endTs);
      match.append("detectedAt", tsRange);
    }
    Document contextFilter = ThreatUtils.buildSimpleContextFilterNew(contextSource, accountId);
    if (!contextFilter.isEmpty()) {
      match.putAll(contextFilter);
    }
    match.putAll(ThreatUtils.excludeSkillEndpointFilter(contextSource));
    ThreatUtils.andHostScope(match, hostScopeMatch);

    // --- Top Actors (use malicious_events for accurate time-range filtering) ---
    List<FetchDashboardTopDataResponse.TopActorData> topActors = new ArrayList<>();
    List<Document> actorPipeline = new ArrayList<>();
    if (!match.isEmpty()) actorPipeline.add(new Document("$match", match));
    actorPipeline.add(new Document("$group",
        new Document("_id", "$actor")
            .append("attackCount", new Document("$sum", 1))
            .append("latestAttack", new Document("$first", "$filterId"))));
    actorPipeline.add(new Document("$sort", new Document("attackCount", -1)));
    actorPipeline.add(new Document("$limit", limit));

    Document hint = ThreatUtils.coverIndexHint(accountId, match);
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, actorPipeline), hint).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        String actor = doc.getString("_id");
        Document latest = actor == null ? null : maliciousEventDao.getDocumentCollection(accountId)
            .find(new Document(contextFilter).append("actor", actor))
            .projection(new Document("country", 1))
            .sort(new Document("detectedAt", -1))
            .first();
        String country = latest == null ? null : latest.getString("country");
        topActors.add(
            FetchDashboardTopDataResponse.TopActorData.newBuilder()
                .setActor(actor != null ? actor : "")
                .setAttackCount(doc.getInteger("attackCount", 0))
                .setCountry(country != null ? country : "")
                .setLatestAttack(doc.getString("latestAttack") != null ? doc.getString("latestAttack") : "")
                .build());
      }
    }

    // --- Top APIs pipeline ---
    List<Document> apiPipeline = new ArrayList<>();
    if (!match.isEmpty()) apiPipeline.add(new Document("$match", match));
    apiPipeline.add(new Document("$group",
        new Document("_id", new Document("endpoint", "$latestApiEndpoint")
            .append("method", "$latestApiMethod"))
            .append("requestsCount", new Document("$sum", 1))
            .append("actors", new Document("$addToSet", "$actor"))
            .append("host", new Document("$first", "$host"))));
    apiPipeline.add(new Document("$addFields",
        new Document("actorsCount", new Document("$size", "$actors"))));
    apiPipeline.add(new Document("$sort", new Document("requestsCount", -1)));
    apiPipeline.add(new Document("$limit", limit));

    List<FetchDashboardTopDataResponse.TopApiData> topApis = new ArrayList<>();
    try (MongoCursor<Document> cursor = ThreatUtils.withHint(maliciousEventDao.aggregateRaw(accountId, apiPipeline), hint).cursor()) {
      while (cursor.hasNext()) {
        Document doc = cursor.next();
        Document id = doc.get("_id", Document.class);
        topApis.add(
            FetchDashboardTopDataResponse.TopApiData.newBuilder()
                .setEndpoint(id.getString("endpoint") != null ? id.getString("endpoint") : "")
                .setMethod(id.getString("method") != null ? id.getString("method") : "")
                .setHost(doc.getString("host") != null ? doc.getString("host") : "")
                .setRequestsCount(doc.getInteger("requestsCount", 0))
                .setActorsCount(doc.getInteger("actorsCount", 0))
                .build());
      }
    }

    // --- Recent malicious events count (last 5 mins) ---
    long now = System.currentTimeMillis() / 1000;
    long fiveMinAgo = now - 300;
    Document recentMatch = new Document("detectedAt",
        new Document("$gte", fiveMinAgo).append("$lte", now));
    if (!contextFilter.isEmpty()) {
      recentMatch.putAll(contextFilter);
    }
    ThreatUtils.andHostScope(recentMatch, hostScopeMatch);
    long recentMaliciousCount = maliciousEventDao.countDocuments(accountId, recentMatch);

    return FetchDashboardTopDataResponse.newBuilder()
        .addAllTopActors(topActors)
        .addAllTopApis(topApis)
        .setRecentMaliciousCount((int) recentMaliciousCount)
        .build();
  }
}

