import React, { useMemo } from "react";
import { useNavigate } from "react-router-dom";
import {
    Avatar,
    Badge,
    Box,
    Button,
    Divider,
    HorizontalGrid,
    HorizontalStack,
    Icon,
    Link,
    Text,
    Tooltip,
    VerticalStack,
} from "@shopify/polaris";
import { NoteMinor } from "@shopify/polaris-icons";

import AssetTopologyGraph from "@/apps/dashboard/pages/observe/agentic/AssetTopologyGraph";
import DetailGrid from "@/apps/dashboard/pages/observe/agentic/DetailGrid";
import SampleData from "@/apps/dashboard/components/shared/SampleData";
import AllowedAction from "@/apps/dashboard/components/shared/AllowedAction";
import MarkdownViewer from "@/apps/dashboard/components/shared/MarkdownViewer";
import { HighlightedText } from "@/apps/dashboard/components/shared/MarkdownComponents";
import ConversationHistory from "@/apps/dashboard/pages/testing/TestRunResultPage/components/ConversationHistory";
import func from "@/util/func";
import { usePermissions } from "@/util/permissions";
import { getDashboardCategory, categoryToShortName, isEndpointSecurityCategory } from "@/apps/main/labelHelper";
import { getGuardrailRuleInfo } from "@/apps/dashboard/pages/threat_detection/constants/guardrailRuleDefinitions";
import { getOwaspThreatsForRule } from "@/apps/dashboard/pages/guardrails/components/owaspConfig";
import OwaspTag from "@/apps/dashboard/pages/guardrails/components/OwaspTag";
import { selectContextTurns, useContextWindow } from "@/apps/dashboard/pages/threat_detection/components/NearbyMessages";
import { promptTextFromPayload } from "./violationsData";
import ComplianceTags from "@/apps/dashboard/pages/guardrails/components/ComplianceTags";
import VulnerableAppsCveSections from "./vulnerableApps/VulnerableAppsCveSections";

export function HumanResponseBadge({ response }) {
    const key = String(response || "PENDING").toUpperCase();
    const isApproved = key === "APPROVED";
    const isBlocked = key === "BLOCKED";
    return (
        <Badge size="small" status={isApproved ? "success" : isBlocked ? "critical" : "warning"}>
            {isApproved ? "Approved" : isBlocked ? "Denied" : "Pending"}
        </Badge>
    );
}

export function isHumanApprovalPending(response) {
    const key = String(response || "PENDING").toUpperCase();
    return key !== "APPROVED" && key !== "BLOCKED";
}

const PENDING_HUMAN_APPROVAL_TOOLTIP = "Events waiting for you to approve or block";

export function humanApprovalTabAccessibilityLabel(count) {
    const n = typeof count === "number" && count > 0 ? count : 0;
    return n > 0
        ? `Human Approval, ${n.toLocaleString()} events pending a decision`
        : "Human Approval";
}

export function HumanApprovalTabLabel({ count }) {
    const n = typeof count === "number" && count > 0 ? count : 0;
    if (n === 0) {
        return (
            <span style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
                Human Approval
                <Badge size="small" status="info">Beta</Badge>
            </span>
        );
    }
    return (
        <Tooltip content={PENDING_HUMAN_APPROVAL_TOOLTIP} dismissOnMouseOut>
            <span style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
                Human Approval
                <Badge size="small" status="info">Beta</Badge>
                <Badge size="small">{n.toLocaleString()}</Badge>
            </span>
        </Tooltip>
    );
}

export function HumanApprovalActions({ pending, response, onApprove, onBlock, loading, subtle, allowed = true }) {
    if (!pending) {
        return <HumanResponseBadge response={response} />;
    }
    return (
        <>
            <AllowedAction allowed={allowed}>
                <Button size="slim" primary={!subtle} plain={!!subtle} loading={loading} onClick={onApprove}>Approve</Button>
            </AllowedAction>
            <AllowedAction allowed={allowed}>
                <Button size="slim" destructive plain={!!subtle} loading={loading} onClick={onBlock}>Deny</Button>
            </AllowedAction>
        </>
    );
}

// ─── Evidence block (Blocked Prompt / Suspicious Skill / Suspicious Config) ──────

export function EvidenceBlock({ evidence }) {
    if (!evidence) return null;
    const name = evidence.author || evidence.heading;
    // Carry the current category, same as the policy link below: a new tab has no PersistStore
    // session, so without it the page opens under API Security and renders blank.
    const assetCategoryShort = categoryToShortName[getDashboardCategory()];
    const assetUrl = evidence.apiCollectionId
        ? `/dashboard/observe/inventory/${evidence.apiCollectionId}?agentic_view=skills`
            + (assetCategoryShort ? `&category=${assetCategoryShort}` : "")
        : null;
    return (
        <Box borderRadius="2">
            <VerticalStack gap="3">
                <HorizontalStack gap="1" blockAlign="center">
                    <Text variant="headingXs" color="subdued">{evidence.title}</Text>
                    {assetUrl && (
                        <>
                            <Text variant="headingXs" color="subdued">/</Text>
                            <Link url={assetUrl} target="_blank">
                                <Text variant="headingXs">{evidence.assetName}</Text>
                            </Link>
                        </>
                    )}
                </HorizontalStack>
                <Box className="violation-evidence-author-row">
                    {evidence.author
                        ? <Avatar size="small" name={evidence.author} initials={func.initials(evidence.author)} />
                        : <Box paddingBlockStart="05"><Icon source={NoteMinor} color="critical" /></Box>}
                    <Box className="violation-evidence-quote" width="100%">
                        <VerticalStack gap="1">
                            {name && (
                                <HorizontalStack align="space-between" blockAlign="center" wrap={false}>
                                    <Box className="violation-evidence-name">
                                        <Text variant="bodySm" fontWeight="semibold">{name}</Text>
                                    </Box>
                                    {evidence.time && <Text variant="bodySm" color="subdued">{evidence.time}</Text>}
                                </HorizontalStack>
                            )}
                            <Box className="violation-evidence-clamp">
                                <HighlightedText text={evidence.text} highlights={evidence.highlights} mono={evidence.mono} />
                            </Box>
                        </VerticalStack>
                    </Box>
                </Box>
            </VerticalStack>
        </Box>
    );
}

// Render the trigger reason, linking the policy name when present.
function TriggerReason({ reason, policyName }) {
    if (!reason) return null;
    if (policyName && reason.includes(policyName)) {
        const [before, after] = reason.split(policyName);
        // Include the current category (AGENTIC/ENDPOINT) so a fresh tab — which has no
        // PersistStore session and would otherwise default to API_SECURITY — lands in the
        // right module instead of hanging on "Loading guardrail policies...".
        const categoryShort = categoryToShortName[getDashboardCategory()];
        const policyUrl = `/dashboard/guardrails/policies?policy=${encodeURIComponent(policyName)}`
            + (categoryShort ? `&category=${categoryShort}` : "");
        return (
            <Text variant="bodyMd" as="span">
                {before}
                <Link url={policyUrl} external>{policyName}</Link>
                {after}
            </Text>
        );
    }
    return <Text variant="bodyMd">{reason}</Text>;
}

// ─── Overview tab ───────────────────────────────────────────────────────────────

// ─── Topology builder ───────────────────────────────────────────────────────────
// Builds ReactFlow nodes + edges from a violation topology object so OverviewSection
// stays lean. Node type "topoNode" is registered in AssetTopologyGraph (TOPO_NODE_TYPES).

function buildViolationTopo(topology) {
    if (!topology) return null;
    const { user, agent, model, skill, tool } = topology;
    const node = (id, category, type, label, x) => ({
        id, type: "topoNode", draggable: false,
        position: { x, y: 0 },
        data: { component: { category, type, label } },
    });
    const edge = (id, source, target, stroke) => ({
        id, source, target, type: "smoothstep", style: { stroke, strokeWidth: 1.5 },
    });

    if (skill) {
        return {
            nodes: [
                node("user",  "external",  "User",     user,  0),
                node("agent", "agent",     "AI Agent", agent, 200),
                node("skill", "skill",     "Skill",    skill, 400),
                node("model", "ai-model",  "AI Model", model, 600),
            ],
            edges: [
                edge("e1", "user",  "agent", "#9CA3AF"),
                edge("e2", "agent", "skill", "#7C3AED"),
                edge("e3", "skill", "model", "#ec4899"),
            ],
        };
    }
    if (tool) {
        return {
            nodes: [
                node("user",  "external", "User",      user,  0),
                node("agent", "agent",    "AI Agent",  agent, 260),
                node("tool",  "mcp",      "Tool Call", tool,  520),
            ],
            edges: [
                edge("e1", "user",  "agent", "#9CA3AF"),
                edge("e2", "agent", "tool",  "#4cbebb"),
            ],
        };
    }
    return {
        nodes: [
            node("user",  "external",  "User",     user,  0),
            node("agent", "agent",     "AI Agent", agent, 260),
            node("model", "ai-model",  "AI Model", model, 520),
        ],
        edges: [
            edge("e1", "user",  "agent", "#9CA3AF"),
            edge("e2", "agent", "model", "#ec4899"),
        ],
    };
}

export function OverviewSection({ row, detail }) {
    const topo = useMemo(() => buildViolationTopo(detail?.topology), [detail]);

    const guardrailRuleInfo = useMemo(
        () => getGuardrailRuleInfo(row.violation, row.policyName),
        [row.violation, row.policyName],
    );

    // Only render sections when a specific rule matched. On no-match we deliberately show no
    // sections rather than a generic guardrail catalogue - it's not specific to the event that
    // fired (e.g. a Skill violation showing "Content Filters / Denied Topics" filler). The rest of
    // the Overview (evidence, trigger reason, detection grid, topology, OWASP/compliance) still renders.
    const guardrailSections = useMemo(() => {
        if (guardrailRuleInfo) {
            return [{
                heading: guardrailRuleInfo.heading,
                description: null,
                subSections: guardrailRuleInfo.overview.map(o => ({ subHeading: o.heading, description: o.body })),
            }];
        }
        return [];
    }, [guardrailRuleInfo]);

    const owaspThreats = useMemo(() => getOwaspThreatsForRule(row.violation), [row.violation]);

    const gridItems = [
        { label: "Detected", value: func.epochToDateTime(row.detected) },
        // Atlas only: deviceId is the event's host, which really is a device there
        // (harshith-s-macbook-pro-...). On Argus the same field is a service hostname, so
        // labelling it "Device ID" is wrong - the Agentic Asset column already shows it.
        ...(isEndpointSecurityCategory() ? [{ label: "Device ID", value: detail?.deviceId || "N/A" }] : []),
        { label: "Session ID", value: detail?.sessionId || "N/A" },
    ];

    const hasCompliance = row.complianceMap && Object.keys(row.complianceMap).length > 0;
    const hasBottomSection = owaspThreats.length > 0 || hasCompliance;

    return (
        <VerticalStack gap="0">
            {/* 1. Guardrail Violation — evidence + trigger reason */}
            <Box padding="4" background="bg-critical-subdued">
                <VerticalStack gap="3">
                    <EvidenceBlock evidence={detail?.evidence} />
                    {detail?.triggerReason && (
                        <TriggerReason reason={detail.triggerReason} policyName={detail.policyName} />
                    )}
                </VerticalStack>
            </Box>

            <Divider />

            {/* 2. Detected / Device ID / Session ID */}
            <Box padding="4">
                <DetailGrid items={gridItems} columns={3} />
            </Box>

            {detail?.vulnerableApps ? (
                <>
                    <Divider />
                    <VulnerableAppsCveSections apps={detail.vulnerableApps} />
                </>
            ) : detail?.overview && (
                <>
                    <Divider />
                    <MarkdownViewer markdown={detail.overview} />
                </>
            )}

            {guardrailSections.length > 0 && !detail?.overview && (
                <>
                    <Divider />

                    {/* 3. Numbered guardrail sections */}
                    <Box padding="4">
                        <VerticalStack gap="5">
                            {guardrailSections.map((section, sectionIdx) => (
                                <React.Fragment key={sectionIdx}>
                                    <VerticalStack gap="3">
                                        <Text variant="headingMd" fontWeight="bold">
                                            {sectionIdx + 1}. {section.heading}
                                        </Text>
                                        {section.description && (
                                            <Text variant="bodyMd">{section.description}</Text>
                                        )}
                                        {section.subSections && section.subSections.length > 0 && (
                                            <VerticalStack gap="3" paddingBlockStart="2">
                                                {section.subSections.map((sub, subIdx) => (
                                                    <VerticalStack key={subIdx} gap="2">
                                                        <Text variant="headingSm" fontWeight="semibold">
                                                            {sub.subHeading}:
                                                        </Text>
                                                        {sub.description && (
                                                            <Text variant="bodyMd">{sub.description}</Text>
                                                        )}
                                                        {sub.items && sub.items.length > 0 && (
                                                            <Box paddingInlineStart="4" paddingBlockStart="1">
                                                                <VerticalStack gap="2">
                                                                    {sub.items.map((item, itemIdx) => (
                                                                        <Text key={itemIdx} variant="bodyMd">• {item}</Text>
                                                                    ))}
                                                                </VerticalStack>
                                                            </Box>
                                                        )}
                                                    </VerticalStack>
                                                ))}
                                            </VerticalStack>
                                        )}
                                    </VerticalStack>
                                    {sectionIdx < guardrailSections.length - 1 && (
                                        <Box paddingBlockStart="4"><Divider /></Box>
                                    )}
                                </React.Fragment>
                            ))}
                        </VerticalStack>
                    </Box>
                </>
            )}

            {topo && (
                <>
                    <Divider />

                    {/* 4. Asset topology */}
                    <Box padding="4">
                        <AssetTopologyGraph nodes={topo.nodes} edges={topo.edges} />
                    </Box>
                </>
            )}

            {/* 5. OWASP + Compliance — only when data exists */}
            {hasBottomSection && (
                <>
                    <Divider />
                    <Box padding="4">
                        <VerticalStack gap="4">
                            {owaspThreats.length > 0 && <OwaspTag threats={owaspThreats} />}
                            {hasCompliance && <ComplianceTags complianceMap={row.complianceMap} showDivider={false} />}
                        </VerticalStack>
                    </Box>
                </>
            )}
        </VerticalStack>
    );
}

// ─── Nearby messages ─────────────────────────────────────────────────────────────
// Same messages as the Threat Activity flyout (shared fetch + selection), but rendered the way
// this tab renders the flagged prompt: just the prompt text, no chat bubbles or responses.

function NearbyMessagesSection({ host, anchorTimestamp }) {
    const { contextWindow, loading } = useContextWindow(host, anchorTimestamp);
    const prompts = useMemo(
        () => selectContextTurns(contextWindow)
            .map(({ turn, isAnchor }) => ({ turn, isAnchor, text: promptTextFromPayload(turn?.queryPayload) }))
            .filter(({ text }) => text),
        [contextWindow],
    );

    if (!loading && prompts.length === 0) return null;

    return (
        <>
            <Divider />
            <Box padding="4">
                <VerticalStack gap="3">
                    <Text variant="headingMd" color="subdued">Nearby Messages</Text>
                    {loading
                        ? <Text variant="bodySm" color="subdued">Loading nearby messages...</Text>
                        : prompts.map(({ turn, isAnchor, text }, idx) => (
                            <VerticalStack gap="1" key={idx}>
                                <HorizontalStack gap="2" blockAlign="center">
                                    {turn.latestTimestamp ? (
                                        <Text variant="bodySm" color="subdued">
                                            {func.epochToDateTime(Math.floor(turn.latestTimestamp / 1000))}
                                        </Text>
                                    ) : null}
                                    {isAnchor && <Badge size="small" status="critical">Current Message</Badge>}
                                </HorizontalStack>
                                <HighlightedText text={text} mono />
                            </VerticalStack>
                        ))}
                </VerticalStack>
            </Box>
        </>
    );
}

// ─── Prompt & Response tab ────────────────────────────────────────────────────────

export function PromptResponseSection({ detail, host, anchorTimestamp }) {
    const pr = detail?.promptResponse;
    const hasPrompt = !!pr?.promptBody;
    const hasResponse = !!(pr && (pr.behaviour || pr.blockedBy || pr.blockedAt || pr.reason || pr.message || pr.responseBody));
    const nearbyMessages = <NearbyMessagesSection host={host} anchorTimestamp={anchorTimestamp} />;

    if (!hasPrompt && !hasResponse) {
        return (
            <VerticalStack gap="0">
                <Box padding="8">
                    <VerticalStack gap="1" inlineAlign="center">
                        <Text variant="bodySm" fontWeight="semibold">No prompt or response data</Text>
                        <Text variant="bodySm" color="subdued">This violation has no captured prompt or response payload.</Text>
                    </VerticalStack>
                </Box>
                {nearbyMessages}
            </VerticalStack>
        );
    }

    // epoch or ISO string
    const blockedAtDisplay = (() => {
        if (!pr.blockedAt) return "N/A";
        if (typeof pr.blockedAt === "number") return func.epochToDateTime(pr.blockedAt);
        const d = new Date(pr.blockedAt);
        return Number.isNaN(d.getTime()) ? pr.blockedAt : d.toLocaleString();
    })();

    const responseItems = [
        { label: "Behaviour", value: pr.behaviour ? func.toSentenceCase(pr.behaviour) : "N/A" },
        { label: "Blocked At", value: blockedAtDisplay },
        { label: "Blocked By", value: pr.blockedBy || "N/A" },
    ];

    return (
        <VerticalStack gap="0">
            <Box padding="4">
                <VerticalStack gap="3">
                    <Text variant="headingMd" color="subdued">{pr.valueLabel || "Flagged Content"}</Text>
                    {!hasPrompt
                        ? <Text variant="bodySm" color="subdued">No content captured for this violation.</Text>
                        : pr.valueLabel === "Prompt"
                            ? <HighlightedText text={pr.promptBody} highlights={pr.highlights} mono />
                            : (
                                <SampleData
                                    data={{
                                        message: pr.promptBody,
                                        vulnerabilitySegments: (pr.highlights || []).map((highlight) =>
                                            typeof highlight === "string"
                                                ? { phrase: highlight }
                                                : { ...highlight, includeKeyInHighlight: true }
                                        ),
                                    }}
                                    editorLanguage="plaintext"
                                    minHeight="400px"
                                    readOnly
                                    wordWrap
                                />
                            )}
                    {pr.responseBody && (
                        <VerticalStack gap="3">
                            <Text variant="headingMd" color="subdued">Response Body</Text>
                            <SampleData
                                data={{
                                    message: pr.responseBody,
                                    vulnerabilitySegments: (pr.responseHighlights || []).map((phrase) => ({ phrase })),
                                }}
                                editorLanguage="plaintext"
                                minHeight="200px"
                                readOnly
                                wordWrap
                            />
                        </VerticalStack>
                    )}
                </VerticalStack>
            </Box>

            <Divider />

            <Box padding="4">
                <VerticalStack gap="4">
                    <Text variant="headingMd" color="subdued">Response</Text>
                    <HorizontalGrid columns={3} gap="3">
                        {responseItems.map((item) => (
                            <VerticalStack gap="1" key={item.label}>
                                <Text variant="bodySm" fontWeight="semibold" color="subdued">{item.label}</Text>
                                <Text variant="bodyMd">{item.value}</Text>
                            </VerticalStack>
                        ))}
                    </HorizontalGrid>
                    {pr.reason && (
                        <VerticalStack gap="1">
                            <Text variant="bodySm" fontWeight="semibold" color="subdued">Reason</Text>
                            <Text variant="bodyMd">{pr.reason}</Text>
                        </VerticalStack>
                    )}
                    {pr.message && (
                        <VerticalStack gap="1">
                            <Text variant="bodySm" fontWeight="semibold" color="subdued">Message</Text>
                            <Text variant="bodyMd">{pr.message}</Text>
                        </VerticalStack>
                    )}
                </VerticalStack>
            </Box>

            {nearbyMessages}
        </VerticalStack>
    );
}

// ─── Chat Session tab ───────────────────────────────────────────────────────────
// Normalises violation message format → ConversationHistory's expected shape, then
// delegates rendering to the shared ConversationHistory component.

export function ChatSessionSection({ messages = [], highlights = [] }) {
    if (!messages.length) {
        return (
            <Box padding="8">
                <VerticalStack gap="1" inlineAlign="center">
                    <Text variant="bodySm" fontWeight="semibold">No chat session</Text>
                    <Text variant="bodySm" color="subdued">This violation has no associated conversation.</Text>
                </VerticalStack>
            </Box>
        );
    }

    const conversations = messages.map(m => ({
        role: m.type === "request" ? "user" : "assistant",
        message: m.text,
        creationTimestamp: m.timestamp,
        validation: !!m.isVulnerable,
        customLabel: m.author,
    }));

    return (
        <Box padding="2">
            <ConversationHistory conversations={conversations} highlights={highlights} enableBlockedStyling />
        </Box>
    );
}

// ─── File tab (Skill.md / Config.json) ──────────────────────────────────────────

export function FileSection({ detail }) {
    if (!detail?.fileContent) return null;
    return (
        <Box padding="4">
            <SampleData
                data={{
                    message: detail.fileContent,
                    vulnerabilitySegments: (detail.fileHighlights || []).map((highlight) =>
                        typeof highlight === "string"
                            ? { phrase: highlight }
                            : { ...highlight, includeKeyInHighlight: true }
                    ),
                }}
                editorLanguage={detail.fileLanguage || "json"}
                minHeight="640px"
                readOnly
                wordWrap
            />
        </Box>
    );
}

// ─── Remediation tab ────────────────────────────────────────────────────────────

export function RemediationSection({ markdown }) {
    if (!markdown) {
        return (
            <Box padding="8">
                <Text variant="bodySm" color="subdued">No remediation guidance available.</Text>
            </Box>
        );
    }
    return <MarkdownViewer markdown={markdown} />;
}

const TRACES_PATH = "/dashboard/observe/llm-observability";

const INSTALLER_SESSION_HEADER = "x-akto-installer-akto_session_id";

function parseObject(value) {
    if (value && typeof value === "object") return value;
    try {
        const parsed = JSON.parse(value);
        return parsed && typeof parsed === "object" ? parsed : null;
    } catch {
        return null;
    }
}

function sessionIdFromPayload(payload) {
    const headers = parseObject(parseObject(payload)?.requestHeaders);
    if (!headers) return "";
    const key = Object.keys(headers).find(k => k.toLowerCase() === INSTALLER_SESSION_HEADER);
    const value = key ? headers[key] : "";
    return typeof value === "string" ? value : "";
}

export function OpenTraceButton({ traceId, payload }) {
    const { canOpen } = usePermissions();
    const navigate = useNavigate();
    const sessionId = traceId ? "" : sessionIdFromPayload(payload);
    if ((!traceId && !sessionId) || !isEndpointSecurityCategory() || !canOpen(TRACES_PATH) || window.STIGG_FEATURE_WISE_ALLOWED?.AGENT_TRAFFIC_LOGS?.isGranted !== true) return null;
    const link = traceId ? { traceId, contextSource: "ENDPOINT" } : { sessionId, contextSource: "ENDPOINT" };
    return (
        <Button size="slim" onClick={() => navigate(`${TRACES_PATH}?${new URLSearchParams(link)}`)}>
            Open trace
        </Button>
    );
}
