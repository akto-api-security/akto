import { useState, useRef, useEffect } from "react";
import { VerticalStack, Text, FormLayout, TextField, Box, Checkbox, HorizontalStack, Badge, Banner } from "@shopify/polaris";
import OwaspTag from "../OwaspTag";
import ControlInfoIcon from "../ControlInfoIcon";
import ComplianceMappingTags, { buildComplianceMap } from "../ComplianceMappingTags";
import guardrailApi from "../../api";
import { CUSTOM_GUARDRAILS_DESCRIPTIONS } from "../../guardrailDescriptions";

const validateUrl = (url) => {
    const urlPattern = /^https?:\/\/(www\.)?[-a-zA-Z0-9@:%._\+~#=]{1,256}\.[a-zA-Z0-9()]{1,6}\b([-a-zA-Z0-9()@:%_\+.~#?&//=]*)$/;
    return urlPattern.test(url);
};

const PROMPT_MIN_LENGTH = 10;

export const newRedactionRule = () => ({
    enabled: true,
    userPrompt: "",
    confidenceScore: 0.5
});

const validateRedactionRules = (rules) => {
    for (const rule of rules || []) {
        if (!rule.enabled) continue;
        const prompt = (rule.userPrompt || "").trim();
        if (prompt.length === 0) {
            return "Redaction instruction cannot be empty. Remove the rule or describe what to redact.";
        }
        if (prompt.length < PROMPT_MIN_LENGTH) {
            return `Redaction instruction is too short. Use at least ${PROMPT_MIN_LENGTH} characters so the model can act on it.`;
        }
    }
    return null;
};

export const CustomGuardrailsConfig = {
    number: 6,
    title: "Custom Guardrails",

    validate: ({ enableExternalModel, url, enableLlmRedaction, redactionRules }) => {
        const hasUrl = enableExternalModel && url && url.trim().length > 0;
        const urlError = hasUrl && !validateUrl(url.trim()) ? "Invalid URL format. Must be a valid http or https URL" : null;
        const redactionError = enableLlmRedaction ? validateRedactionRules(redactionRules) : null;
        const errorMessage = urlError || redactionError;

        return {
            isValid: !errorMessage,
            errorMessage
        };
    },

    getSummary: ({ enableLlmPrompt, llmPrompt, enableExternalModel, url, enableLlmRedaction, redactionRules }) => {
        const summaries = [];
        if (enableLlmPrompt && llmPrompt) {
            summaries.push(`LLM: ${llmPrompt.substring(0, 20)}${llmPrompt.length > 20 ? '...' : ''}`);
        }
        if (enableLlmRedaction) {
            const active = (redactionRules || []).filter(r => r.enabled && (r.userPrompt || "").trim());
            if (active.length === 1) {
                const p = active[0].userPrompt.trim();
                summaries.push(`Redact: ${p.substring(0, 20)}${p.length > 20 ? '...' : ''}`);
            } else if (active.length > 1) {
                summaries.push(`Redact: ${active.length} rules`);
            }
        }
        if (enableExternalModel && url) {
            summaries.push(`External: ${url.substring(0, 20)}${url.length > 20 ? '...' : ''}`);
        }
        return summaries.length > 0 ? summaries.join(', ') : null;
    }
};

/** Detection-instruction editor with compliance suggestions. */
export function LlmPromptRuleEditor({ llmRule, setLlmRule, llmCompliance, setLlmCompliance }) {
    const [llmRuleCompliance, setLlmRuleCompliance] = useState({ loading: false, suggested: {}, accepted: {} });
    const requestIdRef = useRef(0);
    const debounceTimerRef = useRef(null);
    const isInitialMount = useRef(true);

    // Seed from saved compliance on mount so an edited policy shows its tags.
    useEffect(() => {
        if (llmCompliance && Object.keys(llmCompliance).length > 0) {
            const accepted = Object.keys(llmCompliance).reduce((acc, framework) => { acc[framework] = true; return acc; }, {});
            setLlmRuleCompliance({ loading: false, suggested: llmCompliance, accepted, evaluated: true });
        }
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []);

    useEffect(() => {
        if (isInitialMount.current) {
            isInitialMount.current = false;
            return;
        }
        const rule = (llmRule || "").trim();
        clearTimeout(debounceTimerRef.current);

        if (rule.length < PROMPT_MIN_LENGTH) {
            requestIdRef.current++;
            setLlmRuleCompliance({ loading: false, suggested: {}, accepted: {} });
            setLlmCompliance({});
            return;
        }

        debounceTimerRef.current = setTimeout(async () => {
            const reqId = ++requestIdRef.current;
            setLlmRuleCompliance(prev => ({ ...prev, loading: true }));
            try {
                const resp = await guardrailApi.suggestGuardrailCompliance('llm_rule', { llmRule: rule });
                if (reqId !== requestIdRef.current) return;
                const suggested = resp?.response?.mapComplianceToListClauses || {};
                const accepted = Object.keys(suggested).reduce((acc, framework) => {
                    acc[framework] = true;
                    return acc;
                }, {});
                setLlmRuleCompliance({ loading: false, suggested, accepted, evaluated: true });
                setLlmCompliance(buildComplianceMap(suggested, accepted));
            } catch (error) {
                if (reqId !== requestIdRef.current) return;
                console.error('Error fetching compliance suggestions:', error);
                setLlmRuleCompliance({ loading: false, suggested: {}, accepted: {} });
            }
        }, 1000);

        return () => clearTimeout(debounceTimerRef.current);
    }, [llmRule, setLlmCompliance]);

    const toggleLlmFramework = (framework) => {
        const currentEntry = llmRuleCompliance;
        const isAccepted = !!currentEntry.accepted[framework];
        const newAccepted = { ...currentEntry.accepted };
        if (isAccepted) {
            delete newAccepted[framework];
        } else {
            newAccepted[framework] = true;
        }
        setLlmRuleCompliance({ ...currentEntry, accepted: newAccepted });
        setLlmCompliance(buildComplianceMap(currentEntry.suggested, newAccepted));
    };

    return (
        <FormLayout>
            <TextField
                label="Detection instruction"
                value={llmRule}
                onChange={setLlmRule}
                multiline={4}
                maxHeight={400}
                placeholder="Enter your LLM evaluation prompt here..."
                helpText="This prompt will be used to evaluate whether content should be blocked. Be specific about what you want to detect."
            />
            <ComplianceMappingTags
                loading={llmRuleCompliance.loading}
                complianceMap={buildComplianceMap(llmRuleCompliance.suggested, llmRuleCompliance.accepted)}
                onRemove={toggleLlmFramework}
                onAdd={toggleLlmFramework}
                evaluated={!!llmRuleCompliance.evaluated}
            />
        </FormLayout>
    );
}

/** Redaction-instruction editor with banners and compliance suggestions. */
export function RedactionRulesEditor({ redactionRules, setRedactionRules }) {
    const redactionRule = (redactionRules || [])[0] || newRedactionRule();
    const [redactionCompliance, setRedactionCompliance] = useState({ loading: false, suggested: {}, accepted: {} });
    const redactionRequestIdRef = useRef(0);
    const redactionDebounceTimerRef = useRef(null);
    const isRedactionInitialMount = useRef(true);

    const updateRedactionRule = (patch) => {
        const current = redactionRules || [];
        setRedactionRules(current.length === 0
            ? [{ ...newRedactionRule(), ...patch }]
            : current.map((rule, i) => (i === 0 ? { ...rule, ...patch } : rule)));
    };

    const saveRedactionCompliance = (compliance) => {
        setRedactionRules(prev => (prev || []).map((rule, i) => (i === 0 ? { ...rule, compliance } : rule)));
    };

    useEffect(() => {
        const saved = redactionRule.compliance;
        if (saved && Object.keys(saved).length > 0) {
            const accepted = Object.keys(saved).reduce((acc, framework) => { acc[framework] = true; return acc; }, {});
            setRedactionCompliance({ loading: false, suggested: saved, accepted, evaluated: true });
        }
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []);

    useEffect(() => {
        if (isRedactionInitialMount.current) {
            isRedactionInitialMount.current = false;
            return;
        }
        const rule = (redactionRule.userPrompt || "").trim();
        clearTimeout(redactionDebounceTimerRef.current);

        if (rule.length < PROMPT_MIN_LENGTH) {
            redactionRequestIdRef.current++;
            setRedactionCompliance({ loading: false, suggested: {}, accepted: {} });
            saveRedactionCompliance({});
            return;
        }

        redactionDebounceTimerRef.current = setTimeout(async () => {
            const reqId = ++redactionRequestIdRef.current;
            setRedactionCompliance(prev => ({ ...prev, loading: true }));
            try {
                const resp = await guardrailApi.suggestGuardrailCompliance('redaction_rule', { llmRule: rule });
                if (reqId !== redactionRequestIdRef.current) return;
                const suggested = resp?.response?.mapComplianceToListClauses || {};
                const accepted = Object.keys(suggested).reduce((acc, framework) => { acc[framework] = true; return acc; }, {});
                setRedactionCompliance({ loading: false, suggested, accepted, evaluated: true });
                saveRedactionCompliance(buildComplianceMap(suggested, accepted));
            } catch (error) {
                if (reqId !== redactionRequestIdRef.current) return;
                console.error('Error fetching redaction compliance suggestions:', error);
                setRedactionCompliance({ loading: false, suggested: {}, accepted: {} });
            }
        }, 1000);

        return () => clearTimeout(redactionDebounceTimerRef.current);
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [redactionRule.userPrompt]);

    const toggleRedactionFramework = (framework) => {
        const newAccepted = { ...redactionCompliance.accepted };
        if (newAccepted[framework]) {
            delete newAccepted[framework];
        } else {
            newAccepted[framework] = true;
        }
        setRedactionCompliance({ ...redactionCompliance, accepted: newAccepted });
        saveRedactionCompliance(buildComplianceMap(redactionCompliance.suggested, newAccepted));
    };

    return (
        <VerticalStack gap="4">
            <VerticalStack gap="0">
                <Banner>
                    Requires Akto browser extension v1.0.69 or later. Currently
                    supported only via the browser extension. Endpoint Shield
                    Agent support is coming soon.
                </Banner>
                <Banner status="warning">
                    <VerticalStack gap="1">
                        <Text variant="bodyMd">
                            Prompts are never blocked. Text matching your redaction instruction will be redacted from the prompt.
                        </Text>
                        <Text variant="bodyMd">
                            File uploads are always blocked if they contain matching text.
                        </Text>
                    </VerticalStack>
                </Banner>
            </VerticalStack>
            <FormLayout>
                <TextField
                    label="Redaction instruction"
                    value={redactionRule.userPrompt}
                    onChange={(value) => updateRedactionRule({ userPrompt: value })}
                    multiline={3}
                    placeholder="e.g. Redact customer full names and home addresses"
                    helpText="Be specific about what to mask. Anything not described here is left untouched. To redact a second, unrelated category, create another policy."
                />
                <ComplianceMappingTags
                    loading={redactionCompliance.loading}
                    complianceMap={buildComplianceMap(redactionCompliance.suggested, redactionCompliance.accepted)}
                    onRemove={toggleRedactionFramework}
                    onAdd={toggleRedactionFramework}
                    evaluated={!!redactionCompliance.evaluated}
                />
            </FormLayout>
        </VerticalStack>
    );
}

/** External model URL field with validation. */
export function ExternalModelEditor({ url, setUrl }) {
    const [urlError, setUrlError] = useState("");

    const handleUrlChange = (value) => {
        setUrl(value);
        if (value && value.trim() && !validateUrl(value.trim())) {
            setUrlError("Invalid URL format. Must be a valid http or https URL");
        } else {
            setUrlError("");
        }
    };

    return (
        <FormLayout>
            <TextField
                label="URL"
                value={url}
                onChange={handleUrlChange}
                placeholder="https://api.example.com/evaluate"
                helpText="The endpoint URL for your external evaluation model"
                error={urlError}
            />
        </FormLayout>
    );
}

export function enableLlmRedactionWithSeed(setEnableLlmRedaction, redactionRules, setRedactionRules) {
    return (checked) => {
        setEnableLlmRedaction(checked);
        if (checked && (redactionRules || []).length === 0) {
            setRedactionRules([newRedactionRule()]);
        }
    };
}

const CustomGuardrailsStep = ({
    onTryPrompt,
    enableLlmPrompt,
    setEnableLlmPrompt,
    llmRule,
    setLlmRule,
    llmCompliance,
    setLlmCompliance,
    enableLlmRedaction,
    setEnableLlmRedaction,
    redactionRules,
    setRedactionRules,
    enableExternalModel,
    setEnableExternalModel,
    url,
    setUrl
}) => {
    const handleEnableLlmRedaction = enableLlmRedactionWithSeed(
        setEnableLlmRedaction,
        redactionRules,
        setRedactionRules
    );

    return (
        <VerticalStack gap="4">
            <Text variant="bodyMd" tone="subdued">
                Create custom guardrails using LLM prompts or external model endpoints.
            </Text>
            <OwaspTag stepNumber={6} />

            <VerticalStack gap="4">
                <Box>
                    <Checkbox
                        label={
                            <HorizontalStack gap="1" blockAlign="center">
                                <Text as="span">LLM prompt based detection</Text>
                                <ControlInfoIcon
                                    {...CUSTOM_GUARDRAILS_DESCRIPTIONS.llmPromptRule}
                                    onTryPrompt={onTryPrompt}
                                    onEnable={() => {
                                        setEnableLlmPrompt(true);
                                        if (!llmRule.trim()) setLlmRule("Block requests for competitor pricing");
                                    }}
                                />
                            </HorizontalStack>
                        }
                        checked={enableLlmPrompt}
                        onChange={setEnableLlmPrompt}
                        helpText="Create a custom rule using a prompt that is evaluated against user inputs or model responses."
                    />
                    {enableLlmPrompt && (
                        <Box paddingBlockStart="4" style={{ paddingLeft: '28px' }}>
                            <LlmPromptRuleEditor
                                llmRule={llmRule}
                                setLlmRule={setLlmRule}
                                llmCompliance={llmCompliance}
                                setLlmCompliance={setLlmCompliance}
                            />
                        </Box>
                    )}
                </Box>

                <Box>
                    <Checkbox
                        label={
                            <HorizontalStack gap="2" blockAlign="center">
                                <HorizontalStack gap="1" blockAlign="center">
                                    <Text as="span">LLM based redaction</Text>
                                    <ControlInfoIcon
                                        {...CUSTOM_GUARDRAILS_DESCRIPTIONS.llmRedactionRule}
                                        onTryPrompt={onTryPrompt}
                                    />
                                </HorizontalStack>
                                <Badge status="info">Beta</Badge>
                            </HorizontalStack>
                        }
                        checked={enableLlmRedaction}
                        onChange={handleEnableLlmRedaction}
                        helpText="Describe what to mask in plain language. Matching text is replaced in place and the request is allowed through, instead of being blocked."
                    />
                    {enableLlmRedaction && (
                        <Box paddingBlockStart="4" style={{ paddingLeft: '28px' }}>
                            <RedactionRulesEditor
                                redactionRules={redactionRules}
                                setRedactionRules={setRedactionRules}
                            />
                        </Box>
                    )}
                </Box>

                <Box>
                    <Checkbox
                        label={
                            <HorizontalStack gap="1" blockAlign="center">
                                <Text as="span">External model based evaluation</Text>
                                <ControlInfoIcon
                                    {...CUSTOM_GUARDRAILS_DESCRIPTIONS.externalModel}
                                    onTryPrompt={onTryPrompt}
                                />
                            </HorizontalStack>
                        }
                        checked={enableExternalModel}
                        onChange={setEnableExternalModel}
                        helpText="Configure an external model endpoint to evaluate content against custom criteria."
                    />
                    {enableExternalModel && (
                        <Box paddingBlockStart="4" style={{ paddingLeft: '28px' }}>
                            <ExternalModelEditor url={url} setUrl={setUrl} />
                        </Box>
                    )}
                </Box>
            </VerticalStack>
        </VerticalStack>
    );
};

export default CustomGuardrailsStep;
