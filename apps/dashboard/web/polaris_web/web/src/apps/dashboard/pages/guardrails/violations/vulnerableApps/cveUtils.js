export const SEVERITY_ORDER = ["CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN"];

export const SEVERITY_LABELS = {
    CRITICAL: "Critical",
    HIGH: "High",
    MEDIUM: "Medium",
    LOW: "Low",
    UNKNOWN: "Unrated",
};

const RANK = { CRITICAL: 4, HIGH: 3, MEDIUM: 2, LOW: 1, UNKNOWN: 0 };

// OSV calls the middle level "MODERATE"; anything not on the scale is unrated.
export function normalizeSeverity(severity) {
    const key = String(severity || "").trim().toUpperCase();
    if (key === "MODERATE") return "MEDIUM";
    return RANK[key] !== undefined ? key : "UNKNOWN";
}

export function severityRank(severity) {
    return RANK[normalizeSeverity(severity)];
}

// NVD for CVE ids, GitHub for its advisories, OSV for the rest (PYSEC, RUSTSEC, OSV-...).
export function cveUrl(id) {
    const text = String(id || "").trim();
    if (/^CVE-\d{4}-\d{4,}$/i.test(text)) return `https://nvd.nist.gov/vuln/detail/${text.toUpperCase()}`;
    if (/^GHSA-/i.test(text)) return `https://github.com/advisories/${encodeURIComponent(text)}`;
    return `https://osv.dev/vulnerability/${encodeURIComponent(text)}`;
}

// Worst first, then by score, then by id, so a long list leads with what matters.
export function sortCves(cves) {
    return [...(cves || [])].sort((a, b) =>
        severityRank(b.severity) - severityRank(a.severity)
        || (Number(b.score) || 0) - (Number(a.score) || 0)
        || String(a.id).localeCompare(String(b.id)));
}

export function countBySeverity(cves) {
    const counts = { CRITICAL: 0, HIGH: 0, MEDIUM: 0, LOW: 0, UNKNOWN: 0 };
    (cves || []).forEach(cve => { counts[normalizeSeverity(cve.severity)] += 1; });
    return counts;
}

// "2 critical · 40 high" for the levels that have CVEs; the unrated ones are left out.
export function breakdownText(counts) {
    return SEVERITY_ORDER
        .filter(level => level !== "UNKNOWN" && counts?.[level] > 0)
        .map(level => `${counts[level]} ${SEVERITY_LABELS[level].toLowerCase()}`)
        .join(" · ");
}

// The CVEs a stored verdict lists, worst first. A verdict saved before severities were kept has ids only, and those show as unrated.
export function verdictCves(vuln) {
    if (!vuln?.misconfiguredApp) return [];
    const rated = Array.isArray(vuln.vulnerabilities) ? vuln.vulnerabilities : [];
    const known = new Set(rated.map(cve => cve.id));
    const unrated = (vuln.vulnIds || []).filter(id => !known.has(id)).map(id => ({ id }));
    return sortCves([...rated, ...unrated]);
}

export function worstSeverity(cves) {
    return (cves || []).reduce((worst, cve) => (severityRank(cve.severity) > severityRank(worst) ? normalizeSeverity(cve.severity) : worst), "UNKNOWN");
}

// The status of a vulnerable app as a whole: its worst CVE, and Medium when none of them is rated.
export function overallSeverity(cves) {
    const worst = worstSeverity(cves);
    return worst === "UNKNOWN" ? "MEDIUM" : worst;
}

// The overall status of an app row sent by the backend: its worst CVE, Medium when none is rated.
export function appOverallSeverity(app) {
    return overallSeverity(app?.cves?.length ? app.cves : [{ severity: app?.severity }]);
}
