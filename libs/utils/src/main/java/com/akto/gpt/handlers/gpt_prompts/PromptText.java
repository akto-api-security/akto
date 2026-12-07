package com.akto.gpt.handlers.gpt_prompts;

/** Small text helpers shared by prompt handlers that build prompts from, and parse, free text. */
final class PromptText {

    private PromptText() {}

    static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Collapses all whitespace (including newlines) to single spaces and trims. */
    static String oneLine(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }
}
