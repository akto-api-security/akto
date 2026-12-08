import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Badge, Box, Button, Divider, HorizontalStack, Icon, Text, Tooltip, VerticalStack } from "@shopify/polaris";
import { LockMinor } from "@shopify/polaris-icons";
import SpinnerCentered from "../../../../components/progress/SpinnerCentered";
import AssetIcon from "../../agentic/AssetIcon";
import api from "../../llm/api";
import { ACTIVITY_PAGE_SIZE, activityWindow, conversationGuardrail, entryTitle, groupActivity } from "./recentActivityUtils";

const timeOf = (ms) => new Date(ms).toLocaleTimeString("en-US", { hour: "numeric", minute: "2-digit" });

function Topics({ topics }) {
    if (!topics?.length) return null;
    return (
        <HorizontalStack gap="1" wrap>
            {topics.slice(0, 4).map((t) => (
                <Badge key={`${t.topic}/${t.subTopic}`} size="small">{t.subTopic ? `${t.topic} · ${t.subTopic}` : t.topic}</Badge>
            ))}
        </HorizontalStack>
    );
}

// Shown when a guardrail flagged any turn of the conversation. Policy names are configuration, not
// prompt text, so they are shown to everyone who can see the row.
function GuardrailTag({ guardrail }) {
    if (!guardrail.violated) return null;
    const policies = guardrail.policies.length > 0 ? ` Policy: ${guardrail.policies.join(", ")}.` : "";
    return (
        <Tooltip content={`A guardrail found malicious activity in this trace.${policies}`} preferredPosition="below">
            <Badge status="critical" size="small">Guardrail hit</Badge>
        </Tooltip>
    );
}

function EntryText({ entry, canSeeText }) {
    const title = entryTitle(entry);
    if (!canSeeText) {
        // Prompt-derived text is only sent to admins; say so rather than showing an invented title.
        return (
            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                <Icon source={LockMinor} color="subdued" />
                <Text variant="bodySm" color="subdued">Conversation details are visible to admins only.</Text>
            </HorizontalStack>
        );
    }
    if (title === null && !entry.summary) {
        // A flagged trace can exist before (or without) its summary.
        return <Text variant="bodySm" color="subdued">No summary available.</Text>;
    }
    return (
        <VerticalStack gap="1">
            <Text variant="bodyMd" fontWeight="semibold" as="p">{title}</Text>
            {entry.summary && <Text variant="bodySm" color="subdued" as="p">{entry.summary}</Text>}
        </VerticalStack>
    );
}

function Conversation({ conversation, canSeeText, onOpen }) {
    const [expanded, setExpanded] = useState(false);
    const { head, earlier } = conversation;
    const rows = expanded ? [head, ...earlier] : [head];
    // Collapsed, the head row stands for the whole conversation, so a hit on a hidden earlier turn still shows.
    const guardrail = conversationGuardrail(conversation);
    const guardrailFor = (entry) => (!expanded && entry === head ? guardrail : conversationGuardrail({ head: entry, earlier: [] }));
    return (
        <VerticalStack gap="2">
            {rows.map((entry) => (
                <HorizontalStack key={entry.traceId} gap="3" blockAlign="start" wrap={false}>
                    <Box minWidth="64px"><Text variant="bodySm" color="subdued">{timeOf(entry.latestTs)}</Text></Box>
                    <Box width="100%">
                        <VerticalStack gap="1">
                            <GuardrailTag guardrail={guardrailFor(entry)} />
                            <Button plain monochrome removeUnderline textAlign="left" onClick={() => onOpen(entry)}>
                                <EntryText entry={entry} canSeeText={canSeeText} />
                            </Button>
                            <HorizontalStack gap="2" blockAlign="center" wrap>
                                <AssetIcon type="Application" assetTagValue={entry.serviceId} size={16} />
                                <Text variant="bodySm" color="subdued">{entry.serviceId}</Text>
                                <Topics topics={entry.topics} />
                            </HorizontalStack>
                        </VerticalStack>
                    </Box>
                </HorizontalStack>
            ))}
            {earlier.length > 0 && (
                <Box paddingInlineStart="16">
                    <Button plain onClick={() => setExpanded((v) => !v)}>
                        {expanded ? "Show fewer turns" : `+${earlier.length} more turn${earlier.length === 1 ? "" : "s"}`}
                    </Button>
                </Box>
            )}
        </VerticalStack>
    );
}

// A person's conversations, newest first, grouped by day. Each item opens its trace through
// `onOpenTrace(entry)`. Three states stay distinct: loading, failed (with Retry; never shown as
// "no activity") and genuinely empty. A failed "Load more" keeps what is already on screen.
export default function RecentActivityTab({ username, canSeeText, onOpenTrace }) {
    const [entries, setEntries] = useState([]);
    const [cursor, setCursor] = useState(null);
    const [status, setStatus] = useState("loading");   // loading | ready | error
    const [moreStatus, setMoreStatus] = useState("idle"); // idle | loading | error
    // Fixed once per user so every page of one listing shares one window and cursors stay valid.
    const windowRef = useRef(activityWindow());
    const request = useRef(0);

    // Every request takes a ticket; only the holder of the latest one may touch state, so a slow or
    // failed earlier request can neither overwrite nor flag an error over a newer listing.
    const loadFirst = useCallback(() => {
        const ticket = ++request.current;
        windowRef.current = activityWindow();
        setStatus("loading");
        setMoreStatus("idle");
        setEntries([]);
        setCursor(null);
        api.fetchUserActivity({ username, ...windowRef.current, limit: ACTIVITY_PAGE_SIZE })
            .then((page) => {
                if (ticket !== request.current) return;
                setEntries(page.entries);
                setCursor(page.nextCursor);
                setStatus("ready");
            })
            .catch(() => { if (ticket === request.current) setStatus("error"); });
    }, [username]);

    useEffect(() => { loadFirst(); }, [loadFirst]);

    const loadMore = useCallback(() => {
        const ticket = ++request.current;
        setMoreStatus("loading");
        api.fetchUserActivity({ username, ...windowRef.current, limit: ACTIVITY_PAGE_SIZE, cursor })
            .then((page) => {
                if (ticket !== request.current) return;
                // De-duplicate by trace id as a belt-and-braces guard against any overlap between pages.
                setEntries((prev) => {
                    const seen = new Set(prev.map((e) => e.traceId));
                    return [...prev, ...page.entries.filter((e) => !seen.has(e.traceId))];
                });
                setCursor(page.nextCursor);
                setMoreStatus("idle");
            })
            .catch(() => { if (ticket === request.current) setMoreStatus("error"); });
    }, [username, cursor]);

    const days = useMemo(() => groupActivity(entries), [entries]);

    if (status === "loading") return <SpinnerCentered height="200px" />;
    if (status === "error") {
        return (
            <Box padding="4">
                <HorizontalStack gap="2" blockAlign="center">
                    <Text as="p" color="subdued">Recent activity unavailable.</Text>
                    <Button plain onClick={loadFirst}>Retry</Button>
                </HorizontalStack>
            </Box>
        );
    }
    if (entries.length === 0) {
        return <Box padding="4"><Text as="p" color="subdued">No summarised conversations in the last 7 days.</Text></Box>;
    }

    return (
        <Box padding="4">
            <VerticalStack gap="5">
                {days.map((day) => (
                    <VerticalStack gap="3" key={day.key}>
                        <Text variant="headingSm" as="h3">{day.label}</Text>
                        <Divider />
                        {day.conversations.map((c) => (
                            <Conversation key={c.head.traceId} conversation={c} canSeeText={canSeeText} onOpen={onOpenTrace} />
                        ))}
                    </VerticalStack>
                ))}
                {cursor && (
                    <HorizontalStack gap="2" blockAlign="center">
                        <Button onClick={loadMore} loading={moreStatus === "loading"}>Load more</Button>
                        {moreStatus === "error" && <Text variant="bodySm" color="critical">Could not load more. Try again.</Text>}
                    </HorizontalStack>
                )}
            </VerticalStack>
        </Box>
    );
}
