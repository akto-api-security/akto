package com.akto.action;

import static com.akto.dao.MCollection.SET;
import static com.akto.filter.UserDetailsFilter.LOGIN_URI;
import static com.mongodb.client.model.Filters.eq;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Updates;

import com.akto.dao.AccountsDao;
import com.akto.dao.ConfigsDao;
import com.akto.dao.CustomRoleDao;
import com.akto.dao.PendingInviteCodesDao;
import com.akto.dao.RBACDao;
import com.akto.dao.SSOConfigsDao;
import com.akto.dao.SignupDao;
import com.akto.dao.UsersDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.dto.Account;
import com.akto.dto.Config;
import com.akto.dto.Config.ConfigType;
import com.akto.dto.Config.OneLoginOidcConfig;
import com.akto.dto.CustomRole;
import com.akto.dto.PendingInviteCode;
import com.akto.dto.RBAC;
import com.akto.dto.SignupInfo;
import com.akto.dto.SignupUserInfo;
import com.akto.dto.User;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.dto.sso.SAMLConfig;
import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.listener.InitializerListener;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.mixpanel.AktoMixpanel;
import com.akto.notifications.slack.NewUserJoiningAlert;
import com.akto.notifications.slack.SlackAlerts;
import com.akto.notifications.slack.SlackSender;
import com.akto.notifications.slack.UserBlockedDomainNotAllowedAlert;
import com.akto.usage.UsageMetricCalculator;
import com.akto.util.DashboardMode;
import com.akto.util.LoginRedirectUtils;
import com.akto.util.Util;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.util.http_request.CustomHttpRequest;
import com.akto.utils.AlertUtils;
import com.akto.utils.Auth0;
import com.akto.utils.GithubLogin;
import com.akto.utils.JWT;
import com.akto.utils.OktaLogin;
import com.akto.utils.billing.OrganizationUtils;
import com.akto.utils.crons.OrganizationCache;
import com.akto.utils.sso.CustomSamlSettings;
import com.akto.utils.sso.OneLoginOidc;
import com.akto.util.Pair;
import com.akto.utils.SsoRoleMapping;
import com.akto.utils.Utils;
import com.akto.utils.sso.SsoUtils;
import com.auth0.IdentityVerificationException;
import com.auth0.Tokens;
import com.auth0.jwk.Jwk;
import com.auth0.jwk.JwkProvider;
import com.auth0.jwk.UrlJwkProvider;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.auth0.jwt.interfaces.JWTVerifier;
import com.mongodb.BasicDBObject;
import com.onelogin.saml2.Auth;
import com.onelogin.saml2.settings.Saml2Settings;
import com.opensymphony.xwork2.Action;
import com.slack.api.Slack;
import com.slack.api.methods.SlackApiException;
import com.slack.api.methods.request.oauth.OAuthV2AccessRequest;
import com.slack.api.methods.request.users.UsersIdentityRequest;
import com.slack.api.methods.response.oauth.OAuthV2AccessResponse;
import com.slack.api.methods.response.users.UsersIdentityResponse;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import lombok.Setter;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.util.*;
import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.apache.struts2.interceptor.ServletRequestAware;
import org.apache.struts2.interceptor.ServletResponseAware;
import org.bson.conversions.Bson;
import org.json.JSONObject;

public class SignupAction implements Action, ServletResponseAware, ServletRequestAware {

    private static final LoggerMaker logger = new LoggerMaker(SignupAction.class, LogDb.DASHBOARD);
    public static final String CHECK_INBOX_URI = "/check-inbox";
    public static final String BUSINESS_EMAIL_URI = "/business-email";
    public static final String ACCESS_REQUESTED_URI = "/access-requested";
    public static final String SSO_URL = "/sso-login";
    public static final String ACCESS_DENIED_ERROR = "access_denied";
    public static final String VERIFY_EMAIL_ERROR = "VERIFY_EMAIL";
    public static final String BUSINESS_EMAIL_REQUIRED_ERROR = "BUSINESS_EMAIL_REQUIRED";
    // sent by the Auth0 post-login Action when the email domain is not on the allowed list
    public static final String DOMAIN_NOT_ALLOWED_ERROR = "DOMAIN_NOT_ALLOWED";
    public static final String ERROR_STR = "error";
    public static final String ERROR_DESCRIPTION = "error_description";
    // Kill switch for the Auth0 login state fix (no return path on token refresh + one login retry on callback failure).
    // On by default; set AKTO_AUTH0_LOGIN_FIX_DISABLED=true and restart to restore the previous behaviour.
    public static final boolean AUTH0_LOGIN_FIX_ENABLED = !"true".equalsIgnoreCase(System.getenv("AKTO_AUTH0_LOGIN_FIX_DISABLED"));
    // Marks that a failed Auth0 callback already restarted the login once, so a second failure can't loop
    private static final String AUTH0_RETRY_COOKIE = "akto_auth0_retry";
    private static final int AUTH0_RETRY_COOKIE_MAX_AGE = 60;


    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    String code;
    String state;
    public String registerViaSlack() {
        if (!DashboardMode.isOnPremDeployment()) return Action.ERROR.toUpperCase();
        String codeFromSlack = code;
        code = "err";
        logger.debug(code+ " " +state);

        Config.SlackConfig aktoSlackConfig = (Config.SlackConfig) ConfigsDao.instance.findOne("_id", "SLACK-ankush");

        if(aktoSlackConfig == null) {
            aktoSlackConfig = (Config.SlackConfig) ConfigsDao.instance.findOne("_id", "SLACK-ankush");
        }

        OAuthV2AccessRequest request = OAuthV2AccessRequest.builder()
                .clientId(aktoSlackConfig.getClientId())
                .code(codeFromSlack)
                .clientSecret(aktoSlackConfig.getClientSecret())
                .redirectUri(aktoSlackConfig.getRedirect_url()).build();

        try {
            OAuthV2AccessResponse response = Slack.getInstance().methods().oauthV2Access(request);
            String error = response.getError();

            if (error != null && error.length() > 0) {
                code = error;
            } else {

                OAuthV2AccessResponse.AuthedUser authedUser = response.getAuthedUser();

                String enterpriseName = "", enterpriseId = "", teamName = "", teamId = "";
                if (response.getEnterprise() != null) {
                    enterpriseId = response.getEnterprise().getId();
                    enterpriseName = response.getEnterprise().getName();
                }

                if (response.getTeam() != null) {
                    teamId = response.getTeam().getId();
                    teamName = response.getTeam().getName();
                }

                SignupInfo.SlackSignupInfo info =
                    new SignupInfo.SlackSignupInfo(
                        aktoSlackConfig.getId(),
                        response.isOk(),
                        response.getAppId(),
                        authedUser.getAccessToken(),
                        authedUser.getId(),
                        authedUser.getScope(),
                        authedUser.getTokenType(),
                        response.getScope(),
                        response.getTokenType(),
                        response.getAccessToken(),
                        response.getBotUserId(),
                        teamName,
                        teamId,
                        enterpriseName,
                        enterpriseId,
                        response.isEnterpriseInstall()
                );


                UsersIdentityRequest usersIdentityRequest = UsersIdentityRequest.builder().token(authedUser.getAccessToken()).build();
                UsersIdentityResponse usersIdentityResponse = Slack.getInstance().methods(info.getAuthedUserAccessToken()).usersIdentity(usersIdentityRequest);

                if (usersIdentityResponse.isOk()) {
                    UsersIdentityResponse.User slackUser = usersIdentityResponse.getUser();
                    String userName = slackUser.getName();
                    String userEmail = slackUser.getEmail();
                    String userSlackId = slackUser.getId();

                    if(userSlackId != null && !userSlackId.equalsIgnoreCase(info.getAuthedUserId())) {
                        throw new IllegalStateException("user id mismatch between slack identity and token authed user");
                    }

                    code = "";
                    createUserAndRedirect(userEmail, userName, info, 0, Config.ConfigType.SLACK.toString(),null);
                } else {
                    code = usersIdentityResponse.getError();
                }
            }

        } catch (IOException e) {
            code = e.getMessage();
        } catch (SlackApiException e) {
            code = e.getResponse().message();
        } catch (Exception e) {
            e.printStackTrace();
            code = e.getMessage();
        } finally {
            if (code.length() > 0) {
                return Action.ERROR.toUpperCase();
            } else {
                return Action.SUCCESS.toUpperCase();
            }
        }

    }

    private BasicDBObject getParsedState(){
        return BasicDBObject.parse(new String(java.util.Base64.getDecoder().decode(state)));
    }

    private String getErrorPageRedirectUrl(String url, BasicDBObject parsedState){
        url +=  parsedState != null && parsedState.containsKey("signupInvitationCode")? "?state=" + state : "";
        return url;
    }

    // Restarts the Auth0 login once when the callback fails verification, e.g. when another request replaced the
    // single Auth0 state cookie mid-login. The user is already signed in at Auth0, so the retry completes silently.
    private boolean restartAuth0Login(BasicDBObject parsedState, IdentityVerificationException e) throws IOException {
        if (!AUTH0_LOGIN_FIX_ENABLED) {
            return false;
        }
        boolean alreadyRetried = hasAuth0RetryCookie();
        boolean isInviteFlow = parsedState != null && parsedState.containsKey("signupInvitationCode");
        if (alreadyRetried || isInviteFlow) {
            logger.errorAndAddToDb(e, "[registerViaAuth0] Auth0 callback failed, not retrying. alreadyRetried: "
                    + alreadyRetried + ", inviteFlow: " + isInviteFlow);
            return false;
        }
        logger.infoAndAddToDb("[registerViaAuth0] Auth0 callback failed (" + e.getMessage() + "), restarting login once");
        servletResponse.addCookie(buildAuth0RetryCookie("1", AUTH0_RETRY_COOKIE_MAX_AGE));

        String returnPath = parsedState == null ? null
                : LoginRedirectUtils.safeReturnPath(parsedState.getString(LoginRedirectUtils.RETURN_PATH_STATE_KEY));
        String loginUrl = LOGIN_URI + (returnPath == null ? ""
                : "?redirect_uri=" + URLEncoder.encode(returnPath, StandardCharsets.UTF_8));
        servletResponse.sendRedirect(loginUrl);
        return true;
    }

    private boolean hasAuth0RetryCookie() {
        Cookie[] cookies = servletRequest.getCookies();
        if (cookies == null) {
            return false;
        }
        for (Cookie cookie : cookies) {
            if (AUTH0_RETRY_COOKIE.equals(cookie.getName())) {
                return true;
            }
        }
        return false;
    }

    private void clearAuth0RetryCookie() {
        if (hasAuth0RetryCookie()) {
            servletResponse.addCookie(buildAuth0RetryCookie("", 0));
        }
    }

    private static Cookie buildAuth0RetryCookie(String value, int maxAge) {
        Cookie cookie = new Cookie(AUTH0_RETRY_COOKIE, value);
        cookie.setMaxAge(maxAge);
        cookie.setHttpOnly(true);
        cookie.setPath("/");
        if ("true".equals(System.getenv("AKTO_HTTPS_FLAG"))) {
            cookie.setSecure(true);
        }
        return cookie;
    }

    // the email comes from the callback URL, so only well-formed emails are reported, once per email
    private void sendDomainNotAllowedAlert(String email) {
        if (InviteUserAction.EMAIL_PATTERN.matcher(email).matches() && AlertUtils.shouldSendAlert(email, DOMAIN_NOT_ALLOWED_ERROR)) {
            SlackSender.sendAlert(1_000_000, new UserBlockedDomainNotAllowedAlert(email, StringUtils.substringAfter(email, "@")), null, true);
        }
    }

    public String registerViaAuth0() throws Exception {
        logger.debugAndAddToDb("registerViaAuth0 called");
        String error = servletRequest.getParameter(ERROR_STR);
        String errorDescription = servletRequest.getParameter(ERROR_DESCRIPTION);
        BasicDBObject parsedState = getParsedState();
        if(StringUtils.isNotEmpty(error) || StringUtils.isNotEmpty(errorDescription)) {
            if(ACCESS_DENIED_ERROR.equals(error)) {
                if (StringUtils.startsWith(errorDescription, DOMAIN_NOT_ALLOWED_ERROR)) {
                    sendDomainNotAllowedAlert(StringUtils.substringAfter(errorDescription, DOMAIN_NOT_ALLOWED_ERROR + ":"));
                    servletResponse.sendRedirect(getErrorPageRedirectUrl(ACCESS_REQUESTED_URI, parsedState));
                    return SUCCESS;
                }
                switch (StringUtils.defaultString(errorDescription)){
                    case VERIFY_EMAIL_ERROR:
                        servletResponse.sendRedirect(getErrorPageRedirectUrl(CHECK_INBOX_URI, parsedState));
                        return SUCCESS;
                    case BUSINESS_EMAIL_REQUIRED_ERROR:
                        servletResponse.sendRedirect(getErrorPageRedirectUrl(BUSINESS_EMAIL_URI, parsedState));
                        return SUCCESS;
                    default:
                        return ERROR;
                }
            }
        }
        Tokens tokens;
        try {
            tokens = Auth0.getInstance().handle(servletRequest, servletResponse);
        } catch (IdentityVerificationException e) {
            // Covers InvalidRequestException: the browser's Auth0 state cookie was replaced by another login start
            if (restartAuth0Login(parsedState, e)) {
                return SUCCESS.toUpperCase();
            }
            throw e;
        }
        clearAuth0RetryCookie();
        String accessToken = tokens.getAccessToken();
        String refreshToken = tokens.getRefreshToken();
        String idToken = tokens.getIdToken();
        String[] split_string = idToken.split("\\.");
        String base64EncodedBody = split_string[1];

        JwkProvider provider = new UrlJwkProvider("https://" + Auth0.getDomain() + "/");
        DecodedJWT jwt = com.auth0.jwt.JWT.decode(idToken);
        Jwk jwk = provider.get(jwt.getKeyId());

        Algorithm algorithm = Algorithm.RSA256((RSAPublicKey) jwk.getPublicKey(), null);

        JWTVerifier verifier = com.auth0.jwt.JWT.require(algorithm)
                .withIssuer("https://" + Auth0.getDomain() + "/")
                .build();

        jwt = verifier.verify(idToken);

        String body = new String(java.util.Base64.getUrlDecoder().decode(base64EncodedBody));
        JSONObject jsonBody = new JSONObject(body);
        logger.debug(jsonBody.toString());
        String email = jsonBody.getString("email");
        String name = jsonBody.getString("name");

        SignupInfo.Auth0SignupInfo auth0SignupInfo = new SignupInfo.Auth0SignupInfo(accessToken, refreshToken,name, email);
        shouldLogin = "true";
        User user = UsersDao.instance.findOne(new BasicDBObject(User.LOGIN, email));
        if(user != null && user.getSignupInfoMap() != null && !user.getSignupInfoMap().containsKey(Config.ConfigType.AUTH0.name())){
            BasicDBObject setQ = new BasicDBObject(User.SIGNUP_INFO_MAP + "." +Config.ConfigType.AUTH0.name(), auth0SignupInfo);
            UsersDao.instance.getMCollection().updateOne(eq(User.LOGIN, email), new BasicDBObject(SET, setQ));
        }
        String decodedState = new String(java.util.Base64.getDecoder().decode(state));
        parsedState = BasicDBObject.parse(decodedState);
        returnPath = LoginRedirectUtils.safeReturnPath(parsedState.getString(LoginRedirectUtils.RETURN_PATH_STATE_KEY));

        if(parsedState.containsKey("signupInvitationCode")){
            // User clicked on signup link
            // Case 1: New user
            // Case 2: Existing user - Just add this new account to this user
            String signupInvitationCode = parsedState.getString("signupInvitationCode");
            Bson filter = Filters.eq(PendingInviteCode.INVITE_CODE, signupInvitationCode);
            PendingInviteCode pendingInviteCode = PendingInviteCodesDao.instance.findOne(filter);
            if (pendingInviteCode != null && pendingInviteCode.getInviteeEmailId().equals(email)) {
                PendingInviteCodesDao.instance.getMCollection().deleteOne(filter);

                // Extract scope-role mapping from invitation
                this.scopeRoleMapping = pendingInviteCode.getScopeRoleMapping();

                // Ensure complete mapping with NO_ACCESS for unassigned scopes
                logger.infoAndAddToDb("[registerViaAuth0] scopeRoleMapping before init: " + this.scopeRoleMapping);
                if (this.scopeRoleMapping == null || this.scopeRoleMapping.isEmpty()) {

                    this.scopeRoleMapping = RBAC.initializeScopeRoleMapping(this.scopeRoleMapping, inviteRoleOrMember(pendingInviteCode), pendingInviteCode.getAccountId(), email);
                    logger.infoAndAddToDb("[registerViaAuth0] scopeRoleMapping after init: " + this.scopeRoleMapping);
                }
                logger.infoAndAddToDb("[registerViaAuth0] scopeRoleMapping after ensuring complete: " + this.scopeRoleMapping);

                if(user != null){
                    AccountAction.addUserToExistingAccount(email, pendingInviteCode.getAccountId(), pendingInviteCode.getInviteeRole(),this.scopeRoleMapping);
                }
                createUserAndRedirect(email, name, auth0SignupInfo, pendingInviteCode.getAccountId(), Config.ConfigType.AUTH0.toString(), pendingInviteCode.getInviteeRole(), this.scopeRoleMapping);

                return SUCCESS.toUpperCase();
            } else if(pendingInviteCode == null){
                // invalid code
                code = "Please ask admin to invite you!";
                return ERROR.toUpperCase();
            } else {
                // invalid email
                code = "This invitation doesn't belong to you!";
                return ERROR.toUpperCase();
            }

        }else {
            this.scopeRoleMapping = RBAC.initializeScopeRoleMapping(this.scopeRoleMapping, RBAC.Role.MEMBER.name(), 0, email);
        }
        createUserAndRedirect(email, name, auth0SignupInfo, 0, Config.ConfigType.AUTH0.toString(), this.scopeRoleMapping);
        code = "";
        logger.debug("Executed registerViaAuth0");
        return SUCCESS.toUpperCase();
    }

    public String registerViaGoogle() {
        if (!DashboardMode.isOnPremDeployment()) return Action.ERROR.toUpperCase();
        // Implementation deleted.
        // Not present in the new workflows.
        return SUCCESS.toUpperCase();
    };

    String password;
    String email;
    String invitationCode;
    Map<String, String> scopeRoleMapping;

    // New user signup is blocked by default. Set env ALLOW_USER_SIGNUP=true to allow it.
    private static final boolean ALLOW_USER_SIGNUP = "true".equalsIgnoreCase(System.getenv("ALLOW_USER_SIGNUP"));

    public String registerViaEmail() {
        code = "";
        if (password != null ) {
            code = validatePassword(password);
            if (code != null) return ERROR.toUpperCase();
        } else {
            code = "Password can't be empty";
            return ERROR.toUpperCase();
        }
        // Email/password signup never proves the caller owns the mailbox. In SaaS only a signed invitation
        // (sent to that address) may create a user here; everyone else must sign up through SSO.
        if (DashboardMode.isSaasDeployment() && StringUtils.isEmpty(invitationCode)) {
            code = "Signup requires an invitation. Please sign in with SSO.";
            return ERROR.toUpperCase();
        }
        int invitedToAccountId = 0;
        String inviteeRole = null;
        this.scopeRoleMapping = null;
        if (!invitationCode.isEmpty()) {
            Jws<Claims> jws;
            try {
                jws = JWT.parseJwt(invitationCode, "");
            } catch (Exception e) {
                code = "Ask admin to invite you";
                return ERROR.toUpperCase();
            }

            String emailFromJwt = jws.getBody().get("email").toString();
            if (!emailFromJwt.equals(email)) {
                code = "Ask admin to invite you";
                return ERROR.toUpperCase();
            }

            Bson filter = Filters.eq(PendingInviteCode.INVITE_CODE, invitationCode);
            PendingInviteCode pendingInviteCode = PendingInviteCodesDao.instance.findOne(filter);

            if (pendingInviteCode == null) {
                code = "Ask admin to invite you. If you are already a user, please click on login";
                return ERROR.toUpperCase();
            }

            // deleting the invitation code
            PendingInviteCodesDao.instance.getMCollection().deleteOne(filter);
            invitedToAccountId = pendingInviteCode.getAccountId();
            inviteeRole = pendingInviteCode.getInviteeRole();

            // Extract scope-role mapping if available (new n:n mapping approach)
            this.scopeRoleMapping = pendingInviteCode.getScopeRoleMapping();

            // Ensure complete mapping with NO_ACCESS for unassigned scopes
            logger.infoAndAddToDb("[registerViaEmail] scopeRoleMapping before init: " + this.scopeRoleMapping);
            if (this.scopeRoleMapping == null || this.scopeRoleMapping.isEmpty()) {

                this.scopeRoleMapping = RBAC.initializeScopeRoleMapping(this.scopeRoleMapping, inviteRoleOrMember(pendingInviteCode), invitedToAccountId, email);
                logger.infoAndAddToDb("[registerViaEmail] scopeRoleMapping after init: " + this.scopeRoleMapping);
            }
            // Ensure all scopes are present with NO_ACCESS as default for unmapped scopes
            logger.infoAndAddToDb("[registerViaEmail] scopeRoleMapping after ensuring complete: " + this.scopeRoleMapping);

        } else {
            if (!InitializerListener.isSaas) {
                long countUsers = UsersDao.instance.getMCollection().countDocuments();
                if (countUsers > 0) {
                    code = "Ask admin to invite you";
                    return ERROR.toUpperCase();
                }
            }
        }
        User userExists = UsersDao.instance.findOne("login", email);
        SignupInfo.PasswordHashInfo signupInfo;
        if (userExists != null) {
            if (invitationCode.isEmpty()) {
                code = "This user already exists.";
                return ERROR.toUpperCase();
            } else {
                signupInfo = (SignupInfo.PasswordHashInfo) userExists.getSignupInfoMap().get(Config.ConfigType.PASSWORD + "-ankush");
                String salt = signupInfo.getSalt();
                String passHash = Integer.toString((salt + password).hashCode());
                if (!passHash.equals(signupInfo.getPasshash())) {
                    return Action.ERROR.toUpperCase();
                }

            }
        } else {
            String salt = "39yu";
            String passHash = Integer.toString((salt + password).hashCode());
            signupInfo = new SignupInfo.PasswordHashInfo(passHash, salt);
        }

        try {
            shouldLogin = "true";
            createUserAndRedirect(email, email, signupInfo, invitedToAccountId, "email", inviteeRole, this.scopeRoleMapping);
        } catch (IOException e) {
            e.printStackTrace();
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public String registerViaGithub() {
        logger.debug("registerViaGithub");
        if (!DashboardMode.isOnPremDeployment()) return Action.ERROR.toUpperCase();
        GithubLogin ghLoginInstance = GithubLogin.getInstance();
        if (ghLoginInstance == null) {
            return ERROR.toUpperCase();
        }
        logger.debug("Found github instance");
        Config.GithubConfig githubConfig = GithubLogin.getInstance().getGithubConfig();
        if (githubConfig == null) {
            return ERROR.toUpperCase();
        }
        logger.debug("Found github configuration");
        BasicDBObject params = new BasicDBObject();
        params.put("client_id", githubConfig.getClientId());
        params.put("client_secret", githubConfig.getClientSecret());
        params.put("code", this.code);
        params.put("scope", "user");
        logger.debug("Github code length: {}", this.code.length());
        try {
            String githubUrl = githubConfig.getGithubUrl();
            if (StringUtils.isEmpty(githubUrl)) githubUrl = "https://github.com";

            String githubApiUrl = githubConfig.getGithubApiUrl();
            if (StringUtils.isEmpty(githubApiUrl)) githubApiUrl = "https://api.github.com";

            if (githubApiUrl.endsWith("/")) githubApiUrl = githubApiUrl.substring(0, githubApiUrl.length() - 1);
            if (githubUrl.endsWith("/")) githubUrl = githubUrl.substring(0, githubUrl.length() - 1);

            logger.debug("Github URL: {}", githubUrl);
            logger.debug("Github API URL: {}", githubApiUrl);

            Map<String,Object> tokenData = CustomHttpRequest.postRequest(githubUrl + "/login/oauth/access_token", params);
            logger.debug("Post request to {} success", githubUrl);

            String accessToken = tokenData.get("access_token").toString();
            if (StringUtils.isEmpty(accessToken)){
                logger.debug("Access token empty");
            } else {
                logger.debug("Access token length: {}", accessToken.length());
            }

            String refreshToken = tokenData.getOrDefault("refresh_token", "").toString();
            if (StringUtils.isEmpty(refreshToken)){
                logger.debug("Refresh token empty");
            } else {
                logger.debug("Refresh token length: {}", refreshToken.length());
            }

            int refreshTokenExpiry = (int) Double.parseDouble(tokenData.getOrDefault("refresh_token_expires_in", "0").toString());
            Map<String,Object> userData = CustomHttpRequest.getRequest(githubApiUrl + "/user", "Bearer " + accessToken);
            logger.debug("Get request to {} success", githubApiUrl);

            List<Map<String, String>> emailResp = GithubLogin.getEmailRequest(accessToken);
            String username = userData.get("name").toString();
            String email = GithubLogin.getPrimaryGithubEmail(emailResp);
            if(email == null || email.isEmpty()) {
                email = username + "@sso";
            }
            logger.debug("username {}", username);
            SignupInfo.GithubSignupInfo ghSignupInfo = new SignupInfo.GithubSignupInfo(accessToken, refreshToken, refreshTokenExpiry, email, username);
            shouldLogin = "true";
            createUserAndRedirectWithDefaultRole(email, username, ghSignupInfo, 1000000, Config.ConfigType.GITHUB.toString(), null);
            code = "";
            logger.debug("Executed registerViaGithub");

        } catch (IOException e) {
            e.printStackTrace();
            logger.error(e.getMessage());
            return ERROR.toUpperCase();
        } catch (Exception e) {
            e.printStackTrace();
            logger.error(e.getMessage());
        }
        return SUCCESS.toUpperCase();
    }

    public String registerViaOkta() throws IOException {
        try {
            String oktaError = servletRequest.getParameter("error");
            if (!StringUtils.isEmpty(oktaError)) {
                logger.errorAndAddToDb("Okta returned an error on callback: " + oktaError + ", description: "
                        + servletRequest.getParameter("error_description"), LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
            Config.OktaConfig oktaConfig = null;
            if (DashboardMode.isOnPremDeployment()) {
                OktaLogin oktaLoginInstance = OktaLogin.getInstance();
                if (oktaLoginInstance == null) {
                    servletResponse.sendRedirect("/login");
                    return ERROR.toUpperCase();
                }
                try {
                    setAccountId(Integer.parseInt(state));
                } catch (NumberFormatException e) {
                    servletResponse.sendRedirect("/login");
                    return ERROR.toUpperCase();
                }
                oktaConfig = OktaLogin.getInstance().getOktaConfig();
            } else {
                BasicDBObject parsedState = BasicDBObject.parse(new String(java.util.Base64.getDecoder().decode(state)));
                setAccountId(Integer.parseInt(parsedState.getString("accountId")));
                Context.accountId.set(this.accountId);
                if (parsedState.containsKey("signupInvitationCode") && parsedState.containsKey("signupEmailId")) {
                    setSignupInvitationCode(parsedState.getString("signupInvitationCode"));
                    setSignupEmailId(parsedState.getString("signupEmailId"));
                    logger.infoAndAddToDb("Set signupInvitationCode: " + (this.signupInvitationCode != null ? "present" : "null") + ", signupEmailId: " + this.signupEmailId);
                } else {
                    logger.info("State does not contain signupInvitationCode or signupEmailId");
                }
                logger.info("Getting OktaConfig for accountId: " + this.accountId);
                oktaConfig = Config.getOktaConfig(this.accountId);
                logger.info("OktaConfig retrieved: " + (oktaConfig != null ? "found" : "null"));
            }
            if (oktaConfig == null) {
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
            String domainUrl = oktaConfig.getOAuthDomainUrl();

            BasicDBObject params = new BasicDBObject();
            params.put("grant_type", "authorization_code");
            params.put("code", this.code);
            params.put("client_id", oktaConfig.getClientId());
            params.put("client_secret", oktaConfig.getClientSecret());
            params.put("redirect_uri", oktaConfig.getRedirectUri());

            List<String> missingTokenParams = new ArrayList<>();
            for (Map.Entry<String, Object> param : params.entrySet()) {
                if (param.getValue() == null) {
                    missingTokenParams.add(param.getKey());
                }
            }
            if (!missingTokenParams.isEmpty()) {
                logger.errorAndAddToDb("Cannot exchange okta code, missing params: " + missingTokenParams
                        + ", accountId: " + this.accountId, LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }

            Map<String,Object> tokenData = CustomHttpRequest.postRequestEncodedType(domainUrl + "/token", params);
            String accessToken = tokenData.get("access_token").toString();
            String idToken = tokenData.get("id_token") != null ? tokenData.get("id_token").toString() : null;
            Map<String, Object> userInfo = CustomHttpRequest.getRequest(domainUrl + "/userinfo", "Bearer " + accessToken, false);
            String email = userInfo.get("email").toString();
            String username = userInfo.get("preferred_username").toString();
            logger.infoAndAddToDb("Trying to login with okta sso for email: " + email + ", accountId: " + accountId);
            String oktaUserId = userInfo.get("sub") != null ? userInfo.get("sub").toString() : null;
            if (!StringUtils.isEmpty(oktaConfig.getOrganizationDomain())) {
                String userDomain = email.contains("@") ? email.substring(email.indexOf('@') + 1) : null;
                if (!oktaConfig.isDomainAllowed(userDomain)) {
                    logger.errorAndAddToDb("Domain mismatch: user " + email + " attempted to access account " + accountId +
                        " with allowed domains " + oktaConfig.allowedDomainsForLog(), LogDb.DASHBOARD);
                    servletResponse.sendRedirect("/login?error=unauthorized");
                    return ERROR.toUpperCase();
                }
            }

            PendingInviteCode invite = takeMatchingInvite(email);
            if (invite != null) {
                accountId = invite.getAccountId();
                logger.info("Updated accountId from invite: " + accountId);
            }

            shouldLogin = "true";
            List<String> oktaGroups = resolveOktaGroups(oktaConfig, oktaUserId, accessToken, idToken, userInfo);
            Map<String, String> oktaGroupToAktoUserRoleMap = oktaConfig.getOktaGroupToAktoUserRoleMap();
            String resolvedRole = fetchOktaRole(oktaGroups, oktaGroupToAktoUserRoleMap);
            logger.infoAndAddToDb("[Okta SSO] email=" + email + ", username=" + username + ", oktaGroups=" + oktaGroups
                    + ", dashboardRole=" + resolvedRole);

            /*
             * Opt-in: with "remove access for users in none of the mapped groups" on, roles come from the explicit
             * group mapping the same way as every other SSO provider. Off (default), Okta logins work exactly as before.
             */
            Map<String, String> groupScopeRoleMapping = null;
            Map<String, Map<String, String>> oktaGroupToAktoScopeRoleMap = oktaConfig.getOktaGroupToAktoScopeRoleMap();
            if (oktaConfig.isRemoveAccessWithoutGroup() && accountId == oktaConfig.getAccountId() && oktaGroups != null) {
                groupScopeRoleMapping = SsoRoleMapping.rolesForLogin(email, accountId, oktaGroupToAktoUserRoleMap, oktaGroupToAktoScopeRoleMap,
                        oktaGroups, true, !oktaGroups.isEmpty());
            } else if (!oktaConfig.isRemoveAccessWithoutGroup() && accountId == oktaConfig.getAccountId()) {
                Context.accountId.set(accountId);
                groupScopeRoleMapping = SsoRoleMapping.productRoles(accountId, oktaGroupToAktoUserRoleMap, oktaGroupToAktoScopeRoleMap,
                        oktaGroups, (mapping, groups) -> resolveHighestPriorityRole(groups, mapping));
            }
            if (groupScopeRoleMapping != null) {
                boolean rolesChanged = SsoRoleMapping.auditRoleChange(email, accountId, groupScopeRoleMapping, "authorization-code/callback", servletRequest);
                this.scopeRoleMapping = groupScopeRoleMapping;
                createUserAndRedirect(email, username, new SignupInfo.OktaSignupInfo(accessToken, username), accountId, Config.ConfigType.OKTA.toString(), null, groupScopeRoleMapping);
                if (rolesChanged) SsoRoleMapping.clearUserCache(email, accountId);
            } else if (oktaConfig.isRemoveAccessWithoutGroup() && accountId == oktaConfig.getAccountId() && SsoRoleMapping.isExistingAdmin(email, accountId)) {
                createUserAndRedirect(email, username, new SignupInfo.OktaSignupInfo(accessToken, username), accountId, Config.ConfigType.OKTA.toString(), null, null);
            } else {
                createUserAndRedirect(email, username, new SignupInfo.OktaSignupInfo(accessToken, username), accountId, Config.ConfigType.OKTA.toString(), resolvedRole, this.scopeRoleMapping);
            }
            code = "";
        } catch (Exception e) {
            logger.errorAndAddToDb("Error while signing in via okta sso: " + e.getMessage(), LogDb.DASHBOARD);
            servletResponse.sendRedirect("/login");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public String fetchDefaultInviteRole(int accountId, String fallbackDefault){
        try {
            Context.accountId.set(accountId);
            CustomRole defaultRole = CustomRoleDao.instance.findOne(CustomRole.DEFAULT_INVITE_ROLE, true);
            if(defaultRole != null){
                return defaultRole.getName();
            }
        } catch(Exception e){
            logger.error("Error while setting default role to " + fallbackDefault);
        }
        return fallbackDefault;
    }

    private static final Map<String, String> OKTA_CONVENTION_ROLE_MAP = new java.util.LinkedHashMap<String, String>() {{
        put("akto_admin", RBAC.Role.ADMIN.name());
        put("akto_security_engineer", RBAC.Role.MEMBER.name());
        put("akto_developer", RBAC.Role.DEVELOPER.name());
        put("akto_guest", RBAC.Role.GUEST.name());
        put("akto_threat_engineer", RBAC.Role.THREAT_ENGINEER.name());
        put("akto_threat_viewer", RBAC.Role.THREAT_VIEWER.name());
    }};

    /** Normalize Okta group name for convention lookup: lowercase, spaces to underscores (e.g. "Akto Admin" -> "akto_admin"). */
    private static String normalizeGroupForConvention(String group) {
        if (group == null) return "";
        return group.toLowerCase().replace(' ', '_').trim();
    }

    /**
     * Resolves Akto user role from Okta group membership: custom {@code oktaGroupToAktoUserRoleMap} first, then convention.
     * Custom role names are supported in {@code oktaGroupToAktoUserRoleMap}; priority is derived from the custom role's baseRole.
     */
    private String resolveAktoRoleFromOktaGroupNames(List<String> groupNames, Map<String, String> oktaGroupToAktoUserRoleMap) {
        if (groupNames == null || groupNames.isEmpty()) {
            return RBAC.Role.MEMBER.name();
        }
        if (oktaGroupToAktoUserRoleMap != null && !oktaGroupToAktoUserRoleMap.isEmpty()) {
            String role = resolveHighestPriorityRole(groupNames, oktaGroupToAktoUserRoleMap);
            if (role != null) return role;
        }
        List<String> normalized = new ArrayList<>();
        for (String g : groupNames) {
            normalized.add(normalizeGroupForConvention(g));
        }
        String conventionRole = resolveHighestPriorityRole(normalized, OKTA_CONVENTION_ROLE_MAP);
        return conventionRole != null ? conventionRole : RBAC.Role.MEMBER.name();
    }

    /**
     * Fetches all Okta group names from the Okta Management API (GET /api/v1/groups).
     * Use when adding mappings from the dashboard (no user ID available). Requires API token.
     *
     * @param managementBaseUrl Okta Management API base URL (e.g. https://your-domain.okta.com)
     * @param apiToken          Okta API token (SSWS)
     * @return list of group names; empty list if any param is null/empty or on API failure
     */
    public static List<String> fetchAllOktaGroupNamesFromManagementApi(String managementBaseUrl, String apiToken) {
        if (StringUtils.isEmpty(managementBaseUrl) || StringUtils.isEmpty(apiToken)) {
            return Collections.emptyList();
        }
        String url = managementBaseUrl + "/api/v1/groups";
        String ssws = "SSWS " + apiToken;
        try {
            List<Map<String, Object>> groupsList = CustomHttpRequest.getRequestAsList(url, ssws);
            return extractOktaGroupNamesFromApiResponse(groupsList);
        } catch (Exception e) {
            logger.errorAndAddToDb("[Okta SSO] Failed to fetch Okta groups list: " + e.getMessage(), LogDb.DASHBOARD);
            return Collections.emptyList();
        }
    }

    /**
     * Fetches Okta group names for a user from the Okta Management API.
     * Call this when groups are not available in the access token (e.g. when the token scope does not include groups).
     *
     * @param managementBaseUrl Okta Management API base URL (e.g. https://your-domain.okta.com)
     * @param apiToken          Okta API token (SSWS)
     * @param oktaUserId        Okta user ID
     * @return list of group names; empty list if any param is null/empty or on API failure
     */
    public static List<String> fetchOktaGroupsFromManagementApi(String managementBaseUrl, String apiToken, String oktaUserId) {
        if (StringUtils.isEmpty(managementBaseUrl) || StringUtils.isEmpty(apiToken) || oktaUserId == null || oktaUserId.isEmpty()) {
            return Collections.emptyList();
        }
        String url = managementBaseUrl + "/api/v1/users/" + oktaUserId + "/groups";
        String ssws = "SSWS " + apiToken;
        try {
            List<Map<String, Object>> groupsList = CustomHttpRequest.getRequestAsList(url, ssws);
            return extractOktaGroupNamesFromApiResponse(groupsList);
        } catch (Exception e) {
            logger.errorAndAddToDb("[Okta SSO] Failed to fetch Okta groups for user " + oktaUserId + ": " + e.getMessage(), LogDb.DASHBOARD);
            return Collections.emptyList();
        }
    }

    /**
     * Resolves the caller's Okta group names once per login: uses the {@code groups} claim
     * already present in the access token JWT if Okta's authorization server was configured to
     * include it, then (only when {@code groupsFromIdToken} is on) the {@code groups} claim of the
     * ID token or, when Okta sent a thin ID token, of the userinfo response, and only falls back to
     * a Management API call (extra network round-trip, needs an API token) when none has groups.
     */
    List<String> resolveOktaGroups(Config.OktaConfig oktaConfig, String oktaUserId, String accessToken, String idToken,
                                   Map<String, Object> userInfo) {
        List<String> groupsFromJwt = extractGroupsFromAccessTokenJwt(accessToken);
        if (!groupsFromJwt.isEmpty()) {
            return groupsFromJwt;
        }
        if (oktaConfig.isGroupsFromIdToken()) {
            // the ID token and userinfo come straight from Okta over TLS, same trust as the access token above
            List<String> groupsFromIdToken = extractGroupsFromAccessTokenJwt(idToken);
            if (!groupsFromIdToken.isEmpty()) {
                return groupsFromIdToken;
            }
            List<String> groupsFromUserInfo = groupsFromUserInfo(userInfo);
            if (!groupsFromUserInfo.isEmpty()) {
                return groupsFromUserInfo;
            }
            logger.infoAndAddToDb("[Okta SSO] Groups from ID token is on, but neither the ID token nor userinfo has a groups claim"
                    + (idToken == null ? " (no ID token returned)" : "") + ". Check the Okta app's Groups claim filter.", LogDb.DASHBOARD);
        }
        if (StringUtils.isEmpty(oktaConfig.getManagementApiToken()) || oktaUserId == null) {
            return Collections.emptyList();
        }
        return fetchOktaGroupsFromManagementApi(
                oktaConfig.getManagementBaseUrl(), oktaConfig.getManagementApiToken(), oktaUserId);
    }

    /** The {@code groups} claim of an Okta userinfo response, if present. */
    private static List<String> groupsFromUserInfo(Map<String, Object> userInfo) {
        Object groups = userInfo == null ? null : userInfo.get("groups");
        if (!(groups instanceof List)) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        for (Object group : (List<?>) groups) {
            if (group != null) result.add(group.toString());
        }
        return result;
    }

    /** Reads the {@code groups} claim out of a JWT's (access or ID token) payload, if present. */
    private static List<String> extractGroupsFromAccessTokenJwt(String accessToken) {
        if (StringUtils.isEmpty(accessToken)) return Collections.emptyList();
        String[] parts = accessToken.split("\\.");
        if (parts.length < 2) return Collections.emptyList();
        try {
            String payloadJson = new String(java.util.Base64.getUrlDecoder().decode(parts[1]));
            JSONObject payload = new JSONObject(payloadJson);
            if (!payload.has("groups")) return Collections.emptyList();
            org.json.JSONArray groupsArray = payload.getJSONArray("groups");
            List<String> groups = new ArrayList<>();
            for (int i = 0; i < groupsArray.length(); i++) {
                groups.add(groupsArray.getString(i));
            }
            return groups;
        } catch (Exception e) {
            logger.errorAndAddToDb("[Okta SSO] Failed to parse groups claim from token: " + e.getMessage(), LogDb.DASHBOARD);
            return Collections.emptyList();
        }
    }

    private String fetchOktaRole(List<String> groups, Map<String, String> oktaGroupToAktoUserRoleMap) {
        if (groups.isEmpty()) {
            return RBAC.Role.MEMBER.name();
        }
        return resolveAktoRoleFromOktaGroupNames(groups, oktaGroupToAktoUserRoleMap);
    }

    private static List<String> extractOktaGroupNamesFromApiResponse(List<Map<String, Object>> groupsList) {
        List<String> result = new ArrayList<>();
        if (groupsList == null) return result;
        for (Map<String, Object> item : groupsList) {
            Object profileObj = item.get("profile");
            if (!(profileObj instanceof Map)) continue;
            Object name = ((Map<?, ?>) profileObj).get("name");
            if (name != null) result.add(name.toString());
        }
        return result;
    }

    // SAML attributes that carry the user's groups (Azure AD sends the first one)
    private static final List<String> SAML_GROUPS_ATTRIBUTES = Arrays.asList(
            "http://schemas.microsoft.com/ws/2008/06/identity/claims/groups", "groups");

    // Invite is applied only after the IdP has authenticated an email that matches the invite,
    // the same check Okta already does inline against its userinfo email.
    private PendingInviteCode takeMatchingInvite(String idpEmail) {
        if (StringUtils.isEmpty(this.signupInvitationCode) || StringUtils.isEmpty(idpEmail)) {
            return null;
        }
        PendingInviteCode pendingInviteCode = PendingInviteCodesDao.instance.findOne(
                Filters.eq(PendingInviteCode.INVITE_CODE, this.signupInvitationCode));
        if (pendingInviteCode == null || !idpEmail.equalsIgnoreCase(pendingInviteCode.getInviteeEmailId())) {
            logger.infoAndAddToDb("[SSO invite] invite code not found or authenticated email does not match invite");
            return null;
        }
        PendingInviteCodesDao.instance.getMCollection().deleteOne(
                Filters.eq(PendingInviteCode.INVITE_CODE, this.signupInvitationCode));
        this.scopeRoleMapping = pendingInviteCode.getScopeRoleMapping();
        if (this.scopeRoleMapping == null || this.scopeRoleMapping.isEmpty()) {
            this.scopeRoleMapping = RBAC.initializeScopeRoleMapping(new HashMap<>(), inviteRoleOrMember(pendingInviteCode),
                    pendingInviteCode.getAccountId(), pendingInviteCode.getInviteeEmailId());
        }
        return pendingInviteCode;
    }

    private String resolveHighestPriorityRole(List<String> keys, Map<String, String> mapping) {
        if (keys == null || keys.isEmpty() || mapping == null || mapping.isEmpty()) return null;
        int bestPriority = Integer.MAX_VALUE;
        String bestRole = null;
        for (String key : keys) {
            String mappedRole = mapping.get(key);
            if (mappedRole == null) continue;
            int priority;
            try {
                priority = RBAC.Role.valueOf(mappedRole).ordinal();
                String dbName = Context.accountId.get()+"";
                logger.info("Role " + mappedRole + " found in mapping");
                logger.info("DB Name: " + dbName);
            } catch (IllegalArgumentException e) {
                String dbName = Context.accountId.get()+"";
                CustomRole customRole = CustomRoleDao.instance.findRoleByName(mappedRole);
                if (customRole == null) continue;
                try {
                    priority = RBAC.Role.valueOf(customRole.getBaseRole()).ordinal();
                } catch (IllegalArgumentException ex) {
                    continue;
                }
            }
            if (priority < bestPriority) {
                bestPriority = priority;
                bestRole = mappedRole;
            }
        }
        return bestRole;
    }

    private int accountId;
    private String userEmail;

    @Setter
    private String signupInvitationCode;
    @Setter
    private String signupEmailId;

    public String sendRequestToSamlIdP() throws IOException{
        logger.infoAndAddToDb("[sendRequestToSamlIdP] ========== SSO LOGIN INITIATED ==========");
        String queryString = servletRequest.getQueryString();
        logger.info("[sendRequestToSamlIdP] Query string: " + (queryString != null ? queryString : "null"));

        String emailId = Util.getValueFromQueryString(queryString, "email");
        setSignupInvitationCode(Util.getValueFromQueryString(queryString, "signupInvitationCode"));
        setSignupEmailId(Util.getValueFromQueryString(queryString, "signupEmailId"));

        logger.infoAndAddToDb("[sendRequestToSamlIdP] Parsed parameters - email: " + emailId +
            ", signupEmailId: " + (this.signupEmailId != null ? this.signupEmailId : "null") +
            ", signupInvitationCode: " + (this.signupInvitationCode != null ? "present" : "null"));

        if(!DashboardMode.isOnPremDeployment() && emailId.isEmpty()){
            code = "Error, user email cannot be empty";
            logger.error(code);
            logger.errorAndAddToDb("[sendRequestToSamlIdP] Email is empty in SaaS deployment, redirecting to /login");
            servletResponse.sendRedirect("/login");
            return ERROR.toUpperCase();
        }
        logger.info("Trying to sign in for: " + emailId);
        logger.infoAndAddToDb("[sendRequestToSamlIdP] Attempting SSO sign in for email: " + emailId);
        setUserEmail(emailId);

        logger.info("[sendRequestToSamlIdP] Looking up SAML configuration for user");
        SAMLConfig samlConfig = null;
        if(userEmail != null && !userEmail.isEmpty()) {
            logger.info("[sendRequestToSamlIdP] Calling SSOConfigsDao.instance.getSSOConfig for email: " + userEmail);
            samlConfig = SSOConfigsDao.instance.getSSOConfig(userEmail);
            logger.infoAndAddToDb("[sendRequestToSamlIdP] SAML config lookup by email result: " + (samlConfig != null ? "FOUND" : "NOT FOUND"));
        } else if(DashboardMode.isOnPremDeployment()) {
            logger.info("[sendRequestToSamlIdP] On-prem deployment, looking up SAML config by accountId: 1000000");
            samlConfig = SSOConfigsDao.getSAMLConfigByAccountId(1000000);
            logger.infoAndAddToDb("[sendRequestToSamlIdP] SAML config lookup by accountId result: " + (samlConfig != null ? "FOUND" : "NOT FOUND"));
        }

        if(samlConfig == null) {
            OneLoginOidcConfig oneLoginOidcConfig = !StringUtils.isEmpty(userEmail) ? OneLoginOidcConfig.findByEmail(userEmail)
                    : DashboardMode.isOnPremDeployment() ? OneLoginOidcConfig.findByAccountId(1000000) : null;
            if (oneLoginOidcConfig != null) {
                return startOneLoginOidcLogin(oneLoginOidcConfig);
            }
            code = "Error, cannot login via SSO, trying to login with okta sso";
            logger.error(code);
            logger.infoAndAddToDb("[sendRequestToSamlIdP] No SAML config found, falling back to Okta SSO for email: " + emailId);
            return oktaAuthUrlCreator(emailId);
        }

        int tempAccountId = Integer.parseInt(samlConfig.getId());
        logger.info("Account id: " + tempAccountId + " found for " + emailId);
        logger.infoAndAddToDb("[sendRequestToSamlIdP] SAML config found! AccountId: " + tempAccountId + " for email: " + emailId);
        setAccountId(tempAccountId);

        Saml2Settings settings = null;
        settings = CustomSamlSettings.getSamlSettings(samlConfig);

        if(settings == null){
            code= "Error, cannot find sso for this organization, redirecting to login";
            logger.error(code);
            return ERROR.toUpperCase();
        }
        try {
            Auth auth = new Auth(settings, servletRequest, servletResponse);
            BasicDBObject relayStateObj = new BasicDBObject("accountId", String.valueOf(tempAccountId));
            if(!StringUtils.isEmpty(this.signupInvitationCode) && !StringUtils.isEmpty(this.signupEmailId)) {
                relayStateObj.append("signupInvitationCode", this.signupInvitationCode)
                        .append("signupEmailId", this.signupEmailId);
            }
            String relayState = java.util.Base64.getEncoder().encodeToString(relayStateObj.toJson().getBytes());
            auth.login(relayState);
            logger.info("Initiated login from saml of " + userEmail);
        } catch (Exception e) {
            servletResponse.sendRedirect("/login");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    private String startOneLoginOidcLogin(OneLoginOidcConfig config) throws IOException {
        // the nonce in state must come back with the same browser's cookie, so a callback can't be forged (CSRF)
        String nonce = UUID.randomUUID().toString();
        BasicDBObject stateObj = new BasicDBObject("accountId", String.valueOf(config.getAccountId())).append("nonce", nonce);
        if (!StringUtils.isEmpty(this.signupInvitationCode) && !StringUtils.isEmpty(this.signupEmailId)) {
            stateObj.append("signupInvitationCode", this.signupInvitationCode).append("signupEmailId", this.signupEmailId);
        }
        try {
            String encodedState = Base64.getEncoder().encodeToString(stateObj.toJson().getBytes(StandardCharsets.UTF_8));
            String authorizationUrl = OneLoginOidc.authorizationUrl(config, encodedState);
            servletResponse.addCookie(OneLoginOidc.stateCookie(nonce, OneLoginOidc.STATE_COOKIE_MAX_AGE_SECONDS));
            servletResponse.sendRedirect(authorizationUrl);
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.errorAndAddToDb("Error while starting OneLogin OIDC login for account " + config.getAccountId() + ": " + e.getMessage(), LogDb.DASHBOARD);
            servletResponse.sendRedirect("/login");
            return ERROR.toUpperCase();
        }
    }

    public String registerViaOneLoginOidc() throws IOException {
        String expectedNonce = readCookie(OneLoginOidc.STATE_COOKIE);
        servletResponse.addCookie(OneLoginOidc.stateCookie("", 0));
        try {
            if (!StringUtils.isEmpty(servletRequest.getParameter(ERROR_STR))) {
                logger.errorAndAddToDb("OneLogin returned an error on OIDC callback: " + servletRequest.getParameter(ERROR_STR)
                        + ", description: " + servletRequest.getParameter(ERROR_DESCRIPTION), LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
            BasicDBObject parsedState = BasicDBObject.parse(new String(Base64.getDecoder().decode(this.state), StandardCharsets.UTF_8));
            if (expectedNonce == null || !expectedNonce.equals(parsedState.getString("nonce"))) {
                logger.errorAndAddToDb("OneLogin OIDC state does not match this browser's login request", LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
            int ssoAccountId = Integer.parseInt(parsedState.getString("accountId"));
            OneLoginOidcConfig config = OneLoginOidcConfig.findByAccountId(ssoAccountId);
            if (config == null) {
                logger.errorAndAddToDb("No OneLogin OIDC config for account " + ssoAccountId, LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
            setAccountId(ssoAccountId);
            if (parsedState.containsKey("signupInvitationCode") && parsedState.containsKey("signupEmailId")) {
                setSignupInvitationCode(parsedState.getString("signupInvitationCode"));
                setSignupEmailId(parsedState.getString("signupEmailId"));
            }

            Map<String, Object> userInfo = OneLoginOidc.fetchUserInfo(config, this.code);
            String email = (String) userInfo.get("email");
            if (StringUtils.isEmpty(email)) {
                logger.errorAndAddToDb("OneLogin OIDC userinfo has no email for account " + ssoAccountId, LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
            String userDomain = email.substring(email.indexOf('@') + 1);
            if (!StringUtils.isEmpty(config.getOrganizationDomain()) && !config.getOrganizationDomain().equalsIgnoreCase(userDomain)) {
                logger.errorAndAddToDb("Domain mismatch: OneLogin user " + email + " attempted to access account " + ssoAccountId, LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login?error=unauthorized");
                return ERROR.toUpperCase();
            }
            String username = userInfo.get("preferred_username") != null ? userInfo.get("preferred_username").toString() : email;

            // OneLogin leaves out the groups claim when the user has no roles or Groups isn't mapped, so the list is only known when present
            List<String> groups = OneLoginOidc.groups(userInfo);
            loginWithSsoGroups(ConfigType.ONELOGIN_OIDC, OneLoginOidc.CALLBACK_ACTION, email, username, ssoAccountId,
                    config.getGroupRoleMapping(), groups == null ? new ArrayList<>() : groups, groups != null, config.isRemoveAccessWithoutGroup());
        } catch (Exception e) {
            logger.errorAndAddToDb("Error while signing in via OneLogin OIDC: " + e.getMessage(), LogDb.DASHBOARD);
            servletResponse.sendRedirect("/login");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    private String readCookie(String name) {
        Cookie[] cookies = servletRequest.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    public String oktaAuthUrlCreator(String emailId) throws IOException {
        logger.debug("Trying to create auth url for okta sso for: " + emailId);
        logger.infoAndAddToDb("[oktaAuthUrlCreator] Called for email: " + emailId);
        logger.info("[oktaAuthUrlCreator] signupEmailId: " + (this.signupEmailId != null ? this.signupEmailId : "null") +
            ", signupInvitationCode: " + (this.signupInvitationCode != null ? "present" : "null"));

        logger.info("[oktaAuthUrlCreator] Attempting to get OktaConfig by email domain");
        Config.OktaConfig oktaConfig = Config.getOktaConfig(emailId);

        if(oktaConfig == null) {
            logger.infoAndAddToDb("[oktaAuthUrlCreator] Config.getOktaConfig(emailId) returned NULL for email: " + emailId +
                ". This means no OktaConfig found for user's email domain. Trying fallback to OktaLogin.getInstance()");

            OktaLogin oktaLoginInstance = OktaLogin.getInstance();
            logger.info("[oktaAuthUrlCreator] OktaLogin.getInstance() returned: " + (oktaLoginInstance != null ? "instance found" : "NULL"));

            if(oktaLoginInstance != null) {
                oktaConfig = oktaLoginInstance.getOktaConfig();
                logger.infoAndAddToDb("[oktaAuthUrlCreator] OktaLogin.getInstance().getOktaConfig() returned: " +
                    (oktaConfig != null ? "config found (domain: " + oktaConfig.getOktaDomainUrl() + ", accountId: " + oktaConfig.getAccountId() + ")" : "NULL"));
            }

            if(oktaConfig == null){
                code= "Error, cannot find okta sso for this organization, redirecting to login";
                logger.error(code);
                logger.errorAndAddToDb("[oktaAuthUrlCreator] CRITICAL FAILURE: No OktaConfig found for email: " + emailId +
                    ". Both Config.getOktaConfig() and OktaLogin.getInstance() returned null. " +
                    "This is why new user signup is FAILING. User will be redirected to /login.");
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
        } else {
            logger.infoAndAddToDb("[oktaAuthUrlCreator] Successfully found OktaConfig by email domain for: " + emailId +
                " -> accountId: " + oktaConfig.getAccountId() +
                ", domain: " + oktaConfig.getOktaDomainUrl() +
                ", organizationDomain: " + oktaConfig.getOrganizationDomain());
        }

        logger.info("[oktaAuthUrlCreator] Calling OktaLogin.getAuthorisationUrl to generate authorization URL");
        String authorisationUrl = OktaLogin.getAuthorisationUrl(emailId, this.signupEmailId, this.signupInvitationCode);

        if(authorisationUrl == null) {
            logger.errorAndAddToDb("[oktaAuthUrlCreator] CRITICAL: OktaLogin.getAuthorisationUrl returned NULL. Cannot redirect user to Okta. Redirecting to /login.");
            servletResponse.sendRedirect("/login");
            return ERROR.toUpperCase();
        }

        logger.infoAndAddToDb("[oktaAuthUrlCreator] Successfully generated authorization URL, redirecting user to Okta: " + authorisationUrl);
        servletResponse.sendRedirect(authorisationUrl);
        return SUCCESS.toUpperCase();
    }

    public String oktaInitiateLogin() throws IOException {
        logger.info("Okta-initiated login flow started");

        Config.OktaConfig oktaConfig = null;
        int accountId = -1;

        logger.info("Getting query string from servlet request");
        String queryString = servletRequest.getQueryString();
        logger.info("Query string: " + (queryString != null ? queryString : "null"));
        String accountIdParam = null;
        if(queryString != null && !queryString.isEmpty()) {
            logger.info("Extracting accountId parameter from query string");
            accountIdParam = Util.getValueFromQueryString(queryString, "accountId");
            logger.info("Extracted accountId parameter: " + (accountIdParam != null ? accountIdParam : "null"));
        } else {
            logger.info("Query string is null or empty");
        }

        if(accountIdParam != null && !accountIdParam.isEmpty()) {
            try {
                logger.info("Parsing accountId from query parameter");
                accountId = Integer.parseInt(accountIdParam);
                logger.info("Using accountId from query parameter: " + accountId);
            } catch (NumberFormatException e) {
                logger.error("Invalid accountId in query parameter: " + accountIdParam);
                logger.info("NumberFormatException: " + e.getMessage());
            }
        } else {
            logger.info("No accountId parameter in query string or it is empty");
        }

        logger.info("Getting OktaConfig for accountId: " + accountId);
        oktaConfig = Config.getOktaConfig(accountId);
        logger.info("OktaConfig from Config.getOktaConfig: " + (oktaConfig != null ? "found" : "null"));

        if(oktaConfig == null && DashboardMode.isOnPremDeployment()) {
            logger.info("Trying OktaLogin.getInstance() for on-prem deployment");
            logger.info("Setting Context.accountId to 1000000");
            Context.accountId.set(1_000_000);
            logger.info("Getting OktaLogin instance");
            OktaLogin oktaLoginInstance = OktaLogin.getInstance();
            logger.info("OktaLogin instance: " + (oktaLoginInstance != null ? "found" : "null"));
            if(oktaLoginInstance != null) {
                logger.info("Getting OktaConfig from OktaLogin instance");
                oktaConfig = oktaLoginInstance.getOktaConfig();
                logger.info("OktaConfig from OktaLogin instance: " + (oktaConfig != null ? "found" : "null"));
            } else {
                logger.info("OktaLogin instance is null");
            }
        } else {
            logger.info("Skipping OktaLogin.getInstance() - oktaConfig: " + (oktaConfig != null ? "found" : "null") + ", isOnPremDeployment: " + DashboardMode.isOnPremDeployment());
        }

       if(oktaConfig == null) {
           logger.error("No Okta configuration found for accountId: " + accountId + ", redirecting to SSO login page");
           logger.info("Redirecting to: " + SSO_URL);
           servletResponse.sendRedirect(SSO_URL);
           return ERROR.toUpperCase();
       }

        logger.infoAndAddToDb("Okta SSO login initiated for accountId: " + accountId +
                             " with organizationDomain: " + oktaConfig.getOrganizationDomain());

        logger.info("Okta config found - ClientId: " + oktaConfig.getClientId() +
                    ", Domain: " + oktaConfig.getOktaDomainUrl() +
                    ", RedirectUri: " + oktaConfig.getRedirectUri() +
                    ", AuthServerId: " + oktaConfig.getAuthorisationServerId());

        logger.info("Building OAuth parameter map");
        Map<String, String> paramMap = new HashMap<>();
        paramMap.put("client_id", oktaConfig.getClientId());
        paramMap.put("redirect_uri", oktaConfig.getRedirectUri());
        paramMap.put("response_type", "code");
        paramMap.put("scope", oktaConfig.loginScope());
        logger.info("OAuth parameters set - client_id, redirect_uri, response_type: code, scope: " + oktaConfig.loginScope());

        logger.info("Building state parameter");
        String stateParam;
        if(DashboardMode.isOnPremDeployment()) {
            logger.info("On-prem deployment: using plain accountId as state");
            stateParam = String.valueOf(accountId);
            logger.info("Using plain state for on-prem: " + stateParam);
        } else {
            logger.info("SaaS deployment: building Base64-encoded JSON state");
            BasicDBObject stateObj = new BasicDBObject("accountId", String.valueOf(accountId));
            String stateJson = stateObj.toJson();
            logger.info("State JSON before encoding: " + stateJson);
            stateParam = java.util.Base64.getEncoder().encodeToString(stateJson.getBytes());
            logger.info("Using Base64-encoded JSON state for SaaS: " + stateJson);
        }
        paramMap.put("state", stateParam);
        logger.info("State parameter added to paramMap");
        String nonce = UUID.randomUUID().toString();
        logger.info("Generated nonce: " + nonce);
        paramMap.put("nonce", nonce);
        logger.info("Nonce added to paramMap");

        logger.info("Converting paramMap to query string");
        String queryStringParams = SsoUtils.getQueryString(paramMap);
        logger.info("Query string params: " + queryStringParams);

        logger.info("Building authorization URL");
        String authUrl = "https://" + oktaConfig.getOktaDomainUrl() + "/oauth2/";
        logger.info("Base auth URL: " + authUrl);
        if(oktaConfig.getAuthorisationServerId() != null && !oktaConfig.getAuthorisationServerId().isEmpty()) {
            logger.info("Adding authorisation server ID: " + oktaConfig.getAuthorisationServerId());
            authUrl += oktaConfig.getAuthorisationServerId() + "/";
        } else {
            logger.info("No authorisation server ID, using default");
        }
        authUrl += "v1/authorize?" + queryStringParams;

        logger.info("Final authorization URL: " + authUrl);
        logger.info("Redirecting to Okta authorization URL for accountId: " + accountId);
        servletResponse.sendRedirect(authUrl);
        logger.info("Redirect issued successfully");
        return SUCCESS.toUpperCase();
    }

    public String registerViaAzure() throws Exception{
        return registerViaSaml(ConfigType.AZURE, "signup-azure-saml");
    }

    public String registerViaOneLogin() throws Exception{
        return registerViaSaml(ConfigType.ONELOGIN, "signup-onelogin-saml");
    }

    private String registerViaSaml(ConfigType configType, String source) throws Exception{
        Auth auth;
        try {
            SAMLConfig samlConfig = null;
            String relayState = servletRequest.getParameter("RelayState");
            logger.info("RelayState received in " + source + ": " + relayState);
            if (relayState == null || relayState.isEmpty()) {
                logger.errorAndAddToDb("RelayState not found");
                return ERROR.toUpperCase();
            }
            String origRelayState = relayState;
            try {
                BasicDBObject parsedState = BasicDBObject.parse(new String(java.util.Base64.getDecoder().decode(relayState)));
                String tempState = parsedState.getString("accountId");
                if(!StringUtils.isEmpty(tempState)) {
                    origRelayState = tempState;
                }

                if(parsedState.containsKey("signupInvitationCode") && parsedState.containsKey("signupEmailId")) {
                    setSignupInvitationCode(parsedState.getString("signupInvitationCode"));
                    setSignupEmailId(parsedState.getString("signupEmailId"));
                }
            } catch (Exception e) {
                // TODO: handle exception
            }

            Integer resolvedAccountId = null;

            if (StringUtils.isNumeric(origRelayState)) {
                resolvedAccountId = Integer.parseInt(origRelayState);
                samlConfig = SSOConfigsDao.getSAMLConfigByAccountId(resolvedAccountId);
            } else {
                samlConfig = SSOConfigsDao.instance.getSSOConfigByDomain(origRelayState);
            }

            if (samlConfig == null) {
                logger.errorAndAddToDb("Invalid RelayState: No matching samlConfig for orgName: " + relayState);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }

            // the Azure endpoint also serves JumpCloud and older generic SAML setups, so only other endpoints check the type
            if (configType != ConfigType.AZURE && samlConfig.getConfigType() != configType) {
                logger.errorAndAddToDb("SAML config for RelayState " + relayState + " is not of type " + configType);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }

            try {
                resolvedAccountId = Integer.valueOf(samlConfig.getId());
            } catch (Exception e) {
                logger.errorAndAddToDb("Error while parsing account ID: " + e.getMessage());
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }

            setAccountId(resolvedAccountId);
            CustomSamlSettings.getInstance(configType, this.accountId).setSamlConfig(samlConfig);
            Saml2Settings settings = CustomSamlSettings.buildSamlSettingsMap(samlConfig);
            HttpServletRequest wrappedRequest = SsoUtils.getWrappedRequest(servletRequest, configType, this.accountId);
            logger.debug("Before sending request to " + configType + " Idp");
            auth = new Auth(settings, wrappedRequest, servletResponse);
            auth.processResponse();
            logger.debug("After processing response from " + configType + " Idp");
            if (!auth.isAuthenticated()) {
                logger.errorAndAddToDb("Error reason: " + auth.getLastErrorReason(), LogDb.DASHBOARD);
                servletResponse.sendRedirect("/login");
                return ERROR.toUpperCase();
            }
            String useremail = null;
            String username = null;
            List<String> samlGroups = new ArrayList<>();
            boolean samlGroupsComplete = false;
            List<String> errors = auth.getErrors();
            if (!errors.isEmpty()) {
                logger.errorAndAddToDb("Error in authenticating " + configType + " user \n" + auth.getLastErrorReason(), LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            } else {
                Map<String, List<String>> attributes = auth.getAttributes();
                if (attributes.isEmpty()) {
                    logger.error("Returning as attributes were not found");
                    return ERROR.toUpperCase();
                }
                for (String groupsAttribute : SAML_GROUPS_ATTRIBUTES) {
                    if (attributes.get(groupsAttribute) != null) {
                        samlGroups.addAll(attributes.get(groupsAttribute));
                        samlGroupsComplete = true;
                    }
                }
                if (configType == ConfigType.ONELOGIN) {
                    samlGroups = OneLoginOidc.splitGroups(samlGroups);
                }
                // over 150 groups Azure AD sends a link instead of the groups, so the list is not complete
                for (String attribute : attributes.keySet()) {
                    if (attribute.endsWith("groups.link")) {
                        samlGroupsComplete = false;
                    }
                }
                String nameId = auth.getNameId();
                useremail = nameId;
                username = nameId;
            }
            logger.debug("Successful signing with " + configType + " Idp for: "+ useremail);
            loginWithSsoGroups(configType, source, useremail, username, resolvedAccountId, samlConfig.getGroupRoleMapping(),
                    samlGroups, samlGroupsComplete, samlConfig.isRemoveAccessWithoutGroup());
        } catch (Exception e1) {
            logger.errorAndAddToDb("Error while signing in via " + configType + " sso \n" + e1.getMessage(), LogDb.DASHBOARD);
            servletResponse.sendRedirect("/login");
        }

        return SUCCESS.toUpperCase();
    }

    // Signs in a user the IdP has authenticated, with roles from the SSO group -> role mapping of the account the SSO belongs to
    private void loginWithSsoGroups(ConfigType configType, String source, String useremail, String username, int ssoAccountId,
                                    Map<String, String> groupRoleMapping, List<String> groups, boolean groupsComplete,
                                    boolean removeAccessWithoutGroup) throws IOException {
        shouldLogin = "true";
        PendingInviteCode invite = takeMatchingInvite(useremail);
        if (invite != null) {
            setAccountId(invite.getAccountId());
            useremail = invite.getInviteeEmailId();
        }
        SignupInfo.SamlSsoSignupInfo signUpInfo = new SignupInfo.SamlSsoSignupInfo(username, useremail, configType);

        // Role from the SSO group -> role mapping. Only for the account this SSO config belongs to.
        Map<String, String> groupScopeRoleMapping = null;
        if (this.accountId == ssoAccountId) {
            groupScopeRoleMapping = SsoRoleMapping.rolesForLogin(useremail, ssoAccountId, groupRoleMapping,
                    groups, removeAccessWithoutGroup, groupsComplete);
        }
        logger.infoAndAddToDb("[" + configType + " SSO] email=" + useremail + ", groups=" + groups + ", groupScopeRoleMapping=" + groupScopeRoleMapping);

        if (groupScopeRoleMapping != null) {
            boolean rolesChanged = SsoRoleMapping.auditRoleChange(useremail, this.accountId, groupScopeRoleMapping, source, servletRequest);
            this.scopeRoleMapping = groupScopeRoleMapping;
            createUserAndRedirect(useremail, username, signUpInfo, this.accountId, configType.toString(), null, groupScopeRoleMapping);
            if (rolesChanged) SsoRoleMapping.clearUserCache(useremail, this.accountId);
        } else if (invite != null) {
            createUserAndRedirect(useremail, username, signUpInfo, this.accountId, configType.toString(), inviteRoleOrMember(invite), this.scopeRoleMapping);
        } else {
            createUserAndRedirectWithDefaultRole(useremail, username, signUpInfo, this.accountId, configType.toString(), null);
        }
    }

    public String registerViaGoogleSamlSso() throws IOException{
        Auth auth;
        try {
            String tempAccountId = servletRequest.getParameter("RelayState");
            if(tempAccountId == null || tempAccountId.isEmpty()){
                logger.errorAndAddToDb("Account id not found");
                return ERROR.toUpperCase();
            }
            setAccountId(Integer.parseInt(tempAccountId));
            Saml2Settings settings = CustomSamlSettings.getSamlSettings(ConfigType.GOOGLE_SAML, this.accountId);
            HttpServletRequest wrappedRequest = SsoUtils.getWrappedRequest(servletRequest, ConfigType.GOOGLE_SAML, this.accountId);
            auth = new Auth(settings, wrappedRequest, servletResponse);
            auth.processResponse();
            if (!auth.isAuthenticated()) {
                return ERROR.toUpperCase();
            }
            String userEmail = null;
            String username = null;
            List<String> errors = auth.getErrors();
            if (!errors.isEmpty()) {
                logger.errorAndAddToDb("Error in authenticating user from google sso \n" + auth.getLastErrorReason(), LogDb.DASHBOARD);
                return ERROR.toUpperCase();
            }
            Map<String, List<String>> attributes = auth.getAttributes();
            String nameId = "";
            if (!attributes.isEmpty()) {
                List<String> emails = attributes.get("email");
                if(!emails.isEmpty()){
                    nameId = emails.get(0);
                }else{
                    nameId = auth.getNameId();
                }
            }else{
                nameId = auth.getNameId();
            }
            userEmail = nameId;
            username = nameId;
            
            shouldLogin = "true";
            SignupInfo.SamlSsoSignupInfo signUpInfo = new SignupInfo.SamlSsoSignupInfo(username, userEmail, Config.ConfigType.GOOGLE_SAML);

            createUserAndRedirectWithDefaultRole(userEmail, username, signUpInfo, this.accountId, Config.ConfigType.GOOGLE_SAML.toString(), null);
        } catch (Exception e1) {
            logger.errorAndAddToDb("Error while signing in via google workspace sso \n" + e1.getMessage(), LogDb.DASHBOARD);
            servletResponse.sendRedirect("/login");
        }

        return SUCCESS.toUpperCase();
    }

    public static final String MINIMUM_PASSWORD_ERROR = "Minimum of 8 characters required";
    public static final String MAXIMUM_PASSWORD_ERROR = "Maximum of 40 characters allowed";
    public static final String INVALID_CHAR = "Invalid character";
    public static final String MUST_BE_ALPHANUMERIC_ERROR = "Must contain letters and numbers";
    public static String validatePassword(String password) {
        boolean minimumFlag = password.length() >= 8;
        if (!minimumFlag) return MINIMUM_PASSWORD_ERROR;
        boolean maximumFlag = password.length() < 40;
        if (!maximumFlag) return MAXIMUM_PASSWORD_ERROR;

        boolean numbersFlag = false;
        boolean lettersFlag = false;

        Set<String> allowedSpecialChars = new HashSet<>(Arrays.asList("+", "@", "*", "#", "$", "%", "&", "/", "(", ")", "=", "?", "^", "!", "[","]", "{", "}", "-", "_", ":", ";", ">", "<", "|", ",", "."));

        for (int i = 0; i < password.length(); i++) {
            char ch = password.charAt(i);
            char upperCaseCh = Character.toUpperCase(ch);
            if (ch >= '0' && ch <= '9') {
                numbersFlag = true;
            } else if (upperCaseCh >= 'A' && upperCaseCh <= 'Z') {
                lettersFlag = true;
            } else if (!allowedSpecialChars.contains(ch+"")) {
                return INVALID_CHAR;
            }
        }

        if (numbersFlag && lettersFlag) {
            return null;
        }

        return MUST_BE_ALPHANUMERIC_ERROR;

    }

    String companyName, teamName;
    List<String> allEmails;
    String shouldLogin="false";
    // Page the user was heading to before login (from the Auth0 state)
    private String returnPath;

//    public String addSignupInfo() throws IOException {
//        String email = ((BasicDBObject) servletRequest.getAttribute("signupInfo")).getString("email");
//        Bson updates =
//                combine(
//                        set("companyName", companyName),
//                        set("teamName", teamName),
//                        set("emailInvitations", allEmails)
//                );
//
//        Bson findQ = eq("user.login", email);
//        SignupDao.instance.updateOne(findQ, updates);
//
//        SignupUserInfo updatedUserInfo = SignupDao.instance.findOne(findQ);
//
//        if (StringUtils.isEmpty(updatedUserInfo.getTeamName())) {
//            shouldLogin = "false";
//        } else {
//            shouldLogin = "true";
//            int invitationToAccountId = updatedUserInfo.getInvitationToAccount();
//            createUserAndRedirect(email, email, updatedUserInfo.getUser().getSignupInfoMap().entrySet().iterator().next().getValue(), invitationToAccountId);
//            Mail welcomeEmail = WelcomeEmail.buildWelcomeEmail("there", email);
//            try {
//                WelcomeEmail.send(welcomeEmail);
//            } catch (IOException e) {
//                // TODO Auto-generated catch block
//                e.printStackTrace();
//                return ERROR.toUpperCase();
//            }
//
//        }
//
//        return "SUCCESS";
//    }

    // older invites keep a single role instead of per-product roles; use it for every product
    private static String inviteRoleOrMember(PendingInviteCode pendingInviteCode) {
        String role = pendingInviteCode == null ? null : pendingInviteCode.getInviteeRole();
        return role == null || role.trim().isEmpty() ? RBAC.Role.MEMBER.name() : role;
    }

    private void createUserAndRedirect(String userEmail, String username, SignupInfo signupInfo,
                                       int invitationToAccount, String method, Map<String,String> scopeRoleMapping) throws IOException {
        createUserAndRedirect(userEmail, username, signupInfo, invitationToAccount, method, null, scopeRoleMapping);
    }

    private void createUserAndRedirectWithDefaultRole(String userEmail, String username, SignupInfo signupInfo,
                                       int invitationToAccount, String method, Map<String,String> scopeRoleMapping) throws IOException {
        // For new users without explicit invitation, initialize with NO_ACCESS for all scopes
        this.scopeRoleMapping = RBAC.initializeScopeRoleMapping(this.scopeRoleMapping, RBAC.Role.MEMBER.name(), invitationToAccount, userEmail);
        logger.infoAndAddToDb("[createUserAndRedirectWithDefaultRole] Initialized scopeRoleMapping for new user: " + this.scopeRoleMapping);
        // Pass null as invitedRole so that createUserAndRedirect uses scopeRoleMapping instead of role
        createUserAndRedirect(userEmail, username, signupInfo, invitationToAccount, method, null, scopeRoleMapping);
    }

    private User replaceAccountAccess(User user, Account account, int accountId, String invitedRole,
                                      Map<String, String> scopeRoleMapping) {
        Bson filter = Filters.and(Filters.eq(RBAC.USER_ID, user.getId()), Filters.eq(RBAC.ACCOUNT_ID, accountId));
        RBACDao.instance.deleteAll(filter);

        RBAC rbacEntry = new RBAC(user.getId(), invitedRole, accountId);
        if (scopeRoleMapping != null && !scopeRoleMapping.isEmpty()) {
            rbacEntry.setScopeRoleMapping(scopeRoleMapping);
        }
        RBACDao.instance.insertOne(rbacEntry);
        RBACDao.instance.deleteUserEntryFromCache(new Pair<>(user.getId(), accountId));

        String accountIdStr = String.valueOf(accountId);
        if (!user.getAccounts().containsKey(accountIdStr)) {
            String accountName = account != null ? account.getName() : "My account";
            return UsersDao.addAccount(user.getLogin(), accountId, accountName);
        }
        return user;
    }

    // Organization cache initialization - only done once
    private static boolean organizationCacheInitialized = false;
    private static final OrganizationCache organizationCache = new OrganizationCache();

    private void createUserAndRedirect(String userEmail, String username, SignupInfo signupInfo,
                                       int invitationToAccount, String method, String invitedRole, Map<String,String> scopeRoleMapping) throws IOException {
        
        // Trigger organization cache once
        if (!organizationCacheInitialized) {
            synchronized (SignupAction.class) {
                if (!organizationCacheInitialized) {
                    try {
                        logger.infoAndAddToDb("Initializing organization cache scheduler for signup flow", LogDb.DASHBOARD);
                        organizationCache.setUpOrganizationCacheScheduler();
                        organizationCacheInitialized = true;
                        logger.infoAndAddToDb("Organization cache scheduler initialized successfully. Cache will refresh every 10 minutes.", LogDb.DASHBOARD);
                    } catch (Exception e) {
                        logger.errorAndAddToDb(e, "Failed to initialize organization cache: " + e.getMessage(), LogDb.DASHBOARD);
                    }
                }
            }
        }
        
        logger.infoAndAddToDb("[createUserAndRedirect] ========== USER CREATION/LOGIN FLOW ==========");
        logger.infoAndAddToDb("[createUserAndRedirect] Called with parameters:");
        logger.infoAndAddToDb("  - userEmail: " + userEmail);
        logger.infoAndAddToDb("  - username: " + username);
        logger.infoAndAddToDb("  - signupInfo.configType: " + (signupInfo != null ? signupInfo.getConfigType() : "null"));
        logger.infoAndAddToDb("  - invitationToAccount: " + invitationToAccount);
        logger.infoAndAddToDb("  - method: " + method);
        logger.infoAndAddToDb("  - invitedRole: " + (invitedRole != null ? invitedRole : "null"));
        logger.infoAndAddToDb("  - shouldLogin flag: " + shouldLogin);

        logger.info("[createUserAndRedirect] Looking up existing user by email");
        User user = UsersDao.instance.findOne(eq("login", userEmail));
        logger.infoAndAddToDb("[createUserAndRedirect] User lookup result: " + (user != null ? "EXISTING USER FOUND (id: " + user.getId() + ")" : "NEW USER (no existing record)"));
        if (user == null && !ALLOW_USER_SIGNUP) {
            logger.infoAndAddToDb("[createUserAndRedirect] New user signup blocked (ALLOW_USER_SIGNUP not set): " + userEmail);
            servletResponse.sendError(HttpServletResponse.SC_FORBIDDEN, "Signup is disabled");
            return;
        }
        boolean newOrgSetup = false;
        if (user == null && "false".equalsIgnoreCase(shouldLogin)) {
            logger.infoAndAddToDb("[createUserAndRedirect] Path: NEW USER + shouldLogin=false -> Creating signup record without full account");
            SignupUserInfo signupUserInfo = SignupDao.instance.insertSignUp(userEmail, username, signupInfo, invitationToAccount);
            logger.info("[createUserAndRedirect] Signup record created, logging in user");
            LoginAction.loginUser(signupUserInfo.getUser(), servletResponse, false, servletRequest);
            servletRequest.setAttribute("username", userEmail);
            // Onboarding flow disabled - land new users on the dashboard directly.
            // logger.infoAndAddToDb("[createUserAndRedirect] Redirecting to /dashboard/onboarding");
            // servletResponse.sendRedirect("/dashboard/onboarding");
            logger.infoAndAddToDb("[createUserAndRedirect] Redirecting to post-login landing page");
            servletResponse.sendRedirect(LoginRedirectUtils.landingPath(returnPath));
        } else {
            logger.infoAndAddToDb("[createUserAndRedirect] Path: " + (user == null ? "NEW USER" : "EXISTING USER") + " with shouldLogin=true or existing user");
            logger.info("[createUserAndRedirect] invitationToAccount: " + invitationToAccount);

            int accountId = 0;
            Account account = null;
            if (invitationToAccount > 0) {
                logger.info("[createUserAndRedirect] Invitation present, looking up account: " + invitationToAccount);
                account = AccountsDao.instance.findOne("_id", invitationToAccount);
                if (account != null) {
                    accountId = account.getId();
                    logger.infoAndAddToDb("[createUserAndRedirect] Found invited account: " + accountId + " (name: " + account.getName() + ")");
                } else {
                    logger.errorAndAddToDb("[createUserAndRedirect] WARNING: invitationToAccount " + invitationToAccount + " was provided but account not found in database");
                }
            } else {
                logger.info("[createUserAndRedirect] No invitation, will create new account or use existing");
            }

            boolean isSSOLogin = Config.isConfigSSOType(signupInfo.getConfigType());
            logger.infoAndAddToDb("[createUserAndRedirect] Is SSO login: " + isSSOLogin + " (configType: " + signupInfo.getConfigType() + ")");

            if (Utils.shouldBlockNonSsoLogin(accountId, user, userEmail, isSSOLogin)) {
                logger.infoAndAddToDb("[createUserAndRedirect] Blocking non-SSO login for user: " + userEmail);
                if (user != null && user.getSignupInfoMap() != null && user.getSignupInfoMap().containsKey("AUTH0")) {
                    logger.infoAndAddToDb("[createUserAndRedirect] Unsetting AUTH0 signup info for user: " + userEmail);
                    UsersDao.instance.updateOne(eq("login", userEmail), Updates.unset(User.SIGNUP_INFO_MAP + ".AUTH0"));
                }
                logger.infoAndAddToDb("[createUserAndRedirect] Redirecting to SSO login page");
                servletResponse.sendRedirect(SSO_URL);
                return;
            }

            if (user == null) {
                logger.infoAndAddToDb("[createUserAndRedirect] Creating NEW USER account");

                if (accountId == 0) {
                    logger.info("[createUserAndRedirect] No accountId from invitation, checking for existing organization by domain matching");

                    // Extract domain from user email for domain matching
                    String userDomain = null;
                    if (userEmail != null && userEmail.contains("@")) {
                        userDomain = userEmail.split("@")[1].toLowerCase();
                        logger.info("[createUserAndRedirect] User domain extracted: " + userDomain);
                    }
                    com.akto.util.OrganizationInfo matchedOrgInfo = null;

                    // An email/password signup has not verified the mailbox, so its domain must never join an organization
                    if (userDomain != null && !"email".equals(method)) {
                        logger.info("[createUserAndRedirect] Searching for existing organizations with matching domain using cache");

                            logger.info("[createUserAndRedirect] Cache populated with " + OrganizationCache.getCacheSize() + " organizations");
                            matchedOrgInfo = OrganizationCache.getOrganizationInfoByDomain(userDomain);
                    }

                    if (matchedOrgInfo != null) {
                        logger.infoAndAddToDb("[createUserAndRedirect] Adding user to existing organization: " + matchedOrgInfo.getOrganizationId() + " with planType: " + matchedOrgInfo.getPlanType());

                        // Fetch organization with projection to get only ACCOUNTS field for performance
                        Organization matchedOrganization = OrganizationsDao.instance.findOne(
                            Filters.eq(Organization.ID, matchedOrgInfo.getOrganizationId()),
                            Projections.include(Organization.ID, Organization.ACCOUNTS)
                        );
                        Set<Integer> orgAccounts = matchedOrganization.getAccounts();
                        logger.info("[createUserAndRedirect] Organization has " + orgAccounts.size() + " account(s)");

                        if (orgAccounts.size() == 1) {
                            // Single account - link user to this account
                            accountId = orgAccounts.iterator().next();
                            logger.infoAndAddToDb("[createUserAndRedirect] Single account organization - linking user to accountId: " + accountId);
                        } else {
                            // Multiple accounts organization - link user to admin's first account
                            logger.info("[createUserAndRedirect] Multiple account organization found, finding admin user");
                            
                            String orgAdminEmail = matchedOrgInfo.getAdminEmail(); // Get admin email from cache
                            
                            // Find the admin user in users collection
                            User adminUser = UsersDao.instance.findOne(eq(User.LOGIN, orgAdminEmail));
                            // Get the first account from admin's account array
                            String firstAdminAccountId = adminUser.getAccounts().keySet().iterator().next();
                            accountId = Integer.parseInt(firstAdminAccountId);
                            logger.infoAndAddToDb("[createUserAndRedirect] Multiple account organization - linking user to admin's first accountId: " + accountId);
                        }
                        invitationToAccount = accountId;
                        if (UsageMetricCalculator.isRbacFeatureAvailable(invitationToAccount)) {
                            invitedRole = fetchDefaultInviteRole(invitationToAccount, RBAC.Role.GUEST.name());
                        }

                        // Self signup joining an existing organization. The account is only known here,
                        // so this is the first point the defaults can reflect the products that
                        // organization is licensed for instead of falling back to API Security.

                        this.scopeRoleMapping = RBAC.initializeScopeRoleMapping(
                                new HashMap<>(), "MEMBER", accountId, userEmail);
                        logger.infoAndAddToDb("[createUserAndRedirect] Derived scopeRoleMapping for accountId "
                                + accountId + ": " + this.scopeRoleMapping);
                    } else {
                        logger.info("[createUserAndRedirect] No matching organization found by domain, creating new account and organization");

                        accountId = AccountAction.createAccountRecord("My account");
                        logger.infoAndAddToDb("[createUserAndRedirect] Created new accountId: " + accountId);

                        // Create organization for new user
                        newOrgSetup = true;
                            logger.info("[createUserAndRedirect] SaaS deployment, creating organization for new user");
                            String organizationUUID = UUID.randomUUID().toString();

                            Set<Integer> organizationAccountsSet = new HashSet<Integer>();
                            organizationAccountsSet.add(accountId);

                            Organization organization = new Organization(organizationUUID, userEmail, userEmail, organizationAccountsSet, false);
                            OrganizationsDao.instance.insertOne(organization);
                            logger.infoAndAddToDb(String.format("[createUserAndRedirect] Created organization %s for new user %s", organizationUUID, userEmail));

                            String adminEmailDomain = userEmail.split("@")[1].toLowerCase();
                            com.akto.util.OrganizationInfo orgInfo = new com.akto.util.OrganizationInfo(organization.getId(), userEmail, null);
                            OrganizationCache.domainToOrgInfoCache.put(adminEmailDomain, orgInfo);

                            Boolean attemptSyncWithAktoSuccess = OrganizationUtils.syncOrganizationWithAkto(organization);
                            logger.infoAndAddToDb(String.format("[createUserAndRedirect] Organization %s for new user %s - Akto sync status: %s", organizationUUID, userEmail, attemptSyncWithAktoSuccess));

                        // Note: If no planType is set on the organization, user will see FreeApp UI
                        logger.info("[createUserAndRedirect] Organization created without planType - user will see FreeApp UI");
                    }
                }

                logger.info("[createUserAndRedirect] Calling UsersDao.instance.insertSignUp to create user record");
                user = UsersDao.instance.insertSignUp(userEmail, username, signupInfo, accountId);
                logger.infoAndAddToDb("[createUserAndRedirect] NEW USER CREATED SUCCESSFULLY - userId: " + user.getId() + ", accountId: " + accountId);

            } else if (StringUtils.isEmpty(code) && !isSSOLogin) {
                if (accountId == 0) {
                    logger.errorAndAddToDb("[createUserAndRedirect] ERROR: accountId is 0 for existing user non-SSO login. This is an invalid state.");
                    throw new IllegalStateException("The account doesn't exist.");
                }
            } else {
                logger.info("[createUserAndRedirect] User: " + user.getLogin() + ", accountId: " + accountId + ", invitedRole: " + invitedRole);

                if((invitedRole != null || scopeRoleMapping!= null) && accountId != 0){
                    logger.info("[createUserAndRedirect] Processing invitation for existing user");
                    if (user.getAccounts() == null) {
                        user.setAccounts(new HashMap<>());
                    }
                    user = replaceAccountAccess(user, account, accountId, invitedRole, scopeRoleMapping);
                    logger.infoAndAddToDb("[createUserAndRedirect] Set account " + accountId
                            + " access for " + user.getLogin() + ": " + scopeRoleMapping);
                    servletRequest.getSession().setAttribute("accountId", accountId);
                    logger.info("[createUserAndRedirect] Set session accountId to: " + accountId);
                }
                logger.info("[createUserAndRedirect] Logging in existing user and redirecting to post-login landing page");
                LoginAction.loginUser(user, servletResponse, true, servletRequest, signupInfo);
                // If this left the user with no account (e.g. invite didn't match), UserDetailsFilter
                // catches it on this redirect's request and sends them to /login?error=no_account.
                servletResponse.sendRedirect(LoginRedirectUtils.landingPath(returnPath));
                logger.infoAndAddToDb("[createUserAndRedirect] EXISTING USER LOGIN COMPLETED - redirected to landing page");
                return;
            }


            logger.infoAndAddToDb("[createUserAndRedirect] Initializing account for new user");
            if(!newOrgSetup){
                Account oldAccount = AccountsDao.instance.findOne("_id", invitationToAccount);


                user = AccountAction.initializeAccount(userEmail, invitationToAccount, oldAccount.getName(), false, this.scopeRoleMapping);
            }else {
                // First user of a brand new organization owns every product. Self signup leaves the
                // mapping unset until an account is matched, so it can legitimately be null here.
                if (this.scopeRoleMapping == null) {
                    this.scopeRoleMapping = new HashMap<>();
                }
                this.scopeRoleMapping.put("API", RBAC.Role.ADMIN.name());
                this.scopeRoleMapping.put("ENDPOINT", RBAC.Role.ADMIN.name());
                this.scopeRoleMapping.put("DAST", RBAC.Role.ADMIN.name());
                this.scopeRoleMapping.put("AGENTIC", RBAC.Role.ADMIN.name());
                user = AccountAction.initializeAccount(userEmail, accountId, "My account", invitationToAccount == 0, this.scopeRoleMapping);
            }
            logger.infoAndAddToDb("[createUserAndRedirect] Account initialized successfully for accountId: " + accountId);

            // No need to update scope-role mapping separately now since it's set during account initialization
            if (this.scopeRoleMapping != null && !this.scopeRoleMapping.isEmpty()) {
                // Only update if this is an invited user (invitedRole is set) and scope-role mapping needs to be updated
                try {
                    RBACDao.instance.getMCollection().updateOne(
                        Filters.and(
                            Filters.eq(RBAC.USER_ID, user.getId()),
                            Filters.eq(RBAC.ACCOUNT_ID, accountId)
                        ),
                        Updates.set(RBAC.SCOPE_ROLE_MAPPING, this.scopeRoleMapping)
                    );
                    logger.info("[createUserAndRedirect] Set scope-role mapping for invited user: " + this.scopeRoleMapping);
                } catch (Exception e) {
                    logger.errorAndAddToDb(e, "[createUserAndRedirect] Error setting scope-role mapping for invited user: " + e.getMessage());
                }
            }
            RBACDao.instance.deleteUserEntryFromCache(new Pair<>(user.getId(), accountId));


            servletRequest.getSession().setAttribute("user", user);
            servletRequest.getSession().setAttribute("accountId", accountId);
            logger.info("[createUserAndRedirect] Set session attributes - user and accountId: " + accountId);

            logger.info("[createUserAndRedirect] Logging in new user");
            LoginAction.loginUser(user, servletResponse, true, servletRequest);
            servletRequest.setAttribute("username", userEmail);
            // Onboarding flow disabled - land new users on the dashboard directly.
            // logger.infoAndAddToDb("[createUserAndRedirect] Redirecting new user to /dashboard/onboarding");
            // servletResponse.sendRedirect("/dashboard/onboarding");
            logger.infoAndAddToDb("[createUserAndRedirect] Redirecting new user to post-login landing page");
            servletResponse.sendRedirect(LoginRedirectUtils.landingPath(returnPath));

            String dashboardMode = DashboardMode.getActualDashboardMode().toString();
            String distinct_id = userEmail + "_" + dashboardMode;
            logger.info("[createUserAndRedirect] Sending analytics and notifications");
            JSONObject props = new JSONObject();
            props.put("Email ID", userEmail);
            props.put("Email Verified", false);
            props.put("Source", "dashboard");
            props.put("Dashboard Mode", dashboardMode);
            props.put("Invited", invitationToAccount != 0);
            props.put("method", method);

            SlackAlerts newUserJoiningAlert = new NewUserJoiningAlert(userEmail);
            SlackSender.sendAlert(accountId, newUserJoiningAlert, null);
            logger.info("[createUserAndRedirect] Sent Slack alert for new user");

            AktoMixpanel aktoMixpanel = new AktoMixpanel();
            aktoMixpanel.sendEvent(distinct_id, "SIGNUP_SUCCEEDED", props);
            logger.infoAndAddToDb("[createUserAndRedirect] ========== USER CREATION FLOW COMPLETED SUCCESSFULLY ==========");
        }
    }

    protected HttpServletResponse servletResponse;
    @Override
    public void setServletResponse(HttpServletResponse httpServletResponse) {
        this.servletResponse= httpServletResponse;
    }

    @Override
    public String execute() throws Exception {
        return SUCCESS;
    }

    protected HttpServletRequest servletRequest;
    @Override
    public void setServletRequest(HttpServletRequest httpServletRequest) {
        this.servletRequest = httpServletRequest;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getCompanyName() {
        return companyName;
    }

    public void setCompanyName(String companyName) {
        this.companyName = companyName;
    }

    public String getTeamName() {
        return teamName;
    }

    public void setTeamName(String teamName) {
        this.teamName = teamName;
    }

    public List<String> getAllEmails() {
        return allEmails;
    }

    public void setAllEmails(List<String> allEmails) {
        this.allEmails = allEmails;
    }

    public void setInvitationCode(String invitationCode) {
        this.invitationCode = invitationCode;
    }

    public void setAccountId(int accountId) {
        this.accountId = accountId;
    }

    public void setUserEmail(String userEmail) {
        this.userEmail = userEmail;
    }
}