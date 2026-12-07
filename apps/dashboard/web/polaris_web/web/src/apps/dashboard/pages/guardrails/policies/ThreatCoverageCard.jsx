import React, { useMemo } from "react";
import {
  Box,
  Card,
  HorizontalStack,
  Text,
  VerticalStack,
} from "@shopify/polaris";

const STATUS_LABEL = {
  covered: "Covered",
  partial: "Partial",
  gap: "Gap",
};

const CIRCUMFERENCE = 2 * Math.PI * 54;

export default function ThreatCoverageCard({ coverage }) {
  const { covered = 0, partial = 0, gap = 0, score = 0, headline = "", tiles = [] } = coverage || {};

  const totalTiles = tiles.length || 10;
  const arcs = useMemo(() => {
    const coveredLen = (covered / totalTiles) * CIRCUMFERENCE;
    const partialLen = (partial / totalTiles) * CIRCUMFERENCE;
    return {
      coveredDash: `${coveredLen} ${CIRCUMFERENCE}`,
      partialDash: `${partialLen} ${CIRCUMFERENCE}`,
      partialOffset: -coveredLen,
    };
  }, [covered, partial, totalTiles]);

  return (
    <Card padding="0">
      <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
        <VerticalStack gap="4">
          <VerticalStack gap="1">
            <Text variant="headingMd" as="h2">Threat coverage</Text>
            <Text variant="bodyMd" color="subdued" as="p">
              Active policies mapped to the OWASP Top 10 for Agentic Applications
            </Text>
          </VerticalStack>

          <HorizontalStack gap="6" wrap blockAlign="center">
            <div className="gp-score-ring">
              <svg width="132" height="132" viewBox="0 0 132 132" role="img" aria-label={`Coverage score ${score} out of 100`}>
                <circle cx="66" cy="66" r="54" fill="none" stroke="var(--p-color-border)" strokeWidth="12" />
                <circle
                  cx="66"
                  cy="66"
                  r="54"
                  fill="none"
                  stroke="var(--p-color-bg-magic-strong)"
                  strokeWidth="12"
                  strokeLinecap="round"
                  strokeDasharray={arcs.coveredDash}
                  transform="rotate(-90 66 66)"
                />
                <circle
                  cx="66"
                  cy="66"
                  r="54"
                  fill="none"
                  stroke="var(--p-color-border-magic)"
                  strokeWidth="12"
                  strokeDasharray={arcs.partialDash}
                  strokeDashoffset={arcs.partialOffset}
                  transform="rotate(-90 66 66)"
                />
              </svg>
              <div className="gp-score-center">
                <Text variant="headingXl" as="span">{score}</Text>
                <Text variant="bodySm" color="subdued" as="span">/ 100</Text>
              </div>
            </div>

            <VerticalStack gap="2">
              <Text variant="headingSm" as="p">{headline}</Text>
              <Text variant="bodyMd" color="subdued" as="p">
                {covered} fully covered, {partial} partially, {gap} with no active policy.
              </Text>
              <HorizontalStack gap="4" wrap>
                <span className="gp-legend-item">
                  <span className="gp-legend-swatch covered" />
                  <Text variant="bodySm" color="subdued" as="span">Covered</Text>
                </span>
                <span className="gp-legend-item">
                  <span className="gp-legend-swatch partial" />
                  <Text variant="bodySm" color="subdued" as="span">Partial</Text>
                </span>
                <span className="gp-legend-item">
                  <span className="gp-legend-swatch gap" />
                  <Text variant="bodySm" color="subdued" as="span">Gap</Text>
                </span>
              </HorizontalStack>
            </VerticalStack>
          </HorizontalStack>

          <div className="gp-asi-grid">
            {tiles.map((tile) => (
              <div
                key={tile.id}
                title={tile.name}
                className={`gp-asi-tile ${tile.status}`}
              >
                <div className="gp-asi-top">
                  <Text variant="bodySm" fontWeight="semibold" as="span">{tile.id}</Text>
                  <span className={`gp-asi-dot ${tile.status}`} />
                </div>
                <Text variant="bodySm" as="span">{tile.name}</Text>
                <Text variant="bodySm" fontWeight="semibold" as="span">
                  {STATUS_LABEL[tile.status] || tile.status}
                </Text>
              </div>
            ))}
          </div>
        </VerticalStack>
      </Box>
    </Card>
  );
}
