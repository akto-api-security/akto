import React from "react";
import { Link } from "react-router-dom";
import {
  HorizontalGrid,
  HorizontalStack,
  ProgressBar,
  Text,
  VerticalStack,
} from "@shopify/polaris";
import { formatCount } from "../atlasOverview/atlasOverviewUtils";
import PolicySurfaceCard from "./PolicySurfaceCard";

export default function PolicyKpiCards({
  activeCount,
  totalCount,
  blocked7d,
  alerted7d,
  topPolicy,
  unprotected,
  metricsAvailable,
  collectionsAvailable = false,
}) {
  const pct = totalCount > 0 ? Math.round((activeCount / totalCount) * 100) : 0;
  const unprotectedCount = unprotected?.count ?? 0;
  const unprotectedLabel = unprotected?.label || "agents";

  return (
    <HorizontalGrid columns={{ xs: 1, sm: 3 }} gap="4">
      <PolicySurfaceCard gap="2" paddingBlockEnd="3" header={<Text variant="headingSm" as="h3">Active policies</Text>}>
        <HorizontalStack gap="2" blockAlign="baseline" wrap={false}>
          <Text variant="heading2xl" as="p">{activeCount}</Text>
          <Text variant="bodySm" color="subdued" as="span">of {totalCount}</Text>
        </HorizontalStack>
        <ProgressBar progress={pct} size="small" />
      </PolicySurfaceCard>

      <PolicySurfaceCard gap="2" paddingBlockEnd="3" header={<Text variant="headingSm" as="h3">Blocked · 7d</Text>}>
        <HorizontalStack gap="2" blockAlign="baseline" wrap={false}>
          <Text variant="heading2xl" as="p">
            {metricsAvailable ? formatCount(blocked7d) : "—"}
          </Text>
          {metricsAvailable && alerted7d > 0 ? (
            <Text variant="bodySm" color="subdued" as="span">+ {formatCount(alerted7d)} alerted</Text>
          ) : null}
        </HorizontalStack>
        <Text variant="bodySm" color="subdued">
          {metricsAvailable && topPolicy?.name
            ? `Top: ${topPolicy.name} (${formatCount(topPolicy.count)})`
            : metricsAvailable
              ? "No policy violations in this window"
              : "Metrics unavailable"}
        </Text>
      </PolicySurfaceCard>

      <PolicySurfaceCard gap="2" paddingBlockEnd="3" header={<Text variant="headingSm" as="h3">Unprotected assets</Text>}>
        <Text
          variant="heading2xl"
          as="p"
          color={collectionsAvailable && unprotectedCount > 0 ? "critical" : undefined}
        >
          {collectionsAvailable ? `${unprotectedCount} ${unprotectedLabel}` : "—"}
        </Text>
        <Text variant="bodySm" color="subdued">
          {!collectionsAvailable ? (
            "Agent inventory unavailable"
          ) : unprotectedCount > 0 ? (
            <>
              No active policy targets them yet ·{" "}
              <Link to="/dashboard/observe/agentic-assets">View</Link>
            </>
          ) : (
            "All discovered agents are in scope of an active policy"
          )}
        </Text>
      </PolicySurfaceCard>
    </HorizontalGrid>
  );
}
