import formatDisplayName, { getDomainForFavicon, resolveClientKey } from "../observe/agentic/mcpClientHelper";
import { assetIconSrc } from "../observe/agentic/AssetIcon";

// Shared shaping of an NHI identity for the Identities page, its flyout and footprint. Agent and MCP
// server names come from discovery's own naming (the same helpers the AI Inventory uses).

const DAY = 24 * 60 * 60;
export const EXPIRING_SOON_DAYS = 30;

export const agentDisplayName = (agentName) => (agentName ? formatDisplayName(resolveClientKey(agentName)) : "-");

// What a credential gives access to, as stored by the backend (usedFor).
export const USED_FOR_LABELS = { AI_AGENT: "AI agent", MCP_SERVER: "MCP server", OTHER: "Other" };
export const usedForLabel = (identity) => USED_FOR_LABELS[identity?.usedFor] || "";
export const isMcpCredential = (identity) => identity?.usedFor === "MCP_SERVER";

// Host of the MCP server the credential is for, as stored by the backend.
export const mcpServerOf = (identity) => identity?.mcpServerHost || "";

export const nowEpoch = () => Math.floor(Date.now() / 1000);

export function statusOf(identity) {
    if (identity?.metadata?.credentialStatus === "Removed") return "Removed";
    if (identity?.status === "INACTIVE" || identity?.metadata?.credentialStatus === "Inactive") return "Disabled";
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
export const valueFingerprintOf = (identity) => (identity?.metadata?.hashKind === "SECRET_VALUE_SHA256" ? identity.hash?.slice(0, 12) || "" : "");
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
export const ownerOf = (identity) => identity?.owner?.email || (isCloudIdentity(identity) && identity.metadata?.owner) || "";

export const cloudLogoOf = (sourceType) => (sourceType === "AZURE_FOUNDRY" ? "/public/azure_ai.svg" : "/public/aws_bedrock.svg");
export const CLOUD_SOURCES = [
    { label: "All sources", value: "" },
    { label: "AWS Bedrock", value: "AWS_BEDROCK" },
    { label: "AWS AgentCore", value: "AWS_AGENTCORE" },
    { label: "Azure AI Foundry", value: "AZURE_FOUNDRY" },
];
export const isCloudIdentity = (identity) => CLOUD_SOURCES.some((s) => s.value && s.value === identity?.sourceType);
export const secretNameOf = (identity) => identity?.metadata?.secretArn?.split(":secret:").pop() || identity?.metadata?.secretName || "-";
const SERVICE_CREDENTIAL_TYPES = ["Stored secret", "API key", "OAuth provider"];
export const cloudServiceHostOf = (identity) => [identity?.metadata?.serviceHost, identity?.mcpServerHost]
    .find((host) => host && !host.endsWith(".amazonaws.com")) || "";
export const cloudIconOf = (identity) => (SERVICE_CREDENTIAL_TYPES.includes(identity?.identityType)
    && (assetIconSrc(null, cloudServiceHostOf(identity)) || assetIconSrc(null, identity.metadata?.target || identity.identityName))) || cloudLogoOf(identity?.sourceType);

export function cloudExpiryText(identity) {
    const session = Date.parse(identity?.metadata?.sessionExpiry) / 1000;
    const expiry = identity?.expiryDate || session;
    if (!expiry) return "-";
    const diff = expiry - nowEpoch();
    const [count, unit] = Math.abs(diff) < DAY ? [Math.ceil(Math.abs(diff) / 3600), "hour"] : [Math.ceil(Math.abs(diff) / DAY), "day"];
    const span = `${count} ${unit}${count === 1 ? "" : "s"}`;
    if (!identity.expiryDate) return diff < 0 ? `Last session ended ${span} ago` : `Session live for ${span}`;
    return diff < 0 ? `Expired ${span} ago` : `Expires in ${span}`;
}

const CLOUD_EVENT_LABELS = { GetSecretValue: "Read secret", GetResourceApiKey: "Fetched API key", GetResourceOauth2Token: "Fetched OAuth token" };
export const cloudActivityOf = (identity) => (identity?.metadata?.activity || []).map((item) => ({
    ...item, label: [CLOUD_EVENT_LABELS[item.event] || item.event, item.status === "Failed" && "(failed)"].filter(Boolean).join(" "),
}));

// deviceOs is Go's runtime.GOOS; the Devices tab's OS keys (peopleConstants OS_ICON_KEYS, osLabel) call macOS "macos".
const OS_KEYS = { darwin: "macos", linux: "linux", windows: "windows" };
export const osKeyOf = (identity) => OS_KEYS[identity?.deviceOs] || "";
