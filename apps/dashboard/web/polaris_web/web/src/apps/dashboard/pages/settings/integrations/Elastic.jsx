import React, { useState, useEffect } from 'react'
import { Banner, Checkbox, LegacyCard, SkeletonBodyText, Text, TextField, VerticalStack } from '@shopify/polaris';
import IntegrationsLayout from './IntegrationsLayout';
import PasswordTextField from '../../../components/layouts/PasswordTextField';
import settingRequests from '../api';
import func from '@/util/func'
import { usePermissions, whenAllowed } from '@/util/permissions'

const apiKeyRequest = (dataStream) => `POST /_security/api_key
{
  "name": "akto-threat-events",
  "role_descriptors": {
    "akto_writer": {
      "indices": [
        { "names": ["${dataStream}"], "privileges": ["auto_configure", "create_doc"] }
      ]
    }
  }
}`

function Elastic() {
    const { canCall } = usePermissions()
    const [url, setUrl] = useState('')
    // Only ever holds what the user types: the saved key is never sent to the browser.
    const [apiKey, setApiKey] = useState('')
    const [dataStream, setDataStream] = useState('')
    const [defaultDataStream, setDefaultDataStream] = useState('')
    const [enabled, setEnabled] = useState(false)
    const [apiKeySet, setApiKeySet] = useState(false)
    const [loadState, setLoadState] = useState('loading')
    const [busy, setBusy] = useState(null)

    async function fetchIntegration() {
        try {
            const config = (await settingRequests.fetchElasticIntegration())?.elasticIntegration
            if (!config) throw new Error('No settings in the response')
            setDefaultDataStream(config.defaultDataStream || '')
            setUrl(config.url || '')
            setDataStream(config.dataStream || '')
            setEnabled(config.enabled === true)
            setApiKeySet(config.apiKeySet === true)
            setLoadState('ready')
        } catch {
            // an empty form would look like "not configured", and saving it could overwrite the real settings
            setLoadState('failed')
        }
    }

    async function saveIntegration() {
        setBusy('save')
        try {
            await settingRequests.saveElasticIntegration(url, apiKey, dataStream, enabled)
            func.setToast(true, false, "Elastic integration saved")
            setApiKey('')
            await fetchIntegration()
        } finally {
            setBusy(null)
        }
    }

    async function testIntegration() {
        setBusy('test')
        try {
            await settingRequests.testElasticIntegration(url, apiKey, dataStream)
            func.setToast(true, false, "Test event sent to Elastic")
        } finally {
            setBusy(null)
        }
    }

    useEffect(() => {
        fetchIntegration()
    }, [])

    const formCard = (
        <LegacyCard
            primaryFooterAction={{ content: 'Save', onAction: saveIntegration, loading: busy === 'save', disabled: busy !== null, ...whenAllowed(canCall('api/saveElasticIntegration')) }}
            secondaryFooterActions={[
                { content: 'Send test event', onAction: testIntegration, loading: busy === 'test', disabled: busy !== null, ...whenAllowed(canCall('api/testElasticIntegration')) }
            ]}
        >
            <LegacyCard.Section>
                <Text variant="headingMd">Integrate Elastic SIEM</Text>
            </LegacyCard.Section>
            <LegacyCard.Section>
                <VerticalStack gap="2">
                    <TextField
                        value={url}
                        onChange={setUrl}
                        label="Elasticsearch URL"
                        autoComplete="off"
                        placeholder="https://my-deployment.es.us-central1.gcp.cloud.es.io:443"
                        helpText="The Elasticsearch endpoint, not the Kibana one. HTTPS only."
                    />
                    <PasswordTextField
                        field={apiKey}
                        setField={setApiKey}
                        onFunc={true}
                        label="API key"
                        helpText={apiKeySet
                            ? "A key is saved. Leave blank to keep it. Changing the URL needs the key again."
                            : 'The "encoded" value of the API key.'}
                    />
                    <TextField
                        value={dataStream}
                        onChange={setDataStream}
                        label="Data stream name (optional)"
                        autoComplete="off"
                        placeholder={defaultDataStream}
                        helpText={`Leave blank to use ${defaultDataStream}. A custom name has the form logs-<dataset>-<namespace>.`}
                    />
                    <Checkbox
                        label="Forward events to Elastic"
                        checked={enabled}
                        onChange={setEnabled}
                    />
                </VerticalStack>
            </LegacyCard.Section>
        </LegacyCard>
    )

    const loadingCard = (
        <LegacyCard sectioned>
            <SkeletonBodyText lines={6} />
        </LegacyCard>
    )

    const failedCard = (
        <Banner status="critical" title="Couldn't load the Elastic settings" action={{ content: 'Try again', onAction: fetchIntegration }}>
            <Text as="p">Nothing has been changed.</Text>
        </Banner>
    )

    const setupCard = loadState === 'ready' && (
        <LegacyCard title="Set up Elastic" sectioned>
            <VerticalStack gap="3">
                <TextField
                    label="Create an API key that can only write to the data stream (Kibana Dev Tools)"
                    value={apiKeyRequest(dataStream.trim() || defaultDataStream)}
                    multiline
                    monospaced
                    readOnly
                    autoComplete="off"
                />
                <Text as="p">To raise alerts, enable the prebuilt "External Alerts" rule in Elastic Security.</Text>
            </VerticalStack>
        </LegacyCard>
    )

    const cards = { loading: loadingCard, failed: failedCard, ready: formCard }

    const cardContent = "Akto sends guardrail activity from employee devices and AI agents to Elastic about every 30 seconds. Events Elastic hasn't accepted within 1 day are no longer retried; they stay in Akto."

    return (
        <IntegrationsLayout title="Elastic SIEM" cardContent={cardContent} component={cards[loadState]} secondaryComponent={setupCard}
            docsUrl="" readOnly={!canCall('api/saveElasticIntegration')} />
    )
}

export default Elastic
