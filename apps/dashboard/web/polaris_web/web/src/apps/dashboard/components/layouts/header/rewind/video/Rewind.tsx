import React from 'react';
import {AbsoluteFill, Audio, Sequence, interpolate} from 'remotion';
import {ASSETS} from './assets';
import {Grain} from './grain';
import type {RewindData} from './data';
import {Finale, PersonalityScene} from './end';
import {FPS} from './music';
import {barF, buildAudio, buildTimeline, type Scene} from './plan';
import {Calendar, Chapter, Count, Fixed, Montage, SeverityScene, Shadow, Top} from './stats';
import {Opening, Rewinding, Words} from './intro';
import {K} from './type';

const XFADE = 4; // audio crossfade frames at each jump

export const calculateRewindMetadata = ({props}: {props: RewindData}) => ({durationInFrames: buildTimeline(props).total, fps: FPS});

const SceneView: React.FC<{s: Scene; d: RewindData; personality: ReturnType<typeof buildTimeline>['personality']}> = ({s, d, personality}) => {
	switch (s.type) {
		case 'opening':
			return <Opening year={d.year} />;
		case 'words':
			return <Words client={d.client} />;
		case 'rewinding':
			return <Rewinding year={d.year} />;
		case 'chapter':
			return <Chapter product={s.product} index={s.index} count={s.count} bars={s.bars} />;
		case 'count':
			return <Count {...s} />;
		case 'calendar':
			return <Calendar {...s} year={d.year} />;
		case 'severity':
			return <SeverityScene {...s} />;
		case 'fixed':
			return <Fixed {...s} />;
		case 'top':
			return <Top {...s} />;
		case 'montage':
			return <Montage {...s} />;
		case 'shadow':
			return <Shadow {...s} />;
		case 'personality':
			return <PersonalityScene p={personality} />;
		case 'finale':
			return <Finale d={d} p={personality} />;
	}
};

export const Rewind: React.FC<RewindData> = (d) => {
	const {scenes, contentEnd, total, personality} = buildTimeline(d);
	const audio = buildAudio(contentEnd, total);
	return (
		<AbsoluteFill style={{background: K.ink}}>
			{scenes.map((s, i) => {
				const from = i === 0 ? 0 : barF(s.startBar);
				const end = scenes[i + 1] ? barF(scenes[i + 1].startBar) : total;
				return (
					<Sequence key={i} from={from} durationInFrames={end - from}>
						<SceneView s={s} d={d} personality={personality} />
					</Sequence>
				);
			})}
			<Grain opacity={0.14} />
			{!d.silent && audio.map((a, i) => {
				const head = i > 0 ? XFADE : 0;
				const tail = i < audio.length - 1 ? XFADE : 0;
				const len = a.frames + head + tail;
				return (
					<Sequence key={`a${i}`} from={a.from - head} durationInFrames={len}>
						<Audio
							src={ASSETS.music}
							startFrom={a.trackFrom - head}
							// in the live player, hold the picture while the music catches up instead of running silent
							pauseWhenBuffering
							volume={(f) => {
								const fadeIn = head ? interpolate(f, [0, head * 2], [0, 1], {extrapolateRight: 'clamp'}) : 1;
								const fadeOut = tail ? interpolate(f, [len - tail * 2, len], [1, 0], {extrapolateLeft: 'clamp'}) : interpolate(f, [len - 45, len], [1, 0], {extrapolateLeft: 'clamp'});
								return fadeIn * fadeOut;
							}}
						/>
					</Sequence>
				);
			})}
		</AbsoluteFill>
	);
};
