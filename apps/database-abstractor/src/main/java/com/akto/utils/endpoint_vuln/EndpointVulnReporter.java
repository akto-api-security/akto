package com.akto.utils.endpoint_vuln;

import com.akto.action.skill_validation_v3.SkillThreatReporterV3;
import com.akto.dao.context.Context;
import com.akto.dao.monitoring.InstalledAppVulnerabilityDao;
import com.akto.dto.monitoring.InstalledAppVulnerability;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.monitoring.ModuleInfo.ModuleType;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.utils.endpoint_vuln.DeviceStateStore.State;
import com.google.gson.Gson;
import com.mongodb.client.model.Filters;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// On an endpoint device's heartbeat that carries its app list, looks each app version up in installed_app_vulnerabilities
// and keeps one guardrail activity event per device current: raised when vulnerable apps appear or change, closed when gone.
// That collection is filled by the dashboard's Apps tab and by AppVulnerabilityChecker, which looks up the versions a device reports that have no verdict yet. Verdicts never expire.
// An app version with no verdict yet is "unchecked", not clean: it raises nothing and never closes an event raised for that app, until its lookup lands and the device's next app list is judged.
public class EndpointVulnReporter {

    private static final LoggerMaker logger = new LoggerMaker(EndpointVulnReporter.class, LogDb.DB_ABS);
    private static final Gson gson = new Gson();

    public static final String FILTER_ID = "VulnerableInstalledApps";
    public static final String CATEGORY = "Vulnerable Installed Apps";
    public static final String SUB_CATEGORY = "Known CVEs";
    public static final String ENDPOINT_PREFIX = "/vulnerable-apps/";
    public static final String HOST_SUFFIX = ".endpoint.installed-apps";
    public static final String CONTEXT_SOURCE = "ENDPOINT";
    public static final String UPDATED_BY = "Akto vulnerability scan";
    // the collection holds CVE ids only, so every device reports at this fixed severity
    static final String EVENT_SEVERITY = "MEDIUM";
    private static final String METHOD = "APP_SCAN";
    private static final int MAX_APPS_IN_EVENT = 50;
    private static final int MAX_CVES_PER_APP_IN_EVENT = 25;
    private static final int MAX_APPS_IN_OVERVIEW = 20;
    private static final int MAX_APPS_IN_STATE = 100;
    private static final int MAX_LABEL_LENGTH = 80;
    private static final int MAX_ACTOR_LENGTH = 200;
    private static final int LOOKUP_BATCH = 500;
    // comma-separated account ids to limit the feature to; unset (default) or "*" means every account
    private static final String ACCOUNTS_ENV = "ENDPOINT_VULN_APPS_ACCOUNTS";
    // set to false to block the events: nothing is sent to the threat backend and no state is saved, and only what would have been done is logged; unset (default) sends them
    private static final String EVENTS_ENV = "ENDPOINT_VULN_APPS_EVENTS";
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\u([0-9a-fA-F]{4})");
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200b-\\u200f\\u202a-\\u202e\\u2060\\ufeff]");

    // A device's installed-app list as its heartbeat reported it, copied off the request before it is processed in the background.
    public static final class DeviceApps {
        final int accountId;
        final String deviceId, label, actor;
        final List<Map<String, Object>> apps;

        DeviceApps(int accountId, String deviceId, String label, String actor, List<Map<String, Object>> apps) {
            this.accountId = accountId;
            this.deviceId = deviceId;
            this.label = label;
            this.actor = actor;
            this.apps = apps;
        }
    }

    public static class Stats {
        public int appsDistinct, emitted, resolved, unchanged, unchecked, wouldEmit, wouldResolve;

        @Override
        public String toString() {
            return gson.toJson(this);
        }
    }

    public static class AppFinding {
        public String name, version;
        public List<String> cveIds;
    }

    public static class DeviceReport {
        public List<AppFinding> findings = new ArrayList<>();
        public int appsChecked, cveCount;
        public String hash;
    }

    // ---- heartbeat entry points ----

    // One worker, so a slow threat backend never ties up heartbeat threads; a full queue drops the work and the next app-list heartbeat tries again.
    private static final ThreadPoolExecutor EXECUTOR = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(2000), r -> {
                Thread t = new Thread(r, "endpoint-vuln-reporter");
                t.setDaemon(true);
                return t;
            });
    private static final Set<String> QUEUED_DEVICES = ConcurrentHashMap.newKeySet();

    // null for every heartbeat that has nothing to do, which is almost all of them: only app-list heartbeats of enabled accounts count.
    public static DeviceApps captureDeviceApps(ModuleInfo payload) {
        try {
            if (payload == null || payload.getId() == null || payload.getId().isEmpty() || payload.getModuleType() != ModuleType.MCP_ENDPOINT_SHIELD) return null;
            Map<String, Object> additionalData = payload.getAdditionalData();
            if (additionalData == null || !(additionalData.get("installedApps") instanceof List)) return null;
            Integer accountId = Context.accountId.get();
            if (accountId == null || !enabled(accountId, System.getenv(ACCOUNTS_ENV))) return null;

            List<Map<String, Object>> apps = new ArrayList<>();
            for (Object app : (List<?>) additionalData.get("installedApps")) {
                if (app instanceof Map) {
                    Map<String, Object> copy = new HashMap<>();
                    for (Map.Entry<?, ?> e : ((Map<?, ?>) app).entrySet()) copy.put(String.valueOf(e.getKey()), e.getValue());
                    apps.add(copy);
                }
            }
            String label = pathSafe(payload.getName(), MAX_LABEL_LENGTH);
            if (label.isEmpty()) label = pathSafe(payload.getId(), MAX_LABEL_LENGTH);
            String owner = capped(ownerOf(additionalData), MAX_ACTOR_LENGTH);
            return new DeviceApps(accountId, payload.getId(), label, owner.isEmpty() || owner.equals("-") ? label : owner, apps);
        } catch (Exception e) {
            logger.errorAndAddToDb("endpoint vuln capture failed: " + e.getMessage(), LogDb.DB_ABS);
            return null;
        }
    }

    // A device is looked at most once per interval however often its heartbeat carries the app list; per instance, so it only ever skips work.
    private static final int MIN_INTERVAL_SECONDS = 300;
    static final Map<String, Integer> LAST_SUBMITTED = new ConcurrentHashMap<>();
    private static volatile int lastSweepAt;

    // true when the device was accepted less than the interval ago, otherwise records this time
    static boolean tooSoon(String deviceId, int now) {
        Integer last = LAST_SUBMITTED.get(deviceId);
        if (last != null && now - last < MIN_INTERVAL_SECONDS) return true;
        // an entry older than the interval skips nothing, so they are swept out once per interval instead of on every heartbeat
        if (now - lastSweepAt >= MIN_INTERVAL_SECONDS) {
            lastSweepAt = now;
            LAST_SUBMITTED.values().removeIf(at -> now - at >= MIN_INTERVAL_SECONDS);
        }
        LAST_SUBMITTED.put(deviceId, now);
        return false;
    }

    // true when a queued device waited so long that the token it carries may be dead, so the next heartbeat should start over
    static boolean expired(int queuedAt, int now) {
        return now - queuedAt > MIN_INTERVAL_SECONDS;
    }

    // never throws: the heartbeat that triggered this must not be affected
    public static void submitAppVulnerabilities(DeviceApps device, String authToken) {
        if (device == null || !QUEUED_DEVICES.add(device.deviceId)) return;
        if (tooSoon(device.deviceId, Context.now())) {
            QUEUED_DEVICES.remove(device.deviceId);
            count("throttled", 1);
            return;
        }
        int queuedAt = Context.now();
        try {
            EXECUTOR.execute(() -> run(device, authToken, queuedAt));
        } catch (RejectedExecutionException e) {
            QUEUED_DEVICES.remove(device.deviceId);
            LAST_SUBMITTED.remove(device.deviceId);
            count("queueFull", 1);
            logger.warnAndAddToDb("endpoint vuln queue full, device " + device.deviceId + " waits for its next app-list heartbeat", LogDb.DB_ABS);
        }
    }

    private static void run(DeviceApps device, String authToken, int queuedAt) {
        long started = System.currentTimeMillis();
        try {
            Context.accountId.set(device.accountId);
            boolean eventsBlocked = "false".equalsIgnoreCase(System.getenv(EVENTS_ENV));
            if (expired(queuedAt, Context.now())) {
                LAST_SUBMITTED.remove(device.deviceId);
                count("stale", 1);
                return;
            }
            if (!eventsBlocked && (authToken == null || authToken.trim().isEmpty())) {
                LAST_SUBMITTED.remove(device.deviceId);
                count("noToken", 1);
                return;
            }
            Stats stats = new EndpointVulnReporter(new DeviceStateStore(), authToken).process(device, eventsBlocked);
            count("emitted", stats.emitted);
            count("resolved", stats.resolved);
            count("unchanged", stats.unchanged);
            count("unchecked", stats.unchecked);
            // an unchanged device is the common case and is not worth a log row
            if (stats.emitted + stats.resolved + stats.wouldEmit + stats.wouldResolve > 0) {
                logger.infoAndAddToDb("endpoint vuln device=" + device.deviceId + " account=" + device.accountId + " eventsBlocked=" + eventsBlocked + " ms=" + (System.currentTimeMillis() - started) + " " + stats, LogDb.DB_ABS);
            }
        } catch (Throwable t) {
            count("failed", 1);
            if (String.valueOf(t.getMessage()).matches("HTTP 40[13]")) count("authFailed", 1);
            logger.errorAndAddToDb("endpoint vuln run failed account=" + device.accountId + " device=" + device.deviceId + " ms=" + (System.currentTimeMillis() - started) + ": " + t.getMessage(), LogDb.DB_ABS);
        } finally {
            QUEUED_DEVICES.remove(device.deviceId);
            logOutcomesIfDue(Context.now());
            Context.accountId.remove();
        }
    }

    // ---- outcome counts ----

    // How many devices ended each way since the last summary row, so an outage reads as one count instead of a row per device.
    private static final Map<String, AtomicInteger> OUTCOMES = new ConcurrentHashMap<>();
    private static final int SUMMARY_EVERY_SECONDS = 600;
    private static volatile int lastSummaryAt;

    static void count(String outcome, int n) {
        if (n > 0) OUTCOMES.computeIfAbsent(outcome, k -> new AtomicInteger()).addAndGet(n);
    }

    // the counts since the last call, emptied
    static Map<String, Integer> drainOutcomes() {
        Map<String, Integer> counts = new TreeMap<>();
        OUTCOMES.forEach((outcome, n) -> {
            int taken = n.getAndSet(0);
            if (taken > 0) counts.put(outcome, taken);
        });
        return counts;
    }

    // called from the one worker thread, so the check needs no lock
    private static void logOutcomesIfDue(int now) {
        if (now - lastSummaryAt < SUMMARY_EVERY_SECONDS) return;
        lastSummaryAt = now;
        Map<String, Integer> counts = drainOutcomes();
        if (!counts.isEmpty()) logger.infoAndAddToDb("endpoint vuln outcomes since the last summary " + counts, LogDb.DB_ABS);
    }

    static boolean enabled(int accountId, String raw) {
        if (raw == null || raw.trim().isEmpty()) return true;
        Set<String> ids = new HashSet<>(Arrays.asList(raw.trim().split("\\s*,\\s*")));
        return ids.contains("*") || ids.contains(String.valueOf(accountId));
    }

    private static final String[] OWNER_FIELDS = {"username", "userName", "user", "email"};

    private static String ownerOf(Map<String, Object> additionalData) {
        for (String field : OWNER_FIELDS) {
            Object value = additionalData.get(field);
            if (value instanceof String && !((String) value).isEmpty()) return (String) value;
        }
        return null;
    }

    // ---- per-device processing ----

    private final DeviceStateStore stateStore;
    private final String authorization;

    public EndpointVulnReporter(DeviceStateStore stateStore, String authToken) {
        this.stateStore = stateStore;
        this.authorization = SkillThreatReporterV3.bearer(authToken == null ? "" : authToken.trim());
    }

    public Stats process(DeviceApps device, boolean eventsBlocked) throws Exception {
        Stats stats = new Stats();
        Map<String, String[]> apps = distinctApps(device.apps);
        stats.appsDistinct = apps.size();

        Verdicts verdicts = findVerdicts(apps.keySet());
        requestChecks(device.accountId, uncheckedApps(apps, verdicts));
        DeviceReport report = buildReport(apps, verdicts.vulnerable);
        State state = stateStore.get(device.deviceId);
        String endpoint = endpointOf(device.label, device.deviceId);
        String host = device.label + HOST_SUFFIX;
        boolean hasOpen = state != null && state.vulnerable;
        boolean keyChanged = hasOpen && (!device.actor.equals(state.actor) || !endpoint.equals(state.endpoint));

        if (!report.findings.isEmpty()) {
            if (hasOpen && report.hash.equals(state.hash) && !keyChanged) {
                stats.unchanged++;
                return stats;
            }
            if (eventsBlocked) {
                // nothing is stored while events are blocked, so a device is logged again only when what it would report changes
                if (BLOCKED_REPORTED.size() > 100_000) BLOCKED_REPORTED.clear();
                if (!report.hash.equals(BLOCKED_REPORTED.put(device.deviceId, report.hash))) stats.wouldEmit++;
                return stats;
            }
            emit(buildEvent(device.deviceId, device.label, endpoint, device.actor, report, Context.now()));
            // a new user or device name is a new event key; the new event goes first so a failing close cannot hold it back, and the close is retried on the next heartbeat
            if (keyChanged) resolve(state.actor, state.endpoint);
            stateStore.save(device.deviceId, report.hash, true, device.actor, host, endpoint, namesOf(report));
            stats.emitted++;
        } else if (hasOpen && report.appsChecked > 0) {
            // an empty app list is never taken as "all fixed", and neither is an app of the event that is still there at a version nobody has checked
            if (stillUnchecked(state, apps, verdicts)) {
                stats.unchecked++;
                return stats;
            }
            if (eventsBlocked) {
                stats.wouldResolve++;
                return stats;
            }
            resolve(state.actor, state.endpoint);
            stateStore.save(device.deviceId, report.hash, false, state.actor, state.host, state.endpoint, state.appNames);
            stats.resolved++;
        }
        return stats;
    }

    private static final Map<String, String> BLOCKED_REPORTED = new ConcurrentHashMap<>();

    // The app versions of the device that have no verdict yet, as {name, version}.
    private static List<String[]> uncheckedApps(Map<String, String[]> apps, Verdicts verdicts) {
        List<String[]> unchecked = new ArrayList<>();
        for (Map.Entry<String, String[]> app : apps.entrySet()) {
            if (!verdicts.vulnerable.containsKey(app.getKey()) && !verdicts.clean.contains(app.getKey())) unchecked.add(app.getValue());
        }
        return unchecked;
    }

    // Asks for their CVEs to be looked up in the background, so they have a verdict by the device's next app list; tests override it.
    void requestChecks(int accountId, List<String[]> unchecked) {
        if (!unchecked.isEmpty() && AppVulnerabilityChecker.enabled()) AppVulnerabilityChecker.SHARED.enqueue(accountId, unchecked);
    }

    private static List<String> namesOf(DeviceReport report) {
        Set<String> names = new LinkedHashSet<>();
        for (AppFinding f : report.findings) names.add(f.name);
        return new ArrayList<>(names).subList(0, Math.min(MAX_APPS_IN_STATE, names.size()));
    }

    // the device id is part of the endpoint so two devices with the same name and user never share an event
    static String endpointOf(String label, String deviceId) {
        String id = pathSafe(deviceId, MAX_LABEL_LENGTH);
        return ENDPOINT_PREFIX + (label.equals(id) ? id : label + "/" + id);
    }

    private static boolean stillUnchecked(State state, Map<String, String[]> apps, Verdicts verdicts) {
        if (state.appNames == null || state.appNames.isEmpty()) return false;
        for (Map.Entry<String, String[]> app : apps.entrySet()) {
            if (state.appNames.contains(app.getValue()[0]) && !verdicts.clean.contains(app.getKey())) return true;
        }
        return false;
    }

    // The two calls to the threat backend go through the skill reporter's HTTP call with the heartbeat's own token; tests override them.
    void emit(Map<String, Object> event) throws Exception {
        SkillThreatReporterV3.post(SkillThreatReporterV3.THREAT_DETECTION_API_URL,
                gson.toJson(Collections.singletonMap("maliciousEvent", event)), authorization);
    }

    void resolve(String actor, String endpoint) throws Exception {
        // the status route reads the event's context from this header
        SkillThreatReporterV3.post(dashboardBase(SkillThreatReporterV3.THREAT_DETECTION_API_URL) + "/update_malicious_event_status",
                resolveBody(actor, endpoint), authorization, Collections.singletonMap("x-context-source", CONTEXT_SOURCE));
    }

    static String resolveBody(String actor, String endpoint) {
        Map<String, Object> filter = new HashMap<>();
        filter.put("actors", Collections.singletonList(actor));
        filter.put("urls", Collections.singletonList(endpoint));
        filter.put("latestAttack", Collections.singletonList(FILTER_ID));
        Map<String, Object> body = new HashMap<>();
        body.put("filter", filter);
        body.put("status", "FIXED");
        body.put("updatedBy", UPDATED_BY);
        return gson.toJson(body);
    }

    // ".../api/threat_detection/record_malicious_event" -> ".../api/dashboard"
    static String dashboardBase(String recordUrl) {
        int i = recordUrl.indexOf("/threat_detection/");
        // failing here is better than posting the close to a route that does not exist
        if (i <= 0) throw new IllegalStateException("THREAT_DETECTION_API_URL has no /threat_detection/ part to derive the status route from: " + recordUrl);
        return recordUrl.substring(0, i) + "/dashboard";
    }

    // What the shared collection says about a device's apps by "name#version": vulnerable with CVE ids, checked and clean, or absent (unchecked).
    static final class Verdicts {
        final Map<String, List<String>> vulnerable = new HashMap<>();
        final Set<String> clean = new HashSet<>();
    }

    private static Verdicts findVerdicts(Collection<String> keys) {
        Verdicts verdicts = new Verdicts();
        List<String> all = new ArrayList<>(keys);
        for (int i = 0; i < all.size(); i += LOOKUP_BATCH) {
            List<String> chunk = all.subList(i, Math.min(i + LOOKUP_BATCH, all.size()));
            for (InstalledAppVulnerability doc : InstalledAppVulnerabilityDao.instance.findAll(Filters.in(InstalledAppVulnerabilityDao.ID, chunk))) {
                if (doc.isMisconfiguredApp() && doc.getVulnIds() != null && !doc.getVulnIds().isEmpty()) verdicts.vulnerable.put(doc.getId(), doc.getVulnIds());
                else verdicts.clean.add(doc.getId());
            }
        }
        return verdicts;
    }

    private static Map<String, String[]> distinctApps(List<Map<String, Object>> installedApps) {
        Map<String, String[]> apps = new LinkedHashMap<>();
        for (Map<String, Object> raw : installedApps) {
            String name = sanitize(raw.get("name")), version = sanitize(raw.get("version"));
            if (!name.isEmpty() && !version.isEmpty()) apps.putIfAbsent(name + "#" + version, new String[]{name, version});
        }
        return apps;
    }

    // Same cleanup the dashboard applies before it builds an app's key in the collection.
    static String sanitize(Object value) {
        if (value == null) return "";
        Matcher m = UNICODE_ESCAPE.matcher(value.toString());
        StringBuffer decoded = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(decoded, Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(m.group(1), 16))));
        }
        m.appendTail(decoded);
        return INVISIBLE.matcher(decoded).replaceAll("").trim();
    }

    // Text a device supplied that ends up in an event: control and invisible characters removed, capped.
    static String capped(String value, int max) {
        String text = sanitize(value).replaceAll("\\p{Cntrl}", "");
        return text.length() > max ? text.substring(0, max) : text;
    }

    // The same for text that goes into a URL path, which also loses the characters that split one.
    static String pathSafe(String value, int max) {
        return capped(value, max).replaceAll("[/\\\\?#]", "-");
    }

    // The device's vulnerable apps: those whose key is flagged in the collection.
    static DeviceReport buildReport(Map<String, String[]> apps, Map<String, List<String>> vulnerable) {
        DeviceReport report = new DeviceReport();
        Set<String> cveIds = new LinkedHashSet<>();
        report.appsChecked = apps.size();
        for (Map.Entry<String, String[]> app : apps.entrySet()) {
            List<String> ids = vulnerable.get(app.getKey());
            if (ids == null) continue;
            AppFinding finding = new AppFinding();
            finding.name = app.getValue()[0];
            finding.version = app.getValue()[1];
            finding.cveIds = new ArrayList<>(ids);
            Collections.sort(finding.cveIds);
            cveIds.addAll(finding.cveIds);
            report.findings.add(finding);
        }
        report.findings.sort(Comparator.comparingInt((AppFinding f) -> f.cveIds.size()).reversed().thenComparing(f -> f.name));
        report.cveCount = cveIds.size();
        report.hash = hashOf(report.findings);
        return report;
    }

    private static String hashOf(List<AppFinding> findings) {
        List<String> lines = new ArrayList<>();
        for (AppFinding f : findings) lines.add(f.name + "#" + f.version + ":" + String.join(",", f.cveIds));
        Collections.sort(lines);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // The record_malicious_event body for one device; endpoint and host are fixed per device so the backend keeps one row.
    static Map<String, Object> buildEvent(String deviceId, String deviceLabel, String endpoint, String actor, DeviceReport report, int now) {
        List<Map<String, Object>> apps = new ArrayList<>();
        for (AppFinding f : report.findings.subList(0, Math.min(MAX_APPS_IN_EVENT, report.findings.size()))) {
            List<Map<String, Object>> cves = new ArrayList<>();
            for (String id : f.cveIds.subList(0, Math.min(MAX_CVES_PER_APP_IN_EVENT, f.cveIds.size()))) {
                cves.add(Collections.singletonMap("id", id));
            }
            Map<String, Object> app = new LinkedHashMap<>();
            app.put("name", f.name);
            app.put("version", f.version);
            app.put("cveCount", f.cveIds.size());
            app.put("cves", cves);
            apps.add(app);
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("evidence", evidence(report));
        request.put("device", deviceLabel);
        request.put("apps", apps);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("severity", EVENT_SEVERITY);
        response.put("appCount", report.findings.size());
        response.put("cveCount", report.cveCount);
        response.put("detected_at", String.valueOf(now));

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("method", METHOD);
        envelope.put("requestPayload", gson.toJson(request));
        envelope.put("responsePayload", gson.toJson(response));
        envelope.put("ip", actor);
        envelope.put("destIp", actor);
        envelope.put("source", "OTHER");
        envelope.put("type", "http");
        envelope.put("akto_vxlan_id", "");
        envelope.put("path", endpoint);
        envelope.put("requestHeaders", "{}");
        envelope.put("responseHeaders", "{}");
        envelope.put("time", 0);
        envelope.put("akto_account_id", "");
        envelope.put("statusCode", 200);
        envelope.put("status", "OK");

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("policyName", CATEGORY);
        metadata.put("ruleViolated", SUB_CATEGORY);
        metadata.put("reason", report.findings.size() + " installed app(s) with " + report.cveCount + " known CVE(s)");
        metadata.put("overview", overview(report));
        metadata.put("remediation", "Update each listed application to its latest vendor release, or remove it if it is no longer needed. This event closes by itself once the vulnerable versions are gone.");

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("filterId", FILTER_ID);
        event.put("label", "guardrail");
        event.put("detectedAt", (long) now);
        event.put("actor", actor);
        event.put("latestApiIp", actor);
        event.put("latestApiMethod", METHOD);
        event.put("latestApiEndpoint", endpoint);
        event.put("latestApiCollectionId", now);
        event.put("latestApiPayload", gson.toJson(envelope));
        event.put("eventType", "EVENT_TYPE_SINGLE");
        event.put("category", CATEGORY);
        event.put("subCategory", SUB_CATEGORY);
        event.put("severity", EVENT_SEVERITY);
        event.put("type", "Rule-Based");
        event.put("metadata", metadata);
        event.put("successfulExploit", false);
        event.put("host", deviceLabel + HOST_SUFFIX);
        event.put("contextSource", CONTEXT_SOURCE);
        event.put("refId", "vulnapps|" + deviceId + "|" + report.hash.substring(0, 16));
        // the activity table's Evidence column reads this field, not the request payload
        event.put("evidenceLine", evidence(report));
        return event;
    }

    private static String evidence(DeviceReport report) {
        List<String> parts = new ArrayList<>();
        for (AppFinding f : report.findings.subList(0, Math.min(3, report.findings.size()))) {
            parts.add(f.name + " " + f.version + " (" + f.cveIds.size() + " CVEs)");
        }
        String text = String.join(", ", parts);
        return report.findings.size() > 3 ? text + " +" + (report.findings.size() - 3) + " more" : text;
    }

    private static String overview(DeviceReport report) {
        StringBuilder sb = new StringBuilder("Known vulnerabilities were found in " + report.findings.size()
                + " installed application(s) on this device (" + report.cveCount + " CVEs).\n\n");
        for (AppFinding f : report.findings.subList(0, Math.min(MAX_APPS_IN_OVERVIEW, report.findings.size()))) {
            sb.append("- ").append(f.name).append(" ").append(f.version).append(": ").append(f.cveIds.size()).append(" CVEs\n");
        }
        if (report.findings.size() > MAX_APPS_IN_OVERVIEW) {
            sb.append("- and ").append(report.findings.size() - MAX_APPS_IN_OVERVIEW).append(" more\n");
        }
        return sb.toString();
    }
}
