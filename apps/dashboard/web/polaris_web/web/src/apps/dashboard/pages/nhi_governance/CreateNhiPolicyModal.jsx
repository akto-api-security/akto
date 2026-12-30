import LoadErrorMessage from '@/apps/dashboard/components/shared/LoadErrorMessage';
import { useState, useEffect, useLayoutEffect, useRef } from "react";
import {
    Box, Button, Checkbox, HorizontalStack, Icon, Select, Text,
    TextField, VerticalStack
} from "@shopify/polaris";
import { CancelMajor, SettingsMajor } from "@shopify/polaris-icons";
import DropdownSearch from "../../components/shared/DropdownSearch";
import AgenticSearchInput from "../agentic/components/AgenticSearchInput";
import { isAgenticSecurityCategory } from "../../../main/labelHelper";
import { useBodyClass } from "../../hooks/useBodyClass";
import observeRequests from "../observe/api";
import "../guardrails/components/createGuardrailPage.css";

const IS_ARGUS = isAgenticSecurityCategory();
const MAX_NAME = 64;

const WARNING_THRESHOLD_OPTIONS = [
    { label: "1 Month",  value: "1" },
    { label: "3 Months", value: "3" },
    { label: "6 Months", value: "6" },
    { label: "12 Months", value: "12" },
];

const MAX_AGE_OPTIONS = [
    { label: "7 days",  value: "7" },
    { label: "14 days", value: "14" },
    { label: "30 days", value: "30" },
    { label: "60 days", value: "60" },
    { label: "90 days", value: "90" },
];

const WARNING_DAYS_OPTIONS = [
    { label: "3 days", value: "3" },
    { label: "7 days", value: "7" },
    { label: "14 days", value: "14" },
];

const STEPS = [
    { id: 1, label: "Policy details & Scope" },
    { id: 2, label: "Token Segregation" },
    { id: 3, label: "Expiration Tracking" },
    { id: 4, label: "Rotation Enforcement" },
];

const QUICK_PROMPTS = [
    "Which NHIs need token rotation?",
    "Which agents share tokens across environments?",
    "Help me define scope for this policy",
];

// ── Step 1: Policy Details & Scope ─────────────────────────────────────────────
function PolicyDetailsStep({ name, setName, description, setDescription, selectedAgents, setSelectedAgents, selectedNhis, setSelectedNhis, agentOptions, nhiOptions }) {
    return (
        <VerticalStack gap="5">
            <VerticalStack gap="2">
                <TextField
                    label="Policy Name *"
                    value={name}
                    onChange={setName}
                    maxLength={MAX_NAME}
                    showCharacterCount
                    autoComplete="off"
                    placeholder="e.g. No Admin Credentials for Agent Identities"
                    error={name.trim() === "" ? "Policy name is required" : undefined}
                />
            </VerticalStack>
            <VerticalStack gap="2">
                <TextField
                    label="Description"
                    value={description}
                    onChange={setDescription}
                    multiline={4}
                    autoComplete="off"
                    placeholder="Describe what this policy enforces..."
                />
            </VerticalStack>
            <VerticalStack gap="3">
                <Text variant="headingSm" fontWeight="semibold">Scope</Text>
                <HorizontalStack gap="4" wrap={false}>
                    <Box style={{ flex: 1 }}>
                        <VerticalStack gap="1">
                            <Text variant="bodySm" fontWeight="medium">Select Agents</Text>
                            <DropdownSearch
                                id="policy-agents"
                                optionsList={agentOptions}
                                setSelected={setSelectedAgents}
                                preSelected={selectedAgents}
                                allowMultiple
                                placeholder={selectedAgents.length ? selectedAgents.length + " agents selected" : "All Selected"}
                                itemName="agent"
                            />
                        </VerticalStack>
                    </Box>
                    <Box style={{ flex: 1 }}>
                        <VerticalStack gap="1">
                            <Text variant="bodySm" fontWeight="medium">Select NHIs</Text>
                            <DropdownSearch
                                id="policy-nhis"
                                optionsList={nhiOptions}
                                setSelected={setSelectedNhis}
                                preSelected={selectedNhis}
                                allowMultiple
                                placeholder={selectedNhis.length ? selectedNhis.length + " identities selected" : "All Selected"}
                                itemName="NHI"
                            />
                        </VerticalStack>
                    </Box>
                </HorizontalStack>
            </VerticalStack>
        </VerticalStack>
    );
}

// ── Step 2: Token Segregation ──────────────────────────────────────────────────
function TokenSegregationStep({ tokenSegEnabled, setTokenSegEnabled }) {
    return (
        <VerticalStack gap="5">
            <VerticalStack gap="2">
                <Checkbox
                    label="Enable Token Segregation Monitoring"
                    checked={tokenSegEnabled}
                    onChange={setTokenSegEnabled}
                />
                <Box paddingInlineStart="6">
                    <Text variant="bodySm" color="subdued">
                        Detect and flag when a single token is shared across multiple agent profiles or environments.
                    </Text>
                </Box>
            </VerticalStack>
        </VerticalStack>
    );
}

// ── Step 3: Expiration Tracking ────────────────────────────────────────────────
function ExpirationTrackingStep({ expiryEnabled, setExpiryEnabled, warningThreshold, setWarningThreshold, flagExpired, setFlagExpired }) {
    return (
        <VerticalStack gap="5">
            <VerticalStack gap="4">
                <VerticalStack gap="2">
                    <Checkbox
                        label="Enable Token Lifecycle Tracking"
                        checked={expiryEnabled}
                        onChange={setExpiryEnabled}
                    />
                    <Box paddingInlineStart="6">
                        <Text variant="bodySm" color="subdued">
                            Monitor token validity and flag approaching expirations.
                        </Text>
                    </Box>
                </VerticalStack>
                {expiryEnabled && (
                    <Box paddingInlineStart="6">
                        <Box style={{ maxWidth: 200 }}>
                            <Select
                                label="Warning Threshold"
                                options={WARNING_THRESHOLD_OPTIONS}
                                value={String(warningThreshold)}
                                onChange={(v) => setWarningThreshold(Number(v))}
                            />
                        </Box>
                    </Box>
                )}
                <VerticalStack gap="2">
                    <Checkbox
                        label="Flag already expired tokens in active use"
                        checked={flagExpired}
                        onChange={setFlagExpired}
                    />
                    <Box paddingInlineStart="6">
                        <Text variant="bodySm" color="subdued">
                            Detect API calls or actions performed by an agent using an expired token, which may indicate a misconfiguration or security risk.
                        </Text>
                    </Box>
                </VerticalStack>
            </VerticalStack>
        </VerticalStack>
    );
}

// ── Step 4: Rotation Enforcement ──────────────────────────────────────────────
function RotationEnforcementStep({ rotationEnabled, setRotationEnabled, maxAgeDays, setMaxAgeDays, warningDays, setWarningDays }) {
    return (
        <VerticalStack gap="5">
            <VerticalStack gap="2">
                <Checkbox
                    label="Enable Rotation Enforcement"
                    checked={rotationEnabled}
                    onChange={setRotationEnabled}
                />
                <Box paddingInlineStart="6">
                    <Text variant="bodySm" color="subdued">
                        Require all API keys and tokens to be rotated within a set number of days. Keys past the deadline trigger a High-severity violation; keys approaching it trigger a Medium-severity reminder.
                    </Text>
                </Box>
            </VerticalStack>
            {rotationEnabled && (
                <Box paddingInlineStart="6">
                    <HorizontalStack gap="4" wrap={false}>
                        <Box style={{ maxWidth: 180 }}>
                            <Select
                                label="Max credential age"
                                options={MAX_AGE_OPTIONS}
                                value={String(maxAgeDays)}
                                onChange={(v) => setMaxAgeDays(Number(v))}
                            />
                        </Box>
                        <Box style={{ maxWidth: 180 }}>
                            <Select
                                label="Warning threshold"
                                options={WARNING_DAYS_OPTIONS}
                                value={String(warningDays)}
                                onChange={(v) => setWarningDays(Number(v))}
                            />
                        </Box>
                    </HorizontalStack>
                </Box>
            )}
        </VerticalStack>
    );
}

// ── Main page ──────────────────────────────────────────────────────────────────
export default function CreateNhiPolicyModal({ onClose, onSave, onToggleStatus, editingPolicy = null, isEditMode = false }) {
    const [currentStep, setCurrentStep] = useState(1);
    const [loading, setLoading] = useState(false);

    // Playground state
    const [playgroundInput, setPlaygroundInput]       = useState("");
    const [playgroundLoading, setPlaygroundLoading]   = useState(false);
    const [playgroundMessages, setPlaygroundMessages] = useState([]);
    const bottomRef = useRef(null);

    // Dynamic dropdown options fetched from nhi_identities
    const [scopeState, setScopeState] = useState("loading");
    const [agentOptions, setAgentOptions] = useState([]);
    const [nhiOptions, setNhiOptions]     = useState([]);

    // Step 1
    const [name, setName]                     = useState("");
    const [description, setDescription]       = useState("");
    const [selectedAgents, setSelectedAgents] = useState([]);
    const [selectedNhis, setSelectedNhis]     = useState([]);

    // Step 2
    const [tokenSegEnabled, setTokenSegEnabled] = useState(false);

    // Step 3
    const [expiryEnabled, setExpiryEnabled]       = useState(false);
    const [warningThreshold, setWarningThreshold] = useState(3);
    const [flagExpired, setFlagExpired]           = useState(false);

    // Step 4
    const [rotationEnabled, setRotationEnabled] = useState(false);
    const [maxAgeDays, setMaxAgeDays]           = useState(30);
    const [warningDays, setWarningDays]         = useState(7);

    useBodyClass('guardrail-page-open');

    useLayoutEffect(() => {
        if (playgroundMessages.length === 0) return;
        bottomRef.current?.scrollIntoView({ block: "end" });
    }, [playgroundMessages]);

    useEffect(() => {
        observeRequests.fetchNhiIdentities().then((identities) => {
            if (!Array.isArray(identities)) throw new Error("Missing identity list");
            const agents = [...new Set(identities.map((i) => i.agentName).filter(Boolean))]
                .sort().map((n) => ({ label: n, value: n }));
            const nhis = identities
                .filter((i) => i.hexId && i.identityName)
                .map((i) => ({ label: [i.identityName, i.agentName, i.hexId.slice(-8)].filter(Boolean).join(" · "), value: i.hexId }))
                .sort((a, b) => a.label.localeCompare(b.label));
            setAgentOptions(agents);
            setNhiOptions(nhis);
            setScopeState("ready");
        }).catch(() => setScopeState("failed"));
    }, []);

    useEffect(() => {
        if (isEditMode && editingPolicy) {
            populateFormForEdit(editingPolicy);
        } else {
            resetForm();
        }
    }, [isEditMode, editingPolicy]);

    const populateFormForEdit = (p) => {
        setName(p.policyName || "");
        setDescription(p.description || "");
        setSelectedAgents(p.scope?.agents || p.agents || []);
        setSelectedNhis(p.scope?.nhiIds || p.nhiIds || []);
        setTokenSegEnabled(p.tokenSegregation?.enabled ?? false);
        setExpiryEnabled(p.expirationTracking?.enabled ?? false);
        setWarningThreshold(p.expirationTracking?.warningThresholdMonths || 3);
        setFlagExpired(p.expirationTracking?.flagExpiredTokens ?? false);
        setRotationEnabled(p.rotationEnforcement?.enabled ?? false);
        setMaxAgeDays(p.rotationEnforcement?.maxAgeDays || 30);
        setWarningDays(p.rotationEnforcement?.warningDays || 7);
        setCurrentStep(1);
    };

    const resetForm = () => {
        setName(""); setDescription(""); setSelectedAgents([]); setSelectedNhis([]);
        setTokenSegEnabled(false); setExpiryEnabled(false); setWarningThreshold(3); setFlagExpired(false);
        setRotationEnabled(false); setMaxAgeDays(30); setWarningDays(7);
        setCurrentStep(1);
        setPlaygroundMessages([]); setPlaygroundInput("");
    };

    const handleClose = () => { resetForm(); onClose(); };

    // ── Per-step validation + summaries ────────────────────────────────────────
    const getStepsWithMeta = () => [
        {
            id: 1,
            label: "Policy details & Scope",
            isValid: name.trim() !== "",
            summary: name.trim() || null,
        },
        {
            id: 2,
            label: "Token Segregation",
            isValid: true,
            summary: tokenSegEnabled ? "Enabled" : null,
        },
        {
            id: 3,
            label: "Expiration Tracking",
            isValid: true,
            summary: (() => {
                const parts = [];
                if (expiryEnabled) parts.push(`Lifecycle tracking (${warningThreshold}m warning)`);
                if (flagExpired) parts.push("Flag expired tokens");
                return parts.length ? parts.join(", ") : null;
            })(),
        },
        {
            id: 4,
            label: "Rotation Enforcement",
            isValid: true,
            summary: rotationEnabled ? `Enabled (max ${maxAgeDays}d, warn ${warningDays}d)` : null,
        },
    ];

    const stepsWithMeta = getStepsWithMeta();
    const allStepsValid = scopeState === "ready" && stepsWithMeta.every((s) => s.isValid);

    const buildPayload = (status) => ({
        policyName: name.trim() || "Untitled Policy",
        description,
        ...(isEditMode ? {} : { status: status || "ACTIVE" }),
        contextSource: IS_ARGUS ? "AGENTIC" : "ENDPOINT",
        scope: { agents: selectedAgents, nhiIds: selectedNhis },
        tokenSegregation: { enabled: tokenSegEnabled },
        expirationTracking: { enabled: expiryEnabled, warningThresholdMonths: warningThreshold, flagExpiredTokens: flagExpired },
        rotationEnforcement: { enabled: rotationEnabled, maxAgeDays, warningDays },
    });

    const handleSubmit = async (status) => {
        if (!allStepsValid) return;
        setLoading(true);
        try {
            await onSave(buildPayload(status), isEditMode ? editingPolicy?._id?.$oid || editingPolicy?.hexId : null);
            handleClose();
        } catch (_) {
        } finally {
            setLoading(false);
        }
    };

    const isFirstStep = currentStep === STEPS[0].id;
    const isLastStep  = currentStep === STEPS[STEPS.length - 1].id;

    const goNext = () => {
        const idx = stepsWithMeta.findIndex((s) => s.id === currentStep);
        if (idx < stepsWithMeta.length - 1) setCurrentStep(stepsWithMeta[idx + 1].id);
    };
    const goPrev = () => {
        const idx = stepsWithMeta.findIndex((s) => s.id === currentStep);
        if (idx > 0) setCurrentStep(stepsWithMeta[idx - 1].id);
    };

    const handleQuickPromptClick = (prompt) => {
        if (playgroundLoading) return;
        setPlaygroundInput(prompt);
        setTimeout(() => {
            const el = document.querySelector('.playground-input-wrapper input, .playground-input-wrapper textarea');
            if (el) el.focus();
        }, 0);
    };

    const handlePlaygroundSubmit = async () => {
        if (!playgroundInput.trim() || playgroundLoading) return;
        const input = playgroundInput;
        setPlaygroundInput("");
        setPlaygroundLoading(true);
        setPlaygroundMessages((prev) => [...prev, { userPrompt: input, action: "Received", message: "Ask Akto feature coming soon." }]);
        setPlaygroundLoading(false);
    };

    const renderCurrentStep = () => {
        switch (currentStep) {
            case 1:
                return (
                    <PolicyDetailsStep
                        name={name} setName={setName}
                        description={description} setDescription={setDescription}
                        selectedAgents={selectedAgents} setSelectedAgents={setSelectedAgents}
                        selectedNhis={selectedNhis} setSelectedNhis={setSelectedNhis}
                        agentOptions={agentOptions}
                        nhiOptions={nhiOptions}
                    />
                );
            case 2:
                return (
                    <TokenSegregationStep
                        tokenSegEnabled={tokenSegEnabled}
                        setTokenSegEnabled={setTokenSegEnabled}
                    />
                );
            case 3:
                return (
                    <ExpirationTrackingStep
                        expiryEnabled={expiryEnabled} setExpiryEnabled={setExpiryEnabled}
                        warningThreshold={warningThreshold} setWarningThreshold={setWarningThreshold}
                        flagExpired={flagExpired} setFlagExpired={setFlagExpired}
                    />
                );
            case 4:
                return (
                    <RotationEnforcementStep
                        rotationEnabled={rotationEnabled} setRotationEnabled={setRotationEnabled}
                        maxAgeDays={maxAgeDays} setMaxAgeDays={setMaxAgeDays}
                        warningDays={warningDays} setWarningDays={setWarningDays}
                    />
                );
            default:
                return null;
        }
    };

    return (
        <div className="guardrail-page-wrapper">
            {/* Header */}
            <div className="guardrail-page-header">
                <HorizontalStack gap="2" blockAlign="center">
                    <Icon source={SettingsMajor} />
                    <Text variant="headingLg" as="h1">
                        {isEditMode ? "Edit Policy" : "Create Policy"}
                    </Text>
                </HorizontalStack>
                <button className="Polaris-Modal-CloseButton" onClick={handleClose}>
                    <Icon source={CancelMajor} />
                </button>
            </div>

            {/* Three-panel body */}
            <div className="guardrail-page-container">

                {/* Left sidebar — step navigator */}
                <div className="guardrail-sidebar">
                    <Box padding="5" paddingBlockEnd="4">
                        <Text variant="headingMd" as="h3" fontWeight="semibold">Policy Categories</Text>
                    </Box>
                    <Box paddingInline="2">
                        <VerticalStack gap="0">
                            {stepsWithMeta.map((step) => {
                                const isActive = currentStep === step.id;
                                return (
                                    <div
                                        key={step.id}
                                        className={`guardrail-nav-item ${isActive ? "active" : ""}`}
                                        onClick={() => setCurrentStep(step.id)}
                                        data-completed={step.summary !== null}
                                    >
                                        <div className={`step-indicator ${
                                            isActive         ? "current"    :
                                            !step.isValid    ? "error"      :
                                            step.summary     ? "configured" : "pending"
                                        }`} />
                                        <div style={{ flex: 1, paddingTop: "4px" }}>
                                            <Text
                                                variant="bodyMd"
                                                fontWeight={isActive ? "semibold" : "regular"}
                                            >
                                                {step.label}
                                            </Text>
                                            {step.summary && (
                                                <Text variant="bodySm" color="subdued" truncate>
                                                    <span className="guardrail-nav-summary" title={step.summary}>{step.summary}</span>
                                                </Text>
                                            )}
                                        </div>
                                    </div>
                                );
                            })}
                        </VerticalStack>
                    </Box>
                </div>

                {/* Center — step content */}
                <div className="guardrail-content">
                    <div className="guardrail-content-inner">
                        <Box padding="5">
                            <VerticalStack gap="4">
                                <Text variant="headingMd" as="h2" fontWeight="semibold">
                                    {stepsWithMeta.find((s) => s.id === currentStep)?.label}
                                </Text>
                                <Box>{renderCurrentStep()}</Box>
                            </VerticalStack>
                        </Box>
                    </div>

                    {scopeState === "failed" && <LoadErrorMessage message="Could not load policy scope. Reopen the editor to retry." />}
                    {/* Footer */}
                    <div className="guardrail-content-footer">
                        <HorizontalStack align="space-between" blockAlign="center">
                            <HorizontalStack gap="2">
                                {isEditMode && onToggleStatus && (
                                    <Button destructive onClick={onToggleStatus}>{editingPolicy?.status?.toUpperCase() === "INACTIVE" ? "Enable Policy" : "Disable Policy"}</Button>
                                )}
                                <Button onClick={goPrev} disabled={isFirstStep}>Previous</Button>
                            </HorizontalStack>
                            <HorizontalStack gap="2">
                                <Button onClick={goNext} disabled={isLastStep}>Next</Button>
                                <Button
                                    primary
                                    loading={loading}
                                    disabled={!allStepsValid}
                                    onClick={() => handleSubmit("ACTIVE")}
                                >
                                    {isEditMode ? "Update policy" : "Create policy"}
                                </Button>
                            </HorizontalStack>
                        </HorizontalStack>
                    </div>
                </div>

                {/* Right panel — Ask Akto playground */}
                <div className="guardrail-playground">
                    <Box padding="5" paddingBlockEnd="4">
                        <Text variant="headingMd" as="h3" fontWeight="semibold">Ask Akto</Text>
                    </Box>

                    {/* Messages area */}
                    <div
                        style={{
                            flex: 1,
                            overflowY: "auto",
                            padding: "0 20px 20px",
                            minHeight: 0,
                            display: "flex",
                            flexDirection: "column",
                            ...(playgroundMessages.length === 0 ? { justifyContent: "center", alignItems: "center" } : {}),
                        }}
                    >
                        {playgroundMessages.length === 0 ? (
                            <Text variant="bodyMd" color="subdued" alignment="center">
                                Help me build this policy based on my NHI.
                            </Text>
                        ) : (
                            <VerticalStack gap="5">
                                {playgroundMessages.map((msg, i) => (
                                    <VerticalStack key={i} gap="3">
                                        <HorizontalStack align="end">
                                            <Box
                                                maxWidth="70%"
                                                padding="3"
                                                paddingInline="4"
                                                borderWidth="1"
                                                borderColor="border"
                                                background="bg-surface"
                                                borderRadius="3"
                                                borderRadiusStartEnd="1"
                                            >
                                                <Text variant="bodyMd">{msg.userPrompt}</Text>
                                            </Box>
                                        </HorizontalStack>
                                        <HorizontalStack align="start">
                                            <Box
                                                maxWidth="70%"
                                                padding="3"
                                                paddingInline="4"
                                                background="bg-surface"
                                                borderWidth="1"
                                                borderColor="border"
                                                borderRadius="3"
                                                borderRadiusEndStart="1"
                                            >
                                                <Text variant="bodyMd">{msg.message}</Text>
                                            </Box>
                                        </HorizontalStack>
                                    </VerticalStack>
                                ))}
                            </VerticalStack>
                        )}
                        <div ref={bottomRef} />
                    </div>

                    {/* Input area */}
                    <div className="playground-input-wrapper">
                        <Box paddingBlockEnd="3">
                            <VerticalStack gap="2">
                                <Text variant="bodySm" color="subdued" fontWeight="medium">Quick Prompts</Text>
                                <VerticalStack gap="2">
                                    {QUICK_PROMPTS.map((prompt, i) => (
                                        <Box
                                            key={i}
                                            as="span"
                                            display="inlineBlock"
                                            onClick={() => handleQuickPromptClick(prompt)}
                                            style={{ cursor: playgroundLoading ? "not-allowed" : "pointer", opacity: playgroundLoading ? 0.5 : 1 }}
                                        >
                                            <Box
                                                as="span"
                                                paddingInlineStart="3"
                                                paddingInlineEnd="3"
                                                paddingBlockStart="1"
                                                paddingBlockEnd="1"
                                                borderRadius="2"
                                                borderWidth="1"
                                                borderColor="border"
                                                background="transparent"
                                            >
                                                <Text variant="bodySm" color="subdued" as="span" fontWeight="regular">
                                                    {prompt}
                                                </Text>
                                            </Box>
                                        </Box>
                                    ))}
                                </VerticalStack>
                            </VerticalStack>
                        </Box>
                        <AgenticSearchInput
                            value={playgroundInput}
                            onChange={setPlaygroundInput}
                            onSubmit={handlePlaygroundSubmit}
                            placeholder="Ask a follow up..."
                            isStreaming={playgroundLoading}
                        />
                    </div>
                </div>

            </div>
        </div>
    );
}
