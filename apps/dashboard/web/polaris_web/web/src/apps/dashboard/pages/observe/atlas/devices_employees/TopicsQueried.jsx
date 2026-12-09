import { Fragment, useMemo, useState } from "react";
import { Box, Button, DataTable, HorizontalStack, Link, Text, VerticalStack } from "@shopify/polaris";
import func from "@/util/func";
import DonutChart from "../../../../components/shared/DonutChart";
import TopicsGuardrailList, { makeTopicUrl, useTopicGuardrailActions } from "../../../guardrails/components/TopicsGuardrailList";
import { formatNumber } from "./peopleConstants";
import { chartData, percentLabel, topicRows } from "./topicBreakdown";

const CHART_SIZE = 220;
const TABLE_ROWS = 5;
const SUB_TOPICS_SHOWN = 3;

function TopicCell({ row, username }) {
    const label = func.toSentenceCase(row.name);
    const shown = row.subTopics.slice(0, SUB_TOPICS_SHOWN);
    const hidden = row.subTopics.length - shown.length;
    return (
        <VerticalStack gap="05">
            <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                <Box className="agentic-dot" style={{ "--dot-color": row.color }} />
                {username
                    ? <Link monochrome removeUnderline url={makeTopicUrl(username, row.name)} target="_blank">{label}</Link>
                    : <Text as="span" variant="bodyMd">{label}</Text>}
            </HorizontalStack>
            {shown.length > 0 && (
                <Text variant="bodySm" color="subdued" as="span">
                    {shown.map((sub, i) => (
                        <Fragment key={sub.name}>
                            {username
                                ? <Link removeUnderline monochrome url={makeTopicUrl(username, row.name, sub.name)} target="_blank">{func.toSentenceCase(sub.name)}</Link>
                                : func.toSentenceCase(sub.name)}
                            {i < shown.length - 1 ? ", " : ""}
                        </Fragment>
                    ))}
                    {hidden > 0 ? ` +${hidden} more` : ""}
                </Text>
            )}
        </VerticalStack>
    );
}

function GuardrailCell({ topic, existingPolicyName, create, view }) {
    return existingPolicyName
        ? <Link onClick={() => view(existingPolicyName)}>View guardrail</Link>
        : <Link onClick={() => create(topic)}>Create guardrail</Link>;
}

// One person's topics as a donut beside a table of the same numbers, so the share each topic takes is
// readable at a glance and the exact counts are one column over. `topicHierarchy` is
// topic -> (sub-topic -> query count). Without counted queries there is nothing to chart, so the plain
// topic list is shown instead rather than an empty chart.
export default function TopicsQueried({ topicHierarchy, username }) {
    const { rows, total } = useMemo(() => topicRows(topicHierarchy), [topicHierarchy]);
    const { existingByTopic, create, view } = useTopicGuardrailActions(topicHierarchy);
    const [showAll, setShowAll] = useState(false);

    if (rows.length === 0) return <TopicsGuardrailList topicHierarchy={topicHierarchy} username={username} />;

    const visible = showAll ? rows : rows.slice(0, TABLE_ROWS);
    const tableRows = visible.map((row) => [
        <TopicCell key={row.name} row={row} username={username} />,
        formatNumber(row.count),
        percentLabel(row.share),
        <GuardrailCell key={`${row.name}:g`} topic={row.name} existingPolicyName={existingByTopic[row.name]} create={create} view={view} />,
    ]);

    return (
        <HorizontalStack gap="5" blockAlign="center" wrap={false}>
            <Box width={`${CHART_SIZE}px`} minWidth={`${CHART_SIZE}px`}>
                <DonutChart data={chartData(rows, func.toSentenceCase)} title={formatNumber(total)} subtitle="Topics queried" size={CHART_SIZE} pieInnerSize="60%" centered />
            </Box>
            <Box className="agentic-name-fill">
                <VerticalStack gap="1" inlineAlign="start">
                    <DataTable
                        columnContentTypes={["text", "numeric", "numeric", "text"]}
                        headings={["Topic", "Queries", "Share", "Guardrail"]}
                        rows={tableRows}
                        verticalAlign="middle"
                        increasedTableDensity
                    />
                    {rows.length > TABLE_ROWS && (
                        <Button plain onClick={() => setShowAll((v) => !v)}>
                            {showAll ? "Show fewer topics" : `Show all ${rows.length} topics`}
                        </Button>
                    )}
                </VerticalStack>
            </Box>
        </HorizontalStack>
    );
}
