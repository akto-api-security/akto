import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { RULE_OWASP_THREATS } from '../../components/owaspConfig';
import { SENSITIVE_INFO_DESCRIPTIONS } from '../../guardrailDescriptions';
import {
  PiiTypesEditor,
  RegexPatternsEditor,
} from '../../components/steps/SensitiveInfoStep';

interface SensitiveInfoSectionProps {
  onTryPrompt?: (text: string) => void;
  enablePiiTypes: boolean;
  setEnablePiiTypes: (v: boolean) => void;
  piiTypes: any[];
  setPiiTypes: (v: any[]) => void;
  enableRegexPatterns: boolean;
  setEnableRegexPatterns: (v: boolean) => void;
  regexPatterns: any[];
  setRegexPatterns: (v: any[]) => void;
  newRegexPattern: string;
  setNewRegexPattern: (v: string) => void;
  enableSecrets: boolean;
  setEnableSecrets: (v: boolean) => void;
}

const badgeIds = (threats?: Array<{ id: string }>) => (threats || []).map((t) => t.id);

export default function SensitiveInfoSection({
  onTryPrompt,
  enablePiiTypes,
  setEnablePiiTypes,
  piiTypes,
  setPiiTypes,
  enableRegexPatterns,
  setEnableRegexPatterns,
  regexPatterns,
  setRegexPatterns,
  newRegexPattern,
  setNewRegexPattern,
  enableSecrets,
  setEnableSecrets,
}: SensitiveInfoSectionProps) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader
        kicker="Protections"
        title="Sensitive information guardrails"
        description="Use these filters to handle any data related to privacy."
        stepNumber={4}
      />

      <ToggleCard
        enabled={enablePiiTypes}
        onToggle={setEnablePiiTypes}
        title="Personally Identifiable Information (PII) types"
        description="Specify the types of PII to be filtered and the desired guardrail mode."
        badge={badgeIds(RULE_OWASP_THREATS.pii)}
        titleAddon={<ControlInfoIcon {...SENSITIVE_INFO_DESCRIPTIONS.piiTypes} onTryPrompt={onTryPrompt} />}
      >
        <PiiTypesEditor piiTypes={piiTypes} setPiiTypes={setPiiTypes} />
      </ToggleCard>

      <ToggleCard
        enabled={enableRegexPatterns}
        onToggle={setEnableRegexPatterns}
        title="Regex patterns"
        description="Add up to 10 regex patterns to filter custom types of sensitive information for your specific use case."
        badge={badgeIds(RULE_OWASP_THREATS.regex)}
        titleAddon={<ControlInfoIcon {...SENSITIVE_INFO_DESCRIPTIONS.regexPatterns} onTryPrompt={onTryPrompt} />}
      >
        <RegexPatternsEditor
          regexPatterns={regexPatterns}
          setRegexPatterns={setRegexPatterns}
          newRegexPattern={newRegexPattern}
          setNewRegexPattern={setNewRegexPattern}
        />
      </ToggleCard>

      <ToggleCard
        enabled={enableSecrets}
        onToggle={setEnableSecrets}
        title="Secrets detection"
        description="Detect and block secrets, API keys, passwords, and other sensitive information in user inputs."
        badge={badgeIds(RULE_OWASP_THREATS.secrets)}
        titleAddon={(
          <ControlInfoIcon
            {...SENSITIVE_INFO_DESCRIPTIONS.secretsDetection}
            onTryPrompt={onTryPrompt}
            onEnable={() => setEnableSecrets(true)}
          />
        )}
      />
    </div>
  );
}
