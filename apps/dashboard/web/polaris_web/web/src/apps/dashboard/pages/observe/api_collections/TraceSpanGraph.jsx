import { Box, Card } from "@shopify/polaris";
import { useMemo } from "react";
import ReactFlow, { Background, Controls } from "react-flow-renderer";
import TraceSpanNode from "./TraceSpanNode";
import TraceSpanEdge from "./TraceSpanEdge";

const nodeTypes = { traceSpanNode: TraceSpanNode };
const edgeTypes = { traceSpanEdge: TraceSpanEdge };

export default function TraceSpanGraph({ spans, height = "600px" }) {
    const { nodes, edges } = useMemo(() => {
        const spanIds = new Set(spans.map(span => span.id));
        const parents = new Set();
        const byDepth = new Map();
        const edges = [];
        for (const span of spans) {
            const depth = span.depth || 0;
            if (!byDepth.has(depth)) byDepth.set(depth, []);
            byDepth.get(depth).push(span);
            if (spanIds.has(span.parentSpanId) && span.parentSpanId !== span.id) {
                parents.add(span.parentSpanId);
                edges.push({
                    id: `${span.parentSpanId}-${span.id}`,
                    source: span.parentSpanId,
                    sourceHandle: "b",
                    target: span.id,
                    type: "traceSpanEdge",
                    data: { input: span.input || {} },
                });
            }
        }

        const nodes = [...byDepth.entries()].flatMap(([depth, layer]) => layer.map((span, index) => ({
            id: span.id,
            type: "traceSpanNode",
            data: {
                name: span.name || "Unnamed span",
                spanKind: span.spanKind || "unknown",
                output: span.output || {},
                isRootNode: !spanIds.has(span.parentSpanId) || span.parentSpanId === span.id,
                hasChildren: parents.has(span.id),
            },
            position: { x: (index - (layer.length - 1) / 2) * 280, y: depth * 180 },
        })));
        return { nodes, edges };
    }, [spans]);

    return (
        <Card>
            <Box position="relative" minHeight={height} background="bg-surface-secondary">
                <Box position="absolute" insetBlockStart="0" insetBlockEnd="0" insetInlineStart="0" insetInlineEnd="0">
                    <ReactFlow nodes={nodes} edges={edges} nodeTypes={nodeTypes} edgeTypes={edgeTypes}
                        fitView minZoom={0.1} maxZoom={1.5}>
                        <Background gap={16} />
                        <Controls />
                    </ReactFlow>
                </Box>
            </Box>
        </Card>
    );
}
