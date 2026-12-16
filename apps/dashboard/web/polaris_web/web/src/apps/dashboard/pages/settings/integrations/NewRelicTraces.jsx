import { LegacyCard, Select, Text, VerticalStack } from "@shopify/polaris"
import { useState } from "react"
import PasswordTextField from "@/apps/dashboard/components/layouts/PasswordTextField"
import func from "@/util/func"
import { usePermissions, whenAllowed } from "@/util/permissions"
import quickStartApi from "../../quick_start/api"
import settingRequests from "../api"

export default function NewRelicTraces() {
    const { canCall } = usePermissions()
    const [userKey, setUserKey] = useState("")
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
                await quickStartApi.initiateAIAgentConnectorImport("NEW_RELIC", {
                    newRelicUserKey: userKey,
                    newRelicAccountId: accountId,
                    newRelicRegion: region,
                })
                changeKey("")
                func.setToast(true, false, "New Relic trace import scheduled")
            } else {
                const response = await settingRequests.discoverNewRelicTraceAccounts(userKey)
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
        <LegacyCard title="Traces" primaryFooterAction={{
            content: starting ? "Start importing" : "Find accounts",
            onAction: onSave,
            loading,
            ...whenAllowed(allowed),
            disabled: !allowed || loading || !userKey.trim() || (starting && !accountId),
        }}>
            <LegacyCard.Section>
                <VerticalStack gap="4">
                    <Text as="p">Import AI agent traces from the selected New Relic account into Argus.</Text>
                    <PasswordTextField
                        label="New Relic User API key"
                        field={userKey}
                        setField={changeKey}
                        onFunc
                        disabled={loading || !canCall("api/discoverNewRelicTraceAccounts")}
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
                    <Text as="p" color="subdued">Akto reads Span first and checks matching SpanEvent and LlmChatCompletionMessage records when content is missing.</Text>
                </VerticalStack>
            </LegacyCard.Section>
        </LegacyCard>
    )
}
