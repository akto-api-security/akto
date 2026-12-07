import { useEffect, useState } from "react";
import { Box, Button, HorizontalStack, Text } from "@shopify/polaris";
import { fetchTraceGuardrailEvents, openGuardrailEvent } from "../agentic/agenticObserveApi";

export default function TraceGuardrailEvents({ traceId, padded = false }) {
    const [latestEvent, setLatestEvent] = useState(null);

    useEffect(() => {
        setLatestEvent(null);
        if (!traceId) return undefined;
        let cancelled = false;
        fetchTraceGuardrailEvents(traceId)
            .then(events => { if (!cancelled) setLatestEvent(events[0] || null); })
            .catch(() => { if (!cancelled) setLatestEvent(null); });
        return () => { cancelled = true; };
    }, [traceId]);

    if (!latestEvent) return null;

    const row = (
        <HorizontalStack gap="2" blockAlign="center" wrap>
            <Text variant="bodySm" color="subdued" fontWeight="semibold">GUARDRAIL HIT</Text>
            <Text variant="bodySm">{latestEvent.filterId}</Text>
            <Button size="slim" onClick={() => openGuardrailEvent(latestEvent)}>Open guardrails</Button>
        </HorizontalStack>
    );

    return padded
        ? <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockEnd="3">{row}</Box>
        : row;
}
