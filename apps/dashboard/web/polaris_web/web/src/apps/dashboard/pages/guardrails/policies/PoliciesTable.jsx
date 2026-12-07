import React, { useMemo, useState, useEffect, useCallback } from "react";
import {
  ActionList,
  Badge,
  Box,
  Button,
  Card,
  Checkbox,
  HorizontalStack,
  Icon,
  Popover,
  Text,
  TextField,
} from "@shopify/polaris";
import { HorizontalDotsMinor, SearchMinor } from "@shopify/polaris-icons";
import { isEndpointSecurityCategory } from "../../../../main/labelHelper";
import {
  determineCategoryFromPolicy,
  getAssetCoverageLabel,
  getBehaviourLabel,
  getBehaviourTone,
  getPolicyDetailLine,
  getUserCoverageLabel,
  gapIdsClosedByPolicy,
  isSystemPolicy,
  policyNeedsAttention,
  defaultSeverity,
} from "./policyCoverage";
import { GUARDRAIL_BEHAVIOUR, normalizeBehaviourValue } from "../utils";

function ServersIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
      <rect x="3" y="4" width="18" height="7" rx="2" />
      <rect x="3" y="13" width="18" height="7" rx="2" />
    </svg>
  );
}

function UsersIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
      <circle cx="12" cy="8" r="4" />
      <path d="M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6" />
    </svg>
  );
}

function SparkleIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" aria-hidden="true">
      <path d="M12 3l1.8 4.7L18.5 9.5l-4.7 1.8L12 16l-1.8-4.7L5.5 9.5l4.7-1.8z" />
    </svg>
  );
}

function formatTriggers(n) {
  if (n == null) return "—";
  return Number(n).toLocaleString();
}

function severityBadgeStatus(severity) {
  const s = String(severity || "").toUpperCase();
  if (s === "CRITICAL" || s === "HIGH") return "critical";
  if (s === "MEDIUM") return "attention";
  return undefined;
}

function behaviourBadgeStatus(tone) {
  if (tone === "alert") return "attention";
  if (tone === "approval") return "info";
  return undefined;
}

function Sparkline({ values = [], caution = false }) {
  if (!Array.isArray(values) || values.length === 0) return null;
  const max = Math.max(...values, 0);
  const w = 64;
  const h = 24;
  const pad = 3;
  const n = values.length;
  let points;
  if (max <= 0) {
    points = `2,20 ${w - 2},20`;
  } else {
    points = values
      .map((v, i) => {
        const x = n === 1 ? w / 2 : 2 + (i / (n - 1)) * (w - 4);
        const y = h - pad - (v / max) * (h - pad * 2);
        return `${x.toFixed(1)},${y.toFixed(1)}`;
      })
      .join(" ");
  }
  const stroke = max <= 0
    ? "var(--p-color-border)"
    : caution
      ? "var(--p-color-text-caution)"
      : "var(--p-color-border-magic)";
  return (
    <svg width={w} height={h} viewBox={`0 0 ${w} ${h}`} aria-hidden="true">
      <polyline
        points={points}
        fill="none"
        stroke={stroke}
        strokeWidth="1.8"
        strokeLinejoin="round"
        strokeLinecap="round"
      />
    </svg>
  );
}

function FilterMenu({ label, value, options, onChange }) {
  const [active, setActive] = useState(false);
  const selected = options.find((o) => o.value === value);
  const buttonLabel = value && selected ? `${label}: ${selected.label}` : label;
  const items = [
    {
      content: "All",
      active: !value,
      onAction: () => {
        onChange("");
        setActive(false);
      },
    },
    ...options.map((o) => ({
      content: o.label,
      active: value === o.value,
      onAction: () => {
        onChange(o.value);
        setActive(false);
      },
    })),
  ];
  return (
    <div className="gp-filter">
      <Popover
        active={active}
        preferredAlignment="left"
        activator={
          <Button disclosure onClick={() => setActive((v) => !v)}>
            {buttonLabel}
          </Button>
        }
        onClose={() => setActive(false)}
      >
        <ActionList items={items} />
      </Popover>
    </div>
  );
}

function RowMenu({ item, getActionsList }) {
  const [active, setActive] = useState(false);
  const sections = getActionsList?.(item) || [];
  const items = (sections[0]?.items || []).map((a) => ({
    content: a.content,
    destructive: a.destructive,
    onAction: () => {
      setActive(false);
      a.onAction?.();
    },
  }));
  if (items.length === 0) return null;
  return (
    <Popover
      active={active}
      preferredAlignment="right"
      activator={
        <Button
          plain
          icon={HorizontalDotsMinor}
          accessibilityLabel={`More actions for ${item.originalData?.name || "policy"}`}
          onClick={(e) => {
            e.stopPropagation();
            setActive((v) => !v);
          }}
        />
      }
      onClose={() => setActive(false)}
    >
      <ActionList items={items} />
    </Popover>
  );
}

function IoBadge({ on, children }) {
  if (on) return <Badge status="info">{children}</Badge>;
  return (
    <span className="gp-io-off">
      <Badge>{children}</Badge>
    </span>
  );
}

function ActionBadge({ tone, label }) {
  const status = behaviourBadgeStatus(tone);
  if (status) return <Badge status={status}>{label}</Badge>;
  return (
    <span className="gp-magic">
      <Badge>{label}</Badge>
    </span>
  );
}

export default function PoliciesTable({
  rows = [],
  allCollections = [],
  triggersByPolicy = {},
  coverage,
  loading,
  selectedIds,
  onSelectedIdsChange,
  onRowClick,
  onToggleStatus,
  getActionsList,
  canManagePolicies,
  onCreate,
  onBulkBackfill,
  onBulkDelete,
  agentFilterOptions = [],
}) {
  const [tab, setTab] = useState("all");
  const [search, setSearch] = useState("");
  const [severityFilter, setSeverityFilter] = useState("");
  const [categoryFilter, setCategoryFilter] = useState("");
  const [createdByFilter, setCreatedByFilter] = useState("");
  const [agentFilter, setAgentFilter] = useState("");

  const enriched = useMemo(() => {
    return rows.map((row) => {
      const policy = row.originalData || {};
      const isDraft = !!(row.isDraft || policy.isDraft);
      const triggerEntry = isDraft
        ? null
        : (triggersByPolicy[policy.name] ?? triggersByPolicy[policy.hexId] ?? null);
      const triggers = triggerEntry == null
        ? null
        : (typeof triggerEntry === "object" ? triggerEntry.count : triggerEntry);
      const trend = triggerEntry && typeof triggerEntry === "object" && Array.isArray(triggerEntry.trend)
        ? triggerEntry.trend
        : null;
      const needsAttention = policyNeedsAttention(policy, triggers || 0);
      const gapIds = gapIdsClosedByPolicy(policy, coverage);
      const behaviour = normalizeBehaviourValue(policy.behaviour);
      let hint = null;
      if (isDraft) {
        hint = {
          type: "gap",
          text: "Finish and create to start enforcing",
        };
      } else if (!policy.active && gapIds.length > 0) {
        hint = {
          type: "gap",
          text: `Enable to close the ${gapIds[0]} gap`,
        };
      } else if (behaviour === GUARDRAIL_BEHAVIOUR.ALERT && Number(triggers) > 0) {
        hint = {
          type: "warn",
          text: `${Number(triggers).toLocaleString()} triggers — switch to Block`,
        };
      }
      return {
        ...row,
        isDraft,
        triggers,
        trend,
        needsAttention,
        hint,
        category: determineCategoryFromPolicy(policy),
        severityKey: defaultSeverity(policy),
        assetsLabel: getAssetCoverageLabel(policy, allCollections),
        usersLabel: getUserCoverageLabel(policy),
        behaviourLabel: getBehaviourLabel(policy),
        behaviourTone: getBehaviourTone(policy),
        detailLine: getPolicyDetailLine(policy),
        isDefault: isSystemPolicy(row),
      };
    });
  }, [rows, triggersByPolicy, coverage, allCollections]);

  const counts = useMemo(() => {
    const all = enriched.length;
    const active = enriched.filter((r) => !r.isDraft && r.originalData?.active).length;
    const inactive = enriched.filter((r) => !r.isDraft && !r.originalData?.active).length;
    const attention = enriched.filter((r) => r.needsAttention).length;
    return { all, active, inactive, attention };
  }, [enriched]);

  const createdByOptions = useMemo(() => {
    const set = new Set();
    enriched.forEach((r) => {
      if (r.createdBy && r.createdBy !== "-") set.add(r.createdBy);
    });
    return [...set].sort().map((c) => ({ label: c, value: c }));
  }, [enriched]);

  const categoryOptions = useMemo(() => {
    const set = new Set(enriched.map((r) => r.category).filter(Boolean));
    return [...set].sort().map((c) => ({ label: c, value: c }));
  }, [enriched]);

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    return enriched.filter((row) => {
      const policy = row.originalData || {};
      if (tab === "active" && (row.isDraft || !policy.active)) return false;
      if (tab === "inactive" && (row.isDraft || policy.active)) return false;
      if (tab === "attention" && !row.needsAttention) return false;
      if (severityFilter && row.severityKey !== severityFilter) return false;
      if (categoryFilter && row.category !== categoryFilter) return false;
      if (createdByFilter && row.createdBy !== createdByFilter) return false;
      if (agentFilter) {
        const keys = row.agent || [];
        if (!keys.includes(agentFilter) && !keys.includes("all")) return false;
      }
      if (q) {
        const hay = `${policy.name || ""} ${row.category} ${row.detailLine} ${row.createdBy}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
  }, [enriched, tab, search, severityFilter, categoryFilter, createdByFilter, agentFilter]);

  const allVisibleSelected =
    filtered.length > 0 && filtered.every((r) => selectedIds.includes(r.id));

  const toggleAll = useCallback(() => {
    if (allVisibleSelected) {
      const visible = new Set(filtered.map((r) => r.id));
      onSelectedIdsChange(selectedIds.filter((id) => !visible.has(id)));
    } else {
      const merged = new Set([...selectedIds, ...filtered.map((r) => r.id)]);
      onSelectedIdsChange([...merged]);
    }
  }, [allVisibleSelected, filtered, selectedIds, onSelectedIdsChange]);

  const toggleOne = useCallback((id) => {
    if (selectedIds.includes(id)) {
      onSelectedIdsChange(selectedIds.filter((x) => x !== id));
    } else {
      onSelectedIdsChange([...selectedIds, id]);
    }
  }, [selectedIds, onSelectedIdsChange]);

  useEffect(() => {
    const ids = new Set(rows.map((r) => r.id));
    const next = selectedIds.filter((id) => ids.has(id));
    if (next.length !== selectedIds.length) onSelectedIdsChange(next);
  }, [rows]); // eslint-disable-line react-hooks/exhaustive-deps

  const showAgentFilter = !isEndpointSecurityCategory() && agentFilterOptions.length > 0;

  const tabs = useMemo(() => ([
    { id: "all", label: "All", count: counts.all },
    { id: "active", label: "Active", count: counts.active },
    { id: "inactive", label: "Inactive", count: counts.inactive },
    { id: "attention", label: "Needs attention", count: counts.attention, critical: true },
  ]), [counts]);

  return (
    <Card padding="0">
      <Box padding="4" borderBlockEndWidth="1" borderColor="border-subdued">
        <HorizontalStack align="space-between" blockAlign="center" wrap gap="3">
          <div className="gp-tabs" role="tablist" aria-label="Filter policies">
            {tabs.map((t) => (
              <button
                key={t.id}
                type="button"
                role="tab"
                aria-selected={tab === t.id}
                className={`gp-tab${tab === t.id ? " selected" : ""}`}
                onClick={() => setTab(t.id)}
              >
                <Text as="span" variant="bodyMd" fontWeight={tab === t.id ? "semibold" : "regular"}>
                  {t.label}
                </Text>
                <span className={`gp-tab-count${t.critical ? " critical" : ""}`}>{t.count}</span>
              </button>
            ))}
          </div>
          <HorizontalStack gap="2" wrap blockAlign="center">
            <div className="gp-toolbar-search">
              <TextField
                label="Search policies"
                labelHidden
                value={search}
                onChange={setSearch}
                placeholder="Search policies"
                autoComplete="off"
                clearButton
                onClearButtonClick={() => setSearch("")}
                prefix={<Icon source={SearchMinor} />}
              />
            </div>
            <FilterMenu
              label="Severity"
              value={severityFilter}
              options={[
                { label: "Critical", value: "CRITICAL" },
                { label: "High", value: "HIGH" },
                { label: "Medium", value: "MEDIUM" },
                { label: "Low", value: "LOW" },
              ]}
              onChange={setSeverityFilter}
            />
            <FilterMenu
              label="Category"
              value={categoryFilter}
              options={categoryOptions}
              onChange={setCategoryFilter}
            />
            <FilterMenu
              label="Created by"
              value={createdByFilter}
              options={createdByOptions}
              onChange={setCreatedByFilter}
            />
            {showAgentFilter ? (
              <FilterMenu
                label="Agent"
                value={agentFilter}
                options={agentFilterOptions.map((opt) => ({ label: opt.label, value: opt.value }))}
                onChange={setAgentFilter}
              />
            ) : null}
          </HorizontalStack>
        </HorizontalStack>
      </Box>

      {selectedIds.length > 0 ? (
        <Box padding="3" background="bg-surface-secondary" borderBlockEndWidth="1" borderColor="border-subdued">
          <HorizontalStack gap="2" blockAlign="center" wrap>
            <Text variant="bodyMd" as="span">{selectedIds.length} selected</Text>
            {onBulkBackfill ? (
              <Button size="slim" onClick={() => onBulkBackfill(selectedIds)}>
                Backfill history
              </Button>
            ) : null}
            {canManagePolicies && onBulkDelete ? (
              <Button size="slim" onClick={() => onBulkDelete(selectedIds)}>
                Delete
              </Button>
            ) : null}
            <Button size="slim" onClick={() => onSelectedIdsChange([])}>Clear</Button>
          </HorizontalStack>
        </Box>
      ) : null}

      <div className="gp-table-scroll">
        <div className="gp-table" role="table" aria-label="Guardrail policies">
          <div className="gp-table-row header" role="row">
            <span role="columnheader">
              <Checkbox
                label="Select all policies"
                labelHidden
                checked={allVisibleSelected}
                onChange={toggleAll}
              />
            </span>
            <span role="columnheader">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Policy</Text>
            </span>
            <span role="columnheader">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Coverage</Text>
            </span>
            <span role="columnheader">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Applies on</Text>
            </span>
            <span role="columnheader">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Action</Text>
            </span>
            <span role="columnheader">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Triggers · 7d</Text>
            </span>
            <span role="columnheader">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Updated</Text>
            </span>
            <span role="columnheader">
              <Text as="span" variant="bodySm" fontWeight="semibold" color="subdued">Status</Text>
            </span>
            <span role="columnheader"><span className="Polaris-VisuallyHidden">Actions</span></span>
          </div>

          {loading ? (
            <Box padding="5">
              <Text variant="bodyMd" color="subdued" alignment="center" as="p">
                Loading guardrail policies…
              </Text>
            </Box>
          ) : filtered.length === 0 ? (
            <Box padding="5">
              <Text variant="bodyMd" color="subdued" alignment="center" as="p">
                No guardrail policy found
              </Text>
            </Box>
          ) : (
            filtered.map((row) => {
              const policy = row.originalData || {};
              const displayName = policy.name?.trim() || (row.isDraft ? "Untitled draft" : "Untitled");
              return (
                <div
                  key={row.id}
                  role="row"
                  className={`gp-table-row clickable${!policy.active || row.isDraft ? " inactive-row" : ""}`}
                  onClick={() => onRowClick?.(row)}
                >
                  <span role="cell" onClick={(e) => e.stopPropagation()}>
                    <Checkbox
                      label={`Select ${displayName}`}
                      labelHidden
                      checked={selectedIds.includes(row.id)}
                      onChange={() => toggleOne(row.id)}
                    />
                  </span>
                  <div role="cell" className="gp-policy-cell">
                    <HorizontalStack gap="2" blockAlign="center" wrap>
                      <Badge status={severityBadgeStatus(row.severityKey)}>{row.severityKey}</Badge>
                      <Text variant="bodyMd" fontWeight="semibold" as="span">{displayName}</Text>
                      {row.isDraft ? (
                        <span className="gp-magic">
                          <Badge>Draft</Badge>
                        </span>
                      ) : null}
                      {row.isDefault ? <Badge size="small">Akto default</Badge> : null}
                    </HorizontalStack>
                    <Text variant="bodySm" color="subdued" as="p">
                      {row.category}
                      {row.detailLine ? ` · ${row.detailLine}` : ""}
                    </Text>
                    {row.hint ? (
                      <div className="gp-hint gp-magic">
                        <SparkleIcon />
                        <Text variant="bodySm" fontWeight="medium" as="span">
                          {row.hint.text}
                        </Text>
                      </div>
                    ) : null}
                  </div>
                  <div role="cell" className="gp-coverage-cell">
                    <HorizontalStack gap="1" blockAlign="center">
                      <ServersIcon />
                      <Text variant="bodySm" as="span">{row.assetsLabel}</Text>
                    </HorizontalStack>
                    {row.usersLabel ? (
                      <HorizontalStack gap="1" blockAlign="center">
                        <UsersIcon />
                        <Text variant="bodySm" as="span">{row.usersLabel}</Text>
                      </HorizontalStack>
                    ) : null}
                  </div>
                  <div role="cell">
                    <HorizontalStack gap="1">
                      <IoBadge on={!!policy.applyOnRequest}>Req</IoBadge>
                      <IoBadge on={!!policy.applyOnResponse}>Resp</IoBadge>
                    </HorizontalStack>
                  </div>
                  <div role="cell">
                    <ActionBadge tone={row.behaviourTone} label={row.behaviourLabel} />
                  </div>
                  <div role="cell" className="gp-triggers-cell">
                    {row.triggers == null && !row.trend ? (
                      <Text variant="bodyMd" fontWeight="semibold" as="span">—</Text>
                    ) : (
                      <>
                        <Text variant="bodyMd" fontWeight="semibold" as="span">
                          {formatTriggers(row.triggers)}
                        </Text>
                        {row.trend ? (
                          <Sparkline
                            values={row.trend}
                            caution={row.behaviourTone === "alert"}
                          />
                        ) : null}
                      </>
                    )}
                  </div>
                  <div role="cell" className="gp-updated">
                    <Text variant="bodySm" as="span">{row.updatedTs}</Text>
                    <Text variant="bodySm" color="subdued" as="span">{row.updatedBy}</Text>
                  </div>
                  <div role="cell" onClick={(e) => e.stopPropagation()}>
                    {row.isDraft ? (
                      <span className="gp-magic">
                        <Text variant="bodySm" fontWeight="semibold" as="span">Draft</Text>
                      </span>
                    ) : (
                      <button
                        type="button"
                        role="switch"
                        aria-checked={!!policy.active}
                        aria-label={`${policy.active ? "Deactivate" : "Activate"} ${displayName}`}
                        className={`gp-switch${policy.active ? " on" : ""}`}
                        disabled={!canManagePolicies}
                        onClick={() => onToggleStatus?.(row)}
                      >
                        <span className="gp-switch-knob" />
                      </button>
                    )}
                  </div>
                  <div role="cell" onClick={(e) => e.stopPropagation()}>
                    <RowMenu item={row} getActionsList={getActionsList} />
                  </div>
                </div>
              );
            })
          )}
        </div>
      </div>

      <Box padding="4" borderBlockStartWidth="1" borderColor="border-subdued">
        <HorizontalStack align="space-between" blockAlign="center" wrap>
          <Text variant="bodySm" color="subdued" as="span">
            Showing {filtered.length} of {enriched.length} polic{enriched.length === 1 ? "y" : "ies"}
          </Text>
          {canManagePolicies && onCreate ? (
            <Button plain onClick={onCreate}>
              + Create from a recommended blueprint
            </Button>
          ) : null}
        </HorizontalStack>
      </Box>
    </Card>
  );
}
