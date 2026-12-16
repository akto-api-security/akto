import { Button, HorizontalStack, Select, Text, TextField, VerticalStack } from "@shopify/polaris"
import { useState } from "react"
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
                helpText="Enter the ingestion URL reachable from your Akto account-job executor."
                type="url"
                autoComplete="off"
                disabled={loading || !canCall("api/initiateAIAgentConnectorImport")}
                requiredIndicator
            />
            {accounts.length > 1 && <Select
                label="New Relic account"
                placeholder="Select an account"
                options={accounts.map(account => ({ label: account.name ? `${account.name} (${account.id})` : account.id, value: account.id }))}
                value={accountId}
                onChange={setAccountId}
                disabled={loading}
            />}
            {accounts.length === 1 && <Text as="p">Account {accounts[0].name || accounts[0].id}</Text>}
            <HorizontalStack>
                <Button
                    primary
                    onClick={onSave}
                    loading={loading}
                    {...whenAllowed(allowed)}
                    disabled={!allowed || loading || !userKey.trim() || (starting && (!accountId || !dataIngestionUrl.trim()))}
                >
                    {starting ? "Start importing" : "Find accounts"}
                </Button>
            </HorizontalStack>
        </VerticalStack>
    )
}
