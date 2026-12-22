package com.akto.utils;

import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import io.jsonwebtoken.Claims;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * A short-lived token that lets the PDF printer (puppeteer-replay) open the weekly report page for one
 * account without anyone being logged in. It opens only that page and the read-only APIs the page calls;
 * UserDetailsFilter rejects it everywhere else.
 */
public final class ReportRenderToken {

    public static final String HEADER = "x-akto-report-token";
    public static final String AUTH_ROLE = "weekly_report";
    private static final int VALID_MINUTES = 10;

    // Calls the app shell makes on any page; refusing them makes the app think the session expired.
    // /dashboard/accessToken stays refused: it would hand out a full login token.
    private static final Set<String> SHARED_APIS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/getAllCollectionsBasic",
            "/api/fetchUserPermissions",
            "/api/weeklyReportAccess",
            "/api/fetchActiveTestRunsStatus",
            "/api/send_event"
    )));

    private static final Set<String> AGENTIC_APIS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/fetchArgusPostureSummary",
            "/api/fetchGuardrailActionCounts",
            "/api/fetchGuardrailTopPolicies",
            "/api/fetchCategoryWiseScores",
            "/api/fetchSeverityInfoForIssues",
            "/api/fetchAllIssues",
            "/api/retrieveAllCollectionTests",
            "/api/fetchSubCategoriesByTestSubTypes",
            "/api/fetchWeeklyReportCompliance"
    )));

    private static final Set<String> ENDPOINT_APIS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/fetchPostureSummary",
            "/api/fetchAtlasTools",
            "/api/fetchAtlasDevices",
            "/api/fetchGuardrailActionCounts",
            "/api/fetchCountBySeverity",
            "/api/fetchSuspectSampleData",
            "/api/fetchGuardrailComplianceInfos",
            "/api/fetchGuardrailPolicies"
    )));

    private static final Set<String> API_SECURITY_APIS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/fetchPostureSnapshot",
            "/api/fetchEndpointsCount",
            "/api/loadRecentEndpoints",
            "/api/fetchRecentParams",
            "/api/getSingleEndpoint",
            "/api/fetchSensitiveParamsForEndpoints",
            "/api/fetchCategoryWiseScores",
            "/api/fetchSeverityInfoForIssues",
            "/api/fetchAllIssues",
            "/api/fetchSubCategoriesByTestSubTypes",
            "/api/retrieveAllCollectionTests"
    )));

    private static final Map<CONTEXT_SOURCE, Set<String>> APIS_BY_SOURCE;

    static {
        Map<CONTEXT_SOURCE, Set<String>> map = new EnumMap<>(CONTEXT_SOURCE.class);
        map.put(CONTEXT_SOURCE.AGENTIC, withShared(AGENTIC_APIS));
        map.put(CONTEXT_SOURCE.ENDPOINT, withShared(ENDPOINT_APIS));
        map.put(CONTEXT_SOURCE.API, withShared(API_SECURITY_APIS));
        APIS_BY_SOURCE = Collections.unmodifiableMap(map);
    }

    private ReportRenderToken() {}

    private static Set<String> withShared(Set<String> categoryApis) {
        Set<String> combined = new HashSet<>(SHARED_APIS);
        combined.addAll(categoryApis);
        return Collections.unmodifiableSet(combined);
    }

    public static String create(String username, int accountId, String contextSource) throws Exception {
        Map<String, Object> claims = new HashMap<>();
        claims.put("auth_role", AUTH_ROLE);
        claims.put("username", username);
        claims.put("accountId", accountId);
        claims.put("contextSource", contextSource);
        return JWT.createJWT("", claims, "Akto", AUTH_ROLE, Calendar.MINUTE, VALID_MINUTES);
    }

    /**
     * Returns the claims of a report token this server issued, or null for any other signed token.
     * Throws when the signature is invalid or the token has expired.
     */
    public static Claims verify(String token) throws Exception {
        Claims claims = JWT.parseSignedJwt(token, "").getBody();
        Date issuedAt = claims.getIssuedAt();
        Date expiresAt = claims.getExpiration();
        // Every token we issue expires VALID_MINUTES after issue; refuse ones that never expire or live longer
        boolean shortLived = issuedAt != null && expiresAt != null && expiresAt.after(issuedAt)
                && expiresAt.getTime() - issuedAt.getTime() <= TimeUnit.MINUTES.toMillis(VALID_MINUTES);
        WeeklyReportCategory category = categoryFromClaim(claims.get("contextSource"));
        boolean wellFormed = "Akto".equals(claims.getIssuer())
                && AUTH_ROLE.equals(claims.getSubject()) && AUTH_ROLE.equals(claims.get("auth_role"))
                && claims.get("accountId") instanceof Integer && (Integer) claims.get("accountId") > 0
                && claims.get("username") instanceof String
                && category != null;
        return shortLived && wellFormed ? claims : null;
    }

    public static boolean isAllowedPath(String requestURI, CONTEXT_SOURCE contextSource) {
        if (requestURI == null || contextSource == null) return false;
        WeeklyReportCategory category = WeeklyReportCategory.fromContextSource(contextSource);
        if (category == null) return false;
        if (category.getReportPath().equals(requestURI)) return true;
        Set<String> apis = APIS_BY_SOURCE.get(contextSource);
        return apis != null && apis.contains(requestURI);
    }

    /** True when the path is a report page or an API for any weekly-report category. */
    public static boolean isAllowedPath(String requestURI) {
        if (requestURI == null) return false;
        if (isReportPage(requestURI)) return true;
        for (Set<String> apis : APIS_BY_SOURCE.values()) {
            if (apis.contains(requestURI)) return true;
        }
        return false;
    }

    public static WeeklyReportCategory pageCategory(String uri) {
        for (WeeklyReportCategory category : WeeklyReportCategory.values()) {
            if (category.getReportPath().equals(uri)) return category;
        }
        return null;
    }

    public static boolean isReportPage(String requestURI) {
        return pageCategory(requestURI) != null;
    }

    public static WeeklyReportCategory categoryFromClaim(Object contextSourceClaim) {
        if (!(contextSourceClaim instanceof String)) return null;
        try {
            return WeeklyReportCategory.fromContextSource(
                    CONTEXT_SOURCE.valueOf(((String) contextSourceClaim).toUpperCase()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
