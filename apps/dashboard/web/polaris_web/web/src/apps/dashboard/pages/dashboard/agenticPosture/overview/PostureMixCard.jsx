import { Box, Card, HorizontalStack, Link, Text, VerticalStack } from '@shopify/polaris'
import DonutChart from '../../../../components/shared/DonutChart'
import Dot from '../../../observe/agent_discovery/inventory/Dot'
import { POSTURE_COLORS, percent } from '../../../observe/agent_discovery/inventory/inventoryUtils'

const DONUT_SIZE = 150

// A row of the legend: opens the agents in that group.
function PostureRow({ group, total, onOpen }) {
    return (
        <Box className="cursor-pointer" onClick={onOpen}>
            <HorizontalStack gap="3" blockAlign="center" wrap={false}>
                <Dot color={POSTURE_COLORS[group.key]} size={12} square />
                <Box width="100%"><Text as="span">{group.label}</Text></Box>
                <Text as="span" fontWeight="semibold">{group.count}</Text>
                <Box minWidth="40px"><Text as="p" color="subdued" alignment="end">{percent(group.count, total)}%</Text></Box>
            </HorizontalStack>
        </Box>
    )
}

// Every agent in one of three groups: at risk (score 50 or more, the High-Risk Agents count), needs attention (another warning sign), or healthy.
// The donut, the legend and the numbers in the sentence each open the agents behind them.
function PostureMixCard({ counts, posture, onOpen }) {
    const [atRisk, attention] = posture
    const byLabel = Object.fromEntries(posture.map((group) => [group.label, group.key]))
    const donut = Object.fromEntries(posture.map((group) => [group.label, { text: group.count, color: POSTURE_COLORS[group.key] }]))
    return (
        <Card padding="4">
            <VerticalStack gap="4">
                <Text variant="headingMd" as="h2">Agents by posture</Text>
                {counts.total === 0 ? (
                    <Text variant="bodyMd" color="subdued">No agents found yet.</Text>
                ) : (
                    <VerticalStack gap="4">
                        <HorizontalStack align="center">
                            <Box minWidth={`${DONUT_SIZE + 20}px`}>
                                <DonutChart
                                    data={donut}
                                    size={DONUT_SIZE}
                                    pieInnerSize="72%"
                                    title={String(counts.total)}
                                    subtitle="agents"
                                    centered
                                    titleFontSize={28}
                                    titleFontWeight="700"
                                    sliceBorderWidth={0}
                                    onSegmentClick={(label) => onOpen({ flag: byLabel[label] })}
                                />
                            </Box>
                        </HorizontalStack>
                        <Text variant="bodyMd" as="p">
                            <Link monochrome onClick={() => onOpen({ flag: atRisk.key })}>{atRisk.count}</Link>
                            {` ${atRisk.count === 1 ? 'agent is' : 'agents are'} at risk and `}
                            <Link monochrome onClick={() => onOpen({ flag: attention.key })}>{attention.count}</Link>
                            {` ${attention.count === 1 ? 'needs' : 'need'} attention.`}
                        </Text>
                        <VerticalStack gap="2">
                            {posture.map((group) => <PostureRow key={group.key} group={group} total={counts.total} onOpen={() => onOpen({ flag: group.key })} />)}
                        </VerticalStack>
                    </VerticalStack>
                )}
            </VerticalStack>
        </Card>
    )
}

export default PostureMixCard
