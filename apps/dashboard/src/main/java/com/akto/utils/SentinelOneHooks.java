package com.akto.utils;

import com.akto.dao.AuthTokensDao;
import com.akto.dao.SentinelOneIntegrationDao;
import com.akto.dao.context.Context;
import com.akto.dto.AuthToken;
import com.akto.dto.sentinelone_integration.SentinelOneHooksRun;
import com.akto.dto.sentinelone_integration.SentinelOneHooksRun.Device;
import com.akto.dto.sentinelone_integration.SentinelOneIntegration;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.sentinelone.SentinelOneRemoteOps;
import com.akto.sentinelone.SentinelOneRemoteOps.Agent;
import com.akto.sentinelone.SentinelOneRemoteOps.Task;
import com.akto.util.AuthTokenIds;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Guardrails hooks on Windows devices without the Akto agent: runs akto-hooks-windows.ps1 (akto-gateway,
 * mcp-endpoint-shield/edr/sentinelone) through SentinelOne and reads back what it did.
 */
public class SentinelOneHooks {

    private static final LoggerMaker loggerMaker = new LoggerMaker(SentinelOneHooks.class, LogDb.DASHBOARD);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final int BATCH_SIZE = 150;
    private static final int OUTPUTS_PER_REFRESH = 100;
    private static final int OUTPUT_WAIT_SECONDS = 180; // SentinelOne stores the output a little after the task ends
    private static final int MAX_ITEMS = 200;           // the output comes from a customer's device
    private static final int MAX_TEXT = 200;
    private static final int TOKEN_MONTHS = 24;
    private static final int TOKEN_RENEW_SECONDS = 180 * 24 * 60 * 60;

    /** Guardrail type on the dashboard -> tool in the script's ENABLE_PROMPT_HOOKS_* and ENABLE_MCP_HOOKS_* flags. */
    public static final Map<String, String> TOOLS;
    static {
        Map<String, String> tools = new LinkedHashMap<>();
        tools.put("cursor-hooks", "CURSOR");
        tools.put("claude-cli-hooks", "CLAUDE");
        tools.put("codex-hooks", "CODEX");
        tools.put("gemini-hooks", "GEMINI");
        tools.put("github-cli-hooks", "GITHUB_CLI");
        tools.put("vscode-copilot-hooks", "VSCODE_COPILOT");
        tools.put("opencode-hooks", "OPENCODE");
        TOOLS = Collections.unmodifiableMap(tools);
    }

    private SentinelOneHooks() {
    }

    /** Hooks for the given types, and none for the other tools. IllegalArgumentException has a message for the user. */
    public static String installInput(SentinelOneIntegration integration, Collection<String> types) {
        String url = integration.getDataIngestionUrl() == null ? "" : integration.getDataIngestionUrl().trim().replaceAll("/+$", "");
        // It ends up on a command line on the device.
        if (!url.matches("https://[A-Za-z0-9.-]+(:\\d+)?(/[A-Za-z0-9._~/-]*)?")) {
            throw new IllegalArgumentException("Hooks on Windows need a Data Ingestion Service URL that starts with https://");
        }
        List<String> flags = new ArrayList<>();
        for (Map.Entry<String, String> tool : TOOLS.entrySet()) {
            if (types.contains(tool.getKey())) continue; // on by default
            flags.add("ENABLE_PROMPT_HOOKS_" + tool.getValue() + "=false");
            flags.add("ENABLE_MCP_HOOKS_" + tool.getValue() + "=false");
        }
        return "-ApiToken " + aktoToken(integration) + " -BaseUrl " + url
            + (flags.isEmpty() ? "" : " -Flags " + String.join(",", flags));
    }

    /** The devices' own Akto token. Kept, so that every run uses the same one, until it is revoked or runs out. */
    private static String aktoToken(SentinelOneIntegration integration) {
        String token = integration.getAktoApiToken();
        if (token != null && !token.isEmpty()) {
            AuthToken record = AuthTokensDao.instance.findOne(Filters.eq(AuthToken.ID, AuthTokenIds.idOf(token)));
            if (record != null && AuthToken.STATUS_ACTIVE.equals(record.getStatus())
                    && record.getExpiresAt() > Context.now() + TOKEN_RENEW_SECONDS) {
                return token;
            }
        }
        token = AuthTokenService.createTokenForContextUser(AuthTokenService.defaultName("sentinelone-hooks"),
            Collections.singletonList("GUARDRAIL"), TOKEN_MONTHS).apiToken;
        SentinelOneIntegrationDao.instance.updateOne(new BasicDBObject(),
            Updates.set(SentinelOneIntegration.AKTO_API_TOKEN, token));
        return token;
    }

    /**
     * Starts the script on the targeted Windows devices; offline ones run it once they are back. Returns the
     * new run, also saved, or null when no Windows device is targeted.
     *
     * @param agentIds the targeted devices, null for all
     */
    public static SentinelOneHooksRun start(SentinelOneRemoteOps remote, String feed, Collection<String> agentIds,
                                            boolean remove, Supplier<String> input) throws IOException {
        SentinelOneHooksRun run = new SentinelOneHooksRun();
        for (Agent agent : remote.listWindowsAgents(false)) {
            if (agentIds == null || agentIds.contains(agent.id)) run.getDevices().add(new Device(agent.id, agent.computerName));
        }
        if (run.getDevices().isEmpty()) return null;
        String scriptId = remote.deliverWindowsScript(feed, "hooks");
        String params = input.get(); // after the script is there, because it can create a token

        run.setStartedTs(Context.now());
        run.setRemove(remove);
        IOException error = null;
        for (int i = 0; i < run.getDevices().size(); i += BATCH_SIZE) {
            List<Device> batch = run.getDevices().subList(i, Math.min(i + BATCH_SIZE, run.getDevices().size()));
            List<String> ids = new ArrayList<>();
            for (Device device : batch) ids.add(device.getAgentId());
            try {
                run.getParentTaskIds().add(remote.execute(scriptId, ids,
                    remove ? "Akto guardrails hooks: remove" : "Akto guardrails hooks: install", params));
            } catch (IOException e) {
                error = e;
                loggerMaker.error("SentinelOne hooks: could not start the script: " + e.getMessage(), LogDb.DASHBOARD);
                for (Device device : batch) finish(device, Device.FAILED, "SentinelOne did not start the script");
            }
        }
        if (run.getParentTaskIds().isEmpty()) throw error;
        SentinelOneIntegrationDao.instance.updateOne(new BasicDBObject(), Updates.set(SentinelOneIntegration.HOOKS_RUN, run));
        return run;
    }

    public static boolean isRunning(SentinelOneHooksRun run) {
        return run.getDevices().stream().anyMatch(device -> Device.WAITING.equals(device.getStatus()));
    }

    /** Asks SentinelOne about the devices that were not finished yet, and saves the news. */
    public static void refresh(SentinelOneRemoteOps remote, SentinelOneHooksRun run) throws IOException {
        Map<String, Device> waiting = new HashMap<>();
        for (Device device : run.getDevices()) {
            if (Device.WAITING.equals(device.getStatus())) waiting.put(device.getAgentId(), device);
        }
        if (waiting.isEmpty()) return;

        Map<String, Task> finished = new LinkedHashMap<>(); // by task id
        for (String parent : run.getParentTaskIds()) {
            for (Task task : remote.taskStatuses(parent)) {
                Device device = waiting.get(task.agentId);
                if (device == null) continue;
                switch (task.status.toLowerCase(Locale.ROOT)) {
                    case "completed":
                    case "failed":
                        if (device.getFinishedTs() == 0) device.setFinishedTs(Context.now());
                        if (finished.size() < OUTPUTS_PER_REFRESH) finished.put(task.id, task);
                        break;
                    case "canceled":
                    case "cancelled":
                    case "expired":
                        finish(device, Device.FAILED, "SentinelOne: " + task.status);
                        break;
                    default:
                        break;
                }
            }
        }
        if (!finished.isEmpty()) {
            Map<String, String> outputs = Collections.emptyMap();
            try {
                outputs = remote.fetchStdout(new ArrayList<>(finished.keySet()));
            } catch (IOException e) {
                loggerMaker.error("SentinelOne hooks: could not fetch the output: " + e.getMessage(), LogDb.DASHBOARD);
            }
            for (Task task : finished.values()) {
                Device device = waiting.get(task.agentId);
                JsonNode result = parse(outputs.get(task.id));
                if (result != null) {
                    read(device, result, run.isRemove());
                } else if (Context.now() - device.getFinishedTs() >= OUTPUT_WAIT_SECONDS) {
                    finish(device, Device.FAILED, "completed".equalsIgnoreCase(task.status)
                        ? "The script ended without a result" : "The script failed: " + task.detailedStatus);
                }
            }
        }
        // Not over a newer run that was started meanwhile.
        SentinelOneIntegrationDao.instance.updateOneNoUpsert(
            Filters.eq(SentinelOneIntegration.HOOKS_RUN + "." + SentinelOneHooksRun.STARTED_TS, run.getStartedTs()),
            Updates.set(SentinelOneIntegration.HOOKS_RUN, run));
    }

    private static JsonNode parse(String stdout) {
        int start = stdout == null ? -1 : stdout.indexOf('{');
        if (start < 0) return null;
        try {
            JsonNode result = MAPPER.readTree(stdout.substring(start));
            return result.path("schemaVersion").asInt() == 1 ? result : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void read(Device device, JsonNode result, boolean remove) {
        device.setHooks(texts(result.path("hooks")));
        device.setFailed(texts(result.path("failed")));
        if (!device.getFailed().isEmpty()) finish(device, Device.FAILED, null);
        else if (result.path("action").asText().startsWith("skipped")) finish(device, Device.SKIPPED, null);
        else if (remove) finish(device, Device.REMOVED, null);
        else finish(device, device.getHooks().isEmpty() ? Device.NO_TOOLS : Device.INSTALLED, null);
    }

    private static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        for (JsonNode item : array) {
            if (texts.size() < MAX_ITEMS) texts.add(cut(item.asText()));
        }
        return texts;
    }

    private static void finish(Device device, String status, String message) {
        device.setStatus(status);
        device.setMessage(message == null ? null : cut(message));
        if (device.getFinishedTs() == 0) device.setFinishedTs(Context.now());
    }

    private static String cut(String text) {
        return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
    }
}
