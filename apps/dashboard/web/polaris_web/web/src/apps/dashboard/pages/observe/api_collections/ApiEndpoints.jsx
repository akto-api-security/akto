import PageWithMultipleCards from "../../../components/layouts/PageWithMultipleCards"
import { Text, HorizontalStack, Button, Popover, Modal, IndexFiltersMode, VerticalStack, Box, Checkbox, ActionList, Icon, TextField } from "@shopify/polaris"
import TitleWithInfo from "../../../components/shared/TitleWithInfo"
import api from "../api"
import collectionApi from "./api"
import { MAX_COLLECTION_NAME_LENGTH } from "./Utils"
import { useEffect, useMemo, useState, isValidElement } from "react"
import { createPortal } from "react-dom"
import func from "@/util/func"
import GithubSimpleTable from "../../../components/tables/GithubSimpleTable";
import {useLocation, useNavigate, useParams } from "react-router-dom"
import { saveAs } from 'file-saver'
import {FileMinor, HideMinor, ViewMinor, MagicMinor, EditMinor} from '@shopify/polaris-icons';
import "./api_inventory.css"
import ApiDetails from "./ApiDetails"
import UploadFile from "../../../components/shared/UploadFile"
import RunTest from "./RunTest"
import ObserveStore from "../observeStore"
import WorkflowTests from "./WorkflowTests"
import SpinnerCentered from "../../../components/progress/SpinnerCentered"
import PersistStore from "../../../../main/PersistStore"
import { CollectionIcon } from "../../../components/shared/CollectionIcon"
import transform from "../transform"
import GuardrailSchemaModal from "./GuardrailSchemaModal"
import { CellType } from "../../../components/tables/rows/GithubRow"
import {ApiGroupModal, Operation} from "./ApiGroupModal"
import TooltipText from "../../../components/shared/TooltipText"
import EmptyScreensLayout from "../../../components/banners/EmptyScreensLayout"
import { ENDPOINTS_PAGE_DOCS_URL } from "../../../../main/onboardingData"
import {TestrunsBannerComponent} from "../../testing/TestRunsPage/TestrunsBannerComponent"
import GetPrettifyEndpoint from "../GetPrettifyEndpoint"
import SourceLocation from "./component/SourceLocation"
import useTable from "../../../components/tables/TableContext"
import HeadingWithTooltip from "../../../components/shared/HeadingWithTooltip"
import { SelectSource } from "./SelectSource"
import InlineEditableText from "../../../components/shared/InlineEditableText"
import IssuesApi from "../../issues/api"
import SequencesFlow from "./SequencesFlow"
import SwaggerDependenciesFlow from "./SwaggerDependenciesFlow"
import SchemaView from "./SchemaView"
import {  getDashboardCategory, mapLabel, isEndpointSecurityCategory, isAgenticSecurityCategory } from "../../../../main/labelHelper"
import { findTypeTag, TYPE_TAG_KEYS } from "../agentic/mcpClientHelper"
import AgentDiscoverGraphWithDummyData from "./AgentDiscoveryGraphWithDummyData"
import AgentDiscoverGraph from "./AgentDiscoverGraph"
import { dummyCollections } from "./AgentDiscoveryDummyData"
import ComponentRiskAnalysisBadges from "../components/ComponentRiskAnalysisBadges"
import SetUserEnvPopupComponent from "./component/SetUserEnvPopupComponent"
import GraphqlTreeView from "../../../components/shared/treeView/GraphqlTreeView"
import RestTreeView from "../../../components/shared/treeView/RestTreeView"
import { usePermissions, withPermissions, whenAllowed } from "@/util/permissions"
import AllowedAction from "../../../components/shared/AllowedAction"

const headings = [
    {
        text: "Endpoint",
        value: "endpointComp",
        title: `${mapLabel("API endpoints", getDashboardCategory())}`,
        textValue: "endpoint",
        sortActive: true
    },
    {
        text: "Risk score",
        title: <HeadingWithTooltip
            title={"Risk score"}
            content={"Risk score is calculated based on the amount of sensitive information the " + mapLabel('API', getDashboardCategory()) + " shares and its current status regarding security issues."}
        />,
        value: "riskScoreComp",
        textValue: "riskScore",
        sortActive: true,
        filterKey: 'riskScore',
        showFilter:true
    },
    // Component Risk Analysis (Endpoint Security / Atlas only)
    ...(isEndpointSecurityCategory() ? [{
        text: "Component Risk Analysis",
        title: "Component Risk Analysis",
        value: "componentRiskAnalysisComp",
        textValue: "componentRiskAnalysis",
    }] : []),
    // Conditionally include Issues column (skip for Endpoint Security)
    ...(!isEndpointSecurityCategory() ? [{
        text:"Issues",
        title: "Issues",
        value: "issuesComp",
        textValue: "issues",
        showFilter:true,
        filterKey:"severity"
    }] : []),
    {
        text: "Hostname",
        value: 'hostName',
        title: "Hostname",
        maxWidth: '100px',
        type: CellType.TEXT,
    },
    ...(!isEndpointSecurityCategory() ? [{
        text: 'Access Type',
        value: 'access_type',
        title:"Access Type",
        showFilter: true,
        type: CellType.TEXT,
        tooltipContent: "Access type of the " + mapLabel('API', getDashboardCategory()) + ". It can be public, private, partner"
    },
    {
        text: 'Auth Type',
        title: 'Auth type',
        value: 'auth_type',
        showFilter: true,
        textValue: 'authTypeTag',
        tooltipContent: "Authentication type of the " + mapLabel('API', getDashboardCategory()) + "."
    }] : []),
    {
        text: 'Sensitive params in response',
        title: 'Sensitive params',
        value: 'sensitiveTagsComp',
        filterKey: 'sensitiveInResp',
        showFilter: true,
        textValue: "sensitiveDataTags"
    },
    {
        text: 'Last Seen',
        title: <HeadingWithTooltip 
                title={"Last Seen"}
                content={"Time when " + mapLabel('API', getDashboardCategory()) + " was last detected in traffic."}
            />,
        value: 'last_seen',
        isText: true,
        type: CellType.TEXT,
        sortActive: true,
        
    },
    {
        text: 'Discovered At',
        title: <HeadingWithTooltip
                title={"Discovered At"}
                content={"Time when " + mapLabel('API', getDashboardCategory()) + " was first discovered in traffic."}
            />,
        value: 'added',
        isText: true,
        type: CellType.TEXT,
        sortActive: true,
    },
    // Conditionally include Last Tested column (skip for Endpoint Security)
    ...(!isEndpointSecurityCategory() ? [{
        text: 'Last ' + mapLabel('Tested', getDashboardCategory()),
        title: <HeadingWithTooltip
                title={"Last " + mapLabel('Tested', getDashboardCategory())}
                content={"Time when " + mapLabel('API', getDashboardCategory()) + " was last tested successfully."}
            />,
        value: 'lastTestedComp',
        sortActive: true,
        sortKey: 'lastTested',
        textValue: 'lastTested',
    }] : []),
    {
        text: "Source location",
        value: "sourceLocationComp",
        textValue: "sourceLocation",
        title: "Source location",
        tooltipContent: "Exact location of the URL in case detected from the source code."    
    },
    {
        text: "Collection",
        value: "apiCollectionName",
        title: "Collection",
        showFilter: true,
        filterKey: "apiCollectionName",
    },
    {
        text: "Tags",
        value: "tagsComp",
        textValue: "tagsString",
        title: "Tags",
        showFilter: true,
        filterKey: "tagsFilterList",
    },
    {
        text: "Description",
        value: "descriptionComp",
        textValue: "description",
        title: "Description",
        filterKey: "description",
        tooltipContent: "Description of the " + mapLabel('API', getDashboardCategory()),
    },
    { title: '', type: CellType.ACTION }
]

let headers = JSON.parse(JSON.stringify(headings))
if(!getDashboardCategory().includes("MCP")){
    headers.push({
        text: 'Method',
        filterKey: 'method',
        value: 'methodComp',
        showFilter: true,
        textValue: 'method',
        sortActive: true
    })
}

headers.push({
    text: 'Sensitive params in request',
    value: 'sensitiveInReq',
    filterKey: 'sensitiveInReq',
    showFilter: true,
})

headers.push({
    text: 'Response codes',
    value: 'responseCodes',
    filterKey: 'responseCodes',
    showFilter: true,
})


const columnOffset = 0;

const sortOptions = [
    { label: 'Risk Score', value: 'riskScore asc', directionLabel: 'Highest', sortKey: 'riskScore', columnIndex: 2},
    { label: 'Risk Score', value: 'riskScore desc', directionLabel: 'Lowest', sortKey: 'riskScore', columnIndex: 2},
    { label: 'Endpoint', value: 'endpoint asc', directionLabel: 'A-Z', sortKey: 'endpoint', columnIndex: 1 },
    { label: 'Endpoint', value: 'endpoint desc', directionLabel: 'Z-A', sortKey: 'endpoint', columnIndex: 1 },
    { label: 'Last seen', value: 'lastSeenTs asc', directionLabel: 'Newest', sortKey: 'lastSeenTs', columnIndex: 8 + columnOffset },
    { label: 'Last seen', value: 'lastSeenTs desc', directionLabel: 'Oldest', sortKey: 'lastSeenTs', columnIndex: 8 + columnOffset },
    { label: 'Discovered at', value: 'detectedTs asc', directionLabel: 'Newest', sortKey: 'detectedTs', columnIndex: 9 + columnOffset },
    { label: 'Discovered at', value: 'detectedTs desc', directionLabel: 'Oldest', sortKey: 'detectedTs', columnIndex: 9 + columnOffset },
    { label: 'Last tested', value: 'lastTested asc', directionLabel: 'Newest', sortKey: 'lastTested', columnIndex: 10 + columnOffset },
    { label: 'Last tested', value: 'lastTested desc', directionLabel: 'Oldest', sortKey: 'lastTested', columnIndex: 10 + columnOffset },
];

/** Build once: resourceName -> componentRiskAnalysis. */
function buildResourceNameToRiskMap(mcpAuditInfoList) {
    const map = new Map();
    if (!Array.isArray(mcpAuditInfoList)) return map;
    for (const audit of mcpAuditInfoList) {
        const name = audit?.resourceName;
        if (!name || typeof name !== 'string' || !audit?.componentRiskAnalysis) continue;
        map.set(name.trim(), audit.componentRiskAnalysis);
    }
    return map;
}

/** Lookup risk for an endpoint: extract component name from path, then map.get(componentName). */
function getRiskAnalysisForEndpoint(endpointUrl, resourceNameToRiskMap) {
    if (!endpointUrl || !resourceNameToRiskMap?.size) {
        return null;
    }
    const componentName = transform.extractMcpComponentNameFromPath(endpointUrl);
    return componentName != null ? (resourceNameToRiskMap.get(componentName) ?? null) : null;
}

function makeUploadItem(fileFormat, tooltipText, label, onFileChanged, allowed = true) {
    if (!allowed) {
        return { content: label, prefix: <Icon source={FileMinor} />, ...whenAllowed(false) }
    }
    return {
        content: '',
        prefix: (
            <UploadFile
                fileFormat={fileFormat}
                fileChanged={onFileChanged}
                tooltipText={tooltipText}
                label={(
                    <div style={{ display: 'flex', gap: '6px', alignItems: 'center', whiteSpace: 'nowrap' }}>
                        <Icon source={FileMinor} />
                        <Text>{label}</Text>
                    </div>
                )}
                primary={false}
            />
        )
    }
}

function ApiEndpoints(props) {
    const { endpointListFromConditions, sensitiveParamsForQuery, isQueryPage, embedded, headerSlots } = props
    const params = useParams()
    const location = useLocation()
    const apiCollectionId = props.apiCollectionId ?? params.apiCollectionId
    const navigate = useNavigate()
    const { canCall } = usePermissions()

    const showDetails = ObserveStore(state => state.inventoryFlyout)
    const setShowDetails = ObserveStore(state => state.setInventoryFlyout)
    const collectionsMap = PersistStore(state => state.collectionsMap)
    const allCollections = PersistStore(state => state.allCollections);
    const hostNameMap = PersistStore(state => state.hostNameMap);

    const setCollectionsMap = PersistStore(state => state.setCollectionsMap)
    const setAllCollections = PersistStore(state => state.setAllCollections)

    const [ pageTitle, setPageTitle] = useState(collectionsMap[apiCollectionId] !== undefined ? collectionsMap[apiCollectionId] : "")
    const [apiEndpoints, setApiEndpoints] = useState([])
    const [apiInfoList, setApiInfoList] = useState([])
    const [unusedEndpoints, setUnusedEndpoints] = useState([])
    const [showEmptyScreen, setShowEmptyScreen] = useState(false)
    const [runTests, setRunTests ] = useState(false)
    const [showSourceDialog,  setShowSourceDialog] = useState(false)
    const [openAPIfile, setOpenAPIfile] = useState(null)
    const [sourcesBackfilled, setSourcesBackfilled] = useState(false)
    const [collectionIssuesData, setCollectionIssuesData] = useState([])
    const [endpointData, setEndpointData] = useState({"all":[], 'sensitive': [], 'new': [], 'high_risk': [], 'no_auth': [], 'shadow': [], 'zombie': []})
    const [selectedTab, setSelectedTab] = useState("all")
    const [selected, setSelected] = useState(0)
    const [selectedResourcesForPrimaryAction, setSelectedResourcesForPrimaryAction] = useState([])
    const [loading, setLoading] = useState(true)
    const [apiDetail, setApiDetail] = useState({})
    const [exportOpen, setExportOpen] = useState(false)
    // ?view=explorer&from=&to= opens the session explorer on a threat event's unusual step
    const explorerParams = new URLSearchParams(location.search)
    const [showSequencesFlow, setShowSequencesFlow] = useState(explorerParams.get('view') === 'explorer')
    const [showSwaggerDependenciesFlow, setShowSwaggerDependenciesFlow] = useState(false)
    const [showSchemaView, setShowSchemaView] = useState(false)
    // 'graphql' | 'rest' | null — single state prevents both being active simultaneously
    const [treeViewMode, setTreeViewMode] = useState(null)

    const filteredEndpoints = ObserveStore(state => state.filteredItems)
    const setFilteredEndpoints = ObserveStore(state => state.setFilteredItems)
    const coverageInfo = PersistStore(state => state.coverageMap)

    // const [prompts, setPrompts] = useState([])
    // const [isGptScreenActive, setIsGptScreenActive] = useState(false)
    // const [isGptActive, setIsGptActive] = useState(false)
    const [redacted, setIsRedacted] = useState(false)
    const [showRedactModal, setShowRedactModal] = useState(false)
    const [tableLoading, setTableLoading] = useState(false)
    const [showBulkGuardrailModal, setShowBulkGuardrailModal] = useState(false)
    const [bulkGuardrailEnabled, setBulkGuardrailEnabled] = useState(false)
    const [bulkGuardrailApiIds, setBulkGuardrailApiIds] = useState([])
    const [updatingGuardrails, setUpdatingGuardrails] = useState(false)
    const [showGuardrailSchemaModal, setShowGuardrailSchemaModal] = useState(false)
    const [selectedEndpointForSchema, setSelectedEndpointForSchema] = useState(null)
    const [savingGuardrailSchema, setSavingGuardrailSchema] = useState(false)
    const [endpointTagsPopover, setEndpointTagsPopover] = useState(false)
    const isGraphQLCollection = useMemo(() =>
        (endpointData["all"] || []).some(ep => ep.apiType === "GRAPHQL"),
        [endpointData]
    )

    const endpointTagsMap = useMemo(() => {
        const map = {}
        ;(endpointData["all"] || []).forEach(ep => {
            const stableKey = `${ep.method}###${ep.endpoint}###${ep.apiCollectionId}`
            map[stableKey] = ep.tagsList || []
        })
        return map
    }, [endpointData])

    const queryParams = new URLSearchParams(location.search);
    const selectedUrl = queryParams.get('selected_url')
    const selectedMethod = queryParams.get('selected_method')
    // Scope an agentic collection's inventory to only config (/<tool>/config/*) or only
    // skill (/skills/*) endpoints — config and skills share one collection.
    const agenticView = queryParams.get('agentic_view')
    const [isEditing, setIsEditing] = useState(false);
    const [editableTitle, setEditableTitle] = useState(pageTitle);
    const [description, setDescription] = useState("");
    const [isEditingDescription, setIsEditingDescription] = useState(false)
    const [editableDescription, setEditableDescription] = useState(description)
    const [currentKey, setCurrentKey] = useState(Date.now()); // to force remount InlineEditableText component
    const hasAccessToDiscoveryAgent = func.checkForFeatureSaas('STATIC_DISCOVERY_AI_AGENTS');
    const [systemPrompt, setSystemPrompt] = useState("")
    const [showSystemPromptModal, setShowSystemPromptModal] = useState(false)
    const [savingSystemPrompt, setSavingSystemPrompt] = useState(false)



    const { isSkillCollection, blockedSkillsCount } = useMemo(() => {
        let hasSkill = false;
        let blockedCount = 0;
        (apiInfoList || []).forEach(info => {
            if (info?.id?.url?.includes('/skills/')) {
                hasSkill = true;
                if (info.isSkillBlocked) blockedCount += 1;
            }
        });
        return { isSkillCollection: hasSkill, blockedSkillsCount: blockedCount };
    }, [apiInfoList]);

    // the values used here are defined at the server.
    const baseTableTabs = apiCollectionId === 111111999 ? ['All', 'New', 'High risk', 'No auth', 'Shadow'] : ( apiCollectionId === 111111120 ? ['All', 'New', 'Sensitive', 'High risk', 'Shadow'] : ['All', 'New', 'Sensitive', 'High risk', 'No auth', 'Shadow', 'Zombie'] )
    const definedTableTabs = isSkillCollection ? [...baseTableTabs, 'Blocked Skills'] : baseTableTabs

    const { tabsInfo } = useTable()
    const tableCountObj = { ...func.getTabsCount(definedTableTabs, endpointData), ...(isSkillCollection ? { blocked_skills: blockedSkillsCount } : {}) }
    const tableTabs = func.getTableTabsContent(definedTableTabs, tableCountObj, setSelectedTab, selectedTab, tabsInfo)

    async function fetchData() {
        setLoading(true)
        let apiEndpointsInCollection;
        let apiInfoListInCollection;
        let unusedEndpointsInCollection;
        let sensitiveParamsResp;
        let sourceCodeData = {};
        let apiInfoSeverityMap ;
        let issuesDataResp;
        let mcpListForRisk = [];
        let resourceNameToRiskMap = new Map();
        if (isQueryPage) {
            let apiCollectionData = endpointListFromConditions
            if (Object.keys(endpointListFromConditions).length === 0) {
                apiCollectionData = {
                    data: {
                        endpoints: [],
                        apiInfoList: []
                    }
                }
            }
            setShowEmptyScreen(apiCollectionData.data.endpoints.length === 0)
            setIsRedacted(apiCollectionData.redacted)
            apiEndpointsInCollection = apiCollectionData.data.endpoints.map(x => { return { ...x._id, startTs: x.startTs, changesCount: x.changesCount, shadow: x.shadow ? x.shadow : false } })
            apiInfoListInCollection = apiCollectionData.data.apiInfoList
            unusedEndpointsInCollection = apiCollectionData.unusedEndpoints
            sensitiveParamsResp = sensitiveParamsForQuery
            if (Object.keys(sensitiveParamsForQuery).length === 0) {
                sensitiveParamsResp = {
                    data: {
                        endpoints: [],
                        apiInfoList: []
                    }
                }
            }
        } else {
            let apiPromises = [
                api.fetchApisFromStis(apiCollectionId),
                api.fetchApiInfosForCollection(apiCollectionId),
                api.fetchAPIsFromSourceCode(apiCollectionId),
            ];
            // MCP audit API only for Endpoint Security (Atlas) – do not call for other collections
            if (isEndpointSecurityCategory()) {
                apiPromises.push(api.fetchMcpAuditInfoByCollection(apiCollectionId));
            } else {
                apiPromises.push(api.getSeveritiesCountPerCollection(apiCollectionId));
                apiPromises.push(IssuesApi.fetchIssues(0, 2000, ["OPEN"], [apiCollectionId], null, null, null, null, null, null, true, null));
            }

            let results = await Promise.allSettled(apiPromises);
            let stisEndpoints = results[0].status === 'fulfilled' ? results[0].value : {};
            let apiInfosData = results[1].status === 'fulfilled' ? results[1].value : {};
            sourceCodeData = results[2].status === 'fulfilled' ? results[2].value : {};

            if (isEndpointSecurityCategory()) {
                const mcpAuditResult = results[3].status === 'fulfilled' ? (results[3].value || []) : [];
                mcpListForRisk = mcpAuditResult;
                resourceNameToRiskMap = buildResourceNameToRiskMap(mcpListForRisk);
                apiInfoSeverityMap = {};
                issuesDataResp = {};
            } else {
                apiInfoSeverityMap = results[3].status === 'fulfilled' ? results[3].value : {};
                issuesDataResp = results[4].status === 'fulfilled' ? results[4].value : {};
            }

            // Initialize with empty sensitive params for fast UI loading
            sensitiveParamsResp = { data: { endpoints: [] } };
            setShowEmptyScreen(stisEndpoints?.list !== undefined && stisEndpoints?.list?.length === 0)
            apiEndpointsInCollection = stisEndpoints?.list !== undefined && stisEndpoints.list.map(x => { return { ...x._id, startTs: x.startTs, changesCount: x.changesCount, shadow: x.shadow ? x.shadow : false } })
            apiInfoListInCollection = apiInfosData.apiInfoList
            unusedEndpointsInCollection = stisEndpoints.unusedEndpoints
            setIsRedacted(apiInfosData.redacted)
            setCollectionIssuesData(issuesDataResp?.issues || []);
        }

        let sensitiveParams = sensitiveParamsResp.data.endpoints

        let sensitiveParamsMap = {}
        sensitiveParams.forEach(p => {
            let position = p.responseCode > -1 ? "response" : "request";
            let key = p.method + " " + p.url + " " + p.apiCollectionId
            if (!sensitiveParamsMap[key]) sensitiveParamsMap[key] = new Set()

            if (!p.subType) {
                p.subType = { name: "CUSTOM" }
            }

            sensitiveParamsMap[key].add({ name: p.subType, position: position})
        })

        apiEndpointsInCollection.forEach(apiEndpoint => {
            const key = apiEndpoint.method + " " + apiEndpoint.url + " " + apiEndpoint.apiCollectionId;
            const allSensitive = new Set(), sensitiveInResp = [], sensitiveInReq = [];

            sensitiveParamsMap[key]?.forEach(({ name, position }) => {
                allSensitive.add(name);
                (position === 'response' ? sensitiveInResp : sensitiveInReq).push(name);
            });

            Object.assign(apiEndpoint, {
                sensitive: allSensitive,
                sensitiveInReq,
                sensitiveInResp
            });
        })
        apiInfoSeverityMap = func.getSeverityCountPerEndpointList(apiInfoSeverityMap)

        let data = {}
        let allEndpoints = func.mergeApiInfoAndApiCollection(apiEndpointsInCollection, apiInfoListInCollection, collectionsMap,apiInfoSeverityMap)

        if (agenticView === 'config') {
            allEndpoints = allEndpoints.filter(e => e?.endpoint?.includes('/config/'))
        } else if (agenticView === 'skills') {
            allEndpoints = allEndpoints.filter(e => e?.endpoint?.includes('/skills/'))
        } else if (agenticView === 'plugins') {
            allEndpoints = allEndpoints.filter(e => e?.endpoint?.includes('/plugin/'))
        } else if (agenticView === 'mcp') {
            allEndpoints = allEndpoints.filter(e => !e?.endpoint?.includes('/skills/') && !e?.endpoint?.includes('/plugin/'))
        }

        // handle code analysis endpoints
        const codeAnalysisCollectionInfo = sourceCodeData.codeAnalysisCollectionInfo
        const codeAnalysisApisMap = codeAnalysisCollectionInfo?.codeAnalysisApisMap
        let shadowApis = []
        setLoading(false)
        if (codeAnalysisApisMap) {
            // Don't show empty screen if there are codeanalysis endpoints present
            if (codeAnalysisApisMap && Object.keys(codeAnalysisApisMap).length > 0) {
                setShowEmptyScreen(false)
            }
            shadowApis = { ...codeAnalysisApisMap }

            // Find shadow endpoints and map api endpoint location
            allEndpoints.forEach(api => {
                let apiEndpoint = transform.getTruncatedUrl(api.endpoint)
                // ensure apiEndpoint does not end with a slash
                if (apiEndpoint !== "/" && apiEndpoint.endsWith("/")) 
                    apiEndpoint = apiEndpoint.slice(0, -1)

                const apiKey = api.method + " " + apiEndpoint

                if (Object.hasOwn(codeAnalysisApisMap, apiKey)) {
                    const codeAnalysisApi = codeAnalysisApisMap[apiKey]
                    const location = codeAnalysisApi.location
                    api.sourceLocation = codeAnalysisApi.location.filePath
                    api.sourceLocationComp = <SourceLocation location={location} />

                    delete shadowApis[apiKey]
                }
                else {
                    api.source_location = ""
                }
            })

            shadowApis = Object.entries(shadowApis).map(([ codeAnalysisApiKey, codeAnalysisApi ]) => {
                const {id, lastSeenTs, discoveredTs, location,  } = codeAnalysisApi
                const { method, endpoint} = id

                return {
                    id: codeAnalysisApiKey,
                    endpointComp: <GetPrettifyEndpoint method={method} url={endpoint} isNew={false} />,
                    method: method,
                    endpoint: endpoint,
                    apiCollectionId: apiCollectionId,
                    codeAnalysisEndpoint: true,
                    sourceLocation: location.filePath, 
                    sourceLocationComp: <SourceLocation location={location} />,
                    parameterisedEndpoint: method + " " + endpoint,
                    apiCollectionName: collectionsMap[apiCollectionId],
                    last_seen: func.prettifyEpoch(lastSeenTs),
                    added: func.prettifyEpoch(discoveredTs),
                    descriptionComp: (<Box maxWidth="300px"><TooltipText tooltip={codeAnalysisApi.description} text={codeAnalysisApi.description}/></Box>),
                }
            })
        }

        // MEMORY OPTIMIZATION: Limit rendered items to prevent browser crash with large collections
        const INITIAL_RENDER_LIMIT = 50;
        const shouldOptimizeEndpoints = allEndpoints.length > INITIAL_RENDER_LIMIT;

        // enrich with collection tags (env types) for API group view
        const collectionTagsMap = {}
        ;(allCollections || []).forEach((c) => {
            const envType = c?.envType
            const envTypeList = envType?.map(func.formatCollectionType) || []
            collectionTagsMap[c.id] = {
                list: envTypeList,
                comp: getTagsCompactComponent(envTypeList, 2),
                str: envTypeList.join(" ")
            }
        })

        // Component Risk Analysis: single map (like sensitiveParamsMap) — build once, apply when building endpoint objects
        const getComponentRiskCompForEndpoint = (endpointUrl) => {
            if (!isEndpointSecurityCategory() || !resourceNameToRiskMap.size) return null;
            return <ComponentRiskAnalysisBadges componentRiskAnalysis={getRiskAnalysisForEndpoint(endpointUrl, resourceNameToRiskMap)} />;
        };

        const riskCompByEndpoint = new Map();
        const setRiskCompIfMissing = (item) => {
            if (item?.endpoint && !riskCompByEndpoint.has(item.endpoint)) {
                riskCompByEndpoint.set(item.endpoint, getComponentRiskCompForEndpoint(item.endpoint));
            }
        };
        allEndpoints.forEach(setRiskCompIfMissing);
        shadowApis.forEach(setRiskCompIfMissing);
        shadowApis = shadowApis.map((s) => ({
            ...s,
            componentRiskAnalysisComp: riskCompByEndpoint.get(s.endpoint) ?? null
        }));

        // Step 1: Create lightweight objects for ALL endpoints (for filtering & counting only)
        const allEndpointsLight = allEndpoints.map((obj) => {
            const endpointTagsFormatted = (obj.tagsList || []).map(func.formatCollectionType);
            return {
                ...obj,
                tagsComp: endpointTagsFormatted.length > 0 ? getTagsCompactComponent(endpointTagsFormatted) : null,
                tagsString: endpointTagsFormatted.join(" "),
                tagsFilterList: endpointTagsFormatted,
                isNew: transform.isNewEndpoint(obj.lastSeenTs),
                open:  obj.auth_type === undefined || obj.auth_type.toLowerCase() === "unauthenticated" || obj.auth_type.toLowerCase() === "no auth type found",
                componentRiskAnalysisComp: riskCompByEndpoint.get(obj.endpoint) ?? null
            };
        });

        // Single pass through endpoints for all filtering and checks
        const result = allEndpointsLight.reduce((acc, obj) => {
            // Check for OpenAPI sources
            if (obj.sources) {
                const hasOpenAPISource = obj.sources.hasOwnProperty("OPEN_API");
                if (hasOpenAPISource) {
                    acc.hasOpenAPI = true;
                }
                if (!sourcesBackfilled) {
                    acc.needsBackfill = true;
                }

                // Zombie endpoints: only OPEN_API source
                if (Object.keys(obj.sources).length === 1 && hasOpenAPISource) {
                    acc.zombieEndpoints.push(obj);
                }

                // Undocumented endpoints: has sources but no OPEN_API
                if (!hasOpenAPISource) {
                    acc.undocumentedEndpoints.push(obj);
                }
            }

            // Filter for other tabs
            if (obj.sensitive && obj.sensitive.size > 0) {
                acc.sensitiveEndpoints.push(obj);
            }
            if (obj.riskScore >= 4) {
                acc.highRiskEndpoints.push(obj);
            }
            if (obj.isNew) {
                acc.newEndpoints.push(obj);
            }
            if (obj.open) {
                acc.noAuthEndpoints.push(obj);
            }

            return acc;
        }, {
            hasOpenAPI: false,
            needsBackfill: false,
            sensitiveEndpoints: [],
            highRiskEndpoints: [],
            newEndpoints: [],
            noAuthEndpoints: [],
            zombieEndpoints: [],
            undocumentedEndpoints: []
        });

        // Set state if backfill is needed
        if (result.needsBackfill) {
            setSourcesBackfilled(true);
        }

        const sensitiveEndpoints = result.sensitiveEndpoints;
        const highRiskEndpoints = result.highRiskEndpoints;
        const newEndpoints = result.newEndpoints;
        const noAuthEndpoints = result.noAuthEndpoints;
        const zombieEndpoints = result.zombieEndpoints;
        const undocumentedEndpoints = result.hasOpenAPI ? result.undocumentedEndpoints : [];

        // Step 2: Store accurate counts (from ALL endpoints)
        data['_counts'] = {
            all: allEndpointsLight.length + shadowApis.length,
            sensitive: sensitiveEndpoints.length,
            high_risk: highRiskEndpoints.length,
            new: newEndpoints.length,
            no_auth: noAuthEndpoints.length,
            shadow: shadowApis.length + undocumentedEndpoints.length,
            zombie: zombieEndpoints.length
        };

        // Step 3: Helper function to prettify a page of data with tags applied
        const prettifyPageWithTags = (pageData) => {
            const prettified = transform.prettifyEndpointsData(pageData);
            prettified.forEach((obj) => {
                const endpointTagsFormatted = (obj.tagsList || []).map(func.formatCollectionType);
                if (endpointTagsFormatted.length > 0) {
                    obj.tagsComp = getTagsCompactComponent(endpointTagsFormatted);
                    obj.tagsString = endpointTagsFormatted.join(" ");
                    obj.tagsFilterList = endpointTagsFormatted;
                } else {
                    obj.tagsComp = null;
                    obj.tagsString = "";
                    obj.tagsFilterList = [];
                }
            });
            return prettified;
        };

        if (shouldOptimizeEndpoints) {
            // Large collection: use lazy prettification - pass raw data and prettify on demand per page

            // For 'all' tab: mix raw allEndpointsLight + already prettified shadowApis
            data['all'] = [...allEndpointsLight, ...shadowApis];
            data['all']._prettifyPageData = (pageData) => {
                return pageData.map((item) =>
                    item.codeAnalysisEndpoint === true ? item : prettifyPageWithTags([item])[0]
                );
            };

            data['sensitive'] = sensitiveEndpoints;
            data['sensitive']._prettifyPageData = prettifyPageWithTags;

            data['high_risk'] = highRiskEndpoints;
            data['high_risk']._prettifyPageData = prettifyPageWithTags;

            data['new'] = newEndpoints;
            data['new']._prettifyPageData = prettifyPageWithTags;

            data['no_auth'] = noAuthEndpoints;
            data['no_auth']._prettifyPageData = prettifyPageWithTags;

            // For 'shadow' tab: mix shadowApis (prettified) + undocumentedEndpoints (raw)
            data['shadow'] = [...shadowApis, ...undocumentedEndpoints];
            data['shadow']._prettifyPageData = (pageData) => {
                return pageData.map(item =>
                    item.codeAnalysisEndpoint === true ? item : prettifyPageWithTags([item])[0]
                );
            };

            data['zombie'] = zombieEndpoints;
            data['zombie']._prettifyPageData = prettifyPageWithTags;
        } else {
            // Small collection: render all normally
            const prettifyData = transform.prettifyEndpointsData(allEndpointsLight);
            prettifyData.forEach((obj) => {
                const endpointTagsFormatted = (obj.tagsList || []).map(func.formatCollectionType);
                if (endpointTagsFormatted.length > 0) {
                    obj.tagsComp = getTagsCompactComponent(endpointTagsFormatted);
                    obj.tagsString = endpointTagsFormatted.join(" ");
                    obj.tagsFilterList = endpointTagsFormatted;
                } else {
                    obj.tagsComp = null;
                    obj.tagsString = "";
                    obj.tagsFilterList = [];
                }
            });

            data['all'] = [...prettifyData, ...shadowApis];
            data['sensitive'] = sensitiveEndpoints.filter(x => x.sensitive && x.sensitive.size > 0);
            data['high_risk'] = prettifyData.filter(x => x.riskScore >= 4);
            data['new'] = prettifyData.filter(x => x.isNew);
            data['no_auth'] = prettifyData.filter(x => x.open);
            // Filter undocumented endpoints from prettified data to ensure all fields are present
            const undocumentedEndpointsSet = new Set(undocumentedEndpoints.map(u => u.method + " " + u.endpoint + " " + u.apiCollectionId));
            const prettifiedUndocumentedEndpoints = prettifyData.filter(x => undocumentedEndpointsSet.has(x.method + " " + x.endpoint + " " + x.apiCollectionId));
            data['shadow'] = [...shadowApis, ...prettifiedUndocumentedEndpoints];
            // Filter zombie endpoints from prettified data to ensure all fields are present
            const zombieEndpointsSet = new Set(zombieEndpoints.map(z => z.method + " " + z.endpoint + " " + z.apiCollectionId));
            data['zombie'] = prettifyData.filter(x => zombieEndpointsSet.has(x.method + " " + x.endpoint + " " + x.apiCollectionId));
        }
        setEndpointData(data)
        setSelectedTab("all")
        setSelected(0)

        setApiEndpoints(apiEndpointsInCollection)
        setApiInfoList(apiInfoListInCollection)
        setUnusedEndpoints(unusedEndpointsInCollection)
        
        // Load sensitive parameters asynchronously and update the data when ready
        if (!isQueryPage) {
            // Use setTimeout to ensure state is set before we try to update it
            setTimeout(() => {
                api.loadSensitiveParameters(apiCollectionId).then((sensitiveResp) => {
                    // Process the sensitive params
                    let sensitiveParams = sensitiveResp.data.endpoints;
                    let sensitiveParamsMap = {};
                    
                    sensitiveParams.forEach(p => {
                        let position = p.responseCode > -1 ? "response" : "request";
                        let key = p.method + " " + p.url + " " + p.apiCollectionId;
                        if (!sensitiveParamsMap[key]) sensitiveParamsMap[key] = new Set();
                        
                        if (!p.subType) {
                            p.subType = { name: "CUSTOM" };
                        }
                        
                        sensitiveParamsMap[key].add({ name: p.subType, position: position});
                    });

                    // Get current state to check if optimization is enabled
                    const currentEndpointData = endpointData;
                    const hasLazyPrettification = currentEndpointData['all']?._prettifyPageData !== undefined;

                    let currentPrettyData = [...data['all']];
                    currentPrettyData.forEach(apiEndpoint => {
                        const key = apiEndpoint.method + " " + apiEndpoint.endpoint + " " + apiEndpoint.apiCollectionId;
                        const allSensitive = new Set(), sensitiveInResp = [], sensitiveInReq = [];

                        sensitiveParamsMap[key]?.forEach(({ name, position }) => {
                            allSensitive.add(name);
                            (position === 'response' ? sensitiveInResp : sensitiveInReq).push(name);
                        });

                        const sensitiveTags = [...func.convertSensitiveTags(allSensitive)]

                        Object.assign(apiEndpoint, {
                            sensitive: allSensitive,
                            sensitiveTags,
                            sensitiveInReq: [...func.convertSensitiveTags(sensitiveInReq)],
                            sensitiveInResp: [...func.convertSensitiveTags(sensitiveInResp)],
                            // Only create prettified component if NOT using lazy prettification
                            sensitiveTagsComp: hasLazyPrettification ? undefined : transform.prettifySubtypes(sensitiveTags)
                        });
                    })

                    // MEMORY OPTIMIZATION: Preserve _actualTotal and _prettifyPageData properties when updating data
                    const preserveArrayProperties = (oldArray, newArray) => {
                        if (oldArray._actualTotal !== undefined) {
                            newArray._actualTotal = oldArray._actualTotal;
                        }
                        if (oldArray._prettifyPageData !== undefined) {
                            newArray._prettifyPageData = oldArray._prettifyPageData;
                        }
                        return newArray;
                    };

                    data['all'] = preserveArrayProperties(data['all'], currentPrettyData);
                    data['sensitive'] = preserveArrayProperties(data['sensitive'], currentPrettyData.filter(x => x.sensitive && x.sensitive.size > 0));
                    data['high_risk'] = preserveArrayProperties(data['high_risk'], currentPrettyData.filter(x=> x.riskScore >= 4));
                    data['new'] = preserveArrayProperties(data['new'], currentPrettyData.filter(x=> x.isNew));
                    data['no_auth'] = preserveArrayProperties(data['no_auth'], currentPrettyData.filter(x => x.open));
                    setEndpointData(data)
                    setCurrentKey(Date.now()) // force remount InlineEditableText component to reset filters
                }).catch((err) => {
                    console.error("Failed to load sensitive parameters:", err);
                });
            }, 100); // Small delay to ensure state is set
        }
    }

    useEffect(() => {
        if (!endpointData || !endpointData["all"] || !selectedUrl || !selectedMethod) return
        let allData = endpointData["all"]

        const selectedApiDetail = allData.filter((x) => {
            return selectedUrl === x.endpoint && selectedMethod === x.method
        })

        if (!selectedApiDetail || selectedApiDetail.length === 0)  return

        setApiDetail(selectedApiDetail[0])
        setShowDetails(true)

    }, [selectedUrl, selectedMethod, endpointData])


    useEffect(() => {
        fetchData()
    }, [apiCollectionId, endpointListFromConditions, agenticView])

    useEffect(() => {
        if (pageTitle !== collectionsMap[apiCollectionId]) { 
            setPageTitle(collectionsMap[apiCollectionId])
        }

        setDescription(collectionsObj?.description || "")
        setEditableDescription(collectionsObj?.description || "")
    }, [collectionsMap[apiCollectionId]])

    const resourceName = {
        singular: mapLabel('endpoint', getDashboardCategory()),
        plural: mapLabel('endpoints', getDashboardCategory()),
    };

    const getFilteredItems = (filteredItems) => {
        setFilteredEndpoints(filteredItems)
    }

    function handleRowClick(data) {
        // Strip all React element fields (*Comp) and any non-serializable objects
        // to prevent JSON.stringify circular reference errors in ApiDetails
        const tmp = Object.fromEntries(
            Object.entries(data).filter(([k, v]) => {
                if (k.endsWith('Comp')) return false
                if (isValidElement(v)) return false
                return true
            })
        )

        const sameRow = func.deepComparison(apiDetail, tmp);
        if (!sameRow) {
            setShowDetails(true)
        } else {
            setShowDetails(!showDetails)
        }
        setApiDetail((prev) => {
            if (sameRow) {
                return prev;
            }
            return { ...tmp }
        })
    }

    

    function handleRefresh() {
        fetchData()
        func.setToast(true, false, "Endpoints refreshed")
    }

    function computeApiGroup() {
        api.computeCustomCollections(pageTitle);
        func.setToast(true, false, mapLabel('API group', getDashboardCategory()) + " is being computed.")
    }

    function redactCheckBoxClicked(){
        if(!redacted){
            setShowRedactModal(true)
        } else {
            setIsRedacted(false)
            redactCollection();
        }
    }

    function redactCollection(){
        setShowRedactModal(false)
        var updatedRedacted = !redacted;
        api.redactCollection(apiCollectionId, updatedRedacted).then(resp => {
            setIsRedacted(updatedRedacted)
            func.setToast(true, false, updatedRedacted ? "Collection redacted" : "Collection unredacted")
        })
    }

    function deleteApisAction() {
        setShowDeleteApiModal(false)
        var apiObjects = apis.map((x) => {
            let tmp = x.split("###");
            return {
                method: tmp[0],
                url: tmp[1],
                apiCollectionId: parseInt(tmp[2])
            }
        }) 
    
    
        api.deleteApis(apiObjects).then(resp => {
            func.setToast(true, false, mapLabel('APIs', getDashboardCategory()) + " deleted successfully. Refresh to see the changes.")
        }).catch (err => {
            func.setToast(true, true, "There was some error deleting the " + mapLabel('APIs', getDashboardCategory()) + ". Please contact support@akto.io for assistance")
        })
    }

    async function exportOpenApi() {
        let lastFetchedUrl = null;
        let lastFetchedMethod = null;
        for (let index = 0; index < 10; index++) {
            let result = await api.downloadOpenApiFile(apiCollectionId, lastFetchedUrl, lastFetchedMethod)
            let openApiString = result["openAPIString"]
            let blob = new Blob([openApiString], {
                type: "application/json",
            });
            const fileName = "open_api_" + collectionsMap[apiCollectionId] + ".json";
            saveAs(blob, fileName);

            lastFetchedUrl = result["lastFetchedUrl"]
            lastFetchedMethod = result["lastFetchedMethod"]

            if (!lastFetchedUrl || !lastFetchedMethod) break;
        }
        func.setToast(true, false, <div data-testid="openapi_spec_download_message">OpenAPI spec downloaded successfully</div>)
    }

    async function exportOpenApiForSelectedApi() {
        const apiInfoKeyList = selectedResourcesForPrimaryAction.map(str => {
            const parts = str.split('###')

            const method = parts[0]
            const url = parts[1]
            const apiCollectionId = parseInt(parts[2], 10)

            return {
                apiCollectionId: apiCollectionId,
                method: method,
                url: url
            }
        })
        let result = await api.downloadOpenApiFileForSelectedApis(apiInfoKeyList, apiCollectionId)
        let openApiString = result["openAPIString"]
        let blob = new Blob([openApiString], {
            type: "application/json",
        });
        const fileName = "open_api_" + collectionsMap[apiCollectionId] + ".json";
        saveAs(blob, fileName);

        func.setToast(true, false, <div data-testid="openapi_spec_download_message">OpenAPI spec downloaded successfully</div>)
    }

    function deleteApis(selectedResources){

            setActionOperation(Operation.REMOVE)
            setApis(selectedResources)
            setShowDeleteApiModal(true);
    }

    function exportCsv(selectedResources = []) {
        const selectedResourcesSet = new Set(selectedResources)
        if (!loading) {
            let headerTextToValueMap = Object.fromEntries(headers.map(x => [x.text, x.type === CellType.TEXT ? x.value : x.textValue]).filter(x => x[0] && x[0].length > 0));

            let csv = Object.keys(headerTextToValueMap).join(",") + "\r\n"
            const allEndpoints = endpointData['all']
            allEndpoints.forEach(i => {
                if(selectedResources.length === 0 || selectedResourcesSet.has(i.id)){
                    csv += Object.values(headerTextToValueMap).map(h => (i[h] || "-")).join(",") + "\r\n"
                }
            })
            let blob = new Blob([csv], {
                type: "application/csvcharset=UTF-8"
            });
            saveAs(blob, ("All endpoints.csv"));
            func.setToast(true, false, <div data-testid="csv_download_message">CSV exported successfully</div>)
        }
    }

    async function exportPostman() {
        let result;
        if(selectedResourcesForPrimaryAction && selectedResourcesForPrimaryAction.length > 0) {
            const apiInfoKeyList = selectedResourcesForPrimaryAction.map(str => {
                const parts = str.split('###')

                const method = parts[0]
                const url = parts[1]
                const apiCollectionId = parseInt(parts[2], 10)

                return {
                    apiCollectionId: apiCollectionId,
                    method: method,
                    url: url
                }
            })

            result = await api.exportToPostmanForSelectedApis(apiInfoKeyList, apiCollectionId)
        } else {
            result = await api.exportToPostman(apiCollectionId)
        }

        if (result)
        func.setToast(true, false, "We have initiated export to Postman, checkout API section on your Postman app in sometime.")
    }

    const [showWorkflowTests, setShowWorkflowTests] = useState(false)

    function toggleWorkflowTests() {
        setShowWorkflowTests(!showWorkflowTests)
    }

    function disambiguateLabel(key, value) {
        if(key.includes("dateRange")){
            return new Date(Date.parse(value.since)).toDateString() + " - " + new Date(Date.parse(value.until)).toDateString();
        }
        switch (key) {
            case "parameterisedEndpoint":
                return func.convertToDisambiguateLabelObj(value, null, 1)
            case "method":
                return func.convertToDisambiguateLabelObj(value, null, 3)
            default:
              return func.convertToDisambiguateLabelObj(value, null, 2);
          }          
    }

    function uploadOpenApiFile(file, isAiAgent = false) {
        setOpenAPIfile(file)
        if(isAiAgent){
            uploadOpenFileWithSource("OPEN_API", file, isAiAgent)
        }
        else if (!isApiGroup && !(collectionsObj?.hostName && collectionsObj?.hostName?.length > 0) && !sourcesBackfilled) {
            setShowSourceDialog(true)
        } else {
            uploadOpenFileWithSource(null, file)
        }
    }

    function uploadGraphQLSchemaFile(file) {
        const reader = new FileReader();
        reader.readAsText(file);
        reader.onload = async () => {
            try {
                await api.uploadGraphQLSchema(apiCollectionId, reader.result);
                func.setToast(true, false, "GraphQL schema uploaded successfully");
            } catch (e) {
                func.setToast(true, true, "Failed to upload GraphQL schema: " + (e?.response?.data?.actionErrors?.[0] || e.message));
            }
        };
    }

    function uploadOpenFileWithSource(source, file, isAiAgent = false, skipLiveReplay = false) {
        const reader = new FileReader();
        if (!file) {
            file = openAPIfile
        }
        reader.readAsText(file)

        reader.onload = async () => {
            const formData = new FormData();
            formData.append("openAPIString", reader.result)
            formData.append("apiCollectionId", apiCollectionId);
            formData.append("triggeredWithAIAgent", isAiAgent);
            formData.append("skipLiveReplay", skipLiveReplay);
            if (source) {
                formData.append("source", source)
            }
            func.setToast(true, false, "We are uploading your openapi file, please don't refresh the page!")

            api.uploadOpenApiFile(formData).then(resp => {
                if (file.size > 2097152) {
                    func.setToast(true, false, "We have successfully read your file")
                }
                else {
                    func.setToast(true, false, "Your Openapi file has been successfully processed")
                }
                if(isAiAgent) {
                    window.open("/dashboard/observe/" + apiCollectionId + "/open-api-upload", "_blank")
                } else {
                    fetchData()
                }
            }).catch(err => {
                console.log(err);
                if (err.message.includes(404)) {
                    func.setToast(true, true, "Please limit the file size to less than 50 MB")
                } else {
                    let message = err?.response?.data?.actionErrors?.[0] || "Something went wrong while processing the file"
                    func.setToast(true, true, message)
                }
            })
        }
    }
    
    const showOnlyUnique = () => {
        const endpoints = endpointData["all"]
        // unique endpoint is who has method same and url same
        // here endpoint can duplicated as in some cases the url doesn't start with /
        // so matching with removing first letter if slash is first letter
        const uniqueEndpoints = endpoints.filter((endpoint, index, self) =>
            index === self.findIndex((t) => t.method === endpoint.method && t.endpoint.replace(/^\//, '') === endpoint.endpoint.replace(/^\//, ''))
        )

        // MEMORY OPTIMIZATION: Preserve _actualTotal properties
        const preserveActualTotal = (oldArray, newArray) => {
            if (oldArray?._actualTotal !== undefined) {
                newArray._actualTotal = oldArray._actualTotal;
            }
            return newArray;
        };

        const data = {}
        data['all'] = preserveActualTotal(endpointData['all'], uniqueEndpoints);
        data['sensitive'] = preserveActualTotal(endpointData['sensitive'], uniqueEndpoints.filter(x => x.sensitive && x.sensitive.size > 0));
        data['high_risk'] = preserveActualTotal(endpointData['high_risk'], uniqueEndpoints.filter(x=> x.riskScore >= 4));
        data['new'] = preserveActualTotal(endpointData['new'], uniqueEndpoints.filter(x=> x.isNew));
        data['no_auth'] = preserveActualTotal(endpointData['no_auth'], uniqueEndpoints.filter(x => x.open));
        setEndpointData(data)
    }

    function handleFileChange(file) {
        if (file) {
            const reader = new FileReader();

            let isHar = file.name.endsWith(".har")
            if (isHar && file.size >= 52428800) {
                func.setToast(true, true, "Please limit the file size to less than 50 MB")
                return
            }
            let isJson = file.name.endsWith(".json")
            let isYaml = file.name.endsWith(".yaml") || file.name.endsWith(".yml")
            let isPcap = file.name.endsWith(".pcap")
            if (isHar || isJson || isYaml) {
                reader.readAsText(file)
            } else if (isPcap) {
                reader.readAsArrayBuffer(new Blob([file]))
            }
            reader.onload = async () => {
                let skipKafka = false;//window.location.href.indexOf("http://localhost") != -1
                if (isHar) {
                    const formData = new FormData();
                    formData.append("harString", reader.result)
                    formData.append("hsFile", reader.result)
                    formData.append("skipKafka", skipKafka)
                    formData.append("apiCollectionId", apiCollectionId);
                    func.setToast(true, false, "We are uploading your har file, please don't refresh the page!")

                    api.uploadHarFile(formData).then(resp => {
                        if (file.size > 2097152) {
                            func.setToast(true, false, "We have successfully read your file")
                        }
                        else {
                            func.setToast(true, false, "Your Har file has been successfully processed")
                        }
                        fetchData()
                    }).catch(err => {
                        if (err.message.includes(404)) {
                            func.setToast(true, true, "Please limit the file size to less than 50 MB")
                        } else {
                            let message = err?.response?.data?.actionErrors?.[0] || "Something went wrong while processing the file"
                            func.setToast(true, true, message)
                        }
                    })

                } else if (isPcap) {
                    var arrayBuffer = reader.result
                    var bytes = new Uint8Array(arrayBuffer);

                    await api.uploadTcpFile([...bytes], apiCollectionId, skipKafka)
                }
            }
        }
    }

    // function displayGPT(){
    //     setIsGptScreenActive(true)
    //     let requestObj = {key: "COLLECTION",filteredItems: filteredEndpoints,apiCollectionId: Number(apiCollectionId)}
    //     const activePrompts = dashboardFunc.getPrompts(requestObj)
    //     setPrompts(activePrompts)
    //
    // }

    function getTagsCompactComponent(envTypeList) {
        const list = envTypeList || []
        // Use shared badge renderer to show 1 tag and a +N badge with tooltip inline
        return transform.getCollectionTypeList(list, 1, false)
    }

    function getCollectionTypeListComp(collectionsObj) {
        const envType = collectionsObj?.envType
        const envTypeList = envType?.map(func.formatCollectionType) || []

        return transform.getCollectionTypeList(envTypeList, 5, true)
    }

    function getEmptyScreenText(collectionsObj) {
        const typeTag = findTypeTag(collectionsObj?.envType);
        if (typeTag?.keyName === TYPE_TAG_KEYS.MCP_SERVER) {
            return {
                headingText: "Discover MCP tools to get started",
                description: "Your MCP server collection is currently empty."
            };
        } else if (typeTag?.keyName === TYPE_TAG_KEYS.GEN_AI) {
            return {
                headingText: "Discover AI endpoints to get started",
                description: "Your AI agent collection is currently empty."
            };
        } else if (typeTag?.keyName === TYPE_TAG_KEYS.BROWSER_LLM) {
            return {
                headingText: "Discover LLM endpoints to get started",
                description: "Your LLM collection is currently empty."
            };
        }
        return {
            headingText: "Discover " + mapLabel('APIs', getDashboardCategory()) + " to get started",
            description: "Your " + mapLabel('API', getDashboardCategory()) + " collection is currently empty. Import " + mapLabel('APIs', getDashboardCategory()) + " from other collections now."
        };
    }

    const collectionsObj = (allCollections && allCollections.length > 0) ? allCollections.filter(x => Number(x.id) === Number(apiCollectionId))[0] : {}

    const isAgentProxyCollection = Array.isArray(collectionsObj?.envType) &&
        collectionsObj.envType.some(tag => tag.keyName === 'agent-proxy')

    const _tags = collectionsObj?.envType || []
    const isCopilotCollection = _tags.some(t => t.keyName === 'source' && t.value === 'COPILOT_STUDIO') && _tags.some(t => t.keyName === 'bot-name')
    const isCopilotUnpublished = isCopilotCollection && !_tags.some(t => t.keyName === 'bot-published-state')

    const isApiGroup = collectionsObj?.type === 'API_GROUP'
    const isHostnameCollection = hostNameMap[collectionsObj?.id] !== null && hostNameMap[collectionsObj?.id] !== undefined
    const collectionTypeListComp = getCollectionTypeListComp(collectionsObj)

    // View toggle configurations for DRY principle
    const viewConfigs = [
        {
            key: 'sequences',
            label: 'Display session explorer',
            state: showSequencesFlow,
            setState: setShowSequencesFlow,
            condition: !isEndpointSecurityCategory()
        },
        {
            key: 'dependencies',
            label: 'Display dependencies graph',
            state: showSwaggerDependenciesFlow,
            setState: setShowSwaggerDependenciesFlow,
            condition: !isApiGroup && !isHostnameCollection && hasAccessToDiscoveryAgent
        },
        {
            key: 'schema',
            label: 'View Schema',
            state: showSchemaView,
            setState: setShowSchemaView,
            condition: !isEndpointSecurityCategory()
        },
        {
            key: 'graphqlTree',
            label: 'Display GraphQL tree view',
            state: treeViewMode === 'graphql',
            setState: (on) => setTreeViewMode(prev => on ? 'graphql' : (prev === 'graphql' ? null : prev)),
            condition: isGraphQLCollection
        },
        {
            key: 'restTree',
            label: 'Display REST tree view',
            state: treeViewMode === 'rest',
            setState: (on) => setTreeViewMode(prev => on ? 'rest' : (prev === 'rest' ? null : prev)),
            condition: !isEndpointSecurityCategory() && !isGraphQLCollection
        }
    ];

    // Helper to create toggle item for switch view menu
    const createViewToggleItem = (config) => {
        if (!config.condition) return null;

        return {
            content: config.state ? "Display table view" : config.label,
            onAction: () => {
                config.setState(!config.state);
                // Reset all other views (mutual exclusion)
                viewConfigs.forEach(c => {
                    if (c.key !== config.key) c.setState(false);
                });
                setExportOpen(false);
            },
            prefix: <Box width="24px"><Icon source={config.state ? HideMinor : ViewMinor} /></Box>
        };
    };

    const secondaryActionsComponent = (
        <HorizontalStack gap="2">

            <Popover
                active={exportOpen}
                activator={(
                    <Button onClick={() => setExportOpen(true)} disclosure>
                        <div data-testid="more_actions_button">More Actions</div>
                    </Button>
                )}
                autofocusTarget="first-node"
                onClose={() => { setExportOpen(false) }}
                preferredAlignment="right"
            >
                <div className="inventory-list">
                <ActionList
                    sections={withPermissions([
                        ...(() => {
                            const switchViewItems = viewConfigs
                                .map(config => createViewToggleItem(config))
                                .filter(Boolean)
                            return switchViewItems.length > 0 ? [{ title: 'Switch view', items: switchViewItems }] : []
                        })(),
                        ...(showSequencesFlow || showSwaggerDependenciesFlow || showSchemaView ? [] : [
                            {
                                title:'Re-Compute',
                                items: [
                                    {
                                        content: 'Refresh',
                                        onAction: () => { handleRefresh(); setExportOpen(false) },
                                    },
                                    isApiGroup ? {
                                        content: 'Re-compute ' + mapLabel('API Group', getDashboardCategory()),
                                        onAction: () => { computeApiGroup(); setExportOpen(false) },
                                        requires: 'api/computeCustomCollections'
                                    }: {}
                                ]
                            },
                            {
                                title: 'Upload',
                                items: [
                                    !isApiGroup && !isGraphQLCollection && makeUploadItem('.json,.yaml,.yml', 'Upload OpenAPI file', 'Upload OpenAPI file', file => { uploadOpenApiFile(file); setExportOpen(false) }, canCall('api/importDataFromOpenApiSpec')),
                                    !isApiGroup && isGraphQLCollection && makeUploadItem('.graphql,.gql', 'Upload GraphQL schema', 'Upload GraphQL schema', file => { uploadGraphQLSchemaFile(file); setExportOpen(false) }, canCall('api/uploadGraphQLSchema')),
                                    !isApiGroup && !(isHostnameCollection) && !canCall('api/uploadHar') && makeUploadItem('.har', 'Upload traffic(.har)', 'Upload har file', null, false),
                                    !isApiGroup && !(isHostnameCollection) && canCall('api/uploadHar') && {
                                        content: '',
                                        prefix:  (<Box width="160px" >
                                            <UploadFile
                                                fileFormat=".har"
                                                fileChanged={file => {handleFileChange(file); setExportOpen(false)}}
                                                tooltipText="Upload traffic(.har)"
                                                label={(
                                                    <div style={{ display: "flex", gap:'6px' }}>
                                                        <Box>
                                                            <Icon source={FileMinor} />
                                                        </Box>
                                                        <Text>Upload har file</Text>
                                                    </div>
                                                )}
                                                primary={false} 
                                            />
                                        </Box>)
                                    },
                                    !isApiGroup && (!isHostnameCollection && hasAccessToDiscoveryAgent) && !canCall('api/importDataFromOpenApiSpec') && { content: 'Upload using AI', prefix: <Icon source={MagicMinor} />, ...whenAllowed(false) },
                                    !isApiGroup && (!isHostnameCollection && hasAccessToDiscoveryAgent) && canCall('api/importDataFromOpenApiSpec') && {
                                        content: '',
                                        prefix: (<Box width="160px" >
                                            <UploadFile
                                                fileFormat=".json"
                                                fileChanged={file => {uploadOpenApiFile(file, true); setExportOpen(false)}}
                                                tooltipText="Test using AI Agent"
                                                label={(
                                                    <div style={{ display: "flex", gap:'6px' }}>
                                                        <Box>
                                                            <Icon source={MagicMinor} />
                                                        </Box>
                                                        <Text>Upload using AI</Text>
                                                    </div>
                                                )}
                                                primary={false} 
                                            />
                                        </Box>)
                                    }
                                ]
                            },
                            {
                                title: 'Export as',
                                items: [
                                    {
                                        content: 'OpenAPI spec',
                                        onAction: () => { (selectedResourcesForPrimaryAction && selectedResourcesForPrimaryAction.length > 0) ? exportOpenApiForSelectedApi() : exportOpenApi()},
                                        requires: 'api/generateOpenApiFile'
                                    },
                                    {
                                        content: 'Postman',
                                        onAction: () => { exportPostman(); setExportOpen(false) },
                                        requires: 'api/createPostmanApi'
                                    },
                                    {
                                        content: 'CSV',
                                        onAction: () => { exportCsv(); setExportOpen(false) },
                                    }
                                ]
                            },
                            {
                                title: 'Others',
                                items: [
                                    isAgenticSecurityCategory() && {
                                        content: 'Add system prompt',
                                        onAction: () => { addSystemPrompt() },
                                        prefix: <Box><Icon source={EditMinor} /></Box>,
                                        requires: 'api/saveCollectionDescription'
                                    },
                                    {
                                        content: `${showWorkflowTests ? "Hide" : "Show"} workflow tests`,
                                        onAction: () => { toggleWorkflowTests(); setExportOpen(false) },
                                    },
                                    {
                                        content: '',
                                        prefix: <Box paddingInlineStart={"2"}><Checkbox
                                                    label='Redact'
                                                    checked={redacted}
                                                    onChange={() => redactCheckBoxClicked()}
                                                    disabled={!canCall('api/redactCollection')}
                                                /></Box>,
                                        onAction: () => { redactCheckBoxClicked() },
                                        requires: 'api/redactCollection'
                                    },
                                    window?.USER_NAME?.includes("@akto.io") && {
                                        content: 'Show only unique endpoints',
                                        onAction: () => { showOnlyUnique() },
                                    }
                                ]
                            }
                        ])
                    ])}
                />
                </div>
            </Popover>

            {isApiGroup &&collectionsObj?.automated !== true ? <AllowedAction allowed={canCall('api/updateCustomCollection')}><Button onClick={() => navigate("/dashboard/observe/query_mode?collectionId=" + apiCollectionId)}>Edit conditions</Button></AllowedAction> : null}

            {/* {isGptActive ? <Button onClick={displayGPT} disabled={showEmptyScreen}>Ask AktoGPT</Button>: null} */}

            {/* Hide Run Test button for Endpoint Security */}
            {!isEndpointSecurityCategory() && (
                <RunTest
                    apiCollectionId={apiCollectionId}
                    endpoints={filteredEndpoints}
                    filtered={loading ? false : filteredEndpoints.length !== endpointData["all"].length}
                    runTestFromOutside={runTests}
                    closeRunTest={() => setRunTests(false)}
                    disabled={showEmptyScreen || !canCall('api/startTest') || (collectionsObj?.isOutOfTestingScope || false)}
                    selectedResourcesForPrimaryAction={selectedResourcesForPrimaryAction}
                    preActivator={false}
                    warningMessage={isCopilotUnpublished ? "Bot is not published. Please publish the bot in Copilot Studio before running a scan." : null}
                />
            )}
            <SelectSource
                show={showSourceDialog}
                setShow={(val) => setShowSourceDialog(val)}
                primaryAction={(val, skipLiveReplay) => uploadOpenFileWithSource(val, null, false, skipLiveReplay)}
            />
        </HorizontalStack>
    )

    const handleSelectedTab = (selectedIndex) => {
        setTableLoading(true)
        setSelected(selectedIndex)
        setTimeout(()=>{
            setTableLoading(false)
        },200)
    }
    
    const [showDeleteApiModal, setShowDeleteApiModal] = useState(false)
    const [showApiGroupModal, setShowApiGroupModal] = useState(false)
    const [showBulkDeMergeModal, setShowBulkDeMergeModal] = useState(false)
    const [apis, setApis] = useState([])
    const [actionOperation, setActionOperation] = useState(Operation.ADD)
    const [deMergingInProgress, setDeMergingInProgress] = useState(false)

    function handleApiGroupAction(selectedResources, operation){

        setActionOperation(operation)
        setApis(selectedResources)
        setShowApiGroupModal(true);
    }

    function toggleApiGroupModal(){
        setShowApiGroupModal(false);
    }

    function addSystemPrompt(){
        setShowSystemPromptModal(true);
    }

    function handleSaveSystemPrompt(){
        setSavingSystemPrompt(true);
        api.saveCollectionDescription(apiCollectionId, systemPrompt, true)
            .then(() => {
                func.setToast(true, false, "System prompt saved successfully");
                setSystemPrompt("");
                setShowSystemPromptModal(false);
            })
            .catch((err) => {
                console.error("Failed to save system prompt:", err);
                func.setToast(true, true, "Failed to save system prompt. Please try again.");
            })
            .finally(() => {
                setSavingSystemPrompt(false);
            })
    }

    function handleCancelSystemPrompt(){
        setShowSystemPromptModal(false);
        setSystemPrompt("");
    }

    function handleBulkDeMerge(selectedResources){
        // Filter only merged APIs (those containing INTEGER, STRING, OBJECT_ID, or VERSIONED)
        const mergedApis = selectedResources.filter(resource => {
            const parts = resource.split('###')
            const endpoint = parts[1]
            return endpoint && (endpoint.includes("STRING") || endpoint.includes("INTEGER") || endpoint.includes("FLOAT") || endpoint.includes("OBJECT_ID") || endpoint.includes("VERSIONED"))
        })

        if (mergedApis.length === 0) {
            func.setToast(true, true, "No merged " + mapLabel('APIs', getDashboardCategory()) + " selected. Only merged " + mapLabel('APIs', getDashboardCategory()) + " can be de-merged.")
            return
        }

        setApis(mergedApis)
        setShowBulkDeMergeModal(true)
    }

    function deMergeBulkApisAction(){
        setShowBulkDeMergeModal(false)
        setDeMergingInProgress(true)

        const apiObjects = apis.map((x) => {
            let tmp = x.split("###")
            return {
                method: tmp[0],
                url: tmp[1],
                apiCollectionId: parseInt(tmp[2])
            }
        })

        api.bulkDeMergeApis(apiObjects).then(resp => {
            setDeMergingInProgress(false)
            func.setToast(true, false, `Successfully de-merged ${apiObjects.length} ${mapLabel('API', getDashboardCategory())}(s). Refresh to see the changes.`)
            // Optionally refresh the data
            setTimeout(() => {
                fetchData()
            }, 1000)
        }).catch(err => {
            setDeMergingInProgress(false)
            func.setToast(true, true, "There was an error de-merging the " + mapLabel('APIs', getDashboardCategory()) + ". Please try again or contact support@akto.io")
        })
    }

    const promotedBulkActions = (selectedResources) => {

        const stableIds = selectedResources.map(stableKeyFromResourceId)

        const setEndpointTagsContent = (
            <Popover
                activator={<div onClick={() => setEndpointTagsPopover(!endpointTagsPopover)}>Set endpoint tags</div>}
                onClose={() => setEndpointTagsPopover(false)}
                active={endpointTagsPopover}
                autofocusTarget="first-node"
            >
                <Popover.Pane>
                    <SetUserEnvPopupComponent
                        popover={endpointTagsPopover}
                        setPopover={setEndpointTagsPopover}
                        tags={endpointTagsMap}
                        apiCollectionIds={stableIds}
                        updateTags={updateEndpointTags}
                    />
                </Popover.Pane>
            </Popover>
        )

        let ret = [
            {
                content: 'Export as CSV',
                onAction: () => exportCsv(selectedResources)
            },
            {
                content: setEndpointTagsContent,
                requires: 'api/updateApiInfoTags'
            }
        ]
        if (isApiGroup) {
            ret.push(
                {
                    content: 'Remove from ' + mapLabel('API', getDashboardCategory()) + ' group',
                    onAction: () => handleApiGroupAction(selectedResources, Operation.REMOVE),
                    requires: 'api/removeApisFromCustomCollection'
                }
            )
        } else {
            ret.push({
                content: <div data-testid="add_to_api_group_button">{'Add to ' + mapLabel('API', getDashboardCategory()) + ' group'}</div>,
                onAction: () => handleApiGroupAction(selectedResources, Operation.ADD),
                requires: 'api/addApisToCustomCollection'
            })
        }

        // Add bulk de-merge option
        ret.push({
            content: 'De-merge ' + mapLabel('APIs', getDashboardCategory()),
            onAction: () => handleBulkDeMerge(selectedResources),
            requires: 'api/bulkDeMergeApis'
        })

        // Add bulk guardrail actions (only for agent proxy collections in Argus dashboard)
        if (isAgenticSecurityCategory() && isAgentProxyCollection) {
            ret.push({
                content: 'Enable guardrails',
                onAction: () => handleBulkGuardrail(selectedResources, true),
                requires: 'api/apiInfo/bulkAgentProxyGuardrail'
            })
            ret.push({
                content: 'Disable guardrails',
                onAction: () => handleBulkGuardrail(selectedResources, false),
                requires: 'api/apiInfo/bulkAgentProxyGuardrail'
            })
        }

        if (isSkillCollection && isEndpointSecurityCategory()) {
            const selectedSkillEndpoints = selectedResources.map(id =>
                (endpointData["all"] || []).find(e => e.id === id)
            ).filter(e => e?.endpoint?.includes('/skills/'))

            if (selectedSkillEndpoints.length > 0) {
                const blockedUrlsSet = new Set(
                    (apiInfoList || [])
                        .filter(i => i?.id?.url?.includes('/skills/') && i.isSkillBlocked)
                        .map(i => i.id.url)
                )
                const hasUnblocked = selectedSkillEndpoints.some(e => !blockedUrlsSet.has(e.endpoint))
                const hasBlocked = selectedSkillEndpoints.some(e => blockedUrlsSet.has(e.endpoint))

                if (hasUnblocked) {
                    ret.push({
                        content: 'Block Skills',
                        onAction: () => handleBulkSkillBlock(selectedResources, true),
                        requires: 'api/updateSkillBlockStatus'
                    })
                }
                if (hasBlocked) {
                    ret.push({
                        content: 'Unblock Skills',
                        onAction: () => handleBulkSkillBlock(selectedResources, false),
                        requires: 'api/updateSkillBlockStatus'
                    })
                }
            }
        }

        if (window.USER_NAME && window.USER_NAME.endsWith("@akto.io")) {
            ret.push({
                content: 'Delete ' + mapLabel('APIs', getDashboardCategory()),
                onAction: () => deleteApis(selectedResources),
                requires: 'api/deleteApis'
            })
        }

        return ret;
    }

    async function handleBulkSkillBlock(selectedResources, block) {
        const selectedSkillEndpoints = selectedResources.map(id =>
            (endpointData["all"] || []).find(e => e.id === id)
        ).filter(e => e?.endpoint?.includes('/skills/'))

        if (selectedSkillEndpoints.length === 0) return

        try {
            await Promise.all(selectedSkillEndpoints.map(endpoint => {
                const skillName = endpoint.endpoint.replace('/skills/', '')
                return collectionApi.updateSkillBlockStatus([Number(apiCollectionId)], skillName, block)
            }))
            const skillUrls = new Set(selectedSkillEndpoints.map(e => e.endpoint))
            setApiInfoList(prev => prev.map(info =>
                skillUrls.has(info?.id?.url) ? { ...info, isSkillBlocked: block } : info
            ))
            func.setToast(true, false, `Skills ${block ? 'blocked' : 'unblocked'} successfully`)
        } catch (e) {
            func.setToast(true, true, e.message || 'Something went wrong')
        }
    }

    function handleBulkGuardrail(selectedResources, enabled) {
        // Extract API Info IDs from selected resources
        const apiInfoIds = selectedResources.map(resourceId => {
            const endpoint = endpointData["all"].find(e => e.id === resourceId)
            if (endpoint) {
                return `${endpoint.apiCollectionId} ${endpoint.endpoint} ${endpoint.method}`
            }
            return null
        }).filter(id => id !== null)

        if (apiInfoIds.length === 0) {
            func.setToast(true, true, "No valid endpoints selected")
            return
        }

        setBulkGuardrailApiIds(apiInfoIds)
        setBulkGuardrailEnabled(enabled)
        setShowBulkGuardrailModal(true)
    }

    async function handleBulkGuardrailConfirm() {
        setUpdatingGuardrails(true)
        try {
            await api.bulkAgentProxyGuardrail(bulkGuardrailApiIds, bulkGuardrailEnabled)
            func.setToast(true, false, `Successfully ${bulkGuardrailEnabled ? 'enabled' : 'disabled'} guardrails for ${bulkGuardrailApiIds.length} endpoint(s)`)
            setShowBulkGuardrailModal(false)
            // Refresh data to show updated guardrail status
            setTimeout(() => {
                fetchData()
            }, 500)
        } catch (error) {
            func.setToast(true, true, `Error updating guardrails: ${error.message || 'Unknown error'}`)
        } finally {
            setUpdatingGuardrails(false)
        }
    }

    async function handleToggleGuardrail(apiInfoId, enabled, event) {
        event?.stopPropagation() // Prevent row click
        try {
            await api.bulkAgentProxyGuardrail([apiInfoId], enabled)
            func.setToast(true, false, `Guardrails ${enabled ? 'enabled' : 'disabled'} successfully`)
            // Refresh data to show updated guardrail status
            setTimeout(() => {
                fetchData()
            }, 500)
        } catch (error) {
            func.setToast(true, true, `Error updating guardrail: ${error.message || 'Unknown error'}`)
        }
    }

    // Stable key for an endpoint: method###url###apiCollectionId (strips the Math.random() suffix from row id)
    function stableKeyFromResourceId(resourceId) {
        return resourceId.split("###").slice(0, 3).join("###")
    }

    async function updateEndpointTags(stableIds, tagObj) {
        const apiInfoKeys = stableIds.map(stableKey => {
            const tmp = stableKey.split("###")
            return { method: tmp[0], url: tmp[1], apiCollectionId: parseInt(tmp[2]) }
        })
        try {
            await api.updateApiInfoTags(tagObj === null ? tagObj : [tagObj], apiInfoKeys, tagObj === null)
            func.setToast(true, false, "Endpoint tags updated successfully")
            setEndpointTagsPopover(false)
            setTimeout(() => { fetchData() }, 500)
        } catch (e) {
            func.setToast(true, true, "Error updating endpoint tags")
        }
    }

    async function handleSaveGuardrailSchema(schemaConfig) {
        const item = selectedEndpointForSchema
        const apiInfoId = `${item.apiCollectionId} ${item.endpoint} ${item.method}`
        setSavingGuardrailSchema(true)
        try {
            const payload = schemaConfig === null ? { clearGuardrailSchema: true } : { guardrailSchema: schemaConfig }
            await api.bulkAgentProxyGuardrail([apiInfoId], item.agentProxyGuardrailEnabled, payload)
            func.setToast(true, false, schemaConfig === null ? 'Guardrail schema cleared' : 'Guardrail schema updated successfully')
            setShowGuardrailSchemaModal(false)
            setTimeout(() => { fetchData() }, 500)
        } catch (error) {
            func.setToast(true, true, `Error updating guardrail schema: ${error.message || 'Unknown error'}`)
        } finally {
            setSavingGuardrailSchema(false)
        }
    }

    let modal = (
        <Modal
            open={showRedactModal}
            onClose={() => setShowRedactModal(false)}
            title="Note!"
            primaryAction={{
                content: 'Enable',
                onAction: redactCollection
            }}
            key="redact-modal-1"
        >
            <Modal.Section>
                <Text>When enabled, existing sample payload values for this collection will be deleted, and data in all the future payloads for this collection will be redacted. Please note that your {mapLabel('API', getDashboardCategory())} Inventory, Sensitive data etc. will be intact. We will simply be deleting the sample payload values.</Text>
            </Modal.Section>
        </Modal>
    )

    let deleteApiModal = (
        <Modal
            open={showDeleteApiModal}
            onClose={() => setShowDeleteApiModal(false)}
            title="Confirm"
            primaryAction={{
                content: 'Yes',
                onAction: deleteApisAction
            }}
            key="delete-api-modal"
        >
            <Modal.Section>
                <Text>Are you sure you want to delete {(apis || []).length} {mapLabel('API', getDashboardCategory())}(s)?</Text>
            </Modal.Section>
        </Modal>
    )

    let bulkDeMergeModal = (
        <Modal
            open={showBulkDeMergeModal}
            onClose={() => setShowBulkDeMergeModal(false)}
            title="Confirm Bulk De-merge"
            primaryAction={{
                content: 'De-merge',
                onAction: deMergeBulkApisAction,
                loading: deMergingInProgress
            }}
            secondaryActions={[
                {
                    content: 'Cancel',
                    onAction: () => setShowBulkDeMergeModal(false)
                }
            ]}
            key="bulk-demerge-modal"
        >
            <Modal.Section>
                <VerticalStack gap="4">
                    <Text>Are you sure you want to de-merge {(apis || []).length} merged {mapLabel('API', getDashboardCategory())}(s)?</Text>
                    <Text variant="bodyMd" color="subdued">
                        This will split the merged endpoints back into their original forms. For example,
                        <Text as="span" fontWeight="semibold"> /api/products/INTEGER/reviews </Text>
                        will be split into individual endpoints like
                        <Text as="span" fontWeight="semibold"> /api/products/24/reviews</Text>,
                        <Text as="span" fontWeight="semibold"> /api/products/53/reviews</Text>, etc.
                    </Text>
                </VerticalStack>
            </Modal.Section>
        </Modal>
    )

    let bulkGuardrailModal = (
        <Modal
            open={showBulkGuardrailModal}
            onClose={() => setShowBulkGuardrailModal(false)}
            title={`${bulkGuardrailEnabled ? 'Enable' : 'Disable'} Guardrails`}
            primaryAction={{
                content: bulkGuardrailEnabled ? 'Enable' : 'Disable',
                onAction: handleBulkGuardrailConfirm,
                loading: updatingGuardrails
            }}
            secondaryActions={[
                {
                    content: 'Cancel',
                    onAction: () => setShowBulkGuardrailModal(false)
                }
            ]}
            key="bulk-guardrail-modal"
        >
            <Modal.Section>
                <VerticalStack gap="4">
                    <Text>Are you sure you want to {bulkGuardrailEnabled ? 'enable' : 'disable'} guardrails for {bulkGuardrailApiIds.length} endpoint(s)?</Text>
                    <Text variant="bodyMd" color="subdued">
                        {bulkGuardrailEnabled 
                            ? 'Guardrails will be applied to these endpoints when traffic passes through the agent proxy.'
                            : 'Guardrails will no longer be applied to these endpoints.'}
                    </Text>
                </VerticalStack>
            </Modal.Section>
        </Modal>
    )

    let systemPromptModal = (
        <Modal
            open={showSystemPromptModal}
            onClose={handleCancelSystemPrompt}
            title="Add system prompt"
            primaryAction={{
                content: 'Save',
                onAction: handleSaveSystemPrompt,
                loading: savingSystemPrompt
            }}
            secondaryActions={[
                {
                    content: 'Cancel',
                    onAction: handleCancelSystemPrompt
                }
            ]}
            key="system-prompt-modal"
        >
            <Modal.Section>
                <TextField
                    label="System prompt"
                    labelHidden
                    value={systemPrompt}
                    onChange={setSystemPrompt}
                    multiline={6}
                    placeholder="Enter the system prompt for this collection"
                    autoComplete="off"
                />
            </Modal.Section>
        </Modal>
    )

    const canShowTags = () => {
        return isApiGroup || isQueryPage;
    }

    const getActions = (item) => {
        const apiInfoId = `${item.apiCollectionId} ${item.endpoint} ${item.method}`
        const guardrailEnabled = item.agentProxyGuardrailEnabled || false
        
        const actions = []
        
        // Add guardrail actions (only for agent proxy collections in Argus dashboard)
        if (isAgenticSecurityCategory() && isAgentProxyCollection) {
            if (guardrailEnabled) {
                actions.push({
                    content: 'Disable guardrails for this endpoint',
                    onAction: async () => {
                        handleToggleGuardrail(apiInfoId, false, null)
                    },
                    requires: 'api/apiInfo/bulkAgentProxyGuardrail'
                })
            } else {
                actions.push({
                    content: 'Enable guardrails for this endpoint',
                    onAction: async () => {
                        handleToggleGuardrail(apiInfoId, true, null)
                    },
                    requires: 'api/apiInfo/bulkAgentProxyGuardrail'
                })
            }
            actions.push({
                content: 'Configure guardrail schema',
                onAction: () => {
                    setSelectedEndpointForSchema(item)
                    setShowGuardrailSchemaModal(true)
                },
                requires: 'api/apiInfo/bulkAgentProxyGuardrail'
            })
        }
        
        return actions.length > 0 ? [{ items: actions }] : []
    }

    const blockedSkillsData = useMemo(() => {
        const blockedUrls = new Set(
            (apiInfoList || [])
                .filter(info => info?.id?.url?.includes('/skills/') && info.isSkillBlocked)
                .map(info => info.id.url)
        )
        return (endpointData['all'] || []).filter(e => blockedUrls.has(e.endpoint))
    }, [endpointData, apiInfoList])

    const activeTabData = selectedTab === 'blocked_skills' ? blockedSkillsData : endpointData[selectedTab]

    const apiEndpointTable = [<GithubSimpleTable
        key={currentKey}
        pageLimit={50}
        data={activeTabData}
        prettifyPageData={activeTabData?._prettifyPageData}
        sortOptions={sortOptions}
        resourceName={resourceName}
        filters={[]}
        disambiguateLabel={disambiguateLabel}
        headers={headers.filter(x => {
            if (!canShowTags() && x.text === 'Collection') {
                return false;
            }
            return true;
        })}
        getStatus={() => { return "warning" }}
        selected={selected}
        onRowClick={handleRowClick}
        onSelect={handleSelectedTab}
        getFilteredItems={getFilteredItems}
        mode={IndexFiltersMode.Default}
        headings={headings.filter(x => {
            if (!canShowTags() && x.text === 'Collection') {
                return false;
            }
            return true;
        })}
        useNewRow={true}
        condensedHeight={true}
        tableTabs={tableTabs}
        selectable={true}
        promotedBulkActions={promotedBulkActions}
        hasRowActions={isAgenticSecurityCategory() && isAgentProxyCollection}
        getActions={getActions}
        loading={tableLoading || loading}
        setSelectedResourcesForPrimaryAction={setSelectedResourcesForPrimaryAction}
        calendarFilterKeys={{
            "lastTested": "Last Tested",
            "lastSeenTs": "Last Seen",
            "detectedTs": "Discovered timestamp",
        }}
        onExportCsv={() => exportCsv()}
    />,
    <ApiDetails
        key="api-details"
        showDetails={showDetails && apiDetail && Object.keys(apiDetail).length > 0}
        setShowDetails={setShowDetails}
        apiDetail={apiDetail}
        headers={transform.getDetailsHeaders()}
        collectionIssuesData={collectionIssuesData}
        hasAccessToDiscoveryAgent={hasAccessToDiscoveryAgent}
    />,
    ]

    const dummyAgenticGraph = dummyCollections.has(apiCollectionId);

    const components = [
        loading ? [<SpinnerCentered key="loading" />] : (
            showWorkflowTests ? [
                <WorkflowTests
                    key={"workflow-tests"}
                    apiCollectionId={apiCollectionId}
                    endpointsList={loading ? [] : endpointData["all"]}
                />
            ] : showEmptyScreen && !(showSequencesFlow || showSwaggerDependenciesFlow || showSchemaView) ? [
                embedded ? null : <AgentDiscoverGraph key="agent-discover-graph" apiCollectionId={apiCollectionId} />,
                <EmptyScreensLayout key={"emptyScreen"}
                    iconSrc={"/public/file_plus.svg"}
                    headingText={getEmptyScreenText(collectionsObj).headingText}
                    description={getEmptyScreenText(collectionsObj).description}
                    buttonText={"Import from other collections"}
                    redirectUrl={"/dashboard/observe/inventory"}
                    learnText={"inventory"}
                    docsUrl={ENDPOINTS_PAGE_DOCS_URL}
                />] : showSequencesFlow ? [
                <SequencesFlow key="sequences-flow" apiCollectionId={apiCollectionId} focusFrom={explorerParams.get('from')} focusTo={explorerParams.get('to')} />
            ] : showSwaggerDependenciesFlow ? [
                <SwaggerDependenciesFlow key="swagger-dependencies-flow" apiCollectionId={apiCollectionId}  />
            ] : showSchemaView ? [
                <SchemaView key="schema-view" apiCollectionId={apiCollectionId} />
            ] : treeViewMode ? [
                treeViewMode === 'graphql'
                    ? <GraphqlTreeView
                        key="graphql-tree-view"
                        endpoints={endpointData["all"] || []}
                        prettifyEndpoints={endpointData["all"]?._prettifyPageData}
                        onTerminalClick={handleRowClick}
                        tableHeaders={headers}
                      />
                    : <RestTreeView
                        key="rest-tree-view"
                        endpoints={endpointData["all"] || []}
                        prettifyEndpoints={endpointData["all"]?._prettifyPageData}
                        onTerminalClick={handleRowClick}
                        tableHeaders={headers}
                      />,
                <ApiDetails
                    key="api-details"
                    showDetails={showDetails && apiDetail && Object.keys(apiDetail).length > 0}
                    setShowDetails={setShowDetails}
                    apiDetail={apiDetail}
                    headers={transform.getDetailsHeaders()}
                    collectionIssuesData={collectionIssuesData}
                    hasAccessToDiscoveryAgent={hasAccessToDiscoveryAgent}
                />,
            ] : [
                // Hide "Test your Endpoints" banner for Endpoint Security
                (!isEndpointSecurityCategory() && (coverageInfo[apiCollectionId] === 0 || !(coverageInfo.hasOwnProperty(apiCollectionId)))) ? <TestrunsBannerComponent key={"testrunsBanner"} onButtonClick={() => setRunTests(true)} isInventory={true}  disabled={collectionsObj?.isOutOfTestingScope || false}/> : null,
                embedded ? null : dummyAgenticGraph ? <AgentDiscoverGraphWithDummyData key="agent-discover-graph" apiCollectionId={apiCollectionId} /> : <AgentDiscoverGraph key="agent-discover-graph" apiCollectionId={apiCollectionId} />,
                <div className="apiEndpointsTable" key="table">
                    {apiEndpointTable}
                      {/* <Modal large open={isGptScreenActive} onClose={() => setIsGptScreenActive(false)} title="Akto GPT">
                          <Modal.Section flush>
                              <AktoGptLayout prompts={prompts} closeModal={() => setIsGptScreenActive(false)} />
                          </Modal.Section>
                      </Modal> */}
                  </div>,
                  <ApiGroupModal
                      key="api-group-modal"
                      showApiGroupModal={showApiGroupModal}
                      toggleApiGroupModal={toggleApiGroupModal}
                      apis={apis}
                      operation={actionOperation}
                      currentApiGroupName={pageTitle}
                      fetchData={fetchData}
                  />,
                  modal,
                  deleteApiModal,
                  bulkDeMergeModal,
                  bulkGuardrailModal,
                  systemPromptModal,
                  <GuardrailSchemaModal
                      key="guardrail-schema-modal"
                      open={showGuardrailSchemaModal}
                      onClose={() => setShowGuardrailSchemaModal(false)}
                      endpoint={selectedEndpointForSchema ? `${selectedEndpointForSchema.method} ${selectedEndpointForSchema.endpoint}` : ''}
                      initialData={selectedEndpointForSchema}
                      onSave={handleSaveGuardrailSchema}
                      saving={savingGuardrailSchema}
                  />
            ]
        )
      ]

    function updateCollectionName(list, apiCollectionId, newName) {
        list.forEach(item => {
            if (item.id === apiCollectionId) {
                item.displayName = newName;
                item.name = newName;
            }
        });
    }

    function updateCollectionDescription(list, apiCollectionId, newDescription) {
        list.forEach(item => {
            if (item.id === apiCollectionId) {
                item.description = newDescription;
            }
        });
    }

    
      const handleSaveClick = async () => {
        if(editableTitle === pageTitle) {
            setIsEditing(false);
            return;
        }
        api.editCollectionName(apiCollectionId, editableTitle).then((resp) => {
            func.setToast(true, false, 'Collection name updated successfully!')
            setPageTitle(editableTitle)
            collectionsMap[apiCollectionId] = editableTitle
            setCollectionsMap(collectionsMap)
            updateCollectionName(allCollections, parseInt(apiCollectionId, 10), editableTitle)
            setAllCollections(allCollections)
            setIsEditing(false);
        }).catch((err) => {
            setEditableTitle(pageTitle)
            setIsEditing(false);
        })
        
      };
    
      const handleTitleChange = (value) => {
        setEditableTitle(value);
      };

    const handleSaveDescription = () => {
        // Check for special characters
        const allowedChars = /^[a-zA-Z0-9\s.,!?;:'"()\-_/&@#$%*+=\[\]{}\\|^~`<>–—]+$/;

        if (editableDescription.length > 0 && !allowedChars.test(editableDescription)) {
            func.setToast(true, true, "Description contains invalid characters.");
            return;
        }
        
        setIsEditingDescription(false);
        api.saveCollectionDescription(apiCollectionId, editableDescription)
            .then(() => {
                updateCollectionDescription(allCollections, parseInt(apiCollectionId, 10), editableDescription);
                setAllCollections(allCollections);
                func.setToast(true, false, "Description saved successfully");
                setDescription(editableDescription);
            })
            .catch((err) => {
                console.error("Failed to save description:", err);
                func.setToast(true, true, "Failed to save description. Please try again.");
            })
    };

    const descriptionComp = isEditingDescription ? (
        <VerticalStack gap="1">
            <InlineEditableText
                textValue={editableDescription}
                setTextValue={setEditableDescription}
                handleSaveClick={handleSaveDescription}
                setIsEditing={setIsEditingDescription}
                placeholder={"Add a brief description"}
                fitParentWidth={true}
            />
        </VerticalStack>
    ) : (
        !description ? (
            <AllowedAction allowed={canCall('api/saveCollectionDescription')}>
            <Button plain removeUnderline onClick={() => setIsEditingDescription(true)}>
                Add description
            </Button>
            </AllowedAction>
        ) : (
            /*
             Setting maxWidth to 100% to override the tooltipSpan class max-width of 63 vw and instead use the max-width of the parent HorizontalStack.
            */
            <Box maxWidth="100%" onClick={canCall('api/saveCollectionDescription') ? () => setIsEditingDescription(true) : undefined}>
                <TooltipText tooltip={description} text={description} textProps={{ variant: 'bodyMd', fontWeight: "medium"}} maxLines={embedded ? 2 : undefined} />
            </Box>
        )
    )

    if (embedded) {
        return (
            <VerticalStack gap="4">
                {components}
                {headerSlots?.actions && !agenticView && createPortal(secondaryActionsComponent, headerSlots.actions)}
                {headerSlots?.tags && createPortal(collectionTypeListComp, headerSlots.tags)}
                {headerSlots?.description && createPortal(descriptionComp, headerSlots.description)}
            </VerticalStack>
        )
    }

    return (
        <div>
            {isQueryPage ? (
                apiEndpointTable
            ) : (
                <PageWithMultipleCards
                        title={(
                            <Box maxWidth="35vw">
                                <VerticalStack gap={2}>
                                    <HorizontalStack gap={2} blockAlign="center">
                                        {(isHostnameCollection || collectionsObj?.hostName) && (
                                            <CollectionIcon hostName={collectionsObj?.hostName} displayName={pageTitle} tagsList={collectionsObj?.tagsList} />
                                        )}
                                        <>
                                            {isEditing ? (
                                                <InlineEditableText textValue={editableTitle} setTextValue={handleTitleChange} handleSaveClick={handleSaveClick} setIsEditing={setIsEditing} maxLength={MAX_COLLECTION_NAME_LENGTH} />
                                            ) :
                                                <div style={{ cursor: isApiGroup && canCall('api/editCollectionName') ? 'pointer' : 'default' }} onClick={isApiGroup && canCall('api/editCollectionName') ? () => { setIsEditing(true); } : undefined}>
                                                    <TitleWithInfo
                                                        titleComp={
                                                            <Box maxWidth="30vw">
                                                                <TooltipText key={pageTitle} tooltip={pageTitle} text={pageTitle} textProps={{ variant: 'headingLg' }} />
                                                            </Box>
                                                        }
                                                        tooltipContent={isApiGroup ? "This " + mapLabel('API group', getDashboardCategory()) + " is computed periodically" : null}
                                                    />
                                                </div>
                                            }
                                        </>
                                        <>
                                            {collectionTypeListComp}
                                        </>
                                    </HorizontalStack>
                                    <HorizontalStack gap={2}>
                                        {descriptionComp}
                                    </HorizontalStack>
                                </VerticalStack>
                            </Box>
                        )
                    }
                    secondaryActions={agenticView ? null : secondaryActionsComponent}
                    components={[
                        ...components
                    ]}
                />
            )}
        </div>

    )
}

export default ApiEndpoints
