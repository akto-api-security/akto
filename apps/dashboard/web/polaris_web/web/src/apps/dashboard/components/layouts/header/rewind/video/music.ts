// "Upbeat Summer Pop" by PaulYudin (Pixabay Content License). 128 BPM.
// Bars: 0-8 intro hook, 8-12 breakdown, 12-28 first full section, 28-44 calmer verse,
// 44-46 break, 46-78 main section, 78+ outro.
export const MUSIC = {file: 'rewind-music-v4.mp3', beatSec: 0.46876, firstBeatSec: 0.065};
export const FPS = 30;
export const BEAT = MUSIC.beatSec * FPS; // ~14.06 frames
/** Video frame of beat n (fractional beats allowed). */
export const bf = (n: number) => Math.round((MUSIC.firstBeatSec + n * MUSIC.beatSec) * FPS);
