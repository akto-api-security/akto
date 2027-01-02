import { useState, useCallback, useEffect } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Box, Page, VerticalStack } from '@shopify/polaris';
import AgenticWelcomeHeader from './components/AgenticWelcomeHeader';
import AgenticSearchInput from './components/AgenticSearchInput';
import AgenticSuggestions from './components/AgenticSuggestions';
import AgenticHistoryCards from './components/AgenticHistoryCards';
import AgenticHistoryModal from './components/AgenticHistoryModal';
import AgenticConversationPage from './AgenticConversationPage';
import { getConversationsList } from './services/agenticService';
import func from '@/util/func';
import { usePermissions, NO_PERMISSION_REASON } from '@/util/permissions';

function AgenticMainPage() {
    const { canCall } = usePermissions();
    const canChat = canCall('api/chatAndStore');
    // In a real app, this might come from a context or prop
    const username = (window.USER_FULL_NAME?.length > 0) ? window.USER_FULL_NAME : func.extractEmailDetails(window.USER_NAME)?.username || ""

    const [searchParams, setSearchParams] = useSearchParams();
    // Open conversation is kept in the URL so reloads, shared links and back/forward work
    const activeConversationId = searchParams.get('conversation');

    const [searchValue, setSearchValue] = useState('');
    // Query of a new conversation that has no id yet
    const [newConversationQuery, setNewConversationQuery] = useState(null);
    const [showHistoryModal, setShowHistoryModal] = useState(false);
    const [historyItems, setHistoryItems] = useState([]);

    const [recentFailed, setRecentFailed] = useState(false);
    const [retryKey, setRetryKey] = useState(0);

    const showConversation = Boolean(activeConversationId) || newConversationQuery !== null;

    const handleSearchSubmit = useCallback((query) => {
        setSearchValue('');
        setNewConversationQuery(query);
    }, []);

    const handleHistoryClick = useCallback((conversationId) => {
        setNewConversationQuery(null);
        setSearchParams({ conversation: conversationId });
    }, [setSearchParams]);

    // New conversation got its id; push it so browser back returns to the Ask Akto home page
    const handleConversationCreated = useCallback((conversationId) => {
        setSearchParams({ conversation: conversationId });
        setNewConversationQuery(null);
    }, [setSearchParams]);

    const handleBack = useCallback(() => {
        setNewConversationQuery(null);
        setSearchValue(''); // Clear search input when going back
        setSearchParams({});
    }, [setSearchParams]);

    const handleViewAllClick = useCallback(() => {
        setShowHistoryModal(true);
    }, []);

    // Only feeds the 3 recent-history cards; the full paged/searchable list lives in AgenticHistoryModal
    useEffect(() => {
        if (showConversation || showHistoryModal) return;
        let cancelled = false;
        getConversationsList(3, '').then(conversations => {
            if (cancelled) return;
            const sortedHistory = [...(conversations?.history || [])].sort((a, b) => b.lastUpdatedAt - a.lastUpdatedAt);
            setHistoryItems(sortedHistory.map(item => ({
                ...item,
                id: item._id?._id || item._id
            })));
            setRecentFailed(false);
        }).catch(() => {
            if (!cancelled) setRecentFailed(true);
        });
        return () => { cancelled = true; };
    }, [showConversation, showHistoryModal, retryKey]);

    // If conversation is active, show the conversation page
    if (showConversation) {
        return (
            <AgenticConversationPage
                initialQuery={newConversationQuery || ''}
                existingConversationId={activeConversationId}
                onBack={handleBack}
                onLoadConversation={handleHistoryClick}
                onConversationCreated={handleConversationCreated}
                conversationType="ASK_AKTO"
            />
        );
    }

    return (
        <Page id="agentic-main-page" fullWidth>
            <Box style={{ minHeight: '100vh', display: 'grid', alignItems: 'center', maxWidth: 550, margin: '0 auto', gridTemplateColumns: 'minmax(0, 1fr)' }}>
                <VerticalStack gap="16" align="center">
                    <VerticalStack gap={"8"}>
                        <AgenticWelcomeHeader username={username} />
                        <AgenticSearchInput
                            value={searchValue}
                            onChange={setSearchValue}
                            onSubmit={handleSearchSubmit}
                            {...(canChat ? {} : { disabled: true, placeholder: NO_PERMISSION_REASON })}
                        />
                        <AgenticSuggestions
                            onSuggestionClick={handleSearchSubmit}
                            hide={searchValue.trim().length > 0 || !canChat}
                        />
                    </VerticalStack>    
                    <AgenticHistoryCards
                        loadFailed={recentFailed}
                        onRetry={() => setRetryKey(k => k + 1)}
                        historyItems={historyItems.slice(0, 3)}
                        onHistoryClick={handleHistoryClick}
                        onViewAllClick={handleViewAllClick}
                    />
                </VerticalStack>
            </Box>
            {/* History Modal */}
            <AgenticHistoryModal
                isOpen={showHistoryModal}
                onClose={() => setShowHistoryModal(false)}
                onHistoryClick={handleHistoryClick}
                onDelete={(conversationId) => {
                    setHistoryItems(prev => prev.filter(item => item.id !== conversationId));
                }}
            />
        </Page>
    
    );
}

export default AgenticMainPage;
