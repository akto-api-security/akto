package com.akto.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** A reviewed list of AI apps, matched on the installed app's name, its macOS bundle id or its npm package; for the apps that have one it also records the exact identity they have in NVD and OSV. */
public final class AiAppCatalog {

    // one product family: the names it is installed under, the bundle id prefixes and the npm package prefixes it ships as
    private static final class Entry {
        final List<String> names;
        final List<String> bundlePrefixes;
        final List<String> npmPrefixes;

        Entry(List<String> names, List<String> bundlePrefixes, List<String> npmPrefixes) {
            this.names = names;
            this.bundlePrefixes = bundlePrefixes;
            this.npmPrefixes = npmPrefixes;
        }
    }

    private static final List<Entry> ENTRIES = new ArrayList<>();

    private static void add(String[] names, String[] bundlePrefixes, String[] npmPrefixes) {
        ENTRIES.add(new Entry(Arrays.asList(names), Arrays.asList(bundlePrefixes), Arrays.asList(npmPrefixes)));
    }

    private static final String[] NONE = {};

    static {
        add(new String[]{"claude", "claude code", "claude desktop", "claude cowork"}, new String[]{"com.anthropic."}, new String[]{"@anthropic-ai/"});
        add(new String[]{"chatgpt", "codex", "openai codex", "sora"}, new String[]{"com.openai."}, new String[]{"@openai/"});
        add(new String[]{"cursor"}, new String[]{"com.todesktop.230313mzl4w4u92", "com.cursor."}, NONE);
        add(new String[]{"windsurf", "devin", "codeium"}, new String[]{"com.exafunction.", "com.codeium."}, NONE);
        add(new String[]{"antigravity", "antigravity ide"}, new String[]{"com.google.antigravity"}, NONE);
        add(new String[]{"gemini", "gemini cli"}, NONE, new String[]{"@google/gemini-cli"});
        add(new String[]{"copilot", "github copilot", "microsoft copilot", "microsoft 365 copilot"}, new String[]{"com.microsoft.m365copilot"}, new String[]{"@github/copilot"});
        add(new String[]{"perplexity", "comet"}, new String[]{"ai.perplexity."}, NONE);
        add(new String[]{"kiro", "kiro cli", "kiro ide"}, new String[]{"dev.kiro.", "com.amazon.codewhisperer"}, NONE);
        add(new String[]{"grok", "grok bot"}, NONE, NONE);
        add(new String[]{"ollama", "lm studio", "gpt4all", "jan", "msty", "anythingllm", "open webui", "llamafile", "koboldcpp"},
                new String[]{"ai.elementlabs.lmstudio", "com.electron.ollama", "ai.ollama."}, NONE);
        add(new String[]{"le chat", "mistral", "mistral vibe"}, NONE, NONE);
        add(new String[]{"cline", "roo code", "aider", "tabnine", "cody", "amazon q", "qodo", "trae", "zencoder", "opencode"},
                NONE, new String[]{"@sourcegraph/", "opencode-ai", "@qwen-code/", "@continuedev/"});
    }

    // what an app is called in the public vulnerability databases, so it is looked up by that and not by a guess from its name; every one was checked against NVD or OSV
    private static final class Identity {
        final String[] nvd; // {vendor, product} of the NVD CPE, or null
        final String[] osv; // {ecosystem, package} OSV publishes it under, or null

        Identity(String[] nvd, String[] osv) {
            this.nvd = nvd;
            this.osv = osv;
        }
    }

    private static final Map<String, Identity> IDENTITIES = new LinkedHashMap<>();

    // nvd is "vendor:product", osv is "ecosystem:package"; either may be null
    private static void identify(String name, String nvd, String osv) {
        IDENTITIES.put(name, new Identity(nvd == null ? null : nvd.split(":", 2), osv == null ? null : osv.split(":", 2)));
    }

    static {
        identify("claude code", "anthropic:claude_code", "npm:@anthropic-ai/claude-code");
        identify("claude", "anthropic:claude_desktop", null);
        identify("claude desktop", "anthropic:claude_desktop", null);
        identify("chatgpt", "openai:chatgpt", null);
        identify("codex", null, "npm:@openai/codex");
        identify("openai codex", null, "npm:@openai/codex");
        identify("cursor", "anysphere:cursor", null);
        identify("gemini cli", null, "npm:@google/gemini-cli");
        identify("github copilot", "microsoft:github_copilot", null);
        identify("ollama", "ollama:ollama", "Go:github.com/ollama/ollama");
        identify("open webui", "openwebui:open_webui", "PyPI:open-webui");
        identify("cline", "cline:cline", "npm:cline");
        identify("aider", null, "PyPI:aider-chat");
        identify("opencode", null, "npm:opencode-ai");
    }

    // bracketed qualifiers such as "(64-bit)" and locale suffixes are not part of what the app is
    private static final Pattern NOISE = Pattern.compile("[\\(\\[][^\\)\\]]*[\\)\\]]|-\\s*[a-z]{2}-[a-z]{2}\\s*$", Pattern.CASE_INSENSITIVE);

    private AiAppCatalog() {}

    /** The key an app is cached under: lower case, without bracketed qualifiers, single spaced. */
    public static String normalizeName(String name) {
        if (name == null) return "";
        String cleaned = NOISE.matcher(name).replaceAll(" ").trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return cleaned.isEmpty() ? name.trim().toLowerCase(Locale.ROOT) : cleaned;
    }

    /** The NVD {vendor, product} of an app the list knows, or null when it does not. */
    public static String[] nvdProductOf(String name) {
        Identity identity = identityOf(name);
        return identity == null ? null : identity.nvd;
    }

    /** The OSV {ecosystem, package} of an app the list knows to be a package, or null when it is not. */
    public static String[] osvPackageOf(String name) {
        Identity identity = identityOf(name);
        return identity == null ? null : identity.osv;
    }

    // the longest listed name that is the app's name, or that it starts with followed by a space, so "Claude Code URL Handler" is Claude Code and not Claude
    private static Identity identityOf(String name) {
        String normalized = normalizeName(name);
        String bestName = null;
        for (String listed : IDENTITIES.keySet()) {
            if ((normalized.equals(listed) || normalized.startsWith(listed + " ")) && (bestName == null || listed.length() > bestName.length())) {
                bestName = listed;
            }
        }
        return bestName == null ? null : IDENTITIES.get(bestName);
    }

    /** True when the app is on the list. A name matches when it is, or starts with, a listed name followed by a space, so "Claude Code URL Handler" matches "claude code". */
    public static boolean isKnownAiApp(String name, String bundleId) {
        String normalized = normalizeName(name);
        String bundle = bundleId == null ? "" : bundleId.trim().toLowerCase(Locale.ROOT);
        for (Entry entry : ENTRIES) {
            for (String prefix : entry.bundlePrefixes) {
                if (!bundle.isEmpty() && bundle.startsWith(prefix)) return true;
            }
            for (String prefix : entry.npmPrefixes) {
                if (normalized.startsWith(prefix)) return true;
            }
            for (String listed : entry.names) {
                if (normalized.equals(listed) || normalized.startsWith(listed + " ")) return true;
            }
        }
        return false;
    }
}
