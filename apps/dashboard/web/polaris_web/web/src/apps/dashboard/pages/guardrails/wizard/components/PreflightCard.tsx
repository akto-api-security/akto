import { Box, Card, HorizontalStack, Text, VerticalStack } from '@shopify/polaris';

interface Check {
  id: string;
  status: 'ok' | 'warn';
  title: string;
  detail: string;
}

interface PreflightCardProps {
  checks: Check[];
}

export default function PreflightCard({ checks }: PreflightCardProps) {
  if (!checks.length) return null;

  return (
    <Card padding="0">
      <Box paddingInlineStart="5" paddingInlineEnd="5" paddingBlockStart="4" paddingBlockEnd="4">
        <VerticalStack gap="3">
          <Text as="h2" variant="headingSm">Pre-flight checks</Text>
          {checks.map((check) => (
            <HorizontalStack key={check.id} gap="2" blockAlign="start" wrap={false}>
              <span className={`gw-preflight-mark ${check.status === 'ok' ? 'is-ok' : 'is-warn'}`}>
                {check.status === 'ok' ? '✓' : '!'}
              </span>
              <VerticalStack gap="0">
                <Text as="span" variant="bodyMd" fontWeight="semibold">{check.title}</Text>
                <Text as="span" variant="bodySm" color="subdued">{check.detail}</Text>
              </VerticalStack>
            </HorizontalStack>
          ))}
        </VerticalStack>
      </Box>
    </Card>
  );
}
