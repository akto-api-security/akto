import type {PersonalityKey, ProductKey} from './data';
import {K} from './type';

export type Palette = {grad: [string, string, string, string]; fg: string; accent: string; solid: string};
export type World = {name: string; main: Palette; alt: Palette; wall: {bg: string; fg: string; main: string; mainFg: string}; pops: string[]};

// One colour world per product: `main` for its first scene, `alt` alternates with it.
export const WORLDS: Record<ProductKey, World> = {
	api: {
		name: 'API Security',
		main: {grad: ['#2A0080', K.violet, '#8B3DFF', K.pink], fg: K.white, accent: K.butter, solid: K.violet},
		alt: {grad: [K.lilac, '#F3EFFF', '#C9B8FF', K.butter], fg: K.ink, accent: K.violet, solid: K.lilac},
		wall: {bg: K.lilac, fg: K.violet, main: K.violet, mainFg: K.white},
		pops: [K.violet, K.coral, K.butter, K.pink],
	},
	argus: {
		name: 'Argus',
		main: {grad: [K.coral, '#FF8A6F', K.butter, K.pink], fg: K.ink, accent: K.violet, solid: K.coral},
		alt: {grad: [K.ink, '#2A0080', K.coral, K.pink], fg: K.white, accent: K.coral, solid: K.ink},
		wall: {bg: '#FFE3DB', fg: K.coral, main: K.coral, mainFg: K.ink},
		pops: [K.coral, K.violet, K.butter, K.ink],
	},
	atlas: {
		name: 'Atlas',
		main: {grad: [K.butter, '#FFE680', '#FFC21F', K.pink], fg: K.ink, accent: K.violet, solid: K.butter},
		alt: {grad: [K.violet, '#2A0080', '#8B3DFF', K.butter], fg: K.white, accent: K.butter, solid: K.violet},
		wall: {bg: K.ink, fg: K.butter, main: K.butter, mainFg: K.ink},
		pops: [K.butter, K.violet, K.coral, K.pink],
	},
	dast: {
		name: 'DAST',
		main: {grad: ['#0B0620', K.ink, '#3D0299', K.coral], fg: K.white, accent: K.butter, solid: K.ink},
		alt: {grad: [K.lilac, '#F3EFFF', '#C9B8FF', K.coral], fg: K.ink, accent: K.violet, solid: K.lilac},
		wall: {bg: K.butter, fg: K.ink, main: K.ink, mainFg: K.white},
		pops: [K.ink, K.butter, K.coral, K.lilac],
	},
};

export const PERSONA: Record<PersonalityKey, Palette & {arrow: string}> = {
	fortress: {grad: ['#2A0080', K.violet, '#8B3DFF', K.pink], fg: K.white, accent: K.butter, solid: K.violet, arrow: K.butter},
	fixer: {grad: ['#0E8F63', '#3CCB92', '#A7F3D0', K.butter], fg: K.ink, accent: K.violet, solid: '#3CCB92', arrow: K.violet},
	hunter: {grad: [K.coral, '#FF8A6F', K.butter, K.pink], fg: K.ink, accent: K.violet, solid: K.coral, arrow: K.butter},
	explorer: {grad: [K.butter, '#FFE680', '#FFC21F', K.coral], fg: K.ink, accent: K.violet, solid: K.butter, arrow: K.coral},
	tamer: {grad: [K.pink, '#FFC2E6', '#C9B8FF', K.butter], fg: K.ink, accent: K.violet, solid: K.pink, arrow: K.violet},
};

export const lum = (hex: string) => {
	const n = parseInt(hex.slice(1), 16);
	return (0.299 * ((n >> 16) & 255) + 0.587 * ((n >> 8) & 255) + 0.114 * (n & 255)) / 255;
};
export const onColor = (bg: string) => (lum(bg) > 0.55 ? K.ink : K.white);
