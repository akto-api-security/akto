package com.akto.hybrid_parsers;

import com.akto.dto.HttpRequestParams;
import com.akto.dto.HttpResponseParams;
import com.akto.util.Constants;
import com.akto.utils.elasticsearch.AgentQueryRecord;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CursorResponseModelTest {
    @Test
    void responseOnlyEventIsStoredWhenItCarriesAModel() {
        assertTrue(hasModel("cursor", "afterAgentResponse", "{\"body\":\"Reply\",\"model\":\"cursor-model\"}"));
        assertFalse(hasModel("cursor", "afterAgentResponse", "{\"body\":\"Reply\"}"));
        assertFalse(hasModel("cursor", "afterAgentResponse", "{\"model\":\" \"}"));
        assertFalse(hasModel("cursor", "afterMCPExecution", "{\"model\":\"cursor-model\"}"));
        assertFalse(hasModel("other", "afterAgentResponse", "{\"model\":\"cursor-model\"}"));
    }

    private boolean hasModel(String connector, String hook, String payload) {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("host", Collections.singletonList("device.ai-agent.cursor"));
        headers.put("x-cursor-hook", Collections.singletonList(hook));
        HttpRequestParams request = new HttpRequestParams();
        request.setHeaders(headers);
        request.setPayload("{}");
        HttpResponseParams params = new HttpResponseParams();
        params.setRequestParams(request);
        params.setPayload(payload);
        Map<String, String> tags = new HashMap<>();
        tags.put(Constants.AI_AGENT_TAG_SOURCE, Constants.AI_AGENT_SOURCE_ENDPOINT);
        tags.put(Constants.AI_AGENT_APP_NAME, connector);
        AgentQueryRecord record = AgentQueryRecord.fromHttpResponseParams(params, tags, Collections.emptyMap());
        return HttpCallParser.hasCursorResponseModel(record, params, tags);
    }
}
