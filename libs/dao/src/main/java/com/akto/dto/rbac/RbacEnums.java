package com.akto.dto.rbac;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class RbacEnums {

    public enum AccessGroups {
        INVENTORY,
        TESTING,
        TEST_LIBRARY,
        SETTINGS,
        ADMIN,
        DEBUG_INFO,
        USER,
        AI,
        THREAT_PROTECTION,
        PII_DATA,
        TEST_SCRIPTS;
    
        public static AccessGroups[] getAccessGroups() {
            return values();
        }
    }

    public enum Feature {
        API_COLLECTIONS(AccessGroups.INVENTORY),
        SENSITIVE_DATA(AccessGroups.PII_DATA),
        NHI_DATA(AccessGroups.PII_DATA),
        TRAFFIC_FILTERS(AccessGroups.INVENTORY),
        DEFAULT_PAYLOADS(AccessGroups.INVENTORY),
        SAMPLE_DATA(AccessGroups.PII_DATA),
        TAGS(AccessGroups.INVENTORY),
        ASK_GPT(AccessGroups.INVENTORY),
        START_TEST_RUN(AccessGroups.TESTING),
        TEST_RESULTS(AccessGroups.TESTING),
        TEST_RUN_RESULTS(AccessGroups.PII_DATA),
        TEST_ROLES(AccessGroups.TESTING),
        USER_CONFIG(AccessGroups.TESTING),
        AUTH_TYPE(AccessGroups.TESTING),
        ISSUES(AccessGroups.TESTING),
        TEST_EDITOR(AccessGroups.TEST_LIBRARY),
        TEST_SUITE(AccessGroups.TEST_LIBRARY),
        EXTERNAL_TEST_LIBRARY(AccessGroups.TEST_LIBRARY),
        INTEGRATIONS(AccessGroups.SETTINGS),
        API_TOKENS(AccessGroups.SETTINGS),
        METRICS(AccessGroups.DEBUG_INFO),
        LOGS(AccessGroups.DEBUG_INFO),
        BILLING(AccessGroups.SETTINGS),
        INVITE_MEMBERS(AccessGroups.DEBUG_INFO),
        ADMIN_ACTIONS(AccessGroups.ADMIN),
        USER_ACTIONS(AccessGroups.USER),
        AI_AGENTS(AccessGroups.AI),
        // Explicit read grants for custom roles limited to selected dashboard pages.
        TRACES_PAGE(AccessGroups.AI),
        GUARDRAIL_ACTIVITY_PAGE(AccessGroups.AI),
        THREAT_PROTECTION(AccessGroups.THREAT_PROTECTION),
        // threat detection configuration, retention and account-wide threat actions; defaults to THREAT_PROTECTION access
        THREAT_SETTINGS(AccessGroups.THREAT_PROTECTION),
        // pre/post request scripts; admins edit by default, other roles read unless a custom role changes it
        TEST_SCRIPTS(AccessGroups.TEST_SCRIPTS),
        AGENTIC_ASSETS(AccessGroups.INVENTORY),
        AGENTIC_OBSERVABILITY(AccessGroups.INVENTORY);

        private final AccessGroups accessGroup;

        Feature(AccessGroups accessGroup) {
            this.accessGroup = accessGroup;
        }

        public boolean isViewerPage() {
            return this == TRACES_PAGE || this == GUARDRAIL_ACTIVITY_PAGE;
        }

        public AccessGroups getAccessGroup() {
            return accessGroup;
        }

        public static List<Feature> getFeaturesForAccessGroup(AccessGroups accessGroup) {
            return Arrays.stream(values())
                    .filter(feature -> feature.getAccessGroup() == accessGroup)
                    .collect(Collectors.toList());
        }
    }

    /* Extra check for users limited to specific collections (Advanced RBAC), set per action in struts.xml */
    public enum CollectionScope {
        ACCOUNT_WIDE,   // Argus account-wide setting: blocked for them
        OWN_COLLECTION, // Argus: the requested collection / trace must be one of theirs
        ALL_COLLECTIONS // any product: users, roles and SSO, only for users with access to all collections
    }

    public enum ReadWriteAccess {
        READ,
        READ_WRITE,
        NO_ACCESS
    }

    public static void mergeUserFeaturesAccess (Map<Feature, ReadWriteAccess> accessMap){
        for(Feature feature: Feature.getFeaturesForAccessGroup(AccessGroups.USER)){
            accessMap.put(feature, ReadWriteAccess.READ_WRITE);
        }
    }
}
