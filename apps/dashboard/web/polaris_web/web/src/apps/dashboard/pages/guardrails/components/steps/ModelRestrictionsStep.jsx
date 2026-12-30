import { useState } from "react";
import {
    VerticalStack,
    HorizontalStack,
    Box,
    Text,
    Button,
    Checkbox,
    Banner,
    ButtonGroup,
    TextField,
    Tag,
    HorizontalGrid,
} from "@shopify/polaris";
import { SectionCard } from "./BlockedHostsStep";

// Entry kept as an object so it can be extended later without breaking stored data.
const createEntry = (pattern) => ({ pattern });

// Model id patterns: an exact id (claude-opus-5-5) or a glob (claude-opus-*). The guardrails service
// normalizes provider forms (us.anthropic.claude-…-v1:0, claude-…@date, claude-opus-4.8) before matching.
const normalizeModelPattern = (raw) => (raw || "").trim().toLowerCase();

const MODEL_PATTERN_ALLOWED = /^[a-z0-9.\-_:/@\[\]*?]+$/;

const validateModelPattern = (p) => {
    if (!p) {
        return "Enter a model id or pattern";
    }
    if (/\s/.test(p)) {
        return "Pattern cannot contain spaces";
    }
    if (!MODEL_PATTERN_ALLOWED.test(p)) {
        return "Use only letters, numbers and . - _ : / @ plus * and ? as wildcards";
    }
    if (/^[*?]+$/.test(p)) {
        return "Pattern is too broad - include part of a model id (e.g. claude-opus-*)";
    }
    return "";
};

// Model families offered as one-click patterns; checking one adds its pattern to the list.
const MODEL_FAMILIES = [
    { provider: "Anthropic", families: [
        { label: "Opus", pattern: "claude-opus-*" },
        { label: "Sonnet", pattern: "claude-sonnet-*" },
        { label: "Haiku", pattern: "claude-haiku-*" },
        { label: "Fable", pattern: "claude-fable-*" },
    ] },
    { provider: "OpenAI", families: [
        { label: "GPT (all)", pattern: "gpt-*" },
        { label: "GPT Sol", pattern: "gpt-*-sol*" },
        { label: "GPT Astra", pattern: "gpt-*-astra*" },
        { label: "GPT Terra", pattern: "gpt-*-terra*" },
        { label: "GPT Luna", pattern: "gpt-*-luna*" },
    ] },
    { provider: "Google", families: [
        { label: "Gemini Pro", pattern: "gemini-*-pro*" },
        { label: "Gemini Flash", pattern: "gemini-*-flash*" },
        { label: "Gemini Flash-Lite", pattern: "gemini-*-flash-lite*" },
        { label: "Gemini Argon", pattern: "gemini-*-argon*" },
    ] },
];

export const ModelRestrictionsConfig = {
    number: 15,
    title: "Model restrictions",

    validate: ({ blockedModels, blockedModelsAllowOnly } = {}) => {
        const hasRows = (blockedModels || []).some((r) => (r.pattern || "").trim());
        if (blockedModelsAllowOnly && !hasRows) {
            return { isValid: false, errorMessage: "Add at least one allowed model" };
        }
        return { isValid: true, errorMessage: null };
    },

    getSummary: ({ blockedModels, blockedModelsAllowOnly }) => {
        const rows = (blockedModels || []).filter((r) => (r.pattern || "").trim());
        if (rows.length === 0) {
            return "";
        }
        const names = rows.map((r) => r.pattern.trim()).slice(0, 2).join(", ");
        const more = rows.length > 2 ? ` +${rows.length - 2}` : "";
        return `${blockedModelsAllowOnly ? "Allow only" : "Block"} ${names}${more}`;
    }
};

const ModelRestrictionsStep = ({ blockedModels, setBlockedModels, blockedModelsAllowOnly, setBlockedModelsAllowOnly }) => {
    const entries = blockedModels || [];
    const [inputValue, setInputValue] = useState("");
    const [error, setError] = useState("");
    const allowOnly = !!blockedModelsAllowOnly;
    const existing = entries.map((e) => (e.pattern || "").trim().toLowerCase());
    const familyPatterns = new Set(MODEL_FAMILIES.flatMap((p) => p.families.map((f) => f.pattern)));

    const toggleFamily = (pattern, checked) => {
        setBlockedModels(checked
            ? (existing.includes(pattern) ? entries : [...entries, createEntry(pattern)])
            : entries.filter((e) => (e.pattern || "").trim().toLowerCase() !== pattern));
    };

    const addPattern = (value) => {
        const p = normalizeModelPattern(value);
        if (!p) {
            setInputValue("");
            setError("");
            return;
        }
        const validationError = validateModelPattern(p);
        if (validationError) {
            setError(validationError);
            return;
        }
        if (existing.includes(p)) {
            setError("This pattern is already in the list");
            return;
        }
        setBlockedModels([...entries, createEntry(p)]);
        setInputValue("");
        setError("");
    };

    const removePattern = (pattern) => {
        setBlockedModels(entries.filter((e) => e.pattern !== pattern));
    };

    const customEntries = entries.filter((e) => !familyPatterns.has((e.pattern || "").trim().toLowerCase()));

    return (
        <SectionCard
            title="Models"
            description="Checked on prompts, tool calls, model switches and inference requests. Requests whose model is not known yet are not checked."
        >
            <ButtonGroup segmented>
                <Button primary={!allowOnly} onClick={() => setBlockedModelsAllowOnly(false)}>Block these models</Button>
                <Button primary={allowOnly} onClick={() => setBlockedModelsAllowOnly(true)}>Allow only these models</Button>
            </ButtonGroup>
            <Text variant="bodySm" tone="subdued">
                {allowOnly ? "Every other model is blocked." : "Every other model is allowed."}
            </Text>
            {allowOnly && (
                <Banner status="warning" title="All other models will be blocked">
                    Only models matching the families and patterns below can be used.
                </Banner>
            )}

            <VerticalStack gap="2">
                <Text variant="headingSm" as="h3">{allowOnly ? "Allowed model families" : "Blocked model families"}</Text>
                <HorizontalGrid columns={{ xs: 1, md: 3 }} gap="4">
                    {MODEL_FAMILIES.map((provider) => (
                        <Box key={provider.provider} padding="3" borderColor="border" borderWidth="1" borderRadius="3">
                            <VerticalStack gap="1">
                                <Text variant="bodySm" fontWeight="semibold" tone="subdued">{provider.provider}</Text>
                                {provider.families.map((f) => (
                                    <Checkbox
                                        key={f.pattern}
                                        label={f.label}
                                        helpText={f.pattern}
                                        checked={existing.includes(f.pattern)}
                                        onChange={(checked) => toggleFamily(f.pattern, checked)}
                                    />
                                ))}
                            </VerticalStack>
                        </Box>
                    ))}
                </HorizontalGrid>
            </VerticalStack>

            <VerticalStack gap="2">
                <div
                    onKeyDown={(e) => {
                        if (e.key === "Enter") {
                            e.preventDefault();
                            addPattern(inputValue);
                        }
                    }}
                >
                    <TextField
                        label="Custom patterns"
                        helpText="An exact model id or a glob, e.g. claude-opus-5-5 or claude-opus-5-*"
                        value={inputValue}
                        onChange={(value) => {
                            setInputValue(value);
                            if (error) {
                                setError("");
                            }
                        }}
                        placeholder="e.g. claude-opus-5-*"
                        autoComplete="off"
                        error={error || undefined}
                        connectedRight={
                            <Button onClick={() => addPattern(inputValue)} disabled={!inputValue.trim()}>
                                Add
                            </Button>
                        }
                    />
                </div>
                {customEntries.length > 0 && (
                    <HorizontalStack gap="2" wrap>
                        {customEntries.map((entry) => (
                            <Tag key={entry.pattern} onRemove={() => removePattern(entry.pattern)}>{entry.pattern}</Tag>
                        ))}
                    </HorizontalStack>
                )}
            </VerticalStack>
        </SectionCard>
    );
};

export default ModelRestrictionsStep;
