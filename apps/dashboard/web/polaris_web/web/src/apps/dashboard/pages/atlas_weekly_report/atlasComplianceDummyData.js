// Placeholder compliance coverage for the Atlas weekly report UI.
// Real data later replaces only the import in atlasWeeklyReportData.js.
// Framework and clause names come from ComplianceSubClauseCatalog.

export const ATLAS_COMPLIANCE_SERIES = [
    { key: 'guardrail', label: 'Guardrails', coveredKey: 'covered', lastKey: 'lastCovered' },
]

export const ATLAS_COMPLIANCE_DUMMY = {
    frameworks: [
        { framework: 'SOC 2', covered: 5, lastCovered: 4, totalClauses: 6 },
        { framework: 'GDPR', covered: 6, lastCovered: 5, totalClauses: 8 },
        { framework: 'HIPAA', covered: 5, lastCovered: 6, totalClauses: 7 },
        { framework: 'ISO 27001', covered: 4, lastCovered: 4, totalClauses: 7 },
        { framework: 'EU AI Act', covered: 4, lastCovered: 3, totalClauses: 7 },
        { framework: 'PCI DSS', covered: 3, lastCovered: 3, totalClauses: 8 },
    ],
    violated: [
        { framework: 'GDPR', clause: 'Article 9 - Special categories of personal data', violations: 46, blocked: 31 },
        { framework: 'HIPAA', clause: '164.312 - Technical safeguards', violations: 38, blocked: 22 },
        { framework: 'SOC 2', clause: 'CC7.2 - Anomaly and security event detection', violations: 29, blocked: 18 },
        { framework: 'PCI DSS', clause: 'Requirement 3 - Protect stored account data', violations: 21, blocked: 14 },
        { framework: 'ISO 27001', clause: 'A.8.12 - Data leakage prevention', violations: 17, blocked: 11 },
    ],
    uncovered: [
        'Article 17', 'Req. 11', 'A.8.24', 'Article 52', '164.310', 'Req. 1', 'Article 15',
    ],
}
