package com.akto.utils;

import java.util.regex.Pattern;

/**
 * Harness context that coding agents inline into a user turn (e.g. Claude Code's
 * {@code <system-reminder>} blocks carrying CLAUDE.md, memory and background-task notices).
 * It is the agent's own text, not the user's, and its "you MUST / OVERRIDE" wording trips
 * prompt-injection policies, so it is left out of what the guardrails judge.
 */
public final class HarnessContext {

    private static final Pattern BLOCK = Pattern.compile("<system-reminder>.*?</system-reminder>",
        Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private HarnessContext() {}

    /** The text with every harness block replaced by a space, trimmed. */
    public static String strip(CharSequence text) {
        return BLOCK.matcher(text).replaceAll(" ").trim();
    }
}
