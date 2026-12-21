import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Badge, Box, Button, Card, Collapsible, HorizontalStack, Icon, Spinner, Text, VerticalStack } from "@shopify/polaris";
import { ChevronDownMinor, ChevronRightMinor } from "@shopify/polaris-icons";
import api from "../api";
import SummaryCardInfo from "../../../components/shared/SummaryCardInfo";
import Pressable from "../../dashboard/ask/components/Pressable";
import "../../dashboard/ask/askOverlay.css";
import GetPrettifyEndpoint from "../../observe/GetPrettifyEndpoint";
import AgenticUserMessage from "../../agentic/components/AgenticUserMessage";
import AgenticSearchInput from "../../agentic/components/AgenticSearchInput";
import AgenticResponseContent from "../../agentic/components/AgenticResponseContent";
import LocalStore from "../../../../main/LocalStorageStore";
import func from "@/util/func";
import {
    IDLE_POLL_MS, LIVE_POLL_MS, activityRows, apiKeyOf, chatTurns, activitySummary, apiDetail, apiOutcome, attemptResult, conversation, groupByApi,
    groupRequests, isRunning, latestTs, matchesFilter, mergeEvents, mergeMessages, mergeRuns, requestParts, requestResult, requestTally,
    responseSummary, settledRuns, shortRequest, testName, testOutcome, wasStopped, workspaceStats,
} from "./smartTestingLiveUtils";

const MONO = { fontFamily: "SFMono-Regular, Consolas, 'Liberation Mono', Menlo, monospace", fontSize: "12.5px", lineHeight: 1.55, whiteSpace: "pre-wrap", overflowWrap: "anywhere", margin: 0 };
const PROSE = { fontSize: "14px", lineHeight: 1.6, margin: 0, overflowWrap: "anywhere" };
const NEAR_BOTTOM_PX = 120;
const TONE_COLOR = { critical: "#d72c0d", success: "#008060", info: "#2c6ecb", subdued: "#6d7175", warning: "#b98900" };
const SMALL = { fontSize: "12.5px", lineHeight: 1.4, whiteSpace: "nowrap" };

// Text that arrived while watching is typed in quickly, as a chat reply would be; text already there shows at once.
function useReveal(text, animate) {
    const [shown, setShown] = useState(animate ? "" : text);
    useEffect(() => {
        if (!animate) {
            setShown(text);
            return undefined;
        }
        let length = 0;
        let frame = null;
        const step = Math.max(2, Math.ceil(text.length / 45)); // about 0.75 s, whatever the length
        const tick = () => {
            length = Math.min(text.length, length + step);
            setShown(text.slice(0, length));
            if (length < text.length) frame = requestAnimationFrame(tick);
        };
        frame = requestAnimationFrame(tick);
        return () => cancelAnimationFrame(frame);
    }, [text, animate]);
    return shown;
}

function Prose({ text, animate, subdued, small }) {
    const shown = useReveal(text || "", animate);
    return <Text as="p" color={subdued ? "subdued" : undefined}><span style={small ? { ...PROSE, fontSize: "13px" } : PROSE}>{shown}</span></Text>;
}

function Working({ label }) {
    return (
        <HorizontalStack gap="2" blockAlign="center">
            <Spinner size="small" />
            <Text color="subdued">{label}</Text>
        </HorizontalStack>
    );
}

// A small coloured dot and label: the answer to one request.
function Status({ tone, label }) {
    const color = TONE_COLOR[tone] || TONE_COLOR.subdued;
    return (
        <span style={{ ...SMALL, display: "inline-flex", alignItems: "center", gap: 6, color, fontWeight: 500 }}>
            <span style={{ width: 7, height: 7, borderRadius: "50%", background: color, flexShrink: 0 }} />
            {label}
        </span>
    );
}

function Mono({ children, subdued }) {
    return (
        <Box padding="2" paddingInlineStart="3" paddingInlineEnd="3" borderRadius="2" background="bg-subdued">
            <p style={{ ...MONO, color: subdued ? "#6d7175" : undefined }}>{children}</p>
        </Box>
    );
}

const BADGE_STATUS = { critical: "critical", success: "success", warning: "attention", info: "info" };

// A test's or an API's outcome, as the badges elsewhere in Akto: a spinner while it is being tested.
function Outcome({ outcome }) {
    if (outcome.running) {
        return (
            <HorizontalStack gap="1" blockAlign="center" wrap={false}>
                <Spinner size="small" accessibilityLabel="Testing" />
                <Badge status="info">{outcome.label}</Badge>
            </HorizontalStack>
        );
    }
    return <Badge status={BADGE_STATUS[outcome.tone]}>{outcome.label}</Badge>;
}

// The request an attempt sent and the answer, with the raw answer on demand.
function Exchange({ attempt }) {
    const [raw, setRaw] = useState(false);
    const { status, message } = responseSummary(attempt.response);
    return (
        <VerticalStack gap="2">
            {attempt.request ? <Mono>{shortRequest(attempt.request)}</Mono> : null}
            {attempt.response ? (
                <HorizontalStack gap="3" blockAlign="center">
                    <Text as="span" color="subdued">
                        {status ? <Text as="span" fontWeight="semibold" color="text">{`HTTP ${status}`}</Text> : null}
                        {status && message ? `  ${message}` : (message || (status ? "" : attempt.response.slice(0, 200)))}
                    </Text>
                    <Button plain size="slim" onClick={() => setRaw(!raw)}>{raw ? "Hide response" : "Show response"}</Button>
                </HorizontalStack>
            ) : null}
            {raw ? <Mono subdued>{attempt.response}</Mono> : null}
        </VerticalStack>
    );
}

// What a test found: what it tried, why it is a vulnerability, and the request that shows it.
function Finding({ attempt }) {
    return (
        <Box padding="4" borderRadius="2" background="bg-critical-subdued" borderWidth="1" borderColor="border-critical-subdued">
            <VerticalStack gap="3">
                <Text as="h4" variant="headingSm">Finding</Text>
                {attempt.verdictText ? <Text as="p"><span style={PROSE}>{attempt.verdictText}</span></Text> : null}
                {attempt.plan ? <Text as="p" color="subdued"><span style={{ ...PROSE, fontSize: "13px" }}>{`Tried: ${attempt.plan}`}</span></Text> : null}
                <Exchange attempt={attempt} />
            </VerticalStack>
        </Box>
    );
}

// One line of a test's activity: a request and its answer, a check, a note, or an attempt (open it for details).
function ActivityRow({ row, animate, latest }) {
    const [open, setOpen] = useState(false);
    const line = { display: "flex", alignItems: "baseline", gap: 10, minWidth: 0, padding: "6px 0" };
    if (row.type === "requests") {
        const shown = open || latest;
        return (
            <div style={{ padding: "6px 0" }}>
                <div role="button" tabIndex={0} aria-expanded={shown} onClick={() => setOpen(!shown)}
                    onKeyDown={(e) => (e.key === "Enter" || e.key === " ") && setOpen(!shown)}
                    style={{ ...line, padding: 0, cursor: "pointer" }}>
                    <span style={{ ...SMALL, color: "#202223", fontWeight: 500 }}>{`Sent ${row.rows.length} requests`}</span>
                    <span style={{ ...SMALL, flex: 1, minWidth: 0, color: TONE_COLOR.subdued, overflow: "hidden", textOverflow: "ellipsis" }}>{requestTally(row.rows)}</span>
                    <Icon source={shown ? ChevronDownMinor : ChevronRightMinor} color="subdued" />
                </div>
                <Collapsible open={shown} id={`requests-${row.key}`}>
                    <Box paddingInlineStart="3">
                        {(latest && !open ? row.rows.slice(-5) : row.rows).map((request) => <ActivityRow key={request.key} row={request} />)}
                    </Box>
                </Collapsible>
            </div>
        );
    }
    if (row.type === "request") {
        const result = requestResult(row.text);
        const { request, why } = requestParts(row.text);
        const toggle = row.detail ? { role: "button", tabIndex: 0, "aria-expanded": open, onClick: () => setOpen(!open),
            onKeyDown: (e) => (e.key === "Enter" || e.key === " ") && setOpen(!open) } : {};
        return (
            <div>
                <div style={{ ...line, cursor: row.detail ? "pointer" : "default" }} title={row.text} {...toggle}>
                    <span style={{ ...MONO, flexShrink: 1, minWidth: 0, whiteSpace: "nowrap", overflow: "hidden", textOverflow: "ellipsis" }}>{request}</span>
                    <span style={{ ...SMALL, flex: 1, minWidth: 0, color: TONE_COLOR.subdued, overflow: "hidden", textOverflow: "ellipsis" }}>{why}</span>
                    <Status tone={result.tone} label={result.label} />
                    {row.detail ? <Icon source={open ? ChevronDownMinor : ChevronRightMinor} color="subdued" /> : null}
                </div>
                {row.detail ? (
                    <Collapsible open={open} id={`request-${row.key}`}>
                        <div style={{ maxHeight: 420, overflowY: "auto", paddingBottom: 6 }}>
                            <Mono>{row.detail}</Mono>
                        </div>
                    </Collapsible>
                ) : null}
            </div>
        );
    }
    if (row.type === "check") {
        return (
            <div style={line}>
                <span style={{ ...SMALL, flex: 1, minWidth: 0, whiteSpace: "normal", color: "#202223" }}>{`Checked ${row.text}`}</span>
                <Status tone={row.passed ? "critical" : "subdued"} label={row.passed ? "Confirmed" : "Not confirmed"} />
            </div>
        );
    }
    if (row.type === "attempt") {
        const result = attemptResult(row.attempt);
        return (
            <div style={{ padding: "6px 0" }}>
                <div role="button" tabIndex={0} onClick={() => setOpen(!open)} onKeyDown={(e) => (e.key === "Enter" || e.key === " ") && setOpen(!open)}
                    style={{ ...line, padding: 0, cursor: "pointer" }}>
                    <span style={{ ...SMALL, flex: 1, minWidth: 0, color: "#202223", overflow: "hidden", textOverflow: "ellipsis" }}>
                        {row.attempt.plan || "Planning the next request…"}
                    </span>
                    <Status tone={result.tone} label={result.label} />
                </div>
                <Collapsible open={open} id={`attempt-${row.key}`}>
                    <Box paddingBlockStart="2">
                        <VerticalStack gap="2">
                            <Exchange attempt={row.attempt} />
                            {[...row.attempt.checks, row.attempt.verdictText].filter(Boolean).map((text, index) => (
                                <Text key={index} as="p" color="subdued"><span style={{ ...PROSE, fontSize: "13px" }}>{text}</span></Text>
                            ))}
                        </VerticalStack>
                    </Box>
                </Collapsible>
            </div>
        );
    }
    return (
        <div style={{ padding: "6px 0" }}>
            <Prose text={row.text} animate={animate} subdued small />
        </div>
    );
}

// A test's activity, newest last: closed once the test is over and found something, so its finding stands out. Its
// steps are fetched when its API is opened, newest first; earlier ones on request.
function Activity({ item, isNew, running, steps }) {
    const rows = activityRows(item.blocks);
    const found = item.vulnerable > 0;
    const [open, setOpen] = useState(running || !found);
    useEffect(() => { if (running) setOpen(true); }, [running]);
    if (!steps.loaded) return <Working label="Loading steps…" />;
    if (!rows.length) return running ? <Working label="Starting…" /> : null;
    const shown = groupRequests(rows);
    return (
        <VerticalStack gap="1">
            <Box>
                <Button plain monochrome removeUnderline size="slim" icon={open ? ChevronDownMinor : ChevronRightMinor} onClick={() => setOpen(!open)}>
                    {`Activity: ${activitySummary(rows)}`}
                </Button>
            </Box>
            <Collapsible open={open} id={`activity-${item.key}`}>
                <Box paddingInlineStart="5">
                    <div style={{ borderLeft: "1px solid #e1e3e5", paddingLeft: 14 }}>
                        {steps.hasEarlier ? (
                            <Box paddingBlockEnd="1">
                                {steps.loadingEarlier ? <Working label="Loading earlier steps…" />
                                    : <Button plain size="slim" onClick={steps.loadEarlier}>Show earlier steps</Button>}
                            </Box>
                        ) : null}
                        {shown.map((row, index) => (
                            <ActivityRow key={row.key} row={row} animate={isNew(row.key)} latest={running && index === shown.length - 1} />
                        ))}
                        {running ? <Box paddingBlockStart="1"><Working label="Working…" /></Box> : null}
                    </div>
                </Box>
            </Collapsible>
        </VerticalStack>
    );
}

// One test of the API picked: its name, outcome and one-line result; open it for its finding and activity.
function TestSection({ item, subCategoryMap, open, onToggle, isNew, steps }) {
    const running = isRunning(item.run);
    const findings = item.blocks.filter((block) => block.type === "attempt" && block.verdict === "vulnerable");
    const detail = item.run.status === "SKIPPED" ? item.skipReason
        : item.finding || (running ? "" : `${item.requests} request${item.requests === 1 ? "" : "s"}`);
    return (
        <Box borderRadius="2" borderWidth="1" borderColor="border-subdued" background="bg">
            <Pressable onClick={onToggle} accessibilityLabel={`${open ? "Hide" : "Show"} ${testName(item.run.testSubType, subCategoryMap)}`}
                padding="4" hoverBackground="bg-subdued" borderRadius="2">
                <div style={{ display: "flex", alignItems: "flex-start", gap: 10, minWidth: 0 }}>
                    <Box paddingBlockStart="05"><Icon source={open ? ChevronDownMinor : ChevronRightMinor} color="subdued" /></Box>
                    <div style={{ flex: 1, minWidth: 0 }}>
                        <Text fontWeight="semibold" truncate>{testName(item.run.testSubType, subCategoryMap)}</Text>
                        {detail && !(open && findings.length) ? <Text variant="bodySm" color="subdued" truncate>{detail}</Text> : null}
                    </div>
                    <div style={{ flexShrink: 0 }}><Outcome outcome={testOutcome(item)} /></div>
                </div>
            </Pressable>
            <Collapsible open={open} id={`test-${item.key}`}>
                <Box padding="4" paddingBlockStart="0">
                    <VerticalStack gap="3">
                        {findings.map((attempt) => <Finding key={attempt.key} attempt={attempt} />)}
                        <Activity item={item} isNew={isNew} running={running} steps={steps} />
                    </VerticalStack>
                </Box>
            </Collapsible>
        </Box>
    );
}

// One API in the list: the method and the path (cut to fit; whole on hover), how many tests, and its outcome.
function ApiLine({ group }) {
    const path = shortRequest(group.url || "");
    return (
        <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0 }} title={`${group.method} ${path}`}>
            <div style={{ flex: 1, minWidth: 0 }}>
                <div style={{ display: "flex", gap: 6, minWidth: 0, fontSize: "13px", lineHeight: 1.45 }}>
                    <span style={{ fontWeight: 600, flexShrink: 0 }}>{group.method}</span>
                    <span style={{ minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap", direction: "rtl", textAlign: "left" }}>
                        {`\u200e${path}`}
                    </span>
                </div>
                <Text variant="bodySm" color="subdued">{apiDetail(group)}</Text>
            </div>
            <div style={{ flexShrink: 0 }}><Outcome outcome={apiOutcome(group)} /></div>
        </div>
    );
}

function ListRow({ selected, onSelect, label, children }) {
    return (
        <Pressable onClick={onSelect} accessibilityLabel={label}
            background={selected ? "bg-subdued-active" : "bg"} hoverBackground={selected ? "bg-subdued-active" : "bg-subdued"}
            borderBlockEndWidth="1" borderColor="border-subdued" padding="3" paddingInlineStart="4">
            {children}
        </Pressable>
    );
}

const WAIT_FOR_REPLY_SECS = 90;

// The conversation with smart testing: each message and its reply, or that it is being read.
function ChatThread({ turns, showApi, ended }) {
    const now = Math.floor(Date.now() / 1000);
    return (
        <VerticalStack gap="4">
            {turns.map((turn) => (turn.stop ? (
                <Text key={turn.key} color="subdued" alignment="center" variant="bodySm">You stopped this test run</Text>
            ) : (
                <VerticalStack key={turn.key} gap="2">
                    <AgenticUserMessage content={turn.text} />
                    {showApi && turn.api ? (
                        <HorizontalStack align="end"><Text variant="bodySm" color="subdued">{`About ${shortRequest(turn.api)}`}</Text></HorizontalStack>
                    ) : null}
                    {turn.reply ? (
                        <Box paddingInlineEnd="16">
                            <VerticalStack gap="1">
                                <Text variant="bodySm" fontWeight="semibold" color="subdued">Smart testing</Text>
                                <AgenticResponseContent content={turn.reply} />
                            </VerticalStack>
                        </Box>
                    ) : ended ? null : now - turn.ts < WAIT_FOR_REPLY_SECS ? (
                        <Working label="Reading your message…" />
                    ) : (
                        <Text color="subdued" variant="bodySm">
                            {turn.api ? "No test of this API has read it yet. A test of it that starts later will."
                                : "No test has read it yet. The next test that starts will."}
                        </Text>
                    )}
                </VerticalStack>
            )))}
        </VerticalStack>
    );
}

// The run at a glance: where it stands, what it found (each finding opens its API) and the messages sent to it.
function Overview({ runLine, ended, findings, messages, subCategoryMap, onOpen }) {
    return (
        <VerticalStack gap="5">
            <Text as="p" variant="headingMd">{runLine}</Text>
            <VerticalStack gap="2">
                <Text as="h3" variant="headingSm">Findings</Text>
                {findings.length ? (
                    <Box borderRadius="2" borderWidth="1" borderColor="border-subdued">
                        {findings.map((item) => (
                            <Pressable key={item.key} onClick={() => onOpen(item)} accessibilityLabel={`Open ${item.run.method} ${item.run.url}`}
                                padding="3" hoverBackground="bg-subdued" borderBlockEndWidth="1" borderColor="border-subdued">
                                <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0 }}>
                                    <div style={{ flex: 1, minWidth: 0 }}>
                                        <GetPrettifyEndpoint method={item.run.method} url={item.run.url} maxWidth="40vw" methodBoxWidth="auto" />
                                        <Text variant="bodySm" fontWeight="medium">{testName(item.run.testSubType, subCategoryMap)}</Text>
                                        <Text variant="bodySm" color="subdued" truncate>{item.finding}</Text>
                                    </div>
                                    <Badge status="critical">{item.vulnerable === 1 ? "Vulnerable" : `${item.vulnerable} vulnerabilities`}</Badge>
                                </div>
                            </Pressable>
                        ))}
                    </Box>
                ) : (
                    <Text color="subdued">{ended ? "Smart testing found no vulnerabilities in this run." : "None yet. Findings appear here as soon as they are proven."}</Text>
                )}
            </VerticalStack>
            {messages.length ? (
                <VerticalStack gap="3">
                    <Text as="h3" variant="headingSm">Conversation</Text>
                    <ChatThread turns={messages} showApi ended={ended} />
                </VerticalStack>
            ) : null}
        </VerticalStack>
    );
}

// Polls what the workspace shows before an API is opened: the run's tests (only those changed since the last poll,
// a page at a time until it has them all) with their numbers, the messages sent to its agents, the replies and the
// run's state. A test's steps are not fetched here (useApiSteps).
function useSmartTestingRun(summaryHexId) {
    const [runs, setRuns] = useState(() => new Map());
    const [replies, setReplies] = useState([]);
    const [messages, setMessages] = useState([]);
    const [runState, setRunState] = useState(null);
    const [totalRuns, setTotalRuns] = useState(0);
    const [loaded, setLoaded] = useState(false);
    const [complete, setComplete] = useState(false);
    const poll = useRef({ cursor: {}, timer: null, cancelled: false, running: false });
    const fetchState = useCallback(async () => {
        const state = poll.current;
        let resp = null;
        try {
            resp = await api.fetchSmartTestingRunState(summaryHexId, state.cursor);
        } catch {
            resp = null;
        }
        if (state.cancelled) return;
        let delay = state.running ? LIVE_POLL_MS : IDLE_POLL_MS;
        if (resp) {
            const fresh = resp.smartTestingRuns || [];
            const freshMessages = resp.smartTestingMessages || [];
            const freshReplies = resp.smartTestingEvents || [];
            state.cursor = {
                // while paging, after the last run returned; then from its second on (the poll overlaps a second)
                runsAfterTs: resp.runsCursorTs || state.cursor.runsAfterTs || 0,
                ...(resp.runsHasMore && resp.runsCursorId ? { runsAfterId: resp.runsCursorId } : {}),
                messagesAfterTs: latestTs(freshMessages, state.cursor.messagesAfterTs),
                repliesAfterTs: latestTs(freshReplies, state.cursor.repliesAfterTs),
            };
            setRuns((known) => {
                const next = mergeRuns(known, fresh, resp.runSummaries);
                state.running = [...next.values()].some(isRunning);
                return next;
            });
            setReplies((known) => mergeEvents(known, freshReplies));
            setMessages((known) => mergeMessages(known, freshMessages));
            setRunState(resp.summaryState || null);
            setTotalRuns(resp.totalRuns || 0);
            setLoaded(true);
            setComplete(!resp.runsHasMore);
            if (resp.runsHasMore) delay = 0; // the rest of the tests at once
        }
        state.timer = setTimeout(fetchState, delay);
    }, [summaryHexId]);
    useEffect(() => {
        const state = poll.current;
        state.cancelled = false;
        fetchState();
        return () => {
            state.cancelled = true;
            clearTimeout(state.timer);
        };
    }, [fetchState]);
    // fetch at once (after the watcher sent something), then keep polling as before
    const refresh = useCallback(() => {
        clearTimeout(poll.current.timer);
        fetchState();
    }, [fetchState]);
    return { runs, replies, messages, runState, totalRuns, loaded, complete, refresh };
}

const NO_STEPS = { loaded: false, hasEarlier: false, loadingEarlier: false, loadEarlier: () => {} };

// The steps of the tests of the API opened: fetched when it is opened (each test's newest page and its findings),
// then only what is new while a test runs or changed since; earlier pages on request. Kept when another API is
// opened, so going back is instant.
function useApiSteps(summaryHexId, tests) {
    const [events, setEvents] = useState([]);
    const [pages, setPages] = useState({}); // runKey -> { maxSeq, minSeq, hasEarlier, updatedTs, loadingEarlier }
    const seen = useRef(new Set()); // steps there when a test's steps were first fetched: shown at once, not typed in
    const known = useRef({});
    known.current = pages;
    const timer = useRef(null);
    const testKey = tests.map((item) => `${item.run.runKey}:${item.run.updatedTs || 0}:${item.run.status}`).join(",");

    const absorb = useCallback((resp, first) => {
        const fresh = resp?.smartTestingEvents || [];
        if (first) fresh.forEach((event) => seen.current.add(`${event.runKey}:${event.seq}`));
        setEvents((have) => mergeEvents(have, fresh));
        setPages((have) => {
            const next = { ...have };
            for (const page of resp?.runPages || []) {
                const mine = fresh.filter((event) => event.runKey === page.runKey).map((event) => event.seq);
                const old = next[page.runKey] || {};
                next[page.runKey] = {
                    ...old,
                    maxSeq: Math.max(old.maxSeq || 0, ...mine),
                    minSeq: Math.min(old.minSeq || Number.MAX_SAFE_INTEGER, ...mine),
                    hasEarlier: "hasEarlier" in page ? page.hasEarlier : old.hasEarlier,
                    hasNewer: Boolean(page.hasNewer),
                    loadingEarlier: false,
                };
            }
            return next;
        });
        return (resp?.runPages || []).some((page) => page.hasNewer);
    }, []);

    useEffect(() => {
        let cancelled = false;
        const tick = async () => {
            const have = known.current;
            // tests not fetched yet, still running, or changed since they were fetched
            const due = tests.filter((item) => !have[item.run.runKey] || isRunning(item.run)
                || (item.run.updatedTs || 0) > (have[item.run.runKey].updatedTs || 0) || have[item.run.runKey].hasNewer);
            if (!due.length) return;
            const keys = due.slice(0, 20).map((item) => item.run.runKey);
            const after = keys.map((key) => have[key]?.maxSeq || 0);
            let more = false;
            try {
                const resp = await api.fetchSmartTestingRunEvents(summaryHexId, keys, after);
                if (cancelled) return;
                // the first fetch of a test: what it holds is history; after that, what arrives is new
                const firstKeys = new Set(keys.filter((key) => !have[key]));
                const first = (resp?.smartTestingEvents || []).filter((event) => firstKeys.has(event.runKey));
                first.forEach((event) => seen.current.add(`${event.runKey}:${event.seq}`));
                more = absorb(resp, false);
                const stamps = new Map(due.map((item) => [item.run.runKey, item.run.updatedTs || 0]));
                setPages((pagesNow) => {
                    const next = { ...pagesNow };
                    for (const key of keys) next[key] = { ...(next[key] || { maxSeq: 0, hasEarlier: false }), updatedTs: stamps.get(key) };
                    return next;
                });
            } catch {
                // the next tick tries again
            }
            if (cancelled) return;
            const stillRunning = due.some((item) => isRunning(item.run));
            if (more || stillRunning || due.length > keys.length) timer.current = setTimeout(tick, more ? 100 : LIVE_POLL_MS);
        };
        tick();
        return () => {
            cancelled = true;
            clearTimeout(timer.current);
        };
    // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [summaryHexId, testKey, absorb]);

    const stepsOf = useCallback((runKey) => {
        const page = pages[runKey];
        if (!page) return NO_STEPS;
        return {
            loaded: true,
            hasEarlier: Boolean(page.hasEarlier),
            loadingEarlier: Boolean(page.loadingEarlier),
            loadEarlier: async () => {
                setPages((have) => ({ ...have, [runKey]: { ...have[runKey], loadingEarlier: true } }));
                try {
                    const resp = await api.fetchSmartTestingRunEvents(summaryHexId, [runKey], [0], page.minSeq);
                    absorb(resp, true);
                } catch {
                    setPages((have) => ({ ...have, [runKey]: { ...have[runKey], loadingEarlier: false } }));
                    func.setToast(true, true, "Earlier steps could not be loaded. Try again.");
                }
            },
        };
    }, [pages, summaryHexId, absorb]);
    const isNew = useCallback((key) => !seen.current.has(key), []);
    return { events, stepsOf, isNew };
}

// Whether the view has every test of the run yet, so the numbers above can be trusted.
function LoadState({ loaded, complete, have, total, live }) {
    if (!loaded) return <Working label="Loading tests…" />;
    if (!complete) return <Working label={`Loading tests: ${have.toLocaleString()} of ${total.toLocaleString()}`} />;
    if (!total) return null;
    return (
        <Text variant="bodySm" color="subdued">
            {`All ${total.toLocaleString()} test${total === 1 ? "" : "s"} loaded.${live ? " New steps appear as they happen." : ""}`}
        </Text>
    );
}

const FILTERS = [["all", "APIs"], ["running", "Testing now"], ["vulnerable", "Vulnerable"], ["skipped", "Skipped"]];
const OVERVIEW = "overview";

// A test run's smart testing: its numbers, the APIs being tested, the tests of the one picked (or the run at a
// glance), and a box to message every agent of the run while it is running.
function SmartTestingWorkspace({ summaryHexId }) {
    const { runs: runMap, replies, messages, runState, totalRuns, loaded, complete, refresh } = useSmartTestingRun(summaryHexId);
    const runs = useMemo(() => [...runMap.values()].sort((a, b) => (b.startedTs || 0) - (a.startedTs || 0)), [runMap]);
    const subCategoryMap = LocalStore.getState().subCategoryMap;
    const [filter, setFilter] = useState("all");
    const [selected, setSelected] = useState(OVERVIEW);
    const [toggled, setToggled] = useState({}); // tests opened or closed by hand
    const scroller = useRef(null);
    const nearBottom = useRef(true);

    const stopped = wasStopped(messages) || runState === "STOPPED";
    const ended = stopped || (runState !== null && !["RUNNING", "SCHEDULED"].includes(runState));
    const shownRuns = useMemo(() => settledRuns(runs, ended), [runs, ended]);
    // the opened API's tests, before their steps: which steps to fetch
    const openTests = useMemo(() => {
        const opened = shownRuns.filter((run) => apiKeyOf(run.method, run.url) === selected);
        return opened.map((run) => ({ run }));
    }, [shownRuns, selected]);
    const { events, stepsOf, isNew } = useApiSteps(summaryHexId, openTests);
    const items = useMemo(() => conversation(shownRuns, events, messages), [shownRuns, events, messages]);
    const groups = useMemo(() => groupByApi(items), [items]);
    const stats = workspaceStats(groups, items);
    const listed = useMemo(() => groups.filter((group) => matchesFilter(group, filter)), [groups, filter]);
    const current = groups.find((group) => group.key === selected) || null;
    const findings = items.filter((item) => item.type === "api" && item.vulnerable > 0);
    const turns = useMemo(() => chatTurns(items, replies, runs), [items, replies, runs]);
    const apiTurns = current ? turns.filter((turn) => turn.api === apiKeyOf(current.method, current.url)) : [];

    // follow new steps and replies, unless the watcher scrolled up to read
    useEffect(() => {
        const el = scroller.current;
        if (el && nearBottom.current) el.scrollTo({ top: el.scrollHeight, behavior: "smooth" });
    }, [items, current, turns]);
    const onScroll = () => {
        const el = scroller.current;
        if (el) nearBottom.current = el.scrollHeight - el.scrollTop - el.clientHeight < NEAR_BOTTOM_PX;
    };
    // an API being tested follows its newest steps; anything else opens at its top (its finding, or the overview)
    const select = (key) => {
        nearBottom.current = Boolean(groups.find((group) => group.key === key)?.running);
        setSelected(key);
        if (!nearBottom.current && scroller.current) scroller.current.scrollTo({ top: 0 });
    };

    const [draft, setDraft] = useState("");
    const [sending, setSending] = useState(false);
    const send = useCallback(async (value) => {
        const text = (value || "").trim();
        if (!text || sending) return;
        setSending(true);
        try {
            await api.sendSmartTestingRunMessage(summaryHexId, text, current ? { method: current.method, url: current.url } : undefined);
            setDraft("");
            nearBottom.current = true;
            refresh();
        } catch {
            func.setToast(true, true, "The message was not sent. Check that the test run is still running and send it again.");
        } finally {
            setSending(false);
        }
    }, [summaryHexId, sending, refresh, current]);

    const endedLine = stopped ? "This test run was stopped" : "This test run has finished";
    const runLine = ended ? `${endedLine}.`
        : stats.running ? `Testing ${stats.running} API${stats.running === 1 ? "" : "s"} now.`
            : stats.apis ? "Waiting for the next API to start." : "Waiting for the first API to start.";

    // a test is open while it is being tested, when it found something, or when it is the API's only test
    const isOpen = (item) => (item.key in toggled ? toggled[item.key]
        : isRunning(item.run) || item.vulnerable > 0 || (current?.tests.length === 1));

    const summaryItems = [
        ...FILTERS.map(([key, title]) => ({
            title,
            data: stats[key === "all" ? "apis" : key],
            color: key === "vulnerable" && stats.vulnerable ? "critical" : undefined,
            onClick: () => setFilter(filter === key && key !== "all" ? "all" : key),
            selected: filter === key,
        })),
        { title: "Tests", data: stats.tests },
        { title: "Requests sent", data: stats.requests },
    ];

    return (
        <VerticalStack gap="4">
            <SummaryCardInfo summaryItems={summaryItems} />
            <LoadState loaded={loaded} complete={complete} have={runs.length} total={totalRuns} live={!ended} />
            <div style={{ display: "grid", gridTemplateColumns: "minmax(260px, 340px) minmax(0, 1fr)", gap: 16,
                height: "calc(100vh - 330px)", minHeight: 520 }}>
                <Card padding="0">
                    <div style={{ height: "100%", overflowY: "auto" }}>
                        <ListRow selected={selected === OVERVIEW} onSelect={() => select(OVERVIEW)} label="Show the overview">
                            <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                                <div style={{ flex: 1, minWidth: 0 }}>
                                    <Text fontWeight="semibold">Overview</Text>
                                    <Text variant="bodySm" color="subdued">{findings.length ? `${findings.length} finding${findings.length === 1 ? "" : "s"}` : "Findings and your messages"}</Text>
                                </div>
                            </div>
                        </ListRow>
                        {listed.map((group) => (
                            <ListRow key={group.key} selected={selected === group.key} onSelect={() => select(group.key)}
                                label={`Show ${group.method} ${group.url}`}>
                                <ApiLine group={group} />
                            </ListRow>
                        ))}
                        {loaded && !listed.length ? (
                            <Box padding="4">
                                <Text color="subdued">{groups.length ? "No API matches this filter. Select APIs above to see them all."
                                    : "APIs appear here as smart testing starts on them."}</Text>
                            </Box>
                        ) : null}
                    </div>
                </Card>
                <Card padding="0">
                    <div style={{ display: "flex", flexDirection: "column", height: "100%" }}>
                        {current ? (
                            <Box padding="4" borderBlockEndWidth="1" borderColor="border-subdued">
                                <div style={{ display: "flex", alignItems: "center", gap: 12, minWidth: 0 }}>
                                    <div style={{ flex: 1, minWidth: 0 }}>
                                        <GetPrettifyEndpoint method={current.method} url={current.url} maxWidth="48vw" methodBoxWidth="auto" />
                                        <Text variant="bodySm" color="subdued">{apiDetail(current)}</Text>
                                    </div>
                                    <div style={{ flexShrink: 0 }}><Outcome outcome={apiOutcome(current)} /></div>
                                </div>
                            </Box>
                        ) : null}
                        <div ref={scroller} onScroll={onScroll} style={{ flex: 1, overflowY: "auto", padding: 16 }}>
                            {!loaded ? <Working label="Connecting…" /> : null}
                            {loaded && current ? (
                                <VerticalStack gap="3">
                                    {current.tests.map((item) => (
                                        <TestSection key={item.key} item={item} subCategoryMap={subCategoryMap} open={isOpen(item)}
                                            onToggle={() => setToggled((known) => ({ ...known, [item.key]: !isOpen(item) }))} isNew={isNew}
                                            steps={stepsOf(item.key)} />
                                    ))}
                                    {apiTurns.length ? (
                                        <Box paddingBlockStart="3">
                                            <VerticalStack gap="3">
                                                <Text as="h3" variant="headingSm">Messages about this API</Text>
                                                <ChatThread turns={apiTurns} ended={ended} />
                                            </VerticalStack>
                                        </Box>
                                    ) : null}
                                </VerticalStack>
                            ) : null}
                            {loaded && !current ? (
                                <Overview runLine={runLine} ended={ended} findings={findings} messages={turns} subCategoryMap={subCategoryMap}
                                    onOpen={(item) => select(`${item.run.method} ${item.run.url}`)} />
                            ) : null}
                        </div>
                        <Box padding="4" borderBlockStartWidth="1" borderColor="border-subdued">
                            {ended ? (
                                <Text color="subdued" alignment="center">{`${endedLine}. Messages reach the agents only while a test run is running.`}</Text>
                            ) : (
                                <AgenticSearchInput
                                    value={draft}
                                    onChange={setDraft}
                                    onSubmit={send}
                                    isStreaming={sending}
                                    disabled={!loaded}
                                    inputWidth="100%"
                                    containerStyle={{ display: "block" }}
                                    placeholder={current
                                        ? `Message the tests of ${current.method} ${shortRequest(current.url)}: an id to use, what to try, or ask how it is going…`
                                        : "Message every test of this run: an id or account to use, what to focus on, or ask what it found…"}
                                    helperText={current
                                        ? "Only this API's tests read it, including ones that start later. Pick Overview to message every test."
                                        : "Every test of this run reads it, including tests that start later."}
                                />
                            )}
                        </Box>
                    </div>
                </Card>
            </div>
        </VerticalStack>
    );
}

export default SmartTestingWorkspace;
