package com.akto.testing.smart_testing;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import com.akto.dao.agents.AgentModelDao;
import com.akto.dao.context.Context;
import com.akto.dao.test_editor.YamlTemplateDao;
import com.akto.dto.agents.Model;
import com.akto.dto.test_editor.YamlTemplate;
import com.akto.dto.testing.SmartAgentConfig;
import com.akto.dto.testing.SmartAgentKnowledgeFile;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.utils.blob.AzureBlobClient;
import com.mongodb.client.model.Filters;

/**
 * What smart testing needs, read by this module from its own database, so smart testing makes no call to Akto
 * (no cyborg, no database-abstractor): the template's YAML, the account's models, the smart agent's file contents and
 * the account id. Everything is read for the account the run is for (Context.accountId).
 */
public final class SmartTestingInputs {

    private static final LoggerMaker loggerMaker = new LoggerMaker(SmartTestingInputs.class, LogDb.TESTING);

    // the template's YAML by "<account>:<template id>"; a template id names the same YAML for the whole run
    private static final Map<String, String> templates = new ConcurrentHashMap<>();

    // where data comes from; tests replace them
    static Function<String, String> templateSource = id -> {
        YamlTemplate template = YamlTemplateDao.instance.findOne(Filters.eq("_id", id));
        return template != null ? template.getContent() : null;
    };
    static Supplier<List<Model>> modelSource = () -> AgentModelDao.instance.findAll(Filters.empty());
    static BiFunction<Integer, String, String> fileSource = (accountId, sha256) -> {
        byte[] data = AzureBlobClient.getInstance().download(AzureBlobClient.buildBlobName(accountId, sha256));
        return data != null ? new String(data, StandardCharsets.UTF_8) : null;
    };

    private SmartTestingInputs() {}

    /** A new run starts: nothing read for an earlier run (maybe another account's) is reused. */
    public static void newRun() {
        templates.clear();
    }

    /** The run's choice about memory of earlier scans, sent as useMemory; null sends nothing (smart testing's default). */
    public static Map<String, Object> withMemoryChoice(Map<String, Object> inputs, Boolean useMemory) {
        if (inputs != null && useMemory != null) inputs.put("useMemory", useMemory);
        return inputs;
    }

    /** The request fields for one smart test: the template, the account's models and the account id. */
    public static Map<String, Object> forTest(String testSubType, List<Map<String, Object>> agentModels) {
        Integer accountId = Context.accountId.get();
        Map<String, Object> inputs = new HashMap<>();
        inputs.put("accountId", accountId);
        inputs.put("agentModels", agentModels);
        if (testSubType != null) {
            String key = accountId + ":" + testSubType;
            String yaml = templates.get(key);
            if (yaml == null) {
                yaml = templateSource.apply(testSubType);
                if (yaml != null) templates.put(key, yaml);
            }
            inputs.put("template", yaml);
        }
        return inputs;
    }

    /** The account's models, as smart testing reads them ({name, type, params}); empty when none is set up. */
    public static List<Map<String, Object>> agentModels() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            for (Model model : modelSource.get()) {
                if (model == null) continue;
                Map<String, Object> one = new HashMap<>();
                one.put("name", model.getName());
                one.put("type", model.getType() != null ? model.getType().name() : null);
                one.put("params", model.getParams() != null ? model.getParams() : Collections.emptyMap());
                out.add(one);
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Smart testing: could not read the account's models: " + e.getMessage(), LogDb.TESTING);
        }
        return out;
    }

    /**
     * The smart agent with its files' text filled in (they are kept in blob storage, saved by their sha256): a copy,
     * the run's own agent is not changed. A file that can't be read is sent without content and smart testing leaves
     * it out, as it would any file it can't read.
     */
    public static SmartAgentConfig withFileContents(SmartAgentConfig agent, int accountId) {
        if (agent == null) return null;
        SmartAgentConfig copy = new SmartAgentConfig();
        copy.setProfileId(agent.getProfileId());
        copy.setProfileName(agent.getProfileName());
        copy.setSkills(agent.getSkills());
        copy.setAllowCreateIdentities(agent.getAllowCreateIdentities());
        copy.setInstructions(agent.getInstructions());
        copy.setKnowledgeLinks(agent.getKnowledgeLinks());
        copy.setKnowledgeFiles(filled(agent.getKnowledgeFiles(), accountId));
        copy.setCustomSkills(filled(agent.getCustomSkills(), accountId));
        return copy;
    }

    private static List<SmartAgentKnowledgeFile> filled(List<SmartAgentKnowledgeFile> files, int accountId) {
        List<SmartAgentKnowledgeFile> out = new ArrayList<>();
        if (files == null) return out;
        for (SmartAgentKnowledgeFile file : files) {
            if (file == null) continue;
            String content = file.getContent();
            if (content == null && file.getSha256() != null) {
                try {
                    content = fileSource.apply(accountId, file.getSha256());
                } catch (Exception e) {
                    content = null; // reported once for the run by unreadableFilesNote
                }
            }
            out.add(new SmartAgentKnowledgeFile(file.getName(), content, file.getSha256(), file.getSize()));
        }
        return out;
    }

    /**
     * Null when every stored file of the agent was read; otherwise one sentence naming the files that weren't and why,
     * for the run's log and for each smart test's steps, so a run that tested without them never looks like one that
     * used them.
     */
    public static String unreadableFilesNote(SmartAgentConfig filledAgent) {
        if (filledAgent == null) return null;
        List<String> names = new ArrayList<>();
        for (List<SmartAgentKnowledgeFile> files : Arrays.asList(filledAgent.getKnowledgeFiles(), filledAgent.getCustomSkills())) {
            if (files == null) continue;
            for (SmartAgentKnowledgeFile file : files) {
                if (file != null && file.getContent() == null && file.getSha256() != null) names.add(file.getName());
            }
        }
        if (names.isEmpty()) return null;
        String why = blobStorageConfigured.get()
                ? "they are not in blob storage"
                : "blob storage is not set up for the testing module (" + AzureBlobClient.CONNECTION_ENV + " and "
                        + AzureBlobClient.CONTAINER_ENV + ", the same values the dashboard uses)";
        return "The smart agent's file(s) " + String.join(", ", names) + " could not be read, so this test ran without them: " + why + ".";
    }

    /** Null when the account has a model; otherwise why its smart tests can't be judged. */
    public static String noModelNote(List<Map<String, Object>> agentModels) {
        if (agentModels != null && !agentModels.isEmpty()) return null;
        return "No model is configured for this account (its agent models), so smart testing cannot judge results: "
                + "every smart test is reported as not vulnerable until a model is added.";
    }

    /** The run's smart testing setup in one line, for the run's log (names and counts only, never keys or file text). */
    public static String runStartLine(SmartAgentConfig filledAgent, List<Map<String, Object>> agentModels) {
        String agent = "no smart agent";
        if (filledAgent != null) {
            int total = 0, read = 0;
            for (List<SmartAgentKnowledgeFile> files : Arrays.asList(filledAgent.getKnowledgeFiles(), filledAgent.getCustomSkills())) {
                if (files == null) continue;
                for (SmartAgentKnowledgeFile file : files) {
                    if (file == null) continue;
                    total++;
                    if (file.getContent() != null) read++;
                }
            }
            agent = "smart agent '" + filledAgent.getProfileName() + "' (" + read + "/" + total + " file(s) read)";
        }
        int models = agentModels != null ? agentModels.size() : 0;
        return "Smart testing on: " + agent + ", " + models + " model(s) configured";
    }

    static Supplier<Boolean> blobStorageConfigured = () -> {
        String connection = System.getenv(AzureBlobClient.CONNECTION_ENV);
        return connection != null && !connection.trim().isEmpty();
    };
}
