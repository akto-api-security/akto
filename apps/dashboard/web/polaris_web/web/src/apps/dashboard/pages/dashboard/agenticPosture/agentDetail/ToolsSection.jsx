import { useState } from 'react'
import { Badge, Box, Button, Card, HorizontalGrid, HorizontalStack, Icon, Text, VerticalStack, useBreakpoints } from '@shopify/polaris'
import { ToolsMajor } from '@shopify/polaris-icons'
import { toolTone } from './tones'
import TooltipText from '../../../../components/shared/TooltipText'
import './AgentDetail.css'

const COLLAPSED_ROWS = 4

function ToolRow({ tool }) {
    const tone = toolTone(tool)

    return (
        <Card padding="3">
            <HorizontalStack align="space-between" blockAlign="center" gap="2" wrap={false}>
                <Box minWidth="0">
                    <HorizontalStack align="start" gap="3" blockAlign="center" wrap={false}>
                        <Box background={tone.background} borderRadius="2" padding="2">
                            <Icon source={ToolsMajor} color={tone.icon} />
                        </Box>
                        <Box minWidth="0">
                            <VerticalStack gap="0">
                                <TooltipText text={tool.name} tooltip={tool.name} textProps={{ variant: 'bodyMd', fontWeight: 'semibold' }} />
                                {tool.detail && <Text variant="bodySm" color="subdued">{tool.detail}</Text>}
                            </VerticalStack>
                        </Box>
                    </HorizontalStack>
                </Box>
                {tool.privileged && (
                    <Box minWidth="max-content">
                        <Badge status={tone.badge} progress="complete">{tool.capabilityLabel}</Badge>
                    </Box>
                )}
            </HorizontalStack>
        </Card>
    )
}

function ToolsSection({ tools }) {
    const [expanded, setExpanded] = useState(false)
    const { mdUp, lgUp } = useBreakpoints()
    const columns = lgUp ? 3 : mdUp ? 2 : 1
    const rows = tools || []
    if (rows.length === 0) {
        return (
            <Card padding="4">
                <Text variant="bodyMd" color="subdued" alignment="center">No tools discovered for this agent.</Text>
            </Card>
        )
    }
    const sorted = [...rows.filter((t) => t.privileged), ...rows.filter((t) => !t.privileged)]
    const collapsedCount = columns * COLLAPSED_ROWS
    const visible = expanded ? sorted : sorted.slice(0, collapsedCount)
    return (
        <VerticalStack gap="3">
            <HorizontalGrid columns={columns} gap="3">
                {visible.map((tool) => <ToolRow key={`${tool.method} ${tool.url}`} tool={tool} />)}
            </HorizontalGrid>
            {sorted.length > collapsedCount && (
                <HorizontalStack align="center">
                    <Button plain onClick={() => setExpanded(!expanded)}>
                        {expanded ? 'Show fewer tools' : `Show all ${sorted.length} tools`}
                    </Button>
                </HorizontalStack>
            )}
        </VerticalStack>
    )
}

export default ToolsSection
