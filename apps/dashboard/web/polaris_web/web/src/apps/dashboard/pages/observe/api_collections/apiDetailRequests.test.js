import api from "../api"
import transform from "../transform"
import { loadDependencies, loadSamples } from "./apiDetailRequests"

jest.mock("../api", () => ({
    fetchSampleData: jest.fn(),
    fetchSensitiveSampleData: jest.fn(),
    loadSensitiveParameters: jest.fn(),
    checkIfDependencyGraphAvailable: jest.fn(),
    getSwaggerDependencies: jest.fn()
}))
jest.mock("../transform", () => ({
    getCommonSamples: jest.fn(),
    convertSampleDataToSensitiveSampleData: jest.fn(),
    prepareSampleData: jest.fn()
}))
jest.mock("@/util/func", () => ({
    isWebSocketApiType: type => type === "WEBSOCKET",
    isWebSocketUrl: url => url.startsWith("wss://"),
    parseWebSocketSampleMessage: sample => typeof sample === "object" ? sample : null
}), { virtual: true })

const detail = { apiCollectionId: 7, endpoint: "/items", method: "GET", apiType: "REST" }
const current = () => true
const samples = { sampleDataList: [{ samples: ["one"] }] }

beforeEach(() => jest.resetAllMocks())

test("starts both HTTP sample requests before the first one completes", async () => {
    let finish
    api.fetchSampleData.mockReturnValue(new Promise(resolve => { finish = resolve }))
    const data = { sensitiveSampleData: { field: true } }
    api.fetchSensitiveSampleData.mockResolvedValue(data)
    transform.getCommonSamples.mockReturnValue(["merged"])
    const pending = loadSamples(detail, current)
    expect(api.fetchSensitiveSampleData).toHaveBeenCalledWith("/items", 7, "GET")
    finish(samples)
    await expect(pending).resolves.toEqual(["merged"])
    expect(transform.getCommonSamples).toHaveBeenCalledWith(["one"], data)
    expect(api.loadSensitiveParameters).not.toHaveBeenCalled()
})

test.each(["fetchSampleData", "fetchSensitiveSampleData", "loadSensitiveParameters"])(
    "propagates access denial from %s without rendering samples", async method => {
        api.fetchSampleData.mockResolvedValue(samples)
        api.fetchSensitiveSampleData.mockResolvedValue({})
        api[method].mockRejectedValue({ status: 403 })
        await expect(loadSamples(detail, current)).rejects.toEqual({ status: 403 })
        expect(transform.prepareSampleData).not.toHaveBeenCalled()
    }
)

test("avoids HTTP requests for typed and legacy WebSocket samples", async () => {
    api.fetchSampleData.mockResolvedValueOnce({ events: [] })
        .mockResolvedValueOnce({ sampleDataList: [{ samples: [{ type: "WEBSOCKET" }] }] })
    for (const apiType of ["WEBSOCKET", undefined]) {
        await expect(loadSamples({ ...detail, apiType }, current)).resolves.toHaveLength(1)
    }
    expect(api.fetchSensitiveSampleData).not.toHaveBeenCalled()
})

test("skips follow-up calls when the user switches endpoints", async () => {
    api.fetchSampleData.mockResolvedValue(samples)
    api.fetchSensitiveSampleData.mockResolvedValue({})
    api.checkIfDependencyGraphAvailable.mockResolvedValue({ dependencyGraphExists: false })
    await loadSamples(detail, () => false)
    await loadDependencies(detail, true, () => false)
    expect(api.loadSensitiveParameters).not.toHaveBeenCalled()
    expect(api.getSwaggerDependencies).not.toHaveBeenCalled()
})

test.each([[true, true, "endpoint"], [false, false, null], [false, true, "swagger"]])(
    "checks Swagger only when needed (graph %s, discovery access %s)", async (dependencyGraphExists, access, expected) => {
        api.checkIfDependencyGraphAvailable.mockResolvedValue({ dependencyGraphExists })
        api.getSwaggerDependencies.mockResolvedValue({ data: [{}] })
        await expect(loadDependencies(detail, access, current)).resolves.toBe(expected)
        expect(api.getSwaggerDependencies).toHaveBeenCalledTimes(expected === "swagger" ? 1 : 0)
    }
)

test("uses sensitive parameters for untyped HTTP rows with no sensitive samples", async () => {
    api.fetchSampleData.mockResolvedValue(samples)
    api.fetchSensitiveSampleData.mockResolvedValue({})
    api.loadSensitiveParameters.mockResolvedValue({ data: { endpoints: ["field"] } })
    await loadSamples({ ...detail, apiType: undefined }, current)
    expect(api.fetchSensitiveSampleData).toHaveBeenCalledTimes(1)
    expect(api.loadSensitiveParameters).toHaveBeenCalledWith(7, "/items", "GET")
    expect(transform.convertSampleDataToSensitiveSampleData).toHaveBeenCalledWith(["one"], ["field"])
})
