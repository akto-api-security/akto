import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { ActionList, Banner, Box, Button, HorizontalStack, Icon, Popover, VerticalStack } from '@shopify/polaris'
import { FileMinor, HideMinor, ViewMinor } from '@shopify/polaris-icons'
import func from '@/util/func'
import transform from '../../transform'
import { usePermissions } from '@/util/permissions'
import AllowedAction from '../../../../components/shared/AllowedAction'
import CreateNewCollectionModal from '../../api_collections/CreateNewCollectionModal'
import SequencesFlow from '../../api_collections/SequencesFlow'
import ServiceGraphView from '../../api_collections/ServiceGraphView'
import useDashboardAnalysis from '../../api_collections/useDashboardAnalysis'
import PageWithMultipleCards from '../../../../components/layouts/PageWithMultipleCards'
import SpinnerCentered from '../../../../components/progress/SpinnerCentered'
import TitleWithInfo from '../../../../components/shared/TitleWithInfo'
import InventoryTable, { exportAgents } from './InventoryTable'
import { fetchAgents, fetchInventory } from './inventoryApi'
import { inventoryAgentPath, paramsOf, platformColors, plural, viewOf } from './inventoryUtils'

const NAMED_PLATFORMS = 3
const ANALYZE_CANDIDATES = 50
const DEMO_COLLECTIONS = ['juice_shop_demo', 'vulnerable_apis', 'Default']
const VIEW = { table: 'table', sessions: 'sessions', graph: 'graph' }
const isAktoUser = () => Boolean(window.USER_NAME && window.USER_NAME.endsWith('akto.io'))

// Every agent and MCP server as one table. The charts and numbers on the other pages open it with their filter in the URL.
function AgentInventory() {
    const navigate = useNavigate()
    const location = useLocation()
    const [searchParams, setSearchParams] = useSearchParams()
    const [data, setData] = useState(null)
    const [loading, setLoading] = useState(true)
    const urlFilter = viewOf(searchParams)
    const filter = useMemo(() => urlFilter, [JSON.stringify(urlFilter)]) // eslint-disable-line react-hooks/exhaustive-deps
    // Chips removed inside the table keep the table's own Source and Posture filters.
    const editFilter = useCallback((nextFilter) => setSearchParams(paramsOf(nextFilter)), [setSearchParams])
    const { canCall } = usePermissions()
    const [moreActions, setMoreActions] = useState(false)
    const [view, setView] = useState(VIEW.table)
    const [createActive, setCreateActive] = useState(false)
    const [tableKey, setTableKey] = useState(0)
    const createCollectionModalActivatorRef = useRef()
    const { analyze, analysisModal } = useDashboardAnalysis()

    // The environment filter scopes the Source and Posture counts as well as the rows.
    useEffect(() => {
        let cancelled = false
        fetchInventory(filter.env)
            .then((inventory) => { if (!cancelled) setData(inventory) })
            .catch(() => { if (!cancelled) setData(null) })
            .finally(() => { if (!cancelled) setLoading(false) })
        return () => { cancelled = true }
    }, [filter.env])

    // The asset's back arrow returns to this exact view.
    const openAsset = useCallback((id, agentPage) => navigate(agentPage ? inventoryAgentPath(id) : `/dashboard/observe/inventory/${id}`, { state: { backUrl: location.pathname + location.search + location.hash } }), [navigate, location.pathname, location.search, location.hash])
    const colors = useMemo(() => (data ? platformColors(data.platforms) : {}), [data])

    const toggleView = (next) => setView(view === next ? VIEW.table : next)

    const analyzeInventory = async () => {
        try {
            const topBy = (sortKey) => fetchAgents({ sortKey, sortOrder: -1, skip: 0, limit: ANALYZE_CANDIDATES }).then((page) => page.agents)
            const candidates = (await Promise.all([topBy('endpoints'), topBy('risk')])).flat()
            const prepared = candidates
                .filter((agent) => !agent.deactivated && agent.tab !== 'GROUP' && agent.endpoints > 0 && !DEMO_COLLECTIONS.includes(agent.name))
                .map((agent) => ({
                    id: agent.id,
                    name: agent.name,
                    totalEndpoints: agent.endpoints || 0,
                    riskScore: agent.risk,
                    sensitiveData: (agent.sensitiveTypes || []).join(' ') || '-',
                    issues: transform.getIssuesListText(agent.issues || {}),
                }))
            analyze(prepared)
        } catch (error) {
            func.setToast(true, true, 'Failed to load the assets to analyze')
        }
    }

    const secondaryActions = (
        <HorizontalStack gap="2">
            <Popover
                active={moreActions}
                activator={<Button onClick={() => setMoreActions(!moreActions)} disclosure removeUnderline>More Actions</Button>}
                autofocusTarget="first-node"
                onClose={() => setMoreActions(false)}
            >
                <Popover.Pane fixed>
                    <ActionList
                        actionRole="menuitem"
                        onActionAnyItem={() => setMoreActions(false)}
                        sections={[
                            {
                                title: 'Export',
                                items: [{ content: 'Export as CSV', onAction: exportAgents, prefix: <Box><Icon source={FileMinor} /></Box> }],
                            },
                            isAktoUser() && {
                                title: 'Switch view',
                                items: [
                                    {
                                        content: view === VIEW.sessions ? 'Hide session explorer' : 'Display session explorer',
                                        onAction: () => toggleView(VIEW.sessions),
                                        prefix: <Box><Icon source={view === VIEW.sessions ? HideMinor : ViewMinor} /></Box>,
                                    },
                                    {
                                        content: view === VIEW.graph ? 'Hide graph view' : 'Display graph view',
                                        onAction: () => toggleView(VIEW.graph),
                                        prefix: <Box><Icon source={view === VIEW.graph ? HideMinor : ViewMinor} /></Box>,
                                    },
                                ],
                            },
                        ].filter(Boolean)}
                    />
                </Popover.Pane>
            </Popover>
            <AllowedAction allowed={canCall('api/chatAndStore')}><Button onClick={analyzeInventory}>Analyze Inventory</Button></AllowedAction>
            <AllowedAction allowed={canCall('api/createCollection') || canCall('api/createCustomCollection')}>
                <Button id="create-new-collection-popup" onClick={() => setCreateActive(true)}>Create new collection</Button>
            </AllowedAction>
        </HorizontalStack>
    )

    let body
    if (view === VIEW.sessions) {
        body = <SequencesFlow key="session-explorer" apiCollectionId={0} />
    } else if (view === VIEW.graph) {
        body = <ServiceGraphView key="graph-view" />
    } else if (loading) {
        body = <SpinnerCentered />
    } else if (!data) {
        body = <Banner status="critical" title="Couldn't load the inventory">Try again in a moment.</Banner>
    } else {
        body = (
            <VerticalStack gap="4">
                <InventoryTable key={tableKey} platforms={data.platforms} posture={data.posture} choices={data.filterChoices || {}} colors={colors} filter={filter} onFilter={editFilter} onOpen={openAsset} />
            </VerticalStack>
        )
    }

    // "Kubernetes, n8n, AWS Bedrock and others": the biggest named platforms, then the rest.
    const named = data ? data.platforms.filter((p) => p.name !== 'Other').slice(0, NAMED_PLATFORMS).map((p) => p.name) : []
    const subtitle = data && data.counts.total > 0
        ? `${plural(data.counts.total, 'agent')} across ${named.join(', ')}${data.platforms.length > named.length ? ' and others' : ''}. ${data.counts.high} have a risk score of 50 or more.`
        : undefined

    return (
        <>
        <PageWithMultipleCards
            title={
                <TitleWithInfo
                    titleText="Inventory"
                    tooltipContent="Every agent and MCP server Argus found in your traffic, with its risk, tools and last activity."
                />
            }
            subtitle={subtitle}
            isFirstPage
            primaryAction={<Button id="explore-mode-query-page" primary onClick={() => navigate('/dashboard/observe/query_mode')}>Explore mode</Button>}
            secondaryActions={secondaryActions}
            components={[
                <CreateNewCollectionModal
                    key="modal"
                    active={createActive}
                    setActive={setCreateActive}
                    createCollectionModalActivatorRef={createCollectionModalActivatorRef}
                    fetchData={() => setTableKey((key) => key + 1)}
                />,
                <Box key="body">{body}</Box>,
            ]}
        />
        {analysisModal}
        </>
    )
}

export default AgentInventory
