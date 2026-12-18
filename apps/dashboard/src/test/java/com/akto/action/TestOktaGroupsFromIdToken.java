package com.akto.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.bson.Document;
import org.junit.Test;

import com.akto.MongoBasedTest;
import com.akto.action.user.OktaSsoAction;
import com.akto.dao.ConfigsDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config.OktaConfig;
import com.akto.util.Constants;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;

public class TestOktaGroupsFromIdToken extends MongoBasedTest {

    private static String jwt(String payloadJson) {
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        return enc.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + enc.encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8)) + ".sig";
    }

    private static final String TOKEN_WITH_GROUPS = jwt("{\"sub\":\"00u1\",\"groups\":[\"Akto Admins\",\"Everyone\"]}");
    private static final String TOKEN_WITHOUT_GROUPS = jwt("{\"sub\":\"00u1\"}");

    private static OktaConfig config(String authServerId, boolean groupsFromIdToken) {
        OktaConfig c = new OktaConfig(ACCOUNT_ID);
        c.setAuthorisationServerId(authServerId);
        c.setOktaDomainUrl("example.okta.com");
        c.setGroupsFromIdToken(groupsFromIdToken);
        return c;
    }

    @Test
    public void loginScopeUnchangedWhenOff() {
        assertEquals("openid%20email%20profile", config("", false).loginScope());
        assertEquals("openid%20email%20profile", config(null, false).loginScope());
        assertEquals("openid%20email%20profile", config("default", false).loginScope());
    }

    @Test
    public void loginScopeAddsGroupsOnlyForOrgAuthorizationServer() {
        assertEquals("openid%20email%20profile%20groups", config("", true).loginScope());
        assertEquals("openid%20email%20profile%20groups", config(null, true).loginScope());
        // a custom server would reject an undefined groups scope, so it is never asked for there
        assertEquals("openid%20email%20profile", config("default", true).loginScope());
        assertEquals("openid%20email%20profile", config("aus119ldmFwYGR8Cp416", true).loginScope());
    }

    @Test
    public void idTokenIgnoredWhenOff() {
        SignupAction action = new SignupAction();
        // same as before this change: no access token groups and no Management API token -> no groups
        assertTrue(action.resolveOktaGroups(config("", false), "00u1", TOKEN_WITHOUT_GROUPS, TOKEN_WITH_GROUPS, null).isEmpty());
    }

    @Test
    public void accessTokenGroupsWinWhenPresent() {
        SignupAction action = new SignupAction();
        String accessToken = jwt("{\"groups\":[\"From Access Token\"]}");
        assertEquals(Collections.singletonList("From Access Token"),
                action.resolveOktaGroups(config("default", false), "00u1", accessToken, TOKEN_WITH_GROUPS, null));
        assertEquals(Collections.singletonList("From Access Token"),
                action.resolveOktaGroups(config("", true), "00u1", accessToken, TOKEN_WITH_GROUPS, null));
    }

    @Test
    public void idTokenGroupsUsedWhenOnAndAccessTokenHasNone() {
        SignupAction action = new SignupAction();
        assertEquals(Arrays.asList("Akto Admins", "Everyone"),
                action.resolveOktaGroups(config("", true), "00u1", TOKEN_WITHOUT_GROUPS, TOKEN_WITH_GROUPS, null));
    }

    @Test
    public void missingOrBadIdTokenGivesNoGroups() {
        SignupAction action = new SignupAction();
        OktaConfig c = config("", true);
        assertTrue(action.resolveOktaGroups(c, "00u1", TOKEN_WITHOUT_GROUPS, null, null).isEmpty());
        assertTrue(action.resolveOktaGroups(c, "00u1", TOKEN_WITHOUT_GROUPS, TOKEN_WITHOUT_GROUPS, null).isEmpty());
        assertTrue(action.resolveOktaGroups(c, "00u1", TOKEN_WITHOUT_GROUPS, "not-a-jwt", null).isEmpty());
        assertTrue(action.resolveOktaGroups(c, "00u1", TOKEN_WITHOUT_GROUPS, jwt("{\"groups\":\"Akto Admins\"}"), null).isEmpty());
    }

    @Test
    public void userInfoGroupsUsedWhenIdTokenIsThin() {
        SignupAction action = new SignupAction();
        Map<String, Object> userInfo = new HashMap<>();
        userInfo.put("sub", "00u1");
        userInfo.put("groups", Arrays.asList("Akto Admins"));
        assertEquals(Collections.singletonList("Akto Admins"),
                action.resolveOktaGroups(config("", true), "00u1", TOKEN_WITHOUT_GROUPS, TOKEN_WITHOUT_GROUPS, userInfo));
        // the ID token wins over userinfo when it has groups
        assertEquals(Arrays.asList("Akto Admins", "Everyone"),
                action.resolveOktaGroups(config("", true), "00u1", TOKEN_WITHOUT_GROUPS, TOKEN_WITH_GROUPS, userInfo));
        // ignored when the setting is off
        assertTrue(action.resolveOktaGroups(config("", false), "00u1", TOKEN_WITHOUT_GROUPS, TOKEN_WITHOUT_GROUPS, userInfo).isEmpty());
        // a non-list groups value is ignored
        userInfo.put("groups", "Akto Admins");
        assertTrue(action.resolveOktaGroups(config("", true), "00u1", TOKEN_WITHOUT_GROUPS, TOKEN_WITHOUT_GROUPS, userInfo).isEmpty());
    }

    @Test
    public void flagPersistsAndOldConfigsDefaultToOff() {
        ConfigsDao.instance.getMCollection().drop();
        OktaConfig c = config("", true);
        ConfigsDao.instance.insertOne(c);

        OktaConfig saved = (OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(ACCOUNT_ID));
        assertTrue(saved.isGroupsFromIdToken());
        assertEquals("openid%20email%20profile%20groups", saved.loginScope());

        Document raw = ConfigsDao.instance.getMCollection().withDocumentClass(Document.class)
                .find(Filters.eq(Constants.ID, OktaConfig.getOktaId(ACCOUNT_ID))).first();
        assertFalse(raw.containsKey("loginScope"));

        // a config saved before this change has no field at all
        ConfigsDao.instance.updateOne(Filters.eq(Constants.ID, OktaConfig.getOktaId(ACCOUNT_ID)), Updates.unset(OktaConfig.GROUPS_FROM_ID_TOKEN));
        OktaConfig old = (OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(ACCOUNT_ID));
        assertFalse(old.isGroupsFromIdToken());
        assertEquals("openid%20email%20profile", old.loginScope());
    }

    @Test
    public void settingsSaveAndLoad() throws Exception {
        ConfigsDao.instance.getMCollection().drop();
        Context.accountId.set(ACCOUNT_ID);
        ConfigsDao.instance.insertOne(config("", false));

        OktaSsoAction save = new OktaSsoAction();
        save.setOktaGroupToAktoUserRoleMap(new HashMap<>());
        save.setGroupsFromIdToken(true);
        assertEquals("SUCCESS", save.saveOktaGroupRoleMapping());
        assertTrue(((OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(ACCOUNT_ID))).isGroupsFromIdToken());

        // a save that doesn't send the flag keeps it
        OktaSsoAction saveWithoutFlag = new OktaSsoAction();
        saveWithoutFlag.setOktaGroupToAktoUserRoleMap(new HashMap<>());
        assertNull(saveWithoutFlag.getGroupsFromIdToken());
        assertEquals("SUCCESS", saveWithoutFlag.saveOktaGroupRoleMapping());
        assertTrue(((OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(ACCOUNT_ID))).isGroupsFromIdToken());

        OktaSsoAction load = new OktaSsoAction();
        assertEquals("SUCCESS", load.execute());
        assertTrue(load.getGroupsFromIdToken());

        OktaSsoAction turnOff = new OktaSsoAction();
        turnOff.setOktaGroupToAktoUserRoleMap(new HashMap<>());
        turnOff.setGroupsFromIdToken(false);
        assertEquals("SUCCESS", turnOff.saveOktaGroupRoleMapping());
        assertFalse(((OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(ACCOUNT_ID))).isGroupsFromIdToken());
    }
}
