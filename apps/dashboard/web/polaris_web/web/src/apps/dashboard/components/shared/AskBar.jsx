import { useState, useRef, useCallback, useEffect } from "react";
import { Box, Button, Divider, Form, HorizontalStack, LegacyCard, Scrollable, Text, TextField, VerticalStack } from "@shopify/polaris";
import func from "@/util/func";
import Pressable from "../../pages/dashboard/ask/components/Pressable";
import "../../pages/dashboard/ask/askOverlay.css";
import "../../pages/agentic/AgenticConversationPage.css";
import AgenticUserMessage from "../../pages/agentic/components/AgenticUserMessage";
import AgenticStreamingResponse from "../../pages/agentic/components/AgenticStreamingResponse";
import AgenticThinkingBox from "../../pages/agentic/components/AgenticThinkingBox";
import { sendQuery } from "../../pages/agentic/services/agenticService";
import { buildAgenticObserveChatMetadata } from "../../pages/observe/agentic/agenticObserveApi";

/*
 * Shared "Ask" card: input, suggestion chips and chat answers.
 *
 * <AskBar
 *     label="Ask Atlas"
 *     placeholder={ASK_ATLAS_PLACEHOLDER}
 *     suggestions={ASK_ATLAS_SUGGESTIONS}
 *     chatScope={ATLAS_CHAT_SCOPE}
 * />
 *
 * chatData adds context to every question, e.g. the asset an asset panel is showing
 * (buildAgenticObserveChatMetadata's data). Remount with a new key to start a fresh chat.
 * suggestionsLabel is the word before the suggestion chips ("Try" by default); an empty string leaves it out.
 * maxResultsHeight (e.g. "420px") keeps the answers in a scrolling area of at most that height, so a long
 * conversation does not keep growing the page. It follows the newest message. Unset, the answers just grow.
 */
const SCROLL_TO_END = 1e7;

function AskBar({
    label = "Ask Akto",
    placeholder,
    suggestions = [],
    chatScope,
    chatData,
    loadChatData,
    conversationType = "AGENTIC_OBSERVE",
    request,
    maxResultsHeight,
    suggestionsLabel = "Try",
}) {
    const [query, setQuery] = useState("");
    const [messages, setMessages] = useState([]);
    const [conversationId, setConversationId] = useState(null);
    const [loading, setLoading] = useState(false);
    const [focused, setFocused] = useState(false);
    const latestRequest = useRef(0);
    const resultsRef = useRef(null);

    const submit = useCallback(async (text, clearInput = true) => {
        const question = (text ?? query).trim();
        if (!question || loading) return;

        const requestId = ++latestRequest.current;
        setMessages((prev) => [...prev, { id: `user_${requestId}`, role: "user", message: question }]);
        if (clearInput) setQuery("");
        setLoading(true);

        try {
            const context = loadChatData ? await loadChatData(question) : chatData;
            const response = await sendQuery(question, conversationId, conversationType, buildAgenticObserveChatMetadata(chatScope, context));
            if (latestRequest.current !== requestId) return;
            if (response?.conversationId) {
                setConversationId((prev) => prev || response.conversationId);
            }
            setMessages((prev) => [
                ...prev,
                { id: `system_${requestId}`, role: "system", message: response?.response || "No answer was returned for this question." },
            ]);
        } catch {
            if (latestRequest.current !== requestId) return;
            func.setToast(true, true, "Unable to get a response. Please try again.");
        } finally {
            if (latestRequest.current === requestId) setLoading(false);
        }
    }, [query, loading, conversationId, conversationType, chatScope, chatData, loadChatData]);

    // Asks the question another part of the page sent; only a new request id triggers it.
    useEffect(() => {
        if (!request?.question) return;
        if (loading) {
            func.setToast(true, true, "Still answering the previous question. Try again in a moment.");
            return;
        }
        // The user's own typed text stays put.
        submit(request.question, false);
    }, [request?.id]); // eslint-disable-line react-hooks/exhaustive-deps

    useEffect(() => {
        if (maxResultsHeight) resultsRef.current?.scrollTo(SCROLL_TO_END);
    }, [messages, loading, maxResultsHeight]);

    const clear = useCallback(() => {
        latestRequest.current += 1;
        setMessages([]);
        setConversationId(null);
        setLoading(false);
    }, []);

    const conversation = (
        <VerticalStack gap="3">
            {messages.map((msg) => (
                msg.role === "user"
                    ? <AgenticUserMessage key={msg.id} content={msg.message} />
                    : <AgenticStreamingResponse key={msg.id} content={msg.message} />
            ))}
            {loading && <AgenticThinkingBox />}
        </VerticalStack>
    );

    return (
        <LegacyCard>
            <Box padding="4">
                <VerticalStack gap="3">
                    <Form onSubmit={() => submit()}>
                        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                            <Box
                                width="100%"
                                background="bg"
                                borderWidth="1"
                                borderColor={focused ? "border-magic-strong" : "border-magic"}
                                borderRadius="3"
                                outlineWidth="2"
                                outlineColor={focused ? "border-magic-strong" : "border-ask-magic"}
                                paddingInlineStart="3"
                                paddingInlineEnd="3"
                                paddingBlockStart="1"
                                paddingBlockEnd="1"
                            >
                                <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                                    <Box
                                        as="span"
                                        minWidth="max-content"
                                        background="bg-primary-subdued-hover"
                                        color="text-ask-magic"
                                        borderRadius="full"
                                        paddingBlockStart="05"
                                        paddingBlockEnd="05"
                                        paddingInlineStart="3"
                                        paddingInlineEnd="3"
                                    >
                                        <Text as="span" variant="bodySm" fontWeight="bold">{label}</Text>
                                    </Box>
                                    <Box width="100%">
                                        <Box className="agentic-search-input">
                                            <TextField
                                                label={label}
                                                labelHidden
                                                borderless
                                                autoComplete="off"
                                                placeholder={placeholder}
                                                value={query}
                                                onChange={setQuery}
                                                onFocus={() => setFocused(true)}
                                                onBlur={() => setFocused(false)}
                                            />
                                        </Box>
                                    </Box>
                                </HorizontalStack>
                            </Box>
                            <Button primary submit size="large" loading={loading}>Ask</Button>
                        </HorizontalStack>
                    </Form>
                    {suggestions.length > 0 && (
                        <HorizontalStack gap="2" blockAlign="center">
                            {suggestionsLabel && <Text variant="bodySm" color="subdued">{suggestionsLabel}</Text>}
                            {suggestions.map((suggestion) => (
                                <Pressable
                                    key={suggestion}
                                    onClick={() => submit(suggestion)}
                                    background="bg-subdued"
                                    hoverBackground="bg-primary-subdued-hover"
                                    borderWidth="1"
                                    borderColor="border"
                                    hoverBorderColor="border-ask-magic"
                                    borderRadius="full"
                                    opacity={loading ? "0.6" : undefined}
                                    paddingBlockStart="1"
                                    paddingBlockEnd="1"
                                    paddingInlineStart="3"
                                    paddingInlineEnd="3"
                                >
                                    <Text as="span" variant="bodySm">{suggestion}</Text>
                                </Pressable>
                            ))}
                        </HorizontalStack>
                    )}
                    {messages.length > 0 && (
                        <VerticalStack gap="3">
                            <Divider />
                            {maxResultsHeight
                                ? <Scrollable ref={resultsRef} shadow style={{ maxHeight: maxResultsHeight }}>{conversation}</Scrollable>
                                : conversation}
                            <HorizontalStack align="end">
                                <Button plain onClick={clear}>Clear conversation</Button>
                            </HorizontalStack>
                        </VerticalStack>
                    )}
                </VerticalStack>
            </Box>
        </LegacyCard>
    );
}

export default AskBar;
