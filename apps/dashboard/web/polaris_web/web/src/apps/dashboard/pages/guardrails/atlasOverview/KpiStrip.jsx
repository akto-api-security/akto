import { Spinner, Text, VerticalStack } from "@shopify/polaris";
import SummaryCardInfo from "@/apps/dashboard/components/shared/SummaryCardInfo";
import func from "@/util/func";
import { formatDurationMs } from "../../observe/llm/constants";
import { EMPTY_VALUE, formatCount } from "./atlasOverviewUtils";
import { ACTIVITY_TAB, CRITICAL_SEVERITY } from "@/apps/dashboard/pages/threat_detection/utils/threatDashboardUtils";

function formatTriageDuration(seconds) {
    const days = Math.floor(seconds / 86400);
    if (days === 0) return formatDurationMs(seconds * 1000);
    const rest = seconds % 86400;
    return rest >= 60 ? `${days}d ${formatDurationMs(rest * 1000)}` : `${days}d`;
}

function kpiValue(value, sub, critical) {
    return (
        <VerticalStack gap="1">
            <Text as="p" variant="heading2xl" color={critical ? "critical" : undefined}>{value}</Text>
            {sub && <Text as="p" variant="bodySm" color="subdued">{sub}</Text>}
        </VerticalStack>
    );
}

function buildKpis(kpis, caseKpis, behaviourKpis, onOpenActivity) {
    const k = { ...kpis, ...caseKpis, ...behaviourKpis };
    const open = k.openViolations || {};
    const critical = k.criticalUnassigned || {};
    const blocked = k.blocked || {};
    const employees = k.employeesInvolved || {};
    const triage = k.medianTriage || {};
    const days = k.periodDays;
    return [
        {
            label: "Open violations",
            loading: kpis === null,
            failed: kpis?.failed,
            value: formatCount(open.count),
            sub: open.change !== undefined && open.change !== null
                ? `${open.change > 0 ? "+" : ""}${formatCount(open.change)} vs previous ${days} ${days === 1 ? "day" : "days"}`
                : "",
            onClick: () => onOpenActivity({ eventStatus: ACTIVITY_TAB.ACTIVE }),
        },
        {
            label: "Critical, unassigned",
            loading: caseKpis === null,
            failed: caseKpis?.failed,
            value: formatCount(critical.count),
            sub: critical.oldestAgeSeconds !== undefined && critical.oldestAgeSeconds !== null ? `Oldest ${func.prettifyEpochDuration(Math.max(1, critical.oldestAgeSeconds))} ago` : "",
            critical: true,
            onClick: () => onOpenActivity({ eventStatus: ACTIVITY_TAB.ACTIVE, severity: CRITICAL_SEVERITY, overviewScope: "unassigned" }),
        },
        {
            label: "Blocked",
            loading: behaviourKpis === null,
            failed: behaviourKpis?.failed,
            value: formatCount(blocked.count),
            sub: blocked.sharePct !== undefined && blocked.sharePct !== null ? `${blocked.sharePct}% of all guardrail decisions` : "",
            onClick: () => onOpenActivity({ overviewScope: "blocked" }),
        },
        {
            label: "Employees involved",
            loading: kpis === null,
            failed: kpis?.failed,
            value: formatCount(employees.count),
            sub: employees.devices === undefined || employees.devices === null
                ? ""
                : k.managedDevices >= employees.devices
                    ? `On ${formatCount(employees.devices)} of ${formatCount(k.managedDevices)} ${k.managedDevices === 1 ? "device" : "devices"}`
                    : `On ${formatCount(employees.devices)} ${employees.devices === 1 ? "device" : "devices"}`,
        },
        {
            label: "Median time to triage",
            loading: caseKpis === null,
            failed: caseKpis?.failed,
            value: triage.seconds !== undefined && triage.seconds !== null ? formatTriageDuration(triage.seconds) : EMPTY_VALUE,
            sub: triage.targetHours ? `Target is ${formatTriageDuration(triage.targetHours * 3600)}` : "",
        },
    ].map((item) => ({
        title: item.label,
        isComp: true,
        data: item.loading
            ? <Spinner accessibilityLabel={`Loading ${item.label}`} size="small" />
            : item.failed
                ? <Text as="p" color="critical">Could not load</Text>
                : kpiValue(item.value, item.sub, item.critical),
        onClick: item.onClick,
    }));
}

export default function KpiStrip({ kpis, caseKpis, behaviourKpis, onOpenActivity }) {
    return <SummaryCardInfo summaryItems={buildKpis(kpis, caseKpis, behaviourKpis, onOpenActivity)} />;
}
