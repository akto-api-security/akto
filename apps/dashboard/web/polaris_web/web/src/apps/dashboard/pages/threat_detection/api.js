import request from "@/util/request"

const threatDetectionRequests = {
    fetchFilterYamlTemplate() {
        return request({
            url: '/api/fetchFilterYamlTemplate',
            method: 'post',
            data: {},
            suppress403Toast: true
        })
    },
    saveFilterYamlTemplate(content) {
        return request({
            url: 'api/saveFilterYamlTemplate',
            method: 'post',
            data: { content: content }
        })
    },

    deleteFilterYamlTemplate(templateId) {
        return request({
            url: '/api/deleteFilterYamlTemplate',
            method: 'post',
            data: { templateId }
        })
    },

    fetchSuspectSampleData(skip, ips, apiCollectionIds, urls, types, sort, startTimestamp, endTimestamp, latestAttack, limit, statusFilter, successfulExploit, label, hosts, latestApiOrigRegex, method = [], sortBySeverity = false, severity = [], skillEvaluationMode = undefined, configEvaluationMode = undefined, riskScoreFilterType = undefined, riskScoreFilterValue = undefined, humanResponseFilter = undefined, ungroupActivities = false, extraFilters = {}) {
        return request({
            url: '/api/fetchSuspectSampleData',
            method: 'post',
            data: {
                skip: skip,
                ips: ips,
                urls: urls,
                types: types,
                apiCollectionIds: apiCollectionIds,
                sort: sort,
                ...(startTimestamp !== undefined && startTimestamp !== null ? { startTimestamp } : {}),
                ...(endTimestamp !== undefined && endTimestamp !== null ? { endTimestamp } : {}),
                latestAttack: latestAttack || [],
                limit: limit || 50,
                statusFilter: statusFilter,
                ...(typeof successfulExploit === 'boolean' ? { successfulExploit } : {}),
                // 'guardrail' events are scoped by x-context-source: AGENTIC header; they are not tagged
                // with label="guardrail" in the DB, so sending the label filter returns zero results.
                ...(label && label !== 'guardrail' ? { label } : {}),
                ...(hosts && hosts.length > 0 ? { hosts } : {}),
                ...(latestApiOrigRegex ? { latestApiOrigRegex } : {}),
                method: method,
                ...(typeof sortBySeverity === 'boolean' ? { sortBySeverity } : {}),
                ...(severity && severity.length > 0 ? { severity } : {}),
                ...(skillEvaluationMode ? { skillEvaluationMode } : {}),
                ...(configEvaluationMode ? { configEvaluationMode } : {}),
                ...(riskScoreFilterType ? { riskScoreFilterType } : {}),
                ...(riskScoreFilterValue != null && riskScoreFilterValue !== "" ? { riskScoreFilterValue } : {}),
                ...(humanResponseFilter ? { humanResponse: humanResponseFilter } : {}),
                ...(ungroupActivities ? { ungroupActivities: true } : {}),
                ...(extraFilters.searchUserHosts?.length ? { searchUserHosts: extraFilters.searchUserHosts, searchText: extraFilters.searchText } : {}),
                ...(extraFilters.atlasToolKey ? { atlasToolKey: extraFilters.atlasToolKey } : {}),
                ...(extraFilters.agenticTypes?.length ? { agenticTypes: extraFilters.agenticTypes } : {}),
                ...(extraFilters.sourceType ? { sourceType: extraFilters.sourceType } : {}),
                ...(extraFilters.behaviours?.length ? { behaviours: extraFilters.behaviours } : {}),
                ...(extraFilters.traceId ? { traceId: extraFilters.traceId } : {}),
                // Guardrail case management: owner logins (UNASSIGNED_OWNER = no owner) and whether the event has notes.
                ...(extraFilters.caseOwners?.length ? { caseOwners: extraFilters.caseOwners } : {}),
                ...(typeof extraFilters.hasCaseNotes === 'boolean' ? { hasCaseNotes: extraFilters.hasCaseNotes } : {}),
            },
            suppress403Toast: true
        })
    },
    fetchViolationByRefId(refId, policies = []) {
        return request({
            url: '/api/fetchSuspectSampleData',
            method: 'post',
            data: { refId, latestAttack: policies, skip: 0, limit: 1, sort: { detectedAt: -1 }, ungroupActivities: true },
        });
    },
    fetchViolationsByTraceId(traceId) {
        return request({
            url: '/api/fetchSuspectSampleData',
            method: 'post',
            data: { traceId, latestAttack: [], skip: 0, limit: 50, sort: { detectedAt: -1 }, ungroupActivities: true },
        });
    },
    fetchFiltersThreatTable(startTimestamp, endTimestamp) {
        const data = {};
        if (startTimestamp !== undefined && startTimestamp !== null && startTimestamp > 0) {
            data.startTimestamp = startTimestamp;
        }
        if (endTimestamp !== undefined && endTimestamp !== null && endTimestamp > 0) {
            data.endTimestamp = endTimestamp;
        }
        return request({
            url: '/api/fetchFiltersThreatTable',
            method: 'post',
            data: data,
            suppress403Toast: true
        })
    },
    fetchThreatActors(skip, sort, latestAttack, country, startTs, endTs, actorId, host, cursor) {
        const data = {
            skip: skip,
            sort: sort,
            latestAttack: latestAttack,
            country: country,
            startTs: startTs,
            endTs: endTs,
            actorId: actorId,
            host: host
        };
        // Add cursor if provided (for new cursor-based pagination)
        if (cursor) {
            data.cursor = cursor;
        }
        return request({
            url: '/api/fetchThreatActors',
            method: 'post',
            data: data
        })
    },
    fetchThreatApis(skip, sort, latestAttack) {
        return request({
            url: '/api/fetchThreatApis',
            method: 'post',
            data: {
                skip: skip,
                sort: sort,
                latestAttack: latestAttack || []
            }
        })
    },
    getActorsCountPerCounty(startTs, endTs) {
        return request({
            url: '/api/getActorsCountPerCounty',
            method: 'post',
            data: {startTs, endTs}
        })
    },
    fetchThreatConfiguration() {
        return request({
            url: '/api/fetchThreatConfiguration',
            method: 'get',
        })
    },
    modifyThreatConfiguration(data) {
        return request({
            url: '/api/modifyThreatConfiguration',
            method: 'post',
            data: { threatConfiguration: data}
        })
    },
    toggleArchivalEnabled(enabled) {
        return request({
            url: '/api/toggleArchivalEnabled',
            method: 'post',
            data: { enabled: enabled }
        })
    },
    fetchThreatCategoryCount(startTs, endTs, severityStatusFilter) {
        const data = { startTs, endTs };
        if (severityStatusFilter) data.severityStatusFilter = severityStatusFilter;
        return request({
            url: '/api/fetchThreatCategoryCount',
            method: 'post',
            data,
        })
    },
    // Violations by type (Tool/Skill/Resource/Prompt/Config), derived from each event's endpoint like the table's Type column.
    fetchThreatTypeCount(startTs, endTs, severityStatusFilter, skillEvaluationMode, configEvaluationMode) {
        const data = { startTs, endTs };
        if (severityStatusFilter) data.severityStatusFilter = severityStatusFilter;
        if (skillEvaluationMode) data.skillEvaluationMode = skillEvaluationMode;
        if (configEvaluationMode) data.configEvaluationMode = configEvaluationMode;
        return request({
            url: '/api/fetchThreatTypeCount',
            method: 'post',
            data,
        })
    },
    // eventIds: a grouped activity row's events, returned as the attempts to page through.
    fetchMaliciousRequest(refId, eventType, actor, filterId, eventIds = []) {
        return request({
            url: '/api/fetchAggregateMaliciousRequests',
            method: 'post',
            data: {refId, eventType, actor, filterId, ...(eventIds.length > 0 ? { eventIds } : {})}
        })
    },
    auditContentView(refId, eventId) {
        return request({
            url: '/api/fetchGuardrailActivityDetail',
            method: 'post',
            data: {refId, eventId}
        })
    },
    fetchCountBySeverity(startTs, endTs, severityStatusFilter, skillEvaluationMode, configEvaluationMode) {
        const data = { startTs, endTs };
        if (severityStatusFilter) data.severityStatusFilter = severityStatusFilter;
        if (skillEvaluationMode) data.skillEvaluationMode = skillEvaluationMode;
        if (configEvaluationMode) data.configEvaluationMode = configEvaluationMode;
        return request({
            url: '/api/fetchCountBySeverity',
            method: 'post',
            data,
        })
    },
    getThreatActivityTimeline(startTs, endTs) {
        return request({
            url: '/api/getThreatActivityTimeline',
            method: 'post',
            data: {startTs, endTs}
        })
    },
    getDailyThreatActorsCount(startTs, endTs, latestAttack) {
        return request({
            url: '/api/getDailyThreatActorsCount',
            method: 'post',
            data: {startTs, endTs, latestAttack: latestAttack || []}
        })
    },
    // Guardrail overview: events per day split by action. `filters` takes the violations list's filter keys.
    fetchGuardrailActionCounts(startTimestamp, endTimestamp, filters) {
        return request({
            url: '/api/fetchGuardrailActionCounts',
            method: 'post',
            data: {startTimestamp, endTimestamp, filters: filters || {}}
        })
    },
    // The overview's list panels page on the backend: `skip` rows in, `limit` rows out, plus the total.
    fetchGuardrailTopPolicies(startTimestamp, endTimestamp, filters, skip, limit) {
        return request({
            url: '/api/fetchGuardrailTopPolicies',
            method: 'post',
            data: {startTimestamp, endTimestamp, filters: filters || {}, skip, limit}
        })
    },
    fetchGuardrailHeatmap(startTimestamp, endTimestamp, filters, skip, limit) {
        return request({
            url: '/api/fetchGuardrailHeatmap',
            method: 'post',
            data: {startTimestamp, endTimestamp, filters: filters || {}, skip, limit}
        })
    },
    fetchGuardrailNeedsAttention(startTimestamp, endTimestamp, filters, skip, limit) {
        return request({
            url: '/api/fetchGuardrailNeedsAttention',
            method: 'post',
            data: {startTimestamp, endTimestamp, filters: filters || {}, skip, limit}
        })
    },
    fetchGuardrailTriageTime(startTimestamp, endTimestamp, filters) {
        return request({
            url: '/api/fetchGuardrailTriageTime',
            method: 'post',
            data: {startTimestamp, endTimestamp, filters: filters || {}}
        })
    },
    fetchGuardrailSkippedChecks(startTimestamp, endTimestamp, skip, limit) {
        return request({
            url: '/api/fetchGuardrailSkippedChecks',
            method: 'post',
            data: {startTimestamp, endTimestamp, skip, limit}
        })
    },
    fetchSensitiveParamsForEndpoints (urls) {
        return request({
            url: '/api/fetchSensitiveParamsForEndpoints',
            method: 'post',
            data: {urls}
        }).then((resp) => {
            return resp
        })
    },
    getAccessTypes(urls) {
        return request({
            url: '/api/getAccessTypes',
            method: 'post',
            data: {urls}
        })
    },
    fetchThreatActorFilters() {
        return request({
            url: '/api/fetchFiltersForThreatActors',
            method: 'post',
            data: {}
        })
    },
    modifyThreatActorStatus(actorIp, status) {
        return request({
            url: '/api/modifyThreatActorStatus',
            method: 'post',
            data: {actorIp, status}
        })
    },
    modifyThreatActorStatusCloudflare(actorIp, status) {
        return request({
            url: '/api/modifyThreatActorStatusCloudflare',
            method: 'post',
            data: {actorIp, status}
        })
    },
    bulkModifyThreatActorStatusCloudflare(actorIps, status) {
        return request({
            url: '/api/bulkModifyThreatActorStatusCloudflare',
            method: 'post',
            data: {actorIps, status}
        })
    },
    updateMaliciousEventStatus(data) {
        // Handles all cases: single event (eventId), bulk (eventIds), or filter-based
        return request({
            url: '/api/updateMaliciousEventStatus',
            method: 'post',
            data: data
        })
    },
    deleteMaliciousEvents(data) {
        // Handles both bulk delete (eventIds) and filter-based delete
        return request({
            url: '/api/deleteMaliciousEvents',
            method: 'post',
            data: data
        })
    },
    fetchDashboardTopData(startTs, endTs) {
        return request({
            url: '/api/fetchDashboardTopData',
            method: 'post',
            data: {startTs, endTs}
        })
    },
    fetchThreatTopNData(startTs, endTs, latestAttack, limit = 5, severityStatusFilter, skillEvaluationMode, configEvaluationMode, topHostsOnly = false) {
        return request({
            url: '/api/fetchThreatTopNData',
            method: 'post',
            data: {
                startTs, endTs, latestAttack: latestAttack || [], limit,
                ...(topHostsOnly ? { topHostsOnly: true } : {}),
                ...(severityStatusFilter ? { severityStatusFilter } : {}),
                ...(skillEvaluationMode ? { skillEvaluationMode } : {}),
                ...(configEvaluationMode ? { configEvaluationMode } : {}),
            }
        })
    },
    exportThreatActivityToAdx(startTimestamp, endTimestamp) {
        return request({
            url: '/api/exportGuardrailActivityToAdx',
            method: 'post',
            data: {
                startTimestamp: startTimestamp,
                endTimestamp: endTimestamp,
                label: 'THREAT'
            }
        })
    },
    getAdxExportStatus() {
        return request({
            url: '/api/getAdxExportStatus',
            method: 'post',
            data: {}
        })
    },
    startComplianceClauseScan(startTimestamp, endTimestamp) {
        return request({
            url: '/api/startComplianceClauseScan',
            method: 'post',
            data: { startTimestamp, endTimestamp }
        })
    },
    fetchThreatActivityWebhookIntegration() {
        return request({
            url: '/api/fetchThreatActivityWebhookIntegration',
            method: 'post',
            data: {}
        })
    },
    addThreatActivityWebhookIntegration(webhookUrl, customHeaders, useGzip) {
        return request({
            url: '/api/addThreatActivityWebhookIntegration',
            method: 'post',
            data: {
                webhookUrl: webhookUrl,
                customHeaders: customHeaders || [],
                useGzip: Boolean(useGzip)
            }
        })
    },
    generateThreatReport(filtersForReport, threatIdsForReport) {
        return request({
            url: '/api/generateThreatReport',
            method: 'post',
            data: {
                filtersForReport: filtersForReport,
                threatIdsForReport: threatIdsForReport
            }
        })
    },
    getThreatReportFilters(reportId) {
        return request({
            url: '/api/getThreatReportFilters',
            method: 'post',
            data: {
                generatedReportId: reportId
            }
        })
    },
    downloadThreatReportPDF(reportId, organizationName, reportDate, reportUrl, username, firstPollRequest) {
        return request({
            url: '/api/downloadThreatReportPDF',
            method: 'post',
            data: {
                reportId: reportId,
                organizationName: organizationName,
                reportDate: reportDate,
                reportUrl: reportUrl,
                username: username,
                firstPollRequest: firstPollRequest
            }
        })
    },
    fetchThreatComplianceInfos() {
        return request({
            url: '/api/fetchThreatComplianceInfos',
            method: 'post',
            data: {},
            suppress403Toast: true
        })
    },
    fetchGuardrailComplianceInfos() {
        return request({
            url: '/api/fetchGuardrailComplianceInfos',
            method: 'post',
            data: {}
        })
    },
    getIpReputationScore(ipAddress) {
        return request({
            url: '/api/getIpReputationScore',
            method: 'post',
            data: { ipAddress }
        })
    },
    fetchThreatsForActor(actor, limit = 20) {
        return request({
            url: '/api/fetchThreatsForActor',
            method: 'post',
            data: { actor, limit }
        })
    },
    fetchSessionContext(sessionId) {
        return request({
            url: '/api/fetchSessionContext',
            method: 'post',
            data: { sessionId }
        })
    },
    fetchContextMessages(host, timestamp) {
        return request({
            url: '/api/fetchContextMessages',
            method: 'post',
            data: { host, timestamp }
        })
    },
    fetchGuardrailLatency(startTs, endTs) {
        return request({
            url: '/api/metrics',
            method: 'post',
            data: { startTime: startTs, endTime: endTs, metricIdPrefix: 'GUARDRAIL_' }
        })
    }
}
export default threatDetectionRequests
