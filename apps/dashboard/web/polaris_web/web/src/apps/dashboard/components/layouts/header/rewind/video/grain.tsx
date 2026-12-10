import React, {useState} from 'react';
import {AbsoluteFill, Img, random, useCurrentFrame} from 'remotion';
import {ASSETS} from './assets';

/** Film grain over everything, re-shuffled every couple of frames. Optional: if the image fails, the video plays without it. */
export const Grain: React.FC<{opacity?: number}> = ({opacity = 0.22}) => {
	const [failed, setFailed] = useState(false);
	const step = Math.floor(useCurrentFrame() / 2);
	const x = Math.round(random(`gx${step}`) * 400);
	const y = Math.round(random(`gy${step}`) * 300);
	if (failed) return null;
	return (
		<AbsoluteFill style={{pointerEvents: 'none', mixBlendMode: 'overlay', opacity, overflow: 'hidden'}}>
			<Img src={ASSETS.grain} style={{position: 'absolute', left: -x, top: -y, width: 2400, height: 1400, imageRendering: 'pixelated'}} onError={() => setFailed(true)} />
		</AbsoluteFill>
	);
};
