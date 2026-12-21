package com.akto.utils;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import javax.servlet.http.HttpServletRequest;

import com.akto.dao.RBACDao;
import com.akto.dao.RbacCacheVersionDao;
import com.akto.dao.context.Context;
import com.akto.dto.CustomRole;
import com.akto.dto.RBAC.Role;
import com.akto.dto.rbac.RbacEnums.Feature;
import com.akto.dto.rbac.RbacEnums.ReadWriteAccess;
import com.akto.usage.UsageMetricCalculator;
import com.akto.util.DashboardMode;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

/**
 * Exact dashboard actions for a custom role limited to selected pages. These pages share
 * feature labels with unrelated APIs (including admin writes), so never grant the whole label.
 * A null set means ordinary RBAC. An empty selection never falls back to Guest permissions.
 */
public final class DashboardPageAccess {
    private static final String ATTRIBUTE = DashboardPageAccess.class.getName();

    private DashboardPageAccess() {}

    public static Set<String> actionsFor(CustomRole role, CONTEXT_SOURCE product, boolean rbacEnabled) {
        if (role == null || !CustomRole.hasPageRestrictions(role.getPermissionOverrides())) return null;
        Set<String> actions = new LinkedHashSet<>(Arrays.asList(
                "api/fetchUserPermissions", "api/logout", "api/goToAccount", "api/me"));
        boolean atlas = product == CONTEXT_SOURCE.ENDPOINT;
        if (!rbacEnabled || !Role.GUEST.name().equals(role.getBaseRole())
                || (!atlas && product != CONTEXT_SOURCE.AGENTIC)) return actions;

        if (role.overrideFor(Feature.TRACES_PAGE) == ReadWriteAccess.READ) {
            Collections.addAll(actions, "api/fetchLLMSessions", "api/searchLLMPrompts", "api/fetchLLMMessages",
                    "api/fetchLLMTraceDetail");
            if (atlas) {
                Collections.addAll(actions, "api/fetchLLMSessionStats", "api/fetchLLMPromptFilters");
            } else {
                Collections.addAll(actions, "api/fetchArgusStats", "api/fetchLLMSessionsAndTraces");
            }
        }
        if (role.overrideFor(Feature.GUARDRAIL_ACTIVITY_PAGE) == ReadWriteAccess.READ) {
            Collections.addAll(actions, "api/fetchSuspectSampleData", "api/fetchFiltersThreatTable",
                    "api/fetchGuardrailActivityDetail", "api/fetchAggregateMaliciousRequests",
                    "api/fetchCountBySeverity", "api/fetchThreatCategoryCount", "api/fetchThreatTypeCount",
                    "api/fetchThreatTopNData");
            if (!atlas) actions.add("api/getDailyThreatActorsCount");
        }
        return actions;
    }

    // Check before Struts so the restriction also covers actions without a role interceptor.
    public static boolean allowRequest(HttpServletRequest request, int userId, int accountId) {
        String uri = request.getRequestURI();
        if (!uri.startsWith("/api/") || !DashboardMode.isMetered()) return true;
        RbacCacheVersionDao.syncIfChanged(accountId);
        CustomRole role = RBACDao.currentCustomRole(userId, accountId);
        if (role == null || !CustomRole.hasPageRestrictions(role.getPermissionOverrides())) return true;
        Set<String> actions = actionsFor(role, Context.contextSource.get(), UsageMetricCalculator.isRbacFeatureAvailable(accountId));
        request.setAttribute(ATTRIBUTE, actions);
        return actions.contains(uri.substring(1));
    }

    @SuppressWarnings("unchecked")
    public static Set<String> allowedActions(HttpServletRequest request) {
        return (Set<String>) request.getAttribute(ATTRIBUTE);
    }
}
