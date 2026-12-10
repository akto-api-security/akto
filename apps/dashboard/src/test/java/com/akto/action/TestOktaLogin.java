package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

import com.akto.MongoBasedTest;
import com.akto.dao.AccountsDao;
import com.akto.dao.ConfigsDao;
import com.akto.dao.CustomRoleDao;
import com.akto.dao.PendingInviteCodesDao;
import com.akto.dao.RBACDao;
import com.akto.dao.UsersDao;
import com.akto.dto.Account;
import com.akto.dto.Config.OktaConfig;
import com.akto.dto.CustomRole;
import com.akto.dto.PendingInviteCode;
import com.akto.dto.RBAC;
import com.akto.dto.RBAC.Role;
import com.akto.dto.SignupInfo;
import com.akto.dto.User;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.akto.util.http_request.CustomHttpRequest;
import com.akto.utils.TestAccessChanges;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;

public class TestOktaLogin extends MongoBasedTest {

    private static final String EMAIL = "riya@okta-customer.com";

    @Before
    public void setUp() {
        UsersDao.instance.getMCollection().deleteMany(new BasicDBObject());
        RBACDao.instance.getMCollection().deleteMany(Filters.eq(RBAC.ACCOUNT_ID, ACCOUNT_ID));
        ConfigsDao.instance.getMCollection().deleteMany(Filters.eq("_id", OktaConfig.getOktaId(ACCOUNT_ID)));
        PendingInviteCodesDao.instance.getMCollection().deleteMany(new BasicDBObject());
        if (AccountsDao.instance.findOne(Filters.eq("_id", ACCOUNT_ID)) == null) {
            AccountsDao.instance.insertOne(new Account(ACCOUNT_ID, "Okta test account"));
        }
    }

    @After
    public void tearDown() {
        ConfigsDao.instance.getMCollection().deleteMany(Filters.eq("_id", OktaConfig.getOktaId(ACCOUNT_ID)));
    }

    private static void saveOktaConfig(boolean removeAccessWithoutGroup, Map<String, String> oldStyle, Map<String, Map<String, String>> productWise) {
        OktaConfig config = new OktaConfig(ACCOUNT_ID);
        config.setAccountId(ACCOUNT_ID);
        config.setClientId("client");
        config.setClientSecret("secret");
        config.setOktaDomainUrl("okta-customer.okta.com");
        config.setAuthorisationServerId("default");
        config.setRedirectUri("https://akto.example.com/authorization-code/callback");
        config.setRemoveAccessWithoutGroup(removeAccessWithoutGroup);
        config.setOktaGroupToAktoUserRoleMap(oldStyle);
        config.setOktaGroupToAktoScopeRoleMap(productWise);
        ConfigsDao.instance.insertOne(config);
    }

    private static User existingUser(Map<String, String> scopeRoleMapping) {
        User user = UsersDao.instance.insertSignUp(EMAIL, "riya", new SignupInfo.OktaSignupInfo("token", "riya"), ACCOUNT_ID);
        RBACDao.instance.insertOne(new RBAC(user.getId(), null, ACCOUNT_ID, scopeRoleMapping));
        return user;
    }

    private static String accessTokenWithGroups(List<String> groups) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String payload = new BasicDBObject("groups", groups).toJson();
        return encoder.encodeToString("{}".getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".signature";
    }

    private static void loginThroughOkta(List<String> groups) throws Exception {
        loginThroughOkta(groups, new BasicDBObject("accountId", String.valueOf(ACCOUNT_ID)));
    }

    private static void loginThroughOkta(List<String> groups, BasicDBObject state) throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpSession session = mock(HttpSession.class);
        when(request.getSession()).thenReturn(session);
        when(request.getSession(true)).thenReturn(session);
        HttpServletResponse response = mock(HttpServletResponse.class);

        SignupAction signupAction = new SignupAction();
        signupAction.setServletRequest(request);
        signupAction.setServletResponse(response);
        signupAction.setCode("auth-code");
        signupAction.setState(Base64.getEncoder().encodeToString(state.toJson().getBytes(StandardCharsets.UTF_8)));

        Map<String, Object> token = new HashMap<>();
        token.put("access_token", accessTokenWithGroups(groups));
        Map<String, Object> userInfo = new HashMap<>();
        userInfo.put("email", EMAIL);
        userInfo.put("preferred_username", "riya");
        userInfo.put("sub", "okta-user-1");

        try (MockedStatic<CustomHttpRequest> okta = mockStatic(CustomHttpRequest.class)) {
            okta.when(() -> CustomHttpRequest.postRequestEncodedType(anyString(), any(BasicDBObject.class))).thenReturn(token);
            okta.when(() -> CustomHttpRequest.getRequest(anyString(), anyString(), eq(false))).thenReturn(userInfo);
            assertEquals("SUCCESS", signupAction.registerViaOkta());
        }
        verify(response, never()).sendRedirect("/login");
    }

    @Test
    public void adminKeepsRolesWhenToggleIsOn() throws Exception {
        saveOktaConfig(true, Collections.singletonMap("devs", Role.GUEST.name()), new HashMap<>());
        Map<String, String> adminRoles = Collections.singletonMap("API", Role.ADMIN.name());
        User user = existingUser(adminRoles);

        loginThroughOkta(Collections.singletonList("devs"));

        assertEquals(adminRoles, rbacOf(user).getScopeRoleMapping());
    }

    @Test
    public void adminKeepsRolesWhenToggleIsOnAndGroupIsProductWise() throws Exception {
        saveOktaConfig(true, new HashMap<>(), Collections.singletonMap("qa", Collections.singletonMap("API", Role.MEMBER.name())));
        Map<String, String> adminRoles = Collections.singletonMap("API", Role.ADMIN.name());
        User user = existingUser(adminRoles);

        loginThroughOkta(Collections.singletonList("qa"));

        assertEquals(adminRoles, rbacOf(user).getScopeRoleMapping());
    }

    @Test
    public void adminTakesGroupRoleWhenToggleIsOff() throws Exception {
        saveOktaConfig(false, Collections.singletonMap("devs", Role.GUEST.name()), new HashMap<>());
        User user = existingUser(Collections.singletonMap("API", Role.ADMIN.name()));

        loginThroughOkta(Collections.singletonList("devs"));

        assertEquals(Role.GUEST, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    @Test
    public void nonAdminTakesGroupRoleWhenToggleIsOn() throws Exception {
        saveOktaConfig(true, Collections.singletonMap("devs", Role.DEVELOPER.name()), new HashMap<>());
        User user = existingUser(Collections.singletonMap("API", Role.MEMBER.name()));

        loginThroughOkta(Collections.singletonList("devs"));

        assertEquals(Role.DEVELOPER, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    private static RBAC rbacOf(User user) {
        return RBACDao.instance.findOne(Filters.and(Filters.eq(RBAC.USER_ID, user.getId()), Filters.eq(RBAC.ACCOUNT_ID, ACCOUNT_ID)));
    }

    private static final int OTHER_ACCOUNT_ID = ACCOUNT_ID + 1;

    private static Map<String, Map<String, String>> productWise(String group, String product, String role) {
        return Collections.singletonMap(group, Collections.singletonMap(product, role));
    }

    private static BasicDBObject stateWithInvite(int inviteAccountId, String inviteRole) {
        PendingInviteCode invite = new PendingInviteCode("invite-code", 1, EMAIL, Long.MAX_VALUE, inviteAccountId);
        invite.setScopeRoleMapping(Collections.singletonMap("API", inviteRole));
        PendingInviteCodesDao.instance.insertOne(invite);
        return new BasicDBObject("accountId", String.valueOf(ACCOUNT_ID))
                .append("signupInvitationCode", "invite-code").append("signupEmailId", EMAIL);
    }

    @Test
    public void emptyGroupListWithToggleOff() throws Exception {
        saveOktaConfig(false, Collections.singletonMap("devs", Role.DEVELOPER.name()), productWise("qa", "API", Role.ADMIN.name()));
        User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

        loginThroughOkta(Collections.emptyList());

        assertEquals(Role.MEMBER, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    @Test
    public void emptyGroupListWithToggleOn() throws Exception {
        saveOktaConfig(true, Collections.singletonMap("devs", Role.DEVELOPER.name()), productWise("qa", "API", Role.ADMIN.name()));
        User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

        loginThroughOkta(Collections.emptyList());

        assertEquals(Role.MEMBER, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    @Test
    public void inviteRoleWhenNoMappedGroup() throws Exception {
        saveOktaConfig(false, new HashMap<>(), productWise("qa", "API", Role.GUEST.name()));
        User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

        loginThroughOkta(Collections.singletonList("other"), stateWithInvite(ACCOUNT_ID, Role.DEVELOPER.name()));

        assertEquals(Role.DEVELOPER, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    @Test
    public void productWiseGroupWinsOverInvite() throws Exception {
        saveOktaConfig(false, new HashMap<>(), productWise("qa", "API", Role.GUEST.name()));
        User user = existingUser(Collections.singletonMap("API", Role.MEMBER.name()));

        loginThroughOkta(Collections.singletonList("qa"), stateWithInvite(ACCOUNT_ID, Role.DEVELOPER.name()));

        assertEquals(Role.GUEST, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    @Test
    public void inviteToAnotherAccountIgnoresOktaMapping() throws Exception {
        if (AccountsDao.instance.findOne(Filters.eq("_id", OTHER_ACCOUNT_ID)) == null) {
            AccountsDao.instance.insertOne(new Account(OTHER_ACCOUNT_ID, "Other account"));
        }
        RBACDao.instance.getMCollection().deleteMany(Filters.eq(RBAC.ACCOUNT_ID, OTHER_ACCOUNT_ID));
        saveOktaConfig(false, new HashMap<>(), productWise("qa", "API", Role.ADMIN.name()));
        User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

        loginThroughOkta(Collections.singletonList("qa"), stateWithInvite(OTHER_ACCOUNT_ID, Role.DEVELOPER.name()));

        RBAC other = RBACDao.instance.findOne(Filters.and(Filters.eq(RBAC.USER_ID, user.getId()), Filters.eq(RBAC.ACCOUNT_ID, OTHER_ACCOUNT_ID)));
        assertEquals(Role.DEVELOPER, other.getRoleForScope(CONTEXT_SOURCE.API));
        assertEquals(Role.GUEST, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    @Test
    public void customRoleInProductWiseMapping() throws Exception {
        CustomRoleDao.instance.getMCollection().deleteMany(Filters.eq(CustomRole._NAME, "QA_LEAD"));
        CustomRoleDao.instance.insertOne(new CustomRole("QA_LEAD", Role.GUEST.name(), new ArrayList<>(), false, false, new ArrayList<>()));
        try {
            for (boolean toggle : new boolean[]{false, true}) {
                setUp();
                saveOktaConfig(toggle, new HashMap<>(), productWise("qa", "API", "QA_LEAD"));
                User user = existingUser(Collections.singletonMap("API", Role.MEMBER.name()));

                loginThroughOkta(Collections.singletonList("qa"));

                assertEquals("toggle " + toggle, "QA_LEAD", rbacOf(user).getScopeRoleMapping().get("API"));
            }
        } finally {
            CustomRoleDao.instance.getMCollection().deleteMany(Filters.eq(CustomRole._NAME, "QA_LEAD"));
        }
    }

    @Test
    public void builtInGroupNameOnlyCountsWithoutAMappedGroup() throws Exception {
        saveOktaConfig(false, new HashMap<>(), productWise("qa", "API", Role.GUEST.name()));
        User user = existingUser(Collections.singletonMap("API", Role.MEMBER.name()));

        loginThroughOkta(Arrays.asList("Akto Admin", "qa"));
        assertEquals(Role.GUEST, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));

        loginThroughOkta(Collections.singletonList("Akto Admin"));
        assertEquals(Role.ADMIN, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.API));
    }

    private static Map<String, String> roles(String... productRolePairs) {
        Map<String, String> roles = new HashMap<>();
        for (int i = 0; i < productRolePairs.length; i += 2) {
            roles.put(productRolePairs[i], productRolePairs[i + 1]);
        }
        return roles;
    }

    private static Map<String, String> effectiveRoles(User user, CONTEXT_SOURCE... products) {
        RBAC rbac = rbacOf(user);
        Map<String, String> roles = new HashMap<>();
        for (CONTEXT_SOURCE product : products) {
            Role role = rbac.getRoleForScope(product);
            roles.put(product.name(), role == null ? null : role.name());
        }
        return roles;
    }

    private static final CONTEXT_SOURCE[] API_ARGUS_ATLAS = {CONTEXT_SOURCE.API, CONTEXT_SOURCE.AGENTIC, CONTEXT_SOURCE.ENDPOINT};

    @Test
    public void productAddedLaterGivesNoAccessForProductWiseRows() throws Exception {
        for (boolean toggle : new boolean[]{false, true}) {
            setUp();
            TestAccessChanges.withProducts(true, true, false, () -> {
                saveOktaConfig(toggle, new HashMap<>(), productWise("qa", "API", Role.DEVELOPER.name()));
                User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

                loginThroughOkta(Collections.singletonList("qa"));

                assertEquals("toggle " + toggle, roles("API", "DEVELOPER", "AGENTIC", "NO_ACCESS", "ENDPOINT", "NO_ACCESS"),
                        effectiveRoles(user, API_ARGUS_ATLAS));
            });
        }
    }

    @Test
    public void oldStyleRowCoversProductAddedLater() throws Exception {
        for (boolean toggle : new boolean[]{false, true}) {
            setUp();
            TestAccessChanges.withProducts(true, true, false, () -> {
                saveOktaConfig(toggle, Collections.singletonMap("devs", Role.DEVELOPER.name()), new HashMap<>());
                User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

                loginThroughOkta(Collections.singletonList("devs"));

                Map<String, String> expected = toggle ? roles("API", "NO_ACCESS", "AGENTIC", "DEVELOPER", "ENDPOINT", "DEVELOPER")
                        : roles("API", "DEVELOPER", "AGENTIC", "DEVELOPER", "ENDPOINT", "DEVELOPER");
                assertEquals("toggle " + toggle, expected, effectiveRoles(user, API_ARGUS_ATLAS));
            });
        }
    }

    @Test
    public void oldStyleAndProductWiseRowsWithProductAddedLater() throws Exception {
        for (boolean toggle : new boolean[]{false, true}) {
            setUp();
            TestAccessChanges.withProducts(true, true, false, () -> {
                saveOktaConfig(toggle, Collections.singletonMap("devs", Role.GUEST.name()), productWise("qa", "API", Role.DEVELOPER.name()));
                User user = existingUser(Collections.singletonMap("API", Role.MEMBER.name()));

                loginThroughOkta(Arrays.asList("devs", "qa"));

                assertEquals("toggle " + toggle, roles("API", "DEVELOPER", "AGENTIC", "GUEST", "ENDPOINT", "GUEST"),
                        effectiveRoles(user, API_ARGUS_ATLAS));
            });
        }
    }

    @Test
    public void productRemovedLaterIsNotGiven() throws Exception {
        for (boolean toggle : new boolean[]{false, true}) {
            setUp();
            TestAccessChanges.withProducts(false, false, false, () -> {
                Map<String, Map<String, String>> mapping = Collections.singletonMap("qa", roles("API", Role.DEVELOPER.name(), "AGENTIC", Role.ADMIN.name()));
                saveOktaConfig(toggle, new HashMap<>(), mapping);
                User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

                loginThroughOkta(Collections.singletonList("qa"));

                assertEquals("toggle " + toggle, roles("API", "DEVELOPER"), rbacOf(user).getScopeRoleMapping());
            });
        }
    }

    @Test
    public void dastAddedLater() throws Exception {
        TestAccessChanges.withProducts(false, false, true, () -> {
            saveOktaConfig(false, new HashMap<>(), productWise("qa", "API", Role.DEVELOPER.name()));
            User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));
            loginThroughOkta(Collections.singletonList("qa"));
            assertEquals(Role.NO_ACCESS, rbacOf(user).getRoleForScope(CONTEXT_SOURCE.DAST));

            setUp();
            saveOktaConfig(false, Collections.singletonMap("devs", Role.DEVELOPER.name()), new HashMap<>());
            User other = existingUser(Collections.singletonMap("API", Role.GUEST.name()));
            loginThroughOkta(Collections.singletonList("devs"));
            assertEquals(Role.DEVELOPER, rbacOf(other).getRoleForScope(CONTEXT_SOURCE.DAST));
        });
    }

    @Test
    public void oldStyleOnlyUserInConfigWithProductWiseRows() throws Exception {
        for (boolean toggle : new boolean[]{false, true}) {
            setUp();
            TestAccessChanges.withProducts(true, true, false, () -> {
                saveOktaConfig(toggle, Collections.singletonMap("devs", Role.DEVELOPER.name()), productWise("qa", "AGENTIC", Role.MEMBER.name()));
                User user = existingUser(Collections.singletonMap("API", Role.GUEST.name()));

                loginThroughOkta(Collections.singletonList("devs"));

                Map<String, String> expected = toggle ? roles("API", "NO_ACCESS", "AGENTIC", "DEVELOPER", "ENDPOINT", "DEVELOPER")
                        : roles("API", "DEVELOPER", "AGENTIC", "DEVELOPER", "ENDPOINT", "DEVELOPER");
                assertEquals("toggle " + toggle, expected, effectiveRoles(user, API_ARGUS_ATLAS));
            });
        }
    }
}
