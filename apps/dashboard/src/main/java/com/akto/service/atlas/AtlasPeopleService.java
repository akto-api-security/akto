package com.akto.service.atlas;

import com.akto.action.AgenticObserveAction;
import com.akto.action.threat_detection.HostSeverityCount;
import com.akto.dao.ApiInfoDao;
import com.akto.dao.McpAuditInfoDao;
import com.akto.dao.context.Context;
import com.akto.dto.monitoring.ModuleInfo;
import com.akto.dto.ApiCollection;
import com.akto.dto.ApiInfo;
import com.akto.dto.DeviceTag;
import com.akto.dto.EndpointShieldSettings;
import com.akto.dto.GuardrailPolicies;
import com.akto.dto.McpAuditInfo;
import com.akto.dto.PlatformShieldConfig;
import com.akto.dto.traffic.CollectionTags;
import com.akto.mcp.McpRequestResponseUtils;
import com.akto.service.insights.InsightDataBundle;
import com.akto.service.insights.InsightUtil;
import com.akto.service.insights.InsightUtil.GovernanceBucket;
import com.akto.util.AgenticObserveUtil;
import com.akto.util.Constants;
import com.akto.util.McpClientRegistry;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.RiskScoreExplainer;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.bson.Document;
import org.bson.conversions.Bson;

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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AtlasPeopleService {

    public static final String HEALTH_HEALTHY = "healthy";
    public static final String HEALTH_OUTDATED = "outdated";
    public static final String HEALTH_OFFLINE = "offline";

    public static final String MODE_ENFORCE = "enforce";
    public static final String MODE_MONITOR = "monitor";
    public static final String MODE_NONE = "none";

    public static final String CAT_AGENTS = "agents";
    public static final String CAT_IDE = "ide";
    public static final String CAT_MCP = "mcp";
    public static final String CAT_BROWSER = "browser";
    public static final String CAT_PLUGIN = "plugin";
    public static final String CAT_SKILL = "skill";
    public static final int MAX_SKILLS_PER_TOOL = 1000;
    public static final List<String> CATEGORIES = Arrays.asList(CAT_AGENTS, CAT_IDE, CAT_MCP, CAT_BROWSER);

    public static final String OS_MAC = "macos";
    public static final String OS_WINDOWS = "windows";
    public static final String OS_LINUX = "linux";
    public static final String OS_UNKNOWN = "unknown";
    public static final List<String> OS_ORDER = Arrays.asList(OS_MAC, OS_WINDOWS, OS_LINUX, OS_UNKNOWN);

    public static final List<String> SEVERITIES = Arrays.asList("critical", "high", "medium", "low");
    // Violation counts on devices and employees cover this many seconds (7 days).
    public static final int VIOLATION_WINDOW_SECONDS = 7 * 24 * 60 * 60;
    // A device with no heartbeat for this long is shown as Offline.
    public static final int OFFLINE_SECONDS = 7 * 24 * 60 * 60;
    public static final double RISK_MAX = 5.0;
    public static final double HIGH_RISK_SCORE = 4.0;
    public static final int RISK_BUCKETS = 5;

    private static final String STATUS_ACTIVE = "active";
    private static final String ALERT_ONLY_BEHAVIOUR = "alert";
    private static final String TEAM_TAG_KEY = "team";
    // The team filter value for people and devices with no team tag; the Overview's team cards link here with it.
    private static final String UNTAGGED_TEAM = AtlasPeople.UNTAGGED_TEAM.toLowerCase(Locale.ROOT);
    private static final String MISCONFIGURED_TAG_KEY = "misconfigured-config";
    private static final String UNKNOWN_USERNAME_PLACEHOLDER = "not-available";
    private static final String NO_OWNER_PLACEHOLDER = "-";
    private static final String BROWSER_HOST_MARKER = "chrome";
    private static final String BROWSER_USER_EMAIL_TAG = "browser-user-email";
    public static final String INFERENCE_HOOKS_TAG_KEY = "inference-hooks";
    public static final String CLAUDE_COMPLIANCE_PROVIDER = ModuleInfo.CLAUDE_COMPLIANCE_PROVIDER;
    private static final String USERNAME_TAG_KEY = "username";
    private static final Pattern ACCOUNT_SLOT_SUFFIX = Pattern.compile("-u\\d+$");
    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-z0-9]");
    // How long a built snapshot is reused before the next request rebuilds it.
    private static final long CACHE_TTL_MS = 60_000;
    private static final Pattern VERSION = Pattern.compile("^v?(\\d+)\\.(\\d+)\\.(\\d+)");

    private static final int SNAPSHOT_CACHE_MAX_ENTRIES = 200;
    private static final TtlCache<Snapshot> SNAPSHOT_CACHE = new TtlCache<>(CACHE_TTL_MS, SNAPSHOT_CACHE_MAX_ENTRIES);
    // All-time per-host violation counts for the severity drill-down; an expensive full-history aggregation, so kept longer than snapshots.
    private static final long ALL_TIME_VIOLATIONS_TTL_MS = 15 * 60_000;
    private static final int ALL_TIME_VIOLATIONS_MAX_ENTRIES = 500;
    private static final TtlCache<List<HostSeverityCount>> ALL_TIME_VIOLATIONS_CACHE = new TtlCache<>(ALL_TIME_VIOLATIONS_TTL_MS, ALL_TIME_VIOLATIONS_MAX_ENTRIES);
    private static final Map<String, Integer> NO_VIOLATIONS = Collections.unmodifiableMap(emptySeverityCounts());
    // akto-gateway's shield.SanitizeName, which connectors such as Claude Compliance use to put a device name in a host.

    // Per-key cache with a TTL and a size cap. On a miss one caller loads (outside any map lock) and concurrent callers wait for it; a failed load is never cached.
    private static final class TtlCache<T> {
        private final long ttlMs;
        private final int maxEntries;
        private final Map<String, Entry<T>> entries = new ConcurrentHashMap<>();
        private final Map<String, CompletableFuture<T>> inFlight = new ConcurrentHashMap<>();

        private static final class Entry<T> {
            final T value;
            final long loadedAtMs;

            Entry(T value, long loadedAtMs) {
                this.value = value;
                this.loadedAtMs = loadedAtMs;
            }
        }

        TtlCache(long ttlMs, int maxEntries) {
            this.ttlMs = ttlMs;
            this.maxEntries = maxEntries;
        }

        T get(String key, Supplier<T> loader) {
            long now = System.currentTimeMillis();
            entries.values().removeIf(entry -> now - entry.loadedAtMs >= ttlMs);
            Entry<T> cached = entries.get(key);
            if (cached != null) return cached.value;
            CompletableFuture<T> mine = new CompletableFuture<>();
            CompletableFuture<T> running = inFlight.putIfAbsent(key, mine);
            if (running != null) return running.join();
            try {
                cached = entries.get(key);
                T value = cached != null ? cached.value : loader.get();
                if (cached == null) put(key, value);
                mine.complete(value);
                return value;
            } catch (RuntimeException e) {
                mine.completeExceptionally(e);
                throw e;
            } finally {
                inFlight.remove(key, mine);
            }
        }

        private void put(String key, T value) {
            if (entries.size() >= maxEntries) {
                entries.entrySet().stream()
                        .min(Comparator.comparingLong(entry -> entry.getValue().loadedAtMs))
                        .ifPresent(oldest -> entries.remove(oldest.getKey()));
            }
            entries.put(key, new Entry<>(value, System.currentTimeMillis()));
        }
    }

    // One AI tool (agent, MCP server, browser LLM, plugin or skill owner) found in an api_collection on a device.
    public static class ToolRow {
        public int collectionId;
        public String hostName;
        public String name;
        public String client;
        public String agent;
        public String category;
        public boolean approved;
        public boolean personal;
        public boolean misconfigured;
        public double riskScore;
        public String plugin;
        public boolean orphan;
        public int skillCount;
        public List<String> skills = new ArrayList<>();

        public Map<String, Object> toMap() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("plugin", plugin);
            row.put("orphan", orphan);
            row.put("skillCount", skillCount);
            row.put("skills", skills);
            row.put("collectionId", collectionId);
            row.put("hostName", hostName);
            row.put("name", name);
            row.put("client", client);
            row.put("agent", agent);
            row.put("category", category);
            row.put("approved", approved);
            row.put("personal", personal);
            row.put("misconfigured", misconfigured);
            row.put("riskScore", riskScore);
            return row;
        }
    }

    // One heartbeat row (desktop shield or browser extension) from module_info plus its joined tools, risk, violations and guardrail mode.
    public static class DeviceRow {
        public String name;
        public String browser = "";
        public String key = "";
        public String moduleId;
        public String status;
        public String os = OS_UNKNOWN;
        public String username = "";
        public String version;
        public int lastHeartbeat;
        public int firstSeen;
        public String primaryKey;
        public boolean extension;
        public boolean hook;
        public boolean compliance;
        public String health = HEALTH_HEALTHY;
        public String guardrailMode = MODE_NONE;
        public final Map<String, Integer> toolsByCategory = new LinkedHashMap<>();
        public final Map<String, Integer> violationsBySeverity = emptySeverityCounts();
        public final Set<String> violationHosts = new LinkedHashSet<>();
        public final List<ToolRow> tools = new ArrayList<>();
        public final Set<String> skillNames = new LinkedHashSet<>();
        public final Set<Set<String>> skillSets = new HashSet<>();
        public int unapprovedTools;
        public int unapprovedSkills;
        public int personalAccounts;
        public boolean misconfigured;
        public final List<Map<String, String>> tags = new ArrayList<>();
        public double riskScore;
        /** Collection id of the tool that produced {@link #riskScore}; used to load riskScoreFactors. */
        public int riskCollectionId;

        public DeviceRow() {
            for (String category : CATEGORIES) toolsByCategory.put(category, 0);
        }

        public int toolCount() {
            int total = 0;
            for (int count : toolsByCategory.values()) total += count;
            return total;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", name);
            row.put("label", extension ? (username.isEmpty() ? (name.isEmpty() ? "Unidentified browser" : name) : username) : name);
            row.put("moduleId", moduleId);
            row.put("browser", browser);
            row.put("key", key);
            row.put("os", os);
            row.put("owner", username);
            row.put("agentVersion", version);
            row.put("extension", extension);
            row.put("hook", hook);
            row.put("compliance", compliance);
            row.put("health", health);
            row.put("guardrailMode", guardrailMode);
            row.put("toolCount", toolCount());
            row.put("toolsByCategory", toolsByCategory);
            row.put("skillCount", skillNames.size());
            row.put("unapprovedTools", unapprovedTools);
            row.put("unapprovedSkills", unapprovedSkills);
            row.put("personalAccounts", personalAccounts);
            row.put("hasPersonalAccount", personalAccounts > 0);
            row.put("hasMisconfiguredConfig", misconfigured);
            row.put("tags", tags);
            row.put("violations", violationsBySeverity);
            row.put("violationCount", sum(violationsBySeverity));
            row.put("riskScore", riskScore);
            row.put("lastHeartbeat", lastHeartbeat);
            row.put("firstSeen", firstSeen);
            return row;
        }

        public Map<String, Object> toDetailMap() {
            Map<String, Object> row = toMap();
            List<Map<String, Object>> toolMaps = new ArrayList<>();
            for (ToolRow tool : tools) toolMaps.add(tool.toMap());
            row.put("tools", toolMaps);
            row.put("violationHosts", new ArrayList<>(violationHosts));
            return row;
        }
    }

    // An employee is a distinct username across devices; counts are summed over their devices and risk is the maximum.
    public static class EmployeeRow {
        public String username;
        public final List<String> deviceNames = new ArrayList<>();
        public final List<String> deviceKeys = new ArrayList<>();
        public final Set<String> teams = new LinkedHashSet<>();
        public final List<Map<String, String>> tags = new ArrayList<>();
        public final Set<String> skillNames = new LinkedHashSet<>();
        public final Map<String, Integer> violationsBySeverity = emptySeverityCounts();
        public int toolCount;
        public int unapprovedTools;
        public int personalAccounts;
        public int lastActive;
        public double riskScore;
        /** Collection id of the device that produced {@link #riskScore}; used to load riskScoreFactors. */
        public int riskCollectionId;
        public boolean inferenceHooksOnly;

        public Map<String, Object> toMap() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("username", username);
            row.put("inferenceHooksOnly", inferenceHooksOnly);
            row.put("deviceCount", deviceNames.size());
            row.put("devices", deviceNames);
            row.put("teams", new ArrayList<>(teams));
            row.put("tags", tags);
            row.put("toolCount", toolCount);
            row.put("skillCount", skillNames.size());
            row.put("unapprovedTools", unapprovedTools);
            row.put("personalAccounts", personalAccounts);
            row.put("violations", violationsBySeverity);
            row.put("violationCount", sum(violationsBySeverity));
            row.put("riskScore", riskScore);
            row.put("lastActive", lastActive);
            return row;
        }
    }

    // Everything the Atlas page needs for one account, built once and cached for CACHE_TTL_MS.
    public static class Snapshot {
        public final List<DeviceRow> devices = new ArrayList<>();
        public final Map<String, DeviceRow> devicesByLowerName = new LinkedHashMap<>();
        public final Map<String, DeviceRow> devicesByHost = new HashMap<>();
        public final Map<String, DeviceRow> hookDevicesByLowerName = new LinkedHashMap<>();
        // Claude Compliance devices by the host label their collections and events carry as device id ("ronnie-swafford" for "Ronnie Swafford").
        public final Map<String, DeviceRow> complianceByHostLabel = new HashMap<>();
        public final List<EmployeeRow> employees = new ArrayList<>();
        public final Map<String, String> latestVersionByOs = new HashMap<>();
        // Null is unrestricted. An empty assignment result must match no hosts.
        Set<String> allowedViolationHosts;

        private boolean allowsViolation(String host) {
            return allowedViolationHosts == null || allowedViolationHosts.contains(host);
        }

        public int violationStartTimestamp;
        public int violationEndTimestamp;
        public boolean toolsAvailable = true;
        public boolean violationsAvailable = true;
        public boolean riskAvailable = true;
        public int unapprovedTeams;
        public int unapprovedNoTeam;
        public final Set<String> unmatchedBrowserIdentities = new HashSet<>();
    }

    // Filters, search, sort and paging sent by the frontend for the Devices and Employees tables.
    public static class PeopleQuery {
        public String text;
        public List<String> osList;
        public List<String> categories;
        public List<String> healthStates;
        public List<String> guardrailModes;
        public List<String> teams;
        public List<String> tagPairs;
        public List<String> violationSeverities;
        public boolean hasUnapproved;
        public boolean usesPersonal;
        public boolean agentIssues;
        public boolean agentActive;
        public boolean usesAi;
        public boolean inferenceHooksOnly;
        public boolean complianceOnly;
        public List<String> browserList;
        public double riskMin;
        public double riskMax = RISK_MAX;
        // Per-device (by key) counts that replace the snapshot's 7-day counts for the Devices filter, sort and rows; null keeps the snapshot's.
        public Map<String, Map<String, Integer>> violationsOverride;
        public String sortKey;
        public int sortOrder = -1;
        public int skip;
        public int limit = 50;
    }

    // Returns the cached snapshot for the key; on a miss one caller builds it (outside any map lock) and concurrent callers wait for that build.
    public Snapshot getOrBuild(String key, Supplier<Snapshot> loader) {
        return SNAPSHOT_CACHE.get(key, loader);
    }

    // All-time per-host violation counts, cached per key; a loader that throws leaves nothing cached.
    public List<HostSeverityCount> getOrLoadAllTimeHostCounts(String key, Supplier<List<HostSeverityCount>> loader) {
        return ALL_TIME_VIOLATIONS_CACHE.get(key, loader);
    }

    // Per-device severity counts (by device key) from host counts, matched to devices the same way as the snapshot's own 7-day counts.
    public Map<String, Map<String, Integer>> violationsByDeviceKey(Snapshot snapshot, List<HostSeverityCount> hostCounts) {
        Map<String, Map<String, Integer>> byKey = new HashMap<>();
        for (HostSeverityCount counts : hostCounts) {
            if (!snapshot.allowsViolation(counts.getHost())) continue;
            DeviceRow device = deviceForHost(counts.getHost(), snapshot.devicesByLowerName, snapshot.devicesByHost, snapshot.complianceByHostLabel);
            if (device != null) addSeverityCounts(byKey.computeIfAbsent(device.key, key -> emptySeverityCounts()), counts);
        }
        return byKey;
    }

    // Latest released shield version per OS from the account's endpoint shield settings; used to flag outdated agents.
    public static Map<String, String> latestVersionByOs(EndpointShieldSettings settings) {
        Map<String, String> latest = new HashMap<>();
        if (settings == null || settings.getPlatforms() == null) return latest;
        for (Map.Entry<String, PlatformShieldConfig> entry : settings.getPlatforms().entrySet()) {
            String os = entry.getKey().startsWith("macos") ? OS_MAC : entry.getKey().startsWith("windows") ? OS_WINDOWS : null;
            PlatformShieldConfig config = entry.getValue();
            if (os == null || config == null || parseVersion(config.getLatestVersion()) == null) continue;
            String current = latest.get(os);
            if (current == null || compareVersions(parseVersion(config.getLatestVersion()), parseVersion(current)) > 0) {
                latest.put(os, config.getLatestVersion());
            }
        }
        return latest;
    }

    // Joins module_info rows with collections (tools), risk, guardrail modes and violations into one snapshot.
    public Snapshot build(List<Document> moduleRows, InsightDataBundle bundle, Map<String, String> latestVersionByOs,
                          int now, int startTs, int endTs, Set<String> allowedHosts) {
        Snapshot snapshot = new Snapshot();
        snapshot.allowedViolationHosts = allowedHosts;
        if (bundle != null) {
            snapshot.violationStartTimestamp = bundle.ctx.getStartTs();
            snapshot.violationEndTimestamp = bundle.ctx.getEndTs();
        }
        snapshot.latestVersionByOs.putAll(latestVersionByOs);
        List<Document> newestFirst = new ArrayList<>(moduleRows);
        newestFirst.sort(Comparator.comparingInt((Document module) -> module.get("lastHeartbeatReceived") instanceof Number ? ((Number) module.get("lastHeartbeatReceived")).intValue() : 0).reversed());
        Set<String> ambiguousComplianceLabels = new HashSet<>();
        for (Document module : newestFirst) {
            DeviceRow device = toDeviceRow(module, latestVersionByOs, now);
            if (snapshot.devicesByLowerName.containsKey(device.key)) {
                device.primaryKey = device.key;
                device.key = device.key + "|" + device.moduleId;
            }
            snapshot.devicesByLowerName.put(device.key, device);
            collectComplianceLabel(snapshot.complianceByHostLabel, ambiguousComplianceLabels, device);
        }
        ambiguousComplianceLabels.forEach(snapshot.complianceByHostLabel::remove);

        Map<String, List<DeviceTag>> tagsByUser = tagsByLowerUser(bundle);
        if (!tagsByUser.isEmpty()) {
            for (DeviceRow device : snapshot.devicesByLowerName.values()) {
                List<DeviceTag> tags = tagsByUser.get(device.username.toLowerCase(Locale.ROOT));
                if (tags == null) continue;
                for (DeviceTag tag : tags) {
                    if (tag == null || tag.getKey() == null || tag.getValue() == null) continue;
                    Map<String, String> entry = new LinkedHashMap<>();
                    entry.put("key", tag.getKey());
                    entry.put("value", tag.getValue());
                    entry.put("source", tag.getSource());
                    device.tags.add(entry);
                }
            }
        }

        Map<String, DeviceRow> hookDevices = bundle == null ? new LinkedHashMap<>() : hookDevices(bundle);
        Map<String, DeviceRow> joinable = new LinkedHashMap<>(snapshot.devicesByLowerName);
        joinable.putAll(hookDevices);
        if (bundle == null) {
            snapshot.toolsAvailable = false;
            snapshot.violationsAvailable = false;
        } else {
            try {
                addTools(joinable, snapshot.devicesByHost, snapshot.complianceByHostLabel, snapshot.unmatchedBrowserIdentities, bundle, startTs, endTs);
                addGuardrailModes(joinable.values(), bundle);
            } catch (Exception e) {
                snapshot.toolsAvailable = false;
            }
            try {
                addRiskScores(joinable.values());
            } catch (Exception e) {
                snapshot.riskAvailable = false;
            }
            snapshot.violationsAvailable = bundle.threatBackendAvailable;
            if (snapshot.violationsAvailable) addViolations(snapshot, joinable, bundle.hostSeverityCounts);
        }

        shareDataAcrossSameNameDevices(snapshot.devicesByLowerName);
        snapshot.devices.addAll(snapshot.devicesByLowerName.values());
        snapshot.employees.addAll(buildEmployees(snapshot.devices, bundle));
        if (bundle != null) addInferenceHookEmployees(snapshot, hookDevices, bundle);
        Set<String> unapprovedTeams = new HashSet<>();
        for (EmployeeRow employee : snapshot.employees) {
            if (employee.unapprovedTools == 0) continue;
            unapprovedTeams.addAll(employee.teams);
            if (employee.teams.isEmpty()) snapshot.unapprovedNoTeam++;
        }
        snapshot.unapprovedTeams = unapprovedTeams.size();
        return snapshot;
    }

    // One pseudo device per user found in inference-hook collections (they never heartbeat into module_info), keyed by the collection host prefix.
    private static Map<String, DeviceRow> hookDevices(InsightDataBundle bundle) {
        Map<String, DeviceRow> hookDevices = new LinkedHashMap<>();
        for (ApiCollection c : bundle.collections) {
            String deviceId = InsightUtil.deviceIdOf(c);
            String username = hookUsername(c);
            if (deviceId == null || username == null) continue;
            hookDevices.computeIfAbsent(deviceId.toLowerCase(Locale.ROOT), key -> {
                DeviceRow device = new DeviceRow();
                device.name = deviceId;
                device.key = key;
                device.username = username;
                device.hook = true;
                return device;
            });
        }
        return hookDevices;
    }

    /** The user an inference-hooks collection names (its first "username" tag); null when it is not one or names no one. Shared with the Overview. */
    public static String hookUsername(ApiCollection c) {
        if (!InsightUtil.hasTagValue(c, Constants.AKTO_ENDPOINT_SOURCE_TAG, Constants.AKTO_ENDPOINT_SOURCE_VALUE) || !InsightUtil.hasTag(c, INFERENCE_HOOKS_TAG_KEY)) return null;
        List<String> usernames = InsightUtil.tagValues(c, USERNAME_TAG_KEY);
        return usernames.isEmpty() || !isRealUsername(usernames.get(0)) ? null : usernames.get(0).trim();
    }

    // One person however their username is written: the part before "@", letters and digits only.
    public static String personKey(String username) {
        return identityKey(localPart(username));
    }

    // Every hook device with tools is counted; a hook user matching a managed employee by normalised username is folded into that employee, anyone else becomes a hook-only employee.
    private static void addInferenceHookEmployees(Snapshot snapshot, Map<String, DeviceRow> hookDevices, InsightDataBundle bundle) {
        Map<String, EmployeeRow> managedByPerson = new HashMap<>();
        for (EmployeeRow employee : snapshot.employees) managedByPerson.putIfAbsent(personKey(employee.username), employee);
        List<DeviceRow> withTools = new ArrayList<>();
        for (DeviceRow device : hookDevices.values()) {
            if (device.tools.isEmpty()) continue;
            for (ToolRow tool : device.tools) {
                Integer lastSeen = bundle.collectionLastTrafficSeen.get(tool.collectionId);
                if (lastSeen != null) device.lastHeartbeat = Math.max(device.lastHeartbeat, lastSeen);
            }
            withTools.add(device);
        }
        for (EmployeeRow hookEmployee : buildEmployees(withTools, bundle)) {
            for (String key : hookEmployee.deviceKeys) snapshot.hookDevicesByLowerName.put(key, hookDevices.get(key));
            EmployeeRow managedEmployee = managedByPerson.get(personKey(hookEmployee.username));
            if (managedEmployee == null) {
                hookEmployee.inferenceHooksOnly = true;
                hookEmployee.deviceNames.clear();
                snapshot.employees.add(hookEmployee);
            } else {
                mergeHookEmployee(managedEmployee, hookEmployee);
            }
        }
    }

    private static void mergeHookEmployee(EmployeeRow managedEmployee, EmployeeRow hookEmployee) {
        managedEmployee.deviceKeys.addAll(hookEmployee.deviceKeys);
        managedEmployee.skillNames.addAll(hookEmployee.skillNames);
        managedEmployee.toolCount += hookEmployee.toolCount;
        managedEmployee.unapprovedTools += hookEmployee.unapprovedTools;
        managedEmployee.personalAccounts += hookEmployee.personalAccounts;
        managedEmployee.lastActive = Math.max(managedEmployee.lastActive, hookEmployee.lastActive);
        if (hookEmployee.riskScore > managedEmployee.riskScore) {
            managedEmployee.riskScore = hookEmployee.riskScore;
            managedEmployee.riskCollectionId = hookEmployee.riskCollectionId;
        }
        for (String severity : SEVERITIES) {
            managedEmployee.violationsBySeverity.merge(severity, hookEmployee.violationsBySeverity.get(severity), Integer::sum);
        }
    }

    /**
     * Records a Claude Compliance device under the host label its collections and events carry as device id, as the devices are
     * built (no separate pass). A label two different people share ("John Smith" twice, or "Jane Doe" and "jane.doe") is flagged so
     * it can be dropped afterwards and its hosts stay unattributed rather than guessed; the same person's duplicate rows keep the
     * first (most recently seen) one. Same rule as AtlasPeople's usernameByHostLabel.
     */
    private static void collectComplianceLabel(Map<String, DeviceRow> byLabel, Set<String> ambiguous, DeviceRow device) {
        if (!device.compliance) return;
        String label = hostLabel(device.name);
        if (label.isEmpty()) return;
        DeviceRow other = byLabel.putIfAbsent(label, device);
        if (other != null && !(isRealUsername(other.username) && other.username.equalsIgnoreCase(device.username))) ambiguous.add(label);
    }

    // Same-name devices (e.g. one host reporting two OSes) cannot be told apart in collections, so they show the same tools, risk and violations as the most recently seen one.
    private static void shareDataAcrossSameNameDevices(Map<String, DeviceRow> devicesByLowerName) {
        for (DeviceRow device : devicesByLowerName.values()) {
            DeviceRow primary = device.primaryKey == null ? null : devicesByLowerName.get(device.primaryKey);
            if (primary == null) continue;
            device.tools.addAll(primary.tools);
            device.toolsByCategory.putAll(primary.toolsByCategory);
            device.violationsBySeverity.putAll(primary.violationsBySeverity);
            device.violationHosts.addAll(primary.violationHosts);
            device.skillNames.addAll(primary.skillNames);
            device.unapprovedTools = primary.unapprovedTools;
            device.unapprovedSkills = primary.unapprovedSkills;
            device.personalAccounts = primary.personalAccounts;
            device.misconfigured = primary.misconfigured;
            device.riskScore = primary.riskScore;
            device.riskCollectionId = primary.riskCollectionId;
        }
    }

    // Turns one grouped module_info row into a DeviceRow and derives extension, OS and health (offline after OFFLINE_SECONDS).
    private static DeviceRow toDeviceRow(Document module, Map<String, String> latestVersionByOs, int now) {
        DeviceRow device = new DeviceRow();
        device.name = module.getString("deviceName") == null ? "" : module.getString("deviceName");
        device.browser = module.getString("browserName") == null ? "" : module.getString("browserName").toLowerCase(Locale.ROOT);
        device.moduleId = String.valueOf(module.get("moduleId"));
        device.status = module.getString("status");
        device.version = module.getString("currentVersion");
        String username = module.getString("username");
        device.username = isRealUsername(username) ? username.trim() : "";
        Number heartbeat = (Number) module.get("lastHeartbeatReceived");
        device.lastHeartbeat = heartbeat == null ? 0 : heartbeat.intValue();
        Number firstSeen = (Number) module.get("firstSeenTs");
        device.firstSeen = firstSeen == null ? 0 : firstSeen.intValue();
        device.extension = module.getString("browserName") != null
                || (device.version != null && device.version.contains("extension"));
        device.compliance = !device.extension && CLAUDE_COMPLIANCE_PROVIDER.equals(module.getString("provider"));
        device.key = device.extension ? "ext|" + device.name : device.name.toLowerCase(Locale.ROOT);
        device.os = device.extension ? normalizeOs(module.getString("os"), null) : normalizeOs(module.getString("os"), module.getString("platform"));

        boolean offline = device.lastHeartbeat <= 0 || device.lastHeartbeat < now - OFFLINE_SECONDS;
        String latest = latestVersionByOs.get(device.os);
        int[] deviceVersion = parseVersion(device.version);
        boolean outdated = !device.extension && latest != null && deviceVersion != null
                && compareVersions(deviceVersion, parseVersion(latest)) < 0;
        device.health = offline ? HEALTH_OFFLINE : outdated ? HEALTH_OUTDATED : HEALTH_HEALTHY;
        return device;
    }

    // Attaches api_collections tagged source=ENDPOINT to devices: desktop by host prefix, browser by identity, email tag or id.
    private static void addTools(Map<String, DeviceRow> devicesByLowerName, Map<String, DeviceRow> devicesByHost, Map<String, DeviceRow> complianceByHostLabel, Set<String> unmatchedBrowserIdentities, InsightDataBundle bundle, int startTs, int endTs) {
        boolean ranged = startTs > 0 || endTs > 0;
        Map<String, DeviceRow> browserRowByName = new HashMap<>();
        Map<String, DeviceRow> browserRowByEmail = new HashMap<>();
        Map<String, DeviceRow> browserRowById = new HashMap<>();
        for (DeviceRow row : devicesByLowerName.values()) {
            if (!row.extension) continue;
            String nameKey = identityKey(row.name);
            if (!nameKey.isEmpty()) browserRowByName.putIfAbsent(nameKey, row);
            String emailKey = identityKey(localPart(row.username));
            if (!emailKey.isEmpty()) browserRowByEmail.putIfAbsent(emailKey, row);
            String idKey = identityKey(row.moduleId);
            if (!idKey.isEmpty()) browserRowById.putIfAbsent(idKey, row);
        }
        Map<String, String> remarksByServiceName = loadServerRemarks();
        for (ApiCollection c : bundle.collections) {
            if (!InsightUtil.hasTagValue(c, Constants.AKTO_ENDPOINT_SOURCE_TAG, Constants.AKTO_ENDPOINT_SOURCE_VALUE)) continue;
            String hostDevice = InsightUtil.deviceIdOf(c);
            if (hostDevice == null || c.getHostName() == null) continue;
            boolean browser = InsightUtil.hasTag(c, Constants.AKTO_BROWSER_LLM_TAG);
            DeviceRow device = browser ? null : deviceForDeviceId(hostDevice, devicesByLowerName, complianceByHostLabel);
            if (!browser && device == null) continue;
            // A tool found only by a config scan has no traffic, so its creation time counts, as in the AI inventory and the Overview.
            if (ranged && !seenInWindow(bundle.collectionLastTrafficSeen.getOrDefault(c.getId(), c.getStartTs()), startTs, endTs)) continue;

            String[] parts = c.getHostName().split("\\.");
            ToolRow tool = new ToolRow();
            tool.collectionId = c.getId();
            tool.hostName = c.getHostName();
            tool.client = parts.length > 1 ? parts[1] : "";
            tool.name = parts.length > 2 ? String.join(".", Arrays.copyOfRange(parts, 2, parts.length)) : tool.client;
            List<String> agentTags = InsightUtil.tagValues(c, Constants.AKTO_AI_AGENT_TAG);
            tool.agent = agentTags.isEmpty() ? null : agentTags.get(0);
            tool.category = categoryOf(c, parts, tool.agent);
            tool.approved = isSanctioned(c, bundle.allowlistNamesLower, remarksByServiceName);
            tool.personal = InsightUtil.isPersonalAccount(c);
            tool.misconfigured = InsightUtil.hasTagValue(c, MISCONFIGURED_TAG_KEY, "true");
            tool.plugin = AgenticObserveUtil.getPluginName(c);
            tool.orphan = c.getHostName().contains(AgenticObserveUtil.NOT_ATTACHED_VALUE);
            if (browser) {
                String identity = browserIdentity(parts[0]);
                device = browserRowByName.get(identity);
                String email = browserEmailOf(c);
                if (device == null && email != null) device = browserRowByEmail.get(identityKey(localPart(email)));
                if (device == null) device = browserRowById.get(identity);
                // A browser tool on a managed device carries that device's id in its host, as in the Overview.
                if (device == null) device = devicesByLowerName.get(hostDevice.toLowerCase(Locale.ROOT));
                if (device == null) {
                    unmatchedBrowserIdentities.add(identity);
                    continue;
                }
            }
            Set<String> skills = skillNamesOf(c);
            if (!skills.isEmpty()) {
                device.skillNames.addAll(skills);
                tool.skillCount = device.skillSets.add(skills) ? skills.size() : 0;
                if (tool.skillCount > 0) tool.skills = new ArrayList<>(skills).subList(0, Math.min(skills.size(), MAX_SKILLS_PER_TOOL));
            }

            device.tools.add(tool);
            if (tool.misconfigured) device.misconfigured = true;
            devicesByHost.put(c.getHostName().toLowerCase(Locale.ROOT), device);
            // A plugin's bundled MCP server is an MCP server, as in the AI inventory and the Overview; any other plugin is not a tool category.
            if (tool.plugin != null && InsightUtil.hasTag(c, Constants.AKTO_MCP_SERVER_TAG)) {
                tool.category = CAT_MCP;
            } else if (tool.plugin != null) {
                tool.category = CAT_PLUGIN;
                continue;
            }
            if (tool.orphan) {
                tool.category = CAT_SKILL;
                continue;
            }
            device.toolsByCategory.merge(tool.category, 1, Integer::sum);
            if (!tool.approved) device.unapprovedTools++;
            if (tool.personal) device.personalAccounts++;
        }
        Set<String> approvedSkills = loadApprovedSkillNames();
        for (DeviceRow device : devicesByLowerName.values()) {
            for (String skill : device.skillNames) {
                if (approvedSkills.contains(skill.toLowerCase(Locale.ROOT))) continue;
                device.unapprovedSkills++;
                device.unapprovedTools++;
            }
        }
    }

    private static Set<String> skillNamesOf(ApiCollection c) {
        Set<String> names = new LinkedHashSet<>();
        if (c.getSkills() != null) {
            for (String skill : c.getSkills()) {
                if (skill != null && !skill.trim().isEmpty()) names.add(skill);
            }
        }
        if (c.getEnvType() != null) {
            for (CollectionTags tag : c.getEnvType()) {
                if (tag != null && Constants.AKTO_SKILL_TAG.equals(tag.getKeyName()) && tag.getValue() != null && !tag.getValue().trim().isEmpty()) {
                    names.add(tag.getValue());
                }
            }
        }
        return names;
    }

    private static String localPart(String value) {
        if (value == null) return "";
        int at = value.indexOf('@');
        return at < 0 ? value : value.substring(0, at);
    }

    // Lowercases and strips non-alphanumerics so browser collection prefixes can match extension names and emails.
    static String identityKey(String value) {
        return value == null ? "" : NON_ALPHANUMERIC.matcher(value.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    // A device name as a host label (see ModuleInfo.hostLabel): "Jane van der Doe" -> "jane-van-der-doe".
    static String hostLabel(String name) {
        return ModuleInfo.hostLabel(name);
    }

    // A browser host's identity: its prefix without the account slot ("-u1"), letters and digits only.
    static String browserIdentity(String hostDevice) {
        return identityKey(ACCOUNT_SLOT_SUFFIX.matcher(hostDevice.toLowerCase(Locale.ROOT)).replaceAll(""));
    }

    private static String browserEmailOf(ApiCollection c) {
        if (c.getEnvType() == null) return null;
        for (CollectionTags tag : c.getEnvType()) {
            if (tag != null && BROWSER_USER_EMAIL_TAG.equals(tag.getKeyName()) && tag.getValue() != null && !tag.getValue().trim().isEmpty()) {
                return tag.getValue().trim().toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static String categoryOf(ApiCollection c, String[] parts, String agent) {
        String marker = parts.length > 1 ? parts[1] : "";
        if (BROWSER_HOST_MARKER.equals(marker) || InsightUtil.hasTag(c, Constants.AKTO_BROWSER_LLM_TAG)) return CAT_BROWSER;
        if (Constants.AKTO_AI_AGENT_TAG.equals(marker)) return agentCategory(agent);
        if (InsightUtil.hasTag(c, Constants.AKTO_MCP_SERVER_TAG) || InsightUtil.hasTag(c, Constants.AKTO_MCP_CLIENT_TAG)) return CAT_MCP;
        return agentCategory(agent);
    }

    private static String agentCategory(String agent) {
        return agent != null && McpClientRegistry.isIdeAssistant(agent) ? CAT_IDE : CAT_AGENTS;
    }

    // A tool is approved when its governance bucket is sanctioned or its name is on the allowlist.
    public static boolean isSanctioned(ApiCollection c, Set<String> allowlistNamesLower, Map<String, String> remarksByServiceName) {
        GovernanceBucket bucket = InsightUtil.governanceBucket(c, allowlistNamesLower, remarksByServiceName);
        if (bucket == GovernanceBucket.SANCTIONED) return true;
        if (bucket != GovernanceBucket.LOCAL) return false;
        String groupingName = InsightUtil.governanceGroupingName(c);
        String serviceName = InsightUtil.serviceNameOf(c);
        return (groupingName != null && allowlistNamesLower.contains(groupingName.toLowerCase(Locale.ROOT)))
                || (serviceName != null && McpAuditInfo.REMARKS_APPROVED.equals(remarksByServiceName.get(serviceName.toLowerCase(Locale.ROOT))));
    }

    // Names of skills marked approved in mcp_audit_info.
    private static Set<String> loadApprovedSkillNames() {
        Bson filter = Filters.and(
                Filters.eq(McpAuditInfo.TYPE, McpAuditInfo.TYPE_AGENT_SKILL),
                Filters.eq(McpAuditInfo.REMARKS, McpAuditInfo.REMARKS_APPROVED),
                contextSourceFilter(Context.contextSource.get()));
        Set<String> approved = new HashSet<>();
        for (McpAuditInfo row : McpAuditInfoDao.instance.findAll(filter, Projections.include(McpAuditInfo.RESOURCE_NAME))) {
            if (row.getResourceName() != null) approved.add(row.getResourceName().toLowerCase(Locale.ROOT));
        }
        return approved;
    }

    // Service-name to remarks map from mcp_audit_info, used when deciding approval.
    private static Map<String, String> loadServerRemarks() {
        Bson filter = Filters.and(
                Filters.eq(McpAuditInfo.TYPE, Constants.AKTO_MCP_SERVER_TAG),
                Filters.in(McpAuditInfo.REMARKS, Arrays.asList(McpAuditInfo.REMARKS_APPROVED, McpAuditInfo.REMARKS_REJECTED)),
                contextSourceFilter(Context.contextSource.get()));
        Map<String, String> remarksByServiceName = new HashMap<>();
        for (McpAuditInfo row : McpAuditInfoDao.instance.findAll(
                filter, Projections.include(McpAuditInfo.RESOURCE_NAME, McpAuditInfo.REMARKS))) {
            String serviceName = McpRequestResponseUtils.extractServiceNameFromHost(row.getResourceName());
            if (serviceName == null) continue;
            String key = serviceName.toLowerCase(Locale.ROOT);
            if (!McpAuditInfo.REMARKS_REJECTED.equals(remarksByServiceName.get(key))) {
                remarksByServiceName.put(key, row.getRemarks());
            }
        }
        return remarksByServiceName;
    }

    private static Bson contextSourceFilter(CONTEXT_SOURCE contextSource) {
        if (contextSource == null) return Filters.eq(McpAuditInfo.CONTEXT_SOURCE, null);
        return Filters.or(
                Filters.eq(McpAuditInfo.CONTEXT_SOURCE, contextSource.name()),
                Filters.exists(McpAuditInfo.CONTEXT_SOURCE, false));
    }

    // Device risk is the max stored api_info.riskScore over its tools' collections; violations are not an input here.
    private static void addRiskScores(Iterable<DeviceRow> devices) {
        List<Integer> collectionIds = new ArrayList<>();
        for (DeviceRow device : devices) {
            for (ToolRow tool : device.tools) collectionIds.add(tool.collectionId);
        }
        Map<Integer, Double> riskByCollection = ApiInfoDao.instance.getRiskScoreForCollections(collectionIds);
        for (DeviceRow device : devices) {
            for (ToolRow tool : device.tools) {
                tool.riskScore = AgenticObserveUtil.roundRiskScore(riskByCollection.getOrDefault(tool.collectionId, 0.0));
                if (tool.riskScore > device.riskScore) {
                    device.riskScore = tool.riskScore;
                    device.riskCollectionId = tool.collectionId;
                }
            }
        }
    }

    // Enforce if any active covering policy blocks, Monitor if every covering policy only alerts, None if no policy covers the device.
    private static void addGuardrailModes(Iterable<DeviceRow> devices, InsightDataBundle bundle) {
        List<GuardrailPolicies> activePolicies = new ArrayList<>();
        for (GuardrailPolicies policy : bundle.policies) {
            if (policy != null && policy.isActive()) activePolicies.add(policy);
        }
        for (DeviceRow device : devices) {
            boolean covered = false;
            boolean onlyAlerts = true;
            for (GuardrailPolicies policy : activePolicies) {
                if (!InsightUtil.policyCoversDevice(policy.getApplyToDeviceIds(), device.name)) continue;
                covered = true;
                if (!ALERT_ONLY_BEHAVIOUR.equalsIgnoreCase(policy.getBehaviour())) {
                    onlyAlerts = false;
                    break;
                }
            }
            device.guardrailMode = !covered ? MODE_NONE : onlyAlerts ? MODE_MONITOR : MODE_ENFORCE;
        }
    }

    // Adds threat-backend severity counts per host (last VIOLATION_WINDOW_SECONDS) to the matching device.
    static void addViolations(Snapshot snapshot, Map<String, DeviceRow> devicesByLowerName, List<HostSeverityCount> hostCounts) {
        for (HostSeverityCount counts : hostCounts) {
            if (!snapshot.allowsViolation(counts.getHost())) continue;
            DeviceRow device = deviceForHost(counts.getHost(), devicesByLowerName, snapshot.devicesByHost, snapshot.complianceByHostLabel);
            if (device != null) {
                addSeverityCounts(device.violationsBySeverity, counts);
                device.violationHosts.add(counts.getHost());
            }
        }
    }

    // The device a threat-event host belongs to: an exact host match first, then the endpoint id embedded in the host.
    static DeviceRow deviceForHost(String host, Map<String, DeviceRow> devicesByLowerName, Map<String, DeviceRow> devicesByHost, Map<String, DeviceRow> complianceByHostLabel) {
        if (host == null) return null;
        DeviceRow device = devicesByHost.get(host.toLowerCase(Locale.ROOT));
        if (device != null) return device;
        String hostDevice = AgenticObserveUtil.extractEndpointId(host);
        return hostDevice == null ? null : deviceForDeviceId(hostDevice, devicesByLowerName, complianceByHostLabel);
    }

    // A device id as found in a collection host or event host: a device by its name, else a Claude Compliance user by host label.
    static DeviceRow deviceForDeviceId(String deviceId, Map<String, DeviceRow> devicesByLowerName, Map<String, DeviceRow> complianceByHostLabel) {
        String lower = deviceId.toLowerCase(Locale.ROOT);
        DeviceRow device = devicesByLowerName.get(lower);
        return device != null ? device : complianceByHostLabel.get(lower);
    }

    private static void addSeverityCounts(Map<String, Integer> target, HostSeverityCount counts) {
        target.merge("critical", counts.getCritical(), Integer::sum);
        target.merge("high", counts.getHigh(), Integer::sum);
        target.merge("medium", counts.getMedium(), Integer::sum);
        target.merge("low", counts.getLow(), Integer::sum);
    }

    // agent_users tags by lower-cased username, so they match a device's user whatever its case (as on the Overview).
    private static Map<String, List<DeviceTag>> tagsByLowerUser(InsightDataBundle bundle) {
        Map<String, List<DeviceTag>> tags = new HashMap<>();
        if (bundle == null || bundle.userTags == null) return tags;
        bundle.userTags.forEach((user, userTags) -> {
            if (user != null && userTags != null) tags.putIfAbsent(user.trim().toLowerCase(Locale.ROOT), userTags);
        });
        return tags;
    }

    // Groups devices by lowercase username into employees and attaches team tags from agent_users.
    private static List<EmployeeRow> buildEmployees(List<DeviceRow> devices, InsightDataBundle bundle) {
        Map<String, EmployeeRow> byUsername = new LinkedHashMap<>();
        for (DeviceRow device : devices) {
            if (device.username.isEmpty()) continue;
            EmployeeRow employee = byUsername.computeIfAbsent(device.username.toLowerCase(Locale.ROOT), key -> {
                EmployeeRow row = new EmployeeRow();
                row.username = device.username;
                return row;
            });
            employee.deviceNames.add(device.name);
            employee.deviceKeys.add(device.key);
            employee.skillNames.addAll(device.skillNames);
            employee.toolCount += device.toolCount();
            employee.unapprovedTools += device.unapprovedTools;
            employee.personalAccounts += device.personalAccounts;
            employee.lastActive = Math.max(employee.lastActive, device.lastHeartbeat);
            if (device.riskScore > employee.riskScore) {
                employee.riskScore = device.riskScore;
                employee.riskCollectionId = device.riskCollectionId;
            }
            for (String severity : SEVERITIES) {
                employee.violationsBySeverity.merge(severity, device.violationsBySeverity.get(severity), Integer::sum);
            }
        }
        Map<String, List<DeviceTag>> tagsByUser = tagsByLowerUser(bundle);
        if (!tagsByUser.isEmpty()) {
            for (EmployeeRow employee : byUsername.values()) {
                List<DeviceTag> tags = tagsByUser.get(employee.username.toLowerCase(Locale.ROOT));
                if (tags == null) continue;
                for (DeviceTag tag : tags) {
                    if (tag != null && tag.getKey() != null && tag.getValue() != null) {
                        Map<String, String> entry = new LinkedHashMap<>();
                        entry.put("key", tag.getKey());
                        entry.put("value", tag.getValue());
                        entry.put("source", tag.getSource());
                        employee.tags.add(entry);
                    }
                    if (tag != null && TEAM_TAG_KEY.equals(tag.getKey()) && tag.getValue() != null && !tag.getValue().trim().isEmpty()) {
                        employee.teams.add(tag.getValue().trim().toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        return new ArrayList<>(byUsername.values());
    }

    // Totals for the six stat cards (managed, active, unapproved, monitor-only and so on) from the snapshot.
    public Map<String, Object> stats(Snapshot snapshot) {
        long desktop = 0, browsers = 0, desktopActive = 0, browserActive = 0, offline = 0;
        long unapproved = 0, monitorOnly = 0, complianceDevices = 0;
        for (DeviceRow device : snapshot.devices) {
            if (device.compliance) {
                complianceDevices++;
                if (device.unapprovedTools > 0) unapproved++;
                continue;
            }
            boolean active = STATUS_ACTIVE.equals(device.status);
            if (device.extension) {
                browsers++;
                if (active) browserActive++;
            } else {
                desktop++;
                if (active) desktopActive++;
            }
            if (HEALTH_OFFLINE.equals(device.health)) offline++;
            if (device.unapprovedTools > 0) unapproved++;
            if (MODE_MONITOR.equals(device.guardrailMode)) monitorOnly++;
        }
        long hookDevices = snapshot.hookDevicesByLowerName.size();
        for (DeviceRow device : snapshot.hookDevicesByLowerName.values()) {
            if (device.unapprovedTools > 0) unapproved++;
        }
        long devicesWithAi = hookDevices + snapshot.devices.stream().filter(device -> device.toolCount() > 0).count();
        long employeesUsingAi = snapshot.employees.stream().filter(employee -> employee.toolCount > 0).count();
        long managed = desktop + browsers + hookDevices + complianceDevices;
        boolean tools = snapshot.toolsAvailable;
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("managedDevices", managed);
        stats.put("desktopDevices", desktop);
        stats.put("browserDevices", browsers);
        stats.put("agentActive", desktopActive + browserActive);
        stats.put("desktopActive", desktopActive);
        stats.put("browserActive", browserActive);
        stats.put("offlineDevices", offline);
        stats.put("inferenceHookDevices", hookDevices);
        stats.put("complianceDevices", complianceDevices);
        stats.put("devicesWithAiTools", tools ? devicesWithAi : null);
        stats.put("employeesUsingAi", tools ? employeesUsingAi : null);
        stats.put("totalEmployees", (long) snapshot.employees.size());
        stats.put("unapprovedTeams", tools ? snapshot.unapprovedTeams : null);
        stats.put("unapprovedNoTeam", tools ? snapshot.unapprovedNoTeam : null);
        stats.put("devicesWithUnapprovedTools", tools ? unapproved : null);
        stats.put("monitorOnlyDevices", tools ? monitorOnly : null);
        stats.put("unattributedBrowserUsers", (long) snapshot.unmatchedBrowserIdentities.size());
        List<String> unavailableSources = new ArrayList<>();
        if (!tools) unavailableSources.add("insightsBundle");
        stats.put("unavailableSources", unavailableSources);
        return stats;
    }

    private static Map<String, Object> matrixRow(String keyField, String key) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(keyField, key);
        row.put("devices", 0);
        row.put("totalTools", 0);
        row.put("devicesWithTools", 0);
        Map<String, Integer> categoryCounts = new LinkedHashMap<>();
        for (String category : CATEGORIES) categoryCounts.put(category, 0);
        row.put("toolsByCategory", categoryCounts);
        return row;
    }

    private static List<Map<String, Object>> finalizedMatrixRows(Map<String, Map<String, Object>> matrix) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> row : matrix.values()) {
            int devices = (Integer) row.get("devices");
            if (devices == 0) continue;
            row.put("avgTools", Math.round(10.0 * (Integer) row.get("totalTools") / devices) / 10.0);
            rows.add(row);
        }
        return rows;
    }

    // Chart data: agent health, guardrail modes, AI tools by OS and browser, risk histogram and filter options.
    public Map<String, Object> overview(Snapshot snapshot) {
        Map<String, Object> overview = new LinkedHashMap<>();
        Map<String, Integer> health = new LinkedHashMap<>();
        Map<String, Integer> modes = new LinkedHashMap<>();
        for (String state : Arrays.asList(HEALTH_HEALTHY, HEALTH_OUTDATED, HEALTH_OFFLINE)) health.put(state, 0);
        for (String mode : Arrays.asList(MODE_ENFORCE, MODE_MONITOR, MODE_NONE)) modes.put(mode, 0);
        Map<String, Integer> categoryTotals = new LinkedHashMap<>();
        for (String category : CATEGORIES) {
            PeopleQuery query = new PeopleQuery();
            query.categories = Collections.singletonList(category);
            long count = java.util.stream.Stream.concat(snapshot.devices.stream(), snapshot.hookDevicesByLowerName.values().stream())
                    .filter(device -> matchesDeviceFilters(device, query)).count();
            categoryTotals.put(category, (int) count);
        }
        Map<String, Map<String, Object>> osMatrix = new LinkedHashMap<>();
        for (String os : OS_ORDER) osMatrix.put(os, matrixRow("os", os));
        Map<String, Map<String, Object>> browserMatrix = new LinkedHashMap<>();

        List<String> outdatedModuleIds = new ArrayList<>();
        int complianceDevices = 0;
        for (DeviceRow device : snapshot.devices) {
            if (device.compliance) {
                complianceDevices++;
                continue;
            }
            health.merge(device.health, 1, Integer::sum);
            modes.merge(device.guardrailMode, 1, Integer::sum);
            if (HEALTH_OUTDATED.equals(device.health)) outdatedModuleIds.add(device.moduleId);
            Map<String, Object> osRow = device.extension
                    ? browserMatrix.computeIfAbsent(device.browser.isEmpty() ? "other" : device.browser, key -> matrixRow("browser", key))
                    : osMatrix.get(device.os);
            osRow.put("devices", (Integer) osRow.get("devices") + 1);
            osRow.put("totalTools", (Integer) osRow.get("totalTools") + device.toolCount());
            if (device.toolCount() > 0) osRow.put("devicesWithTools", (Integer) osRow.get("devicesWithTools") + 1);
            @SuppressWarnings("unchecked")
            Map<String, Integer> categoryCounts = (Map<String, Integer>) osRow.get("toolsByCategory");
            for (String category : CATEGORIES) {
                int hasCategory = device.toolsByCategory.get(category) > 0 ? 1 : 0;
                categoryCounts.merge(category, hasCategory, Integer::sum);
            }
        }

        Map<String, Object> hookRow = matrixRow("hook", "claude");
        @SuppressWarnings("unchecked")
        Map<String, Integer> hookCategoryCounts = (Map<String, Integer>) hookRow.get("toolsByCategory");
        for (DeviceRow device : snapshot.hookDevicesByLowerName.values()) {
            hookRow.put("devices", (Integer) hookRow.get("devices") + 1);
            hookRow.put("totalTools", (Integer) hookRow.get("totalTools") + device.toolCount());
            if (device.toolCount() > 0) hookRow.put("devicesWithTools", (Integer) hookRow.get("devicesWithTools") + 1);
            for (String category : CATEGORIES) {
                if (device.toolsByCategory.get(category) > 0) {
                    hookCategoryCounts.merge(category, 1, Integer::sum);
                }
            }
        }

        List<Map<String, Object>> osRows = finalizedMatrixRows(osMatrix);
        List<Map<String, Object>> browserRows = finalizedMatrixRows(browserMatrix);

        int[] histogram = new int[RISK_BUCKETS];
        int highRisk = 0;
        for (EmployeeRow employee : snapshot.employees) {
            histogram[Math.min((int) (employee.riskScore * RISK_BUCKETS / RISK_MAX), RISK_BUCKETS - 1)]++;
            if (employee.riskScore >= HIGH_RISK_SCORE) highRisk++;
        }
        List<Integer> histogramList = new ArrayList<>();
        for (int count : histogram) histogramList.add(count);

        Set<String> teamOptions = new TreeSet<>();
        for (EmployeeRow employee : snapshot.employees) {
            teamOptions.addAll(employee.teams);
            if (employee.teams.isEmpty()) teamOptions.add(UNTAGGED_TEAM);
        }
        overview.put("teamOptions", new ArrayList<>(teamOptions));
        Set<String> tagOptions = new TreeSet<>();
        for (DeviceRow device : snapshot.devices) for (Map<String, String> tag : device.tags) tagOptions.add(tagPair(tag));
        overview.put("tagOptions", new ArrayList<>(tagOptions));
        overview.put("deviceCount", snapshot.devices.size() + snapshot.hookDevicesByLowerName.size());
        overview.put("inferenceHookDevices", snapshot.hookDevicesByLowerName.size());
        overview.put("complianceDevices", complianceDevices);
        overview.put("employeeCount", snapshot.employees.size());
        overview.put("agentHealth", health);
        overview.put("guardrailModes", modes);
        overview.put("outdatedModuleIds", outdatedModuleIds);
        overview.put("latestVersionByOs", snapshot.latestVersionByOs);
        overview.put("osMatrix", osRows);
        overview.put("browserMatrix", browserRows);
        overview.put("hookMatrix", snapshot.hookDevicesByLowerName.isEmpty() ? null : hookRow);
        overview.put("categoryTotals", categoryTotals);
        overview.put("riskHistogram", histogramList);
        overview.put("highRiskEmployees", highRisk);
        overview.put("toolsAvailable", snapshot.toolsAvailable);
        overview.put("violationsAvailable", snapshot.violationsAvailable);
        overview.put("riskAvailable", snapshot.riskAvailable);
        return overview;
    }

    // Full detail including tools for the flyout; devices resolve by key, name or host prefix, employees by username.
    public Map<String, Object> detail(Snapshot snapshot, String kind, String id) {
        if (id == null) return null;
        if ("device".equals(kind)) {
            DeviceRow device = snapshot.devicesByLowerName.get(id);
            if (device == null) device = snapshot.devicesByLowerName.get(id.toLowerCase(Locale.ROOT));
            if (device == null) device = snapshot.hookDevicesByLowerName.get(id.toLowerCase(Locale.ROOT));
            if (device == null) device = findDeviceByAlias(snapshot, id);
            if (device == null) return null;
            Map<String, Object> detail = device.toDetailMap();
            attachRiskScoreFactors(Collections.singletonList(detail), Collections.singletonList(device.riskCollectionId));
            detail.put("violationStartTimestamp", snapshot.violationStartTimestamp);
            detail.put("violationEndTimestamp", snapshot.violationEndTimestamp);
            return detail;
        }
        for (EmployeeRow employee : snapshot.employees) {
            if (!employee.username.equalsIgnoreCase(id)) continue;
            Map<String, Object> detail = employee.toMap();
            attachRiskScoreFactors(Collections.singletonList(detail), Collections.singletonList(employee.riskCollectionId));
            List<Map<String, Object>> devices = new ArrayList<>();
            for (DeviceRow device : devicesOf(snapshot, employee)) devices.add(device.toDetailMap());
            detail.put("deviceDetails", devices);
            Set<String> violationHosts = new LinkedHashSet<>();
            for (DeviceRow device : devicesOf(snapshot, employee)) violationHosts.addAll(device.violationHosts);
            detail.put("violationHosts", new ArrayList<>(violationHosts));
            detail.put("violationStartTimestamp", snapshot.violationStartTimestamp);
            detail.put("violationEndTimestamp", snapshot.violationEndTimestamp);
            return detail;
        }
        return null;
    }

    private static final List<String> TREND_OS_KEYS = Arrays.asList("mac", "windows", "linux", "unknown");
    private static final List<String> TREND_BROWSER_KEYS = Arrays.asList("chrome", "firefox", "edge", "safari", "other");

    // Cumulative device counts by OS and browser, bucketed by each group's earliest startedTs (first seen).
    public Map<String, Object> trend(Snapshot snapshot, int startTs, int endTs, int now) {
        Map<String, List<Integer>> osFirstSeen = new HashMap<>();
        Map<String, List<Integer>> browserFirstSeen = new HashMap<>();
        List<Integer> all = new ArrayList<>();
        for (DeviceRow device : snapshot.devices) {
            int ts = device.firstSeen;
            all.add(ts);
            if (device.extension) {
                String browser = TREND_BROWSER_KEYS.contains(device.browser) ? device.browser : "other";
                browserFirstSeen.computeIfAbsent(browser, key -> new ArrayList<>()).add(ts);
            } else {
                String os = OS_MAC.equals(device.os) ? "mac" : OS_WINDOWS.equals(device.os) ? "windows" : OS_LINUX.equals(device.os) ? "linux" : "unknown";
                osFirstSeen.computeIfAbsent(os, key -> new ArrayList<>()).add(ts);
            }
        }
        int end = endTs > 0 ? endTs : now;
        List<AgenticObserveAction.MonthSlot> slots = AgenticObserveAction.buildWindowSlots(startTs, endTs, AgenticObserveAction.earliestTs(all));
        List<String> labels = new ArrayList<>();
        for (AgenticObserveAction.MonthSlot slot : slots) labels.add(slot.label);
        Map<String, Object> osTrend = new LinkedHashMap<>();
        for (String key : TREND_OS_KEYS) osTrend.put(key, AgenticObserveAction.cumulativeCounts(osFirstSeen.getOrDefault(key, new ArrayList<>()), slots, end));
        Map<String, Object> browserTrend = new LinkedHashMap<>();
        for (String key : TREND_BROWSER_KEYS) browserTrend.put(key, AgenticObserveAction.cumulativeCounts(browserFirstSeen.getOrDefault(key, new ArrayList<>()), slots, end));
        Map<String, Object> trend = new LinkedHashMap<>();
        trend.put("monthLabels", labels);
        trend.put("osTrend", osTrend);
        trend.put("browserTrend", browserTrend);
        return trend;
    }

    // Fallback lookup for deep links: device name, browser identity, or a collection host prefix.
    private static DeviceRow findDeviceByAlias(Snapshot snapshot, String id) {
        String idKey = identityKey(id);
        for (DeviceRow device : snapshot.devices) {
            if (device.name.equalsIgnoreCase(id)) return device;
            if (device.extension && !idKey.isEmpty() && identityKey(device.name).equals(idKey)) return device;
            for (ToolRow tool : device.tools) {
                if (tool.hostName != null && tool.hostName.split("\\.")[0].equalsIgnoreCase(id)) return device;
            }
        }
        // A Claude Compliance user, opened by the device id its collections carry ("ronnie-swafford"), not its name ("Ronnie Swafford").
        return snapshot.complianceByHostLabel.get(id.toLowerCase(Locale.ROOT));
    }

    // Filters, sorts and slices the snapshot's device list; this is the Devices tab's data source.
    public List<Map<String, Object>> pageDevices(Snapshot snapshot, PeopleQuery query, long[] totalOut) {
        List<String[]> terms = parseTerms(query.text);
        List<DeviceRow> matching = new ArrayList<>();
        List<DeviceRow> candidates = new ArrayList<>(snapshot.devices);
        candidates.addAll(snapshot.hookDevicesByLowerName.values());
        for (DeviceRow device : candidates) {
            if (!matchesDeviceFilters(device, query)) continue;
            if (!deviceMatchesAllTerms(device, terms)) continue;
            if (query.agentIssues && (device.compliance || HEALTH_HEALTHY.equals(device.health))) continue;
            if (query.agentActive && (device.compliance || !STATUS_ACTIVE.equals(device.status))) continue;
            if (query.hasUnapproved && device.unapprovedTools == 0) continue;
            if (query.usesPersonal && device.personalAccounts == 0) continue;
            if (query.usesAi && device.toolCount() == 0) continue;
            if (query.riskMin > 0 && device.riskScore < query.riskMin) continue;
            if (query.riskMax < RISK_MAX && device.riskScore >= query.riskMax) continue;
            if (notEmpty(query.teams) && !matchesTeams(deviceTeams(device), query.teams)) continue;
            matching.add(device);
        }
        matching.sort(deviceComparator(query).thenComparing(device -> device.key));
        totalOut[0] = matching.size();
        List<DeviceRow> sliced = slice(matching, query);
        List<Map<String, Object>> page = new ArrayList<>();
        List<Integer> riskCollectionIds = new ArrayList<>();
        for (DeviceRow device : sliced) {
            page.add(deviceRow(device, query));
            riskCollectionIds.add(device.riskCollectionId);
        }
        attachRiskScoreFactors(page, riskCollectionIds);
        return page;
    }

    private static Map<String, Integer> violationsOf(DeviceRow device, PeopleQuery query) {
        if (query.violationsOverride == null) return device.violationsBySeverity;
        return query.violationsOverride.getOrDefault(device.key, NO_VIOLATIONS);
    }

    // The device's row, showing the same violation counts it was filtered on.
    private static Map<String, Object> deviceRow(DeviceRow device, PeopleQuery query) {
        Map<String, Object> row = device.toMap();
        if (query.violationsOverride != null) {
            Map<String, Integer> counts = violationsOf(device, query);
            row.put("violations", counts);
            row.put("violationCount", sum(counts));
        }
        return row;
    }

    // Filters, sorts and slices the employee list; device filters match if any of the employee's devices match.
    public List<Map<String, Object>> pageEmployees(Snapshot snapshot, PeopleQuery query, long[] totalOut) {
        List<String[]> terms = parseTerms(query.text);
        boolean deviceFiltered = notEmpty(query.osList) || notEmpty(query.browserList) || query.inferenceHooksOnly || query.complianceOnly || notEmpty(query.categories)
                || notEmpty(query.healthStates) || notEmpty(query.guardrailModes);
        List<EmployeeRow> matching = new ArrayList<>();
        for (EmployeeRow employee : snapshot.employees) {
            List<DeviceRow> devices = devicesOf(snapshot, employee);
            if (deviceFiltered && devices.stream().noneMatch(device -> matchesDeviceFilters(device, query))) continue;
            if (!employeeMatchesAllTerms(employee, devices, terms)) continue;
            if (notEmpty(query.teams) && !matchesTeams(employee.teams, query.teams)) continue;
            if (notEmpty(query.violationSeverities) && query.violationSeverities.stream().noneMatch(severity -> employee.violationsBySeverity.getOrDefault(severity, 0) > 0)) continue;
            if (query.usesAi && employee.toolCount == 0) continue;
            if (query.hasUnapproved && employee.unapprovedTools == 0) continue;
            if (query.usesPersonal && employee.personalAccounts == 0) continue;
            if (employee.riskScore < query.riskMin) continue;
            if (query.riskMax < RISK_MAX && employee.riskScore >= query.riskMax) continue;
            matching.add(employee);
        }
        matching.sort(employeeComparator(query));
        totalOut[0] = matching.size();
        List<EmployeeRow> sliced = slice(matching, query);
        List<Map<String, Object>> page = new ArrayList<>();
        List<Integer> riskCollectionIds = new ArrayList<>();
        for (EmployeeRow employee : sliced) {
            page.add(employee.toMap());
            riskCollectionIds.add(employee.riskCollectionId);
        }
        attachRiskScoreFactors(page, riskCollectionIds);
        return page;
    }

    /**
     * One aggregation for this page's winning collections; puts {@code riskScoreFactors} on each
     * row whose winning ApiInfo has a non-empty saved breakdown.
     */
    private static void attachRiskScoreFactors(List<Map<String, Object>> rows, List<Integer> riskCollectionIds) {
        if (rows == null || riskCollectionIds == null || rows.isEmpty()) return;
        Set<Integer> ids = new HashSet<>();
        for (Integer id : riskCollectionIds) {
            if (RiskScoreExplainer.isSetCollectionId(id)) ids.add(id);
        }
        if (ids.isEmpty()) return;
        RiskScoreExplainer.LoadResult loaded = RiskScoreExplainer.loadHighestRiskApiInfoByCollectionResult(ids);
        if (loaded.unavailable) return;
        for (int i = 0; i < rows.size() && i < riskCollectionIds.size(); i++) {
            Integer collectionId = riskCollectionIds.get(i);
            if (!RiskScoreExplainer.isSetCollectionId(collectionId)) continue;
            ApiInfo winning = loaded.byCollection.get(collectionId);
            Object displayed = rows.get(i).get("riskScore");
            double displayedScore = displayed instanceof Number ? ((Number) displayed).doubleValue() : 0;
            RiskScoreExplainer.putExplanationIfMatches(rows.get(i), winning, displayedScore);
        }
    }

    private static List<DeviceRow> devicesOf(Snapshot snapshot, EmployeeRow employee) {
        List<DeviceRow> devices = new ArrayList<>();
        for (String key : employee.deviceKeys) {
            DeviceRow device = snapshot.devicesByLowerName.get(key);
            if (device == null) device = snapshot.hookDevicesByLowerName.get(key);
            if (device != null) devices.add(device);
        }
        return devices;
    }

    // Applies the structured filters (OS or browser, health, mode, category, tags, violation severity) to one device.
    private static boolean matchesDeviceFilters(DeviceRow device, PeopleQuery query) {
        if (notEmpty(query.osList) || notEmpty(query.browserList) || query.inferenceHooksOnly || query.complianceOnly) {
            boolean osMatch = !device.extension && !device.hook && !device.compliance && notEmpty(query.osList) && query.osList.contains(device.os);
            boolean browserMatch = device.extension && notEmpty(query.browserList) && query.browserList.contains(device.browser.isEmpty() ? "other" : device.browser);
            boolean hookMatch = device.hook && query.inferenceHooksOnly;
            boolean complianceMatch = device.compliance && query.complianceOnly;
            if (!osMatch && !browserMatch && !hookMatch && !complianceMatch) return false;
        }
        if ((device.hook || device.compliance) && (notEmpty(query.healthStates) || notEmpty(query.guardrailModes))) return false;
        if (notEmpty(query.healthStates) && !query.healthStates.contains(device.health)) return false;
        if (notEmpty(query.guardrailModes) && !query.guardrailModes.contains(device.guardrailMode)) return false;
        if (notEmpty(query.violationSeverities) && query.violationSeverities.stream().noneMatch(severity -> violationsOf(device, query).getOrDefault(severity, 0) > 0)) return false;
        if (notEmpty(query.tagPairs) && device.tags.stream().noneMatch(tag -> query.tagPairs.contains(tagPair(tag)))) return false;
        if (notEmpty(query.categories)) {
            for (String category : query.categories) {
                if (device.toolsByCategory.getOrDefault(category, 0) > 0) return true;
                if (usesAgentClient(device, category)) return true;
            }
            return false;
        }
        return true;
    }

    // Splits search text into key:value terms (owner:, os:, tag: and so on) and plain terms.
    static List<String[]> parseTerms(String text) {
        List<String[]> terms = new ArrayList<>();
        if (text == null) return terms;
        for (String token : text.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (token.isEmpty()) continue;
            int colon = token.indexOf(':');
            if (colon > 0 && colon < token.length() - 1) {
                terms.add(new String[]{token.substring(0, colon), token.substring(colon + 1)});
            } else {
                terms.add(new String[]{null, token});
            }
        }
        return terms;
    }

    private static List<String> deviceTeams(DeviceRow device) {
        List<String> teams = new ArrayList<>();
        for (Map<String, String> tag : device.tags) {
            if (TEAM_TAG_KEY.equals(tag.get("key")) && tag.get("value") != null) teams.add(tag.get("value").trim().toLowerCase(Locale.ROOT));
        }
        return teams;
    }

    private static String tagPair(Map<String, String> tag) {
        return tag.get("key") + "=" + tag.get("value");
    }

    private static boolean anyTagContains(DeviceRow device, String value) {
        for (Map<String, String> tag : device.tags) {
            if (contains(tagPair(tag), value)) return true;
        }
        return false;
    }

    private static boolean deviceMatchesAllTerms(DeviceRow device, List<String[]> terms) {
        for (String[] term : terms) {
            if (!deviceMatchesTerm(device, term[0], term[1])) return false;
        }
        return true;
    }

    private static boolean deviceMatchesTerm(DeviceRow device, String key, String value) {
        if (key == null) {
            return contains(device.name, value) || contains(device.username, value) || contains(device.os, value)
                    || contains(device.version, value) || anyToolContains(device, value) || anyTagContains(device, value);
        }
        switch (key) {
            case "device": return contains(device.name, value);
            case "owner":
            case "user": return contains(device.username, value);
            case "os": return contains(device.os, value);
            case "health": return contains(device.health, value);
            case "mode": return contains(device.guardrailMode, value);
            case "version": return contains(device.version, value);
            case "tool": return anyToolContains(device, value);
            case "tag": return anyTagContains(device, value);
            case "category": return hasCategory(device, value);
            default: return false;
        }
    }

    private static boolean employeeMatchesAllTerms(EmployeeRow employee, List<DeviceRow> devices, List<String[]> terms) {
        for (String[] term : terms) {
            String key = term[0];
            String value = term[1];
            boolean matched;
            if (key == null) {
                matched = contains(employee.username, value) || anyContains(employee.teams, value)
                        || devices.stream().anyMatch(device -> deviceMatchesTerm(device, null, value));
            } else if ("user".equals(key) || "owner".equals(key)) {
                matched = contains(employee.username, value);
            } else if ("team".equals(key)) {
                matched = anyContains(employee.teams, value);
            } else {
                matched = devices.stream().anyMatch(device -> deviceMatchesTerm(device, key, value));
            }
            if (!matched) return false;
        }
        return true;
    }

    private static boolean anyToolContains(DeviceRow device, String value) {
        for (ToolRow tool : device.tools) {
            if (contains(tool.name, value) || contains(tool.client, value)) return true;
        }
        return false;
    }

    // Same rule as the Overview (AtlasCategory.of): a device uses an agent or IDE assistant when that client runs any agent or MCP tool on it, even through an MCP server.
    private static boolean usesAgentClient(DeviceRow device, String category) {
        if (!CAT_AGENTS.equals(category) && !CAT_IDE.equals(category)) return false;
        for (ToolRow tool : device.tools) {
            // A plugin's MCP server does not count toward the agent it is installed on, as on the Overview.
            if (tool.plugin != null) continue;
            if (!CAT_AGENTS.equals(tool.category) && !CAT_IDE.equals(tool.category) && !CAT_MCP.equals(tool.category)) continue;
            String client = Constants.AKTO_AI_AGENT_TAG.equals(tool.client) ? tool.agent : tool.client;
            if (client == null || !AgenticObserveUtil.CLIENT_TYPE_AI_AGENT.equals(McpClientRegistry.getAgentTypeFromValue(client))) continue;
            if (category.equals(McpClientRegistry.isIdeAssistant(client) ? CAT_IDE : CAT_AGENTS)) return true;
        }
        return false;
    }

    private static boolean hasCategory(DeviceRow device, String value) {
        for (Map.Entry<String, Integer> entry : device.toolsByCategory.entrySet()) {
            if (entry.getValue() > 0 && contains(entry.getKey(), value)) return true;
        }
        return false;
    }

    private static boolean anyContains(Iterable<String> values, String text) {
        for (String value : values) {
            if (contains(value, text)) return true;
        }
        return false;
    }

    private static boolean contains(String value, String lowerText) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerText);
    }

    // No team tag matches only the untagged filter value.
    private static boolean matchesTeams(Collection<String> teams, List<String> wanted) {
        return teams.isEmpty() ? wanted.contains(UNTAGGED_TEAM) : teams.stream().anyMatch(wanted::contains);
    }

    private static boolean notEmpty(List<String> values) {
        return values != null && !values.isEmpty();
    }

    // Applies skip and limit from the query to an already filtered and sorted list.
    private static <T> List<T> slice(List<T> rows, PeopleQuery query) {
        int from = Math.min(Math.max(query.skip, 0), rows.size());
        int to = from + Math.min(Math.max(query.limit, 1), rows.size() - from);
        return rows.subList(from, to);
    }

    private static Comparator<DeviceRow> deviceComparator(PeopleQuery query) {
        Comparator<DeviceRow> comparator;
        switch (query.sortKey == null ? "" : query.sortKey) {
            case "name": comparator = Comparator.comparing(d -> d.name.toLowerCase(Locale.ROOT)); break;
            case "owner": comparator = Comparator.comparing(d -> d.username.toLowerCase(Locale.ROOT)); break;
            case "os": comparator = Comparator.comparing(d -> d.os); break;
            case "health": comparator = Comparator.comparing(d -> d.health); break;
            case "guardrailMode": comparator = Comparator.comparing(d -> d.guardrailMode); break;
            case "toolCount": comparator = Comparator.comparingInt(DeviceRow::toolCount); break;
            case "unapprovedTools": comparator = Comparator.comparingInt(d -> d.unapprovedTools); break;
            case "riskScore": comparator = Comparator.comparingDouble(d -> d.riskScore); break;
            case "violations": comparator = Comparator.comparingInt(d -> sum(violationsOf(d, query))); break;
            default: comparator = Comparator.comparingInt(d -> d.lastHeartbeat);
        }
        return query.sortOrder >= 0 ? comparator : comparator.reversed();
    }

    private static Comparator<EmployeeRow> employeeComparator(PeopleQuery query) {
        Comparator<EmployeeRow> comparator;
        switch (query.sortKey == null ? "" : query.sortKey) {
            case "username": comparator = Comparator.comparing(e -> e.username.toLowerCase(Locale.ROOT)); break;
            case "deviceCount": comparator = Comparator.comparingInt(e -> e.deviceNames.size()); break;
            case "toolCount": comparator = Comparator.comparingInt(e -> e.toolCount); break;
            case "unapprovedTools": comparator = Comparator.comparingInt(e -> e.unapprovedTools); break;
            case "personalAccounts": comparator = Comparator.comparingInt(e -> e.personalAccounts); break;
            case "violations": comparator = Comparator.comparingInt(e -> sum(e.violationsBySeverity)); break;
            case "lastActive": comparator = Comparator.comparingInt(e -> e.lastActive); break;
            default: comparator = Comparator.comparingDouble(e -> e.riskScore);
        }
        return query.sortOrder >= 0 ? comparator : comparator.reversed();
    }

    private static Map<String, Integer> emptySeverityCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String severity : SEVERITIES) counts.put(severity, 0);
        return counts;
    }

    private static int sum(Map<String, Integer> counts) {
        int total = 0;
        for (int count : counts.values()) total += count;
        return total;
    }

    // Filters out empty and placeholder usernames ("-" is the device map's "no owner") so they don't become employees.
    public static boolean isRealUsername(String username) {
        return username != null && !username.trim().isEmpty() && !NO_OWNER_PLACEHOLDER.equals(username.trim())
                && !UNKNOWN_USERNAME_PLACEHOLDER.equalsIgnoreCase(username.trim());
    }

    private static boolean seenInWindow(Integer lastSeen, int startTs, int endTs) {
        if (lastSeen == null) return false;
        if (startTs > 0 && lastSeen < startTs) return false;
        return endTs <= 0 || lastSeen <= endTs;
    }

    static int[] parseVersion(String version) {
        if (version == null) return null;
        Matcher matcher = VERSION.matcher(version.trim());
        if (!matcher.find()) return null;
        return new int[]{Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3))};
    }

    static int compareVersions(int[] left, int[] right) {
        for (int i = 0; i < 3; i++) {
            if (left[i] != right[i]) return Integer.compare(left[i], right[i]);
        }
        return 0;
    }

    // Maps module_info os and platform strings to macos, windows, linux or unknown.
    static String normalizeOs(String os, String platform) {
        String value = (os != null ? os : platform != null ? platform : "").toLowerCase(Locale.ROOT);
        if (value.startsWith("mac") || value.contains("darwin")) return OS_MAC;
        if (value.startsWith("win")) return OS_WINDOWS;
        if (value.contains("linux") || value.contains("x11") || value.contains("ubuntu")) return OS_LINUX;
        return OS_UNKNOWN;
    }
}
