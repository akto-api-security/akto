package com.akto.action;

import com.mongodb.BasicDBObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HttpProxyActionShellToolTest {

    private static String toolsCall(String name) {
        return "{\"jsonrpc\":\"2.0\",\"id\":\"toolu_1\",\"method\":\"tools/call\",\"params\":{\"name\":\"" + name
            + "\",\"arguments\":{\"command\":\"grep -rn api_key .\"}}}";
    }

    @Test
    public void complianceShellCallSkipsPromptInjection() {
        String meta = HttpProxyAction.withShellToolFlag("claude", toolsCall("bash"), null);
        assertEquals(Boolean.TRUE, BasicDBObject.parse(meta).get("skip_prompt_injection"));
    }

    @Test
    public void existingMetadataIsKept() {
        BasicDBObject meta = BasicDBObject.parse(HttpProxyAction.withShellToolFlag("claude", toolsCall("bash"), "{\"a\":1}"));
        assertEquals(1, meta.getInt("a"));
        assertTrue(meta.getBoolean("skip_prompt_injection"));
    }

    @Test
    public void otherToolsConnectorsAndPayloadsAreUntouched() {
        assertNull(HttpProxyAction.withShellToolFlag("claude", toolsCall("outlook_email_search"), null));
        assertNull(HttpProxyAction.withShellToolFlag("claude", toolsCall("javascript_tool"), null));
        assertNull(HttpProxyAction.withShellToolFlag("cursor", toolsCall("bash"), null));
        assertNull(HttpProxyAction.withShellToolFlag("claude", "{\"role\":\"user\",\"text\":\"run bash\"}", null));
        assertNull(HttpProxyAction.withShellToolFlag("claude", "not json", null));
        assertEquals("not json", HttpProxyAction.withShellToolFlag("claude", toolsCall("bash"), "not json"));
    }
}
