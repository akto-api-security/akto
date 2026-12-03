package com.akto.dto.testing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class AiSummaryEntry {

    public static final String PHASE = "phase";
    public static final String ATTEMPT = "attempt";
    public static final String CONTENT = "content";

    private String phase;
    private Integer attempt;
    private String content;

    public AiSummaryEntry() {
    }

    public AiSummaryEntry(String phase, Integer attempt, String content) {
        this.phase = phase;
        this.attempt = attempt;
        this.content = content;
    }

    public String getPhase() {
        return phase;
    }

    public void setPhase(String phase) {
        this.phase = phase;
    }

    public Integer getAttempt() {
        return attempt;
    }

    public void setAttempt(Integer attempt) {
        this.attempt = attempt;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }
    /** The traces as stored on TestingRunResult.aiSummaryTraces ({phase, attempt, content}); null stays null. */
    public static List<Map<String, Object>> toMaps(List<AiSummaryEntry> entries) {
        if (entries == null) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (AiSummaryEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            Map<String, Object> map = new HashMap<>();
            map.put(PHASE, entry.getPhase());
            map.put(ATTEMPT, entry.getAttempt());
            map.put(CONTENT, entry.getContent());
            out.add(map);
        }
        return out;
    }

}
