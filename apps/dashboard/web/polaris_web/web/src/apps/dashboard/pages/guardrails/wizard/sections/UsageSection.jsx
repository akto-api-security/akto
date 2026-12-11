import ToggleCard from '../components/ToggleCard';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { USAGE_GUARDRAILS_DESCRIPTIONS } from '../../guardrailDescriptions';
import { TokenLimitField } from '../../components/steps/UsageGuardrailsStep';
import SectionLayout from './SectionLayout';
export default function UsageSection({ onTryPrompt, enableTokenLimit, setEnableTokenLimit, tokenLimitThreshold, setTokenLimitThreshold, }) {
    return (<SectionLayout kicker="Agent controls" title="Usage-based guardrails" description="Configure usage-based guardrails to control token limits and prevent abuse.">
      <ToggleCard enabled={enableTokenLimit} onToggle={setEnableTokenLimit} title="Token limit detection" description="Block or alert when a prompt exceeds the specified token count per message." titleAddon={(<ControlInfoIcon {...USAGE_GUARDRAILS_DESCRIPTIONS.tokenLimit} onTryPrompt={onTryPrompt}/>)}>
        <TokenLimitField tokenLimitThreshold={tokenLimitThreshold} setTokenLimitThreshold={setTokenLimitThreshold}/>
      </ToggleCard>
    </SectionLayout>);
}
