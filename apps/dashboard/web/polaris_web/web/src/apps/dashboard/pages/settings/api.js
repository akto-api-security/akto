import request from "@/util/request"
import { ALL_STORED_LOG_KEYS } from "./health_logs/logKeysConstants"

const settingRequests = {
    inviteUsers(apiSpec) {
        return request({
            url: '/api/inviteUsers',
            method: 'post',
            data: {
                inviteeName: apiSpec.inviteeName,
                inviteeEmail: apiSpec.inviteeEmail,
                websiteHostName: apiSpec.websiteHostName,
                scopeRoleMapping: apiSpec.scopeRoleMapping
            }
        })
    },
    getTeamData() {
        return request({
            url: '/api/getTeamData',
            method: 'post',
            data: {}
        })
    },
    removeUser(email) {
        return request({
            url: '/api/removeUser',
            method: 'post',
            data: {
                email: email
            }
        })
    },
    makeAdmin(email, roleVal, productScopes) {
        return request({
            url: '/api/makeAdmin',
            method: 'post',
            data: {
                email: email,
                userRole: roleVal,
                productScopes: productScopes || ["API"]
            }
        })
    },

    updateUserScopeRoleMapping(email, scopeRoleMapping, accessExpiresAt) {
        return request({
            url: '/api/updateUserScopeRoleMapping',
            method: 'post',
            data: {
                email: email,
                scopeRoleMapping: scopeRoleMapping,
                accessExpiresAt: accessExpiresAt
            }
        })
    },


    fetchApiTokens() {
        return request({
            url: '/api/fetchApiTokens',
            method: 'post',
            data: {}
        })
    },
    addApiToken(tokenUtility) {
        return request({
            url: '/api/addApiToken',
            method: 'post',
            data: {tokenUtility}
        })
    },
    deleteApiToken(apiTokenId) {
        return request({
            url: '/api/deleteApiToken',
            method: 'post',
            data: {apiTokenId}
        })
    },


    fetchPostmanWorkspaces(api_key) {
        return request({
            url: '/api/fetchPostmanWorkspaces',
            method: 'post',
            data: {api_key}
        })
    },
    addOrUpdatePostmanCred(api_key, workspace_id) {
        return request({
            url: '/api/addOrUpdatePostmanCred',
            method: 'post',
            data: {api_key,workspace_id}
        })
    },
    getPostmanCredentials() {
        return request({
            url: '/api/getPostmanCredential',
            method: 'post',
            data: {}
        })
    },
    

    fetchAktoGptConfig(apiCollectionId){
        return request({
            url: '/api/fetchAktoGptConfig',
            method: 'post',
            data: {
                "apiCollectionId": apiCollectionId
            }
        })
    },
    saveAktoGptConfig(aktoConfigList){
        return request({
            url: '/api/saveAktoGptConfig',
            method: 'post',
            data: {
                "currentState": aktoConfigList
            }
        })
    },
    fetchAllowedLogGroups() {
        return request({
            url: '/api/fetchAllowedLogGroups',
            method: 'post',
            data: {},
            // non-admins get a 403 here; the nav just hides the Logs tab, so no error toast
            suppress403Toast: true
        })
    },
    fetchLogsFromDb(startTime, endTime, logDb, logKeys) {
        const sendKeys = Array.isArray(logKeys) && logKeys.length > 0 && logKeys.length < ALL_STORED_LOG_KEYS.length
        return request({
            url: '/api/fetchLogsFromDb',
            method: 'post',
            data: {
                startTime,
                endTime,
                logDb,
                ...(sendKeys ? { logKeys } : {}),
            }
        })
    },
    fetchAdminSettings() {
        return request({
            url: '/api/fetchAdminSettings',
            method: 'post',
            data: {}
        })
    },
    fetchUserLastLoginTs() {
        return request({
            url: '/api/fetchUserLastLoginTs',
            method: 'post',
            data: {}
        })
    },
    fetchAccountConfig() {
        return request({
            url: '/api/fetchAccountConfig',
            method: 'post',
            data: {}
        })
    },
    fetchTrafficMetricsDesciptions() {
        return request({
            url: '/api/fetchTrafficMetricsDesciptions',
            method: 'post',
            data: {}
        })
    },
    fetchAllMetricsDesciptions() {
        return request({
            url: '/api/allMetricsDescription',
            method: 'post',
            data: {}
        })
    },
    fetchTrafficMetrics(groupBy, startTimestamp, endTimestamp, names, host) {
        return request({
            url: '/api/fetchTrafficMetrics',
            method: 'post',
            data: {groupBy, startTimestamp, endTimestamp, names, host}
        })
    },
    fetchMetrics(startTimestamp, endTimestamp, metricIdPrefix, instanceId) {
        const data = {startTime:startTimestamp, endTime:endTimestamp}
        if (metricIdPrefix) data.metricIdPrefix = metricIdPrefix
        if (instanceId) data.instanceId = instanceId
        return request({
            url: '/api/metrics',
            method: 'post',
            data
        })
    },
    fetchMetricsByModule(startTimestamp, endTimestamp, moduleType, instanceId) {
        const data = {
            startTime: startTimestamp,
            endTime: endTimestamp,
            moduleType: moduleType
        }
        if (instanceId) data.instanceId = instanceId
        return request({
            url: '/api/metrics',
            method: 'post',
            data
        })
    },

    addCustomWebhook(webhookName, url, queryParams, method, headerString, body, frequencyInSeconds, selectedWebhookOptions, newEndpointCollections, newSensitiveEndpointCollections, batchSize, webhookType, sendInstantly, sensitiveDataAlertRules) {
        return request({
            url: '/api/addCustomWebhook',
            method: 'post',
            data: {
                webhookName, url, queryParams, method, headerString, body, frequencyInSeconds, selectedWebhookOptions, newEndpointCollections, newSensitiveEndpointCollections, batchSize, webhookType, sendInstantly, sensitiveDataAlertRules
            }
        })
    },
    updateCustomWebhook(id, webhookName, url, queryParams, method, headerString, body, frequencyInSeconds, selectedWebhookOptions, newEndpointCollections, newSensitiveEndpointCollections, batchSize, sendInstantly, sensitiveDataAlertRules) {
        return request({
            url: '/api/updateCustomWebhook',
            method: 'post',
            data: {
                id, webhookName, url, queryParams, method, headerString, body, frequencyInSeconds, selectedWebhookOptions, newEndpointCollections, newSensitiveEndpointCollections, batchSize, sendInstantly, sensitiveDataAlertRules
            }
        })
    },
    fetchCustomWebhooks(customWebhookId) {
        return request({
            url: '/api/fetchCustomWebhooks',
            method: 'post',
            data: {customWebhookId}
        })
    },
    changeStatus(id, activeStatus) {
        return request({
            url: '/api/changeStatus',
            method: 'post',
            data: {id, activeStatus}
        })
    },
    runOnce(id) {
        return request({
            url: '/api/runOnce',
            method: 'post',
            data: {id}
        })
    },
    fetchLatestWebhookResult(id) {
        return request({
            url: '/api/fetchLatestWebhookResult',
            method: 'post',
            data: {id}
        })
    },
    addSlackWebhook(webhookUrl, webhookName) {
        return request({
            url: '/api/addSlackWebhook',
            method: 'post',
            data: {webhookUrl, webhookName}
        })
    },
    deleteSlackWebhook(apiTokenId) {
        return request({
            url: '/api/deleteSlackWebhook',
            method: 'post',
            data: {apiTokenId}
        })
    },
    deleteGithubSso() {
        return request({
            url: '/api/deleteGithubSso',
            method: 'post',
            data: {}
        })
    },

    addGithubSso(githubClientId, githubClientSecret, githubUrl, githubApiUrl) {
        return request({
            url: '/api/addGithubSso',
            method: 'post',
            data: {githubClientId, githubClientSecret, githubUrl, githubApiUrl}
        })
    },

    fetchGithubSso() {
        return request({
            url: '/api/fetchGithubSso',
            method: 'post',
            data: {}
        })
    },

    testJiraIntegration(userEmail, apiToken, baseUrl, projId) {
        return request({
            url: '/api/testIntegration',
            method: 'post',
            data: {userEmail, apiToken, baseUrl, projId}
        })
    },

    fetchJiraIntegration() {
        return request({
            url: '/api/fetchIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchOktaSso() {
        return request({
            url: '/api/fetchOktaSso',
            method: 'post',
            data: {}
        })
    },

    addJiraIntegration(userEmail, apiToken, baseUrl, projId, projectAndIssueMap) {
        return request({
            url: '/api/addIntegration',
            method: 'post',
            data: {userEmail, apiToken, baseUrl, projId, projectAndIssueMap}
        })
    },

    fetchJiraStatusMapping(projId, baseUrl, userEmail, apiToken){
        return request({
            url: '/api/jira/fetchProjectStatuses',
            method: 'post',
            data: {projId, baseUrl, userEmail, apiToken}
        })
    },

    addJiraIntegrationV2(data) {
        return request({
            url: '/api/jira/add',
            method: 'post',
            data: {...data}
        })
    },


    deleteJiraIntegratedProject(projId) {
        return request({
            url: '/api/jira/delete',
            method: 'post',
            data: {projId}
        })
    },

    fetchJiraPriorities() {
        return request({
            url: '/api/jira/fetchPriorities',
            method: 'post',
            data: {}
        })
    },

    // Project-level priority field mapping APIs
    fetchAvailableFieldsForMapping(projectKey) {
        return request({
            url: '/api/jira/fetchAvailableFieldsForMapping',
            method: 'post',
            data: {projectKey}
        })
    },

    fetchFieldValues(projectKey, fieldId) {
        return request({
            url: '/api/jira/fetchFieldValues',
            method: 'post',
            data: {projectKey, fieldId}
        })
    },

    savePriorityFieldMapping(projectKey, priorityFieldMapping) {
        return request({
            url: '/api/jira/savePriorityFieldMapping',
            method: 'post',
            data: {projectKey, priorityFieldMapping}
        })
    },

    fetchPriorityFieldMapping(projectKey) {
        return request({
            url: '/api/jira/fetchPriorityFieldMapping',
            method: 'post',
            data: {projectKey}
        })
    },

    addOktaSso(clientId, clientSecret, authorisationServerId, oktaDomain, redirectUri, managementApiToken) {
        const data = { clientId, clientSecret, authorisationServerId, oktaDomain, redirectUri }
        if (managementApiToken) data.managementApiToken = managementApiToken
        return request({
            url: '/api/addOktaSso',
            method: 'post',
            data
        })
    },

    deleteOktaSso() {
        return request({
            url: '/api/deleteOktaSso',
            method: 'post',
            data: {}
        })
    },

    fetchOktaGroups() {
        return request({
            url: '/api/fetchOktaGroups',
            method: 'post',
            data: {}
        })
    },

    saveOktaGroupRoleMapping(oktaGroupToAktoUserRoleMap, opts = {}) {
        const data = {
            oktaGroupToAktoUserRoleMap,
            syncGroupsToUserTags: opts.syncGroupsToUserTags === true,
            oktaGroupToAktoScopeRoleMap: opts.oktaGroupToAktoScopeRoleMap || {},
        }
        if (Object.prototype.hasOwnProperty.call(opts, 'removeAccessWithoutGroup')) {
            data.removeAccessWithoutGroup = opts.removeAccessWithoutGroup === true
        }
        if (Object.prototype.hasOwnProperty.call(opts, 'groupsFromIdToken')) {
            data.groupsFromIdToken = opts.groupsFromIdToken === true
        }
        if (Object.prototype.hasOwnProperty.call(opts, 'managementApiToken')) {
            const t = opts.managementApiToken
            // Struts cannot distinguish JSON null from omitted String fields; send "" to mean "clear stored token".
            data.managementApiToken = t == null || String(t).trim() === '' ? '' : t
        }
        return request({
            url: '/api/saveOktaGroupRoleMapping',
            method: 'post',
            data
        })
    },

    fetchAzureSso(configType) {
        return request({
            url: '/api/fetchSAMLSso',
            method: 'post',
            data: {configType}
        })
    },

    saveSamlGroupRoleMapping(groupRoleMapping, configType, removeAccessWithoutGroup) {
        return request({
            url: '/api/saveSamlGroupRoleMapping',
            method: 'post',
            data: {groupRoleMapping, configType, removeAccessWithoutGroup}
        })
    },

    addAzureSso(loginUrl, x509Certificate, ssoEntityId, applicationIdentifier, acsUrl, configType) {
        return request({
            url: '/api/addSAMLSso',
            method: 'post',
            data: {loginUrl, x509Certificate, ssoEntityId, applicationIdentifier, acsUrl, configType}
        })
    },

    deleteAzureSso(configType) {
        return request({
            url: '/api/deleteSamlSso',
            method: 'post',
            data: {configType}
        })
    },

    fetchOneLoginOidcSso() {
        return request({
            url: '/api/fetchOneLoginOidcSso',
            method: 'post',
            data: {}
        })
    },

    addOneLoginOidcSso(issuerUrl, clientId, clientSecret, redirectUri) {
        return request({
            url: '/api/addOneLoginOidcSso',
            method: 'post',
            data: {issuerUrl, clientId, clientSecret, redirectUri}
        })
    },

    deleteOneLoginOidcSso() {
        return request({
            url: '/api/deleteOneLoginOidcSso',
            method: 'post',
            data: {}
        })
    },

    saveOneLoginOidcGroupRoleMapping(groupRoleMapping, removeAccessWithoutGroup) {
        return request({
            url: '/api/saveOneLoginOidcGroupRoleMapping',
            method: 'post',
            data: {groupRoleMapping, removeAccessWithoutGroup}
        })
    },

    addGithubAppSecretKey(githubAppSecretKey, githubAppId) {
        return request({
            url: '/api/addGithubAppSecretKey',
            method: 'post',
            data: {githubAppSecretKey, githubAppId}
        })
    },

    deleteGithubAppSettings() {
        return request({
            url: '/api/deleteGithubAppSecretKey',
            method: 'post',
            data: {},
        })
    },

    fetchGithubAppId() {
        return request({
            url: '/api/fetchGithubAppId',
            method: 'post',
            data: {}
        })
    },

    toggleRedactFeature(redactPayload) {
        return request({
            url: '/api/toggleRedactFeature',
            method: 'post',
            data: {
                redactPayload
            }
        })
    },
    toggleNewMergingEnabled(newMergingEnabled) {
        return request({
            url: '/api/toggleNewMergingEnabled',
            method: 'post',
            data: {
                newMergingEnabled
            }
        });
    },
    toggleDoBodyMatch(doBodyMatch) {
        return request({
            url: '/api/toggleDoBodyMatch',
            method: 'post',
            data: {
                doBodyMatch
            }
        });
    },
    updateSetupType(setupType) {
        return request({
            url: '/api/updateSetupType',
            method: 'post',
            data: {
                setupType
            }
        })
    },
    updateTrafficAlertThresholdSeconds(trafficAlertThresholdSeconds) {
        return request({
            url: '/api/updateTrafficAlertThresholdSeconds',
            method: 'post',
            data: {trafficAlertThresholdSeconds}
        })
    },
    toggleTelemetry(enableTelemetry) {
        return request({
            url: '/api/toggleTelemetry',
            method: 'post',
            data: {
                enableTelemetry
            }
        });
    },
    toggleEmptyCollectionCleanup(enableEmptyCollectionCleanup) {
        return request({
            url: '/api/toggleEmptyCollectionCleanup',
            method: 'post',
            data: {
                enableEmptyCollectionCleanup
            }
        });
    },
    addFilterHeaderValueMap(filterHeaderValueMap){
        return request({
            url: '/api/addFilterHeaderValueMap',
            method: 'post',
            data: {
                filterHeaderValueMap
            }
        })
    },

    addApiCollectionNameMapper(regex, newName, headerName) {
        return request ({
            url: '/api/addApiCollectionNameMapper',
            method: 'post',
            data: {
                regex, 
                newName,
                headerName
            }
        })
    },

    deleteApiCollectionNameMapper(regex) {
        return request ({
            url: '/api/deleteApiCollectionNameMapper',
            method: 'post',
            data: {
                regex
            }
        })
    },
    
    configPrivateCidr(privateCidrList){
        return request({
            url: '/api/updatePrivateCidrIps',
            method: 'post',
            data: {privateCidrList}
        })
    },
    configPartnerIps(partnerIpList){
        return request({
            url: '/api/updatePartnerIps',
            method: 'post',
            data: {partnerIpList}
        })
    },
    applyAccessType(){
        return request({
            url: '/api/applyAccessType',
            method: 'post',
            data: {}
        })
    },
    handleRedundantUrls(allowRedundantEndpointsList) {
        return request({
            url: '/api/updateUrlSettings',
            method: 'post',
            data: {
                allowRedundantEndpointsList
            }
        });
    },
    fetchAssignableRoles(){
        return request({
            url: '/api/fetchAssignableRoles',
            method: 'post',
            data: {}
        });
    },
    getRoleHierarchy(){
        return request({
            url: '/api/getRoleHierarchy',
            method: 'post',
            data: {
            }
        });
    },
    updateAccountSettings(accountPermission,modifiedValueForAccount){
        return request({
            url: '/api/modifyAccountSettings',
            method: "post",
            data: {
                accountPermission, modifiedValueForAccount
            }
        })
    },
    updateApisCaseInsensitive(toggleCaseSensitiveApis){
        return request({
            url: '/api/toggleCaseSensitiveApis',
            method: "post",
            data: {
                toggleCaseSensitiveApis
            }
        })
    },
    switchTestingModule(miniTestingEnabled){
        return request({
            url: '/api/switchTestingModule',
            method: "post",
            data: {
                miniTestingEnabled
            }
        })
    },
    enableMergingOnVersions(enableMergingOnVersions, allowRetrospectiveMerging) {
        return request({
            url: '/api/enableMergingOnVersionsInApis',
            method: "post",
            data: {
                enableMergingOnVersions, allowRetrospectiveMerging
            }
        })
    },
    resetUserPassword(userEmail) {
        return request({
            url: '/api/resetUserPassword',
            method: 'post',
            data: {userEmail}
        })
    },
    fetchApiAuditLogsFromDb(skip, limit, sortOrder, startTimestamp, endTimestamp) {
        return request({
            url: '/api/fetchApiAuditLogsFromDb',
            method: 'post',
            data: {skip, limit, sortOrder, startTimestamp, endTimestamp}
        })
    },
    getCustomRoles() {
        return request({
            url: '/api/getCustomRoles',
            method: 'post',
            data: {}
        })
    },
    // opts: permissionOverrides, collectionRules, assignableRoles (and threatProtectionEnabled) when copying a role
    createCustomRole(apiCollectionIds, roleName, baseRole, defaultInviteRole, threatProtectionEnabled, opts = {}) {
        return request({
            url: '/api/createCustomRole',
            method: 'post',
            data: { apiCollectionIds, roleName, baseRole, defaultInviteRole, threatProtectionEnabled, ...opts }
        })
    },
    updateCustomRole(apiCollectionIds, roleName, baseRole, defaultInviteRole, threatProtectionEnabled, permissionOverrides, collectionRules, assignableRoles) {
        return request({
            url: '/api/updateCustomRole',
            method: 'post',
            data: {apiCollectionIds, roleName, baseRole, defaultInviteRole, threatProtectionEnabled, permissionOverrides, collectionRules, assignableRoles}
        })
    },
    deleteCustomRole(roleName) {
        return request({
            url: '/api/deleteCustomRole',
            method: 'post',
            data: {roleName}
        })
    },
    addAwsWafIntegration(awsAccessKey, awsSecretKey, region, severityLevels, threatPolicies) {
        return request({
            url: '/api/addAwsWafIntegration',
            method: 'post',
            data: {awsAccessKey, awsSecretKey, region, severityLevels, threatPolicies}
        })
    },
    fetchAwsWafIntegration() {
        return request({
            url: '/api/fetchAwsWafIntegration',
            method: 'post',
            data: {}
        })
    },
    addSplunkIntegration(splunkUrl, splunkToken) {
        return request({
            url: '/api/addSplunkIntegration',
            method: 'post',
            data: {splunkUrl, splunkToken}
        })
    },
    fetchSplunkIntegration() {
        return request({
            url: '/api/fetchSplunkIntegration',
            method: 'post',
            data: {}
        })
    },
    fetchDatadogIntegration() {
        return request({
            url: '/api/fetchDatadogIntegration',
            method: 'post',
            data: {}
        })
    },
    addDatadogIntegration(apiKey, datadogSite, enabled) {
        return request({
            url: '/api/addDatadogIntegration',
            method: 'post',
            data: { apiKey, datadogSite, enabled }
        })
    },
    deleteDatadogIntegration() {
        return request({
            url: '/api/deleteDatadogIntegration',
            method: 'post',
            data: {}
        })
    },
    fetchQRadarIntegration() {
        return request({
            url: '/api/fetchQRadarIntegration',
            method: 'post',
            data: {}
        })
    },
    saveQRadarIntegration(url, authToken, enabled) {
        return request({
            url: '/api/saveQRadarIntegration',
            method: 'post',
            data: { url, authToken, enabled }
        })
    },
    testQRadarIntegration(url, authToken) {
        return request({
            url: '/api/testQRadarIntegration',
            method: 'post',
            data: { url, authToken }
        })
    },
    fetchElasticIntegration() {
        return request({
            url: '/api/fetchElasticIntegration',
            method: 'post',
            data: {}
        })
    },
    saveElasticIntegration(url, apiKey, dataStream, enabled) {
        return request({
            url: '/api/saveElasticIntegration',
            method: 'post',
            data: { url, apiKey, dataStream, enabled }
        })
    },
    testElasticIntegration(url, apiKey, dataStream) {
        return request({
            url: '/api/testElasticIntegration',
            method: 'post',
            data: { url, apiKey, dataStream }
        })
    },
    fetchSentinelIntegration() {
        return request({
            url: '/api/fetchSentinelIntegration',
            method: 'post',
            data: {}
        })
    },
    saveSentinelIntegration(settings) {
        return request({
            url: '/api/saveSentinelIntegration',
            method: 'post',
            data: settings
        })
    },
    testSentinelIntegration(settings) {
        return request({
            url: '/api/testSentinelIntegration',
            method: 'post',
            data: settings
        })
    },
    testDatadogIntegration() {
        return request({
            url: '/api/testDatadogIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchAzureBoardsIntegration() {
        return request({
            url: '/api/fetchAzureBoardsIntegration',
            method: 'post',
            data: {}
        })
    },

    addAzureBoardsIntegration(azureBoardsBaseUrl, organization, projectList, personalAuthToken) {
        return request({
            url: '/api/addAzureBoardsIntegration',
            method: 'post',
            data: {azureBoardsBaseUrl, organization, projectList, personalAuthToken}
        })
    },
    removeAzureBoardsIntegration() {
        return request({
            url: '/api/removeAzureBoardsIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchAdxIntegration() {
        return request({
            url: '/api/fetchAdxIntegration',
            method: 'post',
            data: {}
        })
    },

    addAdxIntegration(clusterEndpoint, databaseName, tenantId, applicationClientId, applicationKey) {
        return request({
            url: '/api/addAdxIntegration',
            method: 'post',
            data: {clusterEndpoint, databaseName, tenantId, applicationClientId, applicationKey}
        })
    },
    removeAdxIntegration() {
        return request({
            url: '/api/removeAdxIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchServiceNowIntegration() {
        return request({
            url: '/api/fetchServiceNowIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchServiceNowTables(instanceUrl, clientId, clientSecret) {
        return request({
            url: '/api/fetchServiceNowTables',
            method: 'post',
            data: {instanceUrl, clientId, clientSecret}
        })
    },

    addServiceNowIntegration(instanceUrl, clientId, clientSecret, tableNames) {
        return request({
            url: '/api/addServiceNowIntegration',
            method: 'post',
            data: {instanceUrl, clientId, clientSecret, tableNames}
        })
    },

    removeServiceNowIntegration() {
        return request({
            url: '/api/removeServiceNowIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchDevRevIntegration() {
        return request({
            url: '/api/fetchDevRevIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchDevRevParts(personalAccessToken, partTypes, partName) {
        return request({
            url: '/api/fetchDevRevParts',
            method: 'post',
            data: {
                personalAccessToken,
                partTypes: (partTypes && partTypes.length > 0) ? partTypes : null,
                partName: partName || null
            }
        })
    },

    addDevRevIntegration(orgUrl, personalAccessToken, partsIdToNameMap) {
        return request({
            url: '/api/addDevRevIntegration',
            method: 'post',
            data: { orgUrl, personalAccessToken, partsIdToNameMap }
        })
    },

    removeDevRevIntegration() {
        return request({
            url: '/api/removeDevRevIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchLinearIntegration() {
        return request({
            url: '/api/fetchLinearIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchLinearTeams(apiToken) {
        return request({
            url: '/api/fetchLinearTeams',
            method: 'post',
            data: { apiToken }
        })
    },

    createLinearTeam(apiToken, teamName, teamKey) {
        return request({
            url: '/api/createLinearTeam',
            method: 'post',
            data: { apiToken, teamName, teamKey }
        })
    },

    addLinearIntegration(apiToken) {
        return request({
            url: '/api/addLinearIntegration',
            method: 'post',
            data: { apiToken }
        })
    },

    saveLinearTeams(teamMappings) {
        return request({
            url: '/api/saveLinearTeams',
            method: 'post',
            data: { teamMappings }
        })
    },

    saveLinearBiDirectionalSync(biDirectionalSyncEnabled) {
        return request({
            url: '/api/saveLinearBiDirectionalSync',
            method: 'post',
            data: { biDirectionalSyncEnabled }
        })
    },

    removeLinearIntegration() {
        return request({
            url: '/api/removeLinearIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchPortIOIntegration() {
        return request({
            url: '/api/fetchPortIOIntegration',
            method: 'post',
            data: {}
        })
    },

    addPortIOIntegration(clientId, clientSecret, workflowId) {
        return request({
            url: '/api/addPortIOIntegration',
            method: 'post',
            data: { clientId, clientSecret, workflowId }
        })
    },

    savePortIOSeverityMapping(severityToPriority) {
        return request({
            url: '/api/savePortIOSeverityMapping',
            method: 'post',
            data: { severityToPriority }
        })
    },

    savePortIOBiDirectionalSync(biDirectionalSyncEnabled, updateWorkflowId) {
        return request({
            url: '/api/savePortIOBiDirectionalSync',
            method: 'post',
            data: { biDirectionalSyncEnabled, updateWorkflowId }
        })
    },

    removePortIOIntegration() {
        return request({
            url: '/api/removePortIOIntegration',
            method: 'post',
            data: {}
        })
    },
    removeInvitation(email) {
        return request({
            url: '/api/removeInvitation',
            method: 'post',
            data: {email}
        })
    },
    async fetchAccountJobs() {
        return await request({
            url: '/api/fetchAccountJobs',
            method: 'post',
            data: {}
        })
    },
    async deleteAccountJob(jobId) {
        return await request({
            url: '/api/deleteAccountJob',
            method: 'post',
            data: { jobId }
        })
    },
    async fetchModuleInfo(filter = {}) {
        return await request({
            url: '/api/fetchModuleInfo',
            method: 'post',
            data: { filter }
        })
    },
    // ATLAS: server-side paginated Endpoint Shield agents (replaces the load-all fetchModuleInfo on that page)
    async fetchEndpointShieldAgents({ skip = 0, limit = 20, sortKey = "lastHeartbeat", sortOrder = -1, hostnames = [], usernames = [], deviceIds = [], oses = [], browserNames = [], agentVersions = [], statuses = [], providers = [], queryValue = "", startTimestamp = 0, endTimestamp = 0 } = {}) {
        return await request({
            url: '/api/fetchEndpointShieldAgents',
            method: 'post',
            data: { skip, limit, sortKey, sortOrder, hostnames, usernames, deviceIds, oses, browserNames, agentVersions, statuses, providers, queryValue, startTimestamp, endTimestamp }
        })
    },
    async fetchEndpointShieldStats({ deviceScope = "all", startTimestamp = 0, endTimestamp = 0 } = {}) {
        return await request({
            url: '/api/fetchEndpointShieldStats',
            method: 'post',
            data: { deviceScope, startTimestamp, endTimestamp }
        })
    },
    async fetchAtlasOverview({ deviceScope = "all", startTimestamp = 0, endTimestamp = 0 } = {}) {
        return await request({
            url: '/api/fetchAtlasOverview',
            method: 'post',
            data: { deviceScope, startTimestamp, endTimestamp }
        })
    },
    async fetchAtlasTrend({ deviceScope = "all", startTimestamp = 0, endTimestamp = 0 } = {}) {
        return await request({
            url: '/api/fetchAtlasTrend',
            method: 'post',
            data: { deviceScope, startTimestamp, endTimestamp }
        })
    },
    async fetchAtlasEmployees(params = {}) {
        return await request({
            url: '/api/fetchAtlasEmployees',
            method: 'post',
            data: params
        })
    },
    async fetchAtlasPersonDetail({ deviceScope = "all", atlasKind, atlasId }) {
        return await request({
            url: '/api/fetchAtlasPersonDetail',
            method: 'post',
            data: { deviceScope, atlasKind, atlasId }
        })
    },
    async fetchAtlasDevices(params = {}) {
        return await request({
            url: '/api/fetchAtlasDevices',
            method: 'post',
            data: params
        })
    },
    async fetchEndpointShieldFilterOptions() {
        return await request({
            url: '/api/fetchEndpointShieldFilterOptions',
            method: 'post',
            data: {}
        })
    },
    // ATLAS: username/team lookup only — projected fields, not every device's full module doc
    // (replaces fetchModuleInfo(MCP_ENDPOINT_SHIELD) as the source for endpointShieldHelper.js)
    async fetchEndpointShieldUserMetadata() {
        return await request({
            url: '/api/fetchEndpointShieldUserMetadata',
            method: 'post',
            data: {}
        })
    },
    // installedAppsToCheck: [{ name, version }, ...] — returns installedAppVulnerabilities keyed by "name#version"
    async checkInstalledAppVulnerabilities(installedAppsToCheck) {
        return await request({
            url: '/api/checkInstalledAppVulnerabilities',
            method: 'post',
            data: { installedAppsToCheck }
        })
    },
    async deleteModuleInfo(moduleIds) {
        return await request({
            url: '/api/deleteModuleInfo',
            method: 'post',
            data: { moduleIds }
        })
    },
    /** tags: { [key]: string[] } — only the keys present are touched; other tags are left alone. */
    async updateUserDeviceTag(username, tags) {
        return await request({
            url: '/api/updateUserDeviceTag',
            method: 'post',
            data: { username, tags }
        })
    },
    async bulkUpdateUserDeviceTag(usernames, tags) {
        return await request({
            url: '/api/bulkUpdateUserDeviceTag',
            method: 'post',
            data: { usernames, tags }
        })
    },
    async fetchAgenticUsers(params = {}) {
        return await request({
            url: '/api/fetchAgenticUsers',
            method: 'post',
            data: params
        })
    },
    async fetchCloudflareWafIntegration() {
        return await request({
            url: '/api/fetchCloudflareWafIntegration',
            method: 'post',
            data: {}
        })
    },
    async deleteCloudflareWafIntegration(wafType) {
        return await request({
            url: '/api/deleteCloudflareWafIntegration',
            method: 'post',
            data: {wafType}
        })
    },
    async addCloudflareWafIntegration(accountOrZoneId, apiKey, email, integrationType, zoneId, severityLevels, threatPolicies) {
        return await request({
            url: '/api/addCloudflareWafIntegration',
            method: 'post',
            data: {accountOrZoneId, apiKey, email, integrationType, zoneId, severityLevels, threatPolicies}
        })
    },
    async getDeMergedApis() {
        return await request({
            url: '/api/getDeMergedApis',
            method: 'post',
            data: {}
        })
    },
    async undoDemergedApis(mergedApis) {
        return await request({
            url: '/api/undoDemergedApis',
            method: 'post',
            data: {mergedUrls: mergedApis}
        })
    },
    async downloadSamplePdf() {
        return await request({
            url: '/api/downloadSamplePdf',
            method: 'post',
            data: {}
        })
    },
    async deleteAllMaliciousEvents() {
        return await request({
            url: '/api/deleteAllMaliciousEvents',
            method: 'post',
            data: {}
        })
    },
    async resetCollectionAccessTypes() {
        return await request({
            url: '/api/resetCollectionAccessTypes',
            method: 'post',
            data: {}
        })
    },
    async backfillActivityGroupKeys() {
        return await request({
            url: '/api/backfillActivityGroupKeys',
            method: 'post',
            // Reads every existing activity once; can outlast the 60s default on large accounts.
            timeout: 300000,
            data: {}
        })
    },
    async deleteDuplicateEntries() {
        return await request({
            url: '/api/deleteDuplicateEntries',
            method: 'post',
            data: {}
        })
    },
    updateCompulsoryDescription(compulsoryDescription) {
        return request({
            url: '/api/updateCompulsoryDescription',
            method: 'post',
            data: {
                compulsoryDescription
            }
        })
    },
    getMcpServersByAgent(agentId, deviceId) {
        return request({
            url: '/api/getMcpServersByAgent',
            method: 'post',
            data: {
                agentId,
                deviceId
            }
        })
    },
    // level: optional, "error" = error and critical rows only.
    // Endpoint Shield diagnostics: a device's report history (summaries) and one report.
    fetchEndpointShieldDiagnostics(deviceId, limit = 20) {
        return request({
            url: '/api/fetchEndpointShieldDiagnostics',
            method: 'post',
            data: { deviceId, limit }
        })
    },
    runEndpointShieldDiagnostic(deviceId, profile = 'full') {
        return request({
            url: '/api/runEndpointShieldDiagnostic',
            method: 'post',
            data: { deviceId, profile }
        })
    },
    fetchEndpointShieldDiagnosticRuns(deviceId) {
        return request({
            url: '/api/fetchEndpointShieldDiagnosticRuns',
            method: 'post',
            data: { deviceId }
        })
    },
    cancelEndpointShieldDiagnosticRun(commandId) {
        return request({
            url: '/api/cancelEndpointShieldDiagnosticRun',
            method: 'post',
            data: { commandId }
        })
    },
    fetchEndpointShieldDiagnostic(id) {
        return request({
            url: '/api/fetchEndpointShieldDiagnostic',
            method: 'post',
            data: { id }
        })
    },
    getAgentLogs(agentId, startTime, endTime, logKey = null, afterId = null, pageSize = 500, level = null) {
        return request({
            url: '/api/getAgentLogs',
            method: 'post',
            data: {
                agentId,
                startTime,
                endTime,
                pageSize,
                ...(logKey ? { logKey } : {}),
                ...(afterId ? { afterId } : {}),
                ...(level ? { level } : {})
            }
        })
    },
    exportAgentLogs(agentId, startTime, endTime, logKey = null, level = null) {
        return request({
            url: '/api/exportAgentLogs',
            method: 'post',
            data: {
                agentId,
                startTime,
                endTime,
                ...(logKey ? { logKey } : {}),
                ...(level ? { level } : {})
            }
        })
    },
    getUserAnalysis(username) {
        return request({
            url: '/api/getUserAnalysis',
            method: 'post',
            data: {
                username
            }
        })
    },
    // Per-app summaries of one user, each with the traces it cites.
    fetchUserSummaries(username, deviceId) {
        return request({
            url: '/api/fetchUserSummaries',
            method: 'post',
            data: {
                username,
                deviceId: deviceId || ''
            }
        })
    },
    addMcpRegistryIntegration(registries) {
        return request({
            url: '/api/addMcpRegistryIntegration',
            method: 'post',
            data: {registries}
        })
    },
    fetchMcpRegistries() {
        return request({
            url: '/api/fetchMcpRegistries',
            method: 'post',
            data: {}
        })
    },
    addMcpRegistry(registryUrl, headers, registryType) {
        return request({
            url: '/api/addMcpRegistry',
            method: 'post',
            data: { registryUrl, headers, registryType }
        })
    },
    syncMcpRegistry(registryId) {
        return request({
            url: '/api/syncMcpRegistry',
            method: 'post',
            data: { registryId }
        })
    },
    fetchMcpAllowlistEntries(registryId) {
        return request({
            url: '/api/fetchMcpAllowlistEntries',
            method: 'post',
            data: { registryId }
        })
    },
    deleteMcpRegistry(registryId) {
        return request({
            url: '/api/deleteMcpRegistry',
            method: 'post',
            data: { registryId }
        })
    },
    updateBlockLogs(blockLogs) {
        return request({
            url: '/api/updateBlockLogs',
            method: 'post',
            data: {blockLogs}
        })
    },
    updateGuardrailsRedaction(redactGuardrailsPayloads) {
        return request({
            url: '/api/updateGuardrailsRedaction',
            method: 'post',
            data: {redactGuardrailsPayloads}
        })
    },
    updateFilterLogPolicy(filterLogPolicy) {
        return request({
            url: '/api/updateFilterLogPolicy',
            method: 'post',
            data: {filterLogPolicy}
        })
    },
    updateRuntimeEnvOverrides(runtimeEnvOverrides) {
        return request({
            url: '/api/updateRuntimeEnvOverrides',
            method: 'post',
            data: {runtimeEnvOverrides}
        })
    },
    rebootModules(moduleIds, deleteTopicAndReboot = false) {
        return request({
            url: '/api/rebootModules',
            method: 'post',
            data: {moduleIds, deleteTopicAndReboot}
        })
    },
    fetchAuthTokens() {
        return request({
            url: '/api/fetchAuthTokens',
            method: 'post',
            data: {}
        })
    },
    revokeAuthToken(tokenId, reason) {
        return request({
            url: '/api/revokeAuthToken',
            method: 'post',
            data: {tokenId, reason}
        })
    },
    revokeAllAuthTokens(reason) {
        return request({
            url: '/api/revokeAllAuthTokens',
            method: 'post',
            data: {reason}
        })
    },
    updateEndpointShieldDescription(moduleId, agentDescription) {
        return request({
            url: '/api/updateEndpointShieldDescription',
            method: 'post',
            data: { moduleId, agentDescription },
        });
    },

    updateModuleEnvAndReboot(moduleId, moduleName, envData) {
        return request({
            url: '/api/updateModuleEnvAndReboot',
            method: 'post',
            data: {moduleId, moduleName, envData}
        })
    },
    // Bulk counterpart for the Endpoint Shield table's multi-select (e.g. enabling/disabling
    // system proxy for several agents at once) — same envData shape as updateModuleEnvAndReboot.
    bulkUpdateModuleEnvAndReboot(moduleIds, envData) {
        return request({
            url: '/api/bulkUpdateModuleEnvAndReboot',
            method: 'post',
            data: {moduleIds, envData}
        })
    },
    // Akto users only: validates the agents' stored skills again in a dashboard job
    triggerSkillRevalidation(agentIds) {
        return request({
            url: '/api/triggerSkillRevalidation',
            method: 'post',
            data: {agentIds}
        })
    },
    fetchSkillRevalidationJob() {
        return request({
            url: '/api/fetchSkillRevalidationJob',
            method: 'post',
            data: {}
        })
    },
    fetchFilterYamlTemplate() {
        return request({
            url: '/api/fetchFilterYamlTemplate',
            method: 'post',
            data: {}
        })
    },
    fetchImpervaIntegration() {
        return request({
            url: '/api/fetchImpervaIntegration',
            method: 'post',
            data: {}
        })
    },
    addImpervaIntegration(apiId, apiKey, hostFilter, pathFilter) {
        return request({
            url: '/api/addImpervaIntegration',
            method: 'post',
            data: {apiId, apiKey, hostFilter, pathFilter}
        })
    },
    triggerImpervaImport() {
        return request({
            url: '/api/triggerImpervaImport',
            method: 'post',
            data: {}
        })
    },
    stopImpervaImport() {
        return request({
            url: '/api/stopImpervaImport',
            method: 'post',
            data: {}
        })
    },
    fetchWizIntegration() {
        return request({
            url: '/api/fetchWizIntegration',
            method: 'post',
            data: {}
        })
    },
    addWizIntegration(tenantDataCenter, clientId, clientSecret) {
        return request({
            url: '/api/addWizIntegration',
            method: 'post',
            data: {tenantDataCenter, clientId, clientSecret}
        })
    },
    updateWizStatusSync(statusSyncEnabled) {
        return request({
            url: '/api/updateWizStatusSync',
            method: 'post',
            data: {statusSyncEnabled}
        })
    },
    removeWizIntegration() {
        return request({
            url: '/api/removeWizIntegration',
            method: 'post',
            data: {}
        })
    },
    addMatchingPatternForProxy(proxyPattern, switchProxyMode) {
        return request({
            url: '/api/addMatchingPatternForProxy',
            method: 'post',
            data: {proxyPattern, switchProxyMode}
        })
    },
    addAllowedHostForPac(hostPattern) {
        return request({
            url: '/api/addAllowedHostForPac',
            method: 'post',
            data: {hostPattern}
        })
    },
    deleteProxyPattern(patternValue, connectorType) {
        return request({
            url: '/api/deleteProxyPattern',
            method: 'post',
            data: {patternValue, connectorType}
        })
    },

    fetchFileInspectionRules() {
        return request({ url: '/api/fetchFileInspectionRules', method: 'post', data: {} })
    },
    addFileInspectionRule(path, existenceOnly, maxDepth, agent, os, role) {
        return request({
            url: '/api/addFileInspectionRule',
            method: 'post',
            data: { path, existenceOnly: !!existenceOnly, maxDepth: maxDepth ?? 0, agent, os, role }
        })
    },
    updateFileInspectionRule(ruleId, path, existenceOnly, maxDepth, agent, os, role) {
        return request({
            url: '/api/updateFileInspectionRule',
            method: 'post',
            data: { ruleId, path, existenceOnly: !!existenceOnly, maxDepth: maxDepth ?? 0, agent, os, role }
        })
    },
    restoreFileInspectionDefaults() {
        return request({ url: '/api/restoreFileInspectionDefaults', method: 'post', data: {} })
    },
    deleteFileInspectionRule(ruleId) {
        return request({
            url: '/api/deleteFileInspectionRule',
            method: 'post',
            data: { ruleId }
        })
    },
    fetchFileInspectionResults(ruleId) {
        return request({
            url: '/api/fetchFileInspectionResults',
            method: 'post',
            data: { ruleId: ruleId || '' }
        })
    },
    getFileInspectionContent(sha256) {
        return request({
            url: '/api/getFileInspectionContent',
            method: 'post',
            data: { sha256 }
        })
    },
    fetchNewRelicIntegration() {
        return request({
            url: '/api/fetchNewRelicIntegration',
            method: 'post',
            data: {}
        })
    },
    addNewRelicIntegration(apiKey) {
        return request({
            url: '/api/addNewRelicIntegration',
            method: 'post',
            data: {apiKey}
        })
    },
    removeNewRelicIntegration() {
        return request({
            url: '/api/removeNewRelicIntegration',
            method: 'post',
            data: {}
        })
    },
    fetchOpenTelemetryIntegration() {
        return request({
            url: '/api/fetchOpenTelemetryIntegration',
            method: 'post',
            data: {}
        })
    },
    addOpenTelemetryIntegration(endpoint, apiKey, headerName) {
        return request({
            url: '/api/addOpenTelemetryIntegration',
            method: 'post',
            data: { endpoint, apiKey, headerName }
        })
    },
    removeOpenTelemetryIntegration() {
        return request({
            url: '/api/removeOpenTelemetryIntegration',
            method: 'post',
            data: {}
        })
    },
    updateAccountDomains(domainKey, domainsToAdd, domainsToRemove) {
        return request({
            url: '/api/updateAccountDomains',
            method: 'post',
            data: { domainKey, domainsToAdd, domainsToRemove }
        })
    },
    fetchEndpointShieldSettings() {
        return request({
            url: '/api/fetchEndpointShieldSettings',
            method: 'post',
            data: {}
        })
    },
    saveEndpointShieldSettings(platformKey, platformConfig) {
        return request({
            url: '/api/saveEndpointShieldSettings',
            method: 'post',
            data: {platformKey, platformConfig}
        })
    },
    refreshEndpointShieldLatestVersion(platformKey) {
        return request({
            url: '/api/refreshEndpointShieldLatestVersion',
            method: 'post',
            data: {platformKey}
        })
    },
    listEndpointShieldReleases(platformKey) {
        return request({
            url: '/api/listEndpointShieldReleases',
            method: 'post',
            data: {platformKey}
        })
    },
    deployEndpointShieldVersion(platformKey, version) {
        return request({
            url: '/api/deployEndpointShieldVersion',
            method: 'post',
            data: {platformKey, version}
        })
    },
    queueEndpointRemoteCommand(command, args, timeoutSec, expirySeconds, targetType, targetDeviceIds) {
        return request({
            url: '/api/queueEndpointRemoteCommand',
            method: 'post',
            data: { command, args, timeoutSec, expirySeconds, targetType, targetDeviceIds }
        })
    },
    fetchEndpointRemoteCommandList(limit, createdAfter) {
        return request({
            url: '/api/fetchEndpointRemoteCommandList',
            method: 'post',
            data: { limit, ...(createdAfter ? { createdAfter } : {}) }
        })
    },
    fetchEndpointRemoteCommandExecutions(commandId, deviceId, limit) {
        return request({
            url: '/api/fetchEndpointRemoteCommandExecutions',
            method: 'post',
            data: {
                ...(commandId ? { commandId } : {}),
                ...(deviceId ? { deviceId } : {}),
                limit
            }
        })
    },
    cancelEndpointRemoteCommand(commandId) {
        return request({
            url: '/api/cancelEndpointRemoteCommand',
            method: 'post',
            data: { commandId }
        })
    },
    updateMcpKnownClientsOnly(mcpKnownClientsOnly) {
        return request({
            url: '/api/updateMcpKnownClientsOnly',
            method: 'post',
            data: { mcpKnownClientsOnly }
        })
    },
    addMcpAllowedRedirectUri(mcpRedirectUri) {
        return request({
            url: '/api/addMcpAllowedRedirectUri',
            method: 'post',
            data: { mcpRedirectUri }
        })
    },
    deleteMcpAllowedRedirectUri(mcpRedirectUri) {
        return request({
            url: '/api/deleteMcpAllowedRedirectUri',
            method: 'post',
            data: { mcpRedirectUri }
        })
    }
}

export default settingRequests
