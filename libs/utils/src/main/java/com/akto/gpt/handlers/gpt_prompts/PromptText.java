package com.akto.gpt.handlers.gpt_prompts;

/** Small text helpers shared by prompt handlers that build prompts from, and parse, free text. */
public final class PromptText {

    private PromptText() {}

    /** Null-safe: null becomes the empty string. */
    public static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Collapses all whitespace (including newlines) to single spaces and trims. */
    public static String oneLine(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }
}
