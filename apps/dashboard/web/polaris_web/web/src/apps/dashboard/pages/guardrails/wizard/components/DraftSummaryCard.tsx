import { Box, Card, HorizontalStack, Text, VerticalStack } from '@shopify/polaris';

interface SummaryRow {
  label: string;
  value: string;
}

interface DraftSummaryCardProps {
  rows: SummaryRow[];
}

export default function DraftSummaryCard({ rows }: DraftSummaryCardProps) {
  if (!rows.length) return null;

  return (
    <Card padding="0">
      <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
        <VerticalStack gap="3">
          <Text as="h2" variant="headingSm">Summary</Text>
          <VerticalStack gap="2">
            {rows.map((row) => (
              <HorizontalStack key={row.label} align="space-between" blockAlign="start" wrap>
                <Text as="span" variant="bodySm" color="subdued">{row.label}</Text>
                <Text as="span" variant="bodyMd">{row.value}</Text>
              </HorizontalStack>
            ))}
          </VerticalStack>
        </VerticalStack>
      </Box>
    </Card>
  );
}
