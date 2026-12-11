// `owasp` lists the OWASP agentic ids each protection maps to (see RULE_OWASP_THREATS in
// components/owaspConfig.js). Keep `protections` in step with applyBlueprint() in
// components/useGuardrailPolicyForm.jsx: the card's tags are computed from it.
export const BLUEPRINTS = [
    {
        id: 'chat',
        initial: 'C',
        title: 'Customer-facing chatbot',
        body: 'Turns on prompt injection (High), context poisoning, denied topics and harmful categories.',
        color: '#6B2BE8',
        recommended: true,
        protections: [
            { owasp: ['ASI01'] },
            { owasp: ['ASI06'] },
            { owasp: ['ASI09'] },
            { owasp: ['ASI09'] },
        ],
    },
    {
        id: 'code',
        initial: 'D',
        title: 'Coding agent & IDE',
        body: 'Turns on prompt injection (Medium), code filter, ban code and secrets detection.',
        color: '#0F766E',
        protections: [
            { owasp: ['ASI01'] },
            { owasp: ['ASI05'] },
            { owasp: ['ASI05'] },
            { owasp: ['ASI03'] },
        ],
    },
    {
        id: 'blank',
        initial: '+',
        title: 'Start from scratch',
        body: 'Leaves every protection off. Configure each section yourself.',
        color: '#5C5869',
        protections: [],
    },
];
export const DEFAULT_BLOCKED_MESSAGE = "Sorry, the model cannot answer this question. This has been blocked by {policy_name}.";
export const SEVERITY_HELP = {
    LOW: 'Lowest priority label for this policy.',
    MEDIUM: 'Standard priority label for this policy.',
    HIGH: 'High priority label for this policy.',
    CRITICAL: 'Highest priority label for this policy.',
};

export function blueprintTags(blueprint) {
    const protections = blueprint.protections || [];
    if (protections.length === 0) return ['Empty'];
    const ids = [...new Set(protections.flatMap((p) => p.owasp))].sort();
    return [...ids, `${protections.length} protection${protections.length === 1 ? '' : 's'}`];
}
