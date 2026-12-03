import type { ReactNode } from 'react';
import {
  LanguageSafetyConfig,
  SensitiveInfoConfig,
  CodeDetectionConfig,
  CustomGuardrailsConfig,
  RogueAgentsConfig,
  UsageGuardrailsConfig,
  AnomalyDetectionConfig,
  EnterpriseLicenseComplianceConfig,
} from '../../components/steps';
import LanguageSafetySection from './LanguageSafetySection';
import SensitiveInfoSection from './SensitiveInfoSection';
import CodeDetectionSection from './CodeDetectionSection';
import CustomGuardrailsSection from './CustomGuardrailsSection';
import RogueAgentsSection from './RogueAgentsSection';
import UsageSection from './UsageSection';
import AnomalySection from './AnomalySection';
import EnterpriseComplianceSection from './EnterpriseComplianceSection';

/** Steps that have a toggle-card section. Everything else falls back to the old step. */
export const NEW_SECTION_STEP_NUMBERS = new Set([
  LanguageSafetyConfig.number,
  SensitiveInfoConfig.number,
  CodeDetectionConfig.number,
  CustomGuardrailsConfig.number,
  RogueAgentsConfig.number,
  UsageGuardrailsConfig.number,
  AnomalyDetectionConfig.number,
  EnterpriseLicenseComplianceConfig.number,
]);

export function hasNewSection(stepNumber: number): boolean {
  return NEW_SECTION_STEP_NUMBERS.has(stepNumber);
}

/**
 * Renders the toggle-card version of a checklist section.
 * Returns null when the step has no new layout (caller should fall back to renderExistingStep).
 */
export function renderSection(stepNumber: number, form: any): ReactNode {
  switch (stepNumber) {
    case LanguageSafetyConfig.number:
      return (
        <LanguageSafetySection
          onTryPrompt={form.handleSamplePayloadClick}
          enableGibberishDetection={form.enableGibberishDetection}
          setEnableGibberishDetection={form.setEnableGibberishDetection}
          enableSentiment={form.enableSentiment}
          setEnableSentiment={form.setEnableSentiment}
          enableMultiLingualBlock={form.enableMultiLingualBlock}
          setEnableMultiLingualBlock={form.setEnableMultiLingualBlock}
        />
      );
    case SensitiveInfoConfig.number:
      return (
        <SensitiveInfoSection
          onTryPrompt={form.handleSamplePayloadClick}
          enablePiiTypes={form.enablePiiTypes}
          setEnablePiiTypes={form.setEnablePiiTypes}
          piiTypes={form.piiTypes}
          setPiiTypes={form.setPiiTypes}
          enableRegexPatterns={form.enableRegexPatterns}
          setEnableRegexPatterns={form.setEnableRegexPatterns}
          regexPatterns={form.regexPatterns}
          setRegexPatterns={form.setRegexPatterns}
          newRegexPattern={form.newRegexPattern}
          setNewRegexPattern={form.setNewRegexPattern}
          enableSecrets={form.enableSecrets}
          setEnableSecrets={form.setEnableSecrets}
        />
      );
    case CodeDetectionConfig.number:
      return (
        <CodeDetectionSection
          onTryPrompt={form.handleSamplePayloadClick}
          enableCodeFilter={form.enableCodeFilter}
          setEnableCodeFilter={form.setEnableCodeFilter}
          enableBanCode={form.enableBanCode}
          setEnableBanCode={form.setEnableBanCode}
        />
      );
    case CustomGuardrailsConfig.number:
      return (
        <CustomGuardrailsSection
          onTryPrompt={form.handleSamplePayloadClick}
          enableLlmPrompt={form.enableLlmPrompt}
          setEnableLlmPrompt={form.setEnableLlmPrompt}
          llmRule={form.llmPrompt}
          setLlmRule={form.setLlmPrompt}
          llmCompliance={form.llmCompliance}
          setLlmCompliance={form.setLlmCompliance}
          enableLlmRedaction={form.enableLlmRedaction}
          setEnableLlmRedaction={form.setEnableLlmRedaction}
          redactionRules={form.redactionRules}
          setRedactionRules={form.setRedactionRules}
          enableExternalModel={form.enableExternalModel}
          setEnableExternalModel={form.setEnableExternalModel}
          url={form.url}
          setUrl={form.setUrl}
        />
      );
    case RogueAgentsConfig.number:
      return (
        <RogueAgentsSection
          selectedTemplateIds={form.selectedTemplateIds}
          onToggleTemplate={form.togglePredefinedTemplate}
          presetPrompts={form.presetPrompts}
          onChangePresetPrompt={form.changePresetPrompt}
        />
      );
    case UsageGuardrailsConfig.number:
      return (
        <UsageSection
          onTryPrompt={form.handleSamplePayloadClick}
          enableTokenLimit={form.enableTokenLimit}
          setEnableTokenLimit={form.setEnableTokenLimit}
          tokenLimitThreshold={form.tokenLimitThreshold}
          setTokenLimitThreshold={form.setTokenLimitThreshold}
        />
      );
    case AnomalyDetectionConfig.number:
      return (
        <AnomalySection
          enableAnomalyDetection={form.enableAnomalyDetection}
          setEnableAnomalyDetection={form.setEnableAnomalyDetection}
          anomalyToolCallLimit={form.anomalyToolCallLimit}
          setAnomalyToolCallLimit={form.setAnomalyToolCallLimit}
          anomalyErrorLimit={form.anomalyErrorLimit}
          setAnomalyErrorLimit={form.setAnomalyErrorLimit}
        />
      );
    case EnterpriseLicenseComplianceConfig.number:
      return (
        <EnterpriseComplianceSection
          onTryPrompt={form.handleSamplePayloadClick}
          enterpriseLicenseComplianceCategories={form.enterpriseLicenseComplianceCategories}
          setEnterpriseLicenseComplianceCategories={form.setEnterpriseLicenseComplianceCategories}
        />
      );
    default:
      return null;
  }
}
