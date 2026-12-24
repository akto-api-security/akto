import { assetIconSrc } from "../observe/agentic/AssetIcon";
import MCPIcon from "@/assets/MCP_Icon.svg";
import { osLabel } from "../observe/atlas/devices_employees/peopleConstants";
import { deviceIcon } from "../observe/atlas/devices_employees/transform";
import { agentDisplayName, agentServiceOf, awsIdentityDetails, awsIdentityLogo, awsIdentitySummary, awsTargetLogo, bedrockLogo, awsResourceName, isAwsIdentity, isMcpCredential, mcpServerOf, osKeyOf, ownerOf, statusOf } from "./identityModel";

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

    const cloud = isAwsIdentity(identity);
    const agent = cloud ? identity.agentName : agentDisplayName(identity.agentName);
    const account = ownerOf(identity);
    const meta = cloud ? awsIdentityDetails(identity) : identity.metadata || {};
    if (identity.osUser) add("User", { id: "user", category: "external", label: identity.osUser, sub: "OS user" });
    if (identity.deviceLabel) add("Device", { id: "device", category: "device", label: identity.deviceLabel, sub: osLabel(osKeyOf(identity)) || "Device", iconSrc: deviceIcon({ os: osKeyOf(identity) }) });
    const standaloneGateway = cloud && meta.discovery?.resourceType === "GATEWAY";
    const iamUser = cloud && meta.discovery?.resourceType === "IAM_USER";
    if (iamUser && meta.keyIdSuffix) add("IAM user", { id: "user", category: "external", label: agent, sub: "AWS IAM" });
    if (identity.agentName && !standaloneGateway && !iamUser) add("AI agent", { id: "agent", category: "agent", label: agent, sub: cloud ? meta.discovery?.resourceType || "AWS" : account ? `Signed in as ${account}` : "AI agent", iconSrc: cloud ? bedrockLogo : assetIconSrc(null, identity.agentName) || undefined });
    if (cloud && meta.runtime && meta.discovery?.resourceType !== "RUNTIME") {
        add("Runtime", { id: "runtime", category: "agent", label: meta.runtime, sub: "AgentCore Runtime", iconSrc: bedrockLogo, tooltip: meta.discovery?.runtimeArn });
    }
    if (cloud && (meta.gateway || standaloneGateway)) {
        add("Gateway", { id: "gateway", category: "mcp", label: meta.gateway || agent, sub: isMcpCredential(identity) ? "AgentCore MCP gateway" : "AgentCore Gateway", tooltip: meta.gatewayArn, iconSrc: MCPIcon });
    }

    const status = statusOf(identity);
    const credentialSub = [cloud ? awsIdentitySummary(identity) : identity.identityType, meta.scope].filter(Boolean).join(" · ");
    const issuedBy = [meta.issuer && `issued by ${meta.issuer}`, meta.clientId && `to client ${meta.clientId}`].filter(Boolean).join(" ");
    add("Identity", { id: "identity", category: "tool", label: identity.identityName, iconSrc: cloud ? awsIdentityLogo(identity) : undefined, sub: credentialSub, tooltip: [identity.identityName, issuedBy].filter(Boolean).join(", "), status: status === "Active" ? undefined : "bad" });

    if (cloud) {
        if (iamUser && identity.identityType !== "IAM access key") {
            add("Service", { id: "service", category: "external", label: "Amazon Bedrock", sub: meta.credentialStatus || meta.evidence });
        } else if (meta.targets.length) {
            heads.push("Target");
            columns.push(meta.targets.map((t, i) => {
                const id = `target-${i}`;
                edges.push({ source: "identity", target: id });
                return { id, category: "external", label: t.target, iconSrc: awsTargetLogo(t) || MCPIcon, sub: t.tools, tooltip: [t.authentication, t.selectors, t.mcpHost].filter(Boolean).join(" · ") };
            }));
            const functions = [];
            meta.targets.forEach((t, i) => {
                if (!t.functionArn) return;
                const id = `function-${i}`;
                edges.push({ source: `target-${i}`, target: id });
                functions.push({ id, category: "tool", label: awsResourceName(t.functionArn), sub: "AWS Lambda", iconSrc: "/public/aws_lambda.svg", tooltip: t.functionArn });
            });
            if (functions.length) {
                heads.push("Function");
                columns.push(functions);
            }
        } else if (meta.target) {
            add("Target", { id: "target", category: "external", label: meta.target, sub: meta.tools });
        }
    } else if (isMcpCredential(identity)) {
        const server = mcpServerOf(identity);
        add("Reaches", { id: "mcp", category: "mcp", label: server, sub: "MCP server", tooltip: `${server}: the account the token belongs to is not visible (the token does not carry it)`, iconSrc: assetIconSrc(null, server) || MCPIcon });
    } else {
        const service = agentServiceOf(identity.agentName);
        if (service) add("Reaches", { id: "service", category: "agent", label: service, sub: meta.subscriptionType ? `${agent} · ${meta.subscriptionType} plan` : agent, iconSrc: assetIconSrc(null, identity.agentName) || undefined });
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
