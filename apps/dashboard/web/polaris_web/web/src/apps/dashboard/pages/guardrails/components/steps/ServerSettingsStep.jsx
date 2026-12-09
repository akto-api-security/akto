import { VerticalStack, HorizontalStack, Text, FormLayout, Box, Checkbox, RadioButton, Banner, Badge } from "@shopify/polaris";
import OwaspTag from "../OwaspTag";
import RuleEnforcementDropdown from "../RuleEnforcementDropdown";
import { isEndpointSecurityCategory } from "../../../../../main/labelHelper";
import { CountPopover } from "../targeting/ConditionRows";
import DeviceUserTargetingCard from "../targeting/DeviceUserTargetingCard";
import AgenticAssetPicker, { buildAssetCountItems } from "../targeting/AgenticAssetPicker";
import { scopePart, describeUserScope } from "../targeting/scopeSummary";

export const ServerSettingsConfig = {
    number: 10,
    title: "Scope",

    validate: ({ serverScopeLeftDirty, userScopeLeftDirty }) => {
        if (serverScopeLeftDirty || userScopeLeftDirty) {
            return { isValid: false, errorMessage: "Select at least one condition or switch to Apply to all." };
        }
        return { isValid: true, errorMessage: null };
    },

    getSummary: ({ applyToAllServers, applyToAllUsers, selectedMcpServers, selectedAgentServers, selectedBrowserLlms, negatedAgentServers, negatedMcpServers, negatedLlmServers, mcpServers, agentServers, browserLlmServers, applyOnRequest, applyOnResponse, policyBehaviour, targetTags, targetDeviceIds, targetUserNames, negatedTargetTags, negatedTargetDeviceIds, negatedTargetUserNames, skipEnterpriseAccounts }) => {
        const appSettings = (applyOnRequest || applyOnResponse) ?
            ` - ${applyOnRequest ? 'Req' : ''}${applyOnRequest && applyOnResponse ? '/' : ''}${applyOnResponse ? 'Res' : ''}` : '';
        const behaviourSuffix = policyBehaviour ? `Rule behaviour: ${policyBehaviour}` : '';
        let summary = '';
        if (applyToAllServers) {
            summary += 'All assets';
        } else {
            const parts = [
                scopePart(negatedMcpServers, selectedMcpServers, 'MCP'),
                scopePart(negatedAgentServers, selectedAgentServers, 'Agents'),
                scopePart(negatedLlmServers, selectedBrowserLlms, 'LLMs'),
            ].filter(Boolean);
            summary += parts.join(', ') || 'No assets';
        }
        if (applyToAllUsers) {
            summary += ' | All users';
        } else {
            const userScope = describeUserScope({ targetTags, negatedTargetTags, targetDeviceIds, negatedTargetDeviceIds, targetUserNames, negatedTargetUserNames });
            if (userScope) summary += ` | ${userScope}`;
        }
        if (skipEnterpriseAccounts) summary += ' | Personal accounts only';
        summary += `${appSettings} ${behaviourSuffix}`;
        return summary;
    }
};

const ServerSettingsStep = ({
    applyToAllServers,
    setApplyToAllServers,
    selectedMcpServers,
    setSelectedMcpServers,
    selectedAgentServers,
    setSelectedAgentServers,
    selectedBrowserLlms,
    setSelectedBrowserLlms,
    negatedAgentServers,
    setNegatedAgentServers,
    negatedMcpServers,
    setNegatedMcpServers,
    negatedLlmServers,
    setNegatedLlmServers,
    applyOnResponse,
    setApplyOnResponse,
    applyOnRequest,
    setApplyOnRequest,
    mcpServers,
    agentServers,
    browserLlmServers,
    collectionsLoading,
    policyBehaviour,
    setPolicyBehaviour,
    targetTags,
    setTargetTags,
    targetDeviceIds,
    setTargetDeviceIds,
    targetUserNames,
    setTargetUserNames,
    negatedTargetTags,
    setNegatedTargetTags,
    negatedTargetDeviceIds,
    setNegatedTargetDeviceIds,
    negatedTargetUserNames,
    setNegatedTargetUserNames,
    availableTagKeyValues = [],
    availableDevices,
    availableUsers = [],
    matchingDeviceRows = [],
    usersLoading,
    applyToAllUsers,
    setApplyToAllUsers,
    deviceList = [],
    showConditionError = false,
    showUserConditionError = false,
    skipEnterpriseAccounts,
    setSkipEnterpriseAccounts,
}) => {
    const isAtlas = isEndpointSecurityCategory();
    const { mcpCountItems, agentCountItems, llmCountItems } = buildAssetCountItems({
        mcpServers, agentServers, browserLlmServers, policyBehaviour,
    });

    const assetHelpText = (() => {
        const nonZeroItems = [
            agentCountItems.length > 0 && { count: agentCountItems.length, label: "Agents", items: agentCountItems },
            mcpCountItems.length > 0 && { count: mcpCountItems.length, label: "MCP Servers", items: mcpCountItems },
            llmCountItems.length > 0 && { count: llmCountItems.length, label: "LLMs", items: llmCountItems },
        ].filter(Boolean);
        if (nonZeroItems.length === 0) return collectionsLoading ? "Loading agentic assets…" : "No agentic assets found.";
        return (
            <HorizontalStack gap="1" blockAlign="center" wrap>
                <Text variant="bodyMd" tone="subdued">This includes</Text>
                {nonZeroItems.flatMap((item, i) => [
                    <CountPopover key={item.label} count={item.count} label={item.label} items={item.items} />,
                    i < nonZeroItems.length - 1 && (
                        <Text key={`sep-${i}`} variant="bodyMd" tone="subdued">
                            {i === nonZeroItems.length - 2 ? '&' : ','}
                        </Text>
                    )
                ]).filter(Boolean)}
                <Text variant="bodyMd" tone="subdued">.</Text>
            </HorizontalStack>
        );
    })();

    const assetPicker = !applyToAllServers ? (
        <Box paddingInlineStart="6">
            <AgenticAssetPicker
                selectedMcpServers={selectedMcpServers}
                setSelectedMcpServers={setSelectedMcpServers}
                selectedAgentServers={selectedAgentServers}
                setSelectedAgentServers={setSelectedAgentServers}
                selectedBrowserLlms={selectedBrowserLlms}
                setSelectedBrowserLlms={setSelectedBrowserLlms}
                negatedAgentServers={negatedAgentServers}
                setNegatedAgentServers={setNegatedAgentServers}
                negatedMcpServers={negatedMcpServers}
                setNegatedMcpServers={setNegatedMcpServers}
                negatedLlmServers={negatedLlmServers}
                setNegatedLlmServers={setNegatedLlmServers}
                mcpServers={mcpServers}
                agentServers={agentServers}
                browserLlmServers={browserLlmServers}
                policyBehaviour={policyBehaviour}
                showConditionError={showConditionError}
            />
        </Box>
    ) : null;

    return (
        <VerticalStack gap="4">
            <Text variant="bodyMd" tone="subdued">
                Configure which servers the guardrail should be applied to and specify whether it applies to requests, responses, or both.
            </Text>
            <OwaspTag stepNumber={10} />

            <FormLayout>
                {isAtlas && (
                    <Box borderColor="border" borderWidth="1" borderRadius="2" background="bg-surface">
                        <Box padding="4">
                            <VerticalStack gap="4">
                                <Text variant="headingSm">Agentic Assets</Text>
                                <VerticalStack gap="2">
                                    <RadioButton
                                        label={
                                            <HorizontalStack gap="2" blockAlign="center">
                                                <Text variant="bodyMd">Apply to all</Text>
                                                <Badge tone="success">Recommended</Badge>
                                            </HorizontalStack>
                                        }
                                        checked={applyToAllServers}
                                        id="apply_to_all_assets"
                                        name="agenticTargeting"
                                        onChange={() => setApplyToAllServers(true)}
                                        helpText={assetHelpText}
                                    />
                                    <RadioButton
                                        label="Select Agentic Assets"
                                        checked={!applyToAllServers}
                                        id="select_agentic_assets"
                                        name="agenticTargeting"
                                        onChange={() => setApplyToAllServers(false)}
                                        helpText="Choose specific Agents, MCP Servers & LLMs."
                                    />
                                    {assetPicker}
                                </VerticalStack>
                            </VerticalStack>
                        </Box>
                    </Box>
                )}
                {isAtlas && (
                    <DeviceUserTargetingCard
                        applyToAllUsers={applyToAllUsers}
                        setApplyToAllUsers={setApplyToAllUsers}
                        targetTags={targetTags}
                        setTargetTags={setTargetTags}
                        targetDeviceIds={targetDeviceIds}
                        setTargetDeviceIds={setTargetDeviceIds}
                        targetUserNames={targetUserNames}
                        setTargetUserNames={setTargetUserNames}
                        negatedTargetTags={negatedTargetTags}
                        setNegatedTargetTags={setNegatedTargetTags}
                        negatedTargetDeviceIds={negatedTargetDeviceIds}
                        setNegatedTargetDeviceIds={setNegatedTargetDeviceIds}
                        negatedTargetUserNames={negatedTargetUserNames}
                        setNegatedTargetUserNames={setNegatedTargetUserNames}
                        availableTagKeyValues={availableTagKeyValues}
                        availableDevices={availableDevices}
                        availableUsers={availableUsers}
                        matchingDeviceRows={matchingDeviceRows}
                        usersLoading={usersLoading}
                        deviceList={deviceList}
                        showUserConditionError={showUserConditionError}
                    />
                )}
                {isAtlas && (
                    <Box borderColor="border" borderWidth="1" borderRadius="2" background="bg-surface">
                        <Box padding="4">
                            <VerticalStack gap="4">
                                <VerticalStack gap="1">
                                    <HorizontalStack gap="2" blockAlign="center">
                                        <Text variant="headingSm">Work & Personal Accounts</Text>
                                        <Badge status="info">Beta</Badge>
                                    </HorizontalStack>
                                    <Text variant="bodyMd" tone="subdued">
                                        Apply this policy based on the account used to sign in to AI tools.
                                    </Text>
                                </VerticalStack>
                                <VerticalStack gap="2">
                                    <RadioButton
                                        label={
                                            <HorizontalStack gap="2" blockAlign="center">
                                                <Text variant="bodyMd">All accounts</Text>
                                                <Badge tone="success">Recommended</Badge>
                                            </HorizontalStack>
                                        }
                                        helpText="Applies to both work and personal accounts."
                                        checked={!skipEnterpriseAccounts}
                                        id="account_scope_all"
                                        name="accountScope"
                                        onChange={() => setSkipEnterpriseAccounts(false)}
                                    />
                                    <RadioButton
                                        label="Personal accounts only"
                                        helpText="Applies to personal accounts only. Work accounts are excluded."
                                        checked={!!skipEnterpriseAccounts}
                                        id="account_scope_personal"
                                        name="accountScope"
                                        onChange={() => setSkipEnterpriseAccounts(true)}
                                    />
                                </VerticalStack>
                                {skipEnterpriseAccounts && (
                                    <Banner tone="info">Supported for chatgpt.com, claude.ai and grok.com through the Akto browser extension, and the ChatGPT app through Endpoint Shield.</Banner>
                                )}
                            </VerticalStack>
                        </Box>
                    </Box>
                )}
                {!isAtlas && (
                    <Box borderColor="border" borderWidth="1" borderRadius="2" background="bg-surface">
                        <Box padding="4">
                            <VerticalStack gap="4">
                                <Text variant="headingSm">Coverage</Text>
                                <VerticalStack gap="2">
                                    <RadioButton
                                        label={
                                            <HorizontalStack gap="2" blockAlign="center">
                                                <Text variant="bodyMd">Apply to all</Text>
                                                <Badge tone="success">Recommended</Badge>
                                            </HorizontalStack>
                                        }
                                        checked={applyToAllServers}
                                        id="apply_to_all"
                                        name="scopeTargeting"
                                        onChange={() => setApplyToAllServers(true)}
                                        helpText={assetHelpText}
                                    />
                                    <RadioButton
                                        label="Advance Configuration"
                                        checked={!applyToAllServers}
                                        id="advance_configuration"
                                        name="scopeTargeting"
                                        onChange={() => setApplyToAllServers(false)}
                                        helpText="Choose specific Agents, MCP Servers, or LLMs to apply this guardrail to."
                                    />
                                    {assetPicker}
                                </VerticalStack>
                            </VerticalStack>
                        </Box>
                    </Box>
                )}

                <Box padding="4" borderColor="border" borderWidth="1" borderRadius="2" background="bg-surface">
                    <VerticalStack gap="3">
                        <RuleEnforcementDropdown
                            id="policy-rule-behaviour"
                            value={policyBehaviour}
                            onChange={setPolicyBehaviour}
                        />
                    </VerticalStack>
                </Box>

                <Box padding="4" borderColor="border" borderWidth="1" borderRadius="2" background="bg-surface">
                    <VerticalStack gap="3">
                        <Text variant="headingSm">Application Settings</Text>
                        <Text variant="bodyMd" tone="subdued">
                            Specify whether the guardrail should be applied to responses and/or requests.
                        </Text>

                        <VerticalStack gap="2">
                            <Checkbox
                                label="Apply guardrail to requests"
                                checked={applyOnRequest}
                                onChange={setApplyOnRequest}
                                helpText="When enabled, this guardrail will filter and evaluate user inputs before they're processed by the model."
                            />

                            <Checkbox
                                label="Apply guardrail to responses"
                                checked={applyOnResponse}
                                onChange={setApplyOnResponse}
                                helpText="When enabled, this guardrail will filter and evaluate model responses before they're sent to users."
                            />
                        </VerticalStack>

                        <Banner tone="info">Response Guardrails are not supported for browser LLMs</Banner>
                    </VerticalStack>
                </Box>
            </FormLayout>
        </VerticalStack>
    );
};

export default ServerSettingsStep;
