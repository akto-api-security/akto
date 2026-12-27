import React, { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
    ActionList,
    Badge,
    Box,
    Button,
    ChoiceList,
    Divider,
    HorizontalStack,
    Key,
    Modal,
    Pagination,
    Popover,
    Tabs,
    Text,
    TextField,
    VerticalStack,
} from "@shopify/polaris";
import { MobileCancelMajor } from "@shopify/polaris-icons";

import AgenticFlyoutShell from "@/apps/dashboard/pages/observe/agentic/AgenticFlyoutShell";
import AiChatSection from "@/apps/dashboard/pages/observe/agentic/AiChatSection";
import SpinnerCentered from "@/apps/dashboard/components/progress/SpinnerCentered";
import { buildAgenticObserveChatMetadata } from "@/apps/dashboard/pages/observe/agentic/agenticObserveApi";
import { SeverityBadge } from "@/apps/dashboard/pages/observe/agentic/AgenticCellRenderers";
import { isBackfillRefId } from "@/apps/dashboard/pages/threat_detection/utils/formatUtils";
import ActivityTracker from "@/apps/dashboard/pages/dashboard/components/ActivityTracker";
import JiraTicketCreationModal from "@/apps/dashboard/components/shared/JiraTicketCreationModal";
import SampleDataList from "@/apps/dashboard/components/shared/SampleDataList";
import func from "@/util/func";
import guardrailsApi from "../api";
import threatDetectionApi from "@/apps/dashboard/pages/threat_detection/api";
import { redactSampleDataByKeywords } from "@/apps/dashboard/pages/threat_detection/utils/redactSampleData";
import issuesApi from "@/apps/dashboard/pages/issues/api";
import settingFunctions from "@/apps/dashboard/pages/settings/module";
import issuesFunctions from "@/apps/dashboard/pages/issues/module";
import { usePermissions, withPermissions } from "@/util/permissions";
import AllowedAction from "@/apps/dashboard/components/shared/AllowedAction";
import ReviewCaseModal from "@/apps/dashboard/pages/guardrails/components/ReviewCaseModal";
import CasePanel from "@/apps/dashboard/pages/guardrails/components/CasePanel";
import useCaseOwners from "@/apps/dashboard/pages/threat_detection/utils/useCaseOwners";
import { buildCaseTimeline } from "@/apps/dashboard/pages/threat_detection/utils/caseManagement";

import {
    ChatSessionSection,
    FileSection,
    HumanApprovalActions,
    HumanResponseBadge,
    OpenTraceButton,
    OverviewSection,
    PromptResponseSection,
    RemediationSection,
    isHumanApprovalPending,
} from "./ViolationFlyoutSections";
import { skillBlockTarget } from "./SkillBlockAction";
import { buildFallbackDetail, buildViolationChatContext } from "./violationsData";
import "../../../components/layouts/style.css";

// ─── Event Actions dropdown ───────────────────────────────────────────────────

// Shared by the Jira and Azure Boards ticket-creation handlers below — same fields, same order.
function buildViolationDescription(row) {
    return [
        "Guardrail Violation Alert",
        "",
        ...(row?.type === "Vulnerability" ? [] : [`Policy: ${row?.policyName || "N/A"}`]),
        `Severity: ${row?.severity || "N/A"}`,
        `Type: ${row?.type || "N/A"}`,
        `Agentic Asset: ${row?.agenticAsset || "N/A"}`,
        `User: ${row?.user || "N/A"}`,
        `Detected: ${row?.detected ? func.epochToDateTime(row.detected) : "N/A"}`,
        "",
        "Evidence:",
        row?.evidenceText || "N/A",
        "",
        `Reference URL: ${window.location.href}`,
    ].join("\n");
}

// onStatusUpdate({ status?, caseOwner?, caseNotes? }) tells the page what was saved, so the open flyout and the
// table can show it. Marking for review opens a case: the dialog sets its owner and notes.
function EventActionsDropdown({ violationId, eventStatus, onStatusUpdate, row }) {
    const [open, setOpen] = useState(false);
    const [loading, setLoading] = useState(false);
    const [reviewOpen, setReviewOpen] = useState(false);

    // Jira state
    const [jiraModalActive, setJiraModalActive]   = useState(false);
    const [jiraProjectMaps, setJiraProjectMaps]   = useState({});
    const [projId, setProjId]                     = useState("");
    const [issueType, setIssueType]               = useState("");
    const [jiraTicketUrl, setJiraTicketUrl]       = useState("");

    // Azure Boards state
    const [azureModalActive, setAzureModalActive]         = useState(false);
    const [projectToWorkItemsMap, setProjectToWorkItemsMap] = useState({});
    const [azureProjectId, setAzureProjectId]             = useState("");
    const [workItemType, setWorkItemType]                 = useState("");
    const [azureBoardsUrl, setAzureBoardsUrl]             = useState("");

    useEffect(() => {
        if (window.AZURE_BOARDS_INTEGRATED === 'true') {
            issuesFunctions.fetchCreateABWorkItemFieldMetaData();
        }
    }, []);

    const handleStatusChange = async (newStatus, caseFields = {}) => {
        if (!violationId) return;
        setOpen(false);
        setLoading(true);
        try {
            const response = await threatDetectionApi.updateMaliciousEventStatus({ eventId: violationId, status: newStatus, ...caseFields });
            if (response?.updateSuccess) {
                onStatusUpdate?.({ status: newStatus, ...caseFields });
                const label = newStatus === "UNDER_REVIEW" ? "marked for review"
                    : newStatus === "IGNORED" ? "ignored" : "reactivated";
                func.setToast(true, false, `Event ${label} successfully`);
            } else {
                func.setToast(true, true, "Failed to update event status");
            }
        } catch {
            func.setToast(true, true, "Failed to update event status");
        } finally {
            setLoading(false);
        }
    };

    const handleJiraClick = async () => {
        setOpen(false);
        try {
            const integration = await settingFunctions.fetchJiraIntegration();
            if (integration.projectIdsMap && Object.keys(integration.projectIdsMap).length > 0) {
                setJiraProjectMaps(integration.projectIdsMap);
                setProjId(Object.keys(integration.projectIdsMap)[0]);
            } else {
                setProjId(integration.projId || "");
                setIssueType(integration.issueType || "");
            }
        } catch {
            func.setToast(true, true, "Failed to fetch Jira integration settings");
        }
        setJiraModalActive(true);
    };

    const handleJiraSave = async () => {
        if (!projId || !issueType) {
            func.setToast(true, true, "Please select a project and issue type");
            return;
        }
        try {
            const title = `${row?.violation || "Guardrail Violation"} - ${row?.agenticAsset || row?.user || "Unknown"}`;
            const description = buildViolationDescription(row);
            func.setToast(true, false, "Creating Jira Ticket");
            const response = await issuesApi.createGeneralJiraTicket({ title, description, projId, issueType, threatEventId: violationId });
            if (response?.errorMessage) { func.setToast(true, true, response.errorMessage); return; }
            if (response?.jiraTicketUrl) {
                setJiraTicketUrl(response.jiraTicketUrl);
                func.setToast(true, false, "Jira Ticket Created Successfully");
            }
        } catch {
            func.setToast(true, true, "Failed to create Jira ticket");
        }
    };

    const handleAzureClick = async () => {
        setOpen(false);
        try {
            const integration = await settingFunctions.fetchAzureBoardsIntegration();
            if (integration.projectToWorkItemsMap && Object.keys(integration.projectToWorkItemsMap).length > 0) {
                setProjectToWorkItemsMap(integration.projectToWorkItemsMap);
                const firstProject = Object.keys(integration.projectToWorkItemsMap)[0];
                setAzureProjectId(firstProject);
                setWorkItemType(Object.values(integration.projectToWorkItemsMap)[0]?.[0] || "");
            } else {
                setAzureProjectId(integration?.projectId || "");
                setWorkItemType(integration?.workItemType || "");
            }
        } catch {
            func.setToast(true, true, "Failed to fetch Azure Boards integration settings");
        }
        setAzureModalActive(true);
    };

    const handleAzureSave = async () => {
        if (!azureProjectId || !workItemType) {
            func.setToast(true, true, "Please select a project and work item type");
            return;
        }
        try {
            let customABWorkItemFieldsPayload = [];
            try { customABWorkItemFieldsPayload = issuesFunctions.prepareCustomABWorkItemFieldsPayload(azureProjectId, workItemType); }
            catch { func.setToast(true, true, "Please fill all required fields before creating an Azure Boards work item."); return; }

            const title = `${row?.violation || "Guardrail Violation"} - ${row?.agenticAsset || row?.user || "Unknown"}`;
            const description = buildViolationDescription(row);
            func.setToast(true, false, "Creating Azure Boards Work Item");
            const response = await issuesApi.createGeneralAzureBoardsWorkItem({
                title, description,
                projectName: azureProjectId,
                workItemType,
                threatEventId: violationId,
                aktoDashboardHostName: window.location.origin,
                customABWorkItemFieldsPayload,
            });
            if (response?.errorMessage) { func.setToast(true, true, response.errorMessage); return; }
            if (response?.azureBoardsWorkItemUrl) {
                setAzureBoardsUrl(response.azureBoardsWorkItemUrl);
                func.setToast(true, false, "Azure Boards Work Item Created Successfully");
            }
        } catch {
            func.setToast(true, true, "Failed to create Azure Boards work item");
        }
    };

    const items = [
        (eventStatus === "UNDER_REVIEW" || eventStatus === "TRIAGE")
            ? { content: "Reactivate", onAction: () => handleStatusChange("ACTIVE"), requires: "api/updateMaliciousEventStatus" }
            : { content: "Mark for Review", onAction: () => { setOpen(false); setReviewOpen(true); }, requires: "api/updateMaliciousEventStatus" },
        eventStatus === "IGNORED"
            ? { content: "Reactivate", onAction: () => handleStatusChange("ACTIVE"), requires: "api/updateMaliciousEventStatus" }
            : { content: "Ignore", onAction: () => handleStatusChange("IGNORED"), requires: "api/updateMaliciousEventStatus" },
        jiraTicketUrl
            ? { content: "View Jira Ticket", onAction: () => window.open(jiraTicketUrl, "_blank") }
            : { content: "Create Jira Ticket", onAction: handleJiraClick, disabled: window.JIRA_INTEGRATED !== "true", requires: ["api/fetchIntegration", "api/createGeneralJiraTicket"] },
        azureBoardsUrl
            ? { content: "View Work Item", onAction: () => window.open(azureBoardsUrl, "_blank") }
            : { content: "Create Work Item", onAction: handleAzureClick, disabled: window.AZURE_BOARDS_INTEGRATED !== "true", requires: ["api/fetchAzureBoardsIntegration", "api/createGeneralAzureBoardsWorkItem"] },
    ];

    return (
        <>
            <Popover
                active={open}
                onClose={() => setOpen(false)}
                activator={
                    <Button size="slim" disclosure loading={loading} disabled={!violationId} onClick={() => setOpen((p) => !p)}>
                        Event Actions
                    </Button>
                }
                autofocusTarget="none"
                preferredAlignment="right"
            >
                <Box minWidth="180px">
                    <ActionList actionRole="menuitem" items={withPermissions(items)} />
                </Box>
            </Popover>

            <ReviewCaseModal
                open={reviewOpen}
                onClose={() => setReviewOpen(false)}
                onConfirm={(caseFields) => { setReviewOpen(false); handleStatusChange("UNDER_REVIEW", caseFields); }}
                initialOwner={row?.caseOwner || ""}
                initialNotes={row?.caseNotes || ""}
            />

            <JiraTicketCreationModal
                activator={null}
                modalActive={jiraModalActive}
                setModalActive={setJiraModalActive}
                handleSaveAction={handleJiraSave}
                jiraProjectMaps={jiraProjectMaps}
                projId={projId}
                setProjId={setProjId}
                issueType={issueType}
                setIssueType={setIssueType}
                issueId={violationId}
            />
            <JiraTicketCreationModal
                activator={null}
                modalActive={azureModalActive}
                setModalActive={setAzureModalActive}
                handleSaveAction={handleAzureSave}
                jiraProjectMaps={projectToWorkItemsMap}
                projId={azureProjectId}
                setProjId={setAzureProjectId}
                issueType={workItemType}
                setIssueType={setWorkItemType}
                issueId={violationId}
                isAzureModal={true}
            />
        </>
    );
}

// ─── Approve server button (for "approval" behaviour policies) ─────────────────

function ApproveServerButton({ row }) {
    const { canCall } = usePermissions();
    const [modalActive, setModalActive] = useState(false);
    const [mode, setMode]               = useState("ALWAYS"); // ALWAYS | DURATION
    const [days, setDays]               = useState("7");
    const [loading, setLoading]         = useState(false);

    const serverId = row?.deviceId || null;                       // request Host = serverId
    const serverName = row?.agenticAssetServer || row?.agenticAsset || row?.agenticAssetRaw || serverId || "";

    const openModal = () => { setMode("ALWAYS"); setDays("7"); setModalActive(true); };

    const handleApprove = async () => {
        if (!row?.policyId) { func.setToast(true, true, "Could not resolve the policy for this violation"); return; }
        if (!serverId)      { func.setToast(true, true, "Could not resolve the server for this violation"); return; }
        let value = 0;
        if (mode === "DURATION") {
            value = parseInt(days, 10);
            if (!Number.isInteger(value) || value <= 0) { func.setToast(true, true, "Enter a valid number of days"); return; }
        }
        setLoading(true);
        try {
            // request util rejects (and toasts the backend error) on non-2xx, so reaching here = success.
            await guardrailsApi.approveServerForPolicy({
                hexId: row.policyId,
                policyName: row.policyName,
                approvedServerId: serverId,
                approvedServerName: serverName,
                approvalMode: mode,
                approvalValue: value,
            });
            const scope = mode === "DURATION" ? `for ${value} day(s)` : "always";
            func.setToast(true, false, `Approved ${serverName} ${scope}`);
            setModalActive(false);
        } catch {
            // Error toast already surfaced by the request interceptor; keep the modal open.
        } finally {
            setLoading(false);
        }
    };

    return (
        <>
            <AllowedAction allowed={canCall("api/approveServerForPolicy")}>
                <Button size="slim" onClick={openModal}>Approve server</Button>
            </AllowedAction>
            <Modal
                open={modalActive}
                onClose={() => setModalActive(false)}
                title="Approve server"
                primaryAction={{ content: "Approve", loading, onAction: handleApprove }}
                secondaryActions={[{ content: "Cancel", onAction: () => setModalActive(false) }]}
            >
                <Modal.Section>
                    <VerticalStack gap="4">
                        <Text variant="bodyMd">
                            Approving <Text as="span" fontWeight="semibold">{serverName || "this server"}</Text> will
                            allow it to bypass the <Text as="span" fontWeight="semibold">{row?.policyName || "policy"}</Text> guardrail policy on future requests.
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
        </>
    );
}

// ─── Header ─────────────────────────────────────────────────────────────────────

function FlyoutHeader({ row, onClose, onStatusUpdate, onHumanApproval }) {
    const { canCall } = usePermissions();
    const isHumanApprovalEvent = String(row?._status || "").toUpperCase() === "HUMAN_APPROVAL";
    const humanResponse = String(row?.humanResponse || "PENDING").toUpperCase();
    const pending = isHumanApprovalEvent && isHumanApprovalPending(humanResponse);

    return (
        <>
            <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockStart="3" paddingBlockEnd="3">
                <HorizontalStack align="space-between" blockAlign="center" wrap={false}>
                    <HorizontalStack gap="2" blockAlign="center">
                        <Text variant="headingMd" fontWeight="semibold">{row.violation}</Text>
                        <SeverityBadge severity={row.severity} />
                        {isBackfillRefId(row.refId) ? (
                            <Badge size="small" status="info">Backfill</Badge>
                        ) : row.action && (
                            <Badge size="small" status={row.action === "Blocked" ? "critical" : "warning"}>
                                {row.action}
                            </Badge>
                        )}
                    </HorizontalStack>
                    <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                        {!isHumanApprovalEvent && (
                            <>
                                <EventActionsDropdown
                                    violationId={row.id}
                                    eventStatus={row._status}
                                    onStatusUpdate={onStatusUpdate}
                                    row={row}
                                />
                                {row.behaviour === "approval" && func.canManageGuardrailPolicies() && <ApproveServerButton row={row} />}
                            </>
                        )}
                        {isHumanApprovalEvent && pending && (
                            <HumanApprovalActions
                                pending
                                allowed={canCall("api/updateMaliciousEventStatus")}
                                onApprove={() => onHumanApproval?.("APPROVED")}
                                onBlock={() => onHumanApproval?.("BLOCKED")}
                            />
                        )}
                        {isHumanApprovalEvent && !pending && (
                            <HumanResponseBadge response={humanResponse} />
                        )}
                        <OpenTraceButton traceId={row.traceId} />
                        <Button plain icon={MobileCancelMajor} onClick={onClose} accessibilityLabel="Close" />
                    </HorizontalStack>
                </HorizontalStack>
            </Box>
            <Divider />
        </>
    );
}

// ─── Flyout ─────────────────────────────────────────────────────────────────────

// A grouped activity row also fetches its other events, so each prompt can be paged through.
const groupEventIdsOf = (row) => (row?.groupCount > 1 ? (row.groupEventIds || []) : []);

// The row's own payload is enough unless it is empty or a grouped activity; the event is then fetched on open.
const needsPayloadFetch = (row) => !!row && !((row.payload && groupEventIdsOf(row).length === 0) || !row.refId || !row.eventType || !row.filterId);

// Tabs whose content is built from the fetched payload.
const PAYLOAD_TABS = ["overview", "promptResponse", "remediation"];

export default function ViolationFlyout({ violation: rowViolation, toAttemptRow, show, onClose, onStatusUpdate, onHumanApproval }) {
    const [selectedTab, setSelectedTab] = useState(0);
    // Captured events to show: the row's own, or every event of a grouped activity, newest first.
    const [attemptPayloads, setAttemptPayloads] = useState([]);
    const [attemptIndex, setAttemptIndex] = useState(0);
    const enrichedPayload = attemptPayloads[attemptIndex]?.orig || null;
    // Paging a grouped activity shows the selected event's own details, not just its payload.
    const attempt = attemptPayloads.length > 1 ? attemptPayloads[attemptIndex] : null;
    const violation = useMemo(
        // On close the row goes away a render before the previous row's attempts are cleared.
        () => (rowViolation && attempt && toAttemptRow ? toAttemptRow(rowViolation, attempt) : rowViolation),
        [attempt, toAttemptRow, rowViolation]
    );

    // Which row's fetch has settled, and whether it failed; a row that needs a fetch is loading until its own key settles.
    const [settledFetch, setSettledFetch] = useState({ key: null, failed: false });
    const fetchKey = `${rowViolation?.id}|${rowViolation?.refId}|${rowViolation?.eventType}|${rowViolation?.filterId}|${rowViolation?.actor}|${groupEventIdsOf(rowViolation).join(",")}`;
    const fetchNeeded = needsPayloadFetch(rowViolation);
    const payloadLoading = fetchNeeded && settledFetch.key !== fetchKey;
    const payloadFailed = fetchNeeded && settledFetch.key === fetchKey && settledFetch.failed;

    useEffect(() => { setSelectedTab(0); }, [rowViolation?.id]);

    // The list endpoint's row doesn't always carry the full captured request/response
    // (row.payload can be empty even though the event has one) - the same gap the old
    // Threat Activity flyout covers by fetching it on open via refId/eventType/filterId.
    // Do the same here, only when the row itself has nothing to show.
    // A grouped activity row also fetches its other events, so each prompt can be paged through.
    useEffect(() => {
        setAttemptPayloads([]);
        setAttemptIndex(0);
        if (!needsPayloadFetch(rowViolation)) return;
        const groupEventIds = groupEventIdsOf(rowViolation);
        let cancelled = false;
        threatDetectionApi.fetchMaliciousRequest(rowViolation.refId, rowViolation.eventType, rowViolation.actor || "", rowViolation.filterId, groupEventIds)
            .then(res => {
                if (cancelled) return;
                const attempts = (res?.maliciousPayloadsResponses || []).filter(p => p?.orig);
                setAttemptPayloads(attempts.map(p => ({ ...p, orig: redactSampleDataByKeywords(p.orig) })));
                setSettledFetch({ key: fetchKey, failed: false });
            })
            .catch(() => { if (!cancelled) setSettledFetch({ key: fetchKey, failed: true }); });
        return () => { cancelled = true; };
    }, [fetchKey, rowViolation?.payload, rowViolation?.groupCount, rowViolation?.groupEventIds]);

    const detail = useMemo(() => {
        if (!violation) return null;
        return buildFallbackDetail(enrichedPayload ? { ...violation, payload: enrichedPayload } : violation);
    }, [violation, enrichedPayload]);

    const skillTarget = useMemo(() => violation && skillBlockTarget({
        filterId: violation.filterId,
        url: violation.url,
        host: violation.host,
        payload: enrichedPayload || violation.payload,
        rule: violation.violation,
    }), [violation, enrichedPayload]);

    const chatMetadata = useMemo(() => {
        if (!violation || !detail) return null;
        return buildAgenticObserveChatMetadata("violation", buildViolationChatContext(violation, detail));
    }, [violation, detail]);

    // Timeline of the selected event: when it was detected, then every status, owner and notes change.
    const { owners: caseOwners } = useCaseOwners();
    const timelineActivity = useMemo(() => {
        if (!violation) return [];
        return buildCaseTimeline(violation.caseTimeline, violation.detected, caseOwners, `${violation.violation || "Violation"} detected`);
    }, [violation, caseOwners]);

    const isHumanApprovalEvent = String(violation?._status || "").toUpperCase() === "HUMAN_APPROVAL";
    // An event marked for review is a case (owner, notes); one that has been one keeps its case data.
    const hasCase = violation?._status === "UNDER_REVIEW" || !!violation?.caseOwner || !!violation?.caseNotes;

    // A vulnerable-apps alert is the CVE table in the Overview, so it has no Values or Remediation tab.
    const isVulnerableAppsEvent = violation?.type === "Vulnerability";

    // Tabs: Overview · Values · Remediation · and last either Review case or Timeline. A case is one tab: its
    // owner and notes, with the timeline below them. An event that isn't a case keeps the plain Timeline tab.
    // Human Approval only needs Overview and Values.
    const tabModel = useMemo(() => {
        const tabs = [{ id: "overview", content: "Overview" }];
        if (!isVulnerableAppsEvent) tabs.push({ id: "promptResponse", content: "Values" });
        let middle = null;
        if (!isHumanApprovalEvent) {
            // While the event loads we don't know yet whether it has remediation guidance, so the tab is shown with a loader.
            if (!isVulnerableAppsEvent && (detail?.remediation || skillTarget || payloadLoading)) tabs.push({ id: "remediation", content: "Remediation" });
            tabs.push(hasCase ? { id: "case", content: "Review case" } : { id: "timeline", content: "Timeline" });
        }
        return { tabs, middle };
    }, [detail, violation, isHumanApprovalEvent, isVulnerableAppsEvent, hasCase, payloadLoading, skillTarget]);

    // Tabs are picked by position, but the last tab changes between Case and Timeline with the event's status:
    // keep the tab the user is on when the list changes under them (marking for review turns Timeline into Case).
    const activeTabIdRef = useRef("overview");
    useEffect(() => { activeTabIdRef.current = "overview"; }, [rowViolation?.id]);
    useEffect(() => {
        const ids = tabModel.tabs.map((t) => t.id);
        const wanted = activeTabIdRef.current;
        const idx = ids.indexOf(ids.includes(wanted) ? wanted : (wanted === "case" ? "timeline" : wanted === "timeline" ? "case" : wanted));
        if (idx >= 0) {
            activeTabIdRef.current = ids[idx];
            setSelectedTab(idx);
        } else {
            // The tab the user was on went away (Remediation, once the event loaded without any guidance).
            activeTabIdRef.current = "overview";
            setSelectedTab(0);
        }
    }, [tabModel]);
    const handleTabSelect = useCallback((idx) => {
        activeTabIdRef.current = tabModel.tabs[idx]?.id;
        setSelectedTab(idx);
    }, [tabModel]);

    if (!violation) return null;

    const activeId = tabModel.tabs[selectedTab]?.id;

    function renderTabContent(id) {
        if (payloadLoading && PAYLOAD_TABS.includes(id)) return <SpinnerCentered height="40vh" text="Loading event details…" />;
        if (payloadFailed && PAYLOAD_TABS.includes(id)) {
            return (
                <>
                    <Box paddingBlockStart="3" paddingInlineEnd="4" paddingInlineStart="4">
                        <Text as="p" variant="bodySm" color="critical">Couldn't load the captured request and response; showing what the list has.</Text>
                    </Box>
                    {renderTab(id)}
                </>
            );
        }
        return renderTab(id);
    }

    function renderTab(id) {
        switch (id) {
            case "overview":        return <OverviewSection row={violation} detail={detail} />;
            case "promptResponse":  return (
                <>
                    {attemptPayloads.length > 1 && (
                        <Box paddingBlockStart="3" paddingInlineEnd="4" paddingInlineStart="4">
                            <HorizontalStack align="end">
                                <Pagination
                                    label={`${attemptIndex + 1} of ${attemptPayloads.length}`}
                                    hasPrevious={attemptIndex > 0}
                                    previousKeys={[Key.LeftArrow]}
                                    onPrevious={() => setAttemptIndex(i => i - 1)}
                                    hasNext={attemptIndex < attemptPayloads.length - 1}
                                    nextKeys={[Key.RightArrow]}
                                    onNext={() => setAttemptIndex(i => i + 1)}
                                />
                            </HorizontalStack>
                        </Box>
                    )}
                    <PromptResponseSection detail={detail} host={violation.host} anchorTimestamp={violation.detected} />
                </>
            );
            case "chat":        return <ChatSessionSection messages={detail?.chatSession} highlights={detail?.evidence?.highlights || []} />;
            case "file":
                if (violation.type === "Tool") {
                    return (
                        <Box paddingBlockStart="3" paddingInlineEnd="4" paddingInlineStart="4">
                            <SampleDataList
                                heading="Attempt"
                                minHeight="30vh"
                                vertical
                                sampleData={[{ message: violation.payload, highlightPaths: [], metadata: violation.metadata || null }]}
                            />
                        </Box>
                    );
                }
                return <FileSection detail={detail} />;
            case "case":        return (
                <CasePanel
                    eventIds={violation.groupCount > 1 && violation.groupEventIds?.length ? violation.groupEventIds : [violation.id]}
                    caseOwner={violation.caseOwner || ""}
                    caseNotes={violation.caseNotes || ""}
                    activity={timelineActivity}
                    onSaved={(fields) => onStatusUpdate?.(fields)}
                />
            );
            case "remediation": return <RemediationSection markdown={detail?.remediation} skillTarget={skillTarget} />;
            case "timeline":    return <ActivityTracker latestActivity={timelineActivity} />;
            default:            return null;
        }
    }

    return (
        <AgenticFlyoutShell
            show={show}
            width={840}
            header={
                <>
                    <FlyoutHeader row={violation} onClose={onClose} onStatusUpdate={onStatusUpdate} onHumanApproval={onHumanApproval} />
                    <Box paddingInlineStart="1" paddingInlineEnd="1">
                        <Tabs tabs={tabModel.tabs} selected={selectedTab} onSelect={handleTabSelect} />
                    </Box>
                    <Divider />
                </>
            }
            footer={
                <AiChatSection
                    placeholder="Ask anything related to your endpoints..."
                    resetKey={violation.id}
                    conversationType="AGENTIC_OBSERVE"
                    chatMetadata={chatMetadata}
                />
            }
        >
            <Box style={{ flex: 1, minHeight: 0, overflowY: "auto" }}>
                {renderTabContent(activeId)}
            </Box>
        </AgenticFlyoutShell>
    );
}
