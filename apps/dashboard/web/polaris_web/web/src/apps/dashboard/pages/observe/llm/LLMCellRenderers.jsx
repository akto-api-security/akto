import React from "react";
import { Badge, HorizontalStack, Icon, Text, Link, Tooltip } from "@shopify/polaris";
import { LockMinor } from "@shopify/polaris-icons";
import func from "@/util/func";
import PermissionStore from "@/util/permissions";
import { formatDurationMs, latencyColor, tokenTooltip, truncate } from "./constants";
import { traceSummaryState } from "./utils";
import { OsIcon } from "../agentic/DeviceEndpoints";
import AssetIcon from "../agentic/AssetIcon";
import ShowListInBadge from "../../../components/shared/ShowListInBadge";

export { OsIcon };

const DASH = "-";

export const NO_ACCESS_MESSAGE = "Please contact your administrator to get access.";

export const canViewTraceContent = () => {
    const { featureAccess, denied, noProductAccess } = PermissionStore.getState();
    return !noProductAccess && !denied.has("api/fetchLLMTraceDetail")
        && (func.isUserAdmin() || featureAccess.TRACES_PAGE === "READ");
};

export const lockedRowStyle = () => (canViewTraceContent()
    ? { cursor: "pointer" }
    : { cursor: "default", color: "var(--p-color-text-subdued, #6D7175)" });

function modelDomain(model) {
    if (!model) return null;
    const m = model.toLowerCase();
    if (/claude|anthropic/.test(m)) return "claude.ai";
    if (/gpt|openai|text-embedding|o1|o3/.test(m)) return "openai.com";
    if (/gemini|bison|palm/.test(m)) return "gemini.google.com";
    if (/llama|meta/.test(m)) return "meta.com";
    if (/mistral/.test(m)) return "mistral.ai";
    if (/grok/.test(m)) return "x.ai";
    if (/cohere/.test(m)) return "cohere.com";
    return null;
}

// 16×16 provider favicon icon — same pattern as AssetIcon.jsx.
export function ModelIcon({ model, size = 16 }) {
    const domain = modelDomain(model);
    if (!domain) return null;
    return (
        <img
            src={`https://www.google.com/s2/favicons?domain=${domain}&sz=64`}
            width={size}
            height={size}
            alt=""
            style={{ flexShrink: 0, borderRadius: 3 }}
        />
    );
}

// ── cells ─────────────────────────────────────────────────────────────────────

// Viewers identify rows by ID until they confirm the audited content reveal.
export function PreviewCell({ data, idField, idOf }) {
    if (!data) return null;
    const id = idOf ? idOf(data) : data[idField];
    if (!canViewTraceContent()) {
        return (
            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                <Icon source={LockMinor} color="subdued" />
                <Text variant="bodySm" color="subdued" truncate>{id || DASH}</Text>
            </HorizontalStack>
        );
    }
    const name = data._promptText ? truncate(data._promptText, 90) : id || DASH;
    return <Text variant="bodySm" color="interactive" truncate>{name}</Text>;
}

// Short LLM title of a trace, with its summary on hover. Every state that is not a summary says
// what it is, so "pending", "none" and "unavailable" are never mistaken for each other.
export const SUMMARY_STATE_TEXT = {
    pending: "Summary pending",
    none: "No summary available",
    unavailable: "Summary unavailable",
};

export function TraceSummaryCell({ data }) {
    const state = traceSummaryState(data);
    if (state.kind === "absent") return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    if (state.kind === "restricted") {
        return (
            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                <Icon source={LockMinor} color="subdued" />
                <Text variant="bodySm" color="subdued" truncate>Admins only</Text>
            </HorizontalStack>
        );
    }
    if (state.kind !== "ready") {
        return <Text variant="bodySm" color="subdued" truncate>{SUMMARY_STATE_TEXT[state.kind]}</Text>;
    }
    return (
        <Tooltip content={state.summary} preferredPosition="below" width="wide">
            <Text variant="bodySm" fontWeight="semibold" truncate>{state.title}</Text>
        </Tooltip>
    );
}

// User cell: OS icon + username.
export function UserCell({ data }) {
    if (!data) return null;
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <OsIcon os={data.os} />
            <Text variant="bodySm" truncate>{data.userName || DASH}</Text>
        </HorizontalStack>
    );
}

// Monospace-ish id (plain Text).
export function IdCell({ value }) {
    if (!value) return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    return <Text variant="bodySm" truncate>{value}</Text>;
}

// Application / service name with favicon icon.
export function AppCell({ value, data }) {
    if (!value) return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <AssetIcon type="Application" assetTagValue={value} size={20} />
            <Text variant="bodySm" truncate>{data?.importedSpan?.agentName || value}</Text>
        </HorizontalStack>
    );
}

// Icon + name chip for a single model.
export function ModelChip({ model }) {
    if (!model) return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <ModelIcon model={model} size={14} />
            <Text variant="bodySm" truncate>{model}</Text>
        </HorizontalStack>
    );
}

export function ModelChipCellRenderer({ data }) {
    return <ModelChip model={data?._model} />;
}

// Primary model + "+N more" overflow — always exactly one icon.
export function ModelsCell({ data }) {
    const models = (data?._models && data._models.length) ? data._models : (data?._model ? [data._model] : []);
    if (!models.length) return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    const primary = models[0];
    const extra = models.length - 1;
    return (
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
            <ModelIcon model={primary} size={24} />
            <Text variant="bodySm" truncate>{primary}</Text>
            {extra > 0 && <Text variant="bodySm" color="subdued">+{extra}</Text>}
        </HorizontalStack>
    );
}

// "in / out" tokens.
export function TokensCell({ data }) {
    if (!data) return null;
    const input = Number(data._inputTokens ?? data.inputTokens ?? 0);
    const output = Number(data._outputTokens ?? data.outputTokens ?? 0);
    const text = <Text variant="bodySm">{input.toLocaleString("en-US")} / {output.toLocaleString("en-US")}</Text>;
    return data.cachedInputTokens > 0 ? <Tooltip content={tokenTooltip(data.cachedInputTokens)}>{text}</Tooltip> : text;
}

// Derived duration, coloured by magnitude.
export function DurationCell({ value }) {
    return <Text variant="bodySm" color={latencyColor(value)}>{formatDurationMs(value)}</Text>;
}


// Plain numeric count (traces / spans).
export function CountCell({ value }) {
    return <Text variant="bodySm">{Number(value || 0).toLocaleString("en-US")}</Text>;
}

// Relative time from an epoch-ms value.
export function TimeCell({ value }) {
    return <Text variant="bodySm">{func.prettifyEpoch(Math.floor((value || 0) / 1000))}</Text>;
}


export function TopicCell({ data, isTopic = true }) {
    // Aggregated path: topicHierarchy = { domain: [subDomain, ...], ... }
    // Flat path (searchPrompts): topic + subTopic as plain strings
    let entries;
    if (data?.topicHierarchy && Object.keys(data.topicHierarchy).length > 0) {
        entries = Object.entries(data.topicHierarchy)
    } else if (data?.topic) {
        entries = [[data.topic, data.subTopic ? [data.subTopic] : []]];
    } else {
        return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    }
    let subTopics = new Set();
    const finalTopics = isTopic
        ? entries.map(([topic]) => func.toSentenceCase(topic))
        : entries.map(([, subtopic]) =>  (Array.isArray(subtopic) ? subtopic : [subtopic]).forEach(item => subTopics.add(item)));
    return (
       <ShowListInBadge
            itemsArr={isTopic ? finalTopics : [...subTopics]}
            maxItems={isTopic ? 3 : 4}
            useTooltip={true}
        />
    );
}

// Whether any span in this session/trace tripped a guardrail (see AgentQueryRecord.guardrailViolated).
// Only the hit case gets a badge — a session with no guardrail-evaluated spans at all (predates the
// feature, or guardrails weren't configured) reads the same as a clean one, so a "Clean" label here
// would overclaim, same reasoning as GuardrailVerdict.hasGuardrailVerdict on the span level.
export function GuardrailStatusCell({ value }) {
    if (!value) return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    return <Badge status="critical" size="small">Guardrail hit</Badge>;
}

// Policy name(s) that tripped on this session/trace (AgentQueryRecord.guardrailPolicy). A session
// can hit more than one policy across its spans, so this mirrors TopicCell's list-of-badges shape.
export function GuardrailPolicyCell({ data }) {
    const policies = (data?.guardrailPolicies || []).filter(Boolean);
    if (!policies.length) return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    return <ShowListInBadge itemsArr={policies} maxItems={2} useTooltip={true} />;
}

// Lead cell of the unified Argus table, where a row is either a whole conversation or a
// single span that never carried one. A conversation is named by its session; an
// invocation by the id it does have - Bedrock's own request id once the bridge supplies
// one, else the span id synthesised at ingest. One of those is always present, so no row
// is left unidentifiable.
//
// Records ingested before the deterministic id carry a drawn "span_<uuid>"; the prefix is an
// internal marker, so it is dropped for display. The stored value is untouched.
export function unifiedRowId(data) {
    if (!data) return "";
    const id = data.sessionIdentifier || data.traceId || data.spanId || "";
    return id.startsWith("span_") ? id.slice("span_".length) : id;
}

export function UnifiedIdCell({ data }) {
    if (!data) return null;
    const id = unifiedRowId(data);
    return <Text variant="bodySm" color="interactive" truncate>{id || DASH}</Text>;
}

// Clickable session id (used in unscoped Traces table).
export function SessionLinkCell({ data, onSessionClick }) {
    const sid = data?.sessionIdentifier;
    if (!sid) return <Text variant="bodySm" color="subdued">{DASH}</Text>;
    return (
        <Link removeUnderline monochrome onClick={() => onSessionClick?.(sid)}>
            <Text variant="bodySm">{sid}</Text>
        </Link>
    );
}
