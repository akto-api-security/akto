import { Box, Button, ButtonGroup, Checkbox, Divider, HorizontalStack, Select, Text, TextField, VerticalStack } from '@shopify/polaris';
import { DeleteMinor } from '@shopify/polaris-icons';
import { lazy, Suspense, useEffect, useMemo, useState } from 'react'
import api from '../api';
import func from "@/util/func"
import TestRoleDropdown from '../../../components/shared/TestRoleDropdown';
import MiniTestingSelector from './MiniTestingSelector';

const SampleDataComponent = lazy(() => import('../../../components/shared/SampleDataComponent'))

const MAX_HEADERS = 5
const AGENT_TYPES = [{ label: 'HTTP', value: 'HTTP' }, { label: 'WebSocket', value: 'WEBSOCKET' }]
const METHODS = ['POST', 'GET', 'PUT', 'PATCH', 'DELETE'].map(m => ({ label: m, value: m }))
// a WebSocket handshake is an http(s) request (e.g. copied from Burp), so http(s) maps to ws(s) on the same endpoint
const toWebSocketUrl = (value) => (value || '').trim().replace(/^http(s?):\/\//i, 'ws$1://')
const IMPORT_POLL_INTERVAL_MS = 2000
const IMPORT_MAX_POLLS = 300
const PREVIEW_DEBOUNCE_MS = 500
// import errors (e.g. a refused WebSocket handshake) are long, so they stay up long enough to read
const ERROR_TOAST_MS = 10000
const showError = (message) => func.setToast(true, true, message, undefined, ERROR_TOAST_MS)

function updateHeaderRow(setList, index, field, val) {
    setList(prev => {
        const updated = [...prev]
        updated[index] = { ...updated[index], [field]: val }
        return updated
    })
}

function removeHeaderRow(setList, index) {
    setList(prev => prev.filter((_, i) => i !== index))
}

function headersArrayToObject(list) {
    const obj = {}
    for (const h of list) {
        if (h.key && h.key.trim()) {
            obj[h.key.trim()] = h.value || ''
        }
    }
    return Object.keys(obj).length > 0 ? obj : null
}

const HeaderRows = ({ title, rows, setRows }) => (
    <VerticalStack gap="2">
        <Text variant="bodyMd" fontWeight="medium">{title}</Text>
        {rows.map((header, index) => (
            <HorizontalStack key={index} gap="2" blockAlign="center">
                <Box minWidth="200px">
                    <TextField
                        label=""
                        labelHidden
                        placeholder="Header key"
                        value={header.key}
                        onChange={(val) => updateHeaderRow(setRows, index, 'key', val)}
                    />
                </Box>
                <Box minWidth="200px">
                    <TextField
                        label=""
                        labelHidden
                        placeholder="Header value"
                        value={header.value}
                        onChange={(val) => updateHeaderRow(setRows, index, 'value', val)}
                    />
                </Box>
                <Button
                    plain
                    icon={DeleteMinor}
                    onClick={() => removeHeaderRow(setRows, index)}
                    accessibilityLabel="Remove header"
                />
            </HorizontalStack>
        ))}
        {rows.length < MAX_HEADERS && (
            <Box>
                <Button plain onClick={() => setRows(prev => [...prev, { key: '', value: '' }])}>+ Add header</Button>
            </Box>
        )}
    </VerticalStack>
)

const AiAgentScan = ({ description = "Import your AI agents, seamlessly in AKTO.", defaultRequestBody = { "model": "llama3.2", "prompt": "Why is the sky blue?" }, docsLink = "https://docs.akto.io/ai-security" }) => {
    const [loading, setLoading] = useState(false)
    const [url, setUrl] = useState('')
    const [collectionName, setCollectionName] = useState('')
    const [useCustomRequestBody, setUseCustomRequestBody] = useState(false)
    const [customRequestBody, setCustomRequestBody] = useState('')
    const [useTestRole, setUseTestRole] = useState(false)
    const [testRole, setTestRole] = useState('')
    const [headers, setHeaders] = useState([])
    const [useCustomResponse, setUseCustomResponse] = useState(false)
    const [customResponseBody, setCustomResponseBody] = useState('')
    const [customResponseStatusCode, setCustomResponseStatusCode] = useState('200')
    const [responseHeaders, setResponseHeaders] = useState([])
    const [useMiniTesting, setUseMiniTesting] = useState(false)
    const [miniTestingName, setMiniTestingName] = useState('')
    const [agentType, setAgentType] = useState('HTTP')
    const [method, setMethod] = useState('POST')
    const [importResult, setImportResult] = useState(null)
    const [preview, setPreview] = useState(null)
    const [importWithoutTest, setImportWithoutTest] = useState(false)
    const [testedUploadId, setTestedUploadId] = useState(null)

    const isWebSocket = agentType === 'WEBSOCKET'
    const hasEvent = isWebSocket && useCustomRequestBody && customRequestBody.trim().length > 0
    // a WebSocket event can be sent to the connection imported earlier under the same agent name
    const canImport = (url && url.length > 0) || (hasEvent && collectionName.trim().length > 0)

    const defaultBodyJson = JSON.stringify(defaultRequestBody)

    const payload = useMemo(() => {
        // WebSocket: the body is the event, and none means import only the connection; GET has no body,
        // only POST falls back to the default body
        let requestBody
        if (isWebSocket) {
            requestBody = hasEvent ? customRequestBody : null
        } else if (method === 'GET') {
            requestBody = null
        } else if (method !== 'POST') {
            requestBody = useCustomRequestBody ? customRequestBody : null
        } else {
            requestBody = useCustomRequestBody ? customRequestBody : defaultBodyJson
        }
        return {
            url: isWebSocket && url ? toWebSocketUrl(url) : url,
            testRoleId: useTestRole ? testRole : null,
            requestBody: requestBody || null,
            customHeaders: headersArrayToObject(headers),
            collectionName: collectionName.trim() || null,
            customResponseBody: useCustomResponse ? (customResponseBody || null) : null,
            customResponseStatusCode: useCustomResponse && customResponseStatusCode ? parseInt(customResponseStatusCode, 10) : null,
            customResponseHeaders: useCustomResponse ? headersArrayToObject(responseHeaders) : null,
            miniTestingName: useMiniTesting && !useCustomResponse ? (miniTestingName || null) : null,
            method: isWebSocket ? null : method,
        }
    }, [isWebSocket, hasEvent, method, useCustomRequestBody, customRequestBody, defaultBodyJson, url, useTestRole, testRole,
        headers, collectionName, useCustomResponse, customResponseBody, customResponseStatusCode, responseHeaders,
        useMiniTesting, miniTestingName])

    useEffect(() => {
        if (isWebSocket || !payload.url) {
            setPreview(null)
            return
        }
        let cancelled = false
        const timer = setTimeout(async () => {
            try {
                const res = await api.previewAgentImport(
                    payload.url, payload.testRoleId, payload.requestBody, payload.customHeaders, payload.method
                )
                if (!cancelled) {
                    setPreview(res.previewMessage ? { message: res.previewMessage } : null)
                }
            } catch (err) {
                if (!cancelled) {
                    setPreview(null)
                }
            }
        }, PREVIEW_DEBOUNCE_MS)
        return () => {
            cancelled = true
            clearTimeout(timer)
        }
    }, [isWebSocket, payload])

    useEffect(() => {
        setTestedUploadId(null)
    }, [payload])

    const testFirst = !isWebSocket && !useCustomResponse && !importWithoutTest

    const waitForImport = async (uploadId) => {
        for (let i = 0; i < IMPORT_MAX_POLLS; i++) {
            await new Promise(resolve => setTimeout(resolve, IMPORT_POLL_INTERVAL_MS))
            const res = await api.fetchAgentImportStatus(uploadId)
            if (res.uploadStatus === 'SUCCEEDED' || res.uploadStatus === 'FAILED') {
                setImportResult(res.sampleMessage
                    ? { message: res.sampleMessage, isWebSocket: func.isWebSocketApiType(JSON.parse(res.sampleMessage).type) }
                    : null)
            }
            if (res.uploadStatus === 'SUCCEEDED') {
                return !res.warning
            }
            if (res.uploadStatus === 'FAILED') {
                showError(res.errorMessage || "AI agent import failed.")
                return false
            }
        }
        showError("AI agent import is taking longer than expected. Please check again in a while.")
        return false
    }

    const resetForm = () => {
        setUrl('')
        setCollectionName('')
        setCustomRequestBody('')
        setUseCustomRequestBody(false)
        setUseTestRole(false)
        setTestRole('')
        setHeaders([])
        setUseCustomResponse(false)
        setCustomResponseBody('')
        setCustomResponseStatusCode('200')
        setResponseHeaders([])
        setUseMiniTesting(false)
        setMiniTestingName('')
        setAgentType('HTTP')
        setMethod('POST')
    }

    const showServerError = (err) => {
        // the request handler already toasted the server's reason for 2s; show it again for longer
        const serverError = err?.response?.data?.actionErrors?.[0]
        if (serverError) {
            showError(serverError)
        }
    }

    const handleImport = async () => {
        if (!canImport) {
            showError("Please enter a valid URL.")
            return
        }
        if (isWebSocket && !useCustomResponse && !(useMiniTesting && miniTestingName)) {
            showError("WebSocket agents are reached via a mini-testing module, select one.")
            return
        }

        setLoading(true)
        setImportResult(null)
        setTestedUploadId(null)
        try {
            const started = await api.importFromUrl(
                payload.url, payload.testRoleId, payload.requestBody, payload.customHeaders, payload.collectionName,
                payload.customResponseBody, payload.customResponseStatusCode, payload.customResponseHeaders,
                payload.miniTestingName, payload.method, testFirst
            )
            const succeeded = await waitForImport(started.uploadId)
            if (!succeeded) {
                return
            }
            if (testFirst) {
                setTestedUploadId(started.uploadId)
                return
            }
            func.setToast(true, false, "AI agent imported successfully.")
            resetForm()
        } catch (err) {
            showServerError(err)
        } finally {
            setLoading(false)
        }
    }

    const handleImportTested = async () => {
        setLoading(true)
        try {
            const res = await api.importTestedAgent(testedUploadId, payload.collectionName)
            if (res.warning) {
                showError(res.warning)
                setTestedUploadId(null)
                return
            }
            func.setToast(true, false, "AI agent imported successfully.")
            resetForm()
        } catch (err) {
            showServerError(err)
        } finally {
            setLoading(false)
        }
    }

    const goToDocs = () => {
        window.open(docsLink, '_blank', 'noopener,noreferrer')
    }

    return (
        <div className='card-items'>
            <Text variant='bodyMd'>
                {description}
            </Text>

            <Box paddingBlockStart={3}><Divider /></Box>

            <VerticalStack gap="4">
                <HorizontalStack gap="4">
                    <Select
                        label="Agent type"
                        options={AGENT_TYPES}
                        value={agentType}
                        onChange={setAgentType}
                    />
                    {!isWebSocket && (
                        <Select
                            label="Method"
                            options={METHODS}
                            value={method}
                            onChange={setMethod}
                        />
                    )}
                </HorizontalStack>

                <TextField
                    label={isWebSocket ? "WebSocket URL" : "AI Endpoint URL"}
                    value={url}
                    onChange={setUrl}
                    placeholder="https://api.example.com/ai-agent"
                    type="url"
                    helpText={isWebSocket
                        ? "Import the URL first (its connection is checked from mini-testing), then send events with the same agent name and no URL"
                        : "Enter the AI endpoint URL"}
                />

                <TextField
                    label="AI Agent name (optional)"
                    value={collectionName}
                    onChange={setCollectionName}
                    placeholder="my-ai-agent"
                    helpText="If not provided, the hostname from the URL will be used"
                />

                {(isWebSocket || method !== 'GET') && (
                    <Checkbox
                        label={isWebSocket ? "Send a WebSocket event" : "Use custom request body"}
                        checked={useCustomRequestBody}
                        onChange={setUseCustomRequestBody}
                    />
                )}

                {(isWebSocket || method !== 'GET') && useCustomRequestBody && (
                    <TextField 
                        label={isWebSocket ? "WebSocket event" : "Custom Request Body"} 
                        value={customRequestBody} 
                        onChange={setCustomRequestBody} 
                        placeholder='{"key": "value"}'
                        multiline={4}
                        helpText="Enter JSON request body"
                    />
                )}

                <Checkbox
                    label="Use test role for authentication"
                    checked={useTestRole}
                    onChange={setUseTestRole}
                />

                {useTestRole && (
                    <TestRoleDropdown
                        selectedRole={testRole}
                        setSelectedRole={setTestRole}
                        selectFirstByDefault={true}
                    />
                )}

                <HeaderRows title="Custom Headers" rows={headers} setRows={setHeaders} />

                {!useCustomResponse && (
                    <MiniTestingSelector
                        id="ai-agent-mini-testing"
                        enabled={useMiniTesting}
                        setEnabled={setUseMiniTesting}
                        selected={miniTestingName}
                        setSelected={setMiniTestingName}
                    />
                )}

                <Checkbox
                    label="Use custom response (skip live call)"
                    checked={useCustomResponse}
                    onChange={setUseCustomResponse}
                    helpText="Provide the response yourself instead of Akto calling the URL — useful when the endpoint isn't reachable from the dashboard."
                />

                {useCustomResponse && (
                    <VerticalStack gap="4">
                        <TextField
                            label="Custom Response Status Code"
                            type="number"
                            value={customResponseStatusCode}
                            onChange={setCustomResponseStatusCode}
                            placeholder="200"
                        />

                        <TextField
                            label="Custom Response Body"
                            value={customResponseBody}
                            onChange={setCustomResponseBody}
                            placeholder='{"key": "value"}'
                            multiline={4}
                            helpText="This response will be saved as-is instead of calling the URL"
                        />

                        <HeaderRows title="Custom Response Headers" rows={responseHeaders} setRows={setResponseHeaders} />
                    </VerticalStack>
                )}

                {preview?.message && (
                    <Suspense fallback={null}>
                        <VerticalStack gap="2">
                            <Text variant="headingSm">Request preview</Text>
                            <SampleDataComponent
                                type="request"
                                sampleData={{ message: preview.message, highlightPaths: [] }}
                                showResponse={false}
                                readOnly
                                minHeight="200px"
                            />
                        </VerticalStack>
                    </Suspense>
                )}

                {!isWebSocket && !useCustomResponse && (
                    <Checkbox
                        label="Import without previewing the response"
                        checked={importWithoutTest}
                        onChange={setImportWithoutTest}
                        helpText="Import directly, without first sending the request to see the agent's response."
                    />
                )}

                <Box paddingBlockStart={2}>
                    <ButtonGroup>
                        {testFirst && (
                            <Button
                                onClick={handleImport}
                                primary={!testedUploadId}
                                disabled={!canImport}
                                loading={loading && !testedUploadId}
                            >
                                Preview response
                            </Button>
                        )}
                        {testFirst && (
                            <Button
                                onClick={handleImportTested}
                                primary={!!testedUploadId}
                                disabled={!testedUploadId}
                                loading={loading && !!testedUploadId}
                            >
                                Import agent
                            </Button>
                        )}
                        {!testFirst && (
                            <Button
                                onClick={handleImport}
                                primary
                                disabled={!canImport}
                                loading={loading}
                            >
                                Import
                            </Button>
                        )}
                        <Button onClick={goToDocs}>
                            Go to docs
                        </Button>
                    </ButtonGroup>
                </Box>

                {importResult?.message && (
                    <Suspense fallback={null}>
                        <VerticalStack gap="2">
                            <Text variant="headingSm">Request / Response</Text>
                            {['request', 'response'].map((type) => (
                                <SampleDataComponent
                                    key={type}
                                    type={type}
                                    sampleData={{ message: importResult.message, highlightPaths: [] }}
                                    isWebSocket={importResult.isWebSocket}
                                    readOnly
                                    minHeight="200px"
                                />
                            ))}
                        </VerticalStack>
                    </Suspense>
                )}
            </VerticalStack>
        </div>
    )
}

export default AiAgentScan