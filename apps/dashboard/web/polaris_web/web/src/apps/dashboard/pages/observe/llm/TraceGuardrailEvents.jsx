import { useEffect, useState } from "react";
import { Badge, Box, Button, HorizontalStack, Text } from "@shopify/polaris";
import func from "@/util/func";
import { getBehaviourTone } from "../../threat_detection/utils/formatUtils";
import { fetchTraceGuardrailEvents, openGuardrailEvent } from "../agentic/agenticObserveApi";

const BEHAVIOUR_ORDER = ["block", "approval", "mask", "alert", "warn"];

function strongestBehaviour(events) {
    const present = events.map(e => String(e.behaviour || "").toLowerCase()).filter(Boolean);
    return BEHAVIOUR_ORDER.find(b => present.includes(b)) || present[0] || "";
}

export default function TraceGuardrailEvents({ traceId }) {
    const [events, setEvents] = useState([]);

    useEffect(() => {
        setEvents([]);
        if (!traceId) return undefined;
        let cancelled = false;
        fetchTraceGuardrailEvents(traceId)
            .then(list => { if (!cancelled) setEvents(list); })
            .catch(() => { if (!cancelled) setEvents([]); });
        return () => { cancelled = true; };
    }, [traceId]);

    if (events.length === 0) return null;

    const behaviour = strongestBehaviour(events);
    const blocked = behaviour === "block";
    const label = behaviour === "approval" ? "Human Approval" : (behaviour ? func.toSentenceCase(behaviour) : "Guardrail hit");
    const policies = [...new Set(events.map(e => e.filterId).filter(Boolean))].join(" · ");

    return (
        <Box
            background={blocked ? "bg-critical-subdued" : "bg-caution-subdued"}
            borderColor={blocked ? "border-critical" : "border-caution"}
            borderWidth="1"
            borderRadius="2"
            padding="2"
        >
            <HorizontalStack gap="2" blockAlign="center" wrap>
                <Text variant="bodySm" color="subdued" fontWeight="semibold">GUARDRAIL HIT</Text>
                <Badge status={getBehaviourTone(behaviour) || "attention"} size="small">{label}</Badge>
                {policies && <Text variant="bodySm" fontWeight="medium">{policies}</Text>}
                <Button plain onClick={() => openGuardrailEvent(events[0])}>View guardrail activity</Button>
            </HorizontalStack>
        </Box>
    );
}
