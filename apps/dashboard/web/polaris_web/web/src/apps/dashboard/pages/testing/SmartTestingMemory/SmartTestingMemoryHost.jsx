import { useEffect, useState } from "react"
import { Badge, Box, Button, IndexFiltersMode, Text } from "@shopify/polaris"
import { useNavigate, useSearchParams } from "react-router-dom"
import PageWithMultipleCards from "../../../components/layouts/PageWithMultipleCards"
import GithubSimpleTable from "../../../components/tables/GithubSimpleTable"
import EmptyScreensLayout from "../../../components/banners/EmptyScreensLayout"
import TitleWithInfo from "../../../components/shared/TitleWithInfo"
import TooltipText from "../../../components/shared/TooltipText"
import AllowedAction from "../../../components/shared/AllowedAction"
import { CellType } from "../../../components/tables/rows/GithubRow"
import useTable from "../../../components/tables/TableContext"
import { usePermissions } from "@/util/permissions"
import func from "@/util/func"
import api from "../api"
import { EMPTY_STATE_TEXT, KINDS, MEMORY_PATH, kindLabel, plural } from "./memoryUtils"

const headers = [
    { title: "Summary", text: "Summary", value: "summaryComp" },
    { title: "Kind", text: "Kind", value: "kindLabel", showFilter: true, filterKey: "kindLabel" },
    { title: "Subject", text: "Subject", value: "subjectComp" },
    { title: "Confidence", text: "Confidence", value: "confidenceText", sortKey: "confidence" },
    { title: "Used / worked / failed", text: "Used / worked / failed", value: "usesText", sortKey: "uses" },
    { title: "Last confirmed", text: "Last confirmed", value: "lastConfirmed", sortKey: "lastConfirmedTs" },
    { title: "Expires", text: "Expires", value: "expiresComp" },
    { title: "", type: CellType.ACTION },
]

const sortOptions = [
    { label: "Last confirmed", value: "confirmed asc", directionLabel: "Newest", sortKey: "lastConfirmedTs", columnIndex: 6 },
    { label: "Last confirmed", value: "confirmed desc", directionLabel: "Oldest", sortKey: "lastConfirmedTs", columnIndex: 6 },
    { label: "Confidence", value: "confidence asc", directionLabel: "Highest", sortKey: "confidence", columnIndex: 4 },
    { label: "Confidence", value: "confidence desc", directionLabel: "Lowest", sortKey: "confidence", columnIndex: 4 },
    { label: "Used", value: "uses asc", directionLabel: "Most", sortKey: "uses", columnIndex: 5 },
    { label: "Used", value: "uses desc", directionLabel: "Least", sortKey: "uses", columnIndex: 5 },
]

const resourceName = { singular: "fact", plural: "facts" }

function expiresComp(expiresTs, now) {
    if (!expiresTs) return <Text color="subdued">Never</Text>
    if (expiresTs <= now) return <Badge size="small">Expired</Badge>
    return <Text>{func.toDateStr(new Date(expiresTs * 1000), true)}</Text>
}

function SmartTestingMemoryHost() {
    const navigate = useNavigate()
    const [searchParams] = useSearchParams()
    const host = searchParams.get("host") || ""
    const { canCall } = usePermissions()
    const canForget = canCall("api/forgetSmartTestingMemory")
    const { tabsInfo } = useTable()
    const [loading, setLoading] = useState(true)
    const [facts, setFacts] = useState([])
    const [selectedTab, setSelectedTab] = useState("all")
    const [selected, setSelected] = useState(0)

    async function fetchData() {
        if (!host) {
            setLoading(false)
            return
        }
        setLoading(true)
        try {
            const res = await api.fetchSmartTestingMemory(host)
            setFacts(res?.smartTestingMemory || [])
        } finally {
            setLoading(false)
        }
    }

    useEffect(() => { fetchData() }, [host])

    const now = Math.floor(Date.now() / 1000)
    const rows = facts.map(fact => ({
        ...fact,
        kindLabel: kindLabel(fact.kind),
        summaryComp: (
            <Box maxWidth="30vw">
                <TooltipText tooltip={fact.summary || fact.key} text={fact.summary || fact.key} textProps={{ fontWeight: "medium" }} />
            </Box>
        ),
        subjectComp: fact.subject
            ? <Box maxWidth="20vw"><TooltipText tooltip={fact.subject} text={fact.subject} /></Box>
            : <Text color="subdued">Whole host</Text>,
        confidenceText: `${Math.round((fact.confidence || 0) * 100)}%`,
        usesText: `${fact.uses || 0} / ${fact.successes || 0} / ${fact.failures || 0}`,
        lastConfirmed: func.prettifyEpoch(fact.lastConfirmedTs || 0),
        expiresComp: expiresComp(fact.expiresTs, now),
    }))

    // one tab per kind this host has facts of
    const presentKinds = KINDS.filter(k => rows.some(r => r.kind === k.kind))
    const definedTableTabs = ["All", ...presentKinds.map(k => k.label)]
    const data = { all: rows }
    presentKinds.forEach(k => { data[func.getKeyFromName(k.label)] = rows.filter(r => r.kind === k.kind) })
    const tableTabs = func.getTableTabsContent(definedTableTabs, func.getTabsCount(definedTableTabs, data), setSelectedTab, selectedTab, tabsInfo)

    async function forget(params, message) {
        const res = await api.forgetSmartTestingMemory(params)
        func.setToast(true, false, message(res?.deleted || 0))
    }

    const getActions = (item) => [{
        items: [{
            content: "Forget",
            destructive: true,
            requires: "api/forgetSmartTestingMemory",
            onAction: async () => {
                await forget({ host, kind: item.kind, key: item.key }, () => "Smart testing forgot this fact")
                fetchData()
            },
        }],
    }]

    const forgetEverything = (
        <AllowedAction allowed={canForget}>
            <Button destructive disabled={facts.length === 0} onClick={() => func.showConfirmationModal(
                `Smart testing will forget everything it learned about ${host}: ${plural(facts.length, "fact")}. Its next smart test of this host starts from nothing.`,
                "Forget everything",
                async () => {
                    await forget({ host }, (n) => `Smart testing forgot ${plural(n, "fact")} about ${host}`)
                    navigate(MEMORY_PATH)
                }
            )}>Forget everything for this host</Button>
        </AllowedAction>
    )

    const components = !loading && facts.length === 0 ? [
        <EmptyScreensLayout key="empty"
            iconSrc={"/public/file_check.svg"}
            headingText={"Nothing remembered for this host"}
            description={EMPTY_STATE_TEXT}
        />,
    ] : [
        <GithubSimpleTable
            key="table"
            data={data[selectedTab] || rows}
            tableTabs={tableTabs}
            selected={selected}
            onSelect={setSelected}
            headers={headers}
            headings={headers}
            resourceName={resourceName}
            loading={loading}
            getActions={getActions}
            hasRowActions={true}
            preventRowClickOnActions={true}
            useNewRow={true}
            sortOptions={sortOptions}
            mode={IndexFiltersMode.Default}
            disambiguateLabel={(key, value) => func.convertToDisambiguateLabelObj(value, null, 2)}
        />,
    ]

    return (
        <PageWithMultipleCards
            title={<TitleWithInfo
                titleText={host || "Smart testing memory"}
                tooltipContent={"What smart testing learned about this host. Forget a fact if it is wrong; smart testing learns it again if it still holds."}
            />}
            backUrl={MEMORY_PATH}
            primaryAction={forgetEverything}
            components={components}
        />
    )
}

export default SmartTestingMemoryHost
