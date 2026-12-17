package com.akto.utils.threat_detection;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

public class AgentDetailTimingTest {
    @Test
    public void correlatesCallsButDoesNotShareMutableStateWithWorkers() {
        List<String> logs = new ArrayList<>();
        String first;
        try (AgentDetailTiming ignored = AgentDetailTiming.dashboard(logs::add)) {
            first = AgentDetailTiming.nextCall();
            assertEquals(first.replace("/1", "/2"), AgentDetailTiming.nextCall());
            assertEquals("", CompletableFuture.supplyAsync(AgentDetailTiming::traceSuffix).join());
            AgentDetailTiming.field("collectionId", 42);
            assertEquals("ok", AgentDetailTiming.section("data", () -> {
                AgentDetailTiming.mark("decode");
                return "ok";
            }));
        }
        try (AgentDetailTiming ignored = AgentDetailTiming.backend(first, logs::add)) {
            AgentDetailTiming.field("rows", 3);
        }
        assertEquals(2, logs.size());
        assertTrue(logs.get(0).contains("service=dashboard trace=" + first.split("/")[0]));
        assertTrue(logs.get(0).contains("collectionId=42"));
        assertTrue(logs.get(0).contains("decodeMs="));
        assertTrue(logs.get(0).contains("dataTotalMs="));
        assertTrue(logs.get(1).contains("service=threat trace=" + first + " rows=3"));
        assertFalse(logs.get(1).contains("collectionId"));
        assertNull(AgentDetailTiming.nextCall());
    }

    @Test
    public void reportsFailuresAndClearsScopeWithoutLoggingExceptionText() {
        List<String> logs = new ArrayList<>();
        RuntimeException failure = new RuntimeException("private");
        try (AgentDetailTiming ignored = AgentDetailTiming.dashboard(logs::add)) {
            AgentDetailTiming.section("tools", () -> { throw failure; });
            fail();
        } catch (RuntimeException e) {
            assertSame(failure, e);
        }
        assertEquals(1, logs.size());
        assertTrue(logs.get(0).contains("failedSection=tools"));
        assertTrue(logs.get(0).contains("totalMs="));
        assertFalse(logs.get(0).contains("private"));
        assertEquals("", AgentDetailTiming.traceSuffix());
    }

    @Test
    public void ignoresUnrelatedTrafficAndMalformedHeaders() {
        List<String> logs = new ArrayList<>();
        assertNull(AgentDetailTiming.backend(null, logs::add));
        assertNull(AgentDetailTiming.backend("bad\nheader", logs::add));
        assertNull(AgentDetailTiming.nextCall());
        assertEquals("value", AgentDetailTiming.section("test", () -> "value"));
        assertTrue(logs.isEmpty());
    }
}
