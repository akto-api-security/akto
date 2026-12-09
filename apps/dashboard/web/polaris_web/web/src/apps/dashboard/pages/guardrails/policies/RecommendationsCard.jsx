import React, { useMemo } from "react";
import { useNavigate } from "react-router-dom";
import {
  Badge,
  Box,
  Button,
  HorizontalStack,
  Text,
  VerticalStack,
} from "@shopify/polaris";
import { buildCtaHref } from "@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers";
import { SparkleIcon } from "../components/icons/GuardrailIcons";
import { severityBadgeStatus, severityLabel } from "./policyBadges";
import PolicySurfaceCard from "./PolicySurfaceCard";

function relativeRefresh(ts) {
  if (!ts) return null;
  const mins = Math.max(0, Math.round((Date.now() / 1000 - ts) / 60));
  if (mins < 1) return "just now";
  if (mins < 60) return `${mins} min ago`;
  const hours = Math.round(mins / 60);
  if (hours < 24) return `${hours}h ago`;
  return `${Math.round(hours / 24)}d ago`;
}

function RecommendationsHeader({ subtitle, badge }) {
  return (
    <HorizontalStack align="space-between" blockAlign="start" wrap>
      <HorizontalStack gap="2" blockAlign="start">
        <span className="gp-recs-icon"><SparkleIcon size={18} double /></span>
        <VerticalStack gap="1">
          <Text variant="headingMd" as="h2">Atlas recommendations</Text>
          <Text variant="bodyMd" color="subdued" as="p">{subtitle}</Text>
        </VerticalStack>
      </HorizontalStack>
      {badge}
    </HorizontalStack>
  );
}

export default function RecommendationsCard({
  insights = [],
  refreshedAt,
  loading,
  granted,
  unavailable = false,
  onPreview,
}) {
  const navigate = useNavigate();
  const openInsights = useMemo(
    () => (insights || []).filter((i) => !i.disabled && String(i.status || "").toUpperCase() !== "RESOLVED"),
    [insights]
  );

  const refreshLabel = relativeRefresh(refreshedAt);

  if (!granted) {
    return (
      <PolicySurfaceCard
        header={
          <RecommendationsHeader subtitle="Available with Atlas Insights" />
        }
      >
        <Text variant="bodyMd" color="subdued" alignment="center" as="p">
          Insights are not enabled for this account.
        </Text>
      </PolicySurfaceCard>
    );
  }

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
        <VerticalStack gap="3">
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
                <HorizontalStack gap="3" blockAlign="start" wrap={false}>
                  <Badge status={severityBadgeStatus(insight.severity)}>
                    {severityLabel(insight.severity)}
                  </Badge>
                  <Box minWidth="0" width="100%">
                    <VerticalStack gap="1">
                      <Text variant="bodyMd" fontWeight="semibold" as="p">{insight.title}</Text>
                      {body ? (
                        <Text variant="bodySm" color="subdued" as="p">{body}</Text>
                      ) : null}
                      {(tags.length > 0 || metricTag) ? (
                        <HorizontalStack gap="1" wrap>
                          {tags.map((t) => (
                            <Badge key={t} size="small">{t}</Badge>
                          ))}
                          {metricTag ? <Badge size="small" status="info">{metricTag}</Badge> : null}
                        </HorizontalStack>
                      ) : null}
                    </VerticalStack>
                  </Box>
                  <VerticalStack gap="1">
                    {primaryCta?.label && href ? (
                      <Button size="slim" primary onClick={() => navigate(href)}>
                        {primaryCta.label}
                      </Button>
                    ) : primaryCta?.label ? (
                      <Button
                        size="slim"
                        primary
                        onClick={() => onPreview?.(insight.insightId)}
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
                </HorizontalStack>
              </Box>
            );
          })}
        </VerticalStack>
      )}
    </PolicySurfaceCard>
  );
}
