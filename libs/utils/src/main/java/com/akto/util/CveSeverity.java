package com.akto.util;

import com.akto.dto.monitoring.CveFinding;
import com.akto.dto.monitoring.InstalledAppVulnerability;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Severity of a CVE as NVD and OSV rate it, on one scale: CRITICAL, HIGH, MEDIUM, LOW, UNKNOWN. */
public final class CveSeverity {

    public static final String CRITICAL = "CRITICAL";
    public static final String HIGH = "HIGH";
    public static final String MEDIUM = "MEDIUM";
    public static final String LOW = "LOW";
    public static final String UNKNOWN = "UNKNOWN";

    public static final List<String> LEVELS = Arrays.asList(CRITICAL, HIGH, MEDIUM, LOW, UNKNOWN);

    // NVD metric families, newest first: the first one a CVE has is the one that is used
    private static final String[] NVD_METRIC_KEYS = {"cvssMetricV40", "cvssMetricV31", "cvssMetricV30", "cvssMetricV2"};
    private static final Pattern CVE_ID = Pattern.compile("^CVE-\\d{4}-\\d{4,}$");

    private CveSeverity() {}

    /** 4 for CRITICAL down to 1 for LOW, 0 for UNKNOWN, so findings sort by how bad they are. */
    public static int rank(String severity) {
        if (CRITICAL.equals(severity)) return 4;
        if (HIGH.equals(severity)) return 3;
        if (MEDIUM.equals(severity)) return 2;
        if (LOW.equals(severity)) return 1;
        return 0;
    }

    /** Words the sources use for a level, on this scale; null or anything else is UNKNOWN. OSV's "MODERATE" is MEDIUM. */
    public static String normalize(Object raw) {
        if (raw == null) return UNKNOWN;
        String text = raw.toString().trim().toUpperCase(Locale.ROOT);
        if (CRITICAL.equals(text) || HIGH.equals(text) || LOW.equals(text) || MEDIUM.equals(text)) return text;
        return "MODERATE".equals(text) ? MEDIUM : UNKNOWN;
    }

    /** The CVSS v3 bands: 9.0 and up is CRITICAL, 7.0 HIGH, 4.0 MEDIUM, above 0 LOW. */
    public static String fromScore(double score) {
        if (score >= 9.0) return CRITICAL;
        if (score >= 7.0) return HIGH;
        if (score >= 4.0) return MEDIUM;
        return score > 0 ? LOW : UNKNOWN;
    }

    /** The worst severity among the findings; UNKNOWN when the list is empty or none is rated. */
    public static String worst(List<CveFinding> findings) {
        String worst = UNKNOWN;
        if (findings == null) return worst;
        for (CveFinding finding : findings) {
            if (rank(finding.getSeverity()) > rank(worst)) worst = finding.getSeverity();
        }
        return worst;
    }

    /** Worst first, then by score, then by id, so a long list leads with what matters. */
    public static final Comparator<CveFinding> WORST_FIRST = Comparator
            .comparingInt((CveFinding f) -> rank(f.getSeverity())).reversed()
            .thenComparing(Comparator.comparingDouble(CveFinding::getScore).reversed())
            .thenComparing(CveFinding::getId);

    /** The finding for one NVD CVE object ({"id": ..., "metrics": {...}}): the first metric family it has, its Primary rating when there are several. */
    @SuppressWarnings("unchecked")
    public static CveFinding fromNvdCve(Map<String, Object> cve) {
        String id = String.valueOf(cve.get("id"));
        Object metrics = cve.get("metrics");
        if (metrics instanceof Map) {
            for (String family : NVD_METRIC_KEYS) {
                Object list = ((Map<String, Object>) metrics).get(family);
                if (!(list instanceof List) || ((List<Object>) list).isEmpty()) continue;
                Map<String, Object> metric = primary((List<Object>) list);
                if (metric == null) continue;
                Object data = metric.get("cvssData");
                double score = data instanceof Map && ((Map<String, Object>) data).get("baseScore") instanceof Number
                        ? ((Number) ((Map<String, Object>) data).get("baseScore")).doubleValue() : 0;
                // v2 carries baseSeverity on the metric, v3 and v4 inside cvssData
                String severity = normalize(metric.get("baseSeverity"));
                if (UNKNOWN.equals(severity) && data instanceof Map) severity = normalize(((Map<String, Object>) data).get("baseSeverity"));
                if (UNKNOWN.equals(severity)) severity = fromScore(score);
                return new CveFinding(id, severity, score);
            }
        }
        return new CveFinding(id, UNKNOWN, 0);
    }

    /**
     * The finding for one OSV advisory: GitHub advisories carry their level in database_specific.severity, the rest carry none.
     * It is filed under its CVE id when it has one, so the same vulnerability that NVD also lists is counted once.
     */
    @SuppressWarnings("unchecked")
    public static CveFinding fromOsvVuln(Map<String, Object> vuln) {
        String id = String.valueOf(vuln.get("id"));
        if (vuln.get("aliases") instanceof List) {
            for (Object alias : (List<Object>) vuln.get("aliases")) {
                if (alias != null && CVE_ID.matcher(alias.toString()).matches()) {
                    id = alias.toString();
                    break;
                }
            }
        }
        Object specific = vuln.get("database_specific");
        String severity = specific instanceof Map ? normalize(((Map<String, Object>) specific).get("severity")) : UNKNOWN;
        return new CveFinding(id, severity, 0);
    }

    /** One finding per id: the better rated one when both sources know the id, and on equal ratings the one with the higher CVSS score; worst first. */
    public static List<CveFinding> merge(List<CveFinding> first, List<CveFinding> second) {
        Map<String, CveFinding> byId = new LinkedHashMap<>();
        for (List<CveFinding> list : Arrays.asList(first, second)) {
            if (list == null) continue;
            for (CveFinding finding : list) {
                CveFinding known = byId.get(finding.getId());
                if (known == null || isBetter(finding, known)) byId.put(finding.getId(), finding);
            }
        }
        List<CveFinding> merged = new ArrayList<>(byId.values());
        merged.sort(WORST_FIRST);
        return merged;
    }

    /** The CVEs of a stored verdict, worst first; ids alone, from before severities were kept, are rated UNKNOWN. */
    public static List<CveFinding> findingsOf(InstalledAppVulnerability verdict) {
        List<CveFinding> findings = new ArrayList<>();
        if (verdict.getVulnerabilities() != null && !verdict.getVulnerabilities().isEmpty()) {
            findings.addAll(verdict.getVulnerabilities());
        } else if (verdict.getVulnIds() != null) {
            for (String id : verdict.getVulnIds()) findings.add(new CveFinding(id, UNKNOWN, 0));
        }
        findings.sort(WORST_FIRST);
        return findings;
    }

    /** How many findings there are at each level, in the order of LEVELS. */
    public static Map<String, Integer> countBySeverity(List<CveFinding> findings) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String level : LEVELS) counts.put(level, 0);
        for (CveFinding finding : findings) counts.merge(normalize(finding.getSeverity()), 1, Integer::sum);
        return counts;
    }

    private static boolean isBetter(CveFinding candidate, CveFinding known) {
        int candidateRank = rank(candidate.getSeverity());
        int knownRank = rank(known.getSeverity());
        return candidateRank > knownRank || (candidateRank == knownRank && candidate.getScore() > known.getScore());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> primary(List<Object> metrics) {
        Map<String, Object> first = null;
        for (Object entry : metrics) {
            if (!(entry instanceof Map)) continue;
            Map<String, Object> metric = (Map<String, Object>) entry;
            if (first == null) first = metric;
            if ("Primary".equals(metric.get("type"))) return metric;
        }
        return first;
    }
}
