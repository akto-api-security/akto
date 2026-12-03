import { Button, TextField } from '@shopify/polaris';
import { DeleteMinor } from "@shopify/polaris-icons"
import React, { useState, useEffect } from 'react'
import DropdownSearch from './shared/DropdownSearch';
import func from "@/util/func"
import PersistStore from '../../main/PersistStore';
import api from '../pages/testing/api';
import Dropdown from './layouts/Dropdown';
import { labelMap } from '../../main/labelHelperMap';
import {mapLabel} from '../../main/labelHelper';

const HTTP_METHODS = [
    {'label': 'GET', 'value': 'GET'},
    {'label': 'POST', 'value': 'POST'},
    {'label': 'PUT', 'value': 'PUT'},
    {'label': 'DELETE', 'value': 'DELETE'},
    {'label': 'HEAD', 'value': 'HEAD'},
    {'label': 'OPTIONS', 'value': 'OPTIONS'},
    {'label': 'TRACE', 'value': 'TRACE'},
    {'label': 'PATCH', 'value': 'PATCH'},
    {'label': 'OTHER', 'value': 'OTHER'},
    {'label': 'TRACK', 'value': 'TRACK'}
]

// Auth types matching ApiInfo.AuthType enum
export const AUTH_TYPES = [
    { label: 'Unauthenticated', value: 'UNAUTHENTICATED' },
    { label: 'Basic', value: 'BASIC' },
    { label: 'Authorization Header', value: 'AUTHORIZATION_HEADER' },
    { label: 'JWT', value: 'JWT' },
    { label: 'API Token', value: 'API_TOKEN' },
    { label: 'Bearer', value: 'BEARER' },
    { label: 'Custom', value: 'CUSTOM' },
    { label: 'API Key', value: 'API_KEY' },
    { label: 'MTLS', value: 'MTLS' },
    { label: 'Session Token', value: 'SESSION_TOKEN' }
]

// API Access types matching ApiInfo.ApiAccessType enum
const API_ACCESS_TYPES = [
    { label: 'Public', value: 'PUBLIC' },
    { label: 'Private', value: 'PRIVATE' },
    { label: 'Partner', value: 'PARTNER' },
    { label: 'Third Party', value: 'THIRD_PARTY' }
]

function CollectionComponent(props) {

    const { condition, index, dispatch, operatorComponent } = props
    const [apiEndpoints, setApiEndpoints] = useState({})
    const initialRegexText = (condition && condition?.type === 'REGEX') ? (condition?.data?.regex || '') : ''
    const initialHostRegexText = (condition && condition?.type === 'HOST_REGEX') ? (condition?.data?.host_regex || '') : ''
    const initialTagsText = (condition && condition?.type === 'TAGS') ? (condition?.data?.query || '') : ''
    const initialApiTagsText = (condition && condition?.type === 'API_TAGS') ? (condition?.data?.query || '') : ''
    const isHeaderType = (type) => type === 'REQUEST_HEADER' || type === 'RESPONSE_HEADER'
    const initialHeaderText = (condition && isHeaderType(condition?.type)) ? (condition?.data?.headerName || '') : ''
    const initialAuthTypes = (condition && condition?.type === 'AUTH_TYPE') ? (condition?.data?.authTypes || []) : []
    const initialApiAccessTypes = (condition && condition?.type === 'API_ACCESS_TYPES') ? (condition?.data?.apiAccessTypes || []) : []
    const [regexText, setRegexText] = useState(initialRegexText)
    const [hostRegexText, setHostRegexText] = useState(initialHostRegexText)
    const [tagsText, setTagsText] = useState(initialTagsText)
    const [apiTagsText, setApiTagsText] = useState(initialApiTagsText)
    const [headerText, setHeaderText] = useState(initialHeaderText)
    const [selectedAuthTypes, setSelectedAuthTypes] = useState(initialAuthTypes)
    const [selectedApiAccessTypes, setSelectedApiAccessTypes] = useState(initialApiAccessTypes)
    const dashboardCategory = PersistStore(state => state.dashboardCategory)

    useEffect(() => {
        fetchApiEndpoints(condition.data)
    }, [condition])

    const allCollections = PersistStore(state => state.allCollections);
    const activatedCollections = allCollections.filter(collection => collection.deactivated === false)
    const allCollectionsOptions = activatedCollections.filter(x => x.type !== "API_GROUP")
        .map(collection => {
            return {
                label: collection.displayName,
                value: collection.id
            }
        })

    const handleCollectionSelected = (collectionId) => {
        dispatch({ type: "overwrite", index: index, key: "data", obj: { [collectionId]: [] } })
    }

    function getCollectionId(data) {
        if (data == undefined || Object.keys(data) == undefined || Object.keys(data)[0] == undefined)
            return undefined;

        if( condition.type != "CUSTOM" ){
            return undefined;
        }

        return Object.keys(data)[0];
    }

    const mapCollectionIdToName = func.mapCollectionIdToName(allCollections)

    const handleEndpointsSelected = (apiEndpoints, data) => {
        let collectionId = getCollectionId(data);
        if (collectionId) {
            dispatch({ type: "overwrite", index: index, key: "data", obj: { [collectionId]: apiEndpoints } })
        }
    }

    function getEndpointCount(data) {
        let collectionId = getCollectionId(data);
        if (collectionId == undefined)
            return undefined
        return `${data[collectionId].length} endpoint${data[collectionId].length == 1 ? "" : "s"} selected`;
    }

    function getEndpoints(data) {
        let collectionId = getCollectionId(data);
        if (collectionId == undefined)
            return [];
        return data[collectionId].map((obj) => { return func.toMethodUrlString(obj) })
    }

    const getApiEndpointsOptions = (data) => {
        return data.map(apiEndpoint => {
            let strLabel = func.toMethodUrlString({...apiEndpoint, shouldParse: true});
            let strValue = func.toMethodUrlString({...apiEndpoint, shouldParse: false});

            return {
                id: strValue,
                label: strLabel,
                value: strValue
            }
        })
    }

    async function fetchApiEndpoints(value) {
        let collectionId = getCollectionId(value);
        if (collectionId == undefined)
            return []
        const apiEndpointsResponse = await api.fetchCollectionWiseApiEndpoints(collectionId)
        if (apiEndpointsResponse) {
            setApiEndpoints((prev) => {
                if (prev.apiCollectionId == collectionId) {
                    return prev;
                }
                return { apiCollectionId: collectionId, endpoints: getApiEndpointsOptions(apiEndpointsResponse.listOfEndpointsInCollection) }
            })
        }
    }

    function collectionComponent(condition, index) {
        return <div style={{ display: "flex", gap: "4px", flexGrow: "1" }}>
            <div style={{ flex: "3" }}>
                <DropdownSearch
                    id={`api-collection-${index}`}
                    placeholder={mapLabel('Select API collection', dashboardCategory)}
                    optionsList={allCollectionsOptions}
                    setSelected={(collectionId) => handleCollectionSelected(collectionId)}
                    preSelected={[Number(getCollectionId(condition.data))]}
                    value={mapCollectionIdToName[getCollectionId(condition.data)]}
                />
            </div>
            <div style={{ flex: "5" }}>
                <DropdownSearch
                    id={`api-endpoint-${index}`}
                    disabled={apiEndpoints?.endpoints == undefined || apiEndpoints.endpoints.length === 0}
                    placeholder={`Select ${labelMap[dashboardCategory]["API endpoint"]}`}
                    optionsList={apiEndpoints?.endpoints == undefined || typeof apiEndpoints.then == 'function' ? [] :
                        apiEndpoints.endpoints}
                    setSelected={(apiEndpoints) => {
                        handleEndpointsSelected(apiEndpoints.map((obj) => {
                            return func.toMethodUrlObject(obj)
                        }), condition.data)
                    }}
                    preSelected={getEndpoints(condition.data)}
                    itemName={"endpoint"}
                    value={getEndpointCount(condition.data)}
                    allowMultiple
                />
            </div>
        </div>
    }

    function getDefaultValues(type){
        switch(type){
            case "CUSTOM":
                return {}
            case "METHOD":
                return {method:"GET"}
            case "REGEX":
                return {}
            case "HOST_REGEX":
                return {}
            case "TAGS":
                return {}
            case "API_TAGS":
                return {}
            // switching between request and response header keeps the typed name
            case "REQUEST_HEADER":
            case "RESPONSE_HEADER":
                return {headerName: headerText}
            case "AUTH_TYPE":
                return {authTypes:[]}
            case "API_ACCESS_TYPES":
                return {apiAccessTypes:[]}
            default:
                return {}
        }
    }

    const prefixLeft = (condition, index) => (
        <Dropdown
            key={`condition-type-${index}`}
            menuItems={[{
                label: mapLabel('Api', dashboardCategory) + ' list',
                value: 'CUSTOM',
            },
            {
                label: 'Method',
                value: 'METHOD'
            },
            {
                label: 'Path matches regex',
                value: 'REGEX'
            },
            {
                label: 'Host name matches regex',
                value: 'HOST_REGEX'
            },
            {
                label: 'Collection Tags',
                value: 'TAGS'
            },
            {
                label: mapLabel('API Tags', dashboardCategory),
                value: 'API_TAGS'
            },
            {
                label: 'Request header',
                value: 'REQUEST_HEADER'
            },
            {
                label: 'Response header',
                value: 'RESPONSE_HEADER'
            },
            {
                label: 'Auth Type',
                value: 'AUTH_TYPE'
            },
            {
                label: mapLabel('API Access Type', dashboardCategory),
                value: 'API_ACCESS_TYPES'
            }
        ]}
            initial={condition.type}
            selected={(value) => {
                dispatch({ type: "overwrite", index: index, key: "data", obj: getDefaultValues(value) })
                dispatch({ type: "updateKey", index: index, key: "type", obj: value })
            }} />
    )

    const handleRegexText = (val) => {
        setRegexText(val)
        dispatch({ type: "overwrite", index: index, key: "data", obj: {"regex":val } })
    }

    const handleHostRegexText = (val) => {
        setHostRegexText(val)
        dispatch({ type: "overwrite", index: index, key: "data", obj: {"host_regex":val } })
    }

    const handleTagsText = (val) => {
        setTagsText(val)
        dispatch({ type: "overwrite", index: index, key: "data", obj: {"query":val } })
    }

    const handleApiTagsText = (val) => {
        setApiTagsText(val)
        dispatch({ type: "overwrite", index: index, key: "data", obj: {"query":val } })
    }

    const handleHeaderText = (val) => {
        setHeaderText(val)
        dispatch({ type: "overwrite", index: index, key: "data", obj: {"headerName":val } })
    }

    const handleAuthTypesSelected = (authTypes) => {
        setSelectedAuthTypes(authTypes)
        dispatch({ type: "overwrite", index: index, key: "data", obj: {"authTypes": authTypes } })
    }

    const handleApiAccessTypesSelected = (apiAccessTypes) => {
        setSelectedApiAccessTypes(apiAccessTypes)
        dispatch({ type: "overwrite", index: index, key: "data", obj: {"apiAccessTypes": apiAccessTypes } })
    }

    const component = (condition, index) => {
        switch (condition.type) {
            case "CUSTOM":
                return collectionComponent(condition, index)

            case "METHOD":
                return <>
                    <Dropdown
                        id={`METHOD-${index}`}
                        key={`METHOD-${index}`}
                        menuItems={HTTP_METHODS}
                        initial={condition?.data?.method || "GET"}
                        selected={(value) => {
                            dispatch({ type: "update", index: index, key: "data", obj: { "method": value } })
                        }} />
                </>;
            case "REGEX":
                return(
                    <TextField onChange={(val) => handleRegexText(val)} value={regexText} />
                )
            case "HOST_REGEX":
                return(
                    <TextField onChange={(val) => handleHostRegexText(val)} value={hostRegexText} />
                )
            case "TAGS":
                return(
                    <TextField onChange={(val) => handleTagsText(val)} value={tagsText} />
                )
            case "API_TAGS":
                return(
                    <TextField onChange={(val) => handleApiTagsText(val)} value={apiTagsText} />
                )
            case "REQUEST_HEADER":
            case "RESPONSE_HEADER":
                return(
                    <TextField onChange={(val) => handleHeaderText(val)} value={headerText} placeholder="Header name, e.g. x-api-key" />
                )
            case "AUTH_TYPE":
                return(
                    <DropdownSearch
                        id={`auth-type-${index}`}
                        placeholder="Select auth types"
                        optionsList={AUTH_TYPES}
                        setSelected={(authTypes) => handleAuthTypesSelected(authTypes)}
                        preSelected={selectedAuthTypes}
                        value={selectedAuthTypes.length > 0 ? `${selectedAuthTypes.length} auth type${selectedAuthTypes.length === 1 ? '' : 's'} selected` : undefined}
                        allowMultiple
                    />
                )
            case "API_ACCESS_TYPES":
                return(
                    <DropdownSearch
                        id={`api-access-type-${index}`}
                        placeholder={mapLabel('Select API access types', dashboardCategory)}
                        optionsList={API_ACCESS_TYPES}
                        setSelected={(apiAccessTypes) => handleApiAccessTypesSelected(apiAccessTypes)}
                        preSelected={selectedApiAccessTypes}
                        value={selectedApiAccessTypes.length > 0 ? `${selectedApiAccessTypes.length} access type${selectedApiAccessTypes.length === 1 ? '' : 's'} selected` : undefined}
                        allowMultiple
                    />
                )
            default:
                break;
        }
    }

    const handleDelete = (index) => {
        dispatch({ type: "delete", index: index })
    };

    return (
        <div style={{ display: "flex", gap: "4px" }}>
            {operatorComponent}
            {prefixLeft(condition, index)}
            {component(condition, index)}
            <Button icon={DeleteMinor} onClick={() => handleDelete(index)} />
        </div>
    )

}

export default CollectionComponent;