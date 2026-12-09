import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Badge, Box, Button, Divider, HorizontalGrid, HorizontalStack, Icon, Text, Tooltip, VerticalStack } from "@shopify/polaris";
import { LockMinor } from "@shopify/polaris-icons";
import func from "@/util/func";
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

// Timeline columns: time | rail | card. Same shape as components/shared/ProfileTimeline: grid cells
// stretch to the row's height, so the rail's border runs from under the dot to the next node.
const TIMELINE_COLUMNS = "72px 12px minmax(0, 1fr)";
const NODE_COLOR = "#8C9196";
const NODE_COLOR_GUARDRAIL = func.getHexColorForSeverity("CRITICAL");

function AppAndTopics({ entry }) {
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap>
            <AssetIcon type="Application" assetTagValue={entry.serviceId} size={16} />
            <Text variant="bodySm" color="subdued">{entry.serviceId}</Text>
            <Topics topics={entry.topics} />
        </HorizontalStack>
    );
}

// Earlier turns of a folded conversation, listed inside its card under the head turn.
function EarlierTurn({ entry, canSeeText, onOpen }) {
    return (
        <VerticalStack gap="2">
            <Divider />
            <HorizontalStack gap="3" blockAlign="start" wrap={false}>
                <Box minWidth="64px"><Text variant="bodySm" color="subdued">{timeOf(entry.latestTs)}</Text></Box>
                <Box width="100%">
                    <VerticalStack gap="1">
                        <GuardrailTag guardrail={conversationGuardrail({ head: entry, earlier: [] })} />
                        <Button plain monochrome removeUnderline textAlign="left" onClick={() => onOpen(entry)}>
                            <EntryText entry={entry} canSeeText={canSeeText} />
                        </Button>
                    </VerticalStack>
                </Box>
            </HorizontalStack>
        </VerticalStack>
    );
}

// One conversation = one node on the day's timeline. The head (newest) turn is the card; earlier
// turns of the same session fold behind "+N more turns" and open inside the same card.
function Conversation({ conversation, canSeeText, onOpen, isLast }) {
    const [expanded, setExpanded] = useState(false);
    const { head, earlier } = conversation;
    // The head stands for the whole conversation, so a hit on a hidden earlier turn still shows on the node.
    const guardrail = conversationGuardrail(expanded ? { head, earlier: [] } : conversation);
    const nodeColor = conversationGuardrail(conversation).violated ? NODE_COLOR_GUARDRAIL : NODE_COLOR;
    return (
        <HorizontalGrid columns={TIMELINE_COLUMNS} gap="3">
            <Text variant="bodySm" color="subdued" alignment="end">{timeOf(head.latestTs)}</Text>
            <Box position="relative">
                <Box paddingBlockStart="1">
                    <Box className="agentic-dot" style={{ "--dot-color": nodeColor }} />
                </Box>
                {!isLast && (
                    <Box position="absolute" insetBlockStart="4" insetBlockEnd="0" width="4px" borderInlineEndWidth="1" borderColor="border-subdued" />
                )}
            </Box>
            <Box paddingBlockEnd="4">
                <Box background="bg-surface" borderWidth="1" borderColor="border-subdued" borderRadius="2" padding="3">
                    <VerticalStack gap="2">
                        <GuardrailTag guardrail={guardrail} />
                        <Button plain monochrome removeUnderline textAlign="left" onClick={() => onOpen(head)}>
                            <EntryText entry={head} canSeeText={canSeeText} />
                        </Button>
                        <AppAndTopics entry={head} />
                        {earlier.length > 0 && (
                            <>
                                <Divider />
                                <Button plain onClick={() => setExpanded((v) => !v)}>
                                    {expanded ? "Show fewer turns" : `+${earlier.length} more turn${earlier.length === 1 ? "" : "s"}`}
                                </Button>
                                {expanded && earlier.map((entry) => (
                                    <EarlierTurn key={entry.traceId} entry={entry} canSeeText={canSeeText} onOpen={onOpen} />
                                ))}
                            </>
                        )}
                    </VerticalStack>
                </Box>
            </Box>
        </HorizontalGrid>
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
                        <HorizontalStack gap="2" blockAlign="center">
                            <Text variant="headingSm" as="h3">{day.label}</Text>
                            <Text variant="bodySm" color="subdued">
                                {day.conversations.length} conversation{day.conversations.length === 1 ? "" : "s"}
                            </Text>
                        </HorizontalStack>
                        <Divider />
                        <VerticalStack gap="0">
                            {day.conversations.map((c, i) => (
                                <Conversation key={c.head.traceId} conversation={c} canSeeText={canSeeText} onOpen={onOpenTrace}
                                    isLast={i === day.conversations.length - 1} />
                            ))}
                        </VerticalStack>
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
