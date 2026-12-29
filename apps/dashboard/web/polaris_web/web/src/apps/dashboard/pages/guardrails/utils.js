export const SEVERITY = {
    CRITICAL: { label: "Critical", value: "CRITICAL" },
    HIGH: { label: "High", value: "HIGH" },
    MEDIUM: { label: "Medium", value: "MEDIUM" },
    LOW: { label: "Low", value: "LOW" },
};

export const SEVERITY_OPTIONS = Object.values(SEVERITY);

/** Rule behaviour (block / warn / alert / approval / human_approval); stored as policy-wide `behaviour`. */
export const GUARDRAIL_BEHAVIOUR = {
    BLOCK: "block",
    WARN: "warn",
    ALERT: "alert",
    APPROVAL: "approval",
    // Argus's equivalent of APPROVAL — distinct per-call pending/poll mechanism, never touches
    // Atlas's server-preapproval bypass.
    HUMAN_APPROVAL: "human_approval",
};

// Display label only — the stored `value` stays "approval"/"human_approval" (backend + guardrails-service depend on it).
export const GUARDRAIL_BEHAVIOUR_OPTIONS = [
    { label: "Block", value: GUARDRAIL_BEHAVIOUR.BLOCK },
    { label: "Warn (Beta)", value: GUARDRAIL_BEHAVIOUR.WARN },
    { label: "Alert", value: GUARDRAIL_BEHAVIOUR.ALERT },
    { label: "Human Approval", value: GUARDRAIL_BEHAVIOUR.APPROVAL },
    { label: "Human Approval (Beta)", value: GUARDRAIL_BEHAVIOUR.HUMAN_APPROVAL },
];

export const GUARDRAIL_BEHAVIOUR_TOOLTIP_LINES = [
    "Block: Stop the content when this rule matches.",
    "Warn: Hold the content once, then allow it through on an identical resend.",
    "Alert: Raise an alert for review without blocking.",
    "Human Approval: Hold the content until a reviewer approves or rejects it.",
];

export const normalizeBehaviourValue = (raw) => {
    const v = (raw || "").toString().toLowerCase().trim();
    if (v === GUARDRAIL_BEHAVIOUR.WARN) {
        return GUARDRAIL_BEHAVIOUR.WARN;
    }
    if (v === GUARDRAIL_BEHAVIOUR.ALERT) {
        return GUARDRAIL_BEHAVIOUR.ALERT;
    }
    if (v === GUARDRAIL_BEHAVIOUR.APPROVAL) {
        return GUARDRAIL_BEHAVIOUR.APPROVAL;
    }
    if (v === GUARDRAIL_BEHAVIOUR.HUMAN_APPROVAL) {
        return GUARDRAIL_BEHAVIOUR.HUMAN_APPROVAL;
    }
    if (v === GUARDRAIL_BEHAVIOUR.BLOCK) {
        return GUARDRAIL_BEHAVIOUR.BLOCK;
    }
    return GUARDRAIL_BEHAVIOUR.BLOCK;
};

export const resolveStoredPolicyBehaviour = (policy) => {
    if (policy?.behaviour != null && String(policy.behaviour).trim() !== "") {
        return normalizeBehaviourValue(policy.behaviour);
    }
    return GUARDRAIL_BEHAVIOUR.BLOCK;
};

/**
 * Whether a single approvedServers entry is still active (not expired).
 * ALWAYS -> always; DURATION -> now < expiredAt; COUNT -> expiredAfter > 0.
 */
const isApprovedServerActive = (entry, nowSeconds) => {
    const mode = String(entry?.mode || "").toUpperCase();
    if (mode === "ALWAYS") return true;
    if (mode === "DURATION") return Number(entry?.expiredAt || 0) > nowSeconds;
    if (mode === "COUNT") return Number(entry?.expiredAfter || 0) > 0;
    return false;
};

/**
 * Build { policyName -> [active approved serverId, ...] } from fetched guardrail policies.
 * Only currently-valid (non-expired) entries are included.
 */
export const buildApprovedByPolicy = (policies) => {
    const nowSeconds = Math.floor(Date.now() / 1000);
    const map = {};
    (policies || []).forEach((p) => {
        if (!p?.name) return;
        const active = (p.approvedServers || [])
            .filter((entry) => isApprovedServerActive(entry, nowSeconds))
            .map((entry) => entry.serverId);
        if (active.length > 0) map[p.name] = active;
    });
    return map;
};

/** True if serverId is currently approved for policyName (AND of policy + server). */
export const isServerApproved = (approvedByPolicy, policyName, serverId) =>
    !!(approvedByPolicy && policyName && serverId && (approvedByPolicy[policyName] || []).includes(serverId));

/**
 * Helper function to transform frontend field names to backend DTO field names
 * Transforms: piiFilters -> piiTypes, contentFilters -> contentFiltering
 *
 * @param {Object} policyData - Policy data with frontend field names
 * @returns {Object} Policy data with backend field names
 */
export const transformPolicyForBackend = (policyData) => {
    return {
        ...policyData,
        piiTypes: policyData.piiFilters || [],
        contentFiltering: policyData.contentFilters || {}
    };
};

/**
 * Maps the wizard/form guardrail payload into the shape createGuardrailPolicy and
 * saveGuardrailPolicyDraft expect under `policy`. Shared so create and draft autosave cannot drift.
 */
export const buildGuardrailPolicyRequestObject = (guardrailData) => {
    const data = transformPolicyForBackend(guardrailData);
    return {
        name: data.name,
        description: data.description || '',
        blockedMessage: data.blockedMessage || '',
        severity: data.severity || SEVERITY.MEDIUM.value,
        selectedMcpServers: data.selectedMcpServers || [],
        selectedAgentServers: data.selectedAgentServers || [],
        selectedMcpServersV2: data.selectedMcpServersV2 || [],
        selectedAgentServersV2: data.selectedAgentServersV2 || [],
        selectedLlmServersV2: data.selectedLlmServersV2 || [],
        negatedAgentServers: data.negatedAgentServers || false,
        negatedMcpServers: data.negatedMcpServers || false,
        negatedLlmServers: data.negatedLlmServers || false,
        blockedHosts: data.blockedHosts || [],
        blockedHostsAllowOnly: data.blockedHostsAllowOnly || false,
        blockedModels: data.blockedModels || [],
        blockedModelsAllowOnly: data.blockedModelsAllowOnly || false,
        blockPersonalAccounts: data.blockPersonalAccounts || false,
        blockPublicShare: data.blockPublicShare || false,
        ignorePhrases: data.ignorePhrases || [],
        deniedTopics: data.deniedTopics || [],
        enterpriseLicenseComplianceCategories: data.enterpriseLicenseComplianceCategories || [],
        regexPatterns: data.regexPatterns || [],
        regexPatternsV2: data.regexPatternsV2 || [],
        piiTypes: data.piiTypes,
        contentFiltering: data.contentFiltering,
        ...(data.llmRule ? { llmRule: data.llmRule } : {}),
        ...(data.redactionRules ? { redactionRules: data.redactionRules } : {}),
        ...(data.basePromptRule ? { basePromptRule: data.basePromptRule } : {}),
        ...(data.gibberishDetection ? { gibberishDetection: data.gibberishDetection } : {}),
        ...(data.anonymizeDetection ? { anonymizeDetection: data.anonymizeDetection } : {}),
        ...(data.banCodeDetection ? { banCodeDetection: data.banCodeDetection } : {}),
        ...(data.secretsDetection ? { secretsDetection: data.secretsDetection } : {}),
        ...(data.sentimentDetection ? { sentimentDetection: data.sentimentDetection } : {}),
        ...(data.tokenLimitDetection ? { tokenLimitDetection: data.tokenLimitDetection } : {}),
        ...(typeof data.rogueAgentDetectionEnabled === 'boolean'
            ? { rogueAgentDetectionEnabled: data.rogueAgentDetectionEnabled } : {}),
        ...(typeof data.rogueAgentDetectionPrompt === 'string'
            ? { rogueAgentDetectionPrompt: data.rogueAgentDetectionPrompt } : {}),
        ...(data.anomalyDetection ? { anomalyDetection: data.anomalyDetection } : {}),
        applyToAllServers: data.applyToAllServers ?? true,
        targetTags: data.targetTags || {
            ...(data.targetTeams?.length ? { team: data.targetTeams } : {}),
            ...(data.targetRoles?.length ? { role: data.targetRoles } : {}),
        },
        targetDeviceIds: data.targetDeviceIds || [],
        targetUserNames: data.targetUserNames || [],
        negatedTargetTags: data.negatedTargetTags || {},
        negatedTargetDeviceIds: data.negatedTargetDeviceIds || false,
        negatedTargetUserNames: data.negatedTargetUserNames || false,
        userMetadata: data.userMetadata || [],
        applyOnResponse: data.applyOnResponse || false,
        applyOnRequest: data.applyOnRequest || false,
        behaviour: data.behaviour != null
            ? normalizeBehaviourValue(data.behaviour)
            : null,
        url: data.url || '',
        confidenceScore: data.confidenceScore || 0,
        active: data.active !== false,
        skipEnterpriseAccounts: data.skipEnterpriseAccounts || false,
    };
};

/** Defaults `minMatchCount` to 1 when loading policies for edit. */
export const normalizePiiTypesFromPolicy = (policy) =>
    (policy?.piiTypes || []).map((p) => ({
        ...p,
        behavior: typeof p.behavior === "string" ? p.behavior.toLowerCase() : "block",
        domainCount: p.domainCount ?? 0,
        minMatchCount:
            p.minMatchCount != null && Number(p.minMatchCount) >= 1 ? Number(p.minMatchCount) : 1
    }));

// Which sample the change impact analysis replays. Violations only contain traffic that already
// matched, so they can only show detections an edit loses; traffic also reveals ones it newly
// introduces. Lives here so the panel and its details modal share one definition without
// importing each other.
export const REPLAY_SOURCE_TABS = [
    { id: "VIOLATIONS", content: "Violations" },
    { id: "TRACES", content: "Traffic" }
];
