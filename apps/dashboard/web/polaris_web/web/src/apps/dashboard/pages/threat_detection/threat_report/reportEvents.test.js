import { loadReportEvents } from './reportEvents'

test('loads every raw event before grouping or filtering by compliance', async () => {
    const events = Array.from({ length: 1101 }, (_, id) => ({ id: String(id) }))
    const fetchPage = jest.fn(async (offset, limit) => ({
        maliciousEvents: events.slice(offset, offset + limit), total: events.length,
    }))
    expect(await loadReportEvents(fetchPage)).toEqual(events)
    expect(fetchPage.mock.calls).toEqual([[0, 500], [500, 500], [1000, 500]])
})

test('rejects an incomplete or repeated page instead of publishing partial counts', async () => {
    await expect(loadReportEvents(async () => ({ maliciousEvents: [], total: 20 }))).rejects.toThrow()
    await expect(loadReportEvents(async () => ({ maliciousEvents: [{ id: 'a' }], total: 2 }))).rejects.toThrow()
    await expect(loadReportEvents(async () => ({}))).rejects.toThrow()
})

test('accepts a successful empty response', async () => {
    expect(await loadReportEvents(async () => ({ maliciousEvents: [], total: 0 }))).toEqual([])
})
