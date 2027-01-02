import { isEndpointSecurityCategory, isAgenticSecurityCategory } from "@/apps/main/labelHelper";
import { getGuardrailRuleInfo } from "@/apps/dashboard/pages/threat_detection/constants/guardrailRuleDefinitions";
import { GUARDRAIL_REMEDIATION_MARKDOWN } from "@/apps/dashboard/pages/threat_detection/constants/guardrailDescriptions";
import { storedRemediationMarkdown } from "@/apps/dashboard/pages/threat_detection/utils/formatUtils";
import { buildEvidenceVulnerabilitySegments } from "@/apps/dashboard/pages/threat_detection/utils/evidenceHighlight";
import { getOwaspThreatsForRule } from "@/apps/dashboard/pages/guardrails/components/owaspConfig";
import func from "@/util/func";
import { breakdownText } from "./vulnerableApps/cveUtils";
// ─── Flyout detail helpers ───────────────────────────────────────────────────────

const VALUE_SECTION_LABELS = {
    Prompt: "Prompt",
    Tool: "Tool Call",
    Skill: "Skill",
    Config: "Config Value",
    Vulnerability: "Vulnerable Apps",
    LLM: "Flagged Content",
    Other: "Flagged Content",
};

// One line per app: name, version and how many CVEs it has by severity. The CVEs themselves are in the table, where each one links to its page.
function formatVulnerableApps(req) {
    const apps = Array.isArray(req?.apps) ? req.apps : [];
    return apps.map(app => {
        const split = breakdownText(app.severityCounts);
        return `${app.name} ${app.version}: ${app.cveCount} CVEs${split ? ` (${split})` : ""}`;
    }).join("\n");
}

function _parseAktoOuter(payloadStr) {
    if (!payloadStr) return null;
    try { return JSON.parse(payloadStr); } catch { return null; }
}

function _metaField(metadata, key) {
    if (!metadata || typeof metadata !== "string") return null;
    const m = metadata.match(new RegExp('(?:^|\\n)\\s*' + key + '\\s*:\\s*"((?:[^"\\\\]|\\\\.)*)"'));
    if (!m) return null;
    try { return JSON.parse('"' + m[1] + '"'); } catch (e) { return m[1]; }
}

function _parseJson(str) {
    if (!str) return null;
    try { return JSON.parse(str); } catch { return null; }
}

// Response-side reports append the validator verdict after the upstream body.
// Match the gateway's splitBlockReasonSuffix and leave other multiline bodies intact.
export function parseActivityResponse(raw) {
    const text = typeof raw === "string" ? raw : "";
    const separator = text.lastIndexOf("\n\n");
    if (separator !== -1) {
        const verdict = _parseJson(text.slice(separator + 2));
        if (verdict?.error?.data?.blocked_by === "policy_validator") {
            return { resp: verdict, responseText: text.slice(0, separator) };
        }
    }
    const resp = _parseJson(text);
    return { resp, responseText: resp?.error ? "" : text };
}

// Some events capture only the raw request body (e.g. {"messages":[...]}) instead of the
// {requestPayload, responsePayload, ...} envelope - that body itself is the request.
function _isBareRequestBody(outer) {
    return !!outer && typeof outer === "object" && !Array.isArray(outer)
        && !func.isSampleEnvelope(outer)
        && outer.request_body === undefined && outer.response_body === undefined;
}

function _requestFromOuter(outer) {
    return _parseJson(outer?.requestPayload) ?? (_isBareRequestBody(outer) ? outer : null);
}

// requestPayload.body / .evidence aren't always strings — some tool calls store them as an
// object (e.g. {toolName, toolArgs}). React crashes ("Objects are not valid as a React child")
// if that object is rendered directly in a <Text>, so coerce to a displayable string here,
// at the source, rather than in every place that consumes these fields.
export function coerceToText(value) {
    if (value == null) return null;
    if (typeof value === "string") return value;
    try { return JSON.stringify(value); } catch { return String(value); }
}

// An empty object/array literal (e.g. a tool call captured with no arguments) carries no
// useful information - callers treat this the same as "nothing captured" rather than showing
// the literal "{}" as if it were the flagged content.
export function isEmptyJsonText(text) {
    if (typeof text !== "string") return false;
    const trimmed = text.trim();
    return trimmed === "{}" || trimmed === "[]";
}

// Checked before the plain req.body fallback below - a chat-shaped body ({messages: [...]})
// must be unpacked to the actual last user message text, not dumped as raw
// {"messages":[{"role":"user",...}]} JSON (which is what req.body != null would otherwise return).
export function extractPromptBody(req) {
    if (!req) return null;
    const msgs = req.messages || req?.body?.messages;
    if (Array.isArray(msgs) && msgs.length > 0) {
        const lastUser = [...msgs].reverse().find(m => m.role === "user") || msgs[msgs.length - 1];
        const content = lastUser?.content;
        if (typeof content === "string") return content;
        if (Array.isArray(content)) return content.map(c => c.text || "").join("\n");
        return content;
    }
    if (req.body != null) return req.body;
    // Other integrations capture the flagged text under a different single-value key instead
    // of `body` (e.g. a ChatGPT connector event shaped {"prompt": "..."}) - recognize the common
    // ones so the actual text shows up instead of the whole {"prompt":"..."} wrapper.
    if (typeof req.prompt === "string") return req.prompt;
    if (typeof req.command === "string") return req.command;
    if (typeof req.message === "string") return req.message;
    return null;
}

// Raw request bodies can be captured terminal output — full of ANSI colour/cursor escape
// codes that render as garbled glyphs (e.g. the literal bytes behind "î °") — and can run to
// several KB, which is unreadable and unnecessary in a table/flyout evidence cell. Strip
// escape codes and other non-printable control characters, then cap the length.
export function sanitizeDisplayText(text, max = 500) {
    if (!text) return text;
    let s = String(text)
        .replace(/\x1b\[[0-9;]*[a-zA-Z]/g, "") // ANSI CSI sequences (colors, cursor moves)
        .replace(/[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]/g, "") // other control chars, keep \n \t
        .trim();
    return s.length > max ? `${s.slice(0, max).trim()}...` : s;
}

const METHOD_TO_TYPE = {
    POST: "Prompt",
    SKILL: "Skill",
    TOOL: "Tool",
    CONFIG: "Config",
    LLM: "LLM",
};

export function parseAktoPayload(payloadStr) {
    if (!payloadStr) return {};
    try {
        const outer = JSON.parse(payloadStr);
        const safeJson = (s) => { try { return JSON.parse(s); } catch { return null; } };
        const reqStr = outer.requestPayload || outer.request_body;
        const respStr = outer.responsePayload || outer.response_body;
        const req = reqStr ? safeJson(reqStr) : (_isBareRequestBody(outer) ? outer : null);
        const { resp } = parseActivityResponse(respStr);
        return { req, resp, raw: outer };
    } catch {
        return {};
    }
}

export function deriveAgenticType(url, method) {
    const lower = (url || "").toLowerCase();
    if (lower.startsWith("/vulnerable-apps/")) return "Vulnerability";
    if (lower.includes("tool")) return "Tool";
    if (lower.includes("skill")) return "Skill";
    if (lower.includes("resource")) return "Resource";
    if (lower.includes("prompt")) return "Prompt";
    if (lower.includes("config") || lower.includes("setting")) return "Config";
    if (lower.includes("mcp") || lower.includes("server")) return "Tool";
    if (lower.includes("message") || lower.includes("completion") || lower.includes("chat")) return "Prompt";
    const m = method ? String(method).toUpperCase() : null;
    return METHOD_TO_TYPE[m] || "Prompt";
}

// Same Evidence-column extraction the new UI uses: Prompt/Tool → last user message / body /
// tool args; Skill → response evidence; Config → request evidence. Never uses metadata.reason.
export function extractEvidenceText(payload, type, max = 300) {
    const { req: reqPayload, resp: respPayload, raw: rawPayload } = parseAktoPayload(payload);
    const isPromptOrTool = type === "Prompt" || type === "Tool";
    const primaryValueRaw = coerceToText(isPromptOrTool
        ? (extractPromptBody(reqPayload) ?? (type === "Tool" ? reqPayload : null) ?? rawPayload?.requestPayload ?? null)
        : type === "Skill" ? (respPayload?.evidence || null) : (reqPayload?.evidence || null));
    if (isEmptyJsonText(primaryValueRaw)) return "";
    return sanitizeDisplayText(primaryValueRaw, max) || "";
}

// Request bodies are sometimes JSON-inside-JSON — a field like `requestPayload` whose value
// is itself a JSON-encoded string (e.g. a proxied/forwarded request captured as a string
// field). Printed raw, every nested quote shows up as a literal backslash ("\"..\""), which
// reads as a wall of slashes. Recursively parse any string field that looks like JSON and
// re-embed it as a real nested object, then pretty-print the whole thing — so it renders the
// same clean, indented way the Chat Session tab's code viewer does.
function _unwrapNestedJson(value, depth = 0) {
    if (depth > 4 || typeof value !== "string") return value;
    const trimmed = value.trim();
    if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return value;
    try {
        const parsed = JSON.parse(trimmed);
        return _unwrapNestedJsonValue(parsed, depth + 1);
    } catch {
        return value;
    }
}
function _unwrapNestedJsonValue(obj, depth) {
    if (depth > 4 || obj == null || typeof obj !== "object") return obj;
    if (Array.isArray(obj)) return obj.map(v => _unwrapNestedJsonValue(_unwrapNestedJson(v, depth), depth + 1));
    const out = {};
    for (const key of Object.keys(obj)) {
        out[key] = typeof obj[key] === "string"
            ? _unwrapNestedJson(obj[key], depth)
            : _unwrapNestedJsonValue(obj[key], depth + 1);
    }
    return out;
}

// A JSON-shaped string that fails to fully JSON.parse (e.g. a captured tool command whose own
// escaping breaks the outer JSON) still reads far better with real line breaks instead of
// literal "\n"/"\t" - do a conservative de-escape for display only. This doesn't attempt to
// repair or validate the JSON, just make an already-broken/unparsed blob legible.
function looseUnescapeForDisplay(text) {
    return text.replace(/\\n/g, "\n").replace(/\\t/g, "\t").replace(/\\"/g, "\"");
}

// Returns { text, isJson } — pretty-printed JSON (with nested JSON-strings unwrapped) when the
// input looks like JSON, otherwise the original text as-is, loosely de-escaped if JSON-shaped.
// Same parse-or-fall-back-to-raw pattern func.requestJson() already uses for this exact
// captured-payload data elsewhere in the app - no extra reformatting attempted on the
// unparseable case, here or there.
export function prettyPrintIfJson(text) {
    if (!text) return { text, isJson: false };
    const unwrapped = _unwrapNestedJson(text);
    if (unwrapped === text) {
        const trimmed = text.trim();
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return { text, isJson: false };
        return { text: looseUnescapeForDisplay(text), isJson: false };
    }
    return { text: JSON.stringify(unwrapped, null, 2), isJson: true };
}

// Display text for a single captured prompt payload (e.g. a nearby message's queryPayload),
// extracted the same way the Values tab's Prompt section is: the last user message when the
// payload is chat-shaped JSON, otherwise the payload itself, pretty-printed if it's JSON.
export function promptTextFromPayload(payload) {
    const raw = coerceToText(payload);
    if (!raw || isEmptyJsonText(raw)) return null;
    const prompt = coerceToText(extractPromptBody(_parseJson(raw)));
    const { text } = prettyPrintIfJson(prompt || raw);
    return sanitizeDisplayText(text, Infinity) || null;
}

// Some backends pre-combine metadata.reason as "<Title>: <message>" (e.g. "Blocked: personal
// accounts are not permitted..." or "Sandbox Disabled: The sandbox.enabled field is not
// present..."). That leading title just restates the action/status already shown elsewhere
// (the Blocked/Flagged badge, the policy name) — drop it and keep only the actual message.
// Only strips a colon within the first 60 chars so it doesn't mangle a colon that's
// naturally part of a longer sentence.
export function normalizeReasonPunctuation(reason) {
    if (!reason) return reason;
    const idx = reason.indexOf(": ");
    if (idx === -1 || idx > 60) return reason;
    return reason.slice(idx + 2);
}

// Strips a leading "key": or key: prefix and returns { key, rest }, or null if the text
// doesn't start with one (e.g. it's just a bare value like "Bash(gh api *)").
function stripLeadingKey(text) {
    const m = text.match(/^"?([\w.[\]*]+)"?\s*:\s*([\s\S]*)$/);
    if (!m) return null;
    return { key: m[1], rest: m[2].trim() };
}

export function parseConfigEvidence(evidence, ruleViolated) {
    let rest = evidence ? String(evidence).trim() : "";
    let field = "";

    const first = stripLeadingKey(rest);
    if (first) {
        field = first.key;
        rest = first.rest;
        const second = stripLeadingKey(rest);
        if (second) rest = second.rest;
    }

    const value = rest.replace(/^"|"$/g, "");
    field = field.replace(/\[\d+\]/g, "").split(".").pop().trim();

    if (!field && ruleViolated && ruleViolated !== "-") {
        return { field: String(ruleViolated).replace(/\[\d+\]/g, "").split(".").pop().trim(), value };
    }
    return { field, value };
}

function _extractGuardrailReason(resp, req, message) {
    const respReason = resp?.error?.data?.reason || message || resp?.reason;
    if (respReason) {
        const match = String(respReason).match(/static-policy-check\s+([^\s.]+)/i);
        return match ? `Static policy ${match[1]} matched` : String(respReason);
    }
    // config scan events: reason in requestPayload.message
    const reqMsg = req?.message || req?.title;
    if (reqMsg) return String(reqMsg);
    return null;
}

// Builds flyout detail from a real MongoDB violation row.
export function buildFallbackDetail(row) {
    if (!row) return {};

    let chatSession = null;
    let fileContent = null;
    let fileTabLabel = null;
    let valueSummary = null; // a vulnerable-apps alert shows one line per app in its value section instead of a file
    let fileHighlights = null;
    let guardrailReason = null;
    let skillName = null;

    const meta = _parseJson(row.metadata) || {};
    const parsedPayload = _parseAktoOuter(row.payload);
    const outer = parsedPayload || {};
    const req = _requestFromOuter(outer);
    const { resp, responseText } = parseActivityResponse(outer.responsePayload || outer.response_body);
    const data = resp?.error?.data;
    const behaviour = row.behaviourRaw || data?.behaviour || meta.behaviour || meta.nbehaviour || row.action || undefined;
    const passive = ["alert", "mask"].includes(String(behaviour).trim().toLowerCase());
    // Historical policy events copied the configured refusal even when no block occurred.
    // Exclude it from both the Message field and the fallback detection reason.
    const message = passive && data?.blocked_by === "policy_validator"
        ? undefined : resp?.error?.message || resp?.message || undefined;

    if (row.payload) {
        if (parsedPayload) {
            guardrailReason = _extractGuardrailReason(resp, req, message);

            // Chat session: messages from requestPayload (Claude API / MCP format)
            if (row.type === "Prompt") {
                const msgs = req?.messages || req?.body?.messages;
                if (Array.isArray(msgs) && msgs.length > 0) {
                    chatSession = msgs.map((m, i) => ({
                        type: m.role === "user" ? "request" : "response",
                        text: typeof m.content === "string" ? m.content
                            : Array.isArray(m.content) ? m.content.map(c => c.text || "").join("\n")
                            : JSON.stringify(m.content),
                        author: m.role === "user" ? (row.user || "User") : "AI Model",
                        timestamp: row.detected - (msgs.length - i) * 60,
                        isVulnerable: m.role === "user" && i === msgs.length - 1,
                    }));
                } else if (Array.isArray(outer.messages)) {
                    // Legacy: direct messages array
                    chatSession = outer.messages.map((m, i) => ({
                        type: m.role === "user" ? "request" : "response",
                        text: typeof m.content === "string" ? m.content
                            : Array.isArray(m.content) ? m.content.map(c => c.text || "").join("\n")
                            : JSON.stringify(m.content),
                        author: m.role === "user" ? (row.user || "User") : "AI Model",
                        timestamp: row.detected - (outer.messages.length - i) * 60,
                        isVulnerable: m.role === "user",
                    }));
                }
            } else if (row.type === "Config") {
                const { text: prettyConfig } = prettyPrintIfJson(req?.config_content);
                fileContent = prettyConfig || req?.config_content || (req ? JSON.stringify(req, null, 2) : outer.requestPayload);
                fileTabLabel = "Config.json";
                const { field, value } = parseConfigEvidence(req?.evidence, row.violation);
                if (value) fileHighlights = [field ? { field, phrase: value } : { phrase: value }];
            } else if (row.type === "Vulnerability") {
                valueSummary = formatVulnerableApps(req);
            } else if (row.type === "Skill" || row.type === "Tool") {
                if (row.type === "Skill") skillName = req?.skill_name || null;
                if (req?.skill_name || req?.skill_description) {
                    const lines = [];
                    if (req.skill_name) lines.push(`# ${req.skill_name}`);
                    if (req.skill_description) lines.push(`\n**${req.skill_description}**`);
                    if (req.skill_content) lines.push(`\n${req.skill_content}`);
                    if (req.file_path) lines.push(`\n**Path:** ${req.file_path}`);
                    if (req.agent) lines.push(`**Agent:** ${req.agent}`);
                    fileContent = lines.join("\n");
                    fileTabLabel = "Skill Info";
                } else {
                    fileContent = req ? JSON.stringify(req, null, 2) : (outer.requestPayload || JSON.stringify(outer, null, 2));
                    fileTabLabel = row.type === "Tool" ? "Tool call" : "Skill.md";
                }
            }
        } else {
            // Not Akto format — try parsing as direct payload
            try {
                const parsed = JSON.parse(row.payload);
                if (row.type === "Prompt" && Array.isArray(parsed?.messages)) {
                    chatSession = parsed.messages.map((m, i) => ({
                        type: m.role === "user" ? "request" : "response",
                        text: typeof m.content === "string" ? m.content
                            : Array.isArray(m.content) ? m.content.map(c => c.text || "").join("\n")
                            : JSON.stringify(m.content),
                        author: m.role === "user" ? (row.user || "User") : "AI Model",
                        timestamp: row.detected - (parsed.messages.length - i) * 60,
                        isVulnerable: m.role === "user",
                    }));
                } else if (row.type !== "Prompt") {
                    fileContent = typeof parsed === "object" ? JSON.stringify(parsed, null, 2) : row.payload;
                    fileTabLabel = row.type === "Config" ? "Config.json" : row.type === "Tool" ? "Tool call" : "Skill.md";
                }
            } catch {
                if (row.type !== "Prompt") {
                    fileContent = row.payload;
                    fileTabLabel = row.type === "Config" ? "Config.json" : "Skill.md";
                }
            }
        }
    }

    // Fallback: show evidence text as a single flagged message when no chat session
    if (!chatSession && row.type === "Prompt" && (row.evidenceText || guardrailReason)) {
        chatSession = [{
            type: "request",
            text: row.evidenceText || guardrailReason,
            author: row.user || "User",
            timestamp: row.detected,
            isVulnerable: true,
        }];
    }

    // Straight from the raw event, no derived surface classification: Prompt & Tool show
    // requestPayload.body; Skill & Config (and anything else) show the evidence field —
    // requestPayload.evidence for Config, responsePayload.evidence for Skill — plus
    // metadata.reason and the policy name.
    const metaOverview = meta.overview || _metaField(row.metadata, "overview");
    const metaRemediation = meta.remediation || _metaField(row.metadata, "remediation");

    // metadata.reason is often empty — fall back to the guardrail's own explanation
    // extracted from the response payload (resp.error.data.reason, etc.) so the trigger
    // line reflects what the backend actually detected instead of a generic sentence.
    const reason = normalizeReasonPunctuation(meta.reason || guardrailReason) || null;
    // a vulnerable-apps alert comes from the CVE scan, not from a guardrail policy
    const isVulnerableApp = row.type === "Vulnerability";
    const policyName = isVulnerableApp ? null : (meta.policyName || (row.policyName && row.policyName !== "-" ? row.policyName : null));
    const isPromptOrTool = row.type === "Prompt" || row.type === "Tool";
    // Tool events store the request payload flat (req *is* the tool args, e.g.
    // {file_path, content}) rather than wrapped in a {body: ...} envelope, so
    // extractPromptBody (which only looks for req.messages/req.body) finds nothing —
    // fall back to the whole req object itself for Tool violations. And when
    // outer.requestPayload fails to JSON.parse at all (e.g. a captured tool call whose
    // command text breaks JSON escaping) - req is null even though the raw string has real
    // content - fall back to that raw string rather than showing nothing.
    const rawPrimaryValueUntrimmed = coerceToText(isPromptOrTool
        ? (extractPromptBody(req) ?? (row.type === "Tool" ? req : null) ?? outer.requestPayload ?? null)
        : row.type === "Skill" ? (resp?.evidence || null) : (req?.evidence || null));
    // An empty {}/[] carries no useful info - treat it the same as nothing captured, rather
    // than showing the empty-object literal as if it were the flagged content.
    const rawPrimaryValue = isEmptyJsonText(rawPrimaryValueUntrimmed) ? null : rawPrimaryValueUntrimmed;
    // If the value is JSON (or JSON nested inside JSON, e.g. a proxied request captured as a
    // string field), unwrap and pretty-print it instead of showing raw escaped quotes.
    const { text: prettyPrimaryValue, isJson } = prettyPrintIfJson(rawPrimaryValue);
    const primaryValue = sanitizeDisplayText(prettyPrimaryValue, 1500);
    // untruncated, for Values tab
    const primaryValueFull = sanitizeDisplayText(prettyPrimaryValue, Infinity);
    const evidenceText = primaryValue || (row.evidenceText !== "-" ? row.evidenceText : "") || row.evidenceLine || row.violation;
    const evidenceIsMono = isJson && !!primaryValue && evidenceText === primaryValue;

    // Atlas and Argus: highlight the backend evidenceLine inside the text shown, as the old side window does. Config keeps its own field highlight.
    const evidenceHighlights = (text) => {
        if (!(isEndpointSecurityCategory() || isAgenticSecurityCategory()) || row.type === "Config") return undefined;
        const phrases = buildEvidenceVulnerabilitySegments(row.evidenceLine, text, "").map((segment) => segment.phrase);
        return phrases.length > 0 ? phrases : undefined;
    };
    // The evidence can sit in the response instead (e.g. a tool whose output carried the PII): then show that side too.
    // Shown whenever the upstream response was captured; a request-side verdict's response is only
    // the block envelope, already rendered as Behaviour/Blocked By/Reason. The evidence line only
    // drives highlighting, since its async enrichment can be missing.
    const showsResponseBody = !!responseText
        && (isEndpointSecurityCategory() || isAgenticSecurityCategory()) && row.type !== "Config" && row.type !== "Vulnerability";
    const responseEvidence = showsResponseBody
        ? buildEvidenceVulnerabilitySegments(row.evidenceLine, "", responseText).map((segment) => segment.phrase)
        : [];

    // Don't repeat `reason` in the trigger line when it's already the exact text shown
    // above in the evidence box (happens when there's no body/evidence field, so evidenceText
    // itself fell back to `reason`) — that reads as the same sentence said twice.
    const reasonAlreadyShown = reason && reason === evidenceText;
    const policyLabel = policyName ? `Triggered by the "${policyName}" policy.` : "Triggered by a guardrail policy.";
    const triggerReason = isVulnerableApp ? (reason || null) : (reason && !reasonAlreadyShown ? `${policyLabel} ${reason}` : policyLabel);

    return {
        evidence: {
            title: "Guardrail Violation",
            text: evidenceText,
            highlights: primaryValue ? evidenceHighlights(evidenceText) : undefined,
            mono: evidenceIsMono,
            // Atlas only: row.user is a real device user there. On Argus it's a host fragment
            // (e.g. "slash2-api" from slash2-api.concierge.razorpay.com), which reads as a
            // person's name next to an avatar - misleading, and the asset is already shown.
            author: (isEndpointSecurityCategory() && row.type === "Prompt") ? (row.user || undefined) : undefined,
            assetName: row.type === "Skill" ? (row.agenticAsset || undefined) : undefined,
            apiCollectionId: (row.type === "Skill" && row.assetLinkable) ? (row.apiCollectionId || undefined) : undefined,
        },
        triggerReason,
        policyName,
        description: `Akto ${row.action === "Blocked" ? "blocked" : "flagged"} "${row.violation}" on ${row.agenticAsset || row.user}, attributed to ${row.user}. This ${row.severity?.toLowerCase()}-severity violation was detected by Agentic Guardrails.`,
        impact: `Review this ${row.severity?.toLowerCase()}-severity violation to confirm whether the ${row.type?.toLowerCase()} activity is expected, and tighten the relevant policy if needed.`,
        // Match the main table's "User" column exactly (row.user is the resolved/friendly
        // name) instead of the raw host string, which can look different from what's shown
        // in the table for the same row.
        deviceId: row.user || row.deviceId || row.agenticAsset || "N/A",
        sessionId: row.sessionId || "N/A",
        chatSession: chatSession || undefined,
        fileContent: fileContent || undefined,
        fileTabLabel: fileTabLabel || undefined,
        fileHighlights: fileHighlights || undefined,
        skillName: skillName || undefined,
        promptResponse: (() => {
            // promptBody must come only from the request/tool-call payload. Never fall back to
            // `reason` (a response/evidence-derived explanation) here — that leaks response
            // content into what's meant to show what was actually requested; `reason` already
            // renders in its own "Reason" field below. Config & Skill violations show the full
            // captured file (Config.json with the flagged field highlighted / the skill's
            // name+description+content) instead of just the small evidence excerpt - same
            // content the old separate Config.json/Skill Info tabs used to show.
            const showsFullFile = row.type === "Config" || row.type === "Skill" || row.type === "Vulnerability";
            const promptBody = (showsFullFile ? fileContent : null) || valueSummary || primaryValueFull || undefined;
            return {
                valueLabel: VALUE_SECTION_LABELS[row.type] || VALUE_SECTION_LABELS.Other,
                promptBody,
                highlights: row.type === "Config" ? (fileHighlights || undefined) : evidenceHighlights(promptBody),
                responseBody: showsResponseBody ? responseText : undefined,
                responseHighlights: responseEvidence.length > 0 ? responseEvidence : undefined,
                behaviour,
                passive,
                blockedAt: resp?.error?.data?.blocked_at || row.detected || undefined,
                blockedBy: resp?.error?.data?.blocked_by || policyName || undefined,
                reason: reason || undefined,
                message,
            };
        })(),
        overview: (row.type === "Config" || row.type === "Vulnerability") ? (metaOverview || undefined) : undefined,
        // the vulnerable apps of the event as structured data, so each CVE can be rated and linked instead of read from text
        vulnerableApps: row.type === "Vulnerability" && Array.isArray(req?.apps) && req.apps.length > 0 ? req.apps : undefined,
        // Stored LLM markdown wins; otherwise per-event metadata, then
        // the frontend rule catalogue / generic template. Skill events skip generic copy.
        remediation: storedRemediationMarkdown(row.remediation)
            || metaRemediation
            || ((isAgenticSecurityCategory() || isEndpointSecurityCategory()) && row.type !== "Skill"
                ? (getGuardrailRuleInfo(row.violation, policyName)?.remediation || GUARDRAIL_REMEDIATION_MARKDOWN)
                : undefined),
    };
}

export function buildViolationChatContext(row, detail) {
    if (!row) return {};

    const guardrailRuleInfo = getGuardrailRuleInfo(row.violation, row.policyName);
    const owaspThreats = getOwaspThreatsForRule(row.violation);
    const complianceTags = row.complianceMap
        ? Object.entries(row.complianceMap).flatMap(([framework, clauses]) =>
            Array.isArray(clauses) && clauses.length > 0
                ? clauses.map((clause) => `${framework} - ${clause}`)
                : [framework])
        : [];
    const guardrailRuleExplanation = guardrailRuleInfo
        ? [guardrailRuleInfo.heading, ...(guardrailRuleInfo.overview || []).flatMap((o) => [`${o.heading}:`, o.body])]
            .filter(Boolean)
            .join("\n")
        : undefined;

    return {
        violation: row.violation,
        severity: row.severity,
        action: row.action,
        type: row.type,
        policyName: row.type === "Vulnerability" ? undefined : row.policyName,
        agenticAsset: row.agenticAsset || undefined,
        detected: row.detected ? func.epochToDateTime(row.detected) : undefined,
        deviceId: detail?.deviceId,
        sessionId: detail?.sessionId,
        evidenceText: detail?.evidence?.text,
        triggerReason: detail?.triggerReason,
        guardrailRuleExplanation,
        owaspThreats: owaspThreats.length ? owaspThreats.map((t) => `${t.id} - ${t.name}`) : undefined,
        complianceTags: complianceTags.length ? complianceTags : undefined,
        remediation: detail?.remediation,
    };
}
