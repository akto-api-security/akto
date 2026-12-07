import { useEffect, useState } from "react";
import { extractBehaviour, extractRuleViolated, parseStoredReason } from "../../threat_detection/utils/formatUtils";
import { fetchTraceGuardrailEvents } from "../agentic/agenticObserveApi";
import GuardrailVerdict from "./GuardrailVerdict";

function verdictFromEvent(event, traceId) {
    const rule = extractRuleViolated(event.metadata);
    return {
        traceId,
        timestamp: (Number(event.timestamp) || 0) * 1000,
        guardrailViolated: true,
        guardrailAction: event.behaviour || extractBehaviour(event.metadata) || "",
        guardrailPolicy: event.filterId || "",
        guardrailRule: rule === "-" ? "" : rule,
        guardrailReason: parseStoredReason(event.metadata),
        guardrailSeverity: event.severity || "",
    };
}

export default function TraceGuardrailEvents({ traceId }) {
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
    return <GuardrailVerdict span={verdictFromEvent(latestEvent, traceId)} />;
}
