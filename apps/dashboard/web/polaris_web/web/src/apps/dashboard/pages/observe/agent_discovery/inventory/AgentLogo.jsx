import { Box } from '@shopify/polaris'
import PersistStore from '../../../../../main/PersistStore'
import { CollectionIcon } from '../../../../components/shared/CollectionIcon'

// The agent's logo. Its id is its collection's id; the collection (loaded by the dashboard, maybe after the
// table) has the host name and tags the logo is picked from, as on the Collections page. The stored copy
// keeps the tags as envType (the backend's getter for tagsList).
function AgentLogo({ id, name }) {
    const collection = PersistStore((state) => (state.allCollections || []).find((c) => c.id === id))
    return (
        <Box>
            <CollectionIcon hostName={collection?.hostName} displayName={collection?.displayName || name} tagsList={collection?.tagsList || collection?.envType || []} />
        </Box>
    )
}

export default AgentLogo
