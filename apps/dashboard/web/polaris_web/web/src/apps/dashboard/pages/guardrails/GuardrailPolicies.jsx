import { useState, useEffect, useMemo, useCallback } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { EmptySearchResult, VerticalStack, Button, Badge, Text, Tag, HorizontalStack, Popover, ActionList, Scrollable, Avatar, Box, Banner } from '@shopify/polaris';
import { CancelMinor, ViewMinor, ChecklistMajor } from '@shopify/polaris-icons';
import CreatePolicyWizard from "./wizard/CreatePolicyWizard";
import BackfillReplayModal from "./components/BackfillReplayModal";
import InsightsFlyout from "@/apps/dashboard/pages/observe/agentic/insights/InsightsFlyout";
import InsightsEntryButton from "@/apps/dashboard/pages/observe/agentic/insights/InsightsEntryButton";
import useInsightsEntryPoint from "@/apps/dashboard/pages/observe/agentic/insights/useInsightsEntryPoint";
import { INSIGHT_GROUP } from "@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers";
import SpinnerCentered from "../../components/progress/SpinnerCentered";
import PageWithMultipleCards from "../../components/layouts/PageWithMultipleCards";
import func from "@/util/func";
import { getDashboardCategory, mapLabel, isEndpointSecurityCategory, getReportCategoryShortName, shortNameToCategory } from "../../../main/labelHelper";
import GithubSimpleTable from "../../components/tables/GithubSimpleTable";
import { CellType } from "@/apps/dashboard/components/tables/rows/GithubRow";
import TitleWithInfo from "@/apps/dashboard/components/shared/TitleWithInfo"
import { ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN } from "./components/enterpriseLicenseComplianceCatalog"
import api from "./api";
import { transformPolicyForBackend, SEVERITY, normalizeBehaviourValue } from "./utils";
import GUARDRAIL_PRESETS from "./guardrailPresets";
import { addCreatedGuardrailPolicyName, clearGuardrailPolicyNamesCache } from "./topicGuardrailUtils";
import PersistStore from '../../../main/PersistStore';
import { ALL_VALUES_SENTINEL } from "../../components/shared/DropdownSearch";
import {
    buildAgentFilterOptions,
    getApplicableAgentKeys,
    applyAgentFilterToRows,
    splitPolicyServers,
    resolveClientKey,
} from "./serverTargetingUtils";
import { usePermissions } from "@/util/permissions";
import AllowedAction from "../../components/shared/AllowedAction";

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

const resourceName = {
  singular: "policy",
  plural: "policies",
};

const headings = [
  {
    text: "Severity",
    value: "severityComp",
    title: "Severity",
  },
  {
    text: "Policy",
    value: "policy",
    title: "Policy",
  },
  {
    text: "Category",
    value: "category",
    title: "Category",
  },
  {
    text: "Status",
    value: "statusWithSummary",
    title: "Status",
  },
  {
    text: "Created",
    title: "Created",
    value: "createdTs",
    type: CellType.TEXT,
    sortActive: true,
  },
  {
    text: "Updated",
    title: "Updated",
    value: "updatedTs",
    type: CellType.TEXT,
  },
  {
    text: "Created by",
    title: "Created by",
    value: "createdBy",
    type: CellType.TEXT,
  },
  {
    text: "Updated by",
    title: "Updated by", 
    value: "updatedBy",
    type: CellType.TEXT,
  },
  {
    title: '',
    type: CellType.ACTION,
  }
];

const agentFilterHeader = {
    value: 'agent',
    filterKey: 'agent',
    filterLabel: 'Agent',
    title: 'Agent',
    showFilter: true,
};

const sortOptions = [
  {
    label: "Created",
    value: "createdTs asc",
    directionLabel: "Newest",
    sortKey: "createdTs",
    columnIndex: 4,
  },
  {
    label: "Created",
    value: "createdTs desc",
    directionLabel: "Oldest",
    sortKey: "createdTs",
    columnIndex: 4,
  },
  {
    label: "Updated",
    value: "updatedTs asc",
    directionLabel: "Newest",
    sortKey: "updatedTs",
    columnIndex: 5,
  },
  {
    label: "Updated",
    value: "updatedTs desc",
    directionLabel: "Oldest",
    sortKey: "updatedTs",
    columnIndex: 5,
  },
  {
    label: "Status",
    value: "status asc",
    directionLabel: "Active first",
    sortKey: "status",
    columnIndex: 3,
  },
  {
    label: "Status",
    value: "status desc",
    directionLabel: "Inactive first",
    sortKey: "status",
    columnIndex: 3,
  },
];

const isSystemPolicy = (row) => (row.createdBy || "").toLowerCase().includes("system");

const sortPinnedSystemPolicies = (systemRows) =>
  [...systemRows].sort((a, b) => {
    if (a.status !== b.status) return a.status === "Active" ? -1 : 1;
    const tsA = a.originalData?.updatedTimestamp ?? a.originalData?.createdTimestamp ?? 0;
    const tsB = b.originalData?.updatedTimestamp ?? b.originalData?.createdTimestamp ?? 0;
    return tsB - tsA;
  });

function GuardrailPolicies() {
    const canManagePolicies = func.canManageGuardrailPolicies();
    const { canCall } = usePermissions();
    const [showCreateModal, setShowCreateModal] = useState(false);
    const [policyData, setPolicyData] = useState([]);
    const [loading, setLoading] = useState(true);
    const [editingPolicy, setEditingPolicy] = useState(null);
    const [isEditMode, setIsEditMode] = useState(false);
    const [isPreset, setIsPreset] = useState(false);
    const [createInitialStep, setCreateInitialStep] = useState(1);
    const [presetsPopoverActive, setPresetsPopoverActive] = useState(false);
    const [pendingPolicyName, setPendingPolicyName] = useState(null);
    const [openedViaDeepLink, setOpenedViaDeepLink] = useState(false);
    const [backfillPolicies, setBackfillPolicies] = useState([]);
    const insights = useInsightsEntryPoint();
    // No date-range filter on this page today — insights default to the last 30 days,
    // same window AgenticAssetsPage's own DateRangeFilter opens on.
    const { insightsStartTimestamp, insightsEndTimestamp } = useMemo(() => {
        const end = Math.floor(Date.now() / 1000);
        return { insightsStartTimestamp: end - 30 * 24 * 60 * 60, insightsEndTimestamp: end };
    }, []);

    const allCollections = PersistStore(state => state.allCollections);

    const agentFilterOptions = useMemo(
        () => buildAgentFilterOptions(allCollections),
        [allCollections]
    );

    const location = useLocation();
    const navigate = useNavigate();
    const [searchParams, setSearchParams] = useSearchParams();

    // Agent filter is Argus-only; hide on Atlas.
    const tableHeaders = isEndpointSecurityCategory()
        ? headings
        : [...headings, agentFilterHeader];

    const policyName = searchParams.get("policy");
    // Deep link from an Insight CTA (e.g. "Retire dead policies") — pre-checks the exact offending
    // policies for the bulk-action bar below, and scopes the table to just them (see
    // tablePolicyData). State (not a frozen useMemo) so "View all policies" below can clear it.
    const [initialSelectedResourceIds, setInitialSelectedResourceIds] = useState(() => {
        const raw = new URLSearchParams(window.location.search).get("policyIds");
        if (!raw) return undefined;
        return raw.split(",").map(s => s.trim()).filter(Boolean);
    });

    const clearInsightScopedView = useCallback(() => {
        setInitialSelectedResourceIds(undefined);
        setSearchParams(prev => {
            const next = new URLSearchParams(prev);
            next.delete("policyIds");
            return next;
        }, { replace: true });
    }, [setSearchParams]);

    const tablePolicyData = useMemo(() => {
        // Same deep link — show ONLY the offending policies, not the full table with a few rows
        // checked among everything else.
        const scoped = initialSelectedResourceIds?.length > 0
            ? policyData.filter(row => initialSelectedResourceIds.includes(row.id))
            : policyData;
        return scoped.map(row => ({
            ...row,
            agent: getApplicableAgentKeys(row.originalData, allCollections, agentFilterOptions),
        }));
    }, [policyData, allCollections, agentFilterOptions, initialSelectedResourceIds]);

    useEffect(() => {
        const prefill = location.state?.topicGuardrailPrefill;
        // The Atlas discovery flyout opens the empty create page; Close goes back to where it came from.
        if (!prefill && !location.state?.openCreateGuardrail) return;
        if (prefill) {
            setEditingPolicy({ ...prefill, deniedTopics: prefill.deniedTopics || [] });
            setIsEditMode(false);
            setIsPreset(true);
            setCreateInitialStep(2);
        }
        setShowCreateModal(true);
        setOpenedViaDeepLink(true);
        // Clear router state, keep existing query params (e.g. filters) intact.
        navigate(location.pathname + location.search, { replace: true, state: {} });
    }, [location.state, location.pathname, location.search, navigate]);

    // Load guardrail policies on component mount
    useEffect(() => {
        fetchGuardrailPolicies();
    }, []);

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
        }
        setPendingPolicyName(null);
    }, [pendingPolicyName, policyData, loading]);

    const fetchGuardrailPolicies = async () => {
        setLoading(true);
        try {
            const policies = await api.fetchAllGuardrailPolicies();
            if (policies) {
                const showSystemTag = func.isDemoAccount();
                let formattedPolicies = policies.map(policy => ({
                        id: policy.hexId,
                        policy: showSystemTag && (policy.createdBy || "").toLowerCase().includes("system")
                            ? (
                                <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                                    <Tag>Default</Tag>
                                    <Text as="span" style={{ fontWeight: "medium" }}>{policy.name}</Text>
                                </HorizontalStack>
                            )
                            : policy.name,
                        category: determineCategoryFromPolicy(policy),
                        status: policy.active ? "Active" : "Inactive",
                        statusWithSummary: generateStatusWithSummary(policy),
                        severity: policy.severity || SEVERITY.MEDIUM.value,
                        severityComp: (
                            <div className={`badge-wrapper-${(policy.severity || SEVERITY.MEDIUM.value).toUpperCase()}`}>
                                <Badge size="small">{(policy.severity || SEVERITY.MEDIUM.value).toUpperCase()}</Badge>
                            </div>
                        ),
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
        } catch (error) {
            func.setToast(true, true, "Failed to load guardrail policies");
        } finally {
            setLoading(false);
        }
    };

    // GithubSimpleTable keys its inner table on data.length and only fetches rows on mount,
    // so a status toggle (same row count) never re-rendered - the row kept showing the old
    // "Active" until a manual refresh. Key on content instead of count.
    const tableRefreshKey = useMemo(() => {
        const activeCount = tablePolicyData.filter((row) => row.status === "Active").length;
        const lastUpdated = tablePolicyData.reduce((max, row) => Math.max(
            max,
            row.originalData?.updatedTimestamp ?? row.originalData?.createdTimestamp ?? 0,
        ), 0);
        return `${tablePolicyData.length}-${activeCount}-${lastUpdated}`;
    }, [tablePolicyData]);

    const modifyData = useCallback((filters, dataSortKey, sortOrder) => {
        const filteredRows = applyAgentFilterToRows(tablePolicyData, filters);
        const systemRows = filteredRows.filter(isSystemPolicy);
        const customRows = filteredRows.filter((row) => !isSystemPolicy(row));
        const pinned = sortPinnedSystemPolicies(systemRows);
        const custom =
            dataSortKey && customRows.length > 0
                ? func.sortFunc([...customRows], dataSortKey, sortOrder, false)
                : [...customRows].sort((a, b) => {
                        if (a.status !== b.status) return a.status === "Active" ? -1 : 1;
                        const tsA = a.originalData?.updatedTimestamp ?? a.originalData?.createdTimestamp ?? 0;
                        const tsB = b.originalData?.updatedTimestamp ?? b.originalData?.createdTimestamp ?? 0;
                        return tsB - tsA;
                    });
        return [...pinned, ...custom];
    }, [tablePolicyData]);

    const determineCategoryFromPolicy = (policy) => {
        if (policy.piiTypes?.length > 0) {
            return "Data Privacy";
        } else if (policy.deniedTopics?.length > 0) {
            return "Topic Filtering";
        }
        return "Content Safety";
    };

    // Helper function to get effective regex patterns with fallback logic
    const getEffectiveRegexPatterns = (policy) => {
        if (policy.regexPatternsV2?.length > 0) {
            return policy.regexPatternsV2;
        }
        // Convert old format to new format for compatibility
        if (policy.regexPatterns?.length > 0) {
            return policy.regexPatterns.map(pattern => ({
                pattern: pattern,
                behavior: 'block' // Default behavior for old data
            }));
        }
        return [];
    };

    // Helper function to get effective selected MCP servers with fallback logic
    const getEffectiveSelectedMcpServers = (policy) => {
        if (policy.selectedMcpServersV2?.length > 0) {
            return policy.selectedMcpServersV2;
        }
        // Convert old format to new format for compatibility
        if (policy.selectedMcpServers?.length > 0) {
            return policy.selectedMcpServers.map(serverId => ({
                id: serverId,
                name: serverId // ID as name for old data
            }));
        }
        return [];
    };

    // Returns mcp, agent, and llm server lists for a policy in one pass.
    const getEffectiveServers = (policy) => {
        const { agents, llms } = splitPolicyServers(policy, allCollections);
        // Atlas stores every raw wire-level tag value an agent group aliases (e.g. 9 Claude CLI
        // variants) — collapse back to canonical keys so counts show "1 Agent", not "9 Agents".
        const dedupedAgents = isEndpointSecurityCategory()
            ? [...new Set(agents.map(a => resolveClientKey(a.name || a.id)))]
            : agents;
        return {
            mcp: getEffectiveSelectedMcpServers(policy),
            agents: dedupedAgents,
            llms
        };
    };

    const generateStatusWithSummary = (policy) => {
        const status = policy.active ? "Active" : "Inactive";
        
        // Create systematic details similar to audit remarks
        const details = [];
        
        // Content filtering details
        if (policy.contentFiltering?.harmfulCategories || policy.contentFiltering?.promptAttacks || policy.contentFiltering?.code) {
            const filters = [];
            if (policy.contentFiltering.harmfulCategories) filters.push("Harmful Categories");
            if (policy.contentFiltering.promptAttacks) filters.push("Prompt Attacks");
            if (policy.contentFiltering.code) filters.push("Code Detection");
            details.push({ label: "Content Filters", value: filters.join(", ") });
        }

        // User-defined denied topics (excluding enterprise derived ones)
        const userDeniedTopics = (policy.deniedTopics || []).filter(t => t?.origin !== ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN);
        if (userDeniedTopics.length > 0) {
            const names = userDeniedTopics.map(t => t.topic || t.name).slice(0, 2);
            const more = userDeniedTopics.length > 2 ? ` +${userDeniedTopics.length - 2} more` : '';
            details.push({ label: "Denied Topics", value: `${names.join(", ")}${more}` });
        }

        // Enterprise license compliance topics
        const enterpriseTopics = (policy.deniedTopics || []).filter(t => t?.origin === ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN);
        if (enterpriseTopics.length > 0) {
            const names = enterpriseTopics.map(t => t.topic || t.name).slice(0, 1);
            const more = enterpriseTopics.length > 1 ? ` +${enterpriseTopics.length - 1} more` : '';
            details.push({ label: "Enterprise License Compliance Filters", value: `${names.join(", ")}${more}` });
        }

        // Word filters
        const wordFilters = [];
        if (policy.wordFilters?.profanity) wordFilters.push("Profanity");
        if (policy.wordFilters?.custom?.length > 0) wordFilters.push(`${policy.wordFilters.custom.length} Custom Words`);
        if (wordFilters.length > 0) {
            details.push({ label: "Word Filters", value: wordFilters.join(", ") });
        }

        // Sensitive information filters (PII types and regex patterns)
        const sensitiveInfoFilters = [];

        // PII types
        if (policy.piiTypes?.length > 0) {
            const piiParts = policy.piiTypes.slice(0, 2).map((pii) => {
                const t = pii.type;
                const m = pii.minMatchCount != null && Number(pii.minMatchCount) > 1
                    ? ` (${Number(pii.minMatchCount)}+)`
                    : "";
                return `${t}${m}`;
            });
            const moreCount = policy.piiTypes.length > 2 ? ` +${policy.piiTypes.length - 2} more PIIs` : '';
            sensitiveInfoFilters.push(`${piiParts.join(", ")}${moreCount}`);
        }

        // Regex patterns
        const effectiveRegexPatterns = getEffectiveRegexPatterns(policy);
        if (effectiveRegexPatterns?.length > 0) {
            const patternCount = effectiveRegexPatterns.length;
            sensitiveInfoFilters.push(`${patternCount} regex pattern${patternCount > 1 ? 's' : ''}`);
        }

        if (sensitiveInfoFilters.length > 0) {
            details.push({
                label: "Sensitive Data Filters",
                value: sensitiveInfoFilters.join(", ")
            });
        }

        // Server configuration details
        if (policy.applyToAllServers || policy.applyToAllServers == null) {
            details.push({ label: "Target Servers", value: "All servers" });
        } else {
            const { mcp, agents, llms } = getEffectiveServers(policy);
            // Include-mode "select all" wildcard: sole entry is either the raw sentinel (deduped agents) or {name: sentinel} (mcp/llm objects).
            const isWildcardOnly = (arr) => arr.length === 1 && (arr[0] === ALL_VALUES_SENTINEL || arr[0]?.name === ALL_VALUES_SENTINEL);
            // Exclude-with-zero (negated, count 0) still needs a line — it means "all", not "unconfigured".
            const part = (negated, arr, singular, plural) => {
                const count = arr.length;
                if (negated) return count > 0 ? `All ${plural} except ${count}` : `All ${plural}`;
                if (isWildcardOnly(arr)) return `All ${plural}`;
                return count > 0 ? `${count} ${count > 1 ? plural : singular}` : null;
            };
            const serverDetails = [
                part(policy.negatedMcpServers, mcp, 'MCP Server', 'MCP Servers'),
                part(policy.negatedAgentServers, agents, 'Agent', 'Agents'),
                part(policy.negatedLlmServers, llms, 'LLM', 'LLMs'),
            ].filter(Boolean);
            if (serverDetails.length > 0) {
                details.push({ label: "Target Servers", value: serverDetails.join(", ") });
            }
        }

        // User targeting (Atlas only)
        if (isEndpointSecurityCategory()) {
            const targetTags = policy.targetTags || {};
            const targetDeviceIds = policy.targetDeviceIds || [];
            const negatedTargetTags = policy.negatedTargetTags || {};
            const negatedTargetDeviceIds = !!policy.negatedTargetDeviceIds;
            // Exclude-with-zero still needs a line — same reasoning as the server-scope part() above.
            const tagKeyCount = Object.keys(targetTags).filter(k => (targetTags[k] || []).length > 0 || negatedTargetTags[k]).length;
            if (tagKeyCount === 0 && targetDeviceIds.length === 0 && !negatedTargetDeviceIds) {
                details.push({ label: "Target Users", value: "All users" });
            } else {
                const userParts = Object.entries(targetTags)
                    .filter(([key, values]) => (values || []).length > 0 || negatedTargetTags[key])
                    .map(([key, values]) => {
                        const label = `${key.charAt(0).toUpperCase()}${key.slice(1)}${values.length !== 1 ? 's' : ''}`;
                        return negatedTargetTags[key]
                            ? (values.length > 0 ? `All ${label} except ${values.length}` : `All ${label}`)
                            : `${values.length} ${label}`;
                    });
                if (targetDeviceIds.length > 0 || negatedTargetDeviceIds) {
                    const label = `User${targetDeviceIds.length !== 1 ? 's' : ''}`;
                    userParts.push(negatedTargetDeviceIds
                        ? (targetDeviceIds.length > 0 ? `All ${label} except ${targetDeviceIds.length}` : `All ${label}`)
                        : `${targetDeviceIds.length} ${label}`);
                }
                details.push({ label: "Target Users", value: userParts.join(", ") });
            }
        }

        // Application scope
        if (policy.applyOnRequest || policy.applyOnResponse) {
            const scope = [];
            if (policy.applyOnRequest) scope.push("Requests");
            if (policy.applyOnResponse) scope.push("Responses");
            details.push({ label: "Apply On", value: scope.join(", ") });
        }

        return (
            <VerticalStack gap="1">
                <Text variant="bodySm" fontWeight="medium">
                    <span style={{ color: policy.active ? '#008060' : '#D72C0D' }}>
                        {status}
                    </span>
                </Text>
                {details.length > 0 && (
                    <VerticalStack gap="0">
                        {details.slice(0, 3).map((detail, index) => (
                            <Text key={index} variant="bodySm" color="subdued" style={{ fontSize: "11px" }}>
                                <span style={{ fontWeight: "medium" }}>{detail.label}:</span> {detail.value}
                            </Text>
                        ))}
                        {details.length > 3 && (
                            <Text variant="bodySm" color="subdued" style={{ fontSize: "10px", fontStyle: "italic" }}>
                                +{details.length - 3} more configuration{details.length - 3 > 1 ? 's' : ''}
                            </Text>
                        )}
                    </VerticalStack>
                )}
            </VerticalStack>
        );
    };

    const handleToggleStatus = async (policy) => {
        try {
            setLoading(true);
            const newStatus = !policy.originalData.active;
            
            // Prepare request payload with nested policy object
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
        setCreateInitialStep(1);
        setShowCreateModal(true);
    };

    const handleSelectPreset = (presetData) => {
        setPresetsPopoverActive(false);
        setEditingPolicy(presetData);
        setIsEditMode(false);
        setIsPreset(true);
        setCreateInitialStep(1);
        setShowCreateModal(true);
    };

    const emptyStateMarkup = (
        <EmptySearchResult
            title="No guardrail policy found"
            description="Try changing the filters"
            withIllustration
        />
    );

    const disambiguateLabel = (key, value) => func.convertToDisambiguateLabelObj(value, null, 2);

    const rowClicked = async(data) => {
        handleEditPolicy(data)
    }

    const promotedBulkActions = (selectedPolicies) => {
        return [
            {
                content: `Backfill histor${selectedPolicies.length > 1 ? "ies" : "y"} for ${selectedPolicies.length} polic${selectedPolicies.length > 1 ? "ies" : "y"}`,
                requires: 'api/startPolicyBackfillReplay',
                onAction: () => {
                    const selectedRows = tablePolicyData.filter(row => selectedPolicies.includes(row.id));
                    setBackfillPolicies(selectedRows.map(row => ({
                        name: row.originalData.name,
                        hexId: row.originalData.hexId,
                    })));
                },
            },
            canManagePolicies && {
                content: `Delete ${selectedPolicies.length} polic${selectedPolicies.length > 1 ? "ies" : "y"}`,
                requires: 'api/deleteGuardrailPolicies',
                onAction: async () => {
                    const deleteConfirmationMessage = `Are you sure you want to delete ${selectedPolicies.length} polic${selectedPolicies.length > 1 ? "ies" : "y"}?`;
                    func.showConfirmationModal(deleteConfirmationMessage, "Delete", async () => {
                        try {
                            await api.deleteGuardrailPolicies(selectedPolicies);
                            clearGuardrailPolicyNamesCache();
                            func.setToast(true, false, `${selectedPolicies.length} polic${selectedPolicies.length > 1 ? "ies" : "y"} deleted successfully`);
                            await fetchGuardrailPolicies();
                        } catch (error) {
                            func.setToast(true, true, "Failed to delete policies");
                        }
                    });
                },
            },
        ].filter(Boolean);
    };

    const getActionsList = (item) => {
        const isActive = item.originalData?.active;
        const actionItems = [{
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
        return actionItems;
    };

    const handleCreateGuardrail = async (guardrailData) => {
        
        try {
            setLoading(true);

            // Prepare GuardrailPolicies object for backend
            // Transform field names using shared utility (same as playground)
            guardrailData = transformPolicyForBackend(guardrailData);
            
            const guardrailPolicyObject = {
                name: guardrailData.name,
                description: guardrailData.description || '',
                blockedMessage: guardrailData.blockedMessage || '',
                severity: guardrailData.severity || SEVERITY.MEDIUM.value,
                selectedMcpServers: guardrailData.selectedMcpServers || [],
                selectedAgentServers: guardrailData.selectedAgentServers || [],
                // Add V2 fields for enhanced server data
                selectedMcpServersV2: guardrailData.selectedMcpServersV2 || [],
                selectedAgentServersV2: guardrailData.selectedAgentServersV2 || [],
                selectedLlmServersV2: guardrailData.selectedLlmServersV2 || [],
                negatedAgentServers: guardrailData.negatedAgentServers || false,
                negatedMcpServers: guardrailData.negatedMcpServers || false,
                negatedLlmServers: guardrailData.negatedLlmServers || false,
                // Block-only host blocklist
                blockedHosts: guardrailData.blockedHosts || [],
                blockedHostsAllowOnly: guardrailData.blockedHostsAllowOnly || false,
                blockPersonalAccounts: guardrailData.blockPersonalAccounts || false,
                blockPublicShare: guardrailData.blockPublicShare || false,
                ignorePhrases: guardrailData.ignorePhrases || [],
                deniedTopics: guardrailData.deniedTopics || [],
                enterpriseLicenseComplianceCategories: guardrailData.enterpriseLicenseComplianceCategories || [],
                regexPatterns: guardrailData.regexPatterns || [],
                // Add V2 field for enhanced regex data
                regexPatternsV2: guardrailData.regexPatternsV2 || [],
                // Use transformed field names from shared utility
                piiTypes: guardrailData.piiTypes,
                contentFiltering: guardrailData.contentFiltering,
                // Add LLM policy if present
                ...(guardrailData.llmRule ? { llmRule: guardrailData.llmRule } : {}),
                ...(guardrailData.redactionRules ? { redactionRules: guardrailData.redactionRules } : {}),
                // Add Base Prompt Rule if present
                ...(guardrailData.basePromptRule ? { basePromptRule: guardrailData.basePromptRule } : {}),
                // Add Gibberish Detection if present (same pattern as llmRule)
                ...(guardrailData.gibberishDetection ? { gibberishDetection: guardrailData.gibberishDetection } : {}),
                // Add Advanced Scanner Detections if present
                ...(guardrailData.anonymizeDetection ? { anonymizeDetection: guardrailData.anonymizeDetection } : {}),
                ...(guardrailData.banCodeDetection ? { banCodeDetection: guardrailData.banCodeDetection } : {}),
                ...(guardrailData.secretsDetection ? { secretsDetection: guardrailData.secretsDetection } : {}),
                ...(guardrailData.sentimentDetection ? { sentimentDetection: guardrailData.sentimentDetection } : {}),
                ...(guardrailData.tokenLimitDetection ? { tokenLimitDetection: guardrailData.tokenLimitDetection } : {}),
                ...(guardrailData.anomalyDetection ? { anomalyDetection: guardrailData.anomalyDetection } : {}),
                applyToAllServers: guardrailData.applyToAllServers ?? true,
                // Prefer targetTags; fall back to converting a legacy export's targetTeams/targetRoles.
                targetTags: guardrailData.targetTags || {
                    ...(guardrailData.targetTeams?.length ? { team: guardrailData.targetTeams } : {}),
                    ...(guardrailData.targetRoles?.length ? { role: guardrailData.targetRoles } : {}),
                },
                targetDeviceIds: guardrailData.targetDeviceIds || [],
                // Explicit "Users" picks (beta) — independent of targetDeviceIds; matched
                // downstream by email via userMetadata (see GuardrailPoliciesAction#createGuardrailPolicy).
                targetUserNames: guardrailData.targetUserNames || [],
                // Include/Exclude toggles for the three targeting dimensions above.
                negatedTargetTags: guardrailData.negatedTargetTags || {},
                negatedTargetDeviceIds: guardrailData.negatedTargetDeviceIds || false,
                negatedTargetUserNames: guardrailData.negatedTargetUserNames || false,
                // Identities behind the selected targets (both targetDeviceIds and
                // targetUserNames) — the create form already resolved these from
                // fetchAgenticUsers; re-fetched authoritatively by the backend on save.
                userMetadata: guardrailData.userMetadata || [],
                applyOnResponse: guardrailData.applyOnResponse || false,
                applyOnRequest: guardrailData.applyOnRequest || false,
                behaviour: guardrailData.behaviour != null
                    ? normalizeBehaviourValue(guardrailData.behaviour)
                    : null,
                url: guardrailData.url || '',
                confidenceScore: guardrailData.confidenceScore || 0,
                active: guardrailData.active !== false,
                skipEnterpriseAccounts: guardrailData.skipEnterpriseAccounts || false
            };

            // Prepare request payload with nested policy object
            const requestPayload = {
                policy: guardrailPolicyObject,
                hexId: isEditMode && guardrailData.hexId ? guardrailData.hexId : null
            };

            const wasEdit = isEditMode && guardrailData.hexId;
            await api.createGuardrailPolicy(requestPayload);
            addCreatedGuardrailPolicyName(guardrailData.name);
            func.setToast(
                true,
                false,
                wasEdit ? "Guardrail updated successfully" : "Guardrail created successfully"
            );
            // Closing/navigation is handled once by onClose, which the create form
            // always calls right after this (see handleSave). Skip the refetch when
            // we're about to navigate away entirely.
            if (!openedViaDeepLink) {
                await fetchGuardrailPolicies();
            }
        } catch (error) {
            func.setToast(true, true, isEditMode ? "Failed to update guardrail" : "Failed to create guardrail");
        } finally {
            setLoading(false);
        }
    };


    // If showing create/edit page, render the full page component
    if (showCreateModal) {
        return (
            <CreatePolicyWizard
                onClose={() => {
                    // Leaving the page entirely — don't reveal the table (and let its
                    // own filter->URL sync effect fire and race with this navigation).
                    if (openedViaDeepLink) {
                        navigate(-1);
                        return;
                    }
                    setShowCreateModal(false);
                    setEditingPolicy(null);
                    setIsEditMode(false);
                    setIsPreset(false);
                    setCreateInitialStep(1);
                    func.updateQueryParams(searchParams, setSearchParams, "policy", "");
                }}
                onSave={handleCreateGuardrail}
                editingPolicy={editingPolicy}
                isEditMode={isEditMode}
                isPreset={isPreset}
                initialStep={createInitialStep}
            />
        );
    }

    // Don't mount the table (and its own filter->URL sync effect) while a ?policy=
    // deep link or a topicGuardrailPrefill (Create) is still resolving — that extra
    // mount was pushing an extra history entry, breaking the Close button's
    // navigate(-1). Only spin while actively resolving; if a ?policy= name never
    // matches a policy, fall through to the table instead of spinning forever.
    if ((policyName && (loading || pendingPolicyName)) || location.state?.topicGuardrailPrefill || location.state?.openCreateGuardrail) {
        return <SpinnerCentered />;
    }

    const components = [
        ...(initialSelectedResourceIds?.length > 0 ? [
            <Banner
                key="insight-scoped-view-banner"
                status="info"
                onDismiss={clearInsightScopedView}
                action={{ content: "View all policies", onAction: clearInsightScopedView }}
            >
                {`Showing ${initialSelectedResourceIds.length} polic${initialSelectedResourceIds.length === 1 ? "y" : "ies"} from an insight.`}
            </Banner>
        ] : []),
        <GithubSimpleTable
            key={`policies-table-${tableRefreshKey}-${agentFilterOptions.length}`}
            resourceName={resourceName}
            useNewRow={true}
            headers={tableHeaders}
            headings={headings}
            data={tablePolicyData}
            filterStateUrl="/dashboard/guardrails/policies/"
            disambiguateLabel={disambiguateLabel}
            hideQueryField={true}
            pageLimit={20}
            showFooter={false}
            sortOptions={sortOptions}
            emptyStateMarkup={emptyStateMarkup}
            onRowClick={rowClicked}
            rowClickable={true}
            getActions={getActionsList}
            hasRowActions={true}
            preventRowClickOnActions={true}
            hardCodedKey={true}
            loading={loading || Boolean(pendingPolicyName)}
            loadingText={"Loading guardrail policies..."}
            selectable={true}
            initialSelectedResourceIds={initialSelectedResourceIds}
            promotedBulkActions={promotedBulkActions}
            {...(func.isDemoAccount() && { customFilters: true, modifyData })}
        />
    ];


    return <>
        <PageWithMultipleCards
            title={
                <TitleWithInfo
                    titleText={mapLabel("Guardrail Policies", getDashboardCategory())}
                    tooltipContent={"Identify malicious requests with Akto's powerful guardrailing capabilities"}
                />
            }
            isFirstPage={true}
            secondaryActions={<InsightsEntryButton granted={insights.granted} onClick={insights.handleOpen} label="Atlas Insights" />}
            primaryAction={canManagePolicies &&
                <HorizontalStack gap="2">
                    <Popover
                        active={presetsPopoverActive}
                        activator={
                            <AllowedAction allowed={canCall('api/createGuardrailPolicy')}>
                                <Button disclosure onClick={() => setPresetsPopoverActive(!presetsPopoverActive)}>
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
                    <AllowedAction allowed={canCall('api/createGuardrailPolicy')}>
                        <Button
                            primary
                            onClick={() => {
                                setEditingPolicy(null);
                                setIsEditMode(false);
                                setIsPreset(false);
                                setCreateInitialStep(1);
                                setShowCreateModal(true);
                            }}
                        >
                            Create Guardrail
                        </Button>
                    </AllowedAction>
                </HorizontalStack>
            }
            components={components}
        />
        {insights.granted && (
            <InsightsFlyout
                show={insights.open}
                onClose={insights.handleClose}
                startTimestamp={insightsStartTimestamp}
                endTimestamp={insightsEndTimestamp}
                initialInsightId={insights.initialInsightId}
                group={INSIGHT_GROUP.ATLAS_DISCOVERY}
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