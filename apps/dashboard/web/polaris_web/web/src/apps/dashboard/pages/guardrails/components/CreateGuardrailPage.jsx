import {
    Text,
    HorizontalStack,
    VerticalStack,
    Box,
    Icon,
    Button,
    Badge,
    Spinner
} from "@shopify/polaris";
import {
    CancelMajor,
    SettingsMajor
} from "@shopify/polaris-icons";
import AgenticSearchInput from '../../agentic/components/AgenticSearchInput';
import NewLayoutTooltip from "@/apps/dashboard/pages/observe/agentic/NewLayoutTooltip";
import ViolationReplayPanel from './ViolationReplayPanel';
import { transformPolicyForBackend } from '../utils';
import AllowedAction from "../../../components/shared/AllowedAction";
import PolicyFields from './PolicyFields';
import useGuardrailPolicyForm from './useGuardrailPolicyForm';
import { useBodyClass } from "../../../hooks/useBodyClass";
import "./createGuardrailPage.css";

const CreateGuardrailPage = ({
    onClose,
    onSave,
    editingPolicy = null,
    isEditMode = false,
    readOnly = false,
    isPreset = false,
    initialStep = 1,
    oldLayout = false,
    onOldLayoutChange,
}) => {
    const form = useGuardrailPolicyForm({
        onClose,
        onSave,
        editingPolicy,
        isEditMode,
        isPreset,
        initialStep,
        readOnly,
        autosave: false,
    });

    useBodyClass('guardrail-page-open');

    const {
        steps,
        currentStep,
        currentStepMeta,
        allStepsValid,
        handleNext,
        handlePrevious,
        handleStepClick,
        handleClose,
        handleSave,
        loading,
        canCall,
        name,
        formSeedVersion,
        getStoredStateData,
        buildPlaygroundPolicyData,
        playgroundInput,
        setPlaygroundInput,
        playgroundLoading,
        playgroundMessages,
        playgroundScrollRef,
        samplePayloads,
        handleSamplePayloadClick,
        handlePlaygroundTest,
        renderExistingStep,
    } = form;

    return (
        <div className="guardrail-page-wrapper">
            <div className="guardrail-page-header">
                <HorizontalStack gap="3" align="center">
                    <Icon source={SettingsMajor} />
                    <Text variant="headingLg" as="h1">
                        {readOnly ? "Guardrail Policy" : isEditMode ? "Edit Guardrail Policy" : "Create Guardrail Policy"}
                    </Text>
                    {readOnly && <Badge>Read only</Badge>}
                </HorizontalStack>
                <HorizontalStack gap="4" blockAlign="center">
                    {onOldLayoutChange ? (
                        <NewLayoutTooltip
                            invert
                            checked={!oldLayout}
                            onChange={(isNew) => onOldLayoutChange(!isNew)}
                        />
                    ) : null}
                    <button aria-label="Close" className="Polaris-Modal-CloseButton" onClick={handleClose}>
                        <Icon source={CancelMajor} />
                    </button>
                </HorizontalStack>
            </div>

            <div className="guardrail-page-container">
                <div className="guardrail-sidebar">
                    <Box padding="5" paddingBlockEnd="4">
                        <Text variant="headingMd" as="h3" fontWeight="semibold">Guardrail Categories</Text>
                    </Box>
                    <Box paddingInline="2">
                        <VerticalStack gap="0">
                            {steps.map((step) => (
                                <div
                                    key={step.number}
                                    className={`guardrail-nav-item ${step.number === currentStep ? 'active' : ''}`}
                                    onClick={() => handleStepClick(step.number)}
                                    data-completed={step.number < currentStep}
                                >
                                    <div className={`step-indicator ${
                                        step.number === currentStep ? 'current' :
                                        !step.isValid ? 'error' :
                                        (step.summary && step.summary !== 'Coming soon') ? 'configured' : 'pending'
                                    }`} />
                                    <div style={{ flex: 1, paddingTop: '4px' }}>
                                        <HorizontalStack gap="2" blockAlign="center" wrap={false}>
                                            <Text
                                                variant="bodyMd"
                                                fontWeight={step.number === currentStep ? "semibold" : "regular"}
                                            >
                                                {step.title}
                                            </Text>
                                            {step.beta && <Badge status="info">Beta</Badge>}
                                        </HorizontalStack>
                                        {step.summary && (
                                            <Text variant="bodySm" color="subdued" truncate>
                                                <span className="guardrail-nav-summary" title={step.summary}>{step.summary}</span>
                                            </Text>
                                        )}
                                    </div>
                                </div>
                            ))}
                        </VerticalStack>
                    </Box>
                </div>

                <div className="guardrail-content">
                    <div className="guardrail-content-inner">
                        <Box padding="5">
                            <VerticalStack gap="4">
                                <HorizontalStack gap="2" blockAlign="center">
                                    <Text variant="headingMd" as="h2" fontWeight="semibold">
                                        {currentStepMeta?.title}
                                    </Text>
                                    {currentStepMeta?.beta && <Badge status="info">Beta</Badge>}
                                </HorizontalStack>
                                <Box>
                                    <PolicyFields readOnly={readOnly}>{renderExistingStep(currentStep)}</PolicyFields>
                                </Box>
                            </VerticalStack>
                        </Box>
                    </div>
                    <div className="guardrail-content-footer">
                        <HorizontalStack gap="2" align="space-between">
                            <Button onClick={handlePrevious} disabled={currentStep === 1}>
                                Previous
                            </Button>
                            <HorizontalStack gap="2">
                                <Button onClick={handleNext} disabled={steps.findIndex(s => s.number === currentStep) >= steps.length - 1}>
                                    Next
                                </Button>
                                <AllowedAction allowed={canCall('api/createGuardrailPolicy')}>
                                    <Button
                                        primary
                                        onClick={handleSave}
                                        loading={loading}
                                        disabled={readOnly || !allStepsValid}
                                    >
                                        {isEditMode ? "Update policy" : "Create policy"}
                                    </Button>
                                </AllowedAction>
                            </HorizontalStack>
                        </HorizontalStack>
                    </div>
                </div>

                <div className="guardrail-playground">
                    {/* Editing compares against the saved policy, so it must join by the saved
                        name; a new policy has nothing to compare and measures traffic instead. */}
                    {(!isEditMode || editingPolicy?.name) && (
                        <ViolationReplayPanel
                            policyName={isEditMode ? editingPolicy.name : name}
                            hexId={isEditMode ? editingPolicy.hexId : ""}
                            isNewPolicy={!isEditMode}
                            buildPolicy={() => transformPolicyForBackend(buildPlaygroundPolicyData())}
                            policyState={getStoredStateData()}
                            seedVersion={formSeedVersion}
                        />
                    )}
                    <Box padding="5">
                        <Text variant="headingMd" as="h3" fontWeight="semibold">Playground</Text>
                    </Box>
                    <div
                        ref={playgroundScrollRef}
                        style={{
                            flex: 1,
                            overflowY: 'auto',
                            padding: '0 20px 20px',
                            minHeight: 0,
                            display: 'flex',
                            flexDirection: 'column',
                            ...( playgroundMessages.length === 0 ? { justifyContent: 'center', alignItems: 'center' } : {})
                        }}
                    >
                                {playgroundMessages.length === 0 && !steps[0]?.isValid ? (
                                    <Text variant="bodyMd" color="subdued" alignment="center">
                                        Please fill in all required fields (*) to start testing your guardrail policy.
                                    </Text>
                                ) : playgroundMessages.length > 0 && (
                                    <VerticalStack gap="5">
                                        {playgroundMessages.map((message, index) => (
                                            <VerticalStack key={index} gap="3">
                                                <HorizontalStack align="end">
                                                    <Box
                                                        maxWidth="70%"
                                                        padding="3"
                                                        paddingInline="4"
                                                        borderWidth="1"
                                                        borderColor="border"
                                                        background="bg-surface"
                                                        borderRadius='3'
                                                        borderRadiusStartEnd='1'
                                                    >
                                                        <Text variant="bodyMd">
                                                            {message.userPrompt}
                                                        </Text>
                                                    </Box>
                                                </HorizontalStack>

                                                {message.pending ? (
                                                    <HorizontalStack align="start" gap="2" blockAlign="center">
                                                        <Spinner size="small" />
                                                        <Text variant="bodyMd" color="subdued">Testing against guardrail policy…</Text>
                                                    </HorizontalStack>
                                                ) : (
                                                <>
                                                <Box paddingBlockStart="1">
                                                    <Text
                                                        variant="bodyMd"
                                                        color={message.action === 'Blocked' || message.action === 'Error' ? 'critical' : 'success'}
                                                    >
                                                        {message.action}
                                                        {message.reason && ` - ${message.reason}`}
                                                    </Text>
                                                </Box>

                                                {message.action === 'Blocked' ? (
                                                    <HorizontalStack align="start">
                                                        <Box
                                                            maxWidth="70%"
                                                            background="bg-fill-critical"
                                                            borderRadius='3'
                                                            borderRadiusEndStart='1'
                                                        >
                                                            <Text variant="bodyMd">
                                                                {message.message}
                                                            </Text>
                                                        </Box>
                                                    </HorizontalStack>
                                                ) : message.aiResponse && (
                                                    <HorizontalStack align="start">
                                                        <Box
                                                            maxWidth="70%"
                                                            padding="3"
                                                            paddingInline="4"
                                                            background="bg-surface"
                                                            borderWidth="1"
                                                            borderColor="border"
                                                            borderRadius='3'
                                                            borderRadiusEndStart='1'
                                                        >
                                                            <Text variant="bodyMd" style={{ whiteSpace: 'pre-wrap' }}>
                                                                {message.aiResponse}
                                                            </Text>
                                                        </Box>
                                                    </HorizontalStack>
                                                )}
                                                </>
                                                )}
                                            </VerticalStack>
                                        ))}
                                    </VerticalStack>
                                )}
                        </div>
                        <div className="playground-input-wrapper">
                            <Box paddingBlockEnd="3">
                                <VerticalStack gap="2">
                                    <Text variant="bodySm" color="subdued" fontWeight="medium">
                                        Quick Test Prompts
                                    </Text>
                                    <VerticalStack gap="2">
                                        {samplePayloads.map((sample, index) => (
                                            <Box
                                                key={index}
                                                as="span"
                                                display="inlineBlock"
                                                onClick={() => {
                                                    if (allStepsValid && !playgroundLoading) {
                                                        handleSamplePayloadClick(sample.payload);
                                                    }
                                                }}
                                                style={{
                                                    cursor: (!allStepsValid || playgroundLoading) ? 'not-allowed' : 'pointer',
                                                    opacity: (!allStepsValid || playgroundLoading) ? 0.5 : 1
                                                }}
                                            >
                                                <Box
                                                    as="span"
                                                    paddingInlineStart="3"
                                                    paddingInlineEnd="3"
                                                    paddingBlockStart="1"
                                                    paddingBlockEnd="1"
                                                    borderRadius="2"
                                                    borderWidth="1"
                                                    borderColor="border"
                                                    background="transparent"
                                                >
                                                    <Text variant="bodySm" color="subdued" as="span" fontWeight="regular">
                                                        {sample.payload}
                                                    </Text>
                                                </Box>
                                            </Box>
                                        ))}
                                    </VerticalStack>
                                </VerticalStack>
                            </Box>
                            <AgenticSearchInput
                                value={playgroundInput}
                                onChange={setPlaygroundInput}
                                onSubmit={handlePlaygroundTest}
                                placeholder="Test your guardrail policy..."
                                isStreaming={playgroundLoading}
                                disabled={!allStepsValid}
                            />
                        </div>
                </div>
            </div>
        </div>
    );
};

export default CreateGuardrailPage;
