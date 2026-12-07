import { Badge, Box, Button, HorizontalGrid, HorizontalStack, Text, VerticalStack } from '@shopify/polaris'
import SegmentBar from '../../../../components/shared/SegmentBar'
import { plural } from '../../../observe/agent_discovery/inventory/inventoryUtils'

const CARD_ACCENT = { critical: 'border-critical', caution: 'border-caution' }

// Agents with several risk factors at once; the count and the button both open exactly those agents.
function RiskyCombinationsSection({ combos, colors, onFilter, emptyText = 'No agent has several risk factors at once.' }) {
    if (!combos || combos.length === 0) {
        return (
            <Box background="bg" borderRadius="2" shadow="md" padding="4">
                <Text variant="bodyMd" color="subdued" alignment="center">{emptyText}</Text>
            </Box>
        )
    }
    return (
        <HorizontalGrid columns={{ xs: 1, sm: 2, lg: 4 }} gap="4">
            {combos.map((combo) => {
                const open = () => onFilter({ flag: combo.id, flagLabel: combo.parts.join(' + ') })
                return (
                    <Box key={combo.id} background="bg" borderRadius="2" shadow="md" borderBlockStartWidth="3" borderColor={CARD_ACCENT[combo.tone] || CARD_ACCENT.caution} padding="4">
                        <VerticalStack gap="3">
                            <Box className="cursor-pointer" onClick={open}>
                                <HorizontalStack gap="2" blockAlign="end">
                                    <Text variant="heading2xl" as="p">{combo.count}</Text>
                                    <Text variant="bodyMd" color="subdued">{combo.count === 1 ? 'agent' : 'agents'}</Text>
                                </HorizontalStack>
                            </Box>
                            <HorizontalStack gap="1">
                                {combo.parts.map((part) => <Badge key={part}>{part}</Badge>)}
                            </HorizontalStack>
                            <Text variant="bodyMd" color="subdued">{combo.why}</Text>
                            <VerticalStack gap="1">
                                <SegmentBar height="6px" segments={combo.platforms.map((p) => ({ label: p.name, count: p.count, color: colors[p.name] }))} />
                                <Text variant="bodySm" color="subdued">{combo.platforms.map((p) => `${p.name} ${p.count}`).join(' · ')}</Text>
                            </VerticalStack>
                            <Box>
                                <Button onClick={open}>{`Review ${plural(combo.count, 'agent')}`}</Button>
                            </Box>
                        </VerticalStack>
                    </Box>
                )
            })}
        </HorizontalGrid>
    )
}

export default RiskyCombinationsSection
