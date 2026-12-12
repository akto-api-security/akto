import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Box, Button, Card, Collapsible, HorizontalStack, Icon, Spinner, Text, VerticalStack } from "@shopify/polaris";
import { ChevronDownMinor, ChevronRightMinor } from "@shopify/polaris-icons";
import api from "../api";
import SummaryCardInfo from "../../../components/shared/SummaryCardInfo";
import Pressable from "../../dashboard/ask/components/Pressable";
import "../../dashboard/ask/askOverlay.css";
import GetPrettifyEndpoint from "../../observe/GetPrettifyEndpoint";
import AgenticUserMessage from "../../agentic/components/AgenticUserMessage";
import AgenticSearchInput from "../../agentic/components/AgenticSearchInput";
import LocalStore from "../../../../main/LocalStorageStore";
import func from "@/util/func";
import {
    IDLE_POLL_MS, LIVE_POLL_MS, apiDetail, apiOutcome, attemptResult, conversation, groupByApi, isRunning, matchesFilter,
    mergeEvents, nextCursor, repeatsHeader, requestParts, requestResult, responseSummary, settledRuns, shortRequest,
    testName, testOutcome, wasStopped, workspaceStats,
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

function Note({ block, animate }) {
    return (
        <HorizontalStack gap="2" blockAlign="start" wrap={false}>
            <Box minWidth="6px" paddingBlockStart="2"><div style={{ width: 6, height: 6, borderRadius: 3, background: "#8c9196" }} /></Box>
            <Box width="100%"><Prose text={block.text} animate={animate} subdued={!block.final} small={!block.final} /></Box>
        </HorizontalStack>
    );
}

function RepairBlock({ block, animate, active }) {
    const [open, setOpen] = useState(active);
    useEffect(() => { if (active) setOpen(true); }, [active]);
    return (
        <Box padding="2" paddingInlineStart="3" borderRadius="2" background="bg-subdued">
            <VerticalStack gap="2">
                <Button plain monochrome removeUnderline size="slim" textAlign="left" onClick={() => setOpen(!open)}
                    icon={open ? ChevronDownMinor : ChevronRightMinor}>
                    {`Getting the request to work · ${block.steps.length} step${block.steps.length === 1 ? "" : "s"}`}
                </Button>
                <Collapsible open={open} id={`repair-${block.key}`}>
                    <VerticalStack gap="2">
                        {block.steps.map((step, index) => (
                            <Prose key={step.key} text={step.text} subdued small animate={animate && index === block.steps.length - 1} />
                        ))}
                    </VerticalStack>
                </Collapsible>
            </VerticalStack>
        </Box>
    );
}

// The requests an agent sends, as they go out: one line each, newest last; open while the API is being tested.
function RequestsBlock({ block, active }) {
    const [open, setOpen] = useState(active);
    useEffect(() => { if (active) setOpen(true); }, [active]);
    const shown = block.steps.slice(-200);
    return (
        <Box padding="2" paddingInlineStart="3" borderRadius="2" background="bg-subdued">
            <VerticalStack gap="2">
                <Button plain monochrome removeUnderline size="slim" textAlign="left" onClick={() => setOpen(!open)}
                    icon={open ? ChevronDownMinor : ChevronRightMinor}>
                    {`Requests sent · ${block.steps.length}`}
                </Button>
                <Collapsible open={open} id={`requests-${block.key}`}>
                    <VerticalStack gap="1">
                        {block.steps.length > shown.length ? (
                            <Text color="subdued" variant="bodySm">{`${block.steps.length - shown.length} earlier requests not shown`}</Text>
                        ) : null}
                        {shown.map((step) => {
                            const result = requestResult(step.text);
                            const { request, why } = requestParts(step.text);
                            return (
                                <div key={step.key} title={step.text} style={{ display: "flex", alignItems: "baseline", gap: 10, minWidth: 0 }}>
                                    <span style={{ ...MONO, flexShrink: 1, minWidth: 0, whiteSpace: "nowrap", overflow: "hidden", textOverflow: "ellipsis" }}>
                                        {request}
                                    </span>
                                    <span style={{ ...SMALL, flex: 1, minWidth: 0, color: TONE_COLOR.subdued, overflow: "hidden", textOverflow: "ellipsis" }}>
                                        {why}
                                    </span>
                                    <Status tone={result.tone} label={result.label} />
                                </div>
                            );
                        })}
                    </VerticalStack>
                </Collapsible>
            </VerticalStack>
        </Box>
    );
}

// A small coloured dot and label: the result of an attempt, or the state of an API.
function Status({ tone, label }) {
    const color = TONE_COLOR[tone] || TONE_COLOR.subdued;
    return (
        <span style={{ ...SMALL, display: "inline-flex", alignItems: "center", gap: 6, color, fontWeight: tone === "critical" ? 600 : 500 }}>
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

// One attempt: a single line (number, what it tried, result); open it for the request, the response and the checks.
function Attempt({ attempt, animate, startOpen }) {
    const [open, setOpen] = useState(startOpen);
    const [raw, setRaw] = useState(false);
    useEffect(() => { if (startOpen) setOpen(true); }, [startOpen]);
    const result = attemptResult(attempt);
    const { status, message } = responseSummary(attempt.response);
    const vulnerable = attempt.verdict === "vulnerable";
    return (
        <div style={{ borderLeft: `2px solid ${vulnerable ? TONE_COLOR.critical : "#e1e3e5"}`, paddingLeft: 12 }}>
            <div role="button" tabIndex={0} onClick={() => setOpen(!open)} onKeyDown={(e) => (e.key === "Enter" || e.key === " ") && setOpen(!open)}
                style={{ cursor: "pointer", display: "flex", alignItems: "baseline", gap: 10, minWidth: 0 }}>
                <span style={{ ...SMALL, color: TONE_COLOR.subdued, fontWeight: 600 }}>{`#${attempt.number}`}</span>
                <span style={{ ...PROSE, flex: 1, minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: open ? "normal" : "nowrap" }}>
                    {open ? null : attempt.plan || "Planning the next request…"}
                </span>
                <Status tone={result.tone} label={result.label} />
            </div>
            <Collapsible open={open} id={`attempt-${attempt.key}`}>
                <Box paddingBlockStart="2">
                    <VerticalStack gap="2">
                        {attempt.plan ? <Prose text={attempt.plan} animate={animate} /> : null}
                        {attempt.request ? <Mono>{shortRequest(attempt.request)}</Mono> : null}
                        {attempt.response ? (
                            <VerticalStack gap="1">
                                <Text as="p">
                                    <span style={{ ...PROSE, color: TONE_COLOR.subdued }}>
                                        {status ? <b style={{ color: "#202223" }}>{`HTTP ${status}`}</b> : null}
                                        {status && message ? " · " : null}
                                        {message || (status ? "" : attempt.response.slice(0, 200))}
                                    </span>
                                </Text>
                                <Box><Button plain size="slim" onClick={() => setRaw(!raw)}>{raw ? "Hide raw response" : "Raw response"}</Button></Box>
                                {raw ? <Mono subdued>{attempt.response}</Mono> : null}
                            </VerticalStack>
                        ) : null}
                        {attempt.checks.map((check, index) => <Prose key={index} text={check} subdued />)}
                        {attempt.verdictText ? (
                            <Text as="p"><span style={{ ...PROSE, color: vulnerable ? TONE_COLOR.critical : TONE_COLOR.subdued }}>{attempt.verdictText}</span></Text>
                        ) : null}
                    </VerticalStack>
                </Box>
            </Collapsible>
        </div>
    );
}

// One API's steps: what its agent did, the requests it sent, its attempts and their results.
function ApiBlocks({ item, isNew }) {
    const running = isRunning(item.run);
    const blocks = item.blocks.filter((block) => !repeatsHeader(block));
    const last = blocks[blocks.length - 1];
    const lastAttempt = [...blocks].reverse().find((block) => block.type === "attempt");
    const lastRequests = [...blocks].reverse().find((block) => block.type === "requests");
    return (
        <VerticalStack gap="3">
            {blocks.map((block) => {
                const animate = isNew(block.key);
                if (block.type === "attempt") {
                    const startOpen = block.verdict === "vulnerable" || (running && block === lastAttempt);
                    return <Attempt key={block.key} attempt={block} animate={animate} startOpen={startOpen} />;
                }
                if (block.type === "repair") return <RepairBlock key={block.key} block={block} animate={animate} active={running && block === last} />;
                if (block.type === "requests") return <RequestsBlock key={block.key} block={block} active={running && block === lastRequests} />;
                if (block.type === "read") return <Note key={block.key} block={{ text: "Read your message" }} animate={false} />;
                return <Note key={block.key} block={block} animate={animate} />;
            })}
            {running ? <Working label={blocks.length ? "Working…" : "Starting…"} /> : null}
        </VerticalStack>
    );
}

// A test's or an API's outcome: a spinner while it is being tested, a coloured label once it is not.
function Outcome({ outcome }) {
    if (outcome.running) {
        return (
            <span style={{ ...SMALL, display: "inline-flex", alignItems: "center", gap: 6, color: TONE_COLOR.info }}>
                <Spinner size="small" accessibilityLabel="Testing" />
                {outcome.label}
            </span>
        );
    }
    return <Status tone={outcome.tone} label={outcome.label} />;
}

// One test of the API picked: its name and outcome; open it for what its agents did.
function TestSection({ item, subCategoryMap, open, onToggle, isNew }) {
    const attempts = item.attempts ? `${item.attempts} attempt${item.attempts === 1 ? "" : "s"}` : "";
    const detail = item.run.status === "SKIPPED" ? item.skipReason : attempts;
    return (
        <Box borderRadius="3" borderWidth="1" borderColor="border-subdued" background="bg">
            <Pressable onClick={onToggle} accessibilityLabel={`${open ? "Hide" : "Show"} ${testName(item.run.testSubType, subCategoryMap)}`}
                padding="3" paddingInlineEnd="4" hoverBackground="bg-subdued" borderRadius="3">
                <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0 }}>
                    <Box><Icon source={open ? ChevronDownMinor : ChevronRightMinor} color="subdued" /></Box>
                    <div style={{ flex: 1, minWidth: 0 }}>
                        <Text fontWeight="semibold" truncate>{testName(item.run.testSubType, subCategoryMap)}</Text>
                        {detail ? <Text variant="bodySm" color="subdued">{detail}</Text> : null}
                    </div>
                    <div style={{ flexShrink: 0 }}><Outcome outcome={testOutcome(item)} /></div>
                </div>
            </Pressable>
            <Collapsible open={open} id={`test-${item.key}`}>
                <Box padding="4" paddingBlockStart="1"><ApiBlocks item={item} isNew={isNew} /></Box>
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
                                        <Text variant="bodySm" color="subdued" truncate>{testName(item.run.testSubType, subCategoryMap)}</Text>
                                    </div>
                                    <Status tone="critical" label={item.vulnerable === 1 ? "Vulnerable" : `${item.vulnerable} vulnerabilities`} />
                                </div>
                            </Pressable>
                        ))}
                    </Box>
                ) : (
                    <Text color="subdued">{ended ? "Smart testing found no vulnerabilities in this run." : "None yet. Findings appear here as soon as they are proven."}</Text>
                )}
            </VerticalStack>
            {messages.length ? (
                <VerticalStack gap="2">
                    <Text as="h3" variant="headingSm">Your messages to the agents</Text>
                    {messages.map((item) => <AgenticUserMessage key={item.key} content={item.text} />)}
                </VerticalStack>
            ) : null}
        </VerticalStack>
    );
}

// Polls the run's smart testing: every API's steps, the messages sent to its agents and the run's state.
function useSmartTestingRun(summaryHexId) {
    const [runs, setRuns] = useState([]);
    const [events, setEvents] = useState([]);
    const [messages, setMessages] = useState([]);
    const [runState, setRunState] = useState(null);
    const [loaded, setLoaded] = useState(false);
    const poll = useRef({ cursor: 0, timer: null, cancelled: false });
    const fetchLive = useCallback(async () => {
        const state = poll.current;
        let resp = null;
        try {
            resp = await api.fetchSmartTestingLive(summaryHexId, state.cursor);
        } catch {
            resp = null;
        }
        if (state.cancelled) return;
        if (resp) {
            const fresh = resp.smartTestingEvents || [];
            state.cursor = nextCursor(fresh, state.cursor);
            setRuns(resp.smartTestingRuns || []);
            setEvents((known) => mergeEvents(known, fresh));
            setMessages(resp.smartTestingMessages || []);
            setRunState(resp.summaryState || null);
            setLoaded(true);
        }
        const anyRunning = (resp?.smartTestingRuns || []).some(isRunning);
        state.timer = setTimeout(fetchLive, anyRunning ? LIVE_POLL_MS : IDLE_POLL_MS);
    }, [summaryHexId]);
    useEffect(() => {
        const state = poll.current;
        state.cancelled = false;
        fetchLive();
        return () => {
            state.cancelled = true;
            clearTimeout(state.timer);
        };
    }, [fetchLive]);
    // fetch at once (after the watcher sent something), then keep polling as before
    const refresh = useCallback(() => {
        clearTimeout(poll.current.timer);
        fetchLive();
    }, [fetchLive]);
    return { runs, events, messages, runState, loaded, refresh };
}

const FILTERS = [["all", "APIs"], ["running", "Testing now"], ["vulnerable", "Vulnerable"], ["skipped", "Skipped"]];
const OVERVIEW = "overview";

// A test run's smart testing: its numbers, the APIs being tested, the tests of the one picked (or the run at a
// glance), and a box to message every agent of the run while it is running.
function SmartTestingWorkspace({ summaryHexId }) {
    const { runs, events, messages, runState, loaded, refresh } = useSmartTestingRun(summaryHexId);
    const subCategoryMap = LocalStore.getState().subCategoryMap;
    const [filter, setFilter] = useState("all");
    const [selected, setSelected] = useState(OVERVIEW);
    const [toggled, setToggled] = useState({}); // tests opened or closed by hand
    const firstKeys = useRef(null); // steps already there when the view opened: shown at once, not typed in
    const scroller = useRef(null);
    const nearBottom = useRef(true);

    const stopped = wasStopped(messages) || runState === "STOPPED";
    const ended = stopped || (runState !== null && !["RUNNING", "SCHEDULED"].includes(runState));
    const items = useMemo(() => conversation(settledRuns(runs, ended), events, messages), [runs, events, messages, ended]);
    const groups = useMemo(() => groupByApi(items), [items]);
    const stats = workspaceStats(groups, items);
    const listed = useMemo(() => groups.filter((group) => matchesFilter(group, filter)), [groups, filter]);
    const current = groups.find((group) => group.key === selected) || null;
    const findings = items.filter((item) => item.type === "api" && item.vulnerable > 0);
    const sent = items.filter((item) => item.type === "user");

    useEffect(() => {
        if (loaded && firstKeys.current === null) {
            firstKeys.current = new Set(items.flatMap((item) => (item.type === "api" ? item.blocks.map((b) => b.key) : [item.key])));
        }
    }, [loaded, items]);
    const isNew = (key) => firstKeys.current !== null && !firstKeys.current.has(key);

    // follow new steps of the API picked, unless the watcher scrolled up to read
    useEffect(() => {
        const el = scroller.current;
        if (el && current && nearBottom.current) el.scrollTo({ top: el.scrollHeight, behavior: "smooth" });
    }, [items, current]);
    const onScroll = () => {
        const el = scroller.current;
        if (el) nearBottom.current = el.scrollHeight - el.scrollTop - el.clientHeight < NEAR_BOTTOM_PX;
    };
    const select = (key) => {
        nearBottom.current = key !== OVERVIEW;
        setSelected(key);
        if (key === OVERVIEW && scroller.current) scroller.current.scrollTo({ top: 0 });
    };

    const [draft, setDraft] = useState("");
    const [sending, setSending] = useState(false);
    const send = useCallback(async (value) => {
        const text = (value || "").trim();
        if (!text || sending) return;
        setSending(true);
        try {
            await api.sendSmartTestingRunMessage(summaryHexId, text);
            setDraft("");
            setSelected(OVERVIEW);
            refresh();
        } catch {
            func.setToast(true, true, "The message was not sent. Check that the test run is still running and send it again.");
        } finally {
            setSending(false);
        }
    }, [summaryHexId, sending, refresh]);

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
                                            onToggle={() => setToggled((known) => ({ ...known, [item.key]: !isOpen(item) }))} isNew={isNew} />
                                    ))}
                                </VerticalStack>
                            ) : null}
                            {loaded && !current ? (
                                <Overview runLine={runLine} ended={ended} findings={findings} messages={sent} subCategoryMap={subCategoryMap}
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
                                    placeholder="Message the agents: an id or account to use, what to focus on, what to avoid…"
                                    helperText="Every agent of this run reads it, including agents of APIs that start later."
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
