package com.akto.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AiAppCatalogTest {

    private static void assertAi(String name, String bundleId) {
        assertTrue(name + " (" + bundleId + ") should be an AI app", AiAppCatalog.isKnownAiApp(name, bundleId));
    }

    private static void assertNotAi(String name, String bundleId) {
        assertFalse(name + " (" + bundleId + ") should not be an AI app", AiAppCatalog.isKnownAiApp(name, bundleId));
    }

    @Test
    public void connectorApps_areRecognisedByTheirMacNameAndBundleId() {
        assertAi("Claude", "com.anthropic.claudefordesktop");
        assertAi("Cursor", "com.todesktop.230313mzl4w4u92");
        assertAi("Windsurf", "com.exafunction.windsurf");
        assertAi("Codex", "com.openai.codex");
        assertAi("ChatGPT", "com.openai.chat");
        assertAi("Antigravity", "com.google.antigravity");
        assertAi("Kiro", "dev.kiro.desktop");
        assertAi("Ollama", "com.electron.ollama");
        assertAi("LM Studio", "ai.elementlabs.lmstudio");
        // the bundle id alone is enough, whatever the app is called
        assertAi("Some Renamed Copy", "com.anthropic.claudefordesktop");
    }

    @Test
    public void connectorApps_areRecognisedByTheirWindowsNames() {
        assertAi("Claude", null);
        assertAi("Cursor (User)", null);
        assertAi("Cursor 1.2.4 (User)", null);
        assertAi("Windsurf (User)", null);
        assertAi("Ollama version 0.5.7", null);
        assertAi("LM Studio 0.3.5", null);
        assertAi("Kiro", null);
        assertAi("Codex", null);
        assertAi("ChatGPT", null);
        assertAi("Antigravity", null);
        assertAi("Microsoft Copilot", null);
        assertAi("Copilot", null);
        assertAi("Copilot", "com.microsoft.copilot");
        assertAi("GitHub Copilot", null);
        assertAi("Amp Code", null);
        assertAi("Hermes Agent", null);
    }

    @Test
    public void aiApps_areRecognisedByPackageAndFileStyleNames() {
        assertAi("claude-desktop", null);
        assertAi("claude-code", null);
        assertAi("gemini-cli", null);
        assertAi("github-copilot-cli", null);
        assertAi("codex-cli", null);
        assertAi("open-webui", null);
        assertAi("lm_studio", null);
        assertAi("Claude.app", null);
        assertAi("Cursor.AppImage", null);
        assertAi("@anthropic-ai/claude-code", null);
        assertAi("@openai/codex", null);
        assertAi("@google/gemini-cli", null);
        assertAi("opencode-ai", null);
    }

    @Test
    public void otherAiAssistantsAndLocalModelApps_areOnTheList() {
        assertAi("Perplexity", "ai.perplexity.mac");
        assertAi("Grok", null);
        assertAi("Mistral", null);
        assertAi("GPT4All", null);
        assertAi("AnythingLLM", null);
        assertAi("Tabnine", null);
        assertAi("Cline", null);
        assertAi("Gemini", null);
    }

    @Test
    public void browsers_areNotAiApps() {
        for (String browser : new String[]{"Google Chrome", "Chrome", "Firefox", "Safari", "Brave Browser", "Microsoft Edge", "Opera", "Vivaldi", "Arc", "Dia"}) {
            assertNotAi(browser, null);
        }
        // the AI browsers share a name or bundle id prefix with an AI app
        assertNotAi("ChatGPT Atlas", "com.openai.atlas");
        assertNotAi("ChatGPT Atlas", null);
        assertNotAi("Comet", "ai.perplexity.comet");
        assertNotAi("Perplexity Comet", null);
    }

    @Test
    public void editorsAndOtherTools_areNotAiApps() {
        for (String tool : new String[]{"Visual Studio Code", "Microsoft Visual Studio Code (User)", "Microsoft Visual Studio 2022", "IntelliJ IDEA", "GitHub Desktop", "GitHub CLI",
                "Docker Desktop", "Neovim", "Slack", "zoom.us", "Python 3.12.8 (64-bit)", "Postman", "Notion", "Figma"}) {
            assertNotAi(tool, null);
        }
    }

    @Test
    public void namesSharedWithOtherProducts_areNotAiApps() {
        assertNotAi("Gemini 2", "com.macpaw.site.Gemini2");
        assertNotAi("Gemini", "com.macpaw.site.Gemini");
        assertNotAi("Cursor Pro", null);
        assertNotAi("Copilot", "com.copilot.production");
        assertNotAi("Copilot Money", null);
        assertNotAi("Devin Calendar", null);
        assertNotAi("Grok Notes", null);
    }

    @Test
    public void nameThatIsAlsoAWord_matchesAloneOrWithAVersionOnly() {
        assertAi("Cursor", null);
        assertAi("Cursor 2.0", null);
        assertAi("Cursor version 2.0", null);
        assertNotAi("Cursor Pro", null);
        assertNotAi("Cursor Editor", null);
    }

    @Test
    public void identity_isFoundWhateverTheDeviceCallsTheApp() {
        assertArrayEquals(new String[]{"anthropic", "claude_code"}, AiAppCatalog.nvdProductOf("claude-code"));
        assertArrayEquals(new String[]{"anysphere", "cursor"}, AiAppCatalog.nvdProductOf("Cursor (User)"));
        assertArrayEquals(new String[]{"Go", "github.com/ollama/ollama"}, AiAppCatalog.osvPackageOf("Ollama version 0.5.7"));
        assertArrayEquals(new String[]{"PyPI", "open-webui"}, AiAppCatalog.osvPackageOf("Open-WebUI"));
        assertNull(AiAppCatalog.nvdProductOf("Google Chrome"));
        assertNull(AiAppCatalog.osvPackageOf("Slack"));
    }

    @Test
    public void identity_longestListedNameWins() {
        assertArrayEquals(new String[]{"anthropic", "claude_code"}, AiAppCatalog.nvdProductOf("Claude Code URL Handler"));
        assertArrayEquals(new String[]{"anthropic", "claude_desktop"}, AiAppCatalog.nvdProductOf("Claude"));
    }

    // names and bundle ids as a real Mac lists them (read from /Applications the way the Endpoint Shield agent does)
    @Test
    public void realMacInventory_flagsOnlyTheAiApps() {
        String[][] ai = {{"Antigravity", "com.google.antigravity"}, {"Claude", "com.anthropic.claudefordesktop"}, {"Copilot", "com.microsoft.copilot-mac"},
                {"Cursor", "com.todesktop.230313mzl4w4u92"}};
        String[][] notAi = {{"Arc", "company.thebrowser.Browser"}, {"ChatGPT Atlas", "com.openai.atlas"}, {"Docker", "com.docker.docker"}, {"Firefox", "org.mozilla.firefox"},
                {"Google Chrome", "com.google.Chrome"}, {"Safari", "com.apple.Safari"}, {"Slack", "com.tinyspeck.slackmacgap"}, {"Postman", "com.postmanlabs.mac"},
                {"Windows App", "com.microsoft.rdc.macos"}, {"zoom.us", "us.zoom.xos"}, {"Microsoft Excel", "com.microsoft.Excel"}, {"Maccy", "org.p0deje.Maccy"}};
        for (String[] app : ai) assertAi(app[0], app[1]);
        for (String[] app : notAi) assertNotAi(app[0], app[1]);
    }

    @Test
    public void identity_isOnlyGivenToAppsOnTheList() {
        // "Cursor Pro" is not Cursor, so it must not be looked up with Cursor's CVEs
        assertNull(AiAppCatalog.nvdProductOf("Cursor Pro"));
        assertNull(AiAppCatalog.nvdProductOf("Gemini 2"));
        assertArrayEquals(new String[]{"anysphere", "cursor"}, AiAppCatalog.nvdProductOf("Cursor"));
    }

    @Test
    public void identity_verifiedProductsOfOtherListedApps() {
        assertArrayEquals(new String[]{"mintplexlabs", "anythingllm"}, AiAppCatalog.nvdProductOf("AnythingLLM"));
        assertArrayEquals(new String[]{"sourcegraph", "cody"}, AiAppCatalog.nvdProductOf("Cody"));
        assertArrayEquals(new String[]{"kiro", "kiro_ide"}, AiAppCatalog.nvdProductOf("Kiro"));
        assertArrayEquals(new String[]{"kiro", "kiro_cli"}, AiAppCatalog.nvdProductOf("Kiro CLI"));
    }

    @Test
    public void listedAppsWithNoVerifiedProduct_haveNoIdentityRatherThanAGuess() {
        for (String name : new String[]{"Devin", "Grok", "Mistral", "Amazon Q", "Copilot", "Microsoft Copilot", "Windsurf", "Antigravity", "LM Studio", "Perplexity", "Sora"}) {
            assertAi(name, null);
            assertNull(name + " must not be given an NVD product", AiAppCatalog.nvdProductOf(name));
            assertNull(name + " must not be given an OSV package", AiAppCatalog.osvPackageOf(name));
        }
    }

    // taken off the list: generic names that no public database has CVE data for (Trae, Jan), and an editor extension the app inventory cannot see (Roo Code)
    @Test
    public void appsTakenOffTheList_areNotAiApps() {
        assertNotAi("Trae", null);
        assertNotAi("Trae", "com.trae.app");
        assertNotAi("Jan", null);
        assertNotAi("Roo Code", null);
        assertNull(AiAppCatalog.nvdProductOf("Roo Code"));
    }

    @Test
    public void normalizeName_keepsTheCacheKeyStable() {
        org.junit.Assert.assertEquals("python 3.12.8", AiAppCatalog.normalizeName("Python 3.12.8 (64-bit)"));
        org.junit.Assert.assertEquals("claude-code", AiAppCatalog.normalizeName("Claude-Code"));
    }
}
