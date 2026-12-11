// Pure helpers for the Recent activity tab, kept apart from the component so the grouping rules
// (the part that is easy to get subtly wrong) read on their own.
import func from "@/util/func"

export const ACTIVITY_WINDOW_DAYS = 7;
export const ACTIVITY_PAGE_SIZE = 20;
const DAY_MS = 24 * 60 * 60 * 1000;
const FALLBACK_TITLE_CHARS = 60;

const dayStart = (ms) => {
    const d = new Date(ms);
    return new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
};

export function dayLabel(ms, nowMs = Date.now()) {
    const diffDays = Math.round((dayStart(nowMs) - dayStart(ms)) / DAY_MS);
    if (diffDays === 0) return "Today";
    if (diffDays === 1) return "Yesterday";
    return new Date(ms).toLocaleDateString("en-US", { weekday: "short", month: "short", day: "numeric" });
}

// Title of one entry: the model's title, else the start of its summary. Absent text (a non-admin,
// who is sent none) gives null so the caller shows its own placeholder instead of an invented title.
export function entryTitle(entry) {
    if (entry.title) return entry.title;
    if (entry.summary) return entry.summary.slice(0, FALLBACK_TITLE_CHARS);
    return null;
}

// Newest-first entries -> days -> conversations. Consecutive entries of one session inside a day
// fold into a single conversation (the newest is its head, the rest are its earlier turns), so a
// long back-and-forth reads as one item. A session id is the only thing that folds entries; ones
// without it never merge.
export function groupActivity(entries, nowMs = Date.now()) {
    const days = [];
    for (const entry of entries) {
        const key = dayStart(entry.latestTs);
        let day = days[days.length - 1];
        if (!day || day.key !== key) {
            day = { key, label: dayLabel(entry.latestTs, nowMs), conversations: [] };
            days.push(day);
        }
        const last = day.conversations[day.conversations.length - 1];
        if (last && entry.sessionIdentifier && last.head.sessionIdentifier === entry.sessionIdentifier) {
            last.earlier.push(entry);
        } else {
            day.conversations.push({ head: entry, earlier: [] });
        }
    }
    return days;
}

// Whether a conversation had a guardrail hit on any of its turns, and the policies that fired. The
// head row stands for the whole folded conversation, so a hit on an earlier turn must still show
// there rather than hide behind "+N more turns".
export function conversationGuardrail(conversation) {
    const turns = [conversation.head, ...conversation.earlier];
    const flagged = turns.filter((e) => e.guardrailViolated);
    const policies = [...new Set(flagged.flatMap((e) => e.guardrailPolicies || []))];
    return { violated: flagged.length > 0, policies };
}

// Window sent to the API: the last ACTIVITY_WINDOW_DAYS ending now, in epoch seconds.
export function activityWindow(nowMs = Date.now()) {
    const endTime = Math.floor(nowMs / 1000);
    const stTime = func.isDemoAccount() ? 500: ACTIVITY_WINDOW_DAYS
    return { startTime: endTime - stTime * 86400, endTime };
}

// The window SessionFlyout loads a session's traces in: a day either side of the cited trace,
// never past now (the API rejects nothing here, but a future "until" only widens the query).
export function sessionWindow(timestampMs, nowMs = Date.now()) {
    const since = Math.floor((timestampMs - DAY_MS) / 1000);
    const until = Math.floor(Math.min(timestampMs + DAY_MS, nowMs) / 1000);
    return { since, until };
}
