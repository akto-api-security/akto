import formatDisplayName, { getDomainForFavicon, resolveClientKey } from "../observe/agentic/mcpClientHelper";

// Shared shaping of an NHI identity for the Identities page, its flyout and footprint. Agent and MCP
// server names come from discovery's own naming (the same helpers the AI Inventory uses).

const DAY = 24 * 60 * 60;
export const EXPIRING_SOON_DAYS = 30;

export const agentDisplayName = (agentName) => (agentName ? formatDisplayName(resolveClientKey(agentName)) : "-");

// Host of the MCP server the credential is for ("mcp.linear.app"), or its config name.
export function mcpServerOf(identity) {
    const meta = identity?.metadata || {};
    if (meta.serverUrl) {
        try {
            return new URL(meta.serverUrl).host;
        } catch {
            return meta.serverUrl;
        }
    }
    return meta.mcpServer || "";
}

export const nowEpoch = () => Math.floor(Date.now() / 1000);

export function statusOf(identity) {
    if (identity?.status === "INACTIVE") return "Disabled";
    if (identity?.expiryDate > 0 && identity.expiryDate < nowEpoch()) return "Expired";
    return "Active";
}

// An MCP credential is linked to the MCP server it is for; anything else an agent holds is its own login.
export const isMcpCredential = (identity) => identity?.mcpServerCollectionId != null || !!mcpServerOf(identity);
export const kindOf = (identity) => (isMcpCredential(identity) ? "MCP credential" : "Agent login");

// The service an agent's own login is for (e.g. claude.ai for Claude CLI), from discovery's client list.
export const agentServiceOf = (agentName) => getDomainForFavicon(agentName) || "";

// The access token's expiry, when the agent's store records it (the identity itself is the refresh token).
export const accessTokenExpiry = (identity) => Number(identity?.metadata?.accessTokenExpiresAt) || 0;

export function expiryText(expiryDate) {
    if (!expiryDate) return "Not recorded";
    const diff = expiryDate - nowEpoch();
    const abs = Math.abs(diff);
    const span = abs < DAY ? `${Math.max(1, Math.round(abs / 3600))}h` : `${Math.round(abs / DAY)}d`;
    return diff < 0 ? `Expired ${span} ago` : `in ${span}`;
}

export function isExpiringSoon(expiryDate) {
    const diff = (expiryDate || 0) - nowEpoch();
    return expiryDate > 0 && diff >= 0 && diff <= EXPIRING_SOON_DAYS * DAY;
}

export const ownerOf = (identity) => identity?.owner?.email || identity?.owner?.name || "";
