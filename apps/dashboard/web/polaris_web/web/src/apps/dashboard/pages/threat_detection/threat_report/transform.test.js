import transform from './transform'

jest.mock('@/util/func', () => ({}), { virtual: true })
jest.mock('../utils/formatUtils', () => ({ resolveComplianceClauseMap: () => ({}) }))
jest.mock('@/apps/main/labelHelper', () => ({
    isAgenticSecurityCategory: () => false,
    isEndpointSecurityCategory: () => true,
}), { virtual: true })

test('a guardrail that detects both sessions and single prompts produces separate groups', () => {
    const event = { filterId: 'test', severity: 'HIGH' }
    const { groupedRows, severityCount } = transform.groupRawEventsForReport([
        event, { ...event, sessionId: 'one' }, { ...event, sessionId: 'two' },
    ])
    expect(groupedRows.map(row => row.numberOfEndpoints).sort()).toEqual([1, 2])
    expect(severityCount.HIGH).toBe(2)
})
