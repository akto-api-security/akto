package com.akto.utils;

import com.akto.utils.weekly_report.WeeklyReportCategory;
import io.jsonwebtoken.Claims;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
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

    // The report page itself.
    public static final String PAGE_PATH = WeeklyReportCategory.AGENTIC.getReportPath();

    // The APIs the report page calls, matched exactly. The last four are calls the app shell makes on any
    // page; refusing them makes the app think the session expired and leave for the login page.
    // /dashboard/accessToken stays refused: it would hand out a full login token.
    private static final Set<String> APIS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "/api/fetchArgusPostureSummary",
            "/api/fetchGuardrailActionCounts",
            "/api/fetchGuardrailTopPolicies",
            "/api/fetchCategoryWiseScores",
            "/api/fetchSeverityInfoForIssues",
            "/api/fetchAllIssues",
            "/api/retrieveAllCollectionTests",
            "/api/fetchSubCategoriesByTestSubTypes",
            "/api/getAllCollectionsBasic",
            "/api/fetchUserPermissions",
            "/api/fetchActiveTestRunsStatus",
            "/api/send_event"
    )));

    private ReportRenderToken() {}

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
        boolean wellFormed = "Akto".equals(claims.getIssuer())
                && AUTH_ROLE.equals(claims.getSubject()) && AUTH_ROLE.equals(claims.get("auth_role"))
                && claims.get("accountId") instanceof Integer && (Integer) claims.get("accountId") > 0
                && claims.get("username") instanceof String
                && WeeklyReportCategory.AGENTIC.getContextSource().name().equals(claims.get("contextSource"));
        return shortLived && wellFormed ? claims : null;
    }

    public static boolean isAllowedPath(String requestURI) {
        if (requestURI == null) return false;
        return PAGE_PATH.equals(requestURI) || APIS.contains(requestURI);
    }
}
