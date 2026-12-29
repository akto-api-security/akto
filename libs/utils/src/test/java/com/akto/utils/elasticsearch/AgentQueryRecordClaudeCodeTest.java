package com.akto.utils.elasticsearch;

import com.akto.dto.HttpRequestParams;
import com.akto.dto.HttpResponseParams;
import com.akto.dto.claude_identity.ClaudeDesktopInfo;
import com.akto.util.Constants;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentQueryRecordClaudeCodeTest {

    @Test
    void stopEventCarriesModelInTheExistingAgentLogsPayload() throws Exception {
        HttpRequestParams request = new HttpRequestParams();
        request.setUrl("/v1/messages");
        request.setPayload("{\"body\":\"Question\"}");
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("host", Collections.singletonList("device.ai-agent.claudecli"));
        headers.put("x-claude-hook", Collections.singletonList("Stop"));
        headers.put(Constants.AI_AGENT_HEADER_INSTALLER_SESSION_ID, Collections.singletonList("session-1"));
        headers.put(Constants.AI_AGENT_HEADER_INSTALLER_MESSAGE_ID, Collections.singletonList("turn-1"));
        request.setHeaders(headers);

        HttpResponseParams response = new HttpResponseParams();
        response.setRequestParams(request);
        JSONObject responseBody = new JSONObject()
                .put("body", "Answer")
                .put("model", "claude-sonnet-test")
                .put("models", Arrays.asList("claude-sonnet-test", "claude-haiku-test"));
        response.setPayload(responseBody.toString());

        AgentQueryRecord record = AgentQueryRecord.fromHttpResponseParams(response,
                Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT),
                Collections.emptyMap());
        Gson gson = new Gson();
        JsonObject wireRecord = gson.toJsonTree(record).getAsJsonObject();
        JSONObject storedBody = new JSONObject(wireRecord.get("responsePayload").getAsString());

        org.junit.jupiter.api.Assertions.assertNull(record.getDocId());
        String key = "0123456789abcdef0123456789abcdef";
        headers.put("x-akto-installer-usage_id", Collections.singletonList(key));
        Map<String, String> tags = Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT);
        AgentQueryRecord stop = AgentQueryRecord.fromHttpResponseParams(response, tags,
                Collections.emptyMap()).withPayloads(null, null, null);
        assertEquals("claude-stop:" + key, stop.getDocId());
        assertEquals("HOOK", stop.getUsageKind());
        // The usage goes to cyborg as the hook sent it; nothing is parsed or priced here.
        headers.put("x-claude-hook", Collections.singletonList("TranscriptUsage"));
        String calls = "{\"calls\":[{\"callId\":\"a\",\"model\":\"claude-haiku-5-5\",\"inputTokens\":2,\"outputTokens\":4}]}";
        response.setPayload(calls);
        AgentQueryRecord usage = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals("claude-usage:" + key, usage.getDocId());
        assertEquals(calls, usage.getResponsePayload());
        assertEquals("session-1", wireRecord.get("sessionIdentifier").getAsString());
        assertEquals("turn-1", wireRecord.get("traceId").getAsString());
        assertEquals("claude-sonnet-test", storedBody.getString("model"));
        assertEquals("claude-haiku-test", storedBody.getJSONArray("models").getString(1));
    }

    @Test
    void everyClaudeCliServiceIdGetsTheUsageDocId() {
        String key = "0123456789abcdef0123456789abcdef";
        assertEquals("claude-stop:" + key, stopRecord("claudecli", key, null).getDocId());
        assertEquals("claude-stop:" + key, stopRecord("claude-cli", key, null).getDocId());

        AgentQueryRecord withOrg = stopRecord("claude-cli", key, "org-1");
        assertEquals("claude-cli-org-1", withOrg.getServiceId());
        assertEquals("claude-stop:" + key, withOrg.getDocId());

        org.junit.jupiter.api.Assertions.assertNull(stopRecord("claude-desktop", key, null).getDocId());
        org.junit.jupiter.api.Assertions.assertNull(stopRecord("codexcli", key, null).getDocId());
    }

    private static AgentQueryRecord stopRecord(String client, String usageId, String orgId) {
        HttpRequestParams request = new HttpRequestParams();
        request.setUrl("/v1/messages");
        request.setPayload("{\"body\":\"Question\"}");
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("host", Collections.singletonList("device.ai-agent." + client));
        headers.put("x-claude-hook", Collections.singletonList("Stop"));
        headers.put("x-akto-installer-usage_id", Collections.singletonList(usageId));
        request.setHeaders(headers);
        HttpResponseParams response = new HttpResponseParams();
        response.setRequestParams(request);
        response.setPayload("{\"body\":\"Answer\"}");
        ClaudeDesktopInfo login = new ClaudeDesktopInfo();
        login.setOrganizationUuid(orgId);
        return AgentQueryRecord.fromHttpResponseParams(response,
                Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT),
                Collections.emptyMap(),
                Collections.singletonMap("device", Collections.singletonMap("claude-cli-user", login)));
    }

    @Test
    void promptRowCarriesTheSessionModelFromTheInstallerHeader() throws Exception {
        HttpRequestParams request = new HttpRequestParams();
        request.setUrl("/v1/messages");
        request.setPayload("{\"body\":\"Question\"}");
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("host", Collections.singletonList("device.ai-agent.claudecli"));
        headers.put("x-claude-hook", Collections.singletonList("UserPromptSubmit"));
        headers.put(Constants.AI_AGENT_HEADER_INSTALLER_SESSION_ID, Collections.singletonList("session-1"));
        headers.put("x-akto-installer-model", Collections.singletonList("claude-sonnet-5-5"));
        request.setHeaders(headers);
        HttpResponseParams response = new HttpResponseParams();
        response.setRequestParams(request);
        response.setPayload("{}");
        Map<String, String> tags = Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT);

        AgentQueryRecord prompt = AgentQueryRecord.fromHttpResponseParams(response, tags, Collections.emptyMap());
        assertEquals("claude-sonnet-5-5", prompt.getSessionModel());
        assertEquals("{}", prompt.getResponsePayload());

        // Other traffic is counted as a plain model call, and the installer header means nothing there.
        headers.remove(Constants.AI_AGENT_HEADER_INSTALLER_SESSION_ID); // this session was just seen as a hook's
        AgentQueryRecord proxy = AgentQueryRecord.fromHttpResponseParams(response,
                Collections.singletonMap(Constants.AI_AGENT_TAG_SOURCE, "OTHER"), Collections.emptyMap());
        assertEquals("PROXY", proxy.getUsageKind());
        org.junit.jupiter.api.Assertions.assertNull(proxy.getSessionModel());
    }
}
