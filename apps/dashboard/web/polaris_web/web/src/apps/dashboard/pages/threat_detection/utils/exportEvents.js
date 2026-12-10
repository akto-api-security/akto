import { saveAs } from "file-saver";
import func from "@/util/func";
import { redactSampleDataByKeywords } from "./redactSampleData";
import { extractBehaviour, extractRuleViolated, parseStoredRiskScore } from "./formatUtils";
import { isAgenticSecurityCategory, isEndpointSecurityCategory } from "@/apps/main/labelHelper";

// Shared by GuardrailDetection.jsx, ThreatDetectionPage.jsx and ViolationsPage.jsx (old + new
// layout) so the JSON shape/redaction stays in one place instead of three copies.
function jsonRows(events, isAgenticOrAtlas) {
    return (events || []).map(ev => ({
        _id: ev.id,
        actor: ev.actor,
        category: ev.category,
        country: ev.country,
        detectedAt: { $numberLong: String(ev.timestamp ?? ev.detectedAt ?? 0) },
        eventType: ev.eventType,
        filterId: ev.filterId,
        latestApiCollectionId: ev.apiCollectionId || ev.latestApiCollectionId,
        latestApiEndpoint: ev.url || ev.latestApiEndpoint,
        latestApiIp: ev.ip || ev.latestApiIp,
        latestApiMethod: ev.method || ev.latestApiMethod,
        subCategory: ev.subCategory,
        type: ev.type,
        refId: ev.refId,
        severity: ev.severity,
        status: ev.status,
        host: ev.host,
        // Same category gating as the CSV export / SusDataTable.jsx's on-screen columns.
        ...(isAgenticOrAtlas
            ? {
                riskScore: parseStoredRiskScore(ev.metadata) ?? "",
                behaviour: extractBehaviour(ev.metadata) || "",
                ruleViolated: extractRuleViolated(ev.metadata) || "",
            }
            : { successfulExploit: ev.successfulExploit }),
        latestApiOrig:
            ev.payload != null || ev.latestApiOrig != null
                ? redactSampleDataByKeywords(ev.payload ?? ev.latestApiOrig)
                : ev.payload ?? ev.latestApiOrig,
        metadata: ev.metadata,
    }));
}

const BASE_CSV_HEADERS = [
    { text: "ID", value: "_id" },
    { text: "Severity", value: "severity" },
    { text: "Status", value: "status" },
    { text: "Actor", value: "actor" },
    { text: "Host", value: "host" },
    { text: "Endpoint", value: "latestApiEndpoint" },
    { text: "Method", value: "latestApiMethod" },
    { text: "Collection Id", value: "latestApiCollectionId" },
    { text: "Category", value: "category" },
    { text: "Sub Category", value: "subCategory" },
    { text: "Type", value: "type" },
    { text: "Policy", value: "filterId" },
];
// "Successful Exploit" is only ever populated for API Security; risk score / behaviour / rule
// violated only for Agentic (Argus) and Endpoint (Atlas) — same gating as SusDataTable.jsx's columns.
const API_SECURITY_CSV_HEADERS = [{ text: "Successful Exploit", value: "successfulExploit" }];
const AGENTIC_ATLAS_CSV_HEADERS = [
    { text: "Risk Score", value: "riskScore" },
    { text: "Behaviour", value: "behaviour" },
    { text: "Rule Violated", value: "ruleViolated" },
];
const TRAILING_CSV_HEADERS = [{ text: "Detected At", value: "detectedAt" }];

function csvHeaders() {
    const isAgenticOrAtlas = isAgenticSecurityCategory() || isEndpointSecurityCategory();
    return [
        ...BASE_CSV_HEADERS,
        ...(isAgenticOrAtlas ? AGENTIC_ATLAS_CSV_HEADERS : API_SECURITY_CSV_HEADERS),
        ...TRAILING_CSV_HEADERS,
    ];
}

function csvRows(events) {
    return (events || []).map(ev => ({
        _id: ev.id,
        severity: ev.severity,
        status: ev.status,
        actor: ev.actor,
        host: ev.host,
        latestApiEndpoint: ev.url || ev.latestApiEndpoint,
        latestApiMethod: ev.method || ev.latestApiMethod,
        latestApiCollectionId: ev.apiCollectionId || ev.latestApiCollectionId,
        category: ev.category,
        subCategory: ev.subCategory,
        type: ev.type,
        filterId: ev.filterId,
        successfulExploit: ev.successfulExploit,
        riskScore: parseStoredRiskScore(ev.metadata) ?? "",
        behaviour: extractBehaviour(ev.metadata) || "",
        ruleViolated: extractRuleViolated(ev.metadata) || "",
        detectedAt: func.prettifyEpoch(ev.timestamp || ev.detectedAt || 0),
    }));
}

export function createEventSerializer(format) {
    const headers = csvHeaders();
    const isAgenticOrAtlas = isAgenticSecurityCategory() || isEndpointSecurityCategory();
    let written = false;
    return {
        start: format === "csv" ? `\uFEFF${headers.map(h => func.csvCell(h.text)).join(",")}\r\n` : "[",
        page(events) {
            if (!events.length) return "";
            if (format === "csv") {
                return csvRows(events).map(row => headers.map(h => func.csvCell(func.extractCsvText(row[h.value]))).join(",")).join("\r\n") + "\r\n";
            }
            const chunk = jsonRows(events, isAgenticOrAtlas).map(row => JSON.stringify(row)).join(",\n");
            const prefix = written ? ",\n" : "";
            written = true;
            return prefix + chunk;
        },
        end: format === "csv" ? "" : "]",
    };
}

export function downloadMaliciousEventsAsCsv(events, fileName) {
    const serializer = createEventSerializer("csv");
    saveAs(new Blob([serializer.start, serializer.page(events || []), serializer.end], { type: "text/csv;charset=UTF-8" }), `${fileName}.csv`);
    func.setToast(true, false, "CSV exported successfully");
}
