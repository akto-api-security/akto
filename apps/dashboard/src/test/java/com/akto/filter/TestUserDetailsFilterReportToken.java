package com.akto.filter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import javax.servlet.FilterChain;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.akto.MongoBasedTest;
import com.akto.action.HomeAction;
import com.akto.action.ProfileAction;
import com.akto.billing.UsageMetricUtils;
import com.akto.dao.ConfigsDao;
import com.akto.dao.RBACDao;
import com.akto.dao.RbacCacheVersionDao;
import com.akto.dao.UsersDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config;
import com.akto.dto.RBAC;
import com.akto.dto.User;
import com.akto.dto.UserAccountEntry;
import com.akto.dto.billing.FeatureAccess;
import com.akto.onprem.Constants;
import com.akto.util.DashboardMode;
import com.akto.util.McpTokenGenerator;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.JWT;
import com.akto.utils.ReportRenderToken;
import com.akto.utils.Token;
import com.akto.utils.weekly_report.WeeklyReportCategory;
import com.akto.utils.weekly_report.WeeklyReportLog;
import com.mongodb.BasicDBObject;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;

/* The report-token branch: the PDF printer reaches the report's APIs for one account, and nothing else. */
public class TestUserDetailsFilterReportToken extends MongoBasedTest {

    private static final String USER = "report-user@example.com";
    private static final String REPORT_API = "/api/fetchArgusPostureSummary";
    private static final String ATLAS_REPORT_API = "/api/fetchPostureSummary";
    private static final String ARGUS_PAGE = WeeklyReportCategory.AGENTIC.getReportPath();
    private static final String ATLAS_PAGE = WeeklyReportCategory.ENDPOINT.getReportPath();
    private static final long MINUTE = 60_000L;

    private KeyPair signingKey;
    private MockedStatic<Constants> dashboardKeys;
    private MockedStatic<UsageMetricUtils> grants;

    @Before
    public void setup() throws Exception {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.API);
        UsersDao.instance.deleteAll(new BasicDBObject());
        Map<String, UserAccountEntry> accounts = new HashMap<>();
        accounts.put(ACCOUNT_ID + "", new UserAccountEntry(ACCOUNT_ID));
        User admin = new User("test", USER, accounts, null);
        UsersDao.instance.insertOne(admin);
        RBACDao.clearAccountCache(ACCOUNT_ID);
        RBACDao.instance.deleteAll(new BasicDBObject());
        RBACDao.instance.insertOne(new RBAC(admin.getId(), RBAC.Role.ADMIN.name(), ACCOUNT_ID));
        dashboardKeys = mockStatic(Constants.class);
        useNewSigningKey();
        grants = mockStatic(UsageMetricUtils.class);
        grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, UsageMetricUtils.FEATURE_SECURITY_TYPE_AGENTIC))
                .thenReturn(FeatureAccess.fullAccess);
        grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, WeeklyReportCategory.WEEKLY_REPORT_FEATURE))
                .thenReturn(FeatureAccess.fullAccess);
        grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, UsageMetricUtils.FEATURE_ENDPOINT_SECURITY))
                .thenReturn(FeatureAccess.fullAccess);
    }

    @After
    public void tearDown() {
        RBACDao.clearAccountCache(ACCOUNT_ID);
        if (grants != null) grants.close();
        if (dashboardKeys != null) dashboardKeys.close();
    }

    private void useNewSigningKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        signingKey = generator.generateKeyPair();
        dashboardKeys.when(Constants::getPrivateKey).thenReturn(signingKey.getPrivate().getEncoded());
        dashboardKeys.when(Constants::getPublicKey).thenReturn(signingKey.getPublic().getEncoded());
    }

    private static class Result {
        FilterChain chain = mock(FilterChain.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        HttpSession session = mock(HttpSession.class);
    }

    private Result request(String uri, String header, String token) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        Result result = new Result();
        when(request.getRequestURI()).thenReturn(uri);
        when(request.getHeader(header)).thenReturn(token);
        when(request.getSession(true)).thenReturn(result.session);
        new UserDetailsFilter().doFilter(request, result.response, result.chain);
        return result;
    }

    private Result request(String uri, String reportToken) throws Exception {
        return request(uri, ReportRenderToken.HEADER, reportToken);
    }

    private static String reportToken() throws Exception {
        return ReportRenderToken.create(USER, ACCOUNT_ID, "AGENTIC");
    }

    private static void assertReached(Result result) throws Exception {
        verify(result.chain).doFilter(any(ServletRequest.class), any(ServletResponse.class));
        verify(result.response, never()).sendError(anyInt());
    }

    private static void assertBlocked(Result result) throws Exception {
        verify(result.response).sendError(403);
        verify(result.chain, never()).doFilter(any(ServletRequest.class), any(ServletResponse.class));
    }

    @Test
    public void aReportTokenReachesTheReportApisForItsAccount() throws Exception {
        Result result = request(REPORT_API, reportToken());
        assertReached(result);
        verify(result.session).setAttribute("accountId", ACCOUNT_ID);
    }

    @Test
    public void theSessionEndsWithTheRequest() throws Exception {
        verify(request(REPORT_API, reportToken()).session).invalidate();
    }

    @Test
    public void manualRenderCannotUseALoginTokenWithoutItsSession() throws Exception {
        String accessToken = Token.generateAccessToken(USER, "true");
        assertBlocked(request(REPORT_API, "access-token", accessToken));
    }

    @Test
    public void missingPrinterSessionHasADistinctFailureReason() throws Exception {
        String accessToken = Token.generateAccessToken(USER, "true");
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn(REPORT_API);
        when(request.getHeader("access-token")).thenReturn(accessToken);
        when(request.getHeader(WeeklyReportLog.TRACE_HEADER)).thenReturn("abcdef123456");
        Result result = new Result();
        try (MockedStatic<WeeklyReportLog> logs = mockStatic(WeeklyReportLog.class)) {
            new UserDetailsFilter().doFilter(request, result.response, result.chain);
            assertBlocked(result);
            logs.verify(() -> WeeklyReportLog.authFailure(request, "SESSION_NOT_FOUND", 403));
        }
    }

    @Test
    public void manualRenderCannotSwitchAccountsWithTheSession() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        Result result = new Result();
        String accessToken = Token.generateAccessToken(USER, "true");
        User user = UsersDao.instance.findOne("login", USER);
        when(request.getRequestURI()).thenReturn(REPORT_API);
        when(request.getHeader("access-token")).thenReturn(accessToken);
        when(request.getHeader("x-akto-report-account")).thenReturn(String.valueOf(ACCOUNT_ID + 1));
        when(request.getSession(false)).thenReturn(result.session);
        when(result.session.getAttribute("username")).thenReturn(USER);
        when(result.session.getAttribute("user")).thenReturn(user);
        when(result.session.getAttribute("login")).thenReturn(Context.now());
        when(result.session.getAttribute("accountId")).thenReturn(ACCOUNT_ID);
        new UserDetailsFilter().doFilter(request, result.response, result.chain);
        assertBlocked(result);
    }

    @Test(expected = JwtException.class)
    public void ordinaryJwtVerificationRejectsReportTokens() throws Exception {
        JWT.parseJwt(reportToken(), "");
    }

    @Test
    public void argusScheduleCannotPrintApiSecurity() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        Result result = new Result();
        String token = reportToken();
        when(request.getRequestURI()).thenReturn(ARGUS_PAGE);
        when(request.getHeader(ReportRenderToken.HEADER)).thenReturn(token);
        when(request.getParameter("category")).thenReturn("API");
        new UserDetailsFilter().doFilter(request, result.response, result.chain);
        assertBlocked(result);
    }

    @Test
    public void verifiedWeeklyPageDoesNotRedirectToLoginOnSaas() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        Result result = new Result();
        String token = reportToken();
        when(request.getRequestURI()).thenReturn(ARGUS_PAGE);
        when(request.getHeader(ReportRenderToken.HEADER)).thenReturn(token);
        when(request.getSession(true)).thenReturn(result.session);
        Map<String, Object> attributes = new HashMap<>();
        doAnswer(call -> attributes.put(call.getArgument(0), call.getArgument(1)))
                .when(request).setAttribute(any(String.class), any());
        when(request.getAttribute(any(String.class))).thenAnswer(call -> attributes.get(call.getArgument(0)));
        assertFalse(UserDetailsFilter.isVerifiedReportPage(request));
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class);
             MockedStatic<ProfileAction> profile = mockStatic(ProfileAction.class)) {
            mode.when(DashboardMode::isSaasDeployment).thenReturn(true);
            profile.when(() -> ProfileAction.executeMeta1(any(), any(), any(), any())).thenReturn(true);
            new UserDetailsFilter().doFilter(request, result.response, (req, res) -> {
                assertTrue(UserDetailsFilter.isVerifiedReportPage(request));
                HomeAction home = new HomeAction();
                home.setServletRequest(request);
                home.setServletResponse(result.response);
                assertEquals("SUCCESS", home.execute());
            });
        }
        verify(result.response, never()).sendError(anyInt());
        verify(result.response, never()).sendRedirect(any(String.class));
        verify(result.session).invalidate();
        when(request.getRequestURI()).thenReturn("/dashboard/observe/inventory");
        assertFalse(UserDetailsFilter.isVerifiedReportPage(request));
    }

    @Test
    public void revokingArgusBlocksTheScheduledPageAndApi() throws Exception {
        String token = reportToken();
        assertReached(request(REPORT_API, token));
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(false);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, UsageMetricUtils.FEATURE_SECURITY_TYPE_AGENTIC))
                    .thenReturn(FeatureAccess.noAccess);
            assertBlocked(request(ARGUS_PAGE, token));
            assertBlocked(request(REPORT_API, token));
        }
    }

    @Test
    public void revokingWeeklyReportsBlocksTheScheduledPageAndApi() throws Exception {
        String token = reportToken();
        assertReached(request(REPORT_API, token));
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(false);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, WeeklyReportCategory.WEEKLY_REPORT_FEATURE))
                    .thenReturn(FeatureAccess.noAccess);
            assertBlocked(request(ARGUS_PAGE, token));
            assertBlocked(request(REPORT_API, token));
        }
    }

    @Test
    public void aDifferentProductOrAccountIsBlocked() throws Exception {
        assertBlocked(request(REPORT_API, ReportRenderToken.create(USER, ACCOUNT_ID, "API")));
        assertBlocked(request(REPORT_API, ReportRenderToken.create(USER, ACCOUNT_ID + 1, "AGENTIC")));
    }

    @Test
    public void removingAdminAccessStopsAPendingRender() throws Exception {
        String token = reportToken();
        RBACDao.instance.deleteAll(new BasicDBObject());
        assertBlocked(request(REPORT_API, token));
    }

    @Test
    public void scheduledPageChecksForRemoteDemotionBeforeUsingCachedAdmin() throws Exception {
        String token = reportToken();
        assertReached(request(REPORT_API, token));
        int userId = UsersDao.instance.findOne("login", USER).getId();
        RBACDao.instance.deleteAll(new BasicDBObject());
        RBACDao.instance.insertOne(new RBAC(userId, RBAC.Role.MEMBER.name(), ACCOUNT_ID));
        assertEquals(RBAC.Role.ADMIN, RBACDao.getCurrentRoleForUser(userId, ACCOUNT_ID));

        try (MockedStatic<RbacCacheVersionDao> versions = mockStatic(RbacCacheVersionDao.class);
             MockedStatic<ProfileAction> profile = mockStatic(ProfileAction.class)) {
            profile.when(() -> ProfileAction.executeMeta1(any(), any(), any(), any())).thenReturn(true);
            // Simulate the next version check observing a change from another dashboard instance.
            versions.when(() -> RbacCacheVersionDao.syncIfChanged(ACCOUNT_ID)).thenAnswer(call -> {
                RBACDao.clearAccountCache(ACCOUNT_ID);
                return null;
            });
            assertBlocked(request(ARGUS_PAGE, token));
            versions.verify(() -> RbacCacheVersionDao.syncIfChanged(ACCOUNT_ID));
            profile.verifyNoInteractions();
        }
    }

    private static String atlasReportToken() throws Exception {
        return ReportRenderToken.create(USER, ACCOUNT_ID, "ENDPOINT");
    }

    @Test
    public void anAtlasTokenReachesOnlyAtlasApis() throws Exception {
        String token = atlasReportToken();
        assertReached(request(ATLAS_REPORT_API, token));
        assertReached(request("/api/fetchGuardrailComplianceInfos", token));
        assertReached(request("/api/fetchGuardrailPolicies", token));
        assertBlocked(request("/api/fetchWeeklyReportCompliance", token));
        assertBlocked(request(REPORT_API, token));
        assertBlocked(request(ARGUS_PAGE, token));
    }

    @Test
    public void anArgusTokenCannotReachAtlasPageOrApis() throws Exception {
        String token = reportToken();
        assertReached(request("/api/fetchWeeklyReportCompliance", token));
        assertBlocked(request(ATLAS_REPORT_API, token));
        assertBlocked(request("/api/fetchGuardrailComplianceInfos", token));
        assertBlocked(request("/api/fetchGuardrailPolicies", token));
        assertBlocked(request(ATLAS_PAGE, token));
    }

    @Test
    public void revokingAtlasBlocksTheScheduledPageAndApi() throws Exception {
        String token = atlasReportToken();
        assertReached(request(ATLAS_REPORT_API, token));
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(false);
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, WeeklyReportCategory.WEEKLY_REPORT_FEATURE))
                    .thenReturn(FeatureAccess.noAccess);
            assertBlocked(request(ATLAS_PAGE, token));
            assertBlocked(request(ATLAS_REPORT_API, token));
        }
    }

    @Test
    public void atlasIsAllowedOnLocalDeploymentWithoutStigg() throws Exception {
        String token = atlasReportToken();
        grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, WeeklyReportCategory.WEEKLY_REPORT_FEATURE))
                .thenReturn(FeatureAccess.noAccess);
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(true);
            mode.when(DashboardMode::isSaasDeployment).thenReturn(false);
            assertReached(request(ATLAS_REPORT_API, token));
        }
    }

    @Test
    public void saasDoesNotBypassWhenWeeklyReportFlagIsOff() throws Exception {
        String token = atlasReportToken();
        grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, WeeklyReportCategory.WEEKLY_REPORT_FEATURE))
                .thenReturn(FeatureAccess.noAccess);
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(true);
            mode.when(DashboardMode::isSaasDeployment).thenReturn(true);
            assertBlocked(request(ATLAS_PAGE, token));
            assertBlocked(request(ATLAS_REPORT_API, token));
        }
    }

    @Test
    public void aReportTokenCannotGetALoginToken() throws Exception {
        assertBlocked(request("/dashboard/accessToken", reportToken()));
    }

    @Test
    public void aReportTokenCannotReachAnythingOutsideTheReport() throws Exception {
        assertBlocked(request("/api/getAllUsers", reportToken()));
        assertBlocked(request("/api/inviteUsers", reportToken()));
        assertBlocked(request("/api/addApiToken", reportToken()));
        assertBlocked(request("/dashboard/observe/inventory", reportToken()));
        assertBlocked(request("/dashboard/argus/report/weekly/../../settings", reportToken()));
    }

    @Test
    public void aUserRemovedFromTheAccountIsBlocked() throws Exception {
        String token = reportToken();
        UsersDao.instance.deleteAll(new BasicDBObject());
        assertBlocked(request(REPORT_API, token));
    }

    // A report token signed with the server's key, with any issue/expiry times (null expiry = never expires).
    private String signedReportToken(long issuedAgoMinutes, Long expiresInMinutes) {
        long now = System.currentTimeMillis();
        JwtBuilder builder = Jwts.builder()
                .setIssuer("Akto").setSubject(ReportRenderToken.AUTH_ROLE)
                .claim("auth_role", ReportRenderToken.AUTH_ROLE)
                .claim("username", USER)
                .claim("accountId", ACCOUNT_ID)
                .claim("contextSource", "AGENTIC")
                .setIssuedAt(new Date(now - issuedAgoMinutes * MINUTE))
                .signWith(signingKey.getPrivate());
        if (expiresInMinutes != null) builder.setExpiration(new Date(now + expiresInMinutes * MINUTE));
        return builder.compact();
    }

    @Test
    public void aWellFormedSignedTokenIsAccepted() throws Exception {
        assertReached(request(REPORT_API, signedReportToken(1, 9L)));
    }

    @Test
    public void anExpiredTokenIsBlocked() throws Exception {
        assertBlocked(request(REPORT_API, signedReportToken(11, -1L)));
    }

    @Test
    public void aTokenThatNeverExpiresIsBlocked() throws Exception {
        assertBlocked(request(REPORT_API, signedReportToken(0, null)));
    }

    @Test
    public void aTokenLivingLongerThanTenMinutesIsBlocked() throws Exception {
        assertBlocked(request(REPORT_API, signedReportToken(0, 24 * 60L)));
    }

    @Test
    public void aTokenSignedWithAnotherKeyIsBlocked() throws Exception {
        String token = reportToken();
        useNewSigningKey();
        assertBlocked(request(REPORT_API, token));
    }

    @Test
    public void tokensOfOneKindDoNotWorkAsTheOther() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        ConfigsDao.instance.getMCollection().drop();
        ConfigsDao.instance.insertOne(new Config.HybridSaasConfig(
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(pair.getPublic().getEncoded())));
        assertBlocked(request(REPORT_API, Token.generateAccessToken(USER, "true")));
        assertBlocked(request(REPORT_API, "access-token", reportToken()));
        assertBlocked(request(REPORT_API, McpTokenGenerator.generateToken(USER)));
        assertBlocked(request(REPORT_API, "x-akto-mcp-token", reportToken()));
    }

    @Test
    public void garbageIsBlocked() throws Exception {
        assertBlocked(request(REPORT_API, "not-a-jwt"));
    }

    @Test
    public void apiSecurityTokenUsesTheSharedAccessCheckAndItsOwnReadApis() throws Exception {
        // SaaS uses LOCAL_DEPLOY with IS_SAAS=true. Local development skips Stigg.
        try (MockedStatic<DashboardMode> mode = mockStatic(DashboardMode.class)) {
            mode.when(DashboardMode::isLocalDeployment).thenReturn(true);
            mode.when(DashboardMode::isSaasDeployment).thenReturn(true);
            String token = ReportRenderToken.create(USER, ACCOUNT_ID, "API");
            assertReached(request("/api/weeklyReportAccess", token));
            assertReached(request("/api/fetchPostureSnapshot", token));
            assertBlocked(request(ATLAS_PAGE, token));
            assertBlocked(request(ARGUS_PAGE, token));
            assertBlocked(request("/api/downloadWeeklyReportPdf", token));
            grants.when(() -> UsageMetricUtils.getFeatureAccessSaas(ACCOUNT_ID, WeeklyReportCategory.WEEKLY_REPORT_FEATURE))
                    .thenReturn(FeatureAccess.noAccess);
            assertBlocked(request("/api/fetchPostureSnapshot", token));
        }
    }
}
