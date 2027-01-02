package com.akto.interceptor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.akto.MongoBasedTest;
import com.akto.action.ApiCollectionsAction;
import com.akto.action.RoleAction;
import com.akto.dao.ApiCollectionsDao;
import com.akto.dto.ApiCollection;
import com.akto.dao.CustomRoleDao;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dto.CustomRole;
import com.akto.dto.rbac.CollectionRule;
import com.akto.dto.RBAC;
import com.akto.dto.RBAC.Role;
import com.akto.dto.User;
import com.akto.dto.rbac.RbacEnums;
import com.akto.dto.rbac.RbacEnums.Feature;
import com.akto.dto.rbac.RbacEnums.ReadWriteAccess;
import com.akto.util.Pair;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

public class TestRbacGuards extends MongoBasedTest {

    /*
     * Actions that run without the role check: login / signup / SSO callbacks, health and metrics,
     * public tools, and a few reads not reviewed yet. Adding a new action here needs a reason.
     */
    private static final Set<String> ACTIONS_WITHOUT_ROLE_CHECK = new HashSet<>(Arrays.asList(
            "home", "verify-email", "metrics", "detailedMetrics", "mongo-error", "api/inventory/*/openapi", "api/health",
            "auth/login", "dashboard/accessToken", "api/me", "api/saveSubscription", "validate", "api/createNewTeam",
            "signup-email", "signup-google", "signup-github", "authorization-code/callback", "okta-initiate-login",
            "signup-azure-saml", "trigger-saml-sso", "callback-google-saml", "callback-jumpcloud-saml", "signup-onelogin-saml", "signup-onelogin-oidc", "middleware/config",
            "api/deleteApisBasedOnHeader", "api/logout", "auth0-logout", "api/fetchAccountConfig",
            "api/fetchVulnerableRequests",
            "api/fetchParamsStatus", "api/fetchRemediationInfo", "api/fetchActiveTestRunsStatus", "copilot/oauth/callback",
            "api/fetchRuntimeInstances", "api/fetchRuntimeMetrics", 
            "api/fetchTestingRunPlaygroundStatus", "callback",
            "api/downloadReportPDF",
            "auth/sendPasswordResetLink", "auth/resetPassword", "api/findSvcToSvcGraphEdges", "api/findSvcToSvcGraphNodes",
            "api/downloadSamplePdf", "api/wrapped",
            // MCP OAuth: public protocol endpoints, and consent APIs that check the user's role per product inside the action
            "oauth/register", "oauth/authorize", "oauth/token",
            "api/mcpOAuth/fetchAuthorizeRequest", "api/mcpOAuth/approveAuthorizeRequest", "api/mcpOAuth/denyAuthorizeRequest"
    ));

    private static final List<String> MUTATING_ACTION_PREFIXES = Arrays.asList(
            "delete", "bulkdelete", "update", "save", "create", "remove", "start",
            "unset", "set", "mark", "modify", "clear", "reset", "purge", "trigger"
    );

    /*
     * Actions whose name starts with a mutating prefix but that are verified read-only.
     * Any new entry must include a concrete justification.
     */
    private static final Map<String, String> READ_ONLY_MUTATING_PREFIX_ALLOWLIST;
    static {
        Map<String, String> allowlist = new HashMap<>();
        allowlist.put("api/startPolicyReplay", "in-memory comparison only; never persists");
        READ_ONLY_MUTATING_PREFIX_ALLOWLIST = Collections.unmodifiableMap(allowlist);
    }

    private static boolean hasMutatingPrefix(String value) {
        if (value == null || value.isEmpty()) return false;
        String shortName = (value.contains("/") ? value.substring(value.lastIndexOf('/') + 1) : value).toLowerCase(java.util.Locale.ROOT);
        for (String prefix : MUTATING_ACTION_PREFIXES) {
            if (shortName.startsWith(prefix)) return true;
        }
        return false;
    }

    private static Map<String, String> roleCheckParams(Element action) {
        NodeList refs = action.getElementsByTagName("interceptor-ref");
        for (int i = 0; i < refs.getLength(); i++) {
            Element ref = (Element) refs.item(i);
            if (!"roleAccessInterceptor".equals(ref.getAttribute("name"))) continue;
            Map<String, String> params = new HashMap<>();
            NodeList paramNodes = ref.getElementsByTagName("param");
            for (int j = 0; j < paramNodes.getLength(); j++) {
                Element param = (Element) paramNodes.item(j);
                params.put(param.getAttribute("name"), param.getTextContent().trim());
            }
            return params;
        }
        return null;
    }

    @Test
    public void testEveryActionHasAValidRoleCheck() throws Exception {
        Document struts = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new File("src/main/resources/struts.xml"));
        NodeList actions = struts.getElementsByTagName("action");
        Set<String> features = new HashSet<>();
        for (RbacEnums.Feature feature : RbacEnums.Feature.values()) features.add(feature.name());
        List<String> problems = new ArrayList<>();

        for (int i = 0; i < actions.getLength(); i++) {
            Element action = (Element) actions.item(i);
            String name = action.getAttribute("name");
            Map<String, String> params = roleCheckParams(action);
            if (params == null) {
                if (!ACTIONS_WITHOUT_ROLE_CHECK.contains(name)) problems.add(name + ": no role check");
                continue;
            }
            String label = params.get("featureLabel");
            if (!features.contains(label)) problems.add(name + ": unknown featureLabel " + label);
            String accessType = params.get("accessType");
            if (!"READ".equals(accessType) && !"READ_WRITE".equals(accessType)) problems.add(name + ": bad accessType " + accessType);
            String collectionScope = params.get("collectionScope");
            if (collectionScope != null) {
                try {
                    RbacEnums.CollectionScope.valueOf(collectionScope);
                } catch (IllegalArgumentException e) {
                    problems.add(name + ": bad collectionScope " + collectionScope);
                }
            }
        }
        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    @Test
    public void testMutatingPrefixActionsRequireWriteAccess() throws Exception {
        Document struts = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new File("src/main/resources/struts.xml"));
        NodeList actions = struts.getElementsByTagName("action");
        List<String> problems = new ArrayList<>();

        for (int i = 0; i < actions.getLength(); i++) {
            Element action = (Element) actions.item(i);
            String name = action.getAttribute("name");
            String method = action.getAttribute("method");
            Map<String, String> params = roleCheckParams(action);
            if (params == null) continue;
            if (!hasMutatingPrefix(name) && !hasMutatingPrefix(method)) continue;

            if ("READ".equals(params.get("accessType"))) {
                String reason = READ_ONLY_MUTATING_PREFIX_ALLOWLIST.get(name);
                if (reason == null || reason.trim().isEmpty()) {
                    problems.add(name + " (method=" + method + "): mutating-prefix action has accessType=READ");
                }
            }
        }
        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    @Test
    public void testRoleFromName() {
        assertEquals(Role.MEMBER, Role.fromName("MEMBER"));
        assertEquals(Role.MEMBER, Role.fromName("SECURITY ENGINEER"));
        assertEquals(Role.THREAT_ENGINEER, Role.fromName("THREAT ENGINEER"));
        assertEquals(Role.NO_ACCESS, Role.fromName("NO_ACCESS"));
        assertNull(Role.fromName("SOME_DELETED_ROLE"));
        assertNull(Role.fromName(null));
    }

    private static Role storedRole(int userId, String role) {
        Map<String, String> scopeRoleMapping = new HashMap<>();
        scopeRoleMapping.put(CONTEXT_SOURCE.API.name(), role);
        RBACDao.instance.insertOne(new RBAC(userId, null, ACCOUNT_ID, scopeRoleMapping));
        RBACDao.instance.deleteUserEntryFromCache(new Pair<>(userId, ACCOUNT_ID));
        return RBACDao.getCurrentRoleForUser(userId, ACCOUNT_ID);
    }

    @Test
    public void testStoredRoleResolution() {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.API);
        RBACDao.instance.getMCollection().drop();
        CustomRoleDao.instance.getMCollection().drop();
        CustomRoleDao.instance.insertOne(new CustomRole("TEAM_ROLE", Role.THREAT_ENGINEER.name(), new ArrayList<>(), false, false, new ArrayList<>()));

        assertEquals(Role.ADMIN, storedRole(201, "ADMIN"));
        assertEquals(Role.MEMBER, storedRole(202, "SECURITY ENGINEER")); // display name stored by older signups
        assertEquals(Role.THREAT_ENGINEER, storedRole(203, "TEAM_ROLE"));
        assertEquals(Role.NO_ACCESS, storedRole(204, "SOME_DELETED_ROLE")); // no access, not an exception
        assertEquals(Role.ADMIN, storedRole(205, "admin")); // any case
        // and it sees no collections (an empty list would mean all of them)
        assertEquals(Collections.singletonList(RBACDao.NO_COLLECTION_ID), RBACDao.instance.getUserCollectionsById(204, ACCOUNT_ID));
        assertEquals(new ArrayList<>(), RBACDao.instance.getUserCollectionsById(202, ACCOUNT_ID)); // built-in role: all, as before
    }

    private static void insertRole(String name, Role baseRole, boolean threatToggle, Map<String, String> overrides) {
        CustomRole role = new CustomRole(name, baseRole.name(), new ArrayList<>(), false, threatToggle, new ArrayList<>());
        role.setPermissionOverrides(overrides);
        CustomRoleDao.instance.insertOne(role);
        CustomRoleDao.clearRoleCache();
    }

    private static ReadWriteAccess access(int userId, Feature feature) {
        Role role = RBACDao.getCurrentRoleForUser(userId, ACCOUNT_ID);
        return RBACDao.resolveFeatureAccess(userId, ACCOUNT_ID, feature, role.getReadWriteAccessForFeature(feature));
    }

    @Test
    public void testPermissionOverrides() {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.API);
        RBACDao.instance.getMCollection().drop();
        CustomRoleDao.instance.getMCollection().drop();

        Map<String, String> runtimeAdmin = new HashMap<>();
        runtimeAdmin.put(Feature.THREAT_SETTINGS.name(), ReadWriteAccess.NO_ACCESS.name());
        runtimeAdmin.put(Feature.INVITE_MEMBERS.name(), ReadWriteAccess.READ.name());
        runtimeAdmin.put(Feature.ADMIN_ACTIONS.name(), ReadWriteAccess.READ_WRITE.name()); // never applied
        insertRole("RUNTIME_ADMIN", Role.THREAT_ENGINEER, false, runtimeAdmin);
        insertRole("MEMBER_WITH_THREAT", Role.MEMBER, true, null);
        insertRole("PLAIN_MEMBER", Role.MEMBER, false, null);

        storedRole(301, "RUNTIME_ADMIN");
        assertEquals(ReadWriteAccess.READ_WRITE, access(301, Feature.THREAT_PROTECTION));
        assertEquals(ReadWriteAccess.NO_ACCESS, access(301, Feature.THREAT_SETTINGS));
        assertEquals(ReadWriteAccess.READ, access(301, Feature.INVITE_MEMBERS));
        assertEquals(ReadWriteAccess.READ, access(301, Feature.ADMIN_ACTIONS));

        // threat settings follow threat protection, including the existing toggle, so nothing changes by default
        storedRole(302, "MEMBER_WITH_THREAT");
        assertEquals(ReadWriteAccess.READ_WRITE, access(302, Feature.THREAT_SETTINGS));
        storedRole(303, "PLAIN_MEMBER");
        assertEquals(ReadWriteAccess.NO_ACCESS, access(303, Feature.THREAT_SETTINGS));
        storedRole(304, "THREAT_ENGINEER");
        assertEquals(ReadWriteAccess.READ_WRITE, access(304, Feature.THREAT_SETTINGS));

        // an override on threat protection also covers threat settings, unless those are changed on their own
        Map<String, String> noThreat = new HashMap<>();
        noThreat.put(Feature.THREAT_PROTECTION.name(), ReadWriteAccess.NO_ACCESS.name());
        insertRole("TE_WITHOUT_THREAT", Role.THREAT_ENGINEER, false, noThreat);
        storedRole(305, "TE_WITHOUT_THREAT");
        assertEquals(ReadWriteAccess.NO_ACCESS, access(305, Feature.THREAT_SETTINGS));

        for (Role role : Role.values()) {
            assertEquals(role.getReadWriteAccessForFeature(Feature.THREAT_PROTECTION), role.getReadWriteAccessForFeature(Feature.THREAT_SETTINGS));
        }
    }

    @Test
    public void testScriptsPermission() {
        Context.accountId.set(ACCOUNT_ID);
        Context.contextSource.set(CONTEXT_SOURCE.API);
        RBACDao.instance.getMCollection().drop();
        CustomRoleDao.instance.getMCollection().drop();

        // admins edit scripts by default; every other built-in role can only read them, as before
        for (Role role : Role.values()) {
            ReadWriteAccess expected = role == Role.ADMIN ? ReadWriteAccess.READ_WRITE : ReadWriteAccess.READ;
            assertEquals(role.name(), expected, role.getReadWriteAccessForFeature(Feature.TEST_SCRIPTS));
        }

        Map<String, String> withScripts = new HashMap<>();
        withScripts.put(Feature.TEST_SCRIPTS.name(), ReadWriteAccess.READ_WRITE.name());
        insertRole("DEVELOPER_WITH_SCRIPTS", Role.DEVELOPER, false, withScripts);
        storedRole(311, "DEVELOPER_WITH_SCRIPTS");
        assertEquals(ReadWriteAccess.READ_WRITE, access(311, Feature.TEST_SCRIPTS));

        Map<String, String> noScripts = new HashMap<>();
        noScripts.put(Feature.TEST_SCRIPTS.name(), ReadWriteAccess.NO_ACCESS.name());
        insertRole("ADMIN_WITHOUT_SCRIPTS", Role.ADMIN, false, noScripts);
        storedRole(312, "ADMIN_WITHOUT_SCRIPTS");
        assertEquals(ReadWriteAccess.NO_ACCESS, access(312, Feature.TEST_SCRIPTS));
    }

    private static RoleAction roleAction(String name, Map<String, String> overrides) {
        RoleAction action = new RoleAction();
        Map<String, Object> session = new HashMap<>();
        User admin = new User();
        admin.setId(1);
        session.put("user", admin);
        action.setSession(session);
        action.setRoleName(name);
        action.setBaseRole(Role.MEMBER.name());
        action.setApiCollectionIds(new ArrayList<>());
        action.setPermissionOverrides(overrides);
        return action;
    }

    @Test
    public void testRoleActionValidation() {
        Context.accountId.set(ACCOUNT_ID);
        CustomRoleDao.instance.getMCollection().drop();
        assertEquals("ERROR", roleAction("admin", null).createCustomRole()); // reserved name in any case

        Map<String, String> bad = new HashMap<>();
        bad.put(Feature.ADMIN_ACTIONS.name(), ReadWriteAccess.READ_WRITE.name());
        assertEquals("ERROR", roleAction("TEAM_X", bad).createCustomRole());
        bad.clear();
        bad.put("NOT_A_FEATURE", ReadWriteAccess.READ.name());
        assertEquals("ERROR", roleAction("TEAM_X", bad).createCustomRole());

        Map<String, String> good = new HashMap<>();
        good.put(Feature.INVITE_MEMBERS.name(), ReadWriteAccess.NO_ACCESS.name());
        assertEquals("SUCCESS", roleAction("TEAM_X", good).createCustomRole());
        assertEquals(good, CustomRoleDao.instance.findRoleByName("TEAM_X").getPermissionOverrides());
    }

    @Test
    public void testRuleMatchesSavedWithTheRole() {
        Context.accountId.set(ACCOUNT_ID);
        CustomRoleDao.instance.getMCollection().drop();
        ApiCollectionsDao.instance.getMCollection().drop();
        ApiCollection matching = ApiCollection.createManualCollection(21, "team-a-agent");
        matching.setHostName("team-a-agent.example.com");
        ApiCollectionsDao.instance.insertOne(matching);
        ApiCollection other = ApiCollection.createManualCollection(22, "team-b-agent");
        other.setHostName("team-b-agent.example.com");
        ApiCollectionsDao.instance.insertOne(other);

        RoleAction create = roleAction("TEAM_RULES", null);
        create.setCollectionRules(java.util.Collections.singletonList(new CollectionRule("^team-a-", null, null)));
        assertEquals("SUCCESS", create.createCustomRole());
        assertEquals(java.util.Collections.singletonList(21), CustomRoleDao.instance.findRoleByName("TEAM_RULES").getRuleCollectionIds());

        // a pattern Java accepts but Mongo can't run is refused, so the role never keeps matches of an older pattern
        RoleAction update = roleAction("TEAM_RULES", null);
        update.setCollectionRules(java.util.Collections.singletonList(new CollectionRule("\\p{javaLowerCase}+", null, null)));
        assertEquals("ERROR", update.updateCustomRole());
        assertEquals("This host pattern can't be used. Use a standard regular expression.", update.getActionErrors().iterator().next());
        CustomRole saved = CustomRoleDao.instance.findRoleByName("TEAM_RULES");
        assertEquals("^team-a-", saved.getCollectionRules().get(0).getHostRegex());
        assertEquals(java.util.Collections.singletonList(21), saved.getRuleCollectionIds());

        RoleAction retarget = roleAction("TEAM_RULES", null);
        retarget.setCollectionRules(java.util.Collections.singletonList(new CollectionRule("^team-b-", null, null)));
        assertEquals("SUCCESS", retarget.updateCustomRole());
        assertEquals(java.util.Collections.singletonList(22), CustomRoleDao.instance.findRoleByName("TEAM_RULES").getRuleCollectionIds());
    }

    private static List<Integer> grantedCollections(int userId) {
        return RBACDao.instance.findOne(com.mongodb.client.model.Filters.and(
                com.mongodb.client.model.Filters.eq(RBAC.USER_ID, userId),
                com.mongodb.client.model.Filters.eq(RBAC.ACCOUNT_ID, ACCOUNT_ID))).getApiCollectionsId();
    }

    @Test
    public void testDeletingLastCollectionKeepsUserLimited() {
        Context.accountId.set(ACCOUNT_ID);
        Context.userId.set(null);
        ApiCollectionsDao.instance.getMCollection().drop();
        RBACDao.instance.getMCollection().drop();
        ApiCollectionsDao.instance.insertOne(ApiCollection.createManualCollection(11, "team-a-only"));
        ApiCollectionsDao.instance.insertOne(ApiCollection.createManualCollection(12, "team-a-other"));
        for (int[] grant : new int[][]{{401, 11}, {402, 11, 12}}) {
            RBAC rbac = new RBAC(grant[0], Role.MEMBER.name(), ACCOUNT_ID);
            List<Integer> ids = new ArrayList<>();
            for (int i = 1; i < grant.length; i++) ids.add(grant[i]);
            rbac.setApiCollectionsId(ids);
            RBACDao.instance.insertOne(rbac);
        }

        ApiCollectionsAction action = new ApiCollectionsAction();
        action.setApiCollections(Collections.singletonList(ApiCollection.createManualCollection(11, "team-a-only")));
        action.deleteMultipleCollections();

        // an empty list would mean "all collections", so the last grant is kept (and now matches nothing)
        assertEquals(Collections.singletonList(11), grantedCollections(401));
        assertEquals(Collections.singletonList(12), grantedCollections(402));
    }

    private static Map<String, Map<String, String>> roleCheckParamsByAction() throws Exception {
        Document struts = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new File("src/main/resources/struts.xml"));
        NodeList actions = struts.getElementsByTagName("action");
        Map<String, Map<String, String>> result = new HashMap<>();
        for (int i = 0; i < actions.getLength(); i++) {
            Element action = (Element) actions.item(i);
            Map<String, String> params = roleCheckParams(action);
            if (params != null) result.put(action.getAttribute("name"), params);
        }
        return result;
    }

    private static Set<Role> rolesAllowed(Map<String, String> params) {
        Set<Role> allowed = new HashSet<>();
        Feature feature = Feature.valueOf(params.get("featureLabel"));
        for (Role role : Role.values()) {
            if (role == Role.NO_ACCESS) continue; // refused earlier, before the feature check
            ReadWriteAccess access = role.getReadWriteAccessForFeature(feature);
            if (RoleAccessInterceptor.hasRequiredAccess(feature.name(), params.get("accessType"), access, role.getName().toUpperCase())) {
                allowed.add(role);
            }
        }
        return allowed;
    }

    /*
     * Which built-in roles can call sensitive actions, straight from struts.xml and the role definitions.
     * A relabelled action or a changed role map that widens access fails here.
     */
    @Test
    public void testSensitiveActionsMatrix() throws Exception {
        Map<String, Map<String, String>> actions = roleCheckParamsByAction();
        Set<Role> adminOnly = new HashSet<>(Collections.singletonList(Role.ADMIN));
        Set<Role> teamManagers = new HashSet<>(Arrays.asList(Role.ADMIN, Role.MEMBER, Role.THREAT_ENGINEER, Role.THREAT_VIEWER));
        Set<Role> threatSettings = new HashSet<>(Arrays.asList(Role.ADMIN, Role.THREAT_ENGINEER));
        Set<Role> integrationWriters = new HashSet<>(Arrays.asList(Role.ADMIN, Role.DEVELOPER));
        // creating a token is a USER_ACTIONS write, which every role has, so every role except NO_ACCESS (Security Engineer and Guest included)
        Set<Role> tokenCreators = new HashSet<>(Arrays.asList(Role.ADMIN, Role.MEMBER, Role.DEVELOPER, Role.GUEST, Role.THREAT_ENGINEER, Role.THREAT_VIEWER));

        Map<String, Set<Role>> expected = new HashMap<>();
        for (String action : Arrays.asList("api/createCustomRole", "api/updateCustomRole", "api/deleteCustomRole",
                "api/saveSamlGroupRoleMapping", "api/removeUser", "api/makeAdmin", "api/resetUserPassword",
                "api/updateUserCollections", "api/fetchApiAuditLogsFromDb",
                // the Tokens tab on Module Info: only an admin can list or revoke tokens
                "api/fetchAuthTokens", "api/revokeAuthToken", "api/revokeAllAuthTokens")) {
            expected.put(action, adminOnly);
        }
        expected.put("api/createAuthToken", tokenCreators);
        // a READ check would skip the audit-log entry, which only READ_WRITE actions get
        assertEquals("READ_WRITE", actions.get("api/createAuthToken").get("accessType"));
        // every role can call it (as before); who can change whom is decided inside the action
        expected.put("api/updateUserScopeRoleMapping", new HashSet<>(Arrays.asList(Role.ADMIN, Role.MEMBER, Role.DEVELOPER, Role.GUEST, Role.THREAT_ENGINEER, Role.THREAT_VIEWER)));
        expected.put("api/inviteUsers", teamManagers);
        expected.put("api/modifyThreatConfiguration", threatSettings);
        expected.put("api/toggleArchivalEnabled", threatSettings);
        expected.put("api/deleteAllMaliciousEvents", threatSettings);
        expected.put("api/addDatadogIntegration", integrationWriters);
        expected.put("api/addSplunkIntegration", integrationWriters);
        expected.put("api/addAwsWafIntegration", integrationWriters);

        List<String> issue6997WriteActions = Arrays.asList(
                "api/deleteExtraApiInfo",
                "api/deleteNonHostSTIs",
                "api/updateAgentSubprocess",
                "api/updateStateOfDiscoveryAgentRun"
        );
        for (String action : issue6997WriteActions) {
            expected.put(action, teamManagers);
        }

        for (Map.Entry<String, Set<Role>> entry : expected.entrySet()) {
            Map<String, String> params = actions.get(entry.getKey());
            assertTrue(entry.getKey() + " has no role check", params != null);
            assertEquals(entry.getKey(), entry.getValue(), rolesAllowed(params));
        }

        for (String action : issue6997WriteActions) {
            Map<String, String> params = actions.get(action);
            assertEquals(action, "READ_WRITE", params.get("accessType"));
            Set<Role> allowed = rolesAllowed(params);
            assertFalse(action + " must deny GUEST", allowed.contains(Role.GUEST));
            assertFalse(action + " must deny DEVELOPER", allowed.contains(Role.DEVELOPER));
        }

        // CleanAction.unsetTemp() mutates SingleTypeInfo via updateMany(Updates.unset("temp_retain"))
        Map<String, String> unsetTempParams = actions.get("api/unsetTemp");
        assertTrue("api/unsetTemp has no role check", unsetTempParams != null);
        assertEquals("api/unsetTemp", "READ_WRITE", unsetTempParams.get("accessType"));
        Set<Role> unsetTempAllowed = rolesAllowed(unsetTempParams);
        assertFalse("api/unsetTemp must deny GUEST", unsetTempAllowed.contains(Role.GUEST));
        assertFalse("api/unsetTemp must deny DEVELOPER", unsetTempAllowed.contains(Role.DEVELOPER));

        // users, roles and SSO change access to every collection: admins limited to some collections can't
        for (String action : Arrays.asList("api/createCustomRole", "api/updateCustomRole", "api/deleteCustomRole", "api/removeUser",
                "api/makeAdmin", "api/updateUserCollections", "api/resetUserPassword", "api/addSAMLSso", "api/deleteSamlSso",
                "api/saveSamlGroupRoleMapping", "api/addOktaSso", "api/deleteOktaSso", "api/saveOktaGroupRoleMapping",
                "api/addGithubSso", "api/deleteGithubSso")) {
            assertEquals(action, "ALL_COLLECTIONS", actions.get(action).get("collectionScope"));
        }
    }
}
