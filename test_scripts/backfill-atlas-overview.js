const target = db;
if (!/^\d+$/.test(target.getName())) throw new Error("Select the numeric account database before running this migration");
const context = { contextSource: "ENDPOINT" };
const missing = { ...context, overviewBehaviour: { $not: { $type: "string" } } };
const found = { $regexFind: { input: { $ifNull: ["$metadata", ""] }, regex: 'behaviour"?\\s*:\\s*"([a-z_]+)"', options: "i" } };
const behaviour = { $let: { vars: { m: found }, in: { $ifNull: [{ $arrayElemAt: [{ $ifNull: ["$$m.captures", []] }, 0] }, ""] } } };
const cursor = target.malicious_events.find(missing, { _id: 1 }).batchSize(500);
let ids = [];
let updated = 0;
function flush() {
    if (!ids.length) return;
    const result = target.malicious_events.updateMany({ ...missing, _id: { $in: ids } }, [{ $set: { overviewBehaviour: behaviour } }]);
    updated += result.modifiedCount;
    ids = [];
}
try {
    while (cursor.hasNext()) {
        ids.push(cursor.next()._id);
        if (ids.length === 500) flush();
    }
    flush();
} finally {
    cursor.close();
}
if (target.malicious_events.find(missing, { _id: 1 }).limit(1).hasNext()) {
    throw new Error("Backfill incomplete; overview index was not created");
}
const key = { contextSource: 1, detectedAt: -1, host: 1, actor: 1, filterId: 1, latestApiEndpoint: 1, severity: 1, status: 1, caseOwner: 1, firstTriagedAt: 1, jiraTicketUrl: 1, overviewBehaviour: 1 };
target.malicious_events.createIndex(key, { name: "idx_atlas_overview_v1", partialFilterExpression: context });
print(JSON.stringify({ database: target.getName(), updated, index: "idx_atlas_overview_v1" }));
