import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { USAGE_GUARDRAILS_DESCRIPTIONS } from '../../guardrailDescriptions';
import { TokenLimitField } from '../../components/steps/UsageGuardrailsStep';
export default function UsageSection({ onTryPrompt, enableTokenLimit, setEnableTokenLimit, tokenLimitThreshold, setTokenLimitThreshold, }) {
    return (<div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader kicker="Agent controls" title="Usage-based guardrails" description="Configure usage-based guardrails to control token limits and prevent abuse."/>

      <ToggleCard enabled={enableTokenLimit} onToggle={setEnableTokenLimit} title="Token limit detection" description="Block or alert when a prompt exceeds the specified token count per message." titleAddon={(<ControlInfoIcon {...USAGE_GUARDRAILS_DESCRIPTIONS.tokenLimit} onTryPrompt={onTryPrompt}/>)}>
        <TokenLimitField tokenLimitThreshold={tokenLimitThreshold} setTokenLimitThreshold={setTokenLimitThreshold}/>
      </ToggleCard>
    </div>);
}
