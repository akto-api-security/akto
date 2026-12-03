import { Box, Button, Card, HorizontalStack, Text, VerticalStack } from '@shopify/polaris'
import func from '@/util/func'
import { revokeIdentity } from '../../../observe/agent_discovery/inventory/inventoryApi'
import { lastUsedText } from '../../../observe/agent_discovery/inventory/inventoryUtils'

// Identities unused for 30 days that still hold access; Revoke disables the identity after a confirm.
function QuietIdentitiesCard({ quiet, generatedAt, onIdentities, onRevoked }) {
    const revoke = (identity) => func.showConfirmationModal(`Revoke ${identity.name}? It will lose its access.`, 'Revoke', async () => {
        try {
            if (!await revokeIdentity(identity.id)) throw new Error('not revoked')
            func.setToast(true, false, 'Identity revoked')
            onRevoked()
        } catch (error) {
            func.setToast(true, true, 'Failed to revoke the identity')
        }
    })
    return (
        <Card padding="4">
            <VerticalStack gap="3">
                <HorizontalStack align="space-between" blockAlign="center">
                    <Text variant="headingMd" as="h2">Gone quiet, still has access</Text>
                    {quiet.total > 0 && <Button plain onClick={onIdentities}>{`View all ${quiet.total}`}</Button>}
                </HorizontalStack>
                {quiet.items.length === 0 && <Text variant="bodyMd" color="subdued">No identities have gone quiet in the last 30 days.</Text>}
                {quiet.items.map((identity) => (
                    <HorizontalStack key={identity.id} gap="3" blockAlign="center" wrap={false}>
                        {/* minWidth 0 lets a long identity name truncate instead of pushing Revoke out of the card. */}
                        <Box width="100%" minWidth="0">
                            <VerticalStack gap="0">
                                <Text as="span" fontWeight="semibold" truncate>{identity.name}</Text>
                                <Text variant="bodySm" color="subdued" truncate>{`Last used ${lastUsedText(identity.lastUsedTs, generatedAt)} · ${identity.agentName || identity.accessLevel}`}</Text>
                            </VerticalStack>
                        </Box>
                        <Box minWidth="64px"><Button size="slim" outline destructive onClick={() => revoke(identity)}>Revoke</Button></Box>
                    </HorizontalStack>
                ))}
            </VerticalStack>
        </Card>
    )
}

export default QuietIdentitiesCard
