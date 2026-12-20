package com.akto.action;

import com.mongodb.BasicDBObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class HttpProxyActionDatadogModeTest {

    /** Datadog traces are imported after the fact, so they are tagged observe and can never be blocked inline. */
    @Test
    public void datadogImportsAreTaggedObserveNotInline() {
        String tag = HttpProxyAction.withGuardrailMode("{\"source\":\"DATADOG\"}", "datadog");
        assertEquals("observe", BasicDBObject.parse(tag).getString("mode"));
    }

    @Test
    public void unlistedConnectorsStayInline() {
        String tag = HttpProxyAction.withGuardrailMode("{\"source\":\"X\"}", "some-new-connector");
        assertEquals("inline", BasicDBObject.parse(tag).getString("mode"));
    }
}
