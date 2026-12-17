import { Fragment, useState } from "react";
import { Box, Button, Checkbox, Divider, FormLayout, HorizontalGrid, HorizontalStack, Select, Text, TextField, Tooltip, VerticalStack } from "@shopify/polaris";
import { DeleteMinor, PlusMinor } from "@shopify/polaris-icons";
import { SEVERITY_OPTIONS } from "../../utils";

const HEADER_NAME_PATTERN = /^[!#$%&'*+.^_`|~0-9A-Za-z-]+$/;

const getHeaderMessageErrors = (value) => {
    const { headerName = "", overrides = [] } = value ?? {};
    if (!overrides.length) return { rows: [] };

    const headerNameError = HEADER_NAME_PATTERN.test(headerName.trim()) ? undefined : "Enter a valid request header name.";
    const seen = new Set();
    const rows = overrides.map(({ headerValue, message }) => {
        const value = headerValue.trim();
        let valueError;
        if (!value || /[\r\n]/.test(headerValue)) {
            valueError = "Enter a header value on one line.";
        } else if (seen.has(value)) {
            valueError = "This header value already has a message.";
        }
        seen.add(value);
        return { headerValue: valueError, message: message.trim() ? undefined : "Enter a blocked message." };
    });
    return { headerName: headerNameError, rows };
};

// Step metadata
export const PolicyDetailsConfig = {
    number: 1,
    title: "Provide guardrail policy details",

    // Validation
    validate: ({ name, blockedMessage, blockedMessageByHeader }) => {
        if (!name.trim() || !blockedMessage.trim()) {
            return { isValid: false, errorMessage: "Required fields missing" };
        }
        const errors = getHeaderMessageErrors(blockedMessageByHeader);
        const hasErrors = errors.headerName || errors.rows.some(row => row.headerValue || row.message);
        return { isValid: !hasErrors, errorMessage: hasErrors ? "Check the header-based messages" : null };
    },

    // Summary
    getSummary: ({ name, description }) => {
        return name ? `${name}${description ? ` - ${description.substring(0, 30)}${description.length > 30 ? '...' : ''}` : ''}` : null;
    }
};

export const HeaderBlockedMessages = ({ value, onChange }) => {
    const [editingId, setEditingId] = useState(null);
    const { headerName = "", overrides = [] } = value ?? {};
    const errors = getHeaderMessageErrors(value);

    const addMessage = () => {
        const id = overrides.length ? overrides[overrides.length - 1].id + 1 : 0;
        onChange({ headerName, overrides: [...overrides, { id, headerValue: "", message: "" }] });
        setEditingId(id);
    };

    const updateMessage = (id, changes) => {
        onChange({ headerName, overrides: overrides.map(row => row.id === id ? { ...row, ...changes } : row) });
    };

    const removeMessage = (id) => {
        onChange({ headerName, overrides: overrides.filter(row => row.id !== id) });
        if (editingId === id) setEditingId(null);
    };

    if (!overrides.length) {
        return (
            <HorizontalStack align="start">
                <Button icon={PlusMinor} size="slim" onClick={addMessage}>Add header-based messages</Button>
            </HorizontalStack>
        );
    }

    return (
        <VerticalStack gap="3">
            <Text as="h3" variant="headingSm">Messages by request header</Text>
            <TextField
                label="Request header name"
                placeholder="X-Language"
                value={headerName}
                onChange={name => onChange({ headerName: name, overrides })}
                error={headerName && errors.headerName}
                helpText="The default blocked message is used when the request header has no matching value."
                autoComplete="off"
                requiredIndicator
            />
            <Box borderWidth="1" borderColor="border" borderRadius="2" overflowX="hidden">
                {overrides.map((row, index) => {
                    const rowErrors = errors.rows[index];
                    const isEditing = editingId === row.id;
                    const rowLabel = row.headerValue.trim() || `message ${index + 1}`;
                    const preview = rowErrors.headerValue || rowErrors.message || row.message;
                    const removeButton = (
                        <Button plain icon={DeleteMinor} accessibilityLabel={`Remove ${rowLabel}`} onClick={() => removeMessage(row.id)} />
                    );

                    return (
                        <Fragment key={row.id}>
                            {index > 0 && <Divider />}
                            <Box padding="2" paddingInlineStart="3" paddingInlineEnd="3">
                                {isEditing ? (
                                    <VerticalStack gap="2">
                                        <TextField
                                            label="Header value"
                                            placeholder="fr"
                                            value={row.headerValue}
                                            onChange={headerValue => updateMessage(row.id, { headerValue })}
                                            error={row.headerValue && rowErrors.headerValue}
                                            autoComplete="off"
                                            requiredIndicator
                                        />
                                        <TextField
                                            label="Blocked message"
                                            value={row.message}
                                            onChange={message => updateMessage(row.id, { message })}
                                            error={row.message && rowErrors.message}
                                            multiline={3}
                                            autoComplete="off"
                                            requiredIndicator
                                        />
                                        <HorizontalStack align="end" gap="2" blockAlign="center">
                                            {removeButton}
                                            <Button size="slim" disabled={Boolean(rowErrors.headerValue || rowErrors.message)} onClick={() => setEditingId(null)}>
                                                Done
                                            </Button>
                                        </HorizontalStack>
                                    </VerticalStack>
                                ) : (
                                    <HorizontalGrid columns="minmax(0, 1fr) minmax(0, 3fr) auto" gap="2" alignItems="center">
                                        <Text as="span" fontWeight="semibold" truncate>{rowLabel}</Text>
                                        <Tooltip
                                            activatorWrapper="div"
                                            width="wide"
                                            content={<span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{preview}</span>}
                                        >
                                            <Box width="100%" minWidth="0" tabIndex={0}>
                                                <Text as="p" color={rowErrors.headerValue || rowErrors.message ? "critical" : "subdued"} truncate>
                                                    {preview}
                                                </Text>
                                            </Box>
                                        </Tooltip>
                                        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                                            <Button size="slim" accessibilityLabel={`Edit ${rowLabel}`} onClick={() => setEditingId(row.id)}>Edit</Button>
                                            {removeButton}
                                        </HorizontalStack>
                                    </HorizontalGrid>
                                )}
                            </Box>
                        </Fragment>
                    );
                })}
            </Box>
            <HorizontalStack>
                <Button icon={PlusMinor} onClick={addMessage}>Add message</Button>
            </HorizontalStack>
        </VerticalStack>
    );
};

// Step content component
const PolicyDetailsStep = ({
    name,
    setName,
    description,
    setDescription,
    blockedMessage,
    setBlockedMessage,
    blockedMessageByHeader,
    onBlockedMessageByHeaderChange,
    applyToResponses,
    setApplyToResponses,
    severity,
    setSeverity
}) => {
    return (
        <VerticalStack gap="4">
            <FormLayout>
                <TextField
                    label="Name"
                    value={name}
                    onChange={setName}
                    placeholder="chatbot-guardrail"
                    helpText="Valid characters are a-z, A-Z, 0-9, _ (underscore) and - (hyphen). The name can have up to 50 characters."
                    requiredIndicator
                />
                <TextField
                    label="Description"
                    value={description}
                    onChange={setDescription}
                    multiline={3}
                    placeholder="This guardrail blocks toxic content, assistance related to - investment, insurance, medical and programming."
                    helpText="The description can have up to 200 characters."
                />
                <Select
                    label="Severity"
                    options={SEVERITY_OPTIONS}
                    value={severity}
                    onChange={setSeverity}
                    helpText="Select the severity level for this guardrail policy."
                />
                <TextField
                    label={onBlockedMessageByHeaderChange ? "Default blocked message" : "Messaging for blocked prompts"}
                    value={blockedMessage}
                    onChange={setBlockedMessage}
                    multiline={3}
                    placeholder="Sorry, the model cannot answer this question. This has been blocked by chatbot-guardrail."
                    helpText="Enter a message to display if your guardrail blocks the user prompt."
                    requiredIndicator
                />
                {onBlockedMessageByHeaderChange && (
                    <HeaderBlockedMessages value={blockedMessageByHeader} onChange={onBlockedMessageByHeaderChange} />
                )}
                <Checkbox
                    label="Apply the same blocked message for responses"
                    checked={applyToResponses}
                    onChange={setApplyToResponses}
                />
            </FormLayout>
        </VerticalStack>
    );
};

export default PolicyDetailsStep;
