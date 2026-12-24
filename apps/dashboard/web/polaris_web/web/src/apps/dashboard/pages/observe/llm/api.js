import request from "@/util/request";
import { enrichRow } from "./utils";

// Traces queries over wide date ranges can exceed the global 60s default.
const LLM_REQUEST_TIMEOUT_MS = 120000;

function llmMessagesRequest(data) {
    return request({ url: "/api/fetchLLMMessages", method: "post", data });
}

export default {
    // Per-session summaries (terms agg, top-500) — used by summary cards.
    fetchSessions(startTime, endTime, filters) {
        return request({
            url: "/api/fetchLLMSessions",
            method: "post",
            data: {
                startTime, endTime,
                sessionsLimit: 0,
                userName:  filters?.userName  || "",
                deviceId:  filters?.deviceId  || "",
                serviceId: filters?.serviceId || "",
            },
        }).then(r => r?.sessions ?? []);
    },

    // One session row by its identifier, shaped like a sessions-table row so SessionFlyout can open
    // it. Null when the session has no activity in the window (callers say so; never a blank flyout).
    fetchSessionById(sessionId, startTime, endTime) {
        return request({
            url: "/api/fetchLLMSessions",
            method: "post",
            data: { startTime, endTime, sessionsLimit: 1, sessionIds: [sessionId] },
        }).then(r => {
            const row = (r?.sessions ?? []).find(x => x.sessionIdentifier === sessionId);
            return row ? enrichRow(row) : null;
        });
    },

    // A user's summarised traces, newest first. Returns { entries, nextCursor }; rejects on a
    // read failure so "could not load" is never shown as "no activity".
    fetchUserActivity({ username, deviceId, startTime, endTime, limit, cursor }) {
        return request({
            url: "/api/fetchUserActivity",
            method: "post",
            data: {
                userName: username,
                deviceId: deviceId || "",
                startTime, endTime,
                limit: limit || 20,
                cursor: cursor || "",
            },
        }).then(r => ({ entries: r?.entries ?? [], nextCursor: r?.nextCursor || null }));
    },

    // Cursor-paginated sessions (composite agg) — used by the sessions table.
    // Returns { sessions, nextAfterKey, total }.
    fetchSessionsPaged({ startTime, endTime, limit, afterKey, filters, searchString, sortKey, sortOrder }) {
        return request({
            url: "/api/fetchLLMSessions",
            method: "post",
            data: {
                startTime,
                endTime,
                sessionsLimit:    limit    || 20,
                sessionsAfterKey: afterKey || "",
                sortKey,
                sortOrder,
                userNames:        filters?.userName  || [],
                serviceIds:       filters?.serviceId || [],
                topicFilters:     filters?.topic     || [],
                subTopicFilters:  filters?.subTopic  || [],
                guardrailFilters:       (filters?.hasActiveGuardrail  || []).map(String),
                guardrailPolicyFilters: filters?.guardrailPolicy || [],
                searchString:     searchString.length >= 3 ? searchString : "",
            },
        }).then(r => ({
            sessions:     (r?.sessions ?? []).map(enrichRow),
            nextAfterKey: r?.nextAfterKey || null,
            total:        r?.totalSessions || 0,
        }));
    },

    // Trace-level aggregations — one bucket per traceId. Optionally scoped to a session.
    // filters: { sessionId }
    fetchMessages(startTime, endTime, filters) {
        return llmMessagesRequest({
            startTime, endTime,
            sessionId: filters?.sessionId || "",
            userName:  filters?.userName  || "",
            deviceId:  filters?.deviceId  || "",
            serviceId: filters?.serviceId || "",
        }).then(r => Array.isArray(r) ? r : (r?.messages ?? []));
    },

    // Paginated flat prompt/span rows for the Messages tab.
    // traceId: when set, scopes results to a single trace (backend filters by traceId.keyword).
    // sessionId: when set, scopes results to a single session (backend filters by sessionIdentifier.keyword).
    // Returns: { value: [...enrichedRows], total: N }
    searchPrompts({ startTime, endTime, traceId, sessionId, sortKey, sortOrder, skip, limit, filters, searchAfterJson, searchString }) {
        return request({
            url: "/api/searchLLMPrompts",
            method: "post",
            timeout: LLM_REQUEST_TIMEOUT_MS,
            data: {
                startTime,
                endTime,
                traceId:         traceId        || "",
                sessionId:       sessionId      || "",
                sortKey:         sortKey         || "timestamp",
                sortOrder:       sortOrder === -1 ? -1 : 1,
                skip:            skip            || 0,
                limit:           limit           || 20,
                userNames:       filters?.userName  || [],
                serviceIds:      filters?.serviceId || [],
                topicFilters:    filters?.topic     || [],
                subTopicFilters: filters?.subTopic  || [],
                searchString:    searchString    || "",
                searchAfterJson: searchAfterJson || "",
            },
        }).then(r => {
            if (r && r.prompts) return { value: r.prompts.map(enrichRow), total: r.total };
            if (Array.isArray(r))  return { value: r.map(enrichRow), total: r.length };
            return { value: [], total: 0 };
        });
    },

    // Unified Argus list: conversations and lone invocations, already merged and
    // time-ordered server-side. Row kind is readable from `_rowKind`.
    fetchSessionsAndTraces({ startTime, endTime, skip, limit, filters, searchString }) {
        return request({
            url: "/api/fetchLLMSessionsAndTraces",
            method: "post",
            timeout: LLM_REQUEST_TIMEOUT_MS,
            data: {
                startTime,
                endTime,
                skip:            skip  || 0,
                limit:           limit || 20,
                userNames:       filters?.userName  || [],
                serviceIds:      filters?.serviceId || [],
                topicFilters:    filters?.topic     || [],
                subTopicFilters: filters?.subTopic  || [],
                searchString:    searchString || "",
            },
        }).then(r => ({
            value: (r?.unifiedRows ?? []).map(enrichRow),
            total: r?.unifiedTotal ?? 0,
        }));
    },

    // Aggregated stats for summary cards — accurate cardinality, token sums, top users.
    // Returns { totalSessions, totalInputTokens, totalOutputTokens, topUsers, userBreakdown }.
    fetchSessionStats(startTime, endTime) {
        return request({
            url: "/api/fetchLLMSessionStats",
            method: "post",
            data: { startTime, endTime },
        }).then(r => ({
            totalSessions:     r?.aggTotalSessions    || 0,
            totalInputTokens:  r?.aggInputTokens      || 0,
            totalOutputTokens: r?.aggOutputTokens     || 0,
            topUsers:          r?.aggTopUsers         || [],
            topModels:         r?.aggTopModels        || [],
            userBreakdown:     r?.aggUserBreakdown    || [],
            sessionSpark:      r?.aggSessionSpark?.length      ? r.aggSessionSpark      : [0],
            sessionSparkTs:    r?.aggSessionSparkTs            || [],
            tokenSpark:        r?.aggSessionTokenSpark?.length ? r.aggSessionTokenSpark : [0],
        }));
    },

    // Aggregated stats for the Argus top-cards — total span count (matches table footer),
    // token sums, top apps, top traces, and pre-bucketed sparkline arrays.
    fetchArgusStats(startTime, endTime) {
        return request({
            url: "/api/fetchArgusStats",
            method: "post",
            timeout: LLM_REQUEST_TIMEOUT_MS,
            data: { startTime, endTime },
        }).then(r => ({
            totalSpans:        r?.aggTotalSpans        || 0,
            totalInputTokens:  r?.aggInputTokens       || 0,
            totalOutputTokens: r?.aggOutputTokens      || 0,
            topApps:           r?.aggTopApps           || [],
            appBreakdown:      r?.aggAppBreakdown      || [],
            topTraces:         (r?.aggTopTraces        || []).map(enrichRow),
            traceSpark:        r?.aggTraceSpark?.length  ? r.aggTraceSpark  : [0],
            tokenSpark:        r?.aggTokenSpark?.length  ? r.aggTokenSpark  : [0],
            traceSparkTs:      r?.aggTraceSparkTs       || [],
        }));
    },

    // Distinct values for filterable columns (userName, deviceId, serviceId).
    fetchFilterChoices(startTime, endTime) {
        return request({
            url: "/api/fetchLLMPromptFilters",
            method: "post",
            data: { startTime, endTime },
        }).then(r => {
            const fc = r?.filterChoices ?? r ?? {};
            return {
                userName:        fc?.userName        || [],
                deviceId:        fc?.deviceId        || [],
                serviceId:       fc?.serviceId       || [],
                topic:           fc?.topic           || [],
                subTopic:        fc?.subTopic        || [],
                guardrailPolicy: fc?.guardrailPolicy || [],
            };
        });
    },

    // Spans for a single trace, ordered by timestamp asc.
    fetchTraceDetail(traceId) {
        return request({
            url: "/api/fetchLLMTraceDetail",
            method: "post",
            data: { traceId },
        }).then(r => Array.isArray(r) ? r : (r?.spans ?? []));
    },
};
