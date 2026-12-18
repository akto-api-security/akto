import { useWeeklyReportAccess } from '../../weekly_report/useWeeklyReportAccess'
import { useCallback, useEffect, useMemo, useReducer, useState } from 'react'
import { useNavigate, useSearchParams } from 'react-router-dom'
import { Box, Button, HorizontalGrid, HorizontalStack, Text, VerticalStack } from '@shopify/polaris'
import { NoteMajor, RefreshMajor } from '@shopify/polaris-icons'
import { produce } from 'immer'
import PageWithMultipleCards from '../../../components/layouts/PageWithMultipleCards'
import DateRangeFilter from '../../../components/layouts/DateRangeFilter'
import SpinnerCentered from '../../../components/progress/SpinnerCentered'
import PostureDrillFlyout from '../PostureDrillFlyout'
import func from '@/util/func'
import { weeklyReportAccess, PRODUCT_FEATURE } from '../../weekly_report/shared'
import values from '@/util/values'
import postureDataSource from './postureDataSource'
import EnvironmentTabs from './overview/EnvironmentTabs'
import PostureScoreCard from './overview/PostureScoreCard'
import KpiGrid from './overview/KpiGrid'
import HighestRiskAgentsTable from './overview/HighestRiskAgentsTable'
// import RiskByDomainSection from './overview/RiskByDomainSection'
import InsightCardsSection from './overview/InsightCardsSection'
import ChangesSinceLastWeekSection from './overview/ChangesSinceLastWeekSection'
import dashboardApi from '../api'
import { usePermissions } from '@/util/permissions'
import AllowedAction from '../../../components/shared/AllowedAction'
import { useSnoozed } from '../../observe/agent_discovery/discoveryApi'
import TodoCard from '../../observe/agent_discovery/TodoCard'
import { fetchInventory } from '../../observe/agent_discovery/inventory/inventoryApi'
import { ALL_ASSETS_URL, INVENTORY_PATH, openAssets, platformColors } from '../../observe/agent_discovery/inventory/inventoryUtils'
import PostureMixCard from './overview/PostureMixCard'
import QuietIdentitiesCard from './overview/QuietIdentitiesCard'
import RiskyCombinationsSection from './overview/RiskyCombinationsSection'

function SectionHeading({ title, description, action }) {
    return (
        <HorizontalStack align="space-between" blockAlign="end">
            <VerticalStack gap="1">
                <Text variant="headingMd">{title}</Text>
                {description && <Text variant="bodySm" color="subdued">{description}</Text>}
            </VerticalStack>
            {action}
        </HorizontalStack>
    )
}

function Section({ title, description, action, children }) {
    return (
        <VerticalStack gap="4">
            <SectionHeading title={title} description={description} action={action} />
            {children}
        </VerticalStack>
    )
}

// Drills that page through agents show 10 rows per page; the rest keep the flyout's default.
const DRILL_PAGE_SIZE = { highRiskAgents: 10, postureScore: 10 }
const REGENERATE_POLL_MS = 5000
const POLICIES_PATH = '/dashboard/guardrails/policies'
const VIOLATIONS_PATH = '/dashboard/guardrails/violations'
const ISSUES_PATH = '/dashboard/issues'
const IDENTITIES_PATH = '/dashboard/nhi/identities'
// The Ask Argus bar lives on the Overview page; a to-do's Ask Argus button opens it there with the question.
const OVERVIEW_PATH = '/dashboard/observe/agent-discovery'

const DEFAULT_DATE_RANGE = func.getDefaultDateRange(values.ranges[3]) // "Last 30 days" by default; "All time" for selected accounts

function dateRangeFromSearchParams(searchParams) {
    const sinceParam = searchParams.get('since')
    const untilParam = searchParams.get('until')
    if (sinceParam == null || untilParam == null) return null
    const sinceTs = parseInt(sinceParam, 10)
    const untilTs = parseInt(untilParam, 10)
    if (Number.isNaN(sinceTs) || Number.isNaN(untilTs)) return null
    return { title: 'Custom', alias: 'custom', period: { since: new Date(sinceTs * 1000), until: new Date(untilTs * 1000) } }
}

function AgenticPosture() {
    const weeklyReportAllowed = useWeeklyReportAccess('AGENTIC', weeklyReportAccess(PRODUCT_FEATURE.ARGUS).allowed)
    const navigate = useNavigate()
    const { canCall, canOpen } = usePermissions()
    const [searchParams, setSearchParams] = useSearchParams()
    const [currDateRange, dispatchCurrDateRange] = useReducer(
        produce((draft, action) => func.dateRangeReducer(draft, action)),
        searchParams,
        (sp) => dateRangeFromSearchParams(sp) || DEFAULT_DATE_RANGE
    )
    const [pageData, setPageData] = useState({})
    const [loading, setLoading] = useState(true)
    const [selectedEnv, setSelectedEnv] = useState(() => searchParams.get('env') || 'all')
    const [regenerating, setRegenerating] = useState(false)
    const [refreshKey, setRefreshKey] = useState(0)
    const [insightCards, setInsightCards] = useState([])
    const [insightSummaries, setInsightSummaries] = useState({})
    const [insightSummariesLoading, setInsightSummariesLoading] = useState(false)
    // The discovery and inventory numbers load apart from the posture summary, so a slow one never holds the page up.
    const [discovery, setDiscovery] = useState(null)
    const [inventory, setInventory] = useState(null)
    const [governanceLoading, setGovernanceLoading] = useState(true)
    const snoozed = useSnoozed()

    const getTimeEpoch = (key) => Math.floor(Date.parse(currDateRange.period[key]) / 1000)

    const drillState = useMemo(() => {
        const drillId = searchParams.get('drill')
        if (!drillId) return null
        return { drillId, path: searchParams.get('path') || '' }
    }, [searchParams])

    useEffect(() => {
        const since = String(getTimeEpoch('since'))
        const until = String(getTimeEpoch('until'))
        if (searchParams.get('since') === since && searchParams.get('until') === until
            && searchParams.get('env') === selectedEnv) return
        const next = new URLSearchParams(searchParams)
        next.set('since', since)
        next.set('until', until)
        next.set('env', selectedEnv)
        setSearchParams(next, { replace: true })
    }, [currDateRange, selectedEnv]) // eslint-disable-line react-hooks/exhaustive-deps

    const openDrill = (drillId, path = '') => {
        const next = new URLSearchParams(searchParams)
        next.set('drill', drillId)
        if (path) next.set('path', path); else next.delete('path')
        setSearchParams(next, { replace: true })
    }
    const navigateDrill = (state) => openDrill(state.drillId, state.path)
    const closeDrill = () => {
        const next = new URLSearchParams(searchParams)
        next.delete('drill')
        next.delete('path')
        setSearchParams(next, { replace: true })
    }

    const fetchArgusDrill = useCallback(
        (drillId, path, startTimestamp, endTimestamp, skip, limit) =>
            dashboardApi.fetchArgusPostureDrill(drillId, path, startTimestamp, endTimestamp, selectedEnv, skip, limit),
        [selectedEnv]
    )

    useEffect(() => {
        let cancelled = false
        async function load() {
            setLoading(true)
            try {
                const startTimestamp = getTimeEpoch('since')
                const endTimestamp = getTimeEpoch('until')
                const [summaryResp, cards] = await Promise.all([
                    postureDataSource.fetchPostureSummary(startTimestamp, endTimestamp, selectedEnv),
                    postureDataSource.fetchInsightCards(startTimestamp, endTimestamp),
                ])
                if (!cancelled) {
                    setPageData(summaryResp || {})
                    setInsightCards(cards)
                }
            } catch (error) {
                console.error('Error fetching posture data:', error)
                if (!cancelled) {
                    setPageData({})
                    setInsightCards([])
                }
            } finally {
                if (!cancelled) setLoading(false)
            }
        }
        load()
        return () => { cancelled = true }
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [currDateRange, selectedEnv, refreshKey])

    // To-dos, the posture mix, combinations and quiet identities, for the selected environment.
    useEffect(() => {
        let cancelled = false
        async function loadGovernance() {
            setGovernanceLoading(true)
            const startTimestamp = getTimeEpoch('since')
            const endTimestamp = getTimeEpoch('until')
            const [discoveryResp, inventoryResp] = await Promise.all([
                canCall('api/fetchArgusDiscoveryOverview')
                    ? dashboardApi.fetchArgusDiscoveryOverview(startTimestamp, endTimestamp, selectedEnv).catch((error) => { console.error('fetchArgusDiscoveryOverview failed:', error); return null })
                    : null,
                canCall('api/fetchArgusInventory')
                    ? fetchInventory(selectedEnv).catch((error) => { console.error('fetchArgusInventory failed:', error); return null })
                    : null,
            ])
            if (cancelled) return
            setDiscovery(discoveryResp)
            setInventory(inventoryResp)
            setGovernanceLoading(false)
        }
        loadGovernance()
        return () => { cancelled = true }
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [currDateRange, selectedEnv, refreshKey])

    // Resume polling if a regeneration was already running when the page opened.
    useEffect(() => {
        dashboardApi.fetchArgusPostureRegenerateStatus()
            .then((status) => { if (status && status.running) setRegenerating(true) })
            .catch(() => {})
    }, [])

    useEffect(() => {
        if (!regenerating) return
        const timer = setInterval(async () => {
            try {
                const status = await dashboardApi.fetchArgusPostureRegenerateStatus()
                if (!status || status.running) return
                setRegenerating(false)
                if (status.error) {
                    func.setToast(true, true, 'Posture regeneration failed')
                } else {
                    func.setToast(true, false, 'Posture dashboard regenerated')
                    setRefreshKey((k) => k + 1)
                }
            } catch (error) {
                console.error('Error polling posture regeneration:', error)
            }
        }, REGENERATE_POLL_MS)
        return () => clearInterval(timer)
    }, [regenerating])

    const regenerate = async () => {
        try {
            const resp = await dashboardApi.triggerArgusPostureRegenerate()
            setRegenerating(true)
            func.setToast(true, false, resp && resp.status === 'ALREADY_RUNNING'
                ? 'Regeneration already in progress'
                : 'Regenerating posture dashboard, this can take a few minutes')
        } catch (error) {
            func.setToast(true, true, 'Could not start regeneration')
        }
    }

    // Deliberately its own effect, not folded into the cards load above: each card's AI summary
    // can take a few seconds on a cache miss and must never hold up the (fast, Java-only) card
    // data itself.
    useEffect(() => {
        let cancelled = false
        async function loadSummaries() {
            setInsightSummariesLoading(true)
            setInsightSummaries({})
            try {
                const startTimestamp = getTimeEpoch('since')
                const endTimestamp = getTimeEpoch('until')
                const summaries = await postureDataSource.fetchInsightCardSummaries(startTimestamp, endTimestamp)
                if (!cancelled) setInsightSummaries(summaries)
            } finally {
                if (!cancelled) setInsightSummariesLoading(false)
            }
        }
        loadSummaries()
        return () => { cancelled = true }
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [currDateRange])

    // Highest-risk rows carry a real ApiCollection id as groupKey, which is what the detail page is keyed by.
    const openAgent = (collectionId) => navigate(`/dashboard/agentic-posture/agent/${encodeURIComponent(collectionId)}`)
    const openKpiLink = (kpi) => { if (kpi.linkGroupKey) openAgent(kpi.linkGroupKey) }

    // Every number here opens the assets behind it, in the environment this page is showing.
    const envFilter = selectedEnv && selectedEnv !== 'all' ? { env: selectedEnv } : {}
    const showAssets = (filter = {}) => openAssets(navigate, { ...filter, ...envFilter })
    const colors = useMemo(() => (inventory ? platformColors(inventory.platforms) : {}), [inventory])
    const reloadGovernance = () => setRefreshKey((k) => k + 1)

    // Where the fix is made: policies for coverage, the asset itself when there is one, else the assets the count is of.
    const reviewTodo = (todo) => {
        if (todo.id === 'coverage') navigate(POLICIES_PATH)
        else if (todo.count === 1) openAgent(todo.assets[0].id)
        else showAssets({ flag: todo.flag, type: todo.type })
    }
    const openTodoAssets = (todo, chip) => showAssets({ flag: (chip || todo).flag, type: (chip || todo).type })
    // Each change count opens the assets, issues, violations or policies it counts.
    const openChange = (row) => {
        switch (row.id) {
            case 'newAgents': return showAssets({ flag: 'new' })
            case 'newTools': return showAssets({ flag: 'newTools' })
            case 'newPrivilegedTools': return showAssets({ flag: 'newPrivilegedTools' })
            case 'newFindings':
            case 'resolvedFindings': return navigate(ISSUES_PATH)
            case 'maliciousEvents': return navigate(VIOLATIONS_PATH)
            case 'policiesChanged': return navigate(POLICIES_PATH)
            case 'postureScoreChange': return openDrill('postureScore')
            default: return undefined
        }
    }
    const askAboutTodo = (todo) => navigate(OVERVIEW_PATH, { state: { ask: `Explain this and how to fix it: ${todo.title}` } })
    // The critical combinations (exposed with dangerous tools, shadow AI with sensitive data) are the dangerous paths; the rest are risky combinations.
    const criticalCombos = inventory ? inventory.combos.filter((combo) => combo.tone === 'critical') : []
    const riskyCombos = inventory ? inventory.combos.filter((combo) => combo.tone !== 'critical') : []

    // Shadow AI and unreviewed MCP servers are governance numbers, so they sit with the other KPI tiles.
    const governanceKpis = useMemo(() => {
        if (!discovery) return []
        const { shadowAi, mcpServers } = discovery.kpis
        const shadowNote = shadowAi.value === 0 ? ['None found', 'success']
            : shadowAi.sensitive > 0 ? [`${shadowAi.sensitive.toLocaleString()} with sensitive data`, 'critical']
            : ['None with sensitive data seen', 'warning']
        return [
            {
                id: 'shadowAi', label: 'Shadow AI', value: shadowAi.value, footnote: 'unreviewed, with a risk signal',
                secondaryFootnote: shadowNote[0], secondaryTone: shadowNote[1], filter: { flag: 'shadow' },
            },
            {
                id: 'unreviewedMcp', label: 'Unreviewed MCP Servers', value: mcpServers.unreviewed, footnote: `of ${mcpServers.value.toLocaleString()} MCP servers`,
                secondaryFootnote: mcpServers.unreviewed > 0 ? 'Nobody has approved or rejected them' : 'All reviewed',
                secondaryTone: mcpServers.unreviewed > 0 ? 'warning' : 'success', filter: { flag: 'unreviewed', type: 'MCP Server' },
            },
        ]
    }, [discovery])
    const openTodos = discovery ? discovery.todos.filter((todo) => !snoozed.isSnoozed(todo.id)) : []

    // Highest-risk rows carry a real ApiCollection id as groupKey, so they open the collection page.

    const topbar = (
        <VerticalStack gap="4">
            <Box maxWidth="560px">
                <Text variant="bodyMd" color="subdued">
                    What agents exist, which ones are risky, why, and what changed — across every AI agent Argus has discovered.
                </Text>
            </Box>
            <EnvironmentTabs environments={pageData.environments} selected={selectedEnv} onSelect={setSelectedEnv} />
        </VerticalStack>
    )

    const pageBody = (
        <VerticalStack gap="6">
            {topbar}

            <Section title="Posture Summary" description="What Argus has found across your AI agent fleet this week.">
                {/* gap matches KpiGrid's own gap="3" (12px) so the space between the Posture
                    Score card and the KPI grid reads the same as the space between KPI tiles
                    themselves — was hardcoded to 16px before, which didn't match. */}
                <div style={{ display: 'flex', gap: '12px', alignItems: 'stretch', flexWrap: 'wrap' }}>
                    {/* display:grid (not flex) on these single-child wrappers: CSS Grid's
                        default alignment is "stretch" on BOTH axes, so the child (Card / the KPI
                        grid) fills the wrapper's full width and height. Flexbox only stretches
                        the cross axis by default — the Card was rendering 4px narrower than its
                        own wrapper because Card doesn't accept a style/width prop to fix that
                        directly, so a plain "display:flex" wrapper wasn't enough. */}
                    <div style={{ flex: '1 1 280px', minWidth: '280px', display: 'grid' }}>
                        <PostureScoreCard postureScore={pageData.postureScore} onOpenBreakdown={() => openDrill('postureScore')} />
                    </div>
                    <div style={{ flex: '2.4 1 560px', minWidth: '320px', display: 'grid' }}>
                        <KpiGrid kpis={pageData.kpis} extraKpis={governanceKpis} onOpenLink={openKpiLink} onOpenDrill={openDrill}
                            onOpenRoute={(route) => (route === ALL_ASSETS_URL ? showAssets() : navigate(route))} onOpenAssets={showAssets} />
                    </div>
                </div>
            </Section>

            <Section
                title="Highest-Risk Agents"
                description="Ranked by blast radius — privilege held, data reached, and controls missing."
                action={<Button onClick={() => (canOpen(INVENTORY_PATH) ? showAssets({ flag: 'atRisk' }) : openDrill('highRiskAgents'))}>View all agents</Button>}
            >
                <HighestRiskAgentsTable agents={pageData.highestRiskAgents} onOpenAgent={openAgent} />
            </Section>

            {(governanceLoading || discovery || inventory) && (
                <Section title="What to do first" description="Most severe first, from what Argus has seen in your traffic.">
                    {governanceLoading && !discovery && !inventory ? (
                        <Box padding="8"><SpinnerCentered /></Box>
                    ) : (
                        <HorizontalGrid columns={discovery && inventory ? { xs: 1, lg: ['twoThirds', 'oneThird'] } : 1} gap="4">
                            {discovery && (
                                <TodoCard
                                    showHeader={false}
                                    todos={openTodos}
                                    snoozedCount={discovery.todos.length - openTodos.length}
                                    onReview={reviewTodo}
                                    onOpenAsset={(asset) => openAgent(asset.id)}
                                    onOpenAssets={openTodoAssets}
                                    onAsk={askAboutTodo}
                                    onSnooze={(todo) => snoozed.snooze(todo.id)}
                                    onShowSnoozed={snoozed.clear}
                                />
                            )}
                            {inventory && (
                                <VerticalStack gap="4">
                                    <PostureMixCard counts={inventory.counts} posture={inventory.posture} onOpen={showAssets} />
                                    <QuietIdentitiesCard quiet={inventory.quiet} generatedAt={inventory.generatedAt} onIdentities={() => navigate(IDENTITIES_PATH)} onRevoked={reloadGovernance} />
                                </VerticalStack>
                            )}
                        </HorizontalGrid>
                    )}
                </Section>
            )}

            <Section title="Insights" description="Red-team, guardrail activity, and observability — the account-wide picture, each with an AI summary.">
                <InsightCardsSection cards={insightCards} summaries={insightSummaries} summariesLoading={insightSummariesLoading} onOpenRoute={navigate} onOpenDrill={openDrill} />
            </Section>

            {inventory && (
                <Section title="Risky Combinations" description="One risk factor is common. These agents have several at once.">
                    <RiskyCombinationsSection combos={riskyCombos} colors={colors} onFilter={showAssets} emptyText="No other agent has several risk factors at once." />
                </Section>
            )}

            {inventory && (
                <Section
                    title="Dangerous Execution Paths"
                    description="Agents where open or unreviewed access meets sensitive data or destructive tools: the paths most worth closing first."
                >
                    <RiskyCombinationsSection combos={criticalCombos} colors={colors} onFilter={showAssets} emptyText="No agent combines open or unreviewed access with sensitive data or destructive tools." />
                </Section>
            )}

            <Section title="Changes Since Last Week" description="What's new in the environment — this is what keeps posture operational, not a static snapshot.">
                <ChangesSinceLastWeekSection changesThisWeek={pageData.changesThisWeek} onOpenRow={openChange} />
            </Section>
        </VerticalStack>
    )

    return (
        <Box>
            {loading ? (
                <Box padding="8">
                    <SpinnerCentered />
                </Box>
            ) : (
                <PageWithMultipleCards
                    title={<Text variant="headingLg">Posture Overview</Text>}
                    isFirstPage={true}
                    components={[<Box key="body">{pageBody}</Box>]}
                    secondaryActions={
                        <HorizontalStack gap="2">
                            {weeklyReportAllowed && (
                                <Button icon={NoteMajor} onClick={() => navigate('/dashboard/agentic-posture/weekly-report')}>Weekly report</Button>
                            )}
                            <AllowedAction allowed={canCall('api/triggerArgusPostureRegenerate')}><Button icon={RefreshMajor} onClick={regenerate} loading={regenerating} disabled={regenerating}>Regenerate</Button></AllowedAction>
                        </HorizontalStack>
                    }
                    primaryAction={
                        <DateRangeFilter
                            initialDispatch={currDateRange}
                            dispatch={(dateObj) => dispatchCurrDateRange({
                                type: 'update', period: dateObj.period, title: dateObj.title, alias: dateObj.alias,
                            })}
                        />
                    }
                />
            )}
            <PostureDrillFlyout
                drillState={drillState}
                onNavigate={navigateDrill}
                onClose={closeDrill}
                startTimestamp={getTimeEpoch('since')}
                endTimestamp={getTimeEpoch('until')}
                rootLabel="Posture overview"
                filterStatePrefix="agentic-posture-drill"
                fetchDrill={fetchArgusDrill}
                ctaInFooter={true}
                pageSize={DRILL_PAGE_SIZE[drillState?.drillId] || 20}
                hideTotalBadge={drillState?.drillId === 'highRiskAgents' && !drillState?.path}
            />
        </Box>
    )
}

export default AgenticPosture
