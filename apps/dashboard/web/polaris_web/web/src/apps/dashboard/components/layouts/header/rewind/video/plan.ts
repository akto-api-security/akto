import type {ProductKey, Ranked, RewindData, Severity} from './data';
import {personalityOf, productsOf, sevTotal} from './data';
import {FPS, MUSIC} from './music';

// Track sections (bars): 0-8 hook, 8-12 breakdown, 12-28 full, 28-44 verse,
// 44-46 near-silent break, 46-78 full, 78+ soft outro. Chords cycle every 4 bars.
const BREAK_BAR = 44; // personality teaser sits on the break; the reveal lands on the drop at 46
const OUTRO_BAR = 78;
const TAIL_SEC = 6;

/** Video frame where video bar n starts. */
export const barF = (bar: number) => Math.round((MUSIC.firstBeatSec + bar * 4 * MUSIC.beatSec) * FPS);

export type MontageItem = {value: number | string; label: string};
export type SceneBody =
	| {type: 'count'; product: ProductKey; lead: string; value: number; unit: string; caption: string; percentile?: number; extra?: string}
	| {type: 'calendar'; product: ProductKey; value: number; line: string; perDay: string}
	| {type: 'severity'; product: ProductKey; lead: string; sev: Severity; caption: string}
	| {type: 'fixed'; product: ProductKey; fixed: number; found: number}
	| {type: 'top'; product: ProductKey; lead: string; items: Ranked}
	| {type: 'montage'; product: ProductKey; lead: string; items: MontageItem[]}
	| {type: 'shadow'; product: ProductKey; value: number; total: number};

export type Scene = {startBar: number; bars: number; alt?: boolean} & (
	| {type: 'opening'}
	| {type: 'words'}
	| {type: 'rewinding'}
	| {type: 'chapter'; product: ProductKey; index: number; count: number}
	| SceneBody
	| {type: 'personality'}
	| {type: 'finale'}
);

type Draft = {prio: number; body: SceneBody};
const pos = (x?: number) => (x && x > 0 ? x : 0);
const items = (xs: (MontageItem | false)[]) => xs.filter(Boolean) as MontageItem[];
const perDayLine = (n: number, noun: string) => {
	const d = n / 365;
	if (d >= 1.5) return `About ${Math.round(d)} new ${noun}, every single day.`;
	if (d >= 0.9) return `About one new ${noun.replace(/s$/, '')}, every single day.`;
	return `A new one every ${Math.round(365 / n)} days, on average.`;
};

/** Each product's important stats, in story order. Lower prio survives when time is short. */
const drafts = (d: RewindData, p: ProductKey): Draft[] => {
	const out: Draft[] = [];
	if (p === 'api' && d.api) {
		const a = d.api;
		const found = sevTotal(a.issues);
		out.push({prio: 1, body: {type: 'count', product: p, lead: 'You discovered', value: a.apis, unit: 'APIs', caption: 'running across your applications.', percentile: a.percentile}});
		if (pos(a.newApis)) out.push({prio: 4, body: {type: 'calendar', product: p, value: a.newApis!, line: 'of them were brand new this year.', perDay: perDayLine(a.newApis!, 'APIs')}});
		if (found) out.push({prio: 2, body: {type: 'severity', product: p, lead: `Akto found ${found.toLocaleString('en-US')} issues before attackers did`, sev: a.issues!, caption: a.issues!.critical ? `${a.issues!.critical} of them were critical.` : 'Not one of them critical.'}});
		if (found && pos(a.fixed)) out.push({prio: 3, body: {type: 'fixed', product: p, fixed: a.fixed!, found}});
		if (a.topIssues?.length) out.push({prio: 6, body: {type: 'top', product: p, lead: 'Your most common issues', items: a.topIssues.slice(0, 5)}});
		const m = items([pos(a.testsRun) > 0 && {value: a.testsRun!, label: 'security tests run'}, pos(a.sensitiveApis) > 0 && {value: a.sensitiveApis!, label: 'APIs carrying sensitive data'}, pos(a.attacksBlocked) > 0 && {value: a.attacksBlocked!, label: 'attacks blocked'}]);
		if (m.length >= 2) out.push({prio: 5, body: {type: 'montage', product: p, lead: 'Also this year', items: m}});
	}
	if (p === 'argus' && d.argus) {
		const a = d.argus;
		out.push({prio: 1, body: {type: 'count', product: p, lead: 'Argus found', value: a.agents, unit: 'AI agents', caption: 'working across your company.', percentile: a.percentile, extra: pos(a.mcpServers) ? `Plus ${a.mcpServers} MCP servers.` : undefined}});
		if (pos(a.shadowAi)) out.push({prio: 2, body: {type: 'shadow', product: p, value: a.shadowAi!, total: a.agents}});
		const m = items([pos(a.traces) > 0 && {value: a.traces!, label: 'agent steps traced'}, pos(a.guardrailBlocks) > 0 && {value: a.guardrailBlocks!, label: 'risky prompts and tool calls stopped'}, pos(a.mcpServers) > 0 && {value: a.mcpServers!, label: 'MCP servers secured'}]);
		if (m.length >= 2) out.push({prio: 3, body: {type: 'montage', product: p, lead: 'Your agents, in numbers', items: m}});
		if (a.topRisks?.length) out.push({prio: 4, body: {type: 'top', product: p, lead: 'The AI risks Argus caught most', items: a.topRisks.slice(0, 5)}});
	}
	if (p === 'atlas' && d.atlas) {
		const a = d.atlas;
		out.push({prio: 1, body: {type: 'count', product: p, lead: 'Atlas spotted', value: a.aiTools, unit: 'AI tools', caption: pos(a.devices) ? `on ${a.devices!.toLocaleString('en-US')} of your team's devices.` : "on your team's devices.", percentile: a.percentile}});
		if (a.topTools?.length) out.push({prio: 2, body: {type: 'top', product: p, lead: "Your team's favourite AI tools", items: a.topTools.slice(0, 5)}});
		const m = items([pos(a.riskyTools) > 0 && {value: a.riskyTools!, label: 'risky AI tools flagged'}, pos(a.blocked) > 0 && {value: a.blocked!, label: 'risky AI actions blocked'}, pos(a.alerted) > 0 && {value: a.alerted!, label: 'alerts raised'}]);
		if (m.length >= 2) out.push({prio: 3, body: {type: 'montage', product: p, lead: 'Atlas kept watch', items: m}});
	}
	if (p === 'dast' && d.dast) {
		const a = d.dast;
		if (pos(a.pagesCrawled)) out.push({prio: 1, body: {type: 'count', product: p, lead: 'DAST crawled', value: a.pagesCrawled!, unit: 'pages', caption: 'of your live web apps.', percentile: a.percentile, extra: `Across ${a.scans} scans.`}});
		else out.push({prio: 1, body: {type: 'count', product: p, lead: 'DAST ran', value: a.scans, unit: 'scans', caption: 'against your live web apps.', percentile: a.percentile}});
		if (sevTotal(a.vulns)) out.push({prio: 2, body: {type: 'severity', product: p, lead: `And found ${sevTotal(a.vulns).toLocaleString('en-US')} vulnerabilities`, sev: a.vulns!, caption: a.vulns!.critical ? `${a.vulns!.critical} critical, caught before attackers found them.` : 'Not one of them critical.'}});
		const m = items([pos(a.pagesCrawled) > 0 && {value: a.scans, label: 'scans run'}, pos(a.fixed) > 0 && {value: a.fixed!, label: 'vulnerabilities fixed'}, !!a.topVuln && {value: a.topVuln, label: 'your most common finding'}]);
		if (m.length >= 2) out.push({prio: 3, body: {type: 'montage', product: p, lead: 'DAST, by the numbers', items: m}});
	}
	return out;
};

const INTRO_BARS = 4;
const PERSONALITY_BARS = 6;
const FINALE_BARS = 4;
const bodyBars = (b: SceneBody) => (b.type === 'montage' && b.items.length >= 3 ? 3 : 2);
const perProduct = (n: number) => (n === 1 ? 6 : n === 2 ? 4 : 3);

export const buildTimeline = (d: RewindData) => {
	const products = productsOf(d);
	let chapters = products.map((product) => {
		const all = drafts(d, product);
		const keep = new Set([...all].sort((a, b) => a.prio - b.prio).slice(0, perProduct(products.length)));
		return {product, body: all.filter((x) => keep.has(x))};
	});
	const contentBars = () => INTRO_BARS + chapters.reduce((n, c) => n + 1 + c.body.reduce((m, x) => m + bodyBars(x.body), 0), 0);
	// The chapters must end by the track's break; drop the least important scenes if not.
	while (contentBars() > BREAK_BAR) {
		const worst = chapters.flatMap((c) => c.body.filter((x) => x.prio > 1)).sort((a, b) => b.prio - a.prio)[0];
		if (!worst) break;
		chapters = chapters.map((c) => ({...c, body: c.body.filter((x) => x !== worst)}));
	}
	// The jump into the break must land on a 4-bar chord boundary: pad openers, then scene holds.
	let pad = (4 - (contentBars() % 4)) % 4;
	const openerBars = chapters.map(() => (pad > 0 ? (pad--, 2) : 1));
	const holds = new Map<Draft, number>();
	for (const c of [...chapters].reverse()) {
		if (pad > 0 && c.body.length) {
			holds.set(c.body[c.body.length - 1], 1);
			pad--;
		}
	}

	const scenes: Scene[] = [
		{type: 'opening', startBar: 0, bars: 2},
		{type: 'words', startBar: 2, bars: 1},
		{type: 'rewinding', startBar: 3, bars: 1},
	];
	let bar = INTRO_BARS;
	chapters.forEach(({product, body}, index) => {
		scenes.push({type: 'chapter', product, index, count: chapters.length, startBar: bar, bars: openerBars[index]});
		bar += openerBars[index];
		body.forEach((x, i) => {
			const bars = bodyBars(x.body) + (holds.get(x) ?? 0);
			scenes.push({...x.body, startBar: bar, bars, alt: i % 2 === 1});
			bar += bars;
		});
	});
	const contentEnd = bar;
	scenes.push({type: 'personality', startBar: bar, bars: PERSONALITY_BARS});
	bar += PERSONALITY_BARS;
	const finaleBar = bar;
	scenes.push({type: 'finale', startBar: finaleBar, bars: FINALE_BARS});
	const total = barF(finaleBar + FINALE_BARS) + Math.round(TAIL_SEC * FPS);
	return {scenes, contentEnd, finaleBar, total, products, personality: personalityOf(d)};
};

export type AudioSegment = {from: number; trackFrom: number; frames: number};

/** Song from the top through the chapters, then the break + drop for the reveal, then the soft outro. */
export const buildAudio = (contentEnd: number, total: number): AudioSegment[] => {
	const tr = barF; // track bars use the same grid
	const tailBar = contentEnd + PERSONALITY_BARS + FINALE_BARS;
	return [
		{from: 0, trackFrom: 0, frames: barF(contentEnd)},
		{from: barF(contentEnd), trackFrom: tr(BREAK_BAR), frames: barF(tailBar) - barF(contentEnd)},
		{from: barF(tailBar), trackFrom: tr(OUTRO_BAR), frames: total - barF(tailBar)},
	];
};
