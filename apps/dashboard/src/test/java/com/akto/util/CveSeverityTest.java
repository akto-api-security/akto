package com.akto.util;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.akto.dto.monitoring.CveFinding;

public class CveSeverityTest {

    private static Map<String, Object> metric(String type, double score, String baseSeverity, boolean severityOnMetric) {
        Map<String, Object> data = new HashMap<>();
        data.put("baseScore", score);
        Map<String, Object> metric = new HashMap<>();
        metric.put("type", type);
        metric.put("cvssData", data);
        if (baseSeverity != null) {
            if (severityOnMetric) metric.put("baseSeverity", baseSeverity);
            else data.put("baseSeverity", baseSeverity);
        }
        return metric;
    }

    private static Map<String, Object> cve(String id, String family, Map<String, Object>... metrics) {
        Map<String, Object> cve = new HashMap<>();
        cve.put("id", id);
        cve.put("metrics", Collections.singletonMap(family, Arrays.asList(metrics)));
        return cve;
    }

    @Test
    @SuppressWarnings("unchecked")
    public void fromNvdCve_v31Rating_isUsed() {
        CveFinding finding = CveSeverity.fromNvdCve(cve("CVE-1", "cvssMetricV31", metric("Primary", 9.8, "CRITICAL", false)));

        assertEquals("CVE-1", finding.getId());
        assertEquals("CRITICAL", finding.getSeverity());
        assertEquals(9.8, finding.getScore(), 0.001);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void fromNvdCve_primaryBeatsSecondary() {
        CveFinding finding = CveSeverity.fromNvdCve(cve("CVE-2", "cvssMetricV31", metric("Secondary", 9.8, "CRITICAL", false), metric("Primary", 5.0, "MEDIUM", false)));

        assertEquals("MEDIUM", finding.getSeverity());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void fromNvdCve_v2CarriesItsSeverityOnTheMetric() {
        assertEquals("HIGH", CveSeverity.fromNvdCve(cve("CVE-3", "cvssMetricV2", metric("Primary", 7.5, "HIGH", true))).getSeverity());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void fromNvdCve_noSeverityWord_isDerivedFromTheScore() {
        assertEquals("LOW", CveSeverity.fromNvdCve(cve("CVE-4", "cvssMetricV31", metric("Primary", 2.1, null, false))).getSeverity());
        assertEquals("HIGH", CveSeverity.fromNvdCve(cve("CVE-5", "cvssMetricV31", metric("Primary", 7.0, null, false))).getSeverity());
    }

    @Test
    public void fromNvdCve_noMetrics_isUnknown() {
        Map<String, Object> cve = new HashMap<>();
        cve.put("id", "CVE-6");

        assertEquals("UNKNOWN", CveSeverity.fromNvdCve(cve).getSeverity());
    }

    @Test
    public void fromOsvVuln_advisoryWithACveAlias_isFiledUnderTheCveId() {
        Map<String, Object> vuln = new HashMap<>();
        vuln.put("id", "GHSA-2xf2-gjm6-g2c6");
        vuln.put("aliases", Arrays.asList("PYSEC-9", "CVE-2024-37032"));

        assertEquals("CVE-2024-37032", CveSeverity.fromOsvVuln(vuln).getId());
    }

    @Test
    public void fromOsvVuln_advisoryWithNoCveAlias_keepsItsOwnId() {
        Map<String, Object> vuln = new HashMap<>();
        vuln.put("id", "GHSA-2xf2-gjm6-g2c6");
        vuln.put("aliases", Collections.singletonList("PYSEC-9"));

        assertEquals("GHSA-2xf2-gjm6-g2c6", CveSeverity.fromOsvVuln(vuln).getId());
    }

    @Test
    public void merge_theSameVulnerabilityFromBothSources_isCountedOnce() {
        Map<String, Object> vuln = new HashMap<>();
        vuln.put("id", "GHSA-2xf2-gjm6-g2c6");
        vuln.put("aliases", Collections.singletonList("CVE-2024-37032"));
        vuln.put("database_specific", Collections.singletonMap("severity", "HIGH"));

        List<CveFinding> merged = CveSeverity.merge(Collections.singletonList(CveSeverity.fromOsvVuln(vuln)), Collections.singletonList(new CveFinding("CVE-2024-37032", "CRITICAL", 9.8)));

        assertEquals(1, merged.size());
        assertEquals("CRITICAL", merged.get(0).getSeverity());
    }

    @Test
    public void fromOsvVuln_githubAdvisory_mapsModerateToMedium() {
        Map<String, Object> vuln = new HashMap<>();
        vuln.put("id", "GHSA-1");
        vuln.put("database_specific", Collections.singletonMap("severity", "MODERATE"));

        assertEquals("MEDIUM", CveSeverity.fromOsvVuln(vuln).getSeverity());
        assertEquals("UNKNOWN", CveSeverity.fromOsvVuln(Collections.singletonMap("id", "OSV-1")).getSeverity());
    }

    @Test
    public void merge_sameIdFromBothSources_keepsTheBetterRatingAndSortsWorstFirst() {
        List<CveFinding> merged = CveSeverity.merge(
                Arrays.asList(new CveFinding("CVE-A", "UNKNOWN", 0), new CveFinding("CVE-B", "LOW", 2.0)),
                Arrays.asList(new CveFinding("CVE-A", "HIGH", 7.5), new CveFinding("CVE-C", "CRITICAL", 9.9)));

        assertEquals(Arrays.asList("CVE-C", "CVE-A", "CVE-B"), Arrays.asList(merged.get(0).getId(), merged.get(1).getId(), merged.get(2).getId()));
        assertEquals("HIGH", merged.get(1).getSeverity());
    }

    @Test
    public void merge_sameIdAndSeverityFromBothSources_keepsTheCvssScore() {
        // OSV rates an advisory without a score and is asked first; NVD has the score
        assertEquals(7.5, CveSeverity.merge(Arrays.asList(new CveFinding("CVE-A", "HIGH", 0)), Arrays.asList(new CveFinding("CVE-A", "HIGH", 7.5))).get(0).getScore(), 0.001);
        assertEquals(7.5, CveSeverity.merge(Arrays.asList(new CveFinding("CVE-A", "HIGH", 7.5)), Arrays.asList(new CveFinding("CVE-A", "HIGH", 0))).get(0).getScore(), 0.001);
    }

    @Test
    public void worst_picksTheHighestRankAndTreatsEmptyAsUnknown() {
        assertEquals("CRITICAL", CveSeverity.worst(Arrays.asList(new CveFinding("a", "LOW", 1), new CveFinding("b", "CRITICAL", 9.1))));
        assertEquals("UNKNOWN", CveSeverity.worst(Collections.<CveFinding>emptyList()));
        assertEquals("UNKNOWN", CveSeverity.worst(null));
    }
}
