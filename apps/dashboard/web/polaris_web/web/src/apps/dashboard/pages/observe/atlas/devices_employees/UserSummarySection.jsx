import { useCallback, useEffect, useState } from "react";
import { Button, HorizontalStack, Icon, Text, VerticalStack, Divider } from "@shopify/polaris";
import { LockMinor } from "@shopify/polaris-icons";
import func from "@/util/func";
import settingRequests from "../../../settings/api";
import TopicsGuardrailList from "../../../guardrails/components/TopicsGuardrailList";
import AssetIcon from "../../agentic/AssetIcon";
import { formatNumber } from "./peopleConstants";

const refLabel = (ref) => ref.title || ref.traceId;

function RefLink({ ref_, app, onOpenTrace }) {
    // Titles are prompt-derived, so only admins are sent them; everyone else sees the id and a lock.
    const restricted = !ref_.title;
    return (
        <HorizontalStack gap="1" blockAlign="center" wrap={false}>
            {restricted && <Icon source={LockMinor} color="subdued" />}
            <Button plain monochrome removeUnderline textAlign="left" onClick={() => onOpenTrace({ ...ref_, serviceId: app.serviceId })}>
                {refLabel(ref_)}
            </Button>
            <Text variant="bodySm" color="subdued">{func.prettifyEpoch(Math.floor(ref_.timestampMs / 1000))}</Text>
        </HorizontalStack>
    );
}

function AppBlock({ app, onOpenTrace }) {
    return (
        <VerticalStack gap="2">
            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                <AssetIcon type="Application" assetTagValue={app.serviceId} size={20} />
                <Text variant="headingSm" as="h4">{app.serviceId}</Text>
                {app.summaryUpdatedAt > 0 && (
                    <Text variant="bodySm" color="subdued">Updated {func.prettifyEpoch(Math.floor(app.summaryUpdatedAt / 1000))}</Text>
                )}
            </HorizontalStack>
            {app.summary
                ? <Text variant="bodyMd" as="p">{app.summary}</Text>
                : <Text variant="bodySm" color="subdued">No summary yet for this app.</Text>}
            {app.refs.length > 0 && (
                <VerticalStack gap="1">
                    <Text variant="bodySm" color="subdued">Based on</Text>
                    {app.refs.map((ref_) => <RefLink key={ref_.traceId} ref_={ref_} app={app} onOpenTrace={onOpenTrace} />)}
                </VerticalStack>
            )}
        </VerticalStack>
    );
}

// Per-app summaries of one person, each citing the traces it is based on. `onOpenTrace(ref)` opens
// the cited trace; this component only presents. Loading, failure and "nothing yet" are three
// different states: a failed read is never shown as an empty summary.
export default function UserSummarySection({ username, onOpenTrace }) {
    const [state, setState] = useState({ status: "loading", data: null });

    const load = useCallback(() => {
        if (!username) return undefined;
        let ignore = false;
        setState({ status: "loading", data: null });
        settingRequests.fetchUserSummaries(username)
            .then((data) => { if (!ignore) setState({ status: "ready", data }); })
            .catch(() => { if (!ignore) setState({ status: "error", data: null }); });
        return () => { ignore = true; };
    }, [username]);

    useEffect(() => load(), [load]);

    if (!username) return null;
    if (state.status === "loading") return <Text variant="bodySm" color="subdued">Loading summary...</Text>;
    if (state.status === "error") {
        return (
            <HorizontalStack gap="2" blockAlign="center">
                <Text variant="bodySm" color="subdued">User summary unavailable.</Text>
                <Button plain onClick={load}>Retry</Button>
            </HorizontalStack>
        );
    }

    const { apps = [], topicHierarchy = {}, totalInputTokens = 0, totalOutputTokens = 0 } = state.data || {};
    if (apps.length === 0) return <Text variant="bodySm" color="subdued">No AI activity summarised yet.</Text>;

    return (
        <VerticalStack gap="4">
            <Text as="h3" variant="headingSm">AI usage summary</Text>
            {apps.map((app, i) => (
                <VerticalStack gap="4" key={`${app.serviceId}:${app.deviceId}`}>
                    {i > 0 && <Divider />}
                    <AppBlock app={{ ...app, refs: app.refs || [] }} onOpenTrace={onOpenTrace} />
                </VerticalStack>
            ))}
            <Divider />
            <HorizontalStack gap="6">
                <VerticalStack gap="1">
                    <Text variant="headingMd" as="p">{formatNumber(totalInputTokens)}</Text>
                    <Text variant="bodySm" color="subdued">Input tokens</Text>
                </VerticalStack>
                <VerticalStack gap="1">
                    <Text variant="headingMd" as="p">{formatNumber(totalOutputTokens)}</Text>
                    <Text variant="bodySm" color="subdued">Output tokens</Text>
                </VerticalStack>
            </HorizontalStack>
            {Object.keys(topicHierarchy).length > 0 && (
                <VerticalStack gap="2" inlineAlign="start">
                    <Text variant="headingXs" color="subdued">Topics queried</Text>
                    <TopicsGuardrailList topicHierarchy={topicHierarchy} username={username} />
                </VerticalStack>
            )}
        </VerticalStack>
    );
}
