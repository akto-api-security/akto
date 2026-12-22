package com.akto.dto;

import com.akto.dao.context.Context;


import org.bson.types.ObjectId;

import com.akto.dao.CustomRoleDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.dto.rbac.*;

import com.akto.dto.rbac.RbacEnums.Feature;
import com.akto.dto.rbac.RbacEnums.ReadWriteAccess;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;

public class RBAC {

    private ObjectId id;
    private int userId;

    public static final String USER_ID = "userId";
    private String role;
    public static final String ROLE = "role";
    private int accountId;
    public static final String ACCOUNT_ID = "accountId";
    private List<Integer> apiCollectionsId;
    public static final String API_COLLECTIONS_ID = "apiCollectionsId";

    public static final String ALLOWED_FEATURES_FOR_USER = "allowedFeaturesForUser";

    @Getter
    @Setter
    private List<String> allowedFeaturesForUser;

    // Epoch seconds after which the user has no access in this account (0 = never). Set per user for time-bound access.
    public static final String ACCESS_EXPIRES_AT = "accessExpiresAt";
    @Getter
    @Setter
    private int accessExpiresAt;

    /** Short description of the user's roles for audit logs, e.g. "{API=ADMIN, AGENTIC=TEAM_A}" plus any expiry. */
    public String accessSummary() {
        String roles = (scopeRoleMapping != null && !scopeRoleMapping.isEmpty()) ? new java.util.TreeMap<>(scopeRoleMapping).toString() : String.valueOf(role);
        return accessExpiresAt > 0 ? roles + " expiresAt=" + accessExpiresAt : roles;
    }

    public boolean hasAccessExpired() {
        return accessExpiresAt > 0 && accessExpiresAt <= Context.now();
    }

    public static final String SCOPE_ROLE_MAPPING = "scopeRoleMapping";
    @Getter
    @Setter
    private Map<String, String> scopeRoleMapping;

    public enum Role {
        ADMIN("ADMIN",new AdminRoleStrategy()),
        MEMBER("SECURITY ENGINEER", new MemberRoleStrategy()),
        DEVELOPER("DEVELOPER", new DeveloperRoleStrategy()),
        GUEST("GUEST", new GuestRoleStrategy()),
        THREAT_ENGINEER("THREAT ENGINEER", new ThreatEngineerRoleStrategy()),
        THREAT_VIEWER("THREAT VIEWER", new ThreatViewerRoleStrategy()),
        NO_ACCESS("NO_ACCESS", new NoAccessRoleStrategy());

        private final RoleStrategy roleStrategy;
        private String name;

        Role(String name ,RoleStrategy roleStrategy) {
            this.roleStrategy = roleStrategy;
            this.name = name;
        }

        public Role[] getRoleHierarchy() {
            return roleStrategy.getRoleHierarchy();
        }

        public ReadWriteAccess getReadWriteAccessForFeature(Feature feature) {
            if (feature == Feature.TRACES_PAGE) {
                // Never inherit sensitive content access from a group's default.
                return this == Role.ADMIN ? ReadWriteAccess.READ : ReadWriteAccess.NO_ACCESS;
            }
            if (feature == Feature.THREAT_SETTINGS) {
                // same as threat protection unless a custom role overrides it
                feature = Feature.THREAT_PROTECTION;
            }
            if (feature == Feature.TEST_SCRIPTS && this != Role.ADMIN) {
                // other roles can read scripts as before; a custom role can give read and write
                return ReadWriteAccess.READ;
            }
            // change default for dev and and feature label to NO_ACCESS
            ReadWriteAccess defaultAccess = ReadWriteAccess.READ;
            if(this.name.equals(Role.DEVELOPER.name()) || this.name.equals(Role.GUEST.name())){
                if(feature.getAccessGroup().equals(RbacEnums.AccessGroups.PII_DATA)){
                    defaultAccess = ReadWriteAccess.NO_ACCESS;
                }
            }
            return roleStrategy.getFeatureAccessMap().getOrDefault(feature, defaultAccess);
        }

        public String getName() {
            return name;
        }

        /** Role for a stored role string: the enum name, or the display name some older records store (e.g. "SECURITY ENGINEER"), in any case. Null if neither. */
        public static Role fromName(String roleName) {
            if (roleName == null) {
                return null;
            }
            String trimmed = roleName.trim();
            for (Role role : values()) {
                if (role.name().equalsIgnoreCase(trimmed) || role.getName().equalsIgnoreCase(trimmed)) {
                    return role;
                }
            }
            return null;
        }
    }

    public RBAC(int userId, String role) {
        this.userId = userId;
        this.role = role;
        this.apiCollectionsId = new ArrayList<>();
    }

    public RBAC(int userId, String role, int accountId) {
        this.userId = userId;
        this.role = role;
        this.accountId = accountId;
        this.apiCollectionsId = new ArrayList<>();
        this.allowedFeaturesForUser = new ArrayList<>();
    }

    public RBAC(int userId, String role, int accountId, Map <String,String> scopeRoleMapping) {
        this.userId = userId;
        this.role = role;
        this.accountId = accountId;
        this.scopeRoleMapping = scopeRoleMapping;
    }

    public RBAC() {
    }

    public int getAccountId() {
        return accountId;
    }

    public void setAccountId(int accountId) {
        this.accountId = accountId;
    }


    public int getUserId() {
        return userId;
    }

    public void setUserId(int userId) {
        this.userId = userId;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public ObjectId getId() {
        return id;
    }

    public void setId(ObjectId id) {
        this.id = id;
    }

    public List<Integer> getApiCollectionsId() {
        return apiCollectionsId;
    }

    public void setApiCollectionsId(List<Integer> apiCollectionsId) {
        this.apiCollectionsId = apiCollectionsId;
    }

    /** Accounts for which new signups default to MEMBER on ENDPOINT (Akto ATLAS). */
    public static final Set<Integer> ATLAS_MEMBER_DEFAULT_ACCOUNT_IDS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(1779059321, 1000000)));

    /** Email substrings (case-insensitive) that trigger the same ATLAS default scope behavior. */
    public static final Set<String> ATLAS_MEMBER_DEFAULT_EMAIL_KEYWORDS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList( "comscore")));

    public static boolean shouldUseAtlasMemberDefaultScope(int accountId, String email) {
        if (ATLAS_MEMBER_DEFAULT_ACCOUNT_IDS.contains(accountId)) {
            return true;
        }
        if (email == null || email.isEmpty()) {
            return false;
        }
        String lowerEmail = email.toLowerCase();
        for (String keyword : ATLAS_MEMBER_DEFAULT_EMAIL_KEYWORDS) {
            if (lowerEmail.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /* Stigg feature labels gating each product scope. */
    public static final String FEATURE_SECURITY_TYPE_AGENTIC = "SECURITY_TYPE_AGENTIC";
    public static final String FEATURE_ENDPOINT_SECURITY = "ENDPOINT_SECURITY";
    public static final String FEATURE_AKTO_DAST = "AKTO_DAST";

    private static boolean isFeatureGranted(Map<String, FeatureAccess> featureWiseAllowed, String label) {
        FeatureAccess featureAccess = featureWiseAllowed.get(label);
        return featureAccess != null && featureAccess.getIsGranted();
    }

    /**
     * Product scopes the organization is licensed for.
     *
     * ARGUS (AGENTIC), ATLAS (ENDPOINT) and DAST are added only when the organization's feature map
     * grants them. API is the fallback rather than a check of its own, because Stigg emits no API
     * label to read - it is added only when none of the other products are granted. So an
     * Atlas + Argus organization defaults its users into Atlas + Argus, while an organization with no
     * product labels keeps the historical API default.
     */
    public static Set<String> getEnabledScopesForOrganization(Organization organization) {
        Set<String> scopes = new HashSet<>();

        if (organization == null || organization.getFeatureWiseAllowed() == null
                || organization.getFeatureWiseAllowed().isEmpty()) {
            // No entitlement data to go on
            scopes.add(CONTEXT_SOURCE.API.name());
            return scopes;
        }

        Map<String, FeatureAccess> featureWiseAllowed = organization.getFeatureWiseAllowed();

        if (isFeatureGranted(featureWiseAllowed, FEATURE_SECURITY_TYPE_AGENTIC)) {
            scopes.add(CONTEXT_SOURCE.AGENTIC.name());
        }
        if (isFeatureGranted(featureWiseAllowed, FEATURE_ENDPOINT_SECURITY)) {
            scopes.add(CONTEXT_SOURCE.ENDPOINT.name());
        }
        if (isFeatureGranted(featureWiseAllowed, FEATURE_AKTO_DAST)) {
            scopes.add(CONTEXT_SOURCE.DAST.name());
        }

        if (scopes.isEmpty()) {
            scopes.add(CONTEXT_SOURCE.API.name());
        }
        return scopes;
    }

    /** Product scopes the organization owning {@code accountId} is licensed for. */
    public static Set<String> getEnabledScopesForAccount(int accountId) {
        try {
            return getEnabledScopesForOrganization(OrganizationsDao.instance.findOneByAccountId(accountId));
        } catch (Exception e) {
            Set<String> scopes = new HashSet<>();
            scopes.add(CONTEXT_SOURCE.API.name());
            return scopes;
        }
    }

    /**
     * Initializes default scope-role mapping if empty, otherwise returns it unchanged.
     */
    public static Map<String, String> initializeScopeRoleMapping(
            Map<String, String> scopeRoleMapping, String defaultRole, int accountId, String email) {
        if (scopeRoleMapping != null && !scopeRoleMapping.isEmpty()) {
            return scopeRoleMapping;
        }

        Map<String, String> initialized = new HashMap<>();

        if (shouldUseAtlasMemberDefaultScope(accountId, email)) {
            initialized.put(CONTEXT_SOURCE.ENDPOINT.name(), defaultRole);
            return initialized;
        }else {
            for (String scope : getEnabledScopesForAccount(accountId)) {
                initialized.put(scope, defaultRole);
            }
        }

        if (initialized.isEmpty()) {
            initialized.put(CONTEXT_SOURCE.API.name(), defaultRole);
        }
        return initialized;
    }

    public Role getRoleForScope(CONTEXT_SOURCE scope) {
        if (scope == null) {
            return null;
        }

        String scopeStr = scope.toString();
        if (this.scopeRoleMapping != null && !this.scopeRoleMapping.isEmpty()) {
            if (this.scopeRoleMapping.containsKey(scopeStr)) {
                String roleStr = this.scopeRoleMapping.get(scopeStr);
                return resolveRoleString(roleStr);
            }
            // User has scopeRoleMapping but this scope is NOT in it - NO ACCESS
            return Role.NO_ACCESS;
        }

        // Fall back to old role field ONLY if scopeRoleMapping is null/empty (backward compatibility)
        if (this.role != null) {
            return resolveRoleString(this.role);
        }

        return null;
    }

    private Role resolveRoleString(String roleStr) {
        if (roleStr == null) {
            return null;
        }

        Role role = Role.fromName(roleStr);
        if (role != null) {
            return role;
        }

        try {
            CustomRole customRole = CustomRoleDao.instance.findRoleByNameCached(roleStr);
            if (customRole != null && Role.fromName(customRole.getBaseRole()) != null) {
                return Role.fromName(customRole.getBaseRole());
            }
        } catch (Exception e) {
        }
        // unknown or deleted role: no access, the same as RBACDao.getCurrentRoleForUser
        return Role.NO_ACCESS;
    }
}
