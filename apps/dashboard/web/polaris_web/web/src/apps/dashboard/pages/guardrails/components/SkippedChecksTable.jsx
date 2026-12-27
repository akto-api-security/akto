import { useCallback, useEffect, useRef, useState } from "react";
import { Banner, Box, Button, Card, DataTable, HorizontalStack, Spinner, Text, VerticalStack } from "@shopify/polaris";
import func from "@/util/func";
import transform from "@/apps/dashboard/pages/observe/transform";
import threatDetectionApi from "@/apps/dashboard/pages/threat_detection/api";

export const skippedChecksEnabled = () => func.checkForFeatureSaas("GUARDRAIL_SKIPPED_CHECKS");

export const SKIPPED_CHECKS_TAB = { id: "skipped_checks", content: "Skipped checks" };

const PAGE_SIZE = 50;
// Every guardrails service reports each minute, so this long without a report means it stopped.
const STALE_AFTER_SECONDS = 15 * 60;

const REASONS = {
    scanner_error: "Scanner failed",
    scanner_overloaded: "Scanner overloaded",
    capacity_limit: "Capacity limit reached",
    deadline: "Ran out of time",
    model_error: "AI model call failed",
    invalid_model_response: "AI model returned an invalid response",
    other: "Other",
};

const Message = ({ children }) => (
    <Box padding="8">
        <VerticalStack gap="3" inlineAlign="center">{children}</VerticalStack>
    </Box>
);

// A failed or missing count is never shown as zero: each of those has its own message.
function SkippedChecksTable({ startTimestamp, endTimestamp }) {
    const [data, setData] = useState(null);
    const [failed, setFailed] = useState(false);
    const [loadingMore, setLoadingMore] = useState(false);
    // Answers for an earlier date range are dropped.
    const generation = useRef(0);

    const load = useCallback(() => {
        const current = ++generation.current;
        setData(null);
        setFailed(false);
        setLoadingMore(false);
        threatDetectionApi.fetchGuardrailSkippedChecks(startTimestamp, endTimestamp, 0, PAGE_SIZE)
            .then((resp) => { if (current === generation.current) setData(resp); })
            .catch(() => { if (current === generation.current) setFailed(true); });
    }, [startTimestamp, endTimestamp]);

    useEffect(() => { load(); }, [load]);

    const loadMore = () => {
        const current = generation.current;
        setLoadingMore(true);
        threatDetectionApi.fetchGuardrailSkippedChecks(startTimestamp, endTimestamp, data.rows.length, PAGE_SIZE)
            .then((resp) => {
                if (current !== generation.current) return;
                setData((prev) => ({ ...prev, rows: [...prev.rows, ...(resp.rows || [])] }));
                setLoadingMore(false);
            })
            .catch(() => {
                if (current !== generation.current) return;
                setLoadingMore(false);
                func.setToast(true, true, "Could not load more skipped checks");
            });
    };

    const body = () => {
        if (failed) {
            return (
                <Message>
                    <Text>Skipped checks are unavailable right now.</Text>
                    <Button onClick={load}>Retry</Button>
                </Message>
            );
        }
        if (!data) {
            return <Message><Spinner size="small" accessibilityLabel="Loading skipped checks" /></Message>;
        }
        if (data.restricted) {
            return (
                <Message>
                    <Text>Unavailable for users limited to specific collections, because skipped checks are not counted per agent.</Text>
                </Message>
            );
        }
        if (!data.lastReportedAt) {
            return (
                <Message>
                    <Text>No guardrails service has reported yet, so skipped checks are unknown. Skip reporting may be turned off.</Text>
                </Message>
            );
        }

        const rows = data.rows || [];
        const stale = data.lastReportedAt < Math.min(endTimestamp, Date.now() / 1000) - STALE_AFTER_SECONDS;
        return (
            <VerticalStack gap="4">
                {stale && (
                    <Banner status="warning">
                        {`No report since ${func.prettifyEpoch(data.lastReportedAt)}. Checks skipped after that are not counted.`}
                    </Banner>
                )}
                {rows.length === 0 ? (
                    <Message><Text>No skipped checks were reported in this period.</Text></Message>
                ) : (
                    <VerticalStack gap="2">
                        <HorizontalStack gap="2" blockAlign="baseline">
                            <Text variant="headingMd">{transform.formatNumberWithCommas(data.totalChecks)}</Text>
                            <Text color="subdued">checks could not run. Counted by the hour; single requests are not listed.</Text>
                        </HorizontalStack>
                        <DataTable
                            columnContentTypes={["text", "text", "text", "numeric", "text"]}
                            headings={["Policy", "Rule", "Reason", "Checks skipped", "Latest hour"]}
                            rows={rows.map((row) => [
                                row.policy || "-",
                                row.rule || "-",
                                REASONS[row.reason] || REASONS.other,
                                transform.formatNumberWithCommas(row.count),
                                func.prettifyEpoch(row.lastHour),
                            ])}
                        />
                        {rows.length < data.totalRows && (
                            <HorizontalStack align="center">
                                <Button plain loading={loadingMore} onClick={loadMore}>
                                    {`Show more (${data.totalRows - rows.length} more)`}
                                </Button>
                            </HorizontalStack>
                        )}
                    </VerticalStack>
                )}
            </VerticalStack>
        );
    };

    return <Card>{body()}</Card>;
}

export default SkippedChecksTable;
