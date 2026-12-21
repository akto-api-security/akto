export const viewerPages = [
    { feature: 'TRACES_PAGE', label: 'Traces', path: '/dashboard/observe/llm-observability', entitlement: 'AGENT_TRAFFIC_LOGS' },
    { feature: 'GUARDRAIL_ACTIVITY_PAGE', label: 'Guardrails Activity', path: '/dashboard/guardrails/violations', entitlement: 'THREAT_DETECTION' },
]

export const selectedPagesOnly = (overrides) => viewerPages.some(({ feature }) => overrides?.[feature] === 'READ')
