import request from "../../../../util/request"

export default {
    fetchIssues(skip, limit, filterStatus, filterCollectionsId, filterSeverity, filterSubCategory, sortKey, sortOrder, startEpoch, endTimeStamp, activeCollections, filterCompliance, filterAiVerdict) {
        return request({
            url: 'api/fetchAllIssues',
            method: 'post',
            data: {skip, limit, filterStatus, filterCollectionsId, filterSeverity, filterSubCategory, sortKey, sortOrder, startEpoch, endTimeStamp, activeCollections, filterCompliance, filterAiVerdict}
        })
    },
    fetchVulnerableTestingRunResultsFromIssues(filters, issuesIds , skip) {
        filters['skip'] = skip
        return request({
            url: 'api/fetchVulnerableTestingRunResultsFromIssues',
            method: 'post',
            data: {...filters, issuesIds}
        })
    },
    fetchIssuesFromResultIds(issuesIds, issueStatusQuery) {
        return request({
            url: 'api/fetchIssuesFromResultIds',
            method: 'post',
            data: {issuesIds, issueStatusQuery}
        })
    },
    bulkUpdateIssueStatus (issueIdArray, statusToBeUpdated, ignoreReason, testingRunResultHexIdsMap) {
        return request({
            url: 'api/bulkUpdateIssueStatus',
            method: 'post',
            data: {issueIdArray, statusToBeUpdated, ignoreReason, testingRunResultHexIdsMap}
        })
    },
    verifyIssuesWithAi(issueIdArray) {
        return request({
            url: 'api/verifyIssuesWithAi',
            method: 'post',
            data: {issueIdArray}
        })
    },
    bulkUpdateIssueSeverity(issueIdArray, severityToBeUpdated) {
        return request({
            url: 'api/bulkUpdateIssueSeverity',
            method: 'post',
            data: {issueIdArray, severityToBeUpdated}
        })
    },
    fetchTestingRunResult (issueId) {
        return request({
            url: 'api/fetchTestingRunResult',
            method: 'post',
            data: {issueId}
        })
    },
    findTotalIssuesByDay (startTimeStamp, endTimeStamp, filterCollectionsId) {
        const data = { startEpoch: startTimeStamp, endTimeStamp }
        if (filterCollectionsId && filterCollectionsId.length > 0) {
            data.filterCollectionsId = filterCollectionsId
        }
        return request({
            url: 'api/findTotalIssuesByDay',
            method: 'post',
            data
        })
    },
    fetchTestCoverageData (startTimeStamp, endTimeStamp, filterCollectionsId) {
        const data = { startEpoch: startTimeStamp, endTimeStamp }
        if (filterCollectionsId && filterCollectionsId.length > 0) {
            data.filterCollectionsId = filterCollectionsId
        }
        return request({
            url: 'api/fetchTestCoverageData',
            method: 'post',
            data
        })
    },
    bulkCreateJiraTickets(issuesIds, aktoDashboardHost, projId, issueType, jiraMetaData){
        return request({
            url: 'api/bulkCreateJiraTickets',
            method: 'post',
            data: {issuesIds, aktoDashboardHost, projId, issueType, jiraMetaData}
        })
    },
    fetchCreateJiraIssueFieldMetaData() {
        return request({
            url: 'api/fetchCreateJiraIssueFieldMetaData',
            method: 'post',
            data: {}
        })
    },
    createAzureBoardsWorkItem(testingIssuesId, projectName, workItemType, aktoDashboardHostName, customABWorkItemFieldsPayload) {
        return request({
            url: 'api/createAzureBoardsWorkItem',
            method: 'post',
            data: {testingIssuesId, projectName, workItemType, aktoDashboardHostName, customABWorkItemFieldsPayload}
        })
    },
    bulkCreateAzureWorkItems(testingIssuesIdList, projectName, workItemType, aktoDashboardHostName, customABWorkItemFieldsPayload) {
        return request({
            url: 'api/bulkCreateAzureWorkItems',
            method: 'post',
            data: {testingIssuesIdList, projectName, workItemType, aktoDashboardHostName, customABWorkItemFieldsPayload}
        })
    },
    fetchCreateABWorkItemFieldMetaData() {
        return request({
            url: 'api/fetchCreateABWorkItemFieldMetaData',
            method: 'post',
            data: {}
        })
    },
    createGeneralJiraTicket(payload) {
        return request({
            url: 'api/createGeneralJiraTicket',
            method: 'post',
            data: payload
        })
    },
    createGeneralAzureBoardsWorkItem(payload) {
        return request({
            url: 'api/createGeneralAzureBoardsWorkItem',
            method: 'post',
            data: payload
        })
    },
    fetchIssuesByApis(apiCollectionIds) {
        const data = {}
        if (apiCollectionIds && apiCollectionIds.length > 0) {
            data.apiCollectionIds = apiCollectionIds
        }
        return request({
            url: 'api/fetchIssuesByApis',
            method: 'post',
            data
        })
    },
    createServiceNowTicket(testingIssuesId, tableName) {
        return request({
            url: 'api/createServiceNowTicket',
            method: 'post',
            data: {testingIssuesId, tableName}
        })
    },
    bulkCreateServiceNowTickets(testingIssuesIdList, tableName) {
        return request({
            url: 'api/bulkCreateServiceNowTickets',
            method: 'post',
            data: {testingIssuesIdList, tableName}
        })
    },
    createDevRevTickets(testingIssuesIdList, partId, workItemType, aktoDashboardHost) {
        return request({
            url: 'api/createDevRevTickets',
            method: 'post',
            data: {testingIssuesIdList, partId, workItemType, aktoDashboardHost}
        })
    },
    createLinearTickets(testingIssuesIdList, teamId, aktoDashboardHost) {
        return request({
            url: 'api/createLinearTickets',
            method: 'post',
            data: {testingIssuesIdList, teamId, aktoDashboardHost}
        })
    },
    linkLinearTicket(testingIssuesIdList, linearTicket) {
        return request({
            url: 'api/linkLinearTicket',
            method: 'post',
            data: {testingIssuesIdList, linearTicket}
        })
    },
    createPortIOTickets(testingIssuesIdList, aktoDashboardHost) {
        return request({
            url: 'api/createPortIOTickets',
            method: 'post',
            data: {testingIssuesIdList, aktoDashboardHost}
        })
    },
    createWizFindings(testingIssuesIdList) {
        return request({
            url: 'api/createWizFindings',
            method: 'post',
            data: {testingIssuesIdList}
        })
    },
    unlinkJiraTicket(testingIssuesId) {
        return request({
            url: 'api/unlinkJiraTicket',
            method: 'post',
            data: {testingIssuesId}
        })
    }
}