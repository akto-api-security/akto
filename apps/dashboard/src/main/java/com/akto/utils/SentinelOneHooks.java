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
import com.akto.sentinelone.SentinelOneRemoteOps.Platform;
import com.akto.sentinelone.SentinelOneRemoteOps.Task;
import com.akto.util.AuthTokenIds;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Guardrails hooks on Windows and macOS devices without the Akto agent. Runs the platform script (akto-gateway,
 * mcp-endpoint-shield/edr/sentinelone) through SentinelOne and reads back what it did.
 */
public class SentinelOneHooks {

    private static final LoggerMaker loggerMaker = new LoggerMaker(SentinelOneHooks.class, LogDb.DASHBOARD);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final int BATCH_SIZE = 150;
    private static final int OUTPUTS_PER_REFRESH = 100;
    private static final int OUTPUT_WAIT_SECONDS = 180; // SentinelOne stores the output a little after the task ends
    private static final int MAX_ITEMS = 200;           // the output comes from a customer's device
    private static final int MAX_TEXT = 400;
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
        tools.put("kiro-cli-hooks", "KIRO_CLI");
        tools.put("pi-hooks", "PI");
        TOOLS = Collections.unmodifiableMap(tools);
    }

    private SentinelOneHooks() {
    }

    private static boolean supports(Platform platform, String type) {
        if ("pi-hooks".equals(type) || "kiro-cli-hooks".equals(type)) return platform == Platform.MACOS;
        if ("vscode-copilot-hooks".equals(type)) return platform == Platform.WINDOWS;
        return TOOLS.containsKey(type);
    }

    static String origin(SentinelOneIntegration integration, Platform platform) {
        String url = integration.getDataIngestionUrl() == null ? "" : integration.getDataIngestionUrl().trim().replaceAll("/+$", "");
        String pattern = platform == Platform.MACOS
            ? "https://[a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?(\\.[a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?)*"
            : "https://[A-Za-z0-9.-]+(:\\d+)?(/[A-Za-z0-9._~/-]*)?";
        if (!url.matches(pattern)) {
            throw new IllegalArgumentException("Enter a valid HTTPS Data Ingestion Service URL for " + platform.label);
        }
        return url;
    }

    static String installInput(Platform platform, String url, String token, Collection<String> types) {
        if (!token.matches("[A-Za-z0-9_.-]+")) throw new IllegalArgumentException("Invalid Akto token");
        List<String> flags = new ArrayList<>();
        for (Map.Entry<String, String> tool : TOOLS.entrySet()) {
            if (!supports(platform, tool.getKey()) || types.contains(tool.getKey())) continue;
            flags.add("ENABLE_PROMPT_HOOKS_" + tool.getValue() + "=false");
            flags.add("ENABLE_MCP_HOOKS_" + tool.getValue() + "=false");
        }
        return "-ApiToken " + token + " -BaseUrl " + url
            + (flags.isEmpty() ? "" : " -Flags " + String.join(",", flags));
    }

    /** The devices' own Akto token. Kept, so that every run uses the same one, until it is revoked or runs out. */
    static String aktoToken(SentinelOneIntegration integration) {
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

    /** Deliver both scripts before starting any batches. Missing feeds stay on the legacy path. */
    public static SentinelOneHooksRun start(SentinelOneRemoteOps remote, SentinelOneIntegration integration,
            Collection<String> types, Collection<String> agentIds, boolean remove,
            Function<Platform, String> feed) throws IOException {
        Map<Platform, List<Device>> targets = new LinkedHashMap<>();
        Map<Platform, String> scripts = new LinkedHashMap<>();
        Map<Platform, String> urls = new LinkedHashMap<>();
        FileNotFoundException missing = null;
        for (Platform platform : Platform.values()) {
            if (!remove && types.stream().noneMatch(type -> supports(platform, type))) continue;
            List<Device> devices = new ArrayList<>();
            for (Agent agent : remote.listAgents(platform, false)) {
                if (agentIds == null || agentIds.contains(agent.id)) {
                    Device device = new Device(agent.id, agent.computerName);
                    device.setPlatform(platform.label);
                    devices.add(device);
                }
            }
            if (devices.isEmpty()) continue;
            try {
                scripts.put(platform, remote.deliverScript(platform, feed.apply(platform), "hooks"));
            } catch (FileNotFoundException e) {
                missing = e;
                if (!remove) continue;
                for (Device device : devices) finish(device, Device.FAILED, "Removal package unavailable");
            }
            if (!remove) urls.put(platform, origin(integration, platform));
            targets.put(platform, devices);
        }
        if (scripts.isEmpty()) {
            if (missing != null) throw missing;
            return null;
        }

        // Create at most one token, only after validating all selected platforms.
        String token = remove ? "" : aktoToken(integration);
        SentinelOneHooksRun run = new SentinelOneHooksRun();
        run.setStartedTs(Context.now());
        run.setRemove(remove);
        for (Map.Entry<Platform, List<Device>> entry : targets.entrySet()) {
            Platform platform = entry.getKey();
            List<Device> devices = entry.getValue();
            run.getDevices().addAll(devices);
            if (!scripts.containsKey(platform)) continue;
            String params = remove ? "-Uninstall" : installInput(platform, urls.get(platform), token, types);
            for (int i = 0; i < devices.size(); i += BATCH_SIZE) {
                List<Device> batch = devices.subList(i, Math.min(i + BATCH_SIZE, devices.size()));
                List<String> ids = new ArrayList<>();
                for (Device device : batch) ids.add(device.getAgentId());
                try {
                    run.getParentTaskIds().add(remote.execute(scripts.get(platform), ids,
                        "Akto " + platform.label + " guardrails hooks " + (remove ? "removal" : "installation"), params));
                } catch (IOException e) {
                    // Console errors can echo inputParams. Never log or return that body.
                    loggerMaker.error("SentinelOne could not start " + platform.label + " hooks", LogDb.DASHBOARD);
                    for (Device device : batch) finish(device, Device.FAILED, "SentinelOne did not start the script");
                }
            }
        }
        if (run.getParentTaskIds().isEmpty()) throw new IOException("SentinelOne could not start the hooks job");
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
                        ? "The script ended without a result" : "The script failed without a result");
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
        device.setNeedsTrust(texts(result.path("needsTrust")));
        device.setFailed(texts(result.path("failed")));
        if (!device.getFailed().isEmpty()) {
            List<String> reasons = texts(result.path("errors")); // older scripts do not send them
            finish(device, Device.FAILED, reasons.isEmpty() ? null : String.join("; ", reasons));
        }
        else if (result.path("action").asText().startsWith("skipped")) finish(device, Device.SKIPPED, null);
        else if (remove) finish(device, Device.REMOVED, null);
        else if (!device.getNeedsTrust().isEmpty()) finish(device, Device.NEEDS_TRUST, null);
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
