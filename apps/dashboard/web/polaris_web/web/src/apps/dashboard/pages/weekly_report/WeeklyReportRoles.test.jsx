/** @jest-environment jsdom */
// What each role sees in the three reports, through the real data fetchers. Run like ApiWeeklyReport.test.jsx.
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import request from '@/util/request'
import PermissionStore from '@/util/permissions'
import PersistStore from '@/apps/main/PersistStore'
import dashboardApi from '../dashboard/api'
import issuesApi from '../issues/api'
import observeApi from '../observe/api'
import testingApi from '../testing/api'
import threatApi from '../threat_detection/api'
import settingsApi from '../settings/api'
import discoveryApi from '../observe/atlas/discovery/discoveryApi'
import { loadGuardrailComplianceMap } from '../threat_detection/utils/formatUtils'
import ArgusWeeklyReport from '../argus_weekly_report/ArgusWeeklyReport'
import AtlasWeeklyReport from '../atlas_weekly_report/AtlasWeeklyReport'
import { ApiWeeklyReportPrint } from '../api_weekly_report/ApiWeeklyReport'

jest.mock('@/util/func', () => ({ checkForFeatureSaas: () => true, setToast: jest.fn() }))
jest.mock('@/util/request', () => Object.assign(jest.fn(), { setDeniedActionCheck: jest.fn() }))
jest.mock('@/apps/main/PersistStore', () => jest.fn())
jest.mock('@/apps/main/labelHelper', () => ({
    hasScopeAccess: jest.requireActual('@/apps/main/labelHelper').hasScopeAccess,
    isApiSecurityCategory: () => true, CATEGORY_API_SECURITY: 'API Security',
    getReportCategoryShortName: () => '', shortNameToCategory: {},
    mapLabel: (value) => value, getDashboardCategory: () => 'API Security',
}))
jest.mock('../dashboard/api', () => ({
    fetchArgusPostureSummary: jest.fn(), fetchWeeklyReportCompliance: jest.fn(), fetchPostureSummary: jest.fn(),
    fetchPostureSnapshot: jest.fn(), fetchEndpointsCount: jest.fn(),
}))
jest.mock('../issues/api', () => ({ fetchIssues: jest.fn() }))
jest.mock('../observe/api', () => ({
    loadRecentEndpoints: jest.fn(), fetchRecentParams: jest.fn(), fetchEndpoint: jest.fn(), fetchSensitiveParamsForEndpoints: jest.fn(),
}))
jest.mock('../testing/api', () => ({
    fetchCategoryWiseScores: jest.fn(), fetchTestingDetails: jest.fn(),
    fetchSeverityInfoForIssues: jest.fn(), fetchSubCategoriesByTestSubTypes: jest.fn(),
}))
jest.mock('../threat_detection/api', () => ({
    fetchGuardrailActionCounts: jest.fn(), fetchGuardrailTopPolicies: jest.fn(), fetchCountBySeverity: jest.fn(), fetchSuspectSampleData: jest.fn(),
}))
jest.mock('../settings/api', () => ({ fetchAtlasDevices: jest.fn() }))
jest.mock('../observe/atlas/discovery/discoveryApi', () => ({ fetchAtlasTools: jest.fn() }))
jest.mock('../observe/agentic/agenticPageBuilders', () => ({ getRiskLevel: () => 'HIGH' }))
jest.mock('../threat_detection/utils/threatDashboardUtils', () => ({
    getRecentActivityLabel: () => 'Violated policy', parseHostForDisplay: () => ({ agent: 'Agent' }),
}))
jest.mock('../threat_detection/utils/formatUtils', () => ({
    loadGuardrailComplianceMap: jest.fn(), resolveComplianceClauseMap: () => ({ 'ISO 42001': [] }),
}))
jest.mock('../dashboard/agenticPostureShared', () => ({ riskBand: () => null, RISK_LABEL_FOR_SEVERITY: {} }))
jest.mock('./styles.css', () => ({}))
jest.mock('../api_weekly_report/styles.css', () => ({}))
jest.mock('../../components/layouts/PageWithMultipleCards', () => () => null)
jest.mock('../../components/progress/SpinnerCentered', () => () => null)

const monday = Date.UTC(2026, 11, 7) / 1000
const ALL_ZERO = { openIssuesCount: 0, fixedIssuesCount: 0, ignoredIssuesCount: 0 }

const GUARDRAILS = ['fetchGuardrailActionCounts', 'fetchGuardrailTopPolicies', 'fetchCountBySeverity', 'fetchSuspectSampleData', 'fetchGuardrailComplianceInfos']
const SENSITIVE = ['fetchGuardrailPolicies', 'fetchSensitiveParamsForEndpoints']
const ISSUES = ['fetchAllIssues', 'fetchSeverityInfoForIssues', 'fetchSubCategoriesByTestSubTypes', 'fetchWeeklyReportCompliance']
const TESTS = ['fetchCategoryWiseScores', 'retrieveAllCollectionTests']
const INVENTORY = ['fetchArgusPostureSummary', 'fetchPostureSummary', 'fetchAtlasTools', 'fetchPostureSnapshot', 'fetchEndpointsCount',
    'loadRecentEndpoints', 'fetchRecentParams', 'getSingleEndpoint']
const DEVICES = ['fetchAtlasDevices']
const ROLES = {
    admin: [], threatViewer: [], member: GUARDRAILS, guest: [...GUARDRAILS, ...SENSITIVE],
}

let permissions
let roleName
const answer = (denied) => ({ featureAccess: { ISSUES: 'READ' }, deniedActions: denied.map((action) => `api/${action}`) })
const open = (Page, denied, query = '') => {
    permissions = () => Promise.resolve(answer(denied))
    return render(<MemoryRouter initialEntries={[`/?week=2026-12-07${query}`]}><Page /></MemoryRouter>)
}
const ready = () => waitFor(() => expect(window.__AKTO_REPORT_READY).toBe(true))
const text = (container) => container.textContent
const dataCalls = () => [dashboardApi, issuesApi, observeApi, testingApi, threatApi, settingsApi, discoveryApi]
    .flatMap((api) => Object.values(api)).reduce((n, fn) => n + fn.mock.calls.length, 0)

beforeEach(() => {
    jest.resetAllMocks()
    window.DASHBOARD_MODE = 'LOCAL_DEPLOY'
    window.IS_SAAS = 'true'
    window.SCOPE_BASE_ROLE_MAPPING = { AGENTIC: 'GUEST', ENDPOINT: 'GUEST', API: 'GUEST' }
    window.SCOPE_ROLE_MAPPING = {}
    const store = { collectionsMap: { 7: 'support-agent' } }
    PersistStore.mockImplementation((selector) => selector(store))
    PersistStore.getState = () => store
    roleName = 'MEMBER'
    request.mockImplementation(({ url }) => (url === '/api/weeklyReportAccess' ? Promise.resolve({ allowed: true, roleName }) : permissions()))

    dashboardApi.fetchArgusPostureSummary.mockResolvedValue({
        postureScore: { value: 61, delta: 2 },
        kpis: [{ id: 'assets', value: 10 }, { id: 'protectionCoverage', value: 40 }, { id: 'guardrailViolations', value: 33, footnote: 'violation(s) in the selected time range' }],
    })
    dashboardApi.fetchWeeklyReportCompliance.mockResolvedValue({
        total: 5, thisWeek: 2, frameworks: [{ label: 'SOC 2', total: 5, thisWeek: 2 }], categories: [{ label: 'Jailbreak', total: 3, thisWeek: 1 }],
    })
    dashboardApi.fetchPostureSummary.mockResolvedValue({ kpis: [{ id: 'riskScore', value: 44, delta: 1 }] })
    dashboardApi.fetchPostureSnapshot.mockResolvedValue({ apiStatsEnd: { apisTestedInLookBackPeriod: 5 }, actionItemCounts: { sensitiveApis: 1 } })
    dashboardApi.fetchEndpointsCount.mockResolvedValue({ newCount: 20, oldCount: 19 })
    testingApi.fetchCategoryWiseScores.mockResolvedValue([{ categoryName: 'JB', pass: 3, fail: 1 }])
    testingApi.fetchTestingDetails.mockResolvedValue({ testingRuns: [] })
    testingApi.fetchSeverityInfoForIssues.mockResolvedValue({ severityInfo: { 7: { CRITICAL: 2 } } })
    testingApi.fetchSubCategoriesByTestSubTypes.mockResolvedValue({ subCategories: [{ name: 'JB', testName: 'Jailbreak test', superCategory: { displayName: 'Jailbreaks' } }] })
    issuesApi.fetchIssues.mockResolvedValue({
        ...ALL_ZERO, openIssuesCount: 1,
        issues: [{ id: { testSubCategory: 'JB', apiInfoKey: { apiCollectionId: 7, method: 'GET', url: '/chat' } }, severity: 'CRITICAL', testRunIssueStatus: 'OPEN', creationTime: monday }],
    })
    threatApi.fetchGuardrailActionCounts.mockResolvedValue({ total: { blocked: 21, alerted: 4, flagged: 2 }, days: [{ ts: monday, blocked: 21 }] })
    threatApi.fetchGuardrailTopPolicies.mockResolvedValue({ rows: [{ name: 'PII policy', count: 9 }] })
    threatApi.fetchCountBySeverity.mockResolvedValue({ categoryCounts: [{ subCategory: 'CRITICAL', count: 6 }] })
    threatApi.fetchSuspectSampleData.mockResolvedValue({ maliciousEvents: [{ timestamp: monday, severity: 'HIGH' }], total: 1 })
    loadGuardrailComplianceMap.mockResolvedValue({})
    settingsApi.fetchAtlasDevices.mockResolvedValue({ atlasRows: [{ lastHeartbeat: monday + 10, firstSeen: monday }], atlasTotal: 1 })
    discoveryApi.fetchAtlasTools.mockResolvedValue({ tools: [{ name: 'New MCP', category: 'mcp', firstSeen: monday + 5, status: 'UNAPPROVED', devices: 2, riskScore: 4 }], total: 1 })
    observeApi.loadRecentEndpoints.mockResolvedValue({ totalCount: 1, endpoints: [{ id: { apiCollectionId: 7, method: 'GET', url: '/orders' }, riskScore: 3 }] })
    observeApi.fetchRecentParams.mockResolvedValue({ data: { endpoints: [] } })
    observeApi.fetchSensitiveParamsForEndpoints.mockResolvedValue({ data: { endpoints: [] } })
})

describe('Argus', () => {
    const GUARDRAIL_TEXT = ['Prompt-injection', 'prompt-injection attempts', '8-week trend', 'PII policy', 'compared with last week', 'of them blocked', 'Review blocked prompts']

    test.each(['admin', 'threatViewer'])('%s sees the whole report', async (role) => {
        const { container } = open(ArgusWeeklyReport, ROLES[role])
        await ready()
        ;['Prompt-injection attempts blocked', '8-week trend', 'PII policy', 'Open findings by severity', 'Top open findings', 'SOC 2', '27 violations, 21 of them blocked']
            .forEach((part) => expect(text(container)).toContain(part))
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(4)
        expect(text(container)).not.toContain('unavailable')
    })

    test.each(['member', 'guest'])('%s sees everything but guardrail details, with the posture page violation count', async (role) => {
        const { container } = open(ArgusWeeklyReport, ROLES[role])
        await ready()
        GUARDRAIL_TEXT.forEach((part) => expect(text(container)).not.toContain(part))
        ;['AI agents protected', 'Red-team tests run', 'Guardrails recorded 33 violations.', 'Top open findings', 'support-agent', 'SOC 2']
            .forEach((part) => expect(text(container)).toContain(part))
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(3)
        expect(text(container)).not.toMatch(/unavailable|undefined|NaN|No data for last week/)
        expect(threatApi.fetchGuardrailActionCounts).not.toHaveBeenCalled()
        expect(threatApi.fetchGuardrailTopPolicies).not.toHaveBeenCalled()
    })

    test('a violation count the posture page could not load is a dash, not zero', async () => {
        dashboardApi.fetchArgusPostureSummary.mockResolvedValue({ kpis: [{ id: 'guardrailViolations', value: 0, footnote: 'Guardrail violation data unavailable' }] })
        const { container } = open(ArgusWeeklyReport, ROLES.member)
        await ready()
        expect(screen.getByText('Guardrail violations').parentElement.textContent).toContain('–')
        expect(text(container)).not.toContain('No guardrail events')
    })

    test('a custom role without issues has no findings or compliance', async () => {
        const { container } = open(ArgusWeeklyReport, ISSUES)
        await ready()
        ;['finding', 'Findings', 'SOC 2', 'unavailable', 'undefined'].forEach((part) => expect(text(container)).not.toContain(part))
        expect(text(container)).toContain('8-week trend')
        expect(issuesApi.fetchIssues).not.toHaveBeenCalled()
        expect(dashboardApi.fetchWeeklyReportCompliance).not.toHaveBeenCalled()
    })

    test.each(['', '&variant=notests'])('hidden tests never read as "no tests were run" (%s)', async (query) => {
        const { container } = open(ArgusWeeklyReport, TESTS, query)
        await ready()
        ;['Red-team tests', 'No red-team', 'Red-team testing ran', 'Red-team results', 'unavailable'].forEach((part) => expect(text(container)).not.toContain(part))
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(3)
    })

    test('the no-tests page leaves out runtime guardrails and hidden findings', async () => {
        testingApi.fetchCategoryWiseScores.mockResolvedValue([])
        const { container, unmount } = open(ArgusWeeklyReport, [...GUARDRAILS, ...ISSUES])
        await ready()
        expect(text(container)).toContain('No red-team tests were run this week')
        ;['Turn on runtime guardrails', 'Prompt-injection attempts', 'Open findings', 'undefined'].forEach((part) => expect(text(container)).not.toContain(part))
        unmount()
        const admin = open(ArgusWeeklyReport, [])
        await ready()
        expect(text(admin.container)).toContain('Turn on runtime guardrails')
    })

    test('a real failure still says unavailable', async () => {
        issuesApi.fetchIssues.mockRejectedValue(new Error('Timeout'))
        threatApi.fetchGuardrailActionCounts.mockRejectedValue(new Error('Timeout'))
        const { container } = open(ArgusWeeklyReport, [])
        await ready()
        expect(text(container)).toContain('Open findings are unavailable.')
        expect(text(container)).toContain('Trend data is unavailable.')
    })

    test('debug lists nothing the person cannot see', async () => {
        const { container } = open(ArgusWeeklyReport, ROLES.guest, '&debug=1')
        await ready()
        const debug = container.querySelector('.awr-debug').textContent
        expect(debug).toContain('Agent posture score')
        ;['Prompt injections blocked', '8-week trend', 'Top policy'].forEach((part) => expect(debug).not.toContain(part))
    })
})

describe('Atlas', () => {
    const GUARDRAIL_TEXT = ['Policy violations blocked', 'Guardrails blocked', 'Open guardrail violations', 'Top open guardrail', 'Violations by framework', 'critical guardrail']

    test.each(['admin', 'threatViewer'])('%s sees the whole report', async (role) => {
        const { container } = open(AtlasWeeklyReport, ROLES[role])
        await ready()
        ;['Policy violations blocked', 'Open guardrail violations by severity', 'Top open guardrail violations', 'Violations by framework', 'ISO 42001']
            .forEach((part) => expect(text(container)).toContain(part))
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(4)
    })

    test.each(['member', 'guest'])('%s sees devices and tools but no guardrail data', async (role) => {
        const { container } = open(AtlasWeeklyReport, ROLES[role])
        await ready()
        GUARDRAIL_TEXT.forEach((part) => expect(text(container)).not.toContain(part))
        ;['Endpoints monitored', 'New MCP', '8-week trend'].forEach((part) => expect(text(container)).toContain(part))
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(3)
        expect(text(container)).not.toMatch(/unavailable|undefined|NaN/)
        ;[...Object.values(threatApi), loadGuardrailComplianceMap].forEach((call) => expect(call).not.toHaveBeenCalled())
    })

    test('guardrails without sensitive data loses only the compliance chart', async () => {
        const { container } = open(AtlasWeeklyReport, SENSITIVE)
        await ready()
        expect(text(container)).toContain('Top open guardrail violations')
        expect(text(container)).not.toContain('Violations by framework')
        expect(text(container)).not.toContain('Compliance')
    })

    test('hidden devices and tools leave no wording behind', async () => {
        const { container } = open(AtlasWeeklyReport, [...DEVICES, ...INVENTORY])
        await ready()
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(1)
        expect(text(container)).not.toMatch(/unavailable|undefined|NaN|No new AI|No unsanctioned|AI risk score|checked in/)
    })
})

describe('API Security', () => {
    test.each([['admin', true], ['member', true], ['guest', false]])('%s: sensitive data column shown is %s', async (role, shown) => {
        const { container } = open(ApiWeeklyReportPrint, ROLES[role])
        await ready()
        const headings = Array.from(container.querySelectorAll('th')).map((th) => th.textContent)
        expect(headings.includes('Sensitive data')).toBe(shown)
        expect(observeApi.fetchSensitiveParamsForEndpoints).toHaveBeenCalledTimes(shown ? 1 : 0)
        expect(text(container)).toContain('Endpoints with sensitive data')
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(4)
        const row = Array.from(container.querySelectorAll('tr')).find((tr) => tr.textContent.includes('/orders'))
        expect(row.children).toHaveLength(shown ? 5 : 4)
        expect(threatApi.fetchGuardrailActionCounts).not.toHaveBeenCalled()
    })

    test('without issues only inventory and tests remain', async () => {
        const { container } = open(ApiWeeklyReportPrint, ISSUES)
        await ready()
        ;['findings', 'vulnerabilit', 'unavailable', 'undefined', 'Age is measured'].forEach((part) => expect(text(container)).not.toContain(part))
        expect(text(container)).toContain('Security tests run')
    })

    test('without tests it is not the no-tests report', async () => {
        const { container } = open(ApiWeeklyReportPrint, TESTS)
        await ready()
        expect(text(container)).not.toMatch(/Security tests run|No security tests|Schedule|Test results are unavailable/)
        expect(container.querySelectorAll('.awr-kpi')).toHaveLength(3)
    })

    test('only what the person can see decides whether the whole report failed', async () => {
        testingApi.fetchCategoryWiseScores.mockRejectedValue(new Error())
        dashboardApi.fetchEndpointsCount.mockRejectedValue(new Error())
        open(ApiWeeklyReportPrint, ISSUES)
        await screen.findByText(/Weekly metrics are unavailable/)
        expect(window.__AKTO_REPORT_FAILED).toBe(true)
        cleanup()
        open(ApiWeeklyReportPrint, [...ISSUES, ...TESTS, ...INVENTORY])
        await ready()
    })
})

describe('role in the header', () => {
    test.each([['Argus', ArgusWeeklyReport], ['Atlas', AtlasWeeklyReport], ['API', ApiWeeklyReportPrint]])('%s names it on every page and follows a change', async (_, Page) => {
        const { container } = open(Page, [])
        await ready()
        const expectOnEveryPage = (role) => {
            const pages = container.querySelectorAll('.awr-page')
            expect(pages.length).toBeGreaterThan(1)
            pages.forEach((page) => expect(page.querySelector('.awr-brand-row').textContent).toContain(`· Role: ${role} · Page`))
        }
        expectOnEveryPage('Security Engineer')
        // Same permissions under another role: the header must still change
        roleName = 'Guardrail Reviewer'
        await act(async () => { window.dispatchEvent(new Event('focus')) })
        await ready()
        expectOnEveryPage('Guardrail Reviewer')
    })
})

describe('permission loading', () => {
    test.each([['Argus', ArgusWeeklyReport], ['Atlas', AtlasWeeklyReport], ['API', ApiWeeklyReportPrint]])('%s waits for permissions before any data call', async (_, Page) => {
        let arrive
        permissions = () => new Promise((resolve) => { arrive = resolve })
        render(<MemoryRouter initialEntries={['/?week=2026-12-07']}><Page /></MemoryRouter>)
        await act(async () => {})
        expect(dataCalls()).toBe(0)
        expect(window.__AKTO_REPORT_READY).toBe(false)
        expect(window.__AKTO_REPORT_FAILED).toBe(false)
        await act(async () => arrive(answer([])))
        await ready()
        expect(dataCalls()).toBeGreaterThan(0)
    })

    test.each([
        ['failed', () => Promise.reject(new Error('Network'))],
        ['empty', () => Promise.resolve(undefined)],
        ['without features', () => Promise.resolve({ featureAccess: {}, deniedActions: [] })],
        ['without denied actions', () => Promise.resolve({ featureAccess: { ISSUES: 'READ' } })],
        ['malformed', () => Promise.resolve({ featureAccess: 'all', deniedActions: 'none' })],
    ])('a %s permission response loads nothing, fails the PDF and can be retried', async (_, response) => {
        // After its own failed fetch the shared store is "loaded" with everything allowed; the report ignores it
        PermissionStore.getState().setPermissions({}, [])
        permissions = response
        render(<MemoryRouter initialEntries={['/?week=2026-12-07']}><ArgusWeeklyReport /></MemoryRouter>)
        const retry = await screen.findByText('Try again')
        expect(dataCalls()).toBe(0)
        expect(window.__AKTO_REPORT_FAILED).toBe(true)
        expect(window.__AKTO_REPORT_READY).toBe(false)
        permissions = () => Promise.resolve(answer([]))
        fireEvent.click(retry)
        await ready()
        expect(window.__AKTO_REPORT_FAILED).toBe(false)
    })

    test('unchanged permissions do not refetch on focus; changed ones clear the report first', async () => {
        const { container } = open(ArgusWeeklyReport, [])
        await ready()
        const before = dataCalls()
        await act(async () => { window.dispatchEvent(new Event('focus')) })
        expect(dataCalls()).toBe(before)
        expect(window.__AKTO_REPORT_READY).toBe(true)

        let load
        dashboardApi.fetchArgusPostureSummary.mockReturnValue(new Promise((resolve) => { load = resolve }))
        permissions = () => Promise.resolve(answer(GUARDRAILS))
        await act(async () => { window.dispatchEvent(new Event('focus')) })
        expect(text(container)).toBe('Loading report…')
        expect(window.__AKTO_REPORT_READY).toBe(false)
        await act(async () => load({ kpis: [] }))
        await ready()
        expect(text(container)).not.toContain('PII policy')
    })

    test('access lost on focus removes the report', async () => {
        const { container } = open(ArgusWeeklyReport, [])
        await ready()
        request.mockImplementation(({ url }) => Promise.resolve(url === '/api/weeklyReportAccess' ? { allowed: false } : answer([])))
        await act(async () => { window.dispatchEvent(new Event('focus')) })
        expect(text(container)).toContain('You don’t have access')
        expect(window.__AKTO_REPORT_FAILED).toBe(true)
    })
})
