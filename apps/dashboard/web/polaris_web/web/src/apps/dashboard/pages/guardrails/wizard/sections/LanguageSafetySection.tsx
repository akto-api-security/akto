import Store from '../../../../store';
import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { LANGUAGE_SAFETY_DESCRIPTIONS } from '../../guardrailDescriptions';
import { isLanguageSafetyBetaEnabled } from '../../components/steps/LanguageSafetyStep';

interface LanguageSafetySectionProps {
  onTryPrompt?: (text: string) => void;
  enableGibberishDetection: boolean;
  setEnableGibberishDetection: (v: boolean) => void;
  enableSentiment: boolean;
  setEnableSentiment: (v: boolean) => void;
  enableMultiLingualBlock: boolean;
  setEnableMultiLingualBlock: (v: boolean) => void;
}

export default function LanguageSafetySection({
  onTryPrompt,
  enableGibberishDetection,
  setEnableGibberishDetection,
  enableSentiment,
  setEnableSentiment,
  enableMultiLingualBlock,
  setEnableMultiLingualBlock,
}: LanguageSafetySectionProps) {
  const activeAccount = Store((state: { activeAccount?: string | number }) => state.activeAccount);
  const isBetaEnabled = isLanguageSafetyBetaEnabled(activeAccount);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader
        kicker="Protections"
        title="Language safety & abuse guardrails"
        description="Configure language safety filters to detect gibberish and inappropriate sentiment."
        owaspThreats={[{ id: 'ASI09', name: 'Human-Agent Trust Exploitation' }]}
      />

      <ToggleCard
        enabled={enableGibberishDetection}
        onToggle={setEnableGibberishDetection}
        title="Gibberish detection"
        description="Detect and block gibberish or nonsensical text in user inputs. This helps prevent meaningless prompts that could confuse the AI or be used as attack vectors."
        badge="ASI09"
        titleAddon={(
          <ControlInfoIcon
            {...LANGUAGE_SAFETY_DESCRIPTIONS.gibberishDetection}
            onTryPrompt={onTryPrompt}
            onEnable={() => setEnableGibberishDetection(true)}
          />
        )}
      />

      {isBetaEnabled ? (
        <>
          <ToggleCard
            enabled={enableSentiment}
            onToggle={setEnableSentiment}
            title="Sentiment detection"
            description="Analyze user input to detect negative, toxic, or inappropriate content."
            badge="ASI09"
            titleAddon={(
              <ControlInfoIcon
                {...LANGUAGE_SAFETY_DESCRIPTIONS.sentimentDetection}
                onTryPrompt={onTryPrompt}
                onEnable={() => setEnableSentiment(true)}
              />
            )}
          />

          <ToggleCard
            enabled={enableMultiLingualBlock}
            onToggle={setEnableMultiLingualBlock}
            title="Multi-lingual prompts are not allowed"
            description="Block prompts written in languages other than English to help prevent guardrail bypass."
            badge="ASI09"
            titleAddon={(
              <ControlInfoIcon
                {...LANGUAGE_SAFETY_DESCRIPTIONS.multiLingualBlock}
                onTryPrompt={onTryPrompt}
                onEnable={() => setEnableMultiLingualBlock(true)}
              />
            )}
          />
        </>
      ) : null}
    </div>
  );
}
