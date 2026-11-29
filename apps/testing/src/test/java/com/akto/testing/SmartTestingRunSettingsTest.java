package com.akto.testing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import org.bson.codecs.pojo.annotations.BsonIgnore;
import org.junit.After;
import org.junit.Test;

import com.akto.MongoBasedTest;
import com.akto.dao.context.Context;
import com.akto.dto.ApiInfo;
import com.akto.dto.OriginalHttpRequest;
import com.akto.dto.OriginalHttpResponse;
import com.akto.dto.RawApi;
import com.akto.dto.testing.CollectionWiseTestingEndpoints;
import com.akto.dto.testing.SmartAgentConfig;
import com.akto.dto.testing.TestingRun;
import com.akto.dto.testing.TestingRunConfig;
import com.akto.dto.type.URLMethods;
import com.akto.test_editor.filter.data_operands_impl.ValidationResult;
import com.akto.testing.kafka_utils.TestingConfigurations;
import com.akto.testing.yaml_tests.YamlTestTemplate;

/**
 * Smart testing in the default testing module: the run's settings (smart testing on/off, custom prompt, smart agent)
 * are set for every run, so one account's run never inherits another's, and a template that only smart testing may
 * run is skipped exactly as before unless the run turns smart testing on.
 */
public class SmartTestingRunSettingsTest extends MongoBasedTest {

    @After
    public void resetSettings() {
        TestingConfigurations.getInstance().setSmartTesting(null);
    }

    private static TestingRun run(boolean smart, String prompt, String agentName) {
        TestingRun run = new TestingRun();
        run.setRunAutomatedTests(smart);
        run.setAutomatedTestsCustomPrompt(prompt);
        if (agentName != null) {
            SmartAgentConfig agent = new SmartAgentConfig();
            agent.setProfileName(agentName);
            run.setSmartAgentConfig(agent);
        }
        return run;
    }

    @Test
    public void runSettingsAreTakenFromTheRun() {
        TestingRun run = run(true, "use id 42", "Agent A");
        TestingConfigurations.getInstance().setSmartTesting(run);

        TestingConfigurations config = TestingConfigurations.getInstance();
        assertTrue(config.isRunAutomatedTests());
        assertEquals("use id 42", config.getAutomatedTestsCustomPrompt());
        assertSame(run.getSmartAgentConfig(), config.getSmartAgentConfig());
    }

    @Test
    public void nextAccountsRunNeverInheritsThePreviousRunsSettings() {
        // account A ran with smart testing, a prompt and a smart agent
        TestingConfigurations.getInstance().setSmartTesting(run(true, "account A's ids", "Account A agent"));
        // account B's run has none of them
        TestingConfigurations.getInstance().setSmartTesting(run(false, null, null));

        TestingConfigurations config = TestingConfigurations.getInstance();
        assertFalse(config.isRunAutomatedTests());
        assertNull(config.getAutomatedTestsCustomPrompt());
        assertNull(config.getSmartAgentConfig());
    }

    @Test
    public void nextAccountsSmartRunUsesOnlyItsOwnAgentAndPrompt() {
        TestingConfigurations.getInstance().setSmartTesting(run(true, "account A's ids", "Account A agent"));
        TestingConfigurations.getInstance().setSmartTesting(run(true, null, "Account B agent"));

        TestingConfigurations config = TestingConfigurations.getInstance();
        assertTrue(config.isRunAutomatedTests());
        assertNull(config.getAutomatedTestsCustomPrompt());
        assertEquals("Account B agent", config.getSmartAgentConfig().getProfileName());
    }

    @Test
    public void noRunMeansSmartTestingOff() {
        TestingConfigurations.getInstance().setSmartTesting(run(true, "p", "a"));
        TestingConfigurations.getInstance().setSmartTesting(null);

        TestingConfigurations config = TestingConfigurations.getInstance();
        assertFalse(config.isRunAutomatedTests());
        assertNull(config.getAutomatedTestsCustomPrompt());
        assertNull(config.getSmartAgentConfig());
    }

    @Test
    public void everyRunTypeSetsTheSettings_evenAWorkflowRunThatStopsEarly() {
        // the previous run (another account) had smart testing on
        TestingConfigurations.getInstance().setSmartTesting(run(true, "account A's ids", "Account A agent"));

        // a workflow-type run (testIdConfig 1) without smart testing; its endpoints are not a workflow, so
        // workflowInit stops at once - the settings must already be this run's
        TestingRun workflowRun = run(false, null, null);
        workflowRun.setTestIdConfig(1);
        workflowRun.setTestingEndpoints(new CollectionWiseTestingEndpoints(0));
        Context.accountId.set(ACCOUNT_ID); // the run loop sets the account before each account's run
        new TestExecutor().init(workflowRun, null, null, false);

        TestingConfigurations config = TestingConfigurations.getInstance();
        assertFalse(config.isRunAutomatedTests());
        assertNull(config.getAutomatedTestsCustomPrompt());
        assertNull(config.getSmartAgentConfig());
    }

    private static YamlTestTemplate template(boolean onlySmartTesting, boolean agenticTestingAllowed) {
        Map<String, Object> varMap = new HashMap<>();
        varMap.put("onlySmartTestingAllowed", onlySmartTesting);
        varMap.put("agenticTestingAllowed", agenticTestingAllowed);
        OriginalHttpRequest request = new OriginalHttpRequest("https://api.example.com/api/items/6b0000000000000000000001", "",
                "GET", "", new HashMap<>(), "HTTP/1.1");
        RawApi rawApi = new RawApi(request, new OriginalHttpResponse("{}", new HashMap<>(), 200), "");
        ApiInfo.ApiInfoKey key = new ApiInfo.ApiInfoKey(1, request.getUrl(), URLMethods.Method.GET);
        return new YamlTestTemplate(key, null, null, null, rawApi, varMap, null, null, "log", new TestingRunConfig(),
                new ArrayList<>(), null);
    }

    @Test
    public void smartOnlyTemplateIsSkippedAsBeforeWhenTheRunHasSmartTestingOff() {
        TestingConfigurations.getInstance().setSmartTesting(run(false, null, null));
        ValidationResult result = template(true, true).filter();
        assertFalse(result.getIsValid());
        assertEquals("This test runs only in smart testing", result.getValidationReason());
    }

    @Test
    public void smartOnlyTemplateGoesOnWhenTheRunHasSmartTestingOn() {
        TestingConfigurations.getInstance().setSmartTesting(run(true, null, null));
        assertTrue(template(true, true).filter().getIsValid());
    }

    @Test
    public void runSummaryIdIsInMemoryOnly() throws Exception {
        // set on the run's config while tests run (for smart testing's live view); never written to the database
        assertTrue(TestingRunConfig.class.getDeclaredField("testRunResultSummaryId").isAnnotationPresent(BsonIgnore.class));
    }

    @Test
    public void defaultsAreOff() {
        TestingRun fresh = new TestingRun();
        TestingConfigurations.getInstance().setSmartTesting(fresh);
        assertFalse(TestingConfigurations.getInstance().isRunAutomatedTests());
        assertNull(TestingConfigurations.getInstance().getAutomatedTestsCustomPrompt());
        assertNull(TestingConfigurations.getInstance().getSmartAgentConfig());
    }
}
