import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Player } from '@remotion/player';
import { Rewind } from './video/Rewind';
import { buildTimeline } from './video/plan';
import { FPS } from './video/music';
import fetchRewindData from './fetchRewindData';
import './RewindOverlay.css';

// A few silent samples: playing them tells us whether the browser lets this page start sound on its own.
const SILENCE = 'data:audio/wav;base64,UklGRiwAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQgAAACAgICAgICAgA==';
const canAutoplaySound = () => {
    try {
        const probe = new Audio(SILENCE);
        const p = probe.play();
        return p && p.then ? p.then(() => { probe.pause(); return true; }, () => false) : Promise.resolve(true);
    } catch (e) {
        return Promise.resolve(false);
    }
};

const RewindOverlay = ({ categories, onClose }) => {
    const [data, setData] = useState(null);
    // loading | empty | failed | ready (waiting for a tap to start, when the browser blocks sound) | playing | ended
    const [status, setStatus] = useState('loading');
    const player = useRef(null);

    useEffect(() => {
        let live = true;
        const abort = new AbortController();
        Promise.all([
            fetchRewindData(categories, abort.signal),
            // measure and draw text only once the display face is ready
            document.fonts ? document.fonts.load("800 100px 'Bricolage Grotesque'").catch(() => null) : null,
            canAutoplaySound(),
        ])
            .then(([rewindData, , autoplay]) => {
                if (!live) return;
                if (!rewindData) return setStatus('empty');
                setData(rewindData);
                setStatus(autoplay ? 'playing' : 'ready');
            })
            .catch(() => live && setStatus('failed'));
        return () => { live = false; abort.abort(); };
        // eslint-disable-next-line react-hooks/exhaustive-deps
    }, []); // load once per open

    // the chat launcher would sit on top of the Rewind
    useEffect(() => {
        window?.Intercom?.('update', { hide_default_launcher: true });
        return () => window?.Intercom?.('update', { hide_default_launcher: false });
    }, []);

    useEffect(() => {
        const onKey = (e) => { if (e.key === 'Escape') onClose(); };
        document.addEventListener('keydown', onKey);
        return () => document.removeEventListener('keydown', onKey);
    }, [onClose]);

    // once the player exists: start it if allowed, and hold on the final card when it ends
    const attach = useCallback((p) => {
        player.current = p;
        if (!p) return;
        p.addEventListener('ended', () => setStatus('ended'));
    }, []);
    useEffect(() => {
        if (status === 'playing' && player.current && !player.current.isPlaying()) player.current.play();
    }, [status, data]);

    // a click is a user gesture, so the player can unlock sound with it
    const start = (e) => {
        if (!player.current) return;
        if (status === 'ended') player.current.seekTo(0);
        player.current.play(e);
        setStatus('playing');
    };

    const durationInFrames = useMemo(() => (data ? buildTimeline(data).total : 1), [data]);
    const year = data?.year ?? '';

    return (
        <div className="akto-rewind-overlay" role="dialog" aria-modal="true" aria-label={`Your ${year} with Akto`}>
            <button className="akto-rewind-close" onClick={onClose} aria-label="Close">×</button>
            {data && (
                <div className="akto-rewind-stage">
                    <Player
                        ref={attach}
                        component={Rewind}
                        inputProps={data}
                        durationInFrames={durationInFrames}
                        fps={FPS}
                        compositionWidth={1920}
                        compositionHeight={1080}
                        style={{ width: '100%', height: '100%' }}
                        controls={false}
                        clickToPlay={false}
                        spaceKeyToPlayOrPause={false}
                        doubleClickToFullscreen={false}
                        moveToBeginningWhenEnded={false}
                        errorFallback={() => <div className="akto-rewind-status">Your Rewind stopped playing. Close this and try again in a moment.</div>}
                    />
                </div>
            )}
            {status === 'ready' && (
                <div className="akto-rewind-start">
                    <div className="akto-rewind-start-title">Your {year} with Akto</div>
                    <button className="akto-rewind-button" onClick={start} autoFocus>Start</button>
                </div>
            )}
            {status === 'ended' && (
                <div className="akto-rewind-actions">
                    <button className="akto-rewind-button" onClick={start} autoFocus>Watch again</button>
                    <button className="akto-rewind-button akto-rewind-button-quiet" onClick={onClose}>Close</button>
                </div>
            )}
            {!data && (
                <div className="akto-rewind-status">
                    {status === 'failed' ? "We couldn't load your Rewind. Close this and try again in a moment."
                        : status === 'empty' ? "There isn't enough activity on this account yet to rewind your year."
                        : 'Rewinding your year…'}
                </div>
            )}
        </div>
    );
};

export default RewindOverlay;
