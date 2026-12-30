package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.akto.MongoBasedTest;
import com.akto.action.user.OneLoginOidcSsoAction;
import com.akto.dao.AccountsDao;
import com.akto.dao.ConfigsDao;
import com.akto.dao.RBACDao;
import com.akto.dao.SSOConfigsDao;
import com.akto.dao.UsersDao;
import com.akto.dto.Account;
import com.akto.dto.Config.ConfigType;
import com.akto.dto.Config.OneLoginOidcConfig;
import com.akto.dto.RBAC;
import com.akto.dto.RBAC.Role;
import com.akto.dto.User;
import com.akto.utils.sso.OneLoginOidc;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

public class TestOneLoginOidcLogin extends MongoBasedTest {

    private static final String DOMAIN = "onelogin-oidc-customer.com";
    private static final String CLIENT_ID = "test-client";
    private static final String CLIENT_SECRET = "test-secret";
    private static final String CODE = "auth-code-1";
    private static final String ACCESS_TOKEN = "access-token-1";
    private static final String NONCE = "nonce-1";

    // stands in for https://<subdomain>.onelogin.com/oidc/2
    private HttpServer oneLogin;
    private String issuer;
    private String userInfoJson;
    private final AtomicInteger tokenRequests = new AtomicInteger();
    // a OneLogin app whose token endpoint authentication is set to "POST" instead of "Basic"
    private boolean tokenEndpointAcceptsPostOnly;

    @Before
    public void startOneLogin() throws IOException {
        oneLogin = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        issuer = "http://localhost:" + oneLogin.getAddress().getPort() + "/oidc/2";
        oneLogin.createContext("/oidc/2/.well-known/openid-configuration", exchange -> respond(exchange, 200,
                "{\"issuer\":\"" + issuer + "\",\"authorization_endpoint\":\"" + issuer + "/auth\",\"token_endpoint\":\"" + issuer + "/token\","
                        + "\"userinfo_endpoint\":\"" + issuer + "/me\",\"token_endpoint_auth_methods_supported\":[\"client_secret_basic\",\"client_secret_post\"]}"));
        oneLogin.createContext("/oidc/2/token", exchange -> {
            tokenRequests.incrementAndGet();
            String expectedAuth = "Basic " + Base64.getEncoder().encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            boolean clientValid = tokenEndpointAcceptsPostOnly
                    ? authorization == null && body.contains("client_id=" + CLIENT_ID) && body.contains("client_secret=" + CLIENT_SECRET)
                    : expectedAuth.equals(authorization);
            boolean valid = clientValid && body.contains("grant_type=authorization_code") && body.contains("code=" + CODE);
            respond(exchange, valid ? 200 : 401, valid ? "{\"access_token\":\"" + ACCESS_TOKEN + "\",\"token_type\":\"Bearer\"}" : "{\"error\":\"invalid_client\"}");
        });
        oneLogin.createContext("/oidc/2/me", exchange -> {
            boolean valid = ("Bearer " + ACCESS_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, valid ? 200 : 401, valid ? userInfoJson : "{}");
        });
        oneLogin.start();

        ConfigsDao.instance.getMCollection().deleteMany(Filters.eq("configType", ConfigType.ONELOGIN_OIDC.name()));
        // User._id is the current epoch second, so two sign-ups within one second collide
        UsersDao.instance.getMCollection().deleteMany(new BasicDBObject());
        if (AccountsDao.instance.findOne(Filters.eq("_id", ACCOUNT_ID)) == null) {
            AccountsDao.instance.insertOne(new Account(ACCOUNT_ID, "OneLogin OIDC test account"));
        }
        OneLoginOidcConfig config = new OneLoginOidcConfig(ACCOUNT_ID);
        config.setClientId(CLIENT_ID);
        config.setClientSecret(CLIENT_SECRET);
        config.setIssuerUrl(issuer);
        config.setRedirectUri("https://akto.example.com" + OneLoginOidc.CALLBACK_PATH);
        config.setOrganizationDomain(DOMAIN);
        config.setGroupRoleMapping(Collections.singletonMap("akto-admins", Role.ADMIN.name()));
        ConfigsDao.instance.insertOne(config);
    }

    @After
    public void stopOneLogin() {
        oneLogin.stop(0);
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static String state(String nonce) {
        String json = new BasicDBObject("accountId", String.valueOf(ACCOUNT_ID)).append("nonce", nonce).toJson();
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private SignupAction callback(String cookieNonce, HttpServletResponse response) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getCookies()).thenReturn(new Cookie[]{new Cookie(OneLoginOidc.STATE_COOKIE, cookieNonce)});
        HttpSession session = mock(HttpSession.class);
        when(request.getSession()).thenReturn(session);
        when(request.getSession(true)).thenReturn(session);

        SignupAction signupAction = new SignupAction();
        signupAction.setServletRequest(request);
        signupAction.setServletResponse(response);
        signupAction.setState(state(NONCE));
        signupAction.setCode(CODE);
        return signupAction;
    }

    @Test
    public void loginStartsAtOneLoginWithStateBoundToACookie() throws Exception {
        String email = "jane@" + DOMAIN;
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getQueryString()).thenReturn("email=" + email);
        HttpServletResponse response = mock(HttpServletResponse.class);
        SignupAction signupAction = new SignupAction();
        signupAction.setServletRequest(request);
        signupAction.setServletResponse(response);

        assertEquals("SUCCESS", signupAction.sendRequestToSamlIdP());

        ArgumentCaptor<Cookie> cookie = ArgumentCaptor.forClass(Cookie.class);
        verify(response).addCookie(cookie.capture());
        assertEquals(OneLoginOidc.STATE_COOKIE, cookie.getValue().getName());
        assertTrue(cookie.getValue().isHttpOnly());

        ArgumentCaptor<String> redirect = ArgumentCaptor.forClass(String.class);
        verify(response).sendRedirect(redirect.capture());
        assertTrue(redirect.getValue(), redirect.getValue().startsWith(issuer + "/auth?client_id=" + CLIENT_ID));
        assertTrue(redirect.getValue(), redirect.getValue().contains("scope=openid%20email%20profile%20groups"));
        String state = java.net.URLDecoder.decode(redirect.getValue().replaceAll(".*[?&]state=([^&]*).*", "$1"), StandardCharsets.UTF_8);
        BasicDBObject parsedState = BasicDBObject.parse(new String(Base64.getDecoder().decode(state), StandardCharsets.UTF_8));
        assertEquals(String.valueOf(ACCOUNT_ID), parsedState.getString("accountId"));
        assertEquals(cookie.getValue().getValue(), parsedState.getString("nonce"));
    }

    @Test
    public void callbackSignsInWithTheMappedRole() throws Exception {
        String email = "john@" + DOMAIN;
        UsersDao.instance.getMCollection().deleteMany(Filters.eq(User.LOGIN, email));
        userInfoJson = "{\"sub\":\"1\",\"email\":\"" + email + "\",\"preferred_username\":\"john\",\"groups\":[\"akto-admins\",\"engineering\"]}";
        HttpServletResponse response = mock(HttpServletResponse.class);

        assertEquals("SUCCESS", callback(NONCE, response).registerViaOneLoginOidc());
        verify(response, never()).sendRedirect("/login");

        User user = UsersDao.instance.findOne(Filters.eq(User.LOGIN, email));
        assertNotNull(user);
        assertTrue(user.getSignupInfoMap().containsKey(ConfigType.ONELOGIN_OIDC.name()));
        RBAC rbac = RBACDao.instance.findOne(Filters.and(Filters.eq(RBAC.USER_ID, user.getId()), Filters.eq(RBAC.ACCOUNT_ID, ACCOUNT_ID)));
        assertTrue(String.valueOf(rbac.getScopeRoleMapping()), rbac.getScopeRoleMapping().containsValue(Role.ADMIN.name()));
    }

    @Test
    public void callbackFromAnotherBrowserIsRejected() throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);

        assertEquals("ERROR", callback("other-nonce", response).registerViaOneLoginOidc());
        verify(response).sendRedirect("/login");
        assertEquals("the code must not be exchanged", 0, tokenRequests.get());
    }

    @Test
    public void userFromAnotherDomainIsRejected() throws Exception {
        String email = "mallory@other-company.com";
        userInfoJson = "{\"sub\":\"2\",\"email\":\"" + email + "\",\"groups\":[\"akto-admins\"]}";
        HttpServletResponse response = mock(HttpServletResponse.class);

        assertEquals("ERROR", callback(NONCE, response).registerViaOneLoginOidc());
        verify(response).sendRedirect("/login?error=unauthorized");
        assertNull(UsersDao.instance.findOne(Filters.eq(User.LOGIN, email)));
    }

    @Test
    public void addingAnIssuerWithoutOpenIdConfigurationIsRefused() {
        ConfigsDao.instance.getMCollection().deleteMany(Filters.eq("configType", ConfigType.ONELOGIN_OIDC.name()));
        SSOConfigsDao.instance.getMCollection().drop();
        OneLoginOidcSsoAction action = new OneLoginOidcSsoAction();
        action.setIssuerUrl("https://127.0.0.1:1/oidc/2");
        action.setClientId(CLIENT_ID);
        action.setClientSecret(CLIENT_SECRET);
        action.setRedirectUri("https://akto.example.com" + OneLoginOidc.CALLBACK_PATH);

        assertEquals("ERROR", action.addOneLoginOidcSso());
        assertTrue(String.valueOf(action.getActionErrors()), action.getActionErrors().iterator().next().startsWith("Couldn't read the OpenID configuration"));
        assertNull(OneLoginOidcConfig.findByAccountId(ACCOUNT_ID));
    }

    @Test
    public void groupsAreReadFromAnArrayOrASemicolonDelimitedString() {
        assertEquals(java.util.Arrays.asList("Admins", "Devs"),
                OneLoginOidc.groups(Collections.singletonMap("groups", java.util.Arrays.asList("Admins", "Devs"))));
        assertEquals(java.util.Arrays.asList("Admins", "Devs"), OneLoginOidc.groups(Collections.singletonMap("groups", "Admins; Devs;")));
        assertEquals(java.util.Arrays.asList("Admins", "Devs"),
                OneLoginOidc.groups(Collections.singletonMap("groups", Collections.singletonList("Admins;Devs"))));
        assertNull(OneLoginOidc.groups(Collections.singletonMap("email", "jane@" + DOMAIN)));
    }

    @Test
    public void endpointsOnAnotherHostAreRefused() {
        oneLogin.createContext("/foreign/.well-known/openid-configuration", exchange -> respond(exchange, 200,
                "{\"authorization_endpoint\":\"" + issuer + "/auth\",\"token_endpoint\":\"http://attacker.example/token\","
                        + "\"userinfo_endpoint\":\"" + issuer + "/me\"}"));
        String foreignIssuer = issuer.replace("/oidc/2", "/foreign");
        try {
            OneLoginOidc.discover(foreignIssuer);
            org.junit.Assert.fail("a token endpoint on another host must be refused");
        } catch (Exception e) {
            assertTrue(e.getMessage(), e.getMessage().contains("token_endpoint"));
        }
    }

    @Test
    public void appSetToPostAuthenticationStillSignsIn() throws Exception {
        tokenEndpointAcceptsPostOnly = true;
        String email = "post-auth@" + DOMAIN;
        UsersDao.instance.getMCollection().deleteMany(Filters.eq(User.LOGIN, email));
        userInfoJson = "{\"sub\":\"3\",\"email\":\"" + email + "\",\"groups\":[\"engineering\"]}";
        HttpServletResponse response = mock(HttpServletResponse.class);

        assertEquals("SUCCESS", callback(NONCE, response).registerViaOneLoginOidc());
        verify(response, never()).sendRedirect("/login");
        assertEquals("Basic is rejected, then POST succeeds", 2, tokenRequests.get());
        assertNotNull(UsersDao.instance.findOne(Filters.eq(User.LOGIN, email)));
    }
}
