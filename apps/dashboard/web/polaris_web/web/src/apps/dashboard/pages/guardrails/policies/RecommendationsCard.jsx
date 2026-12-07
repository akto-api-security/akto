import React, { useMemo } from "react";
import { useNavigate } from "react-router-dom";
import {
  Badge,
  Box,
  Button,
  Card,
  HorizontalStack,
  Text,
  VerticalStack,
} from "@shopify/polaris";
import { buildCtaHref } from "@/apps/dashboard/pages/observe/agentic/insights/insightsHelpers";

function severityLabel(severity) {
  const s = String(severity || "").toUpperCase();
  if (s === "CRITICAL") return "Crit";
  if (s === "HIGH") return "High";
  if (s === "MEDIUM") return "Med";
  if (s === "LOW") return "Low";
  return s || "—";
}

function severityBadgeStatus(severity) {
  const s = String(severity || "").toUpperCase();
  if (s === "CRITICAL" || s === "HIGH") return "critical";
  if (s === "MEDIUM") return "attention";
  if (s === "LOW") return "info";
  return undefined;
}

function relativeRefresh(ts) {
  if (!ts) return null;
  const mins = Math.max(0, Math.round((Date.now() / 1000 - ts) / 60));
  if (mins < 1) return "just now";
  if (mins < 60) return `${mins} min ago`;
  const hours = Math.round(mins / 60);
  if (hours < 24) return `${hours}h ago`;
  return `${Math.round(hours / 24)}d ago`;
}

function InsightSparkle() {
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" aria-hidden="true">
      <path d="M12 3l1.8 4.7L18.5 9.5l-4.7 1.8L12 16l-1.8-4.7L5.5 9.5l4.7-1.8z" />
      <path d="M19 15l.8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8z" />
    </svg>
  );
}

export default function RecommendationsCard({
  insights = [],
  refreshedAt,
  loading,
  granted,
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
      <Card padding="0">
        <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
          <VerticalStack gap="4">
            <HorizontalStack gap="2" blockAlign="start">
              <span className="gp-recs-icon"><InsightSparkle /></span>
              <VerticalStack gap="1">
                <Text variant="headingMd" as="h2">Atlas recommendations</Text>
                <Text variant="bodyMd" color="subdued" as="p">Available with Atlas Insights</Text>
              </VerticalStack>
            </HorizontalStack>
            <Text variant="bodyMd" color="subdued" alignment="center" as="p">
              Insights are not enabled for this account.
            </Text>
          </VerticalStack>
        </Box>
      </Card>
    );
  }

  return (
    <Card padding="0">
      <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
        <VerticalStack gap="4">
          <HorizontalStack align="space-between" blockAlign="start" wrap>
            <HorizontalStack gap="2" blockAlign="start">
              <span className="gp-recs-icon"><InsightSparkle /></span>
              <VerticalStack gap="1">
                <Text variant="headingMd" as="h2">Atlas recommendations</Text>
                <Text variant="bodyMd" color="subdued" as="p">
                  Ranked by risk reduction
                  {refreshLabel ? ` · refreshed ${refreshLabel}` : ""}
                </Text>
              </VerticalStack>
            </HorizontalStack>
            {openInsights.length > 0 ? (
              <Badge status="critical">{openInsights.length} open</Badge>
            ) : null}
          </HorizontalStack>

          {loading ? (
            <Text variant="bodyMd" color="subdued" alignment="center" as="p">
              Loading recommendations…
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
        </VerticalStack>
      </Box>
    </Card>
  );
}
