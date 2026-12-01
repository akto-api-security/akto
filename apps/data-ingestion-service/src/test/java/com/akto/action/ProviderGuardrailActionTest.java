package com.akto.action;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ProviderGuardrailActionTest {

    @Test
    public void shellToolsAreRecognised() {
        assertTrue(ProviderGuardrailAction.isShellTool("Bash"));
        assertTrue(ProviderGuardrailAction.isShellTool("bash_tool"));
        assertTrue(ProviderGuardrailAction.isShellTool("mcp__workspace__bash"));
    }

    @Test
    public void otherToolsAreNot() {
        assertFalse(ProviderGuardrailAction.isShellTool("PowerShell"));
        assertFalse(ProviderGuardrailAction.isShellTool("Grep"));
        assertFalse(ProviderGuardrailAction.isShellTool("mcp__github__bash_history_search"));
        assertFalse(ProviderGuardrailAction.isShellTool("mcp__c489__send_message"));
        assertFalse(ProviderGuardrailAction.isShellTool(null));
    }
}
