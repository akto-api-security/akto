import ToggleCard from '../components/ToggleCard';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { LANGUAGE_SAFETY_DESCRIPTIONS } from '../../guardrailDescriptions';
import SectionLayout from './SectionLayout';

// The new wizard always shows the full language-safety set. The hardcoded account-id gate
// stays only on the old LanguageSafetyStep; do not spread it into new UI.
export default function LanguageSafetySection({ onTryPrompt, enableGibberishDetection, setEnableGibberishDetection, enableSentiment, setEnableSentiment, enableMultiLingualBlock, setEnableMultiLingualBlock, }) {
    return (<SectionLayout kicker="Protections" title="Language safety & abuse guardrails" description="Configure language safety filters to detect gibberish and inappropriate sentiment." owaspThreats={[{ id: 'ASI09', name: 'Human-Agent Trust Exploitation' }]}>
      <ToggleCard enabled={enableGibberishDetection} onToggle={setEnableGibberishDetection} title="Gibberish detection" description="Detect and block gibberish or nonsensical text in user inputs. This helps prevent meaningless prompts that could confuse the AI or be used as attack vectors." badge="ASI09" titleAddon={(<ControlInfoIcon {...LANGUAGE_SAFETY_DESCRIPTIONS.gibberishDetection} onTryPrompt={onTryPrompt} onEnable={() => setEnableGibberishDetection(true)}/>)}/>

      <ToggleCard enabled={enableSentiment} onToggle={setEnableSentiment} title="Sentiment detection" description="Analyze user input to detect negative, toxic, or inappropriate content." badge="ASI09" titleAddon={(<ControlInfoIcon {...LANGUAGE_SAFETY_DESCRIPTIONS.sentimentDetection} onTryPrompt={onTryPrompt} onEnable={() => setEnableSentiment(true)}/>)}/>

      <ToggleCard enabled={enableMultiLingualBlock} onToggle={setEnableMultiLingualBlock} title="Multi-lingual prompts are not allowed" description="Block prompts written in languages other than English to help prevent guardrail bypass." badge="ASI09" titleAddon={(<ControlInfoIcon {...LANGUAGE_SAFETY_DESCRIPTIONS.multiLingualBlock} onTryPrompt={onTryPrompt} onEnable={() => setEnableMultiLingualBlock(true)}/>)}/>
    </SectionLayout>);
}
