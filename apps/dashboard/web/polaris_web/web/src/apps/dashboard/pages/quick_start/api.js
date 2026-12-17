import request from '@/util/request'

const api = {
    fetchQuickStartPageState() {
        return request({
            url: '/api/fetchQuickStartPageState',
            method: 'post',
            data: {}
        })
    },
    
    fetchBurpPluginInfo() {
        return request({
            url: '/api/fetchBurpPluginInfo',
            method: 'post',
            data: {}
        })
    },
    downloadBurpPluginJar() {
        return request({
            url: '/api/downloadBurpPluginJar',
            method: 'post',
            data: {},
            responseType: 'blob'
        })
    },

    importDataFromPostmanFile(postmanCollectionFile, allowReplay, miniTestingName, forceCreateCollection) {
        return request({
            url: '/api/importDataFromPostmanFile',
            method: 'post',
            data: {postmanCollectionFile, allowReplay, miniTestingName, forceCreateCollection}
        })
    },
    importPostmanWorkspace(workspace_id, allowReplay, api_key, miniTestingName, forceCreateCollection) {
        return request({
            url: '/api/importPostmanWorkspace',
            method: 'post',
            data: {workspace_id, allowReplay, api_key, miniTestingName, forceCreateCollection}
        })
    },

    fetchLBs(data){
        return request({
            url: '/api/fetchLoadBalancers',
            method: 'post',
            data: data,
        })
    },
    saveLBs(selectedLBs){
        return request({
            url: 'api/saveLoadBalancers',
            method: 'post',
            data: {selectedLBs}
        })
    },
    fetchStackCreationStatus(data){
        return request({
            url: 'api/checkStackCreationProgress',
            method: 'post',
            data: data,
        })
    },
    createRuntimeStack(deploymentMethod) {
        return request({
            url: '/api/createRuntimeStack',
            method: 'post',
            data: {deploymentMethod}
        })
    },
    fetchBurpPluginDownloadLink() {
        return request({
            url: '/api/fetchBurpPluginDownloadLink',
            method: 'post',
            data: {},
        }).then((resp) => {
            return resp
        })
    },
    fetchBurpCredentials() {
        return request({
            url: '/api/fetchBurpCredentials',
            method: 'post',
            data: {},
        }).then((resp) => {
            return resp
        })
    },
    importDataFromOpenApiSpec(formData) {
        return request({
            url: '/api/importDataFromOpenApiSpec',
            method: 'post',
            data: formData,
        })
    },
    fetchPostmanImportLogs(uploadId){
        return request({
            url: '/api/fetchPostmanImportLogs',
            method: 'post',
            data: {uploadId},
        })
    },
    fetchSwaggerImportLogs(uploadId){
        return request({
            url: '/api/fetchSwaggerImportLogs',
            method: 'post',
            data: {uploadId},
        })
    },
    ingestPostman(uploadId, importType){
        return request({
            url: '/api/ingestPostman',
            method: 'post',
            data: {uploadId, importType},
        })
    },
    ingestSwagger(uploadId, importType){
        return request({
            url: '/api/importSwaggerLogs',
            method: 'post',
            data: {uploadId, importType},
        })
    },

    deleteImportedPostman(uploadId){
        return request({
            url: '/api/deletePostmanImportLogs',
            method: 'post',
            data: {uploadId},
        })
    },

    fetchRuntimeHelmCommand(expiryTimeInMonth, scope) {
        return request({
            url: '/api/fetchRuntimeHelmCommand',
            method: 'post',
            data: {expiryTimeInMonth, scope}
        })
    },

    createAuthToken(name, scope, expiryTimeInMonth) {
        return request({
            url: '/api/createAuthToken',
            method: 'post',
            data: {name, scope, expiryTimeInMonth}
        })
    },

    fetchModuleTypes() {
        return request({
            url: '/api/fetchModuleTypes',
            method: 'post',
            data: {}
        })
    },

    addCodeAnalysisRepo(codeAnalysisRepos) {
        return request({
            url: '/api/addCodeAnalysisRepo',
            method: 'post',
            data: {codeAnalysisRepos}
        })
    },

    runCodeAnalysisRepo(codeAnalysisRepos) {
        return request({
            url: '/api/runCodeAnalysisRepo',
            method: 'post',
            data: {codeAnalysisRepos}
        })
    },

    deleteCodeAnalysisRepo(codeAnalysisRepo) {
        return request({
            url: '/api/deleteCodeAnalysisRepo',
            method: 'post',
            data: {codeAnalysisRepo}
        })
    },

    fetchCodeAnalysisRepos(sourceCodeType) {
        return request({
            url: '/api/fetchCodeAnalysisRepos',
            method: 'post',
            data: {sourceCodeType}
        })
    },

    initiateCrawler(hostname, username, password, apiKey, dashboardUrl, testRoleHexId, outscopeUrls, crawlingTime, selectedModuleName, customHeaders, runTestAfterCrawling, selectedMiniTestingService, urlTemplatePatterns, applicationPages, collectionName, enableAiJsDiscovery, userPrompt, crawlMode) {
        return request({
            url: '/api/initiateCrawler',
            method: 'post',
            data: {hostname, username, password, apiKey, dashboardUrl, testRoleHexId, outscopeUrls, crawlingTime, selectedModuleName, customHeaders, runTestAfterCrawling, selectedMiniTestingService, urlTemplatePatterns, applicationPages, collectionName, enableAiJsDiscovery, userPrompt, crawlMode},
            timeout: 360000
        })
    },

    fetchAvailableDastModules() {
        return request({
            url: '/api/fetchAvailableDastModules',
            method: 'post',
            data: {}
        })
    },

    fetchNewRelicTraceImport() {
        return request({ url: '/api/fetchNewRelicTraceImport', method: 'post', data: {} })
    },

    removeNewRelicTraceImport() {
        return request({ url: '/api/removeNewRelicTraceImport', method: 'post', data: {} })
    },

    discoverNewRelicTraceAccounts(newRelicUserKey) {
        return request({
            url: '/api/discoverNewRelicTraceAccounts',
            method: 'post',
            data: { newRelicUserKey },
        })
    },

    initiateMCPScan(serverUrl, authKey, authValue, dashboardUrl, testRoleHexId, miniTestingName) {
        return request({
            url: '/api/initiateMCPScan',
            method: 'post',
            data: {serverUrl, authKey, authValue, dashboardUrl, testRoleHexId, miniTestingName}
        })
    },

    initiateAIAgentConnectorImport(connectorType, connectorConfig, dataIngestionUrl, recurringIntervalSeconds) {
        return request({
            url: '/api/initiateAIAgentConnectorImport',
            method: 'post',
            data: {
                connectorType,
                dataIngestionUrl,
                recurringIntervalSeconds,
                ...connectorConfig
            }
        })
    },

    importFromUrl(url, testRoleId, requestBody, customHeaders, collectionName, customResponseBody, customResponseStatusCode, customResponseHeaders, miniTestingName, httpMethod, testOnly = false) {
        return request({
            url: '/api/importFromUrl',
            method: 'post',
            data: {url, testRoleId, requestBody, customHeaders, collectionName, customResponseBody, customResponseStatusCode, customResponseHeaders, miniTestingName, method: httpMethod, testOnly}
        })
    },

    importTestedAgent(uploadId, collectionName) {
        return request({
            url: '/api/importTestedAgent',
            method: 'post',
            data: {uploadId, collectionName}
        })
    },

    previewAgentImport(url, testRoleId, requestBody, customHeaders, httpMethod) {
        return request({
            url: '/api/previewAgentImport',
            method: 'post',
            data: {url, testRoleId, requestBody, customHeaders, method: httpMethod}
        })
    },

    fetchAgentImportStatus(uploadId) {
        return request({
            url: '/api/fetchAgentImportStatus',
            method: 'post',
            data: {uploadId}
        })
    },

    initiateMCPRecon(ipRange) {
        return request({
            url: '/api/initiateMCPRecon',
            method: 'post',
            data: {ipRange}
        })
    },

    addAwsAccountIdsForApiGatewayLogging(awsApiGConnectorRoleRegions) {
        return request({
            url: '/api/addAwsAccountIdsForApiGatewayLogging',
            method: 'post',
            data: { awsApiGConnectorRoleRegions }
        })
    },

    fetchAwsAccountIdsForApiGatewayLogging() {
        return request({
            url: '/api/fetchAwsAccountIdsForApiGatewayLogging',
            method: 'post',
            data: { }
        })
    },

    importImpervaSchema(formData) {
        return request({
            url: '/api/importImpervaSchema',
            method: 'post',
            data: formData,
        })
    },

    initiateAIAgentConnectorImport(connectorType, connectorConfig, dataIngestionUrl, recurringIntervalSeconds) {
        return request({
            url: '/api/initiateAIAgentConnectorImport',
            method: 'post',
            data: {
                connectorType,
                dataIngestionUrl,
                recurringIntervalSeconds,
                ...connectorConfig
            }
        })
    },

    saveDataDogConnector(datadogApiKey, datadogAppKey, datadogSite, serviceNames) {
        return request({
            url: '/api/saveDataDogConfigs',
            method: 'post',
            data: {datadogApiKey, datadogAppKey, datadogSite, serviceNames}
        })
    },

    fetchMicrosoftDefenderIntegration() {
        return request({
            url: '/api/fetchMicrosoftDefenderIntegration',
            method: 'post',
            data: {}
        })
    },

    addMicrosoftDefenderIntegration(tenantId, clientId, clientSecret, dataIngestionUrl, recurringIntervalSeconds) {
        return request({
            url: '/api/addMicrosoftDefenderIntegration',
            method: 'post',
            data: {tenantId, clientId, clientSecret, dataIngestionUrl, recurringIntervalSeconds}
        })
    },

    removeMicrosoftDefenderIntegration() {
        return request({
            url: '/api/removeMicrosoftDefenderIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchDefenderDevices() {
        return request({
            url: '/api/fetchDefenderDevices',
            method: 'post',
            data: {}
        })
    },

    uploadDefenderScript(scriptContent, scriptName) {
        return request({
            url: '/api/uploadDefenderScript',
            method: 'post',
            data: { scriptContent, scriptName }
        })
    },

    runDefenderKqlQuery(kqlQuery) {
        return request({
            url: '/api/runDefenderKqlQuery',
            method: 'post',
            data: { kqlQuery }
        })
    },

    listDefenderLibraryScripts() {
        return request({
            url: '/api/listDefenderLibraryScripts',
            method: 'post',
            data: {}
        })
    },

    runDefenderLiveResponse(deviceIds, scriptName, scriptParameters) {
        return request({
            url: '/api/runDefenderLiveResponse',
            method: 'post',
            data: { deviceIds, scriptName, scriptParameters },
            timeout: 360000
        })
    },

    ingestDefenderKqlResults(kqlResults, agentName) {
        return request({
            url: '/api/ingestDefenderKqlResults',
            method: 'post',
            data: { kqlResults, agentName }
        })
    },

    fetchSentinelOneIntegration() {
        return request({
            url: '/api/fetchSentinelOneIntegration',
            method: 'post',
            data: {}
        })
    },

    addSentinelOneIntegration(apiToken, consoleUrl, dataIngestionUrl, recurringIntervalSeconds) {
        return request({
            url: '/api/addSentinelOneIntegration',
            method: 'post',
            data: { apiToken, consoleUrl, dataIngestionUrl, recurringIntervalSeconds }
        })
    },

    removeSentinelOneIntegration() {
        return request({
            url: '/api/removeSentinelOneIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchAtlasS3ExportIntegration() {
        return request({
            url: '/api/fetchAtlasS3ExportIntegration',
            method: 'post',
            data: {}
        })
    },

    addAtlasS3ExportIntegration(bucketName, region, prefix, authType, roleArn, accessKeyId, secretAccessKey) {
        return request({
            url: '/api/addAtlasS3ExportIntegration',
            method: 'post',
            data: { bucketName, region, prefix, authType, roleArn, accessKeyId, secretAccessKey }
        })
    },

    removeAtlasS3ExportIntegration() {
        return request({
            url: '/api/removeAtlasS3ExportIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchSentinelOneAgents() {
        return request({
            url: '/api/fetchSentinelOneAgents',
            method: 'post',
            data: {}
        })
    },

    getGuardrailTypes() {
        return request({
            url: '/api/getGuardrailTypes',
            method: 'post',
            data: {}
        })
    },

    saveGuardrailsConfig(guardrailType, guardrailEnvVars, guardrailTargetMode, guardrailAgentIds) {
        return request({
            url: '/api/saveGuardrailsConfig',
            method: 'post',
            data: { guardrailType, guardrailEnvVars, guardrailTargetMode, guardrailAgentIds }
        })
    },

    executeGuardrails() {
        return request({
            url: '/api/executeGuardrails',
            method: 'post',
            data: {}
        })
    },

    executeSentinelOneRemoteScript(scriptId, executeAgentIds, executeTaskDescription, executeInputParams) {
        return request({
            url: '/api/executeSentinelOneRemoteScript',
            method: 'post',
            data: { scriptId, executeAgentIds, executeTaskDescription, executeInputParams }
        })
    },

    fetchSentinelOneHooksStatus() {
        return request({
            url: '/api/fetchSentinelOneHooksStatus',
            method: 'post',
            data: {}
        })
    },

    removeSentinelOneHooks(guardrailTargetMode, guardrailAgentIds) {
        return request({
            url: '/api/removeSentinelOneHooks',
            method: 'post',
            data: { guardrailTargetMode, guardrailAgentIds }
        })
    },

    getSentinelOneScriptTaskStatus(parentTaskId) {
        return request({
            url: '/api/getSentinelOneScriptTaskStatus',
            method: 'post',
            data: { parentTaskId }
        })
    },

    fetchWizIntegration() {
        return request({
            url: '/api/fetchWizIntegration',
            method: 'post',
            data: {}
        })
    },

    addWizTrafficSource() {
        return request({
            url: '/api/addWizTrafficSource',
            method: 'post',
            data: {}
        })
    },

    removeWizTrafficSource() {
        return request({
            url: '/api/removeWizTrafficSource',
            method: 'post',
            data: {}
        })
    },

    fetchCrowdStrikeIntegration() {
        return request({
            url: '/api/fetchCrowdStrikeIntegration',
            method: 'post',
            data: {}
        })
    },

    addCrowdStrikeIntegration(clientId, clientSecret, baseUrl, dataIngestionUrl, aktoApiToken, recurringIntervalSeconds) {
        return request({
            url: '/api/addCrowdStrikeIntegration',
            method: 'post',
            data: { clientId, clientSecret, baseUrl, dataIngestionUrl, aktoApiToken, recurringIntervalSeconds }
        })
    },

    removeCrowdStrikeIntegration() {
        return request({
            url: '/api/removeCrowdStrikeIntegration',
            method: 'post',
            data: {}
        })
    },

    fetchCrowdStrikeDevices() {
        return request({
            url: '/api/fetchCrowdStrikeDevices',
            method: 'post',
            data: {}
        })
    },

    fetchCrowdStrikeGuardrailTypes() {
        return request({
            url: '/api/fetchCrowdStrikeGuardrailTypes',
            method: 'post',
            data: {}
        })
    },

    saveCrowdStrikeGuardrailsConfig(guardrailType, guardrailEnvVars, guardrailTargetMode, guardrailDeviceIds) {
        return request({
            url: '/api/saveCrowdStrikeGuardrailsConfig',
            method: 'post',
            data: { guardrailType, guardrailEnvVars, guardrailTargetMode, guardrailDeviceIds }
        })
    },

    executeCrowdStrikeGuardrails(guardrailType, guardrailEnvVars, guardrailTargetMode, guardrailDeviceIds) {
        return request({
            url: '/api/executeCrowdStrikeGuardrails',
            method: 'post',
            data: { guardrailType, guardrailEnvVars, guardrailTargetMode, guardrailDeviceIds }
        })
    },

    scheduleCrowdStrikeDiscovery(discoveryTargetMode, discoveryDeviceIds) {
        return request({
            url: '/api/scheduleCrowdStrikeDiscovery',
            method: 'post',
            data: { discoveryTargetMode, discoveryDeviceIds }
        })
    },

    initiateCopilotStudioMultiEnvSetup(tenantId, clientId, clientSecret, dataIngestionUrl) {
        return request({
            url: '/api/copilotStudio/multiEnv/initiate',
            method: 'post',
            data: { tenantId, clientId, clientSecret, dataIngestionUrl }
        })
    },

    fetchCopilotStudioMultiEnvIntegration(integrationId) {
        return request({
            url: '/api/copilotStudio/fetchMultiEnvIntegration',
            method: 'post',
            data: { integrationId }
        })
    },

    confirmCopilotStudioMultiEnvIntegration(integrationId) {
        return request({
            url: '/api/copilotStudio/multiEnv/confirm',
            method: 'post',
            data: { integrationId }
        })
    },

    removeCopilotStudioMultiEnvIntegration() {
        return request({
            url: '/api/copilotStudio/multiEnv/remove',
            method: 'post',
            data: {}
        })
    },

    reconnectCopilotStudioMultiEnvIntegration() {
        return request({
            url: '/api/copilotStudio/multiEnv/reconnect',
            method: 'post',
            data: {}
        })
    },

    enableCopilotStudioMultiEnvAgentGraph() {
        return request({
            url: '/api/copilotStudio/multiEnv/enableAgentGraph',
            method: 'post',
            data: {}
        })
    },

}

export default api