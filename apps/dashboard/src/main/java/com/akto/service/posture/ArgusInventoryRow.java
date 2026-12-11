package com.akto.service.posture;

import com.akto.dto.ApiCollectionStats.Tab;
import com.akto.dto.traffic.CollectionTags;
import lombok.Builder;
import lombok.Getter;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** One agent, MCP server or LLM host on the inventory page: plain facts, each set once in ArgusInventorySource, and the filter rules over them. */
@Getter
@Builder
public class ArgusInventoryRow {

    public static final String AT_RISK = "atRisk";
    public static final String ATTENTION = "attention";
    public static final String HEALTHY = "healthy";
    public static final List<String> LAST_USED = Arrays.asList("today", "w", "m", "q", "old", "never");
    public static final List<String> QUADRANTS = Arrays.asList("hiA", "hiD", "loA", "loD");

    public static final String NO_ACCESS_TYPE = "No Access Type";
    private static final int TAG_PART_MAX = 50;
    private static final int DAY_SECONDS = 86400;
    private static final int WEEK_DAYS = 7;
    private static final int PRIVILEGED_REASON_AT = 3;

    private final int id;
    private final String name;
    // AI Agent, MCP Server, ...
    private final String type;
    // The collection's source tag, or Other.
    private final String platform;
    // The collection's start time.
    private final int createdTs;
    // Last traffic in api_info; 0 when none was ever recorded.
    private final int seenTs;
    // The collection's team tags.
    private final List<String> teams;
    // The posture cron's score, 0 to 100.
    private final int risk;
    // How many guardrail policies cover it.
    private final int policies;
    // Tool endpoints in api_info, and how many of them have a capability other than SAFE.
    private final int tools;
    private final int privileged;
    private final List<String> toolNames;
    private final Set<String> privilegedToolNames;

    // Public and unauthenticated: the accessAuth sub-score is 100.
    private final boolean exposed;
    // Can delete data, write to critical systems or read credentials: the overprivilegedTools sub-score is 70 or more.
    private final boolean dangerous;
    // Tagged malicious-mcp-server.
    private final boolean malicious;
    // Sensitive data was seen in its traffic.
    private final boolean sensitive;
    // Nobody approved or rejected it, and it is not on the allowlist (the Overview's rule).
    private final boolean unreviewed;
    // An unreviewed agent that has sensitive data, was only ever observed, or is a personal account (the Overview's rule).
    private final boolean shadow;
    // Older than 30 days, with no traffic for 30 days.
    private final boolean dormant;
    // The collection's description, testing scope and access type: what the old Collections page showed.
    @Builder.Default
    private final String description = "";
    private final boolean outOfTestingScope;
    @Builder.Default
    private final String tab = "";
    private final boolean agentPage;
    @Builder.Default
    private final String accessType = "";
    // Every tag on the collection, as key and value.
    @Builder.Default
    private final List<CollectionTags> tags = Collections.emptyList();
    // Sensitive data types seen in its traffic.
    @Builder.Default
    private final List<String> sensitiveTypes = Collections.emptyList();
    // Open red-team issues by severity.
    @Builder.Default
    private final Map<String, Integer> issues = Collections.emptyMap();
    // Endpoints in api_info and how many were tested in the last 30 days; coverageKnown is false when that count could not be read.
    private final int endpoints;
    private final int testedEndpoints;
    private final boolean coverageKnown;
    // When one of its endpoints was last tested; 0 when never.
    private final int lastTestedTs;
    // Created in the last 7 days.
    private final boolean newThisWeek;
    // Only ever seen outside the gateway, never inline.
    private final boolean observedOnly;
    // Calls come from a personal account.
    private final boolean personal;
    // Endpoints or tools discovered in the last 7 days, and tools newly classified as privileged in the same days.
    private final int newTools;
    private final int newPrivilegedTools;

    public boolean isHigh() {
        return risk >= ArgusPostureUtils.SEVERITY_HIGH_AT;
    }

    /** A high score is at risk, the same rule as the Posture page's High-Risk Agents; any other warning sign needs attention; the rest is healthy. */
    public String posture() {
        if (isHigh()) return AT_RISK;
        boolean warning = dormant || exposed || dangerous || shadow || malicious || policies == 0;
        return warning ? ATTENTION : HEALTHY;
    }

    /** Whether the row has the flag the page asks for; every flag is one rule over the facts above, and an unknown flag matches nothing. */
    public boolean matchesFlag(String flag) {
        switch (flag) {
            case AT_RISK: return AT_RISK.equals(posture());
            case ATTENTION: return ATTENTION.equals(posture());
            case HEALTHY: return HEALTHY.equals(posture());
            case "high": return isHigh();
            case "noPolicy": return policies == 0;
            case "noTeam": return teams.isEmpty();
            case "dormant": return dormant;
            case "new": return newThisWeek;
            case "unreviewed": return unreviewed;
            case "sensitive": return sensitive;
            case "shadow": return shadow;
            case "exposed": return exposed;
            case "dangerous": return dangerous;
            case "malicious": return malicious;
            case "privileged": return privileged > 0;
            case "comboExposed": return exposed && dangerous;
            case "comboShadow": return shadow && sensitive;
            case "comboUnreviewed": return unreviewed && privileged > 0;
            case "comboDormant": return dormant && privileged > 0;
            // The to-do chips: a to-do's rule narrowed by one more fact.
            case "shadowObserved": return shadow && observedOnly;
            case "shadowPersonal": return shadow && personal;
            case "exposedUnreviewed": return exposed && unreviewed;
            case "noPolicyNew": return policies == 0 && newThisWeek;
            // The Changes since last week counts, listed by the assets that gained them.
            case "newTools": return newTools > 0;
            case "newPrivilegedTools": return newPrivilegedTools > 0;
            default: return false;
        }
    }

    /** Risk against activity: high or lower risk, active or dormant. */
    public String quadrant() {
        return (isHigh() ? "hi" : "lo") + (dormant ? "D" : "A");
    }

    /** How long ago it last had traffic: today, w (1-7 days), m (8-30), q (31-90), old or never. */
    public String lastUsed(int now) {
        if (seenTs == 0) return "never";
        int days = (now - seenTs) / DAY_SECONDS;
        if (days < 1) return "today";
        if (days <= WEEK_DAYS) return "w";
        if (days <= 30) return "m";
        if (days <= 90) return "q";
        return "old";
    }

    /** Whole weeks since it was created. */
    public int weeksAgo(int now) {
        return ((now - createdTs) / DAY_SECONDS) / WEEK_DAYS;
    }

    /** The most telling reason to look at it, or an empty string. */
    public String reason(int now) {
        if (malicious) return "Flagged as malicious";
        if (exposed) return "Reachable from the internet with no authentication";
        if (shadow) return "Unreviewed, with risk signals";
        if (dangerous) return "Tools can delete data or read credentials";
        if (policies == 0) return "No guardrail policy";
        if (dormant) return seenTs == 0 ? "No traffic recorded" : "No traffic for " + (now - seenTs) / DAY_SECONDS + " days";
        if (privileged >= PRIVILEGED_REASON_AT) return privileged + " privileged tools";
        return unreviewed ? "Not reviewed yet" : "";
    }

    /** Total components: every endpoint of the collection, or its tool endpoints when the endpoint count could not be read. */
    public int components() {
        return Math.max(endpoints, tools);
    }

    /** Its tags as the table shows them: key=value, the environment keys as env, each part cut at 50 characters. */
    public List<String> tagLabels() {
        List<String> labels = new java.util.ArrayList<>();
        for (CollectionTags tag : tags) {
            String key = cut(envKey(tag.getKeyName()));
            labels.add(key + "=" + cut(tag.getValue()));
        }
        return labels;
    }

    /** One number that orders rows by their open issues: critical first, then high, medium and low. */
    public long issueScore() {
        return issues.getOrDefault("CRITICAL", 0) * 1_000_000_000L + issues.getOrDefault("HIGH", 0) * 1_000_000L
                + issues.getOrDefault("MEDIUM", 0) * 1_000L + issues.getOrDefault("LOW", 0);
    }

    /** The access type, or the label the Collections page used when there is none. */
    public String accessTypeLabel() {
        return accessType == null || accessType.isEmpty() ? NO_ACCESS_TYPE : accessType;
    }

    /** none (0%), low (1 to 49%), high (50 to 99%), full (100%), or unknown when the count could not be read. */
    public String coverageBand() {
        if (!coverageKnown) return "unknown";
        int coverage = coverage();
        if (coverage == 0) return "none";
        return coverage < 50 ? "low" : coverage < 100 ? "high" : "full";
    }

    /** never, week (up to 7 days ago), month (up to 30 days) or older. */
    public String testedBand(int now) {
        if (lastTestedTs == 0) return "never";
        int days = (now - lastTestedTs) / DAY_SECONDS;
        return days <= WEEK_DAYS ? "week" : days <= 30 ? "month" : "older";
    }

    private static String envKey(String key) {
        return key == null ? "" : key.replaceFirst("^(userSetEnvType|envType)", "env");
    }

    private static String cut(String text) {
        return text == null ? "" : text.length() > TAG_PART_MAX ? text.substring(0, TAG_PART_MAX) : text;
    }

    /** The share of its endpoints tested in the last 30 days, capped at 100. */
    public int coverage() {
        return endpoints == 0 ? 0 : Math.min(100, (int) Math.ceil(testedEndpoints * 100.0 / endpoints));
    }

    /** Whether the lower-cased text is in the name, platform, type, description, a tag, a team, a tool name, a sensitive type or the access type. */
    public boolean matchesText(String lowerText) {
        StringBuilder tagText = new StringBuilder();
        for (CollectionTags tag : tags) tagText.append(' ').append(tag.getKeyName()).append('=').append(tag.getValue());
        String searchable = name + " " + platform + " " + type + " " + description + tagText + " " + String.join(" ", teams) + " " + String.join(" ", toolNames)
                + " " + String.join(" ", sensitiveTypes) + " " + accessType;
        return searchable.toLowerCase(Locale.ROOT).contains(lowerText);
    }

    public boolean isActiveAgent() {
        return agentPage && !Tab.DEACTIVATED.name().equals(tab);
    }
}
