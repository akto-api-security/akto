package com.akto.threat.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountRequest;
import com.akto.proto.generated.threat_detection.service.dashboard_service.v1.ThreatCategoryWiseCountResponse;
import com.akto.threat.backend.dao.MaliciousEventDao;
import com.mongodb.client.AggregateIterable;
import com.mongodb.client.MongoCursor;

public class ThreatApiServiceTypeCountTest {

    private static Document endpointCount(String endpoint, int count) {
        return new Document("_id", endpoint).append("count", count);
    }

    @SuppressWarnings("unchecked")
    private static MaliciousEventDao daoReturning(String accountId, List<Document> groupedByEndpoint) {
        MaliciousEventDao dao = mock(MaliciousEventDao.class);
        AggregateIterable<Document> iterable = mock(AggregateIterable.class);
        MongoCursor<Document> cursor = mock(MongoCursor.class);
        when(dao.aggregateRaw(eq(accountId), anyList())).thenReturn(iterable);
        when(iterable.batchSize(anyInt())).thenReturn(iterable);
        when(iterable.hint(any(org.bson.conversions.Bson.class))).thenReturn(iterable);
        when(iterable.cursor()).thenReturn(cursor);
        Boolean[] more = new Boolean[groupedByEndpoint.size() + 1];
        Arrays.fill(more, true);
        more[groupedByEndpoint.size()] = false;
        when(cursor.hasNext()).thenReturn(more[0], Arrays.copyOfRange(more, 1, more.length));
        when(cursor.next()).thenReturn(groupedByEndpoint.get(0), groupedByEndpoint.subList(1, groupedByEndpoint.size()).toArray(new Document[0]));
        return dao;
    }

    private static ThreatCategoryWiseCountRequest window(int start, int end) {
        return ThreatCategoryWiseCountRequest.newBuilder().setStartTs(start).setEndTs(end).build();
    }

    private static Map<String, Integer> byType(ThreatCategoryWiseCountResponse response) {
        Map<String, Integer> out = new HashMap<>();
        response.getCategoryWiseCountsList().forEach(c -> {
            assertEquals("", c.getSubCategory(), "the type is carried in category, subCategory stays empty");
            out.put(c.getCategory(), c.getCount());
        });
        return out;
    }

    @Test
    public void endpointsAreTypedLikeTheTableAndSummedPerType() {
        MaliciousEventDao dao = daoReturning("acc-types-1", Arrays.asList(
                endpointCount("/v1/messages", 90), endpointCount("/v1/chat/completions", 7),
                endpointCount("/tool/Bash", 10), endpointCount("/mcp/initialize", 3),
                endpointCount("/skills/x", 2), endpointCount(null, 4)));

        ThreatCategoryWiseCountResponse response = new ThreatApiService(dao).getTypeWiseCount("acc-types-1", window(1, 2), "ENDPOINT");

        Map<String, Integer> counts = byType(response);
        assertEquals(Integer.valueOf(101), counts.get("Prompt"));   // 90 + 7 + the endpoint-less 4
        assertEquals(Integer.valueOf(13), counts.get("Tool"));      // 10 + 3
        assertEquals(Integer.valueOf(2), counts.get("Skill"));
        assertEquals(3, counts.size());
        assertEquals("Prompt", response.getCategoryWiseCounts(0).getCategory(), "most events first");
    }

    @Test
    public void theAggregationGroupsByEndpointAndKeepsTheWindowAndContext() {
        MaliciousEventDao dao = daoReturning("acc-types-2", Arrays.asList(endpointCount("/v1/messages", 1)));

        new ThreatApiService(dao).getTypeWiseCount("acc-types-2", window(10, 20), "AGENTIC");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> pipeline = ArgumentCaptor.forClass(List.class);
        verify(dao).aggregateRaw(eq("acc-types-2"), pipeline.capture());
        String stages = pipeline.getValue().toString();
        assertTrue(stages.contains("detectedAt"), stages);
        assertTrue(stages.contains("contextSource=AGENTIC"), stages);
        Document group = (Document) pipeline.getValue().get(pipeline.getValue().size() - 1).get("$group");
        assertEquals("$latestApiEndpoint", group.get("_id"));
    }

    @Test
    public void evaluationModesNarrowTheEventsLikeTheViolationsTabs() {
        MaliciousEventDao dao = daoReturning("acc-types-7", Arrays.asList(endpointCount("/v1/messages", 1)));

        new ThreatApiService(dao).getTypeWiseCount("acc-types-7", window(5, 6), "ENDPOINT", "exclude", "exclude");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> pipeline = ArgumentCaptor.forClass(List.class);
        verify(dao).aggregateRaw(eq("acc-types-7"), pipeline.capture());
        String match = pipeline.getValue().get(0).toString();
        assertTrue(match.contains("evalType"), match);
        assertTrue(match.contains("$nin") && match.contains("CONFIG") && match.contains("SKILL"), match);
    }

    @Test
    public void differentEvaluationModesDoNotShareACacheEntry() {
        MaliciousEventDao dao = daoReturning("acc-types-8", Arrays.asList(endpointCount("/tool/Bash", 5)));
        ThreatApiService service = new ThreatApiService(dao);

        service.getTypeWiseCount("acc-types-8", window(1, 2), "ENDPOINT", "exclude", "exclude");
        service.getTypeWiseCount("acc-types-8", window(1, 2), "ENDPOINT", null, null);

        verify(dao, times(2)).aggregateRaw(eq("acc-types-8"), anyList());
    }

    @Test
    public void aWindowWithNoEventsIsAnEmptyKnownResultNotAFailure() {
        MaliciousEventDao dao = mock(MaliciousEventDao.class);
        @SuppressWarnings("unchecked") AggregateIterable<Document> iterable = mock(AggregateIterable.class);
        @SuppressWarnings("unchecked") MongoCursor<Document> cursor = mock(MongoCursor.class);
        when(dao.aggregateRaw(eq("acc-types-3"), anyList())).thenReturn(iterable);
        when(iterable.batchSize(anyInt())).thenReturn(iterable);
        when(iterable.cursor()).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(false);

        ThreatCategoryWiseCountResponse response = new ThreatApiService(dao).getTypeWiseCount("acc-types-3", window(1, 2), "ENDPOINT");

        assertEquals(0, response.getCategoryWiseCountsCount());
    }

    @Test
    public void aFailedAggregationIsNotSwallowedAndNotCached() {
        MaliciousEventDao dao = mock(MaliciousEventDao.class);
        when(dao.aggregateRaw(eq("acc-types-4"), anyList())).thenThrow(new IllegalStateException("mongo down"));
        ThreatApiService service = new ThreatApiService(dao);

        assertThrows(RuntimeException.class, () -> service.getTypeWiseCount("acc-types-4", window(1, 2), "ENDPOINT"));
        assertThrows(RuntimeException.class, () -> service.getTypeWiseCount("acc-types-4", window(1, 2), "ENDPOINT"));

        verify(dao, times(2)).aggregateRaw(eq("acc-types-4"), anyList());   // the failure was not remembered
    }

    @Test
    public void theSameWindowIsServedFromTheCache() {
        MaliciousEventDao dao = daoReturning("acc-types-5", Arrays.asList(endpointCount("/tool/Bash", 5)));
        ThreatApiService service = new ThreatApiService(dao);

        service.getTypeWiseCount("acc-types-5", window(1, 2), "ENDPOINT");
        service.getTypeWiseCount("acc-types-5", window(1, 2), "ENDPOINT");

        verify(dao, times(1)).aggregateRaw(eq("acc-types-5"), anyList());
    }

    @Test
    public void typeAndSubcategoryCountsDoNotShareACacheEntry() {
        MaliciousEventDao dao = daoReturning("acc-types-6", Arrays.asList(endpointCount("/tool/Bash", 5)));
        ThreatApiService service = new ThreatApiService(dao);

        ThreatCategoryWiseCountResponse types = service.getTypeWiseCount("acc-types-6", window(1, 2), "ENDPOINT");
        assertEquals(Integer.valueOf(5), byType(types).get("Tool"));
        // a subcategory count for the same window must compute its own result, not return the type counts
        try {
            service.getSubCategoryWiseCount("acc-types-6", window(1, 2), "ENDPOINT");
        } catch (RuntimeException ignored) {
            // the mocked cursor only holds endpoint rows; only that this computed again matters
        }
        verify(dao, times(2)).aggregateRaw(eq("acc-types-6"), anyList());
    }
}
