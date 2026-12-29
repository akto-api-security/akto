import { useState, useEffect, useMemo, useCallback } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { Popover, ActionList, Scrollable, Avatar, Box, Banner, Button, HorizontalStack, HorizontalGrid } from '@shopify/polaris';
import { CancelMinor, ViewMinor, ChecklistMajor } from '@shopify/polaris-icons';
import CreatePolicyWizard from "./wizard/CreatePolicyWizard";
import CreateGuardrailPage from "./components/CreateGuardrailPage";
import {
    readOldLayoutPreference,
    writeOldLayoutPreference,
} from "./wizard/createLayoutPreference";
import BackfillReplayModal from "./components/BackfillReplayModal";
import InsightsFlyout from "@/apps/dashboard/pages/observe/agentic/insights/InsightsFlyout";
import InsightsEntryButton from "@/apps/dashboard/pages/observe/agentic/insights/InsightsEntryButton";
import useInsightsEntryPoint from "@/apps/dashboard/pages/observe/agentic/insights/useInsightsEntryPoint";
import insightsApi from "@/apps/dashboard/pages/observe/agentic/insights/insightsApi";
import NewLayoutTooltip from "@/apps/dashboard/pages/observe/agentic/NewLayoutTooltip";
import { INSIGHT_GROUP } from "@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers";
import SpinnerCentered from "../../components/progress/SpinnerCentered";
import PageWithMultipleCards from "../../components/layouts/PageWithMultipleCards";
import func from "@/util/func";
import { getDashboardCategory, mapLabel, isEndpointSecurityCategory, getReportCategoryShortName, shortNameToCategory } from "../../../main/labelHelper";
import api from "./api";
import { buildGuardrailPolicyRequestObject, SEVERITY } from "./utils";
import GUARDRAIL_PRESETS from "./guardrailPresets";
import { addCreatedGuardrailPolicyName, clearGuardrailPolicyNamesCache } from "./topicGuardrailUtils";
import PersistStore from '../../../main/PersistStore';
import {
    buildAgentFilterOptions,
    getApplicableAgentKeys,
} from "./serverTargetingUtils";
import { usePermissions } from "@/util/permissions";
import AllowedAction from "../../components/shared/AllowedAction";
import PolicyKpiCards from "./policies/PolicyKpiCards";
import ThreatCoverageCard from "./policies/ThreatCoverageCard";
import RecommendationsCard from "./policies/RecommendationsCard";
import PoliciesTable from "./policies/PoliciesTable";
import PoliciesLegacyTable from "./policies/PoliciesLegacyTable";
import {
    buildPolicySubtitle,
    computeOwaspCoverage,
    countInventory,
    countUnprotectedAgents,
    isSystemPolicy,
    sortPinnedSystemPolicies,
} from "./policies/policyCoverage";
import "./policies/policiesList.css";

// Apply ?category= override synchronously before first render — mirrors ThreatReport.jsx/
// VulnerabilityReport.jsx. A deep-link opened in a fresh tab (e.g. from a violation's
// "Triggered by the <policy>" link) has no PersistStore session, so dashboardCategory
// defaults to API_SECURITY and every request here (fetchGuardrailPolicies etc.) goes out
// with the wrong x-context-source header, leaving the page stuck on "Loading...".
const categoryShortName = getReportCategoryShortName();
const categoryOverride = shortNameToCategory[categoryShortName];
if (categoryOverride) {
    PersistStore.getState().setDashboardCategory(categoryOverride);
}

function GuardrailPolicies() {
    const canManagePolicies = func.canManageGuardrailPolicies();
    const { canCall } = usePermissions();
    const [showCreateModal, setShowCreateModal] = useState(false);
    const [oldLayout, setOldLayout] = useState(readOldLayoutPreference);
    const [policyData, setPolicyData] = useState([]);
    const [loading, setLoading] = useState(true);
    const [editingPolicy, setEditingPolicy] = useState(null);
    const [isEditMode, setIsEditMode] = useState(false);
    const [isPreset, setIsPreset] = useState(false);
    const [isDraft, setIsDraft] = useState(false);
    const [initialDraftId, setInitialDraftId] = useState(null);
    const [draftData, setDraftData] = useState([]);
    const [draftsUnavailable, setDraftsUnavailable] = useState(false);
    const [draftsTruncated, setDraftsTruncated] = useState(false);
    const [insightsUnavailable, setInsightsUnavailable] = useState(false);
    const [createInitialStep, setCreateInitialStep] = useState(1);
    const [presetsPopoverActive, setPresetsPopoverActive] = useState(false);
    const [pendingPolicyName, setPendingPolicyName] = useState(null);
    const [openedViaDeepLink, setOpenedViaDeepLink] = useState(false);
    const [backfillPolicies, setBackfillPolicies] = useState([]);
    const [selectedIds, setSelectedIds] = useState([]);
    const [decisionsTrend, setDecisionsTrend] = useState(null);
    const [violationsByPolicy, setViolationsByPolicy] = useState(null);
    const [metricsAvailable, setMetricsAvailable] = useState(false);
    const [insightRows, setInsightRows] = useState([]);
    const [insightsLoading, setInsightsLoading] = useState(false);
    const [insightsRefreshedAt, setInsightsRefreshedAt] = useState(null);
    const insights = useInsightsEntryPoint();
    const { insightsStartTimestamp, insightsEndTimestamp } = useMemo(() => {
        const end = Math.floor(Date.now() / 1000);
        return { insightsStartTimestamp: end - 30 * 24 * 60 * 60, insightsEndTimestamp: end };
    }, []);
    const overviewWindow = useMemo(() => {
        const end = Math.floor(Date.now() / 1000);
        return { start: end - 7 * 24 * 60 * 60, end };
    }, []);

    const allCollections = PersistStore(state => state.allCollections);

    const agentFilterOptions = useMemo(
        () => buildAgentFilterOptions(allCollections),
        [allCollections]
    );

    const location = useLocation();
    const navigate = useNavigate();
    const [searchParams, setSearchParams] = useSearchParams();

    const policyName = searchParams.get("policy");
    const raw = searchParams.get("policyIds");
    const initialSelectedResourceIds = useMemo(() => {
        if (!raw) return undefined;
        return raw.split(",").map(s => s.trim()).filter(Boolean);
    }, [raw]);

    useEffect(() => {
        if (initialSelectedResourceIds?.length) {
            setSelectedIds(initialSelectedResourceIds);
        }
    }, [initialSelectedResourceIds]);

    const clearInsightScopedView = useCallback(() => {
        setSelectedIds([]);
        setSearchParams(prev => {
            const next = new URLSearchParams(prev);
            next.delete("policyIds");
            return next;
        }, { replace: true });
    }, [setSearchParams]);

    const tablePolicyData = useMemo(() => {
        const scoped = initialSelectedResourceIds?.length > 0
            ? policyData.filter(row => initialSelectedResourceIds.includes(row.id))
            : policyData;
        const withAgents = scoped.map(row => ({
            ...row,
            agent: getApplicableAgentKeys(row.originalData, allCollections, agentFilterOptions),
        }));
        // Insight-scoped views are policy-id based; drafts stay out of that filter.
        const draftRows = (initialSelectedResourceIds?.length > 0 ? [] : draftData).map((row) => ({
            ...row,
            agent: getApplicableAgentKeys(row.originalData, allCollections, agentFilterOptions),
        }));
        let policyRows = withAgents;
        if (func.isDemoAccount()) {
            const systemRows = withAgents.filter(isSystemPolicy);
            const customRows = withAgents.filter((row) => !isSystemPolicy(row));
            policyRows = [...sortPinnedSystemPolicies(systemRows), ...customRows];
        }
        // Newest drafts first, above real policies so unfinished work is visible.
        return [...draftRows, ...policyRows];
    }, [policyData, draftData, allCollections, agentFilterOptions, initialSelectedResourceIds]);

    useEffect(() => {
        const prefill = location.state?.topicGuardrailPrefill;
        if (!prefill && !location.state?.openCreateGuardrail) return;
        if (prefill) {
            setEditingPolicy({ ...prefill, deniedTopics: prefill.deniedTopics || [] });
            setIsEditMode(false);
            setIsPreset(true);
            setCreateInitialStep(2);
        }
        setShowCreateModal(true);
        setOpenedViaDeepLink(true);
        navigate(location.pathname + location.search, { replace: true, state: {} });
    }, [location.state, location.pathname, location.search, navigate]);

    useEffect(() => {
        fetchGuardrailPolicies();
        fetchOverviewMetrics();
    }, []);

    useEffect(() => {
        if (!insights.granted) {
            setInsightRows([]);
            setInsightsUnavailable(false);
            return;
        }
        let cancelled = false;
        setInsightsLoading(true);
        insightsApi.fetchInsightsList({
            startTimestamp: insightsStartTimestamp,
            endTimestamp: insightsEndTimestamp,
            group: INSIGHT_GROUP.GUARDRAIL_VIOLATIONS,
        }).then((list) => {
            if (cancelled) return;
            setInsightRows(Array.isArray(list) ? list : []);
            setInsightsUnavailable(false);
            setInsightsRefreshedAt(Math.floor(Date.now() / 1000));
        }).catch(() => {
            // Keep the previous rows — a 422/500 must not read as "no recommendations".
            if (!cancelled) setInsightsUnavailable(true);
        }).finally(() => {
            if (!cancelled) setInsightsLoading(false);
        });
        return () => { cancelled = true; };
    }, [insights.granted, insightsStartTimestamp, insightsEndTimestamp]);

    useEffect(() => {
        if (policyName) {
            setPendingPolicyName(policyName);
        }
    }, [policyName]);

    useEffect(() => {
        if (!pendingPolicyName || loading) return;

        const match = policyData.find((row) => row.originalData?.name === pendingPolicyName);
        if (match) {
            handleEditPolicy(match);
            setOpenedViaDeepLink(true);
        } else {
            func.setToast(true, true, "This policy is no longer available.");
        }
        setPendingPolicyName(null);
    }, [pendingPolicyName, policyData, loading]);

    const fetchOverviewMetrics = async () => {
        // Atlas-only overview endpoints — non-Atlas or failures leave KPIs as "—".
        if (!isEndpointSecurityCategory()) {
            setMetricsAvailable(false);
            setDecisionsTrend(null);
            setViolationsByPolicy(null);
            return;
        }
        try {
            const [decisions, byPolicy] = await Promise.all([
                api.fetchDecisionsTrend(overviewWindow.start, overviewWindow.end),
                api.fetchViolationsByPolicy(overviewWindow.start, overviewWindow.end),
            ]);
            setDecisionsTrend(decisions);
            setViolationsByPolicy(byPolicy);
            setMetricsAvailable(true);
        } catch (e) {
            setMetricsAvailable(false);
            setDecisionsTrend(null);
            setViolationsByPolicy(null);
        }
    };

    const fetchGuardrailPolicies = async () => {
        setLoading(true);
        try {
            const [policies, draftsResult] = await Promise.all([
                api.fetchAllGuardrailPolicies(),
                api.fetchGuardrailPolicyDrafts().then(
                    (result) => ({ ok: true, result }),
                    () => ({ ok: false, result: null })
                ),
            ]);
            if (policies) {
                let formattedPolicies = policies.map(policy => ({
                        id: policy.hexId,
                        policy: policy.name,
                        status: policy.active ? "Active" : "Inactive",
                        severity: policy.severity || SEVERITY.MEDIUM.value,
                        createdTs: func.prettifyEpoch(policy.createdTimestamp),
                        updatedTs: func.prettifyEpoch(policy.updatedTimestamp),
                        createdBy: policy.createdBy || "-",
                        updatedBy: policy.updatedBy || "-",
                        originalData: policy
                    }));
                if (!func.isDemoAccount()) {
                    formattedPolicies = formattedPolicies.sort((a, b) => {
                        if (a.status !== b.status) return a.status === "Active" ? -1 : 1;
                        return (b.originalData?.updatedTimestamp ?? b.originalData?.createdTimestamp ?? 0) -
                            (a.originalData?.updatedTimestamp ?? a.originalData?.createdTimestamp ?? 0);
                    });
                }
                setPolicyData(formattedPolicies);
            }
            if (draftsResult.ok) {
                const drafts = draftsResult.result?.drafts || [];
                setDraftsUnavailable(false);
                setDraftsTruncated(!!draftsResult.result?.draftsTruncated);
                setDraftData(drafts.map((draft) => ({
                    id: draft.hexId,
                    policy: draft.name?.trim() || "Untitled draft",
                    status: "Draft",
                    severity: draft.severity || SEVERITY.MEDIUM.value,
                    createdTs: func.prettifyEpoch(draft.createdTimestamp),
                    updatedTs: func.prettifyEpoch(draft.updatedTimestamp),
                    createdBy: draft.createdBy || "-",
                    updatedBy: draft.updatedBy || "-",
                    isDraft: true,
                    originalData: { ...draft, isDraft: true, active: false },
                })));
            } else {
                // Keep previous draftData — a 404/422/500 must not wipe drafts the user was looking at.
                setDraftsUnavailable(true);
            }
        } catch (error) {
            func.setToast(true, true, "Failed to load guardrail policies");
        } finally {
            setLoading(false);
        }
    };

    const rawPolicies = useMemo(
        () => policyData.map((r) => r.originalData).filter(Boolean),
        [policyData]
    );

    const coverage = useMemo(() => computeOwaspCoverage(rawPolicies), [rawPolicies]);
    const inventory = useMemo(() => countInventory(allCollections), [allCollections]);
    const unprotected = useMemo(
        () => countUnprotectedAgents(rawPolicies, allCollections),
        [rawPolicies, allCollections]
    );

    const blocked7d = useMemo(() => {
        const days = decisionsTrend?.days || [];
        return days.reduce((sum, d) => sum + (Number(d.blocked) || 0), 0);
    }, [decisionsTrend]);

    const alerted7d = useMemo(() => {
        const days = decisionsTrend?.days || [];
        return days.reduce((sum, d) => sum + (Number(d.alerted) || 0), 0);
    }, [decisionsTrend]);

    const triggersByPolicy = useMemo(() => {
        const map = {};
        (violationsByPolicy?.policies || []).forEach((row) => {
            if (row?.misconfigured) return;
            const name = row.policy;
            if (!name) return;
            const count = Number(row.count) || 0;
            const trend = Array.isArray(row.trend) ? row.trend.map((n) => Number(n) || 0) : [];
            const existing = map[name];
            if (!existing) {
                map[name] = { count, trend };
                return;
            }
            existing.count += count;
            if (trend.length === 0) return;
            if (existing.trend.length === 0) {
                existing.trend = trend;
                return;
            }
            const len = Math.max(existing.trend.length, trend.length);
            const merged = new Array(len).fill(0);
            for (let i = 0; i < len; i++) {
                merged[i] = (existing.trend[i] || 0) + (trend[i] || 0);
            }
            existing.trend = merged;
        });
        return map;
    }, [violationsByPolicy]);

    const topPolicy = useMemo(() => {
        const entries = Object.entries(triggersByPolicy);
        if (entries.length === 0) return null;
        entries.sort((a, b) => b[1].count - a[1].count);
        return { name: entries[0][0], count: entries[0][1].count };
    }, [triggersByPolicy]);

    const activeCount = rawPolicies.filter((p) => p.active).length;
    const subtitle = buildPolicySubtitle(rawPolicies.length, inventory, null);

    const handleToggleStatus = async (policy) => {
        try {
            setLoading(true);
            const newStatus = !policy.originalData.active;
            const updatedPolicy = {
                ...policy.originalData,
                active: newStatus
            };
            const requestPayload = {
                policy: updatedPolicy,
                hexId: policy.originalData.hexId
            };
            await api.createGuardrailPolicy(requestPayload);

            if (newStatus) {
                addCreatedGuardrailPolicyName(updatedPolicy.name);
            } else {
                clearGuardrailPolicyNamesCache();
            }

            func.setToast(true, false, `Guardrail ${newStatus ? 'activated' : 'deactivated'} successfully`);
            await fetchGuardrailPolicies();
        } catch (error) {
            func.setToast(true, true, "Failed to update guardrail status");
        } finally {
            setLoading(false);
        }
    };

    const handleEditPolicy = (policy) => {
        setEditingPolicy(policy.originalData);
        setIsEditMode(true);
        setIsPreset(false);
        setIsDraft(false);
        setInitialDraftId(null);
        setCreateInitialStep(1);
        setShowCreateModal(true);
    };

    const handleContinueDraft = (row) => {
        setEditingPolicy(row.originalData);
        setIsEditMode(false);
        setIsPreset(false);
        setIsDraft(true);
        setInitialDraftId(row.originalData?.hexId || row.id || null);
        setCreateInitialStep(1);
        setShowCreateModal(true);
    };

    const handleSelectPreset = (presetData) => {
        setPresetsPopoverActive(false);
        setEditingPolicy(presetData);
        setIsEditMode(false);
        setIsPreset(true);
        setIsDraft(false);
        setInitialDraftId(null);
        setCreateInitialStep(1);
        setShowCreateModal(true);
    };

    const openCreate = () => {
        setEditingPolicy(null);
        setIsEditMode(false);
        setIsPreset(false);
        setIsDraft(false);
        setInitialDraftId(null);
        setCreateInitialStep(1);
        setShowCreateModal(true);
    };

    const rowClicked = async (data) => {
        if (data?.isDraft || data?.originalData?.isDraft) {
            handleContinueDraft(data);
            return;
        }
        handleEditPolicy(data);
    };

    const handleBulkBackfill = (ids) => {
        const selectedRows = tablePolicyData.filter(row => ids.includes(row.id) && !row.isDraft);
        if (!selectedRows.length) {
            func.setToast(true, true, "Select a published policy to backfill history.");
            return;
        }
        setBackfillPolicies(selectedRows.map(row => ({
            name: row.originalData.name,
            hexId: row.originalData.hexId,
        })));
    };

    const handleBulkDelete = (ids) => {
        const deleteConfirmationMessage = `Are you sure you want to delete ${ids.length} polic${ids.length > 1 ? "ies" : "y"}?`;
        func.showConfirmationModal(deleteConfirmationMessage, "Delete", async () => {
            try {
                await api.deleteGuardrailPolicies(ids);
                clearGuardrailPolicyNamesCache();
                func.setToast(true, false, `${ids.length} polic${ids.length > 1 ? "ies" : "y"} deleted successfully`);
                setSelectedIds([]);
                await fetchGuardrailPolicies();
            } catch (error) {
                func.setToast(true, true, "Failed to delete policies");
            }
        });
    };

    const getActionsList = (item) => {
        if (item?.isDraft || item?.originalData?.isDraft) {
            return [{
                title: 'Actions',
                items: [
                    {
                        content: 'Continue editing',
                        icon: ViewMinor,
                        onAction: () => handleContinueDraft(item),
                    },
                    canManagePolicies && {
                        content: <span style={{ color: '#D72C0D' }}>Discard draft</span>,
                        icon: CancelMinor,
                        onAction: () => handleBulkDelete([item.id]),
                        destructive: true,
                        requires: 'api/deleteGuardrailPolicies'
                    },
                ].filter(Boolean)
            }];
        }
        const isActive = item.originalData?.active;
        return [{
            title: 'Actions',
            items: [
                canManagePolicies && {
                    content: isActive ?
                        <span style={{ color: '#D72C0D' }}>Disable policy</span> :
                        <span style={{ color: '#008060' }}>Enable policy</span>,
                    icon: isActive ? CancelMinor : ChecklistMajor,
                    onAction: () => handleToggleStatus(item),
                    destructive: isActive,
                    requires: 'api/createGuardrailPolicy'
                },
                {
                    content: 'View details',
                    icon: ViewMinor,
                    onAction: () => handleEditPolicy(item),
                }
            ].filter(Boolean)
        }];
    };

    const handleCreateGuardrail = async (guardrailData) => {
        try {
            setLoading(true);
            const requestPayload = {
                policy: buildGuardrailPolicyRequestObject(guardrailData),
                hexId: isEditMode && guardrailData.hexId ? guardrailData.hexId : null,
                draftHexId: !isEditMode && guardrailData.draftHexId ? guardrailData.draftHexId : null,
            };

            const wasEdit = isEditMode && guardrailData.hexId;
            await api.createGuardrailPolicy(requestPayload);
            addCreatedGuardrailPolicyName(guardrailData.name);
            func.setToast(
                true,
                false,
                wasEdit ? "Guardrail updated successfully" : "Guardrail created successfully"
            );
            if (!openedViaDeepLink) {
                await fetchGuardrailPolicies();
            }
        } catch (error) {
            func.setToast(true, true, isEditMode ? "Failed to update guardrail" : "Failed to create guardrail");
            // Rethrow so useGuardrailPolicyForm.handleSave does not close the wizard on failure.
            throw error;
        } finally {
            setLoading(false);
        }
    };

    const handleOldLayoutChange = useCallback((checked) => {
        setOldLayout(checked);
        writeOldLayoutPreference(checked);
    }, []);

    if (showCreateModal) {
        const handleCloseCreate = () => {
            if (openedViaDeepLink && !policyName) {
                navigate(-1);
                return;
            }
            setOpenedViaDeepLink(false);
            setShowCreateModal(false);
            setEditingPolicy(null);
            setIsEditMode(false);
            setIsPreset(false);
            setIsDraft(false);
            setInitialDraftId(null);
            setCreateInitialStep(1);
            func.updateQueryParams(searchParams, setSearchParams, "policy", "");
            fetchGuardrailPolicies();
        };
        if (isEditMode && (!canManagePolicies || !canCall("api/createGuardrailPolicy"))) {
            return (
                <Box padding="5">
                    <Button onClick={handleCloseCreate}>Back to policies</Button>
                    <h2>{editingPolicy.name}</h2>
                    <p>{editingPolicy.description}</p>
                    <p>{editingPolicy.active ? "Active" : "Inactive"}</p>
                    <p>Severity: {editingPolicy.severity}</p>
                    <p>Read-only policy details</p>
                </Box>
            );
        }
        const showOldPage = oldLayout && !isDraft;
        if (showOldPage) {
            return (
                <CreateGuardrailPage
                    onClose={handleCloseCreate}
                    onSave={handleCreateGuardrail}
                    editingPolicy={editingPolicy}
                    isEditMode={isEditMode}
                    isPreset={isPreset}
                    initialStep={createInitialStep}
                    oldLayout={oldLayout}
                    onOldLayoutChange={handleOldLayoutChange}
                />
            );
        }
        return (
            <CreatePolicyWizard
                onClose={handleCloseCreate}
                onSave={handleCreateGuardrail}
                editingPolicy={editingPolicy}
                isEditMode={isEditMode}
                isPreset={isPreset}
                isDraft={isDraft}
                initialDraftId={initialDraftId}
                initialStep={createInitialStep}
                oldLayout={oldLayout}
                onOldLayoutChange={isDraft ? undefined : handleOldLayoutChange}
            />
        );
    }

    if ((policyName && (loading || pendingPolicyName)) || location.state?.topicGuardrailPrefill || location.state?.openCreateGuardrail) {
        return <SpinnerCentered />;
    }

    const activityReportUrl = isEndpointSecurityCategory()
        ? "/dashboard/guardrails/violations"
        : "/dashboard/guardrails/activity";

    const secondaryActions = (
        <HorizontalStack gap="2" blockAlign="center">
            {canManagePolicies ? (
                <NewLayoutTooltip
                    invert
                    checked={!oldLayout}
                    onChange={(isNew) => handleOldLayoutChange(!isNew)}
                />
            ) : null}
            <Button onClick={() => navigate(activityReportUrl)}>Activity report</Button>
            {canManagePolicies ? (
                <Popover
                    active={presetsPopoverActive}
                    activator={
                        <AllowedAction allowed={canCall('api/createGuardrailPolicy')}>
                            <Button
                                disclosure
                                onClick={() => setPresetsPopoverActive(!presetsPopoverActive)}
                            >
                                Presets
                            </Button>
                        </AllowedAction>
                    }
                    onClose={() => setPresetsPopoverActive(false)}
                >
                    <Popover.Pane>
                        <Scrollable style={{ maxHeight: "350px" }}>
                            <ActionList
                                actionRole="menuitem"
                                items={GUARDRAIL_PRESETS.map(preset => ({
                                    content: preset.label,
                                    prefix: (
                                        <Box>
                                            <Avatar
                                                source={func.getComplianceIcon(preset.icon || preset.label)}
                                                shape="square"
                                                size="extraSmall"
                                            />
                                        </Box>
                                    ),
                                    onAction: () => handleSelectPreset(preset.data),
                                }))}
                            />
                        </Scrollable>
                    </Popover.Pane>
                </Popover>
            ) : null}
            <InsightsEntryButton granted={insights.granted} onClick={insights.handleOpen} label="Atlas Insights" />
        </HorizontalStack>
    );

    const promotedBulkActions = (selectedPolicies) =>
        [
            tablePolicyData.some(row => !row.isDraft && selectedPolicies.includes(row.id)) && {
                content: "Backfill history",
                requires: "api/startPolicyBackfillReplay",
                onAction: () => handleBulkBackfill(selectedPolicies),
            },
            canManagePolicies && {
                content: `Delete ${selectedPolicies.length} polic${selectedPolicies.length > 1 ? "ies" : "y"}`,
                requires: "api/deleteGuardrailPolicies",
                onAction: () => handleBulkDelete(selectedPolicies),
            },
        ].filter(Boolean);

    const insightBanner = initialSelectedResourceIds?.length > 0 ? (
        <Banner
            key="insight-scope"
            status="info"
            onDismiss={clearInsightScopedView}
            action={{ content: "View all policies", onAction: clearInsightScopedView }}
        >
            {`Showing ${initialSelectedResourceIds.length} polic${initialSelectedResourceIds.length === 1 ? "y" : "ies"} from an insight.`}
        </Banner>
    ) : null;

    const draftsBanner = draftsUnavailable || draftsTruncated ? (
        <Banner key="drafts-status" status={draftsUnavailable ? "warning" : "info"}>
            {draftsUnavailable
                ? "Drafts are temporarily unavailable. Showing the last list that loaded."
                : "Showing the 200 most recent drafts."}
        </Banner>
    ) : null;

    const components = oldLayout
        ? [
            insightBanner,
            draftsBanner,
            <PoliciesLegacyTable
                key="policies-legacy-table"
                rows={tablePolicyData}
                allCollections={allCollections}
                agentFilterOptions={agentFilterOptions}
                loading={loading || Boolean(pendingPolicyName)}
                onRowClick={rowClicked}
                getActionsList={getActionsList}
                promotedBulkActions={promotedBulkActions}
                initialSelectedResourceIds={initialSelectedResourceIds}
            />,
        ]
        : [
            insightBanner,
            draftsBanner,
            <PolicyKpiCards
                key="kpi-cards"
                activeCount={activeCount}
                totalCount={rawPolicies.length}
                blocked7d={blocked7d}
                alerted7d={alerted7d}
                topPolicy={topPolicy}
                unprotected={unprotected}
                metricsAvailable={metricsAvailable}
                collectionsAvailable={(allCollections || []).length > 0}
            />,
            // insights.granted already requires the DASHBOARD_INSIGHTS flag AND the endpoint-security
            // category (useInsightsEntryPoint), so the card is simply absent for everyone else.
            <HorizontalGrid key="mid-grid" columns={insights.granted ? { xs: 1, md: 2 } : 1} gap="4">
                <ThreatCoverageCard coverage={coverage} />
                {insights.granted ? (
                    <RecommendationsCard
                        insights={insightRows}
                        refreshedAt={insightsRefreshedAt}
                        loading={insightsLoading}
                        unavailable={insightsUnavailable}
                        onPreview={(id) => insights.openInsight?.(id)}
                    />
                ) : null}
            </HorizontalGrid>,
            <PoliciesTable
                key="policies-table"
                rows={tablePolicyData}
                allCollections={allCollections}
                triggersByPolicy={triggersByPolicy}
                coverage={coverage}
                loading={loading || Boolean(pendingPolicyName)}
                selectedIds={selectedIds}
                onSelectedIdsChange={setSelectedIds}
                onRowClick={rowClicked}
                onToggleStatus={handleToggleStatus}
                getActionsList={getActionsList}
                canManagePolicies={canManagePolicies}
                onCreate={openCreate}
                onBulkBackfill={handleBulkBackfill}
                onBulkDelete={handleBulkDelete}
                agentFilterOptions={agentFilterOptions}
            />,
        ];

    return <>
        <PageWithMultipleCards
            title={mapLabel("Guardrail Policies", getDashboardCategory())}
            subtitle={subtitle}
            isFirstPage={true}
            primaryAction={canManagePolicies ? {
                content: "Create guardrail",
                onAction: openCreate,
                requires: 'api/createGuardrailPolicy',
            } : undefined}
            secondaryActions={secondaryActions}
            components={components}
        />
        {insights.granted && (
            <InsightsFlyout
                show={insights.open}
                onClose={insights.handleClose}
                startTimestamp={insightsStartTimestamp}
                endTimestamp={insightsEndTimestamp}
                initialInsightId={insights.initialInsightId}
                group={INSIGHT_GROUP.GUARDRAIL_VIOLATIONS}
            />
        )}
        <BackfillReplayModal
            open={backfillPolicies.length > 0}
            onClose={() => setBackfillPolicies([])}
            policies={backfillPolicies}
        />
    </>
}

export default GuardrailPolicies;
