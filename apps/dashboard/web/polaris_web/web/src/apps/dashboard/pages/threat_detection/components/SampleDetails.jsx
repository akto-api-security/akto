import { Badge, Box, Button, ChoiceList, Divider, HorizontalStack, Modal, Text, TextField, VerticalStack, Popover, ActionList, Avatar, Spinner } from "@shopify/polaris";
import FlyLayout from "../../../components/layouts/FlyLayout";
import SampleDataList from "../../../components/shared/SampleDataList";
import SampleData from "../../../components/shared/SampleData";
import { skillBlockTarget } from "../../guardrails/violations/SkillBlockAction";
import { RemediationSection, EvidenceBlock, HumanApprovalActions, OpenTraceButton, isHumanApprovalPending as isPendingHumanResponse } from "@/apps/dashboard/pages/guardrails/violations/ViolationFlyoutSections";
import NearbyMessages from "./NearbyMessages";
import LayoutWithTabs from "../../../components/layouts/LayoutWithTabs";
import func from "@/util/func";
import { useEffect, useMemo, useState } from "react";
import testingApi from "../../testing/api"
import threatDetectionApi from "../api"
import guardrailApi from "../../guardrails/api"
import SessionStore from "../../../../main/SessionStore";
import { isServerApproved, buildApprovedByPolicy } from "../../guardrails/utils";
import issuesApi from "../../issues/api"
import MarkdownViewer from "../../../components/shared/MarkdownViewer";
import TooltipText from "../../../components/shared/TooltipText";
import ActivityTracker from "../../dashboard/components/ActivityTracker";
import settingFunctions from "../../settings/module";
import JiraTicketCreationModal from "../../../components/shared/JiraTicketCreationModal";
import transform from "../../testing/transform";
import issuesFunctions from "../../issues/module";
import { GUARDRAIL_REMEDIATION_MARKDOWN, SETTINGS_RISK_CONFIGS } from "../constants/guardrailDescriptions";
import { extractOverviewAndRemediation, extractBehaviour, isBackfillRefId, extractRuleViolated, resolveComplianceClauseMap, storedRemediationMarkdown } from "../utils/formatUtils";
import { getGuardrailRuleInfo } from "../constants/guardrailRuleDefinitions";
import { getOwaspThreatsForRule } from "../../guardrails/components/owaspConfig";
import { isAgenticSecurityCategory, isEndpointSecurityCategory } from "../../../../main/labelHelper";
import OwaspTag from "../../guardrails/components/OwaspTag";
import ComplianceTags from "../../guardrails/components/ComplianceTags";
import { parseConfigEvidence } from "../../guardrails/violations/violationsData";
import { buildEvidenceVulnerabilitySegments } from "../utils/evidenceHighlight";
import sampleDataTransform from "../../../components/shared/customDiffEditor";
import { usePermissions, withPermissions } from "@/util/permissions";
import AllowedAction from "../../../components/shared/AllowedAction";
import ReviewCaseModal from "../../guardrails/components/ReviewCaseModal";
import CasePanel from "../../guardrails/components/CasePanel";
import useCaseOwners from "../utils/useCaseOwners";
import { applyCaseUpdate, buildCaseTimeline } from "../utils/caseManagement";

// For config-scan events: pull evidence/message/config_content out of the sample's raw orig.
// requestPayload is normally valid JSON (repaired server-side if PII redaction corrupted it);
// the regex fallback below only matters for older, unrepaired data. Returns null for non-config samples.
function _configFromOrig(orig, ruleViolated) {
    if (typeof orig !== "string") return null;
    let outer; try { outer = JSON.parse(orig); } catch (e) { return null; }
    const rp = outer && outer.requestPayload;
    if (typeof rp !== "string" || rp.indexOf('"config_content"') === -1) return null;

    let wrapper;
    try {
        wrapper = JSON.parse(rp);
    } catch (e) {
        const grab = (key) => {
            const m = rp.match(new RegExp('"' + key + '"\\s*:\\s*"((?:[^"\\\\]|\\\\.)*)"'));
            if (!m) return null;
            try { return JSON.parse('"' + m[1] + '"'); } catch (e2) { return m[1]; }
        };
        const ccMatch = rp.match(/"config_content"\s*:\s*"([\s\S]*)"\s*}\s*$/);
        let cc = null;
        if (ccMatch) { try { cc = JSON.parse('"' + ccMatch[1] + '"'); } catch (e2) { cc = ccMatch[1]; } }
        wrapper = { evidence: grab("evidence"), message: grab("message"), config_content: cc };
    }

    const evidence = wrapper.evidence != null ? String(wrapper.evidence) : null;
    const message = wrapper.message != null ? String(wrapper.message) : null;
    const cc = wrapper.config_content;

    let configContent;
    if (cc != null && typeof cc === "object") configContent = JSON.stringify(cc, null, 2);
    else { configContent = String(cc == null ? "" : cc); try { configContent = JSON.stringify(JSON.parse(configContent), null, 2); } catch (e) { } }

    // The flagged field's leaf key, its value, and the 1-based line where the field appears
    // in configContent (JSON "key" or TOML key =), for the label + highlight.
    const { field, value } = parseConfigEvidence(evidence, ruleViolated);
    let fieldLine = 0;
    if (field) {
        const re = new RegExp('(^|[^A-Za-z0-9_])' + field.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '([^A-Za-z0-9_]|$)');
        const idx = configContent.split("\n").findIndex(l => re.test(l));
        fieldLine = idx === -1 ? 0 : idx + 1;
    }
    return { evidence, message, configContent, field, value, fieldLine };
}

// Self-contained approve button + modal. Kept as its own component so typing the duration
// re-renders only this small tree, not the whole SampleDetails flyout (which caused a flash).
function ApproveServerButton({ policyName, serverId, alreadyApproved }) {
    const { canCall } = usePermissions();
    const setGuardrailApprovedByPolicy = SessionStore((state) => state.setGuardrailApprovedByPolicy);
    const [modalActive, setModalActive] = useState(false);
    const [mode, setMode] = useState("ALWAYS"); // ALWAYS | DURATION
    const [days, setDays] = useState("7");
    const [loading, setLoading] = useState(false);

    if (alreadyApproved) {
        return <Badge tone="success">Approved</Badge>;
    }

    if (!func.canManageGuardrailPolicies()) {
        return null;
    }

    const openModal = () => { setMode("ALWAYS"); setDays("7"); setModalActive(true); };

    const handleApprove = async () => {
        if (!policyName) { func.setToast(true, true, "Could not resolve the policy for this event"); return; }
        if (!serverId)   { func.setToast(true, true, "Could not resolve the server for this event"); return; }
        let value = 0;
        if (mode === "DURATION") {
            value = parseInt(days, 10);
            if (!Number.isInteger(value) || value <= 0) { func.setToast(true, true, "Enter a valid number of days"); return; }
        }
        setLoading(true);
        try {
            // request util rejects (and toasts the backend error) on non-2xx, so reaching here = success.
            await guardrailApi.approveServerForPolicy({
                policyName,
                approvedServerId: serverId,
                approvedServerName: serverId,
                approvalMode: mode,
                approvalValue: value,
            });
            const scope = mode === "DURATION" ? `for ${value} day(s)` : "always";
            func.setToast(true, false, `Approved ${serverId} ${scope}`);
            setModalActive(false);
            // Refresh the approved-servers map so the button flips to the green "Approved" badge.
            try {
                const resp = await guardrailApi.fetchGuardrailPolicies();
                setGuardrailApprovedByPolicy(buildApprovedByPolicy(resp?.guardrailPolicies));
            } catch { /* keep stale map on refresh failure */ }
        } catch {
            // Error toast already surfaced by the request interceptor; keep the modal open.
        } finally {
            setLoading(false);
        }
    };

    return (
        <Modal
            activator={<AllowedAction allowed={canCall('api/approveServerForPolicy')}><Button size="slim" onClick={openModal}>Approve server</Button></AllowedAction>}
            open={modalActive}
            onClose={() => setModalActive(false)}
            primaryAction={{ content: "Approve", loading, onAction: handleApprove }}
            secondaryActions={[{ content: "Cancel", onAction: () => setModalActive(false) }]}
            title={"Approve server"}
        >
            <Modal.Section>
                <VerticalStack gap="4">
                    <Text variant="bodyMd">
                        Approving <Text as="span" fontWeight="semibold">{serverId || "this server"}</Text> will
                        allow it to bypass the <Text as="span" fontWeight="semibold">{policyName || "policy"}</Text> guardrail policy on future requests.
                    </Text>
                    <ChoiceList
                        title="Approve for"
                        choices={[
                            { label: "Always", value: "ALWAYS" },
                            { label: "Number of days", value: "DURATION" },
                        ]}
                        selected={[mode]}
                        onChange={(v) => setMode(v[0])}
                    />
                    {mode === "DURATION" && (
                        <TextField
                            label="Number of days"
                            type="number"
                            min={1}
                            value={days}
                            onChange={setDays}
                            autoComplete="off"
                        />
                    )}
                </VerticalStack>
            </Modal.Section>
        </Modal>
    );
}

function SampleDetails(props) {
    const { showDetails, setShowDetails, data, title, moreInfoData: rowInfo, threatFiltersMap, eventId, eventStatus, onStatusUpdate, onAddAsSearchFilter, humanResponse: humanResponseProp } = props

    // Several attempts (e.g. a grouped activity's events): show the selected attempt's own details,
    // derived the same way as for its table row. Actions still apply to the row.
    const [attemptIndex, setAttemptIndex] = useState(0);
    const attempt = Array.isArray(data) && data.length > 1 ? data[attemptIndex] : null;
    const moreInfoData = useMemo(() => {
        if (!attempt?.filterId) return rowInfo;
        const { guardrailComplianceMap } = SessionStore.getState();
        return {
            ...rowInfo,
            templateId: attempt.filterId,
            refId: attempt.refId || rowInfo?.refId,
            severity: attempt.severity || rowInfo?.severity,
            url: attempt.endpoint || rowInfo?.url,
            method: attempt.method || rowInfo?.method,
            metadata: attempt.metadata,
            ruleViolated: extractRuleViolated(attempt.metadata),
            behaviour: extractBehaviour(attempt.metadata),
            evidenceLine: attempt.evidenceLine,
            remediation: attempt.remediation,
            complianceMap: resolveComplianceClauseMap({ filterId: attempt.filterId, metadata: attempt.metadata },
                isAgenticSecurityCategory() || isEndpointSecurityCategory(), threatFiltersMap || {}, guardrailComplianceMap || {}),
        };
    }, [rowInfo, attempt, threatFiltersMap]);
    const resolvedThreatFiltersMap = threatFiltersMap || {};
    const { canCall, canCallAll } = usePermissions();

    // Determine if we should use hardcoded guardrail descriptions
    const useGuardrailDescription = isAgenticSecurityCategory() || isEndpointSecurityCategory();

    // Settings-risk findings (Claude/Codex/Copilot config scanners) are keyed by policy_name,
    // which arrives here as moreInfoData.templateId. Some tools also have a static JSON
    // fallback (riskMap + urlPrefix) for events without live metadata — see SETTINGS_RISK_CONFIGS.
    const settingsRiskTemplateIds = Object.keys(SETTINGS_RISK_CONFIGS);
    const isSettingsRisk = settingsRiskTemplateIds.includes(moreInfoData?.templateId);
    const settingsRiskConfig = SETTINGS_RISK_CONFIGS[moreInfoData?.templateId];

    // For guardrail events, look up the specific rule info based on ruleViolated / templateId
    const guardrailRuleInfo = useGuardrailDescription
        ? getGuardrailRuleInfo(moreInfoData?.ruleViolated, moreInfoData?.templateId)
        : null;

    // Build guardrail sections from the matched rule's overview. If no rule matched, show NO
    // sections - we deliberately do NOT fall back to a generic guardrail catalogue, which isn't
    // specific to the event that fired (e.g. a block_host_test event showing "Content Filters /
    // Denied Topics" filler). The Overview tab itself is hidden below when there's nothing
    // meaningful left to show.
    const guardrailSectionsToShow = guardrailRuleInfo
        ? [{ heading: guardrailRuleInfo.heading, description: null, subSections: guardrailRuleInfo.overview.map(o => ({ subHeading: o.heading, description: o.body })) }]
        : [];

    // Resolve the specific settings-risk entry (used for both overview and remediation tabs)
    const getSettingsRiskKey = (urlPrefix) => {
        const stripArrayIndices = (key) => key?.replace(/\[\d+\]/g, '');
        if (moreInfoData?.ruleViolated && moreInfoData.ruleViolated !== '-') {
            return stripArrayIndices(moreInfoData.ruleViolated);
        }
        const idx = moreInfoData?.url?.indexOf(urlPrefix) ?? -1;
        return idx !== -1 ? stripArrayIndices(moreInfoData.url.slice(idx + urlPrefix.length)) : null;
    };

    // Exact match first, else longest key that `key` starts with (handles nested paths like
    // "mcp_servers.foo.command" falling back to a generic "mcp_servers.command" entry).
    const resolveSettingsRiskEntry = (riskMap, key) => {
        if (!key) return undefined;
        if (riskMap[key]) return riskMap[key];
        const bestPrefixMatch = Object.keys(riskMap)
            .filter(k => key.startsWith(k))
            .sort((a, b) => b.length - a.length)[0];
        return bestPrefixMatch ? riskMap[bestPrefixMatch] : undefined;
    };
    const settingsRiskEntry = settingsRiskConfig
        ? resolveSettingsRiskEntry(settingsRiskConfig.riskMap, getSettingsRiskKey(settingsRiskConfig.urlPrefix))
        : undefined;

    // Several event producers (settings-scanner, skill detector) stamp their own per-event
    // LLM-generated overview/remediation markdown directly on metadata - more specific than any
    // static template. Prefer it whenever present, regardless of event type; the static
    // SETTINGS_RISK_CONFIGS / guardrailRuleDefinitions content remains the fallback.
    const liveMetadata = extractOverviewAndRemediation(moreInfoData?.metadata);
    const hasLiveOverview = !!liveMetadata.overview;

    const settingsRiskSectionsToShow = settingsRiskEntry?.overview
        ? [{ heading: settingsRiskEntry.title, description: null, subSections: settingsRiskEntry.overview.map(o => ({ subHeading: o.heading, description: o.body })) }]
        : [];

    // Get template object - either from hardcoded data or YAML templates
    let currentTemplateObj;
    if (isSettingsRisk) {
        // Settings risk takes priority — use per-field overview sections
        currentTemplateObj = {
            guardrailSections: settingsRiskSectionsToShow,
            testName: moreInfoData?.templateId || "Settings Risk",
            name: moreInfoData?.templateId || "Settings Risk"
        };
    } else if (useGuardrailDescription) {
        // For Argus/Atlas guardrails, use structured content
        currentTemplateObj = {
            guardrailSections: guardrailSectionsToShow,
            testName: moreInfoData?.templateId || "Guardrail Policy",
            name: moreInfoData?.templateId || "Guardrail Policy"
        };
    } else {
        // Normal threat detection - use YAML templates
        currentTemplateObj = moreInfoData?.templateId ? resolvedThreatFiltersMap[moreInfoData?.templateId] : undefined;
    }

    let severity = moreInfoData?.severity || currentTemplateObj?.severity || "HIGH"
    const [remediationText, setRemediationText] = useState("")
    const [latestActivity, setLatestActivity] = useState([])
    const [showModal, setShowModal] = useState(false);
    const [triageLoading, setTriageLoading] = useState(false);
    const [actionPopoverActive, setActionPopoverActive] = useState(false);
    const [humanResponse, setHumanResponse] = useState((humanResponseProp || "PENDING").toUpperCase());

    useEffect(() => {
        setHumanResponse((humanResponseProp || "PENDING").toUpperCase());
    }, [eventId, humanResponseProp]);

    // Case management (an event marked for review): owner, notes and the status/owner/notes history. Read from the
    // event's fetched payload when it has one (so a flyout opened from a link or after a reload is complete), else
    // from the table row. Changes made here are applied on top at once, until the event is opened again.
    const { owners: caseOwners } = useCaseOwners();
    const [reviewOpen, setReviewOpen] = useState(false);
    const [caseEdits, setCaseEdits] = useState(null);
    const loadedCase = useMemo(() => {
        const first = Array.isArray(data) ? data[0] : null;
        const source = first && first.caseOwner !== undefined ? first : rowInfo;
        return { caseOwner: source?.caseOwner || "", caseNotes: source?.caseNotes || "", caseTimeline: source?.caseTimeline || [] };
    }, [data, rowInfo]);
    useEffect(() => { setCaseEdits(null); }, [eventId, data]);
    const caseData = caseEdits || loadedCase;
    const hasCase = eventStatus === 'UNDER_REVIEW' || !!caseData.caseOwner || !!caseData.caseNotes;
    // A grouped activity is one case: its owner and notes apply to every event in it.
    const caseEventIds = (Array.isArray(data) ? data.map((d) => d?.eventId).filter(Boolean) : []).length > 0
        ? data.map((d) => d?.eventId).filter(Boolean)
        : [eventId];
    const detectedAt = (Array.isArray(data) && data[0]?.ts) || rowInfo?.detectedAt;
    // The change the server just saved ({ status?, caseOwner?, caseNotes? }), with the history entries it adds.
    const applyCaseChange = (update) => {
        setCaseEdits(applyCaseUpdate(
            { status: eventStatus, caseOwner: caseData.caseOwner, caseNotes: caseData.caseNotes, caseTimeline: caseData.caseTimeline },
            update,
            window.USER_NAME,
        ));
    };

    // Approve-server: modal/mode/days state lives in the small ApproveServerButton component
    // (not here) so typing the duration re-renders only that button, not the whole flyout.
    const guardrailApprovedByPolicy = SessionStore((state) => state.guardrailApprovedByPolicy);

    // Jira ticket states
    const [jiraTicketUrl, setJiraTicketUrl] = useState(props.jiraTicketUrl || "");
    const [modalActive, setModalActive] = useState(false);
    const [jiraProjectMaps, setJiraProjectMaps] = useState({});
    const [projId, setProjId] = useState("");
    const [issueType, setIssueType] = useState("");

    // Azure Boards work item states
    const [azureBoardsWorkItemUrl, setAzureBoardsWorkItemUrl] = useState(props.azureBoardsWorkItemUrl || "");
    const [boardsModalActive, setBoardsModalActive] = useState(false);
    const [projectToWorkItemsMap, setProjectToWorkItemsMap] = useState({});
    const [projectId, setProjectId] = useState("");
    const [workItemType, setWorkItemType] = useState("");

    const [guardrailPolicyNames, setGuardrailPolicyNames] = useState([]);

    const fetchRemediationInfo = async() => {
        if(moreInfoData?.templateId !== undefined){
            testingApi.fetchRemediationInfo(moreInfoData?.templateId).then((resp) => {
                setRemediationText(resp)
            }).catch((err) => {
                setRemediationText("Remediation not configured for this test.")
            })
        }
        
    }
    const owaspThreats = useGuardrailDescription
        ? getOwaspThreatsForRule(moreInfoData?.ruleViolated)
        : [];

    const overviewComp = hasLiveOverview ? (
        // Per-event LLM-generated overview markdown (settings-scanners) takes priority over the static JSON
        <Box padding={"4"}>
            <MarkdownViewer markdown={liveMetadata.overview} />
        </Box>
    ) : (useGuardrailDescription || isSettingsRisk) ? (
        // Structured view for Argus/Atlas guardrails - show all 7 sections with hierarchy
        <Box padding={"4"}>
            <VerticalStack gap={"5"}>
                {owaspThreats.length > 0 && (
                    <VerticalStack gap={"2"}>
                        <OwaspTag threats={owaspThreats} />
                    </VerticalStack>
                )}
                {currentTemplateObj?.guardrailSections?.map((section, sectionIdx) => (
                    <div key={sectionIdx}>
                        <VerticalStack gap={"3"}>
                            {/* Main Section Heading (numbered) */}
                            <Text variant="headingMd" fontWeight="bold">
                                {sectionIdx + 1}. {section.heading}
                            </Text>

                            {/* Main Section Description */}
                            <Text variant="bodyMd">{section.description}</Text>

                            {/* Sub-sections if present */}
                            {section.subSections && section.subSections.length > 0 && (
                                <VerticalStack gap={"3"} paddingBlockStart={"2"}>
                                    {section.subSections.map((subSection, subIdx) => (
                                        <div key={subIdx}>
                                            <VerticalStack gap={"2"}>
                                                {/* Sub-section Heading */}
                                                <Text variant="headingSm" fontWeight="semibold">
                                                    {subSection.subHeading}:
                                                </Text>

                                                {/* Sub-section Description */}
                                                <Text variant="bodyMd">{subSection.description}</Text>

                                                {/* Items list if present */}
                                                {subSection.items && subSection.items.length > 0 && (
                                                    <Box paddingInlineStart={"4"} paddingBlockStart={"1"}>
                                                        <VerticalStack gap={"2"}>
                                                            {subSection.items.map((item, itemIdx) => (
                                                                <Text key={itemIdx} variant="bodyMd">• {item}</Text>
                                                            ))}
                                                        </VerticalStack>
                                                    </Box>
                                                )}
                                            </VerticalStack>
                                        </div>
                                    ))}
                                </VerticalStack>
                            )}
                        </VerticalStack>

                        {/* Divider between sections (except last) */}
                        {sectionIdx < currentTemplateObj.guardrailSections.length - 1 && (
                            <Box paddingBlockStart={"4"}>
                                <Divider />
                            </Box>
                        )}
                    </div>
                ))}
                <ComplianceTags complianceMap={moreInfoData?.complianceMap} />
            </VerticalStack>
        </Box>
    ) : (
        // Full view for normal threat detection (existing code)
        <Box padding={"4"}>
            <VerticalStack gap={"5"}>
                <VerticalStack gap={"2"}>
                    <Text variant="headingMd">Description</Text>
                    <Text variant="bodyMd">{currentTemplateObj?.description || "-"}</Text>
                </VerticalStack>
                <Divider />
                <VerticalStack gap={"2"}>
                    <Text variant="headingMd">Details</Text>
                    <Text variant="bodyMd">{currentTemplateObj?.details || "-"}</Text>
                </VerticalStack>
                <Divider />
                <VerticalStack gap={"2"}>
                    <Text variant="headingMd">Impact</Text>
                    <Text variant="bodyMd">{currentTemplateObj?.impact || "-"}</Text>
                </VerticalStack>
                <Divider />
                <VerticalStack gap={"2"}>
                    <Text variant="headingMd">Compliance</Text>
                    {currentTemplateObj?.compliance?.mapComplianceToListClauses &&
                     Object.keys(currentTemplateObj.compliance.mapComplianceToListClauses).length > 0 ? (
                        <HorizontalStack gap={2} wrap>
                            {Object.keys(currentTemplateObj.compliance.mapComplianceToListClauses).map((complianceName, idx) => (
                                <HorizontalStack key={idx} gap={1} blockAlign="center">
                                    <Avatar
                                        source={func.getComplianceIcon(complianceName)}
                                        shape="square"
                                        size="extraSmall"
                                    />
                                    <Text>{complianceName}</Text>
                                </HorizontalStack>
                            ))}
                        </HorizontalStack>
                    ) : (
                        <Text variant="bodyMd" color="subdued">-</Text>
                    )}
                </VerticalStack>
                <Divider />
            </VerticalStack>
        </Box>
    )

    // Skill events (url like "/skills/<name>") carry their own per-skill overview via
    // liveMetadata (see skill_detector.go) - show it when present. Without it the generic
    // guardrailRuleDefinitions.js template adds no extra context, so hide the tab instead.
    const isSkillEvent = (moreInfoData?.url || '').includes('skills/');

    // Guardrail event with no matched rule and no per-event live overview: there are no
    // event-specific sections to show (we no longer fall back to a generic catalogue), so hide the
    // Overview tab entirely rather than render an empty/filler tab. Settings-risk and live-overview
    // events have their own content and are excluded.
    const isGenericGuardrailFallback = useGuardrailDescription && !isSettingsRisk && !guardrailRuleInfo && !hasLiveOverview;

    const overviewTab = ((isSkillEvent && !hasLiveOverview) || isGenericGuardrailFallback) ? false : {
        id: "overview",
        content: 'Overview',
        component: currentTemplateObj && overviewComp
    }

    const aggregateActivity = () => {
        let timeMap = {};
        data.forEach((x) => {
            const key = x.ts
            if(timeMap.hasOwnProperty(key)){
                timeMap[key] = timeMap[key] + 1
            }else{
                timeMap[key] = 1
            }
        })
        const activityEvents =  Object.entries(timeMap)
        .map(([key, value]) => ({
            description: `Attacker attacked ${value} times`,
            timestamp: Number(key)
        }))
        .sort((a, b) => a.timestamp - b.timestamp);
        setLatestActivity(activityEvents)
    }

    // The timeline. On Threat Activity the case history (status, owner and notes changes) shares it with the
    // attack activity; the Guardrails page has no attack activity, so there it is the case history alone.
    const isGuardrailsPage = window.location.href.indexOf("guardrails") > -1;
    const timelineActivity = isGuardrailsPage
        ? buildCaseTimeline(caseData.caseTimeline, detectedAt, caseOwners)
        : [...latestActivity, ...buildCaseTimeline(caseData.caseTimeline, null, caseOwners)].sort((a, b) => a.timestamp - b.timestamp);

    // A case is one tab: its owner and notes, with the timeline below them.
    const caseTab = hasCase && {
        id: "case",
        content: "Review case",
        component: (
            <CasePanel
                eventIds={caseEventIds}
                caseOwner={caseData.caseOwner}
                caseNotes={caseData.caseNotes}
                activity={timelineActivity}
                onSaved={(fields) => { applyCaseChange(fields); onStatusUpdate?.(eventStatus); }}
            />
        )
    }
    // Any other event keeps a plain Timeline tab (on the Guardrails page, once it has some history).
    const timelineTab = !hasCase && (isGuardrailsPage ? caseData.caseTimeline.length > 0 : data.length > 0) && {
        id: "timeline",
        content: "Timeline",
        component: <ActivityTracker latestActivity={timelineActivity} />
    }

    const configValues = data.length > 0 ? _configFromOrig(data[0]?.orig, moreInfoData?.ruleViolated) : null;
    const valuesTabRedactHeaders = window.ACTIVE_ACCOUNT === 1758787662 ? ['authorization'] : [];
    // Built once per set of attempts: the pager goes back to the first attempt whenever this list changes,
    // so paging (which re-renders with the selected attempt's details) must not rebuild it.
    const attemptSamples = useMemo(() => (Array.isArray(data) ? data : []).map((result) => {
        let vulnerabilitySegments = [];
        if (useGuardrailDescription) {
            const { requestText, responseText } = sampleDataTransform.buildRenderedText(
                { message: result.orig, highlightPaths: [] },
                { redactHeaders: valuesTabRedactHeaders }
            );
            vulnerabilitySegments = buildEvidenceVulnerabilitySegments(result.evidenceLine || rowInfo?.evidenceLine, requestText, responseText);
        }
        return { message: result.orig, highlightPaths: [], metadata: result.metadata, filterId: result.filterId || rowInfo?.templateId, apiCollectionId: rowInfo?.apiCollectionId, vulnerabilitySegments }
    }), [data, rowInfo?.evidenceLine, rowInfo?.templateId, rowInfo?.apiCollectionId]); // eslint-disable-line react-hooks/exhaustive-deps

    const ValuesTab = data.length > 0 && {
        id: 'values',
        content: "Values",
        component: configValues ? (
            <Box paddingBlockStart={3} paddingInlineEnd={4} paddingInlineStart={4}>
                <VerticalStack gap="4">
                    <Box padding="4" background="bg-critical-subdued" borderRadius="2">
                        <VerticalStack gap="3">
                            <EvidenceBlock evidence={{ title: "Guardrail Violation", text: configValues.evidence || configValues.message, mono: true }} />
                            {configValues.message && configValues.evidence && (
                                <Text variant="bodyMd">
                                    {`Triggered by the "${moreInfoData?.templateId || "guardrail"}" policy. ${configValues.message}`}
                                </Text>
                            )}
                        </VerticalStack>
                    </Box>
                    <VerticalStack gap="2">
                        <HorizontalStack gap="2" blockAlign="center">
                            <Text variant="headingSm">Config content</Text>
                            {configValues.fieldLine > 0 && (
                                <Badge status="critical" size="small">{`Line ${configValues.fieldLine}`}</Badge>
                            )}
                        </HorizontalStack>
                        <SampleData
                            data={{
                                message: configValues.configContent,
                                vulnerabilitySegments: configValues.value
                                    ? [configValues.field
                                        ? { field: configValues.field, phrase: configValues.value, includeKeyInHighlight: true }
                                        : { phrase: configValues.value }]
                                    : [],
                            }}
                            editorLanguage="json"
                            minHeight="300px"
                            useDynamicHeight
                            currLine={configValues.fieldLine || undefined}
                            readOnly
                            wordWrap
                            onAddAsSearchFilter={onAddAsSearchFilter}
                            searchSide="any"
                        />
                    </VerticalStack>
                </VerticalStack>
            </Box>
        ) : (
            <Box paddingBlockStart={3} paddingInlineEnd={4} paddingInlineStart={4}>
                <SampleDataList
                    key={`Sample values-${eventId || 'default'}`}
                    onPageChange={setAttemptIndex}
                    heading={"Attempt"}
                    minHeight={"30vh"}
                    vertical={true}
                    isWebSocket={func.isWebSocketApiType(moreInfoData?.apiType)}
                    sampleData={attemptSamples}
                    redactHeaders={valuesTabRedactHeaders}
                    evidenceLine={useGuardrailDescription ? moreInfoData?.evidenceLine : undefined}
                    onAddAsSearchFilter={onAddAsSearchFilter}
                    showDetectionReason
                />
            </Box>)
    }

    const skillTarget = useMemo(() => skillBlockTarget({
        filterId: moreInfoData?.templateId,
        url: moreInfoData?.url,
        host: moreInfoData?.host,
        payload: attempt?.orig || data[0]?.orig,
        rule: moreInfoData?.ruleViolated,
    }), [moreInfoData, attempt, data]);

    const remediationTab = (() => {
        const storedMarkdown = storedRemediationMarkdown(moreInfoData?.remediation);
        if (storedMarkdown || liveMetadata.remediation || skillTarget) {
            return {
                id: "remediation",
                content: "Remediation",
                component: <RemediationSection markdown={storedMarkdown || liveMetadata.remediation} skillTarget={skillTarget} />
            };
        }
        // No live remediation for a skill event - the generic guardrailRuleDefinitions.js
        // template adds no extra context, so hide the tab instead.
        if (isSkillEvent) return false;
        if (isSettingsRisk) {
            const remediationMarkdown = settingsRiskEntry?.remediation || GUARDRAIL_REMEDIATION_MARKDOWN;
            return {
                id: "remediation",
                content: "Remediation",
                component: (<MarkdownViewer markdown={remediationMarkdown} />)
            };
        }
        if (useGuardrailDescription) {
            const remediationMarkdown = guardrailRuleInfo?.remediation || GUARDRAIL_REMEDIATION_MARKDOWN;
            return {
                id: "remediation",
                content: "Remediation",
                component: (<MarkdownViewer markdown={remediationMarkdown} />)
            };
        }
        return remediationText.length > 0 && {
            id: "remediation",
            content: "Remediation",
            component: (<MarkdownViewer markdown={remediationText} />)
        };
    })()

    // Session Context Tab - shows prompts involved in session-based detection
    const SessionContextComponent = () => {

        const sessionId = moreInfoData?.sessionId;

        const hasSessionId = !!(sessionId && sessionId !== '');

        const [sessionData, setSessionData] = useState(null);
        const [sessionLoading, setSessionLoading] = useState(false);
        const [isSessionBased, setIsSessionBased] = useState(hasSessionId);

        // Fetch session data from agentic_session_context table API using sessionId
        useEffect(() => {
            if (hasSessionId) {
                setSessionLoading(true);

                threatDetectionApi.fetchSessionContext(sessionId)
                    .then((resp) => {
                        if (resp && resp.sessionData) {
                            setSessionData(resp.sessionData);
                            setIsSessionBased(true);
                        } else {
                            // No session data found for this id - fall back to single prompt
                            setIsSessionBased(false);
                        }
                    })
                    .catch((err) => {
                        // Backend couldn't resolve this session (404/422/etc) - fall back to
                        // single prompt instead of showing an error state.
                        setIsSessionBased(false);
                    })
                    .finally(() => {
                        setSessionLoading(false);
                    });
            } else {
                setIsSessionBased(false);
            }
        }, [sessionId, hasSessionId]);

        // Parse conversation info from session data
        let sessionPrompts = [];
        let sessionSummary = null;
        let blockedReason = null;

        if (sessionData) {
            sessionSummary = sessionData.sessionSummary;
            blockedReason = sessionData.blockedReason;

            // Map conversationInfo to the format expected by the display logic
            if (sessionData.conversationInfo && Array.isArray(sessionData.conversationInfo)) {
                sessionPrompts = sessionData.conversationInfo.map((conv) => {
                    // Parse request and response payloads if they're JSON strings
                    let requestContent = conv.requestPayload;
                    let responseContent = conv.responsePayload;

                    try {
                        if (typeof requestContent === 'string' && requestContent !== '') {
                            const parsed = JSON.parse(requestContent);
                            requestContent = parsed.prompt || parsed.content || requestContent;
                        }
                    } catch (e) {
                        // Keep as is if not valid JSON
                    }

                    try {
                        if (typeof responseContent === 'string') {
                            const parsed = JSON.parse(responseContent);
                            responseContent = parsed.response || parsed.content || responseContent;
                        }
                    } catch (e) {
                        // Keep as is if not valid JSON
                    }

                    return {
                        content: requestContent,
                        response: responseContent,
                        timestamp: conv.timestamp,
                        requestId: conv.requestId
                    };
                });
            }
        }

        // Format timestamp to show full date and time (not just date)
        const formatTimestamp = (timestamp) => {
            if (!timestamp) return '';
            const date = new Date(timestamp * 1000);
            return date.toLocaleString('en-US', {
                month: 'short',
                day: 'numeric',
                year: 'numeric',
                hour: 'numeric',
                minute: '2-digit',
                hour12: true
            });
        };

        return (
            <Box padding={"4"}>
                <VerticalStack gap={"5"}>
                    <VerticalStack gap={"2"}>
                        <Text variant="headingMd">Detection Type</Text>
                        <HorizontalStack gap={"2"}>
                            <Badge status={isSessionBased ? 'info' : 'default'}>
                                {isSessionBased ? 'Session-based' : 'Single Prompt'}
                            </Badge>
                            {isSessionBased && sessionId && (
                                <Text variant="bodySm" color="subdued">Session ID: {sessionId}</Text>
                            )}
                        </HorizontalStack>
                    </VerticalStack>

                    {isSessionBased && (
                        <>
                            {sessionLoading && (
                                <>
                                    <Divider />
                                    <Box padding={"4"}>
                                        <HorizontalStack gap={"2"} align="center">
                                            <Spinner size="small" />
                                            <Text variant="bodyMd" color="subdued">Loading session data...</Text>
                                        </HorizontalStack>
                                    </Box>
                                </>
                            )}

                            {!sessionLoading && sessionSummary && (
                                <>
                                    <Divider />
                                    <VerticalStack gap={"2"}>
                                        <Text variant="headingMd">Session Summary</Text>
                                        <Box padding={"4"} background="bg-surface-caution" borderRadius="200">
                                            <Text variant="bodyMd">
                                                {sessionSummary}
                                            </Text>
                                        </Box>
                                    </VerticalStack>
                                </>
                            )}

                            {!sessionLoading && blockedReason && (
                                <>
                                    <Divider />
                                    <VerticalStack gap={"2"}>
                                        <Text variant="headingMd">Reason</Text>
                                        <Box padding={"3"} background="bg-surface-critical" borderRadius="200">
                                            <Text variant="bodyMd" color="critical">
                                                {blockedReason}
                                            </Text>
                                        </Box>
                                    </VerticalStack>
                                </>
                            )}

                            {/* Detection Reason - show all reasons from blocked prompts */}
                            {!sessionLoading && sessionPrompts.some(p => p.detectionReason) && (
                                <>
                                    <Divider />
                                    <VerticalStack gap={"2"}>
                                        <Box padding={"3"} background="bg-surface-critical" borderRadius="200">
                                            <VerticalStack gap={"2"}>
                                                {sessionPrompts
                                                    .filter(p => p.detectionReason)
                                                    .map((prompt, idx) => (
                                                        <HorizontalStack key={idx} gap={"1"}>
                                                            <Text variant="bodyMd" fontWeight="semibold" color="critical">
                                                                Reason:
                                                            </Text>
                                                            <Text variant="bodyMd" color="critical">
                                                                {prompt.detectionReason}
                                                            </Text>
                                                        </HorizontalStack>
                                                    ))}
                                            </VerticalStack>
                                        </Box>
                                    </VerticalStack>
                                </>
                            )}

                            {!sessionLoading && sessionPrompts.length > 0 && (
                                <>
                                    <Divider />
                                    <VerticalStack gap={"4"}>
                                        <Text variant="headingMd">Conversation Timeline ({sessionPrompts.length} exchanges)</Text>

                                        <VerticalStack gap={"4"}>
                                            {sessionPrompts.map((prompt, idx) => (
                                                <Box key={idx} padding={"4"} background="bg-surface-secondary" borderRadius="200">
                                                    <VerticalStack gap={"4"}>
                                                        {/* Prompt section */}
                                                        <VerticalStack gap={"2"}>
                                                            <HorizontalStack align="space-between" blockAlign="center">
                                                                <Badge size="small" tone="info">
                                                                    Prompt {idx + 1}
                                                                </Badge>
                                                                {prompt.timestamp && (
                                                                    <Text variant="bodySm" color="subdued">
                                                                        {formatTimestamp(prompt.timestamp)}
                                                                    </Text>
                                                                )}
                                                            </HorizontalStack>
                                                            <Box
                                                                padding={"3"}
                                                                background="bg-surface"
                                                                borderRadius="200"
                                                                style={{
                                                                    maxHeight: '200px',
                                                                    overflowY: 'auto',
                                                                    fontSize: '14px',
                                                                    lineHeight: '1.6',
                                                                    wordBreak: 'break-word',
                                                                    whiteSpace: 'pre-wrap'
                                                                }}
                                                            >
                                                                <Text variant="bodyMd">
                                                                    {prompt.content || prompt.snippet || (typeof prompt === 'string' ? prompt : "")}
                                                                </Text>
                                                            </Box>
                                                        </VerticalStack>

                                                        {/* Agent Response section */}
                                                        {prompt.response && (
                                                            <VerticalStack gap={"2"}>
                                                                <HorizontalStack gap={"2"}>
                                                                    <Text variant="headingSm" fontWeight="medium">
                                                                        Agent Response
                                                                    </Text>
                                                                    {prompt.flagged && (
                                                                        <Badge tone="critical" size="small">🚫 Blocked</Badge>
                                                                    )}
                                                                </HorizontalStack>
                                                                <Box
                                                                    padding={"3"}
                                                                    background="bg-surface"
                                                                    borderRadius="200"
                                                                    style={{
                                                                        maxHeight: '200px',
                                                                        overflowY: 'auto',
                                                                        fontSize: '14px',
                                                                        lineHeight: '1.6',
                                                                        wordBreak: 'break-word',
                                                                        whiteSpace: 'pre-wrap'
                                                                    }}
                                                                >
                                                                    <Text variant="bodyMd">
                                                                        {prompt.response}
                                                                    </Text>
                                                                </Box>
                                                            </VerticalStack>
                                                        )}
                                                    </VerticalStack>
                                                </Box>
                                            ))}
                                        </VerticalStack>
                                    </VerticalStack>
                                </>
                            )}
                        </>
                    )}

                    {/* No usable session for this event: show the nearest messages on the same host
                        instead, falling back to the plain single-prompt note when there are none. */}
                    {!isSessionBased && (
                        <NearbyMessages
                            host={moreInfoData?.host}
                            anchorTimestamp={data?.[0]?.ts}
                            enabled={!sessionLoading}
                            fallback={
                                <>
                                    <Divider />
                                    <Box padding={"3"} background="bg-surface-secondary" borderRadius="200">
                                        <Text variant="bodyMd" color="subdued">
                                            This threat was detected based on a single prompt analysis without session context.
                                        </Text>
                                    </Box>
                                </>
                            }
                        />
                    )}
                </VerticalStack>
            </Box>
        );
    };

    const sessionContextTab = data.length > 0 && {
        id: "session-context",
        content: "Session Context",
        component: <SessionContextComponent />
    }

    useEffect(() => {
        fetchRemediationInfo()
        aggregateActivity()
    }, [moreInfoData?.templateId, data])

    useEffect(() => {
        setJiraTicketUrl(props.jiraTicketUrl || "")
    }, [props.jiraTicketUrl])

    useEffect(() => {
        setAzureBoardsWorkItemUrl(props.azureBoardsWorkItemUrl || "")
    }, [props.azureBoardsWorkItemUrl])

    // Initialize Azure Boards metadata if integrated
    useEffect(() => {
        if (window.AZURE_BOARDS_INTEGRATED === 'true') {
            issuesFunctions.fetchCreateABWorkItemFieldMetaData()
        }
    }, [])

    useEffect(() => {
        if (!useGuardrailDescription) return;
        guardrailApi.fetchGuardrailPolicies().then((resp) => {
            const names = (resp?.guardrailPolicies || []).map((policy) => policy.name);
            setGuardrailPolicyNames(names);
        }).catch(() => {});
    }, [])

    const openTest = (id) => {
        const navigateUrl = useGuardrailDescription
            ? window.location.origin + "/dashboard/guardrails/policies?policy=" + id
            : window.location.origin + "/dashboard/protection/threat-policy?policy=" + id
        window.open(navigateUrl, "_blank")
    }

    // caseFields: { caseOwner?, caseNotes? } from the "Mark for review" dialog, saved together with the status.
    const handleStatusChange = async (newStatus, caseFields = {}) => {
        if (!eventId) return;

        setActionPopoverActive(false);

        setTriageLoading(true);
        try {
            const response = await threatDetectionApi.updateMaliciousEventStatus({ eventId: eventId, status: newStatus, ...caseFields });
            if (response?.updateSuccess) {
                applyCaseChange({ status: newStatus, ...caseFields });
                // Update parent state instead of refreshing page
                if (onStatusUpdate) {
                    onStatusUpdate(newStatus);
                }
                const statusText = newStatus === 'UNDER_REVIEW' ? 'marked for review' :
                                 newStatus === 'IGNORED' ? 'ignored' : 'reactivated';
                func.setToast(true, false, `Event ${statusText} successfully`);
            } else {
                func.setToast(true, true, 'Failed to update event status');
            }
        } catch (error) {
        } finally {
            setTriageLoading(false);
        }
    }

    const isHumanApprovalEvent = String(eventStatus || "").toUpperCase() === "HUMAN_APPROVAL";
    const isHumanApprovalPending = isHumanApprovalEvent && isPendingHumanResponse(humanResponse);

    const handleHumanApproval = async (response) => {
        if (!eventId) return;
        setTriageLoading(true);
        try {
            const result = await threatDetectionApi.updateMaliciousEventStatus({ eventIds: [eventId], humanResponse: response });
            if (result?.updateSuccess) {
                setHumanResponse(response);
                onStatusUpdate?.(eventStatus);
                func.setToast(true, false, `Event ${response === "APPROVED" ? "approved" : "blocked"}`);
            } else {
                func.setToast(true, true, "Failed to update human approval");
            }
        } catch {
            func.setToast(true, true, "Failed to update human approval");
        } finally {
            setTriageLoading(false);
        }
    }

    // ── Approve server (bypass an "approval" behaviour guardrail) ──────────────
    // Endpoint (Atlas) only — approval behaviour is not supported for Agentic (Argus).
    const rawBehaviour = moreInfoData?.behaviour || extractBehaviour(moreInfoData?.metadata) || "";
    const isApprovalEvent = String(rawBehaviour).toLowerCase() === "approval" && isEndpointSecurityCategory();
    const approveServerId = moreInfoData?.host || null;      // request Host = serverId
    const approvePolicyName = moreInfoData?.templateId || null;
    // Already approved for this (policy, server)? -> ApproveServerButton shows a green badge.
    const alreadyApproved = isServerApproved(guardrailApprovedByPolicy, approvePolicyName, approveServerId);

    const handleJiraClick = async () => {
        if (!modalActive) {
            try {
                const jiraIntegration = await settingFunctions.fetchJiraIntegration();
                if (jiraIntegration.projectIdsMap !== null && Object.keys(jiraIntegration.projectIdsMap).length > 0) {
                    setJiraProjectMaps(jiraIntegration.projectIdsMap);
                    if (Object.keys(jiraIntegration.projectIdsMap).length > 0) {
                        setProjId(Object.keys(jiraIntegration.projectIdsMap)[0]);
                    }
                } else {
                    setProjId(jiraIntegration.projId || '');
                    setIssueType(jiraIntegration.issueType || '');
                }
            } catch (error) {
                func.setToast(true, true, "Failed to fetch Jira integration settings");
            }
        }
        setModalActive(!modalActive);
    }

    const createJiraTicket = async (threatEventId, projId, issueType) => {
        if (!threatEventId || !projId || !issueType) {
            func.setToast(true, true, "Missing required parameters");
            return;
        }

        try {
            // Extract host and endpoint from URL
            const url = moreInfoData?.url || "";
            let hostStr = "";
            let endPointStr = "";

            try {
                if (url.startsWith("http")) {
                    const urlObj = new URL(url);
                    hostStr = urlObj.host;
                    endPointStr = urlObj.pathname;
                } else {
                    hostStr = url;
                    endPointStr = url;
                }
            } catch (err) {
                hostStr = url;
                endPointStr = url;
            }

            // Build issue title and description (Jira-compatible formatting)
            const issueTitle = currentTemplateObj?.testName || currentTemplateObj?.name || moreInfoData?.templateId;
            const attackCount = data?.length || 0;
            const issueDescription = `Threat Detection Alert

Template ID: ${moreInfoData?.templateId}
Severity: ${severity}
Attack Count: ${attackCount}
Host: ${hostStr}
Endpoint: ${endPointStr}

Description:
${currentTemplateObj?.description || "No description available"}

Details:
${currentTemplateObj?.details || "N/A"}

Impact:
${currentTemplateObj?.impact || "N/A"}

Reference URL: ${window.location.href}`.trim();

            func.setToast(true, false, "Creating Jira Ticket");

            // Call createGeneralJiraTicket API (similar to ActionItemsContent)
            const response = await issuesApi.createGeneralJiraTicket({
                title: issueTitle,
                description: issueDescription,
                projId,
                issueType,
                threatEventId: threatEventId
            });

            if (response?.errorMessage) {
                func.setToast(true, true, response?.errorMessage);
                return;
            }

            // Update local state with the Jira ticket URL
            if (response?.jiraTicketUrl) {
                setJiraTicketUrl(response.jiraTicketUrl);
                func.setToast(true, false, "Jira Ticket Created Successfully");
            }

        } catch (error) {
            func.setToast(true, true, "Failed to create Jira ticket");
        }
    }

    const handleSaveAction = async () => {
        if (!projId || !issueType) {
            func.setToast(true, true, "Please select a project and issue type");
            return;
        }

        await createJiraTicket(eventId, projId, issueType);
        setModalActive(false);
    }

    const handleAzureBoardClick = async () => {
        if (!boardsModalActive) {
            try {
                const azureBoardsIntegration = await settingFunctions.fetchAzureBoardsIntegration();
                if (azureBoardsIntegration.projectToWorkItemsMap != null && Object.keys(azureBoardsIntegration.projectToWorkItemsMap).length > 0) {
                    setProjectToWorkItemsMap(azureBoardsIntegration.projectToWorkItemsMap);
                    if (Object.keys(azureBoardsIntegration.projectToWorkItemsMap).length > 0) {
                        setProjectId(Object.keys(azureBoardsIntegration.projectToWorkItemsMap)[0]);
                        setWorkItemType(Object.values(azureBoardsIntegration.projectToWorkItemsMap)[0]?.[0]);
                    }
                } else {
                    setProjectId(azureBoardsIntegration?.projectId || '');
                    setWorkItemType(azureBoardsIntegration?.workItemType || '');
                }
            } catch (error) {
                func.setToast(true, true, "Failed to fetch Azure Boards integration settings");
            }
        }
        setBoardsModalActive(!boardsModalActive);
    }

    const createAzureBoardsWorkItem = async (threatEventId, projectName, workItemType) => {
        if (!threatEventId || !projectName || !workItemType) {
            func.setToast(true, true, "Missing required parameters");
            return;
        }

        try {
            // Extract host from request data and endpoint from moreInfoData
            let hostStr = "";
            const endPointStr = moreInfoData?.url || "";
            
            // Try to extract host from request headers in the data
            if (data && data.length > 0 && data[0]?.orig) {
                try {
                    const requestData = typeof data[0].orig === 'string' ? JSON.parse(data[0].orig) : data[0].orig;
                    
                    // Check if requestHeaders exists and parse it
                    if (requestData?.requestHeaders) {
                        const requestHeaders = typeof requestData.requestHeaders === 'string' 
                            ? JSON.parse(requestData.requestHeaders) 
                            : requestData.requestHeaders;
                        
                        // Extract host from headers (case-insensitive)
                        if (requestHeaders) {
                            hostStr = requestHeaders.host || requestHeaders.Host || requestHeaders.HOST || "";
                        }
                    }
                } catch (err) {
                    // If parsing fails, continue with empty host
                    console.error("Error extracting host from request data:", err);
                }
            }
            
            // Fallback: if host not found, use endpoint as fallback
            if (!hostStr) {
                hostStr = endPointStr || "Unknown";
            }

            // Build work item title and description
            // Note: Description, Details, and Impact will be added by backend from threat policy template
            // Title will be formatted as "Policy Name - Endpoint" by backend
            const workItemTitle = currentTemplateObj?.testName || currentTemplateObj?.name || moreInfoData?.templateId;
            const attackCount = data?.length || 0;
            const workItemDescription = `Threat Detection Alert

Template ID: ${moreInfoData?.templateId}
Severity: ${severity}
Attack Count: ${attackCount}
Host: ${hostStr}
Endpoint: ${endPointStr}

Reference URL: ${window.location.href}`.trim();

            // Prepare custom fields payload
            let customABWorkItemFieldsPayload = [];
            try {
                customABWorkItemFieldsPayload = issuesFunctions.prepareCustomABWorkItemFieldsPayload(projectName, workItemType);
            } catch (error) {
                func.setToast(true, true, "Please fill all required fields before creating an Azure Boards work item.");
                return;
            }

            func.setToast(true, false, "Creating Azure Boards Work Item");

            // Extract originalMessage from first attempt data for attachment
            // For threat activity, orig contains both request and response
            const originalMessage = data && data.length > 0 && data[0]?.orig 
                ? (typeof data[0].orig === 'string' ? data[0].orig : JSON.stringify(data[0].orig))
                : null;

            // Call createGeneralAzureBoardsWorkItem API
            const response = await issuesApi.createGeneralAzureBoardsWorkItem({
                title: workItemTitle,
                description: workItemDescription,
                projectName,
                workItemType,
                threatEventId: threatEventId,
                templateId: moreInfoData?.templateId,  // Pass templateId (filterId) from threat policy
                endpoint: endPointStr,  // Pass endpoint for title formatting
                aktoDashboardHostName: window.location.origin,
                customABWorkItemFieldsPayload,
                originalMessage: originalMessage  // Pass request/response data for attachment
            });

            if (response?.errorMessage) {
                func.setToast(true, true, response?.errorMessage);
                return;
            }

            // Update local state with the work item URL
            if (response?.azureBoardsWorkItemUrl) {
                setAzureBoardsWorkItemUrl(response.azureBoardsWorkItemUrl);
                func.setToast(true, false, "Azure Boards Work Item Created Successfully");
            }

        } catch (error) {
            func.setToast(true, true, "Failed to create Azure Boards work item");
        }
    }

    const handleAzureBoardSaveAction = async () => {
        if (!projectId || !workItemType) {
            func.setToast(true, true, "Please select a project and work item type");
            return;
        }

        await createAzureBoardsWorkItem(eventId, projectId, workItemType);
        setBoardsModalActive(false);
    }

    function TitleComponent () {
        const templateId = moreInfoData?.templateId;
        const isTitleClickable = !useGuardrailDescription || guardrailPolicyNames.includes(templateId);
        const titleText = (
            <Box maxWidth="180px">
                <TooltipText tooltip={templateId} text={templateId} textProps={{variant: 'headingMd'}} />
            </Box>
        );
        return(
            <Box padding={"4"} paddingBlockStart={"0"} maxWidth="100%">
                <VerticalStack gap={"2"}>
                <HorizontalStack wrap={false} align="space-between" gap={"6"}>
                    <Box maxWidth="50%">
                        <HorizontalStack gap={"2"} align="start">
                            {isTitleClickable ? (
                                <Button onClick={() => openTest(templateId)} removeUnderline plain monochrome>
                                    {titleText}
                                </Button>
                            ) : titleText}
                            <div className={`badge-wrapper-${severity}`}>
                                <Badge size="small">{func.toSentenceCase(severity)}</Badge>
                            </div>
                            {isBackfillRefId(moreInfoData?.refId) && <Badge size="small" status="info">Backfill</Badge>}
                        </HorizontalStack>
                    </Box>
                    <HorizontalStack gap={"2"} wrap={false}>
                        <OpenTraceButton traceId={props.moreInfoData?.traceId} />
                        {!isHumanApprovalEvent && (
                        <Popover
                            active={actionPopoverActive}
                            activator={
                                <Button
                                    size="slim"
                                    onClick={() => setActionPopoverActive(!actionPopoverActive)}
                                    disclosure
                                    loading={triageLoading}
                                    disabled={!eventId}
                                >
                                    Event Actions
                                </Button>
                            }
                            onClose={() => setActionPopoverActive(false)}
                        >
                            <ActionList
                                items={withPermissions([
                                    eventStatus === 'UNDER_REVIEW' || eventStatus === 'TRIAGE' ? {
                                        content: 'Reactivate',
                                        onAction: () => handleStatusChange('ACTIVE'),
                                        requires: 'api/updateMaliciousEventStatus',
                                    } : {
                                        content: 'Mark for Review',
                                        onAction: () => { setActionPopoverActive(false); setReviewOpen(true); },
                                        requires: 'api/updateMaliciousEventStatus',
                                    },
                                    eventStatus === 'IGNORED' ? {
                                        content: 'Reactivate',
                                        onAction: () => handleStatusChange('ACTIVE'),
                                        requires: 'api/updateMaliciousEventStatus',
                                    } : {
                                        content: 'Ignore',
                                        onAction: () => handleStatusChange('IGNORED'),
                                        requires: 'api/updateMaliciousEventStatus',
                                    }
                                ].filter(item => item))}
                            />
                        </Popover>
                        )}
                        {isHumanApprovalEvent ? (
                            <HumanApprovalActions
                                pending={isHumanApprovalPending}
                                response={humanResponse}
                                loading={triageLoading}
                                allowed={canCall('api/updateMaliciousEventStatus')}
                                onApprove={() => handleHumanApproval("APPROVED")}
                                onBlock={() => handleHumanApproval("BLOCKED")}
                            />
                        ) : (
                        <>
                        {isApprovalEvent && (
                            <ApproveServerButton
                                policyName={approvePolicyName}
                                serverId={approveServerId}
                                alreadyApproved={alreadyApproved}
                            />
                        )}
                        {!isEndpointSecurityCategory() && (
                            <Modal
                                activator={<Button destructive size="slim" onClick={() => setShowModal(!showModal)}>Block IPs</Button>}
                                open={showModal}
                                onClose={() => setShowModal(false)}
                                primaryAction={{content: 'Save', onAction: () => setShowModal(false)}}
                                title={"Block IP ranges"}
                            >
                                <Modal.Section>
                                    <Text variant="bodyMd" color="subdued">
                                        By blocking these IP ranges, no user will be able to access your application
                                        Are you sure you want to block these IPs
                                    </Text>
                                </Modal.Section>
                            </Modal>
                        )}
                        {jiraTicketUrl ? (
                            transform.getJiraComponent(jiraTicketUrl)
                        ) : (
                            <JiraTicketCreationModal
                                activator={
                                    <AllowedAction allowed={canCallAll('api/fetchIntegration', 'api/createGeneralJiraTicket')}>
                                        <Button
                                            size="slim"
                                            onClick={handleJiraClick}
                                            disabled={window.JIRA_INTEGRATED !== "true"}
                                        >
                                            Create Jira Ticket
                                        </Button>
                                    </AllowedAction>
                                }
                                modalActive={modalActive}
                                setModalActive={setModalActive}
                                handleSaveAction={handleSaveAction}
                                jiraProjectMaps={jiraProjectMaps}
                                projId={projId}
                                setProjId={setProjId}
                                issueType={issueType}
                                setIssueType={setIssueType}
                                issueId={eventId}
                            />
                        )}
                        {azureBoardsWorkItemUrl ? (
                            <Box>
                                <Button
                                    size="slim"
                                    onClick={() => window.open(azureBoardsWorkItemUrl, '_blank')}
                                >
                                    View Work Item
                                </Button>
                            </Box>
                        ) : (
                            <JiraTicketCreationModal
                                activator={
                                    <AllowedAction allowed={canCallAll('api/fetchAzureBoardsIntegration', 'api/createGeneralAzureBoardsWorkItem')}>
                                        <Button
                                            size="slim"
                                            onClick={handleAzureBoardClick}
                                            disabled={window.AZURE_BOARDS_INTEGRATED !== "true"}
                                        >
                                            Create Work Item
                                        </Button>
                                    </AllowedAction>
                                }
                                modalActive={boardsModalActive}
                                setModalActive={setBoardsModalActive}
                                handleSaveAction={handleAzureBoardSaveAction}
                                jiraProjectMaps={projectToWorkItemsMap}
                                projId={projectId}
                                setProjId={setProjectId}
                                issueType={workItemType}
                                setIssueType={setWorkItemType}
                                issueId={eventId}
                                isAzureModal={true}
                            />
                        )}
                        </>
                        )}
                    </HorizontalStack>
                </HorizontalStack>
                <HorizontalStack gap={"1"} wrap={false} align="start">
                    <Box maxWidth="90%">
                        <TooltipText
                            tooltip={moreInfoData?.url}
                            text={moreInfoData?.url}
                            textProps={{ color: "subdued", variant: "bodySm" }}
                        />
                    </Box>
                    {
                        currentTemplateObj?.category?.name && (
                            <>
                                <Box width="1px" borderColor="border-subdued" borderInlineStartWidth="1" minHeight='16px'/>
                                <Text color="subdued" variant="bodySm">{currentTemplateObj?.category?.name || "-"}</Text>
                            </>
                        )
                    }
                </HorizontalStack>
                </VerticalStack>
            </Box>
        )
    }

    // Only show session context tab for Agentic Security (Argus) and Endpoint Security (Atlas), not for API Security
    const showSessionContext = isAgenticSecurityCategory() || isEndpointSecurityCategory();

    const tabsComponent = (
        <LayoutWithTabs
            key={`tabs-comp-${eventId || 'default'}`}
            tabs={ isHumanApprovalEvent
                ? [overviewTab, ValuesTab].filter(Boolean)
                : isGuardrailsPage
                ? (showSessionContext ? [overviewTab, ValuesTab, timelineTab, sessionContextTab, caseTab] : [overviewTab, ValuesTab, timelineTab, caseTab]).filter(Boolean)
                : (showSessionContext ? [overviewTab, timelineTab, ValuesTab, sessionContextTab, remediationTab, caseTab] : [overviewTab, timelineTab, ValuesTab, remediationTab, caseTab]).filter(Boolean)}
            currTab = {() => {}}
        />
    )

    const currentComponents = [
        <TitleComponent/>, tabsComponent
    ]

    return (
        <>
            <FlyLayout
                title={title || ""}
                show={showDetails}
                setShow={setShowDetails}
                components={currentComponents}
            />
            {/* Outside the flyout's components, which are rebuilt on every render and would reset what is typed. */}
            <ReviewCaseModal
                open={reviewOpen}
                onClose={() => setReviewOpen(false)}
                onConfirm={(caseFields) => { setReviewOpen(false); handleStatusChange('UNDER_REVIEW', caseFields); }}
                initialOwner={caseData.caseOwner}
                initialNotes={caseData.caseNotes}
            />
        </>
    )
}

export default SampleDetails;