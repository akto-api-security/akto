package com.akto.testing.smart_testing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.akto.dao.context.Context;
import com.akto.dto.agents.Model;
import com.akto.dto.agents.ModelType;
import com.akto.dto.testing.SmartAgentConfig;
import com.akto.dto.testing.SmartAgentKnowledgeFile;
import com.akto.testing.kafka_utils.TestingConfigurations;
import com.akto.dto.testing.TestingRun;

/** What this module reads for smart testing is always the run's own account's, and is never reused across runs. */
public class SmartTestingInputsTest {

    private Function<String, String> templates;
    private Supplier<List<Model>> models;
    private BiFunction<Integer, String, String> files;
    private Supplier<Boolean> blobConfigured;
    private final AtomicInteger templateReads = new AtomicInteger();

    @Before
    public void fakeSources() {
        templates = SmartTestingInputs.templateSource;
        models = SmartTestingInputs.modelSource;
        files = SmartTestingInputs.fileSource;
        blobConfigured = SmartTestingInputs.blobStorageConfigured;
        // each account's database answers with its own data
        SmartTestingInputs.templateSource = id -> {
            templateReads.incrementAndGet();
            return "id: " + id + " # account " + Context.accountId.get();
        };
        SmartTestingInputs.fileSource = (accountId, sha) -> "file " + sha.substring(0, 4) + " of account " + accountId;
        SmartTestingInputs.newRun();
    }

    @After
    public void restore() {
        SmartTestingInputs.templateSource = templates;
        SmartTestingInputs.modelSource = models;
        SmartTestingInputs.fileSource = files;
        SmartTestingInputs.blobStorageConfigured = blobConfigured;
        SmartTestingInputs.newRun();
        TestingConfigurations.getInstance().setSmartTesting(null);
    }

    private static Model model(String name, String key) {
        Model model = new Model();
        model.setName(name);
        model.setType(ModelType.values()[0]);
        Map<String, String> params = new HashMap<>();
        params.put("apiKey", key);
        model.setParams(params);
        return model;
    }

    @Test
    public void aTestGetsItsTemplateItsAccountAndItsModels() {
        Context.accountId.set(111);
        List<Map<String, Object>> agentModels = Collections.singletonList(Collections.<String, Object>singletonMap("name", "m"));
        Map<String, Object> inputs = SmartTestingInputs.forTest("SMART_SUBROUTE_BOLA", agentModels);
        assertEquals(111, inputs.get("accountId"));
        assertEquals("id: SMART_SUBROUTE_BOLA # account 111", inputs.get("template"));
        assertEquals(agentModels, inputs.get("agentModels"));
    }

    @Test
    public void theRunsMemoryChoiceIsSentOnlyWhenTheTesterMadeOne() {
        Map<String, Object> off = SmartTestingInputs.withMemoryChoice(new HashMap<>(), false);
        assertEquals(false, off.get("useMemory"));
        Map<String, Object> on = SmartTestingInputs.withMemoryChoice(new HashMap<>(), true);
        assertEquals(true, on.get("useMemory"));
        assertFalse(SmartTestingInputs.withMemoryChoice(new HashMap<>(), null).containsKey("useMemory"));
    }

    @Test
    public void templatesAreReadOncePerAccountAndTemplate() {
        Context.accountId.set(111);
        SmartTestingInputs.forTest("SMART_X", null);
        SmartTestingInputs.forTest("SMART_X", null);
        assertEquals(1, templateReads.get());
    }

    @Test
    public void anotherAccountNeverGetsTheFirstAccountsTemplate() {
        Context.accountId.set(111);
        SmartTestingInputs.forTest("SMART_X", null);
        Context.accountId.set(222);
        assertEquals("id: SMART_X # account 222", SmartTestingInputs.forTest("SMART_X", null).get("template"));
    }

    @Test
    public void aNewRunReadsTemplatesAgain() {
        Context.accountId.set(111);
        SmartTestingInputs.forTest("SMART_X", null);
        SmartTestingInputs.newRun();
        SmartTestingInputs.forTest("SMART_X", null);
        assertEquals(2, templateReads.get());
    }

    @Test
    public void modelsAreSentAsSmartTestingReadsThem() {
        SmartTestingInputs.modelSource = () -> Arrays.asList(model("smart-testing", "k1"), null);
        List<Map<String, Object>> out = SmartTestingInputs.agentModels();
        assertEquals(1, out.size());
        assertEquals("smart-testing", out.get(0).get("name"));
        assertEquals(ModelType.values()[0].name(), out.get(0).get("type"));
        assertEquals("k1", ((Map<?, ?>) out.get(0).get("params")).get("apiKey"));
    }

    @Test
    public void unreadableModelsMeanNoneNotAFailedRun() {
        SmartTestingInputs.modelSource = () -> { throw new IllegalStateException("db down"); };
        assertTrue(SmartTestingInputs.agentModels().isEmpty());
    }

    @Test
    public void filesAreReadForTheRunsAccountAndTheAgentIsNotChanged() {
        SmartAgentConfig agent = new SmartAgentConfig();
        agent.setProfileName("Holly agent");
        agent.setKnowledgeFiles(new ArrayList<>(Arrays.asList(
                new SmartAgentKnowledgeFile("doc.md", null, "abcdef0123", 10),
                new SmartAgentKnowledgeFile("inline.md", "inline text", null, 11))));
        agent.setCustomSkills(Collections.singletonList(new SmartAgentKnowledgeFile("skill.md", null, "99990000", 3)));

        SmartAgentConfig filled = SmartTestingInputs.withFileContents(agent, 333);

        assertEquals("Holly agent", filled.getProfileName());
        assertEquals("file abcd of account 333", filled.getKnowledgeFiles().get(0).getContent());
        assertEquals("inline text", filled.getKnowledgeFiles().get(1).getContent());
        assertEquals("file 9999 of account 333", filled.getCustomSkills().get(0).getContent());
        assertNull("the run's own agent keeps only references", agent.getKnowledgeFiles().get(0).getContent());
    }

    @Test
    public void aFileThatCannotBeReadIsSentWithoutContent() {
        SmartTestingInputs.fileSource = (accountId, sha) -> { throw new IllegalStateException("blob storage not configured"); };
        SmartAgentConfig agent = new SmartAgentConfig();
        agent.setKnowledgeFiles(Collections.singletonList(new SmartAgentKnowledgeFile("doc.md", null, "abcdef0123", 10)));
        SmartAgentConfig filled = SmartTestingInputs.withFileContents(agent, 1);
        assertNull(filled.getKnowledgeFiles().get(0).getContent());
        assertEquals("abcdef0123", filled.getKnowledgeFiles().get(0).getSha256());
    }

    @Test
    public void noAgentStaysNoAgent() {
        assertNull(SmartTestingInputs.withFileContents(null, 1));
    }

    @Test
    public void aNewRunClearsTheLastRunsModelsAndAgent() {
        TestingRun previous = new TestingRun();
        previous.setRunAutomatedTests(true);
        TestingConfigurations.getInstance().setSmartTesting(previous);
        TestingConfigurations.getInstance().setSmartTestingData(new SmartAgentConfig(),
                Collections.singletonList(Collections.<String, Object>singletonMap("name", "account A model")));

        TestingConfigurations.getInstance().setSmartTesting(new TestingRun());

        assertNull(TestingConfigurations.getInstance().getAgentModels());
        assertNull(TestingConfigurations.getInstance().getSmartAgentConfig());
        assertFalse(TestingConfigurations.getInstance().isRunAutomatedTests());
    }

    private static SmartAgentConfig agentWithStoredFile() {
        SmartAgentConfig agent = new SmartAgentConfig();
        agent.setKnowledgeFiles(Arrays.asList(new SmartAgentKnowledgeFile("holly-dast-context.md", null, "abcdef0123", 10),
                new SmartAgentKnowledgeFile("inline.md", "text kept inline", null, 4)));
        agent.setCustomSkills(Collections.singletonList(new SmartAgentKnowledgeFile("skill.md", null, "99990000", 3)));
        return agent;
    }

    @Test
    public void allFilesReadMeansNoNote() {
        assertNull(SmartTestingInputs.unreadableFilesNote(SmartTestingInputs.withFileContents(agentWithStoredFile(), 1)));
        assertNull(SmartTestingInputs.unreadableFilesNote(null));
    }

    @Test
    public void withoutBlobStorageTheNoteNamesTheFilesAndTheSettingsToAdd() {
        SmartTestingInputs.fileSource = (accountId, sha) -> { throw new IllegalStateException("AZURE_STORAGE_CONNECTION_STRING is not configured"); };
        SmartTestingInputs.blobStorageConfigured = () -> false;
        String note = SmartTestingInputs.unreadableFilesNote(SmartTestingInputs.withFileContents(agentWithStoredFile(), 1));
        assertTrue(note.contains("holly-dast-context.md") && note.contains("skill.md"));
        assertFalse("a file kept inline was read", note.contains("inline.md"));
        assertTrue(note.contains("AZURE_STORAGE_CONNECTION_STRING") && note.contains("AZURE_BLOB_CONTAINER"));
    }

    @Test
    public void aFileMissingFromBlobStorageIsNamedAsMissing() {
        SmartTestingInputs.fileSource = (accountId, sha) -> sha.startsWith("abc") ? null : "skill text";
        SmartTestingInputs.blobStorageConfigured = () -> true;
        String note = SmartTestingInputs.unreadableFilesNote(SmartTestingInputs.withFileContents(agentWithStoredFile(), 1));
        assertTrue(note.contains("holly-dast-context.md") && !note.contains("skill.md"));
        assertTrue(note.contains("not in blob storage"));
    }

    @Test
    public void aNewRunClearsTheLastRunsNote() {
        TestingConfigurations.getInstance().setSmartTestingNote("account A's files could not be read");
        TestingConfigurations.getInstance().setSmartTesting(new TestingRun());
        assertNull(TestingConfigurations.getInstance().getSmartTestingNote());
    }
    @Test
    public void anAccountWithoutAModelGetsANote() {
        assertTrue(SmartTestingInputs.noModelNote(Collections.<Map<String, Object>>emptyList()).contains("No model is configured"));
        assertTrue(SmartTestingInputs.noModelNote(null).contains("No model is configured"));
        assertNull(SmartTestingInputs.noModelNote(Collections.singletonList(Collections.<String, Object>singletonMap("name", "m"))));
    }

    @Test
    public void theRunStartLineNamesTheAgentAndCountsButNeverKeysOrFileText() {
        SmartTestingInputs.fileSource = (accountId, sha) -> sha.startsWith("abc") ? "SECRET FILE TEXT" : null;
        SmartAgentConfig agent = SmartTestingInputs.withFileContents(agentWithStoredFile(), 1);
        agent.setProfileName("Holly agent");
        List<Map<String, Object>> models = SmartTestingInputs.agentModels();
        Map<String, Object> model = new HashMap<>();
        model.put("name", "smart-testing");
        model.put("params", Collections.singletonMap("apiKey", "SECRET-KEY"));
        String line = SmartTestingInputs.runStartLine(agent, Collections.singletonList(model));
        assertEquals("Smart testing on: smart agent 'Holly agent' (2/3 file(s) read), 1 model(s) configured", line);
        assertFalse(line.contains("SECRET"));
        assertEquals("Smart testing on: no smart agent, 0 model(s) configured", SmartTestingInputs.runStartLine(null, null));
    }

    @Test
    public void runCountersStartAtZeroForEveryRun() {
        TestingConfigurations config = TestingConfigurations.getInstance();
        config.setSmartTesting(new TestingRun());
        config.countSmartTest(true, false);
        config.countSmartTest(false, true);
        config.countSmartVerification();
        assertEquals("2 smart test(s): 1 vulnerable, 1 skipped; 1 template finding(s) verified by smart testing", config.smartTestingSummary());
        config.setSmartTesting(new TestingRun());
        assertEquals("0 smart test(s): 0 vulnerable, 0 skipped; 0 template finding(s) verified by smart testing", config.smartTestingSummary());
    }
}
