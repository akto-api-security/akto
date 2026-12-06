package com.akto.action;


import static com.mongodb.client.model.Filters.in;

import com.akto.billing.UsageMetricUtils;
import com.akto.dao.*;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.dto.*;
import com.akto.dto.ApiToken.Utility;
import com.akto.dto.billing.FeatureAccess;
import com.akto.dto.billing.Organization;
import com.akto.dto.jira_integration.JiraIntegration;
import com.akto.listener.InitializerListener;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.Constants;
import com.akto.util.DashboardMode;
import com.akto.util.EmailAccountName;
import com.akto.util.enums.GlobalEnums;
import com.akto.utils.Intercom;
import com.akto.utils.AlertUtils;
import com.akto.utils.billing.OrganizationUtils;
import com.akto.utils.cloud.Utils;
import com.akto.utils.crons.OrganizationCache;
import com.akto.util.OrganizationInfo;
import com.akto.notifications.slack.SlackAlerts;
import com.akto.notifications.slack.UserBlockedNoPlanAlert;
import com.akto.notifications.slack.SlackSender;

import java.util.*;
import java.util.stream.Collectors;

import com.mongodb.BasicDBList;
import com.mongodb.BasicDBObject;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

public class ProfileAction extends UserAction {

    private static final LoggerMaker logger = new LoggerMaker(ProfileAction.class, LogDb.DASHBOARD);

    private int accountId;

    // the filter runs meta for page loads and /api calls, only page loads render its output
    private static boolean isApiCall(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith("/api/");
    }

    // integration and WAF flags only feed the page-load window vars, so they are loaded here and skipped for /api calls
    private static BasicDBObject loadAccountFlags(int sessionAccId) {
        boolean jiraIntegrated = false;
        try {
            JiraIntegration jiraIntegration = JiraIntegrationDao.instance.findOne(new BasicDBObject());
            if (jiraIntegration != null) {
                jiraIntegrated = true;
            }
        } catch (Exception e) {
        }

        boolean azureBoardsIntegrated = false;
        try {
            long documentCount = AzureBoardsIntegrationDao.instance.estimatedDocumentCount();
            if (documentCount > 0) {
                azureBoardsIntegrated = true;
            }
        } catch (Exception e) {
        }


        boolean servicenowIntegrated = false;
        try {
            long documentCount = ServiceNowIntegrationDao.instance.estimatedDocumentCount();
            if (documentCount > 0) {
                servicenowIntegrated = true;
            }
        } catch (Exception e) {
        }

        boolean devrevIntegrated = false;
        try {
            long documentCount = DevRevIntegrationDao.instance.estimatedDocumentCount();
            if (documentCount > 0) {
                devrevIntegrated = true;
            }
        } catch (Exception e) {
        }

        boolean linearIntegrated = false;
        try {
            long documentCount = LinearIntegrationDao.instance.estimatedDocumentCount();
            if (documentCount > 0) {
                linearIntegrated = true;
            }
        } catch (Exception e) {
        }

        boolean portIOIntegrated = false;
        try {
            long documentCount = PortIOIntegrationDao.instance.estimatedDocumentCount();
            if (documentCount > 0) {
                portIOIntegrated = true;
            }
        } catch (Exception e) {
        }

        boolean wizIntegrated = false;
        try {
            long documentCount = WizIntegrationDao.instance.estimatedDocumentCount();
            if (documentCount > 0) {
                wizIntegrated = true;
            }
        } catch (Exception e) {
        }

        long awsWafCount = ConfigsDao.instance.count(Filters.and(
                Filters.eq(Config.CloudflareWafConfig.ACCOUNT_ID, sessionAccId),
                Filters.eq(Config.CloudflareWafConfig._CONFIG_ID, Config.ConfigType.AWS_WAF.name())
        ));

        long cloudflareWafCount = ConfigsDao.instance.count(Filters.and(
                Filters.eq(Config.CloudflareWafConfig.ACCOUNT_ID, sessionAccId),
                Filters.eq(Config.CloudflareWafConfig._CONFIG_ID, Config.ConfigType.CLOUDFLARE_WAF.name())
        ));

        return new BasicDBObject()
                .append("jiraIntegrated", jiraIntegrated)
                .append("azureBoardsIntegrated", azureBoardsIntegrated)
                .append("servicenowIntegrated", servicenowIntegrated)
                .append("devrevIntegrated", devrevIntegrated)
                .append("linearIntegrated", linearIntegrated)
                .append("portIOIntegrated", portIOIntegrated)
                .append("wizIntegrated", wizIntegrated)
                .append("isAwsWafIntegrated", awsWafCount != 0)
                .append("isCloudflareWafIntegrated", cloudflareWafCount != 0);
    }

    @Override
    public String execute() {

        return SUCCESS.toUpperCase();
    }

    public static boolean executeMeta1(Utility utility, User user, HttpServletRequest request, HttpServletResponse response) {
        if (user == null || user.getAccounts() == null || user.getAccounts().isEmpty()) {
            logger.errorAndAddToDb("Signed-in user has no account: " + (user == null ? "" : user.getLogin()), LogDb.DASHBOARD);
            return false;
        }
        BasicDBObject userDetails = new BasicDBObject();
        BasicDBObject accounts = new BasicDBObject();
        Integer sessionAccId = Context.accountId.get();
        if (sessionAccId == null || sessionAccId == 0) {
            sessionAccId = 0;
        }

        List<Integer> accountIdInt = new ArrayList<>();
        for (UserAccountEntry uae: user.getAccounts().values()) {
            accountIdInt.add(uae.getAccountId());
            if (uae.isDefault() && sessionAccId == 0) {
                sessionAccId = uae.getAccountId();
            }
        }

        for (Account acc: AccountsDao.instance.findAll(in("_id", accountIdInt))) {
            accounts.append(acc.getId()+"", acc.getName());
            if (sessionAccId == 0) {
                sessionAccId = acc.getId();
            }
        };

        if (sessionAccId == 0) {
            logger.errorAndAddToDb("Signed-in user has no account: " + user.getLogin(), LogDb.DASHBOARD);
            return false;
        } else {
            logger.debug("setting session: " + sessionAccId);
            request.getSession().setAttribute("accountId", sessionAccId);
            Context.accountId.set(sessionAccId);
        }

        BasicDBList listDashboards = new BasicDBList();
        Account currAccount = AccountsDao.instance.findOne(Filters.eq(Constants.ID, sessionAccId),Projections.include("name", "timezone"));

        AccountSettings accountSettings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
        // boolean showOnboarding = accountSettings == null ? true : accountSettings.isShowOnboarding();

        // Onboarding flow disabled - this used to bounce every /dashboard request of a
        // fresh account into /dashboard/onboarding, which is what put that hop in the URL.
        // if (showOnboarding && request.getRequestURI().startsWith("/dashboard") && !request.getRequestURI().equals("/dashboard/onboarding")) {
        //     try {
        //         response.sendRedirect("/dashboard/onboarding"); 
        //     }  catch (Exception e) {
        //         e.printStackTrace();
        //     }
        //     return;
        // }
        String username = user.getLogin();

        EmailAccountName emailAccountName = new EmailAccountName(username); // username is the email id of the current user
        String accountName = emailAccountName.getAccountName();
        if(currAccount != null && !currAccount.getName().isEmpty() && !currAccount.getName().equals("My account")){
            accountName = currAccount.getName();
        }
        String timeZone = "US/Pacific";
        if(currAccount != null && !currAccount.getTimezone().isEmpty()){
            timeZone = currAccount.getTimezone();
        }
        String dashboardVersion = InitializerListener.aktoVersion;
        if(accountSettings != null){
            dashboardVersion = accountSettings.getDashboardVersion();
        }
        String[] versions = dashboardVersion.split(" - ");
        User userFromDB = UsersDao.instance.findOne(Filters.eq(Constants.ID, user.getId()));
        RBAC.Role userRole = RBACDao.getCurrentRoleForUser(user.getId(), Context.accountId.get());
        RBAC userRbac = RBACDao.getCurrentRBACForUser(user.getId(), Context.accountId.get());

        InitializerListener.insertStateInAccountSettings(accountSettings);

        Organization organization = OrganizationsDao.instance.findOne(
                Filters.in(Organization.ACCOUNTS, sessionAccId)
        );

        String userActualName = "";
        if(userFromDB.getNameLastUpdate() > 0) {
            userActualName = userFromDB.getName();
        }

        String orgName = "";
        if(organization != null && organization.getNameLastUpdate() > 0) {
            orgName = organization.getName();
        }

        BasicDBObject scopeRoleMapping = new BasicDBObject();
        // base role per product (custom roles resolved), so the UI checks the role of the product it is in
        BasicDBObject scopeBaseRoleMapping = new BasicDBObject();
        // threat access per product with custom role changes applied, so the UI shows threat pages a custom role allows
        BasicDBObject scopeThreatAccess = new BasicDBObject();
        if(userRbac.getScopeRoleMapping() != null){
            for(String key : userRbac.getScopeRoleMapping().keySet()){
                scopeRoleMapping.append(key, userRbac.getScopeRoleMapping().get(key));
                try {
                    RBAC.Role baseRole = userRbac.getRoleForScope(GlobalEnums.CONTEXT_SOURCE.valueOf(key));
                    if (baseRole != null) scopeBaseRoleMapping.append(key, baseRole.name());
                    scopeThreatAccess.append(key, RBACDao.accessFor(userRbac.getScopeRoleMapping().get(key),
                            com.akto.dto.rbac.RbacEnums.Feature.THREAT_PROTECTION, false).name());
                } catch (Exception ignored) {
                }
            }
        }

        userDetails.append("accounts", accounts)
                .append("username",username)
                .append("userFullName", userActualName)
                .append("avatar", "dummy")
                .append("activeAccount", sessionAccId)
                .append("dashboardMode", DashboardMode.getDashboardMode())
                .append("isMetered", DashboardMode.isMetered())
                .append("isSaas","true".equals(System.getenv("IS_SAAS")))
                .append("airgapped", "true".equalsIgnoreCase(System.getenv("AIRGAPPED")))
                .append("cloudType", Utils.getCloudType())
                .append("accountName", accountName)
                .append("aktoUIMode", userFromDB.getAktoUIMode().name())
                .append("userRole", userRole!=null ?userRole.toString().toUpperCase(): "")
                .append("currentTimeZone", timeZone)
                .append("organizationName", orgName)
                .append("scopeRoleMapping", scopeRoleMapping)
                .append("scopeBaseRoleMapping", scopeBaseRoleMapping)
                .append("scopeThreatAccess", scopeThreatAccess);

        // page loads render these into window vars and nothing reads them on /api calls, so skip 10 queries incl. a users scan there
        if (!isApiCall(request)) {
            userDetails.putAll((Map<String, Object>) loadAccountFlags(sessionAccId));
            userDetails.append("users", UsersDao.instance.getAllUsersInfoForTheAccount(Context.accountId.get()));
        }

        boolean inviteDisabledForSSO = com.akto.utils.Utils.allowNewUserInviteViaDashboard(sessionAccId, user);
        userDetails.append("inviteDisabledForSSO", inviteDisabledForSSO);

        if (DashboardMode.isOnPremDeployment()) {
            userDetails.append("userHash", Intercom.getUserHash(user.getLogin()));
        }

        List<String> validDashboardCategories = Arrays.stream(GlobalEnums.DashboardCategory.values())
                .map(GlobalEnums.DashboardCategory::getDashboardCategory)
                .collect(Collectors.toList());

        // Derive dashboard category from scopeRoleMapping only if it's populated (for new users with scope-based access)
        // For backward compatibility with old users who only have a single role, skip this derivation if scopeRoleMapping is empty
        String dashboardCategory = null;

        // Fallback to session attribute if not derived from scopeRoleMapping
        if (dashboardCategory == null) {
            try {
                dashboardCategory = (String) request.getSession().getAttribute("dashboardCategory");
            } catch (Exception e) {
                // do nothing
            }
        }

        // only external API calls have non-null "utility"
        if (DashboardMode.isMetered() &&  utility == null) {
            if(organization == null){
                logger.debugAndAddToDb("Org not found for user: " + username + " acc: " + sessionAccId + ", creating it now!", LoggerMaker.LogDb.DASHBOARD);
                InitializerListener.createOrg(sessionAccId);
                organization = OrganizationsDao.instance.findOne(
                        Filters.in(Organization.ACCOUNTS, sessionAccId)
                );
            }
            String organizationId = organization.getId();

            HashMap<String, FeatureAccess> initialFeatureWiseAllowed = organization.getFeatureWiseAllowed();
            if(initialFeatureWiseAllowed == null) {
                initialFeatureWiseAllowed = new HashMap<>();
            }

            boolean isOverage = false;
            HashMap<String, FeatureAccess> featureWiseAllowed = new HashMap<>();
            int gracePeriod = organization.getGracePeriod();
            try {

                organization = InitializerListener.fetchAndSaveFeatureWiseAllowed(organization);
                gracePeriod = organization.getGracePeriod();
                featureWiseAllowed = organization.getFeatureWiseAllowed();
                if (featureWiseAllowed == null) {
                    featureWiseAllowed = new HashMap<>();
                }

                isOverage = OrganizationUtils.isOverage(featureWiseAllowed);
            } catch (Exception e) {
                logger.errorAndAddToDb(e,"Customer not found in stigg. User: " + username + " org: " + organizationId + " acc: " + accountIdInt, LoggerMaker.LogDb.DASHBOARD);
            }

            userDetails.append("organizationId", organizationId);
            userDetails.append("stiggIsOverage", isOverage);
            BasicDBObject stiggFeatureWiseAllowed = new BasicDBObject();
            for (String key : featureWiseAllowed.keySet()) {
                FeatureAccess featureAccess = featureWiseAllowed.get(key);
                featureAccess.setGracePeriod(gracePeriod);
                stiggFeatureWiseAllowed.append(key, new BasicDBObject()
                        .append(FeatureAccess.IS_GRANTED, featureAccess.getIsGranted())
                        .append(FeatureAccess.USAGE_LIMIT, featureAccess.getUsageLimit())
                        .append(FeatureAccess.USAGE, featureAccess.getUsage())
                        .append(FeatureAccess.OVERAGE_FIRST_DETECTED, featureAccess.getOverageFirstDetected())
                        .append(FeatureAccess.IS_OVERAGE_AFTER_GRACE, featureAccess.checkInvalidAccess()));
            }

            boolean dataIngestionPaused = UsageMetricUtils.checkActiveEndpointOverage(sessionAccId);
            boolean testRunsPaused = UsageMetricUtils.checkTestRunsOverage(sessionAccId);
            userDetails.append("usagePaused", new BasicDBObject()
                    .append("dataIngestion", dataIngestionPaused)
                    .append("testRuns", testRunsPaused));

            userDetails.append("stiggFeatureWiseAllowed", stiggFeatureWiseAllowed);

            userDetails.append("stiggCustomerId", organizationId);
            userDetails.append("stiggCustomerToken", OrganizationUtils.fetchSignature(organizationId, organization.getAdminEmail()));
            userDetails.append("stiggClientKey", OrganizationUtils.fetchClientKey(organizationId, organization.getAdminEmail()));
            userDetails.append("expired", organization.checkExpirationWithAktoSync());
            userDetails.append("hotjarSiteId", organization.getHotjarSiteId());
            // Note: planType will be resolved later in the method with fallback logic
            userDetails.append("planType", organization.getplanType());
            userDetails.append("trialMsg", organization.gettrialMsg());
            userDetails.append("protectionTrialMsg", organization.getprotectionTrialMsg());
            userDetails.append("agentTrialMsg", organization.getagentTrialMsg());


                // Check if plan type is null, empty, or not in allowed list
                String planType = organization.getplanType();
                
                // Enhanced fallback logic with caching to handle background thread race conditions
                if (planType == null || planType.isEmpty() || "planType".equals(planType)) {
                    logger.debugAndAddToDb("PlanType not found in organization, attempting fallback resolution for org: " + organization.getId());
                    
                    String userDomain = null;
                    if (organization.getAdminEmail() != null && organization.getAdminEmail().contains("@")) {
                        userDomain = organization.getAdminEmail().split("@")[1].toLowerCase();
                        
                        // Try cache again to avoid missing check in background thread
                        OrganizationInfo cachedOrgInfo = OrganizationCache.getOrganizationInfoByDomain(userDomain);
                        if (cachedOrgInfo != null && cachedOrgInfo.getPlanType() != null && 
                            !cachedOrgInfo.getPlanType().isEmpty() && !"planType".equals(cachedOrgInfo.getPlanType())) {
                            planType = cachedOrgInfo.getPlanType();
                            logger.infoAndAddToDb("Retrieved planType from cache recheck: " + planType + " for domain: " + userDomain);
                        }
                    }
                }
                
                // Update userDetails with resolved planType (may be different from organization.getplanType())
                userDetails.replace("planType", planType);
                
                boolean isInvalidPlanType = planType == null || planType.isEmpty() ||
                        !AlertUtils.isValidPlanType(planType);

                if (isInvalidPlanType) {

                    // Send Slack alert for blocked user only if organization is not whitelisted
                    boolean isWhitelistedOrg = user.getLogin() != null && user.getLogin().contains("@akto.io");
                    if (!isWhitelistedOrg) {
                        logger.infoAndAddToDb("Blocking this user " + user.getLogin() + " to access dashboard as invalid plantype '" + planType + "' found for org " + organizationId);

                        // Check if we should send alert
                        if (AlertUtils.shouldSendAlert(user.getLogin(), organizationId)) {
                            try {
                                SlackAlerts userBlockedAlert = new UserBlockedNoPlanAlert(user.getLogin(), organizationId, planType);
                                SlackSender.sendAlert(sessionAccId, userBlockedAlert, null, true);
                                logger.infoAndAddToDb("Sent Slack alert for user blocked due to invalid plan type '" + planType + "': " + user.getLogin());
                            } catch (Exception e) {
                                logger.errorAndAddToDb(e, "Failed to send Slack alert for blocked user: " + user.getLogin());
                            }
                        } else {
                            logger.infoAndAddToDb("Skipped duplicate Slack alert for user " + user.getLogin() + " (cooldown period active)");
                        }
                    } else {
                        logger.infoAndAddToDb("Skipped Slack alert for whitelisted organization user: " + user.getLogin());
                    }

            }
        }

        if (dashboardCategory == null || !validDashboardCategories.contains(dashboardCategory)) {
            // Set default dashboard category if not set already
            dashboardCategory = GlobalEnums.DashboardCategory.API_SECURITY.getDashboardCategory();
            request.getSession().setAttribute("dashboardCategory", dashboardCategory);
        }
        userDetails.append("dashboardCategory", dashboardCategory);

        if (versions.length > 2) {
            if (versions[2].contains("akto-release-version")) {
                userDetails.append("releaseVersion", "akto-release-version");
            } else {
                userDetails.append("releaseVersion", versions[2]);
            }
        }

        for (String k: userDetails.keySet()) {
            request.setAttribute(k, userDetails.get(k));
        }

        return true;
    }

    private String type;
    private String username;
    private String avatar;
    private Collection<UserAccountEntry> accounts;
    private UserAccountEntry activeAccount;
    private BasicDBList users;

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getAvatar() {
        return avatar;
    }

    public void setAvatar(String avatar) {
        this.avatar = avatar;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public Collection<UserAccountEntry> getAccounts() {
        return accounts;
    }

    public void setAccounts(Collection<UserAccountEntry> userAccountEntries) {
        this.accounts = userAccountEntries;
    }

    public UserAccountEntry getActiveAccount() {
        return activeAccount;
    }

    public void setActiveAccount(UserAccountEntry userAccountEntry) {
        this.activeAccount = userAccountEntry;
    }

    public int getAccountId() {
        return accountId;
    }

    public void setAccountId(int accountId) {
        this.accountId = accountId;
    }

    public BasicDBList getUsers() {
        return users;
    }

    private BasicDBObject subscription;

    public BasicDBObject getSubscription() {
        return subscription;
    }

    public void setSubscription(BasicDBObject subscription) {
        this.subscription = subscription;
    }

    public String saveSubscription() {
        User user = getSUser();
        UsersDao.instance.insertPushSubscription(user.getLogin(), subscription);
        subscription = new BasicDBObject("complete", true);
        return SUCCESS.toUpperCase();
    }
}
