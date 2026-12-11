import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Player } from '@remotion/player';
import { prefetch } from 'remotion';
import { Rewind } from './video/Rewind';
import { buildTimeline } from './video/plan';
import { FPS } from './video/music';
import { ASSETS } from './video/assets';
import fetchRewindData from './fetchRewindData';
import { CATEGORY_API_SECURITY, CATEGORY_AGENTIC_SECURITY, CATEGORY_ENDPOINT_SECURITY, CATEGORY_DAST, CATEGORY_MCP_SECURITY, CATEGORY_GEN_AI } from '../../../../../main/labelHelper';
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

// The Rewind covers the product open in the header. Older categories map to the product that now covers them.
const PRODUCT_OF_CATEGORY = { [CATEGORY_MCP_SECURITY]: CATEGORY_AGENTIC_SECURITY, [CATEGORY_GEN_AI]: CATEGORY_AGENTIC_SECURITY };
const PRODUCT_NAME = { [CATEGORY_API_SECURITY]: 'API Security', [CATEGORY_AGENTIC_SECURITY]: 'Argus', [CATEGORY_ENDPOINT_SECURITY]: 'Atlas', [CATEGORY_DAST]: 'DAST' };

// Download the music (and grain) fully before playing: on a busy dashboard a streamed 5 MB track can fall
// behind the picture or not start at all. The player picks up the downloaded copy by its URL. Gives up
// waiting after maxWaitMs; playback then streams, and the video holds while the music buffers.
// Resolves to false when the music could not be downloaded at all.
const preloadMedia = (maxWaitMs) => {
    const loads = [ASSETS.music, ASSETS.grain].map((src) => prefetch(src, { method: 'blob-url' }));
    const ready = Promise.race([
        Promise.allSettled(loads.map((l) => l.waitUntilDone())).then(([music]) => music.status === 'fulfilled'),
        new Promise((resolve) => setTimeout(() => resolve(true), maxWaitMs)),
    ]);
    return { ready, free: () => loads.forEach((l) => l.free()) };
};

// the player holds the picture while the music buffers; music that never arrives would hold it for good
const STALL_MS = 5000;

// resolves after the browser has drawn twice, so the first frame (and its 3D setup) is on screen before playing
const afterPaint = () => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));

const RewindOverlay = ({ category, allowedCategories, onClose }) => {
    const product = PRODUCT_OF_CATEGORY[category] || category;
    // empty when the open product has no Rewind or this user can't open it
    const categories = PRODUCT_NAME[product] && (allowedCategories || []).includes(product) ? [product] : [];
    const [data, setData] = useState(null);
    // loading | unavailable | empty | failed | ready (waiting for a tap to start, when the browser blocks sound) | playing | ended
    const [status, setStatus] = useState(categories.length ? 'loading' : 'unavailable');
    // true once the music has failed: the Rewind then plays without it rather than freeze
    const [silent, setSilent] = useState(false);
    const silentRef = useRef(false);
    silentRef.current = silent;
    const player = useRef(null);
    const stage = useRef(null);

    useEffect(() => {
        if (!categories.length) return undefined;
        let live = true;
        const abort = new AbortController();
        const media = preloadMedia(60000);
        Promise.all([
            fetchRewindData(categories, abort.signal),
            media.ready,
            // measure and draw text only once the display face is ready
            document.fonts ? document.fonts.load("800 100px 'Bricolage Grotesque'").catch(() => null) : null,
        ])
            .then(async ([rewindData, musicLoaded]) => {
                if (!live) return;
                if (!rewindData) return setStatus('empty');
                // ask right before starting: some browsers allow sound only shortly after the click
                const autoplay = !musicLoaded || await canAutoplaySound();
                if (!live) return;
                if (!musicLoaded) setSilent(true);
                setData(rewindData);
                setStatus(autoplay ? 'playing' : 'ready');
            })
            .catch(() => live && setStatus('failed'));
        return () => { live = false; abort.abort(); media.free(); };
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
        if (status !== 'playing') return undefined;
        let live = true;
        let watchdog;
        afterPaint().then(() => {
            if (!live || !player.current) return;
            if (!player.current.isPlaying()) player.current.play();
            // if the browser still refused the music, start over from the Start card rather than play silent.
            // Refused means: fully loaded, the player running, yet no music, on two checks in a row. Music that
            // is still downloading or buffering is not a refusal (the player holds the picture for it).
            const refused = () => {
                const p = player.current;
                const tags = [...(stage.current?.querySelectorAll('audio') || [])];
                return p && !silentRef.current && p.isPlaying() && !document.hidden
                    && tags.some((a) => a.readyState >= 4) && !tags.some((a) => !a.paused && !a.muted);
            };
            watchdog = setTimeout(() => {
                if (!live || !refused()) return;
                watchdog = setTimeout(() => {
                    if (!live || !refused()) return;
                    player.current.pause();
                    player.current.seekTo(0);
                    setStatus('ready');
                }, 1500);
            }, 2000);
        });
        return () => { live = false; clearTimeout(watchdog); };
    }, [status, data]);

    // if the picture stops moving while it should be playing, the music is not coming: carry on without it
    useEffect(() => {
        if (status !== 'playing' || silent) return undefined;
        let last = -1;
        let since = Date.now();
        const timer = setInterval(() => {
            const p = player.current;
            if (!p || document.hidden || !p.isPlaying()) { since = Date.now(); return; }
            const frame = p.getCurrentFrame();
            if (frame !== last) { last = frame; since = Date.now(); return; }
            if (Date.now() - since < STALL_MS) return;
            console.info('[Rewind] music did not load, playing without it');
            setSilent(true);
        }, 500);
        return () => clearInterval(timer);
    }, [status, silent]);

    // a hidden tab stops drawing frames but not audio: pause with the tab and pick up again in sync
    useEffect(() => {
        if (status !== 'playing') return undefined;
        let pausedByTab = false;
        const onVisibility = () => {
            const p = player.current;
            if (!p) return;
            if (document.hidden && p.isPlaying()) {
                pausedByTab = true;
                p.pause();
            } else if (!document.hidden && pausedByTab) {
                pausedByTab = false;
                p.play();
            }
        };
        document.addEventListener('visibilitychange', onVisibility);
        return () => document.removeEventListener('visibilitychange', onVisibility);
    }, [status]);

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
                <div className="akto-rewind-stage" ref={stage}>
                    <Player
                        ref={attach}
                        component={Rewind}
                        inputProps={silent ? { ...data, silent } : data}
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
                        : status === 'unavailable' && PRODUCT_NAME[product] ? `Your role doesn't have access to ${PRODUCT_NAME[product]}, so there's no Rewind to show here.`
                        : status === 'unavailable' ? 'The Rewind covers API Security, Argus, Atlas and DAST. Switch to one of them and open it again.'
                        : status === 'empty' ? `There isn't enough ${PRODUCT_NAME[product]} activity on this account yet to rewind your year.`
                        : `Rewinding your year in ${PRODUCT_NAME[product]}…`}
                </div>
            )}
        </div>
    );
};

export default RewindOverlay;
