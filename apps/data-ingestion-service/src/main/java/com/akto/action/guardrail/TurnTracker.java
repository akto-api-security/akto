package com.akto.action.guardrail;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public class TurnTracker {

    private static final int MAX_SESSIONS = 10_000;

    private static class Turns {
        private volatile String current;
        private String replied;
    }

    private final Map<String, Turns> sessions = Collections.synchronizedMap(
            new LinkedHashMap<String, Turns>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Turns> eldest) {
                    return size() > MAX_SESSIONS;
                }
            });

    public static String turnId(String sessionId, int messageCount) {
        return "turn_" + UUID.nameUUIDFromBytes((sessionId + ":" + messageCount).getBytes(StandardCharsets.UTF_8));
    }

    public void startTurn(String sessionId, String turnId) {
        sessions.computeIfAbsent(sessionId, k -> new Turns()).current = turnId;
    }

    public String currentTurn(String sessionId) {
        Turns turns = sessions.get(sessionId);
        return turns == null ? null : turns.current;
    }

    public boolean firstReply(String sessionId, String turnId) {
        Turns turns = sessions.computeIfAbsent(sessionId, k -> new Turns());
        synchronized (turns) {
            if (turnId.equals(turns.replied)) {
                return false;
            }
            turns.replied = turnId;
            return true;
        }
    }
}
