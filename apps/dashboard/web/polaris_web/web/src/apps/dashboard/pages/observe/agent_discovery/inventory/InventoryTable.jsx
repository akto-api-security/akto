import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Badge, Box, Button, HorizontalStack, IndexFiltersMode, ProgressBar, Tag, Text, VerticalStack } from '@shopify/polaris'
import func from '@/util/func'
import GithubServerTable from '../../../../components/tables/GithubServerTable'
import TableStore from '../../../../components/tables/TableStore'
import useCollectionBulkActions from '../../api_collections/useCollectionBulkActions'
import RunTest from '../../api_collections/RunTest'
import { SERVER_TABS } from '../../api_collections/ApiCollections'
import collectionApi from '../../api_collections/api'
import observeApi from '../../api'
import { getDashboardCategory, mapLabel } from '../../../../../main/labelHelper'
import transform from '../../transform'
import { CellType } from '../../../../components/tables/rows/GithubRow'
import Dot from './Dot'
import AgentLogo from './AgentLogo'
import { fetchAgents } from './inventoryApi'
import { ACCESS_TYPE_ACCOUNTS, TABLE_STATE_KEY, ago, createdOn, filterChips, plural } from './inventoryUtils'

const HIGH_RISK_AT = 50
const RISK_BAR_WIDTH = '72px'
const PAGE_LIMIT = 25
const EXPORT_PAGE = 500

// textValue is what the CSV export writes where the cell is a component.
// From Test coverage on, these are the columns the old Collections page had.
const columns = [
    // The asset's logo, as on the Collections page and the Atlas inventory.
    { title: '', text: '', value: 'iconComp', isText: CellType.TEXT, boxWidth: '24px' },
    { title: 'Asset', text: 'Asset', value: 'nameComp', textValue: 'assetText' },
    { title: 'Source', text: 'Source', value: 'sourceComp', textValue: 'platform', filterKey: 'platform' },
    { title: 'Owning teams', text: 'Owning teams', value: 'teamsComp', textValue: 'teamsText' },
    { title: 'Total components', text: 'Total components', value: 'componentsComp', textValue: 'componentsText', tooltipContent: 'Every endpoint of the collection, tools included. The privileged tools are counted beside it.' },
    { title: 'Risk score', text: 'Risk score', value: 'riskComp', textValue: 'risk' },
    { title: 'Test coverage', text: 'Test coverage', value: 'coverageText', tooltipContent: 'Percentage of endpoints tested successfully in the last 30 days' },
    { title: 'Issues', text: 'Issues', value: 'issuesComp', textValue: 'issuesText', tooltipContent: 'Severity and count of open issues' },
    { title: 'Sensitive data', text: 'Sensitive data', value: 'sensitiveComp', textValue: 'sensitiveText', tooltipContent: 'Types of sensitive data seen in its traffic' },
    { title: 'Collection tags', text: 'Collection tags', value: 'tagsComp', textValue: 'tagsText', tooltipContent: 'Tags that describe the collection, such as its environment' },
    ...(ACCESS_TYPE_ACCOUNTS.includes(Number(window.ACTIVE_ACCOUNT)) ? [{ title: 'Access Type', text: 'Access Type', value: 'accessTypeText', textValue: 'accessTypeText', isText: CellType.TEXT }] : []),
    { title: 'Policies', text: 'Policies', value: 'policiesComp', textValue: 'policies' },
    { title: 'Created', text: 'Created', value: 'createdText' },
    { title: 'Last used', text: 'Last used', value: 'seenComp', textValue: 'seenText' },
    { title: 'Last tested', text: 'Last tested', value: 'testedText', tooltipContent: 'When one of its endpoints was last tested' },
    { title: 'Description', text: 'Description', value: 'descriptionComp', textValue: 'description' },
    { title: 'Out of testing scope', text: 'Out of testing scope', value: 'scopeText', tooltipContent: 'Whether the collection is excluded from testing' },
]

// columnIndex is the column's position, counting the leading one.
const columnOf = (value) => columns.findIndex((column) => column.value === value) + 1
// Every column sorts both ways, from its header or the Sort menu; the first label is the descending one.
const sortPair = (label, sortKey, column, [descending, ascending]) => [
    { label, value: `${sortKey} desc`, directionLabel: descending, sortKey, columnIndex: columnOf(column) },
    { label, value: `${sortKey} asc`, directionLabel: ascending, sortKey, columnIndex: columnOf(column) },
]
const ALPHABETICAL = ['Z-A', 'A-Z']
const RECENCY = ['Most recent', 'Least recent']
// The first option is the default sort: the riskiest assets first.
const sortOptions = [
    ...sortPair('Risk score', 'risk', 'riskComp', ['Highest first', 'Lowest first']),
    ...sortPair('Asset', 'name', 'nameComp', ALPHABETICAL),
    ...sortPair('Source', 'platform', 'sourceComp', ALPHABETICAL),
    ...sortPair('Owning teams', 'teams', 'teamsComp', ALPHABETICAL),
    ...sortPair('Total components', 'endpoints', 'componentsComp', ['Most', 'Fewest']),
    ...sortPair('Test coverage', 'coverage', 'coverageText', ['Highest first', 'Lowest first']),
    ...sortPair('Issues', 'issues', 'issuesComp', ['Most severe', 'Least severe']),
    ...sortPair('Sensitive data', 'sensitive', 'sensitiveComp', ['Most types', 'Fewest types']),
    ...sortPair('Collection tags', 'tags', 'tagsComp', ['Most tags', 'Fewest tags']),
    ...sortPair('Access Type', 'accessType', 'accessTypeText', ALPHABETICAL),
    ...sortPair('Policies', 'policies', 'policiesComp', ['Most', 'Fewest']),
    ...sortPair('Created', 'createdTs', 'createdText', ['Newest', 'Oldest']),
    ...sortPair('Last used', 'seenTs', 'seenComp', RECENCY),
    ...sortPair('Last tested', 'lastTestedTs', 'testedText', RECENCY),
    ...sortPair('Description', 'description', 'descriptionComp', ALPHABETICAL),
    ...sortPair('Out of testing scope', 'outOfScope', 'scopeText', ['Yes first', 'No first']),
].filter((option) => option.columnIndex > 0)

// A column sorts from its header when it has a sort option.
const headers = columns.map((column, index) => ({ ...column, sortActive: sortOptions.some((option) => option.columnIndex === index + 1) }))

// What the filters that take a fixed set of values offer, and how a chosen value reads.
const COVERAGE_CHOICES = [
    { label: 'Not tested (0%)', value: 'none' }, { label: 'Low (1-49%)', value: 'low' }, { label: 'High (50-99%)', value: 'high' },
    { label: 'Full (100%)', value: 'full' }, { label: 'Unknown', value: 'unknown' },
]
const TESTED_CHOICES = [
    { label: 'Never', value: 'never' }, { label: 'Within 7 days', value: 'week' }, { label: 'Within 30 days', value: 'month' }, { label: 'Over 30 days ago', value: 'older' },
]
const SCOPE_CHOICES = [{ label: 'Yes', value: 'yes' }, { label: 'No', value: 'no' }]
const POLICY_CHOICES = [{ label: 'None', value: 'none' }, { label: 'Attached', value: 'attached' }]
const SEVERITY_CHOICES = [
    { label: 'Critical', value: 'CRITICAL' }, { label: 'High', value: 'HIGH' }, { label: 'Medium', value: 'MEDIUM' }, { label: 'Low', value: 'LOW' },
]
const NO_TEAM = 'none'
const asChoices = (values) => (values || []).map((value) => ({ label: value, value }))
const labelsOf = (choices) => Object.fromEntries(choices.map((choice) => [choice.value, choice.label]))

const resourceName = { singular: 'asset', plural: 'assets' }
const TABS = ['All', 'Hostname', 'Groups', 'Custom', 'Deactivated', 'Untracked']

function rowOf(agent, generatedAt, colors) {
    const high = agent.risk >= HIGH_RISK_AT
    const sensitiveTypes = agent.sensitiveTypes || []
    const tags = (agent.tags || []).map(func.formatCollectionType)
    return {
        id: agent.id,
        name: agent.name,
        assetText: agent.name,
        deactivated: agent.deactivated,
        agentPage: agent.agentPage,
        iconComp: <AgentLogo id={agent.id} name={agent.name} />,
        nameComp: (
            <VerticalStack gap="0">
                <Text as="span" fontWeight="semibold">{agent.name}</Text>
                {agent.reason && <Text as="span" variant="bodySm" color={high ? 'critical' : 'subdued'}>{agent.reason}</Text>}
            </VerticalStack>
        ),
        platform: agent.platform,
        sourceComp: (
            <VerticalStack gap="0">
                <HorizontalStack gap="2" blockAlign="center">
                    <Dot color={colors[agent.platform]} />
                    <Text as="span">{agent.platform}</Text>
                </HorizontalStack>
                <Text as="span" variant="bodySm" color="subdued">{agent.type}</Text>
            </VerticalStack>
        ),
        teamsText: agent.teams.join(', ') || 'No team',
        teamsComp: agent.teams.length === 0
            ? <Badge status="critical">No team</Badge>
            : (
                <HorizontalStack gap="1" blockAlign="center" wrap={false}>
                    <Badge>{agent.teams[0]}</Badge>
                    {agent.teams.length > 1 && <Text as="span" color="subdued">{`+${agent.teams.length - 1}`}</Text>}
                </HorizontalStack>
            ),
        componentsText: `${agent.components} · ${agent.privileged} privileged`,
        componentsComp: (
            <Text as="span">{agent.components} <Text as="span" color="subdued">· {agent.privileged} privileged</Text></Text>
        ),
        risk: agent.risk,
        riskComp: (
            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                <Text as="span" fontWeight="semibold" color={high ? 'critical' : undefined}>{agent.risk}</Text>
                <Box minWidth={RISK_BAR_WIDTH}><ProgressBar progress={agent.risk} size="small" color={high ? 'critical' : 'primary'} animated={false} /></Box>
            </HorizontalStack>
        ),
        policies: agent.policies,
        policiesComp: agent.policies ? <Text as="span">{agent.policies}</Text> : <Text as="span" fontWeight="semibold" color="critical">None</Text>,
        createdText: createdOn(agent.createdTs, generatedAt),
        seenText: ago(agent.seenTs, generatedAt),
        seenComp: <Text as="span" color={agent.dormant ? 'warning' : undefined}>{ago(agent.seenTs, generatedAt)}</Text>,
        // The columns the old Collections page had, drawn the way it drew them.
        coverageText: agent.coverage === null || agent.coverage === undefined ? '-' : `${agent.coverage}%`,
        issuesComp: transform.getIssuesList(agent.issues || {}),
        issuesText: transform.getIssuesListText(agent.issues || {}),
        sensitiveComp: sensitiveTypes.length > 0 ? transform.prettifySubtypes(sensitiveTypes, false) : <Text as="span" color="subdued">-</Text>,
        sensitiveText: sensitiveTypes.join(' ') || '-',
        tagsComp: transform.getCollectionTypeList(tags, 1, false, true),
        tagsText: tags.join(', ') || '-',
        accessTypeText: agent.accessType || 'No Access Type',
        testedText: ago(agent.lastTestedTs, generatedAt),
        description: agent.description || '',
        descriptionComp: <Box maxWidth="350px"><Text as="span">{agent.description}</Text></Box>,
        scopeText: agent.outOfTestingScope ? 'Yes' : 'No',
    }
}

function untrackedRowOf(collection, now) {
    const apis = collection.uningestedApiList || []
    const blank = <Text as="span" color="subdued">-</Text>
    return {
        id: collection.id,
        name: `untracked-${collection.id}`,
        assetText: collection.displayName,
        iconComp: <AgentLogo id={collection.id} name={collection.displayName} />,
        nameComp: <Text as="span" fontWeight="semibold">{collection.displayName}</Text>,
        platform: '-',
        sourceComp: blank,
        teamsText: '-',
        teamsComp: blank,
        componentsText: `${collection.urlsCount}`,
        componentsComp: <Text as="span">{collection.urlsCount}</Text>,
        risk: '-',
        riskComp: blank,
        policies: '-',
        policiesComp: blank,
        createdText: createdOn(collection.startTs, now),
        seenText: '-',
        seenComp: blank,
        coverageText: '-',
        issuesComp: blank,
        issuesText: '-',
        sensitiveComp: blank,
        sensitiveText: '-',
        tagsComp: blank,
        tagsText: '-',
        accessTypeText: '-',
        testedText: '-',
        description: '',
        descriptionComp: blank,
        scopeText: '-',
        collapsibleRow: apis.length > 0 ? transform.getUntrackedApisCollapsibleRow(apis) : null,
    }
}

// The Export button on the page: every agent, whatever the table is showing.
export async function exportAgents() {
    try {
        const rows = []
        let total = 0
        do {
            const page = await fetchAgents({ skip: rows.length, limit: EXPORT_PAGE, sortKey: 'risk', sortOrder: -1 })
            total = page.total
            if (page.agents.length === 0) break
            rows.push(...page.agents.map((agent) => rowOf(agent, page.generatedAt, {})))
        } while (rows.length < total)
        func.exportTableAsCSV(headers, rows, 'agent-inventory')
    } catch (error) {
        func.setToast(true, true, 'Failed to export the assets')
    }
}

// The assets (agents and MCP servers) that pass the filter, paged by the backend, with chips that say what is filtered and a way to remove each.
function InventoryTable({ platforms, posture, choices, colors, filter, onFilter, onOpen }) {
    const [matchCount, setMatchCount] = useState(null)
    const [refreshKey, setRefreshKey] = useState(0)
    const [runTestIds, setRunTestIds] = useState(null)
    const seen = useRef(new Map())
    const [selectedTab, setSelectedTab] = useState(() => TABS.map(func.getKeyFromName).find((tab) => `#${tab}` === window.location.hash) || 'hostname')
    const [tabCounts, setTabCounts] = useState({})
    const [untrackedCount, setUntrackedCount] = useState(0)
    const counts = { ...tabCounts, untracked: untrackedCount }
    const tableTabs = func.getTableTabsContent(TABS, Object.fromEntries(TABS.map((tab) => [func.getKeyFromName(tab), counts[func.getKeyFromName(tab)] || 0])), setSelectedTab, selectedTab, 0)
    const forceNext = useRef(false)
    const chips = filterChips(filter)
    // One filter per column, like the ones on the other tables; the values to pick from come from the assets themselves.
    const filters = useMemo(() => [
        { key: 'platform', label: 'Source', title: 'Source', type: 'select', multiple: true, choices: platforms.map((platform) => ({ label: platform.name, value: platform.name })) },
        { key: 'types', label: 'Type', title: 'Type', type: 'select', multiple: true, choices: asChoices(choices.types) },
        { key: 'teams', label: 'Owning team', title: 'Owning team', type: 'select', multiple: true, choices: [{ label: 'No owning team', value: NO_TEAM }, ...asChoices(choices.teams)] },
        { key: 'posture', label: 'Posture', title: 'Posture', type: 'select', singleSelect: true, choices: posture.map((group) => ({ label: `${group.label} · ${group.count}`, value: group.key })) },
        { key: 'coverageBand', label: 'Test coverage', title: 'Test coverage', type: 'select', singleSelect: true, choices: COVERAGE_CHOICES },
        { key: 'severities', label: 'Issues', title: 'Issues', type: 'select', multiple: true, choices: SEVERITY_CHOICES },
        { key: 'sensitive', label: 'Sensitive data', title: 'Sensitive data', type: 'select', multiple: true, choices: asChoices(choices.sensitive) },
        { key: 'tags', label: 'Collection tags', title: 'Collection tags', type: 'select', multiple: true, choices: asChoices(choices.tags) },
        { key: 'testedBand', label: 'Last tested', title: 'Last tested', type: 'select', singleSelect: true, choices: TESTED_CHOICES },
        { key: 'outOfScope', label: 'Out of testing scope', title: 'Out of testing scope', type: 'select', singleSelect: true, choices: SCOPE_CHOICES },
        { key: 'policy', label: 'Guardrail policy', title: 'Guardrail policy', type: 'select', singleSelect: true, choices: POLICY_CHOICES },
        ...(ACCESS_TYPE_ACCOUNTS.includes(Number(window.ACTIVE_ACCOUNT)) ? [{ key: 'accessTypes', label: 'Access Type', title: 'Access Type', type: 'select', multiple: true, choices: asChoices(choices.accessTypes) }] : []),
    ], [platforms, posture, choices])
    // How a chosen value reads in the filter's chip.
    const valueLabels = useMemo(() => ({
        posture: Object.fromEntries(posture.map((group) => [group.key, group.label])),
        coverageBand: labelsOf(COVERAGE_CHOICES),
        testedBand: labelsOf(TESTED_CHOICES),
        outOfScope: labelsOf(SCOPE_CHOICES),
        policy: labelsOf(POLICY_CHOICES),
        severities: labelsOf(SEVERITY_CHOICES),
        teams: { [NO_TEAM]: 'No owning team' },
    }), [posture])
    const disambiguateLabel = useCallback((key, value) => func.convertToDisambiguateLabelObj(value.map((item) => valueLabels[key]?.[item] || item), null, 2), [valueLabels])

    const fetchData = useCallback(async (sortKey, sortOrder, skip, limit, tableFilters, filterOperators, queryValue) => {
        const scope = { ...filter, environment: filter.env }
        delete scope.flagLabel
        delete scope.env
        try {
            // The table sends -1 for "asc" and 1 for "desc", the reverse of Mongo.
            const force = forceNext.current
            forceNext.current = false
            if (selectedTab === 'untracked') {
                const page = await collectionApi.fetchApiCollectionsPage({ skip, limit, tab: SERVER_TABS.untracked, queryValue, force })
                setMatchCount(page?.total || 0)
                const now = func.timeNow()
                const rows = (page?.untrackedRows || []).map((collection) => untrackedRowOf(collection, now))
                rows.forEach((row) => seen.current.set(row.id, { agent: { tags: [] }, row, deactivated: false }))
                return { value: rows, total: page?.total || 0 }
            }
            const page = await fetchAgents({
                ...scope,
                force,
                platforms: tableFilters?.platform || [],
                types: tableFilters?.types || [],
                teams: tableFilters?.teams || [],
                tags: tableFilters?.tags || [],
                sensitive: tableFilters?.sensitive || [],
                severities: tableFilters?.severities || [],
                accessTypes: tableFilters?.accessTypes || [],
                posture: tableFilters?.posture?.[0],
                coverageBand: tableFilters?.coverageBand?.[0],
                testedBand: tableFilters?.testedBand?.[0],
                outOfScope: tableFilters?.outOfScope?.[0],
                policy: tableFilters?.policy?.[0],
                queryValue,
                sortKey,
                sortOrder: sortOrder === -1 ? 1 : -1,
                skip,
                limit,
                tab: SERVER_TABS[selectedTab],
            })
            setMatchCount(page.total)
            setTabCounts(page.tabCounts || {})
            const rows = page.agents.map((agent) => rowOf(agent, page.generatedAt, colors))
            page.agents.forEach((agent, index) => seen.current.set(agent.id, { agent, row: rows[index], deactivated: agent.deactivated }))
            return { value: rows, total: page.total }
        } catch (error) {
            func.setToast(true, true, 'Failed to load the assets')
            return { value: [], total: 0 }
        }
    }, [filter, colors, selectedTab])

    const loadUntrackedCount = useCallback(() => {
        collectionApi.fetchApiCollectionsTabCounts({}).then((tabCountsResp) => setUntrackedCount(tabCountsResp?.untracked || 0)).catch(() => {})
    }, [])
    useEffect(() => { loadUntrackedCount() }, [loadUntrackedCount])

    const clearSelection = () => TableStore.getState().setSelectedItems([])
    const reload = () => {
        clearSelection()
        seen.current = new Map()
        forceNext.current = true
        setRefreshKey((key) => key + 1)
    }
    const { collectionActions, setTagsAction } = useCollectionBulkActions({
        rowOf: (id) => {
            const entry = seen.current.get(Number(id))
            return entry && { deactivated: entry.deactivated, isOutOfTestingScope: entry.agent.outOfTestingScope }
        },
        getTags: () => Object.fromEntries([...seen.current].map(([id, { agent }]) => [id, agent.tags || []])),
        onDone: reload,
    })
    const exportSelected = (selected) => ({
        content: 'Export as CSV',
        onAction: () => func.exportTableAsCSV(headers, selected.map((id) => seen.current.get(Number(id))?.row).filter(Boolean), 'agent-inventory'),
    })
    const deleteUntracked = async (ids) => {
        try {
            await observeApi.deleteUntrackedCollections(ids)
            func.setToast(true, false, `${ids.length} untracked collection${func.addPlurality(ids.length)} deleted successfully`)
        } catch (error) {
            func.setToast(true, true, error.message || 'Something went wrong!')
        }
        loadUntrackedCount()
        reload()
    }
    const promotedBulkActions = (selected) => selectedTab === 'untracked' ? [
        exportSelected(selected),
        {
            content: `Delete collection${func.addPlurality(selected.length)}`,
            onAction: () => func.showConfirmationModal(
                `Are you sure, you want to delete these untracked ${mapLabel('API', getDashboardCategory())} collection${func.addPlurality(selected.length)}? This will remove them from the untracked list.`,
                'Delete',
                () => deleteUntracked(selected.map(Number)),
            ),
            requires: 'api/deleteUntrackedCollections',
        },
    ] : [
        exportSelected(selected),
        ...collectionActions(selected),
        ...(selected.length > 1 ? [{
            content: <Button id="bulk-run-test-button" primary>Run test</Button>,
            onAction: () => setRunTestIds(selected),
            requires: 'api/startTest',
        }] : []),
        setTagsAction(selected),
    ]

    const remove = (key) => {
        const rest = { ...filter }
        delete rest[key]
        if (key === 'flag') delete rest.flagLabel
        onFilter(rest)
    }

    return (
        <VerticalStack gap="3">
            {Object.keys(filter).length > 0 && (
                <HorizontalStack gap="2" blockAlign="center">
                    {matchCount !== null && <Text as="span" fontWeight="semibold">{`${plural(matchCount, 'asset')} match`}</Text>}
                    {chips.map((chip) => <Tag key={chip.key} onRemove={() => remove(chip.key)}>{chip.label}</Tag>)}
                    <Button plain onClick={() => onFilter({})}>Clear all</Button>
                </HorizontalStack>
            )}
            {/* The key restarts the table's own page and search whenever the filter changes. */}
            <GithubServerTable
                key={`${JSON.stringify(filter)}-${selectedTab}-${refreshKey}`}
                fetchData={fetchData}
                resourceName={resourceName}
                useNewRow={true}
                condensedHeight={true}
                headers={headers}
                headings={headers}
                filters={filters}
                filterStateUrl={TABLE_STATE_KEY}
                mode={IndexFiltersMode.Default}
                disambiguateLabel={disambiguateLabel}
                sortOptions={sortOptions}
                pageLimit={PAGE_LIMIT}
                selectable={true}
                promotedBulkActions={promotedBulkActions}
                tableTabs={tableTabs}
                selected={Math.max(0, tableTabs.findIndex((tab) => tab.id === selectedTab))}
                onSelect={(index) => setSelectedTab(tableTabs[index].id)}
                rowClickable={true}
                onRowClick={(row) => onOpen(row.id, row.agentPage)}
                csvFileName="agent-inventory"
            />
            {runTestIds && (
                <RunTest
                    apiCollectionIds={runTestIds}
                    endpoints={[]}
                    filtered={false}
                    runTestFromOutside={true}
                    closeRunTest={() => { setRunTestIds(null); clearSelection() }}
                    disabled={false}
                />
            )}
        </VerticalStack>
    )
}

export default InventoryTable
