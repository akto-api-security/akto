// Compliance is applied to individual events before grouping. Grid offsets
// refer to groups, so each aggregation must start at raw event zero.
export async function loadReportEvents(fetchPage) {
    const events = [];
    const seen = new Set();
    let offset = 0;
    let expected;
    do {
        const page = await fetchPage(offset, 500);
        if (!Array.isArray(page?.maliciousEvents)) throw new Error("Invalid event response");
        expected ??= page.total ?? page.maliciousEvents.length;
        const before = events.length;
        for (const event of page.maliciousEvents) {
            if (event.id && seen.has(event.id)) continue;
            if (event.id) seen.add(event.id);
            events.push(event);
        }
        offset += page.maliciousEvents.length;
        if (events.length === before && expected > before) {
            throw new Error("Report pagination stopped before all events were loaded");
        }
    } while (offset < expected);
    if (events.length < expected) throw new Error("Incomplete report. Retry to refresh the results.");
    return events;
}
