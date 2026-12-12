package com.akto.util;

import com.akto.dao.test_editor.TestConfigYamlParser;
import com.akto.dto.test_editor.TestConfig;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SmartFindingTemplatesTest {

    @Test
    public void everyClassHasATemplateAktoParses() throws Exception {
        for (String vulnClass : SmartFindingTemplates.CLASSES.keySet()) {
            String yaml = SmartFindingTemplates.yaml(vulnClass);
            assertNotNull(vulnClass, yaml);
            TestConfig config = TestConfigYamlParser.parseTemplate(yaml);
            assertEquals(SmartFindingTemplates.PREFIX + vulnClass, config.getId());
            assertEquals(config.getId(), config.getInfo().getSubCategory());
            assertNotNull(config.getInfo().getRemediation());
            assertNotNull("an ordinary smart template: it runs", config.getExecute());
            assertNotNull("an ordinary smart template: it selects APIs", config.getApiSelectionFilters());
            assertTrue(config.getInfo().getOnlySmartTestingAllowed() && config.getInfo().getAgenticTestingAllowed());
        }
        assertEquals(SmartFindingTemplates.CLASSES.size(), SmartFindingTemplates.ids().size());
    }

    @Test
    public void valuesThatLookLikeYamlStayText() {
        SmartFindingTemplates.Entry e = new SmartFindingTemplates.Entry("a: b # c", com.akto.util.enums.GlobalEnums.TestCategory.INJ,
                "HIGH", "- not a list\n'quoted' \"x\" {y}: [z]", "&anchor *ref", "!tag %d", "CWE-89");
        assertTrue(SmartFindingTemplates.parsesBack(SmartFindingTemplates.render("SMART_FINDING_X", e), "SMART_FINDING_X", e));
    }

    @Test
    public void unknownClassesGetNoTemplate() {
        assertNull(SmartFindingTemplates.idFor("NOT_A_CLASS"));
        assertNull(SmartFindingTemplates.idFor(null));
        assertNull(SmartFindingTemplates.yaml("NOT_A_CLASS"));
        assertEquals("SMART_FINDING_SQL_INJECTION", SmartFindingTemplates.idFor(" sql_injection "));
    }

    @Test
    public void aResultGoesToTheFirstTemplateTheAccountHas() {
        java.util.Map<String, String> saved = new java.util.HashMap<>();
        saved.put("SMART_FINDING_BOLA", "BOLA");
        assertEquals("SMART_FINDING_BOLA", SmartFindingTemplates.resolve("BOLA", saved::get)[0]);
        saved.put("SMART_REPLACE_AUTH_TOKEN", "BOLA");
        assertEquals("SMART_REPLACE_AUTH_TOKEN", SmartFindingTemplates.resolve("BOLA", saved::get)[0]);
        assertEquals("BOLA", SmartFindingTemplates.resolve("BOLA", saved::get)[1]);
        assertNull("nothing saved: stays under the test that ran", SmartFindingTemplates.resolve("SQL_INJECTION", saved::get));
        assertNull(SmartFindingTemplates.resolve("NOT_A_CLASS", saved::get));
        assertEquals("SMART_FINDING_SQL_INJECTION", SmartFindingTemplates.resolve("SQL_INJECTION", id -> {
            if (id.startsWith("SMART_FINDING_")) return "INJ";
            throw new IllegalStateException("lookup failed");
        })[0]);
        assertEquals("INJ", SmartFindingTemplates.categoryOfContent(SmartFindingTemplates.yaml("SQL_INJECTION")));
        assertNull(SmartFindingTemplates.categoryOfContent("id: [unclosed"));
    }
}
