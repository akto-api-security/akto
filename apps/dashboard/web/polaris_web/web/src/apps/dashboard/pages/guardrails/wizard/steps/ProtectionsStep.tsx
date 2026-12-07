import { useState } from 'react';
import {
  Banner,
  Button,
  Checkbox,
  HorizontalStack,
  Tag,
  Text,
  TextField,
  VerticalStack,
} from '@shopify/polaris';
import { ArrowLeftMinor, ArrowRightMinor } from '@shopify/polaris-icons';
import ToggleCard from '../components/ToggleCard';
import SegmentedControl from '../components/SegmentedControl';
import SectionHeader from '../components/SectionHeader';
import { GENERAL_BLOCKS, GENERAL_BLOCK_GROUPS } from '../../generalBlocks';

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
    <VerticalStack gap="5">
      <SectionHeader
        kicker="Protections"
        title="Content & policy guardrails"
        description="Stop prompts and responses that hijack goals, poison context or wander into topics this assistant should not handle."
        stepNumber={2}
      />

      <ToggleCard
        enabled={enablePromptAttacks}
        onToggle={setEnablePromptAttacks}
        title="Prompt injection filter"
        description="Detects inputs that try to override system instructions, jailbreak role-play and encoded payloads."
        badge="ASI01"
        recommended
      >
        <HorizontalStack gap="4" blockAlign="center" wrap>
          <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Sensitivity</Text>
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
          <Text as="span" variant="bodySm" color="subdued">
            {SENSITIVITY_HELP[level] || SENSITIVITY_HELP.high}
          </Text>
        </HorizontalStack>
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
          <Banner status="warning">
            None of your {existingPolicyCount} existing policies cover ASI06 today. Turning this on closes that gap.
          </Banner>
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
        <VerticalStack gap="3">
          <HorizontalStack gap="2" wrap>
            {selectedBlocks.map((block) => (
              <Tag key={block.key} onRemove={() => toggleGeneralBlock(block.key, false)}>
                {block.label}
              </Tag>
            ))}
            {deniedTopics.map((topic, index) => (
              <Tag key={`custom-${topic.topic}-${index}`} onRemove={() => removeCustomTopic(index)}>
                {topic.topic}
              </Tag>
            ))}
          </HorizontalStack>

          <TextField
            label="Add a denied topic"
            labelHidden
            value={topicDraft}
            onChange={setTopicDraft}
            placeholder="+ Add a topic"
            autoComplete="off"
            maxLength={100}
            connectedRight={
              <Button onClick={addCustomTopic} disabled={!topicDraft.trim()}>
                Add
              </Button>
            }
          />

          {unselectedBlocks.length > 0 ? (
            <VerticalStack gap="2">
              {Object.values(GENERAL_BLOCK_GROUPS)
                .filter((group) => unselectedBlocks.some((b) => b.group === group))
                .map((group) => (
                  <HorizontalStack key={group} gap="2" wrap blockAlign="center">
                    <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">{group}:</Text>
                    {unselectedBlocks.filter((b) => b.group === group).map((block) => (
                      <Button
                        key={block.key}
                        size="slim"
                        onClick={() => toggleGeneralBlock(block.key, true)}
                      >
                        + {block.label}
                      </Button>
                    ))}
                  </HorizontalStack>
                ))}
            </VerticalStack>
          ) : null}
        </VerticalStack>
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
                <Text as="span" variant="bodyMd">{HARM_LABELS[key]}</Text>
                <Button
                  size="slim"
                  pressed={on}
                  onClick={() => cycleHarm(key)}
                  accessibilityLabel={`${HARM_LABELS[key]} threshold: ${on ? 'Block' : 'Off'}. Change`}
                >
                  {on ? 'Block' : 'Off'}
                </Button>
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
    </VerticalStack>
  );
}
