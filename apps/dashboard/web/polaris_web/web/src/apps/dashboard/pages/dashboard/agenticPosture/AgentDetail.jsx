import { useCallback, useEffect, useState } from 'react'
import { useLocation, useParams, useSearchParams } from 'react-router-dom'
import { Banner, Box, Text, VerticalStack } from '@shopify/polaris'
import PageWithMultipleCards from '../../../components/layouts/PageWithMultipleCards'
import SpinnerCentered from '../../../components/progress/SpinnerCentered'
import postureDataSource from './postureDataSource'
import { ALL_ASSETS_URL, INVENTORY_PATH } from '../../observe/agent_discovery/inventory/inventoryUtils'
import AgentHeaderCard from './agentDetail/AgentHeaderCard'
import ToolsSection from './agentDetail/ToolsSection'
import RedTeamSection from './agentDetail/RedTeamSection'
import DataSection from './agentDetail/DataSection'
import ProtectionSection from './agentDetail/ProtectionSection'
import ScoreBreakdownSection from './agentDetail/ScoreBreakdownSection'
import RemediationSection from './agentDetail/RemediationSection'
import GuardrailActivitySection from './agentDetail/GuardrailActivitySection'
import AgentDiscoverGraph from '../../observe/api_collections/AgentDiscoverGraph'
import ApiEndpoints from '../../observe/api_collections/ApiEndpoints'
import AgentDiscoverGraphWithDummyData from '../../observe/api_collections/AgentDiscoveryGraphWithDummyData'
import { dummyCollections } from '../../observe/api_collections/AgentDiscoveryDummyData'

// StepNav, OwnerSection, IdentitySection and DangerousPathCallout are intentionally not rendered.
// The sections have no data source in the Argus context; the step nav is hidden for now. All are
// kept in the codebase.

function Section({ id, title, children }) {
    return (
        <Box id={id} paddingBlockStart="2">
            <VerticalStack gap="4">
                <Text variant="headingMd">{title}</Text>
                {children}
            </VerticalStack>
        </Box>
    )
}

function AgentDetail() {
    const { collectionId } = useParams()
    const location = useLocation()
    const [searchParams] = useSearchParams()
    const finding = searchParams.get('finding')
    const [detail, setDetail] = useState(null)
    const [loading, setLoading] = useState(true)
    const [backUrl] = useState(() => location.state?.backUrl)
    const [slots, setSlots] = useState({})
    const setSlot = (key, node) => setSlots((prev) => (prev[key] === node ? prev : { ...prev, [key]: node }))
    const actionsSlotRef = useCallback((node) => setSlot('actions', node), [])
    const tagsSlotRef = useCallback((node) => setSlot('tags', node), [])
    const descriptionSlotRef = useCallback((node) => setSlot('description', node), [])

    useEffect(() => {
        let cancelled = false
        async function load() {
            setLoading(true)
            try {
                const resp = await postureDataSource.fetchAgentDetail(collectionId, finding)
                if (!cancelled) setDetail(resp)
            } catch (error) {
                console.error('Error fetching agent detail:', error)
                if (!cancelled) setDetail(null)
            } finally {
                if (!cancelled) setLoading(false)
            }
        }
        load()
        return () => { cancelled = true }
    }, [collectionId, finding])

    if (loading) {
        return (
            <Box padding="8">
                <SpinnerCentered />
            </Box>
        )
    }

    if (!detail) {
        return (
            <Box padding="8">
                <Text variant="bodyMd" color="subdued" alignment="center">
                    This agent isn't available.
                </Text>
            </Box>
        )
    }

    const pageBody = (
        <VerticalStack gap="6">
            {detail.openedFromFinding && (
                <Banner status="critical">
                    Opened from finding: <Text as="span" fontWeight="semibold">{detail.openedFromFinding.title}</Text>
                </Banner>
            )}

            <Box id="agent">
                <AgentHeaderCard
                    collectionId={collectionId}
                    header={detail.header}
                    redTeam={detail.redTeam}
                    guardrailActivity={detail.guardrailActivity}
                    tools={detail.tools}
                    actionsSlotRef={actionsSlotRef}
                    tagsSlotRef={tagsSlotRef}
                    descriptionSlotRef={descriptionSlotRef}
                />
            </Box>

            {dummyCollections.has(collectionId)
                ? <AgentDiscoverGraphWithDummyData apiCollectionId={collectionId} />
                : <AgentDiscoverGraph apiCollectionId={collectionId} maxHeight={500} />}

            <Section id="scoreBreakdown" title="Score breakdown">
                <VerticalStack gap="4">
                    <ScoreBreakdownSection rows={detail.scoreBreakdown} totalScore={detail.header?.riskScore} />
                    <RemediationSection rows={detail.remediation} />
                </VerticalStack>
            </Section>

            <Section id="tools" title="Tools & Capabilities">
                <ToolsSection tools={detail.tools} />
            </Section>
            <Section id="data" title="Data">
                <DataSection data={detail.data} />
            </Section>

            <Section id="protection" title="Protection">
                <ProtectionSection protection={detail.protection} />
            </Section>
            <RedTeamSection redTeam={detail.redTeam} />

            <Section id="guardrailActivity" title="Guardrail & malicious activity">
                <GuardrailActivitySection activity={detail.guardrailActivity} />
            </Section>

            <Section id="endpoints" title="Endpoints">
                <ApiEndpoints embedded apiCollectionId={collectionId} headerSlots={slots} />
            </Section>
        </VerticalStack>
    )

    return (
        <PageWithMultipleCards
            title={<Text variant="headingLg">{detail.header?.name}</Text>}
            backUrl={backUrl || (location.pathname.startsWith(`${INVENTORY_PATH}/`) ? ALL_ASSETS_URL : '/dashboard/agentic-posture')}
            components={[<Box key="body">{pageBody}</Box>]}
        />
    )
}

export default AgentDetail
