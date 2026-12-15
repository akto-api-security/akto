import { Badge } from '@shopify/polaris';
import ToggleCard from '../components/ToggleCard';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { CUSTOM_GUARDRAILS_DESCRIPTIONS } from '../../guardrailDescriptions';
import { LlmPromptRuleEditor, RedactionRulesEditor, ExternalModelEditor, enableLlmRedactionWithSeed, } from '../../components/steps/CustomGuardrailsStep';
import SectionLayout from './SectionLayout';
export default function CustomGuardrailsSection({ onTryPrompt, enableLlmPrompt, setEnableLlmPrompt, llmRule, setLlmRule, llmCompliance, setLlmCompliance, enableLlmRedaction, setEnableLlmRedaction, redactionRules, setRedactionRules, enableExternalModel, setEnableExternalModel, url, setUrl, }) {
    const handleEnableLlmRedaction = enableLlmRedactionWithSeed(setEnableLlmRedaction, redactionRules, setRedactionRules);
    return (<SectionLayout kicker="Protections" title="Custom guardrails" description="Create custom guardrails using LLM prompts or external model endpoints." stepNumber={6}>
      <ToggleCard enabled={enableLlmPrompt} onToggle={setEnableLlmPrompt} title="LLM prompt based detection" description="Create a custom rule using a prompt that is evaluated against user inputs or model responses." titleAddon={(<ControlInfoIcon {...CUSTOM_GUARDRAILS_DESCRIPTIONS.llmPromptRule} onTryPrompt={onTryPrompt} onEnable={() => {
                setEnableLlmPrompt(true);
                if (!(llmRule || '').trim())
                    setLlmRule('Block requests for competitor pricing');
            }}/>)}>
        <LlmPromptRuleEditor llmRule={llmRule} setLlmRule={setLlmRule} llmCompliance={llmCompliance} setLlmCompliance={setLlmCompliance}/>
      </ToggleCard>

      <ToggleCard enabled={enableLlmRedaction} onToggle={handleEnableLlmRedaction} title="LLM based redaction" description="Describe what to mask in plain language. Matching text is replaced in place and the request is allowed through, instead of being blocked." titleAddon={(<>
            <ControlInfoIcon {...CUSTOM_GUARDRAILS_DESCRIPTIONS.llmRedactionRule} onTryPrompt={onTryPrompt}/>
            <Badge status="info">Beta</Badge>
          </>)}>
        <RedactionRulesEditor redactionRules={redactionRules} setRedactionRules={setRedactionRules}/>
      </ToggleCard>

      <ToggleCard enabled={enableExternalModel} onToggle={setEnableExternalModel} title="External model based evaluation" description="Configure an external model endpoint to evaluate content against custom criteria." titleAddon={(<ControlInfoIcon {...CUSTOM_GUARDRAILS_DESCRIPTIONS.externalModel} onTryPrompt={onTryPrompt}/>)}>
        <ExternalModelEditor url={url} setUrl={setUrl}/>
      </ToggleCard>
    </SectionLayout>);
}
