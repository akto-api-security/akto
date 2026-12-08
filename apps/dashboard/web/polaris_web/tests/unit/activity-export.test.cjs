const assert = require('node:assert/strict');
const { test } = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const babel = require('@babel/core');
const parser = require('@babel/parser');
const traverse = require('@babel/traverse').default;
const generate = require('@babel/generator').default;

const sourceDir = path.resolve(__dirname, '../../web/src/apps/dashboard/pages/threat_detection/utils');
function loadSource(name, mocks = {}, globals = {}) {
    const source = fs.readFileSync(path.join(sourceDir, name), 'utf8');
    const { code } = babel.transformSync(source, {
        presets: [[require.resolve('@babel/preset-env'), { targets: { node: 'current' } }]],
        babelrc: false,
        configFile: false,
    });
    const exports = {};
    vm.runInNewContext(code, {
        exports, Blob, AbortController, DOMException,
        require: key => {
            if (!(key in mocks)) throw new Error(`Unexpected import: ${key}`);
            return mocks[key];
        },
        ...globals,
    });
    return exports;
}
const { paginateEventExport } = loadSource('eventExportPagination.js');

function pageOf(skip, limit, total) {
    const count = Math.max(0, Math.min(limit, total - skip));
    return { events: Array.from({ length: count }, (_, i) => ({ id: skip + i })), scannedCount: count, total };
}

test('exports a million events sequentially in bounded pages', async () => {
    let expected = 0;
    let calls = 0;
    let active = false;
    const result = await paginateEventExport(async (skip, limit) => {
        assert.equal(active, false);
        assert.equal(skip, expected);
        assert.equal(limit, 2000);
        calls++;
        active = true;
        return pageOf(skip, limit, 1000000);
    }, async events => {
        for (const event of events) assert.equal(event.id, expected++);
        active = false;
    });
    assert.equal(calls, 500);
    assert.equal(result.exported, 1000000);
    assert.equal(result.truncated, false);
});

test('advances by scanned rows when a whole page is removed by approval filtering', async () => {
    const skips = [];
    const result = await paginateEventExport(async (skip, limit) => {
        skips.push(skip);
        const page = pageOf(skip, limit, 4500);
        page.events = skip === 2000 ? [] : page.events;
        return page;
    }, async () => {});
    assert.deepEqual(skips, [0, 2000, 4000]);
    assert.equal(result.exported, 2500);
    assert.equal(result.scanned, 4500);
});

test('reports truncation above the cap and respects a partial last page', async () => {
    const limits = [];
    const result = await paginateEventExport(async (skip, limit) => {
        limits.push(limit);
        return pageOf(skip, limit, 5000);
    }, async () => {}, { rowLimit: 3001 });
    assert.deepEqual(limits, [2000, 1001]);
    assert.equal(result.exported, 3001);
    assert.equal(result.truncated, true);
});

test('unknown totals stop at an empty page', async () => {
    let calls = 0;
    const result = await paginateEventExport(async (skip, limit) => {
        calls++;
        const page = pageOf(skip, limit, 2000);
        delete page.total;
        return page;
    }, async () => {});
    assert.equal(calls, 2);
    assert.equal(result.exported, 2000);
});

test('failed pages fail the export instead of reporting success', async () => {
    await assert.rejects(paginateEventExport(async skip => {
        if (skip) throw new Error('network failure');
        return pageOf(0, 2000, 4000);
    }, async () => {}), /network failure/);
});

test('rejects malformed pagination responses', async () => {
    await assert.rejects(paginateEventExport(async () => ({ events: [{}], scannedCount: 0 }), async () => {}), /Invalid export response/);
});

test('cancelled requests do not write their arriving page or fetch another', async () => {
    const controller = new AbortController();
    let writes = 0;
    await assert.rejects(paginateEventExport(async (skip, limit) => {
        controller.abort();
        return pageOf(skip, limit, 4000);
    }, async () => writes++, { signal: controller.signal }), { name: 'AbortError' });
    assert.equal(writes, 0);
});

const redaction = loadSource('redactSampleData.js', {}, { window: {} });
const func = {
    csvCell: value => `"${String(value ?? '').replace(/"/g, '""')}"`,
    extractCsvText: value => value ?? '',
    prettifyEpoch: value => String(value),
};
const { createEventSerializer } = loadSource('exportEvents.js', {
    'file-saver': { saveAs: () => {} },
    '@/util/func': func,
    './redactSampleData': redaction,
    './formatUtils': { extractBehaviour: () => 'block', extractRuleViolated: () => 'policy', parseStoredRiskScore: () => 0 },
    '@/apps/main/labelHelper': { isEndpointSecurityCategory: () => true, isAgenticSecurityCategory: () => false },
});

test('JSON stays valid across pages including empty filtered pages, with redaction and timestamp fallback', () => {
    const serializer = createEventSerializer('json');
    const text = serializer.start + serializer.page([]) + serializer.page([{ id: 'a', detectedAt: 42, payload: '{"password":"hidden"}' }]) + serializer.page([]) + serializer.page([{ id: 'b', timestamp: 43 }]) + serializer.end;
    const rows = JSON.parse(text);
    assert.deepEqual(rows.map(row => row._id), ['a', 'b']);
    assert.equal(rows[0].detectedAt.$numberLong, '42');
    assert.equal(JSON.parse(rows[0].latestApiOrig).password, '****');
});

test('empty JSON exports a valid empty array', () => {
    const serializer = createEventSerializer('json');
    assert.equal(serializer.start + serializer.page([]) + serializer.end, '[]');
});

test('CSV has one BOM and header, and preserves quotes and multiline cells across pages', () => {
    const serializer = createEventSerializer('csv');
    const text = serializer.start + serializer.page([{ id: 'a', actor: 'a,"b"\nc' }]) + serializer.page([{ id: 'b' }]) + serializer.end;
    assert.equal(text.charCodeAt(0), 0xFEFF);
    assert.equal(text.split('"ID"').length, 2);
    assert.ok(text.includes('"a,""b""\nc"'));
    assert.ok(text.includes('\r\n"b"'));
});

function exportHook(window, sink, globals = {}) {
    return loadSource('useEventExport.js', {
        react: { useEffect: () => {}, useRef: () => ({ current: null }), useState: () => [null, () => {}] },
        'file-saver': { saveAs: (blob, name) => sink.saved = { blob, name } },
        '@/util/func': { setToast: (...args) => sink.toasts.push(args) },
        './exportEvents': { createEventSerializer },
        './eventExportPagination': { paginateEventExport },
    }, { window, ...globals }).default();
}

test('supported browsers stream pages to disk and close the writer', async () => {
    const sink = { toasts: [], parts: [] };
    const writer = { write: async text => sink.parts.push(text), close: async () => sink.closed = true, abort: async () => sink.aborted = true };
    const hook = exportHook({ showSaveFilePicker: async () => ({ createWritable: async () => writer }) }, sink);
    await hook.startExport('json', async (skip, limit) => pageOf(skip, limit, 4500), 'events');
    assert.equal(sink.closed, true);
    assert.equal(sink.aborted, undefined);
    assert.equal(sink.saved, undefined);
    assert.equal(JSON.parse(sink.parts.join('')).length, 4500);
});

test('failed disk exports abort without a success toast', async () => {
    const sink = { toasts: [] };
    const writer = { write: async () => { throw new Error('Disk full'); }, abort: async () => sink.aborted = true };
    const hook = exportHook({ showSaveFilePicker: async () => ({ createWritable: async () => writer }) }, sink);
    await hook.startExport('csv', async () => pageOf(0, 1, 1), 'events');
    assert.equal(sink.aborted, true);
    assert.equal(sink.toasts.at(-1)[2], 'Disk full');
});

test('fallback downloads one complete blob and never saves a failed export', async () => {
    const sink = { toasts: [] };
    const hook = exportHook({}, sink);
    await hook.startExport('json', async (skip, limit) => pageOf(skip, limit, 2500), 'events');
    assert.equal(sink.saved.name, 'events.json');
    assert.equal(JSON.parse(await sink.saved.blob.text()).length, 2500);
    sink.saved = undefined;
    await hook.startExport('json', async () => { throw new Error('network failure'); }, 'events');
    assert.equal(sink.saved, undefined);
});

test('cancelling the picker never fetches data', async () => {
    const sink = { toasts: [] };
    const hook = exportHook({ showSaveFilePicker: async () => { throw new DOMException('Cancelled', 'AbortError'); } }, sink);
    await hook.startExport('json', async () => assert.fail('should not fetch'), 'events');
    assert.equal(sink.toasts.at(-1)[1], false);
    assert.equal(sink.toasts.at(-1)[2], 'Export cancelled');
});

function sourceFunction(file, name, globals) {
    const source = fs.readFileSync(path.join(sourceDir, file), 'utf8');
    const ast = parser.parse(source, { sourceType: 'module', plugins: ['jsx'] });
    let found;
    traverse(ast, {
        FunctionDeclaration(node) {
            if (node.node.id?.name === name) found = node.node;
        },
        VariableDeclarator(node) {
            if (node.node.id?.name === name && node.node.init?.callee?.name === 'useCallback') found = node.node.init.arguments[0];
        },
    });
    assert.ok(found, `${name} exists`);
    const code = generate(found).code;
    return vm.runInNewContext(`(${code})`, globals);
}

test('old activity export freezes filters and dates, sends ungrouped pages and cancellation signal', async () => {
    const calls = [];
    const p = { sourceIpsFilter: ['alice'], latestAttack: ['policy'], effectiveStatus: 'ACTIVE', caseFilters: { hasCaseNotes: true } };
    const ref = { current: p };
    const runExport = sourceFunction('../components/SusDataTable.jsx', 'runExport', {
        lastFetchParamsRef: ref,
        guardrailApprovedByPolicy: {}, currentTab: 'active', traceIdFilter: null,
        startTimestamp: 10, endTimestamp: 20, label: 'guardrail',
        api: { fetchSuspectSampleData: async (...args) => {
            calls.push(args);
            return { maliciousEvents: [{ id: 'a' }], total: 2001 };
        } },
    });
    const request = runExport();
    ref.current = { sourceIpsFilter: ['bob'] };
    const controller = new AbortController();
    const first = await request.fetchPage(0, 2000, controller.signal);
    await request.fetchPage(2000, 2000, controller.signal);
    assert.equal(first.scannedCount, 1);
    assert.equal(first.total, 2001);
    assert.equal(calls[0][1][0], 'alice');
    assert.equal(calls[1][0], 2000);
    assert.equal(calls[0][6], 10);
    assert.equal(calls[0][7], 20);
    assert.equal(calls[0][23], true);
    assert.equal(calls[0][24].hasCaseNotes, true);
    assert.equal(calls[0][24].signal, controller.signal);
});

function newActivityFetcher(overrides = {}) {
    return sourceFunction('../../guardrails/violations/ViolationsPage.jsx', 'fetchViolations', {
        activeAssetFilter: [], activePolicyFilter: ['policy'], activeStatusValue: 'ACTIVE', activeTypeFilter: null,
        isEndpointSecurityCategory: () => true, assetHostsByLabel: {},
        evaluationModesForTab: () => ({}), currentTab: 'needs_approval', isNeedsApprovalTab: true,
        toLatestApiOrigRegex: () => undefined, advancedFilters: [], traceIdFilter: null,
        startTimestamp: 10, endTimestamp: 20, groupActivities: true,
        isSkillsEvaluationsTab: false, isMisconfiguredTab: false, isVulnerableAppsTab: false,
        typeFilterEnabled: () => true, caseFilterRequestParams: () => ({}),
        collectionsMap: {}, usernameMapRef: { current: {} }, guardrailComplianceMapRef: { current: {} },
        transformEvent: e => ({ ...e, behaviourRaw: 'approval' }), isServerApproved: () => false,
        guardrailApprovedByPolicy: {}, ...overrides,
    });
}

test('new approval export requests later pages and server behaviour filtering, bypassing the 200-row UI cap', async () => {
    let args;
    const fetch = newActivityFetcher({ threatDetectionApi: { fetchSuspectSampleData: async (...value) => {
        args = value;
        return { maliciousEvents: [{ id: 'a' }], total: 300000 };
    } } });
    const controller = new AbortController();
    const result = await fetch({ filters: {}, skip: 2000, limit: 2000, forExport: true, snapshotEnd: 20, exportSignal: controller.signal });
    assert.equal(args[0], 2000);
    assert.equal(args[9], 2000);
    assert.equal(args[23], true);
    assert.equal(args[24].behaviours[0], 'approval');
    assert.equal(args[24].signal, controller.signal);
    assert.equal(result.scannedCount, 1);
    assert.equal(result.matchedTotal, 300000);
});

test('export changes preserve the existing approval table pagination behaviour', async () => {
    let args;
    const fetch = newActivityFetcher({ threatDetectionApi: { fetchSuspectSampleData: async (...value) => {
        args = value;
        return { maliciousEvents: [], total: 0 };
    } } });
    await fetch({ filters: {}, skip: 50, limit: 50 });
    assert.equal(args[0], 0);
    assert.equal(args[9], 200);
    assert.equal(args[23], false);
});

test('cancellation reaches the page fetch signal', async () => {
    const controller = new AbortController();
    await assert.rejects(paginateEventExport(async (skip, limit, signal) => {
        assert.equal(signal, controller.signal);
        controller.abort();
        return pageOf(skip, limit, 1);
    }, async () => assert.fail('should not write'), { signal: controller.signal }), { name: 'AbortError' });
});

test('fallback enforces its memory bound without downloading a partial file', async () => {
    const sink = { toasts: [] };
    class OversizedBlob extends Blob {
        get size() { return 257 * 1024 * 1024; }
    }
    const hook = exportHook({}, sink, { Blob: OversizedBlob });
    await hook.startExport('csv', async () => assert.fail('should stop before fetching'), 'events');
    assert.equal(sink.saved, undefined);
    assert.match(sink.toasts.at(-1)[2], /exceeds 256 MB/);
});

test('prevents overlapping exports and aborts the in-flight request on cancellation', async () => {
    const sink = { toasts: [] };
    const hook = exportHook({}, sink);
    let calls = 0;
    let fetched;
    const requested = new Promise(resolve => fetched = resolve);
    const pending = hook.startExport('json', async (skip, limit, signal) => {
        calls++;
        fetched();
        return new Promise((resolve, reject) => signal.addEventListener('abort', () => reject(signal.reason), { once: true }));
    }, 'events');
    await requested;
    await hook.startExport('csv', async () => assert.fail('duplicate export'), 'events');
    hook.cancelExport();
    await pending;
    assert.equal(calls, 1);
    assert.equal(sink.saved, undefined);
    assert.equal(sink.toasts.at(-1)[2], 'Export cancelled');
});
