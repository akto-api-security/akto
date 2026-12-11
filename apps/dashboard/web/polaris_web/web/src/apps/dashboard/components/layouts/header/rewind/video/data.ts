// One client's year with Akto. The dashboard fills this from the account's own data.
// A product block is present only if the account has that product; any field that is
// 0 or missing is simply skipped in the video.

export type ProductKey = 'api' | 'argus' | 'atlas' | 'dast';
export type Severity = {critical: number; high: number; medium: number; low: number};
export type Ranked = {label: string; value: number}[];

export type ApiYear = {
	apis: number; // APIs discovered
	newApis?: number; // of which new this year
	sensitiveApis?: number; // APIs carrying sensitive data
	testsRun?: number;
	issues?: Severity; // issues found
	topIssues?: Ranked; // issue categories, most found first
	fixed?: number; // issues fixed
	attacksBlocked?: number; // threat protection
	percentile?: number; // share of Akto customers with fewer APIs discovered (0-100)
};

export type ArgusYear = {
	agents: number; // AI agents discovered
	mcpServers?: number;
	shadowAi?: number; // agents and AI apps nobody had registered
	traces?: number; // agent steps monitored
	guardrailBlocks?: number; // risky prompts and tool calls stopped
	topRisks?: Ranked;
	percentile?: number; // share of Akto customers with fewer AI agents
};

export type AtlasYear = {
	aiTools: number; // AI tools found on employee devices
	devices?: number;
	topTools?: Ranked; // most-used AI tools
	riskyTools?: number;
	blocked?: number; // guardrail blocks
	alerted?: number;
	percentile?: number; // share of Akto customers with fewer AI tools found
};

export type DastYear = {
	scans: number; // scans run this year
	pagesCrawled?: number;
	vulns?: Severity;
	topVuln?: string;
	fixed?: number;
	percentile?: number; // share of Akto customers with fewer pages crawled
};

export type RewindData = {
	client: string;
	year: number;
	api?: ApiYear;
	argus?: ArgusYear;
	atlas?: AtlasYear;
	dast?: DastYear;
	// play without music (it could not be loaded)
	silent?: boolean;
};

export const PRODUCT_ORDER: ProductKey[] = ['api', 'argus', 'atlas', 'dast'];
export const productsOf = (d: RewindData) => PRODUCT_ORDER.filter((p) => d[p]);
export const sevTotal = (s?: Severity) => (s ? s.critical + s.high + s.medium + s.low : 0);

// ------------------------------------------------------------------ personality
export type PersonalityKey = 'fortress' | 'fixer' | 'hunter' | 'explorer' | 'tamer';
export type Personality = {key: PersonalityKey; name: string; line: string; reasons: string[]};

const k = (n: number) => (n >= 1_000_000 ? `${(n / 1_000_000).toFixed(1).replace(/\.0$/, '')}M` : n >= 10_000 ? `${Math.round(n / 1000)}K` : n.toLocaleString('en-US'));

/** Picks the one personality the year's numbers point to most strongly. */
export const personalityOf = (d: RewindData): Personality => {
	const issues = sevTotal(d.api?.issues) + sevTotal(d.dast?.vulns);
	const fixed = (d.api?.fixed ?? 0) + (d.dast?.fixed ?? 0);
	const fixRate = issues ? fixed / issues : 0;
	const blocks = (d.api?.attacksBlocked ?? 0) + (d.argus?.guardrailBlocks ?? 0) + (d.atlas?.blocked ?? 0);
	const found = (d.api?.apis ?? 0) + (d.argus?.agents ?? 0) * 40 + (d.atlas?.aiTools ?? 0) * 25 + (d.dast?.pagesCrawled ?? 0) * 0.2;
	const ai = (d.argus ? 1 : 0) + (d.atlas ? 1 : 0);
	const tests = (d.api?.testsRun ?? 0) + (d.dast?.scans ?? 0) * 50;

	const scores: Record<PersonalityKey, number> = {
		fixer: fixRate >= 0.6 ? fixRate * 1.4 : 0,
		fortress: Math.min(1.3, blocks / 4000),
		hunter: Math.min(1.2, issues / 500 + tests / 200_000),
		explorer: Math.min(1.1, found / 15_000),
		tamer: ai === 2 ? 1.25 : ai === 1 && !d.api && !d.dast ? 1.15 : 0,
	};
	const key = (Object.keys(scores) as PersonalityKey[]).sort((a, b) => scores[b] - scores[a])[0];

	const r: string[] = [];
	if (key === 'fixer') r.push(`${Math.round(fixRate * 100)}% of issues fixed`, `${k(fixed)} fixes shipped`);
	if (key === 'fortress') r.push(`${k(blocks)} attacks and risky calls stopped`);
	if (key === 'hunter') r.push(`${k(issues)} issues found`, ...(tests ? [`${k(d.api?.testsRun ?? 0)} tests run`] : []));
	if (key === 'explorer') r.push(...(d.api ? [`${k(d.api.apis)} APIs mapped`] : []), ...(d.atlas ? [`${k(d.atlas.aiTools)} AI tools found`] : []));
	if (key === 'tamer') r.push(...(d.argus ? [`${k(d.argus.agents)} AI agents secured`] : []), ...(d.atlas ? [`${k(d.atlas.aiTools)} AI tools in check`] : []));
	// top up with the strongest other facts so there are always three reasons
	const extra = [
		blocks && key !== 'fortress' ? `${k(blocks)} threats stopped` : '',
		fixed && key !== 'fixer' ? `${k(fixed)} issues fixed` : '',
		d.api && key !== 'explorer' ? `${k(d.api.apis)} APIs watched` : '',
		d.argus?.mcpServers ? `${k(d.argus.mcpServers)} MCP servers secured` : '',
		d.atlas?.devices ? `${k(d.atlas.devices)} devices covered` : '',
		d.dast?.pagesCrawled ? `${k(d.dast.pagesCrawled)} pages crawled` : d.dast ? `${k(d.dast.scans)} DAST scans run` : '',
	].filter((x) => x && !r.includes(x));
	while (r.length < 3 && extra.length) r.push(extra.shift()!);

	const meta: Record<PersonalityKey, [string, string]> = {
		fortress: ['The Fortress', 'Nothing got past you this year.'],
		fixer: ['The Fixer', 'You found it, you fixed it. Every time.'],
		hunter: ['The Bug Hunter', 'If it was broken, you found it first.'],
		explorer: ['The Explorer', 'You mapped every corner of your attack surface.'],
		tamer: ['The AI Tamer', 'Your agents worked hard. You kept them in line.'],
	};
	return {key, name: meta[key][0], line: meta[key][1], reasons: r.slice(0, 3)};
};

export const PERSONALITY_NAMES = ['The Fortress', 'The Fixer', 'The Bug Hunter', 'The Explorer', 'The AI Tamer'];
