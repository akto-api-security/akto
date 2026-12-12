package com.akto.filter;

import com.akto.action.AccessTokenAction;
import com.akto.action.ProfileAction;
import com.akto.action.SignupAction;
import com.akto.dao.ApiTokensDao;
import com.akto.dao.SignupDao;
import com.akto.dao.UsersDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.database_abstractor_authenticator.JwtAuthenticator;
import com.akto.dto.ApiToken;
import com.akto.dto.ApiToken.Utility;
import com.akto.dto.SignupUserInfo;
import com.akto.dto.User;
import com.akto.dto.billing.Organization;
import com.akto.listener.InitializerListener;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.DashboardMode;
import com.akto.util.McpOAuthUtils;
import com.akto.utils.JWT;
import com.akto.utils.ReportRenderToken;
import com.akto.utils.Token;
import com.mongodb.BasicDBObject;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.apache.commons.lang3.StringUtils;
import com.akto.util.enums.GlobalEnums;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

// This is the first filter which will hit for every request to server
// First checks if the access token is valid or not (from header)
// If not then checks if it can generate valid access token using the refresh token
// Adds the access token to response header
// Using the username from the access token it sets the user details in session to be used by other filters/action
public class UserDetailsFilter implements Filter {

    private static final LoggerMaker logger = new LoggerMaker(UserDetailsFilter.class, LogDb.DASHBOARD);
    public static final String LOGIN_URI = "/login";
    public static final String API_URI = "/api";
    // Called by the frontend in the background to refresh the access token; not a page to return to after login
    private static final String ACCESS_TOKEN_URI = "/dashboard/accessToken";

    private static void setSession(HttpSession session, String username, String signedUp){
        session.setAttribute("username", username);
        session.setAttribute("login", Context.now());
        session.setAttribute("signedUp", signedUp);
    }

    // The report token names an account; it is only trusted while the user still belongs to that account.
    private static User findUserInAccount(String username, int accountId) {
        if (username == null || username.isEmpty()) return null;
        User user = UsersDao.instance.findOne("login", username);
        if (user == null || user.getAccounts() == null || !user.getAccounts().containsKey(String.valueOf(accountId))) {
            return null;
        }
        return user;
    }

    // The PDF printer sends no cookies, so its session lasts one request.
    private static void doFilterInOneRequestSession(HttpSession session, ServletRequest request, ServletResponse response,
                                                    FilterChain filterChain) throws IOException, ServletException {
        try {
            filterChain.doFilter(request, response);
        } finally {
            try {
                session.invalidate();
            } catch (IllegalStateException ignored) {
            }
        }
    }

    /**
     * Weekly report printing: the PDF printer opens the report page with a short-lived ReportRenderToken
     * instead of a login. It reaches only that page and the APIs it calls, for the one account in the token.
     */
    private static void filterWithReportRenderToken(String token, String requestURI, HttpServletRequest request,
                                                    HttpServletResponse response, FilterChain filterChain) throws IOException, ServletException {
        if (!ReportRenderToken.isAllowedPath(requestURI)) {
            logger.warnAndAddToDb("Report render token rejected for " + requestURI);
            response.sendError(403);
            return;
        }
        User user;
        int accountId;
        CONTEXT_SOURCE contextSource;
        try {
            Claims claims = ReportRenderToken.verify(token);
            if (claims == null) {
                response.sendError(403);
                return;
            }
            accountId = (Integer) claims.get("accountId");
            contextSource = CONTEXT_SOURCE.valueOf(((String) claims.get("contextSource")).toUpperCase());
            user = findUserInAccount((String) claims.get("username"), accountId);
        } catch (Exception e) {
            logger.warnAndAddToDb("Invalid report render token: " + e.getMessage());
            response.sendError(403);
            return;
        }
        if (user == null) {
            response.sendError(403);
            return;
        }

        Context.contextSource.set(contextSource);
        Context.accountId.set(accountId);
        Context.userId.set(user.getId());
        HttpSession session = request.getSession(true);
        session.setAttribute("user", user);
        session.setAttribute("accountId", accountId);
        setSession(session, user.getLogin(), "true");
        // The page needs what a logged-in page load gets (account, plan, features)
        if (!requestURI.startsWith(API_URI) && !ProfileAction.executeMeta1(null, user, request, response)) {
            session.invalidate();
            response.sendError(403);
            return;
        }
        doFilterInOneRequestSession(session, request, response, filterChain);
    }

    @Override
    public void init(FilterConfig filterConfig) { }

    @Override
    public void destroy() {}

    private void redirectIfNotLoginURI(FilterChain filterChain, HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse) throws IOException, ServletException {

        if (httpServletRequest.getRequestURI().contains(API_URI)) {
            httpServletResponse.sendError(403);
            return ;
        }

        if (!httpServletRequest.getRequestURI().contains(LOGIN_URI) && !httpServletRequest.getRequestURI().contains("/auth/login") && !httpServletRequest.getRequestURI().contains("api/googleConfig")) {

            boolean isSetupLink = "/dashboard/setup".equalsIgnoreCase(httpServletRequest.getRequestURI());
            // A background token refresh must not carry a return path: its login state would then differ from the
            // user's own login state, and replacing the shared Auth0 state cookie would fail the user's callback
            boolean isAccessTokenRefresh = SignupAction.AUTH0_LOGIN_FIX_ENABLED && ACCESS_TOKEN_URI.equals(httpServletRequest.getRequestURI());
            // Keep the query string so the consent page survives login
            String queryString = httpServletRequest.getQueryString();
            String target = httpServletRequest.getRequestURI() + (queryString == null ? "" : "?" + queryString);
            String redirectParam = (isSetupLink || isAccessTokenRefresh) ? "" : ("?redirect_uri=" + URLEncoder.encode(target, StandardCharsets.UTF_8));
            httpServletResponse.sendRedirect(LOGIN_URI+redirectParam);
            return;
        }
        filterChain.doFilter(httpServletRequest, httpServletResponse);
    }

    private void rejectNoAccount(HttpServletRequest request, HttpServletResponse response) throws IOException {
        logger.errorAndAddToDb("Signed-in user has no account: " + request.getRequestURI());
        if (request.getRequestURI().contains(API_URI)) {
            response.sendError(403);
            return;
        }
        response.sendRedirect(LOGIN_URI + "?error=no_account");
    }

    public static final String ACCOUNT_ID = "accountId";
    
    //TODO: logout if user in access-token is not the same as the user in cookie
    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        HttpServletRequest httpServletRequest= (HttpServletRequest) servletRequest;
        HttpServletResponse httpServletResponse = (HttpServletResponse) servletResponse;
        String accessTokenFromResponse = httpServletResponse.getHeader(AccessTokenAction.ACCESS_TOKEN_HEADER_NAME);
        String accessTokenFromRequest = httpServletRequest.getHeader(AccessTokenAction.ACCESS_TOKEN_HEADER_NAME);
        String contextSourceFromRequest = httpServletRequest.getHeader(AccessTokenAction.CONTEXT_SOURCE_HEADER);

        String aktoSessionTokenFromRequest = httpServletRequest.getHeader(AccessTokenAction.AKTO_SESSION_TOKEN);

        String requestURI = httpServletRequest.getRequestURI();

        // get api key header
        String apiKey = httpServletRequest.getHeader("X-API-KEY");
        String accessToken;

        String accessTokenForMcpRequest = httpServletRequest.getHeader("x-akto-mcp-token");

        // if api key present then check if valid api key or not and generate access token
        // else find access token from request header
        boolean apiKeyFlag = apiKey != null;
        Utility utility = null;

        HttpSession session = httpServletRequest.getSession(false);
        if(StringUtils.isEmpty(contextSourceFromRequest)){
            Context.contextSource.set(GlobalEnums.CONTEXT_SOURCE.API);
        } else {
            try {
                Context.contextSource.set(GlobalEnums.CONTEXT_SOURCE.valueOf(contextSourceFromRequest.toUpperCase()));
            } catch (Exception e) {
                Context.contextSource.set(GlobalEnums.CONTEXT_SOURCE.API);
            }
        }

        if(StringUtils.isNotEmpty(aktoSessionTokenFromRequest) && httpServletRequest.getRequestURI().contains("agent")){
            try {
                Jws<Claims> claims = JwtAuthenticator.authenticate(aktoSessionTokenFromRequest);
                Context.accountId.set((int) claims.getBody().get("accountId"));
            } catch (Exception e) {
                e.printStackTrace();
                httpServletResponse.sendError(403);
                return;
            }
        }

        if(accessTokenForMcpRequest != null && !accessTokenForMcpRequest.isEmpty()) {
            try {
                Jws<Claims> claims = JwtAuthenticator.authenticate(accessTokenForMcpRequest);
                int accountId = (int) claims.getBody().get("accountId");
                String contextSource = (String) claims.getBody().get("contextSource");
                CONTEXT_SOURCE contextSourceEnum = CONTEXT_SOURCE.valueOf(contextSource.toUpperCase());
                String authRole = (String) claims.getBody().get("auth_role");
                String username = (String) claims.getBody().get("username");
                session = httpServletRequest.getSession(true);
                if(username == null || username.isEmpty()) {
                    httpServletResponse.sendError(403);
                    return;
                }
                if(authRole != null && authRole.equalsIgnoreCase("mcp") && contextSourceEnum != null && accountId > 0) {
                    Context.contextSource.set(contextSourceEnum);
                    Context.accountId.set(accountId);
                    User user = UsersDao.instance.findOne("login", username);
                    // The accountId claim is only trusted while the user still belongs to that account
                    if(user == null || user.getAccounts() == null || !user.getAccounts().containsKey(String.valueOf(accountId))) {
                        httpServletResponse.sendError(403);
                        return;
                    }
                    // OAuth tokens (client_id claim) may only call the APIs the MCP tools use
                    if(claims.getBody().get("client_id") != null && !McpOAuthUtils.isToolEndpoint(httpServletRequest.getRequestURI())) {
                        httpServletResponse.sendError(403);
                        return;
                    }
                    session.setAttribute("user", user);
                    session.setAttribute(McpOAuthUtils.SESSION_MCP_TOKEN_AUTH, Boolean.TRUE);
                    session.setAttribute("accountId", accountId);
                    setSession(session, username, "false");
                    Context.userId.set(user.getId());
                    try {
                        filterChain.doFilter(servletRequest, servletResponse);
                    } finally {
                        // MCP clients send no cookies, so end the session instead of keeping it
                        try {
                            session.invalidate();
                        } catch (IllegalStateException ignored) {
                        }
                    }
                    return;
                } else {
                    httpServletResponse.sendError(403);
                    return;
                }
            } catch (Exception e) {
                e.printStackTrace();
                httpServletResponse.sendError(403);
                return;
            }
        }

        String reportRenderToken = httpServletRequest.getHeader(ReportRenderToken.HEADER);
        if (StringUtils.isNotEmpty(reportRenderToken)) {
            filterWithReportRenderToken(reportRenderToken, requestURI, httpServletRequest, httpServletResponse, filterChain);
            return;
        }

        if (apiKeyFlag) {
            // For apiKey sessions we want to start fresh. Hence, delete any existing session and create new one
            if (session != null) session.invalidate();
            session = httpServletRequest.getSession(true);

            if (endPointBlockedForApiToken(requestURI)) {
                httpServletResponse.sendError(403);
                return;
            }
            // check if valid key for path
            ApiToken apiToken = ApiTokensDao.instance.findByKey(apiKey);
            if (apiToken == null) {
                httpServletResponse.sendError(403);
                return;
            } else {
                boolean allCondition = apiToken.getUtility().getAccessList().contains(ApiToken.FULL_STRING_ALLOWED_API);
                boolean pathCondition = apiToken.getUtility().getAccessList().contains(requestURI);
                if (!(allCondition || pathCondition)) {
                    httpServletResponse.sendError(403);
                    return;
                }
            }
            Context.accountId.set(apiToken.getAccountId());
            utility = apiToken.getUtility();

            // convert apiKey to accessToken
            try {
                accessToken = Token.generateAccessToken(apiToken.getUsername(),"true");
            } catch (Exception e) {
                e.printStackTrace();
                httpServletResponse.sendError(403);
                return;
            }

        } else {
            if ("null".equalsIgnoreCase(accessTokenFromRequest)) {
                accessTokenFromRequest = null;
            }

            accessToken = accessTokenFromResponse;
            if (accessToken == null) {
                accessToken = accessTokenFromRequest;
            }
        }

        String username, signedUp;

        try {
            Jws<Claims> jws = JWT.parseJwt(accessToken, "/home/avneesh/Desktop/akto/dashboard/public.pem");
            username = jws.getBody().get("username").toString();
            signedUp = jws.getBody().get("signedUp").toString();
        } catch (Exception e) {
             if (requestURI.contains(API_URI)) {
                 ((HttpServletResponse) servletResponse).sendError(403);
                 return ;
             }
            Token token = AccessTokenAction.generateAccessTokenFromServletRequest(httpServletRequest);
            if (token == null) {
                Cookie cookie = AccessTokenAction.generateDeleteCookie();
                logger.debug("resetting refresh token cookie");
                httpServletResponse.addCookie(cookie);
                if (accessTokenFromRequest != null) {
                    httpServletResponse.sendError(403);
                    return ;
                }
                redirectIfNotLoginURI(filterChain,httpServletRequest,httpServletResponse);
                return ;
            }
            username = token.getUsername();
            signedUp = token.getSignedUp();
            accessToken = token.getAccessToken();
            httpServletResponse.setHeader(AccessTokenAction.ACCESS_TOKEN_HEADER_NAME, accessToken);
        }

        if (username == null || signedUp == null) {
            redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
            return ;
        }

        // session will be non-null for external API Key requests and when session data has not been deleted
        if (session == null ) {
            logger.debug("Session expired");
            Token tempToken = AccessTokenAction.generateAccessTokenFromServletRequest(httpServletRequest);
            // If we are able to extract token from Refresh Token then this means RT is valid and new session can be created
            if (tempToken== null) {
                redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
                return;
            }
            session = httpServletRequest.getSession(true);
            setSession(session, username, signedUp);
            logger.debug("New session created");
        }

        // only for access-token based auth we check if session is valid or not
        if (!apiKeyFlag) {
            Object usernameObj = session.getAttribute("username");
            if (usernameObj == null) {// dashboard restart case
                //token checks already processed above (if not valid user, will be redirected to login page)
                session.setAttribute("username", username);
                session.setAttribute("login", Context.now());
                session.setAttribute("signedUp", signedUp);
                usernameObj = username;
            }
            if (!Objects.equals(usernameObj, username)) {
                redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
                return ;
            }

            try {
                int loginTime = (int) session.getAttribute("login");
                Object logoutObj =  session.getAttribute("logout");
                if (logoutObj != null) {
                    int logoutTime = (int) logoutObj;
                    if (logoutTime > loginTime) {
                        redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
                        return ;
                    }
                }else{
                    //logger.debug("Logout object not found");
                }
            } catch (Exception ignored) {
                redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
                return ;
            }
        }

        session.setAttribute(AccessTokenAction.ACCESS_TOKEN_HEADER_NAME, accessToken);
        if (utility != null) session.setAttribute("utility", utility+""); // todo: replace with enum (here and haraction)

        User user = (User) session.getAttribute("user");
        boolean isSignedUp = "true".equalsIgnoreCase(signedUp);

        boolean setupPathCondition = requestURI.startsWith("/dashboard/setup");
        boolean dashboardWithoutSetupCondition = requestURI.startsWith("/dashboard") && !setupPathCondition;

        if (setupPathCondition && !isSignedUp) {
            SignupUserInfo signupUserInfo = SignupDao.instance.findOne("user.login", username);
            if (signupUserInfo == null) {
                redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
                return ;
            }
            user = signupUserInfo.getUser();
            session.setAttribute("user", user);

            int step = 1;
            if (StringUtils.isEmpty(signupUserInfo.getCompanyName())) {
                step = 1;
            } else if (StringUtils.isEmpty(signupUserInfo.getTeamName())) {
                step = 2;
            } else if (signupUserInfo.getEmailInvitations() == null) {
                step = 3;
            }
            User signupUserInfoUser = signupUserInfo.getUser();
            BasicDBObject infoObj =
                    new BasicDBObject("username", signupUserInfoUser.getName())
                            .append("email", signupUserInfoUser.getLogin())
                            .append("companyName", signupUserInfo.getCompanyName())
                            .append("teamName", signupUserInfo.getTeamName())
                            .append("formVersion", 1)
                            .append("step", step);

            servletRequest.setAttribute("signupInfo", infoObj);
        } else if ((dashboardWithoutSetupCondition || httpServletRequest.getRequestURI().startsWith("/api")) && isSignedUp) {

            // if no user details in the session, ask from DB
            // TODO: if session info is too old, then also fetch from DB
            if (user == null || !username.equals(user.getLogin())) {
                user = UsersDao.instance.findOne("login", username);
                if (user == null) {
                    redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
                    return ;
                }
                session.setAttribute("user", user);
                session.setAttribute("username", user.getLogin());
                String accountId = Context.accountId.get() == null ? user.findAnyAccountId() : (""+Context.accountId.get());
                if (accountId == null) {
                    rejectNoAccount(httpServletRequest, httpServletResponse);
                    return ;
                }
                session.setAttribute(ACCOUNT_ID, accountId);
            }
            Object accountIdObj = session.getAttribute(ACCOUNT_ID);
            String accountIdStr = accountIdObj == null ? null : accountIdObj+"";

            if (StringUtils.isEmpty(accountIdStr)) {
                accountIdStr = httpServletRequest.getHeader("account");
            }
            if (StringUtils.isNotEmpty(accountIdStr)) {
                int accountId = Integer.parseInt(accountIdStr);
                if (accountId > 0) {
                    if(user.getAccounts().containsKey(accountIdStr)) {
                        Context.accountId.set(accountId);
                        //logger.debug("choosing account: " + accountIdStr);
                    } else {

                        accountIdStr = user.findAnyAccountId();
                        if (accountIdStr == null) {
                            rejectNoAccount(httpServletRequest, httpServletResponse);
                            return ;
                        }

                        accountId = Integer.parseInt(accountIdStr);

                        Context.accountId.set(accountId);
                        session.setAttribute(ACCOUNT_ID, accountId);

                    }
                }
            }
            if (accessTokenFromRequest == null && !ProfileAction.executeMeta1(utility, user, httpServletRequest, httpServletResponse)) {
                rejectNoAccount(httpServletRequest, httpServletResponse);
                return;
            }
        } else {
            redirectIfNotLoginURI(filterChain, httpServletRequest, httpServletResponse);
            return ;
        }

        if (DashboardMode.isOnPremDeployment() &&
                httpServletRequest.getRequestURI().contains(API_URI)) {
            int accountId = Context.accountId.get();
            Organization organization = OrganizationsDao.instance.findOneByAccountId(accountId);

            /*
             * In case org is not present, it is recreated on login.
             */
            if (organization != null && organization.checkExpirationWithAktoSync()) {

                // attempt to sync with billing once more
                organization = InitializerListener.fetchAndSaveFeatureWiseAllowed(organization);
                if (organization.checkExpirationWithAktoSync()) {
                    httpServletResponse.sendError(403);
                    return;
                }
            }

        }

        filterChain.doFilter(servletRequest, servletResponse);
    }

    public boolean endPointBlockedForApiToken(String endpoint) {
        if (endpoint.startsWith("/dashboard")) {
            return true;
        }

        List<String> blockedList = new ArrayList<>();
        blockedList.add("/api/inviteUsers");
        blockedList.add("/api/logout");
        blockedList.add("/api/getPostmanCredential");
        blockedList.add("/api/addApiToken");
        blockedList.add("/api/deleteApiToken");
        blockedList.add("/api/fetchApiTokens");

        return blockedList.contains(endpoint);
    }
}
