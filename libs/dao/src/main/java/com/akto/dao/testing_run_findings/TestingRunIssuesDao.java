package com.akto.dao.testing_run_findings;

import java.util.*;

import com.mongodb.ReadPreference;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.bson.conversions.Bson;

import com.akto.dao.AccountsContextDaoWithRbac;
import com.akto.dao.MCollection;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dao.testing.TestingRunDao;
import com.akto.dao.testing.TestingRunResultSummariesDao;
import com.akto.dao.insights.agentic.AgentFindingGroupAggregation;
import com.akto.dto.ApiCollectionUsers;
import com.akto.dto.insights.agentic.AgentFindingGroup;
import com.akto.dto.ApiInfo.ApiInfoKey;
import com.akto.dto.RBAC.Role;
import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.dto.test_run_findings.TestingRunIssues;
import com.akto.dto.testing.TestingEndpoints;
import com.akto.dto.testing.TestingRun;
import com.akto.dto.testing.TestingRunResultSummary;
import com.akto.dto.type.SingleTypeInfo;
import com.akto.dto.type.URLMethods.Method;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.test_run_findings.TestingIssuesId;
import com.akto.util.Constants;
import com.akto.util.Pair;
import java.util.concurrent.ConcurrentHashMap;
import com.akto.util.enums.GlobalEnums;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.util.enums.MongoDBEnums;
import com.mongodb.BasicDBObject;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UnwindOptions;
import org.bson.types.ObjectId;
import java.util.stream.Collectors;

public class TestingRunIssuesDao extends AccountsContextDaoWithRbac<TestingRunIssues> {

    public static final TestingRunIssuesDao instance = new TestingRunIssuesDao();
    public static final TestingRunIssuesDao dashboardReads = new TestingRunIssuesDao(ReadPreference.secondaryPreferred());

    private TestingRunIssuesDao(ReadPreference preference) {
        super(preference);
    }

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

        String[] fieldNames = {TestingRunIssues.TEST_RUN_ISSUES_STATUS, TestingRunIssues.CREATION_TIME};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);
        
        fieldNames = new String[]{TestingRunIssues.TEST_RUN_ISSUES_STATUS, "_id.apiInfoKey.apiCollectionId"};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);    
        
        fieldNames = new String[]{TestingRunIssues.TEST_RUN_ISSUES_STATUS, TestingRunIssues.LAST_SEEN};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, false);

        fieldNames = new String[] {TestingRunIssues.TEST_RUN_ISSUES_STATUS};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);
        fieldNames = new String[] {TestingRunIssues.LATEST_TESTING_RUN_SUMMARY_ID};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        fieldNames =  new String[] {Constants.ID, TestingRunIssues.TEST_RUN_ISSUES_STATUS};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        fieldNames = new String[]{TestingRunIssues.TICKET_PROJECT_KEY, TestingRunIssues.TICKET_SOURCE,
            TestingRunIssues.LAST_UPDATED};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        fieldNames = new String[]{TestingRunIssues.TICKET_PROJECT_KEY, TestingRunIssues.TICKET_SOURCE,
            TestingRunIssues.TICKET_ID};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        // Index for fetchUrlsByIssues - improves grouping and sorting by testSubCategory
        fieldNames = new String[]{TestingRunIssues.TEST_RUN_ISSUES_STATUS, "_id." + TestingIssuesId.TEST_SUB_CATEGORY};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        // Severity appears nowhere else in this index list, so a {status, severity} count (e.g.
        // RecommendationCatalog's open-criticals tile, computed on every Ask Akto overlay open)
        // falls back to scanning every OPEN doc past the {status} index. Small, additive,
        // idempotent — safe to add alongside the rest of this list.
        fieldNames = new String[]{TestingRunIssues.TEST_RUN_ISSUES_STATUS, TestingRunIssues.KEY_SEVERITY};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

        // Index for the Wiz sync job - finds issues that are Wiz findings (wizFindingCreationStatus is set / equals a value)
        fieldNames = new String[]{TestingRunIssues.WIZ_FINDING_CREATION_STATUS};
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), fieldNames, true);

    }

    private List<Bson> getPipelineForSeverityCount(Bson filter, boolean expandApiGroups, BasicDBObject groupedId) {
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(Filters.eq(TestingRunIssues.TEST_RUN_ISSUES_STATUS, "OPEN")));

        if(filter!=null){
            pipeline.add(Aggregates.match(filter));
        }

        try {
            List<Integer> collectionIds = UsersCollectionsList.getCollectionsIdForUser(Context.userId.get(), Context.accountId.get());
            if(collectionIds != null) {
                pipeline.add(Aggregates.match(Filters.in(SingleTypeInfo._COLLECTION_IDS, collectionIds)));
            }
        } catch(Exception e){
        }

        if (expandApiGroups) {
            UnwindOptions unwindOptions = new UnwindOptions();
            unwindOptions.preserveNullAndEmptyArrays(false);
            pipeline.add(Aggregates.unwind("$" + SingleTypeInfo._COLLECTION_IDS, unwindOptions));
            groupedId = new BasicDBObject(SingleTypeInfo._API_COLLECTION_ID, "$" + SingleTypeInfo._COLLECTION_IDS)
                        .append(TestingRunIssues.KEY_SEVERITY, "$" + TestingRunIssues.KEY_SEVERITY);
        }

        pipeline.add(Aggregates.group(groupedId, Accumulators.sum("count", 1)));
        return pipeline;
    }

    public Map<Integer,Map<String,Integer>> getSeveritiesMapForCollections(){
        return getSeveritiesMapForCollections((Bson) null);
    }

    /** Open issues per collection (api groups expanded to their collections) narrowed by the filter, which may be null. */
    public Map<Integer,Map<String,Integer>> getSeveritiesMapForCollections(Bson filter){
        BasicDBObject groupedId = new BasicDBObject(SingleTypeInfo._API_COLLECTION_ID, "$" + TestingRunIssues.ID_API_COLLECTION_ID)
                .append(TestingRunIssues.KEY_SEVERITY, "$" + TestingRunIssues.KEY_SEVERITY);
        return getSeveritiesMapForCollections(filter, true, groupedId);
    }

    public Map<Integer,Map<String,Integer>> getSeveritiesMapForCollections(Bson filter, boolean expandApiGroups, BasicDBObject groupedId){
        Map<Integer,Map<String,Integer>> resultMap = new HashMap<>() ;
        List<Bson> pipeline = getPipelineForSeverityCount(filter, expandApiGroups, groupedId);
        MongoCursor<BasicDBObject> severitiesCursor = getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();
        while(severitiesCursor.hasNext()) {
            try {
                BasicDBObject basicDBObject = severitiesCursor.next();
                String severity = ((BasicDBObject) basicDBObject.get(Constants.ID)).getString(TestingRunIssues.KEY_SEVERITY);
                int apiCollectionId = ((BasicDBObject) basicDBObject.get(Constants.ID)).getInt(SingleTypeInfo._API_COLLECTION_ID);
                int count = basicDBObject.getInt("count");
                if(resultMap.containsKey(apiCollectionId)){
                    Map<String,Integer> severityMap = resultMap.get(apiCollectionId);
                    severityMap.put(severity, count);
                }else{
                    Map<String,Integer> severityMap = new HashMap<>();
                    severityMap.put(severity, count);
                    resultMap.put(apiCollectionId, severityMap);
                }

            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return resultMap;
    }

    public Map<ApiInfoKey, Map<String, Integer>> getSeveritiesMapForApiInfoKeys(Bson filter, boolean expandApiGroups) {
        Map<ApiInfoKey, Map<String, Integer>> resultMap = new HashMap<>();
        BasicDBObject groupedId = new BasicDBObject(SingleTypeInfo._API_COLLECTION_ID, "$" + TestingRunIssues.ID_API_COLLECTION_ID)
                .append(SingleTypeInfo._URL, "$" + TestingRunIssues.ID_URL)
                .append(SingleTypeInfo._METHOD, "$" + TestingRunIssues.ID_METHOD)
                .append(TestingRunIssues.KEY_SEVERITY, "$" + TestingRunIssues.KEY_SEVERITY);
        List<Bson> pipeline = getPipelineForSeverityCount(filter, expandApiGroups, groupedId);
        if(pipeline.isEmpty()){
            return resultMap;
        }
        MongoCursor<BasicDBObject> severitiesCursor = TestingRunIssuesDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();

        while(severitiesCursor.hasNext()) {
            try {
                BasicDBObject basicDBObject = severitiesCursor.next();
                BasicDBObject id = (BasicDBObject) basicDBObject.get(Constants.ID);

                String severity = id.getString(TestingRunIssues.KEY_SEVERITY);
                int apiCollectionId = id.getInt(SingleTypeInfo._API_COLLECTION_ID);
                String url = id.getString(SingleTypeInfo._URL);
                String method = id.getString(SingleTypeInfo._METHOD);

                int count = basicDBObject.getInt("count");
                ApiInfoKey apiInfoKey = new ApiInfoKey(apiCollectionId, url, Method.valueOf(method));
                if(resultMap.containsKey(apiInfoKey)){
                    Map<String,Integer> severityMap = resultMap.get(apiInfoKey);
                    severityMap.put(severity, count);
                }else{
                    Map<String,Integer> severityMap = new HashMap<>();
                    severityMap.put(severity, count);
                    resultMap.put(apiInfoKey, severityMap);
                }

            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return resultMap;

    }

    /** Shared by getTotalSubcategoriesCountMap and openIssueGroupsForDashboard — both are "OPEN
     *  issues, RBAC + dashboard-context scoped, restricted to a lastSeen window[, further
     *  restricted to a collection-id list]"; this is the one place that shape is built. */
    private Bson openIssuesInWindowFilter(int startTs, int endTs, Set<Integer> deactivatedCollections, List<Integer> restrictToCollectionIds) {
        List<Bson> matchConditions = new ArrayList<>();
        matchConditions.add(Filters.eq(TestingRunIssues.TEST_RUN_ISSUES_STATUS, GlobalEnums.TestRunIssueStatus.OPEN.name()));
        matchConditions.add(Filters.gte(TestingRunIssues.LAST_SEEN, startTs));
        matchConditions.add(Filters.lte(TestingRunIssues.LAST_SEEN, endTs));
        if (deactivatedCollections != null && !deactivatedCollections.isEmpty()) {
            matchConditions.add(Filters.nin(TestingRunIssues.ID_API_COLLECTION_ID, deactivatedCollections));
        }
        if (restrictToCollectionIds != null && !restrictToCollectionIds.isEmpty()) {
            matchConditions.add(Filters.in(TestingRunIssues.ID_API_COLLECTION_ID, restrictToCollectionIds));
        }
        return addCollectionsFilterForDashboard(Filters.and(matchConditions));
    }

    public Map<String, Integer> getTotalSubcategoriesCountMap(int startTimeStamp, int endTimeStamp, Set<Integer> deactivatedCollections, List<Integer> restrictToCollectionIds){
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(openIssuesInWindowFilter(startTimeStamp, endTimeStamp, deactivatedCollections, restrictToCollectionIds)));

        BasicDBObject groupedId = new BasicDBObject("subCategory", "$_id.testSubCategory");
        pipeline.add(Aggregates.group(groupedId, Accumulators.sum("count", 1)));

        Map<String,Integer> result = new HashMap<>();
        MongoCursor<BasicDBObject> severitiesCursor = TestingRunIssuesDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();
        while(severitiesCursor.hasNext()) {
            try {
                BasicDBObject basicDBObject = severitiesCursor.next();
                String subCategory = ((BasicDBObject) basicDBObject.get("_id")).getString("subCategory");
                int count = basicDBObject.getInt("count");
                result.put(subCategory, count);
            }catch(Exception e){
                e.printStackTrace();
            }
        }

        return result;
    }

    public List<Bson> buildPipelineForCalculatingTrend(int startTimestamp, int endTimestamp){
        // this functions make a pipeline for calculating a list map to the epoch value in day.
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(Filters.gte(TestingRunIssues.LAST_SEEN, startTimestamp)));
        pipeline.add(Aggregates.match(Filters.lte(TestingRunIssues.LAST_SEEN, endTimestamp)));
        try {
            List<Integer> collectionIds = UsersCollectionsList.getCollectionsIdForUser(Context.userId.get(), Context.accountId.get());
            if(collectionIds != null) {
                pipeline.add(Aggregates.match(Filters.in(SingleTypeInfo._COLLECTION_IDS, collectionIds)));
            }
        } catch(Exception e){
        }
        pipeline.add(Aggregates.project(Projections.computed("dayOfYearFloat", new BasicDBObject("$divide", new Object[]{"$lastSeen", 86400}))));
        pipeline.add(Aggregates.project(Projections.computed("dayOfYear", new BasicDBObject("$floor", new Object[]{"$dayOfYearFloat"}))));

        BasicDBObject groupedId = new BasicDBObject("dayOfYear", "$dayOfYear").append("subCategory", "$_id.testSubCategory");
        pipeline.add(Aggregates.group(groupedId, Accumulators.sum("count", 1)));

        BasicDBObject bd = new BasicDBObject("subCategory", "$_id.subCategory").append("count", "$count");
        pipeline.add(Aggregates.group("$_id.dayOfYear", Accumulators.addToSet("issuesTrend", bd)));

        return pipeline;
    }

    public Map<String,Integer> countIssuesMapForPrivilegeEscalations(int timestamp){
        Map<String,Integer> finalMap = new HashMap<>();

        List<String> highSeverityList = new ArrayList<>();
        highSeverityList.add(GlobalEnums.TestCategory.BFLA.getName());
        highSeverityList.add(GlobalEnums.TestCategory.BOLA.getName());
        highSeverityList.add(GlobalEnums.TestCategory.NO_AUTH.getName());

        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(
            Aggregates.match(
                Filters.and(
                    Filters.eq(YamlTemplate.AUTHOR, "AKTO"),
                    Filters.in(YamlTemplate.INFO + ".name", highSeverityList)
                )
            )
        );
        pipeline.add(
            Aggregates.project(
                Projections.fields(Projections.include("_id"), Projections.computed("categoryName", "$info.category.name"))
            )
        );
        Map<String, List<String>> categoryMap = new HashMap<>();

        MongoCursor<BasicDBObject> cursor = YamlTemplateDao.instance.getMCollection().aggregate(pipeline, BasicDBObject.class).cursor();
        while (cursor.hasNext()) {
            BasicDBObject bdObject = (BasicDBObject) cursor.next();
            String testId = bdObject.getString("_id");
            List<String> currentList = categoryMap.getOrDefault(testId, new ArrayList<>());
            currentList.add(bdObject.getString("categoryName"));
            categoryMap.put(testId, currentList);
        }


        for(Map.Entry<String, List<String>> it: categoryMap.entrySet()){
            if(!it.getValue().isEmpty()){
                int countOfIssues = (int) TestingRunIssuesDao.instance.count(
                    Filters.and(
                        Filters.eq(TestingRunIssues.TEST_RUN_ISSUES_STATUS, GlobalEnums.TestRunIssueStatus.OPEN.name()),
                        Filters.gte(TestingRunIssues.CREATION_TIME, timestamp),
                        Filters.in("_id." + TestingIssuesId.TEST_SUB_CATEGORY, it.getValue())
                    )
                );
                if(countOfIssues > 0){
                    finalMap.put(it.getKey(), countOfIssues);
                }
            }
        }

        return finalMap;
    }


    /**
     * Argus (AGENTIC) posture read: OPEN issues in the dashboard's own date range, grouped
     * {collection, testSubCategory, severity} in Mongo — never the raw issue documents. Shares
     * both its match stage (openIssuesInWindowFilter) and its group/project shape
     * (AgentFindingGroupAggregation) with the rest of this DAO/package instead of hand-rolling
     * either again.
     */
    public List<AgentFindingGroup> openIssueGroupsForDashboard(int startTs, int endTs, int urlsPerGroupCap) {
        List<Bson> pipeline = new ArrayList<>();
        pipeline.add(Aggregates.match(openIssuesInWindowFilter(startTs, endTs, null, null)));
        pipeline.addAll(AgentFindingGroupAggregation.groupAndProject(
                TestingRunIssues.ID_API_COLLECTION_ID,
                "_id." + TestingIssuesId.TEST_SUB_CATEGORY,
                TestingRunIssues.KEY_SEVERITY,
                TestingRunIssues.LAST_SEEN,
                "_id." + TestingIssuesId.API_KEY_INFO + "." + ApiInfoKey.URL,
                urlsPerGroupCap));

        return AgentFindingGroupAggregation.parse(
                getMCollection().aggregate(pipeline, BasicDBObject.class).into(new ArrayList<>()));
    }

    public MongoCollection<Document> getRawCollection() {
        return clients[0].getDatabase(getDBName()).getCollection(getCollName(), Document.class);
    }

    private TestingRunIssuesDao() {}
    @Override
    public String getCollName() {
        return MongoDBEnums.Collection.TESTING_RUN_ISSUES.getCollectionName();
    }

    @Override
    public Class<TestingRunIssues> getClassT() {
        return TestingRunIssues.class;
    }

    @Override
    public String getFilterKeyString(){
        return TestingEndpoints.getFilterPrefix(ApiCollectionUsers.CollectionType.Id_ApiInfoKey_ApiCollectionId) + ApiInfoKey.API_COLLECTION_ID;
    }

    /**
     * Gets filter for issues based on dashboardContext from test runs.
     * Issues are linked via: latestTestingRunSummaryId -> TestingRunResultSummary.testingRunId -> TestingRun.dashboardContext
     * Returns Filters.in(TestingRunIssues.LATEST_TESTING_RUN_SUMMARY_ID, matchingSummaryIds) or Filters.empty() if no matches
     */

    // the id lookups behind this filter run several times per issues request and grow with run history, so keep them per account for a short while
    private static final int SUMMARY_IDS_TTL_SECONDS = 30;
    private static final ConcurrentHashMap<String, Pair<List<ObjectId>, Integer>> summaryIdsCache = new ConcurrentHashMap<>();

    private Bson getSummaryIdsFilterForTestRuns(String filterKey, Bson testRunFilter, String cacheKey) {
        List<ObjectId> matchingSummaryIds = getCachedSummaryIdsForTestRuns(cacheKey, testRunFilter);

        if (matchingSummaryIds.isEmpty()) {
            return Filters.empty();
        }

        return Filters.in(filterKey, matchingSummaryIds);
    }

    private List<ObjectId> getCachedSummaryIdsForTestRuns(String cacheKey, Bson testRunFilter) {
        Integer accountId = Context.accountId.get();
        if (accountId == null) {
            return loadSummaryIdsForTestRuns(testRunFilter);
        }
        String key = accountId + "|" + cacheKey;
        int now = Context.now();
        Pair<List<ObjectId>, Integer> cached = summaryIdsCache.get(key);
        if (cached != null && now - cached.getSecond() <= SUMMARY_IDS_TTL_SECONDS) {
            return cached.getFirst();
        }
        List<ObjectId> ids = Collections.unmodifiableList(loadSummaryIdsForTestRuns(testRunFilter));
        // one entry per account and context, so only drop expired ones once the map has grown
        if (summaryIdsCache.size() > 200) {
            summaryIdsCache.entrySet().removeIf(e -> now - e.getValue().getSecond() > SUMMARY_IDS_TTL_SECONDS);
        }
        summaryIdsCache.put(key, new Pair<>(ids, now));
        return ids;
    }

    private List<ObjectId> loadSummaryIdsForTestRuns(Bson testRunFilter) {
        List<ObjectId> matchingTestRunIds = TestingRunDao.instance.getMCollection().find(testRunFilter)
            .projection(Projections.include(Constants.ID))
            .into(new ArrayList<>())
            .stream()
            .map(TestingRun::getId)
            .collect(Collectors.toList());

        if (matchingTestRunIds.isEmpty()) {
            return new ArrayList<>();
        }

        List<ObjectId> matchingSummaryIds = TestingRunResultSummariesDao.instance.getMCollection().find(
            Filters.in(TestingRunResultSummary.TESTING_RUN_ID, matchingTestRunIds)
        ).projection(Projections.include(Constants.ID))
        .into(new ArrayList<>())
        .stream()
            .map(TestingRunResultSummary::getId)
            .collect(Collectors.toList());

        return matchingSummaryIds;
    }

    private Bson getDashboardContextFilterForIssues(CONTEXT_SOURCE contextSource) {
        return getSummaryIdsFilterForDashboardContext(contextSource, TestingRunIssues.LATEST_TESTING_RUN_SUMMARY_ID);
    }

    public Bson getSummaryIdsFilterForDashboardContext(CONTEXT_SOURCE contextSource, String filterKey) {
        if (contextSource == null) {
            return Filters.empty();
        }
        return getSummaryIdsFilterForTestRuns(filterKey, Filters.eq(TestingRun.DASHBOARD_CONTEXT, contextSource), "same|" + contextSource);
    }

    /** Issues linked to test runs with an explicit dashboardContext different from the current dashboard. */
    private Bson getOtherDashboardContextFilterForIssues(CONTEXT_SOURCE contextSource) {
        if (contextSource == null) {
            return Filters.empty();
        }
        Bson otherContextTestRuns = Filters.and(
            Filters.exists(TestingRun.DASHBOARD_CONTEXT, true),
            Filters.ne(TestingRun.DASHBOARD_CONTEXT, contextSource)
        );
        return getSummaryIdsFilterForTestRuns(TestingRunIssues.LATEST_TESTING_RUN_SUMMARY_ID, otherContextTestRuns, "other|" + contextSource);
    }

    /**
     * Applies RBAC and dashboard context filtering for dashboard queries.
     * - Shows all issues including deleted/deactivated collections
     * - If contextSource is set: filters by dashboardContext from test runs
     * - Admin: can see all issues (filtered by dashboardContext if contextSource is set)
     * - Non-admin: only accessible collections (filtered by dashboardContext if contextSource is set)
     * 
     * Note: contextSource is set by UserDetailsFilter for HTTP requests (defaults to API if not provided).
     * It may be null in background jobs/async threads, but for dashboard requests it should always be set.
     */
    public Bson addCollectionsFilterForDashboard(Bson q) {
        CONTEXT_SOURCE contextSource = Context.contextSource.get();
        Integer userId = Context.userId.get();
        Integer accountId = Context.accountId.get();
        
        // Handle test scenarios where userId/accountId might be null
        if (userId == null || accountId == null) {
            // In tests/background jobs: no filtering (show all)
            return q;
        }
        
        boolean isAdmin = RBACDao.getCurrentRoleForUser(userId, accountId) == Role.ADMIN;
        
        // Admin viewing user-based dashboard (no contextSource): show all
        if (isAdmin && contextSource == null) {
            return q;
        }
      
        List<Integer> apiCollectionIds = UsersCollectionsList.getCollectionsIdForUser(userId, accountId); 

        // RBAC disabled or admin with empty list
        if (apiCollectionIds == null || (apiCollectionIds.isEmpty() && isAdmin)) {
            // No contextSource: show all
            if (contextSource == null) {
                return q;
            }
            // Filter by dashboardContext only (getCollectionsIdForUser already filtered by context)
            Bson dashboardContextFilter = getDashboardContextFilterForIssues(contextSource);
            return Filters.and(q, dashboardContextFilter);
        }
        
        // Non-admin with empty list: no access
        if (apiCollectionIds.isEmpty()) {
            return Filters.and(q, Filters.empty());
        }
        
        // Build filter for accessible collections (already filtered by context via getCollectionsIdForUser)
        // Only check _id.apiInfoKey.apiCollectionId (primary field) - collectionIds is derived from it
        Bson accessibleCollectionsFilter = Filters.in(getFilterKeyString(), apiCollectionIds);
        
        // Filter by dashboardContext if contextSource is set (for deleted collections)
        if (contextSource != null && isAdmin) {
            // Admin: accessible collections OR matching dashboardContext.
            // Exclude collection-scoped issues only when resolvable to a different dashboardContext
            // (missing/deleted summaries are unchanged and still match accessible collections).
            Bson dashboardContextFilter = getDashboardContextFilterForIssues(contextSource);
            Bson otherContextIssuesFilter = getOtherDashboardContextFilterForIssues(contextSource);
            Bson accessibleCollectionsWithContextGuard = otherContextIssuesFilter.equals(Filters.empty())
                ? accessibleCollectionsFilter
                : Filters.and(accessibleCollectionsFilter, Filters.not(otherContextIssuesFilter));
            if (dashboardContextFilter.equals(Filters.empty())) {
                return Filters.and(q, accessibleCollectionsWithContextGuard);
            }
            return Filters.and(q, Filters.or(accessibleCollectionsWithContextGuard, dashboardContextFilter));
        }
        
        // No contextSource: return accessible collections only
        return Filters.and(q, accessibleCollectionsFilter);
    }
}
