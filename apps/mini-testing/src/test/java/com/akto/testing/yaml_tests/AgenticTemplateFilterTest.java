package com.akto.testing.yaml_tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.akto.dao.test_editor.TestConfigYamlParser;
import com.akto.dto.ApiInfo;
import com.akto.dto.OriginalHttpRequest;
import com.akto.dto.OriginalHttpResponse;
import com.akto.dto.RawApi;
import com.akto.dto.test_editor.TestConfig;
import com.akto.dto.type.URLMethods;
import com.akto.testing.kafka_utils.TestingConfigurations;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.junit.After;
import org.junit.Test;

/**
 * Templates marked agenticTestingAllowed skip their API filters only when the run is automated. A normal run
 * executes the YAML as written, which relies on the filter to pick the API and extract its variables.
 */
public class AgenticTemplateFilterTest {

    private static final String TEMPLATE = "id: AGENTIC_FILTER_CHECK\n"
            + "info:\n"
            + "  name: agentic filter check\n"
            + "  description: agentic filter check\n"
            + "  details: agentic filter check\n"
            + "  impact: agentic filter check\n"
            + "  category:\n"
            + "    name: INPUT\n"
            + "    shortName: INPUT\n"
            + "    displayName: INPUT\n"
            + "  subCategory: AGENTIC_FILTER_CHECK\n"
            + "  severity: LOW\n"
            + "  agenticTestingAllowed: true\n"
            + "api_selection_filters:\n"
            + "  request_payload:\n"
            + "    for_one:\n"
            + "      key:\n"
            + "        regex: password\n"
            + "        extract: passKey\n"
            + "execute:\n"
            + "  type: single\n"
            + "  requests:\n"
            + "    - req:\n"
            + "        - modify_body_param:\n"
            + "            passKey: 123\n"
            + "validate:\n"
            + "  response_code:\n"
            + "    eq: 200\n";

    @After
    public void resetRunMode() {
        TestingConfigurations.getInstance().setRunAutomatedTests(false);
    }

    private boolean filter(String requestBody) throws Exception {
        TestConfig testConfig = TestConfigYamlParser.parseTemplate(TEMPLATE);
        Map<String, Object> varMap = new HashMap<>();
        varMap.put("agenticTestingAllowed", testConfig.getInfo().getAgenticTestingAllowed());

        OriginalHttpRequest request = new OriginalHttpRequest();
        request.setMethod("POST");
        request.setUrl("https://example.com/api/models");
        request.setHeaders(new HashMap<>());
        request.setBody(requestBody);
        OriginalHttpResponse response = new OriginalHttpResponse();
        response.setStatusCode(200);
        response.setHeaders(new HashMap<>());
        response.setBody("{\"ok\":true}");
        RawApi rawApi = new RawApi(request, response, "");

        YamlTestTemplate template = new YamlTestTemplate(
                new ApiInfo.ApiInfoKey(1, "/api/models", URLMethods.Method.POST),
                testConfig.getApiSelectionFilters().getNode(), testConfig.getValidation().getNode(),
                testConfig.getExecute().getNode(), rawApi, varMap, testConfig.getAuth(), null, "log",
                null, new ArrayList<>(), testConfig.getStrategy());
        return template.filter();
    }

    @Test
    public void normalRunAppliesTheFilterOfAnAgenticTemplate() throws Exception {
        TestingConfigurations.getInstance().setRunAutomatedTests(false);
        assertFalse("API without a password field must not be tested", filter("{\"model\":\"m1\"}"));
        assertTrue(filter("{\"username\":\"u\",\"password\":\"p\"}"));
    }

    @Test
    public void automatedRunStillSkipsTheFilter() throws Exception {
        TestingConfigurations.getInstance().setRunAutomatedTests(true);
        assertTrue(filter("{\"model\":\"m1\"}"));
    }
}
