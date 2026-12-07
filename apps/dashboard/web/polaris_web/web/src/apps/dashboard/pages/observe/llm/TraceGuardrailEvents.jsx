import { useEffect, useState } from "react";
import { ActionList, Box, Button, HorizontalStack, Popover, Text } from "@shopify/polaris";
import func from "@/util/func";
import { fetchTraceGuardrailEvents, openGuardrailEvent } from "../agentic/agenticObserveApi";

export default function TraceGuardrailEvents({ traceId, padded = false }) {
    const [events, setEvents] = useState([]);
    const [listOpen, setListOpen] = useState(false);

    useEffect(() => {
        setEvents([]);
        setListOpen(false);
        if (!traceId) return undefined;
        let cancelled = false;
        fetchTraceGuardrailEvents(traceId)
            .then(list => { if (!cancelled) setEvents(list); })
            .catch(() => { if (!cancelled) setEvents([]); });
        return () => { cancelled = true; };
    }, [traceId]);

    if (events.length === 0) return null;

    const row = (
        <HorizontalStack gap="2" blockAlign="center" wrap>
            <Text variant="bodySm" color="subdued" fontWeight="semibold">GUARDRAIL EVENTS</Text>
            {events.length === 1 ? (
                <Button size="slim" onClick={() => openGuardrailEvent(events[0])}>Open guardrails</Button>
            ) : (
                <Popover
                    active={listOpen}
                    onClose={() => setListOpen(false)}
                    activator={
                        <Button size="slim" disclosure onClick={() => setListOpen(open => !open)}>
                            {`Open guardrails (${events.length})`}
                        </Button>
                    }
                >
                    <ActionList
                        items={events.map(event => ({
                            content: event.filterId,
                            helpText: `${event.url || "-"} · ${func.epochToDateTime(event.timestamp)}`,
                            onAction: () => openGuardrailEvent(event),
                        }))}
                    />
                </Popover>
            )}
        </HorizontalStack>
    );

    return padded
        ? <Box paddingInlineStart="4" paddingInlineEnd="4" paddingBlockEnd="3">{row}</Box>
        : row;
}
