import React, { useMemo } from "react";
import { useNavigate } from "react-router-dom";
import {
  Badge,
  Box,
  Button,
  HorizontalGrid,
  HorizontalStack,
  Text,
  VerticalStack,
} from "@shopify/polaris";
import { buildCtaHref } from "@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers";
import { SparkleIcon } from "../components/icons/GuardrailIcons";
import GuardrailTag from "../components/GuardrailTag";
import { severityTagTone, severityLabel } from "./policyBadges";
import PolicySurfaceCard from "./PolicySurfaceCard";

const SEVERITY_COLUMNS = "56px minmax(0, 1fr) auto";

function relativeRefresh(ts) {
  if (!ts) return null;
  const mins = Math.max(0, Math.round((Date.now() / 1000 - ts) / 60));
  if (mins < 1) return "just now";
  if (mins < 60) return `${mins} min ago`;
  const hours = Math.round(mins / 60);
  if (hours < 24) return `${hours}h ago`;
  return `${Math.round(hours / 24)}d ago`;
}

// HorizontalGrid, not HorizontalStack: settings.css forces `align-items: center !important` on every
// .Polaris-HorizontalStack app-wide, so blockAlign="start" never takes effect there.
function RecommendationsHeader({ subtitle, badge }) {
  return (
    <HorizontalGrid columns="minmax(0, 1fr) auto" gap="3" alignItems="start">
      <HorizontalGrid columns="auto minmax(0, 1fr)" gap="2" alignItems="start">
        <span className="gp-recs-icon"><SparkleIcon size={18} double /></span>
        <VerticalStack gap="1">
          <Text variant="headingMd" as="h2">Atlas recommendations</Text>
          <Text variant="bodyMd" color="subdued" as="p">{subtitle}</Text>
        </VerticalStack>
      </HorizontalGrid>
      {badge}
    </HorizontalGrid>
  );
}

export default function RecommendationsCard({
  insights = [],
  refreshedAt,
  loading,
  unavailable = false,
  onPreview,
}) {
  const navigate = useNavigate();
  const openInsights = useMemo(
    () => (insights || []).filter((i) => !i.disabled && String(i.status || "").toUpperCase() !== "RESOLVED"),
    [insights]
  );

  const refreshLabel = relativeRefresh(refreshedAt);

  return (
    <PolicySurfaceCard
      header={
        <RecommendationsHeader
          subtitle={`Ranked by risk reduction${refreshLabel ? ` · refreshed ${refreshLabel}` : ""}`}
          badge={
            openInsights.length > 0 ? (
              <Badge status="critical">{openInsights.length} open</Badge>
            ) : null
          }
        />
      }
    >
      {loading ? (
        <Text variant="bodyMd" color="subdued" alignment="center" as="p">
          Loading recommendations…
        </Text>
      ) : unavailable ? (
        <Text variant="bodyMd" color="subdued" alignment="center" as="p">
          Recommendations are temporarily unavailable.
        </Text>
      ) : openInsights.length === 0 ? (
        <Text variant="bodyMd" color="subdued" alignment="center" as="p">
          No open recommendations right now.
        </Text>
      ) : (
        <VerticalStack gap="3" inlineAlign="stretch">
          {openInsights.slice(0, 6).map((insight) => {
            const primaryCta = (insight.ctas || []).find((c) => c.primary) || (insight.ctas || [])[0];
            const href = buildCtaHref(primaryCta);
            const body = insight.headline || (insight.metrics && insight.metrics[0]?.formatted) || "";
            const tags = [];
            if (insight.category) tags.push(insight.category.replace(/_/g, " "));
            (insight.tags || []).slice(0, 2).forEach((t) => tags.push(t));
            const metricTag = insight.metrics?.[0]?.label;
            return (
              <Box
                key={insight.insightId}
                padding="3"
                borderColor="border"
                borderWidth="1"
                borderRadius="2"
                background="bg-surface"
              >
                <HorizontalGrid columns={SEVERITY_COLUMNS} gap="3" alignItems="start">
                  {/* Fixed-width cell keeps titles aligned across rows; the tag itself hugs its text. */}
                  <HorizontalStack>
                    <GuardrailTag tone={severityTagTone(insight.severity)} fontWeight="semibold">
                      {severityLabel(insight.severity)}
                    </GuardrailTag>
                  </HorizontalStack>
                  <VerticalStack gap="1" inlineAlign="start">
                    <Text variant="bodyMd" fontWeight="semibold" as="p">{insight.title}</Text>
                    {body ? (
                      <Text variant="bodySm" color="subdued" as="p">{body}</Text>
                    ) : null}
                    {(tags.length > 0 || metricTag) ? (
                      <HorizontalStack gap="1" wrap>
                        {tags.map((t) => (
                          <GuardrailTag key={t}>{t}</GuardrailTag>
                        ))}
                        {metricTag ? <GuardrailTag tone="magic" fontWeight="semibold">{metricTag}</GuardrailTag> : null}
                      </HorizontalStack>
                    ) : null}
                  </VerticalStack>
                  <VerticalStack gap="1" inlineAlign="end">
                    {primaryCta?.label ? (
                      <Button
                        size="slim"
                        primary
                        onClick={() => (href ? navigate(href) : onPreview?.(insight.insightId))}
                      >
                        {primaryCta.label}
                      </Button>
                    ) : null}
                    <Button
                      plain
                      size="slim"
                      onClick={() => onPreview?.(insight.insightId)}
                    >
                      Preview impact
                    </Button>
                  </VerticalStack>
                </HorizontalGrid>
              </Box>
            );
          })}
        </VerticalStack>
      )}
    </PolicySurfaceCard>
  );
}
