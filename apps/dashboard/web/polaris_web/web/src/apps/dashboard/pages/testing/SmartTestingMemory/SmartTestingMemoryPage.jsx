import { useEffect, useState } from "react"
import { Badge, HorizontalStack, IndexFiltersMode, Text } from "@shopify/polaris"
import { useNavigate } from "react-router-dom"
import PageWithMultipleCards from "../../../components/layouts/PageWithMultipleCards"
import GithubSimpleTable from "../../../components/tables/GithubSimpleTable"
import EmptyScreensLayout from "../../../components/banners/EmptyScreensLayout"
import TitleWithInfo from "../../../components/shared/TitleWithInfo"
import useTable from "../../../components/tables/TableContext"
import func from "@/util/func"
import api from "../api"
import { EMPTY_STATE_TEXT, KINDS, MEMORY_PATH } from "./memoryUtils"

const headers = [
    { title: "Host", text: "Host", value: "hostComp" },
    { title: "Facts", text: "Facts", value: "facts", sortKey: "facts" },
    { title: "What it knows", text: "What it knows", value: "kindsComp" },
    { title: "Last updated", text: "Last updated", value: "lastUpdated", sortKey: "updatedTs", sortActive: true },
]

const sortOptions = [
    { label: "Last updated", value: "updated asc", directionLabel: "Newest", sortKey: "updatedTs", columnIndex: 4 },
    { label: "Last updated", value: "updated desc", directionLabel: "Oldest", sortKey: "updatedTs", columnIndex: 4 },
    { label: "Facts", value: "facts asc", directionLabel: "Most", sortKey: "facts", columnIndex: 2 },
    { label: "Facts", value: "facts desc", directionLabel: "Fewest", sortKey: "facts", columnIndex: 2 },
]

const resourceName = { singular: "host", plural: "hosts" }

function SmartTestingMemoryPage() {
    const navigate = useNavigate()
    const { tabsInfo } = useTable()
    const [loading, setLoading] = useState(true)
    const [hosts, setHosts] = useState([])
    const [selectedTab, setSelectedTab] = useState("all")
    const [selected, setSelected] = useState(0)

    async function fetchData() {
        setLoading(true)
        try {
            const res = await api.fetchSmartTestingMemoryHosts()
            setHosts(res?.smartTestingMemoryHosts || [])
        } finally {
            setLoading(false)
        }
    }

    useEffect(() => { fetchData() }, [])

    const rows = hosts.map(row => {
        const byKind = row.byKind || {}
        return {
            ...row,
            id: row.host,
            hostComp: <Text fontWeight="medium">{row.host}</Text>,
            kindsComp: (
                <HorizontalStack gap="1">
                    {KINDS.filter(k => byKind[k.kind] > 0).map(k => (
                        <Badge key={k.kind} size="small">{`${k.label} ${byKind[k.kind]}`}</Badge>
                    ))}
                </HorizontalStack>
            ),
            lastUpdated: func.prettifyEpoch(row.updatedTs || 0),
        }
    })

    const definedTableTabs = ["All"]
    const tableTabs = func.getTableTabsContent(definedTableTabs, func.getTabsCount(definedTableTabs, { all: rows }), setSelectedTab, selectedTab, tabsInfo)
    const openHost = (item) => navigate(`${MEMORY_PATH}/details?host=${encodeURIComponent(item.host)}`)

    const components = !loading && hosts.length === 0 ? [
        <EmptyScreensLayout key="empty"
            iconSrc={"/public/file_check.svg"}
            headingText={"Nothing remembered yet"}
            description={EMPTY_STATE_TEXT}
        />,
    ] : [
        <GithubSimpleTable
            key="table"
            data={rows}
            tableTabs={tableTabs}
            selected={selected}
            onSelect={setSelected}
            headers={headers}
            headings={headers}
            resourceName={resourceName}
            loading={loading}
            onRowClick={openHost}
            useNewRow={true}
            sortOptions={sortOptions}
            mode={IndexFiltersMode.Default}
            disambiguateLabel={(key, value) => func.convertToDisambiguateLabelObj(value, null, 2)}
        />,
    ]

    return (
        <PageWithMultipleCards
            title={<TitleWithInfo
                titleText={"Smart testing memory"}
                tooltipContent={"What smart testing learned about each API host. The next smart test of a host starts from it."}
            />}
            isFirstPage={true}
            components={components}
        />
    )
}

export default SmartTestingMemoryPage
