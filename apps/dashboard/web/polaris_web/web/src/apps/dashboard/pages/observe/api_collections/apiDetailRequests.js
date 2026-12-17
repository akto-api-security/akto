import api from "../api"
import transform from "../transform"
import func from "@/util/func"

export function isRBACError(error) {
    if (error?.response?.status === 403 || error?.status === 403) return true
    const message = error?.response?.data?.actionErrors?.[0] || error?.message
    return message?.includes("does not have access") || message?.includes("not available in your plan")
}

export async function loadDependencies({ apiCollectionId, endpoint, method }, hasDiscoveryAccess, isCurrent) {
    const result = await api.checkIfDependencyGraphAvailable(apiCollectionId, endpoint, method)
    if (result.dependencyGraphExists) return "endpoint"
    if (!hasDiscoveryAccess || !isCurrent()) return null

    const swagger = await api.getSwaggerDependencies(apiCollectionId)
    const rows = Array.isArray(swagger) ? swagger : swagger?.data || swagger?.apiDependenciesList
    return Array.isArray(rows) && rows.length ? "swagger" : null
}

function webSocketMessages(response, endpoint) {
    const samples = (response.sampleDataList || []).flatMap(row => row.samples || []).reverse()
    if (!samples.length && response.events != null) {
        samples.push(JSON.stringify({ type: "WEBSOCKET", path: endpoint, events: response.events }))
    }
    return samples.map(sample => {
        const parsed = func.parseWebSocketSampleMessage(sample)
        return { message: parsed ? JSON.stringify(parsed) : sample, highlightPaths: [] }
    })
}

export async function loadSamples({ apiCollectionId, endpoint, method, apiType }, isCurrent) {
    const sampleRequest = api.fetchSampleData(endpoint, apiCollectionId, method)
    const knownSocket = func.isWebSocketApiType(apiType) || func.isWebSocketUrl(endpoint)
    // Legacy rows without a type need the first sample to distinguish WebSockets from HTTP.
    const parallel = apiType && !knownSocket
    const [samples, sensitive] = await Promise.allSettled([
        sampleRequest,
        parallel ? api.fetchSensitiveSampleData(endpoint, apiCollectionId, method) : undefined
    ])
    if (!isCurrent()) return []
    if (samples.status === "rejected") throw samples.reason
    const response = samples.value
    const rows = response.sampleDataList || []
    if (knownSocket || func.isWebSocketApiType(func.parseWebSocketSampleMessage(rows[0]?.samples?.[0])?.type)) {
        return webSocketMessages(response, endpoint)
    }

    if (sensitive.status === "rejected") throw sensitive.reason
    const data = parallel ? sensitive.value : await api.fetchSensitiveSampleData(endpoint, apiCollectionId, method)
    if (!isCurrent()) return []
    if (data.sensitiveSampleData && Object.keys(data.sensitiveSampleData).length) {
        return rows.length ? transform.getCommonSamples(rows[0].samples, data) : transform.prepareSampleData(data, "")
    }

    let parameters = []
    try {
        const params = await api.loadSensitiveParameters(apiCollectionId, endpoint, method)
        parameters = params.data.endpoints
    } catch (error) {
        if (isRBACError(error)) throw error
    }
    if (!isCurrent()) return []
    const messages = rows.map(row => row.samples).reverse().flat()
    const converted = transform.convertSampleDataToSensitiveSampleData(messages, parameters)
    return transform.prepareSampleData(converted, "")
}
