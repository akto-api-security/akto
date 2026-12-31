import { assetIconSrc } from "../observe/agentic/AssetIcon";
import MCPIcon from "@/assets/MCP_Icon.svg";
import { osLabel } from "../observe/atlas/devices_employees/peopleConstants";
import { deviceIcon } from "../observe/atlas/devices_employees/transform";
import { agentDisplayName, agentServiceOf, cloudActivityOf, cloudIconOf, cloudLogoOf, cloudServiceHostOf, isCloudIdentity, isMcpCredential, mcpServerOf, osKeyOf, ownerOf, statusOf } from "./identityModel";

// Footprint of one identity, in the AI Inventory's column layout, read as a sentence: the OS user on
// this device uses this AI agent (signed in with its account), which holds this identity, which reaches
// an MCP server or, for the agent's own login, the agent's service. Plus open violations by severity.
// Each node's top line is a fact about it, never the column name.

const SEVERITY_STATUS = { Critical: "bad", High: "bad", Medium: "review", Low: undefined };

export const IDENTITY_FOOTPRINT_LEGEND = [
    { color: "#D72C0D", label: "Expired, disabled or critical/high violations" },
    { color: "#E4C300", label: "Medium violations" },
    { color: "#6200EA", label: "Selected" },
];

// severityCounts: open violations of this identity by severity, e.g. { Critical: 1, High: 2 }.
export function buildIdentityFootprint({ identity, severityCounts = {} }) {
    const heads = [];
    const columns = [];
    const edges = [];
    const chain = [];
    const add = (head, node) => { heads.push(head); columns.push([node]); chain.push(node.id); };

    const cloud = isCloudIdentity(identity);
    const agent = cloud ? identity.agentName : agentDisplayName(identity.agentName);
    const account = cloud ? "" : ownerOf(identity);
    const meta = identity.metadata || {};
    if (identity.osUser) add("User", { id: "user", category: "external", label: identity.osUser, sub: "OS user" });
    if (identity.deviceLabel) add("Device", { id: "device", category: "device", label: identity.deviceLabel, sub: osLabel(osKeyOf(identity)) || "Device", iconSrc: deviceIcon({ os: osKeyOf(identity) }) });
    if (identity.agentName) add("AI agent", { id: "agent", category: "agent", label: agent, sub: account ? `Signed in as ${account}` : "AI agent", iconSrc: cloud ? cloudLogoOf(identity.sourceType) : assetIconSrc(null, identity.agentName) || undefined });

    if (cloud && meta.gateway) add("Gateway", { id: "gateway", category: "mcp", label: meta.gateway, sub: "AgentCore gateway", iconSrc: cloudLogoOf(identity.sourceType) });
    if (cloud && meta.target) add(meta.gateway ? "Tool" : "Used for", { id: "target", category: "mcp", label: meta.target, sub: meta.gateway ? "Gateway tool" : "Used by the agent", iconSrc: assetIconSrc(null, meta.target) || undefined });

    const status = statusOf(identity);
    const credentialSub = [identity.identityType, meta.scope].filter(Boolean).join(" · ");
    const issuedBy = [meta.issuer && `issued by ${meta.issuer}`, meta.clientId && `to client ${meta.clientId}`].filter(Boolean).join(" ");
    add("Identity", { id: "identity", category: "tool", label: identity.identityName, sub: credentialSub, tooltip: [identity.identityName, issuedBy].filter(Boolean).join(", "), status: status === "Active" ? undefined : "bad" });

    const identityColumn = columns.length - 1;
    if (cloud) {
        const host = cloudServiceHostOf(identity);
        if (host) add("Reaches", { id: "mcp", category: "mcp", label: host, sub: "Service", iconSrc: assetIconSrc(null, host) || cloudIconOf(identity) });
    } else if (isMcpCredential(identity)) {
        const server = mcpServerOf(identity);
        add("Reaches", { id: "mcp", category: "mcp", label: server, sub: "MCP server", tooltip: `${server}: the account the token belongs to is not visible (the token does not carry it)`, iconSrc: assetIconSrc(null, server) || MCPIcon });
    } else {
        const service = agentServiceOf(identity.agentName);
        if (service) add("Reaches", { id: "service", category: "agent", label: service, sub: meta.subscriptionType ? `${agent} · ${meta.subscriptionType} plan` : agent, iconSrc: assetIconSrc(null, identity.agentName) || undefined });
    }

    const [latest] = cloudActivityOf(identity);
    if (latest) add("Last observed", { id: "observed", category: "observed", label: latest.label, sub: latest.role ? `by ${latest.role}` : latest.resource, tooltip: `${latest.resource} · ${latest.time}`, status: latest.status === "Failed" ? "bad" : undefined });

    for (let i = 1; i < chain.length; i++) edges.push({ source: chain[i - 1], target: chain[i] });

    const violationNodes = Object.keys(SEVERITY_STATUS)
        .filter((severity) => severityCounts[severity] > 0)
        .map((severity) => ({ id: `sev-${severity}`, category: "violation", label: `${severityCounts[severity]} ${severity.toLowerCase()}`, sub: "Violations", status: SEVERITY_STATUS[severity] }));
    if (violationNodes.length) {
        const next = columns[identityColumn + 1];
        if (next) {
            next.push(...violationNodes);
            heads[identityColumn + 1] = `${heads[identityColumn + 1]} · Violations`;
        } else {
            heads.push("Violations");
            columns.push(violationNodes);
        }
        violationNodes.forEach((n) => edges.push({ source: "identity", target: n.id }));
    }

    return { heads, columns, edges, expandKeys: {} };
}
