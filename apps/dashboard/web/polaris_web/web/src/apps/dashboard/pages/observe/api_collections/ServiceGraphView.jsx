import { useEffect, useState } from "react";
import ReactFlow, { Background, useNodesState, useEdgesState } from 'react-flow-renderer';
import SpinnerCentered from "@/apps/dashboard/components/progress/SpinnerCentered";
import api from "../api";

function ServiceGraphView() {
    const [loading, setLoading] = useState(true)
    const [allEdges, setAllEdges, onAllEdgesChange] = useEdgesState([])
    const [allNodes, setAllNodes, onAllNodesChange] = useNodesState([])

    useEffect(() => {
        async function fetchSvcToSvcGraphData() {
            const {svcTosvcGraphEdges} = await api.findSvcToSvcGraphEdges()
            const {svcTosvcGraphNodes} = await api.findSvcToSvcGraphNodes()
            setLoading(false)

            setAllEdges(svcTosvcGraphEdges.map(x => {return { id: x.id, source: x.source, target: x.target}}))
            setAllNodes(svcTosvcGraphNodes.map((x, i) => {return { id: x.id, type: 'default', data: {label: x.id}, position: {x: (100 + 100*i), y: (100 + 100*i)} }}))
        }
        fetchSvcToSvcGraphData()
    }, [])

    if (loading) return <SpinnerCentered />

    return (
        <div style={{height: "800px"}}>
            <ReactFlow
                nodes={allNodes}
                edges={allEdges}
                onNodesChange={onAllNodesChange}
                onEdgesChange={onAllEdgesChange}
            >
                <Background color="#aaa" gap={16} />
            </ReactFlow>
        </div>
    )
}

export default ServiceGraphView
