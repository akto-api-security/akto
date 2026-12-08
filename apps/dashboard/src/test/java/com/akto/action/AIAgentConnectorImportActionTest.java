package com.akto.action;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AIAgentConnectorImportActionTest {

    @Test
    public void guidValidation() {
        assertTrue(AIAgentConnectorImportAction.isGuid("f80d09ec-3c81-495b-b492-5da2bbc9c659"));
        assertTrue(AIAgentConnectorImportAction.isGuid("F80D09EC-3C81-495B-B492-5DA2BBC9C659"));
        assertFalse(AIAgentConnectorImportAction.isGuid("f80d09ec3c81495bb4925da2bbc9c659"));
        assertFalse(AIAgentConnectorImportAction.isGuid("my-tenant.onmicrosoft.com"));
        assertFalse(AIAgentConnectorImportAction.isGuid(""));
        assertFalse(AIAgentConnectorImportAction.isGuid(null));
    }
}
