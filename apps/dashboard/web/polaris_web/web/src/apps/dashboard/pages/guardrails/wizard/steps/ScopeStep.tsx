import { Banner, Button, HorizontalStack } from '@shopify/polaris';
import { ArrowLeftMinor } from '@shopify/polaris-icons';
import AllowedAction from '../../../../components/shared/AllowedAction';
import { isEndpointSecurityCategory } from '../../../../../main/labelHelper';
import RadioCard, { RadioMark, CheckMark } from '../components/RadioCard';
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
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
        <div className="gw-step-kicker">Deploy</div>
        <h2 className="gw-step-title">Scope &amp; review</h2>
        <p className="gw-step-desc" style={{ margin: 0 }}>
          Choose where this policy runs and how it enforces. Create stays disabled until every section is valid.
        </p>
      </div>

      <section className="gw-card is-compact" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
        <h3 style={{ margin: 0, fontSize: 15.5, fontWeight: 600 }}>Where it applies</h3>

        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          <span style={{ fontSize: 13, fontWeight: 600, color: 'var(--gw-text-secondary)' }}>Agentic assets</span>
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
              <span style={{ display: 'flex', flexDirection: 'column', gap: 3, minWidth: 0 }}>
                <span style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 14, fontWeight: 600 }}>
                  All assets
                  <span className="gw-rec-pill">Recommended</span>
                </span>
                <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>{assetSummary}</span>
              </span>
            </RadioCard>
            <RadioCard
              className="is-horizontal"
              selected={!p.applyToAllServers}
              onSelect={() => p.setApplyToAllServers(false)}
              tabIndex={!p.applyToAllServers ? 0 : -1}
              ariaLabel="Selected assets"
            >
              <RadioMark selected={!p.applyToAllServers} />
              <span style={{ display: 'flex', flexDirection: 'column', gap: 3, minWidth: 0 }}>
                <span style={{ fontSize: 14, fontWeight: 600 }}>Selected assets</span>
                <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>
                  Choose specific agents, MCP servers and LLMs
                </span>
              </span>
            </RadioCard>
          </div>
          {!p.applyToAllServers ? (
            <div style={{ paddingTop: 4 }}>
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
            </div>
          ) : null}
        </div>

        {isAtlas ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            <span style={{ fontSize: 13, fontWeight: 600, color: 'var(--gw-text-secondary)' }}>Device tags &amp; users</span>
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
                <span style={{ display: 'flex', flexDirection: 'column', gap: 3, minWidth: 0 }}>
                  <span style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 14, fontWeight: 600 }}>
                    Everyone
                    <span className="gw-rec-pill">Recommended</span>
                  </span>
                  <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>
                    {p.usersLoading
                      ? 'Loading users…'
                      : userN > 0
                        ? `All ${userN} users in your organization`
                        : 'All users in your organization'}
                  </span>
                </span>
              </RadioCard>
              <RadioCard
                className="is-horizontal"
                selected={!p.applyToAllUsers}
                onSelect={() => p.setApplyToAllUsers(false)}
                tabIndex={!p.applyToAllUsers ? 0 : -1}
                ariaLabel="Selected tags and users"
              >
                <RadioMark selected={!p.applyToAllUsers} />
                <span style={{ display: 'flex', flexDirection: 'column', gap: 3, minWidth: 0 }}>
                  <span style={{ fontSize: 14, fontWeight: 600 }}>Selected tags &amp; users</span>
                  <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>
                    e.g. tag “support-team” or individual users
                  </span>
                </span>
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
          </div>
        ) : null}

        {isAtlas ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <span style={{ fontSize: 13, fontWeight: 600, color: 'var(--gw-text-secondary)' }}>Work &amp; personal accounts</span>
              <span className="gw-beta-pill">Beta</span>
            </div>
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
                <span style={{ display: 'flex', flexDirection: 'column', gap: 3, minWidth: 0 }}>
                  <span style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 14, fontWeight: 600 }}>
                    All accounts
                    <span className="gw-rec-pill">Recommended</span>
                  </span>
                  <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>Work and personal sign-ins to AI tools</span>
                </span>
              </RadioCard>
              <RadioCard
                className="is-horizontal"
                selected={!!p.skipEnterpriseAccounts}
                onSelect={() => p.setSkipEnterpriseAccounts(true)}
                tabIndex={p.skipEnterpriseAccounts ? 0 : -1}
                ariaLabel="Personal accounts only"
              >
                <RadioMark selected={!!p.skipEnterpriseAccounts} />
                <span style={{ display: 'flex', flexDirection: 'column', gap: 3, minWidth: 0 }}>
                  <span style={{ fontSize: 14, fontWeight: 600 }}>Personal accounts only</span>
                  <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>Work accounts are excluded</span>
                </span>
              </RadioCard>
            </div>
            {p.skipEnterpriseAccounts ? (
              <Banner tone="info">
                Supported for chatgpt.com, claude.ai and grok.com through the Akto browser extension, and the ChatGPT app through Endpoint Shield.
              </Banner>
            ) : null}
          </div>
        ) : null}

        <div className="gw-inscope">
          <span style={{ fontSize: 12, color: 'var(--gw-muted)', width: '100%' }}>In scope right now</span>
          <span className="gw-inscope-chip"><strong>{inScopeAgents}</strong> agents</span>
          <span className="gw-inscope-chip"><strong>{inScopeMcp}</strong> MCP servers</span>
          <span className="gw-inscope-chip"><strong>{inScopeLlm}</strong> LLMs</span>
          {isAtlas ? <span className="gw-inscope-chip"><strong>{inScopeUsers}</strong> users</span> : null}
        </div>
      </section>

      <section className="gw-card is-compact" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
        <h3 style={{ margin: 0, fontSize: 15.5, fontWeight: 600 }}>When it triggers</h3>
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
                <span style={{ fontSize: 14, fontWeight: 600 }}>{opt.label}</span>
                <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>{meta.body}</span>
              </RadioCard>
            );
          })}
        </div>

        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          <span style={{ fontSize: 13, fontWeight: 600, color: 'var(--gw-text-secondary)' }}>Inspect</span>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(240px, 1fr))', gap: 10 }}>
            <RadioCard
              role="checkbox"
              className="is-horizontal"
              selected={!!p.applyOnRequest}
              onSelect={() => p.setApplyOnRequest(!p.applyOnRequest)}
              ariaLabel="Requests"
            >
              <CheckMark selected={!!p.applyOnRequest} />
              <span style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
                <span style={{ fontSize: 14, fontWeight: 600 }}>Requests</span>
                <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>
                  Check user prompts before the model sees them
                </span>
              </span>
            </RadioCard>
            <RadioCard
              role="checkbox"
              className="is-horizontal"
              selected={!!p.applyOnResponse}
              onSelect={() => p.setApplyOnResponse(!p.applyOnResponse)}
              ariaLabel="Responses"
            >
              <CheckMark selected={!!p.applyOnResponse} />
              <span style={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
                <span style={{ fontSize: 14, fontWeight: 600 }}>Responses</span>
                <span style={{ fontSize: 12.5, color: 'var(--gw-muted)' }}>
                  Check model output before users see it
                </span>
              </span>
            </RadioCard>
          </div>
          <div className="gw-info-note">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
              <circle cx="12" cy="12" r="9" />
              <path d="M12 11v6" />
              <path d="M12 7.5v.5" />
            </svg>
            Response inspection isn’t available for browser LLMs; those assets are checked on requests only.
          </div>
        </div>
      </section>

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
    </div>
  );
}
