package com.akto.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The type of a guardrail event (Tool, Skill, Resource, Prompt, Config), derived from the endpoint the event happened on.
 * This is the one definition on the Java side: the threat backend's agenticTypes filter and its count by type, and the
 * dashboard's counts for users limited to their own agents, all read these rules. The Violations table's Type column derives
 * the same type in the browser (violationsData.js deriveAgenticType), so a change here must be made there too; the test
 * fixtures in AgenticEventTypeTest are the shared examples.
 */
public final class AgenticEventType {

    public static final String TOOL = "Tool";
    public static final String SKILL = "Skill";
    public static final String RESOURCE = "Resource";
    public static final String PROMPT = "Prompt";
    public static final String CONFIG = "Config";

    /** Every type an event can have. */
    public static final List<String> ALL = Collections.unmodifiableList(java.util.Arrays.asList(TOOL, SKILL, RESOURCE, PROMPT, CONFIG));

    /** One rule: an event whose endpoint contains any of the keywords (case-insensitive) has this type. */
    public static final class Rule {
        public final String type;
        public final List<String> keywords;

        Rule(String type, String... keywords) {
            this.type = type;
            this.keywords = Collections.unmodifiableList(java.util.Arrays.asList(keywords));
        }

        /** The rule as one regex alternation, for a database filter ("config|setting"). */
        public String regex() {
            return String.join("|", keywords);
        }
    }

    /** In precedence order: the first rule that matches decides the type. An endpoint matching none is a Prompt. */
    public static final List<Rule> RULES = Collections.unmodifiableList(new ArrayList<>(java.util.Arrays.asList(
            new Rule(TOOL, "tool"),
            new Rule(SKILL, "skill"),
            new Rule(RESOURCE, "resource"),
            new Rule(PROMPT, "prompt"),
            new Rule(CONFIG, "config", "setting"),
            new Rule(TOOL, "mcp", "server"),
            new Rule(PROMPT, "message", "completion", "chat"))));

    private AgenticEventType() {}

    /** The type of an event on this endpoint. */
    public static String of(String endpoint) {
        if (endpoint == null || endpoint.isEmpty()) return PROMPT;
        String lower = endpoint.toLowerCase(Locale.ROOT);
        for (Rule rule : RULES) {
            for (String keyword : rule.keywords) {
                if (lower.contains(keyword)) return rule.type;
            }
        }
        return PROMPT;
    }
}
