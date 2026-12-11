package com.akto.action.testing;

import com.akto.action.UserAction;
import com.akto.audit_logs_util.Audit;
import com.akto.billing.UsageMetricUtils;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dao.testing.EndpointLogicalGroupDao;
import com.akto.dao.testing.TestRolesDao;
import com.akto.dao.testing.config.TestCollectionPropertiesDao;
import com.akto.dto.RBAC;
import com.akto.dto.RecordedLoginFlowInput;
import com.akto.dto.User;
import com.akto.dto.audit_logs.Operation;
import com.akto.dto.audit_logs.Resource;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.data_types.Conditions;
import com.akto.dto.data_types.Conditions.Operator;
import com.akto.dto.data_types.Predicate;
import com.akto.dto.data_types.Predicate.Type;
import com.akto.dto.testing.AuthMechanism;
import com.akto.dto.testing.AuthParam;
import com.akto.dto.testing.AuthParamData;
import com.akto.dto.testing.EndpointLogicalGroup;
import com.akto.dto.testing.HardcodedAuthParam;
import com.akto.dto.testing.LoginRequestAuthParam;
import com.akto.dto.testing.RequestData;
import com.akto.dto.testing.SampleDataAuthParam;
import com.akto.dto.testing.TLSAuthParam;
import com.akto.dto.testing.CopilotOAuthAuthParam;
import com.akto.dto.testing.DigestAuthParam;
import com.akto.dto.testing.TestRoles;
import com.akto.dto.testing.config.TestCollectionProperty;
import com.akto.dto.testing.sources.AuthWithCond;
import com.akto.log.LoggerMaker;
import com.akto.test_editor.execution.Executor;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.Constants;
import com.akto.utils.ArgusCollectionScope;
import com.akto.util.enums.LoginFlowEnums.AuthMechanismTypes;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import com.mongodb.client.result.DeleteResult;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.bson.conversions.Bson;

public class TestRolesAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(TestRolesAction.class, LogDb.DASHBOARD);;

    private List<TestRoles> testRoles;
    private TestRoles selectedRole;
    private RolesConditionUtils andConditions;
    private RolesConditionUtils orConditions;
    private String roleName;
    private List<AuthParamData> authParamData;
    private Map<String, String> apiCond;
    @Getter @Setter
    private String urlRegex;
    private String authAutomationType;
    private ArrayList<RequestData> reqData;
    private RecordedLoginFlowInput recordedLoginFlowInput;
    private List<String> scopeRoles;

    public List<String> getScopeRoles() {
        return scopeRoles;
    }

    public void setScopeRoles(List<String> scopeRoles) {
        this.scopeRoles = scopeRoles;
    }

    public static class RolesConditionUtils {
        private Operator operator;
        private List<BasicDBObject> predicates;
        public RolesConditionUtils(){}
        /*
        *This constructor is empty because struts 2 needs empty constructors to make objects and assign values via getters and setters
        * */
        public Operator getOperator() {
            return operator;
        }

        public void setOperator(Operator operator) {
            this.operator = operator;
        }

        public List<BasicDBObject> getPredicates() {
            return predicates;
        }

        public void setPredicates(List<BasicDBObject> predicates) {
            this.predicates = predicates;
        }
    }

    public String fetchAllRolesAndLogicalGroups() {

        User user = getSUser();
        Bson filterRbac = Filters.and(
            Filters.eq(RBAC.USER_ID, user.getId()),
            Filters.eq(RBAC.ACCOUNT_ID, Context.accountId.get()));

        RBAC.Role currentUserRole = RBACDao.getCurrentRoleForUser(getSUser().getId(), Context.accountId.get());
        String userRole = (currentUserRole != null) ? currentUserRole.getName().toUpperCase(): RBAC.Role.MEMBER.toString();
        String ownScopeName = scopeName(getSUser());
        Bson testRoleQ = Filters.or(
            Filters.exists(TestRoles.SCOPE_ROLES, false), // case when scope_roles field does not exist
            Filters.eq(TestRoles.SCOPE_ROLES, ownScopeName != null ? ownScopeName : userRole)   // case when user's role is in the scope_roles array
        );

        FeatureAccess featureAccess = UsageMetricUtils.getFeatureAccessSaas(Context.accountId.get(),
                "TEST_ROLE_SCOPE_ROLES");
        if (!featureAccess.getIsGranted() || userRole.equals(RBAC.Role.ADMIN.toString())) {
            testRoles = TestRolesDao.instance.findAll(Filters.empty());
        } else {
            testRoles = TestRolesDao.instance.findAll(testRoleQ);
        }

        if (ArgusCollectionScope.isLimited(getSUser())) {
            editableTestRoleNames = new ArrayList<>();
            for (TestRoles role : testRoles) {
                if (isScopedTo(role, ownScopeName)) editableTestRoleNames.add(role.getName());
            }
        }

        List<EndpointLogicalGroup> endpointLogicalGroups = EndpointLogicalGroupDao.instance.findAll(Filters.empty());

        testRoles.forEach((item) -> {
            for (int index = 0; index < endpointLogicalGroups.size(); index++) {
                if (endpointLogicalGroups.get(index).getId().equals(item.getEndpointLogicalGroupId())) {
                    item.setEndpointLogicalGroup(endpointLogicalGroups.get(index));
                    break;
                }
            }
        });
        return SUCCESS.toUpperCase();
    }

    private AuthWithCond makeAuthWithConditionFromParamData(TestRoles role) {
        if (authParamData != null) {
            List<AuthParam> authParams = new ArrayList<>();

            for (AuthParamData authParamDataElem : authParamData) {
                AuthParam param = null;

                switch (AuthMechanismTypes.valueOf(authAutomationType.toUpperCase())) {
                    case HARDCODED:
                        param = new HardcodedAuthParam(authParamDataElem.getWhere(), authParamDataElem.getKey(),
                            authParamDataElem.getValue(), true);
                        break;

                    case LOGIN_REQUEST:
                        param = new LoginRequestAuthParam(authParamDataElem.getWhere(), authParamDataElem.getKey(),
                            authParamDataElem.getValue(), authParamDataElem.getShowHeader());
                        break;

                    case TLS_AUTH:
                        param = new TLSAuthParam(authParamDataElem.getCertAuthorityCertificate(),
                            authParamDataElem.getCertificateType(), authParamDataElem.getClientCertificate(),
                            authParamDataElem.getClientKey());
                        break;
                    case SAMPLE_DATA:
                        param = new SampleDataAuthParam(authParamDataElem.getWhere(), authParamDataElem.getKey(),
                            authParamDataElem.getValue(), true);
                        break;
                    case DIGEST_AUTH:
                        // For digest auth, we only create one param from all the data
                        // Skip individual processing since we handle it below
                        param = null;
                        break;
                    case COPILOT_OAUTH:
                        // handled separately below
                        param = null;
                        break;
                    default:
                        break;
                }

                if (param != null) {
                    authParams.add(param);
                }
            }

            // Handle DIGEST_AUTH separately since it needs all parameters combined
            if (AuthMechanismTypes.valueOf(authAutomationType.toUpperCase()) == AuthMechanismTypes.DIGEST_AUTH) {
                String username = null, password = null, targetUrl = null, method = "GET", algorithm = "SHA-256";
                
                // Extract digest auth parameters from authParamData
                for (AuthParamData data : authParamData) {
                    switch (data.getKey()) {
                        case DigestAuthParam.USERNAME_KEY:
                            username = data.getValue();
                            break;
                        case DigestAuthParam.PASSWORD_KEY:
                            password = data.getValue();
                            break;
                        case DigestAuthParam.TARGET_URL_KEY:
                            targetUrl = data.getValue();
                            break;
                        case DigestAuthParam.METHOD_KEY:
                            method = data.getValue();
                            break;
                        case DigestAuthParam.ALGORITHM_KEY:
                            algorithm = data.getValue();
                            break;
                    }
                }
                
                // Create single DigestAuthParam with all the information
                DigestAuthParam digestParam = new DigestAuthParam(username, password, targetUrl, method, algorithm);
                authParams.clear(); // Remove any null entries
                authParams.add(digestParam);
            }

            // Handle COPILOT_OAUTH — reads tenantId/clientId/clientSecret from the single authParamData entry
            if (AuthMechanismTypes.valueOf(authAutomationType.toUpperCase()) == AuthMechanismTypes.COPILOT_OAUTH) {
                if (!authParamData.isEmpty()) {
                    AuthParamData d = authParamData.get(0);
                    String roleHexId = role != null ? role.getHexId() : null;
                    CopilotOAuthAuthParam copilotParam = new CopilotOAuthAuthParam(
                        d.getTenantId(), d.getClientId(), d.getClientSecret(), roleHexId);
                    authParams.clear();
                    authParams.add(copilotParam);
                }
            }

            // Extract otpRefUuid from fetchOtpData URLs
            if (this.reqData != null) {
                for (RequestData rd : this.reqData) {
                    if (rd.getUrl() != null && rd.getUrl().contains("/fetchOtpData/")) {
                        // Extract UUID from URL pattern: /fetchOtpData/{uuid}
                        String url = rd.getUrl();
                        int lastSlashIndex = url.lastIndexOf('/');
                        if (lastSlashIndex != -1 && lastSlashIndex < url.length() - 1) {
                            String extractedUuid = url.substring(lastSlashIndex + 1);
                            // Remove query params if any
                            int queryIndex = extractedUuid.indexOf('?');
                            if (queryIndex != -1) {
                                extractedUuid = extractedUuid.substring(0, queryIndex);
                            }
                            rd.setOtpRefUuid(extractedUuid);
                        }
                    }
                }
            }

            AuthMechanism authM = new AuthMechanism(authParams, this.reqData, authAutomationType, null);
            AuthWithCond authWithCond = new AuthWithCond(authM, apiCond, recordedLoginFlowInput, urlRegex);
            return authWithCond;
        } else {
            return null;
        }
    }

    public void addAuthMechanism(TestRoles role){
        if (authParamData != null) {            
            AuthWithCond authWithCond = makeAuthWithConditionFromParamData(role);
            if(authWithCond != null){
                TestRolesDao.instance.updateOne(Filters.eq(Constants.ID, role.getId()), Updates.push(TestRoles.AUTH_WITH_COND_LIST, authWithCond));
            }
        }
    }

    /*
     * Test roles are shared by the whole account. Users limited to specific collections (Argus) may change only the
     * ones shared with their role through Scope Roles; everyone else is not limited here.
     */
    public static final String NOT_SHARED_WITH_ROLE = "You can change only test roles whose Scope Roles include your role. Ask an admin to add it.";

    // test roles a limited user may change; null when the user isn't limited
    @Getter
    private List<String> editableTestRoleNames;

    // the user's role as Scope Roles names it: a custom role's name, or a built-in role's label (e.g. SECURITY ENGINEER)
    private static String scopeName(User user) {
        if (user == null) return null;
        RBAC rbac = RBACDao.getCurrentRBACForUser(user.getId(), Context.accountId.get());
        String role = rbac == null ? null : RBACDao.instance.fetchRole(rbac);
        if (role == null || role.trim().isEmpty()) return null;
        RBAC.Role builtIn = RBAC.Role.fromName(role);
        return builtIn != null ? builtIn.getName().toUpperCase() : role.trim().toUpperCase();
    }

    private static boolean isScopedTo(TestRoles role, String scopeName) {
        return scopeName != null && role.getScopeRoles() != null
                && role.getScopeRoles().stream().anyMatch(scopeName::equalsIgnoreCase);
    }

    private boolean canChange(TestRoles role) {
        User user = getSUser();
        if (!ArgusCollectionScope.isLimited(user) || isScopedTo(role, scopeName(user))) {
            return true;
        }
        addActionError(NOT_SHARED_WITH_ROLE);
        return false;
    }

    private TestRoles getRole() {
        if (roleName == null) {
            addActionError("Test role id is empty");
            return null;
        }

        TestRoles role = TestRolesDao.instance.findOne(Filters.eq(TestRoles.NAME, roleName));
        if (role == null) {//Role doesn't exists
            addActionError("Role doesn't exists");
            return null;
        }

        return role;
    }

    private boolean validateUrlRegex() {
        if (urlRegex == null || urlRegex.trim().isEmpty()) {
            return true;
        }
        try {
            Pattern.compile(urlRegex.trim());
            return true;
        } catch (PatternSyntaxException e) {
            addActionError("Invalid URL path regex");
            return false;
        }
    }

    @Audit(description = "User deleted a test role", resource = Resource.TEST_ROLE, operation = Operation.DELETE, metadataGenerators = {"getRoleName"})
    public String deleteTestRole() {
        loggerMaker.debugAndAddToDb("Started deleting role: " + roleName, LoggerMaker.LogDb.DASHBOARD);
        TestRoles role = getRole();
        if (role == null) {
            addActionError("Role doesn't exists");
            return ERROR.toUpperCase();
        }

        if(role.getCreatedBy().equals("System")) {
            addActionError("The role cannot be removed.");
            return ERROR.toUpperCase();
        }
        if (!canChange(role)) {
            return ERROR.toUpperCase();
        }

        User user = getSUser();
        if(user == null) {
            addActionError("User not found.");
            return ERROR.toUpperCase();
        }

        boolean noAccess = !user.getLogin().equals(role.getCreatedBy());

        if(noAccess) {
            RBAC.Role currentRoleForUser = RBACDao.getCurrentRoleForUser(user.getId(), Context.accountId.get());
            if (!currentRoleForUser.equals(RBAC.Role.ADMIN)) {
                addActionError("You do not have permission to delete this role.");
                return ERROR.toUpperCase();
            }
        }

        Bson roleFilterQ = Filters.eq(TestRoles.NAME, roleName);
        DeleteResult delete = TestRolesDao.instance.deleteAll(roleFilterQ);
        loggerMaker.debugAndAddToDb("Deleted role: " + roleName + " : " + delete, LoggerMaker.LogDb.DASHBOARD);

        AccessMatrixTaskAction accessMatrixTaskAction = new AccessMatrixTaskAction();
        accessMatrixTaskAction.setRoleName(roleName);
        accessMatrixTaskAction.deleteAccessMatrix();

        Executor.clearRoleCache();
        return SUCCESS.toUpperCase();
    }

    public String updateTestRoles() {
        TestRoles role = getRole();
        if (role == null) {
            addActionError("Role doesn't exists");
            return ERROR.toUpperCase();
        }
        if (!canChange(role)) {
            return ERROR.toUpperCase();
        }

        boolean isAttackerRole = false;
        TestRoles attackerRole = TestCollectionPropertiesDao.fetchTestToleForProp(0,
                TestCollectionProperty.Id.ATTACKER_TOKEN);
        if (attackerRole != null && attackerRole.getId() != null) {
            isAttackerRole = role.getId().equals(attackerRole.getId());
        }
        if (isAttackerRole) {
            this.orConditions = null;
            this.andConditions = null;
        }

        Conditions orConditions = null;
        if (this.orConditions != null) {
            orConditions = new Conditions();
            orConditions.setOperator(this.orConditions.getOperator());
            orConditions.setPredicates(getPredicatesFromPredicatesObject(this.orConditions.getPredicates()));
        }
        Conditions andConditions = null;
        if (this.andConditions != null) {
            andConditions = new Conditions();
            andConditions.setOperator(this.andConditions.getOperator());
            andConditions.setPredicates(getPredicatesFromPredicatesObject(this.andConditions.getPredicates()));
        }
        //Valid role name and regex
        EndpointLogicalGroup logicalGroup = EndpointLogicalGroupDao.instance.findOne(Filters.eq(Constants.ID, role.getEndpointLogicalGroupId()));

        if (logicalGroup != null) {
            EndpointLogicalGroupDao.instance.updateLogicalGroup(logicalGroup, andConditions, orConditions);
        }
        role.setLastUpdatedTs(Context.now());
        this.selectedRole = role;
        this.selectedRole.setEndpointLogicalGroup(logicalGroup);

        User sUser = getSUser();
        if(sUser == null || sUser.getLogin() == null) {
            addActionError("You are not authorized to perform this action.");
            return ERROR.toUpperCase();
        }

        TestRolesDao.instance.updateOne(Filters.eq(Constants.ID, role.getId()), Updates.combine(Updates.set(TestRoles.LAST_UPDATED_TS, Context.now()), Updates.set(TestRoles.LAST_UPDATED_BY, sUser.getLogin())));
        Executor.clearRoleCache();
        return SUCCESS.toUpperCase();
    }

    public String saveTestRoleMeta() {
        
        if(scopeRoles != null && scopeRoles.size() > 0) {
            TestRoles role = getRole();
            if (role == null) {
                addActionError("Test role does not exist");
                return ERROR.toUpperCase();
            }
            if (!canChange(role)) {
                return ERROR.toUpperCase();
            }
            Bson roleFilter = Filters.eq(Constants.ID, role.getId());
            // stored upper-case: fetchAllRolesAndLogicalGroups matches Scope Roles case-sensitively
            List<String> upperScopeRoles = new ArrayList<>();
            for (String scopeRole : scopeRoles) {
                if (scopeRole != null) upperScopeRoles.add(scopeRole.trim().toUpperCase());
            }
            TestRolesDao.instance.updateOne(roleFilter,  Updates.set(TestRoles.SCOPE_ROLES, upperScopeRoles));
            Executor.clearRoleCache();
            return SUCCESS.toUpperCase();
        }
        addActionError("Scope roles are empty");
        return ERROR.toUpperCase();
    }

    public String createTestRole () {
        if (roleName == null || roleName.isEmpty()) {
            addActionError("Test role name is empty");
            return ERROR.toUpperCase();
        }

        if (TestRolesDao.instance.getMCollection().countDocuments(Filters.eq(TestRoles.NAME, roleName)) > 0) {//Role exists
            addActionError("Role already exists");
            return ERROR.toUpperCase();
        }

        Conditions orConditions = null;
        if (this.orConditions != null) {
            orConditions = new Conditions();
            orConditions.setOperator(this.orConditions.getOperator());
            orConditions.setPredicates(getPredicatesFromPredicatesObject(this.orConditions.getPredicates()));
        }
        Conditions andConditions = null;
        if (this.andConditions != null) {
            andConditions = new Conditions();
            andConditions.setOperator(this.andConditions.getOperator());
            andConditions.setPredicates(getPredicatesFromPredicatesObject(this.andConditions.getPredicates()));
        }
        //Valid role name and regex
        String logicalGroupName = roleName + EndpointLogicalGroup.GROUP_NAME_SUFFIX;
        EndpointLogicalGroup logicalGroup = EndpointLogicalGroupDao.instance.
                createLogicalGroup(logicalGroupName, andConditions,orConditions,this.getSUser().getLogin());
        selectedRole = TestRolesDao.instance.createTestRole(roleName, logicalGroup.getId(), this.getSUser().getLogin());
        selectedRole.setEndpointLogicalGroup(logicalGroup);
        // a limited user's new test role is shared only with their own role, so it reaches no other team unasked
        String ownScopeName = scopeName(getSUser());
        if (ArgusCollectionScope.isLimited(getSUser()) && ownScopeName != null) {
            List<String> scope = new ArrayList<>(java.util.Collections.singletonList(ownScopeName));
            TestRolesDao.instance.updateOne(Filters.eq(Constants.ID, selectedRole.getId()), Updates.set(TestRoles.SCOPE_ROLES, scope));
            selectedRole.setScopeRoles(scope);
        }
        Executor.clearRoleCache();
        return SUCCESS.toUpperCase();
    }

    private List<Predicate> getPredicatesFromPredicatesObject(List<BasicDBObject> predicates) {
        List<Predicate> arrayList = new ArrayList<>();
        for (int index = 0; index < predicates.size(); index++) {
            Type type = Type.valueOf(predicates.get(index).getString(Predicate.TYPE));
            Predicate predicate = Predicate.generatePredicate(type, predicates.get(index));
            arrayList.add(predicate);
        }
        return arrayList;
    }

    private int index;

    @Audit(description = "User deleted an auth mechanism from a test role", resource = Resource.TEST_ROLE, operation = Operation.DELETE, metadataGenerators = {"getRoleName"})
    public String deleteAuthFromRole() {
        TestRoles role = getRole();
        if (role == null || !canChange(role)) {
            return ERROR.toUpperCase();
        }

        Bson roleFilter = Filters.eq(TestRoles.NAME, roleName);
        Bson removeFromArr = Updates.unset(TestRoles.AUTH_WITH_COND_LIST+"."+index);
        Bson removeNull = Updates.pull(TestRoles.AUTH_WITH_COND_LIST, null);
        TestRolesDao.instance.updateOne(roleFilter, removeFromArr);
        TestRolesDao.instance.updateOne(roleFilter, removeNull);
        this.selectedRole = getRole();
        Executor.clearRoleCache();
        return SUCCESS.toUpperCase();
    }

    public String updateAuthInRole(){
        TestRoles role = getRole();
        if (role == null || !canChange(role)) {
            return ERROR.toUpperCase();
        }
        if (!validateUrlRegex()) {
            return ERROR.toUpperCase();
        }
        Bson roleFilter = Filters.eq(TestRoles.NAME, roleName);
        AuthWithCond authWithCond = makeAuthWithConditionFromParamData(role);
        TestRolesDao.instance.updateOne(roleFilter,
            Updates.set(TestRoles.AUTH_WITH_COND_LIST+"."+index, authWithCond)
        );
        this.selectedRole = getRole();
        Executor.clearRoleCache();
        return SUCCESS.toUpperCase();
    }

    public String addAuthToRole() {
        TestRoles role = getRole();
        if (role == null || !canChange(role)) {
            return ERROR.toUpperCase();
        }
        if (!validateUrlRegex()) {
            return ERROR.toUpperCase();
        }

        addAuthMechanism(role);
        this.selectedRole = getRole();
        Executor.clearRoleCache();
        return SUCCESS.toUpperCase();
    }

    public List<TestRoles> getTestRoles() {
        return testRoles;
    }

    public void setTestRoles(List<TestRoles> testRoles) {
        this.testRoles = testRoles;
    }
    public String getRoleName() {
        return roleName;
    }

    public void setRoleName(String roleName) {
        this.roleName = roleName;
    }
    public RolesConditionUtils getAndConditions() {
        return andConditions;
    }

    public void setAndConditions(RolesConditionUtils andConditions) {
        this.andConditions = andConditions;
    }

    public RolesConditionUtils getOrConditions() {
        return orConditions;
    }

    public void setOrConditions(RolesConditionUtils orConditions) {
        this.orConditions = orConditions;
    }

    public TestRoles getSelectedRole() {
        return selectedRole;
    }

    public void setSelectedRole(TestRoles selectedRole) {
        this.selectedRole = selectedRole;
    }

    public List<AuthParamData> getAuthParamData() {
        return this.authParamData;
    }

    public void setAuthParamData(List<AuthParamData> authParamData) {
        this.authParamData = authParamData;
    }

    public void setIndex(int index) {
        this.index = index;
    }
    public void setApiCond(Map<String, String> apiCond) {
        this.apiCond = apiCond;
    }

    public String getAuthAutomationType() {
        return authAutomationType;
    }

    public ArrayList<RequestData> getReqData() {
        return reqData;
    }

    public void setReqData(ArrayList<RequestData> reqData) {
        this.reqData = reqData;
    }

    public void setAuthAutomationType(String authAutomationType) {
        this.authAutomationType = authAutomationType;
    }

    public RecordedLoginFlowInput getRecordedLoginFlowInput() {
        return recordedLoginFlowInput;
    }

    public void setRecordedLoginFlowInput(RecordedLoginFlowInput recordedLoginFlowInput) {
        this.recordedLoginFlowInput = recordedLoginFlowInput;
    }
}
