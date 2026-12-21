// Turns a test run's smart-testing steps (every API's agent) into one conversation. Pure: no React, no requests.

export const LIVE_POLL_MS = 1000; // while an agent is working
export const IDLE_POLL_MS = 4000; // when none is: new APIs of the run may still start

// An API whose agent sent nothing for this long is not shown as running (its "finished" call may have been lost).
const STALE_RUN_SECS = 30 * 60;

export function isRunning(run, nowSecs = Math.floor(Date.now() / 1000)) {
    if (run?.status !== 'RUNNING') return false;
    const lastSeen = run.updatedTs || run.startedTs || 0;
    return nowSecs - lastSeen < STALE_RUN_SECS;
}

export function testName(testSubType, subCategoryMap) {
    return subCategoryMap?.[testSubType]?.testName || testSubType || '';
}

const eventKey = (event) => `${event.runKey}:${event.seq}`;

/** Known events plus fresh ones, without duplicates (polls overlap by a second on purpose). */
export function mergeEvents(known, fresh) {
    if (!fresh?.length) return known;
    const seen = new Set(known.map(eventKey));
    const added = fresh.filter((event) => !seen.has(eventKey(event)));
    return added.length ? [...known, ...added] : known;
}

/**
 * Runs known so far, updated with the ones a poll returned and their numbers (requests sent, attempts, attempts
 * proven vulnerable, the first finding). Keyed by run key, so a run returned again replaces itself.
 */
export function mergeRuns(known, fresh, summaries) {
    if (!fresh?.length) return known;
    const numbers = new Map((summaries || []).map((summary) => [summary.runKey, summary]));
    const next = new Map(known);
    for (const run of fresh) {
        const summary = numbers.get(run.runKey);
        next.set(run.runKey, summary ? { ...run, requests: summary.requests, attempts: summary.attempts,
            vulnerable: summary.vulnerable, finding: summary.finding || '' } : { ...(known.get(run.runKey) || {}), ...run });
    }
    return next;
}

const messageKey = (message) => `${message.kind || 'MESSAGE'}:${message.timestamp}:${message.text}`;

/** Known messages plus fresh ones, oldest first, without duplicates (polls overlap by a second). */
export function mergeMessages(known, fresh) {
    if (!fresh?.length) return known;
    const seen = new Set(known.map(messageKey));
    const added = fresh.filter((message) => !seen.has(messageKey(message)));
    return added.length ? [...known, ...added].sort((a, b) => (a.timestamp || 0) - (b.timestamp || 0)) : known;
}

/** The newest second among items (the backend returns what is at or after it). */
export function latestTs(items, previous, field = 'timestamp') {
    return (items || []).reduce((latest, item) => Math.max(latest, item[field] || 0), previous || 0);
}

/** Where the next poll starts: the newest event's second (the backend returns events at or after it). */
export function nextCursor(events, previous) {
    return events.reduce((latest, event) => Math.max(latest, event.timestamp || 0), previous || 0);
}

const verdictOf = (text) => {
    if (/^Vulnerable:/.test(text)) return 'vulnerable';
    if (/^Not vulnerable:/.test(text)) return 'safe';
    // proved, but not filed by the final checks (e.g. the same flaw was already reported on another API)
    if (/^Not reported:/.test(text)) return 'not_reported';
    return null;
};

/**
 * One API's steps as blocks: notes (what the agent is doing), a repair (getting the captured request to work) and
 * attempts (plan → request → response → checks → verdict), in the order they happened.
 */
export function blocksOf(events) {
    const blocks = [];
    const attempts = new Map();
    let repair = null;
    let requests = null; // requests sent in a row, as they happen: one block that grows
    for (const event of events) {
        const phase = (event.phase || '').toLowerCase();
        const text = event.content || '';
        const key = eventKey(event);
        if (phase === 'action' && !(event.attempt > 0)) {
            if (!requests) {
                requests = { type: 'requests', key, steps: [] };
                blocks.push(requests);
            }
            requests.steps.push({ key, ...splitRequestStep(text) });
            continue;
        }
        requests = null;
        if (phase === 'reply') continue; // a reply to the watcher: shown in the conversation
        if (phase === 'plan' && !(event.attempt > 0) && !/^Started a helper agent/.test(text)) continue;
        if (phase === 'status' && /^(Finished|Skipped):/.test(text)) continue; // shown as the test's outcome
        if (phase === 'repair') {
            if (!repair) {
                repair = { type: 'repair', key, steps: [] };
                blocks.push(repair);
            }
            repair.steps.push({ key, text });
        } else if (['plan', 'action', 'observation', 'validation'].includes(phase) && event.attempt > 0) {
            let attempt = attempts.get(event.attempt);
            if (!attempt) {
                attempt = { type: 'attempt', key, number: event.attempt, plan: '', request: '', response: '', checks: [], verdict: null, verdictText: '' };
                attempts.set(event.attempt, attempt);
                blocks.push(attempt);
            }
            if (phase === 'plan') attempt.plan = text;
            else if (phase === 'action') attempt.request = text;
            else if (phase === 'observation') attempt.response = text;
            else if (verdictOf(text)) {
                attempt.verdict = verdictOf(text);
                attempt.verdictText = text.replace(/^(Not vulnerable|Vulnerable|Not reported):\s*/, '');
            } else attempt.checks.push(text);
        } else if (phase === 'user') {
            blocks.push({ type: 'read', key, text });
        } else {
            blocks.push({ type: 'note', key, text, final: phase === 'status' && /^(Finished|Skipped):/.test(text) });
        }
    }
    return blocks;
}

/**
 * A request step: its summary line ("POST /api/orders → HTTP 403 (probe)") and, after a blank line, the request as
 * sent and the answer in full (credentials masked). Older steps have the line only.
 */
export function splitRequestStep(text) {
    const value = text || '';
    const at = value.indexOf('\n\n');
    return at === -1 ? { text: value, detail: '' } : { text: value.slice(0, at), detail: value.slice(at + 2) };
}

/** Whether an attempt was stopped by a safety rule before it was sent. */
export function wasRefused(attempt) {
    return /refused:/.test(attempt.response);
}

/**
 * The whole run as a conversation: one section per API (in the order they started) and the watcher's messages,
 * each placed at the moment it was sent.
 */
export function conversation(runs, events, messages) {
    const byRun = new Map();
    for (const event of events) {
        if (!byRun.has(event.runKey)) byRun.set(event.runKey, []);
        byRun.get(event.runKey).push(event);
    }
    const items = (runs || []).map((run) => {
        const ordered = (byRun.get(run.runKey) || []).slice().sort((a, b) => a.seq - b.seq);
        const blocks = blocksOf(ordered);
        const attempts = blocks.filter((block) => block.type === 'attempt');
        const found = attempts.filter((attempt) => attempt.verdict === 'vulnerable');
        let requests = 0;
        for (const block of blocks) requests += block.type === 'requests' ? block.steps.length : (block.type === 'attempt' && block.request ? 1 : 0);
        // a test's steps are fetched only when its API is opened: until then its numbers come with the run
        return {
            type: 'api',
            key: run.runKey,
            ts: run.startedTs || 0,
            run,
            blocks,
            skipReason: skipReason(ordered) || (run.status === 'SKIPPED' ? run.statusReason || '' : ''),
            attempts: Math.max(attempts.length, run.attempts || 0),
            vulnerable: Math.max(found.length, run.vulnerable || 0),
            requests: Math.max(requests, run.requests || 0),
            finding: found[0]?.verdictText || run.finding || '',
        };
    });
    for (const message of messages || []) {
        const stop = message.kind === 'STOP';
        const { api, text } = messageScope(message.text);
        items.push({
            type: 'user',
            key: `message:${message.kind || 'MESSAGE'}:${message.timestamp}:${message.text}`,
            ts: message.timestamp || 0,
            text: stop ? 'Stopped this test run' : text,
            api,
            stop,
        });
    }
    return items.sort((a, b) => a.ts - b.ts || (a.type === 'user' ? 1 : -1));
}

/** Whether the test run was stopped (its Stop action tells smart testing too). */
export function wasStopped(messages) {
    return (messages || []).some((message) => message.kind === 'STOP');
}

/** One request line: "GET /api/v2/items → HTTP 200 (replay)" -> its status tone and label. */
export function requestResult(text) {
    if (/^Not sent:/.test(text || '')) return { tone: 'subdued', label: 'Not sent' };
    const status = ((text || '').match(/HTTP (\d{3})/) || [])[1];
    if (!status) return { tone: 'subdued', label: 'No answer' };
    if (status.startsWith('2')) return { tone: 'success', label: status };
    return { tone: status.startsWith('5') ? 'warning' : 'subdued', label: status };
}

/**
 * A request line in two parts: the request ("POST /api/v2/items") and why it was sent or not ("agent", "replay", or
 * the safety rule that kept it back). Its result is shown apart (requestResult).
 */
export function requestParts(text) {
    const value = (text || '').replace(/^Not sent:\s*/, '');
    const match = value.match(/^(\S+\s+\S+)(?:\s+→\s+(?:HTTP \d{3}|no answer))?(?:\s+\((.*)\))?\s*$/);
    if (!match) return { request: shortRequest(value), why: '' };
    return { request: shortRequest(match[1]), why: match[2] || '' };
}

/** The request without its host and query string: "PUT /api/…/alertConfigs/6af5… | webhookUrl: …". */
export function shortRequest(text) {
    return (text || '').replace(/https?:\/\/[^/\s]+/, '').replace(/\?[^\s|]*/, '');
}

/** "HTTP 400" and the server's own message, from an observation like 'HTTP 400. Body: {"detail": "…"} — …'. */
export function responseSummary(text) {
    const value = text || '';
    const status = (value.match(/HTTP (\d{3})/) || [])[1] || null;
    const message = (value.match(/"(?:detail|message|error_description|errorMessage)"\s*:\s*"([^"]{1,300})"/) || [])[1]
        || (value.match(/refused:\s*([^\n]+)/) || [])[1]
        || null;
    return { status, message };
}

/** One short line for an attempt's result. */
export function attemptResult(attempt) {
    if (attempt.verdict === 'vulnerable') return { tone: 'critical', label: 'Vulnerable' };
    if (attempt.verdict === 'safe') return { tone: 'success', label: 'Not vulnerable' };
    if (attempt.verdict === 'not_reported') return { tone: 'subdued', label: 'Not reported' };
    if (wasRefused(attempt)) return { tone: 'subdued', label: 'Not sent · safety rule' };
    const { status } = responseSummary(attempt.response);
    if (status) return { tone: 'subdued', label: `HTTP ${status}` };
    return { tone: 'info', label: attempt.request ? 'Sending' : 'Planning' };
}

/** Whether a step only repeats what the API's header already shows. */
export function repeatsHeader(block) {
    return block.type === 'note' && /^Testing [A-Z]+ /.test(block.text);
}

/** The run's numbers for the stats row: APIs, running, with a finding, skipped, and requests sent. */
export function runStats(items) {
    const apis = items.filter((item) => item.type === 'api');
    const requests = apis.reduce((sum, item) => sum + (item.requests || 0), 0);
    return {
        apis: apis.length,
        running: apis.filter((item) => isRunning(item.run)).length,
        vulnerable: apis.filter((item) => item.vulnerable > 0).length,
        skipped: apis.filter((item) => item.run.status === 'SKIPPED').length,
        requests,
    };
}

/** Once the test run is over nothing in it is running, whatever an agent last reported. */
export function settledRuns(runs, ended) {
    if (!ended) return runs || [];
    return (runs || []).map((run) => (run.status === 'RUNNING' ? { ...run, status: 'STOPPED' } : run));
}

/** Why a test was skipped, from its last step ("Skipped: <reason>"). */
export function skipReason(events) {
    const last = [...(events || [])].reverse().find((event) => /^Skipped:/.test(event.content || ''));
    return last ? last.content.replace(/^Skipped:\s*/, '') : '';
}

/** One test's outcome in plain words: what a watcher wants to know about it. */
export function testOutcome(item) {
    if (isRunning(item.run)) return { tone: 'info', label: 'Testing', running: true };
    if (item.vulnerable > 0) return { tone: 'critical', label: item.vulnerable === 1 ? 'Vulnerable' : `${item.vulnerable} vulnerabilities` };
    const status = item.run.status;
    if (status === 'SKIPPED') return { tone: 'subdued', label: 'Skipped' };
    if (status === 'STOPPED') return { tone: 'warning', label: 'Stopped' };
    if (status === 'FAILED') return { tone: 'warning', label: 'Could not finish' };
    if (status === 'COMPLETED') return { tone: 'success', label: 'No issues found' };
    return { tone: 'subdued', label: 'Waiting' };
}

/**
 * The run's tests grouped by API (method and path), the API most recently started first: one API can be tested by
 * several tests, and the list shows each API once.
 */
export function groupByApi(items) {
    const groups = new Map();
    for (const item of items) {
        if (item.type !== 'api') continue;
        const key = `${item.run.method} ${item.run.url}`;
        if (!groups.has(key)) groups.set(key, { key, method: item.run.method, url: item.run.url, tests: [], ts: 0 });
        const group = groups.get(key);
        group.tests.push(item);
        group.ts = Math.max(group.ts, item.ts);
    }
    return [...groups.values()].map((group) => ({
        ...group,
        running: group.tests.filter((item) => isRunning(item.run)).length,
        vulnerable: group.tests.reduce((sum, item) => sum + item.vulnerable, 0),
        skipped: group.tests.filter((item) => item.run.status === 'SKIPPED').length,
    })).sort((a, b) => b.ts - a.ts);
}

/** An API's outcome over its tests. */
export function apiOutcome(group) {
    if (group.running) return { tone: 'info', label: 'Testing', running: true };
    if (group.vulnerable) return { tone: 'critical', label: group.vulnerable === 1 ? 'Vulnerable' : `${group.vulnerable} vulnerabilities` };
    if (group.skipped === group.tests.length) return { tone: 'subdued', label: 'Skipped' };
    if (group.tests.some((item) => ['STOPPED', 'FAILED'].includes(item.run.status))) return { tone: 'warning', label: 'Stopped' };
    return { tone: 'success', label: 'No issues found' };
}

/** "3 tests, 1 skipped" under an API in the list. */
export function apiDetail(group) {
    const tests = `${group.tests.length} test${group.tests.length === 1 ? '' : 's'}`;
    return group.skipped && group.skipped < group.tests.length ? `${tests}, ${group.skipped} skipped` : tests;
}

/** The numbers above the list: APIs (and which of them are testing, vulnerable, skipped), tests and requests. */
export function workspaceStats(groups, items) {
    return {
        apis: groups.length,
        running: groups.filter((group) => group.running).length,
        vulnerable: groups.filter((group) => group.vulnerable).length,
        skipped: groups.filter((group) => group.skipped === group.tests.length).length,
        tests: groups.reduce((sum, group) => sum + group.tests.length, 0),
        requests: runStats(items).requests,
    };
}

/** Whether an API belongs in the list under a stats filter. */
export function matchesFilter(group, filter) {
    if (filter === 'running') return group.running > 0;
    if (filter === 'vulnerable') return group.vulnerable > 0;
    if (filter === 'skipped') return group.skipped === group.tests.length;
    return true;
}

/**
 * A test's steps as one list, oldest first: each request sent, each check, each note and each attempt that found
 * nothing. Attempts that found something are left out: they are shown on their own, above the list.
 */
export function activityRows(blocks) {
    const rows = [];
    for (const block of blocks) {
        if (block.type === 'requests') block.steps.forEach((step) => rows.push({ type: 'request', key: step.key, text: step.text, detail: step.detail }));
        else if (block.type === 'repair') block.steps.forEach((step) => rows.push({ type: 'note', key: step.key, text: step.text }));
        else if (block.type === 'attempt') {
            if (block.verdict !== 'vulnerable') rows.push({ type: 'attempt', key: block.key, attempt: block });
        } else if (block.type === 'read') rows.push({ type: 'note', key: block.key, text: 'Read your message' });
        else if (/^Proof passed:/.test(block.text)) rows.push({ type: 'check', key: block.key, passed: true, text: block.text.replace(/^Proof passed:\s*/, '') });
        else if (/^Not proved:/.test(block.text)) rows.push({ type: 'check', key: block.key, passed: false, text: block.text.replace(/^Not proved:\s*/, '') });
        else if (!repeatsHeader(block)) rows.push({ type: 'note', key: block.key, text: block.text });
    }
    return rows;
}

const GROUP_FROM = 3;

/**
 * Requests sent in a row as one step ("Sent 12 requests"), the way a chat assistant shows the commands it ran: open
 * it to see each. Fewer than three stay as they are.
 */
export function groupRequests(rows) {
    const grouped = [];
    let run = [];
    const close = () => {
        if (run.length >= GROUP_FROM) grouped.push({ type: 'requests', key: `group:${run[0].key}`, rows: run });
        else grouped.push(...run);
        run = [];
    };
    for (const row of rows) {
        if (row.type === 'request') run.push(row);
        else {
            close();
            grouped.push(row);
        }
    }
    close();
    return grouped;
}

/** "12 × 200, 2 × 404" for a group of requests, most frequent first. */
export function requestTally(rows) {
    const counts = new Map();
    for (const row of rows) {
        const { label } = requestResult(row.text);
        counts.set(label, (counts.get(label) || 0) + 1);
    }
    return [...counts.entries()].sort((a, b) => b[1] - a[1]).map(([label, count]) => `${count} × ${label}`).join(', ');
}

/** "14 requests, 3 checks" for a test's activity. */
export function activitySummary(rows) {
    const count = (type) => rows.filter((row) => row.type === type).length;
    const requests = count('request') + rows.filter((row) => row.type === 'attempt' && row.attempt.request).length;
    const checks = count('check');
    const parts = [`${requests} request${requests === 1 ? '' : 's'}`];
    if (checks) parts.push(`${checks} check${checks === 1 ? '' : 's'}`);
    return parts.join(', ');
}

// A message about one API starts with this line (the dashboard writes it): "@api <METHOD> <url>".
const API_SCOPE = '@api ';

/** A message's API ("<METHOD> <url>", or "" for the whole test run) and its text without the scope line. */
export function messageScope(text) {
    const value = text || '';
    if (!value.startsWith(API_SCOPE)) return { api: '', text: value };
    const newline = value.indexOf('\n');
    const first = newline < 0 ? value : value.slice(0, newline);
    return { api: first.slice(API_SCOPE.length).trim(), text: newline < 0 ? '' : value.slice(newline + 1).trim() };
}

export const apiKeyOf = (method, url) => `${method} ${url}`;

/**
 * The conversation with the watcher: each message and smart testing's reply to it. A reply is a "reply" step of
 * the test that answered, its attempt number being the time of the message it answers.
 */
export function chatTurns(items, events, runs) {
    const runApi = new Map([...(runs || [])].map((run) => [run.runKey, apiKeyOf(run.method, run.url)]));
    const replies = (events || []).filter((event) => (event.phase || '').toLowerCase() === 'reply');
    const used = new Set();
    return items.filter((item) => item.type === 'user').map((item) => {
        const reply = item.stop ? null : replies.find((event) => !used.has(event) && event.attempt === item.ts
            && (!item.api || runApi.get(event.runKey) === item.api));
        if (reply) used.add(reply);
        return { ...item, reply: reply ? reply.content : '', replyTs: reply ? reply.timestamp : 0 };
    });
}
