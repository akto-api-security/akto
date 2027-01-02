package com.akto.dto.monitoring;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class ModuleInfo {

    public static final String MODULE_TYPE = "moduleType";
    private ModuleType moduleType;
    public static final String CURRENT_VERSION = "currentVersion";
    private String currentVersion;
    private String id;//UUID
    public static final String AGENT_DESCRIPTION = "agentDescription";
    @Getter @Setter
    private String agentDescription;
    public static final String STARTED_TS = "startedTs";
    private int startedTs;
    public static final String LAST_HEARTBEAT_RECEIVED = "lastHeartbeatReceived";
    private int lastHeartbeatReceived;
    public static final String NAME = "name";
    private String name;
    public static final String ADDITIONAL_DATA = "additionalData";
    private Map<String, Object> additionalData;

    @Getter @Setter
    private boolean reboot;
    public static final String _REBOOT = "reboot";

    @Getter @Setter
    private boolean deleteTopicAndReboot;
    public static final String DELETE_TOPIC_AND_REBOOT = "deleteTopicAndReboot";

    // id of the auth token the module heartbeats with, stamped by cyborg from the verified token
    public static final String TOKEN_ID = "tokenId";
    @Getter @Setter
    private String tokenId;

    public static final String MINI_RUNTIME_NAME = "miniRuntimeName";

    @Getter @Setter
    private String miniRuntimeName;

    // additionalData fields that name a device's owner, in priority order.
    private static final String[] OWNER_USERNAME_FIELDS = {"username", "userName", "user", "email"};

    // additionalData.provider of a module that is a Claude Compliance user, not an installed agent.
    public static final String CLAUDE_COMPLIANCE_PROVIDER = "claude";

    public static boolean isClaudeCompliance(Map<String, Object> additionalData) {
        return additionalData != null && CLAUDE_COMPLIANCE_PROVIDER.equals(additionalData.get("provider"));
    }

    private static final Pattern NON_HOST_LABEL = Pattern.compile("[^a-z0-9-]+");
    private static final Pattern REPEATED_HYPHENS = Pattern.compile("-{2,}");
    private static final Pattern EDGE_HYPHENS = Pattern.compile("^-+|-+$");
    private static final int MAX_HOST_LABEL = 63;

    /**
     * A device name as a host label, like akto-gateway's shield.SanitizeName: "Jane van der Doe" -> "jane-van-der-doe".
     * Claude Compliance modules are named after a person, while their collections and events carry this label as the device id.
     */
    public static String hostLabel(String name) {
        if (name == null) return "";
        // One character at a time, like Go's strings.ToLower ("İ" -> "i", not "i" + a combining dot).
        String lower = name.codePoints().map(Character::toLowerCase).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        String label = NON_HOST_LABEL.matcher(lower).replaceAll("-");
        label = EDGE_HYPHENS.matcher(REPEATED_HYPHENS.matcher(label).replaceAll("-")).replaceAll("");
        return label.length() > MAX_HOST_LABEL ? EDGE_HYPHENS.matcher(label.substring(0, MAX_HOST_LABEL)).replaceAll("") : label;
    }

    /** The device owner's username from additionalData: the first non-empty owner field (may be "-"). Atlas Overview and Devices & employees both read owners this way. */
    public static String ownerUsernameOf(Map<String, Object> additionalData) {
        if (additionalData == null) return null;
        for (String field : OWNER_USERNAME_FIELDS) {
            Object value = additionalData.get(field);
            if (value instanceof String && !((String) value).isEmpty()) return (String) value;
        }
        return null;
    }

    public ModuleType getModuleType() {
        return moduleType;
    }

    public void setModuleType(ModuleType moduleType) {
        this.moduleType = moduleType;
    }

    public String getCurrentVersion() {
        return currentVersion;
    }

    public void setCurrentVersion(String currentVersion) {
        this.currentVersion = currentVersion;
    }

    public int getStartedTs() {
        return startedTs;
    }

    public void setStartedTs(int startedTs) {
        this.startedTs = startedTs;
    }

    public String getId() {
        if (id == null) {
            return UUID.randomUUID().toString();
        }
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public int getLastHeartbeatReceived() {
        return lastHeartbeatReceived;
    }

    public void setLastHeartbeatReceived(int lastHeartbeatReceived) {
        this.lastHeartbeatReceived = lastHeartbeatReceived;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Map<String, Object> getAdditionalData() {
        return additionalData;
    }

    public void setAdditionalData(Map<String, Object> additionalData) {
        this.additionalData = additionalData;
    }

    public enum ModuleType {
        MINI_RUNTIME,
        MINI_TESTING,
        K8S,
        EBPF,
        THREAT_DETECTION,
        MCP_ENDPOINT_SHIELD,
        DATA_INGESTION,
        TRAFFIC_COLLECTOR,
        AKTO_AGENT_GATEWAY,
        DAST,
        AGENTIC_TESTING,
        GUARDRAIL, // guardrails-service,
        ACCOUNT_JOB_EXECUTOR,
        SMART_TESTING,
        // autoscaler for MINI_TESTING pods; heartbeats from mini-testing-orchestrator
        MINI_TESTING_ORCHESTRATOR
    }

}
