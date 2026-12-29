package com.akto.utils.elasticsearch;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ClaudeStopUpdateTest {
    private static String[] write(String kind, int account) throws Exception {
        return write(kind, account, "claudecli", true);
    }

    private static String[] write(String kind, int account, String serviceId, boolean atlas) throws Exception {
        AgentQueryRecord r = new AgentQueryRecord();
        r.setAccountId(account);
        r.setIsAtlasTraffic(atlas);
        r.setServiceId(serviceId);
        r.setDeviceId("device");
        r.setTraceId("trace");
        r.setSessionIdentifier("session");
        r.setDocId(kind + ":0123456789abcdef0123456789abcdef");
        r.setCalls("[{},{}]");
        StringBuilder batch = new StringBuilder();
        ClaudeStopUpdate.append(batch, r, new JSONObject().put("inputTokens", 15).put("outputTokens", 11)
                .put("costUsd", 0.5).put("tokensEstimated", !"claude-usage".equals(kind)).put("cachedInputTokens", 7).put("costEstimated", !"claude-usage".equals(kind)).put("calls", new JSONArray(r.getCalls()))
                .put("responsePayload", "preserved").put("guardrailViolated", true));
        return batch.toString().split("\n");
    }

    @Test
    public void everyClaudeCliServiceIdIsMerged() throws Exception {
        String plainIndex = "{\"index\":{}}";
        for (String serviceId : new String[]{"claudecli", "claude-cli", "claude-cli-org-1"}) {
            String[] stop = write("claude-stop", 1, serviceId, true);
            assertNotEquals(serviceId, plainIndex, stop[0]);
            assertEquals(serviceId, stop[0], write("claude-usage", 1, serviceId, true)[0]);
            assertEquals(serviceId, plainIndex, write("claude-stop", 1, serviceId, false)[0]);
        }
        for (String serviceId : new String[]{null, "claude-desktop", "claude-client", "codexcli"}) {
            assertEquals(plainIndex, write("claude-stop", 1, serviceId, true)[0]);
        }
    }

    @Test
    public void updatesAreDisjointAndScopedToTheAccount() throws Exception {
        String[] stop = write("claude-stop", 1);
        String[] usage = write("claude-usage", 1);
        assertEquals(stop[0], usage[0]);
        assertNotEquals(stop[0], write("claude-usage", 2)[0]);
        assertEquals("{\"index\":{}}", write("other", 1)[0]);
        JSONObject first = new JSONObject(stop[1]).getJSONObject("doc");
        JSONObject second = new JSONObject(usage[1]).getJSONObject("doc");
        assertTrue(new JSONObject(usage[1]).getBoolean("doc_as_upsert"));
        // The estimate is written only if the Stop arrives first and creates the document.
        assertFalse(new JSONObject(stop[1]).has("doc_as_upsert"));
        JSONObject created = new JSONObject(stop[1]).getJSONObject("upsert");
        assertEquals(15, created.getInt("inputTokens"));
        assertEquals(11, created.getInt("outputTokens"));
        assertTrue(created.getBoolean("tokensEstimated"));
        assertEquals("preserved", created.getString("responsePayload"));
        assertFalse(first.has("inputTokens"));
        assertFalse(first.has("tokensEstimated"));
        assertFalse(first.has("cachedInputTokens"));
        assertFalse(first.has("costUsd"));
        assertFalse(first.has("costEstimated"));
        assertTrue(new JSONObject(write("other", 1)[1]).getBoolean("tokensEstimated"));
        assertTrue(first.getBoolean("guardrailViolated"));
        assertFalse(second.has("responsePayload"));
        assertFalse(second.has("guardrailViolated"));
        assertEquals(15, second.getInt("inputTokens"));
        assertEquals(11, second.getInt("outputTokens"));
        assertFalse(second.getBoolean("tokensEstimated"));
        assertEquals(7, second.getInt("cachedInputTokens"));
        assertFalse(second.getBoolean("costEstimated"));
        assertEquals(0.5, second.getDouble("costUsd"), 0);
        assertEquals(2, second.getJSONArray("calls").length());
    }
}
