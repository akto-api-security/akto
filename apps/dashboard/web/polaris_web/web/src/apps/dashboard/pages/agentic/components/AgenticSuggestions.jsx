import { Text, Box, VerticalStack } from '@shopify/polaris';

function AgenticSuggestions({ onSuggestionClick, hide }) {
    const suggestions = [
        'Help me understand what kind of guardrails should I use?',
        'Summarize my agentic security posture in one view',
        'What attacks should I red-team against my agents first?'
    ];

    return (
        <div style={{ visibility: hide ? 'hidden' : 'visible' }}>
            <Box paddingInline="3">
                <VerticalStack gap="1">
                    {suggestions.map(suggestion => (
                        <button
                            type="button"
                            key={suggestion}
                            className="agentic-action"
                            style={{ display: 'flex', gap: 8 }}
                            disabled={hide}
                            onClick={() => onSuggestionClick(suggestion)}
                        >
                            <img src="/public/suggestion.svg" alt="" width="20" height="20" />
                            <Text as="span" color="subdued" variant="bodyMd">{suggestion}</Text>
                        </button>
                    ))}
                </VerticalStack>
            </Box>
        </div>
    );
}

export default AgenticSuggestions;
