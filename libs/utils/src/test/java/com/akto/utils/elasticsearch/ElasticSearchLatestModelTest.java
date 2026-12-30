package com.akto.utils.elasticsearch;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ElasticSearchLatestModelTest {

    /** Models oldest first, as a trace's docs are grouped. */
    private static String traceModel(String... models) {
        List<Map<String, Object>> docs = new ArrayList<>();
        for (String model : models) {
            Map<String, Object> doc = new HashMap<>();
            doc.put("responsePayload", payload(model));
            docs.add(doc);
        }
        return ElasticSearchClient.latestModel(docs);
    }

    /** The sessions query returns one hit, the latest; none when no response names a model. */
    private static String sessionModel(String... model) throws Exception {
        return ElasticSearchClient.hitModel(bucket(model).getJSONObject("modelHit"));
    }

    private static JSONObject modelHit(JSONArray hits) throws Exception {
        return new JSONObject().put("hit", new JSONObject().put("hits", new JSONObject().put("hits", hits)));
    }

    private static JSONObject bucket(String... latestModel) throws Exception {
        JSONArray hits = new JSONArray();
        for (String model : latestModel) {
            hits.put(new JSONObject().put("_source", new JSONObject().put("responsePayload", payload(model))));
        }
        return new JSONObject().put("modelHit", modelHit(hits));
    }

    private static String payload(String model) {
        return model == null ? "{\"body\":\"hi\"}" : "{\"body\":\"hi\",\"model\":\"" + model + "\"}";
    }

    @Test
    void theLatestNamedModelIsShown() throws Exception {
        assertEquals("gpt-6-mini", traceModel("auto", "gpt-6-mini"));
        assertEquals("claude-haiku-5-5", traceModel("claude-sonnet-5-6", "claude-haiku-5-5", null));
        assertEquals("claude-haiku-5-5", sessionModel("claude-haiku-5-5"));
    }

    @Test
    void autoIsShownWhenItIsTheLatest() throws Exception {
        assertEquals("auto", traceModel("gpt-6-mini", "auto"));
        assertEquals("auto", sessionModel("auto"));
    }

    @Test
    void noModelGivesEmpty() throws Exception {
        assertEquals("", traceModel((String) null));
        assertEquals("", sessionModel((String) null));
        assertEquals("", sessionModel());
    }

    @Test
    void topModelsCountsEachSessionOnce() throws Exception {
        JSONArray buckets = new JSONArray()
                .put(bucket("gpt-6-mini"))
                .put(bucket("gpt-6-mini"))
                .put(bucket("claude-haiku-5-5"))
                .put(bucket());
        List<Map<String, Object>> rows = ElasticSearchClient.parseTopModels(
                new JSONObject().put("topModelsBySessions", new JSONObject().put("buckets", buckets)));

        assertEquals(2, rows.size());
        assertEquals("gpt-6-mini", rows.get(0).get("model"));
        assertEquals(2L, rows.get(0).get("count"));
        assertEquals("claude-haiku-5-5", rows.get(1).get("model"));
        assertEquals(1L, rows.get(1).get("count"));
    }
}
