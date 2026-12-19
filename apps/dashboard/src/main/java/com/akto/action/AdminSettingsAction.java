package com.akto.action;

import com.akto.action.observe.Utils;
import com.akto.dao.AccountSettingsDao;
import com.akto.dao.AccountsDao;
import com.akto.dao.FilterSampleDataDao;
import com.akto.dao.SampleDataDao;
import com.akto.dao.SensitiveSampleDataDao;
import com.akto.dao.SingleTypeInfoDao;
import com.akto.dao.UsersDao;
import com.akto.dao.billing.OrganizationsDao;
import com.akto.dao.context.Context;
import com.akto.dto.Account;
import com.akto.dto.AccountSettings;
import com.akto.dto.TelemetrySettings;
import com.akto.dto.User;
import com.akto.dto.billing.Organization;
import com.akto.dto.type.CollectionReplaceDetails;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.runtime.Main;
import com.akto.runtime.policies.ApiAccessTypePolicy;
import com.akto.util.McpClientPolicy;
import com.akto.util.McpOAuthUtils;
import com.akto.util.Constants;
import com.akto.util.DashboardMode;
import com.akto.utils.jobs.JobUtils;
import com.akto.utils.libs.utils.src.main.java.com.akto.runtime.policies.ApiAccessTypePolicyUtil;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.opensymphony.xwork2.Action;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.bson.conversions.Bson;

public class AdminSettingsAction extends UserAction {

    private static final LoggerMaker logger = new LoggerMaker(AdminSettingsAction.class, LogDb.DASHBOARD);

    AccountSettings accountSettings;
    private int globalRateLimit = 0;
    private int globalRateLimitAgentic = 0;
    private Organization organization;
    private static final ScheduledExecutorService executorService = Executors.newSingleThreadScheduledExecutor();
    private static final ScheduledExecutorService newExecutor = Executors.newSingleThreadScheduledExecutor();

    private static final String IP_REGEX = "^((25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.){3}(25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)$";
    private static final Pattern IP_PATTERN = Pattern.compile(IP_REGEX);

    private static final String CIDR_REGEX = "^((25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.){3}(25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)/(3[0-2]|[12]?[0-9])$";
    private static final Pattern CIDR_PATTERN = Pattern.compile(CIDR_REGEX);

    Account currentAccount;

    @Override
    public String execute() throws Exception {
        accountSettings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
        organization = OrganizationsDao.instance.findOne(Filters.empty());
        if(Context.accountId.get() != null && Context.accountId.get() != 0){
            currentAccount = AccountsDao.instance.findOne(
                Filters.eq(Constants.ID, Context.accountId.get()),
                Projections.include("name", "timezone", Account.HYBRID_SAAS_ACCOUNT, Account.HYBRID_TESTING_ENABLED)
            );
        }
        return SUCCESS.toUpperCase();
    }

    public AccountSettings.SetupType setupType;
    @Setter
    @Getter
    public boolean newMergingEnabled;
    @Setter
    @Getter
    public boolean doBodyMatch;
    private Set<String> privateCidrList;

    public Boolean enableTelemetry;
    private boolean enableEmptyCollectionCleanup;

	private Set<String> partnerIpList;
    private List<String> allowRedundantEndpointsList;
    private boolean toggleCaseSensitiveApis;

    @Setter
    private boolean miniTestingEnabled;
    @Setter
    private boolean enableMergingOnVersions;
    @Setter
    private boolean allowRetrospectiveMerging;

    private Map<String, Boolean> compulsoryDescription;
    private boolean hybridTestingEnabled;
    private Map<String, String> jiraTicketUrlMap;

    public String fetchAccountConfig() {
        AccountSettings settings = AccountSettingsDao.instance.findOne(
            AccountSettingsDao.generateFilter(),
            Projections.include(AccountSettings.COMPULSORY_DESCRIPTION, AccountSettings.JIRA_TICKET_URL_MAP)
        );
        if (settings != null) {
            compulsoryDescription = settings.getCompulsoryDescription();
            jiraTicketUrlMap = settings.getJiraTicketUrlMap();
        }
        if (Context.accountId.get() != null && Context.accountId.get() != 0) {
            Account account = AccountsDao.instance.findOne(
                Filters.eq(Constants.ID, Context.accountId.get()),
                Projections.include(Account.HYBRID_TESTING_ENABLED)
            );
            if (account != null) {
                hybridTestingEnabled = account.getHybridTestingEnabled();
            }
        }
        return SUCCESS.toUpperCase();
    }

    @Setter
    @Getter
    private boolean blockLogs;
    @Setter
    @Getter
    private Boolean redactGuardrailsLogPayloads;
    @Setter
    @Getter
    private List<String> filterLogPolicy;
    @Setter
    @Getter
    private Map<String, String> runtimeEnvOverrides;

    public String updateSetupType() {
        if (this.setupType == null) {
            addActionError("setupType is required");
            return ERROR.toUpperCase();
        }
        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.SETUP_TYPE, this.setupType),
                new UpdateOptions().upsert(true)
        );

        return SUCCESS.toUpperCase();
    }

    public String updateGlobalRateLimit() {

        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.GLOBAL_RATE_LIMIT, globalRateLimit));
        return SUCCESS.toUpperCase();
    }

    public String updateGlobalRateLimitAgentic() {

        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.GLOBAL_RATE_LIMIT_AGENTIC, globalRateLimitAgentic));
        return SUCCESS.toUpperCase();
    }

    /** Absent means "not sent", which is refused rather than read as off. */
    @Setter
    private Boolean redteamLearningsEnabled;

    public String updateRedteamLearningsEnabled() {
        if (redteamLearningsEnabled == null) {
            addActionError("redteamLearningsEnabled is required");
            return ERROR.toUpperCase();
        }
        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.REDTEAM_LEARNINGS_ENABLED, redteamLearningsEnabled),
                new UpdateOptions().upsert(true));
        return SUCCESS.toUpperCase();
    }

    public String toggleNewMergingEnabled() {
        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.URL_REGEX_MATCHING_ENABLED, this.newMergingEnabled),
                new UpdateOptions().upsert(true)
        );

        return SUCCESS.toUpperCase();
    }

    public String toggleDoBodyMatch() {
        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.BODY_MATCH_ENABLED, this.doBodyMatch),
                new UpdateOptions().upsert(true)
        );

        return SUCCESS.toUpperCase();
    }

    public String toggleTelemetry() {
        if (!DashboardMode.isOnPremDeployment()) return Action.ERROR.toUpperCase();

        AccountSettings accountSettings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
        TelemetrySettings telemetrySettings = accountSettings.getTelemetrySettings();
        telemetrySettings.setCustomerEnabled(enableTelemetry);
        telemetrySettings.setCustomerEnabledAt(Context.now());
        AccountSettingsDao.instance.updateOne(AccountSettingsDao.generateFilter(), Updates.set(AccountSettings.TELEMETRY_SETTINGS, telemetrySettings));
        return SUCCESS.toUpperCase();
    }

    public String toggleEmptyCollectionCleanup() {
        if (!DashboardMode.isOnPremDeployment()) return Action.ERROR.toUpperCase();

        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.ENABLE_EMPTY_COLLECTION_CLEANUP, this.enableEmptyCollectionCleanup),
                new UpdateOptions().upsert(true)
        );

        return SUCCESS.toUpperCase();
    }

    public String updateMergeAsyncOutside() {
        User user = getSUser();
        if (user == null) return ERROR.toUpperCase();

        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.MERGE_ASYNC_OUTSIDE, true),
                new UpdateOptions().upsert(true)
        );

        return SUCCESS.toUpperCase();
    }

    private int trafficAlertThresholdSeconds;
    public String updateTrafficAlertThresholdSeconds() {
        User user = getSUser();
        if (user == null) return ERROR.toUpperCase();

        if (trafficAlertThresholdSeconds > 3600*24*6) {
            // this was done because our lookback period to calculate last timestamp is 6 days
            addActionError("Alert can't be set for more than 6 days");
            return ERROR.toUpperCase();
        }

        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.TRAFFIC_ALERT_THRESHOLD_SECONDS, trafficAlertThresholdSeconds),
                new UpdateOptions().upsert(true)
        );

        return SUCCESS.toUpperCase();
    }

    private boolean redactPayload;
    public String toggleRedactFeature() {

        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.combine(
                    Updates.set(AccountSettings.REDACT_PAYLOAD, redactPayload),
                    Updates.set(AccountSettings.SAMPLE_DATA_COLLECTION_DROPPED, false)
                ),
                new UpdateOptions().upsert(true)
        );


        if (!redactPayload) return SUCCESS.toUpperCase();

        dropCollectionsInitial(Context.accountId.get());

        int accountId = Context.accountId.get();

        executorService.schedule( new Runnable() {
            public void run() {
                dropCollections(accountId);
            }
        }, 3*Main.sync_threshold_time, TimeUnit.SECONDS);

        return SUCCESS.toUpperCase();
    }

    private static void dropCollectionsInitial(int accountId) {
        logger.debug("Dropping collection initial");
        Context.accountId.set(accountId);
        SampleDataDao.instance.getMCollection().drop();
        FilterSampleDataDao.instance.getMCollection().drop();
        SensitiveSampleDataDao.instance.getMCollection().drop();
        SingleTypeInfoDao.instance.deleteValues();
    }

    public static void dropCollections(int accountId) {
        logger.debug("CALLED: " + Context.now());
        dropCollectionsInitial(accountId);
        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(), Updates.set(AccountSettings.SAMPLE_DATA_COLLECTION_DROPPED, true), new UpdateOptions().upsert(true)
        );
    }

    private boolean enableDebugLogs;
    public String toggleDebugLogsFeature() {
        AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.ENABLE_DEBUG_LOGS, enableDebugLogs)
        );

        return SUCCESS.toUpperCase();
    }


    private Map<String, String> filterHeaderValueMap;

    public String addFilterHeaderValueMap() {
        Bson update;
        if (this.filterHeaderValueMap == null) {
            update = Updates.unset(AccountSettings.FILTER_HEADER_VALUE_MAP);
        } else {
            update = Updates.set(AccountSettings.FILTER_HEADER_VALUE_MAP, this.filterHeaderValueMap);
        }

        AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(), update
        );

        return SUCCESS.toUpperCase();
    }

    private String regex;
    private String newName;
    private String headerName = "host";

    public String addApiCollectionNameMapper() {
        String hashStr = regex.hashCode()+"";
        Bson update = Updates.set(AccountSettings.API_COLLECTION_NAME_MAPPER+"."+hashStr, new CollectionReplaceDetails(regex, newName, headerName));

        AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(), update
        );

        return SUCCESS.toUpperCase();
    }

    public String deleteApiCollectionNameMapper() {

        String hashStr = regex.hashCode()+"";

        Bson update = Updates.unset(AccountSettings.API_COLLECTION_NAME_MAPPER+"."+hashStr);

        AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(), update
        );

        return SUCCESS.toUpperCase();
    }
    
    public String editPrivateCidrList(){
        if (!validateCidrs(privateCidrList)) {
            addActionError("Invalid CIDR detected");
            return Action.ERROR.toUpperCase();
        }

        try {
            AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(), Updates.set(AccountSettings.PRIVATE_CIDR_LIST, privateCidrList)
            );

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            return ERROR.toUpperCase();
        }
    }

    public String applyAccessType(){
        try {
            int accountId = Context.accountId.get();
            accountSettings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
            List<String> privateCidrList = new ArrayList<>();
            if (accountSettings != null &&
                    accountSettings.getPrivateCidrList() != null &&
                    !accountSettings.getPrivateCidrList().isEmpty()) {
                privateCidrList = accountSettings.getPrivateCidrList();
            }
            ApiAccessTypePolicy policy = new ApiAccessTypePolicy(privateCidrList);

            executorService.schedule(() -> {
                try {
                    Context.accountId.set(accountId);
                    List<String> partnerIpList = new ArrayList<>();
                    if (accountSettings != null &&
                            accountSettings.getPartnerIpList() != null &&
                            !accountSettings.getPartnerIpList().isEmpty()) {
                        partnerIpList = accountSettings.getPartnerIpList();
                    }
                    ApiAccessTypePolicyUtil.calcApiAccessType(policy, partnerIpList);
                } catch (Exception e){
                    logger.error("Error in applyAccessType", e);
                }
            }, 0, TimeUnit.SECONDS);
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            return Action.ERROR.toUpperCase();
        }

    }

    private static boolean validateCidrs(Set<String> cidrSet) {
        for (String cidr : cidrSet) {
            if (!validateCidr(cidr)) return false;
        }
        return true;
    }

    private static boolean validateIps(Set<String> ipSet) {
        for (String ip : ipSet) {
            if (!validateIp(ip)) return false;
        }
        return true;
    }

    private static boolean validateCidr(String cidr) {
        if (cidr == null) return false;
        return CIDR_PATTERN.matcher(cidr).matches();
    }

    private static boolean validateIp(String ip) {
        if (ip == null) return false;
        return IP_PATTERN.matcher(ip).matches();
    }

    public String editPartnerIpList(){

        if (!validateIps(partnerIpList)) {
            addActionError("Invalid IP detected");
            return Action.ERROR.toUpperCase();
        }

        try {
            AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(), Updates.set(AccountSettings.PARTNER_IP_LIST, partnerIpList)
            );

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            return ERROR.toUpperCase();
        }

    }

    public String updateUrlSettings() {
        try {
            for(String ext : this.allowRedundantEndpointsList){
                if (ext.matches(".*[\\\\/:*?\"<>|].*")) {
                    addActionError(ext + " url type is invalid" );
                    return Action.ERROR.toUpperCase();
                }
            }
            AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.ALLOW_REDUNDANT_ENDPOINTS_LIST, this.allowRedundantEndpointsList),
                new UpdateOptions().upsert(true)
            );

            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            return ERROR.toUpperCase();
        }
        
    }

    private boolean updateFiltersFlag;
    private String permissionValue;

    Map<String,Boolean> advancedFilterPermission;

    

    public String getAdvancedFilterFlagsForAccount(){
        AccountSettings accountSettings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
        advancedFilterPermission = new HashMap<>();
        advancedFilterPermission.put(AccountSettings.ALLOW_FILTER_LOGS, accountSettings.getAllowFilterLogs());
        advancedFilterPermission.put(AccountSettings.ALLOW_DELETION_OF_REDUNDANT_URLS, accountSettings.getAllowDeletionOfUrls());

        return SUCCESS.toUpperCase();
    }

    public String updatePermissionsForAdvancedFilters(){
        if(this.permissionValue.equals(AccountSettings.ALLOW_DELETION_OF_REDUNDANT_URLS) || this.permissionValue.equals(AccountSettings.ALLOW_FILTER_LOGS)){
            AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(this.permissionValue, this.updateFiltersFlag)
            );
            return SUCCESS.toUpperCase();
        }else{
            addActionError("invalid permission");
            return ERROR.toUpperCase();
        }
    }

    public String accountPermission;
    public String modifiedValueForAccount;

    static int maxValueLength = 60;

    public String modifyAccountSettings () {

        StringBuilder error = new StringBuilder();
        boolean sanitized = Utils.isInputSanitized(modifiedValueForAccount, error, maxValueLength);
        if (!sanitized) {
            addActionError(error.toString());
            return ERROR.toUpperCase();
        }

        if(accountPermission.equals("name") || accountPermission.equals("timezone")){
            if(Context.accountId.get() != null && Context.accountId.get() != 0){
                AccountsDao.instance.updateOne(
                    Filters.eq(Constants.ID, Context.accountId.get()),
                    Updates.set(accountPermission, modifiedValueForAccount)
                );
                if(accountPermission.equals("name")){
                    UsersDao.instance.updateManyNoUpsert(
                        Filters.exists(User.ACCOUNTS + "." + Context.accountId.get()),
                        Updates.set(User.ACCOUNTS + "." + Context.accountId.get() + ".name", modifiedValueForAccount)
                    );
                }
                return SUCCESS.toUpperCase();
            }else{
                addActionError("Account id cannot be null");
                return ERROR.toUpperCase();
            }
        }else{
            addActionError("Permission not modifiable");
            return ERROR.toUpperCase();
        }
    }

    private int deltaTimeForScheduledSummaries;

    public String updateDeltaTimeForIgnoringSummaries () {
        if(this.deltaTimeForScheduledSummaries < 1200){
            addActionError("Value cannot be less than 20 minutes");
            return ERROR.toUpperCase();
        }
        if(this.deltaTimeForScheduledSummaries > 14400){
            addActionError("Value cannot be greater than 4 hours");
            return ERROR.toUpperCase();
        }
        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.DELTA_IGNORE_TIME_FOR_SCHEDULED_SUMMARIES, this.deltaTimeForScheduledSummaries));
        return SUCCESS.toUpperCase();
    }

    public String toggleCaseSensitiveURLs() {
        AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.HANDLE_APIS_CASE_INSENSITIVE, this.toggleCaseSensitiveApis),
                new UpdateOptions().upsert(false)
        );

        return SUCCESS.toUpperCase();
    }

    public String switchTestingModule(){
        AccountsDao.instance.updateOne(
            Filters.eq(Constants.ID, Context.accountId.get()),
            Updates.set(Account.HYBRID_TESTING_ENABLED, this.miniTestingEnabled)
        );
        return SUCCESS.toUpperCase();
    }

    public String updateCompulsoryDescription() {
        if (compulsoryDescription == null) {
            addActionError("Compulsory description settings cannot be null");
            return ERROR.toUpperCase();
        }

        try {
            AccountSettingsDao.instance.updateOneNoUpsert(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.COMPULSORY_DESCRIPTION, compulsoryDescription)
            );
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error updating compulsory description settings", e);
            return ERROR.toUpperCase();
        }
    }

    public String enableMergingOnVersionsInApis(){
        AccountSettingsDao.instance.updateOne(
            AccountSettingsDao.generateFilter(),
            Updates.set(AccountSettings.ALLOW_MERGING_ON_VERSIONS, this.enableMergingOnVersions)
        );
        int accountId = Context.accountId.get();
        if(this.allowRetrospectiveMerging && this.enableMergingOnVersions){
            newExecutor.schedule(() -> {
                try {
                    Context.accountId.set(accountId);
                    JobUtils.removeVersionedAPIs();
                } catch (Exception e){
                    logger.error("Error in applyAccessType", e);
                }
            }, 0, TimeUnit.SECONDS);
        }
        return SUCCESS.toUpperCase();
    }

    public String updateBlockLogs() {
        try {
            AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.BLOCK_LOGS, this.blockLogs)
            );
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error updating block logs setting", e);
            return ERROR.toUpperCase();
        }
    }

    public String updateGuardrailsLogRedaction() {
        if (redactGuardrailsLogPayloads == null) {
            addActionError("Guardrails log redaction setting is required");
            return ERROR.toUpperCase();
        }
        try {
            AccountSettingsDao.instance.getMCollection().updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.REDACT_GUARDRAILS_LOG_PAYLOADS, redactGuardrailsLogPayloads),
                new UpdateOptions().upsert(true)
            );
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error updating Guardrails Service log redaction", e);
            return ERROR.toUpperCase();
        }
    }

    public String updateFilterLogPolicy() {
        try {
            AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.set(AccountSettings.FILTER_LOG_POLICY, this.filterLogPolicy)
            );
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error updating filter log policy", e);
            return ERROR.toUpperCase();
        }
    }

    public String updateRuntimeEnvOverrides() {
        if (this.runtimeEnvOverrides == null || this.runtimeEnvOverrides.isEmpty()) {
            return SUCCESS.toUpperCase();
        }
        try {
            List<Bson> updates = new ArrayList<>();
            for (Map.Entry<String, String> entry : this.runtimeEnvOverrides.entrySet()) {
                updates.add(Updates.set(AccountSettings.RUNTIME_ENV_OVERRIDES + "." + entry.getKey(), entry.getValue()));
            }
            AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.combine(updates)
            );
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error updating runtime env overrides", e);
            return ERROR.toUpperCase();
        }
    }

    @Setter
    private String hostPattern;
    @Getter
    private Map<String, AccountSettings.ProxyPatternInfo> allowedHostsForPac;

    public String addAllowedHostForPac() {
        User user = getSUser();
        if (user == null) return ERROR.toUpperCase();

        if (StringUtils.isEmpty(hostPattern)) {
            addActionError("Host pattern cannot be empty.");
            return ERROR.toUpperCase();
        }

        hostPattern = hostPattern.trim();
        String key = hostPattern.hashCode() + "";
        AccountSettings.ProxyPatternInfo info = new AccountSettings.ProxyPatternInfo(hostPattern, user.getLogin(), Context.now());
        Bson updates = Updates.set(AccountSettings.ALLOWED_HOSTS_FOR_PAC + "." + key, info);

        try {
            AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
                updates
            );
            AccountSettings settings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
            this.allowedHostsForPac = settings != null ? settings.getAllowedHostsForPac() : null;
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error adding allowed host for TAC", e);
            return ERROR.toUpperCase();
        }
    }

    private String proxyPattern;
    @Getter
    private Map<String, AccountSettings.ProxyPatternInfo> matchingPatternsForProxy;

    @Setter
    private boolean switchProxyMode;

    public String addMatchingPatternForProxy() {
        User user = getSUser();
        if (user == null) return ERROR.toUpperCase();

        Bson updates = Updates.set("switchProxyMode", switchProxyMode);
        if(!StringUtils.isEmpty(proxyPattern)){
            if (!switchProxyMode) {
                addActionError("Enable proxy mode.");
                return ERROR.toUpperCase();
            }
            proxyPattern = proxyPattern.trim();
            String key = proxyPattern.hashCode() + "";
            AccountSettings.ProxyPatternInfo info = new AccountSettings.ProxyPatternInfo(proxyPattern, user.getLogin(), Context.now());
            updates = Updates.combine(
                updates,
                Updates.set(AccountSettings.MATCHING_PATTERNS_FOR_PROXY + "." + key, info)
            );
        }

        try {
            AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
               updates
            );
            AccountSettings settings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
            this.matchingPatternsForProxy = settings != null ? settings.getMatchingPatternsForProxy() : null;
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error adding matching pattern for proxy", e);
            return ERROR.toUpperCase();
        }
    }

    public void setAccountPermission(String accountPermission) {
        this.accountPermission = accountPermission;
    }

    public void setModifiedValueForAccount(String modifiedValueForAccount) {
        this.modifiedValueForAccount = modifiedValueForAccount;
    }

    public void setUpdateFiltersFlag(boolean updateFiltersFlag) {
        this.updateFiltersFlag = updateFiltersFlag;
    }

    public void setPermissionValue(String permissionValue) {
        this.permissionValue = permissionValue;
    }

    public Map<String, Boolean> getAdvancedFilterPermission() {
        return advancedFilterPermission;
    }

    public AccountSettings getAccountSettings() {
        return this.accountSettings;
    }

    public void setRedactPayload(boolean redactPayload) {
        this.redactPayload = redactPayload;
    }

    public void setSetupType(AccountSettings.SetupType setupType) {
        this.setupType = setupType;
    }

    public void setEnableDebugLogs(boolean enableDebugLogs) {
        this.enableDebugLogs = enableDebugLogs;
    }

    public void setFilterHeaderValueMap(Map<String, String> filterHeaderValueMap) {
        this.filterHeaderValueMap = filterHeaderValueMap;
    }

    public Map<String, String> getFilterHeaderValueMap() {
        return filterHeaderValueMap;
    }

    public void setRegex(String regex) {
        this.regex = regex;
    }

    public void setNewName(String newName) {
        this.newName = newName;
    }

    public void setHeaderName(String headerName) {
        this.headerName = headerName;
    }

    public int getGlobalRateLimit() {
        return globalRateLimit;
    }

    public void setGlobalRateLimit(int globalRateLimit) {
        this.globalRateLimit = globalRateLimit;
    }

    public int getGlobalRateLimitAgentic() {
        return globalRateLimitAgentic;
    }

    public void setGlobalRateLimitAgentic(int globalRateLimitAgentic) {
        this.globalRateLimitAgentic = globalRateLimitAgentic;
    }

    public void setTrafficAlertThresholdSeconds(int trafficAlertThresholdSeconds) {
        this.trafficAlertThresholdSeconds = trafficAlertThresholdSeconds;
    }


    public boolean isEnableEmptyCollectionCleanup() {
        return enableEmptyCollectionCleanup;
    }

    public void setEnableEmptyCollectionCleanup(boolean enableEmptyCollectionCleanup) {
        this.enableEmptyCollectionCleanup = enableEmptyCollectionCleanup;
    }

    public Boolean getEnableTelemetry() {
        return enableTelemetry;
    }

    public void setEnableTelemetry(Boolean enableTelemetry) {
        this.enableTelemetry = enableTelemetry;
    }

    public Organization getOrganization() {
        return organization;
    }

    public Set<String> getPartnerIpList() {
		return partnerIpList;
	}

    public void setPartnerIpList(Set<String> partnerIpList) {
        this.partnerIpList = partnerIpList.stream()
                                          .map(String::trim)
                                          .collect(Collectors.toSet());
    }

    public void setPrivateCidrList(Set<String> privateCidrList) {
        this.privateCidrList = privateCidrList.stream()
                                              .map(String::trim)
                                              .collect(Collectors.toSet());
    }

    public Set<String> getPrivateCidrList() {
		return privateCidrList;
	}
    
    public void setAllowRedundantEndpointsList(List<String> allowRedundantEndpointsList) {
        this.allowRedundantEndpointsList = allowRedundantEndpointsList;
    }   

    public Account getCurrentAccount() {
        return currentAccount;
    }

    public void setCurrentAccount(Account currentAccount) {
        this.currentAccount = currentAccount;
    }

    public void setDeltaTimeForScheduledSummaries(int deltaTimeForScheduledSummaries) {
        this.deltaTimeForScheduledSummaries = deltaTimeForScheduledSummaries;
    }

    public void setToggleCaseSensitiveApis(boolean toggleCaseSensitiveApis) {
        this.toggleCaseSensitiveApis = toggleCaseSensitiveApis;
    }

    public Map<String, Boolean> getCompulsoryDescription() {
        return compulsoryDescription;
    }

    public void setCompulsoryDescription(Map<String, Boolean> compulsoryDescription) {
        this.compulsoryDescription = compulsoryDescription;
    }

    public boolean isHybridTestingEnabled() {
        return hybridTestingEnabled;
    }

    public Map<String, String> getJiraTicketUrlMap() {
        return jiraTicketUrlMap;
    }

    public void setProxyPattern(String proxyPattern) {
        this.proxyPattern = proxyPattern;
    }

    public enum ConnectorType { PAC, PROXY }

    @Setter
    private String patternValue;
    @Setter
    private ConnectorType connectorType;
    @Getter
    private Map<String, AccountSettings.ProxyPatternInfo> deletedPatternResult;

    @Setter
    private String domainKey;
    @Setter
    private List<String> domainsToAdd;
    @Setter
    private List<String> domainsToRemove;
    @Getter
    private List<String> chattyDomains;
    @Getter
    private List<String> aiDomains;

    public String updateAccountDomains() {
        if (StringUtils.isEmpty(domainKey)) {
            addActionError("Domain key is required.");
            return ERROR.toUpperCase();
        }
        if (!domainKey.equals(AccountSettings.CHATTY_DOMAINS) && !domainKey.equals(AccountSettings.AI_DOMAINS)) {
            addActionError("Invalid domain key.");
            return ERROR.toUpperCase();
        }
        try {
            Bson filter = AccountSettingsDao.generateFilter();
            if (domainsToAdd != null && !domainsToAdd.isEmpty()) {
                AccountSettingsDao.instance.updateOne(filter,
                    Updates.addEachToSet(domainKey, domainsToAdd));
            }
            if (domainsToRemove != null && !domainsToRemove.isEmpty()) {
                AccountSettingsDao.instance.updateOne(filter,
                    Updates.pullAll(domainKey, domainsToRemove));
            }
            AccountSettings settings = AccountSettingsDao.instance.findOne(filter);
            this.chattyDomains = settings != null ? settings.getChattyDomains() : null;
            this.aiDomains = settings != null ? settings.getAiDomains() : null;
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error updating account domains for key={}", domainKey, e);
            return ERROR.toUpperCase();
        }
    }

    public String deleteProxyPattern() {
        User user = getSUser();
        if (user == null) return ERROR.toUpperCase();

        if (connectorType == null) {
            addActionError("Connector type cannot be empty.");
            return ERROR.toUpperCase();
        }

        if (StringUtils.isEmpty(patternValue)) {
            addActionError("Pattern value cannot be empty.");
            return ERROR.toUpperCase();
        }

        patternValue = patternValue.trim();
        String key = patternValue.hashCode() + "";
        String field = connectorType == ConnectorType.PAC
            ? AccountSettings.ALLOWED_HOSTS_FOR_PAC
            : AccountSettings.MATCHING_PATTERNS_FOR_PROXY;

        try {
            AccountSettingsDao.instance.updateOne(
                AccountSettingsDao.generateFilter(),
                Updates.unset(field + "." + key)
            );
            AccountSettings settings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
            this.deletedPatternResult = settings == null ? null
                : connectorType == ConnectorType.PAC
                    ? settings.getAllowedHostsForPac()
                    : settings.getMatchingPatternsForProxy();
            return SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error deleting proxy pattern for connectorType={}", connectorType, e);
            return ERROR.toUpperCase();
        }
    }

    @Setter
    private boolean mcpKnownClientsOnly;
    @Setter
    private String mcpRedirectUri;

    // Admin switch: unknown https MCP clients can no longer be approved, and clients that are no longer allowed lose their refresh tokens
    public String updateMcpKnownClientsOnly() {
        saveMcpSetting(Updates.set(AccountSettings.MCP_KNOWN_CLIENTS_ONLY, mcpKnownClientsOnly));
        McpClientPolicy.load().revokeDisallowedGrants();
        return reloadAccountSettings();
    }

    public String addMcpAllowedRedirectUri() {
        String uri = mcpRedirectUri == null ? "" : mcpRedirectUri.trim();
        if (!McpOAuthUtils.isValidAllowedRedirectEntry(uri)) {
            addActionError("Enter an https URL with a path, such as https://app.example.com/oauth/callback; end it with * to allow everything under that path.");
            return ERROR.toUpperCase();
        }
        AccountSettings current = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
        List<String> allowed = current == null ? null : current.getMcpAllowedRedirectUris();
        if (allowed != null && !allowed.contains(uri) && allowed.size() >= McpClientPolicy.MAX_ALLOWED_URIS) {
            addActionError("At most " + McpClientPolicy.MAX_ALLOWED_URIS + " URLs can be allowed. Remove one first.");
            return ERROR.toUpperCase();
        }
        saveMcpSetting(Updates.addToSet(AccountSettings.MCP_ALLOWED_REDIRECT_URIS, uri));
        return reloadAccountSettings();
    }

    public String deleteMcpAllowedRedirectUri() {
        saveMcpSetting(Updates.pull(AccountSettings.MCP_ALLOWED_REDIRECT_URIS, mcpRedirectUri == null ? "" : mcpRedirectUri.trim()));
        McpClientPolicy.load().revokeDisallowedGrants();
        return reloadAccountSettings();
    }

    // Upsert: an account without a settings document yet must not lose the change silently
    private void saveMcpSetting(Bson update) {
        AccountSettingsDao.instance.getMCollection().updateOne(AccountSettingsDao.generateFilter(), update, new UpdateOptions().upsert(true));
    }

    private String reloadAccountSettings() {
        accountSettings = AccountSettingsDao.instance.findOne(AccountSettingsDao.generateFilter());
        return SUCCESS.toUpperCase();
    }
}
