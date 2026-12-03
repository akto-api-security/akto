package com.akto.action.user;

import java.util.Map;

import org.apache.commons.lang3.StringUtils;

import com.akto.action.UserAction;
import com.akto.audit_logs_util.Audit;
import com.akto.dao.ConfigsDao;
import com.akto.dao.context.Context;
import com.akto.dto.Config.ConfigType;
import com.akto.dto.Config.OneLoginOidcConfig;
import com.akto.dto.audit_logs.Operation;
import com.akto.dto.audit_logs.Resource;
import com.akto.util.Constants;
import com.akto.utils.SsoRoleMapping;
import com.akto.utils.sso.OneLoginOidc;
import com.akto.utils.sso.SsoUtils;
import com.mongodb.client.model.Filters;

public class OneLoginOidcSsoAction extends UserAction {

    private String clientId;
    private String clientSecret;
    private String issuerUrl;
    private String redirectUri;
    private Map<String, String> groupRoleMapping;
    // null (e.g. from an older page) keeps the saved value
    private Boolean removeAccessWithoutGroup;

    public String addOneLoginOidcSso() {
        if (SsoUtils.isAnySsoActive()) {
            addActionError("A SSO Integration already exists.");
            return ERROR.toUpperCase();
        }
        if (StringUtils.isAnyBlank(clientId, clientSecret, issuerUrl, redirectUri)) {
            addActionError("Enter the issuer URL, client ID and client secret.");
            return ERROR.toUpperCase();
        }
        String issuer = issuerUrl.trim();
        if (!issuer.startsWith("https://")) {
            addActionError("The issuer URL must start with https://");
            return ERROR.toUpperCase();
        }
        try {
            OneLoginOidc.discover(issuer);
        } catch (Exception e) {
            addActionError("Couldn't read the OpenID configuration at " + issuer + ". Check the issuer URL.");
            return ERROR.toUpperCase();
        }

        int accountId = Context.accountId.get();
        OneLoginOidcConfig config = new OneLoginOidcConfig(accountId);
        config.setClientId(clientId.trim());
        config.setClientSecret(clientSecret.trim());
        config.setIssuerUrl(issuer);
        config.setRedirectUri(redirectUri);
        config.setOrganizationDomain(getSUser().getLogin().split("@")[1].toLowerCase());
        ConfigsDao.instance.insertOne(config);
        return SUCCESS.toUpperCase();
    }

    public String deleteOneLoginOidcSso() {
        int accountId = Context.accountId.get();
        if (ConfigsDao.instance.deleteAll(Filters.eq(Constants.ID, OneLoginOidcConfig.getConfigId(accountId))).getDeletedCount() > 0) {
            SsoUtils.logoutUsersOfRemovedSso(accountId, ConfigType.ONELOGIN_OIDC);
        }
        return SUCCESS.toUpperCase();
    }

    // audit: the group mapping before this request and what was asked for
    public String auditOneLoginOidcMapping() {
        OneLoginOidcConfig existing = OneLoginOidcConfig.findByAccountId(Context.accountId.get());
        String before = existing == null ? "none" : existing.getGroupRoleMapping() + " removeAccessWithoutGroup=" + existing.isRemoveAccessWithoutGroup();
        return "before=" + before + " requested=" + groupRoleMapping + " removeAccessWithoutGroup=" + removeAccessWithoutGroup;
    }

    @Audit(description = "User changed the OneLogin group to role mapping", resource = Resource.SSO_CONFIG, operation = Operation.UPDATE, metadataGenerators = {"auditOneLoginOidcMapping"})
    public String saveOneLoginOidcGroupRoleMapping() {
        String error = SsoRoleMapping.validateGroupRoleMapping(groupRoleMapping, removeAccessWithoutGroup);
        if (error != null) {
            addActionError(error);
            return ERROR.toUpperCase();
        }
        int accountId = Context.accountId.get();
        if (OneLoginOidcConfig.findByAccountId(accountId) == null) {
            addActionError("Set up OneLogin SSO first, then map groups to roles.");
            return ERROR.toUpperCase();
        }
        ConfigsDao.instance.updateOne(
            Filters.eq(Constants.ID, OneLoginOidcConfig.getConfigId(accountId)),
            SsoRoleMapping.groupRoleMappingUpdate(groupRoleMapping, removeAccessWithoutGroup)
        );
        return SUCCESS.toUpperCase();
    }

    @Override
    public String execute() {
        OneLoginOidcConfig config = OneLoginOidcConfig.findByAccountId(Context.accountId.get());
        if (config == null) {
            if (SsoUtils.isAnySsoActive()) {
                addActionError("A different SSO Integration already exists.");
                return ERROR.toUpperCase();
            }
            return SUCCESS.toUpperCase();
        }
        // the client secret is never sent back to the dashboard
        this.clientId = config.getClientId();
        this.issuerUrl = config.getIssuerUrl();
        this.redirectUri = config.getRedirectUri();
        this.groupRoleMapping = config.getGroupRoleMapping();
        this.removeAccessWithoutGroup = config.isRemoveAccessWithoutGroup();
        return SUCCESS.toUpperCase();
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public void setClientSecret(String clientSecret) {
        this.clientSecret = clientSecret;
    }

    public String getIssuerUrl() {
        return issuerUrl;
    }

    public void setIssuerUrl(String issuerUrl) {
        this.issuerUrl = issuerUrl;
    }

    public String getRedirectUri() {
        return redirectUri;
    }

    public void setRedirectUri(String redirectUri) {
        this.redirectUri = redirectUri;
    }

    public Map<String, String> getGroupRoleMapping() {
        return groupRoleMapping;
    }

    public void setGroupRoleMapping(Map<String, String> groupRoleMapping) {
        this.groupRoleMapping = groupRoleMapping;
    }

    public Boolean getRemoveAccessWithoutGroup() {
        return removeAccessWithoutGroup;
    }

    public void setRemoveAccessWithoutGroup(Boolean removeAccessWithoutGroup) {
        this.removeAccessWithoutGroup = removeAccessWithoutGroup;
    }
}
