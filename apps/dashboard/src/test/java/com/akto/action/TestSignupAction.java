package com.akto.action;

import org.junit.Test;

import com.akto.MongoBasedTest;
import com.akto.dao.AccountsDao;
import com.akto.dao.CustomRoleDao;
import com.akto.dao.RBACDao;
import com.akto.dao.SSOConfigsDao;
import com.akto.dao.UsersDao;
import com.akto.dto.Account;
import com.akto.dto.Config.ConfigType;
import com.akto.dto.CustomRole;
import com.akto.dto.RBAC;
import com.akto.dto.RBAC.Role;
import com.akto.dto.User;
import com.akto.dto.sso.SAMLConfig;
import com.onelogin.saml2.util.Constants;
import com.onelogin.saml2.util.Util;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

public class TestSignupAction extends MongoBasedTest{

    @Test
    public void testValidatePassword() {
        String code = SignupAction.validatePassword("avneesh");
        assertEquals(code, SignupAction.MINIMUM_PASSWORD_ERROR);

        code = SignupAction.validatePassword("avneesh_avneesh_avneesh_avneesh_avneesh_avneesh_avneesh_avneesh_avneesh");
        assertEquals(code, SignupAction.MAXIMUM_PASSWORD_ERROR);

        code = SignupAction.validatePassword("avneesh\uD83D\uDE03123");
        assertEquals(code, SignupAction.INVALID_CHAR);

        code = SignupAction.validatePassword("avneesh_avneesh");
        assertEquals(code, SignupAction.MUST_BE_ALPHANUMERIC_ERROR);

        code = SignupAction.validatePassword("avneesh.12345");
        assertNull(code);

        code = SignupAction.validatePassword("hotavneesh1");
        assertNull(code);
    }

    @Test
    public void testFetchDefaultInviteRole(){
        CustomRoleDao.instance.deleteAll(new BasicDBObject());
        
        SignupAction signupAction = new SignupAction();

        assertEquals("GUEST", signupAction.fetchDefaultInviteRole(ACCOUNT_ID, "GUEST"));

        CustomRole customRole = new CustomRole("CUSTOM_ROLE", Role.ADMIN.name(), new ArrayList<>(), false, false, new ArrayList<>());
        CustomRoleDao.instance.insertOne(customRole);

        assertEquals("GUEST", signupAction.fetchDefaultInviteRole(ACCOUNT_ID, "GUEST"));

        CustomRoleDao.instance.updateOne(Filters.eq(CustomRole._NAME, customRole.getName()), Updates.set(CustomRole.DEFAULT_INVITE_ROLE, true));

        assertEquals(customRole.getName(), signupAction.fetchDefaultInviteRole(ACCOUNT_ID, "GUEST"));

    }

    @Test
    public void testOneLoginCallbackRejectsOtherSsoType() throws Exception {
        SSOConfigsDao.instance.getMCollection().drop();
        SSOConfigsDao.instance.insertOne(new SAMLConfig(ConfigType.AZURE, ACCOUNT_ID));

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("RelayState")).thenReturn(String.valueOf(ACCOUNT_ID));
        HttpServletResponse response = mock(HttpServletResponse.class);

        SignupAction signupAction = new SignupAction();
        signupAction.setServletRequest(request);
        signupAction.setServletResponse(response);

        assertEquals("ERROR", signupAction.registerViaOneLogin());
        verify(response).sendRedirect("/login");
    }

    private static final String SP_HOST = "https://akto.example.com";
    private static final String ONELOGIN_ACS = SP_HOST + "/signup-onelogin-saml";
    private static final String ONELOGIN_ISSUER = "https://app.onelogin.com/saml/metadata/test-app";

    // throwaway IdP key pair made with the JDK keytool, so no private key is kept in the repo
    private static KeyStore createIdpKeyStore() throws Exception {
        File dir = Files.createTempDirectory("onelogin-idp").toFile();
        File keystore = new File(dir, "idp.p12");
        String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
        Process process = new ProcessBuilder(keytool, "-genkeypair", "-alias", "idp", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=onelogin-test-idp", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", keystore.getAbsolutePath(), "-storepass", "changeit", "-keypass", "changeit")
                .redirectErrorStream(true).start();
        assertEquals(0, process.waitFor());
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keystore)) {
            keyStore.load(in, "changeit".toCharArray());
        }
        return keyStore;
    }

    private static String signedOneLoginResponse(PrivateKey key, X509Certificate cert, String email, String... groups) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String issueInstant = Util.formatDateTime(now * 1000);
        String notBefore = Util.formatDateTime((now - 60) * 1000);
        String notOnOrAfter = Util.formatDateTime((now + 300) * 1000);
        StringBuilder groupValues = new StringBuilder();
        for (String group : groups) {
            groupValues.append("<saml:AttributeValue>").append(group).append("</saml:AttributeValue>");
        }
        String assertion = "<saml:Assertion xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\" ID=\"_assertion1\" Version=\"2.0\" IssueInstant=\"" + issueInstant + "\">"
                + "<saml:Issuer>" + ONELOGIN_ISSUER + "</saml:Issuer>"
                + "<saml:Subject><saml:NameID Format=\"urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress\">" + email + "</saml:NameID>"
                + "<saml:SubjectConfirmation Method=\"urn:oasis:names:tc:SAML:2.0:cm:bearer\">"
                + "<saml:SubjectConfirmationData NotOnOrAfter=\"" + notOnOrAfter + "\" Recipient=\"" + ONELOGIN_ACS + "\"/>"
                + "</saml:SubjectConfirmation></saml:Subject>"
                + "<saml:Conditions NotBefore=\"" + notBefore + "\" NotOnOrAfter=\"" + notOnOrAfter + "\">"
                + "<saml:AudienceRestriction><saml:Audience>" + SP_HOST + "</saml:Audience></saml:AudienceRestriction></saml:Conditions>"
                + "<saml:AuthnStatement AuthnInstant=\"" + issueInstant + "\" SessionIndex=\"_session1\"><saml:AuthnContext>"
                + "<saml:AuthnContextClassRef>urn:oasis:names:tc:SAML:2.0:ac:classes:PasswordProtectedTransport</saml:AuthnContextClassRef>"
                + "</saml:AuthnContext></saml:AuthnStatement>"
                + "<saml:AttributeStatement>"
                + "<saml:Attribute Name=\"email\"><saml:AttributeValue>" + email + "</saml:AttributeValue></saml:Attribute>"
                + "<saml:Attribute Name=\"groups\">" + groupValues + "</saml:Attribute>"
                + "</saml:AttributeStatement></saml:Assertion>";
        // OneLogin signs the assertion by default
        String signedAssertion = Util.addSign(Util.convertStringToDocument(assertion), key, cert, Constants.RSA_SHA256, Constants.SHA256)
                .replaceFirst("^<\\?xml[^>]*\\?>", "");
        String response = "<samlp:Response xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\" xmlns:saml=\"urn:oasis:names:tc:SAML:2.0:assertion\""
                + " ID=\"_response1\" Version=\"2.0\" IssueInstant=\"" + issueInstant + "\" Destination=\"" + ONELOGIN_ACS + "\">"
                + "<saml:Issuer>" + ONELOGIN_ISSUER + "</saml:Issuer>"
                + "<samlp:Status><samlp:StatusCode Value=\"urn:oasis:names:tc:SAML:2.0:status:Success\"/></samlp:Status>"
                + signedAssertion + "</samlp:Response>";
        return Util.base64encoder(response);
    }

    @Test
    public void testOneLoginCallbackSignsInWithMappedRole() throws Exception {
        assertOneLoginSignsInAsAdmin("akto-admins", "engineering");
    }

    // what OneLogin sends for a user with two roles when the groups parameter is not multi-value
    @Test
    public void testOneLoginCallbackSplitsJoinedGroups() throws Exception {
        assertOneLoginSignsInAsAdmin("engineering;akto-admins");
    }

    private void assertOneLoginSignsInAsAdmin(String... groups) throws Exception {
        String email = "jane@onelogin-customer.com";
        SSOConfigsDao.instance.getMCollection().drop();
        UsersDao.instance.getMCollection().deleteMany(Filters.eq(User.LOGIN, email));
        if (AccountsDao.instance.findOne(Filters.eq("_id", ACCOUNT_ID)) == null) {
            AccountsDao.instance.insertOne(new Account(ACCOUNT_ID, "OneLogin test account"));
        }

        KeyStore keyStore = createIdpKeyStore();
        PrivateKey key = (PrivateKey) keyStore.getKey("idp", "changeit".toCharArray());
        X509Certificate cert = (X509Certificate) keyStore.getCertificate("idp");

        SAMLConfig samlConfig = new SAMLConfig(ConfigType.ONELOGIN, ACCOUNT_ID);
        samlConfig.setApplicationIdentifier(SP_HOST);
        samlConfig.setAcsUrl(ONELOGIN_ACS);
        samlConfig.setEntityId(ONELOGIN_ISSUER);
        samlConfig.setLoginUrl("https://test.onelogin.com/trust/saml2/http-redirect/sso/test-app");
        samlConfig.setX509Certificate(Util.base64encoder(cert.getEncoded()));
        samlConfig.setOrganizationDomain("onelogin-customer.com");
        samlConfig.setGroupRoleMapping(Collections.singletonMap("akto-admins", Role.ADMIN.name()));
        SSOConfigsDao.instance.insertOne(samlConfig);

        String samlResponse = signedOneLoginResponse(key, cert, email, groups);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURL()).thenReturn(new StringBuffer(ONELOGIN_ACS));
        when(request.getParameter("RelayState")).thenReturn(String.valueOf(ACCOUNT_ID));
        when(request.getParameter("SAMLResponse")).thenReturn(samlResponse);
        java.util.Map<String, String[]> params = new java.util.HashMap<>();
        params.put("RelayState", new String[]{String.valueOf(ACCOUNT_ID)});
        params.put("SAMLResponse", new String[]{samlResponse});
        when(request.getParameterMap()).thenReturn(params);
        HttpSession session = mock(HttpSession.class);
        when(request.getSession()).thenReturn(session);
        when(request.getSession(true)).thenReturn(session);
        HttpServletResponse response = mock(HttpServletResponse.class);

        SignupAction signupAction = new SignupAction();
        signupAction.setServletRequest(request);
        signupAction.setServletResponse(response);
        assertEquals("SUCCESS", signupAction.registerViaOneLogin());
        verify(response, never()).sendRedirect("/login");

        User user = UsersDao.instance.findOne(Filters.eq(User.LOGIN, email));
        assertNotNull(user);
        assertTrue(user.getSignupInfoMap().containsKey(ConfigType.ONELOGIN.name()));
        RBAC rbac = RBACDao.instance.findOne(Filters.and(Filters.eq(RBAC.USER_ID, user.getId()), Filters.eq(RBAC.ACCOUNT_ID, ACCOUNT_ID)));
        assertNotNull(rbac);
        assertTrue(String.valueOf(rbac.getScopeRoleMapping()), rbac.getScopeRoleMapping().containsValue(Role.ADMIN.name()));
    }
}
