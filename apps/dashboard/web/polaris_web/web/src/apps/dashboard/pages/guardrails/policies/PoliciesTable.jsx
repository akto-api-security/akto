import React, { useMemo, useState, useEffect, useCallback } from "react";
import { Popover, ActionList } from "@shopify/polaris";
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

const TABS = [
  { id: "all", label: "All" },
  { id: "active", label: "Active" },
  { id: "inactive", label: "Inactive" },
  { id: "attention", label: "Needs attention" },
];

function SearchIcon() {
  return (
    <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
      <circle cx="11" cy="11" r="7" />
      <path d="m20 20-3.5-3.5" />
    </svg>
  );
}

function ServersIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="#77738A" strokeWidth="2" aria-hidden="true">
      <rect x="3" y="4" width="18" height="7" rx="2" />
      <rect x="3" y="13" width="18" height="7" rx="2" />
    </svg>
  );
}

function UsersIcon() {
  return (
    <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="#77738A" strokeWidth="2" aria-hidden="true">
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

function MoreIcon() {
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
      <circle cx="5" cy="12" r="1.8" />
      <circle cx="12" cy="12" r="1.8" />
      <circle cx="19" cy="12" r="1.8" />
    </svg>
  );
}

function formatTriggers(n) {
  if (n == null) return "—";
  return Number(n).toLocaleString();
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
        <button
          type="button"
          className="gp-menu-btn"
          aria-label={`More actions for ${item.originalData?.name || "policy"}`}
          onClick={(e) => {
            e.stopPropagation();
            setActive((v) => !v);
          }}
        >
          <MoreIcon />
        </button>
      }
      onClose={() => setActive(false)}
    >
      <ActionList items={items} />
    </Popover>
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
      const triggers = isDraft
        ? null
        : (triggersByPolicy[policy.name] ?? triggersByPolicy[policy.hexId] ?? null);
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
    return [...set].sort();
  }, [enriched]);

  const categoryOptions = useMemo(() => {
    const set = new Set(enriched.map((r) => r.category).filter(Boolean));
    return [...set].sort();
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
    // Keep selection only for rows that still exist
    const ids = new Set(rows.map((r) => r.id));
    const next = selectedIds.filter((id) => ids.has(id));
    if (next.length !== selectedIds.length) onSelectedIdsChange(next);
  }, [rows]); // eslint-disable-line react-hooks/exhaustive-deps

  const showAgentFilter = !isEndpointSecurityCategory() && agentFilterOptions.length > 0;

  return (
    <section aria-label="Policies" className="gp-table-panel">
      <div className="gp-table-toolbar">
        <div className="gp-tabs" role="tablist" aria-label="Filter policies">
          {TABS.map((t) => {
            const count =
              t.id === "all" ? counts.all
                : t.id === "active" ? counts.active
                  : t.id === "inactive" ? counts.inactive
                    : counts.attention;
            return (
              <button
                key={t.id}
                type="button"
                role="tab"
                aria-selected={tab === t.id}
                className={`gp-tab${tab === t.id ? " active" : ""}`}
                onClick={() => setTab(t.id)}
              >
                {t.label}
                <span className={`gp-tab-count${t.id === "attention" ? " attention" : ""}`}>
                  {count}
                </span>
              </button>
            );
          })}
        </div>

        <div className="gp-toolbar-right">
          <label className="gp-search">
            <SearchIcon />
            <span className="Polaris-VisuallyHidden">Search policies</span>
            <input
              type="search"
              placeholder="Search policies"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
            />
          </label>
          <select
            className="gp-filter-select"
            value={severityFilter}
            onChange={(e) => setSeverityFilter(e.target.value)}
            aria-label="Severity"
          >
            <option value="">Severity</option>
            <option value="CRITICAL">Critical</option>
            <option value="HIGH">High</option>
            <option value="MEDIUM">Medium</option>
            <option value="LOW">Low</option>
          </select>
          <select
            className="gp-filter-select"
            value={categoryFilter}
            onChange={(e) => setCategoryFilter(e.target.value)}
            aria-label="Category"
          >
            <option value="">Category</option>
            {categoryOptions.map((c) => (
              <option key={c} value={c}>{c}</option>
            ))}
          </select>
          <select
            className="gp-filter-select"
            value={createdByFilter}
            onChange={(e) => setCreatedByFilter(e.target.value)}
            aria-label="Created by"
          >
            <option value="">Created by</option>
            {createdByOptions.map((c) => (
              <option key={c} value={c}>{c}</option>
            ))}
          </select>
          {showAgentFilter ? (
            <select
              className="gp-filter-select"
              value={agentFilter}
              onChange={(e) => setAgentFilter(e.target.value)}
              aria-label="Agent"
            >
              <option value="">Agent</option>
              {agentFilterOptions.map((opt) => (
                <option key={opt.value} value={opt.value}>{opt.label}</option>
              ))}
            </select>
          ) : null}
        </div>
      </div>

      {selectedIds.length > 0 ? (
        <div className="gp-bulk-bar">
          <span>{selectedIds.length} selected</span>
          {onBulkBackfill ? (
            <button type="button" onClick={() => onBulkBackfill(selectedIds)}>
              Backfill history
            </button>
          ) : null}
          {canManagePolicies && onBulkDelete ? (
            <button type="button" onClick={() => onBulkDelete(selectedIds)}>
              Delete
            </button>
          ) : null}
          <button type="button" onClick={() => onSelectedIdsChange([])}>Clear</button>
        </div>
      ) : null}

      <div className="gp-table-scroll">
        <div className="gp-table" role="table" aria-label="Guardrail policies">
          <div className="gp-table-row header" role="row">
            <span role="columnheader">
              <input
                type="checkbox"
                aria-label="Select all policies"
                checked={allVisibleSelected}
                onChange={toggleAll}
                style={{ width: 16, height: 16, margin: 0 }}
              />
            </span>
            <span role="columnheader">Policy</span>
            <span role="columnheader">Coverage</span>
            <span role="columnheader">Applies on</span>
            <span role="columnheader">Action</span>
            <span role="columnheader">Triggers · 7d</span>
            <span role="columnheader">Updated</span>
            <span role="columnheader">Status</span>
            <span role="columnheader"><span className="Polaris-VisuallyHidden">Actions</span></span>
          </div>

          {loading ? (
            <div className="gp-empty">Loading guardrail policies…</div>
          ) : filtered.length === 0 ? (
            <div className="gp-empty">No guardrail policy found</div>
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
                    <input
                      type="checkbox"
                      aria-label={`Select ${displayName}`}
                      checked={selectedIds.includes(row.id)}
                      onChange={() => toggleOne(row.id)}
                      style={{ width: 16, height: 16, margin: 0 }}
                    />
                  </span>
                  <div role="cell" className="gp-policy-cell">
                    <div className="gp-policy-top">
                      <span className={`gp-sev-pill ${row.severityKey.toLowerCase()}`}>
                        {row.severityKey}
                      </span>
                      <span className="gp-policy-name">{displayName}</span>
                      {row.isDraft ? <span className="gp-draft-chip">Draft</span> : null}
                      {row.isDefault ? <span className="gp-default-chip">Akto default</span> : null}
                    </div>
                    <div className="gp-policy-cat">
                      {row.category}
                      {row.detailLine ? ` · ${row.detailLine}` : ""}
                    </div>
                    {row.hint ? (
                      <div className={`gp-inline-hint${row.hint.type === "warn" ? " warn" : ""}`}>
                        <SparkleIcon />
                        {row.hint.text}
                      </div>
                    ) : null}
                  </div>
                  <div role="cell" className="gp-coverage-cell">
                    <span className="gp-coverage-line">
                      <ServersIcon />
                      {row.assetsLabel}
                    </span>
                    {row.usersLabel ? (
                      <span className="gp-coverage-line">
                        <UsersIcon />
                        {row.usersLabel}
                      </span>
                    ) : null}
                  </div>
                  <div role="cell" className="gp-applies">
                    <span className={`gp-apply-chip${policy.applyOnRequest ? "" : " off"}`}>Req</span>
                    <span className={`gp-apply-chip${policy.applyOnResponse ? "" : " off"}`}>Resp</span>
                  </div>
                  <div role="cell">
                    <span className={`gp-action-pill ${row.behaviourTone}`}>{row.behaviourLabel}</span>
                  </div>
                  <div role="cell">
                    <span className="gp-triggers">{formatTriggers(row.triggers)}</span>
                  </div>
                  <div role="cell" className="gp-updated">
                    <span>{row.updatedTs}</span>
                    <span className="gp-updated-by">{row.updatedBy}</span>
                  </div>
                  <div role="cell" onClick={(e) => e.stopPropagation()}>
                    {row.isDraft ? (
                      <span className="gp-draft-status">Draft</span>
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

      <div className="gp-table-footer">
        <span>
          Showing {filtered.length} of {enriched.length} polic{enriched.length === 1 ? "y" : "ies"}
        </span>
        {canManagePolicies && onCreate ? (
          <button type="button" className="gp-footer-link" onClick={onCreate}>
            + Create from a recommended blueprint
          </button>
        ) : null}
      </div>
    </section>
  );
}
