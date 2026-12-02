export type BlueprintId = 'chat' | 'code' | 'blank';

export interface BlueprintDef {
  id: BlueprintId;
  initial: string;
  title: string;
  body: string;
  color: string;
  recommended?: boolean;
}

export const BLUEPRINTS: BlueprintDef[] = [
  {
    id: 'chat',
    initial: 'C',
    title: 'Customer-facing chatbot',
    body: 'Turns on prompt injection (High), context poisoning, denied topics and harmful categories.',
    color: '#6B2BE8',
    recommended: true,
  },
  {
    id: 'code',
    initial: 'D',
    title: 'Coding agent & IDE',
    body: 'Turns on prompt injection (Medium), code filter, ban code and secrets detection.',
    color: '#0F766E',
  },
  {
    id: 'blank',
    initial: '+',
    title: 'Start from scratch',
    body: 'Leaves every protection off. Configure each section yourself.',
    color: '#5C5869',
  },
];

export const DEFAULT_BLOCKED_MESSAGE =
  "Sorry, the model cannot answer this question. This has been blocked by {policy_name}.";

export const SEVERITY_HELP: Record<string, string> = {
  LOW: 'Logged for review; no paging.',
  MEDIUM: 'Shown on dashboards and in the daily digest.',
  HIGH: 'Pages on-call through your alert integrations.',
};
