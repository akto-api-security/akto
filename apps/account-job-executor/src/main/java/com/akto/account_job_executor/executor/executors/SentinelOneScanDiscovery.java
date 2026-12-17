package com.akto.account_job_executor.executor.executors;

import com.akto.account_job_executor.executor.executors.SentinelOneRemoteOps.Agent;
import com.akto.account_job_executor.executor.executors.SentinelOneRemoteOps.Task;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.commons.codec.digest.DigestUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

class SentinelOneScanDiscovery {
    private static final LoggerMaker logger = new LoggerMaker(SentinelOneScanDiscovery.class, LogDb.DASHBOARD);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> BODY = new TypeReference<Map<String, Object>>() {};
    // Written by pkgbuild-scripts/build_edr_windows_package.ps1 in akto-gateway.
    private static final String FEED = System.getenv().getOrDefault("AKTO_SENTINELONE_FEED_URL",
        "https://akto-endpoint-agents.s3.us-east-1.amazonaws.com/atlas-installers/sentinelone-windows/latest.json");
    private static final int BATCH_SIZE = 150;
    private static final int FETCH_SIZE = 20; // bounds how many outputs are in memory
    private static final int MAX_REQUESTS = 2000;

    interface Replayer {
        void post(String path, Map<String, Object> body) throws IOException;
    }

    static class Summary {
        int devices, completed, failed, unfinished, badOutput, replayed, replayFailed, dropped, skills;

        @Override
        public String toString() {
            return "devices=" + devices + ", completed=" + completed + ", failed=" + failed
                + ", unfinished=" + unfinished + ", badOutput=" + badOutput + ", replayed=" + replayed
                + ", replayFailed=" + replayFailed + ", dropped=" + dropped + ", skills=" + skills;
        }
    }

    private final SentinelOneRemoteOps remote;
    private final String feed;
    private final Replayer replayer;
    private final Runnable heartbeat;
    private final long pollMs;
    private final long maxWaitMs;
    private final long settleMs;

    SentinelOneScanDiscovery(SentinelOneRemoteOps remote, Replayer replayer, Runnable heartbeat) {
        this(remote, FEED, replayer, heartbeat, 3_000, 15 * 60_000, 30_000);
    }

    SentinelOneScanDiscovery(SentinelOneRemoteOps remote, String feed, Replayer replayer, Runnable heartbeat,
                             long pollMs, long maxWaitMs, long settleMs) {
        this.remote = remote;
        this.feed = feed;
        this.replayer = replayer;
        this.heartbeat = heartbeat;
        this.pollMs = pollMs;
        this.maxWaitMs = maxWaitMs;
        this.settleMs = settleMs;
    }

    Summary run() {
        Summary summary = new Summary();
        try {
            List<Agent> agents = remote.listActiveWindowsAgents();
            summary.devices = agents.size();
            if (agents.isEmpty()) return summary;
            String scriptId = scriptId();
            boolean started = false;
            for (int i = 0; i < agents.size(); i += BATCH_SIZE) {
                if (Thread.currentThread().isInterrupted()) return summary;
                if (i > 0) heartbeat.run();
                List<String> ids = new ArrayList<>();
                for (Agent agent : agents.subList(i, Math.min(i + BATCH_SIZE, agents.size()))) {
                    ids.add(agent.id);
                }
                String parent;
                try {
                    parent = remote.execute(scriptId, ids, "Akto Windows MCP/Skill Discovery");
                } catch (IOException | RuntimeException e) {
                    logError("could not start the scan on " + ids.size() + " device(s)", e);
                    summary.failed += ids.size();
                    continue;
                }
                started = true;
                List<String> completed = poll(parent, ids, summary);
                if (!completed.isEmpty()) readOutputs(completed, summary);
            }
            if (!started) {
                throw new IllegalStateException("SentinelOne failed to start every Windows discovery batch.");
            }
            if (summary.badOutput == summary.completed) {
                throw new IllegalStateException("No device returned readable scanner output (" + summary + ").");
            }
            if (summary.replayFailed > 0 && summary.replayed == 0) {
                throw new IllegalStateException("Akto rejected every request from SentinelOne Windows discovery ("
                    + summary.replayFailed + ").");
            }
            return summary;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return summary;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to look up the Windows agents or deliver the discovery script: "
                + e.getMessage(), e);
        } finally {
            logger.info("SentinelOne Windows discovery: " + summary, LogDb.DASHBOARD);
        }
    }

    /** The current script in the customer's script library; uploaded first when it is not there yet. */
    private String scriptId() throws IOException {
        JsonNode script = MAPPER.readTree(remote.downloadPublic(feed)).path("discover");
        String name = script.path("name").asText("");
        if (!name.matches("akto-discover-windows-[A-Za-z0-9._+-]+\\.ps1")) {
            throw new IOException("Unexpected discovery script in " + feed);
        }
        String id = remote.findScriptId(name);
        if (id != null) return id;
        byte[] content = remote.downloadPublic(script.path("url").asText(""));
        if (!DigestUtils.sha256Hex(content).equals(script.path("sha256").asText())) {
            throw new IOException("Wrong checksum for " + name);
        }
        id = remote.uploadWindowsScript(name, content);
        logger.info("SentinelOne Windows discovery: uploaded " + name, LogDb.DASHBOARD);
        return id;
    }

    private List<String> poll(String parent, List<String> ids, Summary summary) throws InterruptedException {
        Map<String, Task> finished = new LinkedHashMap<>();
        long start = System.nanoTime();
        boolean pollFailing = false;
        while (true) {
            heartbeat.run();
            try {
                for (Task task : remote.taskStatuses(parent)) {
                    if (!ids.contains(task.agentId)) continue;
                    switch (task.status.toLowerCase(Locale.ROOT)) {
                        case "completed":
                        case "failed":
                        case "canceled":
                        case "cancelled":
                        case "expired":
                            finished.put(task.agentId, task);
                            break;
                        default:
                            break;
                    }
                }
                pollFailing = false;
            } catch (IOException | RuntimeException e) {
                // Usually transient: log the first of a row and try again on the next tick.
                if (!pollFailing) logError("could not read the task status", e);
                pollFailing = true;
            }
            long remaining = maxWaitMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            if (finished.size() == ids.size() || remaining <= 0) break;
            Thread.sleep(Math.min(pollMs, remaining));
            if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= maxWaitMs) break;
        }

        List<String> completed = new ArrayList<>();
        for (Task task : finished.values()) {
            if ("completed".equalsIgnoreCase(task.status)) completed.add(task.id);
            else summary.failed++;
        }
        summary.completed += completed.size();
        summary.unfinished += ids.size() - finished.size();
        return completed;
    }

    private void readOutputs(List<String> tasks, Summary summary) throws InterruptedException {
        Thread.sleep(settleMs); // the files show up a little after the task completes
        for (int i = 0; i < tasks.size(); i += FETCH_SIZE) {
            List<String> chunk = tasks.subList(i, Math.min(i + FETCH_SIZE, tasks.size()));
            Map<String, String> outputs = fetch(chunk);
            for (String id : chunk) {
                if (!replay(outputs.get(id), summary)) {
                    logger.error("SentinelOne Windows discovery: no readable scan output for task " + id, LogDb.DASHBOARD);
                    summary.badOutput++;
                    summary.failed++;
                }
            }
        }
    }

    private Map<String, String> fetch(List<String> tasks) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            heartbeat.run();
            try {
                return remote.fetchStdout(tasks);
            } catch (IOException | RuntimeException e) {
                logError("could not fetch the scan output (attempt " + attempt + ")", e);
                if (attempt == 3) return Collections.emptyMap();
                Thread.sleep(settleMs);
            }
        }
    }

    private static void logError(String what, Exception e) {
        logger.error("SentinelOne Windows discovery: " + what + ": " + e.getMessage(), LogDb.DASHBOARD);
    }

    private boolean replay(String stdout, Summary summary) throws InterruptedException {
        int start = stdout == null ? -1 : stdout.indexOf('{');
        if (start < 0) return false;
        JsonNode result;
        try {
            result = MAPPER.readTree(stdout.substring(start));
        } catch (IOException | RuntimeException e) {
            return false;
        }
        JsonNode schema = result.path("schemaVersion");
        JsonNode requests = result.path("requests");
        if (!schema.isIntegralNumber() || !schema.canConvertToInt() || schema.intValue() != 1
                || !requests.isArray()) return false;

        // Validating skill texts needs a second, full scan. For now we only count hashes.
        if (result.path("skills").isArray()) summary.skills += result.path("skills").size();
        summary.dropped += Math.max(0, requests.size() - MAX_REQUESTS);
        for (int i = 0; i < Math.min(requests.size(), MAX_REQUESTS); i++) {
            if (Thread.interrupted()) throw new InterruptedException();
            JsonNode request = requests.get(i);
            String path = request.path("path").asText();
            JsonNode body = request.path("body");
            if (!body.isObject() || !("createCollectionForHostAndVpc".equals(path)
                    || "updateModuleInfoForHeartbeat".equals(path))) {
                summary.dropped++;
                continue;
            }
            try {
                replayer.post(path, MAPPER.convertValue(body, BODY));
                summary.replayed++;
            } catch (IOException | RuntimeException e) {
                if (summary.replayFailed++ == 0) logError("Akto rejected " + path, e);
            }
            if ((summary.replayed + summary.replayFailed) % 25 == 0) heartbeat.run();
        }
        return true;
    }
}
