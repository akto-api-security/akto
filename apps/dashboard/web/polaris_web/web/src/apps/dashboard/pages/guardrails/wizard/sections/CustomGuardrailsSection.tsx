import { Badge } from '@shopify/polaris';
import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { CUSTOM_GUARDRAILS_DESCRIPTIONS } from '../../guardrailDescriptions';
import {
  LlmPromptRuleEditor,
  RedactionRulesEditor,
  ExternalModelEditor,
  enableLlmRedactionWithSeed,
} from '../../components/steps/CustomGuardrailsStep';

interface CustomGuardrailsSectionProps {
  onTryPrompt?: (text: string) => void;
  enableLlmPrompt: boolean;
  setEnableLlmPrompt: (v: boolean) => void;
  llmRule: string;
  setLlmRule: (v: string) => void;
  llmCompliance: Record<string, unknown>;
  setLlmCompliance: (v: Record<string, unknown>) => void;
  enableLlmRedaction: boolean;
  setEnableLlmRedaction: (v: boolean) => void;
  redactionRules: any[];
  setRedactionRules: (v: any[] | ((prev: any[]) => any[])) => void;
  enableExternalModel: boolean;
  setEnableExternalModel: (v: boolean) => void;
  url: string;
  setUrl: (v: string) => void;
}

export default function CustomGuardrailsSection({
  onTryPrompt,
  enableLlmPrompt,
  setEnableLlmPrompt,
  llmRule,
  setLlmRule,
  setLlmCompliance,
  enableLlmRedaction,
  setEnableLlmRedaction,
  redactionRules,
  setRedactionRules,
  enableExternalModel,
  setEnableExternalModel,
  url,
  setUrl,
}: CustomGuardrailsSectionProps) {
  const handleEnableLlmRedaction = enableLlmRedactionWithSeed(
    setEnableLlmRedaction,
    redactionRules,
    setRedactionRules
  );

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader
        kicker="Protections"
        title="Custom guardrails"
        description="Create custom guardrails using LLM prompts or external model endpoints."
        stepNumber={6}
      />

      <ToggleCard
        enabled={enableLlmPrompt}
        onToggle={setEnableLlmPrompt}
        title="LLM prompt based detection"
        description="Create a custom rule using a prompt that is evaluated against user inputs or model responses."
        titleAddon={(
          <ControlInfoIcon
            {...CUSTOM_GUARDRAILS_DESCRIPTIONS.llmPromptRule}
            onTryPrompt={onTryPrompt}
            onEnable={() => {
              setEnableLlmPrompt(true);
              if (!(llmRule || '').trim()) setLlmRule('Block requests for competitor pricing');
            }}
          />
        )}
      >
        <LlmPromptRuleEditor
          llmRule={llmRule}
          setLlmRule={setLlmRule}
          setLlmCompliance={setLlmCompliance}
        />
      </ToggleCard>

      <ToggleCard
        enabled={enableLlmRedaction}
        onToggle={handleEnableLlmRedaction}
        title="LLM based redaction"
        description="Describe what to mask in plain language. Matching text is replaced in place and the request is allowed through, instead of being blocked."
        titleAddon={(
          <>
            <ControlInfoIcon
              {...CUSTOM_GUARDRAILS_DESCRIPTIONS.llmRedactionRule}
              onTryPrompt={onTryPrompt}
            />
            <Badge status="info">Beta</Badge>
          </>
        )}
      >
        <RedactionRulesEditor
          redactionRules={redactionRules}
          setRedactionRules={setRedactionRules}
        />
      </ToggleCard>

      <ToggleCard
        enabled={enableExternalModel}
        onToggle={setEnableExternalModel}
        title="External model based evaluation"
        description="Configure an external model endpoint to evaluate content against custom criteria."
        titleAddon={(
          <ControlInfoIcon
            {...CUSTOM_GUARDRAILS_DESCRIPTIONS.externalModel}
            onTryPrompt={onTryPrompt}
          />
        )}
      >
        <ExternalModelEditor url={url} setUrl={setUrl} />
      </ToggleCard>
    </div>
  );
}
