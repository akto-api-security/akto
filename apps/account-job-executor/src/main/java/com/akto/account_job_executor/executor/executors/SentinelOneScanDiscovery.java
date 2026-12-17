package com.akto.account_job_executor.executor.executors;

import com.akto.account_job_executor.executor.executors.SentinelOneRemoteOps.Agent;
import com.akto.account_job_executor.executor.executors.SentinelOneRemoteOps.Task;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.apache.commons.codec.digest.DigestUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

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
    private static final int MAX_SKILLS_PER_DEVICE = 5000;

    private static final int MAX_SKILLS_PER_SCRIPT = 100; // hashes on one command line
    private static final int HASH_PREFIX = 16;
    private static final int MAX_PENDING_SKILLS = 20_000; // per job; the rest waits for the next one
    private static final int SKILL_CHECKS_AT_ONCE = 4; // each can be an LLM call
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    interface Akto {
        void post(String path, Map<String, Object> body) throws IOException;

        List<String> findUncheckedSkills(List<String> keys) throws IOException;

        void validateSkill(Map<String, Object> skill) throws IOException;
    }

    static class Summary {
        int devices, completed, failed, unfinished, badOutput, replayed, replayFailed, dropped, skills;
        int skillsPending, skillsChecked, skillsFailed;

        @Override
        public String toString() {
            return "devices=" + devices + ", completed=" + completed + ", failed=" + failed
                + ", unfinished=" + unfinished + ", badOutput=" + badOutput + ", replayed=" + replayed
                + ", replayFailed=" + replayFailed + ", dropped=" + dropped + ", skills=" + skills
                + ", skillsPending=" + skillsPending + ", skillsChecked=" + skillsChecked
                + ", skillsFailed=" + skillsFailed;
        }
    }

    private final SentinelOneRemoteOps remote;
    private final String feed;
    private final Akto akto;
    private final Runnable heartbeat;
    private final long pollMs;
    private final long maxWaitMs;
    private final long settleMs;
    private final long skillBudgetMs;

    // agent -> key -> hash of the skills whose text Akto still needs
    private final Map<String, Map<String, String>> pendingSkills = new LinkedHashMap<>();
    private boolean skillsUnavailable;

    SentinelOneScanDiscovery(SentinelOneRemoteOps remote, Akto akto, Runnable heartbeat) {
        this(remote, FEED, akto, heartbeat, 3_000, 15 * 60_000, 30_000, 20 * 60_000);
    }

    SentinelOneScanDiscovery(SentinelOneRemoteOps remote, String feed, Akto akto, Runnable heartbeat,
                             long pollMs, long maxWaitMs, long settleMs, long skillBudgetMs) {
        this.remote = remote;
        this.feed = feed;
        this.akto = akto;
        this.heartbeat = heartbeat;
        this.pollMs = pollMs;
        this.maxWaitMs = maxWaitMs;
        this.settleMs = settleMs;
        this.skillBudgetMs = skillBudgetMs;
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
                    parent = remote.execute(scriptId, ids, "Akto Windows MCP/Skill Discovery", "");
                } catch (IOException | RuntimeException e) {
                    logError("could not start the scan on " + ids.size() + " device(s)", e);
                    summary.failed += ids.size();
                    continue;
                }
                started = true;
                List<Task> completed = completed(poll(parent, ids), ids, summary);
                if (!completed.isEmpty()) {
                    readOutputs(completed, (task, stdout) -> {
                        if (replay(task.agentId, stdout, summary)) return;
                        logger.error("SentinelOne Windows discovery: no readable scan output for task " + task.id, LogDb.DASHBOARD);
                        summary.badOutput++;
                        summary.failed++;
                    });
                }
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
            checkSkills(scriptId, summary);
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

    private Collection<Task> poll(String parent, List<String> ids) throws InterruptedException {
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

        return finished.values();
    }

    private static List<Task> completed(Collection<Task> finished, List<String> ids, Summary summary) {
        List<Task> completed = new ArrayList<>();
        for (Task task : finished) {
            if ("completed".equalsIgnoreCase(task.status)) completed.add(task);
            else summary.failed++;
        }
        summary.completed += completed.size();
        summary.unfinished += ids.size() - finished.size();
        return completed;
    }

    private interface OutputReader {
        void read(Task task, String stdout) throws InterruptedException;
    }

    private void readOutputs(List<Task> tasks, OutputReader reader) throws InterruptedException {
        Thread.sleep(settleMs); // the files show up a little after the task completes
        for (int i = 0; i < tasks.size(); i += FETCH_SIZE) {
            List<Task> chunk = tasks.subList(i, Math.min(i + FETCH_SIZE, tasks.size()));
            List<String> ids = new ArrayList<>();
            for (Task task : chunk) ids.add(task.id);
            Map<String, String> outputs = fetch(ids);
            for (Task task : chunk) reader.read(task, outputs.get(task.id));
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

    /** The scan in a script's output, or null when there is none. */
    private static JsonNode parse(String stdout) {
        int start = stdout == null ? -1 : stdout.indexOf('{');
        if (start < 0) return null;
        JsonNode result;
        try {
            result = MAPPER.readTree(stdout.substring(start));
        } catch (IOException | RuntimeException e) {
            return null;
        }
        JsonNode schema = result.path("schemaVersion");
        boolean known = schema.isIntegralNumber() && schema.canConvertToInt() && schema.intValue() == 1;
        return known && result.path("requests").isArray() ? result : null;
    }

    private boolean replay(String agentId, String stdout, Summary summary) throws InterruptedException {
        JsonNode result = parse(stdout);
        if (result == null) return false;
        JsonNode requests = result.path("requests");
        summary.skills += result.path("skills").size();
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
                if (path.equals("updateModuleInfoForHeartbeat") && body.at("/moduleInfo/additionalData").isObject()) {
                    // The dashboard shows which tool runs Akto on a device without the agent.
                    ((ObjectNode) body.at("/moduleInfo/additionalData")).put("reportedBy", "sentinelone");
                }
                akto.post(path, MAPPER.convertValue(body, BODY));
                summary.replayed++;
            } catch (IOException | RuntimeException e) {
                if (summary.replayFailed++ == 0) logError("Akto rejected " + path, e);
            }
            if ((summary.replayed + summary.replayFailed) % 25 == 0) heartbeat.run();
        }
        findUncheckedSkills(agentId, result.path("skills"), summary);
        return true;
    }

    /** What makes a skill of a device the same one in the next scan. Hashed, because the parts come from the device. */
    private static String skillKey(JsonNode skill) {
        JsonNode request = skill.path("request");
        return DigestUtils.sha256Hex(request.path("collectionName").asText() + "\n" + request.path("filePath").asText()
            + "\n" + skill.path("hash").asText());
    }

    private void findUncheckedSkills(String agentId, JsonNode skills, Summary summary) {
        Map<String, String> hashes = new LinkedHashMap<>();
        for (JsonNode skill : skills) {
            String hash = skill.path("hash").asText();
            if (HASH.matcher(hash).matches() && hashes.size() < MAX_SKILLS_PER_DEVICE) hashes.put(skillKey(skill), hash);
        }
        if (hashes.isEmpty() || skillsUnavailable || summary.skillsPending >= MAX_PENDING_SKILLS) return;
        try {
            hashes.keySet().retainAll(new HashSet<>(akto.findUncheckedSkills(new ArrayList<>(hashes.keySet()))));
        } catch (IOException | RuntimeException e) {
            // Not deployed yet or down: skills are reported by name only, the rest goes on.
            logError("could not find out which skills are unchecked, skipping skill checks", e);
            skillsUnavailable = true;
            return;
        }
        if (hashes.isEmpty()) return;
        pendingSkills.put(agentId, hashes);
        summary.skillsPending += hashes.size();
    }

    /**
     * Runs the script again for the texts of the skills Akto does not know yet, and has them checked. A first
     * scan can find hundreds, so this stops after a while and the next job goes on with the rest. The order is
     * random, so skills that keep failing do not hold up the others.
     */
    private void checkSkills(String scriptId, Summary summary) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(skillBudgetMs);
        ExecutorService checks = Executors.newFixedThreadPool(SKILL_CHECKS_AT_ONCE);
        try {
            while (!pendingSkills.isEmpty() && System.nanoTime() < end) {
                List<String> agents = new ArrayList<>(pendingSkills.keySet());
                Collections.shuffle(agents);
                agents = agents.subList(0, Math.min(BATCH_SIZE, agents.size()));
                Set<String> wanted = new LinkedHashSet<>();
                List<String> asked = new ArrayList<>();
                for (String agent : agents) {
                    if (wanted.size() >= MAX_SKILLS_PER_SCRIPT) break;
                    List<String> hashes = new ArrayList<>(pendingSkills.get(agent).values());
                    Collections.shuffle(hashes);
                    for (String hash : hashes) {
                        if (wanted.size() < MAX_SKILLS_PER_SCRIPT) wanted.add(hash.substring(0, HASH_PREFIX));
                    }
                    asked.add(agent);
                }
                Collection<Task> finished;
                try {
                    finished = poll(remote.execute(scriptId, asked, "Akto Windows skill check",
                        "-Skills " + String.join(",", wanted)), asked);
                } catch (IOException | RuntimeException e) {
                    logError("could not start the skill check", e);
                    return;
                }
                List<Task> completed = new ArrayList<>();
                for (Task task : finished) {
                    if ("completed".equalsIgnoreCase(task.status)) completed.add(task);
                    else pendingSkills.remove(task.agentId);
                }
                Set<String> answered = new HashSet<>();
                for (Task task : completed) answered.add(task.agentId);
                if (completed.isEmpty()) {
                    pendingSkills.keySet().removeAll(asked);
                    continue;
                }
                int before = summary.skillsChecked + summary.skillsFailed;
                readOutputs(completed, (task, stdout) -> validateSkills(task.agentId, parse(stdout), checks, end, summary));
                if (summary.skillsChecked + summary.skillsFailed == before) return; // no device sent a text: no use going on
                for (String agent : asked) {
                    Map<String, String> left = pendingSkills.get(agent);
                    // Asked for once per job, whether the device had it or not.
                    if (left != null) left.values().removeIf(hash -> wanted.contains(hash.substring(0, HASH_PREFIX)));
                    if (left == null || left.isEmpty() || !answered.contains(agent)) pendingSkills.remove(agent);
                }
            }
        } finally {
            checks.shutdownNow();
        }
    }

    private void validateSkills(String agentId, JsonNode scan, ExecutorService checks, long end, Summary summary)
            throws InterruptedException {
        Map<String, String> pending = pendingSkills.get(agentId);
        if (scan == null || pending == null) return;
        List<Future<?>> running = new ArrayList<>();
        for (JsonNode skill : scan.path("skills")) {
            String key = skillKey(skill);
            if (skill.path("request").path("skillContent").asText().isEmpty()) continue;
            if (pending.remove(key) == null) continue; // not asked for, or the same file twice
            Map<String, Object> body = MAPPER.convertValue(skill.path("request"), BODY);
            body.put("skillKey", key);
            running.add(checks.submit(() -> {
                if (System.nanoTime() < end) akto.validateSkill(body);
                else throw new TimeoutException();
                return null;
            }));
        }
        for (Future<?> check : running) {
            while (true) {
                heartbeat.run();
                try {
                    check.get(10, TimeUnit.SECONDS);
                    summary.skillsChecked++;
                } catch (TimeoutException e) {
                    continue;
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof TimeoutException) break; // out of time, left for the next job
                    if (summary.skillsFailed++ == 0) {
                        logger.error("SentinelOne Windows discovery: a skill could not be checked: "
                            + e.getCause().getMessage(), LogDb.DASHBOARD);
                    }
                }
                break;
            }
        }
    }
}
