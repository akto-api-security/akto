import React from 'react';
import {AbsoluteFill, Easing, interpolate, random, spring, useCurrentFrame} from 'remotion';
import type {ProductKey, Ranked, Severity} from './data';
import {Arrows3D, GradientField} from './gl';
import {BEAT, FPS} from './music';
import type {MontageItem} from './plan';
import {Counter, K, Letters, body, clamp, display, fitSize, inExpo, outExpo, useShake} from './type';
import {WORLDS, onColor, type Palette} from './worlds';

const b = (n: number) => Math.round(n * BEAT);
const pal = (p: ProductKey, alt?: boolean): Palette => (alt ? WORLDS[p].alt : WORLDS[p].main);
const fmt = (n: number) => (n >= 1_000_000 ? `${(n / 1_000_000).toFixed(1).replace(/\.0$/, '')}M` : n.toLocaleString('en-US'));

// ------------------------------------------------------------------ chapter: a wall of the product name collapses into one line
export const Chapter: React.FC<{product: ProductKey; index: number; count: number; bars: number}> = ({product, index, count, bars}) => {
	const f = useCurrentFrame();
	const w = WORLDS[product];
	const o = (bars - 1) * 4; // extra beats of wall before the collapse when the opener is two bars long
	const collapse = interpolate(f, [b(o + 2), b(o + 2.8)], [0, 1], {...clamp, easing: inExpo});
	const reveal = interpolate(f, [b(o + 2.6), b(o + 3.4)], [0, 1], {...clamp, easing: outExpo});
	const flash = spring({frame: f, fps: FPS, config: {damping: 14, stiffness: 260}});
	const size = fitSize(w.name, 1100, 160);
	const line = `${w.name}   ${w.name}   ${w.name}   ${w.name}   ${w.name}`;
	return (
		<AbsoluteFill style={{background: w.wall.bg, overflow: 'hidden'}}>
			{Array.from({length: 7}, (_, r) => {
				const mid = r === 3;
				const dir = r % 2 ? 1 : -1;
				const away = mid ? 0 : (r < 3 ? -1 : 1) * collapse * 900;
				const x = dir * ((f * 14) % 900) - 600;
				return (
					<div key={r} style={{position: 'absolute', top: 540 + (r - 3) * 150 - 80 + away, left: mid ? 0 : x, right: mid ? 0 : undefined, whiteSpace: 'pre', textAlign: mid ? 'center' : undefined, transform: mid ? `scale(${1 + collapse * 0.5 + (1 - flash) * 0.3})` : `scale(${0.9 + flash * 0.1})`}}>
						<span style={{...display, fontSize: size, color: mid || r % 2 ? w.wall.fg : 'transparent', WebkitTextStroke: !mid && r % 2 === 0 ? `4px ${w.wall.fg}` : undefined}}>{mid ? w.name : line}</span>
					</div>
				);
			})}
			<AbsoluteFill style={{background: w.wall.main, clipPath: `circle(${reveal * 75}% at 50% 50%)`, display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center'}}>
				<div style={{...display, fontSize: size * 1.5, color: w.wall.mainFg}}>{w.name}</div>
				<Letters text={count > 1 ? `Part ${index + 1} of ${count}` : 'Your year'} at={b(o + 2.7)} size={44} color={w.wall.mainFg} stagger={0.25} from="pop" style={{...body, marginTop: 30}} />
			</AbsoluteFill>
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ count: the number lands, then shrinks to make room for the comparison
const DotGrid: React.FC<{percentile: number; at: number; fg: string; you: string}> = ({percentile, at, fg, you}) => {
	const f = useCurrentFrame();
	const youIdx = Math.min(99, Math.max(0, Math.round(percentile)));
	return (
		<div style={{position: 'absolute', left: 1150, top: 300, display: 'grid', gridTemplateColumns: 'repeat(10, 52px)', gridTemplateRows: 'repeat(10, 52px)', gap: 12}}>
			{Array.from({length: 100}, (_, i) => {
				const row = 9 - Math.floor(i / 10);
				const col = i % 10;
				const t = at + (i / 100) * b(2.4);
				const on = f >= t;
				const isYou = i === youIdx;
				const pop = spring({frame: f - t, fps: FPS, config: {damping: 9, stiffness: 300}});
				return (
					<div
						key={i}
						style={{
							gridRow: row + 1,
							gridColumn: col + 1,
							borderRadius: 26,
							background: isYou ? you : on && i < youIdx ? fg : `${fg}2E`,
							transform: `scale(${isYou ? (on ? 1 + 0.5 * pop + 0.12 * Math.sin(f / 4) : 0.6) : on ? 0.6 + 0.4 * pop : 0.6})`,
							boxShadow: isYou && on ? `0 0 0 8px ${you}55` : undefined,
							opacity: f < at ? 0 : 1,
						}}
					/>
				);
			})}
		</div>
	);
};

export const Count: React.FC<{product: ProductKey; alt?: boolean; lead: string; value: number; unit: string; caption: string; percentile?: number; extra?: string}> = ({product, alt, lead, value, unit, caption, percentile, extra}) => {
	const f = useCurrentFrame();
	const p = pal(product, alt);
	const str = value.toLocaleString('en-US');
	const big = fitSize(str, 1550, 470, 0.6);
	const shrink = interpolate(f, [b(4), b(4) + 14], [0, 1], {...clamp, easing: outExpo});
	const size = interpolate(shrink, [0, 1], [big, Math.min(250, big)]);
	const shake = useShake([b(3)], 10);
	const compare = percentile !== undefined && percentile >= 50;
	const pops = WORLDS[product].pops.filter((c) => c !== p.solid);
	return (
		<AbsoluteFill style={{transform: shake}}>
			<GradientField colors={p.grad} speed={0.8} />
			<Arrows3D
				arrows={
					compare
						? [
								{color: pops[0], x: -50, y: -22, z: -30, s: 0.4, ry: 0.4 + Math.sin(f / 22) * 0.35, rx: 0.3, rz: 0.4 + f * 0.004},
								{color: pops[1], x: 4, y: 26, z: -60, s: 0.34, ry: -0.3 + Math.sin(f / 18) * 0.3, rx: -0.2, rz: 1.6 - f * 0.004},
							]
						: [{color: pops[0], x: interpolate(shrink, [0, 1], [70, 26]), y: -2 + Math.sin(f / 16) * 1.2, z: interpolate(shrink, [0, 1], [-200, 0]), s: 1.1, ry: 0.5 + Math.sin(f / 25) * 0.4, rx: 0.25, rz: -0.3}]
				}
			/>
			<div style={{position: 'absolute', left: 140, top: 130}}>
				<Letters text={lead} at={0} size={100} color={p.fg} />
			</div>
			<div style={{position: 'absolute', left: 130, top: 270}}>
				<Counter to={value} at={b(0.5)} dur={b(2.5)} size={size} color={p.fg} />
			</div>
			<div style={{position: 'absolute', left: 140, top: 270 + Math.min(250, big) * 0.95 + 40, width: compare ? 900 : 1000}}>
				{compare ? (
					<>
						<Letters text={`${unit}. That's more than`} at={b(4.3)} size={72} color={p.fg} stagger={0.5} from="pop" />
						<Letters text={`${percentile}% of Akto customers.`} at={b(4.8)} size={72} color={p.accent} stagger={0.5} from="pop" style={{marginTop: 10}} />
					</>
				) : (
					<>
						<Letters text={unit} at={b(4.3)} size={72} color={p.accent} stagger={0.6} from="pop" />
						<Letters text={caption} at={b(4.7)} size={60} color={p.fg} stagger={0.4} from="pop" style={{...body, marginTop: 10, flexWrap: 'wrap'}} />
					</>
				)}
				{extra && <Letters text={extra} at={b(6)} size={48} color={p.fg} stagger={0.4} from="pop" style={{...body, marginTop: 26, opacity: 0.85}} />}
			</div>
			{compare && <DotGrid percentile={percentile!} at={b(4)} fg={p.fg} you={p.accent} />}
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ calendar: every day of the year lights up
export const Calendar: React.FC<{product: ProductKey; alt?: boolean; value: number; line: string; perDay: string; year?: number}> = ({product, alt, value, line, perDay, year = 2026}) => {
	const f = useCurrentFrame();
	const p = pal(product, alt);
	const jan1 = new Date(Date.UTC(year, 0, 1)).getUTCDay();
	const rgb = p.fg === K.white ? '255,255,255' : '23,11,54';
	return (
		<AbsoluteFill>
			<GradientField colors={p.grad} speed={1.1} grain={0.07} />
			<div style={{position: 'absolute', left: 130, top: 90}}>
				<Counter to={value} at={0} dur={b(1.2)} size={fitSize(value.toLocaleString('en-US'), 1500, 380, 0.6)} color={p.fg} />
			</div>
			<div style={{position: 'absolute', left: 140, top: 450}}>
				<Letters text={line} at={b(1)} size={76} color={p.fg} stagger={0.45} from="pop" />
			</div>
			<div style={{position: 'absolute', left: 140, top: 560}}>
				<Letters text={perDay} at={b(2)} size={56} color={p.fg} stagger={0.4} from="pop" style={{...body}} />
			</div>
			<div style={{position: 'absolute', left: 120, top: 700, display: 'grid', gridTemplateRows: 'repeat(7, 26px)', gridAutoFlow: 'column', gridAutoColumns: '26px', gap: 6}}>
				{Array.from({length: 365 + jan1}, (_, i) => {
					const day = i - jan1;
					if (day < 0) return <div key={i} />;
					const on = f >= b(0.6) + (day / 365) * b(2.6);
					const amt = 0.25 + random(`d${day}`) * 0.75;
					return <div key={i} style={{borderRadius: 6, background: on ? `rgba(${rgb},${amt})` : `rgba(${rgb},0.08)`, transform: `scale(${on ? 1 : 0.7})`}} />;
				})}
			</div>
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ severity: four pillars shoot up
const SEV: {key: keyof Severity; label: string; color: string}[] = [
	{key: 'critical', label: 'Critical', color: K.coral},
	{key: 'high', label: 'High', color: K.butter},
	{key: 'medium', label: 'Medium', color: K.pink},
	{key: 'low', label: 'Low', color: '#6FE3B4'},
];
export const SeverityScene: React.FC<{product: ProductKey; alt?: boolean; lead: string; sev: Severity; caption: string}> = ({product, alt, lead, sev, caption}) => {
	const f = useCurrentFrame();
	const p = pal(product, alt);
	const max = Math.max(sev.critical, sev.high, sev.medium, sev.low, 1);
	const shake = useShake([b(1), b(1.75), b(2.5), b(3.25)], 5);
	return (
		<AbsoluteFill style={{transform: shake}}>
			<GradientField colors={p.grad} speed={0.9} />
			<div style={{position: 'absolute', left: 140, top: 150, width: 820, display: 'flex', flexWrap: 'wrap'}}>
				<Letters text={lead} at={0} size={92} color={p.fg} stagger={0.5} style={{flexWrap: 'wrap', lineHeight: 1}} />
			</div>
			<div style={{position: 'absolute', left: 140, top: 640, width: 760}}>
				<Letters text={caption} at={b(5)} size={58} color={p.accent} stagger={0.4} from="pop" style={{...body, flexWrap: 'wrap'}} />
			</div>
			{SEV.map((s, i) => {
				const v = sev[s.key];
				const at = b(1 + i * 0.75);
				const pr = spring({frame: f - at, fps: FPS, config: {damping: 9, stiffness: 140, mass: 0.8}});
				const h = (90 + 520 * Math.sqrt(v / max)) * pr;
				const x = 1010 + i * 215;
				const glow = s.key === 'critical' && v > 0 ? 0.5 + 0.5 * Math.sin(f / 5) : 0;
				return (
					<React.Fragment key={s.key}>
						<div
							style={{
								position: 'absolute',
								left: x,
								top: 920 - h,
								width: 170,
								height: Math.max(0, h),
								borderRadius: 85,
								background: `linear-gradient(90deg, ${s.color} 0%, #ffffffaa 22%, ${s.color} 40%, ${s.color} 80%, #00000022 100%)`,
								boxShadow: glow ? `0 0 ${40 + glow * 50}px ${s.color}` : `0 20px 40px #00000033`,
								opacity: f < at ? 0 : 1,
							}}
						/>
						{f >= at + 4 && (
							<div style={{position: 'absolute', left: x - 40, width: 250, top: 920 - h - 100, display: 'flex', justifyContent: 'center'}}>
								<Counter to={v} at={at + 2} dur={14} size={86} color={p.fg} style={{transformOrigin: 'center'}} />
							</div>
						)}
						<div style={{...body, position: 'absolute', left: x - 40, width: 250, textAlign: 'center', top: 945, fontSize: 40, color: p.fg, opacity: f < at ? 0 : 1}}>{s.label}</div>
					</React.Fragment>
				);
			})}
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ fixed: a ring fills to the fix rate
export const Fixed: React.FC<{product: ProductKey; alt?: boolean; fixed: number; found: number}> = ({product, alt, fixed, found}) => {
	const f = useCurrentFrame();
	const p = pal(product, alt);
	const pct = Math.min(100, Math.round((fixed / found) * 100));
	const fill = interpolate(f, [b(1), b(4)], [0, pct / 100], {...clamp, easing: Easing.bezier(0.3, 0, 0.2, 1)});
	const land = spring({frame: f - b(4), fps: FPS, config: {damping: 8, stiffness: 260}});
	const R = 300;
	const C = 2 * Math.PI * R;
	return (
		<AbsoluteFill>
			<GradientField colors={p.grad} speed={1} />
			<div style={{position: 'absolute', left: 140, top: 170}}>
				<Letters text="You fixed" at={0} size={100} color={p.fg} />
			</div>
			<div style={{position: 'absolute', left: 130, top: 300}}>
				<Counter to={fixed} at={b(0.5)} dur={b(2)} size={300} color={p.fg} />
			</div>
			<div style={{position: 'absolute', left: 140, top: 600, width: 760}}>
				<Letters text={`of the ${found.toLocaleString('en-US')} issues Akto found.`} at={b(2.5)} size={60} color={p.fg} stagger={0.4} from="pop" style={{...body, flexWrap: 'wrap'}} />
				<Letters text={pct >= 80 ? 'Attackers had a rough year.' : 'Steady progress, all year long.'} at={b(5)} size={60} color={p.accent} stagger={0.4} from="pop" style={{...body, marginTop: 24}} />
			</div>
			<div style={{position: 'absolute', left: 1420 - R - 40, top: 540 - R - 40, width: 2 * R + 80, height: 2 * R + 80, transform: `scale(${1 + 0.06 * Math.sin(land * Math.PI)}) rotate(${(1 - spring({frame: f, fps: FPS, config: {damping: 14}})) * -40}deg)`}}>
				<svg width={2 * R + 80} height={2 * R + 80}>
					<circle cx={R + 40} cy={R + 40} r={R} fill="none" stroke={p.fg} strokeOpacity={0.15} strokeWidth={56} />
					<circle cx={R + 40} cy={R + 40} r={R} fill="none" stroke={p.accent} strokeWidth={56} strokeLinecap="round" strokeDasharray={`${C * fill} ${C}`} transform={`rotate(-90 ${R + 40} ${R + 40})`} />
				</svg>
				<AbsoluteFill style={{display: 'grid', placeItems: 'center'}}>
					<div style={{...display, fontSize: 210, color: p.fg, fontVariantNumeric: 'tabular-nums'}}>{Math.round(fill * 100)}%</div>
				</AbsoluteFill>
			</div>
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ top five: lines fly in, then number one takes over
export const Top: React.FC<{product: ProductKey; alt?: boolean; lead: string; items: Ranked}> = ({product, alt, lead, items}) => {
	const f = useCurrentFrame();
	const p = pal(product, alt);
	const focus = interpolate(f, [b(5.5), b(6.2)], [0, 1], {...clamp, easing: outExpo});
	return (
		<AbsoluteFill>
			<GradientField colors={p.grad} speed={0.9} />
			<div style={{position: 'absolute', left: 140, top: 90}}>
				<Letters text={lead} at={0} size={84} color={p.fg} stagger={0.5} />
			</div>
			{items.map((it, i) => {
				const at = b(1 + i * 0.8);
				const s = spring({frame: f - at, fps: FPS, config: {damping: 12, stiffness: 200}});
				const dir = i % 2 ? 1 : -1;
				const one = i === 0;
				const scale = one ? 1 + focus * 0.22 : 1 - focus * 0.08;
				return (
					<div
						key={i}
						style={{
							position: 'absolute',
							left: 140,
							top: 250 + i * 150 + (one ? 0 : focus * 40),
							display: 'flex',
							alignItems: 'baseline',
							gap: 40,
							opacity: f < at ? 0 : one ? 1 : 1 - focus * 0.55,
							transform: `translateX(${dir * (1 - s) * 900}px) skewX(${dir * (1 - s) * -20}deg) scale(${scale})`,
							transformOrigin: 'left center',
						}}
					>
						<div style={{...display, width: 110, fontSize: 130, color: 'transparent', WebkitTextStroke: `4px ${one ? p.accent : p.fg}`}}>{i + 1}</div>
						<div style={{...display, fontSize: fitSize(it.label, 1000, 96), color: one ? p.accent : p.fg, whiteSpace: 'nowrap'}}>{it.label}</div>
						<div style={{...body, fontSize: 44, color: p.fg, opacity: 0.75}}>{fmt(it.value)}</div>
					</div>
				);
			})}
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ montage: full-screen numbers, each pushing the last one up
export const Montage: React.FC<{product: ProductKey; lead: string; items: MontageItem[]; bars: number}> = ({product, lead, items, bars}) => {
	const f = useCurrentFrame();
	const w = WORLDS[product];
	const per = b((bars * 4) / items.length);
	const colors = [w.main.solid, w.pops[1], w.pops[2], w.pops[3], w.alt.solid].filter((c, i, a) => a.indexOf(c) === i);
	const cur = Math.min(items.length - 1, Math.max(0, Math.floor(f / per)));
	const curBg = colors[cur % colors.length];
	const arrowColor = colors.find((c, k) => k !== cur % colors.length && c !== curBg && onColor(c) !== onColor(curBg)) ?? (onColor(curBg) === K.ink ? K.violet : K.butter);
	const hop = spring({frame: f - cur * per, fps: FPS, config: {damping: 10, stiffness: 160}});
	return (
		<AbsoluteFill style={{overflow: 'hidden', background: colors[0]}}>
			{items.map((it, i) => {
				const at = i * per;
				const push = interpolate(f, [at - 7, at], [1, 0], {...clamp, easing: Easing.bezier(0.6, 0, 0.2, 1)});
				const out = i < items.length - 1 ? interpolate(f, [at + per - 7, at + per], [0, 1], {...clamp, easing: Easing.bezier(0.6, 0, 0.2, 1)}) : 0;
				if (f < at - 7 || (i < items.length - 1 && f > at + per)) return null;
				const bg = colors[i % colors.length];
				const fg = onColor(bg);
				const str = typeof it.value === 'number' ? it.value.toLocaleString('en-US') : it.value;
				const size = typeof it.value === 'number' ? fitSize(str, 1600, 420, 0.6) : fitSize(str, 1600, 260, 0.56);
				return (
					<AbsoluteFill key={i} style={{background: bg, transform: `translateY(${(i === 0 ? 0 : push * 100) - out * 30}%)`, borderRadius: push > 0 ? 60 : 0}}>
						<div style={{position: 'absolute', left: 140, top: 330}}>
							{typeof it.value === 'number' ? (
								<Counter to={it.value} at={at} dur={12} size={size} color={fg} />
							) : (
								<div style={{...display, fontSize: size, color: fg}}>{str}</div>
							)}
							<Letters text={it.label} at={at + 5} size={72} color={fg} stagger={0.35} from="pop" style={{...body, marginTop: 24}} />
						</div>
						<div style={{position: 'absolute', left: 140, top: 110}}>
							<div style={{...body, fontSize: 52, color: fg, opacity: 0.8}}>{lead}</div>
						</div>
						<div style={{position: 'absolute', right: 140, top: 110, ...display, fontSize: 52, color: fg, opacity: 0.8}}>
							{i + 1}/{items.length}
						</div>
					</AbsoluteFill>
				);
			})}
			<Arrows3D arrows={[{color: arrowColor, x: 32, y: -4 + (1 - hop) * -20, z: -20, s: 0.9, ry: 0.5 + cur * 1.3 + hop * 0.6 + f * 0.01, rx: 0.3, rz: -0.3 + (1 - hop) * 0.8}]} />
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ shadow AI: a flashlight finds what was hiding
export const Shadow: React.FC<{product: ProductKey; value: number; total: number}> = ({value, total}) => {
	const f = useCurrentFrame();
	const n = Math.min(60, Math.max(total, value));
	const lightsOn = interpolate(f, [b(4), b(4) + 6], [0, 1], clamp);
	const lx = 960 + Math.sin(f / 9) * 620;
	const ly = 520 + Math.cos(f / 7) * 260;
	const shadowIdx = new Set(Array.from({length: n}, (_, i) => i).sort((a, c) => random(`s${a}`) - random(`s${c}`)).slice(0, Math.min(value, n)));
	const mask = `radial-gradient(circle 300px at ${lx}px ${ly}px, #000 0%, #000 55%, transparent 100%)`;
	return (
		<AbsoluteFill style={{background: '#08041A'}}>
			<AbsoluteFill style={{WebkitMaskImage: lightsOn >= 1 ? undefined : mask, maskImage: lightsOn >= 1 ? undefined : mask}}>
				{Array.from({length: n}, (_, i) => {
					const cols = 12;
					const x = 1060 + (i % cols) * 66 - (Math.floor(i / cols) % 2) * 33;
					const y = 290 + Math.floor(i / cols) * 130 + random(`y${i}`) * 30;
					const isShadow = shadowIdx.has(i);
					const glow = isShadow && lightsOn > 0 ? 1 : 0;
					return (
						<div
							key={i}
							style={{
								position: 'absolute',
								left: x - 80,
								top: y,
								width: 46,
								height: 46,
								borderRadius: 23,
								background: isShadow ? K.coral : '#9B8CFF',
								opacity: isShadow ? 1 : 0.55 - lightsOn * 0.35,
								boxShadow: glow ? `0 0 ${24 + 16 * Math.sin(f / 4)}px ${K.coral}` : undefined,
								transform: `scale(${isShadow && lightsOn ? 1.2 : 1})`,
							}}
						/>
					);
				})}
			</AbsoluteFill>
			<div style={{position: 'absolute', left: 140, top: 120}}>
				<Letters text="Some of them were hiding." at={0} size={84} color={K.white} stagger={0.5} />
			</div>
			<div style={{position: 'absolute', left: 130, top: 300, opacity: lightsOn}}>
				<Counter to={value} at={b(4.2)} dur={10} size={420} color={K.coral} />
			</div>
			<div style={{position: 'absolute', left: 140, top: 720, width: 760}}>
				<Letters text="were shadow AI nobody had signed off on." at={b(5)} size={56} color={K.white} stagger={0.35} from="pop" style={{...body, flexWrap: 'wrap'}} />
				<Letters text="Now they're on the radar." at={b(6.2)} size={56} color={K.butter} stagger={0.35} from="pop" style={{...body, marginTop: 16}} />
			</div>
		</AbsoluteFill>
	);
};
