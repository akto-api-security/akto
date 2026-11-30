package com.akto.service.insights;

import com.akto.action.threat_detection.AbstractThreatDetectionAction;
import com.akto.action.threat_detection.DashboardMaliciousEvent;
import com.akto.action.threat_detection.HostSeverityCount;
import com.akto.action.threat_detection.SkillSeverityCount;
import com.akto.action.threat_detection.ThreatCategoryCount;

import com.akto.service.guardrails.CountedOverviewEvent;
import com.akto.dao.context.Context;
import com.akto.utils.ArgusCollectionScope;
import com.akto.utils.threat_detection.ThreatDetectionBackendClient;
import java.util.ArrayList;
import java.util.HashMap;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Gives the insights loader (a plain service class, not a Struts action) access to
 * AbstractThreatDetectionAction's threat-backend calls, instead of a second,
 * hand-duplicated HTTP client. AbstractThreatDetectionAction has no Struts-specific
 * construction requirements (its constructor just reads an env var), so subclassing it
 * purely to reuse its protected methods is safe outside the request lifecycle — the
 * same pattern AgenticObserveAction already uses when it instantiates ApiCollectionsAction
 * directly for its business logic. The three methods below just re-expose protected
 * members as public so a non-subclass caller (InsightDataLoader) can call them.
 */
public class InsightsThreatBackendAccess extends AbstractThreatDetectionAction {

    public List<DashboardMaliciousEvent> overviewEventGroups(int startTs, int endTs, int periodStart, boolean detailed) {
        return overviewEventGroups(startTs, endTs, periodStart, 0, detailed, true);
    }

    public List<DashboardMaliciousEvent> overviewCaseGroups(int startTs, int endTs, int periodStart, long staleBefore) {
        return overviewEventGroups(startTs, endTs, periodStart, staleBefore, true, false);
    }

    private List<DashboardMaliciousEvent> overviewEventGroups(int startTs, int endTs, int periodStart, long staleBefore, boolean detailed, boolean includeBehaviour) {
        Map<String, Object> filters = new HashMap<>();
        if (isLimitedToOwnAgents() && !ArgusCollectionScope.scopeActivityFilters(getSUser(), filters)) return new ArrayList<>();
        try {
            String context = Context.contextSource.get() == null ? "" : Context.contextSource.get().name();
            List<DashboardMaliciousEvent> groups = new ArrayList<>();
            for (Map<String, Object> row : ThreatDetectionBackendClient.atlasOverviewEventGroups(Context.accountId.get(), startTs, endTs, context, filters, detailed, includeBehaviour, periodStart, staleBefore)) {
                groups.add(new CountedOverviewEvent(row));
            }
            return groups;
        } catch (Exception e) {
            throw new IllegalStateException("Unable to aggregate Atlas overview events", e);
        }
    }

    // Throws on a threat-backend failure (not an empty list), so InsightDataLoader marks the bundle's violations unavailable.
    public List<HostSeverityCount> hostSeverityCounts(int startTs, int endTs) throws IOException {
        return fetchHostSeverityCountsOrThrow(startTs, endTs);
    }

    List<ThreatCategoryCount> subcategoryWiseCounts(int startTs, int endTs) {
        return fetchSubcategoryWiseCounts(startTs, endTs, null, null);
    }

    List<SkillSeverityCount> skillSeverityCounts(int startTs, int endTs) {
        return fetchSkillSeverityCounts(startTs, endTs);
    }

    /** DETAIL scope only — see InsightDataBundle.fetchPiiEvents. */
    List<DashboardMaliciousEvent> piiEvents(int startTs, int endTs, List<String> subCategories, int limit) {
        Map<String, Object> filters = new HashMap<>();
        filters.put("subCategory", subCategories);
        return violationEvents(startTs, endTs, limit, filters, null);
    }

    /**
     * General violation-event access, for a provider whose filters don't fit piiEvents' hardcoded
     * subCategory shape (an unfiltered sweep, a latestAttack/policy-name filter, or the
     * skill-eval-mode header) — see InsightDataBundle.fetchViolationEvents.
     */
    List<DashboardMaliciousEvent> violationEvents(int startTs, int endTs, int limit, Map<String, Object> filters, String skillEvalMode) {
        return fetchAllMaliciousEvents(startTs, endTs, limit, filters, skillEvalMode);
    }

    /** Same as violationEvents, minimalFields=true — for a caller (ArgusPostureService's card
     *  breakdowns) that only reads apiCollectionId/filterId/severity/label/timestamp off each
     *  event, never the heavy payload/metadata/owaspCategories/remediation fields. */
    public List<DashboardMaliciousEvent> violationEventsMinimal(int startTs, int endTs, int limit, Map<String, Object> filters) {
        return fetchAllMaliciousEvents(startTs, endTs, limit, filters, null, true);
    }
}
