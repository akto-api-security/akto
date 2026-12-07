import {
  Badge,
  Banner,
  Box,
  Button,
  Card,
  HorizontalStack,
  Text,
  VerticalStack,
} from '@shopify/polaris';
import { ArrowLeftMinor } from '@shopify/polaris-icons';
import AllowedAction from '../../../../components/shared/AllowedAction';
import { isEndpointSecurityCategory } from '../../../../../main/labelHelper';
import RadioCard, { RadioMark, CheckMark } from '../components/RadioCard';
import SectionHeader from '../components/SectionHeader';
import { useRadioGroupKeys } from '../components/useRadioGroupKeys';
import AgenticAssetPicker, { buildAssetCountItems } from '../../components/targeting/AgenticAssetPicker';
import DeviceUserTargetingCard from '../../components/targeting/DeviceUserTargetingCard';
import { GUARDRAIL_BEHAVIOUR, GUARDRAIL_BEHAVIOUR_OPTIONS } from '../../utils';

const MODE_META: Record<string, { icon: string; iconClass: string; body: string }> = {
  [GUARDRAIL_BEHAVIOUR.BLOCK]: {
    icon: 'B',
    iconClass: 'block',
    body: 'Stop the prompt or response and show your message',
  },
  [GUARDRAIL_BEHAVIOUR.WARN]: {
    icon: 'W',
    iconClass: 'alert',
    body: 'Hold once, then allow an identical resend',
  },
  [GUARDRAIL_BEHAVIOUR.ALERT]: {
    icon: 'A',
    iconClass: 'alert',
    body: 'Allow, log and notify — no user impact',
  },
  [GUARDRAIL_BEHAVIOUR.APPROVAL]: {
    icon: 'H',
    iconClass: 'redact',
    body: 'Hold until a reviewer approves or rejects',
  },
  [GUARDRAIL_BEHAVIOUR.HUMAN_APPROVAL]: {
    icon: 'H',
    iconClass: 'redact',
    body: 'Hold with the Argus pending/poll flow',
  },
};

interface ScopeStepProps {
  onPrevious: () => void;
  onCreate: (opts?: { active?: boolean }) => void;
  creating?: boolean;
  canCreate?: boolean;
  isEditMode?: boolean;
  serverSettingsProps: Record<string, any>;
}

export default function ScopeStep({
  onPrevious,
  onCreate,
  creating = false,
  canCreate = false,
  isEditMode = false,
  serverSettingsProps,
}: ScopeStepProps) {
  const isAtlas = isEndpointSecurityCategory();
  const p = serverSettingsProps;

  const {
    mcpCountItems,
    agentCountItems,
    llmCountItems,
  } = buildAssetCountItems({
    mcpServers: p.mcpServers,
    agentServers: p.agentServers,
    browserLlmServers: p.browserLlmServers,
    policyBehaviour: p.policyBehaviour,
  });

  const agentN = agentCountItems.length;
  const mcpN = mcpCountItems.length;
  const llmN = llmCountItems.length;
  const userN = (p.availableUsers || []).length;

  const assetScopeIds = ['all', 'selected'] as const;
  const onAssetKey = useRadioGroupKeys(assetScopeIds, p.applyToAllServers ? 'all' : 'selected', (id) => {
    p.setApplyToAllServers(id === 'all');
  });

  const userScopeIds = ['all', 'selected'] as const;
  const onUserKey = useRadioGroupKeys(userScopeIds, p.applyToAllUsers ? 'all' : 'selected', (id) => {
    p.setApplyToAllUsers(id === 'all');
  });

  const accountIds = ['all', 'personal'] as const;
  const onAccountKey = useRadioGroupKeys(
    accountIds,
    p.skipEnterpriseAccounts ? 'personal' : 'all',
    (id) => p.setSkipEnterpriseAccounts(id === 'personal')
  );

  const behaviourValues = GUARDRAIL_BEHAVIOUR_OPTIONS.map((o) => o.value);
  const onBehaviourKey = useRadioGroupKeys(behaviourValues, p.policyBehaviour, p.setPolicyBehaviour);

  const inScopeAgents = p.applyToAllServers ? agentN : (p.selectedAgentServers || []).length;
  const inScopeMcp = p.applyToAllServers ? mcpN : (p.selectedMcpServers || []).length;
  const inScopeLlm = p.applyToAllServers ? llmN : (p.selectedBrowserLlms || []).length;
  const inScopeUsers = p.applyToAllUsers ? userN : (
    (p.targetDeviceIds || []).length + (p.targetUserNames || []).length
  );

  const assetSummary = p.collectionsLoading
    ? 'Loading agentic assets…'
    : `${agentN} agent${agentN === 1 ? '' : 's'}, ${mcpN} MCP server${mcpN === 1 ? '' : 's'} and ${llmN} LLM${llmN === 1 ? '' : 's'} — new ones join automatically`;

  return (
    <VerticalStack gap="5">
      <SectionHeader
        kicker="Deploy"
        title="Scope & review"
        description="Choose where this policy runs and how it enforces. Create stays disabled until every section is valid."
      />

      <Card padding="0">
        <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
          <VerticalStack gap="4">
            <Text as="h3" variant="headingSm">Where it applies</Text>

            <VerticalStack gap="2">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Agentic assets</Text>
              <div
                role="radiogroup"
                aria-label="Agentic assets"
                onKeyDown={onAssetKey}
                style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 10 }}
              >
                <RadioCard
                  className="is-horizontal"
                  selected={!!p.applyToAllServers}
                  onSelect={() => p.setApplyToAllServers(true)}
                  tabIndex={p.applyToAllServers ? 0 : -1}
                  ariaLabel="All assets"
                >
                  <RadioMark selected={!!p.applyToAllServers} />
                  <VerticalStack gap="1">
                    <HorizontalStack gap="2" blockAlign="center">
                      <Text as="span" variant="bodyMd" fontWeight="semibold">All assets</Text>
                      <Badge status="success">Recommended</Badge>
                    </HorizontalStack>
                    <Text as="span" variant="bodySm" color="subdued">{assetSummary}</Text>
                  </VerticalStack>
                </RadioCard>
                <RadioCard
                  className="is-horizontal"
                  selected={!p.applyToAllServers}
                  onSelect={() => p.setApplyToAllServers(false)}
                  tabIndex={!p.applyToAllServers ? 0 : -1}
                  ariaLabel="Selected assets"
                >
                  <RadioMark selected={!p.applyToAllServers} />
                  <VerticalStack gap="1">
                    <Text as="span" variant="bodyMd" fontWeight="semibold">Selected assets</Text>
                    <Text as="span" variant="bodySm" color="subdued">
                      Choose specific agents, MCP servers and LLMs
                    </Text>
                  </VerticalStack>
                </RadioCard>
              </div>
              {!p.applyToAllServers ? (
                <Box paddingBlockStart="1">
                  <AgenticAssetPicker
                    selectedMcpServers={p.selectedMcpServers}
                    setSelectedMcpServers={p.setSelectedMcpServers}
                    selectedAgentServers={p.selectedAgentServers}
                    setSelectedAgentServers={p.setSelectedAgentServers}
                    selectedBrowserLlms={p.selectedBrowserLlms}
                    setSelectedBrowserLlms={p.setSelectedBrowserLlms}
                    negatedAgentServers={p.negatedAgentServers}
                    setNegatedAgentServers={p.setNegatedAgentServers}
                    negatedMcpServers={p.negatedMcpServers}
                    setNegatedMcpServers={p.setNegatedMcpServers}
                    negatedLlmServers={p.negatedLlmServers}
                    setNegatedLlmServers={p.setNegatedLlmServers}
                    mcpServers={p.mcpServers}
                    agentServers={p.agentServers}
                    browserLlmServers={p.browserLlmServers}
                    policyBehaviour={p.policyBehaviour}
                    showConditionError={p.showConditionError}
                  />
                </Box>
              ) : null}
            </VerticalStack>

            {isAtlas ? (
              <VerticalStack gap="2">
                <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Device tags & users</Text>
                <div
                  role="radiogroup"
                  aria-label="Device tags and users"
                  onKeyDown={onUserKey}
                  style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 10 }}
                >
                  <RadioCard
                    className="is-horizontal"
                    selected={!!p.applyToAllUsers}
                    onSelect={() => p.setApplyToAllUsers(true)}
                    tabIndex={p.applyToAllUsers ? 0 : -1}
                    ariaLabel="Everyone"
                  >
                    <RadioMark selected={!!p.applyToAllUsers} />
                    <VerticalStack gap="1">
                      <HorizontalStack gap="2" blockAlign="center">
                        <Text as="span" variant="bodyMd" fontWeight="semibold">Everyone</Text>
                        <Badge status="success">Recommended</Badge>
                      </HorizontalStack>
                      <Text as="span" variant="bodySm" color="subdued">
                        {p.usersLoading
                          ? 'Loading users…'
                          : userN > 0
                            ? `All ${userN} users in your organization`
                            : 'All users in your organization'}
                      </Text>
                    </VerticalStack>
                  </RadioCard>
                  <RadioCard
                    className="is-horizontal"
                    selected={!p.applyToAllUsers}
                    onSelect={() => p.setApplyToAllUsers(false)}
                    tabIndex={!p.applyToAllUsers ? 0 : -1}
                    ariaLabel="Selected tags and users"
                  >
                    <RadioMark selected={!p.applyToAllUsers} />
                    <VerticalStack gap="1">
                      <Text as="span" variant="bodyMd" fontWeight="semibold">Selected tags & users</Text>
                      <Text as="span" variant="bodySm" color="subdued">
                        e.g. tag “support-team” or individual users
                      </Text>
                    </VerticalStack>
                  </RadioCard>
                </div>
                {!p.applyToAllUsers ? (
                  <DeviceUserTargetingCard
                    applyToAllUsers={false}
                    setApplyToAllUsers={p.setApplyToAllUsers}
                    targetTags={p.targetTags}
                    setTargetTags={p.setTargetTags}
                    targetDeviceIds={p.targetDeviceIds}
                    setTargetDeviceIds={p.setTargetDeviceIds}
                    targetUserNames={p.targetUserNames}
                    setTargetUserNames={p.setTargetUserNames}
                    negatedTargetTags={p.negatedTargetTags}
                    setNegatedTargetTags={p.setNegatedTargetTags}
                    negatedTargetDeviceIds={p.negatedTargetDeviceIds}
                    setNegatedTargetDeviceIds={p.setNegatedTargetDeviceIds}
                    negatedTargetUserNames={p.negatedTargetUserNames}
                    setNegatedTargetUserNames={p.setNegatedTargetUserNames}
                    availableTagKeyValues={p.availableTagKeyValues}
                    availableDevices={p.availableDevices}
                    availableUsers={p.availableUsers}
                    matchingDeviceRows={p.matchingDeviceRows}
                    usersLoading={p.usersLoading}
                    deviceList={p.deviceList}
                    showUserConditionError={p.showUserConditionError}
                    hideAllToggle
                  />
                ) : null}
              </VerticalStack>
            ) : null}

            {isAtlas ? (
              <VerticalStack gap="2">
                <HorizontalStack gap="2" blockAlign="center">
                  <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Work & personal accounts</Text>
                  <Badge status="info">Beta</Badge>
                </HorizontalStack>
                <div
                  role="radiogroup"
                  aria-label="Work and personal accounts"
                  onKeyDown={onAccountKey}
                  style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(260px, 1fr))', gap: 10 }}
                >
                  <RadioCard
                    className="is-horizontal"
                    selected={!p.skipEnterpriseAccounts}
                    onSelect={() => p.setSkipEnterpriseAccounts(false)}
                    tabIndex={!p.skipEnterpriseAccounts ? 0 : -1}
                    ariaLabel="All accounts"
                  >
                    <RadioMark selected={!p.skipEnterpriseAccounts} />
                    <VerticalStack gap="1">
                      <HorizontalStack gap="2" blockAlign="center">
                        <Text as="span" variant="bodyMd" fontWeight="semibold">All accounts</Text>
                        <Badge status="success">Recommended</Badge>
                      </HorizontalStack>
                      <Text as="span" variant="bodySm" color="subdued">Work and personal sign-ins to AI tools</Text>
                    </VerticalStack>
                  </RadioCard>
                  <RadioCard
                    className="is-horizontal"
                    selected={!!p.skipEnterpriseAccounts}
                    onSelect={() => p.setSkipEnterpriseAccounts(true)}
                    tabIndex={p.skipEnterpriseAccounts ? 0 : -1}
                    ariaLabel="Personal accounts only"
                  >
                    <RadioMark selected={!!p.skipEnterpriseAccounts} />
                    <VerticalStack gap="1">
                      <Text as="span" variant="bodyMd" fontWeight="semibold">Personal accounts only</Text>
                      <Text as="span" variant="bodySm" color="subdued">Work accounts are excluded</Text>
                    </VerticalStack>
                  </RadioCard>
                </div>
                {p.skipEnterpriseAccounts ? (
                  <Banner status="info">
                    Supported for chatgpt.com, claude.ai and grok.com through the Akto browser extension, and the ChatGPT app through Endpoint Shield.
                  </Banner>
                ) : null}
              </VerticalStack>
            ) : null}

            <div className="gw-inscope">
              <Text as="span" variant="bodySm" color="subdued">In scope right now</Text>
              <Badge>{`${inScopeAgents} agents`}</Badge>
              <Badge>{`${inScopeMcp} MCP servers`}</Badge>
              <Badge>{`${inScopeLlm} LLMs`}</Badge>
              {isAtlas ? <Badge>{`${inScopeUsers} users`}</Badge> : null}
            </div>
          </VerticalStack>
        </Box>
      </Card>

      <Card padding="0">
        <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
          <VerticalStack gap="4">
            <Text as="h3" variant="headingSm">When it triggers</Text>
            <div
              role="radiogroup"
              aria-label="Rule behaviour"
              onKeyDown={onBehaviourKey}
              style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(190px, 1fr))', gap: 10 }}
            >
              {GUARDRAIL_BEHAVIOUR_OPTIONS.map((opt) => {
                const meta = MODE_META[opt.value] || MODE_META[GUARDRAIL_BEHAVIOUR.BLOCK];
                const selected = p.policyBehaviour === opt.value;
                return (
                  <RadioCard
                    key={opt.value}
                    className="is-mode"
                    selected={selected}
                    onSelect={() => p.setPolicyBehaviour(opt.value)}
                    tabIndex={selected ? 0 : -1}
                    ariaLabel={opt.label}
                  >
                    <span className={`gw-mode-icon ${meta.iconClass}`}>{meta.icon}</span>
                    <Text as="span" variant="bodyMd" fontWeight="semibold">{opt.label}</Text>
                    <Text as="span" variant="bodySm" color="subdued">{meta.body}</Text>
                  </RadioCard>
                );
              })}
            </div>

            <VerticalStack gap="2">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Inspect</Text>
              <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(240px, 1fr))', gap: 10 }}>
                <RadioCard
                  role="checkbox"
                  className="is-horizontal"
                  selected={!!p.applyOnRequest}
                  onSelect={() => p.setApplyOnRequest(!p.applyOnRequest)}
                  ariaLabel="Requests"
                >
                  <CheckMark selected={!!p.applyOnRequest} />
                  <VerticalStack gap="0">
                    <Text as="span" variant="bodyMd" fontWeight="semibold">Requests</Text>
                    <Text as="span" variant="bodySm" color="subdued">
                      Check user prompts before the model sees them
                    </Text>
                  </VerticalStack>
                </RadioCard>
                <RadioCard
                  role="checkbox"
                  className="is-horizontal"
                  selected={!!p.applyOnResponse}
                  onSelect={() => p.setApplyOnResponse(!p.applyOnResponse)}
                  ariaLabel="Responses"
                >
                  <CheckMark selected={!!p.applyOnResponse} />
                  <VerticalStack gap="0">
                    <Text as="span" variant="bodyMd" fontWeight="semibold">Responses</Text>
                    <Text as="span" variant="bodySm" color="subdued">
                      Check model output before users see it
                    </Text>
                  </VerticalStack>
                </RadioCard>
              </div>
              <Text as="p" variant="bodySm" color="subdued">
                Response inspection isn’t available for browser LLMs; those assets are checked on requests only.
              </Text>
            </VerticalStack>
          </VerticalStack>
        </Box>
      </Card>

      <HorizontalStack align="space-between" blockAlign="center" wrap>
        <Button icon={ArrowLeftMinor} onClick={onPrevious}>Previous</Button>
        <HorizontalStack gap="2" wrap>
          {!isEditMode ? (
            <AllowedAction allowed={canCreate}>
              <Button
                onClick={() => onCreate({ active: false })}
                loading={creating}
                disabled={!canCreate}
              >
                Save as inactive
              </Button>
            </AllowedAction>
          ) : null}
          <AllowedAction allowed={canCreate}>
            <Button
              primary
              onClick={() => onCreate({ active: true })}
              loading={creating}
              disabled={!canCreate}
            >
              {isEditMode ? 'Update policy' : 'Create policy'}
            </Button>
          </AllowedAction>
        </HorizontalStack>
      </HorizontalStack>
    </VerticalStack>
  );
}
