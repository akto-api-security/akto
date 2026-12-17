package com.akto.dao;

import com.akto.dao.context.Context;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiCollectionUsers;
import com.akto.dto.ApiInfo;
import com.akto.dto.ApiInfo.ApiAccessType;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.dto.testing.TestingEndpoints;
import com.akto.dto.ApiStats;
import com.akto.util.Constants;
import com.akto.util.Pair;
import com.mongodb.ReadPreference;
import com.mongodb.BasicDBObject;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.dto.type.URLMethods.Method;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UnwindOptions;
import com.mongodb.client.model.Updates;

import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

public class ApiInfoDao extends AccountsContextDaoWithRbac<ApiInfo>{

    public static final ApiInfoDao instance = new ApiInfoDao();
    public static final ApiInfoDao dashboardReads = new ApiInfoDao(ReadPreference.secondaryPreferred());

    public ApiInfoDao() {}

    private ApiInfoDao(ReadPreference preference) {
        super(preference);
    }
    public static final String ID_COLLECTION_RISK_SCORE_INDEX = "_id.apiCollectionId_1_riskScore_-1";
    public static final String COLLECTION_IDS_RISK_SCORE_INDEX = "collectionIds_1_riskScore_-1";
    public static final String COLLECTION_IDS_LAST_SEEN_INDEX = "collectionIds_1_lastSeen_-1";

    public static final String ID = "_id.";
    public static final int AKTO_DISCOVERED_APIS_COLLECTION_ID = 1333333333;

    public void createIndicesIfAbsent() {

        boolean exists = false;
        for (String col: clients[0].getDatabase(Context.accountId.get()+"").listCollectionNames()){
            if (getCollName().equalsIgnoreCase(col)){
                exists = true;
                break;
            }
        };

        if (!exists) {
            clients[0].getDatabase(Context.accountId.get()+"").createCollection(getCollName());
        }

        String[] fieldNames = {"_id." + ApiInfo.ApiInfoKey.API_COLLECTION_ID};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        fieldNames = new String[]{"_id." + ApiInfo.ApiInfoKey.URL};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);
        
        fieldNames = new String[]{"_id." + ApiInfo.ApiInfoKey.API_COLLECTION_ID, "_id." + ApiInfo.ApiInfoKey.URL};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        fieldNames = new String[]{ApiInfo.ID_API_COLLECTION_ID, ApiInfo.LAST_SEEN};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{ApiInfo.LAST_TESTED};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{ApiInfo.LAST_CALCULATED_TIME};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
                new String[] { SingleTypeInfo._COLLECTION_IDS, ApiInfo.ID_URL }, true);

        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
                new String[] {ApiInfo.SEVERITY_SCORE }, false);

        // Indexes for agent proxy guardrail endpoints
        // Note: host is stored in ApiCollection, not ApiInfo, so we index by apiCollectionId
        fieldNames = new String[]{ApiInfo.ID_API_COLLECTION_ID, ApiInfo.AGENT_PROXY_GUARDRAIL_ENABLED, ApiInfo.LAST_SEEN};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[]{ApiInfo.AGENT_PROXY_GUARDRAIL_ENABLED, ApiInfo.LAST_SEEN};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);
                
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
                new String[] {ApiInfo.RISK_SCORE }, false);

        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
                new String[] { ApiInfo.RISK_SCORE, ApiInfo.ID_API_COLLECTION_ID }, false);

        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            new String[] {ApiInfo.DISCOVERED_TIMESTAMP }, false);

        // per collection max riskScore / lastSeen as a DISTINCT_SCAN (one key per collection) for
        // api_collection_stats, and the same lookups for api groups, which are only reachable
        // through collectionIds.
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            Indexes.compoundIndex(Indexes.ascending(ApiInfo.ID_API_COLLECTION_ID), Indexes.descending(ApiInfo.RISK_SCORE)),
            new IndexOptions().name(ID_COLLECTION_RISK_SCORE_INDEX));
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            Indexes.compoundIndex(Indexes.ascending(SingleTypeInfo._COLLECTION_IDS), Indexes.descending(ApiInfo.RISK_SCORE)),
            new IndexOptions().name(COLLECTION_IDS_RISK_SCORE_INDEX));
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            Indexes.compoundIndex(Indexes.ascending(SingleTypeInfo._COLLECTION_IDS), Indexes.descending(ApiInfo.LAST_SEEN)),
            new IndexOptions().name(COLLECTION_IDS_LAST_SEEN_INDEX));

        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            new String[] {ApiInfo.PARENT_MCP_TOOL_NAMES }, false);

        // Partial: only classified tool rows are indexed, so the Argus posture tile's capability
        // counts walk an index sized by tools rather than by every api_info document.
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            Indexes.ascending(ApiInfo.TOOL_INFO_CAPABILITY),
            new IndexOptions()
                .name("capability_1_partial_exists")
                .partialFilterExpression(Filters.exists(ApiInfo.TOOL_INFO_CAPABILITY, true)));

        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            new String[] {ApiInfo.TOOL_INFO_CALCULATED_AT }, true);
    }
    

    public void updateLastTestedField(ApiInfoKey apiInfoKey){
        instance.getMCollection().updateOne(
                getFilter(apiInfoKey),
                Updates.combine(
                        Updates.set(ApiInfo.LAST_TESTED, Context.now()),
                        Updates.inc(ApiInfo.TOTAL_TESTED_COUNT, 1)
                ));
    }

    public Map<Integer,Integer> getCoverageCount(){
        return getCoverageCount(null);
    }

    public Map<Integer,Integer> getCoverageCount(List<Integer> restrictToCollectionIds){
        Map<Integer,Integer> result = new HashMap<>();
        List<Bson> pipeline = new ArrayList<>();
        int oneMonthAgo = Context.now() - Constants.ONE_MONTH_TIMESTAMP ;
        pipeline.add(Aggregates.match(Filters.gte("lastTested", oneMonthAgo)));

        try {
            List<Integer> collectionIds = UsersCollectionsList.getCollectionsIdForUser(Context.userId.get(), Context.accountId.get());
            if(collectionIds != null) {
                pipeline.add(Aggregates.match(Filters.in(SingleTypeInfo._COLLECTION_IDS, collectionIds)));
            }
        } catch(Exception e){
        }

        if (restrictToCollectionIds != null && !restrictToCollectionIds.isEmpty()) {
            pipeline.add(Aggregates.match(Filters.in(ApiInfo.ID_API_COLLECTION_ID, restrictToCollectionIds)));
        }

        UnwindOptions unwindOptions = new UnwindOptions();
        unwindOptions.preserveNullAndEmptyArrays(false);  
        pipeline.add(Aggregates.unwind("$collectionIds", unwindOptions));

        BasicDBObject groupedId2 = new BasicDBObject("apiCollectionId", "$collectionIds");
        pipeline.add(Aggregates.group(groupedId2, Accumulators.sum("count",1)));
        pipeline.add(Aggregates.project(
            Projections.fields(
                Projections.include("count"),
                Projections.computed("apiCollectionId", "$_id.apiCollectionId")
            )
        ));

        MongoCursor<BasicDBObject> collectionsCursor = ApiInfoDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();
        while(collectionsCursor.hasNext()){
            try {
                BasicDBObject basicDBObject = collectionsCursor.next();
                result.put(basicDBObject.getInt("apiCollectionId"), basicDBObject.getInt("count"));
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return result;
    }

    /**
     * Same count as getCoverageCount (unwound over collectionIds, so api groups are covered), but
     * only for these collections: the page needs it for its rows, not for every collection. The
     * server gives up after maxTimeSeconds, so a slow count does not keep running once nobody waits for it.
     */
    public Map<Integer,Integer> getCoverageCountForCollections(List<Integer> collectionIds, long maxTimeSeconds){
        Map<Integer,Integer> result = new HashMap<>();
        if (collectionIds == null || collectionIds.isEmpty()) return result;

        List<Bson> pipeline = Arrays.asList(
                Aggregates.match(Filters.and(
                        Filters.gte(ApiInfo.LAST_TESTED, Context.now() - Constants.ONE_MONTH_TIMESTAMP),
                        Filters.in(SingleTypeInfo._COLLECTION_IDS, collectionIds))),
                Aggregates.unwind("$" + SingleTypeInfo._COLLECTION_IDS),
                // the unwind also yields the other collections a document belongs to
                Aggregates.match(Filters.in(SingleTypeInfo._COLLECTION_IDS, collectionIds)),
                Aggregates.group("$" + SingleTypeInfo._COLLECTION_IDS, Accumulators.sum(SingleTypeInfoDao._COUNT, 1)));

        try (MongoCursor<BasicDBObject> cursor = aggregateWithRbac(pipeline).maxTime(maxTimeSeconds, TimeUnit.SECONDS).cursor()) {
            while (cursor.hasNext()) {
                BasicDBObject doc = cursor.next();
                result.put(doc.getInt(Constants.ID), doc.getInt(SingleTypeInfoDao._COUNT));
            }
        }
        return result;
    }

    public Map<Integer,Integer> getLastTrafficSeen(){
        Map<Integer,Integer> result = new HashMap<>();
        List<Bson> pipeline = new ArrayList<>();

        try {
            List<Integer> collectionIds = UsersCollectionsList.getCollectionsIdForUser(Context.userId.get(), Context.accountId.get());
            if(collectionIds != null) {
                pipeline.add(Aggregates.match(Filters.in(SingleTypeInfo._COLLECTION_IDS, collectionIds)));
            }
        } catch(Exception e){
        }

        UnwindOptions unwindOptions = new UnwindOptions();
        unwindOptions.preserveNullAndEmptyArrays(false);  
        pipeline.add(Aggregates.unwind("$collectionIds", unwindOptions));

        BasicDBObject groupedId = new BasicDBObject("apiCollectionId", "$collectionIds");
        pipeline.add(Aggregates.sort(Sorts.orderBy(Sorts.descending(ApiInfo.ID_API_COLLECTION_ID), Sorts.descending(ApiInfo.LAST_SEEN))));
        pipeline.add(Aggregates.group(groupedId, Accumulators.first(ApiInfo.LAST_SEEN, "$lastSeen")));
        
        MongoCursor<ApiInfo> cursor = ApiInfoDao.instance.getMCollection().aggregate(pipeline, ApiInfo.class).cursor();
        while(cursor.hasNext()){
            try {
               ApiInfo apiInfo = cursor.next();
               result.put(apiInfo.getId().getApiCollectionId(), apiInfo.getLastSeen());
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return result;
    }

    public Map<Integer,Integer> getLastTrafficSeenNew(){
        Map<Integer,Integer> result = new HashMap<>();
        List<Bson> pipeline = new ArrayList<>();

        List<Integer> collectionIds = null;
        try {
            collectionIds = UsersCollectionsList.getCollectionsIdForUser(Context.userId.get(), Context.accountId.get());
        } catch(Exception e){
        }

        BasicDBObject groupedId = new BasicDBObject("apiCollectionId", "$_id.apiCollectionId");
        pipeline.add(Aggregates.group(groupedId, Accumulators.max(ApiInfo.LAST_SEEN, "$lastSeen")));

        Set<Integer> allowedIds = collectionIds != null ? new HashSet<>(collectionIds) : null;
        MongoCursor<ApiInfo> cursor = ApiInfoDao.instance.getMCollection().aggregate(pipeline, ApiInfo.class).cursor();
        while(cursor.hasNext()){
            try {
               ApiInfo apiInfo = cursor.next();
               int apiCollectionId = apiInfo.getId().getApiCollectionId();
               if (allowedIds != null && !allowedIds.contains(apiCollectionId)) {
                   continue;
               }
               result.put(apiCollectionId, apiInfo.getLastSeen());
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return result;
    }

    // Scoped sibling of getLastTrafficSeen/getLastTrafficSeenNew — those two are unscoped (whole
    // account) because their callers feed a list/grid rendering every collection at once. A caller
    // that only needs a handful of collectionIds (e.g. one asset's own devices) shouldn't have to
    // pull the whole account's map just to read a few entries out of it.
    public Map<Integer, Integer> getLastTrafficSeenForCollections(List<Integer> collectionIds) {
        Map<Integer, Integer> result = new HashMap<>();
        if (collectionIds == null || collectionIds.isEmpty()) return result;
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(Filters.in(ApiInfo.ID_API_COLLECTION_ID, collectionIds)));
        BasicDBObject groupedId = new BasicDBObject("apiCollectionId", "$" + ApiInfo.ID_API_COLLECTION_ID);
        pipeline.add(Aggregates.group(groupedId, Accumulators.max(ApiInfo.LAST_SEEN, "$" + ApiInfo.LAST_SEEN)));

        MongoCursor<BasicDBObject> cursor = ApiInfoDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();
        while (cursor.hasNext()) {
            try {
                BasicDBObject doc = cursor.next();
                BasicDBObject id = (BasicDBObject) doc.get("_id");
                int lastSeen = doc.get(ApiInfo.LAST_SEEN) != null ? doc.getInt(ApiInfo.LAST_SEEN) : 0;
                result.put(id.getInt("apiCollectionId"), lastSeen);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return result;
    }

    public Map<Integer, Integer> getCountsByCollection(List<Integer> collectionIds, Bson extraFilter) {
        Map<Integer, Integer> result = new HashMap<>();
        if (collectionIds == null || collectionIds.isEmpty()) return result;
        Bson match = Filters.in(ApiInfo.ID_API_COLLECTION_ID, collectionIds);
        if (extraFilter != null) match = Filters.and(match, extraFilter);

        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(match));
        BasicDBObject groupedId = new BasicDBObject("apiCollectionId", "$" + ApiInfo.ID_API_COLLECTION_ID);
        pipeline.add(Aggregates.group(groupedId, Accumulators.sum("count", 1)));

        MongoCursor<BasicDBObject> cursor = ApiInfoDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();
        while (cursor.hasNext()) {
            try {
                BasicDBObject doc = cursor.next();
                BasicDBObject id = (BasicDBObject) doc.get("_id");
                result.put(id.getInt("apiCollectionId"), doc.getInt("count", 0));
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return result;
    }

    // Scoped sibling of ApiCollectionsAction.buildRiskScoreMapNew — same rationale as
    // getLastTrafficSeenForCollections above.
    public Map<Integer, Double> getRiskScoreForCollections(List<Integer> collectionIds) {
        Map<Integer, Double> result = new HashMap<>();
        if (collectionIds == null || collectionIds.isEmpty()) return result;
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(Filters.in(ApiInfo.ID_API_COLLECTION_ID, collectionIds)));
        BasicDBObject groupedId = new BasicDBObject("apiCollectionId", "$" + ApiInfo.ID_API_COLLECTION_ID);
        pipeline.add(Aggregates.group(groupedId, Accumulators.max(ApiInfo.RISK_SCORE, "$" + ApiInfo.RISK_SCORE)));

        MongoCursor<BasicDBObject> cursor = ApiInfoDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();
        while (cursor.hasNext()) {
            try {
                BasicDBObject doc = cursor.next();
                BasicDBObject id = (BasicDBObject) doc.get("_id");
                double riskScore = doc.get(ApiInfo.RISK_SCORE) != null ? doc.getDouble(ApiInfo.RISK_SCORE) : 0;
                result.put(id.getInt("apiCollectionId"), riskScore);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return result;
    }

    public static Float getRiskScore(ApiInfo apiInfo, boolean isSensitive, float riskScoreFromSeverityScore){
        return getRiskScore(apiInfo, isSensitive, riskScoreFromSeverityScore, apiInfo.getThreatScore() > 0);
    }

    public static Float getRiskScore(ApiInfo apiInfo, boolean isSensitive, float riskScoreFromSeverityScore, boolean isThreatDetected){
        float riskScore = 0;
        if(apiInfo != null){
            if((Context.now() - apiInfo.getDiscoveredTimestamp()) <= Constants.ONE_MONTH_TIMESTAMP && !isThreatDetected) {
                riskScore += 1;
            }
            if(apiInfo.getApiAccessTypes().contains(ApiAccessType.PUBLIC)){
                riskScore += 1;
            }
        }
        if(isSensitive){
            riskScore += 1;
        }
        if(isThreatDetected){
            riskScore += 1;
        }
        riskScore += riskScoreFromSeverityScore;
        return riskScore;
    }

    public static List<ApiInfo> getApiInfosFromList(List<BasicDBObject> list, int apiCollectionId){
        List<ApiInfo> apiInfoList = new ArrayList<>();

        Set<ApiInfoKey> apiInfoKeys = new HashSet<ApiInfoKey>();
        for (BasicDBObject singleTypeInfo: list) {
            singleTypeInfo = (BasicDBObject) (singleTypeInfo.getOrDefault("_id", new BasicDBObject()));
            apiInfoKeys.add(new ApiInfoKey(singleTypeInfo.getInt("apiCollectionId"),singleTypeInfo.getString("url"), Method.fromString(singleTypeInfo.getString("method"))));
        }

        BasicDBObject query = new BasicDBObject();
        if (apiCollectionId > -1) {
            query.append(SingleTypeInfo._COLLECTION_IDS, new BasicDBObject("$in", Arrays.asList(apiCollectionId)));
        }

        int counter = 0;
        int batchSize = 100;

        List<String> urlsToSearch = new ArrayList<>();
        
        for(ApiInfoKey apiInfoKey: apiInfoKeys) {
            urlsToSearch.add(apiInfoKey.getUrl());
            counter++;
            if (counter % batchSize == 0 || counter == apiInfoKeys.size()) {
                query.append("_id.url", new BasicDBObject("$in", urlsToSearch));
                List<ApiInfo> fromDb = ApiInfoDao.instance.findAll(query);
                for (ApiInfo a: fromDb) {
                    if (apiInfoKeys.contains(a.getId())) {
                        a.calculateActualAuth();
                        apiInfoList.add(a);
                    }
                }
                urlsToSearch.clear();
            } 
        }
        return apiInfoList;
    }

    @Override
    public String getCollName() {
        return "api_info";
    }

    @Override
    public Class<ApiInfo> getClassT() {
        return ApiInfo.class;
    }

    public static Bson getFilter(ApiInfo.ApiInfoKey apiInfoKey) {
        return getFilter(apiInfoKey.getUrl(), apiInfoKey.getMethod().name(), apiInfoKey.getApiCollectionId());
    }

    public static Bson getFilter(String url, String method, int apiCollectionId) {
        return Filters.and(
                Filters.eq("_id.url", url),
                Filters.eq("_id.method", method),
                Filters.eq("_id.apiCollectionId", apiCollectionId)
        );
    }

    @Override
    public String getFilterKeyString() {
        return TestingEndpoints.getFilterPrefix(ApiCollectionUsers.CollectionType.Id_ApiCollectionId) + ApiInfo.ApiInfoKey.API_COLLECTION_ID;
    }
}
