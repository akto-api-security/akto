import { Box, HorizontalStack, Spinner, Text, VerticalStack } from '@shopify/polaris';
import AgenticSearchInput from '../../../agentic/components/AgenticSearchInput';
import ViolationReplayPanel from '../../components/ViolationReplayPanel';
import { transformPolicyForBackend } from '../../utils';

export default function PolicyPlayground({
  isEditMode,
  editingPolicy,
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
  detailsValid,
  allStepsValid,
  topSlot = null,
}) {
  return (
    <>
      {topSlot}
      {(!isEditMode || editingPolicy?.name) && (
        <ViolationReplayPanel
          policyName={isEditMode ? editingPolicy.name : name}
          hexId={isEditMode ? editingPolicy.hexId : ''}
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
          ...(playgroundMessages.length === 0 ? { justifyContent: 'center', alignItems: 'center' } : {}),
        }}
      >
        {playgroundMessages.length === 0 && !detailsValid ? (
          <Text variant="bodyMd" color="subdued" alignment="center">
            Please fill in all required fields (*) to start testing your guardrail policy.
          </Text>
        ) : playgroundMessages.length > 0 ? (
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
                    borderRadius="3"
                    borderRadiusStartEnd="1"
                  >
                    <Text variant="bodyMd">{message.userPrompt}</Text>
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
                        <Box maxWidth="70%" background="bg-fill-critical" borderRadius="3" borderRadiusEndStart="1">
                          <Text variant="bodyMd">{message.message}</Text>
                        </Box>
                      </HorizontalStack>
                    ) : message.aiResponse ? (
                      <HorizontalStack align="start">
                        <Box
                          maxWidth="70%"
                          padding="3"
                          paddingInline="4"
                          background="bg-surface"
                          borderWidth="1"
                          borderColor="border"
                          borderRadius="3"
                          borderRadiusEndStart="1"
                        >
                          <Text variant="bodyMd" style={{ whiteSpace: 'pre-wrap' }}>
                            {message.aiResponse}
                          </Text>
                        </Box>
                      </HorizontalStack>
                    ) : null}
                  </>
                )}
              </VerticalStack>
            ))}
          </VerticalStack>
        ) : null}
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
                    cursor: !allStepsValid || playgroundLoading ? 'not-allowed' : 'pointer',
                    opacity: !allStepsValid || playgroundLoading ? 0.5 : 1,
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
    </>
  );
}
