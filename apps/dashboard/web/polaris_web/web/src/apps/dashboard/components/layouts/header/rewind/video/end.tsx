import React from 'react';
import {AbsoluteFill, Easing, interpolate, spring, useCurrentFrame} from 'remotion';
import {PERSONALITY_NAMES, sevTotal, type Personality, type ProductKey, type RewindData} from './data';
import {Arrows3D, GradientField} from './gl';
import {BEAT, FPS} from './music';
import {Counter, K, Letters, body, clamp, display, fitSize, inExpo, outExpo, useShake} from './type';
import {PERSONA, WORLDS, onColor} from './worlds';

const b = (n: number) => Math.round(n * BEAT);
const U = 53.6 / 1080; // three.js units per pixel at z = 0

// ------------------------------------------------------------------ personality: tease on the break, reveal on the drop
const FLASH = [K.coral, K.butter, K.violet, '#3CCB92', K.pink, K.lilac];
export const PersonalityScene: React.FC<{p: Personality}> = ({p}) => {
	const f = useCurrentFrame();
	const pc = PERSONA[p.key];
	const shake = useShake([b(8)], 18);
	if (f < b(6)) {
		return (
			<AbsoluteFill style={{background: '#08041A', display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: 50}}>
				<Letters text="We looked at your whole year." at={b(0.3)} size={64} color={K.lilac} stagger={1.3} from="pop" style={{...body}} />
				<Letters text="Your security personality is…" at={b(3)} size={130} color={K.butter} stagger={0.9} />
			</AbsoluteFill>
		);
	}
	if (f < b(8)) {
		const k = Math.floor((f - b(6)) / 3);
		const others = PERSONALITY_NAMES.filter((n) => n !== p.name);
		const bg = FLASH[k % FLASH.length];
		return (
			<AbsoluteFill style={{background: bg, display: 'grid', placeItems: 'center'}}>
				<div style={{...display, fontSize: 230, color: onColor(bg), transform: `rotate(${k % 2 ? 3 : -3}deg)`, filter: 'blur(2px)'}}>{others[k % others.length]}</div>
			</AbsoluteFill>
		);
	}
	const r = f - b(8);
	const slam = interpolate(r, [0, 10], [0, 1], {...clamp, easing: outExpo});
	const size = fitSize(p.name, 1000, 210);
	const chips = [K.white, K.butter, K.lilac].map((c) => (c === pc.solid ? K.white : c));
	return (
		<AbsoluteFill style={{transform: shake}}>
			<GradientField colors={pc.grad} speed={1.3} />
			<Arrows3D arrows={[{color: pc.arrow, x: 25, y: -1 + Math.sin(r / 20) * 1.5, z: interpolate(slam, [0, 1], [92, 0]), s: 1.7, ry: 0.45 + Math.sin(r / 30) * 0.35 + (1 - slam) * 3, rx: 0.25, rz: -0.25}]} />
			<div style={{position: 'absolute', left: 140, top: 200}}>
				<Letters text={p.name} at={b(8) - b(8)} size={size} color={pc.fg} stagger={0.8} style={{transform: `scale(${interpolate(slam, [0, 1], [1.4, 1])})`, transformOrigin: 'left center'}} />
			</div>
			<div style={{position: 'absolute', left: 145, top: 220 + size, width: 900}}>
				<Letters text={p.line} at={b(1.5)} size={54} color={pc.fg} stagger={0.35} from="pop" style={{...body, flexWrap: 'wrap'}} />
			</div>
			{p.reasons.map((reason, i) => {
				const at = b(3 + i);
				const s = spring({frame: r - at, fps: FPS, config: {damping: 10, stiffness: 240}});
				if (r < at) return null;
				return (
					<div key={i} style={{position: 'absolute', left: 140 + (i % 2) * 50, top: 560 + i * 125, transform: `scale(${interpolate(s, [0, 1], [1.6, 1])}) rotate(${(i % 2 ? 2 : -2) * s}deg)`, transformOrigin: 'left center'}}>
						<div style={{...body, fontSize: 46, color: K.ink, background: chips[i], padding: '16px 34px 20px', borderRadius: 60, boxShadow: `8px 10px 0 ${K.ink}`}}>{reason}</div>
					</div>
				);
			})}
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ finale: the shareable card, then "see you next year"
type Row = {product: ProductKey; value: number; label: string};
export const summaryRows = (d: RewindData): Row[] => {
	const primary: Row[] = [];
	const extra: Row[][] = [];
	if (d.api) {
		primary.push({product: 'api', value: d.api.apis, label: 'APIs discovered'});
		extra.push([{product: 'api', value: d.api.fixed ?? 0, label: 'issues fixed'}, {product: 'api', value: d.api.attacksBlocked ?? 0, label: 'attacks blocked'}, {product: 'api', value: d.api.testsRun ?? 0, label: 'tests run'}]);
	}
	if (d.argus) {
		primary.push({product: 'argus', value: d.argus.agents, label: 'AI agents secured'});
		extra.push([{product: 'argus', value: d.argus.guardrailBlocks ?? 0, label: 'risky AI calls stopped'}, {product: 'argus', value: d.argus.shadowAi ?? 0, label: 'shadow AI found'}, {product: 'argus', value: d.argus.mcpServers ?? 0, label: 'MCP servers secured'}]);
	}
	if (d.atlas) {
		primary.push({product: 'atlas', value: d.atlas.aiTools, label: 'AI tools found'});
		extra.push([{product: 'atlas', value: d.atlas.blocked ?? 0, label: 'risky AI actions blocked'}, {product: 'atlas', value: d.atlas.devices ?? 0, label: 'devices covered'}]);
	}
	if (d.dast) {
		primary.push(d.dast.pagesCrawled ? {product: 'dast', value: d.dast.pagesCrawled, label: 'pages crawled'} : {product: 'dast', value: d.dast.scans, label: 'DAST scans run'});
		extra.push([{product: 'dast', value: sevTotal(d.dast.vulns), label: 'vulnerabilities found'}, ...(d.dast.pagesCrawled ? [{product: 'dast' as const, value: d.dast.scans, label: 'scans run'}] : [])]);
	}
	const rows = [...primary];
	const pools = extra.map((x) => x.filter((r) => r.value > 0));
	for (let k = 0; rows.length < 4 && pools.some((x) => x.length); k++) {
		const pool = pools[k % pools.length];
		if (pool.length) rows.push(pool.shift()!);
	}
	return rows;
};

export const Finale: React.FC<{d: RewindData; p: Personality}> = ({d, p}) => {
	const f = useCurrentFrame();
	const pc = PERSONA[p.key];
	const rows = summaryRows(d);
	const tail = b(16);
	const up = spring({frame: f, fps: FPS, config: {damping: 15, stiffness: 120}});
	const leave = interpolate(f, [tail - 6, tail + 10], [0, 1], {...clamp, easing: inExpo});
	const cardY = (1 - up) * 1100 - leave * 1300;
	const title = `${d.client}'s ${d.year} with Akto`;
	// the arrow sits in the personality panel, then flies to centre stage for the sign-off
	const panelX = 170 + 36 + 260;
	const panelY = 110 + 36 + 270 + cardY;
	const toCenter = interpolate(f, [tail - 4, tail + 16], [0, 1], {...clamp, easing: Easing.bezier(0.5, 0, 0.2, 1)});
	const arrow = {
		color: pc.arrow,
		x: interpolate(toCenter, [0, 1], [(panelX - 960) * U, 0]),
		y: interpolate(toCenter, [0, 1], [-(panelY - 540) * U, 8]),
		z: interpolate(toCenter, [0, 1], [0, -10]),
		s: interpolate(toCenter, [0, 1], [0.6, 1.1]),
		ry: 0.4 + Math.sin(f / 24) * 0.4 + toCenter * Math.PI * 2,
		rx: 0.25,
		rz: -0.25,
	};
	return (
		<AbsoluteFill>
			<GradientField colors={['#2A0080', K.violet, '#8B3DFF', K.pink]} speed={0.9} />
			<div style={{position: 'absolute', left: 170, top: 110, width: 1580, height: 860, transform: `translateY(${cardY}px) rotate(${(1 - up) * 6 - 1}deg)`}}>
				<div style={{position: 'absolute', inset: 0, background: '#FBF7EE', borderRadius: 44, boxShadow: '0 40px 80px #12003866'}} />
				<div style={{position: 'absolute', left: 36, top: 36, bottom: 36, width: 520, borderRadius: 32, overflow: 'hidden'}}>
					<AbsoluteFill style={{background: `linear-gradient(160deg, ${pc.grad[1]}, ${pc.grad[0]})`}} />
					<div style={{position: 'absolute', left: 40, right: 40, bottom: 44}}>
						<div style={{...body, fontSize: 30, color: pc.fg, opacity: 0.85}}>Security personality</div>
						<div style={{...display, fontSize: fitSize(p.name, 440, 80, 0.56), color: pc.fg, marginTop: 8}}>{p.name}</div>
					</div>
				</div>
				<div style={{position: 'absolute', left: 610, top: 60, right: 50}}>
					<div style={{...display, fontSize: fitSize(title, 900, 72, 0.52), color: K.ink}}>{title}</div>
					<div style={{marginTop: 40, display: 'flex', flexDirection: 'column', gap: 26}}>
						{rows.map((r, i) => {
							const at = b(2 + i * 0.8);
							const q = interpolate(f - at, [0, 10], [0, 1], {...clamp, easing: outExpo});
							return (
								<div key={i} style={{display: 'flex', alignItems: 'center', gap: 30, opacity: q, transform: `translateX(${(1 - q) * 80}px)`}}>
									<div style={{width: 280, flexShrink: 0}}>
										<div style={{display: 'inline-block', ...body, fontSize: 28, background: WORLDS[r.product].main.solid, color: WORLDS[r.product].main.fg, padding: '8px 22px 11px', borderRadius: 30}}>{WORLDS[r.product].name}</div>
									</div>
									<div>
										<Counter to={r.value} at={at} dur={16} size={88} color={K.ink} />
										<div style={{...body, fontSize: 32, color: K.ink, opacity: 0.7, marginTop: 4}}>{r.label}</div>
									</div>
								</div>
							);
						})}
					</div>
				</div>
				<div style={{position: 'absolute', left: 610, bottom: 46, ...body, fontSize: 30, color: K.ink, opacity: 0.6}}>akto</div>
			</div>
			<Arrows3D arrows={[arrow]} />
			{f >= tail && (
				<AbsoluteFill style={{display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'flex-end', paddingBottom: 170}}>
					<Letters text={`See you in ${d.year + 1}`} at={tail + 6} size={150} color={K.white} stagger={1} />
					<Letters text="Thanks for building safely with Akto." at={tail + 30} size={48} color={K.lilac} stagger={0.5} from="pop" style={{...body, marginTop: 28}} />
				</AbsoluteFill>
			)}
		</AbsoluteFill>
	);
};
