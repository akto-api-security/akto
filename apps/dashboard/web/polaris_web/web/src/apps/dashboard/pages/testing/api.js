import request from "@/util/request"

export default {
    async fetchTestingDetails(startTimestamp, endTimestamp,  sortKey, sortOrder, skip, limit, filters, testingRunType, searchString) {
        const resp = await request({
            url: '/api/retrieveAllCollectionTests',
            method: 'post',
            data: {
                startTimestamp, endTimestamp,  sortKey, sortOrder, skip, limit, filters, testingRunType, searchString
            }
        })
        return resp
    },

    async fetchTestingRunResultSummaries(testingRunHexId, startTimestamp, endTimestamp, suppressErrorToast = false) {
        const resp = await request({
            url: '/api/fetchTestingRunResultSummaries',
            method: 'post',
            suppressErrorToast,
            data: {
                testingRunHexId,
                startTimestamp,
                endTimestamp
            }
        })
        return resp
    },
    async fetchTestingRunResults(testingRunResultSummaryHexId, queryMode, sortKey, sortOrder, skip, limit, reportFilterList, queryValue) {
        const resp = await request({
            url: '/api/fetchTestingRunResults',
            method: 'post',
            data: {
                testingRunResultSummaryHexId, queryMode, sortKey, sortOrder, skip, limit, reportFilterList, queryValue
            }
        })
        return resp        
    },
    async fetchTestRunLogs(testingRunResultSummaryId, logKeys) {
        const resp = await request({
            url: '/api/fetchTestRunLogs',
            method: 'post',
            data: {
                testingRunResultSummaryId,
                ...(Array.isArray(logKeys) && logKeys.length > 0 ? { logKeys } : {})
            }
        })
        return resp
    },
    async fetchSmartTestingLive(testingRunResultSummaryHexId, afterTs) {
        const resp = await request({
            url: '/api/fetchSmartTestingLive',
            method: 'post',
            data: { testingRunResultSummaryHexId, afterTs }
        })
        return resp
    },
    // the workspace's poll: runs changed since a cursor (a page at a time) with their numbers, messages and replies
    async fetchSmartTestingRunState(testingRunResultSummaryHexId, cursor) {
        const resp = await request({
            url: '/api/fetchSmartTestingRunState',
            method: 'post',
            data: { testingRunResultSummaryHexId, ...cursor }
        })
        return resp
    },
    // the steps of the tests of an opened API: after afterSeqs[i] for runKeys[i] (0: the newest page), or before beforeSeq
    async fetchSmartTestingRunEvents(testingRunResultSummaryHexId, runKeys, afterSeqs, beforeSeq) {
        const resp = await request({
            url: '/api/fetchSmartTestingRunEvents',
            method: 'post',
            data: { testingRunResultSummaryHexId, runKeys, afterSeqs, ...(beforeSeq ? { beforeSeq } : {}) }
        })
        return resp
    },
    // api: { method, url } for a message about one API (only its tests read it); none: every test of the run
    async sendSmartTestingRunMessage(testingRunResultSummaryHexId, text, api) {
        const resp = await request({
            url: '/api/sendSmartTestingRunMessage',
            method: 'post',
            data: { testingRunResultSummaryHexId, text, ...(api ? { apiMethod: api.method, apiUrl: api.url } : {}) }
        })
        return resp
    },
    async fetchTestRunResultsCount(testingRunResultSummaryHexId, filters) {
        const resp = await request({
            url: '/api/fetchTestRunResultsCount',
            method: 'post',
            data: {
                testingRunResultSummaryHexId,
                filters
            }
        })
        return resp        
    },
    async fetchTestResultsStatsCount(data) {
        const resp = await request({
            url: '/api/fetchTestResultsStatsCount',
            method: 'post',
            data: data
        })
        return resp        
    },
    async fetchTestRunStatusSummaries(testingRunResultSummaryHexIds) {
        if (!testingRunResultSummaryHexIds?.length) {
            return {};
        }
        const resp = await request({
            url: '/api/fetchTestRunStatusSummaries',
            method: 'post',
            data: { testingRunResultSummaryHexIds },
            timeout: 60000,
        });
        return resp || {};
    },
    async fetchDistinctResponseCodes(testingRunResultSummaryHexId) {
        if (!testingRunResultSummaryHexId) {
            return [];
        }
        const resp = await request({
            url: '/api/fetchDistinctResponseCodes',
            method: 'post',
            data: { testingRunResultSummaryHexId },
        });
        return resp || [];
    },
    async fetchRemediationInfo(testId) {
        const resp = await request({
            url: 'api/fetchRemediationInfo',
            method: 'post',
            data: {testId}
        })
        return resp
    },
    async analyzeVulnerability(responseOutput, analysisType = 'redteaming') {
        const resp = await request({
            url: '/api/analyze_vulnerability',
            method: 'post',
            data: {
                requestData: responseOutput,
                analysisType: analysisType
            }
        })
        return resp
    },
    async fetchAllSubCategories(fetchOnlyActive, mode, skip, limit) {
        const resp = await request({
            url: 'api/fetchAllSubCategories',
            method: 'post',
            data: { fetchOnlyActive, mode, skip, limit }
        })
        return resp
    },
    async fetchSubCategoriesByTestSubTypes(subCategoryNames, fetchOnlyActive, skip = 0, limit = 0) {
        const resp = await request({
            url: 'api/fetchSubCategoriesByTestSubTypes',
            method: 'post',
            data: { subCategoryNames, fetchOnlyActive, skip, limit }
        })
        return resp
    },
    async stopTest(testingRunHexId) {
        const resp = await request({
            url: '/api/stopTest',
            method: 'post',
            data: { testingRunHexId }
        })
        return resp        
    },
    async rerunTest(testingRunHexId, selectedTestRunForRerun, testingRunResultSummaryHexId ){
        if (selectedTestRunForRerun === []) {
            const resp = await request({
                url: '/api/startTest',
                method: 'post',
                data: { testingRunHexId }
            })
            return resp        
        }
        let selectedTestRunResultHexIds = selectedTestRunForRerun
        const resp = await request({
            url: '/api/startTest',
            method: 'post',
            data: { testingRunHexId, testingRunResultSummaryHexId,  selectedTestRunResultHexIds}
        })
        return resp
    },
    fetchAffectedEndpoints (issueId) {
        return request({
            url: 'api/fetchAffectedEndpoints',
            method: 'post',
            data: {issueId}
        })
    },
    fetchTestRunResultDetails(testingRunResultHexId) {
        return request({
            url: '/api/fetchTestRunResultDetails',
            method: 'post',
            data: {
                testingRunResultHexId
            },
            suppress403Toast: true
        })
    },
    fetchIssueFromTestRunResultDetails(testingRunResultHexId) {
        return request({
            url: '/api/fetchIssueFromTestRunResultDetails',
            method: 'post',
            data: {
                testingRunResultHexId
            },
            suppress403Toast: true
        })
    },
    createJiraTicket(jiraMetaData, projId, issueType) {
        return request({
            url: '/api/createJiraIssue',
            method: 'post',
            data: {
                jiraMetaData, issueType, projId
            }
        })
    },
    attachFileToIssue(origReq, testReq, issueId, agenticResult = false) {
        return request({
            url: '/api/attachFileToIssue',
            method: 'post',
            data: {
                origReq, testReq, issueId, agenticResult
            }
        })
    },
    async fetchCollectionWiseApiEndpoints (apiCollectionId) {
        const resp = await request({
            url: '/api/fetchCollectionWiseApiEndpoints',
            method: 'post',
            data: { apiCollectionId }
        })
        return resp        
    },
    async fetchTestRoles() {
        const resp = await request({
            url: '/api/fetchTestRoles',
            method: 'post',
            data: {}
        })
        return resp
    },
    stopAllTests() {
        return request({
            url: '/api/stopAllTests',
            method: 'post',
            data: {}
        }).then((resp) => {
            return resp
        })        
    },
    addAuthMechanism(type, requestData, authParamData) {
        return request({
            url: '/api/addAuthMechanism',
            method: 'post',
            data: {type, requestData, authParamData}
        }).then((resp) => {
            return resp
        })        
    },
    fetchAuthMechanismData() {
        return request({
            url: '/api/fetchAuthMechanismData',
            method: 'post',
            data: {}
        }).then((resp) => {
            return resp
        })},
    triggerSingleStep(type, nodeId, requestData, miniTestingServiceName) {
        return request({
            url: 'api/triggerSingleLoginFlow',
            method: 'post',
            data: { type, nodeId, requestData, miniTestingServiceName }
        }).then((resp) => {
            return resp
        })
    },
    uploadRecordedLoginFlow(content, tokenFetchCommand, roleName, miniTestingServiceName) {
        const data = { content, tokenFetchCommand }
        if (roleName) {
            data.roleName = roleName
        }
        if (miniTestingServiceName) {
            data.miniTestingServiceName = miniTestingServiceName
        }
        return request({
            url: '/api/uploadRecordedFlow',
            method: 'post',
            data
        }).then((resp) => {
            return resp
        })
    },

    fetchRecordedLoginScreenshots(roleName) {
        return request({
            url: '/api/fetchRecordedLoginScreenshots',
            method: 'post',
            data: { roleName }
        }).then((resp) => resp)
    },

    getLatestReplayScreenshot(screenshotSessionId) {
        return request({
            url: '/api/getLatestReplayScreenshot',
            method: 'post',
            data: { screenshotSessionId }
        }).then((resp) => resp)
    },

    fetchRecordedLoginFlow(nodeId, testingRunPlaygroundId) {
        const data = { nodeId }
        if (testingRunPlaygroundId) {
            data.testingRunPlaygroundId = testingRunPlaygroundId
        }
        return request({
            url: '/api/fetchRecordedFlowOutput',
            method: 'post',
            data
        }).then((resp) => {
            return resp
        })
    },
    async addTestRoles (roleName, andConditions, orConditions) {
        const resp = await request({
            url: '/api/addTestRoles',
            method: 'post',
            data: { roleName, andConditions, orConditions }
        })
        return resp        
    },
    async updateTestRoles (roleName, andConditions, orConditions) {
        const resp = await request({
            url: '/api/updateTestRoles',
            method: 'post',
            data: { roleName, andConditions, orConditions}
        })
        return resp        
    },
    async saveTestRoleMeta(roleName, scopeRoles) {
        if(scopeRoles && scopeRoles.length === 0){
            return;
        }
        const resp = await request({
            url: '/api/saveTestRoleMeta',
            method: 'post',
            data: { roleName, scopeRoles}
        })
        return resp        
    },
    async deleteTestRole (roleName) {
        const resp = await request({
            url: 'api/deleteTestRole',
            method: 'post',
            data: { roleName }
        })
        return resp
    },
    fetchOtpData(url) {
        return request({
            url: url,
            method: 'post',
            data: {}
        }).then((resp) => {
            return resp
        })
    },
    async fetchMetadataFilters() {
        const resp = await request({
            url: '/api/fetchMetadataFilters',
            method: 'post',
            data: {}
        })
        return resp
    },

    async getCountsMap(startTimestamp, endTimestamp, filters){
        return await request({
            url: '/api/getAllTestsCountMap',
            method: 'post',
            data: {startTimestamp, endTimestamp, filters}
        })
    },

    async getSummaryInfo(startTimestamp, endTimestamp, issueSummaryFilterCollectionIds){
        return await request({
            url: '/api/getIssueSummaryInfo',
            method: 'post',
            data: {
                startTimestamp: startTimestamp,
                endTimestamp: endTimestamp,
                issueSummaryFilterCollectionIds: issueSummaryFilterCollectionIds || [],
            }
        })
    },
    fetchVulnerableTestingRunResults(testingRunResultSummaryHexId, skip, reportFilterList) {
        return request({
            url: '/api/fetchVulnerableTestRunResults',
            method: 'post',
            data: {
                testingRunResultSummaryHexId,
                skip,
                reportFilterList
            }
        })
    },
    addAuthToRole(roleName, apiCond, urlRegex, authParamData, authAutomationType, reqData, recordedLoginFlowInput) {
        return request({
            url: '/api/addAuthToRole',
            method: 'post',
            data: {roleName, apiCond, urlRegex, authParamData, authAutomationType, reqData, recordedLoginFlowInput}
        })
    },
    getCopilotOAuthAuthorizationUrl(roleId) {
        return request({
            url: '/api/copilot/getAuthorizationUrl',
            method: 'post',
            data: { roleId }
        })
    },
    deleteAuthFromRole(roleName, index) {
        return request({
            url: '/api/deleteAuthFromRole',
            method: 'post',
            data: {roleName, index}
        })
    },
    updateAuthInRole(roleName, apiCond, urlRegex, index, authParamData, authAutomationType, reqData, recordedLoginFlowInput) {
        return request({
            url: '/api/updateAuthInRole',
            method: 'post',
            data: {roleName, apiCond, urlRegex, index, authParamData, authAutomationType, reqData, recordedLoginFlowInput}
        })
    },
    deleteTestRuns(testRunIds){
        return request({
            url: '/api/deleteTestRuns',
            method: 'post',
            data: {
               testRunIds
            }
        })
    },

    deleteTestRunsFromSummaries(latestSummaryIds){
        return request({
            url: '/api/deleteTestRunsFromSummaries',
            method: 'post',
            data: {
                latestSummaryIds
            }
        })
    },
    
    buildDependencyTable(apiCollectionIds, skip){
        return request({
            url: '/api/buildDependencyTable',
            method: 'post',
            data: {
                apiCollectionIds, skip
            }
        })
    },

    getUserTestRuns(){
        return request({
            url: '/api/fetchUsageTestRuns',
            method: 'post',
            data: {}
        })
    },
    invokeDependencyTable(apiCollectionIds, sourceCodeApis){
        return request({
            url: '/api/invokeDependencyTable',
            method: 'post',
            data: {
                apiCollectionIds,
                sourceCodeApis
            }
        })
    },

    saveReplaceDetails(apiCollectionId, url, method, kvPairs){
        return request({
            url: '/api/saveReplaceDetails',
            method: 'post',
            data: {
                apiCollectionId, url, method, kvPairs
            }
        })
    },

    fetchGlobalVars(apiCollectionIds){
        return request({
            url: '/api/fetchGlobalVars',
            method: 'post',
            data: {
                apiCollectionIds
            }
        })
    },

    saveGlobalVars(modifyHostDetails){
        return request({
            url: '/api/saveGlobalVars',
            method: 'post',
            data: {
                modifyHostDetails
            }
        })
    },

    fetchValuesForParameters(apiCollectionId, url, method, params){
        if (typeof apiCollectionId === "string") {
            apiCollectionId = parseInt(apiCollectionId)
        }
        return request({
            url: '/api/fetchValuesForParameters',
            method: 'post',
            data: {
                apiCollectionId, url, method, params
            }
        })
    },
    updateGlobalRateLimit(globalRateLimit) {
        return request({
            url: '/api/updateGlobalRateLimit',
            method: 'post',
            data: {
                globalRateLimit
            }
        })
    },
    updateGlobalRateLimitAgentic(globalRateLimitAgentic) {
        return request({
            url: '/api/updateGlobalRateLimitAgentic',
            method: 'post',
            data: {
                globalRateLimitAgentic
            }
        })
    },
    updateRedteamLearningsEnabled(redteamLearningsEnabled) {
        return request({
            url: '/api/updateRedteamLearningsEnabled',
            method: 'post',
            data: {
                redteamLearningsEnabled
            }
        })
    },
    fetchAccessMatrixUrlToRoles(){
        return request({
            url: '/api/fetchAccessMatrixUrlToRoles',
            method: 'post',
            data: {}
        }).then((resp) => {
            return resp
        })
    },
    createMultipleAccessMatrixTasks(roleName){
        return request({
            url: '/api/createMultipleAccessMatrixTasks',
            method: 'post',
            data: {roleName}
        }).then((resp) => {
            return resp
        })
    },
    deleteAccessMatrix(roleName){
        return request({
            url: '/api/deleteAccessMatrix',
            method: 'post',
            data: {roleName}
        })
    },

    fetchTestingRunStatus(){
        return request({
            url: '/api/fetchActiveTestRunsStatus',
            method: 'post',
            data: {}
        })
    },
    fetchTestCollectionConfiguration(apiCollectionId) {
        return request({
            url: '/api/fetchTestCollectionConfiguration',
            method: 'post',
            data: {apiCollectionId}
        })
    },
    fetchTestCollectionProperty(tcpId) {
        return request({
            url: '/api/fetchTestCollectionProperty',
            method: 'post',
            data: {tcpId}
        })
    },
    fetchPropertyIds() {
        return request({
            url: '/api/fetchPropertyIds',
            method: 'post',
            data: {}
        })
    },
    downloadReportPDF(reportId, organizationName, reportDate, reportUrl, username, firstPollRequest) {
        return request({
            url: '/api/downloadReportPDF',
            method: 'post',
            data: {reportId, organizationName, reportDate, reportUrl, username, firstPollRequest}
        })
    },
    fetchAllScripts() {
        return request({
            url: '/api/fetchAllScripts',
            method: 'post',
            data: {}
        })
    },
    fetchScript(scriptId) {
        return request({
            url: '/api/fetchScript',
            method: 'post',
            data: { scriptId }
        })
    },
    addScript({ name, scriptType, javascript }) {
        return request({
            url: '/api/addScript',
            method: 'post',
            data: { name, scriptType, javascript }
        })
    },
    updateScript(scriptId, javascript) {
        return request({
            url: '/api/updateScript',
            method: 'post',
            data: { scriptId, javascript }
        })
    },
    deleteScript(scriptId) {
        return request({
            url: '/api/deleteScript',
            method: 'post',
            data: { scriptId }
        })
    },
    // Ask Akto script validation (service/scripts/validation/CLAUDE.md). In the dashboard module the replay runs
    // inline like the test editor, and a polling script can take minutes, so this call waits longer than the
    // default 60s. With a miniTestingName it returns scriptValidationPlaygroundId at once; poll
    // fetchScriptValidation for the result.
    validateTestScript(validationRequest) {
        return request({
            url: '/api/validateTestScript',
            method: 'post',
            data: { validationRequest },
            timeout: 11 * 60 * 1000
        })
    },
    fetchScriptValidation(scriptValidationPlaygroundId) {
        return request({
            url: '/api/fetchScriptValidation',
            method: 'post',
            data: { scriptValidationPlaygroundId }
        })
    },
    updateDeltaTimeForSummaries(deltaTimeForScheduledSummaries){
        return request({
            url: '/api/updateIgnoreTimeForSummaries',
            method: 'post',
            data: {deltaTimeForScheduledSummaries}
        })
    },
    modifyTestingRunConfig(testingRunConfigId, editableTestingRunConfig) {
        const requestData = { testingRunConfigId, editableTestingRunConfig }
        return request({
            url: '/api/modifyTestingRunConfig',
            method: 'post',
            data: requestData
        })
    },
    async fetchTestingRunResultsSummary(testingRunSummaryId) {
        const resp = await request({
            url: '/api/fetchTestingRunResultsSummary',
            method: 'post',
            data: {
                testingRunSummaryId
            }
        })
        return resp
    },
    generatePDFReport(reportFilterList, issuesIdsForReport){
        return request({
            url: '/api/generateReportPDF',
            method: 'post',
            data: { reportFilterList, issuesIdsForReport }
        })
    },
    getReportFilters(generatedReportId){
        return request({
            url: '/api/getReportFilters',
            method: 'post',
            data: { generatedReportId }
        })
    },
    fetchSeverityInfoForIssues(filters, issueIds, endTimeStamp) {
        return request({
            url: '/api/fetchSeverityInfoForIssues',
            method: 'post',
            data: {...filters, issueIds, endTimeStamp},
            suppress403Toast: true
        })
    },
    handleRefreshTableCount(testingRunResultSummaryHexId) {
        return request({
            url: '/api/handleRefreshTableCount',
            method: 'post',
            data: {testingRunResultSummaryHexId}
        })
    },
    verifyTestRunWithAi(testingRunResultSummaryHexId, testingRunResultHexIds = []) {
        return request({
            url: '/api/verifyTestRunWithAi',
            method: 'post',
            data: {testingRunResultSummaryHexId, testingRunResultHexIds}
        })
    },
    createNewTestSuite(testSuiteName,subCategoryList) {
        return request({
            url: '/api/createTestSuite',
            method: 'post',
            data: {testSuiteName,subCategoryList}
        })
    },
    fetchAllTestSuites() {
        return request({
            url: '/api/fetchAllTestSuites',
            method: 'post',
            data: {}
        })
    },
    modifyTestSuite(testSuiteHexId, testSuiteName, subCategoryList) {
        return request({
            url: '/api/modifyTestSuite',
            method: 'post',
            data: {testSuiteHexId, testSuiteName, subCategoryList}
        })
    },
    deleteTestSuite(testSuiteHexId) {
        return request({
            url: '/api/deleteTestSuite',
            method: 'post',
            data: {testSuiteHexId}
        })
    },
    fetchMiniTestingServiceNames() {
        return request({
            url: '/api/fetchMiniTestingServiceNames',
            method: 'post',
            data: {}
        })
    },
    updateIssueDescription(issueId, description) {
        return request({
            url: '/api/updateIssueDescription',
            method: 'post',
            data: { issueId, description }
        })
    },
    fetchCommonTestTemplate() {
        return request({
            url: '/api/fetchCommonTestTemplate',
            method: 'post',
            data: {}
        })
    },
    saveCommonTestTemplate(content) {
        return request({
            url: '/api/saveCommonTestTemplate',
            method: 'post',
            data: { content }
        })
    },
    allTestsCountsRanges(apiCollectionIds) {
        const data = {}
        if (apiCollectionIds && apiCollectionIds.length > 0) {
            data.apiCollectionIds = apiCollectionIds
        }
        return request({
            url: '/api/fetchTestingRunsRanges',
            method: 'post',
            data
        })
    },
    getUniqueHostsTested(testingRunId) {
        return request({
            url: '/api/getUniqueHostsTested',
            method: 'post',
            data: { testingRunId }
        })
    },
    async fetchCategoryWiseScores(startTimestamp, endTimestamp, dashboardCategory, dataSource = 'testing', apiCollectionIds) {
        const data = {
            startTimestamp,
            endTimestamp,
            dashboardCategory,
            dataSource
        }
        if (apiCollectionIds && apiCollectionIds.length > 0) {
            data.apiCollectionIds = apiCollectionIds
        }
        const resp = await request({
            url: '/api/fetchCategoryWiseScores',
            method: 'post',
            data
        })
        return resp
    },
    async fetchConversationsFromConversationId(conversationId) {
        const resp = await request({
            url: '/api/fetchConversationsFromConversationId',
            method: 'post',
            data: {
                conversationId
            }
        })
        return resp
    },
    async bulkUpdateTestResultsSeverity(testingRunResultHexIds, severityToBeUpdated) {
        const resp = await request({
            url: '/api/bulkUpdateTestResultsSeverity',
            method: 'post',
            data: {
                testingRunResultHexIds,
                severityToBeUpdated
            }
        })
        return resp
    },
    // Smart agents
    async fetchSmartAgentProfiles() {
        return await request({ url: '/api/fetchSmartAgentProfiles', method: 'post', data: {} })
    },
    async fetchSmartAgentProfile(hexId) {
        return await request({ url: '/api/fetchSmartAgentProfile', method: 'post', data: { hexId } })
    },
    async saveSmartAgentProfile(profile) {
        const { hexId, name, description, skills, customSkills, allowCreateIdentities, instructions, knowledgeFiles, knowledgeLinks } = profile
        return await request({
            url: '/api/saveSmartAgentProfile',
            method: 'post',
            data: { hexId, name, description, skills, customSkills, allowCreateIdentities, instructions, knowledgeFiles, knowledgeLinks }
        })
    },
    async deleteSmartAgentProfile(hexId) {
        return await request({ url: '/api/deleteSmartAgentProfile', method: 'post', data: { hexId } })
    },
    async fetchSmartTestingMemoryHosts() {
        return await request({ url: '/api/fetchSmartTestingMemoryHosts', method: 'post', data: {} })
    },
    async fetchSmartTestingMemory(host, kinds) {
        return await request({ url: '/api/fetchSmartTestingMemory', method: 'post', data: { host, kinds } })
    },
    // { host } forgets everything about a host, { host, kind } one kind, { host, kind, key } one fact
    async forgetSmartTestingMemory({ host, kind, key }) {
        return await request({ url: '/api/forgetSmartTestingMemory', method: 'post', data: { host, kind, key } })
    },
}
