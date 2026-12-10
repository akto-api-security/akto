// The Rewind opens from the header logo only while it is current: December of the year it
// covers, and January of the next. Outside that window the logo keeps its usual behaviour.
export const REWIND_YEAR = 2026;

export const isRewindSeason = (now = new Date()) =>
    (now.getFullYear() === REWIND_YEAR && now.getMonth() === 11) ||
    (now.getFullYear() === REWIND_YEAR + 1 && now.getMonth() === 0);
