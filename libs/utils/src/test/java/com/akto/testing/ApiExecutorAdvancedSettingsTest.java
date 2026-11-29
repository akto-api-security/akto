package com.akto.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.akto.dto.CollectionConditions.ConditionsType;
import com.akto.dto.CollectionConditions.TestConfigsAdvancedSettings;
import com.akto.dto.OriginalHttpRequest;
import com.akto.dto.testing.TestingRunConfig;

/** applyAdvancedSettings: what smart testing receives gets the run's advanced settings, as a normal test request does. */
public class ApiExecutorAdvancedSettingsTest {

    private static final String URL = "https://api.example.com/api/items";

    private static OriginalHttpRequest request() {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("authorization", Collections.singletonList("Bearer t"));
        return new OriginalHttpRequest(URL, "", "GET", "", headers, "HTTP/1.1");
    }

    private static TestingRunConfig withAddHeader(String key, String value) {
        TestingRunConfig config = new TestingRunConfig();
        ConditionsType condition = new ConditionsType(key, value, new HashSet<>(Collections.singletonList(URL)));
        config.setConfigsAdvancedSettings(Collections.singletonList(
                new TestConfigsAdvancedSettings("ADD_HEADER", Collections.singletonList(condition))));
        return config;
    }

    @Test
    public void nullRequestOrConfigIsANoOp() {
        ApiExecutor.applyAdvancedSettings(null, withAddHeader("host", "example.com"));
        OriginalHttpRequest request = request();
        ApiExecutor.applyAdvancedSettings(request, null);
        assertEquals(1, request.getHeaders().size());
    }

    @Test
    public void runWithoutAdvancedSettingsLeavesTheRequestUnchanged() {
        OriginalHttpRequest request = request();
        ApiExecutor.applyAdvancedSettings(request, new TestingRunConfig());
        assertEquals(1, request.getHeaders().size());
        assertFalse(request.getHeaders().containsKey("x-added"));
    }

    @Test
    public void addHeaderSettingIsApplied() {
        OriginalHttpRequest request = request();
        ApiExecutor.applyAdvancedSettings(request, withAddHeader("x-added", "yes"));
        assertTrue(request.getHeaders().containsKey("x-added"));
        assertEquals("yes", request.getHeaders().get("x-added").get(0));
        assertEquals("Bearer t", request.getHeaders().get("authorization").get(0));
    }
}
