package com.akto.dao.monitoring;


import com.mongodb.ReadPreference;
import com.akto.dao.AccountsContextDao;
import com.akto.dao.MCollection;
import com.akto.dto.monitoring.ModuleInfo;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import org.bson.conversions.Bson;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class ModuleInfoDao extends AccountsContextDao<ModuleInfo> {
    @Override
    public String getCollName() {
        return "module_info";
    }

    public static final ModuleInfoDao instance = new ModuleInfoDao();
    public static final ModuleInfoDao dashboardReads = new ModuleInfoDao(ReadPreference.secondaryPreferred());

    private ModuleInfoDao(ReadPreference preference) {
        super(preference);
    }
    private ModuleInfoDao(){}

    @Override
    public Class<ModuleInfo> getClassT() {
        return ModuleInfo.class;
    }

    public void createIndicesIfAbsent() {
        // moduleType is the most common single-field filter
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            new String[]{ ModuleInfo.MODULE_TYPE }, false);

        // moduleType + lastHeartbeatReceived — used in heartbeat threshold queries
        MCollection.createIndexIfAbsent(getDBName(), getCollName(),
            new String[]{ ModuleInfo.MODULE_TYPE, ModuleInfo.LAST_HEARTBEAT_RECEIVED }, false);

        // the admin token list finds the modules of a token by tokenId; sparse since most rows have none
        MCollection.createIndexIfAbsent(getDBName(), getCollName(), Indexes.ascending(ModuleInfo.TOKEN_ID),
            new IndexOptions().name("tokenId_1").sparse(true));
    }

    // Computed fresh on every call from module_info (updated every heartbeat) rather than
    // from AgenticUsers.devices, which is only ever backfilled once by a startup migration
    // and never kept in sync with devices that report in afterwards.
    //
    // Uses ModuleInfo.name (== the Go agent's GetDeviceLabel(), "{hostname}-{first8ofMachineID}"),
    // NOT additionalData.deviceId (the raw machine ID) — the enforcement layer's
    // filterPoliciesByDeviceId (guardrails-service/.../validator/service.go) matches
    // ApplyToDeviceIds against the device-label prefix parsed out of mcpServerName, which is
    // built from GetDeviceLabel(), never the raw machine ID. Using additionalData.deviceId here
    // would silently make Team/Role/Device targeting match nothing at enforcement time.
    public Map<String, Set<String>> fetchUsernameToDeviceIdsForEndpointShield() {
        List<ModuleInfo> modules = findAll(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD),
            Projections.include(ModuleInfo.NAME, ModuleInfo.ADDITIONAL_DATA));
        Map<String, Set<String>> result = new HashMap<>();
        for (ModuleInfo m : modules) {
            Map<String, Object> ad = m.getAdditionalData();
            if (ad == null) continue;
            // Fall back to email for identities that report no username (e.g. browser extension, Claude Desktop).
            Object rawUsername = ad.get("username") != null ? ad.get("username") : ad.get("email");
            if (rawUsername == null) continue;
            String username = String.valueOf(rawUsername).trim();
            String deviceId = m.getName() == null ? "" : m.getName().trim();
            if (username.isEmpty() || deviceId.isEmpty()) continue;
            result.computeIfAbsent(username, k -> new HashSet<>()).add(deviceId);
        }
        return result;
    }

    // Companion to fetchUsernameToDeviceIdsForEndpointShield: username -> email. Some agentic
    // identities only ever exist via module_info reporting (e.g. a browser extension or the
    // Claude Desktop app, which reports additionalData.email but never gets an agent_users doc
    // created for it) — for those, this is the only place their email lives, so GuardrailPolicies
    // targeting-by-user (see GuardrailPoliciesAction#createGuardrailPolicy) re-verifies against
    // this live source instead of trusting a client-supplied email.
    public Map<String, String> fetchUsernameToEmailForEndpointShield() {
        List<ModuleInfo> modules = findAll(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD),
            Projections.include(ModuleInfo.ADDITIONAL_DATA));
        Map<String, String> result = new HashMap<>();
        for (ModuleInfo m : modules) {
            Map<String, Object> ad = m.getAdditionalData();
            if (ad == null || ad.get("username") == null || ad.get("email") == null) continue;
            String username = String.valueOf(ad.get("username")).trim();
            String email = String.valueOf(ad.get("email")).trim();
            if (username.isEmpty() || email.isEmpty()) continue;
            result.putIfAbsent(username, email);
        }
        return result;
    }

    // Server-side port of endpointShieldHelper.js's buildUsernameMapFromModuleInfos; key shapes must match it exactly.
    public Map<String, String> fetchUsernameLookupMapForEndpointShield() {
        return buildUsernameLookupMap(findAll(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD),
            Projections.include(
                ModuleInfo.NAME,
                ModuleInfo.ADDITIONAL_DATA + ".username",
                ModuleInfo.ADDITIONAL_DATA + ".userName",
                ModuleInfo.ADDITIONAL_DATA + ".user",
                ModuleInfo.ADDITIONAL_DATA + ".email",
                ModuleInfo.ADDITIONAL_DATA + ".deviceId",
                ModuleInfo.ADDITIONAL_DATA + ".endpointId",
                ModuleInfo.ADDITIONAL_DATA + ".provider",
                ModuleInfo.ADDITIONAL_DATA + ".mcpServers")));
    }

    // Pure transform split from the query above; key shapes must match the JS builder exactly.
    public static Map<String, String> buildUsernameLookupMap(List<ModuleInfo> modules) {
        Map<String, String> result = new HashMap<>();
        Map<String, String> complianceUsernameByLabel = new HashMap<>();
        Set<String> ambiguousLabels = new HashSet<>();
        for (ModuleInfo m : modules) {
            Map<String, Object> ad = m.getAdditionalData();
            String username = resolveModuleUsername(ad);
            if (username == null) continue;

            registerDeviceKey(result, username, m.getName());
            collectComplianceLabel(complianceUsernameByLabel, ambiguousLabels, m, username);
            if (ad == null) continue;
            registerDeviceKey(result, username, ad.get("deviceId"));
            registerDeviceKey(result, username, ad.get("endpointId"));
            registerMcpCollectionNames(result, ad.get("mcpServers"), username);
        }
        // A Claude Compliance module is named after a person ("Ronnie Swafford") while its collections carry the host label as
        // device id ("ronnie-swafford"), so that label resolves too. A label two different people share is left out (its hosts
        // stay unattributed, not guessed), and a key an actual device already owns is never overridden.
        complianceUsernameByLabel.forEach((label, username) -> {
            if (!ambiguousLabels.contains(label)) result.putIfAbsent("__deviceId__" + label, username);
        });
        return result;
    }

    private static void registerMcpCollectionNames(Map<String, String> target, Object mcpServers, String username) {
        if (!(mcpServers instanceof Map)) return;
        for (Object serverObj : ((Map<?, ?>) mcpServers).values()) {
            if (!(serverObj instanceof Map)) continue;
            Object collectionName = ((Map<?, ?>) serverObj).get("collectionName");
            if (collectionName instanceof String && !((String) collectionName).isEmpty()) {
                target.put(((String) collectionName).toLowerCase(Locale.ROOT), username);
            }
        }
    }

    // Records a compliance module's host label in the same pass over the modules; a label already taken by a different person is flagged.
    private static void collectComplianceLabel(Map<String, String> usernameByLabel, Set<String> ambiguous, ModuleInfo m, String username) {
        if (!ModuleInfo.isClaudeCompliance(m.getAdditionalData())) return;
        String label = ModuleInfo.hostLabel(m.getName());
        if (label.isEmpty()) return;
        String other = usernameByLabel.putIfAbsent(label, username);
        if (other != null && !other.equalsIgnoreCase(username)) ambiguous.add(label);
    }

    // Matches the JS resolveModuleUsername's candidate order and "-" rejection.
    private static String resolveModuleUsername(Map<String, Object> additionalData) {
        if (additionalData == null) return null;
        for (String field : new String[]{"username", "userName", "user", "email"}) {
            Object raw = additionalData.get(field);
            if (!(raw instanceof String)) continue;
            String v = ((String) raw).trim();
            if (!v.isEmpty() && !"-".equals(v)) return v;
        }
        return null;
    }

    private static void registerDeviceKey(Map<String, String> target, String username, Object rawId) {
        if (rawId == null) return;
        String key = String.valueOf(rawId).toLowerCase(Locale.ROOT);
        if (key.isEmpty()) return;
        target.put("__deviceId__" + key, username);
    }

    // Server-side port of agenticPageBuilders.js's buildModuleDeviceMap; ModuleInfo.name -> {username, os, browserName}.
    public Map<String, Map<String, String>> fetchDeviceMetadataMapForEndpointShield() {
        return buildDeviceMetadataMap(findAll(Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD),
            Projections.include(
                ModuleInfo.NAME,
                ModuleInfo.ADDITIONAL_DATA + ".username",
                ModuleInfo.ADDITIONAL_DATA + ".userName",
                ModuleInfo.ADDITIONAL_DATA + ".user",
                ModuleInfo.ADDITIONAL_DATA + ".email",
                ModuleInfo.ADDITIONAL_DATA + ".os",
                ModuleInfo.ADDITIONAL_DATA + ".browserName")));
    }

    // Pure transform split from the query above; shape must match the JS builder exactly.
    public static Map<String, Map<String, String>> buildDeviceMetadataMap(List<ModuleInfo> modules) {
        Map<String, Map<String, String>> result = new HashMap<>();
        for (ModuleInfo m : modules) {
            String name = m.getName();
            if (name == null || name.isEmpty()) continue;
            Map<String, Object> additionalData = m.getAdditionalData();
            Map<String, String> meta = new HashMap<>();
            // JS uses `||` here, which keeps a literal "-" — deliberately NOT resolveModuleUsername's "-" rejection.
            String ownerUsername = ModuleInfo.ownerUsernameOf(additionalData);
            meta.put("username", ownerUsername != null ? ownerUsername : "-");
            meta.put("os", firstNonEmpty(additionalData, "os"));
            meta.put("browserName", firstNonEmpty(additionalData, "browserName"));
            result.put(name, meta);
        }
        return result;
    }

    // Mirrors the JS `a || b || c` chain: first field holding a non-empty string.
    private static String firstNonEmpty(Map<String, Object> additionalData, String... fields) {
        if (additionalData == null) return null;
        for (String field : fields) {
            Object raw = additionalData.get(field);
            if (raw instanceof String && !((String) raw).isEmpty()) return (String) raw;
        }
        return null;
    }

    public static final String AD_OS = ModuleInfo.ADDITIONAL_DATA + ".os";
    public static final String AD_PLATFORM = ModuleInfo.ADDITIONAL_DATA + ".platform";
    public static final String AD_BROWSER_NAME = ModuleInfo.ADDITIONAL_DATA + ".browserName";
    public static final String AD_PROVIDER = ModuleInfo.ADDITIONAL_DATA + ".provider";
    public static final String AD_SOURCE = ModuleInfo.ADDITIONAL_DATA + ".source";

    // Endpoint shield rows (desktop agents, browser extensions, Claude Compliance users, LiteLLM devices) that heartbeat at or after since.
    public static Bson endpointShieldHeartbeatSince(int since) {
        return Filters.and(
            Filters.eq(ModuleInfo.MODULE_TYPE, ModuleInfo.ModuleType.MCP_ENDPOINT_SHIELD.name()),
            Filters.gte(ModuleInfo.LAST_HEARTBEAT_RECEIVED, since)
        );
    }

    // A browser extension row: every extension heartbeat since v1.0.29 carries browserName ("unknown" when undetected).
    public static Bson browserExtensionFilter() {
        return Filters.exists(AD_BROWSER_NAME, true);
    }
}
