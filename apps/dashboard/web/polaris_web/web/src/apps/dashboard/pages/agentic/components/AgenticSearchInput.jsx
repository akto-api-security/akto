import { useState, useCallback, useRef, forwardRef, useImperativeHandle } from 'react';
import { Box, Icon, Link, Text, TextField } from '@shopify/polaris';
import { ArrowUpMinor } from '@shopify/polaris-icons';
import '../AgenticConversationPage.css';

const AgenticSearchInput = forwardRef(({
    value: externalValue,
    onChange,
    onSubmit,
    placeholder = "How can I help you today?",
    isStreaming = false,
    isFixed = false,
    containerStyle = {},
    sidebarWidth = '300px',
    inputWidth = '520px',
    disabled = false,
    helperText,
    hideHelper = false,
}, ref) => {
    const [internalValue, setInternalValue] = useState('');
    const inputRef = useRef(null);

    const value = externalValue !== undefined ? externalValue : internalValue;
    const setValue = onChange || setInternalValue;

    // Expose focus method to parent component
    useImperativeHandle(ref, () => ({
        focus: () => {
            if (inputRef.current) {
                const input = inputRef.current.querySelector('input');
                if (input) {
                    input.focus();
                }
            }
        }
    }));

    const handleChange = useCallback((newValue) => setValue(newValue), [setValue]);

    const handleSubmit = useCallback(() => {
        if (value.trim() && onSubmit && !disabled && !isStreaming) {
            onSubmit(value);

            // Scroll to the bottom of the page smoothly
            setTimeout(() => {
                // Scroll to the absolute bottom of the page
                window.scrollTo({
                    top: document.documentElement.scrollHeight,
                    behavior: 'smooth'
                });

                // Focus the input field
                if (inputRef.current) {
                    const input = inputRef.current.querySelector('input');
                    if (input) {
                        input.focus();
                    }
                }
            }, 100);
        }
    }, [value, onSubmit, disabled, isStreaming]);

    const handleKeyDown = useCallback((e) => {
        if (e.key === 'Enter' && e.target.tagName === 'INPUT' && !e.nativeEvent.isComposing) {
            e.preventDefault();
            handleSubmit();
        }
    }, [handleSubmit]);

    // Wrapper styles for fixed vs normal positioning
    const wrapperStyle = isFixed ? {
        position: 'fixed',
        bottom: '0',
        left: 'var(--agentic-sidebar, ' + sidebarWidth + ')',
        right: '0',
        paddingTop: '40px',
        paddingBottom: '28px',
        background: 'linear-gradient(to top, rgba(250, 250, 250, 1) 70%, rgba(250, 250, 250, 0) 100%)',
        zIndex: 100,
        display: 'flex',
        justifyContent: 'center'
    } : {
        display: 'flex',
        justifyContent: 'center'
    };

    // Inner container styles
    const innerContainerStyle = {
        minWidth: 0,
        width: '100%',
        maxWidth: inputWidth
    };

    return (
        <>
            <div className={isFixed ? 'agentic-follow-up' : undefined} style={{ ...wrapperStyle, ...containerStyle }}>
                <Box style={innerContainerStyle}>
                    <Box
                        className="agentic-search-input shimmer-container"
                        ref={inputRef}
                        style={{
                            display: 'flex',
                            alignItems: 'center',
                            width: '100%',
                            boxSizing: 'border-box',
                            maxWidth: '100%',
                            padding: '8px 12px',
                            borderRadius: '12px',
                            background: '#FFF',
                            boxShadow: '0 0 5px 0 rgba(0, 0, 0, 0.05), 0 1px 2px 0 rgba(0, 0, 0, 0.15)'
                        }}
                        onKeyDown={handleKeyDown}
                    >
                        <Box style={{ flex: 1, minWidth: 0 }}>
                            <TextField
                                value={value}
                                onChange={handleChange}
                                placeholder={placeholder}
                                autoComplete="off"
                                borderless
                                disabled={disabled}
                            />
                        </Box>
                    <button
                        type="button"
                        className="agentic-action"
                        aria-label="Send message"
                        disabled={isStreaming || disabled || !value.trim()}
                        onClick={handleSubmit}
                        style={{
                            padding: '8px',
                            borderRadius: '8px',
                            background: (isStreaming || disabled || !value.trim()) ? 'rgba(109, 59, 239, 0.2)' : 'rgba(109, 59, 239, 1)',
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            cursor: (isStreaming || disabled || !value.trim()) ? 'default' : 'pointer',
                            flexShrink: 0,
                            marginLeft: '8px',
                            transition: 'background 0.2s ease',
                            width: '32px',
                            height: '32px',
                            pointerEvents: (isStreaming || disabled) ? 'none' : 'auto'
                        }}
                    >
                        {isStreaming ? (
                            <img
                                src="/public/stream.svg"
                                alt="Processing"
                                style={{
                                    width: '16px',
                                    height: '16px',
                                    filter: 'brightness(0) invert(1)',
                                    color: 'rgba(255, 255, 255, 1)',
                                    animation: 'spin 1s linear infinite'
                                }}
                            />
                        ) : (
                            <Box style={{
                                color: 'rgba(255, 255, 255, 1)',
                                display: 'flex',
                                filter: 'brightness(0) invert(1)'
                            }}>
                                <Icon source={ArrowUpMinor} />
                            </Box>
                        )}
                    </button>
                </Box>
                {!hideHelper ? (
                    <Box style={{ textAlign: 'center', marginTop: '8px' }}>
                        <Text variant="bodySm" color="subdued">
                            {helperText || <>Ask Akto can make mistakes. For help <Link url="mailto:support@akto.io">contact support</Link>.</>}
                        </Text>
                    </Box>
                ) : null}
            </Box>
        </div>
        </>
    );
});

AgenticSearchInput.displayName = 'AgenticSearchInput';

export default AgenticSearchInput;
