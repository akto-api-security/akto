import { Box, Button, Card, HorizontalStack, Text, VerticalStack, Spinner, EmptyState, Divider } from "@shopify/polaris";
import { ChevronLeftMinor, ChevronRightMinor } from "@shopify/polaris-icons";
import React, { useState, useEffect } from 'react';
import TraceSpanGraph from "./TraceSpanGraph";
import api from "../api";
import { getDashboardCategory, mapLabel } from '@/apps/main/labelHelper'

function ApiTraces(props) {
    const { apiCollectionId } = props;

    const [traces, setTraces] = useState([]);
    const [selectedTraceIndex, setSelectedTraceIndex] = useState(0);
    const [spans, setSpans] = useState([]);
    const [loading, setLoading] = useState(false);
    const [spansLoading, setSpansLoading] = useState(false);

    // Fetch traces on component mount
    const fetchTraces = async () => {
        setLoading(true);
        try {
            const resp = await api.fetchLatestTraces(apiCollectionId);
            if (resp && resp.traces && resp.traces.length > 0) {
                setTraces(resp.traces);
                // Automatically load first trace's spans
                if (resp.traces[0].id) {
                    await fetchSpans(resp.traces[0].id);
                }
            } else {
                setTraces([]);
            }
        } catch (error) {
            console.error("Error fetching traces:", error);
            setTraces([]);
        }
        setLoading(false);
    };

    // Fetch spans for a selected trace
    const fetchSpans = async (traceId) => {
        setSpansLoading(true);
        try {
            const resp = await api.fetchSpansForTrace(traceId);
            setSpans(resp?.spans || []);
        } catch (error) {
            console.error("Error fetching spans:", error);
            setSpans([]);
        } finally {
            setSpansLoading(false);
        }
    };

    // Handle trace navigation
    const handlePrevTrace = () => {
        if (selectedTraceIndex > 0) {
            const newIndex = selectedTraceIndex - 1;
            setSelectedTraceIndex(newIndex);
            fetchSpans(traces[newIndex].id);
        }
    };

    const handleNextTrace = () => {
        if (selectedTraceIndex < traces.length - 1) {
            const newIndex = selectedTraceIndex + 1;
            setSelectedTraceIndex(newIndex);
            fetchSpans(traces[newIndex].id);
        }
    };

    useEffect(() => {
        fetchTraces();
    }, [apiCollectionId]);

    const selectedTrace = traces[selectedTraceIndex];

    if (loading) {
        return (
            <Box padding="6">
                <VerticalStack gap="4" align="center">
                    <Spinner size="large" />
                    <Text variant="bodyMd">Loading traces...</Text>
                </VerticalStack>
            </Box>
        );
    }

    if (traces.length === 0) {
        return (
            <Box padding="6">
                <EmptyState
                    heading="No traces found"
                    image="/public/images/emptystate-files.png"
                >
                    <p>There are no execution traces available for this {mapLabel('API', getDashboardCategory())} collection yet.</p>
                </EmptyState>
            </Box>
        );
    }

    return (
        <VerticalStack gap="4">
            {/* Trace Navigation and Info */}
            <Card>
                <Box padding="4">
                    <VerticalStack gap="4">
                        <HorizontalStack align="space-between" blockAlign="center">
                            <Text variant="headingMd" as="h3">
                                Trace {selectedTraceIndex + 1} of {traces.length}
                            </Text>
                            <HorizontalStack gap="2">
                                <Button
                                    icon={ChevronLeftMinor}
                                    disabled={selectedTraceIndex === 0}
                                    onClick={handlePrevTrace}
                                />
                                <Button
                                    icon={ChevronRightMinor}
                                    disabled={selectedTraceIndex === traces.length - 1}
                                    onClick={handleNextTrace}
                                />
                            </HorizontalStack>
                        </HorizontalStack>

                        <Divider />

                        {selectedTrace && (
                            <VerticalStack gap="3">
                                <HorizontalStack gap="6" wrap>
                                    <Box minWidth="200px">
                                        <VerticalStack gap="1">
                                            <Text variant="bodySm" color="subdued" as="span">
                                                Trace Name
                                            </Text>
                                            <Text variant="bodyMd" fontWeight="semibold" as="p">
                                                {selectedTrace.name || 'Unnamed Trace'}
                                            </Text>
                                        </VerticalStack>
                                    </Box>

                                    <Box minWidth="200px">
                                        <VerticalStack gap="1">
                                            <Text variant="bodySm" color="subdued" as="span">
                                                Agent Name
                                            </Text>
                                            <Text variant="bodyMd" fontWeight="medium" as="p">
                                                {selectedTrace.aiAgentName || 'N/A'}
                                            </Text>
                                        </VerticalStack>
                                    </Box>

                                    <Box minWidth="120px">
                                        <VerticalStack gap="1">
                                            <Text variant="bodySm" color="subdued" as="span">
                                                Total Spans
                                            </Text>
                                            <Text variant="bodyMd" as="p">
                                                {selectedTrace.totalSpans || 0}
                                            </Text>
                                        </VerticalStack>
                                    </Box>

                                    <Box minWidth="200px">
                                        <VerticalStack gap="1">
                                            <Text variant="bodySm" color="subdued" as="span">
                                                Root Span ID
                                            </Text>
                                            <Text variant="bodySm" as="p" fontFamily="monospace">
                                                {selectedTrace.rootSpanId || 'N/A'}
                                            </Text>
                                        </VerticalStack>
                                    </Box>
                                </HorizontalStack>
                            </VerticalStack>
                        )}
                    </VerticalStack>
                </Box>
            </Card>

            {/* Span Graph */}
            {spansLoading ? (
                <Box padding="6">
                    <VerticalStack gap="4" align="center">
                        <Spinner size="large" />
                        <Text variant="bodyMd">Loading span graph...</Text>
                    </VerticalStack>
                </Box>
            ) : spans.length > 0 ? (
                <TraceSpanGraph spans={spans} />
            ) : (
                <Card>
                    <Box padding="6">
                        <EmptyState
                            heading="No spans available"
                            image="/public/images/emptystate-files.png"
                        >
                            <p>No spans were found for this trace.</p>
                        </EmptyState>
                    </Box>
                </Card>
            )}
        </VerticalStack>
    );
}

export default ApiTraces;
