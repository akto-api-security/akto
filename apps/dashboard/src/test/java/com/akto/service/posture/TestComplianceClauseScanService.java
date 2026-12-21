package com.akto.service.posture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.akto.dto.GuardrailPolicies;
import com.akto.dto.threat_detection.ComplianceClauseCoverage.ClauseHit;

public class TestComplianceClauseScanService {

    @Test
    public void mergeHitsKeepsOlderHistoryAndDedupesByRefId() {
        Map<String, List<ClauseHit>> existing = new HashMap<>();
        existing.put("LLM01 - Prompt Injection", Arrays.asList(
                new ClauseHit("old", 50, "Policy A"),
                new ClauseHit("shared", 80, "Policy A")));
        Map<String, List<ClauseHit>> fresh = new HashMap<>();
        fresh.put("LLM01 - Prompt Injection", Arrays.asList(
                new ClauseHit("shared", 90, "Policy B"),
                new ClauseHit("new", 150, "Policy B")));
        fresh.put("LLM02 - Sensitive Information Disclosure",
                Collections.singletonList(new ClauseHit("other", 160, "Policy B")));

        Map<String, List<ClauseHit>> merged = ComplianceClauseScanService.mergeHits(existing, fresh);

        List<ClauseHit> llm01 = merged.get("LLM01 - Prompt Injection");
        assertEquals(3, llm01.size());
        assertEquals("new", llm01.get(0).getRefId());
        assertEquals("shared", llm01.get(1).getRefId());
        assertEquals(90, llm01.get(1).getTimestamp());
        assertEquals("Policy B", llm01.get(1).getPolicyName());
        assertEquals("old", llm01.get(2).getRefId());
        assertEquals(1, merged.get("LLM02 - Sensitive Information Disclosure").size());

        Map<String, List<ClauseHit>> again = ComplianceClauseScanService.mergeHits(merged, fresh);
        assertEquals(3, again.get("LLM01 - Prompt Injection").size());
    }

    @Test
    public void mergeHitsCapsAtTheNewestHits() {
        List<ClauseHit> oldHits = new ArrayList<>();
        for (int i = 1; i <= 500; i++) {
            oldHits.add(new ClauseHit("old-" + i, i, "Policy A"));
        }
        Map<String, List<ClauseHit>> existing = new LinkedHashMap<>();
        existing.put("A.5.1 - Policies for information security", oldHits);
        Map<String, List<ClauseHit>> fresh = new LinkedHashMap<>();
        fresh.put("A.5.1 - Policies for information security",
                Collections.singletonList(new ClauseHit("newest", 10_000, "Policy B")));

        List<ClauseHit> kept = ComplianceClauseScanService.mergeHits(existing, fresh)
                .get("A.5.1 - Policies for information security");
        assertEquals(500, kept.size());
        assertEquals("newest", kept.get(0).getRefId());
        assertFalse(refIds(kept).contains("old-1"));
        assertTrue(refIds(kept).contains("old-500"));
    }

    @Test
    public void policyNamesByFrameworkMapsOnlyActivePoliciesWithCatalogMappings() {
        GuardrailPolicies mapped = policy("Mapped", true, true, "ISO 27001");
        GuardrailPolicies second = policy("Second", true, true, "iso 27001");
        GuardrailPolicies inactive = policy("Inactive", false, true, "ISO 27001");
        GuardrailPolicies disabled = policy("Disabled", true, false, "ISO 27001");
        GuardrailPolicies unknown = policy("Unknown", true, true, "Not A Framework");
        GuardrailPolicies unmapped = policy("Unmapped", true, true, null);

        Map<String, Set<String>> byFramework = ComplianceClauseScanService.policyNamesByFramework(
                Arrays.asList(mapped, second, inactive, disabled, unknown, unmapped, null));

        assertEquals(Collections.singleton("ISO 27001"), byFramework.keySet());
        assertEquals(new LinkedHashSet<>(Arrays.asList("Mapped", "Second")),
                byFramework.get("ISO 27001"));
        assertTrue(ComplianceClauseScanService.policyNamesByFramework(null).isEmpty());
    }

    private static GuardrailPolicies policy(String name, boolean active, boolean enabled, String framework) {
        GuardrailPolicies policy = new GuardrailPolicies();
        policy.setName(name);
        policy.setActive(active);
        GuardrailPolicies.LLMRule rule = new GuardrailPolicies.LLMRule(enabled, "prompt", 0.5);
        if (framework != null) {
            Map<String, List<String>> compliance = new HashMap<>();
            compliance.put(framework, Collections.singletonList("A.5.1"));
            rule.setCompliance(compliance);
        }
        policy.setLlmRule(rule);
        return policy;
    }

    private static Set<String> refIds(List<ClauseHit> hits) {
        Set<String> ids = new LinkedHashSet<>();
        for (ClauseHit hit : hits) ids.add(hit.getRefId());
        return ids;
    }
}
