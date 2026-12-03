import { Box, Button, Card, HorizontalStack, Text, VerticalStack } from '@shopify/polaris'
import Dot from './Dot'
import { ago, breakAtDots } from './inventoryUtils'

function RecentlyDiscovered({ recent, generatedAt, colors, onOpen, onFilter }) {
    return (
        <Card padding="4">
            <VerticalStack gap="3">
                <HorizontalStack align="space-between" blockAlign="center">
                    <Text variant="headingMd" as="h2">Recently discovered</Text>
                    <Button plain onClick={() => onFilter({ flag: 'new' })}>View all</Button>
                </HorizontalStack>
                {recent.map((asset) => (
                    <HorizontalStack key={asset.id} gap="3" blockAlign="start" wrap={false}>
                        <Box paddingBlockStart="1"><Dot color={colors[asset.platform]} size={10} /></Box>
                        {/* minWidth 0 lets a long host name wrap inside the card instead of pushing the policy label out. */}
                        <Box width="100%" minWidth="0">
                            <VerticalStack gap="0">
                                <Box><Button plain monochrome removeUnderline textAlign="left" onClick={() => onOpen(asset.id)}><Text as="span" fontWeight="semibold" breakWord>{breakAtDots(asset.name)}</Text></Button></Box>
                                <Text variant="bodySm" color="subdued">{`${ago(asset.createdTs, generatedAt)} · ${asset.platform} · ${asset.type}`}</Text>
                            </VerticalStack>
                        </Box>
                        <Box minWidth="100px">
                            {asset.policies > 0
                                ? <Text as="p" variant="bodySm" color="success" alignment="end">Policy attached</Text>
                                : <Text as="p" variant="bodySm" color="critical" alignment="end">No policy</Text>}
                        </Box>
                    </HorizontalStack>
                ))}
            </VerticalStack>
        </Card>
    )
}

export default RecentlyDiscovered
