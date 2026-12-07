import React, { useCallback, useMemo } from "react";
import {
  Badge,
  EmptySearchResult,
  HorizontalStack,
  Tag,
  Text,
  VerticalStack,
} from "@shopify/polaris";
import GithubSimpleTable from "../../../components/tables/GithubSimpleTable";
import { CellType } from "@/apps/dashboard/components/tables/rows/GithubRow";
import { isEndpointSecurityCategory } from "../../../../main/labelHelper";
import { ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN } from "../components/enterpriseLicenseComplianceCatalog";
import { applyAgentFilterToRows } from "../serverTargetingUtils";
import {
  defaultSeverity,
  determineCategoryFromPolicy,
  getEffectiveRegexPatterns,
  getEffectiveServers,
  getUserCoverageLabel,
  isSystemPolicy,
  scopePart,
  sortPinnedSystemPolicies,
} from "./policyCoverage";
import func from "@/util/func";

const resourceName = {
  singular: "policy",
  plural: "policies",
};

const headings = [
  { text: "Severity", value: "severityComp", title: "Severity" },
  { text: "Policy", value: "policy", title: "Policy" },
  { text: "Category", value: "category", title: "Category" },
  { text: "Status", value: "statusWithSummary", title: "Status" },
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
  { title: "", type: CellType.ACTION },
];

const agentFilterHeader = {
  value: "agent",
  filterKey: "agent",
  filterLabel: "Agent",
  title: "Agent",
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

function generateStatusWithSummary(policy, allCollections) {
  if (!policy || policy.isDraft) {
    return (
      <Text variant="bodySm" fontWeight="medium" as="span">
        Draft
      </Text>
    );
  }

  const status = policy.active ? "Active" : "Inactive";
  const details = [];

  if (
    policy.contentFiltering?.harmfulCategories ||
    policy.contentFiltering?.promptAttacks ||
    policy.contentFiltering?.code
  ) {
    const filters = [];
    if (policy.contentFiltering.harmfulCategories) filters.push("Harmful Categories");
    if (policy.contentFiltering.promptAttacks) filters.push("Prompt Attacks");
    if (policy.contentFiltering.code) filters.push("Code Detection");
    details.push({ label: "Content Filters", value: filters.join(", ") });
  }

  const userDeniedTopics = (policy.deniedTopics || []).filter(
    (t) => t?.origin !== ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN
  );
  if (userDeniedTopics.length > 0) {
    const names = userDeniedTopics.map((t) => t.topic || t.name).slice(0, 2);
    const more = userDeniedTopics.length > 2 ? ` +${userDeniedTopics.length - 2} more` : "";
    details.push({ label: "Denied Topics", value: `${names.join(", ")}${more}` });
  }

  const enterpriseTopics = (policy.deniedTopics || []).filter(
    (t) => t?.origin === ENTERPRISE_LICENSE_COMPLIANCE_ORIGIN
  );
  if (enterpriseTopics.length > 0) {
    const names = enterpriseTopics.map((t) => t.topic || t.name).slice(0, 1);
    const more = enterpriseTopics.length > 1 ? ` +${enterpriseTopics.length - 1} more` : "";
    details.push({
      label: "Enterprise License Compliance Filters",
      value: `${names.join(", ")}${more}`,
    });
  }

  const wordFilters = [];
  if (policy.wordFilters?.profanity) wordFilters.push("Profanity");
  if (policy.wordFilters?.custom?.length > 0) {
    wordFilters.push(`${policy.wordFilters.custom.length} Custom Words`);
  }
  if (wordFilters.length > 0) {
    details.push({ label: "Word Filters", value: wordFilters.join(", ") });
  }

  const sensitiveInfoFilters = [];
  if (policy.piiTypes?.length > 0) {
    const piiParts = policy.piiTypes.slice(0, 2).map((pii) => {
      const t = pii.type;
      const m =
        pii.minMatchCount != null && Number(pii.minMatchCount) > 1
          ? ` (${Number(pii.minMatchCount)}+)`
          : "";
      return `${t}${m}`;
    });
    const moreCount =
      policy.piiTypes.length > 2 ? ` +${policy.piiTypes.length - 2} more PIIs` : "";
    sensitiveInfoFilters.push(`${piiParts.join(", ")}${moreCount}`);
  }

  const effectiveRegexPatterns = getEffectiveRegexPatterns(policy);
  if (effectiveRegexPatterns?.length > 0) {
    const patternCount = effectiveRegexPatterns.length;
    sensitiveInfoFilters.push(
      `${patternCount} regex pattern${patternCount > 1 ? "s" : ""}`
    );
  }

  if (sensitiveInfoFilters.length > 0) {
    details.push({
      label: "Sensitive Data Filters",
      value: sensitiveInfoFilters.join(", "),
    });
  }

  if (policy.applyToAllServers || policy.applyToAllServers == null) {
    details.push({ label: "Target Servers", value: "All servers" });
  } else {
    const { mcp, agents, llms } = getEffectiveServers(policy, allCollections);
    const serverDetails = [
      scopePart(policy.negatedMcpServers, mcp, "MCP Server", "MCP Servers"),
      scopePart(policy.negatedAgentServers, agents, "Agent", "Agents"),
      scopePart(policy.negatedLlmServers, llms, "LLM", "LLMs"),
    ].filter(Boolean);
    if (serverDetails.length > 0) {
      details.push({ label: "Target Servers", value: serverDetails.join(", ") });
    }
  }

  if (isEndpointSecurityCategory()) {
    const userLabel = getUserCoverageLabel(policy, { titleCaseDevices: true });
    if (userLabel) {
      details.push({ label: "Target Users", value: userLabel });
    }
  }

  if (policy.applyOnRequest || policy.applyOnResponse) {
    const scope = [];
    if (policy.applyOnRequest) scope.push("Requests");
    if (policy.applyOnResponse) scope.push("Responses");
    details.push({ label: "Apply On", value: scope.join(", ") });
  }

  return (
    <VerticalStack gap="1">
      <Text variant="bodySm" fontWeight="medium" as="span">
        <span style={{ color: policy.active ? "#008060" : "#D72C0D" }}>{status}</span>
      </Text>
      {details.length > 0 ? (
        <VerticalStack gap="0">
          {details.slice(0, 3).map((detail, index) => (
            <Text key={index} variant="bodySm" color="subdued" as="span">
              <span style={{ fontWeight: "medium" }}>{detail.label}:</span> {detail.value}
            </Text>
          ))}
          {details.length > 3 ? (
            <Text variant="bodySm" color="subdued" as="span">
              <span style={{ fontSize: "10px", fontStyle: "italic" }}>
                +{details.length - 3} more configuration{details.length - 3 > 1 ? "s" : ""}
              </span>
            </Text>
          ) : null}
        </VerticalStack>
      ) : null}
    </VerticalStack>
  );
}

function mapLegacyRow(row, allCollections) {
  const policy = row.originalData || {};
  const isDraft = !!(row.isDraft || policy.isDraft);
  const severity = defaultSeverity({ severity: row.severity || policy.severity });
  const showSystemTag =
    func.isDemoAccount() && (row.createdBy || "").toLowerCase().includes("system");
  const name = policy.name?.trim() || (isDraft ? "Untitled draft" : "Untitled");

  return {
    ...row,
    policy: showSystemTag ? (
      <HorizontalStack gap="2" blockAlign="center" wrap={false}>
        <Tag>Default</Tag>
        <Text as="span">{name}</Text>
      </HorizontalStack>
    ) : (
      name
    ),
    category: isDraft ? "—" : determineCategoryFromPolicy(policy),
    status: isDraft ? "Draft" : policy.active ? "Active" : "Inactive",
    statusWithSummary: generateStatusWithSummary(
      isDraft ? { ...policy, isDraft: true } : policy,
      allCollections
    ),
    severity,
    severityComp: (
      <div className={`badge-wrapper-${severity}`}>
        <Badge size="small">{severity}</Badge>
      </div>
    ),
  };
}

const emptyStateMarkup = (
  <EmptySearchResult
    title="No guardrail policy found"
    description="Try changing the filters"
    withIllustration
  />
);

const disambiguateLabel = (key, value) => func.convertToDisambiguateLabelObj(value, null, 2);

export default function PoliciesLegacyTable({
  rows = [],
  allCollections = [],
  agentFilterOptions = [],
  loading = false,
  onRowClick,
  getActionsList,
  promotedBulkActions,
  initialSelectedResourceIds,
}) {
  const tableHeaders = isEndpointSecurityCategory()
    ? headings
    : [...headings, agentFilterHeader];

  const data = useMemo(
    () => rows.map((row) => mapLegacyRow(row, allCollections)),
    [rows, allCollections]
  );

  const tableRefreshKey = useMemo(() => {
    const activeCount = data.filter((row) => row.status === "Active").length;
    const lastUpdated = data.reduce(
      (max, row) =>
        Math.max(
          max,
          row.originalData?.updatedTimestamp ?? row.originalData?.createdTimestamp ?? 0
        ),
      0
    );
    return `${data.length}-${activeCount}-${lastUpdated}`;
  }, [data]);

  const modifyData = useCallback(
    (filters, dataSortKey, sortOrder) => {
      const filteredRows = applyAgentFilterToRows(data, filters);
      const systemRows = filteredRows.filter(isSystemPolicy);
      const customRows = filteredRows.filter((row) => !isSystemPolicy(row));
      const pinned = sortPinnedSystemPolicies(systemRows);
      const custom =
        dataSortKey && customRows.length > 0
          ? func.sortFunc([...customRows], dataSortKey, sortOrder, false)
          : [...customRows].sort((a, b) => {
              if (a.status !== b.status) return a.status === "Active" ? -1 : 1;
              const tsA =
                a.originalData?.updatedTimestamp ?? a.originalData?.createdTimestamp ?? 0;
              const tsB =
                b.originalData?.updatedTimestamp ?? b.originalData?.createdTimestamp ?? 0;
              return tsB - tsA;
            });
      return [...pinned, ...custom];
    },
    [data]
  );

  return (
    <GithubSimpleTable
      key={`policies-legacy-table-${tableRefreshKey}-${agentFilterOptions.length}`}
      resourceName={resourceName}
      useNewRow={true}
      headers={tableHeaders}
      headings={headings}
      data={data}
      filterStateUrl="/dashboard/guardrails/policies/"
      disambiguateLabel={disambiguateLabel}
      hideQueryField={true}
      pageLimit={20}
      showFooter={false}
      sortOptions={sortOptions}
      emptyStateMarkup={emptyStateMarkup}
      onRowClick={onRowClick}
      rowClickable={true}
      getActions={getActionsList}
      hasRowActions={true}
      preventRowClickOnActions={true}
      hardCodedKey={true}
      loading={loading}
      loadingText="Loading guardrail policies..."
      selectable={true}
      initialSelectedResourceIds={initialSelectedResourceIds}
      promotedBulkActions={promotedBulkActions}
      {...(func.isDemoAccount() && { customFilters: true, modifyData })}
    />
  );
}
