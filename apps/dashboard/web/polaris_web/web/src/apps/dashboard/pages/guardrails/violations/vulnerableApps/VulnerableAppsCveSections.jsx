import { useMemo, useState } from "react";
import { Box, HorizontalStack, Text, VerticalStack } from "@shopify/polaris";
import GithubSimpleTable from "@/apps/dashboard/components/tables/GithubSimpleTable";
import { AppCveSummary, AppCvesModal, CveSeverityBadge, CveTable } from "./InstalledAppVulnerabilityComponent";
import { appOverallSeverity, severityRank, sortCves } from "./cveUtils";

const PAGE_SIZE = 20;

const headers = [
    { title: "App Name", text: "App Name", value: "name" },
    { title: "Version", text: "Version", value: "version" },
    { title: "Vulnerabilities", text: "Vulnerabilities", value: "vulnComp" },
    { title: "Status", text: "Status", value: "statusComp" },
];

const resourceName = { singular: "app", plural: "apps" };

// The one app an alert is about: its overall status next to its name, and its CVEs in the table.
function AppAlertBody({ app }) {
    const cves = useMemo(() => sortCves(app.cves), [app.cves]);
    const total = Math.max(app.cveCount || 0, cves.length);
    return (
        <Box padding="4">
            <VerticalStack gap="3">
                <HorizontalStack gap="2" blockAlign="center">
                    <Text as="h3" variant="headingSm">{`${app.name} ${app.version}`}</Text>
                    <CveSeverityBadge severity={appOverallSeverity(app)} />
                </HorizontalStack>
                <CveTable key={`${app.name}#${app.version}#${cves.length}`} cves={cves} tableKey={`${app.name}#${app.version}`} />
                {total > cves.length && (
                    <Text as="p" variant="bodySm" color="subdued">{`Showing the ${cves.length} most severe of ${total} CVEs.`}</Text>
                )}
            </VerticalStack>
        </Box>
    );
}

// The apps of an alert raised before alerts were per app, like the Apps tab of the device: each with its CVE count by severity and its overall status, the full list one click away.
function AppsTableBody({ apps }) {
    const [selected, setSelected] = useState(null);
    const tableKey = apps.map(app => `${app.name}#${app.version}`).join("|");

    const rows = useMemo(() => apps.map(app => {
        const cves = sortCves(app.cves);
        const total = Math.max(app.cveCount || 0, cves.length);
        const overall = appOverallSeverity(app);
        return {
            id: `${app.name}#${app.version}`,
            name: app.name,
            version: app.version,
            rank: severityRank(overall),
            vulnComp: <AppCveSummary cves={cves} total={total} severityCounts={app.severityCounts} onShowAll={() => setSelected({ name: app.name, version: app.version, cves, total })} />,
            statusComp: <CveSeverityBadge severity={overall} />,
        };
    }).sort((a, b) => (b.rank - a.rank) || String(a.name).localeCompare(String(b.name))), [apps]);

    return (
        <Box padding="4">
            <GithubSimpleTable
                key={tableKey}
                data={rows}
                pageLimit={PAGE_SIZE}
                hidePageSizeSelector
                resourceName={resourceName}
                headers={headers}
                headings={headers}
                hideQueryField
                filterStateUrl="vulnerable-apps-event"
                skipUrlFilters
                selectable={false}
                useNewRow={true}
                condensedHeight={true}
                showFooter={false}
                loading={false}
            />
            <AppCvesModal app={selected} onClose={() => setSelected(null)} />
        </Box>
    );
}

// An alert is about one app; an older alert about a whole device lists its apps.
function VulnerableAppsCveSections({ apps }) {
    return apps.length === 1 ? <AppAlertBody app={apps[0]} /> : <AppsTableBody apps={apps} />;
}

export default VulnerableAppsCveSections;
