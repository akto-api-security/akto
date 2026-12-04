import {
  AnomalyDetectionConfig,
  BlockedHostsConfig,
  CodeDetectionConfig,
  ContentPolicyConfig,
  CustomGuardrailsConfig,
  EnterpriseLicenseComplianceConfig,
  ExceptionsConfig,
  LanguageSafetyConfig,
  PolicyDetailsConfig,
  RogueAgentsConfig,
  SensitiveInfoConfig,
  ServerSettingsConfig,
  ToolsGuardrailsConfig,
  UsageGuardrailsConfig,
} from '../components/steps';

export type NavItemState = 'done' | 'current' | 'set' | 'todo' | 'error';

export interface NavItem {
  id: string;
  number: number;
  label: string;
  sub?: string;
  state: NavItemState;
  beta?: boolean;
}

export interface NavGroup {
  title: string;
  items: NavItem[];
}

const DISPLAY_TITLES: Record<number, string> = {
  [PolicyDetailsConfig.number]: 'Blueprint & details',
  [ContentPolicyConfig.number]: 'Content & policy',
  [LanguageSafetyConfig.number]: 'Language safety & abuse',
  [SensitiveInfoConfig.number]: 'Sensitive information',
  [CodeDetectionConfig.number]: 'Advanced code detection',
  [CustomGuardrailsConfig.number]: 'Custom guardrails',
  [ToolsGuardrailsConfig.number]: 'Tools guardrails',
  [RogueAgentsConfig.number]: 'Rogue agents',
  [UsageGuardrailsConfig.number]: 'Usage-based',
  [AnomalyDetectionConfig.number]: 'Anomaly detection',
  [EnterpriseLicenseComplianceConfig.number]: 'Enterprise license compliance',
  [BlockedHostsConfig.number]: 'Access restrictions',
  [ExceptionsConfig.number]: 'Exceptions',
  [ServerSettingsConfig.number]: 'Scope & review',
};

const GROUP_DEFS: Array<{ title: string; numbers: number[] }> = [
  { title: 'Setup', numbers: [PolicyDetailsConfig.number] },
  {
    title: 'Protections',
    numbers: [
      ContentPolicyConfig.number,
      LanguageSafetyConfig.number,
      SensitiveInfoConfig.number,
      CodeDetectionConfig.number,
      CustomGuardrailsConfig.number,
    ],
  },
  {
    title: 'Agent controls',
    numbers: [
      ToolsGuardrailsConfig.number,
      RogueAgentsConfig.number,
      UsageGuardrailsConfig.number,
      AnomalyDetectionConfig.number,
    ],
  },
  {
    title: 'Compliance',
    numbers: [
      EnterpriseLicenseComplianceConfig.number,
      BlockedHostsConfig.number,
      ExceptionsConfig.number,
    ],
  },
  { title: 'Deploy', numbers: [ServerSettingsConfig.number] },
];

function indicatorState(
  step: { number: number; isValid: boolean; summary: string | null },
  currentStep: number
): NavItemState {
  if (step.number === currentStep) return 'current';
  if (!step.isValid) return 'error';
  if (step.summary && step.summary !== 'Coming soon') return 'set';
  return 'todo';
}

export function buildNavGroups(
  steps: Array<{ number: number; title: string; summary: string | null; isValid: boolean; beta?: boolean }>,
  currentStep: number
): NavGroup[] {
  const byNumber = new Map(steps.map((s) => [s.number, s]));

  return GROUP_DEFS.map((group) => ({
    title: group.title,
    items: group.numbers
      .map((n) => byNumber.get(n))
      .filter(Boolean)
      .map((step) => ({
        id: String(step!.number),
        number: step!.number,
        label: DISPLAY_TITLES[step!.number] || step!.title,
        sub: step!.summary || undefined,
        state: indicatorState(step!, currentStep),
        beta: step!.beta,
      })),
  })).filter((g) => g.items.length > 0);
}

export function getProgress(steps: Array<{ summary: string | null; isValid: boolean }>) {
  const configured = steps.filter(
    (s) => s.isValid && s.summary && s.summary !== 'Coming soon'
  ).length;
  const total = steps.length || 1;
  const pct = Math.round((configured / total) * 100);
  return {
    label: `${configured} of ${total} configured`,
    pct,
    complete: configured === total && steps.every((s) => s.isValid),
  };
}
