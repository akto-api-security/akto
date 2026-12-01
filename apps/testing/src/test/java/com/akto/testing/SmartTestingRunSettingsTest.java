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
import org.bson.types.ObjectId;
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
import com.akto.testing.smart_testing.SmartTestingRun;
import com.akto.testing.yaml_tests.YamlTestTemplate;

/**
 * Smart testing in the default testing module: the run's settings (smart testing on/off, custom prompt, smart agent)
 * are set for every run and a test sees only its own run's, so one account's run never inherits another's, and a
 * template that only smart testing may run is skipped exactly as before unless the run turns smart testing on.
 */
public class SmartTestingRunSettingsTest extends MongoBasedTest {

    private static final ObjectId RUN_A = new ObjectId();
    private static final ObjectId RUN_B = new ObjectId();

    @After
    public void resetSettings() {
        TestingConfigurations.getInstance().setSmartTesting(null);
        SmartTestingRun.unbind();
    }

    // what TestExecutor.init sets for a run (inputs read from the database are left out here)
    private static void start(TestingRun run, ObjectId summaryId) {
        TestingConfigurations.getInstance().setSmartTesting(SmartTestingRun.wanted(run)
                ? new SmartTestingRun(summaryId, true, run.getAutomatedTestsCustomPrompt(), run.getSmartAgentConfig(), null, null, null)
                : SmartTestingRun.OFF);
    }

    // what a test of the given run sees (TestExecutor.runTestNew binds it)
    private static SmartTestingRun seenBy(ObjectId summaryId) {
        return TestingConfigurations.getInstance().getSmartTesting().forSummary(summaryId);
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
        start(run, RUN_A);

        SmartTestingRun settings = seenBy(RUN_A);
        assertTrue(settings.isOn());
        assertEquals("use id 42", settings.getCustomPrompt());
        assertSame(run.getSmartAgentConfig(), settings.getSmartAgent());
    }

    @Test
    public void nextAccountsRunNeverInheritsThePreviousRunsSettings() {
        // account A ran with smart testing, a prompt and a smart agent
        start(run(true, "account A's ids", "Account A agent"), RUN_A);
        // account B's run has none of them
        start(run(false, null, null), RUN_B);

        assertSame(SmartTestingRun.OFF, seenBy(RUN_B));
    }

    @Test
    public void nextAccountsSmartRunUsesOnlyItsOwnAgentAndPrompt() {
        start(run(true, "account A's ids", "Account A agent"), RUN_A);
        start(run(true, null, "Account B agent"), RUN_B);

        SmartTestingRun settings = seenBy(RUN_B);
        assertTrue(settings.isOn());
        assertNull(settings.getCustomPrompt());
        assertEquals("Account B agent", settings.getSmartAgent().getProfileName());
    }

    @Test
    public void aTestLeftOverFromTheLastRunNeverGetsTheNextRunsSettings() {
        // account A's run hit its time limit with tests still running; account B's smart run starts
        start(run(false, null, null), RUN_A);
        start(run(true, "account B's ids", "Account B agent"), RUN_B);
        // A's leftover test neither gets B's agent and prompt nor turns smart testing on
        assertSame(SmartTestingRun.OFF, seenBy(RUN_A));
        assertSame(SmartTestingRun.OFF, seenBy(null));
    }

    @Test
    public void noRunMeansSmartTestingOff() {
        start(run(true, "p", "a"), RUN_A);
        TestingConfigurations.getInstance().setSmartTesting(null);

        assertSame(SmartTestingRun.OFF, seenBy(RUN_A));
        assertFalse(SmartTestingRun.wanted(null));
    }

    @Test
    public void everyRunTypeSetsTheSettings_evenAWorkflowRunThatStopsEarly() {
        // the previous run (another account) had smart testing on
        start(run(true, "account A's ids", "Account A agent"), RUN_A);

        // a workflow-type run (testIdConfig 1) without smart testing; its endpoints are not a workflow, so
        // workflowInit stops at once - the settings must already be this run's
        TestingRun workflowRun = run(false, null, null);
        workflowRun.setTestIdConfig(1);
        workflowRun.setTestingEndpoints(new CollectionWiseTestingEndpoints(0));
        Context.accountId.set(ACCOUNT_ID); // the run loop sets the account before each account's run
        new TestExecutor().init(workflowRun, null, null, false);

        assertSame(SmartTestingRun.OFF, TestingConfigurations.getInstance().getSmartTesting());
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
        start(run(false, null, null), RUN_A);
        SmartTestingRun.bind(seenBy(RUN_A));
        ValidationResult result = template(true, true).filter();
        assertFalse(result.getIsValid());
        assertEquals("This test runs only in smart testing", result.getValidationReason());
    }

    @Test
    public void smartOnlyTemplateGoesOnWhenTheRunHasSmartTestingOn() {
        start(run(true, null, null), RUN_A);
        SmartTestingRun.bind(seenBy(RUN_A));
        assertTrue(template(true, true).filter().getIsValid());
    }

    @Test
    public void runSummaryIdIsInMemoryOnly() throws Exception {
        // set on the run's config while tests run (for smart testing's live view); never written to the database
        assertTrue(TestingRunConfig.class.getDeclaredField("testRunResultSummaryId").isAnnotationPresent(BsonIgnore.class));
    }

    @Test
    public void defaultsAreOff() {
        assertFalse(SmartTestingRun.wanted(new TestingRun()));
        assertSame(SmartTestingRun.OFF, SmartTestingRun.current());
        assertFalse(SmartTestingRun.OFF.isOn());
    }
}
