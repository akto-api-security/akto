import { useState } from "react";
import { Box, Modal, VerticalStack } from "@shopify/polaris";
import func from "@/util/func";
import { sendQuery } from "../../agentic/services/agenticService";
import AgenticThinkingBox from "../../agentic/components/AgenticThinkingBox";
import ConversationHistory from "../../testing/TestRunResultPage/components/ConversationHistory";

const ANALYZED_PER_RANKING = 25;
const INITIAL_QUERY = "Analyze the dashboard data provided above. Focus on risk distribution, endpoint coverage, sensitive data exposure, issues count data with severity, and provide actionable recommendations, review and provide insight purely from the data provided above.";

function useDashboardAnalysis() {
    const [showAnalysisModal, setShowAnalysisModal] = useState(false);
    const [analysisConversations, setAnalysisConversations] = useState([]);
    const [analysisLoading, setAnalysisLoading] = useState(false);
    const [analysisConversationId, setAnalysisConversationId] = useState(null);

    const processAnalysisQuery = async (query, metadata) => {
        try {
            setAnalysisLoading(true);
            const userMessage = {
                _id: 'user_' + Date.now(),
                role: 'user',
                message: query,
                creationTimestamp: func.timeNow()
            };
            setAnalysisConversations(prev => [...prev, userMessage]);

            const res = await sendQuery(query, analysisConversationId, "ANALYZE_DASHBOARD_DATA", metadata);

            if(res?.conversationId) {
                setAnalysisConversationId(res.conversationId);
            }

            if(res?.response) {
                const aiMessage = {
                    _id: "assistant_" + Date.now(),
                    role: 'assistant',
                    message: res.response,
                    creationTimestamp: func.timeNow()
                };
                setAnalysisConversations(prev => [...prev, aiMessage]);
            }

            setAnalysisLoading(false);

        } catch (err) {
            console.error('Error processing query:', err);
            setAnalysisLoading(false);
        }
    };

    const analyze = (preparedCollections) => {
        const topByEndpoints = [...preparedCollections]
            .sort((a, b) => b.totalEndpoints - a.totalEndpoints)
            .slice(0, ANALYZED_PER_RANKING);

        const topByRiskScore = [...preparedCollections]
            .sort((a, b) => b.riskScore - a.riskScore)
            .slice(0, ANALYZED_PER_RANKING);

        const seenIds = new Set();
        const combinedCollections = [];

        [...topByEndpoints, ...topByRiskScore].forEach(col => {
            if (!seenIds.has(col.id)) {
                seenIds.add(col.id);
                combinedCollections.push(col);
            }
        });

        const metadata = {
            type: "dashboard_collections",
            data: combinedCollections
        };

        setAnalysisConversations([]);
        setAnalysisConversationId(null);
        setShowAnalysisModal(true);

        processAnalysisQuery(INITIAL_QUERY, metadata);
    };

    const analysisModal = showAnalysisModal && (
        <Modal
            open={showAnalysisModal}
            onClose={() => setShowAnalysisModal(false)}
            title="Dashboard Analysis"
            large
        >
            <Modal.Section>
                <Box style={{ minHeight: '400px', maxHeight: '60vh', overflowY: 'auto' }}>
                    {analysisLoading && analysisConversations.length === 0 ? (
                        <AgenticThinkingBox />
                    ) : (
                        <VerticalStack gap="4">
                            <ConversationHistory conversations={analysisConversations} isInventory={true}/>
                            {analysisLoading && <AgenticThinkingBox />}
                        </VerticalStack>
                    )}
                </Box>
            </Modal.Section>
        </Modal>
    );

    return { analyze, analysisModal };
}

export default useDashboardAnalysis;
