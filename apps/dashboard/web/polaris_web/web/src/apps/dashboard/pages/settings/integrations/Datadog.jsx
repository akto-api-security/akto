import React, { useState, useEffect } from 'react'
import { LegacyCard, Text, TextField, VerticalStack, Checkbox } from '@shopify/polaris';
import IntegrationsLayout from './IntegrationsLayout';
import PasswordTextField from '../../../components/layouts/PasswordTextField';
import settingRequests from '../api';
import func from '@/util/func'
import { usePermissions, whenAllowed } from '@/util/permissions'

function Datadog() {
    const { canCall } = usePermissions()
    const [apiKey, setApiKey] = useState('');
    const [datadogSite, setDatadogSite] = useState('');
    const [enabled, setEnabled] = useState(false);
    const [integrationSaved, setIntegrationSaved] = useState(false);

    async function fetchIntegration() {
        const resp = await settingRequests.fetchDatadogIntegration()
        const config = resp?.datadogForwarderConfig
        if (config) {
            setApiKey('')
            setDatadogSite(config.datadogSite || '')
            setEnabled(config.enabled || false)
            setIntegrationSaved(true)
        }
    }

    async function addDatadogIntegration() {
        await settingRequests.addDatadogIntegration(apiKey, datadogSite, enabled)
        setApiKey('')
        setIntegrationSaved(true)
        func.setToast(true, false, "Datadog integration saved successfully")
    }

    async function deleteDatadogIntegration() {
        await settingRequests.deleteDatadogIntegration()
        setApiKey('')
        setDatadogSite('')
        setEnabled(false)
        setIntegrationSaved(false)
        func.setToast(true, false, "Datadog integration deleted")
    }

    async function testDatadogIntegration() {
        // Tests the saved integration; errors are shown as a toast by the request interceptor
        await settingRequests.testDatadogIntegration()
        func.setToast(true, false, "Test log sent to Datadog successfully")
    }

    useEffect(() => {
        fetchIntegration()
    }, [])

    const DatadogCard = (
        <LegacyCard
            primaryFooterAction={{ content: 'Save', onAction: addDatadogIntegration, ...whenAllowed(canCall('api/addDatadogIntegration')) }}
            secondaryFooterActions={[
                { content: 'Test Connection', onAction: testDatadogIntegration, ...whenAllowed(canCall('api/testDatadogIntegration')), ...(integrationSaved ? {} : { disabled: true }) },
                { content: 'Delete', destructive: true, onAction: deleteDatadogIntegration, ...whenAllowed(canCall('api/deleteDatadogIntegration')), ...(integrationSaved ? {} : { disabled: true }) }
            ]}
        >
            <LegacyCard.Section>
                <Text variant="headingMd">Integrate Datadog</Text>
            </LegacyCard.Section>
            <LegacyCard.Section>
                <VerticalStack gap={"2"}>
                    <PasswordTextField
                        text={apiKey}
                        setField={setApiKey}
                        onFunc={true}
                        field={apiKey}
                        disabled={integrationSaved}
                        helpText={integrationSaved ? "An API key is saved. To change it, delete the integration and add it again." : ""}
                        label="Datadog API Key"
                    />
                    <TextField
                        value={datadogSite}
                        onChange={setDatadogSite}
                        label="Datadog Site"
                        placeholder="e.g. datadoghq.com"
                    />
                    <Checkbox
                        label="Enable traffic forwarding to Datadog"
                        checked={enabled}
                        onChange={setEnabled}
                    />
                </VerticalStack>
            </LegacyCard.Section>
        </LegacyCard>
    )

    const cardContent = "Forward all HTTP requests and responses captured by Akto to Datadog as log entries for observability and tracing."

    return (
        <IntegrationsLayout title="Datadog" cardContent={cardContent} component={DatadogCard} docsUrl="" readOnly={!canCall('api/addDatadogIntegration')} />
    )
}

export default Datadog
