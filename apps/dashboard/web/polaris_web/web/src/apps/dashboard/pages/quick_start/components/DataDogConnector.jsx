import { Button, HorizontalStack, Text, TextField, VerticalStack } from "@shopify/polaris"
import { useEffect, useState } from "react"
import Dropdown from "@/apps/dashboard/components/layouts/Dropdown"
import PasswordTextField from "@/apps/dashboard/components/layouts/PasswordTextField"
import func from "@/util/func"
import { usePermissions, whenAllowed } from "@/util/permissions"
import api from "../api"

const DATADOG_SITES = [
    "datadoghq.com", "us3.datadoghq.com", "us5.datadoghq.com", "datadoghq.eu",
    "ap1.datadoghq.com", "ap2.datadoghq.com", "ddog-gov.com",
].map(site => ({ label: site, value: site }))

// Three different empties: never set up, set up but not run yet, and the last run's real outcome
function importStatus(configured, status, loadFailed) {
    if (loadFailed) return { text: "The import status is unavailable.", tone: "subdued" }
    if (!configured) return null
    if (!status || !status.finishedAt) return { text: "Import scheduled. Waiting for the first run.", tone: "subdued" }
    const when = func.prettifyEpoch(status.finishedAt)
    if (status.jobStatus === "FAILED" || status.error) {
        return { text: `Last run failed ${when}: ${status.error || "unknown error"}`, tone: "critical" }
    }
    return { text: `Last run finished ${when}.`, tone: "success" }
}

export default function DataDogConnector() {
    const { canCall } = usePermissions()
    const [apiKey, setApiKey] = useState("")
    const [appKey, setAppKey] = useState("")
    const [site, setSite] = useState("datadoghq.com")
    const [mlApp, setMlApp] = useState("")
    const [dataIngestionUrl, setDataIngestionUrl] = useState("")
    const [loading, setLoading] = useState(false)
    const [configured, setConfigured] = useState(false)
    const [status, setStatus] = useState(null)
    const [loadFailed, setLoadFailed] = useState(false)
    const canReadImport = canCall("api/fetchDatadogTraceImport")
    const canRemoveImport = canCall("api/removeDatadogTraceImport")
    const canStart = canCall("api/initiateAIAgentConnectorImport")

    const refresh = () => api.fetchDatadogTraceImport().then(response => {
        setConfigured(response.datadogImportConfigured === true)
        setStatus(response.datadogImportStatus || null)
        setLoadFailed(false)
    }).catch(() => setLoadFailed(true))

    useEffect(() => {
        if (canReadImport) refresh()
    }, [canReadImport])

    const clearForm = () => {
        setApiKey("")
        setAppKey("")
        setMlApp("")
    }

    async function onSave() {
        setLoading(true)
        try {
            await api.initiateAIAgentConnectorImport("DATADOG", {
                datadogApiKey: apiKey.trim(),
                datadogAppKey: appKey.trim(),
                datadogSite: site,
                datadogMlApp: mlApp.trim(),
            }, dataIngestionUrl.trim())
            clearForm()
            func.setToast(true, false, "Datadog trace import scheduled")
            await refresh()
        } catch (error) {
            func.setToast(true, true, error?.response?.data?.actionErrors?.[0] || "Could not set up the Datadog trace import")
        } finally {
            setLoading(false)
        }
    }

    const onRemove = () => {
        func.showConfirmationModal("Remove the scheduled Datadog imports for this Akto account?", "Remove", async () => {
            setLoading(true)
            try {
                await api.removeDatadogTraceImport()
                setConfigured(false)
                setStatus(null)
                clearForm()
                setDataIngestionUrl("")
                func.setToast(true, false, "Datadog imports removed")
            } catch (error) {
                func.setToast(true, true, error?.response?.data?.actionErrors?.[0] || "Could not remove the Datadog imports")
            } finally {
                setLoading(false)
            }
        })
    }

    const summary = importStatus(configured, status, loadFailed)

    return (
        <VerticalStack gap="4">
            <Text as="p" color="subdued">
                Imports finished traces from Datadog LLM Observability about every five minutes, starting from now. Earlier traces are not imported.
            </Text>
            <PasswordTextField
                label="Datadog API key"
                field={apiKey}
                setField={setApiKey}
                onFunc
                disabled={loading || !canStart}
                requiredIndicator
            />
            <PasswordTextField
                label="Datadog application key"
                field={appKey}
                setField={setAppKey}
                onFunc
                disabled={loading || !canStart}
                requiredIndicator
            />
            <Dropdown
                id="datadog-site"
                label="Datadog site"
                menuItems={DATADOG_SITES}
                initial={site}
                selected={setSite}
                disabled={loading || !canStart}
            />
            <TextField
                label="ML app (optional)"
                value={mlApp}
                onChange={setMlApp}
                helpText="Import only this LLM Observability application. Leave empty to import all."
                autoComplete="off"
                disabled={loading || !canStart}
            />
            <TextField
                label="Data Ingestion Service URL"
                value={dataIngestionUrl}
                onChange={setDataIngestionUrl}
                helpText="Enter your data ingestion URL."
                type="url"
                autoComplete="off"
                disabled={loading || !canStart}
                requiredIndicator
            />
            {summary && <Text as="p" color={summary.tone}>{summary.text}</Text>}
            <HorizontalStack gap="2">
                <Button
                    primary
                    onClick={onSave}
                    loading={loading}
                    {...whenAllowed(canStart)}
                    disabled={!canStart || loading || configured || !apiKey.trim() || !appKey.trim() || !dataIngestionUrl.trim()}
                >
                    Start importing
                </Button>
                <Button destructive onClick={onRemove} disabled={!configured || !canRemoveImport || loading}>
                    Remove
                </Button>
            </HorizontalStack>
        </VerticalStack>
    )
}
