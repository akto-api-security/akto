package com.akto.dto;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

import org.bson.codecs.pojo.annotations.BsonIgnore;
import org.bson.types.ObjectId;

import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.util.enums.GlobalEnums.GuardrailSource;

import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class GuardrailPolicies {

    public static final String EXPIRE_AT = "expireAt";

    private ObjectId id;

    @BsonIgnore
    private String hexId;

    /**
     * Drafts only. BSON Date for the Mongo TTL index on guardrail_policy_drafts.
     * Live policies leave this null.
     */
    private Date expireAt;
    
    private String name;
    private String description;
    private String blockedMessage;
    private BlockedMessageByHeader blockedMessageByHeader;
    private String severity;
    private int createdTimestamp;
    private int updatedTimestamp;
    private String createdBy;
    private String updatedBy;
    
    // Step 2: System Selection
    private String selectedCollection;
    private String selectedModel;
    
    // Step 3: Denied Topics
    private List<DeniedTopic> deniedTopics;
    
    // Step 4: PII Detection
    private List<PiiType> piiTypes;
    
    // Step 4.5: Regex Patterns (old format - backward compatibility)
    private List<String> regexPatterns;
    
    // Step 4.5: Enhanced Regex Patterns (new format with behavior)
    private List<RegexPattern> regexPatternsV2;
    
    // Step 5: Content Filtering
    private Map<String, Object> contentFiltering;

    private LLMRule llmRule;

    private List<RedactionRule> redactionRules;

    // Step 6.5: Base Prompt Rule - for checking intent of user input in agent base prompts with placeholders
    private BasePromptRule basePromptRule;

    // Step 7.5: Gibberish Detection - ML-based detection of nonsensical text
    private GibberishDetection gibberishDetection;

    // Step 7.6: Additional Scanner Detections
    private AnonymizeDetection anonymizeDetection;
    private BanCodeDetection banCodeDetection;
    private SecretsDetection secretsDetection;
    private SentimentDetection sentimentDetection;
    private TokenLimitDetection tokenLimitDetection;

    // Step 7: Server and application settings (old format - backward compatibility)
    private List<String> selectedMcpServers;
    private List<String> selectedAgentServers;
    
    // Step 6: Enhanced Server settings. selectedAgentServersV2 = agents only; LLM entries live in selectedLlmServersV2.
    private List<SelectedServer> selectedMcpServersV2;
    private List<SelectedServer> selectedAgentServersV2;
    private List<SelectedServer> selectedLlmServersV2;
    private boolean applyOnResponse;
    private boolean applyOnRequest;
    private boolean applyToAllServers;

    // Include/Exclude toggle per server list, independently matched by type; empty+negated matches everything, including future assets.
    private boolean negatedAgentServers;
    private boolean negatedMcpServers;
    private boolean negatedLlmServers;

    // Tag/Device targeting — controls which agentic users/devices this policy applies to.
    // targetDeviceIds holds explicitly-picked device IDs ONLY (dropdown shows them labeled by
    // username, but the stored value is the device ID itself — usernames aren't a reliable unique
    // identity).
    private List<String> targetDeviceIds;
    // Explicitly-picked identities (agent_users/module_info username), independent of any device —
    // the "Users" targeting pool (beta; currently only reliably populated for Browser extensions
    // and the Claude Desktop app — see CreateGuardrailPage). Deliberately kept separate from
    // targetDeviceIds/applyToDeviceIds, which is resolved purely at the device level; a Users
    // selection is instead matched downstream by email via userMetadata.
    // Inbound-only: never persisted (see GuardrailPoliciesAction#buildPolicyUpdates). userMetadata
    // is derived solely from this field on save (GuardrailPoliciesAction#createGuardrailPolicy) —
    // never combined with the identities behind targetDeviceIds — so userMetadata alone is the
    // durable record of what was picked here; the UI reconstructs this field on edit from
    // userMetadata's userNames rather than reading it back off the fetched policy.
    @BsonIgnore
    private List<String> targetUserNames;
    // Include/Exclude for targetUserNames/userMetadata. Evaluated in the Go validator (XORed
    // against the email match), not resolved server-side like device/tag negation below.
    private boolean negatedTargetUserNames;
    // Arbitrary device-tag key → values — AND across keys, OR within one key's values. See
    // scripts/migrate_guardrail_target_teams_roles_to_tags.js for converting pre-existing
    // policies that used the old fixed targetTeams/targetRoles fields.
    private Map<String, List<String>> targetTags;

    // Per-tag-key Include/Exclude, keyed like targetTags. Per-key (not one flag for the whole
    // map) because keys AND together — one flag could only negate the whole conjunction.
    private Map<String, Boolean> negatedTargetTags;

    // Include/Exclude for targetDeviceIds. Only one Device row can exist per policy, so unlike
    // negatedTargetTags this doesn't need to be keyed.
    private boolean negatedTargetDeviceIds;
    // null (never set) = targetTags/targetDeviceIds all empty, no targeting configured → apply to all devices.
    // Non-null (possibly empty) List = targeting configured → apply only to these device labels;
    // an empty List means targeting resolved to zero matching devices, so apply to none.
    // null and an empty List are NOT interchangeable — consumers must not use a collapsed
    // falsy/empty check (e.g. !arr || arr.length === 0) that would treat them the same.
    @BsonIgnore
    private List<String> applyToDeviceIds;

    // Snapshot of the agent_users doc(s) behind the selected targets. Inbound (from the UI): each
    // entry carries just the identity (userId/userName) the UI already resolved via
    // fetchAgenticUsers for a selected target — not a full doc. Outbound (after save): replaced
    // with the authoritative doc(s) fetched from AgentUsersDao by that identity (see
    // GuardrailPoliciesAction#createGuardrailPolicy), so the policy can be differentiated by user
    // email downstream, not only by device id. Always re-resolved on save; empty means no selected
    // target's identity matched a real agent_users doc (or no targeting is configured).
    private List<AgenticUsers> userMetadata;

    // Blocked host/path list — any traffic from a listed host is blocked outright.
    // Modeled as objects (not bare strings) so the entry schema can be extended later
    // (e.g. match type, per-entry behaviour) without a data migration.
    private List<BlockedHostEntry> blockedHosts;

    // When true, blockedHosts is an allow-list: hosts matching none of the entries are blocked.
    private boolean blockedHostsAllowOnly;

    // Model restrictions — exact model ids or globs (e.g. "claude-opus-*"), matched against the
    // normalized model of a prompt, tool call, model switch or inference request. Reuses the
    // { pattern } entry shape of blockedHosts.
    private List<BlockedHostEntry> blockedModels;

    // When true, blockedModels is an allow-list: models matching none of the entries are blocked.
    private boolean blockedModelsAllowOnly;

    // Exception phrases — stripped from the text (for evaluation only, never forwarded
    // downstream) before every detector in this policy runs, to avoid false positives on
    // known-safe strings (e.g. sample data, internal keywords). Applied as a union across
    // all policies active for a given request; see guardrails-service validator for the
    // actual redact/restore logic.
    private List<IgnorePhrase> ignorePhrases;

    // Block personal / consumer accounts (non-enterprise email-type users).
    private boolean blockPersonalAccounts;

    // Block public sharing of chats/artifacts
    private boolean blockPublicShare;

    // Anomaly detection configuration (tool-call rate limiting, error storm detection).
    private AnomalyDetection anomalyDetection;

    /** Policy-wide rule behaviour: {@code "block"}, {@code "warn"}, {@code "alert"}, or {@code "approval"}. */
    private String behaviour;

    // Servers explicitly approved to bypass this policy's "approval" behaviour.
    // Keyed logically by serverId (the request Host the enforcement layer matches on).
    // An approval violation is allowed through if the request's server has a valid
    // (non-expired) entry here; otherwise it is blocked like behaviour "block".
    private List<ApprovedServer> approvedServers;

    // Step 7: URL and Confidence Score
    private String url;
    private double confidenceScore;
    
    // Step 8: Review and Finish
    private boolean active;

    // Context source - to identify which dashboard created this guardrail
    private CONTEXT_SOURCE contextSource;

    // Source of this policy (e.g. GITHUB_WORKFLOW for CI/CD-pushed policies)
    private GuardrailSource source;

    // Unique hash from the source system; used for idempotent upserts from GITHUB_WORKFLOW
    private String sourceHash;

    // Modal config
    private ArrayList<ModelConfig> modelConfigs;

    private List<String> enterpriseLicenseComplianceCategories;

    // Skip this policy for enterprise (work email) accounts.
    private boolean skipEnterpriseAccounts;

    // Keep the raw first prompt with the conversation's intent record; off by default.
    private boolean storeRawPrompt;

    public String getHexId() {
        if (this.id != null) {
            return this.id.toHexString();
        }
        return null;
    }

    // Helper methods for backward compatibility - prefer V2 fields if available, fallback to old fields
    public List<RegexPattern> getEffectiveRegexPatterns() {
        if (regexPatternsV2 != null && !regexPatternsV2.isEmpty()) {
            return regexPatternsV2;
        }
        // Convert old format to new format for compatibility
        if (regexPatterns != null && !regexPatterns.isEmpty()) {
            return regexPatterns.stream()
                    .map(pattern -> new RegexPattern(pattern, "block")) // Default behavior
                    .collect(java.util.stream.Collectors.toList());
        }
        return new java.util.ArrayList<>();
    }

    public List<SelectedServer> getEffectiveSelectedMcpServers() {
        if (selectedMcpServersV2 != null && !selectedMcpServersV2.isEmpty()) {
            return selectedMcpServersV2;
        }
        // Convert old format to new format for compatibility
        if (selectedMcpServers != null && !selectedMcpServers.isEmpty()) {
            return selectedMcpServers.stream()
                    .map(serverId -> new SelectedServer(serverId, serverId)) // ID as name for old data
                    .collect(java.util.stream.Collectors.toList());
        }
        return new java.util.ArrayList<>();
    }

    public List<SelectedServer> getEffectiveSelectedAgentServers() {
        if (selectedAgentServersV2 != null && !selectedAgentServersV2.isEmpty()) {
            return selectedAgentServersV2;
        }

        if (selectedLlmServersV2 != null) {
            return new java.util.ArrayList<>();
        }
        // Convert old format to new format for compatibility
        if (selectedAgentServers != null && !selectedAgentServers.isEmpty()) {
            return selectedAgentServers.stream()
                    .map(serverId -> new SelectedServer(serverId, serverId)) // ID as name for old data
                    .collect(java.util.stream.Collectors.toList());
        }
        return new java.util.ArrayList<>();
    }

    // No legacy fallback — this list is new, there's no old-format data to fall back to.
    public List<SelectedServer> getEffectiveSelectedLlmServers() {
        if (selectedLlmServersV2 != null) {
            return selectedLlmServersV2;
        }
        return new java.util.ArrayList<>();
    }

    public GuardrailPolicies(String name, String description, String blockedMessage, String severity, int createdTimestamp,
                           int updatedTimestamp, String createdBy, String updatedBy, String selectedCollection,
                           String selectedModel, List<DeniedTopic> deniedTopics, List<PiiType> piiTypes,
                           List<String> regexPatterns, List<RegexPattern> regexPatternsV2, Map<String, Object> contentFiltering,
                           LLMRule llmRule, BasePromptRule basePromptRule, GibberishDetection gibberishDetection,
                           List<String> selectedMcpServers, List<String> selectedAgentServers,
                           List<SelectedServer> selectedMcpServersV2, List<SelectedServer> selectedAgentServersV2,
                           boolean applyOnResponse, boolean applyOnRequest, String url, double confidenceScore, boolean active,
                           CONTEXT_SOURCE contextSource) {
        this.name = name;
        this.description = description;
        this.blockedMessage = blockedMessage;
        this.severity = severity;
        this.createdTimestamp = createdTimestamp;
        this.updatedTimestamp = updatedTimestamp;
        this.createdBy = createdBy;
        this.updatedBy = updatedBy;
        this.selectedCollection = selectedCollection;
        this.selectedModel = selectedModel;
        this.deniedTopics = deniedTopics;
        this.piiTypes = piiTypes;
        this.regexPatterns = regexPatterns;
        this.regexPatternsV2 = regexPatternsV2;
        this.contentFiltering = contentFiltering;
        this.llmRule = llmRule;
        this.basePromptRule = basePromptRule;
        this.gibberishDetection = gibberishDetection;
        this.selectedMcpServers = selectedMcpServers;
        this.selectedAgentServers = selectedAgentServers;
        this.selectedMcpServersV2 = selectedMcpServersV2;
        this.selectedAgentServersV2 = selectedAgentServersV2;
        this.applyOnResponse = applyOnResponse;
        this.applyOnRequest = applyOnRequest;
        this.url = url;
        this.confidenceScore = confidenceScore;
        this.active = active;
        this.contextSource = contextSource;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class DeniedTopic {
        private String topic;
        private String description;
        private List<String> samplePhrases;
        private Map<String, List<String>> compliance;

        private String origin;

        public DeniedTopic(String topic, String description, List<String> samplePhrases, String origin) {
            this.topic = topic;
            this.description = description;
            this.samplePhrases = samplePhrases;
            this.origin = origin;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class PiiType {
        private String type;
        private String behavior; // "Block" or "Mask" or "Warn"
        /** Minimum matches for this data type in the prompt (inclusive) to trigger; e.g. 20 means fire when 20+ of this type are present. */
        private int minMatchCount = 1;

        public PiiType(String type, String behavior, int minMatchCount) {
            this.type = type;
            this.behavior = behavior;
            this.minMatchCount = minMatchCount >= 1 ? minMatchCount : 1;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class RegexPattern {
        private String pattern;
        private String behavior; // "Block" or "Mask" or "Warn"

        public RegexPattern(String pattern, String behavior) {
            this.pattern = pattern;
            this.behavior = behavior;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class BlockedMessageByHeader {
        private String headerName;
        private List<BlockedMessageOverride> overrides;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class BlockedMessageOverride {
        private String headerValue;
        private String message;
    }

    /**
     * A single exception phrase for this policy. Matched occurrences are stripped from the
     * text before any detector in this policy evaluates it; the original text is always
     * restored before anything is forwarded downstream (see guardrails-service validator).
     */
    @Getter
    @Setter
    @NoArgsConstructor
    public static class IgnorePhrase {
        private String phrase;
        // Lombok's boolean accessor rules would generate isRegex()/setRegex() for a field
        // named "isRegex" — java.beans.Introspector (used by struts2-json-plugin) then infers
        // the bean property name as "regex", not "isRegex", so JSON {"isRegex": true} silently
        // fails to bind and this field stays false. Same fix as ApiInfo.isSensitive: exclude
        // from Lombok and hand-write getIsRegex()/setIsRegex() so the property name matches
        // the "isRegex" JSON key used by the dashboard and guardrails-service.
        @Getter(AccessLevel.NONE)
        @Setter(AccessLevel.NONE)
        private boolean isRegex;       // false = literal substring match
        private boolean caseSensitive; // default false

        public IgnorePhrase(String phrase, boolean isRegex, boolean caseSensitive) {
            this.phrase = phrase;
            this.isRegex = isRegex;
            this.caseSensitive = caseSensitive;
        }

        public boolean getIsRegex() {
            return isRegex;
        }

        public void setIsRegex(boolean isRegex) {
            this.isRegex = isRegex;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class SelectedServer {
        private String id;
        private String name;

        public SelectedServer(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    /** How long an approved server is allowed to bypass an "approval" behaviour. */
    public enum ApprovalMode {
        ALWAYS,   // never expires
        COUNT,    // allowed for a fixed number of future violations (expiredAfter); Phase 2
        DURATION  // allowed until a wall-clock time (expiredAt)
    }

    /**
     * A single server approved to bypass this policy's "approval" gate.
     * {@code serverId} is the request Host the enforcement layer matches on, so it is the
     * stable identity used both when the approval is granted (from threat activity) and when
     * the guardrails-service checks it on the read path.
     */
    @Getter
    @Setter
    @NoArgsConstructor
    public static class ApprovedServer {
        private String serverId;        // the request Host (matches enforcement-layer server matching)
        private String serverName;      // display only
        // Stored as the ApprovalMode name ("ALWAYS"/"DURATION"/"COUNT"). Kept as a String rather
        // than the enum because the Mongo driver has no codec for the bare enum, and the
        // guardrails-service consumes it as a string.
        private String mode;

        // COUNT mode (Phase 2): remaining allowed violations; <= 0 means expired.
        private int expiredAfter;

        // DURATION mode: epoch seconds; the entry is valid while now < expiredAt. 0 == n/a.
        private long expiredAt;

        // audit
        private long approvedAt;
        private String approvedBy;

        public ApprovedServer(String serverId, String serverName, String mode,
                              int expiredAfter, long expiredAt, long approvedAt, String approvedBy) {
            this.serverId = serverId;
            this.serverName = serverName;
            this.mode = mode;
            this.expiredAfter = expiredAfter;
            this.expiredAt = expiredAt;
            this.approvedAt = approvedAt;
            this.approvedBy = approvedBy;
        }
    }

    /**
     * A single blocked host entry. This feature only ever blocks (no allow semantics).
     * Each entry is a glob pattern matched against the request's {@code host + path}, where
     * {@code *} matches any sequence of characters (including {@code /}). Examples:
     *  - {@code "chatgpt.com"}            -> block every path on that host
     *  - {@code "chatgpt.com/*"}          -> block all paths on chatgpt.com
     *  - {@code "*\/v1/chat/completions"} -> block that path on any host
     *  - {@code "deepseek.com/api/v1/*"}  -> block everything under that prefix
     * Kept as an object (rather than a plain string) so it can be extended later without a
     * data migration.
     */
    @Getter
    @Setter
    @NoArgsConstructor
    public static class BlockedHostEntry {
        private String pattern;

        public BlockedHostEntry(String pattern) {
            this.pattern = pattern;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class LLMRule {
        private boolean enabled;
        private String userPrompt;
        private double confidenceScore;
        private Map<String, List<String>> compliance;

        public LLMRule(boolean enabled, String userPrompt, double confidenceScore) {
            this.enabled = enabled;
            this.userPrompt = userPrompt;
            this.confidenceScore = confidenceScore;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class RedactionRule {
        private boolean enabled;
        private String userPrompt;
        private double confidenceScore;
        private Map<String, List<String>> compliance;

        public RedactionRule(boolean enabled, String userPrompt, double confidenceScore) {
            this.enabled = enabled;
            this.userPrompt = userPrompt;
            this.confidenceScore = confidenceScore;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class BasePromptRule {
        private boolean enabled;
        private double confidenceScore;

        public BasePromptRule(boolean enabled, double confidenceScore) {
            this.enabled = enabled;
            this.confidenceScore = confidenceScore;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class GibberishDetection {
        private boolean enabled;
        private double confidenceScore;

        public GibberishDetection(boolean enabled, double confidenceScore) {
            this.enabled = enabled;
            this.confidenceScore = confidenceScore;
        }
    }

    // Scanner Detection classes following GibberishDetection pattern
    @Getter
    @Setter
    @NoArgsConstructor
    public static class AnonymizeDetection {
        private boolean enabled;
        private double confidenceScore;

        public AnonymizeDetection(boolean enabled, double confidenceScore) {
            this.enabled = enabled;
            this.confidenceScore = confidenceScore;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class BanCodeDetection {
        private boolean enabled;
        private double confidenceScore;

        public BanCodeDetection(boolean enabled, double confidenceScore) {
            this.enabled = enabled;
            this.confidenceScore = confidenceScore;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class SecretsDetection {
        private boolean enabled;
        private double confidenceScore;

        public SecretsDetection(boolean enabled, double confidenceScore) {
            this.enabled = enabled;
            this.confidenceScore = confidenceScore;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    public static class SentimentDetection {
        private boolean enabled;
        private double confidenceScore;

        public SentimentDetection(boolean enabled, double confidenceScore) {
            this.enabled = enabled;
            this.confidenceScore = confidenceScore;
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TokenLimitDetection {
        private boolean enabled;
        private int threshold; // max allowed tokens per prompt
    }

    public enum ModelRole {
        FAST_THREAT_FILTER,     
        FAST_FALLBACK_SAFE_FILTER,  
        FINAL_ARBITER    
    }


    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ModelConfig {
        private String provider;
        private String model;
        private String baseUrl;
        private int timeoutMs;
        private boolean strictBlock;
        private boolean strictAllow;
        private ModelRole modelRole;
        private String attackType;
        private double safeDecisionThreshold;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AnomalyDetection {
        private boolean enabled;
        private int toolCallLimit;        // total tool calls per session before triggering
        private int errorLimit;           // total errors per session before triggering
    }

}
