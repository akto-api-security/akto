import React from 'react';
import {AbsoluteFill, Easing, interpolate, random, spring, useCurrentFrame} from 'remotion';
import {Arrows3D, GradientField} from './gl';
import {BEAT, FPS, bf} from './music';
import {K, Letters, body, clamp, display, fitSize, inExpo, useShake, usePulse} from './type';

// ------------------------------------------------------------------ A: 2026 + 3D arrow
export const Opening: React.FC<{year: number}> = ({year}) => {
	const f = useCurrentFrame();
	const digits = String(year).split('');
	const shake = useShake([bf(0), bf(1), bf(2), bf(3), bf(4)], 12);
	const pulse = usePulse(bf(0) - 0);
	// arrow: flies in from deep space, idles in the light, then rushes the camera
	const fly = interpolate(f, [0, bf(4)], [0, 1], {...clamp, easing: Easing.bezier(0.15, 0.85, 0.25, 1)});
	const rush = interpolate(f, [bf(7), bf(8)], [0, 1], {...clamp, easing: inExpo});
	const idle = f > bf(4) ? Math.sin((f - bf(4)) / 14) : 0;
	const arrow = {
		color: K.coral,
		z: interpolate(fly, [0, 1], [-900, 0]) + rush * 96,
		x: interpolate(fly, [0, 1], [-60, 0]) * (1 - rush),
		y: interpolate(fly, [0, 1], [40, 0]) + pulse * 0.6 * (1 - rush),
		ry: (interpolate(fly, [0, 1], [Math.PI * 5, 0.35]) + idle * 0.3) * (1 - rush),
		rx: (0.25 + idle * 0.08) * (1 - rush),
		rz: -0.2 + interpolate(fly, [0, 1], [1.2, 0]),
		s: 1.25,
	};
	const outlined = f > bf(4);
	const grow = interpolate(f, [bf(4), bf(8)], [1, 1.12], clamp);
	return (
		<AbsoluteFill style={{transform: shake}}>
			<GradientField colors={['#2A0080', K.violet, K.coral, K.pink]} />
			<AbsoluteFill style={{display: 'flex', flexDirection: 'row', justifyContent: 'center', alignItems: 'center', gap: 10, transform: `translateY(-40px) scale(${grow})`}}>
				{digits.map((d, i) => {
					const t = f - bf(i);
					const s = spring({frame: t, fps: FPS, config: {damping: 10, stiffness: 260, mass: 0.7}});
					return (
						<div
							key={i}
							style={{
								...display,
								fontSize: 560,
								opacity: t < 0 ? 0 : 1,
								color: outlined ? 'transparent' : K.white,
								WebkitTextStroke: outlined ? `8px ${K.white}` : undefined,
								transform: `scale(${interpolate(s, [0, 1], [2.2, 1])}) rotate(${(1 - s) * (i % 2 ? 12 : -12)}deg)`,
							}}
						>
							{d}
						</div>
					);
				})}
			</AbsoluteFill>
			<Arrows3D arrows={[arrow]} />
			<div style={{position: 'absolute', left: 0, right: 0, bottom: 110, display: 'flex', justifyContent: 'center', opacity: 1 - rush}}>
				<Letters text="Your year with Akto" at={bf(5)} size={84} color={K.white} />
			</div>
			<AbsoluteFill style={{background: K.coral, opacity: interpolate(f, [bf(8) - 3, bf(8)], [0, 1], clamp)}} />
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ B: one word per beat
export const Words: React.FC<{client: string}> = ({client}) => {
	const f = useCurrentFrame();
	const words = ['Hey', `${client},`, "let's", 'rewind'];
	const i = Math.min(words.length - 1, Math.floor(f / BEAT));
	const at = Math.round(i * BEAT);
	const w = words[i];
	const size = fitSize(w, 1700, 640);
	const s = spring({frame: f - at, fps: FPS, config: {damping: 12, stiffness: 240}});
	const shake = useShake([0, bf(9) - bf(8), bf(10) - bf(8)], 10);
	const isRewind = w === 'rewind';
	return (
		<AbsoluteFill style={{transform: shake}}>
			<GradientField colors={[K.coral, '#FF8A6F', K.butter, K.pink]} speed={1.6} />
			<AbsoluteFill style={{display: 'grid', placeItems: 'center'}}>
				{isRewind ? (
					<div style={{position: 'relative'}}>
						<Letters key="rw" text={w} at={at} size={size} color={K.ink} from="right" reverse stagger={1.4} />
						<div style={{position: 'absolute', left: -40, top: -140, ...body, fontSize: 90, color: K.ink, opacity: interpolate(f - at - 6, [0, 6], [0, 1], clamp), transform: `translateX(${-((f - at) * 8) % 60}px)`}}>
							◀◀
						</div>
					</div>
				) : (
					<div key={w} style={{...display, fontSize: size, color: K.ink, transform: `scale(${interpolate(s, [0, 1], [1.35, 1])}) rotate(${(1 - s) * -5}deg)`}}>
						{w}
					</div>
				)}
			</AbsoluteFill>
		</AbsoluteFill>
	);
};

// ------------------------------------------------------------------ C: VHS rewind through the months
const MONTHS = ['December', 'November', 'October', 'September', 'August', 'July', 'June', 'May', 'April', 'March', 'February', 'January'];
export const Rewinding: React.FC<{year: number}> = ({year}) => {
	const f = useCurrentFrame();
	const start = Math.round(BEAT * 0.25);
	const end = Math.round(BEAT * 3.2);
	const p = interpolate(f, [start, end], [0, 1], {...clamp, easing: Easing.bezier(0.45, 0, 0.6, 1)});
	const k = Math.min(11, Math.floor(p * 11.999));
	const m = MONTHS[k];
	const landed = f >= end;
	const size = fitSize('September', 1600, 330);
	const jitter = landed ? 0 : 1;
	const bands = [0, 1, 2, 3, 4];
	const dayOfYear = Math.round(interpolate(p, [0, 1], [365, 1]));
	const date = new Date(Date.UTC(year, 0, dayOfYear));
	const label = date.toLocaleDateString('en-US', {month: 'short', day: 'numeric', timeZone: 'UTC'});
	return (
		<AbsoluteFill style={{background: K.ink, overflow: 'hidden'}}>
			<AbsoluteFill style={{display: 'grid', placeItems: 'center'}}>
				<div style={{position: 'relative', width: 1800, height: size * 1.1}}>
					{bands.map((b) => {
						const hit = random(`h${b}${Math.floor(f / 2)}`) < 0.35;
						const off = hit ? (random(`b${b}${Math.floor(f / 2)}`) - 0.5) * 50 * jitter : 0;
						return (
							<div key={b} style={{position: 'absolute', inset: 0, clipPath: `inset(${b * 20}% 0 ${100 - (b + 1) * 20}% 0)`, transform: `translateX(${off}px)`}}>
								<div style={{...display, fontSize: size, color: K.white, textAlign: 'center', textShadow: landed ? undefined : `-8px 0 0 ${K.coral}, 8px 0 0 #4DE3FF`}}>{m}</div>
							</div>
						);
					})}
				</div>
			</AbsoluteFill>
			<div style={{position: 'absolute', left: 120, top: 90, ...body, fontSize: 56, color: K.white, display: 'flex', gap: 22, alignItems: 'center'}}>
				<span style={{opacity: Math.floor(f / 6) % 2 || landed ? 1 : 0.35}}>◀◀</span> Rewinding {year}
			</div>
			<div style={{position: 'absolute', right: 120, top: 90, ...body, fontSize: 56, color: K.white, fontVariantNumeric: 'tabular-nums'}}>{label}</div>
			<div style={{position: 'absolute', left: 120, right: 120, bottom: 110, height: 14, background: '#ffffff33', borderRadius: 7}}>
				<div style={{width: `${(1 - p) * 100}%`, height: '100%', background: K.butter, borderRadius: 7}} />
			</div>
			<AbsoluteFill style={{background: 'repeating-linear-gradient(0deg, rgba(255,255,255,0.05) 0 2px, transparent 2px 5px)', opacity: landed ? 0.4 : 1}} />
			<AbsoluteFill style={{background: K.white, opacity: interpolate(f, [Math.round(BEAT * 4) - 3, Math.round(BEAT * 4)], [0, 1], clamp)}} />
		</AbsoluteFill>
	);
};

