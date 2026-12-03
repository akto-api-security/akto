import { HorizontalGrid } from '@shopify/polaris'
import { CustomersMajor, DiamondAlertMajor, FlagMajor, KeyMajor, NoteMajor, RiskMajor, SecureMajor, ViewMajor } from '@shopify/polaris-icons'
import { ComingSoonOverlay, KpiTile } from '../../agenticPostureShared'
import { ALL_ASSETS_URL } from '../../../observe/agent_discovery/inventory/inventoryUtils'

const ICONS = {
    assets: CustomersMajor,
    highRiskAgents: RiskMajor,
    guardrailViolations: DiamondAlertMajor,
    privilegedTools: KeyMajor,
    sensitiveData: NoteMajor,
    protectionCoverage: SecureMajor,
    shadowAi: ViewMajor,
    unreviewedMcp: FlagMajor,
}

// Illustrative values shown blurred for tiles whose data source doesn't exist yet (none at the moment).
const COMING_SOON_KPIS = {}

const KPI_DRILL_ID = {
    protectionCoverage: 'protectionCoverage',
    highRiskAgents: 'highRiskAgents',
    privilegedTools: 'privilegedTools',
    sensitiveData: 'sensitiveData',
    guardrailViolations: 'guardrailViolations',
}

// Assets has no drill of its own — the inventory page already lists every asset, so the tile
// navigates there rather than duplicating it in a flyout.
const KPI_ROUTE = {
    assets: ALL_ASSETS_URL,
}

// extraKpis are the governance tiles (Shadow AI, unreviewed MCP servers) from the discovery numbers; each carries the assets filter it opens.
function KpiGrid({ kpis, extraKpis, onOpenLink, onOpenDrill, onOpenRoute, onOpenAssets }) {
    return (
        <HorizontalGrid columns={{ xs: 1, sm: 2, md: 3, lg: 4 }} gap="3">
            {(kpis || []).map((kpi) => {
                const sample = COMING_SOON_KPIS[kpi.id]
                if (sample) {
                    return (
                        <ComingSoonOverlay key={kpi.id} panelId={kpi.id}>
                            <KpiTile kpi={{ ...kpi, ...sample }} icon={ICONS[kpi.id]} />
                        </ComingSoonOverlay>
                    )
                }
                const drillId = KPI_DRILL_ID[kpi.id]
                const route = KPI_ROUTE[kpi.id]
                const onOpen = drillId ? () => onOpenDrill(drillId)
                    : route ? () => onOpenRoute(route)
                    : undefined
                return (
                    <KpiTile
                        key={kpi.id}
                        kpi={kpi}
                        icon={ICONS[kpi.id]}
                        onOpenLink={onOpenLink}
                        onOpen={onOpen}
                        forceClickable={!!onOpen}
                    />
                )
            })}
            {(extraKpis || []).map((kpi) => (
                <KpiTile key={kpi.id} kpi={kpi} icon={ICONS[kpi.id]} onOpen={() => onOpenAssets(kpi.filter)} forceClickable />
            ))}
        </HorizontalGrid>
    )
}

export default KpiGrid
