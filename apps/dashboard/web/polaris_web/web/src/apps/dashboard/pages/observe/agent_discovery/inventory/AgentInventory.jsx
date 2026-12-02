import { useCallback, useEffect, useMemo, useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { Banner, Box, VerticalStack } from '@shopify/polaris'
import PageWithMultipleCards from '../../../../components/layouts/PageWithMultipleCards'
import SpinnerCentered from '../../../../components/progress/SpinnerCentered'
import TitleWithInfo from '../../../../components/shared/TitleWithInfo'
import InventoryTable from './InventoryTable'
import { fetchInventory } from './inventoryApi'
import { inventoryAgentPath, paramsOf, platformColors, plural, viewOf } from './inventoryUtils'

const NAMED_PLATFORMS = 3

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
    const openAsset = useCallback((id) => navigate(inventoryAgentPath(id), { state: { backUrl: location.pathname + location.search } }), [navigate, location.pathname, location.search])
    const colors = useMemo(() => (data ? platformColors(data.platforms) : {}), [data])

    let body
    if (loading) {
        body = <SpinnerCentered />
    } else if (!data) {
        body = <Banner status="critical" title="Couldn't load the inventory">Try again in a moment.</Banner>
    } else {
        body = (
            <VerticalStack gap="4">
                <InventoryTable platforms={data.platforms} posture={data.posture} choices={data.filterChoices || {}} colors={colors} filter={filter} onFilter={editFilter} onOpen={openAsset} />
            </VerticalStack>
        )
    }

    // "Kubernetes, n8n, AWS Bedrock and others": the biggest named platforms, then the rest.
    const named = data ? data.platforms.filter((p) => p.name !== 'Other').slice(0, NAMED_PLATFORMS).map((p) => p.name) : []
    const subtitle = data && data.counts.total > 0
        ? `${plural(data.counts.total, 'agent')} across ${named.join(', ')}${data.platforms.length > named.length ? ' and others' : ''}. ${data.counts.high} have a risk score of 50 or more.`
        : undefined

    return (
        <PageWithMultipleCards
            title={
                <TitleWithInfo
                    titleText="Inventory"
                    tooltipContent="Every agent and MCP server Argus found in your traffic, with its risk, tools and last activity."
                />
            }
            subtitle={subtitle}
            isFirstPage
            components={[<Box key="body">{body}</Box>]}
        />
    )
}

export default AgentInventory
