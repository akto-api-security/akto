package com.akto.utils.elasticsearch;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

final class ClaudeStopUpdate {
    private static final Pattern CLAUDE_KEY = Pattern.compile("claude-(stop|usage):[a-f0-9]{32}");

    private ClaudeStopUpdate() {}

    // "claude-cli" may carry the org: claude-cli-<orgId>. Keep in step with mini-runtime's AgentQueryRecord.
    private static boolean isClaudeCli(String serviceId) {
        return serviceId != null && (serviceId.equals("claudecli") || serviceId.equals("claude-cli")
                || serviceId.startsWith("claude-cli-"));
    }

    // Claude's trace and its usage arrive separately and are saved as one document. Each writes
    // only its own fields, so they work in either order, including Kafka replay.
    static void append(StringBuilder batch, AgentQueryRecord record, JSONObject doc) throws JSONException {
        String key = record.getDocId();
        if (!record.isAtlasTraffic() || !isClaudeCli(record.getServiceId())
                || key == null || !CLAUDE_KEY.matcher(key).matches()) {
            batch.append("{\"index\":{}}\n").append(doc).append('\n');
            return;
        }
        JSONObject firstWrite = null;
        if (key.startsWith("claude-usage:")) {
            if (record.getCalls() == null) return;
            // No account/session/timestamp on an early usage upsert: it cannot
            // appear in a dashboard query until the original Stop arrives.
            doc = new JSONObject(doc, new String[]{"calls", "costUsd", "costEstimated", "inputTokens", "outputTokens", "tokensEstimated", "cachedInputTokens"});
        } else {
            // The estimate is saved only when the Stop creates the document: usage replaces it, never the reverse.
            firstWrite = new JSONObject(doc.toString());
            doc.remove("inputTokens");
            doc.remove("outputTokens");
            doc.remove("tokensEstimated");
            doc.remove("cachedInputTokens");
            doc.remove("costUsd");
            doc.remove("costEstimated");
        }
        String scope = new JSONArray().put(record.getAccountId()).put(record.getDeviceId())
                .put(key.substring(key.indexOf(':') + 1)).toString();
        String id = "claude-" + UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8));
        JSONObject action = new JSONObject().put("update", new JSONObject()
                .put("_id", id).put("retry_on_conflict", 3));
        JSONObject body = new JSONObject().put("doc", doc);
        if (firstWrite != null) body.put("upsert", firstWrite);
        else body.put("doc_as_upsert", true);
        batch.append(action).append('\n').append(body).append('\n');
    }
}
