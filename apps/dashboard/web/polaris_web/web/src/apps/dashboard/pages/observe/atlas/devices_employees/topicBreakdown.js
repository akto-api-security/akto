import { platformColors } from "../../agent_discovery/inventory/inventoryUtils";

// Slices the chart names before the rest are folded into one grey "Other". The shared palette has
// exactly this many colours, so no two named slices ever share one.
export const MAX_SLICES = 6;
export const OTHER_LABEL = "Other topics";

const positive = (n) => (typeof n === "number" && Number.isFinite(n) && n > 0 ? n : 0);
const byCountThenName = (a, b) => b.count - a.count || a.name.localeCompare(b.name);

// topicHierarchy is topic -> (sub-topic -> query count). Topics with no counted queries are dropped:
// they carry no weight, and a legacy array-shaped entry has no counts at all.
export function topicRows(topicHierarchy) {
    const rows = Object.entries(topicHierarchy || {})
        .map(([name, subs]) => {
            const subTopics = subs && typeof subs === "object" && !Array.isArray(subs)
                ? Object.entries(subs).map(([sub, n]) => ({ name: sub, count: positive(n) })).filter((s) => s.count > 0).sort(byCountThenName)
                : [];
            return { name, subTopics, count: subTopics.reduce((sum, s) => sum + s.count, 0) };
        })
        .filter((row) => row.count > 0)
        .sort(byCountThenName);
    const total = rows.reduce((sum, row) => sum + row.count, 0);
    // Colours go by rank, not by topic name, so a topic that happens to be called "Other" is not greyed out.
    const colors = platformColors([...rows.slice(0, MAX_SLICES).map((_, i) => ({ name: `rank${i}` })), { name: "Other" }]);
    return {
        total,
        rows: rows.map((row, i) => ({ ...row, share: row.count / total, color: i < MAX_SLICES ? colors[`rank${i}`] : colors.Other })),
    };
}

// The chart's slices, keyed by display name: the biggest topics, then everything else as one grey slice.
export function chartData(rows, label = (name) => name) {
    const data = {};
    rows.slice(0, MAX_SLICES).forEach((row) => { data[label(row.name)] = { text: row.count, color: row.color }; });
    const rest = rows.slice(MAX_SLICES);
    if (rest.length > 0) data[OTHER_LABEL] = { text: rest.reduce((sum, row) => sum + row.count, 0), color: rest[0].color };
    return data;
}

export const percentLabel = (share) => (share > 0 && share < 0.01 ? "<1%" : `${Math.round(share * 100)}%`);
