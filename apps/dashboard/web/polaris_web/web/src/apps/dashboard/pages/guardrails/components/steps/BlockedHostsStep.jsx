import { useState } from "react";
import {
    VerticalStack,
    HorizontalStack,
    Box,
    Text,
    Button,
    Badge,
    Autocomplete,
    Checkbox,
    Banner,
    ButtonGroup,
    TextField,
    Tag,
    HorizontalGrid,
} from "@shopify/polaris";
import { DeleteMajor } from "@shopify/polaris-icons";

// Entry kept as an object so it can be extended later without breaking stored data.
// `pattern` is a glob matched against "host+path" (e.g. "chatgpt.com/*", "*/v1/chat/completions").
const createEntry = (pattern) => ({ pattern });

// Lowercase/trim and strip any scheme prefix; keep "*" and "/".
const normalizePattern = (raw) =>
    (raw || "").trim().toLowerCase().replace(/^https?:\/\//, "");

// Host/path glob characters: letters, digits and . - _ / : ~ % plus the * wildcard.
const PATTERN_ALLOWED = /^[a-z0-9.\-_/:~%*]+$/;

// The host part (before the first "/") must be either exactly "*" (any host) or a domain whose
// labels may contain "*" but whose final label (TLD) is concrete - so "chatgpt.com",
// "*.openai.com", "localhost" are valid, while "*.*" (no real TLD) is not.
const HOST_PART = /^(\*|(?:[a-z0-9*]([a-z0-9*-]*[a-z0-9*])?\.)*[a-z0-9]([a-z0-9-]*[a-z0-9])?)$/;

// Validate a normalized pattern. Returns an error string, or "" when valid.
const validatePattern = (p) => {
    if (!p) {
        return "Enter a host or path pattern";
    }
    if (/\s/.test(p)) {
        return "Pattern cannot contain spaces";
    }
    if (!PATTERN_ALLOWED.test(p)) {
        return "Use only letters, numbers and . - _ / : and * (wildcard)";
    }
    // A pattern made only of wildcards / slashes (e.g. "*", "/*", "*/*") would block everything.
    if (/^[*/]+$/.test(p)) {
        return "Pattern is too broad - include a host or path (e.g. chatgpt.com/*)";
    }
    // The host part (before the first "/") must be a real domain or "*" for any host.
    const slash = p.indexOf("/");
    const hostPart = slash === -1 ? p : p.slice(0, slash);
    if (!HOST_PART.test(hostPart)) {
        return "Host must be a domain (e.g. chatgpt.com, *.openai.com) or * for any host - not " + hostPart;
    }
    return "";
};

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

export const BlockedHostsConfig = {
    number: 11,
    title: "Access restrictions",

    validate: ({ blockedHosts, blockedHostsAllowOnly, blockedModels, blockedModelsAllowOnly } = {}) => {
        const hasRows = (blockedHosts || []).some((r) => (r.pattern || "").trim());
        if (blockedHostsAllowOnly && !hasRows) {
            return { isValid: false, errorMessage: "Add at least one allowed pattern" };
        }
        const hasModelRows = (blockedModels || []).some((r) => (r.pattern || "").trim());
        if (blockedModelsAllowOnly && !hasModelRows) {
            return { isValid: false, errorMessage: "Add at least one allowed model" };
        }
        return { isValid: true, errorMessage: null };
    },

    getSummary: ({ blockedHosts, blockedHostsAllowOnly, blockedModels, blockedModelsAllowOnly, blockPersonalAccounts, blockPublicShare }) => {
        const rows = (blockedHosts || []).filter((r) => (r.pattern || "").trim());
        const parts = [];
        if (rows.length > 0) {
            const names = rows.map((r) => r.pattern.trim()).slice(0, 2).join(", ");
            const more = rows.length > 2 ? ` +${rows.length - 2}` : "";
            parts.push(`${blockedHostsAllowOnly ? "Allow only " : ""}${rows.length} pattern${rows.length === 1 ? "" : "s"}: ${names}${more}`);
        }
        const modelRows = (blockedModels || []).filter((r) => (r.pattern || "").trim());
        if (modelRows.length > 0) {
            const names = modelRows.map((r) => r.pattern.trim()).slice(0, 2).join(", ");
            const more = modelRows.length > 2 ? ` +${modelRows.length - 2}` : "";
            parts.push(`Models: ${blockedModelsAllowOnly ? "allow only" : "block"} ${names}${more}`);
        }
        if (blockPersonalAccounts) {
            parts.push("Block personal accounts");
        }
        if (blockPublicShare) {
            parts.push("Public sharing of chats/artifacts blocked");
        }
        return parts.length > 0 ? parts.join(" · ") : "";
    }
};

const SectionCard = ({ title, description, beta, children }) => (
    <Box
        padding="5"
        borderColor="border"
        borderWidth="1"
        borderRadius="3"
        background="bg-surface"
    >
        <VerticalStack gap="4">
            <VerticalStack gap="1">
                <HorizontalStack gap="2" blockAlign="center">
                    <Text variant="headingSm" as="h3">{title}</Text>
                    {beta && <Badge status="info">Beta</Badge>}
                </HorizontalStack>
                {description && <Text variant="bodySm" tone="subdued">{description}</Text>}
            </VerticalStack>
            {children}
        </VerticalStack>
    </Box>
);

const ModelRestrictionsCard = ({ blockedModels, setBlockedModels, blockedModelsAllowOnly, setBlockedModelsAllowOnly }) => {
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
            beta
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

const BlockedHostsStep = ({ blockedHosts, setBlockedHosts, blockedHostsAllowOnly, setBlockedHostsAllowOnly, blockedModels, setBlockedModels, blockedModelsAllowOnly, setBlockedModelsAllowOnly, blockPersonalAccounts, setBlockPersonalAccounts, blockPublicShare, setBlockPublicShare, hostSuggestions = [] }) => {
    const entries = blockedHosts || [];
    const [inputValue, setInputValue] = useState("");
    const [error, setError] = useState("");

    const allowOnly = !!blockedHostsAllowOnly;

    const existingPatterns = entries.map((e) => (e.pattern || "").trim().toLowerCase());

    const addPattern = (value) => {
        const p = normalizePattern(value);
        if (!p) {
            setInputValue("");
            setError("");
            return;
        }
        const validationError = validatePattern(p);
        if (validationError) {
            setError(validationError);
            return;
        }
        if (existingPatterns.includes(p)) {
            setError("This pattern is already in the list");
            return;
        }
        setBlockedHosts([...entries, createEntry(p)]);
        setInputValue("");
        setError("");
    };

    const removePattern = (index) => {
        setBlockedHosts(entries.filter((_, i) => i !== index));
    };

    const handleInputChange = (value) => {
        setInputValue(value);
        if (error) {
            setError("");
        }
    };

    const options = hostSuggestions
        .filter((h) => !existingPatterns.includes(h.toLowerCase()))
        .filter((h) => h.toLowerCase().includes(inputValue.toLowerCase()))
        .slice(0, 8)
        .map((h) => ({ value: h, label: h }));

    return (
        <VerticalStack gap="5">
            <SectionCard title={allowOnly ? "Allow host / path" : "Block host / path"}>
                <ButtonGroup segmented>
                    <Button primary={!allowOnly} onClick={() => setBlockedHostsAllowOnly(false)}>Block listed hosts</Button>
                    <Button primary={allowOnly} onClick={() => setBlockedHostsAllowOnly(true)}>Allow only listed hosts</Button>
                </ButtonGroup>
                <Text variant="bodySm" tone="subdued">
                    {allowOnly ? "Only traffic matching these host or path patterns is allowed." : "Block traffic by host or path pattern."} Use{" "}
                    <Text as="span" fontWeight="semibold">*</Text> as a wildcard. Examples:{" "}
                    {allowOnly ? (
                        <>
                            <Text as="span" fontWeight="semibold">*.claude.ai/*</Text>,{" "}
                            <Text as="span" fontWeight="semibold">*/v1/chat/completions</Text>
                        </>
                    ) : (
                        <>
                            <Text as="span" fontWeight="semibold">chatgpt.com/*</Text>,{" "}
                            <Text as="span" fontWeight="semibold">*/v1/chat/completions</Text>,{" "}
                            <Text as="span" fontWeight="semibold">deepseek.com/api/v1/*</Text>
                        </>
                    )}
                </Text>
                {allowOnly && (
                    <Banner status="warning" title="All other hosts will be blocked">
                        Only the patterns below will be reachable. Traffic to any other host or path is denied.
                    </Banner>
                )}
                <Autocomplete
                    options={options}
                    selected={[]}
                    onSelect={(selected) => addPattern(selected[0])}
                    textField={
                        <Autocomplete.TextField
                            label="Host or path pattern"
                            value={inputValue}
                            onChange={handleInputChange}
                            placeholder="e.g. chatgpt.com/*  or  */v1/chat/completions"
                            autoComplete="off"
                            error={error || undefined}
                            connectedRight={
                                <Button onClick={() => addPattern(inputValue)} disabled={!inputValue.trim()}>
                                    Add
                                </Button>
                            }
                            onKeyPress={(e) => {
                                if (e.key === "Enter") {
                                    e.preventDefault();
                                    addPattern(inputValue);
                                }
                            }}
                        />
                    }
                />

                <VerticalStack gap="3">
                    <HorizontalStack gap="2" blockAlign="center">
                        <Text variant="headingSm" as="h3">{allowOnly ? "Allowed patterns" : "Blocked patterns"}</Text>
                        {entries.length > 0 && <Badge status={allowOnly ? "success" : "critical"}>{`${entries.length}`}</Badge>}
                    </HorizontalStack>

                    {entries.length === 0 ? (
                        <Box padding="4" borderColor="border" borderWidth="1" borderRadius="3" background="bg-subdued">
                            <Text variant="bodySm" tone="subdued" alignment="center">
                                {allowOnly
                                    ? "No patterns allowed yet. Add at least one pattern, or this policy will not take effect."
                                    : "No patterns blocked yet. Add a host or path pattern above to start blocking traffic."}
                            </Text>
                        </Box>
                    ) : (
                        <VerticalStack gap="2">
                            {entries.map((entry, index) => (
                                <Box
                                    key={index}
                                    paddingBlockStart="3"
                                    paddingBlockEnd="3"
                                    paddingInlineStart="4"
                                    paddingInlineEnd="3"
                                    borderColor="border"
                                    borderWidth="1"
                                    borderRadius="3"
                                    background="bg-surface"
                                >
                                    <HorizontalStack align="space-between" blockAlign="center">
                                        <Text variant="bodyMd" fontWeight="semibold" alignment="start">{entry.pattern}</Text>
                                        <Button
                                            plain
                                            destructive
                                            icon={DeleteMajor}
                                            onClick={() => removePattern(index)}
                                            accessibilityLabel={`Delete ${entry.pattern}`}
                                        >
                                            Remove
                                        </Button>
                                    </HorizontalStack>
                                </Box>
                            ))}
                        </VerticalStack>
                    )}
                </VerticalStack>
            </SectionCard>

            <ModelRestrictionsCard
                blockedModels={blockedModels}
                setBlockedModels={setBlockedModels}
                blockedModelsAllowOnly={blockedModelsAllowOnly}
                setBlockedModelsAllowOnly={setBlockedModelsAllowOnly}
            />

            <SectionCard
                title="Block personal accounts"
                description="Blocks personal accounts from accessing AI tools. Work accounts are allowed."
                beta
            >
                <Checkbox
                    label="Enable personal account blocking"
                    checked={!!blockPersonalAccounts}
                    onChange={setBlockPersonalAccounts}
                />
                <Box paddingBlockStart="2">
                    <Banner tone="info">Supported for chatgpt.com, claude.ai and grok.com through the Akto browser extension, and the ChatGPT app through Endpoint Shield.</Banner>
                </Box>
            </SectionCard>

            <SectionCard
                title="Block public sharing of chats/artifacts"
                description="Block a chat or artifact share request that would make it visible to anyone with the link, instead of just the org or invited users."
                beta
            >
                <Checkbox
                    label="Block public sharing of chats and artifacts"
                    checked={!!blockPublicShare}
                    onChange={setBlockPublicShare}
                />
                <Box paddingBlockStart="2">
                    <Banner tone="info">
                        Currently supported for the Claude desktop app with{" "}
                        <Text as="span" fontWeight="semibold">System Proxy enabled</Text> (Endpoint Shield v1.1.229 or later).
                    </Banner>
                </Box>
            </SectionCard>
        </VerticalStack>
    );
};

export default BlockedHostsStep;
