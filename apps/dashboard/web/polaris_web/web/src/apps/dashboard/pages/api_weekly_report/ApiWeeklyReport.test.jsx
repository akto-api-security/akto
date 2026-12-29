/** @jest-environment jsdom */
// From polaris_web, run node_modules/.bin/jest --runInBand --config='{"moduleNameMapper":{"^@/(.*)$":"<rootDir>/web/src/$1"}}' ApiWeeklyReport.test.jsx
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import func from '@/util/func'
import request from '@/util/request'
import { isApiSecurityCategory } from '@/apps/main/labelHelper'
import dashboardApi from '../dashboard/api'
import issuesApi from '../issues/api'
import observeApi from '../observe/api'
import testingApi from '../testing/api'
import PersistStore from '@/apps/main/PersistStore'
import ArgusWeeklyReport, { ArgusWeeklyReportPages } from '../argus_weekly_report/ArgusWeeklyReport'
import { fetchArgusWeeklyReport } from '../argus_weekly_report/argusWeeklyReportData'
import { AtlasWeeklyReportPages } from '../atlas_weekly_report/AtlasWeeklyReport'
import { WEEK, PRODUCT_FEATURE, weeklyReportAccess } from '../weekly_report/shared'
import { apiWeeklyReportAccess, fetchApiWeeklyReport } from './apiWeeklyReportData'
import { ApiWeeklyReportPages, ApiWeeklyReportPrint, ApiWeeklyReportView } from './ApiWeeklyReport'

jest.mock('@/util/func', () => ({ checkForFeatureSaas: jest.fn(), setToast: jest.fn() }))
jest.mock('@/util/request', () => jest.fn())
jest.mock('@/apps/main/PersistStore', () => jest.fn())
jest.mock('@/apps/main/labelHelper', () => ({
    isApiSecurityCategory: jest.fn(), CATEGORY_API_SECURITY: 'API Security',
    hasScopeAccess: jest.requireActual('@/apps/main/labelHelper').hasScopeAccess,
    getReportCategoryShortName: () => '', shortNameToCategory: {},
    mapLabel: (value) => value, getDashboardCategory: () => 'API Security',
}))
jest.mock('../dashboard/api', () => ({ fetchPostureSnapshot: jest.fn(), fetchEndpointsCount: jest.fn() }))
jest.mock('../issues/api', () => ({ fetchIssues: jest.fn() }))
jest.mock('../observe/api', () => ({
    loadRecentEndpoints: jest.fn(), fetchRecentParams: jest.fn(), fetchEndpoint: jest.fn(),
    fetchSensitiveParamsForEndpoints: jest.fn(),
}))
jest.mock('../testing/api', () => ({
    fetchCategoryWiseScores: jest.fn(), fetchTestingDetails: jest.fn(),
    fetchSeverityInfoForIssues: jest.fn(), fetchSubCategoriesByTestSubTypes: jest.fn(),
}))
jest.mock('../threat_detection/api', () => ({}))
jest.mock('../argus_weekly_report/argusWeeklyReportData', () => ({ fetchArgusWeeklyReport: jest.fn() }))
jest.mock('../atlas_weekly_report/atlasWeeklyReportData', () => ({ riskLabel: () => null }))
jest.mock('../dashboard/agenticPostureShared', () => ({ riskBand: () => null }))
jest.mock('../weekly_report/styles.css', () => ({}))
jest.mock('./styles.css', () => ({}))
jest.mock('../../components/layouts/PageWithMultipleCards', () => ({ primaryAction, components }) =>
    <div>{primaryAction}{components}</div>)
jest.mock('../../components/progress/SpinnerCentered', () => () => null)
jest.mock('@shopify/polaris', () => ({
    Box: 'div', Text: 'span',
    Button: ({ children, onClick, disabled }) => <button disabled={disabled} onClick={onClick}>{children}</button>,
}))

const monday = Date.UTC(2026, 11, 7) / 1000
const next = monday + WEEK
const key = { apiCollectionId: 3, method: 'GET', url: '/orders' }

beforeEach(() => {
    jest.resetAllMocks()
    request.mockResolvedValue({ allowed: true, featureAccess: { ISSUES: 'READ' }, deniedActions: [] })
    window.DASHBOARD_MODE = 'LOCAL_DEPLOY'
    window.IS_SAAS = 'true'
    window.SCOPE_BASE_ROLE_MAPPING = { API: 'ADMIN' }
    window.SCOPE_ROLE_MAPPING = {}
    window.USER_ROLE = 'ADMIN'
    isApiSecurityCategory.mockReturnValue(true)
    func.checkForFeatureSaas.mockReturnValue(true)
    dashboardApi.fetchEndpointsCount.mockResolvedValue({ newCount: 20, oldCount: 19 })
    dashboardApi.fetchPostureSnapshot.mockResolvedValue({
        apiStatsEnd: { apisTestedInLookBackPeriod: 5 }, actionItemCounts: { sensitiveApis: 1 },
    })
    testingApi.fetchCategoryWiseScores.mockResolvedValue([{ pass: 3, fail: 1, skip: 3 }])
    testingApi.fetchSeverityInfoForIssues.mockResolvedValue({ severityInfo: { 3: { HIGH: 1 } } })
    testingApi.fetchSubCategoriesByTestSubTypes.mockResolvedValue({ subCategories: [{ name: 'AUTH', testName: 'Authentication' }] })
    issuesApi.fetchIssues.mockImplementation(async (skip, limit, status, collections, severities) => ({
        issues: [{ id: { apiInfoKey: key, testSubCategory: 'AUTH' }, severity: 'HIGH', testRunIssueStatus: 'OPEN', creationTime: monday }],
        openIssuesCount: severities.includes('HIGH') ? 1 : 0, fixedIssuesCount: severities.includes('LOW') ? 2 : 0, ignoredIssuesCount: 0,
    }))
    observeApi.loadRecentEndpoints.mockResolvedValue({ totalCount: 1, endpoints: [{ id: key, riskScore: 4.6 }] })
    observeApi.fetchRecentParams.mockResolvedValue({ data: { endpoints: [] } })
    observeApi.fetchSensitiveParamsForEndpoints.mockResolvedValue({ data: { endpoints: [] } })
})

test('requires the weekly flag and an API role, including after a product switch', () => {
    expect(apiWeeklyReportAccess().allowed).toBe(true)
    expect(func.checkForFeatureSaas).toHaveBeenCalledWith('ARGUS_WEEKLY_REPORT')
    window.SCOPE_BASE_ROLE_MAPPING = { AGENTIC: 'ADMIN', ENDPOINT: 'ADMIN' }
    expect(apiWeeklyReportAccess().allowed).toBe(false)
    window.SCOPE_BASE_ROLE_MAPPING.API = 'NO_ACCESS'
    expect(apiWeeklyReportAccess().allowed).toBe(false)
    window.SCOPE_BASE_ROLE_MAPPING = {}
    expect(apiWeeklyReportAccess().allowed).toBe(true)
    isApiSecurityCategory.mockReturnValue(false)
    expect(apiWeeklyReportAccess().allowed).toBe(false)
    isApiSecurityCategory.mockReturnValue(true)
    func.checkForFeatureSaas.mockReturnValue(false)
    expect(apiWeeklyReportAccess().allowed).toBe(false)
})

test('uses Monday windows, all discovery statuses and the current coverage denominator', async () => {
    dashboardApi.fetchEndpointsCount.mockResolvedValueOnce({ newCount: 10, oldCount: 9 })
    const report = await fetchApiWeeklyReport(monday, () => true)
    expect(report).toMatchObject({ inventory: 10, tests: 4, coverage: 25, weekEnd: next - 1, sensitive: 1 })
    expect(testingApi.fetchCategoryWiseScores).toHaveBeenCalledWith(monday, next - 1, 'API Security', 'testing')
    expect(observeApi.loadRecentEndpoints).toHaveBeenCalledWith(monday - 1, next, 0, 4, {}, {}, '')
    expect(report.findings.trend).toEqual(Array.from({ length: 8 }, (_, i) => ({ weekStart: monday - (7 - i) * WEEK, value: 3 })))
    expect(report.findings.top[0]).toMatchObject({ name: 'Authentication', days: 7 })
    expect(report.findings.newThisWeek).toMatchObject({ HIGH: 1, LOW: 2 })
    expect(issuesApi.fetchIssues.mock.calls.filter((args) => args[1] === 1).every((args) => args[9] - args[8] === WEEK)).toBe(true)
    const { container } = render(<ApiWeeklyReportPages report={report} />)
    expect(container.querySelectorAll('.awr-page')).toHaveLength(2)
    expect(container.querySelectorAll('svg rect')).toHaveLength(8)
    expect(screen.getByText('25%')).toBeTruthy()
})

test('deduplicates new parameters and matches sensitive types by collection, URL and method', async () => {
    const old = { ...key, method: 'POST' }
    observeApi.fetchRecentParams.mockResolvedValue({ data: { endpoints: [key, old, old] } })
    observeApi.fetchEndpoint.mockResolvedValue({ id: old, discoveredTimestamp: monday - 1, riskScore: 3 })
    observeApi.fetchSensitiveParamsForEndpoints.mockResolvedValue({ data: { endpoints: [
        { ...old, subType: { name: 'Payment' } }, { ...key, apiCollectionId: 4, subType: 'Other' },
    ] } })
    const report = await fetchApiWeeklyReport(monday, () => true)
    expect(observeApi.fetchEndpoint).toHaveBeenCalledTimes(1)
    expect(report.changes).toEqual([
        { ...key, change: 'New', risk: 'CRITICAL', sensitive: 'None' },
        { ...old, change: 'Updated', risk: 'MEDIUM', sensitive: 'Payment' },
    ])
})

test('only a successful zero selects the no-tests variant', async () => {
    testingApi.fetchCategoryWiseScores.mockResolvedValue([])
    const report = await fetchApiWeeklyReport(monday, () => true)
    const { container } = render(<ApiWeeklyReportPages report={report} />)
    expect(container.querySelectorAll('.awr-page')).toHaveLength(2)
    expect(screen.getByText('Schedule tests')).toBeTruthy()
    expect(issuesApi.fetchIssues).toHaveBeenCalledTimes(1)
})

test('unavailable testing or sensitive metrics never become zero', async () => {
    testingApi.fetchCategoryWiseScores.mockRejectedValue(new Error('Unavailable'))
    dashboardApi.fetchPostureSnapshot.mockResolvedValue({ actionItemCounts: { sensitiveApis: -1 } })
    const report = await fetchApiWeeklyReport(monday, () => true)
    expect(report).toMatchObject({ tests: null, sensitive: null, coverage: null })
    render(<ApiWeeklyReportPages report={report} />)
    expect(screen.queryByText('Schedule tests')).toBeNull()
})

const print = () => render(<MemoryRouter initialEntries={['/?category=API&week=2026-12-07']}><ApiWeeklyReportPrint /></MemoryRouter>)

test('the printer sees ready only when both authorized pages are rendered', async () => {
    const { container, unmount } = print()
    expect(window.__AKTO_REPORT_READY).toBe(false)
    await waitFor(() => expect(window.__AKTO_REPORT_READY).toBe(true))
    expect(container.querySelectorAll('.awr-page')).toHaveLength(2)
    unmount()
    expect(window.__AKTO_REPORT_READY).toBe(false)
})

test('a denied print URL fetches no data and never signals ready', () => {
    window.SCOPE_BASE_ROLE_MAPPING = { API: 'NO_ACCESS' }
    print()
    expect(dashboardApi.fetchPostureSnapshot).not.toHaveBeenCalled()
    expect(window.__AKTO_REPORT_READY).toBe(false)
})

test('a failed report cannot print the error page as a PDF', async () => {
    testingApi.fetchCategoryWiseScores.mockRejectedValue(new Error())
    testingApi.fetchSeverityInfoForIssues.mockRejectedValue(new Error())
    dashboardApi.fetchEndpointsCount.mockRejectedValue(new Error())
    print()
    await screen.findByText('Could not build the report: Weekly metrics are unavailable. Please try again.')
    expect(window.__AKTO_REPORT_READY).toBe(false)
})

test('manual download submits, polls and saves a PDF using the shared action', async () => {
    request.mockResolvedValueOnce({ allowed: true, roleName: 'DEVELOPER' }).mockResolvedValueOnce({ featureAccess: { ISSUES: 'READ' }, deniedActions: [] })
        .mockResolvedValueOnce({ jobId: 'job', status: 'IN_PROGRESS' })
        .mockResolvedValueOnce({ status: 'COMPLETED', pdf: btoa('%PDF-1.4') })
    const click = jest.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    window.URL.createObjectURL = jest.fn(() => 'blob:weekly')
    window.URL.revokeObjectURL = jest.fn()
    render(<ApiWeeklyReportView />)
    const button = await screen.findByText('Download PDF')
    await waitFor(() => expect(button.disabled).toBe(false))
    expect(screen.getAllByText(/Role: Developer/)).toHaveLength(2)
    jest.useFakeTimers()
    try {
        await act(async () => { fireEvent.click(button) })
        await act(async () => { jest.advanceTimersByTime(3000) })
        expect(request.mock.calls.map(([config]) => config.contextSource)).toEqual(['API', 'API', 'API', 'API'])
        expect(request.mock.calls.map(([config]) => [config.url, config.data])).toEqual([
            ['/api/weeklyReportAccess', {}], ['/api/fetchUserPermissions', {}],
            ['/api/downloadWeeklyReportPdf', {}], ['/api/downloadWeeklyReportPdf', { jobId: 'job' }],
        ])
        expect(click.mock.instances[0].download).toMatch(/^Akto-API-Security-Weekly-Report-.*\.pdf$/)
        expect(window.URL.revokeObjectURL).toHaveBeenCalledWith('blob:weekly')
    } finally {
        jest.useRealTimers()
        click.mockRestore()
    }
})

test('a missing trend week is distinct from an empty week', async () => {
    const getIssues = issuesApi.fetchIssues.getMockImplementation()
    issuesApi.fetchIssues.mockImplementation((...args) => {
        if (args[8] === monday - 2 * WEEK) return Promise.reject(new Error('Timeout'))
        if (args[8] === monday - WEEK) return Promise.resolve({ openIssuesCount: 0, fixedIssuesCount: 0, ignoredIssuesCount: 0 })
        return getIssues(...args)
    })
    const report = await fetchApiWeeklyReport(monday, () => true)
    expect(report.findings.trend.slice(-3).map((b) => b.value)).toEqual([null, 0, 3])
    render(<ApiWeeklyReportPages report={report} />)
    const bars = screen.getByLabelText('New vulnerabilities discovered over eight weeks').querySelectorAll('text')
    expect(Array.from(bars).slice(-3).map((bar) => bar.textContent)).toEqual(['–', '', '3'])
})

test('empty inventory and no test history do not imply a measured coverage percentage', async () => {
    dashboardApi.fetchEndpointsCount.mockResolvedValue({ newCount: 0, oldCount: 0 })
    observeApi.loadRecentEndpoints.mockResolvedValue({ totalCount: 0, endpoints: [] })
    testingApi.fetchCategoryWiseScores.mockResolvedValue([])
    testingApi.fetchTestingDetails.mockResolvedValue({ testingRuns: [] })
    const report = await fetchApiWeeklyReport(monday, () => true)
    expect(report.coverage).toBeNull()
    render(<ApiWeeklyReportPages report={report} />)
    expect(screen.getByText('No APIs in inventory at week end')).toBeTruthy()
    expect(screen.getByText('No prior run available')).toBeTruthy()
})

test('a change from an unverified or newly discovered endpoint is never labeled Updated', async () => {
    observeApi.fetchRecentParams.mockResolvedValue({ data: { endpoints: [{ ...key, method: 'POST' }] } })
    observeApi.fetchEndpoint.mockResolvedValue({ id: { ...key, method: 'POST' }, discoveredTimestamp: monday })
    const report = await fetchApiWeeklyReport(monday, () => true)
    expect(report.changes.map((item) => item.change)).toEqual(['New'])
})

const argusReport = {
    weekStart: monday, weekEnd: next - 1, score: { value: 0, delta: null }, agents: { total: 2, coveragePercent: 50 },
    redTeam: { testsRun: 2, testsRunLastWeek: 1, failed: 0, categories: [] },
    promptInjection: {}, guardrail: { trend: [{ weekStart: monday, blocked: 8 }], topPolicies: [], violations: 8 },
    findings: { top: [], newThisWeek: {}, open: {} },
}

test('the shared layout retains Argus branding and the blocked attacks chart', () => {
    const { container } = render(<ArgusWeeklyReportPages report={argusReport} />)
    expect(screen.getAllByText('Argus')).toHaveLength(2)
    expect(container.querySelectorAll('.awr-page')).toHaveLength(2)
    expect(screen.getByLabelText('Attacks blocked, last 8 weeks').textContent).toBe('8')
})

test('combined product access respects SaaS entitlements and the local development mode', () => {
    window.SCOPE_BASE_ROLE_MAPPING = { API: 'ADMIN', AGENTIC: 'ADMIN', ENDPOINT: 'ADMIN' }
    func.checkForFeatureSaas.mockImplementation((key) => key === 'ARGUS_WEEKLY_REPORT' || key === 'ENDPOINT_SECURITY')
    expect(weeklyReportAccess(PRODUCT_FEATURE.ARGUS).allowed).toBe(false)
    expect(weeklyReportAccess(PRODUCT_FEATURE.ATLAS).allowed).toBe(true)
    expect(apiWeeklyReportAccess().allowed).toBe(true)
    func.checkForFeatureSaas.mockReturnValue(false)
    expect(weeklyReportAccess(PRODUCT_FEATURE.ATLAS).allowed).toBe(false)
    expect(apiWeeklyReportAccess().allowed).toBe(false)
    window.IS_SAAS = 'false'
    expect(apiWeeklyReportAccess().allowed).toBe(true)
    expect(weeklyReportAccess(PRODUCT_FEATURE.ARGUS).allowed).toBe(true)
    window.SCOPE_BASE_ROLE_MAPPING.API = 'NO_ACCESS'
    expect(apiWeeklyReportAccess().allowed).toBe(false)
})

const atlasReport = {
    weekStart: monday, weekEnd: next - 1, score: { value: 0, delta: null },
    endpoints: { thisWeek: 12, lastWeek: 10, stale7d: 0 },
    discovery: { trend: [{ weekStart: monday, discovered: 9 }], agentsMcp: 2, agentsMcpLastWeek: 1,
        unsanctioned: 0, unsanctionedLastWeek: 0, newlyDiscovered: [], topUnapproved: [] },
    guardrail: { blocked: 1, blockedLastWeek: 0 },
    findings: { top: [], newThisWeek: {}, open: {} },
}

test('the shared layout retains Atlas branding and charts discovered tools', () => {
    const { container } = render(<AtlasWeeklyReportPages report={atlasReport} />)
    expect(screen.getAllByText('Atlas')).toHaveLength(2)
    expect(container.querySelectorAll('.awr-page')).toHaveLength(2)
    expect(screen.getByLabelText('AI tools discovered, last 8 weeks').textContent).toBe('9')
})

test('the server can deny a scoped admin before any report data loads', async () => {
    request.mockResolvedValue({ allowed: false })
    print()
    await waitFor(() => expect(window.__AKTO_REPORT_FAILED).toBe(true))
    expect(dashboardApi.fetchPostureSnapshot).not.toHaveBeenCalled()
    expect(window.__AKTO_REPORT_READY).toBe(false)
})

test('a failed permission lookup hides the view and download', async () => {
    request.mockRejectedValue(new Error())
    render(<ApiWeeklyReportView />)
    await screen.findByText('Could not check what you have access to. Please try again.')
    expect(screen.queryByText('Download PDF')).toBeNull()
    expect(testingApi.fetchCategoryWiseScores).not.toHaveBeenCalled()
})

test.each([
    ['ADMIN', 'MEMBER', 'NO_ACCESS', true, true, false],
    ['GUEST', undefined, 'THREAT_VIEWER', true, false, true],
    ['NO_ACCESS', 'DEVELOPER', 'ADMIN', false, true, true],
])('access follows each product role (%s, %s, %s)', (AGENTIC, ENDPOINT, API, argus, atlas, api) => {
    window.SCOPE_BASE_ROLE_MAPPING = { AGENTIC, ENDPOINT, API }
    expect(weeklyReportAccess(PRODUCT_FEATURE.ARGUS).allowed).toBe(argus)
    expect(weeklyReportAccess(PRODUCT_FEATURE.ATLAS).allowed).toBe(atlas)
    expect(apiWeeklyReportAccess().allowed).toBe(api)
})

const compliance = { total: 5, thisWeek: 2, frameworks: [{ label: 'SOC 2', total: 5, thisWeek: 2 }], categories: [] }

test.each([
    ['Argus', ArgusWeeklyReportPages, () => argusReport, 'Open issues by framework', 'Open issues by framework, all and this week'],
    ['Atlas', AtlasWeeklyReportPages, () => atlasReport, 'Violations by framework', 'Guardrail violations by framework, all and this week'],
])('%s shows compliance bars, hides them when empty and reports a failed request', (_, Pages, base, title, chartLabel) => {
    const { rerender } = render(<Pages report={{ ...base(), compliance }} />)
    const chart = screen.getByLabelText(chartLabel)
    expect(screen.getByText(title)).toBeTruthy()
    expect(chart.textContent).toContain('SOC 2')
    expect(chart.textContent).toContain('+2')
    expect(chart.textContent).toContain('Before this week')
    expect(chart.querySelector('.awr-cov-new').style.width).toBe('40%')

    rerender(<Pages report={{ ...base(), compliance: { total: 0, thisWeek: 0, frameworks: [], categories: [] } }} />)
    expect(screen.queryByText(title)).toBeNull()
    expect(screen.queryByText('Compliance data is unavailable.')).toBeNull()

    rerender(<Pages report={{ ...base(), compliance: null }} />)
    expect(screen.getByText('Compliance data is unavailable.')).toBeTruthy()
})

describe('Argus agent names in print', () => {
    let store
    const finding = { name: 'Prompt leak', apiCollectionId: -797611530, severity: 'HIGH', status: 'OPEN', openDays: 3 }
    const page = () => <MemoryRouter initialEntries={['/?category=AGENTIC&week=2026-12-07']}><ArgusWeeklyReport /></MemoryRouter>
    const advance = (ms) => act(async () => {
        jest.advanceTimersByTime(ms)
        for (let i = 0; i < 10; i++) await Promise.resolve()
    })
    const renderArgus = async (top) => {
        window.SCOPE_BASE_ROLE_MAPPING = { AGENTIC: 'ADMIN' }
        store = { collectionsMap: {} }
        PersistStore.mockImplementation((selector) => selector(store))
        PersistStore.getState = () => store
        fetchArgusWeeklyReport.mockResolvedValue({ ...argusReport, compliance, errors: {}, findings: { ...argusReport.findings, top } })
        const view = render(page())
        await advance(0)
        return view
    }
    beforeEach(() => jest.useFakeTimers())
    afterEach(() => jest.useRealTimers())

    test('the printer waits for the names', async () => {
        const { rerender } = await renderArgus([finding])
        expect(screen.getByText('Top open findings')).toBeTruthy()
        expect(window.__AKTO_REPORT_READY).toBe(false)
        store = { collectionsMap: { [finding.apiCollectionId]: 'vulnerable-mcp-kong.akto.io' } }
        rerender(page())
        await advance(0)
        expect(screen.getByText('vulnerable-mcp-kong.akto.io')).toBeTruthy()
        expect(window.__AKTO_REPORT_READY).toBe(true)
    })

    test('a missing name delays the printer only up to the cap and never prints an ID', async () => {
        await renderArgus([finding])
        await advance(19000)
        expect(window.__AKTO_REPORT_READY).toBe(false)
        await advance(1000)
        expect(window.__AKTO_REPORT_READY).toBe(true)
        expect(screen.getByText('Unknown agent')).toBeTruthy()
    })

    test('a report without findings does not wait for names', async () => {
        await renderArgus([])
        expect(window.__AKTO_REPORT_READY).toBe(true)
    })
})
