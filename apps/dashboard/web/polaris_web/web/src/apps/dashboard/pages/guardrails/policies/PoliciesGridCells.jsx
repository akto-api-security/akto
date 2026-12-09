import React, { useState } from "react";
import { ActionList, Badge, Box, Button, HorizontalStack, Popover, Text, VerticalStack } from "@shopify/polaris";
import { HorizontalDotsMinor } from "@shopify/polaris-icons";
import { withPermissions } from "@/util/permissions";
import { formatCount } from "../atlasOverview/atlasOverviewUtils";
import { ServersIcon, UsersIcon, SparkleIcon } from "../components/icons/GuardrailIcons";
import GuardrailSwitch from "../components/GuardrailSwitch";
import GuardrailTag from "../components/GuardrailTag";
import { severityBadgeStatus, behaviourBadgeStatus } from "./policyBadges";

// Cell renderers for the policies grid. Every column's valueGetter returns the whole enriched
// row (a fresh object whenever the table re-enriches), so AG Grid re-renders these cells when
// anything about the policy changes, not just the cell's own display value. Callbacks come from
// `context.get()` (see PoliciesTable) so the column defs can stay module-level constants.

export const displayNameOf = (row) => {
  const policy = row.originalData || {};
  return policy.name?.trim() || (row.isDraft ? "Untitled draft" : "Untitled");
};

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

export function PolicyCell({ data: row }) {
  if (!row) return null;
  return (
    <Box minWidth="0" width="100%">
      <VerticalStack gap="1" inlineAlign="start">
        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
          <Badge status={severityBadgeStatus(row.severityKey)}>{row.severityKey}</Badge>
          <Text variant="bodyMd" fontWeight="semibold" as="span" truncate>{displayNameOf(row)}</Text>
          {row.isDraft ? <GuardrailTag tone="magic" fontWeight="semibold">Draft</GuardrailTag> : null}
          {row.isDefault ? <GuardrailTag>Akto default</GuardrailTag> : null}
        </HorizontalStack>
        <Text variant="bodySm" color="subdued" as="span" truncate>
          {row.category}
          {row.detailLine ? ` · ${row.detailLine}` : ""}
        </Text>
        {row.hint ? (
          <div className="gp-hint gp-magic">
            <SparkleIcon />
            <Text variant="bodySm" fontWeight="medium" as="span">{row.hint.text}</Text>
          </div>
        ) : null}
      </VerticalStack>
    </Box>
  );
}

export function CoverageCell({ data: row }) {
  if (!row) return null;
  return (
    <VerticalStack gap="1">
      <HorizontalStack gap="1" blockAlign="center" wrap={false}>
        <ServersIcon />
        <Text variant="bodySm" as="span">{row.assetsLabel}</Text>
      </HorizontalStack>
      {row.usersLabel ? (
        <HorizontalStack gap="1" blockAlign="center" wrap={false}>
          <UsersIcon />
          <Text variant="bodySm" as="span">{row.usersLabel}</Text>
        </HorizontalStack>
      ) : null}
    </VerticalStack>
  );
}

export function AppliesOnCell({ data: row }) {
  if (!row) return null;
  const policy = row.originalData || {};
  return (
    <HorizontalStack gap="1" wrap={false}>
      <GuardrailTag tone="info" off={!policy.applyOnRequest}>Req</GuardrailTag>
      <GuardrailTag tone="info" off={!policy.applyOnResponse}>Resp</GuardrailTag>
    </HorizontalStack>
  );
}

export function ActionCell({ data: row }) {
  if (!row) return null;
  const status = behaviourBadgeStatus(row.behaviourTone);
  if (status) return <Badge status={status}>{row.behaviourLabel}</Badge>;
  return (
    <span className="gp-magic">
      <Badge>{row.behaviourLabel}</Badge>
    </span>
  );
}

export function TriggersCell({ data: row }) {
  if (!row) return null;
  if (row.triggers == null && !row.trend) {
    return <Text variant="bodyMd" fontWeight="semibold" as="span">—</Text>;
  }
  return (
    <HorizontalStack gap="3" blockAlign="center" wrap={false}>
      <Text variant="bodyMd" fontWeight="semibold" as="span">{formatCount(row.triggers)}</Text>
      {row.trend ? <Sparkline values={row.trend} caution={row.behaviourTone === "alert"} /> : null}
    </HorizontalStack>
  );
}

export function UpdatedCell({ data: row }) {
  if (!row) return null;
  return (
    <VerticalStack gap="05">
      <Text variant="bodySm" as="span">{row.updatedTs}</Text>
      <Text variant="bodySm" color="subdued" as="span" truncate>{row.updatedBy}</Text>
    </VerticalStack>
  );
}

export function StatusCell({ data: row, context }) {
  if (!row) return null;
  if (row.isDraft) return <GuardrailTag tone="magic" fontWeight="semibold">Draft</GuardrailTag>;
  const { onToggleStatus, canManagePolicies } = context.get();
  const active = !!row.originalData?.active;
  return (
    <GuardrailSwitch
      checked={active}
      disabled={!canManagePolicies}
      ariaLabel={`${active ? "Deactivate" : "Activate"} ${displayNameOf(row)}`}
      onChange={() => onToggleStatus?.(row)}
      tone="success"
      size="sm"
    />
  );
}

export function RowActionsCell({ data: row, context }) {
  const [open, setOpen] = useState(false);
  if (!row) return null;
  // Same Popover + ActionList the other tables use (see GithubRow); withPermissions disables
  // actions whose `requires` the role can't call.
  const sections = withPermissions(context.get().getActionsList?.(row) || []);
  if (sections.every((section) => !(section.items || []).length)) return null;
  return (
    <Popover
      active={open}
      preferredAlignment="right"
      autofocusTarget="first-node"
      onClose={() => setOpen(false)}
      activator={(
        <Button
          plain
          icon={HorizontalDotsMinor}
          accessibilityLabel={`More actions for ${displayNameOf(row)}`}
          onClick={() => setOpen((v) => !v)}
        />
      )}
    >
      <ActionList actionRole="menuitem" sections={sections} onActionAnyItem={() => setOpen(false)} />
    </Popover>
  );
}

export function NoRowsOverlay() {
  return <Text variant="bodyMd" color="subdued" alignment="center" as="p">No guardrail policy found</Text>;
}
