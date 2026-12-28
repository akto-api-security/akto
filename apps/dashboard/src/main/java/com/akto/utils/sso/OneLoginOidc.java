package com.akto.utils.sso;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import javax.servlet.http.Cookie;

import org.apache.http.client.HttpResponseException;

import com.akto.dto.Config.OneLoginOidcConfig;
import com.akto.util.http_request.CustomHttpRequest;

import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.Request;

/**
 * OpenID Connect authorization code flow against a OneLogin OIDC app.
 * Endpoints are read from the issuer's discovery document, as documented at
 * https://developers.onelogin.com/openid-connect/api/provider-config
 */
public class OneLoginOidc {

    public static final String CALLBACK_ACTION = "signup-onelogin-oidc";
    public static final String CALLBACK_PATH = "/" + CALLBACK_ACTION;
    public static final String STATE_COOKIE = "onelogin_oidc_state";
    public static final int STATE_COOKIE_MAX_AGE_SECONDS = 10 * 60;

    // groups is returned only when requested and the app's Groups parameter is mapped
    private static final String SCOPES = "openid email profile groups";
    private static final String CLIENT_SECRET_BASIC = "client_secret_basic";
    private static final String CLIENT_SECRET_POST = "client_secret_post";
    private static final List<String> REQUIRED_ENDPOINTS = Arrays.asList("authorization_endpoint", "token_endpoint", "userinfo_endpoint");

    private OneLoginOidc() {}

    public static Map<String, Object> discover(String issuerUrl) throws HttpResponseException {
        Request request = new Request.Builder()
                .url(stripTrailingSlash(issuerUrl) + "/.well-known/openid-configuration")
                .header("Accept", "application/json")
                .build();
        // an unreachable issuer comes back as an empty map
        Map<String, Object> provider = CustomHttpRequest.s(request, false);
        HttpUrl issuer = HttpUrl.get(issuerUrl);
        for (String endpoint : REQUIRED_ENDPOINTS) {
            HttpUrl url = provider.get(endpoint) instanceof String ? HttpUrl.parse((String) provider.get(endpoint)) : null;
            // the client secret and codes are only ever sent to the issuer's own host
            if (url == null || !url.scheme().equals(issuer.scheme()) || !url.host().equals(issuer.host()) || url.port() != issuer.port()) {
                throw new IllegalStateException("Missing or foreign " + endpoint + " in the OpenID configuration of " + issuerUrl);
            }
        }
        return provider;
    }

    public static String authorizationUrl(OneLoginOidcConfig config, String state) throws HttpResponseException {
        return HttpUrl.get((String) discover(config.getIssuerUrl()).get("authorization_endpoint")).newBuilder()
                .addQueryParameter("client_id", config.getClientId())
                .addQueryParameter("redirect_uri", config.getRedirectUri())
                .addQueryParameter("response_type", "code")
                .addQueryParameter("scope", SCOPES)
                .addQueryParameter("state", state)
                .build()
                .toString();
    }

    /** Exchanges the authorization code for an access token and returns the user's userinfo claims. */
    public static Map<String, Object> fetchUserInfo(OneLoginOidcConfig config, String code) throws HttpResponseException {
        Map<String, Object> provider = discover(config.getIssuerUrl());
        Object authMethods = provider.get("token_endpoint_auth_methods_supported");

        // Each OneLogin app authenticates at the token endpoint with either "Basic" or "POST"; the provider lists
        // both, so Basic (the OIDC default) is tried first and POST when the app rejects it
        Map<String, Object> token;
        if (supportsAuthMethod(authMethods, CLIENT_SECRET_BASIC)) {
            try {
                token = requestToken(provider, config, code, true);
            } catch (HttpResponseException e) {
                boolean clientRejected = e.getStatusCode() == 400 || e.getStatusCode() == 401;
                if (!clientRejected || !supportsAuthMethod(authMethods, CLIENT_SECRET_POST)) {
                    throw e;
                }
                token = requestToken(provider, config, code, false);
            }
        } else {
            token = requestToken(provider, config, code, false);
        }

        String accessToken = (String) token.get("access_token");
        return CustomHttpRequest.getRequest((String) provider.get("userinfo_endpoint"), "Bearer " + accessToken, false);
    }

    private static Map<String, Object> requestToken(Map<String, Object> provider, OneLoginOidcConfig config, String code,
                                                    boolean clientSecretBasic) throws HttpResponseException {
        FormBody.Builder form = new FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", config.getRedirectUri());
        Request.Builder request = new Request.Builder()
                .url((String) provider.get("token_endpoint"))
                .header("Accept", "application/json");
        if (clientSecretBasic) {
            String credentials = urlEncode(config.getClientId()) + ":" + urlEncode(config.getClientSecret());
            request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        } else {
            form.add("client_id", config.getClientId()).add("client_secret", config.getClientSecret());
        }
        return CustomHttpRequest.s(request.post(form.build()).build(), false);
    }

    /**
     * The user's groups from the userinfo claims, or null when OneLogin didn't send them.
     * Sent as an array with "Multi-value output", or as a semicolon-delimited string otherwise.
     */
    public static List<String> groups(Map<String, Object> userInfo) {
        Object claim = userInfo.get("groups");
        if (claim instanceof List) {
            return splitGroups((List<?>) claim);
        }
        return claim instanceof String ? splitGroups(Collections.singletonList(claim)) : null;
    }

    /** OneLogin joins a user's groups with ';' into one value unless the app's groups parameter is multi-value (SAML and OIDC). */
    public static List<String> splitGroups(List<?> values) {
        List<String> groups = new ArrayList<>();
        for (Object value : values) {
            for (String group : String.valueOf(value).split(";")) {
                if (!group.trim().isEmpty()) {
                    groups.add(group.trim());
                }
            }
        }
        return groups;
    }

    /** Holds the login nonce until OneLogin redirects back; only sent to the callback path. */
    public static Cookie stateCookie(String nonce, int maxAgeSeconds) {
        Cookie cookie = new Cookie(STATE_COOKIE, nonce);
        cookie.setHttpOnly(true);
        cookie.setPath(CALLBACK_PATH);
        cookie.setMaxAge(maxAgeSeconds);
        if ("true".equals(System.getenv("AKTO_HTTPS_FLAG"))) {
            cookie.setSecure(true);
        }
        return cookie;
    }

    // a provider that does not list its methods supports client_secret_basic, the OIDC default
    private static boolean supportsAuthMethod(Object methods, String method) {
        return methods instanceof List ? ((List<?>) methods).contains(method) : CLIENT_SECRET_BASIC.equals(method);
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
