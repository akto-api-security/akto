import React from 'react';
import {Easing, interpolate, random, spring, useCurrentFrame} from 'remotion';
import {FONT as font} from './assets';
import {BEAT, FPS} from './music';

export {font};
export const clamp = {extrapolateLeft: 'clamp', extrapolateRight: 'clamp'} as const;
export const outExpo = Easing.bezier(0.16, 1, 0.3, 1);
export const inExpo = Easing.bezier(0.7, 0, 0.84, 0);

export const K = {
	violet: '#6200EA',
	violetDeep: '#2A0080',
	coral: '#FF6B4A',
	butter: '#FFD84D',
	lilac: '#E4DBFF',
	ink: '#170B36',
	pink: '#FF9FD6',
	white: '#FFFFFF',
};

export const display: React.CSSProperties = {fontFamily: font, fontWeight: 800, letterSpacing: '-0.05em', lineHeight: 0.88};
export const body: React.CSSProperties = {fontFamily: font, fontWeight: 700, letterSpacing: '-0.025em', lineHeight: 1.1};

/** Font size that makes `text` roughly `maxW` wide in the display face. */
export const fitSize = (text: string, maxW: number, max: number, k = 0.57) => Math.min(max, maxW / Math.max(1, text.length * k));

/** Decaying camera shake after each hit frame. */
export const useShake = (hits: number[], amp = 14) => {
	const f = useCurrentFrame();
	let x = 0;
	let y = 0;
	for (const h of hits) {
		const t = f - h;
		if (t < 0 || t > 12) continue;
		const d = Math.exp(-t / 3.5) * amp;
		x += (random(`sx${h}${t}`) - 0.5) * 2 * d;
		y += (random(`sy${h}${t}`) - 0.5) * 2 * d;
	}
	return `translate(${x}px, ${y}px)`;
};

/** 1 on each musical beat, decaying before the next. `offset` is the frame of beat 0. */
export const usePulse = (offset: number, decay = 5) => {
	const b = (useCurrentFrame() - offset) / BEAT;
	return b < 0 ? 0 : Math.exp(-(b - Math.floor(b)) * decay);
};

type LettersProps = {
	text: string;
	at: number;
	size: number;
	color: string;
	stagger?: number;
	from?: 'below' | 'right' | 'pop';
	reverse?: boolean; // last letter lands first
	outline?: boolean;
	style?: React.CSSProperties;
};

/** Kinetic type: every letter springs in on its own, with overshoot. */
export const Letters: React.FC<LettersProps> = ({text, at, size, color, stagger = 1.1, from = 'below', reverse = false, outline = false, style}) => {
	const f = useCurrentFrame();
	const chars = [...text];
	const words: {c: string; i: number}[][] = [[]];
	chars.forEach((c, i) => (c === ' ' ? words.push([]) : words[words.length - 1].push({c, i})));
	const letter = ({c, i}: {c: string; i: number}) => {
		const order = reverse ? chars.length - 1 - i : i;
		const t = f - at - order * stagger;
		const p = spring({frame: t, fps: FPS, config: {damping: 11, stiffness: 190, mass: 0.6}});
		const tf =
			from === 'below'
				? `translateY(${(1 - p) * 0.8}em) rotate(${(1 - p) * 14}deg)`
				: from === 'right'
					? `translateX(${(1 - p) * 1.6}em) skewX(${(1 - p) * -25}deg)`
					: `scale(${p})`;
		return (
			<span
				key={i}
				style={{
					display: 'inline-block',
					transform: tf,
					transformOrigin: '50% 90%',
					opacity: t < 0 ? 0 : 1,
					color: outline ? 'transparent' : color,
					WebkitTextStroke: outline ? `${Math.max(2, size * 0.022)}px ${color}` : undefined,
				}}
			>
				{c}
			</span>
		);
	};
	return (
		<div style={{...display, fontSize: size, display: 'flex', columnGap: '0.24em', ...style}}>
			{words.map((w, k) => (
				<span key={k} style={{display: 'inline-flex', whiteSpace: 'nowrap'}}>
					{w.map(letter)}
				</span>
			))}
		</div>
	);
};

/** A number that counts up and lands with a bump. */
export const Counter: React.FC<{to: number; at: number; dur: number; size: number; color: string; style?: React.CSSProperties}> = ({to, at, dur, size, color, style}) => {
	const f = useCurrentFrame();
	const p = interpolate(f - at, [0, dur], [0, 1], {...clamp, easing: Easing.bezier(0.3, 0, 0.2, 1)});
	const land = spring({frame: f - at - dur, fps: FPS, config: {damping: 8, stiffness: 300}});
	const bump = f - at >= dur ? 1 + 0.07 * Math.sin(land * Math.PI) : 1;
	if (f < at) return null;
	return (
		<div style={{...display, fontSize: size, color, fontVariantNumeric: 'tabular-nums', letterSpacing: '-0.06em', transform: `scale(${bump})`, transformOrigin: 'left center', ...style}}>
			{Math.round(to * p).toLocaleString('en-US')}
		</div>
	);
};
