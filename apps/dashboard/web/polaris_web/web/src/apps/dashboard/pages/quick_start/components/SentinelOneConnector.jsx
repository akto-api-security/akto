import { Badge, Box, Button, Checkbox, Combobox, Divider, HorizontalStack, Icon, Listbox, Tag, Text, TextField, VerticalStack } from '@shopify/polaris'
import { SearchMinor } from '@shopify/polaris-icons'
import { useState, useEffect, useMemo, useCallback } from 'react'
import PasswordTextField from '../../../components/layouts/PasswordTextField'
import api from '../api'
import func from '@/util/func'

// SentinelOneHooksRun.Device's states
const HOOKS_STATUS = {
    waiting: { label: 'Waiting for device', badge: 'attention' },
    needs_trust: { label: 'Codex needs trust', badge: 'attention' },
    installed: { label: 'Installed', badge: 'success' },
    removed: { label: 'Removed', badge: 'success' },
    no_tools: { label: 'No selected tool found' },
    skipped: { label: 'Managed by Akto agent', badge: 'info' },
    failed: { label: 'Failed', badge: 'critical' },
}
const HOOKS_POLL_MS = 10_000
const MAX_HOOKS_ROWS = 50

const isHooksRunActive = (run) => (run?.devices || []).some((device) => device.status === 'waiting')

function HooksRun({ run }) {
    const priority = (device) => device.status === 'failed' ? 2 : device.needsTrust?.length ? 1 : 0
    const devices = [...run.devices].sort((a, b) => priority(b) - priority(a))
    const done = devices.filter((device) => device.status !== 'waiting').length
    return (
        <VerticalStack gap="2">
            <Text variant="headingSm">{run.remove ? 'Removing hooks' : 'Hooks on Windows and macOS devices'}</Text>
            <Text variant="bodySm" color="subdued">
                {`Started ${func.prettifyEpoch(run.startedTs)}. ${done} of ${devices.length} device(s) finished. Offline devices run it when they are back online.`}
            </Text>
            {devices.slice(0, MAX_HOOKS_ROWS).map((device) => {
                const status = HOOKS_STATUS[device.status] || { label: device.status }
                return (
                    <VerticalStack key={device.agentId} gap="1">
                        <HorizontalStack gap="2" blockAlign="center">
                            <Text variant="bodyMd">{device.computerName || device.agentId}</Text>
                            {device.platform && <Text variant="bodySm" color="subdued">{device.platform}</Text>}
                            <Badge status={status.badge}>{status.label}</Badge>
                        </HorizontalStack>
                        {device.hooks?.length > 0 && <Text variant="bodySm" color="subdued">{device.hooks.join(', ')}</Text>}
                        {device.needsTrust?.length > 0 && (
                            <Text variant="bodySm">{`In Codex, run /hooks and trust the Akto entries for ${device.needsTrust.join(', ')}.`}</Text>
                        )}
                        {device.failed?.length > 0 && <Text variant="bodySm" color="critical">{`Failed: ${device.failed.join(', ')}`}</Text>}
                        {device.message && <Text variant="bodySm" color="critical">{device.message}</Text>}
                    </VerticalStack>
                )
            })}
            {devices.length > MAX_HOOKS_ROWS && (
                <Text variant="bodySm" color="subdued">{`and ${devices.length - MAX_HOOKS_ROWS} more`}</Text>
            )}
        </VerticalStack>
    )
}

function SentinelOneConnector() {
    // Config
    const [apiToken, setApiToken] = useState('')
    const [consoleUrl, setConsoleUrl] = useState('')
    const [dataIngestionUrl, setDataIngestionUrl] = useState('')
    const [recurringIntervalSeconds, setRecurringIntervalSeconds] = useState('3600')
    const [isSaved, setIsSaved] = useState(false)

    // Guardrails
    const [guardrailTypes, setGuardrailTypes] = useState([])
    const [selectedGuardrailTypes, setSelectedGuardrailTypes] = useState([])
    const [executingGuardrails, setExecutingGuardrails] = useState(false)
    const [envVarValues, setEnvVarValues] = useState({})
    const [hooksRun, setHooksRun] = useState(null)
    const [removingHooks, setRemovingHooks] = useState(false)

    // Device selection
    const [agents, setAgents] = useState([])
    const [agentStatus, setAgentStatus] = useState('loading')
    const [inventoryRevision, setInventoryRevision] = useState(0)
    const refreshDevices = () => setInventoryRevision(n => n + 1)
    const [runOnAllDevices, setRunOnAllDevices] = useState(true)
    const [selectedAgentIds, setSelectedAgentIds] = useState([])
    const [searchInput, setSearchInput] = useState('')

    const allOptions = useMemo(() =>
        agents.map((agent) => ({
            value: agent.id,
            label: agent.computerName || agent.id,
            os: agent.osName || 'Unknown OS',
        })),
        [agents]
    )

    const filteredOptions = useMemo(() => {
        return allOptions.filter((opt) =>
            opt.label.toLowerCase().includes(searchInput.toLowerCase())
        )
    }, [allOptions, searchInput])

    const toggleDevice = useCallback((id) => {
        setSelectedAgentIds((prev) =>
            prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]
        )
    }, [])

    const removeDevice = useCallback((id) => {
        setSelectedAgentIds((prev) => prev.filter((x) => x !== id))
    }, [])

    useEffect(() => {
        // Fetch available guardrail types from backend
        api.getGuardrailTypes().then((res) => {
            if (res && res.guardrailTypes) {
                setGuardrailTypes(res.guardrailTypes)
            }
        }).catch(() => {})

        // Fetch existing integration config
        api.fetchSentinelOneIntegration().then((res) => {
            if (res && res.sentinelOneIntegration) {
                const integration = res.sentinelOneIntegration
                setConsoleUrl(integration.consoleUrl || '')
                setDataIngestionUrl(integration.dataIngestionUrl || '')
                setRecurringIntervalSeconds(String(integration.recurringIntervalSeconds || 3600))
                setIsSaved(true)
                
                setHooksRun(integration.hooksRun || null)

                // Load saved guardrail configuration
                if (integration.guardrailType && integration.guardrailType.length > 0) {
                    setSelectedGuardrailTypes(integration.guardrailType)
                }
                
                // Load saved env vars
                if (integration.guardrailEnvVars) {
                    setEnvVarValues(integration.guardrailEnvVars)
                }

                // Load saved target mode and agent IDs
                if (integration.guardrailTargetMode) {
                    setRunOnAllDevices(integration.guardrailTargetMode === 'all')
                }
                if (integration.guardrailAgentIds && integration.guardrailAgentIds.length > 0) {
                    setSelectedAgentIds(integration.guardrailAgentIds)
                }
            }
        }).catch(() => {})
    }, [])

    // A newly saved integration has no inventory from the initial config fetch.
    // Ignore a late response if the console changes or the integration is removed.
    useEffect(() => {
        if (!isSaved) return
        let stale = false
        setAgentStatus('loading')
        setAgents([])
        api.fetchSentinelOneAgents().then((res) => {
            if (stale) return
            if (!Array.isArray(res?.agents)) {
                setAgentStatus('error')
                return
            }
            setAgents(res.agents)
            setAgentStatus('ready')
        }).catch(() => {
            if (!stale) setAgentStatus('error')
        })
        return () => { stale = true }
    }, [isSaved, inventoryRevision])

    // Follow the hooks run until every device has answered
    const hooksRunActive = isHooksRunActive(hooksRun)
    useEffect(() => {
        if (!hooksRunActive) return undefined
        let stopped = false
        let timer
        const poll = () => {
            api.fetchSentinelOneHooksStatus().then((res) => {
                if (!stopped && res?.hooksRun) setHooksRun(res.hooksRun)
            }).catch(() => {}).finally(() => {
                if (!stopped) timer = setTimeout(poll, HOOKS_POLL_MS)
            })
        }
        timer = setTimeout(poll, HOOKS_POLL_MS)
        return () => { stopped = true; clearTimeout(timer) }
    }, [hooksRunActive, hooksRun?.startedTs])

    // ── Config ──────────────────────────────────────────────────────────────

    const handleSave = () => {
        api.addSentinelOneIntegration(
            apiToken || null, consoleUrl.trim(), dataIngestionUrl.trim(),
            parseInt(recurringIntervalSeconds) || 3600
        ).then(() => {
            setApiToken('')
            if (isSaved) refreshDevices()
            setIsSaved(true)
            func.setToast(true, false, 'SentinelOne integration saved successfully')
        }).catch(() => func.setToast(true, true, 'Failed to save SentinelOne integration'))
    }

    const handleRemove = () => {
        api.removeSentinelOneIntegration().then(() => {
            setApiToken(''); setConsoleUrl(''); setDataIngestionUrl('')
            setRecurringIntervalSeconds('3600'); setIsSaved(false)
            setSelectedAgentIds([])
            setSearchInput('')
            setRunOnAllDevices(true)
            func.setToast(true, false, 'SentinelOne integration removed successfully')
        }).catch(() => func.setToast(true, true, 'Failed to remove SentinelOne integration'))
    }

    // ── Guardrails ───────────────────────────────────────────────────────────

    const handleGuardrailToggle = (type) => {
        setSelectedGuardrailTypes(prev => 
            prev.includes(type) ? prev.filter(t => t !== type) : [...prev, type]
        )
    }

    const handleSaveGuardrails = () => {
        if (selectedGuardrailTypes.length === 0) {
            func.setToast(true, true, 'Please select at least one guardrail')
            return
        }

        if (!runOnAllDevices && selectedAgentIds.length === 0) {
            func.setToast(true, true, 'Please select at least one device')
            return
        }

        // AKTO_DATA_INGESTION_URL is common for all
        const guardrailEnvVars = {
            'AKTO_DATA_INGESTION_URL': dataIngestionUrl,
            ...envVarValues
        }

        const targetMode = runOnAllDevices ? 'all' : 'selected'
        const agentIds = runOnAllDevices ? [] : selectedAgentIds

        setExecutingGuardrails(true)
        api.saveGuardrailsConfig(selectedGuardrailTypes, guardrailEnvVars, targetMode, agentIds)
            .then((result) => {
                const execution = result.guardrailExecution || {}
                const totalSuccess = execution.successCount || 0
                const totalFail = execution.failCount || 0
                const total = execution.totalCount || 0
                
                if (result.hooksRun) setHooksRun(result.hooksRun)
                const messages = []
                if (result.hooksRun) messages.push(`Hooks started on ${result.hooksRun.devices.length} device(s)`)
                if (total > 0) messages.push(`Guardrail scripts started: ${totalSuccess}/${total}, ${totalFail} failed`)
                func.setToast(true, false, messages.join('. '))
            })
            .catch(() => func.setToast(true, true, 'Failed to save and execute guardrails'))
            .finally(() => setExecutingGuardrails(false))
    }

    const handleRemoveHooks = () => {
        const target = runOnAllDevices ? 'all Windows and macOS devices' : `${selectedAgentIds.length} selected device(s)`
        func.showConfirmationModal(`Remove all Akto hooks from ${target}? Prompts and tool calls there are then no longer checked.`, 'Remove hooks', () => {
            setRemovingHooks(true)
            api.removeSentinelOneHooks(runOnAllDevices ? 'all' : 'selected', runOnAllDevices ? [] : selectedAgentIds)
                .then((result) => {
                    setHooksRun(result.hooksRun)
                    func.setToast(true, false, `Removing hooks from ${result.hooksRun.devices.length} device(s)`)
                })
                .catch(() => func.setToast(true, true, 'Failed to remove the hooks'))
                .finally(() => setRemovingHooks(false))
        })
    }

    // ── Derived ──────────────────────────────────────────────────────────────

    const isSaveDisabled = !consoleUrl.trim() || !dataIngestionUrl.trim()
        || (!apiToken.trim() && (!isSaved || apiToken !== ''))

    return (
        <div className='card-items'>
            <Text variant='bodyMd'>
                Connect SentinelOne to Akto to detect AI coding tools running on managed endpoints.
            </Text>

            <Box paddingBlockStart="3"><Divider /></Box>

            {/* Config */}
            <VerticalStack gap="2">
                <TextField label="SentinelOne Console URL" value={consoleUrl} onChange={setConsoleUrl}
                    placeholder="https://usea1-partners.sentinelone.net" requiredIndicator autoComplete="off" />
                <PasswordTextField label="API Token" onFunc={true} setField={setApiToken} field={apiToken} requiredIndicator />
                <TextField label="Data Ingestion Service URL" value={dataIngestionUrl} onChange={setDataIngestionUrl}
                    requiredIndicator autoComplete="off"
                    helpText="Common URL for data ingestion and guardrails (AKTO_DATA_INGESTION_URL)" />
                <TextField label="Polling Interval (seconds)" value={recurringIntervalSeconds}
                    onChange={setRecurringIntervalSeconds} type="number" autoComplete="off" />
            </VerticalStack>

            <HorizontalStack align='end' gap="2">
                <Button disabled={!isSaved} onClick={handleRemove} destructive>Remove</Button>
                <Button disabled={isSaveDisabled} onClick={handleSave} primary>Save</Button>
            </HorizontalStack>

            {isSaved && (
                <VerticalStack gap="4">
                    <Box paddingBlockStart="1"><Divider /></Box>

                    {/* Guardrails Installation */}
                    <VerticalStack gap="4">
                        <Text variant="headingMd">Guardrails Installation</Text>
                        <Text variant="bodySm" color="subdued">
                            Select and configure security guardrails for your SentinelOne managed endpoints. On Windows and macOS,
                            running this also removes the hooks of tools that are not selected.
                        </Text>

                        <VerticalStack gap="3">
                            {guardrailTypes.map((guardrail) => {
                                const isSelected = selectedGuardrailTypes.includes(guardrail.type)
                                const hasEnvVars = guardrail.envVars && guardrail.envVars.length > 0
                                
                                return (
                                    <VerticalStack key={guardrail.type} gap="2">
                                        <Checkbox
                                            label={guardrail.displayName}
                                            checked={isSelected}
                                            onChange={() => handleGuardrailToggle(guardrail.type)}
                                            helpText={guardrail.description}
                                        />
                                        
                                        {isSelected && hasEnvVars && (
                                            <Box paddingInlineStart="6">
                                                <VerticalStack gap="2">
                                                    <Text variant="bodySm" fontWeight="semibold" color="subdued">
                                                        {guardrail.displayName} Configuration:
                                                    </Text>
                                                    {guardrail.envVars.map((envVar) => (
                                                        <TextField
                                                            key={envVar.name}
                                                            label={envVar.label}
                                                            placeholder={envVar.placeholder}
                                                            value={envVarValues[envVar.name] || ''}
                                                            onChange={(value) => setEnvVarValues(prev => ({
                                                                ...prev,
                                                                [envVar.name]: value
                                                            }))}
                                                            requiredIndicator={envVar.required === 'true'}
                                                            autoComplete="off"
                                                            helpText={`${envVar.name} for ${guardrail.displayName}`}
                                                        />
                                                    ))}
                                                </VerticalStack>
                                            </Box>
                                        )}
                                    </VerticalStack>
                                )
                            })}
                        </VerticalStack>

                        {selectedGuardrailTypes.length > 0 && (
                            <VerticalStack gap="3">
                                <Box paddingBlockStart="2">
                                    <VerticalStack gap="2">
                                        <Checkbox
                                            label="Run on all devices"
                                            checked={runOnAllDevices}
                                            onChange={(checked) => {
                                                setRunOnAllDevices(checked)
                                            }}
                                            helpText="Install guardrails on all SentinelOne managed endpoints"
                                        />

                                        {!runOnAllDevices && (
                                            <Box paddingInlineStart="6">
                                                <VerticalStack gap="2">
                                                    <Combobox
                                                        allowMultiple
                                                        activator={
                                                            <Combobox.TextField
                                                                prefix={<Icon source={SearchMinor} />}
                                                                onChange={setSearchInput}
                                                                disabled={agentStatus !== 'ready'}
                                                                label="Search devices"
                                                                value={searchInput}
                                                                placeholder="Search and select devices..."
                                                                autoComplete="off"
                                                            />
                                                        }
                                                    >
                                                        {filteredOptions.length > 0 ? (
                                                            <Listbox onSelect={toggleDevice}>
                                                                {filteredOptions.map((opt) => (
                                                                    <Listbox.Option
                                                                        key={opt.value}
                                                                        value={opt.value}
                                                                        selected={selectedAgentIds.includes(opt.value)}
                                                                        accessibilityLabel={opt.label}
                                                                    >
                                                                        {`${opt.label} (${opt.os})`}
                                                                    </Listbox.Option>
                                                                ))}
                                                            </Listbox>
                                                        ) : null}
                                                    </Combobox>
                                                    {selectedAgentIds.length > 0 && (
                                                        <HorizontalStack gap="1" wrap>
                                                            {selectedAgentIds.map((id) => {
                                                                const opt = allOptions.find((o) => o.value === id)
                                                                return (
                                                                    <Tag key={id} onRemove={() => removeDevice(id)}>
                                                                        {opt ? `${opt.label} (${opt.os})` : id}
                                                                    </Tag>
                                                                )
                                                            })}
                                                        </HorizontalStack>
                                                    )}
                                                    <HorizontalStack gap="2" blockAlign="center">
                                                        {agentStatus === 'error' ? (
                                                            <Text variant="bodySm" color="critical">Could not load SentinelOne devices. Check the console URL and API token, then retry.</Text>
                                                        ) : (
                                                            <Text variant="bodySm" color="subdued">
                                                                {agentStatus === 'loading' ? 'Loading devices…' : agents.length === 0
                                                                    ? 'SentinelOne returned no devices.'
                                                                    : `${selectedAgentIds.length} of ${agents.length} device(s) selected`}
                                                            </Text>
                                                        )}
                                                        <Button plain disabled={agentStatus === 'loading'} onClick={refreshDevices}>
                                                            {agentStatus === 'error' ? 'Retry' : 'Refresh devices'}
                                                        </Button>
                                                    </HorizontalStack>
                                                </VerticalStack>
                                            </Box>
                                        )}
                                    </VerticalStack>
                                </Box>

                                <HorizontalStack align="end" gap="2">
                                    <Button
                                        onClick={handleRemoveHooks}
                                        loading={removingHooks}
                                        disabled={removingHooks || executingGuardrails || (!runOnAllDevices && selectedAgentIds.length === 0)}
                                    >
                                        Remove hooks
                                    </Button>
                                    <Button
                                        primary
                                        onClick={handleSaveGuardrails}
                                        loading={executingGuardrails}
                                        disabled={executingGuardrails || (!runOnAllDevices && selectedAgentIds.length === 0)}
                                    >
                                        Save & Run Guardrails
                                    </Button>
                                </HorizontalStack>
                            </VerticalStack>
                        )}

                        {hooksRun?.devices?.length > 0 && <HooksRun run={hooksRun} />}
                    </VerticalStack>
                </VerticalStack>
            )}
        </div>
    )
}

export default SentinelOneConnector
