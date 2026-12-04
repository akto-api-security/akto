import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { RULE_OWASP_THREATS } from '../../components/owaspConfig';
import { CODE_DETECTION_DESCRIPTIONS } from '../../guardrailDescriptions';

interface CodeDetectionSectionProps {
  onTryPrompt?: (text: string) => void;
  enableCodeFilter: boolean;
  setEnableCodeFilter: (v: boolean) => void;
  enableBanCode: boolean;
  setEnableBanCode: (v: boolean) => void;
}

const badgeIds = (threats?: Array<{ id: string }>) => (threats || []).map((t) => t.id);

export default function CodeDetectionSection({
  onTryPrompt,
  enableCodeFilter,
  setEnableCodeFilter,
  enableBanCode,
  setEnableBanCode,
}: CodeDetectionSectionProps) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader
        kicker="Protections"
        title="Advanced code detection filters"
        description="Configure code detection filters to detect and block programming code and code injection attempts in user inputs."
        stepNumber={5}
      />

      <ToggleCard
        enabled={enableCodeFilter}
        onToggle={setEnableCodeFilter}
        title="Code detection filter"
        description="Enable language-specific code detection that identifies and blocks code in specific programming languages (Python, Java, JavaScript, etc.). Provides granular control over which programming languages to allow or block."
        badge={badgeIds(RULE_OWASP_THREATS.codeFilter)}
        titleAddon={(
          <ControlInfoIcon
            {...CODE_DETECTION_DESCRIPTIONS.codeFilter}
            onTryPrompt={onTryPrompt}
            onEnable={() => setEnableCodeFilter(true)}
          />
        )}
      />

      <ToggleCard
        enabled={enableBanCode}
        onToggle={setEnableBanCode}
        title="Ban code detection"
        description="Enable binary code detection that blocks all code regardless of programming language. This is a simple, strict filter that treats any code as a violation without language-specific filtering."
        badge={badgeIds(RULE_OWASP_THREATS.banCode)}
        titleAddon={(
          <ControlInfoIcon
            {...CODE_DETECTION_DESCRIPTIONS.banCode}
            onTryPrompt={onTryPrompt}
            onEnable={() => setEnableBanCode(true)}
          />
        )}
      />
    </div>
  );
}
