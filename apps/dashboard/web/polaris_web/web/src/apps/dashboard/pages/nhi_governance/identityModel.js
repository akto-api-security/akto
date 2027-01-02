import formatDisplayName, { CLIENT_TAG_ALIASES, getDomainForFavicon, resolveClientKey } from "../observe/agentic/mcpClientHelper";

// Shared shaping of an NHI identity for the Identities page, its flyout and footprint. Agent and MCP
// server names come from discovery's own naming (the same helpers the AI Inventory uses).

const DAY = 24 * 60 * 60;
export const EXPIRING_SOON_DAYS = 30;

export const agentDisplayName = (agentName) => (agentName ? formatDisplayName(resolveClientKey(agentName)) : "-");

// What a credential gives access to, as stored by the backend (usedFor).
// Include the wire values behind friendly names, e.g. "Claude CLI" also covers claude-code.
export function matchingAgentNames(search) {
    const term = search?.trim().toLowerCase();
    if (!term) return undefined;
    const names = new Set();
    for (const [variant, key] of Object.entries(CLIENT_TAG_ALIASES)) {
        if (agentDisplayName(key).toLowerCase().includes(term)) {
            names.add(variant);
            names.add(key);
        }
    }
    return names.size ? [...names] : undefined;
}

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
export const ownerOf = (identity) => identity?.owner?.email || "";

// deviceOs is Go's runtime.GOOS; the Devices tab's OS keys (peopleConstants OS_ICON_KEYS, osLabel) call macOS "macos".
const OS_KEYS = { darwin: "macos", linux: "linux", windows: "windows" };
export const osKeyOf = (identity) => OS_KEYS[identity?.deviceOs] || "";
