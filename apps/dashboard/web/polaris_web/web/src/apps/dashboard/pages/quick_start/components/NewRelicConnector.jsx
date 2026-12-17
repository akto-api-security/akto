import { Button, HorizontalStack, Text, TextField, VerticalStack } from "@shopify/polaris"
import { useEffect, useState } from "react"
import Dropdown from "@/apps/dashboard/components/layouts/Dropdown"
import PasswordTextField from "@/apps/dashboard/components/layouts/PasswordTextField"
import func from "@/util/func"
import { usePermissions, whenAllowed } from "@/util/permissions"
import api from "../api"

export default function NewRelicConnector() {
    const { canCall } = usePermissions()
    const [userKey, setUserKey] = useState("")
    const [dataIngestionUrl, setDataIngestionUrl] = useState("")
    const [accounts, setAccounts] = useState([])
    const [accountId, setAccountId] = useState("")
    const [region, setRegion] = useState("")
    const [loading, setLoading] = useState(false)
    const [configured, setConfigured] = useState(false)
    const canReadImport = canCall("api/fetchNewRelicTraceImport")
    const canRemoveImport = canCall("api/removeNewRelicTraceImport")

    useEffect(() => {
        if (!canReadImport) return
        let active = true
        api.fetchNewRelicTraceImport().then(response => {
            if (active) setConfigured(response.newRelicImportConfigured === true)
        }).catch(() => {
            if (active) func.setToast(true, true, "Could not check the New Relic import")
        })
        return () => { active = false }
    }, [canReadImport])
    const accountOptions = accounts.map(({ id, name }) => {
        const defaultLabel = `Account ${id}`
        const label = name && name !== defaultLabel && name !== id ? `${name} (${id})` : defaultLabel
        return { label, value: id }
    })
    const starting = accounts.length > 0
    const action = starting ? "api/initiateAIAgentConnectorImport" : "api/discoverNewRelicTraceAccounts"
    const allowed = canCall(action)

    const changeKey = value => {
        setUserKey(value)
        setAccounts([])
        setAccountId("")
        setRegion("")
    }

    async function onSave() {
        setLoading(true)
        try {
            if (starting) {
                await api.initiateAIAgentConnectorImport("NEW_RELIC", {
                    newRelicUserKey: userKey,
                    newRelicAccountId: accountId,
                    newRelicRegion: region,
                }, dataIngestionUrl.trim())
                changeKey("")
                setConfigured(true)
                func.setToast(true, false, "New Relic trace import scheduled")
            } else {
                const response = await api.discoverNewRelicTraceAccounts(userKey)
                const choices = response?.newRelicAccounts || []
                setAccounts(choices)
                setRegion(response?.newRelicRegion || "")
                setAccountId(choices.length === 1 ? choices[0].id : "")
            }
        } catch (error) {
            func.setToast(true, true, error?.response?.data?.actionErrors?.[0] || "Could not set up New Relic trace import")
        } finally {
            setLoading(false)
        }
    }

    const onRemove = () => {
        func.showConfirmationModal("Remove the scheduled New Relic imports for this Akto account?", "Remove", async () => {
            setLoading(true)
            try {
                await api.removeNewRelicTraceImport()
                setConfigured(false)
                changeKey("")
                setDataIngestionUrl("")
                func.setToast(true, false, "New Relic imports removed")
            } catch (error) {
                func.setToast(true, true, error?.response?.data?.actionErrors?.[0] || "Could not remove the New Relic imports")
            } finally {
                setLoading(false)
            }
        })
    }

    return (
        <VerticalStack gap="4">
            <PasswordTextField
                label="New Relic User API key"
                field={userKey}
                setField={changeKey}
                onFunc
                disabled={loading || !canCall("api/discoverNewRelicTraceAccounts")}
                requiredIndicator
            />
            <TextField
                label="Data Ingestion Service URL"
                value={dataIngestionUrl}
                onChange={setDataIngestionUrl}
                helpText="Enter your data ingestion URL."
                type="url"
                autoComplete="off"
                disabled={loading || !canCall("api/initiateAIAgentConnectorImport")}
                requiredIndicator
            />
            {accounts.length > 1 && <Dropdown
                id="new-relic-account"
                label="New Relic account"
                placeHolder="Select an account"
                menuItems={accountOptions}
                initial={accountId}
                selected={setAccountId}
                disabled={loading}
            />}
            {accounts.length === 1 && <Text as="p">{accountOptions[0].label}</Text>}
            <HorizontalStack gap="2">
                <Button
                    primary
                    onClick={onSave}
                    loading={loading}
                    {...whenAllowed(allowed)}
                    disabled={!allowed || loading || !userKey.trim() || (starting && (!accountId || !dataIngestionUrl.trim()))}
                >
                    {starting ? "Start importing" : "Find accounts"}
                </Button>
                <Button destructive onClick={onRemove} disabled={!configured || !canRemoveImport || loading}>
                    Remove
                </Button>
            </HorizontalStack>
        </VerticalStack>
    )
}
