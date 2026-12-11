import React from "react";
import { Box, Card, Text, VerticalStack } from "@shopify/polaris";

export default function PolicySurfaceCard({
  title,
  subtitle,
  children,
  gap = "4",
  paddingBlockEnd = "4",
  header,
}) {
  return (
    <Card padding="0">
      <Box
        paddingInlineStart="5"
        paddingInlineEnd="5"
        paddingBlockStart="4"
        paddingBlockEnd={paddingBlockEnd}
      >
        <VerticalStack gap={gap}>
          {header || (title ? (
            <VerticalStack gap="1">
              <Text variant="headingMd" as="h2">{title}</Text>
              {subtitle ? (
                <Text variant="bodyMd" color="subdued" as="p">{subtitle}</Text>
              ) : null}
            </VerticalStack>
          ) : null)}
          {children}
        </VerticalStack>
      </Box>
    </Card>
  );
}
