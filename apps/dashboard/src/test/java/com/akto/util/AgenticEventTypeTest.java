package com.akto.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The examples here are shared with the browser's deriveAgenticType (violationsData.js): keep both in step. */
public class AgenticEventTypeTest {

    private static void assertType(String expected, String endpoint) {
        assertEquals(endpoint, expected, AgenticEventType.of(endpoint));
    }

    @Test
    public void endpointShapeDecidesTheType() {
        assertType("Tool", "/tool/Bash");
        assertType("Tool", "/v1/tools/Read");
        assertType("Skill", "/skills/weekly-qa-report");
        assertType("Resource", "/mcp/resources/list");
        assertType("Prompt", "/prompts/get");
        assertType("Config", "/codex/config/mcp_servers.computer-use.command");
        assertType("Config", "/codex/settings.json");
        assertType("Tool", "/mcp/initialize");
        assertType("Tool", "/server/ping");
        assertType("Prompt", "/v1/messages");
        assertType("Prompt", "/v1/chat/completions");
    }

    @Test
    public void theFirstMatchingRuleWins() {
        assertType("Tool", "/tool/skill-runner");          // tool before skill
        assertType("Skill", "/skills/prompt-helper");      // skill before prompt
        assertType("Prompt", "/prompt/config");            // prompt before config
        assertType("Prompt", "/claude/config/skipDangerousModePermissionPrompt"); // a real endpoint: "prompt" in its name wins over config
        assertType("Config", "/config/server");            // config before mcp/server
        assertType("Tool", "/mcp/messages");               // mcp/server before message
    }

    @Test
    public void matchingIgnoresCaseAndAnythingElseIsAPrompt() {
        assertType("Tool", "/TOOL/Bash");
        assertType("Skill", "/Skills/Foo");
        assertType("Prompt", "/something/else");
        assertType("Prompt", "");
        assertType("Prompt", null);
    }

    @Test
    public void everyRuleTypeIsAKnownType() {
        AgenticEventType.RULES.forEach(rule -> assertTrue(rule.type, AgenticEventType.ALL.contains(rule.type)));
        assertEquals("config|setting", AgenticEventType.RULES.get(4).regex());
    }
}
