package com.akto.action.user;

import com.akto.audit_logs_util.Audit;
import com.akto.dto.audit_logs.Operation;
import com.akto.dto.audit_logs.Resource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.bson.conversions.Bson;

import com.akto.action.SignupAction;
import com.akto.action.TeamAction;
import com.akto.action.UserAction;
import com.akto.dao.ConfigsDao;
import com.akto.dao.CustomRoleDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config;
import com.akto.dto.Config.OktaConfig;
import com.akto.dto.CustomRole;
import com.akto.dto.RBAC;
import com.akto.util.Constants;
import com.akto.utils.RoleAssignment;
import com.akto.utils.SsoRoleMapping;
import com.akto.utils.sso.SsoUtils;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import com.mongodb.client.result.DeleteResult;

public class OktaSsoAction extends UserAction {

    private String clientId;
    private String clientSecret;
    private String authorisationServerId;
    private String oktaDomain;
    private String redirectUri;
    private String managementApiToken;
    private Map<String, String> oktaGroupToAktoUserRoleMap;
    private Map<String, Map<String, String>> oktaGroupToAktoScopeRoleMap;
    private boolean syncGroupsToUserTags;
    // null keeps the saved value (some saves, e.g. token edits, do not send it)
    private Boolean removeAccessWithoutGroup;
    // null keeps the saved value
    private Boolean groupsFromIdToken;
    private List<String> oktaGroupNames;

    private static boolean hasStoredOktaApiToken(OktaConfig c) {
        if (c == null) return false;
        String t = c.getManagementApiToken();
        return t != null && !t.isEmpty();
    }

    /** Client must not persist the dashboard mask string as the real token. */
    private static boolean isMaskedTokenSubmission(String s) {
        if (s == null) return false;
        String t = s.trim();
        return Constants.ASTERISK.equals(t) || t.contains("***");
    }

    public String addOktaSso() {
        if (SsoUtils.isAnySsoActive()) {
            addActionError("A SSO Integration already exists.");
            return ERROR.toUpperCase();
        }

        int accountId = Context.accountId.get();
        String incomingToken = this.managementApiToken;

        Config.OktaConfig oktaConfig = new Config.OktaConfig(accountId);
        oktaConfig.setClientId(clientId);
        oktaConfig.setClientSecret(clientSecret);
        oktaConfig.setAuthorisationServerId(authorisationServerId);
        oktaConfig.setOktaDomainUrl(oktaDomain);
        oktaConfig.setRedirectUri(redirectUri);
        oktaConfig.setAccountId(Context.accountId.get());
        if (incomingToken != null && !incomingToken.trim().isEmpty() && !isMaskedTokenSubmission(incomingToken)) {
            oktaConfig.setManagementApiToken(incomingToken.trim());
        }
        String userLogin = getSUser().getLogin();
        String domain = userLogin.split("@")[1];
        oktaConfig.setOrganizationDomain(domain);
        ConfigsDao.instance.insertOne(oktaConfig);

        this.managementApiToken = hasStoredOktaApiToken(oktaConfig) ? Constants.ASTERISK : null;

        return SUCCESS.toUpperCase();
    }

    public String deleteOktaSso() {
        int accountId = Context.accountId.get();
        Bson idFilter = Filters.eq(Constants.ID, OktaConfig.getOktaId(accountId));
        DeleteResult result = ConfigsDao.instance.deleteAll(idFilter);

        if (result.getDeletedCount() > 0) {
            SsoUtils.logoutUsersOfRemovedSso(accountId, Config.ConfigType.OKTA);
        }

        return SUCCESS.toUpperCase();
    }

    /**
     * Fetches Okta group names for autosuggest when adding mappings from the dashboard.
     * Uses all-groups API (no user ID). Requires API token to be configured.
     */
    public String fetchOktaGroups() {
        int accountId = Context.accountId.get();
        OktaConfig oktaConfig = (OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(accountId));
        if (oktaConfig == null) {
            addActionError("Okta SSO is not configured.");
            return ERROR.toUpperCase();
        }
        if (oktaConfig.getManagementApiToken() == null || oktaConfig.getManagementApiToken().isEmpty()) {
            addActionError("Management API token is not configured. Configure it in Edit to fetch Okta groups.");
            return ERROR.toUpperCase();
        }
        this.oktaGroupNames = SignupAction.fetchAllOktaGroupNamesFromManagementApi(
                oktaConfig.getManagementBaseUrl(), oktaConfig.getManagementApiToken());
        return SUCCESS.toUpperCase();
    }

    // audit: the Okta group mapping before this request and what was asked for
    public String auditOktaMapping() {
        OktaConfig existing = (OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(Context.accountId.get()));
        String before = existing == null ? "none" : existing.getOktaGroupToAktoUserRoleMap() + " productWise=" + existing.getOktaGroupToAktoScopeRoleMap()
                + " removeAccessWithoutGroup=" + existing.isRemoveAccessWithoutGroup() + " groupsFromIdToken=" + existing.isGroupsFromIdToken();
        return "before=" + before + " requested=" + oktaGroupToAktoUserRoleMap + " productWise=" + oktaGroupToAktoScopeRoleMap
                + " removeAccessWithoutGroup=" + removeAccessWithoutGroup + " groupsFromIdToken=" + groupsFromIdToken;
    }

    @Audit(description = "User changed the Okta group to role mapping", resource = Resource.SSO_CONFIG, operation = Operation.UPDATE, metadataGenerators = {"auditOktaMapping"})
    public String saveOktaGroupRoleMapping() {
        int accountId = Context.accountId.get();
        OktaConfig oktaConfig = (OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(accountId));
        if (oktaConfig == null) {
            addActionError("Okta SSO is not configured.");
            return ERROR.toUpperCase();
        }
        String incomingToken = this.managementApiToken;
        Map<String, String> activeMapping = new java.util.HashMap<>();
        if (oktaGroupToAktoUserRoleMap != null) {
            oktaGroupToAktoUserRoleMap.forEach((group, role) -> activeMapping.put(group, RoleAssignment.normalizeRoleName(role)));
        }
        Map<String, Map<String, String>> activeScopeMapping = new HashMap<>();
        if (oktaGroupToAktoScopeRoleMap != null) {
            oktaGroupToAktoScopeRoleMap.forEach((group, productRoles) -> {
                Map<String, String> normalized = new HashMap<>();
                if (productRoles != null) {
                    productRoles.forEach((product, role) -> normalized.put(product, RoleAssignment.normalizeRoleName(role)));
                }
                activeScopeMapping.put(group, normalized);
            });
        }
        String validationError = validateRoleMappingValues(activeMapping);
        if (validationError == null) {
            validationError = validateScopeRoleMapping(activeMapping, activeScopeMapping, RoleAssignment.productScopes(accountId));
        }
        if (validationError != null) {
            addActionError(validationError);
            return ERROR.toUpperCase();
        }

        // This flag only gates the periodic org-wide sync cron (device-tag writes happen there
        // exclusively, not at login) — the cron has no login session to read a JWT groups claim
        // from, so it can only run via the Management API. Reject enabling it without a token.
        boolean tokenPresentAfterSave;
        if (incomingToken == null) {
            tokenPresentAfterSave = hasStoredOktaApiToken(oktaConfig);
        } else if (incomingToken.trim().isEmpty()) {
            tokenPresentAfterSave = false;
        } else if (isMaskedTokenSubmission(incomingToken)) {
            tokenPresentAfterSave = hasStoredOktaApiToken(oktaConfig);
        } else {
            tokenPresentAfterSave = true;
        }
        if (syncGroupsToUserTags && !tokenPresentAfterSave) {
            addActionError("Set a Management API token before enabling group sync.");
            return ERROR.toUpperCase();
        }

        List<Bson> bsonUpdates = new ArrayList<>();
        bsonUpdates.add(Updates.set("oktaGroupToAktoUserRoleMap", activeMapping));
        bsonUpdates.add(Updates.set(OktaConfig.OKTA_GROUP_TO_AKTO_SCOPE_ROLE_MAP, activeScopeMapping));
        bsonUpdates.add(Updates.unset("groupRoleMapping"));
        bsonUpdates.add(Updates.unset("oktaRoleMapping"));
        bsonUpdates.add(Updates.set(OktaConfig.SYNC_GROUPS_TO_USER_TAGS, syncGroupsToUserTags));
        boolean noMapping = activeMapping.isEmpty() && activeScopeMapping.isEmpty();
        if (Boolean.TRUE.equals(removeAccessWithoutGroup) && noMapping) {
            addActionError("Map at least one Okta group to a role before managing roles from Okta.");
            return ERROR.toUpperCase();
        }
        if (removeAccessWithoutGroup != null) {
            bsonUpdates.add(Updates.set(OktaConfig.REMOVE_ACCESS_WITHOUT_GROUP, removeAccessWithoutGroup));
        } else if (noMapping) {
            bsonUpdates.add(Updates.set(OktaConfig.REMOVE_ACCESS_WITHOUT_GROUP, false));
        }
        if (groupsFromIdToken != null) {
            bsonUpdates.add(Updates.set(OktaConfig.GROUPS_FROM_ID_TOKEN, groupsFromIdToken));
        }
        if (incomingToken != null) {
            if (incomingToken.trim().isEmpty()) {
                bsonUpdates.add(Updates.unset(OktaConfig.MANAGEMENT_API_TOKEN));
            } else if (!isMaskedTokenSubmission(incomingToken)) {
                bsonUpdates.add(Updates.set(OktaConfig.MANAGEMENT_API_TOKEN, incomingToken.trim()));
            }
        }
        ConfigsDao.instance.updateOne(
            Filters.eq(Constants.ID, OktaConfig.getOktaId(accountId)),
            Updates.combine(bsonUpdates.toArray(new Bson[0]))
        );
        OktaConfig refreshed = (OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(accountId));
        this.managementApiToken = hasStoredOktaApiToken(refreshed) ? Constants.ASTERISK : null;
        return SUCCESS.toUpperCase();
    }

    private String validateRoleMappingValues(Map<String, String> mapping) {
        if (mapping == null) return null;
        Set<String> rolesSeen = new HashSet<>();
        for (Map.Entry<String, String> e : mapping.entrySet()) {
            String role = e.getValue();
            boolean isStandardRole = RBAC.Role.fromName(role) != null;
            if (!isStandardRole) {
                CustomRole customRole = CustomRoleDao.instance.findRoleByName(role);
                if (customRole == null) {
                    return "The role " + role + " doesn't exist anymore. Pick another role for " + e.getKey() + ".";
                }
            }
            if (!rolesSeen.add(role)) {
                return "Each Akto role can be mapped to only one Okta group. " + role + " is mapped more than once.";
            }
        }
        return null;
    }

    @Override
    public String execute() throws Exception {
        int accountId = Context.accountId.get();
        Config.OktaConfig oktaConfig = (Config.OktaConfig) ConfigsDao.instance.findOne(Constants.ID, OktaConfig.getOktaId(accountId));

        if (SsoUtils.isAnySsoActive() && oktaConfig == null) {
            addActionError("A different SSO Integration already exists.");
            return ERROR.toUpperCase();
        }

        if (oktaConfig != null) {
            this.clientId = oktaConfig.getClientId();
            this.oktaDomain = oktaConfig.getOktaDomainUrl();
            this.authorisationServerId = oktaConfig.getAuthorisationServerId();
            this.redirectUri = oktaConfig.getRedirectUri();
            this.oktaGroupToAktoUserRoleMap = oktaConfig.getOktaGroupToAktoUserRoleMap();
            this.oktaGroupToAktoScopeRoleMap = oktaConfig.getOktaGroupToAktoScopeRoleMap();
            this.syncGroupsToUserTags = oktaConfig.isSyncGroupsToUserTags();
            this.removeAccessWithoutGroup = oktaConfig.isRemoveAccessWithoutGroup();
            this.groupsFromIdToken = oktaConfig.isGroupsFromIdToken();
            this.managementApiToken = hasStoredOktaApiToken(oktaConfig) ? Constants.ASTERISK : null;
        } else {
            this.managementApiToken = null;
            this.syncGroupsToUserTags = false;
        }

        return SUCCESS.toUpperCase();
    }

    public String getOktaDomain() {
        return oktaDomain;
    }

    public void setOktaDomain(String oktaDomain) {
        this.oktaDomain = oktaDomain;
    }

    public String getAuthorisationServerId() {
        return authorisationServerId;
    }
    public void setAuthorisationServerId(String authorisationServerId) {
        this.authorisationServerId = authorisationServerId;
    }

    public void setClientSecret(String clientSecret) {
        this.clientSecret = clientSecret;
    }

    public String getClientId() {
        return clientId;
    }
    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getRedirectUri() {
        return redirectUri;
    }
    public void setRedirectUri(String redirectUri) {
        this.redirectUri = redirectUri;
    }

    public Map<String, String> getOktaGroupToAktoUserRoleMap() {
        return oktaGroupToAktoUserRoleMap;
    }
    public void setOktaGroupToAktoUserRoleMap(Map<String, String> oktaGroupToAktoUserRoleMap) {
        this.oktaGroupToAktoUserRoleMap = oktaGroupToAktoUserRoleMap;
    }

    public boolean isSyncGroupsToUserTags() {
        return syncGroupsToUserTags;
    }
    public void setSyncGroupsToUserTags(boolean syncGroupsToUserTags) {
        this.syncGroupsToUserTags = syncGroupsToUserTags;
    }

    public Boolean getRemoveAccessWithoutGroup() {
        return removeAccessWithoutGroup;
    }
    public void setRemoveAccessWithoutGroup(Boolean removeAccessWithoutGroup) {
        this.removeAccessWithoutGroup = removeAccessWithoutGroup;
    }

    public Boolean getGroupsFromIdToken() {
        return groupsFromIdToken;
    }
    public void setGroupsFromIdToken(Boolean groupsFromIdToken) {
        this.groupsFromIdToken = groupsFromIdToken;
    }

    public void setManagementApiToken(String managementApiToken) {
        this.managementApiToken = managementApiToken;
    }

    public String getManagementApiToken() {
        return managementApiToken;
    }

    public List<String> getOktaGroupNames() {
        return oktaGroupNames != null ? oktaGroupNames : Collections.<String>emptyList();
    }

    public Map<String, Map<String, String>> getOktaGroupToAktoScopeRoleMap() {
        return oktaGroupToAktoScopeRoleMap;
    }
    public void setOktaGroupToAktoScopeRoleMap(Map<String, Map<String, String>> oktaGroupToAktoScopeRoleMap) {
        this.oktaGroupToAktoScopeRoleMap = oktaGroupToAktoScopeRoleMap;
    }

    private String validateScopeRoleMapping(Map<String, String> groupRoleMapping, Map<String, Map<String, String>> groupScopeRoleMapping, Set<String> products) {
        Map<String, String> pairOwners = new HashMap<>();
        for (Map.Entry<String, Map<String, String>> entry : groupScopeRoleMapping.entrySet()) {
            String group = entry.getKey();
            if (groupRoleMapping.containsKey(group)) {
                return "The Okta group " + group + " is already mapped. Remove it first to change.";
            }
            if (entry.getValue().isEmpty()) {
                return "Pick at least one product for " + group + ".";
            }
            for (Map.Entry<String, String> productRole : entry.getValue().entrySet()) {
                String product = productRole.getKey();
                String role = productRole.getValue();
                if (!products.contains(product)) {
                    return "Your account doesn't have " + TeamAction.getScopeDisplayLabel(product) + ".";
                }
                String roleError = SsoRoleMapping.validateGroupRoleMapping(Collections.singletonMap(group, role), null);
                if (roleError != null) {
                    return roleError;
                }
                String owner = pairOwners.put(product + " " + role, group);
                if (owner != null) {
                    return role + " in " + TeamAction.getScopeDisplayLabel(product) + " is already mapped to the Okta group " + owner + ".";
                }
            }
        }
        return null;
    }

}
