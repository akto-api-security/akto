package com.akto.service.posture;

import com.akto.dao.ApiCollectionStatsDao;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.testing_run_findings.TestingRunIssuesDao;
import com.akto.dto.ApiCollectionStats;
import com.akto.dto.ApiInfo;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.gpt.handlers.gpt_prompts.ToolCapabilityClassifier;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.service.collections.CollectionStatsRefresher;
import com.akto.util.Constants;
import com.mongodb.BasicDBObject;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import lombok.Builder;
import lombok.Getter;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the inventory shows for each asset beyond its collection document, read in three queries the way the old Collections page did:
 * the precomputed api_collection_stats row (endpoint count, sensitive types), one api_info pass for everything counted per endpoint,
 * and the open issues. Every map is by collection id and has no entry for a collection the read had nothing for.
 */
@Getter
@Builder
public class ArgusInventoryDetails {

    public static final ArgusInventoryDetails EMPTY = ArgusInventoryDetails.builder().build();

    private static final LoggerMaker loggerMaker = new LoggerMaker(ArgusInventoryDetails.class, LogDb.DASHBOARD);
    private static final String COLLECTION_KEY = "apiCollectionId";
    private static final String TESTED = "tested";
    private static final String NEW_TOOLS = "newTools";
    private static final String NEW_PRIVILEGED = "newPrivileged";
    private static final int WEEK_SECONDS = 7 * 86400;

    // From api_collection_stats, which the refresher keeps current: the endpoint count the Collections page showed as Total endpoints.
    // A collection with no stats row yet has no entry, so its test coverage is unknown.
    @Builder.Default
    private final Map<Integer, Integer> endpoints = Collections.emptyMap();
    // Sensitive data types seen in the traffic, also from api_collection_stats.
    @Builder.Default
    private final Map<Integer, List<String>> sensitive = Collections.emptyMap();
    // From one api_info pass: the newest traffic and the newest test of any endpoint.
    @Builder.Default
    private final Map<Integer, Integer> lastSeen = Collections.emptyMap();
    @Builder.Default
    private final Map<Integer, Integer> lastTested = Collections.emptyMap();
    // Endpoints tested in the last 30 days.
    @Builder.Default
    private final Map<Integer, Integer> tested = Collections.emptyMap();
    // Endpoints discovered, and tools newly classified as privileged, in the last 7 days.
    @Builder.Default
    private final Map<Integer, Integer> newTools = Collections.emptyMap();
    @Builder.Default
    private final Map<Integer, Integer> newPrivileged = Collections.emptyMap();
    // Open red-team issues by severity.
    @Builder.Default
    private final Map<Integer, Map<String, Integer>> issues = Collections.emptyMap();

    /** Whether the endpoint count the test coverage is measured against is known. */
    public boolean hasCoverage(int collectionId) {
        return endpoints.containsKey(collectionId);
    }

    /** Reads everything for these collections, first asking the refresher to bring the stats rows up to date in the background. */
    public static ArgusInventoryDetails read(List<Integer> ids, int now) {
        if (ids.isEmpty()) return EMPTY;
        try {
            CollectionStatsRefresher.ensureFresh(false);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Argus inventory: stats refresh not started: " + e.getMessage());
        }
        return load(ids, now);
    }

    static ArgusInventoryDetails load(List<Integer> ids, int now) {
        ArgusInventoryDetailsBuilder details = ArgusInventoryDetails.builder();
        readStats(ids, details);
        readApiInfo(ids, now, details);
        readIssues(ids, details);
        return details.build();
    }

    // One find for the whole page, like the old Collections page; a failure leaves these columns unknown, not the page broken.
    private static void readStats(List<Integer> ids, ArgusInventoryDetailsBuilder details) {
        Map<Integer, Integer> endpoints = new HashMap<>();
        Map<Integer, List<String>> sensitive = new HashMap<>();
        try {
            for (ApiCollectionStats row : ApiCollectionStatsDao.instance.findAll(Filters.in(ApiCollectionStats.ID, ids),
                    Projections.include(ApiCollectionStats.ID, ApiCollectionStats.ENDPOINTS_COUNT, ApiCollectionStats.SENSITIVE_SUB_TYPES))) {
                endpoints.put(row.getId(), row.getEndpointsCount());
                if (row.getSensitiveSubTypes() != null) sensitive.put(row.getId(), row.getSensitiveSubTypes());
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Argus inventory: collection stats unavailable: " + e.getMessage());
            endpoints.clear();
            sensitive.clear();
        }
        details.endpoints(endpoints).sensitive(sensitive);
    }

    // Everything counted per endpoint in one pass over api_info. A failure fails the load: without the last traffic nothing can be called dormant.
    private static void readApiInfo(List<Integer> ids, int now, ArgusInventoryDetailsBuilder details) {
        int weekStart = now - WEEK_SECONDS;
        Map<Integer, Integer> lastSeen = new HashMap<>();
        Map<Integer, Integer> lastTested = new HashMap<>();
        Map<Integer, Integer> tested = new HashMap<>();
        Map<Integer, Integer> newTools = new HashMap<>();
        Map<Integer, Integer> newPrivileged = new HashMap<>();
        List<Bson> pipeline = Arrays.asList(
                Aggregates.match(Filters.in(ApiInfo.ID_API_COLLECTION_ID, ids)),
                Aggregates.group(new BasicDBObject(COLLECTION_KEY, "$" + ApiInfo.ID_API_COLLECTION_ID),
                        Accumulators.max(ApiInfo.LAST_SEEN, "$" + ApiInfo.LAST_SEEN),
                        Accumulators.max(ApiInfo.LAST_TESTED, "$" + ApiInfo.LAST_TESTED),
                        Accumulators.sum(TESTED, countWhen(new Document("$gte", Arrays.asList("$" + ApiInfo.LAST_TESTED, now - Constants.ONE_MONTH_TIMESTAMP)))),
                        Accumulators.sum(NEW_TOOLS, countWhen(new Document("$gte", Arrays.asList("$" + ApiInfo.DISCOVERED_TIMESTAMP, weekStart)))),
                        // The same rule as Changes since last week: calculated this week, has a capability, and it is not SAFE.
                        Accumulators.sum(NEW_PRIVILEGED, countWhen(new Document("$and", Arrays.asList(
                                new Document("$gte", Arrays.asList("$" + ApiInfo.TOOL_INFO_CALCULATED_AT, weekStart)),
                                new Document("$ne", Arrays.asList(new Document("$type", "$" + ApiInfo.TOOL_INFO_CAPABILITY), "missing")),
                                new Document("$ne", Arrays.asList("$" + ApiInfo.TOOL_INFO_CAPABILITY, ToolCapabilityClassifier.SAFE))))))));
        try (MongoCursor<BasicDBObject> cursor = ApiInfoDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor()) {
            while (cursor.hasNext()) {
                BasicDBObject doc = cursor.next();
                int id = ((BasicDBObject) doc.get(Constants.ID)).getInt(COLLECTION_KEY);
                lastSeen.put(id, doc.getInt(ApiInfo.LAST_SEEN, 0));
                lastTested.put(id, doc.getInt(ApiInfo.LAST_TESTED, 0));
                tested.put(id, doc.getInt(TESTED, 0));
                newTools.put(id, doc.getInt(NEW_TOOLS, 0));
                newPrivileged.put(id, doc.getInt(NEW_PRIVILEGED, 0));
            }
        }
        details.lastSeen(lastSeen).lastTested(lastTested).tested(tested).newTools(newTools).newPrivileged(newPrivileged);
    }

    // The open issues of these collections, the same counts as the Collections page; a failure leaves the Issues column empty.
    private static void readIssues(List<Integer> ids, ArgusInventoryDetailsBuilder details) {
        try {
            details.issues(TestingRunIssuesDao.instance.getSeveritiesMapForCollections(Filters.in(TestingRunIssues.ID_API_COLLECTION_ID, ids)));
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Argus inventory: issues unavailable: " + e.getMessage());
        }
    }

    // A 1 for each endpoint the condition holds for, summed per collection.
    private static Document countWhen(Document condition) {
        return new Document("$cond", Arrays.asList(condition, 1, 0));
    }
}
