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
}
