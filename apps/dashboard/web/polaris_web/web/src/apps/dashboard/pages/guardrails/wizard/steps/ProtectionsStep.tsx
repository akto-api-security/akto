import { useState } from 'react';
import { Button, Checkbox, HorizontalStack } from '@shopify/polaris';
import { ArrowLeftMinor, ArrowRightMinor } from '@shopify/polaris-icons';
import ToggleCard from '../components/ToggleCard';
import SegmentedControl from '../components/SegmentedControl';
import { STEP_CONFIG } from '../../components/owaspConfig';
import { GENERAL_BLOCKS, GENERAL_BLOCK_GROUPS } from '../../generalBlocks';

const CONTENT_OWASP =
  STEP_CONFIG.find((s) => s.stepNumber === 2)?.owaspThreats ?? [];

const SENSITIVITY_HELP: Record<string, string> = {
  low: 'Fewer alerts; misses obfuscated attempts',
  medium: 'Balanced for most assistants',
  high: 'Catches obfuscated attempts; review weekly',
};

const HARM_KEYS = ['hate', 'violence', 'sexual', 'misconduct', 'insults'] as const;

const HARM_LABELS: Record<(typeof HARM_KEYS)[number], string> = {
  hate: 'Hate',
  violence: 'Violence',
  sexual: 'Sexual',
  misconduct: 'Misconduct',
  insults: 'Insults',
};

interface ProtectionsStepProps {
  onPrevious: () => void;
  onNext: () => void;
  onNextSection?: () => void;
  nextSectionLabel?: string;
  enablePromptAttacks: boolean;
  setEnablePromptAttacks: (v: boolean) => void;
  promptAttackLevel: string;
  setPromptAttackLevel: (v: string) => void;
  enableContextPoisoning: boolean;
  setEnableContextPoisoning: (v: boolean) => void;
  enableDeniedTopics: boolean;
  setEnableDeniedTopics: (v: boolean) => void;
  selectedDefaultBlockKeys: Set<string>;
  setSelectedDefaultBlockKeys: (v: Set<string> | ((prev: Set<string>) => Set<string>)) => void;
  deniedTopics: Array<{ topic: string; description?: string; samplePhrases?: string[] }>;
  setDeniedTopics: (v: Array<{ topic: string; description?: string; samplePhrases?: string[] }>) => void;
  enableHarmfulCategories: boolean;
  setEnableHarmfulCategories: (v: boolean) => void;
  harmfulCategoriesSettings: Record<string, string | boolean>;
  setHarmfulCategoriesSettings: (v: Record<string, string | boolean>) => void;
  existingPolicyCount?: number;
  existingCoverAsi06?: boolean;
}

export default function ProtectionsStep({
  onPrevious,
  onNext,
  onNextSection,
  nextSectionLabel = 'Language safety next',
  enablePromptAttacks,
  setEnablePromptAttacks,
  promptAttackLevel,
  setPromptAttackLevel,
  enableContextPoisoning,
  setEnableContextPoisoning,
  enableDeniedTopics,
  setEnableDeniedTopics,
  selectedDefaultBlockKeys,
  setSelectedDefaultBlockKeys,
  deniedTopics,
  setDeniedTopics,
  enableHarmfulCategories,
  setEnableHarmfulCategories,
  harmfulCategoriesSettings,
  setHarmfulCategoriesSettings,
  existingPolicyCount = 0,
  existingCoverAsi06 = false,
}: ProtectionsStepProps) {
  const [topicDraft, setTopicDraft] = useState('');
  const level = (promptAttackLevel || 'high').toLowerCase();

  const toggleGeneralBlock = (key: string, on: boolean) => {
    setSelectedDefaultBlockKeys((prev) => {
      const next = new Set(prev);
      if (on) next.add(key);
      else next.delete(key);
      return next;
    });
    if (!enableDeniedTopics && on) setEnableDeniedTopics(true);
  };

  const removeCustomTopic = (index: number) => {
    setDeniedTopics(deniedTopics.filter((_, i) => i !== index));
  };

  const addCustomTopic = () => {
    const topic = topicDraft.trim();
    if (!topic) return;
    if (deniedTopics.some((t) => (t.topic || '').toLowerCase() === topic.toLowerCase())) {
      setTopicDraft('');
      return;
    }
    setDeniedTopics([
      ...deniedTopics,
      { topic, description: topic, samplePhrases: [] },
    ]);
    setTopicDraft('');
    if (!enableDeniedTopics) setEnableDeniedTopics(true);
  };

  const cycleHarm = (key: string) => {
    const current = harmfulCategoriesSettings[key];
    const next = current === 'none' || !current ? 'HIGH' : 'none';
    setHarmfulCategoriesSettings({ ...harmfulCategoriesSettings, [key]: next });
    if (next !== 'none' && !enableHarmfulCategories) setEnableHarmfulCategories(true);
  };

  const selectedBlocks = GENERAL_BLOCKS.filter((b) => selectedDefaultBlockKeys.has(b.key));
  const unselectedBlocks = GENERAL_BLOCKS.filter((b) => !selectedDefaultBlockKeys.has(b.key));

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div className="gw-step-kicker">Protections</div>
        <h2 className="gw-step-title">Content &amp; policy guardrails</h2>
        <p className="gw-step-desc" style={{ margin: 0 }}>
          Stop prompts and responses that hijack goals, poison context or wander into topics this assistant should not handle.
        </p>
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
          {CONTENT_OWASP.map((t) => (
            <span key={t.id} className="gw-owasp-chip">
              OWASP {t.id} · {t.name}
            </span>
          ))}
        </div>
      </div>

      <ToggleCard
        enabled={enablePromptAttacks}
        onToggle={setEnablePromptAttacks}
        title="Prompt injection filter"
        description="Detects inputs that try to override system instructions, jailbreak role-play and encoded payloads."
        badge="ASI01"
        recommended
      >
        <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 16, paddingTop: 4 }}>
          <span style={{ fontSize: 12.5, fontWeight: 600, color: 'var(--gw-text-secondary)', width: 84 }}>Sensitivity</span>
          <div style={{ width: 300 }}>
            <SegmentedControl
              compact
              ariaLabel="Prompt injection filter sensitivity"
              value={level}
              onChange={setPromptAttackLevel}
              options={[
                { value: 'low', label: 'Low' },
                { value: 'medium', label: 'Medium' },
                { value: 'high', label: 'High' },
              ]}
            />
          </div>
          <span style={{ fontSize: 12, color: 'var(--gw-muted)' }}>{SENSITIVITY_HELP[level] || SENSITIVITY_HELP.high}</span>
        </div>
      </ToggleCard>

      <ToggleCard
        enabled={!!enableContextPoisoning}
        onToggle={setEnableContextPoisoning}
        title="Context poisoning detection"
        description="Screens retrieved documents, tool outputs and agent memory for planted instructions before they reach the model."
        badge="ASI06"
        recommended
      >
        {!existingCoverAsi06 && existingPolicyCount > 0 ? (
          <div className="gw-callout is-warning">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true" style={{ flex: 'none', marginTop: 1 }}>
              <circle cx="12" cy="12" r="9" />
              <path d="M12 8v5" />
              <path d="M12 16.5v.5" />
            </svg>
            <span>
              None of your {existingPolicyCount} existing policies cover ASI06 today. Turning this on closes that gap.
            </span>
          </div>
        ) : null}
      </ToggleCard>

      <ToggleCard
        enabled={enableDeniedTopics}
        onToggle={(on) => {
          setEnableDeniedTopics(on);
          if (!on) {
            setSelectedDefaultBlockKeys(new Set());
            setDeniedTopics([]);
          }
        }}
        title="Denied topics"
        description="Refuse requests or responses about topics this assistant must not discuss. Up to 30 topics."
        badge="ASI09"
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
            {selectedBlocks.map((block) => (
              <span key={block.key} className="gw-topic-chip">
                {block.label}
                <button
                  type="button"
                  aria-label={`Remove ${block.label}`}
                  onClick={() => toggleGeneralBlock(block.key, false)}
                >
                  <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.6" aria-hidden="true">
                    <path d="M6 6l12 12" />
                    <path d="M18 6 6 18" />
                  </svg>
                </button>
              </span>
            ))}
            {deniedTopics.map((topic, index) => (
              <span key={`custom-${topic.topic}-${index}`} className="gw-topic-chip">
                {topic.topic}
                <button
                  type="button"
                  aria-label={`Remove ${topic.topic}`}
                  onClick={() => removeCustomTopic(index)}
                >
                  <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.6" aria-hidden="true">
                    <path d="M6 6l12 12" />
                    <path d="M18 6 6 18" />
                  </svg>
                </button>
              </span>
            ))}
            <label className="gw-topic-add">
              <span className="gw-sr-only">Add a denied topic</span>
              <input
                type="text"
                placeholder="+ Add a topic"
                value={topicDraft}
                maxLength={100}
                onChange={(e) => setTopicDraft(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') {
                    e.preventDefault();
                    addCustomTopic();
                  }
                }}
              />
            </label>
          </div>

          {unselectedBlocks.length > 0 ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              {Object.values(GENERAL_BLOCK_GROUPS)
                .filter((group) => unselectedBlocks.some((b) => b.group === group))
                .map((group) => (
                  <div key={group} style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 8, fontSize: 12.5, color: 'var(--gw-muted)' }}>
                    <span style={{ fontWeight: 600, color: 'var(--gw-accent-deep)' }}>{group}:</span>
                    {unselectedBlocks.filter((b) => b.group === group).map((block) => (
                      <button
                        key={block.key}
                        type="button"
                        className="gw-suggest-chip"
                        onClick={() => toggleGeneralBlock(block.key, true)}
                      >
                        + {block.label}
                      </button>
                    ))}
                  </div>
                ))}
            </div>
          ) : null}
        </div>
      </ToggleCard>

      <ToggleCard
        enabled={enableHarmfulCategories}
        onToggle={(on) => {
          setEnableHarmfulCategories(on);
          if (on) {
            const next = { ...harmfulCategoriesSettings };
            HARM_KEYS.forEach((key) => {
              if (next[key] === 'none' || !next[key]) next[key] = 'HIGH';
            });
            setHarmfulCategoriesSettings(next);
          }
        }}
        title="Harmful categories"
        description="Block hateful, violent, sexual and misconduct content in prompts and responses. Click a threshold to change it."
        badge="Content safety"
      >
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 8 }}>
          {HARM_KEYS.map((key) => {
            const on = harmfulCategoriesSettings[key] !== 'none' && !!harmfulCategoriesSettings[key];
            return (
              <div key={key} className="gw-harm-row">
                <span style={{ fontSize: 13, fontWeight: 500 }}>{HARM_LABELS[key]}</span>
                <button
                  type="button"
                  className={`gw-threshold-btn ${on ? 'high' : 'off'}`}
                  aria-label={`${HARM_LABELS[key]} threshold: ${on ? 'Block' : 'Off'}. Change`}
                  onClick={() => cycleHarm(key)}
                >
                  {on ? 'Block' : 'Off'}
                </button>
              </div>
            );
          })}
        </div>
        <Checkbox
          label="Use the same harmful categories filters for responses"
          checked={!!harmfulCategoriesSettings.useForResponses}
          onChange={(checked) => setHarmfulCategoriesSettings({ ...harmfulCategoriesSettings, useForResponses: checked })}
        />
      </ToggleCard>

      <HorizontalStack align="space-between" blockAlign="center" wrap>
        <Button icon={ArrowLeftMinor} onClick={onPrevious}>Previous</Button>
        <HorizontalStack gap="2" wrap>
          {onNextSection ? (
            <Button onClick={onNextSection}>{nextSectionLabel}</Button>
          ) : null}
          <Button primary icon={ArrowRightMinor} onClick={onNext}>
            Next: Scope &amp; review
          </Button>
        </HorizontalStack>
      </HorizontalStack>
    </div>
  );
}
