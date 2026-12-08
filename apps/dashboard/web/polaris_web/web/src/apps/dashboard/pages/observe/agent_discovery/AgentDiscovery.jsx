import { useCallback, useEffect, useMemo, useState } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { Banner, Box, Button, VerticalStack } from '@shopify/polaris'
import PageWithMultipleCards from '../../../components/layouts/PageWithMultipleCards'
import SpinnerCentered from '../../../components/progress/SpinnerCentered'
import TitleWithInfo from '../../../components/shared/TitleWithInfo'
import AskBar from '../../../components/shared/AskBar'
import { ARGUS_CHAT_SCOPE, ASK_ARGUS_PLACEHOLDER } from '../atlas/devices_employees/constants'
import { fetchDiscovery } from './discoveryApi'
import InventoryAnalytics from './inventory/InventoryAnalytics'
import { fetchInventory } from './inventory/inventoryApi'
import { inventoryAgentPath, openAssets, platformColors } from './inventory/inventoryUtils'

const CONNECT_PATH = '/dashboard/quick-start'

// Answers scroll inside this height, so the page below the bar does not move as the conversation grows.
const ASK_MAX_HEIGHT = '420px'

// Questions the discovery data can answer. There is no model or ownership data yet, so none asks about those.
const ASK_SUGGESTIONS = [
    'Which MCP servers are exposed to the internet?',
    'Which agents have no guardrail policy?',
    'Which unreviewed AI agents handle sensitive data?',
    'Which agents can delete data or read credentials?',
    "What's new since last week?",
]

// What exists, where, who owns it, how old and how active it is. Risk, what to fix and what changed are on the Posture page.
function AgentDiscovery() {
    const navigate = useNavigate()
    const location = useLocation()
    const [data, setData] = useState(null)
    // The to-do and changes numbers the chat answers from; the page itself does not need them.
    const [discovery, setDiscovery] = useState(null)
    const [loading, setLoading] = useState(true)
    const [askRequest, setAskRequest] = useState(null)

    useEffect(() => {
        let cancelled = false
        fetchInventory()
            .then((inventory) => { if (!cancelled) setData(inventory) })
            .catch(() => { if (!cancelled) setData(null) })
            .finally(() => { if (!cancelled) setLoading(false) })
        fetchDiscovery()
            .then((overview) => { if (!cancelled) setDiscovery(overview) })
            .catch(() => { if (!cancelled) setDiscovery(null) })
        return () => { cancelled = true }
    }, [])

    // A to-do's Ask Argus button on the Posture page opens this page with its question; it is asked once the chat has its data.
    useEffect(() => {
        const question = location.state?.ask
        if (!question || !discovery) return
        setAskRequest({ id: 1, question })
        navigate(location.pathname, { replace: true, state: null })
    }, [discovery]) // eslint-disable-line react-hooks/exhaustive-deps

    // Every number and chart opens the assets behind it; the asset's back arrow returns to this page.
    const showAssets = useCallback((filter) => openAssets(navigate, filter), [navigate])
    const openAsset = useCallback((id) => navigate(inventoryAgentPath(id), { state: { backUrl: location.pathname + location.search } }), [navigate, location.pathname, location.search])
    const colors = useMemo(() => (data ? platformColors(data.platforms) : {}), [data])

    let body
    if (loading) {
        body = <SpinnerCentered />
    } else if (!data) {
        body = <Banner status="critical" title="Couldn't load agent discovery">Try again in a moment.</Banner>
    } else if (data.counts.total === 0) {
        body = (
            <Banner
                status="info"
                title="No agents found yet"
                action={{ content: 'Connect an agent platform', onAction: () => navigate(CONNECT_PATH) }}
            >
                Argus finds agents, MCP servers and tools from the traffic it sees.
            </Banner>
        )
    } else {
        body = (
            <VerticalStack gap="4">
                {/* The chat gets the discovery data, so its answers match the numbers in the app. */}
                {discovery && (
                    <AskBar label="Ask Argus" placeholder={ASK_ARGUS_PLACEHOLDER} suggestions={ASK_SUGGESTIONS} chatScope={ARGUS_CHAT_SCOPE}
                        chatData={discovery} request={askRequest} maxResultsHeight={ASK_MAX_HEIGHT} suggestionsLabel="" />
                )}
                <InventoryAnalytics data={data} colors={colors} onFilter={showAssets} onOpen={openAsset} />
            </VerticalStack>
        )
    }

    return (
        <PageWithMultipleCards
            title={
                <TitleWithInfo
                    titleText="Overview"
                    tooltipContent="The agents, MCP servers and tools Argus found in your traffic: where they are, who owns them, how old and how active they are."
                />
            }
            isFirstPage
            primaryAction={<Button primary onClick={() => navigate(CONNECT_PATH)}>Connect agent platform</Button>}
            components={[<Box key="body"><VerticalStack gap="4">{body}</VerticalStack></Box>]}
        />
    )
}

export default AgentDiscovery
