package com.akto.filter;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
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

import org.junit.Before;
import org.junit.Test;

import com.akto.MongoBasedTest;
import com.akto.dao.ConfigsDao;
import com.akto.dao.UsersDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config;
import com.akto.dto.User;
import com.akto.dto.UserAccountEntry;
import com.akto.util.McpTokenGenerator;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.utils.ReportRenderToken;
import com.mongodb.BasicDBObject;

import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;

/* The report-token branch: the PDF printer reaches the report's APIs for one account, and nothing else. */
public class TestUserDetailsFilterReportToken extends MongoBasedTest {

    private static final String USER = "report-user@example.com";
    private static final String REPORT_API = "/api/fetchArgusPostureSummary";
    private static final long MINUTE = 60_000L;

    private static KeyPair signingKey;

    @Before
    public void setup() throws Exception {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.API);
        UsersDao.instance.deleteAll(new BasicDBObject());
        Map<String, UserAccountEntry> accounts = new HashMap<>();
        accounts.put(ACCOUNT_ID + "", new UserAccountEntry(ACCOUNT_ID));
        UsersDao.instance.insertOne(new User("test", USER, accounts, null));
        useNewSigningKey();
    }

    private static void useNewSigningKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        signingKey = pair;
        ConfigsDao.instance.getMCollection().drop();
        ConfigsDao.instance.insertOne(new Config.HybridSaasConfig(
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                Base64.getEncoder().encodeToString(pair.getPublic().getEncoded())));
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
    private static String signedReportToken(long issuedAgoMinutes, Long expiresInMinutes) {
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
        assertBlocked(request(REPORT_API, McpTokenGenerator.generateToken(USER)));
        assertBlocked(request(REPORT_API, "x-akto-mcp-token", reportToken()));
    }

    @Test
    public void garbageIsBlocked() throws Exception {
        assertBlocked(request(REPORT_API, "not-a-jwt"));
    }
}
