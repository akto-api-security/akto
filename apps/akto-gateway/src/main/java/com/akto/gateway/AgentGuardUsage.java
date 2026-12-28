package com.akto.gateway;

import okhttp3.Headers;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToLongFunction;

/** Per-proxy-call totals, kept separate from the verdict and ingested traffic. */
public final class AgentGuardUsage {
    private static final String REQUEST = "requestValidation";
    private static final String RESPONSE = "responseValidation";
    private final Map<String, Map<String, Long>> validations = new LinkedHashMap<>();
    private Long receivedTokens;
    private long inputTokens;
    private long outputTokens;
    private long calls;
    private long covered;
    private boolean reported;
    private boolean received;
    private boolean unknownCalls;

    private static Long count(Headers headers, String name) {
        String value = headers.get(name);
        if (value == null) return null;
        try {
            long count = Long.parseLong(value);
            // At most two validations per proxy call. Leave room for their combined token total.
            return count >= 0 && count <= Long.MAX_VALUE / 4 ? count : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    void add(Headers headers) {
        received = true;
        Long input = count(headers, "X-Akto-Input-Tokens");
        Long output = count(headers, "X-Akto-Output-Tokens");
        Long attempts = count(headers, "X-Akto-Model-Calls");
        Long withUsage = count(headers, "X-Akto-Model-Calls-With-Usage");
        boolean validTokens = input != null && output != null;
        if (validTokens) {
            inputTokens += input;
            outputTokens += output;
            reported = true;
        }
        if (attempts == null || withUsage == null || withUsage > attempts) {
            unknownCalls = true;
        } else {
            calls += attempts;
            if (validTokens) covered += withUsage;
        }
    }

    void markUnavailable() {
        unknownCalls = true;
    }

    void recordValidation(boolean response, AgentGuardUsage side) {
        validations.put(response ? RESPONSE : REQUEST, side.totals());
        inputTokens += side.inputTokens;
        outputTokens += side.outputTokens;
        calls += side.calls;
        covered += side.covered;
        reported |= side.reported;
        received |= side.received;
        unknownCalls |= side.unknownCalls;
    }

    /** Count each incoming body once, even when multiple scanners share it. */
    public void countReceivedTokens(String request, String response, ToLongFunction<String> counter) {
        if (validations.isEmpty()) return;
        long total = 0;
        for (Map.Entry<String, Map<String, Long>> validation : validations.entrySet()) {
            String payload = REQUEST.equals(validation.getKey()) ? request : response;
            long tokens = payload == null || payload.isEmpty() ? 0 : counter.applyAsLong(payload);
            validation.getValue().put("dataIngestionTokens", tokens);
            total += tokens;
        }
        receivedTokens = total;
    }

    public void addToResponse(Map<String, Object> response, long latencyMs) {
        response.put("latencyMs", latencyMs);
        response.put("metrics", metrics());
    }

    Map<String, Object> metrics() {
        Map<String, Object> metrics = new LinkedHashMap<>(totals());
        if (receivedTokens != null) metrics.put("dataIngestionTotalTokens", receivedTokens);
        metrics.putAll(validations);
        return metrics;
    }

    private Map<String, Long> totals() {
        Map<String, Long> metrics = new LinkedHashMap<>();
        if (reported || (received && !unknownCalls && calls == 0)) {
            metrics.put("agentGuardInputTokens", inputTokens);
            metrics.put("agentGuardOutputTokens", outputTokens);
            metrics.put("agentGuardTotalTokens", inputTokens + outputTokens);
        }
        if (received && !unknownCalls) {
            metrics.put("modelCallsWithUsage", covered);
        }
        return metrics;
    }

    public String logSuffix() {
        StringBuilder suffix = new StringBuilder();
        metrics().forEach((key, value) -> suffix.append(", ").append(key).append(": ").append(value));
        return suffix.toString();
    }
}
