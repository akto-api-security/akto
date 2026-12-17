import React, { useState, useEffect } from 'react'
import { Badge, Box, Button, Divider, HorizontalStack, LegacyCard, Text, TextField, VerticalStack, Checkbox } from '@shopify/polaris';
import IntegrationsLayout from './IntegrationsLayout';
import settingRequests from '../api';
import func from '@/util/func'
import { usePermissions, whenAllowed } from '@/util/permissions'

function Sentinel() {
    const { canCall } = usePermissions()
    const [tenantId, setTenantId] = useState('');
    const [clientId, setClientId] = useState('');
    // Only ever holds what the user types: the saved secret is never sent to the browser.
    const [clientSecret, setClientSecret] = useState('');
    const [ingestionUrl, setIngestionUrl] = useState('');
    const [dcrImmutableId, setDcrImmutableId] = useState('');
    const [streamName, setStreamName] = useState('');
    const [enabled, setEnabled] = useState(false);
    const [auditStreamName, setAuditStreamName] = useState('')
    const [testing, setTesting] = useState(null)
    const [auditEnabled, setAuditEnabled] = useState(false)
    const [saving, setSaving] = useState(false)
    const [saved, setSaved] = useState(false);
    const [secretSaved, setSecretSaved] = useState(false);
    const [editing, setEditing] = useState(false);

    async function fetchIntegration() {
        const resp = await settingRequests.fetchSentinelIntegration()
        applyIntegration(resp?.sentinelIntegration)
    }

    function applyIntegration(config) {
        setClientSecret('')
        if (config?.ingestionUrl) {
            setTenantId(config.tenantId || '')
            setClientId(config.clientId || '')
            setIngestionUrl(config.ingestionUrl)
            setDcrImmutableId(config.dcrImmutableId || '')
            setStreamName(config.streamName || '')
            setEnabled(config.enabled === true)
            setAuditStreamName(config.auditStreamName || '')
            setAuditEnabled(config.auditEnabled === true)
            // saving requires a secret, so a saved config always has one
            setSecretSaved(config.clientSecretSet !== false)
            setSaved(true)
            setEditing(false)
        } else {
            setSaved(false)
            setEditing(true)
        }
    }

    const settings = () => ({ tenantId, clientId, clientSecret, ingestionUrl, dcrImmutableId, streamName, auditStreamName })

    async function saveIntegration(toggleStream, active) {
        setSaving(true)
        try {
            const payload = toggleStream
                ? { toggleStream, enabled: active }
                : { ...settings(), enabled, auditEnabled }
            const response = await settingRequests.saveSentinelIntegration(payload)
            const config = response?.sentinelIntegration?.ingestionUrl
                ? response.sentinelIntegration
                : (await settingRequests.fetchSentinelIntegration())?.sentinelIntegration
            if (toggleStream) {
                const enabledKey = toggleStream === 'audit' ? 'auditEnabled' : 'enabled'
                if (config?.[enabledKey] !== active) {
                    func.setToast(true, true, 'The stream status did not update. Refresh and try again.')
                    return
                }
                applyIntegration(config)
                func.setToast(true, false, active ? 'Stream resumed' : 'Stream paused')
                return
            }
            if (!config?.ingestionUrl || payload.streamName.trim() !== (config.streamName || '') ||
                payload.auditStreamName.trim() !== (config.auditStreamName || '')) {
                func.setToast(true, true, 'The server did not save both stream names. Review the integration and try again.')
                return
            }
            applyIntegration(config)
            func.setToast(true, false, "Microsoft Sentinel integration saved")
        } finally {
            setSaving(false)
        }
    }

    async function testIntegration(testStream) {
        setTesting(testStream)
        try {
            await settingRequests.testSentinelIntegration({ ...settings(), testStream })
            const event = testStream === 'audit' ? 'audit' : 'threat'
            func.setToast(true, false, `Test ${event} event sent to Microsoft Sentinel`)
        } finally {
            setTesting(null)
        }
    }

    useEffect(() => {
        fetchIntegration()
    }, [])

    const canSave = canCall('api/saveSentinelIntegration')
    const canTest = canCall('api/testSentinelIntegration')
    const busy = saving || testing !== null
    const testButton = (key, name) => canTest && (
        <Button loading={testing === key} disabled={busy || !name.trim()} onClick={() => testIntegration(key)}>
            {key === 'audit' ? 'Send test audit event' : 'Send test threat event'}
        </Button>
    )

    const streamRow = (label, name, active, key) => (
        <HorizontalStack align="space-between" blockAlign="center">
            <VerticalStack gap="1">
                <HorizontalStack gap="2">
                    <Text variant="headingSm">{label}</Text>
                    {active ? <Badge status="success">Enabled</Badge> : <Badge>{name ? 'Paused' : 'Not configured'}</Badge>}
                </HorizontalStack>
                {name && <Text as="span" breakWord>{name}</Text>}
            </VerticalStack>
            {name ? (
                <HorizontalStack gap="2" blockAlign="center">
                    {testButton(key, name)}
                    {canSave && (
                        <Button disabled={busy} onClick={() => saveIntegration(key, !active)}
                            accessibilityLabel={`${active ? 'Pause' : 'Resume'} ${label}`}>
                            {active ? 'Pause' : 'Resume'}
                        </Button>
                    )}
                </HorizontalStack>
            ) : canSave && (
                <Button disabled={busy} onClick={() => setEditing(true)} accessibilityLabel={`Configure ${label}`}>
                    Configure
                </Button>
            )}
        </HorizontalStack>
    )

    const detailRow = (label, value) => (
        <HorizontalStack key={label} gap="4" blockAlign="center" wrap={false}>
            <Box minWidth="180px">
                <Text variant="bodyMd" color="subdued">{label}</Text>
            </Box>
            {typeof value === 'string' ? <Text variant="bodyMd" breakWord>{value}</Text> : value}
        </HorizontalStack>
    )

    const viewCard = (
        <LegacyCard
            primaryFooterAction={{ content: 'Edit', disabled: busy, onAction: () => setEditing(true), ...whenAllowed(canSave) }}
        >
            <LegacyCard.Section>
                <VerticalStack gap="4">
                    <Text variant="headingMd">Microsoft Sentinel</Text>
                    {detailRow("Tenant ID", tenantId)}
                    {detailRow("Client ID", clientId)}
                    {detailRow("Client secret", <Text variant="bodyMd" color="subdued">••••••••••••••••</Text>)}
                    <Divider />
                    {detailRow("Logs ingestion URL", ingestionUrl)}
                    {detailRow("DCR immutable ID", dcrImmutableId)}
                </VerticalStack>
            </LegacyCard.Section>
            <LegacyCard.Section>
                <VerticalStack gap="4">
                    {streamRow("Threat events", streamName, enabled, "threats")}
                    <Divider />
                    {streamRow("Audit logs", auditStreamName, auditEnabled, "audit")}
                </VerticalStack>
            </LegacyCard.Section>
        </LegacyCard>
    )

    const editCard = (
        <LegacyCard
            primaryFooterAction={{ content: 'Save', loading: saving, disabled: busy, onAction: () => saveIntegration(), ...whenAllowed(canSave) }}
            secondaryFooterActions={saved ? [{ content: 'Cancel', disabled: busy, onAction: () => fetchIntegration() }] : []}
        >
            <LegacyCard.Section>
                <Text variant="headingMd">{saved ? "Edit Microsoft Sentinel integration" : "Integrate Microsoft Sentinel"}</Text>
            </LegacyCard.Section>
            <LegacyCard.Section>
                <VerticalStack gap={"2"}>
                    <TextField value={tenantId} onChange={setTenantId} label="Tenant ID" autoComplete="off" helpText="Directory (tenant) ID of the app registration." />
                    <TextField value={clientId} onChange={setClientId} label="Client ID" autoComplete="off" helpText="Application (client) ID of the app registration." />
                    <TextField
                        value={clientSecret}
                        onChange={setClientSecret}
                        type="password"
                        autoComplete="new-password"
                        label="Client secret"
                        placeholder={secretSaved ? "••••••••" : undefined}
                        helpText={secretSaved ? "A secret is already saved. Leave blank to keep it, or enter a new one to replace it." : undefined}
                    />
                    <TextField
                        value={ingestionUrl}
                        onChange={setIngestionUrl}
                        label="Logs ingestion URL"
                        autoComplete="off"
                        placeholder="https://my-dcr-abcd.eastus-1.ingest.monitor.azure.com"
                        helpText="Logs ingestion endpoint of the data collection rule (or its data collection endpoint)."
                    />
                    <TextField value={dcrImmutableId} onChange={setDcrImmutableId} label="DCR immutable ID" autoComplete="off" placeholder="dcr-00000000000000000000000000000000" />
                </VerticalStack>
            </LegacyCard.Section>
            <LegacyCard.Section>
                <VerticalStack gap="3">
                    <TextField value={streamName} onChange={setStreamName} label="Threat events stream name"
                        placeholder="Custom-AktoThreatEvents_CL"
                        autoComplete="off" helpText="Use the stream name declared in the data collection rule." />
                    <HorizontalStack align="space-between" blockAlign="center" gap="2">
                        <Checkbox label="Forward threat events to Microsoft Sentinel" checked={enabled} onChange={setEnabled} />
                        {testButton('threats', streamName)}
                    </HorizontalStack>
                    <Divider />
                    <TextField value={auditStreamName} onChange={setAuditStreamName} label="Audit logs stream name"
                        placeholder="Custom-AktoAuditLogs_CL"
                        autoComplete="off" helpText="Use a separate stream declared in the same data collection rule." />
                    <HorizontalStack align="space-between" blockAlign="center" gap="2">
                        <Checkbox label="Forward audit logs to Microsoft Sentinel" checked={auditEnabled} onChange={setAuditEnabled} />
                        {testButton('audit', auditStreamName)}
                    </HorizontalStack>
                </VerticalStack>
            </LegacyCard.Section>
        </LegacyCard>
    )

    const cardContent = "Configure separate streams for threat events and audit logs using the Azure Monitor Logs Ingestion API. Pausing a stream discards its queued events. The app registration needs the Monitoring Metrics Publisher role on the data collection rule."

    return (
        <IntegrationsLayout title="Microsoft Sentinel" cardContent={cardContent} component={saved && !editing ? viewCard : editCard} docsUrl="" readOnly={!canSave} />
    )
}

export default Sentinel
