import { assetIconSrc } from "../observe/agentic/AssetIcon";
import formatDisplayName, { getDomainForFavicon, resolveClientKey } from "../observe/agentic/mcpClientHelper";

// Shared shaping of an NHI identity for the Identities page, its flyout and footprint. Agent and MCP
// server names come from discovery's own naming (the same helpers the AI Inventory uses).

const DAY = 24 * 60 * 60;
export const EXPIRING_SOON_DAYS = 30;

export const agentDisplayName = (agentName) => (agentName ? formatDisplayName(resolveClientKey(agentName)) : "-");

export const isAwsIdentity = (identity) =>
    identity?.contextSource === "AGENTIC" && ["AWS_AGENTCORE", "AWS_BEDROCK"].includes(identity?.sourceType);

export const awsResourceName = (arn) => arn?.split(/[/:]/).pop() || "";

export function awsIdentityDetails(identity) {
    const meta = identity.metadata || {};
    const discovery = meta.discovery || {};
    const bindings = meta.bindings?.length ? meta.bindings : [meta];
    const roleEvents = bindings.filter(b => b.evidence === "CloudTrail" && b.arn && b.eventName && b.time);
    const history = bindings.find(b => b.evidence === "STS history");
    const issued = bindings.find(b => b.evidence === "STS issuance");
    const saved = meta.lastStsIssuance;
    const issuance = saved && (!issued || Date.parse(saved.createdAt) > Date.parse(issued.createdAt))
        ? { ...saved, id: "sts-saved" } : issued;
    const sessions = new Map();
    if (identity.identityType === "IAM role") {
        for (const event of [issuance, ...roleEvents].filter(Boolean)) {
            if (!/^sts-(?:[0-9]+|saved)$/.test(event.id) || !/^[A-Z0-9]{4}$/.test(event.keyIdSuffix) || sessions.has(event.id)) continue;
            sessions.set(event.id, {
                id: event.id, label: "ASIA••••" + event.keyIdSuffix,
                created: sessionTime(event.createdAt), expiry: sessionTime(event.credentialExpiry),
                expired: Date.parse(event.credentialExpiry) <= Date.now()
            });
        }
    }
    const configured = bindings.filter(b => !["CloudTrail", "STS history", "STS issuance"].includes(b.evidence));
    const gateways = (discovery.gateways || []).filter(g => bindings.some(b => b.gatewayArn === g.gatewayArn));
    const targets = (discovery.gatewayTargets || []).filter(t => bindings.some(b =>
        b.gatewayArn === t.gatewayArn && (b.targetId ? b.targetId === t.targetId :
            t.authentication?.split(", ").includes("GATEWAY_IAM_ROLE") && gateways.some(g => g.gatewayArn === t.gatewayArn && g.gatewayRole === identity.source))));
    const values = items => [...new Set(items.filter(Boolean))].join(", ");
    return {
        ...meta,
        roleEvents,
        sessions: [...sessions.values()],
        latestSession: roleEvents.reduce((latest, event) =>
            !latest || Date.parse(event.createdAt) > Date.parse(latest.createdAt) ? event : latest, issuance),
        history,
        sessionWindow: history && [history.status, sessionTime(history.createdAt), "to", sessionTime(history.time)].join(" "),
        knowledgeBases: configured.map(b => b.knowledgeBase).filter(Boolean),
        secretReferences: values(configured.flatMap(b => b.secretReferences || [])),
        broadTokenAccess: meta.identityStatements?.some(s => s.effect === "Allow" && !s.excludesResources &&
            !s.conditionKeys?.length && s.resources?.includes("*") && s.actions?.some(a =>
                ["*", "bedrock-agentcore:*", "bedrock-agentcore:getworkloadaccesstokenforuserid"].includes(a.toLowerCase()))),
        functionRole: configured.some(b => b.evidence === "Lambda execution role"),
        gateways,
        targets,
        runtime: discovery.runtimeIdentity === identity.source || bindings.some(b => b.runtimeArn) || meta.evidence === "Runtime role"
            ? awsResourceName(discovery.runtimeArn || meta.runtimeArn) : "",
        model: discovery.foundationModel || meta.model,
        executionRole: discovery.executionRoleArn || meta.executionRole,
        gateway: values(gateways.map(g => g.gateway)) || meta.gateway,
        gatewayRole: values(gateways.map(g => g.gatewayRole)) || meta.gatewayRole,
        gatewayArn: values(gateways.map(g => g.gatewayArn)) || meta.gatewayArn,
        target: values(targets.map(t => t.target)) || meta.target,
        authentication: values(targets.map(t => t.authentication)) || meta.authentication,
        tools: values(targets.map(t => t.tools)) || meta.tools,
        selectors: values(targets.map(t => t.selectors)),
        functionArn: values(targets.map(t => t.functionArn)) || meta.functionArn,
        scope: values(bindings.map(b => b.scope)) || meta.scope,
        evidence: values(configured.map(b => b.evidence)) || meta.evidence,
    };
}

// What a credential gives access to, as stored by the backend (usedFor).
export const USED_FOR_LABELS = { AI_AGENT: "AI agent", MCP_SERVER: "MCP server", OTHER: "Other" };
export const usedForLabel = (identity) => USED_FOR_LABELS[identity?.usedFor] || "";
export const isMcpCredential = (identity) => identity?.usedFor === "MCP_SERVER";

// Host of the MCP server the credential is for, as stored by the backend.
export const mcpServerOf = (identity) => identity?.mcpServerHost || "";

export const nowEpoch = () => Math.floor(Date.now() / 1000);

export function statusOf(identity) {
    if (identity?.status === "INACTIVE") return "Disabled";
    if (identity?.expiryDate > 0 && identity.expiryDate < nowEpoch()) return "Expired";
    return "Active";
}

// The service an agent's own login is for (e.g. claude.ai for Claude CLI), from discovery's client list.
export const agentServiceOf = (agentName) => getDomainForFavicon(agentName) || "";

// The access token's expiry, when the agent's store records it (the identity itself is the refresh token).
export const accessTokenExpiry = (identity) => Number(identity?.metadata?.accessTokenExpiresAt) || 0;

const spanText = (seconds) => (seconds < DAY ? `${Math.max(1, Math.round(seconds / 3600))}h` : `${Math.round(seconds / DAY)}d`);

export function expiryText(expiryDate) {
    if (!expiryDate) return "Not recorded";
    const diff = expiryDate - nowEpoch();
    return diff < 0 ? `Expired ${spanText(-diff)} ago` : `in ${spanText(diff)}`;
}

// How long the credential has been known, from when it was first discovered.
export function ageText(identity) {
    const first = identity?.firstSeenAt || identity?.createdAt;
    return first ? `age ${spanText(Math.max(0, nowEpoch() - first))}` : "";
}

// First and last characters of the credential; the value itself is never stored.
export const fingerprintOf = (identity) => (identity?.prefix || identity?.suffix ? `${identity.prefix || ""}…${identity.suffix || ""}` : "");

// The scope recorded with the token when it was issued ("default" means the service's own default).
export function scopeText(identity) {
    const scope = identity?.metadata?.scope;
    if (!scope) return "Unknown";
    return scope === "default" ? "Service default" : scope;
}

// Where the agent keeps the credential: a macOS Keychain item (source "<home>#keychain:<service>"), or a
// plain-text file at identity.source.
export function storageOf(identity) {
    if (isAwsIdentity(identity)) {
        return { label: identity.metadata?.storage || identity.metadata?.provider || "AWS", detail: awsResourceName(identity.metadata?.secretArn || identity.source) };
    }
    const source = identity?.source || "";
    const keychain = source.match(/(?:^|#)keychain:(.+)$/);
    if (keychain) return { label: "macOS Keychain", detail: keychain[1] };
    return source ? { label: "Plain-text file", detail: source } : { label: "-", detail: "" };
}

export function isExpiringSoon(expiryDate) {
    const diff = (expiryDate || 0) - nowEpoch();
    return expiryDate > 0 && diff >= 0 && diff <= EXPIRING_SOON_DAYS * DAY;
}

// The account the agent is signed in with (e.g. the Claude account email), not the OS user.
export const knownOwner = value => value && value !== "Unknown" ? value : "";

export const ownerOf = (identity) => isAwsIdentity(identity)
    ? knownOwner(identity?.owner?.email) || knownOwner(identity?.owner?.name) || knownOwner(identity?.metadata?.owner)
    : identity?.owner?.email || "";

// deviceOs is Go's runtime.GOOS; the Devices tab's OS keys (peopleConstants OS_ICON_KEYS, osLabel) call macOS "macos".
const OS_KEYS = { darwin: "macos", linux: "linux", windows: "windows" };
export const osKeyOf = (identity) => OS_KEYS[identity?.deviceOs] || "";

export function awsAttribution(identity) {
    const meta = identity.metadata || {};
    const discovery = meta.discovery || {};
    return [
        [ownerOf(identity), "Identity owner"],
        [knownOwner(discovery.ownership?.owner), "Workload owner"],
        [meta.declaredCreator, "Identity creator tag"],
        [discovery.ownership?.declaredCreator, "Workload creator tag"],
        [discovery.creator?.principal, "Workload creator · CloudTrail"],
    ].find(([value]) => value) || ["—", discovery.discoveryWarnings?.length ? "Partial discovery" : ""];
}

export function awsIdentityLabel(identity) {
    if (identity.identityType !== "Workload identity") return identity.identityType;
    const meta = identity.metadata || {};
    return meta.gatewayArn ? "Gateway workload identity" : meta.runtimeArn ? "Runtime workload identity" : identity.identityType;
}

export const bedrockLogo = "/public/aws_bedrock.svg";

export function awsIdentitySummary(identity) {
    if (identity.metadata?.principal && identity.metadata?.keyIdSuffix) {
        return identity.identityType + " · " + awsResourceName(identity.metadata.principal);
    }
    if (identity.identityType === "IAM role") return "IAM role · Temporary STS credentials";
    if (identity.identityType === "IAM access key") return "IAM user · Long-term access key";
    const storage = storageOf(identity).label;
    return [awsIdentityLabel(identity), storage !== "Unknown" && storage].filter(Boolean).join(" · ");
}

export function awsTargetLogo(target) {
    return assetIconSrc(null, target?.serviceHost) || assetIconSrc(null, target?.target) || assetIconSrc(null, target?.mcpHost);
}

export function awsIdentityLogo(identity) {
    if (identity.identityType === "IAM role") return "/public/aws.svg";
    if (identity.identityType === "Workload identity") return bedrockLogo;
    const { targets } = awsIdentityDetails(identity);
    return (targets.length === 1 && awsTargetLogo(targets[0])) || bedrockLogo;
}

const expiryDateFormat = new Intl.DateTimeFormat("en-GB", { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });

function sessionTime(value) {
    return Number.isFinite(Date.parse(value)) ? new Date(value).toISOString().slice(0, 19).replace("T", " ") + " UTC" : "";
}

export function awsSecretStatus(identity) {
    const { identityType, metadata: meta = {} } = identity;
    if (identityType === "IAM role") return ["Temporary", "AWS STS · Temporary credentials"];
    if (identityType === "IAM user") return ["User", "IAM caller · Credential ID unavailable"];
    if (identityType === "IAM access key") return ["Long-term", "Long-term access key · No fixed expiry"];
    if (identityType === "Bedrock API key") return ["Service key", "Bedrock service-specific credential"];
    if (identityType === "Workload identity") return ["N/A", "AgentCore issues short-lived tokens for this identity. Each session has its own expiry."];
    if (meta.inspection === "Provider access denied" || meta.inspection === "Provider lookup failed") {
        return ["Unknown", meta.inspection];
    }
    if (identityType === "OAuth provider") {
        return ["Unknown", "The provider stores OAuth client configuration. User access tokens expire separately."];
    }
    if (meta.expirySource === "No embedded expiry") return ["Unknown", "Secret read successfully. No supported expiry was found in the value."];
    if (meta.expirySource === "Access denied") return ["Unknown", "AWS denied the secret read. Check Secrets Manager and KMS permissions."];
    if (meta.expirySource === "Inspection disabled") return ["Unknown", "Secret inspection was disabled or outside the configured scope."];
    if (accessTokenExpiry(identity)) return ["Read", meta.expirySource || "Token expiry"];
    return ["Unknown", meta.secretArn ? "Secret reference only · No value collected" : "No secret reference reported"];
}

function relativeExpiry(seconds, detail) {
    const diff = seconds - nowEpoch();
    const absolute = Math.abs(diff);
    const unit = absolute >= DAY ? "day" : absolute >= 3600 ? "hour" : "minute";
    const count = Math.max(1, Math.floor(absolute / (unit === "day" ? DAY : unit === "hour" ? 3600 : 60)));
    const interval = absolute < 60 ? "<1 minute" : count + " " + unit + (count === 1 ? "" : "s");
    const color = diff <= 0 ? "critical" : isExpiringSoon(seconds) ? "warning" : "success";
    return [diff > 0 ? "Expires in " + interval : "Expired " + interval + " ago", detail || expiryDateFormat.format(seconds * 1000), color];
}

export function awsExpiry(identity) {
    const meta = identity.metadata || {};
    const [status] = awsSecretStatus(identity);
    if (status === "Temporary") {
        const { latestSession, history } = awsIdentityDetails(identity);
        const expiry = Date.parse(latestSession?.credentialExpiry) / 1000;
        if (expiry > 0) return relativeExpiry(expiry, "Latest session");
        if (latestSession) return ["—", "Expiry unavailable"];
        if (!history) return ["N/A", "No session data"];
        return ["N/A", history.status === "Checked" ? "No session recorded" :
            history.status === "Partial" ? "Partial history" : "History unavailable"];
    }
    if (status === "Long-term") return ["No fixed expiry", meta.credentialStatus];
    if (status === "N/A" || status === "User") return ["N/A"];
    const embedded = accessTokenExpiry(identity);
    const candidates = [
        [Number(identity.expiryDate), ""],
        [Date.parse(meta.credentialExpiry) / 1000, ""],
        [embedded, meta.expirySource || "Token expiry"],
        [Date.parse(meta.declaredExpiry) / 1000, "Declared expiry"],
    ];
    const match = candidates.find(([seconds]) => seconds > 0 && seconds <= 253402300799);
    if (match) return relativeExpiry(match[0], match[1]);
    if (identity.identityType === "OAuth provider") return ["—", "Session-specific"];
    return ["—"];
}

export function awsUsage(identity) {
    const meta = awsIdentityDetails(identity);
    if (meta.principal) return [[awsResourceName(meta.principal), [meta.evidence, meta.credentialStatus].filter(Boolean).join(" · ")]];
    if (meta.discovery?.resourceType === "IAM_USER") {
        if (identity.identityType === "IAM user") return [["Amazon Bedrock", meta.evidence]];
        if (identity.identityType === "Bedrock API key") return [["Amazon Bedrock", meta.credentialStatus]];
        return [["AWS access key", [meta.credentialStatus, meta.lastUsedService && meta.lastUsedService !== "N/A" ? `Last used with ${meta.lastUsedService}` : "Usage unconfirmed"].filter(Boolean).join(" · ")]];
    }
    if (meta.knowledgeBases.length) return meta.knowledgeBases.map(kb => [kb.name || kb.arn, "Knowledge base · " + kb.state]);
    if (meta.functionRole) return [[awsResourceName(meta.functionArn), "Lambda execution role"]];
    if (meta.targets.length) return meta.targets.map(t => {
        const target = [t.target, t.tools !== "Unknown" && t.tools].filter(Boolean).join(" · ");
        return t.functionArn && t.authentication === "GATEWAY_IAM_ROLE"
            ? [target, "Gateway invokes Lambda using this role"]
            : [target, t.selectors === "No explicit match" ? "No matching tool selector" : meta.scope || ""];
    });
    if (meta.gateway) return [[meta.gateway, identity.identityType === "Workload identity" ? "Identifies the gateway" : "Gateway service role"]];
    if (meta.runtime) return [[meta.runtime, identity.identityType === "Workload identity" ? "Identifies the runtime" : "Runtime execution role"]];
    if (identity.source === meta.executionRole) return [["Execution role", "Grants AWS permissions"]];
    return [[meta.target || meta.evidence || "—", meta.tools || meta.scope || ""]];
}
