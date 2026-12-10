package com.akto.utils.endpoint_vuln;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import com.akto.dao.context.Context;
import com.akto.dao.monitoring.AppAiClassificationDao;
import com.akto.dto.monitoring.AppAiClassification;
import com.akto.utils.MongoBasedTest;

public class AiAppFilterTest extends MongoBasedTest {

    @Before
    public void setUp() {
        Context.accountId.set(ACCOUNT_ID);
        AppAiClassificationDao.instance.getMCollection().drop();
    }

    private static List<String[]> apps(String... nameVersionBundle) {
        List<String[]> apps = new ArrayList<>();
        for (int i = 0; i < nameVersionBundle.length; i += 3) {
            apps.add(new String[]{nameVersionBundle[i], nameVersionBundle[i + 1], nameVersionBundle[i + 2]});
        }
        return apps;
    }

    private static void list(String key, boolean ai) {
        AppAiClassificationDao.instance.getMCollection().insertOne(new AppAiClassification(key, ai, "manual", 1));
    }

    @Test
    public void aiApps_appOnTheDefaultList_counts() {
        List<String[]> ai = AiAppFilter.aiApps(apps("Claude", "5.0", "com.anthropic.claudefordesktop", "Cursor", "3.2", ""));

        assertEquals(2, ai.size());
    }

    @Test
    public void aiApps_appNotOnAnyList_isNotAi() {
        List<String[]> ai = AiAppFilter.aiApps(apps("Raycast", "2.13", "", "Windows App", "2.0", "", "Google Chrome", "130", ""));

        assertTrue(ai.isEmpty());
    }

    @Test
    public void aiApps_nameAddedToTheCollection_counts() {
        list("raycast", true);

        List<String[]> ai = AiAppFilter.aiApps(apps("Raycast", "2.13", "", "Raycast", "2.15", "", "Warp", "1.0", ""));

        assertEquals(2, ai.size());
        assertEquals("2.13", ai.get(0)[1]);
        assertEquals("2.15", ai.get(1)[1]);
    }

    @Test
    public void aiApps_nameListedAsNotAi_isNotAi() {
        list("warp", false);

        assertTrue(AiAppFilter.aiApps(apps("Warp", "1.0", "")).isEmpty());
    }

    @Test
    public void aiApps_collectionNameIsMatchedTheWayTheCatalogNormalizesIt() {
        list("raycast", true);

        assertEquals(1, AiAppFilter.aiApps(apps("Raycast (64-bit)", "2.13", "")).size());
    }

    @Test
    public void aiApps_connectorAppsAsMacAndWindowsNameThem_count() {
        List<String[]> ai = AiAppFilter.aiApps(apps(
                "Claude", "1.0", "com.anthropic.claudefordesktop", "Cursor", "1.2", "com.todesktop.230313mzl4w4u92", "Windsurf", "1.0", "com.exafunction.windsurf",
                "Codex", "1.0", "com.openai.codex", "ChatGPT", "1.0", "com.openai.chat", "Kiro", "1.0", "dev.kiro.desktop", "Ollama", "0.5", "com.electron.ollama",
                "Cursor (User)", "1.2", "", "Windsurf (User)", "1.0", "", "Ollama version 0.5.7", "0.5.7", "", "LM Studio 0.3.5", "0.3.5", "", "Antigravity", "1.0", "", "Copilot", "1.0", ""));

        assertEquals(13, ai.size());
    }

    @Test
    public void aiApps_browsersAndEditors_areNotAi() {
        List<String[]> ai = AiAppFilter.aiApps(apps(
                "Google Chrome", "130", "com.google.Chrome", "Firefox", "130", "org.mozilla.firefox", "Safari", "18", "com.apple.Safari", "Brave Browser", "1.7", "com.brave.Browser",
                "Microsoft Edge", "130", "com.microsoft.edgemac", "Opera", "110", "com.operasoftware.Opera", "Arc", "1.0", "company.thebrowser.Browser",
                "Visual Studio Code", "1.95", "com.microsoft.VSCode", "Microsoft Visual Studio Code (User)", "1.95", "", "IntelliJ IDEA", "2024", "com.jetbrains.intellij",
                "Gemini 2", "2.0", "com.macpaw.site.Gemini2", "Copilot", "3.0", "com.copilot.production"));

        assertTrue(ai.isEmpty());
    }

    @Test
    public void aiApps_aiBrowsers_areAi() {
        List<String[]> ai = AiAppFilter.aiApps(apps("ChatGPT Atlas", "1.0", "com.openai.atlas", "Comet", "1.0", "ai.perplexity.comet", "Opera Neon", "1.0", "", "Google Chrome", "130", "com.google.Chrome"));

        List<String> names = new ArrayList<>();
        for (String[] app : ai) names.add(app[0]);
        assertEquals(java.util.Arrays.asList("ChatGPT Atlas", "Comet", "Opera Neon"), names);
    }

    // apps found on real Endpoint Shield devices that the list did not recognise before
    @Test
    public void aiApps_agentBuildersAndMeetingAndVoiceApps_areAi() {
        List<String[]> ai = AiAppFilter.aiApps(apps(
                "Langflow", "1.4.2", "com.Langflow", "Rivet", "1.11.3", "com.ironcladapp.rivet", "MCP Defender", "1.1.2", "com.mcpdefender.app", "meetily", "0.4.1", "com.meetily.ai",
                "Wispr Flow", "1.6.1483", "com.electron.wispr-flow", "OpenSuperWhisper", "0.1.0", "ru.starmel.OpenSuperWhisper", "Kiro Crew", "0.9.0", "com.amazon.kiro.crew",
                "Warp", "0.2026.04.15", "dev.warp.Warp-Stable", "Zed", "1.29.3", "dev.zed.Zed", "Raycast", "2.15.1", "com.raycast.macos", "Notion", "7.46.1", "notion.id"));

        assertEquals(7, ai.size());
    }

    // a real Mac's inventory, read from /Applications the way the Endpoint Shield agent does
    @Test
    public void aiApps_realMacInventory_flagsOnlyTheAiApps() {
        List<String[]> ai = AiAppFilter.aiApps(apps(
                "Antigravity", "2.2.1", "com.google.antigravity", "Arc", "1.166.0", "company.thebrowser.Browser", "ChatGPT Atlas", "1.2025.344.9", "com.openai.atlas",
                "Claude", "5.11492.5", "com.anthropic.claudefordesktop", "Copilot", "23.9.431024003", "com.microsoft.copilot-mac", "Cursor", "3.30.14", "com.todesktop.230313mzl4w4u92",
                "Docker", "4.40.0", "com.docker.docker", "Firefox", "161.0", "org.mozilla.firefox", "Google Chrome", "158.0.8127.108", "com.google.Chrome",
                "Safari", "26.5.2", "com.apple.Safari", "Slack", "4.51.180", "com.tinyspeck.slackmacgap", "Postman", "12.26.1", "com.postmanlabs.mac",
                "Windows App", "11.3.5", "com.microsoft.rdc.macos", "zoom.us", "7.1.9", "us.zoom.xos"));

        List<String> names = new ArrayList<>();
        for (String[] app : ai) names.add(app[0]);
        assertEquals(java.util.Arrays.asList("Antigravity", "ChatGPT Atlas", "Claude", "Copilot", "Cursor"), names);
    }

    @Test
    public void aiApps_noAppsAtAll_isEmpty() {
        assertTrue(AiAppFilter.aiApps(new ArrayList<>()).isEmpty());
    }
}
