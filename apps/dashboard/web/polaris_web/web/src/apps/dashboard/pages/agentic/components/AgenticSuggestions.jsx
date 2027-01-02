import { Text, Box, Button, HorizontalStack, VerticalStack } from '@shopify/polaris';

function AgenticSuggestions({ onSuggestionClick, hide }) {
    const suggestions = [
        'Help me understand what kind of guardrails should I use?',
        'Summarize my agentic security posture in one view',
        'What attacks should I red-team against my agents first?'
    ];

    return (
        <Box style={{ visibility: hide ? 'hidden' : 'visible' }}>
            <Box paddingInline="3">
                <VerticalStack gap="1">
                    {suggestions.map(suggestion => (
                        <Button
                            key={suggestion}
                            plain
                            monochrome
                            removeUnderline
                            textAlign="left"
                            disabled={hide}
                            onClick={() => onSuggestionClick(suggestion)}
                        >
                            <HorizontalStack gap="2" wrap={false}>
                                <img src="/public/suggestion.svg" alt="" width="20" height="20" />
                                <Text as="span" color="subdued" variant="bodyMd">{suggestion}</Text>
                            </HorizontalStack>
                        </Button>
                    ))}
                </VerticalStack>
            </Box>
        </Box>
    );
}

export default AgenticSuggestions;
