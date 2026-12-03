import { assetIconSrc } from "../observe/agentic/AssetIcon";
import MCPIcon from "@/assets/MCP_Icon.svg";
import { agentDisplayName, agentServiceOf, isMcpCredential, kindOf, mcpServerOf, ownerOf, statusOf } from "./identityModel";

// Footprint of one identity, in the AI Inventory's column layout: Employee -> Device -> AI agent ->
// credential -> what it is for (the MCP server, or for an agent login the agent's own service), plus
// open violations by severity. The employee is the agent's signed-in user.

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

    const agent = agentDisplayName(identity.agentName);
    const owner = ownerOf(identity);
    const meta = identity.metadata || {};
    if (owner) add("Employee", { id: "employee", category: "external", label: owner, sub: identity.agentName ? `${agent} login` : "Owner" });
    if (identity.deviceLabel) add("Device", { id: "device", category: "device", label: identity.deviceLabel, sub: "Device" });
    if (identity.agentName) add("AI agent", { id: "agent", category: "agent", label: agent, sub: owner ? `Signed in as ${owner}` : "AI agent", iconSrc: assetIconSrc(null, identity.agentName) || undefined });

    const status = statusOf(identity);
    const credentialSub = [kindOf(identity), identity.identityType, meta.scope].filter(Boolean).join(" · ");
    const issuedBy = [meta.issuer && `issued by ${meta.issuer}`, meta.clientId && `to client ${meta.clientId}`].filter(Boolean).join(" ");
    add("Credential", { id: "identity", category: "tool", label: identity.identityName, sub: credentialSub, tooltip: [identity.identityName, issuedBy].filter(Boolean).join(", "), status: status === "Active" ? undefined : "bad" });

    if (isMcpCredential(identity)) {
        const server = mcpServerOf(identity);
        add("MCP server", { id: "mcp", category: "mcp", label: server, sub: "MCP server", tooltip: `${server}: the account the token belongs to is not visible (the token does not carry it)`, iconSrc: assetIconSrc(null, server) || MCPIcon });
    } else {
        const service = agentServiceOf(identity.agentName);
        if (service) add("Account", { id: "service", category: "external", label: service, sub: [`${agent} account`, meta.subscriptionType && `${meta.subscriptionType} plan`].filter(Boolean).join(" · "), iconSrc: assetIconSrc(null, identity.agentName) || undefined });
    }

    for (let i = 1; i < chain.length; i++) edges.push({ source: chain[i - 1], target: chain[i] });

    const violationNodes = Object.keys(SEVERITY_STATUS)
        .filter((severity) => severityCounts[severity] > 0)
        .map((severity) => ({ id: `sev-${severity}`, category: "violation", label: `${severityCounts[severity]} ${severity.toLowerCase()}`, sub: "Violations", status: SEVERITY_STATUS[severity] }));
    if (violationNodes.length) {
        heads.push("Violations");
        columns.push(violationNodes);
        violationNodes.forEach((n) => edges.push({ source: "identity", target: n.id }));
    }

    return { heads, columns, edges, expandKeys: {} };
}
