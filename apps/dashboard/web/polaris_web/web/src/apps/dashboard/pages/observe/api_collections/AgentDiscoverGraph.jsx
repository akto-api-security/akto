
import { useState, useEffect, useCallback, useMemo, memo, useRef } from 'react';
import { createPortal } from 'react-dom';
import { Box, Text, VerticalStack, HorizontalStack, Card, Badge, Icon, Avatar } from '@shopify/polaris';
import ReactFlow, { Background, Controls, Handle, Position, getBezierPath, useViewport } from 'react-flow-renderer';
import TooltipText from '../../../components/shared/TooltipText';
import ShowListInBadge from '../../../components/shared/ShowListInBadge';
import api from './api';
import {
  getNodeCategoryFromType,
  getComponentColors,
  getComponentIcon,
  buildArcadeGraph,
  buildVSCodeGraph,
} from './agentGraphUtils';

// Fields rendered in the node hover panel, in display order. Every field is read straight off
// serviceGraphEdges.<nodeName>.metadata, so adding a row here is all it takes to surface a new
// metadata key. `list: true` fields accept either an array or a comma-separated string.
// `labelByCloud` renames a field for the cloud named in metadata.cloud (set by the producer, e.g.
// ALIBABA_CLOUD by the mini-runtime's AlibabaCloudTraceParser); other nodes keep `label`.
const HOVER_FIELDS = [
  { key: 'endpointUrl',     label: 'Endpoint URL' },
  { key: 'toolName',        label: 'Tool Name',          color: 'success' },
  { key: 'description',     label: 'Description' },
  { key: 'role',            label: 'IAM Role',           color: 'success', labelByCloud: { ALIBABA_CLOUD: 'RAM Role' } },
  { key: 'policies',        label: 'IAM Policies',       list: true, showCount: true, labelByCloud: { ALIBABA_CLOUD: 'RAM Policies' } },
  { key: 'plugins',         label: 'Plug-ins',           list: true, showCount: true },
  { key: 'consumers',       label: 'Consumers',          list: true, showCount: true },
  { key: 'kind',            label: 'Agent Kind' },
  { key: 'model',           label: 'Model' },
  { key: 'modelVersion',    label: 'Model Version' },
  { key: 'sku',             label: 'SKU' },
  { key: 'capacity',        label: 'Capacity' },
  { key: 'project',         label: 'Project' },
  { key: 'resource',        label: 'Resource' },
  { key: 'location',        label: 'Location' },
  { key: 'region',          label: 'Region' },
  { key: 'modelSource',     label: 'Model Source' },
  { key: 'publisher',       label: 'Publisher' },
  { key: 'registry',        label: 'Registry' },
  { key: 'deployedModels',  label: 'Deployed Models',    list: true, showCount: true },
  { key: 'requestResponseLogging', label: 'Request/Response Logging' },
  { key: 'serviceAccount',  label: 'Service Account' },
  { key: 'telemetry',       label: 'Telemetry' },
  { key: 'contentCapture',  label: 'Content Capture' },
  { key: 'classMethods',    label: 'Class Methods',      list: true, showCount: true },
  { key: 'createdAt',       label: 'Created' },
  { key: 'updatedAt',       label: 'Updated' },
  { key: 'workspaceId',     label: 'Workspace' },
  { key: 'totalToolCalls',  label: 'Total Tool Calls' },
  { key: 'lastToolInvoked', label: 'Last Tool Invoked',  color: 'success' },
  { key: 'toolsList',       label: 'Tools List',         list: true, showCount: true },
];

export const hoverLabel = (field, metadata) => field.labelByCloud?.[metadata?.cloud] || field.label;

// Tolerates both ["a","b"] and "a, b" so the panel doesn't care how the producer wrote the value.
const toList = (value) => {
  if (Array.isArray(value)) return value.filter(Boolean);
  if (typeof value === 'string') return value.split(',').map(item => item.trim()).filter(Boolean);
  return [];
};

// Counts arrive as numbers, so an emptiness check has to keep 0 rather than treat it as absent.
const hasValue = (value) => value !== undefined && value !== null && value !== '';

// A node should only open a hover panel if it has something to put in it.
export const hasHoverContent = (metadata) => {
  if (!metadata) return false;
  if (metadata.edgeParam?.data) return true;
  return HOVER_FIELDS.some(({ key, list }) => (
    list ? toList(metadata[key]).length > 0 : hasValue(metadata[key])
  ));
};

// Hover panel for any node whose metadata carries at least one HOVER_FIELDS entry
const NodeHoverPanel = ({ metadata }) => {
  const responseData = metadata?.edgeParam?.data;

  return (
    <Card>
      <Box maxWidth='400px'>
        <VerticalStack gap="3">
          {HOVER_FIELDS.map((field) => {
            const { key, color, list, showCount } = field;
            const label = hoverLabel(field, metadata);
            if (list) {
              const items = toList(metadata?.[key]);
              if (items.length === 0) return null;
              return (
                <VerticalStack key={key} gap="1">
                  <Text variant="bodySm" fontWeight="semibold" color="subdued">
                    {showCount ? `${label} (${items.length}):` : `${label}:`}
                  </Text>
                  <VerticalStack gap="1">
                    {items.map((item) => (
                      <Text key={item} variant="bodySm" breakWord>{item}</Text>
                    ))}
                  </VerticalStack>
                </VerticalStack>
              );
            }

            const value = metadata?.[key];
            if (!hasValue(value)) return null;
            return (
              <HorizontalStack key={key} gap="2">
                <Text variant="bodySm" fontWeight="semibold" color="subdued">{label}:</Text>
                <Text variant="bodySm" color={color} breakWord>{String(value)}</Text>
              </HorizontalStack>
            );
          })}
          {responseData && (
            <VerticalStack gap="1">
              <Text variant="bodySm" fontWeight="semibold" color="subdued">Response From server:</Text>
              <Box background="bg-subdued" padding="1" borderRadius='1' overflowY="scroll" maxHeight="10rem">
                <Text variant="bodySm" breakWord>{responseData}</Text>
              </Box>
            </VerticalStack>
          )}
        </VerticalStack>
      </Box>
    </Card>
  );
};

// Custom Node Component following ApiDependencyNode pattern - memoized to prevent re-renders
export const AgentNode = memo(function AgentNode({ data }) {
  const { component, onNodeClick } = data;
  const [panelPos, setPanelPos] = useState(null);
  const nodeRef = useRef(null);

  const colors = getComponentColors(component.category);
  const IconComponent = getComponentIcon(component.category);
  const isArcadeMcp = component.category === 'arcade-mcp';
  // Gate on whether there is anything to show rather than on category. cd
  const showHoverPanel = useMemo(() => hasHoverContent(component.metadata), [component.metadata]);

  const handleMouseEnter = useCallback(() => {
    if (!showHoverPanel || !nodeRef.current) return;
    const rect = nodeRef.current.getBoundingClientRect();
    const panelWidth = 420;
    const panelHeight = 300;
    const viewportWidth = window.innerWidth;
    const viewportHeight = window.innerHeight;

    // Use viewport-relative coords (position: fixed)
    let left = rect.right + 8;
    let top = rect.top;

    // Clamp horizontally: if panel would overflow right edge, show to the left of node
    if (left + panelWidth > viewportWidth) {
      left = rect.left - panelWidth - 8;
    }
    // Clamp left edge
    if (left < 8) left = 8;
    // Clamp vertically
    if (top + panelHeight > viewportHeight) {
      top = Math.max(8, viewportHeight - panelHeight);
    }

    setPanelPos({ top, left });
  }, [showHoverPanel]);

  const handleMouseLeave = useCallback(() => {
    setPanelPos(null);
  }, []);

  return (
    <>
      <Handle type="target" position={Position.Left} />
      <Handle type="target" position={Position.Top} id="top" />
      <div style={{ position: 'relative' }}>
        <div
          onClick={() => onNodeClick && onNodeClick(component)}
          style={{ cursor: showHoverPanel ? "pointer" : "default" }}
        >
          <VerticalStack gap={2}>
            <Card padding={0}>
              <div
                ref={nodeRef}
                onMouseEnter={handleMouseEnter}
                onMouseLeave={handleMouseLeave}
                style={{
                  border: `1px solid ${colors.borderColor}`,
                  borderRadius: '8px',
                  backgroundColor: colors.backgroundColor,
                  pointerEvents: 'all',
                }}
              >
                <Box padding={3}>
                  <VerticalStack gap={1}>
                    <Box width='110px'>
                      <TooltipText
                        tooltip={component.description}
                        text={component.type}
                        textProps={{ color: "subdued", variant: "bodySm" }}
                      />
                    </Box>
                    <HorizontalStack gap={1} align="center">
                      {typeof IconComponent === 'string' ?
                      <Avatar source={IconComponent} size={"extraSmall"} /> :
                      <Icon source={IconComponent} />}
                      <Box width="110px">
                        <Text variant="bodySm" color="base" breakWord>
                          {component.label}
                        </Text>
                      </Box>
                    </HorizontalStack>
                    {isArcadeMcp && component.mcpServers && component.mcpServers.length > 0 && (
                      <Box paddingBlockStart="1" width="110px">
                        <ShowListInBadge
                          itemsArr={component.mcpServers}
                          maxItems={2}
                          status="info"
                          maxWidth="110px"
                          itemWidth="35px"
                          useTooltip={true}
                          wrap
                        />
                      </Box>
                    )}
                  </VerticalStack>
                </Box>
              </div>
            </Card>
          </VerticalStack>
        </div>

        {showHoverPanel && panelPos && createPortal(
          <div
            style={{
              position: 'fixed',
              top: panelPos.top,
              left: panelPos.left,
              zIndex: 9999,
              maxWidth: '420px',
            }}
          >
            <NodeHoverPanel metadata={component.metadata} />
          </div>,
          document.body
        )}
      </div>
      <Handle type="source" position={Position.Right} id="b" />
      <Handle type="source" position={Position.Bottom} id="bottom" />
    </>
  );
});

// Custom Edge Component following ApiDependencyEdge pattern - memoized to prevent re-renders
export const AgentEdge = memo(function AgentEdge({ id, sourceX, sourceY, targetX, targetY, sourcePosition, targetPosition, style = {}, data }) {
  const { edgeParam } = data || {};
  let displayData = edgeParam;
  
  if(edgeParam instanceof Object) {
    displayData = edgeParam?.type 
  }

  // getBezierPath in react-flow-renderer v9 returns a plain string path
  const edgePath = getBezierPath({ sourceX, sourceY, sourcePosition, targetX, targetY, targetPosition });
  const pathD = Array.isArray(edgePath) ? edgePath[0] : edgePath;

  const midX = (sourceX + targetX) / 2;
  const midY = (sourceY + targetY) / 2;

  return (
    <g>
      <svg>
        <defs>
          <marker
            id={`arrow-${id}`}
            markerWidth="8"
            markerHeight="8"
            refX="6"
            refY="4"
            orient="auto"
            markerUnits="strokeWidth"
          >
            <path d="M0,0 L6,4 L0,8" fill="none" stroke="#6b7280" />
          </marker>
        </defs>
      </svg>
      <path
        id={id}
        style={{ ...style, stroke: '#6b7280', strokeWidth: 2, fill: 'none' }}
        className="react-flow__edge-path"
        d={pathD}
        markerEnd={`url(#arrow-${id})`}
      />
      {displayData && (
        <foreignObject x={midX - 95} y={midY - 12} width={190} height={28}>
          <div style={{ display: 'flex', justifyContent: 'center', alignItems: 'center' }}>
            <Badge size="small" status="new">
              <TooltipText tooltip={displayData} text={displayData} />
            </Badge>
          </div>
        </foreignObject>
      )}
    </g>
  );
});

// Dashed boundary boxes for nodes with component.showBoundary = true.
// These are plain absolutely-positioned divs passed as ReactFlow children, which
// react-flow-renderer renders *outside* the pannable/zoomable viewport pane. Now that
// panning and zooming are enabled on the graph, this overlay re-applies the current
// viewport transform itself so the boxes stay aligned to the nodes they highlight.
const BoundaryOverlay = memo(function BoundaryOverlay({ nodes }) {
  const { x, y, zoom } = useViewport();
  const boundaryNodes = nodes.filter(n => n.data?.component?.showBoundary);

  if (boundaryNodes.length === 0) return null;

  return (
    <div style={{ position: 'absolute', top: 0, left: 0, width: '100%', height: '100%', pointerEvents: 'none', zIndex: 0 }}>
      <div style={{ transform: `translate(${x}px, ${y}px) scale(${zoom})`, transformOrigin: '0 0' }}>
        {boundaryNodes.map(n => (
          <div
            key={`boundary-${n.id}`}
            style={{
              position: 'absolute',
              left: `${n.position.x - 20}px`,
              top: `${Math.max(20, n.position.y - 20)}px`,
              width: '250px',
              height: '130px',
              border: `2px dashed ${n.data.component.boundaryColor || '#7c3aed'}`,
              borderRadius: '12px',
              pointerEvents: 'none',
              opacity: 0.5,
              backgroundColor: n.data.component.boundaryBg || 'rgba(124, 58, 237, 0.05)'
            }}
          />
        ))}
      </div>
    </div>
  );
});

function AgentDiscoverGraph({ apiCollectionId, maxHeight = 900 }) {

  const [selectedComponent, setSelectedComponent] = useState(null);
  const [nodes, setNodes] = useState([]);
  const [edges, setEdges] = useState([]);
  const [loading, setLoading] = useState(true);
  const [collectionData, setCollectionData] = useState(null);
  const [serviceGraphEdges, setServiceGraphEdges] = useState({});
  const [arcadeGraphData, setArcadeGraphData] = useState(null);
  const [vscodeGraphData, setVSCodeGraphData] = useState(null);

  // Memoize node and edge types to prevent re-creation on each render
  const nodeTypes = useMemo(() => ({ agentNode: AgentNode }), []);
  const edgeTypes = useMemo(() => ({ agentEdge: AgentEdge }), []);

  const handleNodeClick = useCallback((component) => {
    setSelectedComponent(prev => prev?.id === component.id ? null : component);
  }, []);

  const getStatusBadge = (status) => {
    const statusColors = {
      active: 'success',
      warning: 'warning',
      connected: 'info'
    };
    return <Badge status={statusColors[status] || 'info'}>{status}</Badge>;
  };

  // Memoize category stats calculation
  const categoryStats = useMemo(() => {
    if (!serviceGraphEdges || Object.keys(serviceGraphEdges).length === 0) {
      return {};
    }

    const stats = {
      'AI Agents': 1, // Source service
      'MCP Servers': 0,
      'AI Models': 0,
      'Agentic Components': 0
    };

    Object.values(serviceGraphEdges).forEach((edgeInfo) => {
      const metadataType = edgeInfo?.metadata?.type || 'default';
      const nodeInfo = getNodeCategoryFromType(metadataType);

      if (nodeInfo.category === 'mcp' && nodeInfo.type === 'MCP Server') {
        stats['MCP Servers']++;
      } else if (nodeInfo.category === 'ai-model') {
        stats['AI Models']++;
      } else if (nodeInfo.category === 'external') {
        stats['Agentic Components']++;
      }
    });

    // Filter out zero counts
    return Object.fromEntries(Object.entries(stats).filter(([_, count]) => count > 0));
  }, [serviceGraphEdges]);

  // Fetch collection data
  useEffect(() => {
    const fetchCollectionData = async () => {
      setLoading(true);
      try {
        const response = await api.getCollection(apiCollectionId);
        if (response && response.length > 0) {
          const apiCollection = response[0];
          setCollectionData(apiCollection);
          setServiceGraphEdges(apiCollection.serviceGraphEdges || {});

          // Check if this is an arcade.dev collection — metadata lives on serviceGraphEdges.ARCADE
          const arcadeEdge = (apiCollection.serviceGraphEdges || {})['ARCADE'];
          if (arcadeEdge) {
            const metadata = arcadeEdge.metadata || {};
            const mcpServers = metadata['mcp-server-names'] || [];
            const agentName = metadata['user-agent'] || 'AI Agent';
            setArcadeGraphData({ mcpServers, agentName });
            setVSCodeGraphData(null);
          } else {
            const tagsList = apiCollection?.tagsList || [];
            const hasMcpServer = tagsList.some(tag => tag.keyName === 'mcp-server');
            const hasBrowserLlm = tagsList.some(tag => tag.keyName === 'browser-llm');
            const hasGenAiOrAiAgent = tagsList.some(tag => tag.keyName === 'gen-ai' || tag.keyName === 'ai-agent');
            const source = (tagsList.find(tag => tag.keyName === 'source') || {}).value || null;
            const copilotEdge = (apiCollection.serviceGraphEdges || {})['Tool'];
            const agentLabel = copilotEdge?.sourceService || '';
            const shouldRenderAtlasGraph = copilotEdge && source === 'ENDPOINT';


            if (shouldRenderAtlasGraph) {
              setVSCodeGraphData({
                agentLabel,
                hasMcpServer,
                hasBrowserLlm,
                hasGenAiOrAiAgent,
              });
              setArcadeGraphData(null);
            } else {
              setVSCodeGraphData(null);
              setArcadeGraphData(null);
            }
          }
        }
      } catch (error) {
        console.error('Error fetching collection data:', error);
      } finally {
        setLoading(false);
      }
    };

    if (apiCollectionId) {
      fetchCollectionData();
    }
  }, [apiCollectionId]);

  const arcadeFormattedGraph = useMemo(() => {
    if (!arcadeGraphData) return null;
    return buildArcadeGraph({ ...arcadeGraphData, onNodeClick: handleNodeClick });
  }, [arcadeGraphData, handleNodeClick]);

  const vscodeFormattedGraph = useMemo(() => {
    if (!vscodeGraphData) return null;
    return buildVSCodeGraph({
      onNodeClick: handleNodeClick,
      agentLabel: vscodeGraphData.agentLabel,
      hasMcpServer: vscodeGraphData.hasMcpServer,
      hasBrowserLlm: vscodeGraphData.hasBrowserLlm,
      hasGenAiOrAiAgent: vscodeGraphData.hasGenAiOrAiAgent,
    });
  }, [vscodeGraphData, handleNodeClick]);

  // Memoize nodes and edges transformation to prevent unnecessary re-renders
  const { nodes: formattedNodes, edges: formattedEdges } = useMemo(() => {
    // If arcade graph is active, use it (linear chain)
    if (arcadeFormattedGraph) return arcadeFormattedGraph;
    // If VSCode graph is active, use hub-and-spoke data flow
    if (vscodeFormattedGraph) return vscodeFormattedGraph;

    const nodes = [];
    const edges = [];

    if (collectionData && serviceGraphEdges && Object.keys(serviceGraphEdges).length > 0) {
      const edgeKeys = Object.keys(serviceGraphEdges);

      // Collect all unique services (sources and targets) and map keys to service names
      const allServices = new Set();
      const serviceInfo = {}; // Store info about each service
      const serviceToKey = {}; // Map service name to key name (for display)

      // First pass: collect all services and map targetServices to keys
      const targetServices = new Set();
      Object.entries(serviceGraphEdges).forEach(([key, edgeInfo]) => {
        const source = edgeInfo.sourceService;
        const target = edgeInfo.targetService;

        allServices.add(source);
        allServices.add(target);

        // If key matches target, it's a direct mapping
        if (key === target) {
          targetServices.add(target);
          serviceToKey[target] = key;

          const metadataType = edgeInfo?.metadata?.type || 'default';
          serviceInfo[target] = {
            ...getNodeCategoryFromType(metadataType),
            displayName: key,
            isKey: true,
            requestCount: edgeInfo.requestCount,
            lastSeen: edgeInfo.lastSeenTimestamp,
            metadata: edgeInfo?.metadata,
          };
        }
      });

      // Second pass: map sourceServices to keys if they're not targetServices elsewhere
      Object.entries(serviceGraphEdges).forEach(([key, edgeInfo]) => {
        const source = edgeInfo.sourceService;
        const target = edgeInfo.targetService;

        // If source is not a targetService anywhere and not already mapped, map it to this key
        if (!targetServices.has(source) && !serviceToKey[source] && key !== target) {
          serviceToKey[source] = key;

          const metadataType = edgeInfo?.metadata?.type || 'default';
          serviceInfo[source] = {
            ...getNodeCategoryFromType(metadataType),
            displayName: key,
            isKey: true,
            requestCount: edgeInfo.requestCount,
            lastSeen: edgeInfo.lastSeenTimestamp,
            metadata: edgeInfo?.metadata,
          };
        }
      });

      // Build adjacency lists
      const outgoingEdges = {};
      const incomingEdges = {};

      Object.values(serviceGraphEdges).forEach((edgeInfo) => {
        const source = edgeInfo.sourceService;
        const target = edgeInfo.targetService;

        if (!outgoingEdges[source]) outgoingEdges[source] = [];
        if (!incomingEdges[target]) incomingEdges[target] = [];

        outgoingEdges[source].push(target);
        incomingEdges[target].push(source);
      });

      // BFS depth assignment: root nodes (no incoming edges) start at depth 0.
      // Each column in the graph corresponds to one depth level, so graphs with
      // multiple nodes at the same depth (e.g. 5 planners under one orchestrator)
      // are laid out correctly instead of being collapsed into a single right column.
      const serviceDepth = {};
      const bfsQueue = [];
      Array.from(allServices).forEach(service => {
        if (!incomingEdges[service] || incomingEdges[service].length === 0) {
          serviceDepth[service] = 0;
          bfsQueue.push(service);
        }
      });
      let head = 0;
      while (head < bfsQueue.length) {
        const svc = bfsQueue[head++];
        const depth = serviceDepth[svc];
        (outgoingEdges[svc] || []).forEach(target => {
          if (serviceDepth[target] === undefined || depth + 1 > serviceDepth[target]) {
            serviceDepth[target] = depth + 1;
            bfsQueue.push(target);
          }
        });
      }
      // Disconnected nodes get depth 0
      Array.from(allServices).forEach(service => {
        if (serviceDepth[service] === undefined) serviceDepth[service] = 0;
      });

      // Group services by depth level
      const maxDepth = Math.max(0, ...Object.values(serviceDepth));
      const depthGroups = {};
      for (let d = 0; d <= maxDepth; d++) depthGroups[d] = [];
      Array.from(allServices).forEach(service => depthGroups[serviceDepth[service]].push(service));

      // Left-to-right layout: each depth level is a vertical column.
      // Nodes within a column are sorted by average parent y-position to minimise crossings.
      const COLUMN_WIDTH = 270; // horizontal distance between columns
      const NODE_STRIDE  = 115; // compact vertical stride (~25px gap between cards)

      // Canvas height driven by the tallest column
      const maxColSize   = Math.max(...Object.values(depthGroups).map(g => g.length), 1);
      const canvasHeight = Math.max(400, maxColSize * NODE_STRIDE + 80);

      const serviceToNodeId  = {};
      const servicePositionY = {}; // y of each placed node, used to sort its children
      let nodeIndex = 0;

      for (let d = 0; d <= maxDepth; d++) {
        const services = depthGroups[d];

        // Sort by average parent y-position to reduce edge crossings between columns.
        // Tie-break with natural sort (numeric-aware) so planner-1 < planner-2 < planner-3 …
        const sorted = d === 0 ? [...services] : [...services].sort((a, b) => {
          const avgY = (svc) => {
            const parents = incomingEdges[svc] || [];
            if (parents.length === 0) return canvasHeight / 2;
            return parents.reduce((s, p) => s + (servicePositionY[p] ?? canvasHeight / 2), 0) / parents.length;
          };
          const diff = avgY(a) - avgY(b);
          if (diff !== 0) return diff;
          return a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' });
        });

        // Center this column vertically within the canvas
        const colSpan   = (sorted.length - 1) * NODE_STRIDE;
        const colStartY = Math.max(40, (canvasHeight - colSpan) / 2);
        const xPosition = 80 + d * COLUMN_WIDTH;

        sorted.forEach((service, index) => {
          const info = serviceInfo[service] || {
            category: 'internal',
            type: 'Internal Service',
            description: 'Internal Service',
            displayName: service,
            isKey: false
          };

          const nodeId    = `node-${nodeIndex++}`;
          const yPosition = colStartY + index * NODE_STRIDE;
          serviceToNodeId[service]  = nodeId;
          servicePositionY[service] = yPosition;

          nodes.push({
            id: nodeId,
            type: 'agentNode',
            data: {
              component: {
                id: nodeId,
                label: info.displayName || service,
                type: info.type,
                category: info.category,
                description: info.description,
                status: 'connected',
                requestCount: info.requestCount,
                lastSeen: info.lastSeen,
                showBoundary: info.category === 'agent',
                boundaryColor: '#7c3aed',
                boundaryBg: 'rgba(124, 58, 237, 0.05)',
                metadata: info.metadata,
              },
              onNodeClick: handleNodeClick
            },
            position: { x: xPosition, y: yPosition },
            draggable: false
          });
        });
      }

      // Create edges based on sourceService -> targetService relationships
      let edgeIndex = 0;
      Object.values(serviceGraphEdges).forEach((edgeInfo) => {
        const sourceService = edgeInfo.sourceService;
        const targetService = edgeInfo.targetService;

        const sourceNodeId = serviceToNodeId[sourceService];
        const targetNodeId = serviceToNodeId[targetService];

        if (sourceNodeId && targetNodeId) {
          edges.push({
            id: `edge-${edgeIndex}`,
            source: sourceNodeId,
            target: targetNodeId,
            type: 'agentEdge',
            data: {
              connectionType: edgeInfo?.metadata?.type || 'default',
              edgeParam: edgeInfo?.metadata?.edgeParam,
              requestCount: edgeInfo.requestCount,
              metadata: edgeInfo?.metadata
            }
          });
          edgeIndex++;
        }
      });
    }

    return { nodes, edges };
  }, [arcadeFormattedGraph, vscodeFormattedGraph, serviceGraphEdges, collectionData, handleNodeClick]);

  // Update state only when memoized values change
  useEffect(() => {
    setNodes(formattedNodes);
    setEdges(formattedEdges);
  }, [formattedNodes, formattedEdges]);

  // Render nothing while loading — this is a small scoped getCollection() call, and showing a
  // placeholder card here just flashes-then-vanishes for collections with no graph data at all.
  if (loading) {
    return null;
  }

  // Don't render if no data at all
  if (!arcadeGraphData && !vscodeGraphData && (!serviceGraphEdges || Object.keys(serviceGraphEdges).length === 0)) {
    return null;
  }

  // Compute height from actual node positions; keep the 900px ceiling.
  const naturalHeight = arcadeGraphData
    ? 400
    : vscodeGraphData
      ? 520
      : nodes.length > 0
        ? Math.min(900, Math.max(420, nodes.reduce((max, n) => Math.max(max, (n.position?.y || 0) + 120), 0) + 60))
        : 420;
  const dynamicHeight = Math.min(maxHeight, naturalHeight);
  const isCapped = naturalHeight > maxHeight;

  return (
    <Card>
      <Box padding="4">
        <VerticalStack gap="4">
          <HorizontalStack align="space-between">
            <Text variant="headingMd">Context graph</Text>
            <HorizontalStack gap="2">
              {arcadeGraphData ? (
                <>
                  <Badge status="info">1 AI Agent</Badge>
                  <Badge status="info">{arcadeGraphData.mcpServers.length} MCP Servers</Badge>
                </>
              ) : vscodeGraphData ? (
                <>
                  <Badge status="info">1 User</Badge>
                  <Badge status="info">1 LLM</Badge>
                  <Badge status="info">1 Guardrail</Badge>
                  <Badge status="info">1 Tool Call</Badge>
                </>
              ) : (
                Object.entries(categoryStats).map(([category, count]) => (
                  <Badge key={category} status="info">
                    {count} {category}
                  </Badge>
                ))
              )}
            </HorizontalStack>
          </HorizontalStack>

          <VerticalStack gap="2">
            <div style={{ height: `${dynamicHeight}px`, border: '1px solid #e1e5e9', borderRadius: '8px', position: 'relative' }}>
              <ReactFlow
                nodes={nodes}
                edges={edges}
                nodeTypes={nodeTypes}
                edgeTypes={edgeTypes}
                fitView={isCapped}
                attributionPosition="bottom-left"
                style={{ background: '#f8fafc' }}
                nodesDraggable={false}
                nodesConnectable={false}
                elementsSelectable={false}
                panOnDrag={true}
                zoomOnScroll={true}
                panOnScroll={false}
                zoomOnPinch={true}
                zoomOnDoubleClick={false}
                minZoom={0.2}
                maxZoom={2}
                preventScrolling={true}
                defaultViewport={{ x: 0, y: 0, zoom: 1 }}
              >
                <Background color="#e1e5e9" gap={16} />
                <Controls showInteractive={false} />

                <BoundaryOverlay nodes={nodes} />
              </ReactFlow>
            </div>
          </VerticalStack>

          {/* Selected Component Details */}
          {selectedComponent && (
            <Card background="surface-neutral">
              <Box padding="4">
                <VerticalStack gap="3">
                  <HorizontalStack align="space-between">
                    <Text variant="headingSm">
                      {selectedComponent.label}
                    </Text>
                    {getStatusBadge(selectedComponent.status)}
                  </HorizontalStack>
                  
                  <Text variant="bodySm" color="subdued">
                    {selectedComponent.description}
                  </Text>
                  
                  <HorizontalStack gap="4">
                    <Text variant="bodySm">
                      <strong>Type:</strong> {selectedComponent.type}
                    </Text>
                    <Text variant="bodySm">
                      <strong>Category:</strong> {selectedComponent.category?.replace('-', ' ')}
                    </Text>
                    {selectedComponent.isExternal && (
                      <Badge status="warning">External</Badge>
                    )}
                    {selectedComponent.isUntrusted && (
                      <Badge status="critical">Untrusted</Badge>
                    )}
                  </HorizontalStack>

                  {selectedComponent.id === 'ai-agent' && (
                    <Box background="surface-info" padding="3" borderRadius="2">
                      <Text variant="bodySm">
                        <strong>AI Agent:</strong> This component processes user requests and coordinates 
                        with external services like LLM calls. It operates within the internal system 
                        boundary for security.
                      </Text>
                    </Box>
                  )}
                </VerticalStack>
              </Box>
            </Card>
          )}
        </VerticalStack>
      </Box>
    </Card>
  );
}

export default AgentDiscoverGraph;