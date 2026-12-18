// Placeholder compliance coverage for the Argus weekly report UI.
// Real data later replaces only the import in argusWeeklyReportData.js.
// Framework and clause names come from ComplianceSubClauseCatalog.
// covered / lastCovered are combined (a clause counts if red teaming or guardrails covered it).

export const ARGUS_COMPLIANCE_SERIES = [
    { key: 'redTeam', label: 'Red teaming', coveredKey: 'redTeamCovered', lastKey: 'lastRedTeamCovered' },
    { key: 'guardrail', label: 'Guardrails', coveredKey: 'guardrailCovered', lastKey: 'lastGuardrailCovered' },
]

export const ARGUS_COMPLIANCE_SNAPSHOT = [
    { key: 'combined', label: 'Combined coverage', coveredKey: 'covered', lastKey: 'lastCovered' },
]

export const ARGUS_COMPLIANCE_DUMMY = {
    frameworks: [
        { framework: 'OWASP LLM', totalClauses: 10, covered: 9, lastCovered: 8, redTeamCovered: 8, lastRedTeamCovered: 7, guardrailCovered: 6, lastGuardrailCovered: 6 },
        { framework: 'OWASP Agentic Top 10', totalClauses: 10, covered: 7, lastCovered: 6, redTeamCovered: 6, lastRedTeamCovered: 5, guardrailCovered: 4, lastGuardrailCovered: 4 },
        { framework: 'MITRE ATLAS', totalClauses: 11, covered: 6, lastCovered: 5, redTeamCovered: 5, lastRedTeamCovered: 5, guardrailCovered: 3, lastGuardrailCovered: 2 },
        { framework: 'NIST AI Risk Management Framework', totalClauses: 4, covered: 3, lastCovered: 2, redTeamCovered: 3, lastRedTeamCovered: 2, guardrailCovered: 2, lastGuardrailCovered: 2 },
        { framework: 'EU AI Act', totalClauses: 7, covered: 4, lastCovered: 3, redTeamCovered: 3, lastRedTeamCovered: 3, guardrailCovered: 2, lastGuardrailCovered: 1 },
        { framework: 'ISO 27001', totalClauses: 7, covered: 4, lastCovered: 4, redTeamCovered: 2, lastRedTeamCovered: 2, guardrailCovered: 4, lastGuardrailCovered: 4 },
    ],
    failing: [
        { framework: 'OWASP LLM', clause: 'LLM01 - Prompt Injection', openIssues: 9, severity: 'CRITICAL' },
        { framework: 'OWASP Agentic Top 10', clause: 'Agentic01 - Agent Goal Manipulation', openIssues: 6, severity: 'HIGH' },
        { framework: 'MITRE ATLAS', clause: 'Initial Access', openIssues: 4, severity: 'HIGH' },
        { framework: 'OWASP LLM', clause: 'LLM06 - Excessive Agency', openIssues: 3, severity: 'MEDIUM' },
        { framework: 'NIST AI Risk Management Framework', clause: 'MEASURE - AI risk analysis and tracking', openIssues: 2, severity: 'MEDIUM' },
    ],
    uncovered: ['LLM08', 'LLM10', 'Agentic05', 'Agentic08', 'Collection', 'Exfiltration', 'Article 52'],
}
