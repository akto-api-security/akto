package com.akto.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A reviewed list of AI apps and nothing else: no ordinary browsers, editors or general tools, though the AI browsers (ChatGPT Atlas, Comet, Opera Neon) are listed as AI products.
 * It leads with the apps Akto's Atlas connectors cover (Claude, Cursor, Windsurf, ChatGPT and Codex, Antigravity, Kiro, Gemini CLI, GitHub Copilot, Amp, OpenCode, Hermes, Ollama),
 * then other AI assistants, AI browsers, coding agents, agent builders, meeting and voice apps and local model apps.
 * An app is matched on its name as macOS and Windows list it, on a package style name such as "claude-code", on its macOS bundle id, or on its npm package.
 * For the apps that have one it also records the exact identity they have in NVD and OSV.
 */
public final class AiAppCatalog {

    // one product family: the names it is installed under, the bundle id prefixes and the npm package prefixes it ships as
    private static final class Entry {
        // distinctive names: the app, or anything that starts with it and a space, so "Claude Code URL Handler" is Claude Code
        final List<String> names;
        // names that are also ordinary words: only the name alone or followed by a version, so "Cursor 1.2.4" is Cursor and "Cursor Pro" is not
        final List<String> genericNames;
        final List<String> bundlePrefixes;
        final List<String> npmPrefixes;

        Entry(List<String> names, List<String> genericNames, List<String> bundlePrefixes, List<String> npmPrefixes) {
            this.names = names;
            this.genericNames = genericNames;
            this.bundlePrefixes = bundlePrefixes;
            this.npmPrefixes = npmPrefixes;
        }
    }

    private static final List<Entry> ENTRIES = new ArrayList<>();

    private static void add(String[] names, String[] genericNames, String[] bundlePrefixes, String[] npmPrefixes) {
        ENTRIES.add(new Entry(Arrays.asList(names), Arrays.asList(genericNames), Arrays.asList(bundlePrefixes), Arrays.asList(npmPrefixes)));
    }

    private static final String[] NONE = {};

    static {
        // the apps Akto's Atlas connectors cover
        add(new String[]{"claude", "claude code", "claude desktop", "claude cowork"}, NONE, new String[]{"com.anthropic."}, new String[]{"@anthropic-ai/"});
        add(new String[]{"chatgpt", "codex", "openai codex"}, new String[]{"sora"}, new String[]{"com.openai."}, new String[]{"@openai/"});
        add(NONE, new String[]{"cursor"}, new String[]{"com.todesktop.230313mzl4w4u92", "com.cursor."}, NONE);
        add(new String[]{"windsurf", "codeium"}, new String[]{"devin"}, new String[]{"com.exafunction.", "com.codeium."}, NONE);
        add(new String[]{"antigravity"}, NONE, new String[]{"com.google.antigravity"}, NONE);
        add(new String[]{"gemini cli"}, new String[]{"gemini"}, NONE, new String[]{"@google/gemini-cli"});
        add(new String[]{"github copilot", "microsoft copilot", "microsoft 365 copilot"}, new String[]{"copilot"}, new String[]{"com.microsoft.m365copilot", "com.microsoft.copilot"}, new String[]{"@github/copilot"});
        add(new String[]{"kiro cli", "kiro ide", "kiro crew"}, new String[]{"kiro"}, new String[]{"dev.kiro.", "com.amazon.kiro.", "com.amazon.codewhisperer"}, NONE);
        add(new String[]{"amp code", "hermes agent", "opencode"}, NONE, NONE, new String[]{"opencode-ai", "@sourcegraph/"});
        add(new String[]{"ollama"}, NONE, new String[]{"com.electron.ollama", "ai.ollama."}, NONE);
        // other AI assistants
        add(new String[]{"perplexity"}, new String[]{"comet"}, new String[]{"ai.perplexity."}, NONE);
        add(new String[]{"grok bot"}, new String[]{"grok"}, NONE, NONE);
        add(new String[]{"le chat", "mistral vibe"}, new String[]{"mistral"}, NONE, NONE);
        add(new String[]{"deepseek", "cherry studio"}, NONE, NONE, NONE);
        // AI browsers: ChatGPT Atlas and Perplexity Comet are caught by the ChatGPT and Perplexity entries above
        add(new String[]{"opera neon"}, NONE, NONE, NONE);
        // local model apps
        add(new String[]{"lm studio", "gpt4all", "msty", "anythingllm", "open webui", "llamafile", "koboldcpp"}, NONE, new String[]{"ai.elementlabs.lmstudio"}, NONE);
        // coding agents and assistants
        add(new String[]{"cline", "aider", "tabnine", "amazon q", "qodo", "zencoder"}, new String[]{"cody"}, NONE, new String[]{"@qwen-code/", "@continuedev/"});
        // agent builders and MCP tools
        add(new String[]{"langflow"}, NONE, new String[]{"com.langflow"}, NONE);
        add(NONE, new String[]{"rivet"}, new String[]{"com.ironcladapp.rivet"}, NONE);
        add(new String[]{"mcp defender"}, NONE, new String[]{"com.mcpdefender."}, NONE);
        // AI meeting notes and voice dictation
        add(new String[]{"meetily", "wispr flow", "opensuperwhisper", "superwhisper", "macwhisper"}, new String[]{"granola"},
                new String[]{"com.meetily.", "com.electron.wispr-flow", "ru.starmel.opensuperwhisper"}, NONE);
    }

    // Not AI apps, though a name or bundle id prefix above would match them: MacPaw's apps (whose "Gemini" is a duplicate file finder) and Copilot Money (a budgeting app that is also called just "Copilot").
    private static final List<String> EXCLUDED_NAMES = Arrays.asList();
    private static final List<String> EXCLUDED_BUNDLE_PREFIXES = Arrays.asList("com.macpaw.", "com.copilot.");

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
        identify("cody", "sourcegraph:cody", null);
        identify("anythingllm", "mintplexlabs:anythingllm", null);
        identify("kiro", "kiro:kiro_ide", null);
        identify("kiro ide", "kiro:kiro_ide", null);
        identify("kiro cli", "kiro:kiro_cli", null);
        identify("aider", null, "PyPI:aider-chat");
        identify("opencode", null, "npm:opencode-ai");
        identify("langflow", "langflow:langflow", "PyPI:langflow");
        // a product of a listed family is not the family's flagship, so it is given no identity instead of taking the flagship's CVEs
        identify("chatgpt atlas", null, null);
        identify("kiro crew", null, null);
    }

    // bracketed qualifiers such as "(64-bit)" or "(User)" and locale suffixes are not part of what the app is
    private static final Pattern NOISE = Pattern.compile("[\\(\\[][^\\)\\]]*[\\)\\]]|-\\s*[a-z]{2}-[a-z]{2}\\s*$", Pattern.CASE_INSENSITIVE);
    // a file name or package extension, as Linux and download names carry it: "Cursor.AppImage", "Claude.app"
    private static final Pattern EXTENSION = Pattern.compile("\\.(app|exe|msi|dmg|pkg|deb|rpm|appimage)$");
    // a separator that is not inside a number, so "claude-code" and "lm_studio" read as words while "0.5.7" stays a version
    private static final Pattern WORD_SEPARATOR = Pattern.compile("(?<![0-9])[._\\-]+|[._\\-]+(?![0-9])");
    private static final Pattern VERSION = Pattern.compile("^(version )?v?\\d[\\w.+-]*$");

    private AiAppCatalog() {}

    /** The key an app is cached under: lower case, without bracketed qualifiers, single spaced. */
    public static String normalizeName(String name) {
        if (name == null) return "";
        String cleaned = NOISE.matcher(name).replaceAll(" ").trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return cleaned.isEmpty() ? name.trim().toLowerCase(Locale.ROOT) : cleaned;
    }

    // The name as the list is matched on: the same app is "Cursor (User)" on Windows, "Cursor" on macOS and "cursor.AppImage" on Linux, and "claude-code" or "Claude Code" by package.
    private static String matchKey(String name) {
        String key = EXTENSION.matcher(normalizeName(name)).replaceAll("");
        return WORD_SEPARATOR.matcher(key).replaceAll(" ").trim().replaceAll("\\s+", " ");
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
        // an app that is not on the list has no identity, so "Cursor Pro" does not get the CVEs of Cursor
        if (!isKnownAiApp(name, null)) return null;
        String key = matchKey(name);
        String bestName = null;
        for (String listed : IDENTITIES.keySet()) {
            if ((key.equals(listed) || key.startsWith(listed + " ")) && (bestName == null || listed.length() > bestName.length())) {
                bestName = listed;
            }
        }
        return bestName == null ? null : IDENTITIES.get(bestName);
    }

    /**
     * True when the app is on the list. A distinctive name matches when it is, or starts with, a listed name followed by a space, so "Claude Code URL Handler" matches "claude code";
     * a name that is also an ordinary word matches alone or with a version. Browsers and look-alikes of listed apps never match.
     */
    public static boolean isKnownAiApp(String name, String bundleId) {
        String key = matchKey(name);
        String packageName = normalizeName(name);
        String bundle = bundleId == null ? "" : bundleId.trim().toLowerCase(Locale.ROOT);
        if (isExcluded(key, bundle)) return false;
        for (Entry entry : ENTRIES) {
            for (String prefix : entry.bundlePrefixes) {
                if (!bundle.isEmpty() && bundle.startsWith(prefix)) return true;
            }
            for (String prefix : entry.npmPrefixes) {
                if (packageName.startsWith(prefix)) return true;
            }
            for (String listed : entry.names) {
                if (key.equals(listed) || key.startsWith(listed + " ")) return true;
            }
            for (String listed : entry.genericNames) {
                if (key.equals(listed) || (key.startsWith(listed + " ") && VERSION.matcher(key.substring(listed.length() + 1)).matches())) return true;
            }
        }
        return false;
    }

    private static boolean isExcluded(String key, String bundle) {
        for (String prefix : EXCLUDED_BUNDLE_PREFIXES) {
            if (!bundle.isEmpty() && bundle.startsWith(prefix)) return true;
        }
        for (String excluded : EXCLUDED_NAMES) {
            if (key.equals(excluded) || key.startsWith(excluded + " ")) return true;
        }
        return false;
    }
}
