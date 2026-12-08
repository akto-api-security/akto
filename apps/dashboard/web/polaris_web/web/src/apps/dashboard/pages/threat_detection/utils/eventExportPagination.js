export const EVENT_EXPORT_LIMIT = 1000000;
export const EVENT_EXPORT_PAGE_SIZE = 2000;

export async function paginateEventExport(fetchPage, writePage, { signal, onProgress, rowLimit = EVENT_EXPORT_LIMIT, pageSize = EVENT_EXPORT_PAGE_SIZE } = {}) {
    let scanned = 0;
    let exported = 0;
    let total = null;
    while (scanned < rowLimit) {
        signal?.throwIfAborted();
        const limit = Math.min(pageSize, rowLimit - scanned);
        const page = await fetchPage(scanned, limit, signal);
        signal?.throwIfAborted();
        if (!Array.isArray(page?.events) || !Number.isInteger(page.scannedCount) || page.scannedCount < page.events.length || page.scannedCount > limit) {
            throw new Error("Invalid export response");
        }
        if (total === null && Number.isFinite(page.total)) total = page.total;
        if (page.scannedCount === 0) break;
        await writePage(page.events);
        scanned += page.scannedCount;
        exported += page.events.length;
        onProgress?.({ scanned, exported, total });
        if (page.scannedCount < limit) break;
    }
    return { exported, scanned, truncated: scanned === rowLimit && (total === null || total > scanned) };
}
