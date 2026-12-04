import { Badge } from '@shopify/polaris';
import ToggleCard from '../components/ToggleCard';
import SectionHeader from '../components/SectionHeader';
import ControlInfoIcon from '../../components/ControlInfoIcon';
import { ENTERPRISE_LICENSE_COMPLIANCE_CATEGORIES } from '../../components/enterpriseLicenseComplianceCatalog';
import { ENTERPRISE_CATEGORY_EXAMPLES } from '../../guardrailDescriptions';

interface EnterpriseComplianceSectionProps {
  onTryPrompt?: (text: string) => void;
  enterpriseLicenseComplianceCategories?: string[];
  setEnterpriseLicenseComplianceCategories: (v: string[]) => void;
}

export default function EnterpriseComplianceSection({
  onTryPrompt,
  enterpriseLicenseComplianceCategories = [],
  setEnterpriseLicenseComplianceCategories,
}: EnterpriseComplianceSectionProps) {
  const toggle = (key: string, checked: boolean) => {
    if (checked) {
      setEnterpriseLicenseComplianceCategories([...enterpriseLicenseComplianceCategories, key]);
    } else {
      setEnterpriseLicenseComplianceCategories(
        enterpriseLicenseComplianceCategories.filter((k) => k !== key)
      );
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <SectionHeader
        kicker="Compliance"
        title="Enterprise license compliance guardrails"
        description="Block prompts and responses that would breach your LLM provider's acceptable-use policy, keeping your usage compliant so your enterprise license isn't put at risk."
      />

      {ENTERPRISE_LICENSE_COMPLIANCE_CATEGORIES.map((c) => {
        const enabled = enterpriseLicenseComplianceCategories.includes(c.key);
        return (
          <ToggleCard
            key={c.key}
            enabled={enabled}
            onToggle={(on) => toggle(c.key, on)}
            title={c.label}
            description={c.helpText}
            titleAddon={(
              <>
                {c.beta ? <Badge status="info">Beta</Badge> : null}
                <ControlInfoIcon
                  description={c.helpText}
                  examples={ENTERPRISE_CATEGORY_EXAMPLES[c.key]}
                  onTryPrompt={onTryPrompt}
                  onEnable={() => {
                    if (!enterpriseLicenseComplianceCategories.includes(c.key)) toggle(c.key, true);
                  }}
                />
              </>
            )}
          />
        );
      })}
    </div>
  );
}
