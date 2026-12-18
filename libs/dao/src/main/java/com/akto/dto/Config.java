package com.akto.dto;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.Getter;
import lombok.Setter;
import org.bson.codecs.pojo.annotations.BsonDiscriminator;

import com.akto.dao.ConfigsDao;
import com.mongodb.client.model.Filters;

@BsonDiscriminator
public abstract class Config {

    public static final String CONFIG_SALT = "-ankush";
    private static final Set<ConfigType> ssoConfigTypes = new HashSet(Arrays.asList( ConfigType.OKTA, ConfigType.AZURE, ConfigType.GOOGLE_SAML, ConfigType.ONELOGIN, ConfigType.ONELOGIN_OIDC));

    public ConfigType getConfigType() {
        return configType;
    }

    public void setConfigType(ConfigType configType) {
        this.configType = configType;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String id;

    public enum ConfigType {
        SLACK, GOOGLE, WEBPUSH, PASSWORD, SALESFORCE, SENDGRID, AUTH0, GITHUB, STIGG, MIXPANEL, SLACK_ALERT, OKTA, AZURE, HYBRID_SAAS, SLACK_ALERT_USAGE, GOOGLE_SAML, AWS_WAF, SPLUNK_SIEM, AKTO_DASHBOARD_HOST_URL, CLOUDFLARE_WAF, RSA_KP, MCP_REGISTRY,
        SLACK_ALERT_INTERNAL, ABUSEIPDB, DATA_DOG, BLOCK_ACCESS_WEBHOOK, DATADOG_FORWARDER, ONELOGIN, ONELOGIN_OIDC, WEEKLY_REPORT, SLACK_ALERT_WEEKLY_REPORT;
    }

    public ConfigType configType;

    @BsonDiscriminator
    public static class SlackConfig extends Config {
        String clientId;

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getRedirect_url() {
            return redirect_url;
        }

        public void setRedirect_url(String redirect_url) {
            this.redirect_url = redirect_url;
        }

        String clientSecret;

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

        String redirect_url;

        public SlackConfig() {
            this.configType = ConfigType.SLACK;
            this.id = configType.name()+"-ankush";
        }
    }

    @BsonDiscriminator
    public static class SendgridConfig extends Config {
        String sendgridSecretKey;
        public static final String CONFIG_ID = ConfigType.SENDGRID.name() + CONFIG_SALT;

        public SendgridConfig() {
            this.configType = ConfigType.SENDGRID;
            this.id = CONFIG_ID;
        }

        public String getSendgridSecretKey() {return this.sendgridSecretKey;}

        public void setSendgridSecretKey(String sendgridSecretKey) {this.sendgridSecretKey = sendgridSecretKey;}
    }

    @BsonDiscriminator
    public static class GoogleConfig extends Config {

        String clientId, projectId, authURI, tokenURI, certURL, clientSecret, jsOrigins;

        public GoogleConfig() {
            this.configType = ConfigType.GOOGLE;
            this.id = configType.name()+"-ankush";
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getProjectId() {
            return projectId;
        }

        public void setProjectId(String projectId) {
            this.projectId = projectId;
        }

        public String getAuthURI() {
            return authURI;
        }

        public void setAuthURI(String authURI) {
            this.authURI = authURI;
        }

        public String getTokenURI() {
            return tokenURI;
        }

        public void setTokenURI(String tokenURI) {
            this.tokenURI = tokenURI;
        }

        public String getCertURL() {
            return certURL;
        }

        public void setCertURL(String certURL) {
            this.certURL = certURL;
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

        public String getJsOrigins() {
            return jsOrigins;
        }

        public void setJsOrigins(String jsOrigins) {
            this.jsOrigins = jsOrigins;
        }
    }

    @BsonDiscriminator
    public static class WebpushConfig extends Config {

        String publicKey;
        String privateKey;

        public WebpushConfig() {
            this.configType = ConfigType.WEBPUSH;
            this.id = configType.name()+"-ankush";
        }

        public String getPublicKey() {
            return publicKey;
        }

        public void setPublicKey(String publicKey) {
            this.publicKey = publicKey;
        }

        public String getPrivateKey() {
            return privateKey;
        }

        public void setPrivateKey(String privateKey) {
            this.privateKey = privateKey;
        }


    }

    @BsonDiscriminator
    public static class SalesforceConfig extends Config {
        String consumer_key,consumer_secret, redirect_uri, response_type;

        public SalesforceConfig() {
            this.configType = ConfigType.SALESFORCE;
            this.id = configType.name() + "-ankush";
        }

        public SalesforceConfig(String consumer_key,String consumer_secret, String redirect_uri, String response_type) {
            this.configType = ConfigType.SALESFORCE;
            this.id = configType.name() + "-ankush";
            this.consumer_key = consumer_key;
            this.consumer_secret = consumer_secret;
            this.redirect_uri = redirect_uri;
            this.response_type = response_type;
        }

        public String getConsumer_key() {
            return consumer_key;
        }

        public void setConsumer_key(String consumer_key) {
            this.consumer_key = consumer_key;
        }

        public String getConsumer_secret() {
            return consumer_secret;
        }

        public void setConsumer_secret(String consumer_secret) {
            this.consumer_secret = consumer_secret;
        }

        public String getRedirect_uri() {
            return redirect_uri;
        }

        public void setRedirect_uri(String redirect_uri) {
            this.redirect_uri = redirect_uri;
        }

        public String getResponse_type() {
            return response_type;
        }

        public void setResponse_type(String response_type) {
            this.response_type = response_type;
        }
    }

    @BsonDiscriminator
    public static class Auth0Config extends Config {

        String clientId;
        String redirectUrl;
        String clientSecret;
        String domain;

        String apiToken;

        public Auth0Config() {
            this.configType = ConfigType.AUTH0;
            this.id = configType.name();
        }

        public Auth0Config(String clientId, String clientSecret, String domain, String redirectUrl) {
            this.configType = ConfigType.AUTH0;
            this.id = configType.name();
            this.clientId = clientId;
            this.clientSecret = clientSecret;
            this.domain = domain;
            this.redirectUrl = redirectUrl;
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getRedirectUrl() {
            return redirectUrl;
        }

        public void setRedirectUrl(String redirectUrl) {
            this.redirectUrl = redirectUrl;
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

        public String getDomain() {
            return domain;
        }

        public void setDomain(String domain) {
            this.domain = domain;
        }

        public String getApiToken() {
            return apiToken;
        }

        public void setApiToken(String apiToken) {
            this.apiToken = apiToken;
        }
    }

    @BsonDiscriminator
    public static class GithubConfig extends Config {
        private String clientId;

        private String clientSecret;
        private String githubUrl;
        private String githubApiUrl;
        public static final String CONFIG_ID = ConfigType.GITHUB.name() + CONFIG_SALT;

        public GithubConfig() {
            this.configType = ConfigType.GITHUB;
            this.id = CONFIG_ID;
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

        public String getGithubUrl() {
            return githubUrl;
        }

        public void setGithubUrl(String githubUrl) {
            this.githubUrl = githubUrl;
        }

        public String getGithubApiUrl() {
            return githubApiUrl;
        }

        public void setGithubApiUrl(String githubApiUrl) {
            this.githubApiUrl = githubApiUrl;
        }
    }

    @BsonDiscriminator
    @Getter
    @Setter
    public static class DataDogConfig extends Config {
        private String apiKey;
        private String appKey;
        private String site;
        private int accountId;
        public static final String CONFIG_ID = ConfigType.DATA_DOG.name() + CONFIG_SALT;

        public DataDogConfig(int accountId) {
            this.configType = ConfigType.DATA_DOG;
            this.id = CONFIG_ID + "_" + accountId;
        }
    }

    @BsonDiscriminator
    @Getter
    @Setter
    public static class DatadogForwarderConfig extends Config {
        public static final String API_KEY = "apiKey";
        public static final String DATADOG_SITE = "datadogSite";
        public static final String ENABLED = "enabled";

        private String apiKey;
        private String datadogSite;
        private boolean enabled;

        public static final String CONFIG_ID = ConfigType.DATADOG_FORWARDER.name() + CONFIG_SALT;

        public DatadogForwarderConfig() {
            this.configType = ConfigType.DATADOG_FORWARDER;
        }

        public DatadogForwarderConfig(int accountId) {
            this.configType = ConfigType.DATADOG_FORWARDER;
            this.id = CONFIG_ID + "_" + accountId;
        }
    }

    @BsonDiscriminator
    public static class OktaConfig extends Config {

        private String clientId;
        private String clientSecret;
        private String oktaDomainUrl;
        private String authorisationServerId;
        private String redirectUri;
        public static final String ORGANIZATION_DOMAIN = "organizationDomain";
        private String organizationDomain;
        /** Extra email domains allowed alongside {@link #organizationDomain}, for orgs with more than one mail domain. */
        public static final String ADDITIONAL_ORGANIZATION_DOMAINS = "additionalOrganizationDomains";
        private List<String> additionalOrganizationDomains;
        public static final String ACCOUNT_ID = "accountId";
        private int accountId;
        /** BSON key for the Okta Management API (SSWS) token. */
        public static final String MANAGEMENT_API_TOKEN = "managementApiToken";
        /** SSWS token; persisted in Mongo under {@link #MANAGEMENT_API_TOKEN}. */
        private String managementApiToken;
        /** Okta group name → Akto user role. Stored in Mongo as {@code oktaGroupToAktoUserRoleMap}. */
        private Map<String, String> oktaGroupToAktoUserRoleMap;
        /**
         * Master on/off switch for the periodic org-wide cron that syncs Okta groups into
         * AgenticUsers as a "group" device tag for every org user, not just people who log in.
         * Requires {@link #managementApiToken} — the cron has no login session to read a JWT
         * groups claim from, so the Management API is the only way it can enumerate users/groups.
         * Defaults to false; the dashboard UI keeps this disabled until a token is saved.
         */
        public static final String SYNC_GROUPS_TO_USER_TAGS = "syncGroupsToUserTags";
        private boolean syncGroupsToUserTags = false;
        // Opt-in: users in none of the mapped groups get no access at login, instead of keeping their current role
        public static final String REMOVE_ACCESS_WITHOUT_GROUP = "removeAccessWithoutGroup";
        private boolean removeAccessWithoutGroup;
        public static final String OKTA_GROUP_TO_AKTO_SCOPE_ROLE_MAP = "oktaGroupToAktoScopeRoleMap";
        private Map<String, Map<String, String>> oktaGroupToAktoScopeRoleMap;
        /*
         * Opt-in: also read the groups claim from the ID token (the Okta app's "Groups claim filter"), for orgs
         * whose access token can't carry groups (no authorization server ID) and that don't use a Management API token.
         */
        public static final String GROUPS_FROM_ID_TOKEN = "groupsFromIdToken";
        private boolean groupsFromIdToken;

        public static final String CONFIG_ID = ConfigType.OKTA.name() + CONFIG_SALT;

        public OktaConfig(){
            this.configType = ConfigType.OKTA;
        }

        public static String getOktaId(int accountId){
            return CONFIG_ID + "_" + accountId;
        }

        public OktaConfig(int id) {
            this.configType = ConfigType.OKTA;
            this.id = CONFIG_ID + "_" + id;
        }
        
        public String getClientId() {
            return clientId;
        }
        public void setClientId(String clientId) {
            this.clientId = clientId;
        }
        
        public String getClientSecret() {
            return clientSecret;
        }
        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }
        
        public String getOktaDomainUrl() {
            return oktaDomainUrl;
        }
        public void setOktaDomainUrl(String oktaDomainUrl) {
            this.oktaDomainUrl = oktaDomainUrl;
        }

        public String getAuthorisationServerId() {
            return authorisationServerId;
        }
        public void setAuthorisationServerId(String authorisationServerId) {
            this.authorisationServerId = authorisationServerId;
        }

        public String getOAuthDomainUrl() {
            String base = "https://" + oktaDomainUrl + "/oauth2/";
            return base + (authorisationServerId == null || authorisationServerId.isEmpty() ? "/v1" : authorisationServerId + "/v1");
        }

        public String getManagementBaseUrl() {
            return "https://" + oktaDomainUrl;
        }

        public String getRedirectUri() {
            return redirectUri;
        }

        public void setRedirectUri(String redirectUri) {
            this.redirectUri = redirectUri;
        }

        public String getOrganizationDomain() {
            return organizationDomain;
        }
        public void setOrganizationDomain(String organizationDomain) {
            this.organizationDomain = organizationDomain;
        }

        public List<String> getAdditionalOrganizationDomains() {
            return additionalOrganizationDomains;
        }
        public void setAdditionalOrganizationDomains(List<String> additionalOrganizationDomains) {
            this.additionalOrganizationDomains = additionalOrganizationDomains;
        }

        /** True if domain matches organizationDomain or any entry in additionalOrganizationDomains. */
        public boolean isDomainAllowed(String domain) {
            if (domain == null) return false;
            if (organizationDomain != null && organizationDomain.equalsIgnoreCase(domain)) return true;
            if (additionalOrganizationDomains != null) {
                for (String allowed : additionalOrganizationDomains) {
                    if (allowed != null && allowed.equalsIgnoreCase(domain)) return true;
                }
            }
            return false;
        }

        /** organizationDomain plus additionalOrganizationDomains. Not a bean getter, so it is never persisted. */
        public List<String> allowedDomainsForLog() {
            List<String> domains = new ArrayList<>();
            if (organizationDomain != null) domains.add(organizationDomain);
            if (additionalOrganizationDomains != null) domains.addAll(additionalOrganizationDomains);
            return domains;
        }

        public int getAccountId() {
            return accountId;
        }
        public void setAccountId(int accountId) {
            this.accountId = accountId;
        }

        public String getManagementApiToken() {
            return managementApiToken;
        }

        public void setManagementApiToken(String managementApiToken) {
            this.managementApiToken = managementApiToken;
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

        public boolean isRemoveAccessWithoutGroup() {
            return removeAccessWithoutGroup;
        }
        public void setRemoveAccessWithoutGroup(boolean removeAccessWithoutGroup) {
            this.removeAccessWithoutGroup = removeAccessWithoutGroup;
        }

        public Map<String, Map<String, String>> getOktaGroupToAktoScopeRoleMap() {
            return oktaGroupToAktoScopeRoleMap;
        }
        public void setOktaGroupToAktoScopeRoleMap(Map<String, Map<String, String>> oktaGroupToAktoScopeRoleMap) {
            this.oktaGroupToAktoScopeRoleMap = oktaGroupToAktoScopeRoleMap;
        }

        public boolean isGroupsFromIdToken() {
            return groupsFromIdToken;
        }
        public void setGroupsFromIdToken(boolean groupsFromIdToken) {
            this.groupsFromIdToken = groupsFromIdToken;
        }

        /*
         * Scopes for the Okta authorize request. The org authorization server (no authorization server ID) adds the
         * app's groups claim to the ID token only when the groups scope is asked for, so it is added only in that case.
         * Not a bean getter, so it is never persisted.
         */
        public String loginScope() {
            boolean orgAuthorizationServer = authorisationServerId == null || authorisationServerId.isEmpty();
            return groupsFromIdToken && orgAuthorizationServer ? "openid%20email%20profile%20groups" : "openid%20email%20profile";
        }
    }

    @BsonDiscriminator
    public static class StiggConfig extends Config {
        private String clientKey;
        private String serverKey;
        private String signingKey;
        private String saasFreePlanId;
        private String onPremFreePlanId;

        private String activeEndpointsLabel;

        private String testRunsLabel;

        private String customTestsLabel;

        private String activeAccountsLabel;
        private String aiAssetsLabel;
        private String mcpAssetsLabel;
        private String endpointAssetsLabel;
        private String endpointShieldDevicesLabel;
        private String browserExtensionDevicesLabel;
        private String claudeComplianceUsersLabel;
        private String claudeInferenceHookUsersLabel;

        public static final String CONFIG_ID = ConfigType.STIGG.name() + CONFIG_SALT;

        public StiggConfig() {
            this.configType = ConfigType.STIGG;
            this.id = CONFIG_ID;
        }

        public String getClientKey() {
            return clientKey;
        }

        public void setClientKey(String clientKey) {
            this.clientKey = clientKey;
        }

        public String getServerKey() {
            return serverKey;
        }

        public void setServerKey(String serverKey) {
            this.serverKey = serverKey;
        }

        public String getSigningKey() {
            return signingKey;
        }

        public void setSigningKey(String signingKey) {
            this.signingKey = signingKey;
        }

        public String getSaasFreePlanId() {
            return saasFreePlanId;
        }

        public void setSaasFreePlanId(String saasFreePlanId) {
            this.saasFreePlanId = saasFreePlanId;
        }

        public String getOnPremFreePlanId() {
            return onPremFreePlanId;
        }

        public void setOnPremFreePlanId(String onPremFreePlanId) {
            this.onPremFreePlanId = onPremFreePlanId;
        }

        public String getActiveEndpointsLabel() {
            return activeEndpointsLabel;
        }

        public void setActiveEndpointsLabel(String activeEndpointsLabel) {
            this.activeEndpointsLabel = activeEndpointsLabel;
        }

        public String getTestRunsLabel() {
            return testRunsLabel;
        }

        public void setTestRunsLabel(String testRunsLabel) {
            this.testRunsLabel = testRunsLabel;
        }

        public String getCustomTestsLabel() {
            return customTestsLabel;
        }

        public void setCustomTestsLabel(String customTestsLabel) {
            this.customTestsLabel = customTestsLabel;
        }

        public String getActiveAccountsLabel() {
            return activeAccountsLabel;
        }

        public void setActiveAccountsLabel(String activeAccountsLabel) {
            this.activeAccountsLabel = activeAccountsLabel;
        }

        public String getAiAssetsLabel() {
            return aiAssetsLabel;
        }

        public void setAiAssetsLabel(String aiAssetsLabel) {
            this.aiAssetsLabel = aiAssetsLabel;
        }

        public String getMcpAssetsLabel() {
            return mcpAssetsLabel;
        }

        public void setMcpAssetsLabel(String mcpAssetsLabel) {
            this.mcpAssetsLabel = mcpAssetsLabel;
        }

        public String getEndpointAssetsLabel() {
            return endpointAssetsLabel;
        }

        public void setEndpointAssetsLabel(String endpointAssetsLabel) {
            this.endpointAssetsLabel = endpointAssetsLabel;
        }

        public String getEndpointShieldDevicesLabel() {
            return endpointShieldDevicesLabel;
        }

        public void setEndpointShieldDevicesLabel(String endpointShieldDevicesLabel) {
            this.endpointShieldDevicesLabel = endpointShieldDevicesLabel;
        }

        public String getBrowserExtensionDevicesLabel() {
            return browserExtensionDevicesLabel;
        }

        public void setBrowserExtensionDevicesLabel(String browserExtensionDevicesLabel) {
            this.browserExtensionDevicesLabel = browserExtensionDevicesLabel;
        }

        public String getClaudeComplianceUsersLabel() {
            return claudeComplianceUsersLabel;
        }

        public void setClaudeComplianceUsersLabel(String claudeComplianceUsersLabel) {
            this.claudeComplianceUsersLabel = claudeComplianceUsersLabel;
        }

        public String getClaudeInferenceHookUsersLabel() {
            return claudeInferenceHookUsersLabel;
        }

        public void setClaudeInferenceHookUsersLabel(String claudeInferenceHookUsersLabel) {
            this.claudeInferenceHookUsersLabel = claudeInferenceHookUsersLabel;
        }
    }
    @BsonDiscriminator
    public static class AzureConfig extends Config{
        
        private String x509Certificate ;
        private String azureEntityId ;
        private String loginUrl ;
        private String acsUrl ;
        private String applicationIdentifier;

        public static final String CONFIG_ID = ConfigType.AZURE.name() + CONFIG_SALT;

        public AzureConfig() {
            this.configType = ConfigType.AZURE;
            this.id = CONFIG_ID;
        }

        public String getX509Certificate() {
            return x509Certificate;
        }

        public void setX509Certificate(String x509Certificate) {
            this.x509Certificate = x509Certificate;
        }

        public String getAzureEntityId() {
            return azureEntityId;
        }

        public void setAzureEntityId(String azureEntityId) {
            this.azureEntityId = azureEntityId;
        }

        public String getLoginUrl() {
            return loginUrl;
        }

        public void setLoginUrl(String loginUrl) {
            this.loginUrl = loginUrl;
        }

        public String getAcsUrl() {
            return acsUrl;
        }

        public void setAcsUrl(String acsUrl) {
            this.acsUrl = acsUrl;
        }

        public String getApplicationIdentifier() {
            return applicationIdentifier;
        }

        public void setApplicationIdentifier(String applicationIdentifier) {
            this.applicationIdentifier = applicationIdentifier;
        }
    }

    @BsonDiscriminator
    public static class MixpanelConfig extends Config {
        private String projectToken;

        public static final String CONFIG_ID = ConfigType.MIXPANEL.name() + CONFIG_SALT;

        public MixpanelConfig() {
            this.configType = ConfigType.MIXPANEL;
            this.id = CONFIG_ID;
        }

        public MixpanelConfig(String projectToken) {
            this.configType = ConfigType.MIXPANEL;
            this.id = configType.name();
            this.projectToken = projectToken;
        }

        public String getProjectToken() {
            return projectToken;
        }

        public void setProjectToken(String projectToken) {
            this.projectToken = projectToken;
        }
    }


    @BsonDiscriminator
    public static class SlackAlertConfig extends Config {
        private String slackWebhookUrl;

        public static final String CONFIG_ID = ConfigType.SLACK_ALERT.name() + CONFIG_SALT;

        public SlackAlertConfig() {
            this.configType = ConfigType.SLACK_ALERT;
            this.id = CONFIG_ID;
        }

        public SlackAlertConfig(String slackWebhookUrl) {
            this.configType = ConfigType.SLACK_ALERT;
            this.id = configType.name();
            this.slackWebhookUrl = slackWebhookUrl;
        }

        public String getSlackWebhookUrl() {
            return slackWebhookUrl;
        }

        public void setSlackWebhookUrl(String slackWebhookUrl) {
            this.slackWebhookUrl = slackWebhookUrl;
        }
    }

    @BsonDiscriminator
    public static class SlackAlertUsageConfig extends Config {
        private String slackWebhookUrl;

        public static final String CONFIG_ID = ConfigType.SLACK_ALERT_USAGE.name() + CONFIG_SALT;

        public SlackAlertUsageConfig() {
            this.configType = ConfigType.SLACK_ALERT_USAGE;
            this.id = CONFIG_ID;
        }

        public String getSlackWebhookUrl() {
            return slackWebhookUrl;
        }

        public void setSlackWebhookUrl(String slackWebhookUrl) {
            this.slackWebhookUrl = slackWebhookUrl;
        }
    }

    @BsonDiscriminator
    public static class SlackAlertInternalConfig extends Config {
        private String slackWebhookUrl;
        private String dastSlackWebhookUrl;

        public static final String CONFIG_ID = ConfigType.SLACK_ALERT_INTERNAL.name() + CONFIG_SALT;

        public SlackAlertInternalConfig() {
            this.configType = ConfigType.SLACK_ALERT_INTERNAL;
            this.id = CONFIG_ID;
        }

        public String getSlackWebhookUrl() {
            return slackWebhookUrl;
        }

        public void setSlackWebhookUrl(String slackWebhookUrl) {
            this.slackWebhookUrl = slackWebhookUrl;
        }

        public String getDastSlackWebhookUrl() {
            return dastSlackWebhookUrl;
        }

        public void setDastSlackWebhookUrl(String dastSlackWebhookUrl) {
            this.dastSlackWebhookUrl = dastSlackWebhookUrl;
        }
    }

    @BsonDiscriminator
    public static class HybridSaasConfig extends Config {
        String privateKey;
        String publicKey;

        public HybridSaasConfig() {
            this.configType = ConfigType.HYBRID_SAAS;
            this.id = configType.name();
        }

        public HybridSaasConfig(String privateKey, String publicKey) {
            this.configType = ConfigType.HYBRID_SAAS;
            this.id = configType.name();
            this.privateKey = privateKey;
            this.publicKey = publicKey;
        }

        public String getPrivateKey() {
            return privateKey;
        }

        public void setPrivateKey(String privateKey) {
            this.privateKey = privateKey;
        }

        public String getPublicKey() {
            return publicKey;
        }

        public void setPublicKey(String publicKey) {
            this.publicKey = publicKey;
        }
    }

    @BsonDiscriminator
    public static class CloudflareWafConfig extends Config {
        public static final String API_KEY = "apiKey";
        private String apiKey;
        public static final String EMAIL = "email";
        private String email;
        public static final String INTEGRATION_TYPE = "integrationType";
        private String integrationType;
        public static final String ACCOUNT_OR_ZONE_ID = "accountOrZoneId";
        private String accountOrZoneId;
        public static final String ACCOUNT_ID = "accountId";
        private int accountId;
        private List<String> severityLevels;
        public static final String SEVERITY_LEVELS = "severityLevels";
        private List<String> threatPolicies;
        public static final String THREAT_POLICIES = "threatPolicies";

        public static final String LIST_IDS = "listIds";
        private List<String> listIds;
        public static final String RULE_ID = "ruleId";
        private String ruleId;
        public static final String ZONE_ID = "zoneId";
        private String zoneId;

        public static final String _CONFIG_ID = "configId";
        public static final String CONFIG_ID = ConfigType.CLOUDFLARE_WAF.name();

        public CloudflareWafConfig() {
            this.configType = ConfigType.CLOUDFLARE_WAF;
            this.id = CONFIG_ID;
        }

        public CloudflareWafConfig(String apiKey, String email, String integrationType, String accountOrZoneId, int accountId,List<String> severityLevels) {
            this.apiKey = apiKey;
            this.email = email;
            this.integrationType = integrationType;
            this.accountOrZoneId = accountOrZoneId;
            this.accountId = accountId;
            this.id = accountId + "_" + CONFIG_ID;
            this.severityLevels = severityLevels;
            this.threatPolicies = new ArrayList<>();
        }

        public CloudflareWafConfig(String apiKey, String email, String integrationType, String accountOrZoneId, int accountId, List<String> severityLevels, List<String> threatPolicies) {
            this.apiKey = apiKey;
            this.email = email;
            this.integrationType = integrationType;
            this.accountOrZoneId = accountOrZoneId;
            this.accountId = accountId;
            this.id = accountId + "_" + CONFIG_ID;
            this.severityLevels = severityLevels;
            this.threatPolicies = threatPolicies != null ? threatPolicies : new ArrayList<>();
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }

        public String getIntegrationType() {
            return integrationType;
        }

        public void setIntegrationType(String integrationType) {
            this.integrationType = integrationType;
        }

        public String getAccountOrZoneId() {
            return accountOrZoneId;
        }

        public void setAccountOrZoneId(String accountOrZoneId) {
            this.accountOrZoneId = accountOrZoneId;
        }

        public int getAccountId() {
            return accountId;
        }

        public void setAccountId(int accountId) {
            this.accountId = accountId;
        }

        public static String getConfigId() {
            return CONFIG_ID;
        }

        public List<String> getSeverityLevels() {
            return severityLevels;
        }

        public void setSeverityLevels(List<String> severityLevels) {
            this.severityLevels = severityLevels;
        }

        public List<String> getListIds() {
            return listIds;
        }

        public void setListIds(List<String> listIds) {
            this.listIds = listIds;
        }

        public String getRuleId() {
            return ruleId;
        }

        public void setRuleId(String ruleId) {
            this.ruleId = ruleId;
        }

        public String getZoneId() {
            return zoneId;
        }

        public void setZoneId(String zoneId) {
            this.zoneId = zoneId;
        }

        public List<String> getThreatPolicies() {
            return threatPolicies;
        }

        public void setThreatPolicies(List<String> threatPolicies) {
            this.threatPolicies = threatPolicies;
        }
    }

    @BsonDiscriminator
    public static class AwsWafConfig extends Config {
        private String awsAccessKey;
        private String awsSecretKey;
        private String region;
        private String ruleSetId;
        private String ruleSetName;
        private int accountId;
        private List<String> severityLevels;
        private List<String> threatPolicies;

        public static final String CONFIG_ID = ConfigType.AWS_WAF.name();
        public static final String THREAT_POLICIES = "threatPolicies";

        public AwsWafConfig() {
            this.configType = ConfigType.AWS_WAF;
            this.id = CONFIG_ID;
        }

        public AwsWafConfig(String awsAccessKey, String awsSecretKey, String region, String ruleSetId,
                String ruleSetName, int accountId,List<String> severityLevels) {
            this.awsAccessKey = awsAccessKey;
            this.awsSecretKey = awsSecretKey;
            this.region = region;
            this.ruleSetId = ruleSetId;
            this.ruleSetName = ruleSetName;
            this.accountId = accountId;
            this.id = accountId + "_" + CONFIG_ID;
            this.severityLevels = severityLevels;
            this.threatPolicies = new ArrayList<>();
        }

        public AwsWafConfig(String awsAccessKey, String awsSecretKey, String region, String ruleSetId,
                String ruleSetName, int accountId, List<String> severityLevels, List<String> threatPolicies) {
            this.awsAccessKey = awsAccessKey;
            this.awsSecretKey = awsSecretKey;
            this.region = region;
            this.ruleSetId = ruleSetId;
            this.ruleSetName = ruleSetName;
            this.accountId = accountId;
            this.id = accountId + "_" + CONFIG_ID;
            this.severityLevels = severityLevels;
            this.threatPolicies = threatPolicies != null ? threatPolicies : new ArrayList<>();
        }

        public String getAwsAccessKey() {
            return awsAccessKey;
        }

        public void setAwsAccessKey(String awsAccessKey) {
            this.awsAccessKey = awsAccessKey;
        }

        public String getAwsSecretKey() {
            return awsSecretKey;
        }

        public void setAwsSecretKey(String awsSecretKey) {
            this.awsSecretKey = awsSecretKey;
        }

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region;
        }

        public String getRuleSetId() {
            return ruleSetId;
        }

        public void setRuleSetId(String ruleSetId) {
            this.ruleSetId = ruleSetId;
        }

        public String getRuleSetName() {
            return ruleSetName;
        }

        public void setRuleSetName(String ruleSetName) {
            this.ruleSetName = ruleSetName;
        }

        public static String getConfigId() {
            return CONFIG_ID;
        }

        public int getAccountId() {
            return accountId;
        }

        public void setAccountId(int accountId) {
            this.accountId = accountId;
        }

        public List<String> getSeverityLevels() {
            return severityLevels;
        }

        public void setSeverityLevels(List<String> severityLevels) {
            this.severityLevels = severityLevels;
        }

        public List<String> getThreatPolicies() {
            return threatPolicies;
        }

        public void setThreatPolicies(List<String> threatPolicies) {
            this.threatPolicies = threatPolicies;
        }

    }

    @BsonDiscriminator
    public static class SplunkSiemConfig extends Config {
        private String splunkUrl;
        private String splunkToken;

        public static final String CONFIG_ID = ConfigType.SPLUNK_SIEM.name();

        public SplunkSiemConfig() {
            this.configType = ConfigType.SPLUNK_SIEM;
            this.id = CONFIG_ID;
        }

        public SplunkSiemConfig(String splunkUrl, String splunkToken, int accountId) {
            this.splunkUrl = splunkUrl;
            this.splunkToken = splunkToken;
            this.id = accountId + "_" + CONFIG_ID;
        }

        public String getSplunkUrl() {
            return splunkUrl;
        }

        public void setSplunkUrl(String splunkUrl) {
            this.splunkUrl = splunkUrl;
        }

        public String getSplunkToken() {
            return splunkToken;
        }

        public void setSplunkToken(String splunkToken) {
            this.splunkToken = splunkToken;
        }
       
    }

    @Getter
    @Setter
    @BsonDiscriminator
    public static class AktoHostUrlConfig extends Config {

        public static final String HOST_URL = "hostUrl";
        public static final String LAST_SYNCED_AT = "lastSyncedAt";

        private String hostUrl;
        private int lastSyncedAt;

        public AktoHostUrlConfig() {
            this.configType = ConfigType.AKTO_DASHBOARD_HOST_URL;
            this.id = ConfigType.AKTO_DASHBOARD_HOST_URL.name();
        }
    }

    @Getter
    @Setter
    @BsonDiscriminator
    public static class RSAKeyPairConfig extends Config {

        public static final String PRIVATE_KEY = "privateKey";
        public static final String PUBLIC_KEY = "publicKey";
        public static final String CREATED_AT = "createdAt";

        private String privateKey;
        private String publicKey;
        private int createdAt;

        public RSAKeyPairConfig() {
            this.configType = ConfigType.RSA_KP;
            this.id = ConfigType.RSA_KP.name() + CONFIG_SALT;
        }

        public RSAKeyPairConfig(String privateKey, String publicKey) {
            this.configType = ConfigType.RSA_KP;
            this.id = ConfigType.RSA_KP.name() + CONFIG_SALT;
            this.privateKey = privateKey;
            this.publicKey = publicKey;
        }

        public RSAKeyPairConfig(String privateKey, String publicKey, int createdAt) {
            this.configType = ConfigType.RSA_KP;
            this.id = ConfigType.RSA_KP.name() + CONFIG_SALT;
            this.privateKey = privateKey;
            this.publicKey = publicKey;
            this.createdAt = createdAt;
        }
    }

    public static boolean isConfigSSOType(ConfigType configType){
        if(configType == null){
            return false;
        }
        return ssoConfigTypes.contains(configType);
    }

    public static OktaConfig getOktaConfig(int accountId) {
        String id =  OktaConfig.getOktaId(accountId);
        OktaConfig config = (OktaConfig) ConfigsDao.instance.findOne(
                Filters.and(
                    Filters.eq("_id", id),
                    Filters.eq(OktaConfig.ACCOUNT_ID, accountId)
                )
        );
        return config;
    }

    public static OktaConfig getOktaConfig(String userEmail){
        if (userEmail == null || userEmail.trim().isEmpty()) {
            return null;
        }
        String[] companyKeyArr = userEmail.split("@");
        if(companyKeyArr == null || companyKeyArr.length < 2){
            return null;
        }

        String domain = companyKeyArr[1];
        OktaConfig config = (OktaConfig) ConfigsDao.instance.findOne(
                Filters.or(
                    Filters.eq(OktaConfig.ORGANIZATION_DOMAIN, domain),
                    Filters.eq(OktaConfig.ADDITIONAL_ORGANIZATION_DOMAINS, domain)
                )
        );
        return config;
    }

    @Getter
    @Setter
    @BsonDiscriminator
    public static class McpRegistryConfig extends Config {

        public static final String REGISTRIES = "registries";
        public static final String CONFIG_ID = ConfigType.MCP_REGISTRY.name();

        private List<McpRegistry> registries;

        public McpRegistryConfig() {
            this.configType = ConfigType.MCP_REGISTRY;
            this.id = CONFIG_ID;
        }

        public McpRegistryConfig(List<McpRegistry> registries, int accountId) {
            this.registries = registries;
            this.id = accountId + "_" + CONFIG_ID;
            this.configType = ConfigType.MCP_REGISTRY;
        }

        @Getter
        @Setter
        public static class McpRegistry {
            public static final String ID = "id";
            public static final String NAME = "name";
            public static final String URL = "url";
            public static final String IS_DEFAULT = "isDefault";

            private String id;
            private String name;
            private String url;
            private boolean isDefault;

            public McpRegistry() {}

            public McpRegistry(String id, String name, String url, boolean isDefault) {
                this.id = id;
                this.name = name;
                this.url = url;
                this.isDefault = isDefault;
            }
        }
    }

    @Getter
    @Setter
    @BsonDiscriminator
    public static class AbuseIPDBConfig extends Config {

        public static final String API_KEY = "apiKey";
        public static final String CONFIG_ID = ConfigType.ABUSEIPDB.name() + CONFIG_SALT;

        private String apiKey;

        public AbuseIPDBConfig() {
            this.configType = ConfigType.ABUSEIPDB;
            this.id = CONFIG_ID;
        }

        public AbuseIPDBConfig(String apiKey) {
            this.configType = ConfigType.ABUSEIPDB;
            this.id = CONFIG_ID;
            this.apiKey = apiKey;
        }
    }

    @Getter
    @Setter
    @BsonDiscriminator
    public static class BlockAccessWebhookConfig extends Config {

        String webhook_url;
        String slack_alert_type;
        String slack_app_name;

        public BlockAccessWebhookConfig() {
            this.configType = ConfigType.BLOCK_ACCESS_WEBHOOK;
            this.id = configType.name();
        }

        public BlockAccessWebhookConfig(String webhook_url, String slack_alert_type, String slack_app_name) {
            this.configType = ConfigType.BLOCK_ACCESS_WEBHOOK;
            this.id = configType.name();
            this.webhook_url = webhook_url;
            this.slack_alert_type = slack_alert_type;
            this.slack_app_name = slack_app_name;
        }

    }

    /**
     * When each product's weekly report email is sent, keyed by report category (e.g. AGENTIC): ISO day of week
     * (1 = Monday) and hour (0-23), in each account's timezone. A category missing here uses the time in code.
     * Lets Akto move the send time without a release.
     */
    @Getter
    @Setter
    @BsonDiscriminator
    public static class WeeklyReportConfig extends Config {
        public static final String CONFIG_ID = ConfigType.WEEKLY_REPORT.name();

        private Map<String, Integer> dayOfWeek = new HashMap<>();
        private Map<String, Integer> hour = new HashMap<>();

        // Absent fields retain the pre-rollout behaviour. The email switch never controls manual downloads.
        private boolean enabled = true;
        private boolean whitelistEnabled;
        // Older documents use the single login. An explicit list takes precedence, even when empty.
        private String whitelistedEmail;
        private List<String> whitelistedEmails;
        private int testDayOfWeek = 5;
        private String testTimezone = "Asia/Kolkata";
        private Map<String, Integer> testHour = new HashMap<>();

        public WeeklyReportConfig() {
            this.configType = ConfigType.WEEKLY_REPORT;
            this.id = CONFIG_ID;
        }

        public Map<String, Integer> getDayOfWeek() { return dayOfWeek; }
        public void setDayOfWeek(Map<String, Integer> dayOfWeek) { this.dayOfWeek = dayOfWeek; }
        public Map<String, Integer> getHour() { return hour; }
        public void setHour(Map<String, Integer> hour) { this.hour = hour; }
    }

    /**
     * The Slack incoming webhook that gets a message for every weekly report run: the account, who got it,
     * and any failure. No document, or no URL, means no messages.
     */
    @BsonDiscriminator
    public static class SlackAlertWeeklyReportConfig extends Config {
        public static final String CONFIG_ID = ConfigType.SLACK_ALERT_WEEKLY_REPORT.name();

        private String slackWebhookUrl;

        public SlackAlertWeeklyReportConfig() {
            this.configType = ConfigType.SLACK_ALERT_WEEKLY_REPORT;
            this.id = CONFIG_ID;
        }

        public String getSlackWebhookUrl() { return slackWebhookUrl; }
        public void setSlackWebhookUrl(String slackWebhookUrl) { this.slackWebhookUrl = slackWebhookUrl; }
    }

    @Getter
    @Setter
    @BsonDiscriminator
    public static class OneLoginOidcConfig extends Config {

        public static final String CONFIG_ID = ConfigType.ONELOGIN_OIDC.name() + CONFIG_SALT;
        public static final String ORGANIZATION_DOMAIN = "organizationDomain";

        private int accountId;
        private String clientId;
        private String clientSecret;
        // e.g. https://acme.onelogin.com/oidc/2, endpoints come from its discovery document
        private String issuerUrl;
        private String redirectUri;
        private String organizationDomain;
        // Same field names as SAMLConfig, so both are saved with the same group -> role mapping update
        // OneLogin group (as sent in the groups claim) -> Akto role name (standard or custom)
        private Map<String, String> groupRoleMapping;
        // Opt-in: users in none of the mapped groups get no access at login, instead of keeping their current role
        private boolean removeAccessWithoutGroup;

        public OneLoginOidcConfig() {
            this.configType = ConfigType.ONELOGIN_OIDC;
        }

        public OneLoginOidcConfig(int accountId) {
            this();
            this.accountId = accountId;
            this.id = getConfigId(accountId);
        }

        public static String getConfigId(int accountId) {
            return CONFIG_ID + "_" + accountId;
        }

        public static OneLoginOidcConfig findByAccountId(int accountId) {
            return (OneLoginOidcConfig) ConfigsDao.instance.findOne(Filters.eq("_id", getConfigId(accountId)));
        }

        public static OneLoginOidcConfig findByEmail(String userEmail) {
            if (userEmail == null || !userEmail.contains("@")) {
                return null;
            }
            String domain = userEmail.substring(userEmail.indexOf('@') + 1).toLowerCase();
            return (OneLoginOidcConfig) ConfigsDao.instance.findOne(Filters.and(
                    Filters.eq("configType", ConfigType.ONELOGIN_OIDC.name()),
                    Filters.eq(ORGANIZATION_DOMAIN, domain)
            ));
        }
    }
}
