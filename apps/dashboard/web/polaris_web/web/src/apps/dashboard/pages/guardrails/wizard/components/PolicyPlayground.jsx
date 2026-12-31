import { useMemo } from 'react';
import {
  Badge,
  Box,
  Button,
  HorizontalStack,
  Spinner,
  Text,
  Tooltip,
  VerticalStack,
} from '@shopify/polaris';
import AgenticSearchInput from '../../../agentic/components/AgenticSearchInput';
import { getOwaspThreatsForRule } from '../../components/owaspConfig';
import { playgroundExamplesForStep } from '../playgroundExamples';

function verdictTitle(message) {
  const rule = message?.ruleViolated || '';
  if (!rule) return message?.reason || message?.action || 'Result';
  return rule
    .replace(/_/g, ' ')
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .replace(/\b\w/g, (c) => c.toUpperCase());
}

function VerdictCard({ message }) {
  const blocked = message.action === 'Blocked' || message.action === 'Error';
  const threats = getOwaspThreatsForRule(message.ruleViolated || '');
  const asi = threats[0]?.id;
  const meta = [asi ? `OWASP ${asi}` : null].filter(Boolean).join(' · ');

  return (
    <div className={`gw-pg-verdict${blocked ? ' is-blocked' : ' is-allowed'}`}>
      <HorizontalStack align="space-between" blockAlign="center" wrap>
        <Badge status={blocked ? 'critical' : 'success'}>
          {message.action || (blocked ? 'Blocked' : 'Allowed')}
        </Badge>
        {meta ? (
          <Text as="span" variant="bodySm" color="subdued">{meta}</Text>
        ) : null}
      </HorizontalStack>
      <Text as="p" variant="bodyMd" fontWeight="semibold">{verdictTitle(message)}</Text>
      <Text as="p" variant="bodySm" color="subdued">
        {blocked
          ? (message.message || message.reason || 'This request was blocked by the guardrail policy.')
          : (message.aiResponse || message.reason || 'This request passed all guardrail checks.')}
      </Text>
    </div>
  );
}

export default function PolicyPlayground({
  readOnly = false,
  playgroundInput,
  setPlaygroundInput,
  playgroundLoading,
  playgroundMessages,
  playgroundScrollRef,
  handleSamplePayloadClick,
  handlePlaygroundTest,
  canTest,
  currentStep,
  selectedPrompt,
}) {
  const examples = useMemo(
    () => playgroundExamplesForStep(currentStep),
    [currentStep]
  );
  const latest = playgroundMessages.length > 0
    ? playgroundMessages[playgroundMessages.length - 1]
    : null;
  const history = playgroundMessages.slice(0, -1);

  return (
    <div className="gw-playground">
          <HorizontalStack align="space-between" blockAlign="center" wrap>
            <Text as="h2" variant="headingSm">Playground</Text>
            {canTest ? (
              <Badge status="success">{readOnly ? 'Saved policy' : 'Live against draft'}</Badge>
            ) : null}
          </HorizontalStack>

          <div
            ref={playgroundScrollRef}
            className="gw-playground-stage"
          >
            {!canTest ? (
              <Text as="p" variant="bodyMd" color="subdued" alignment="center">
                {readOnly ? 'This policy has no protections to test.' : 'Turn on a protection to test this draft.'}
              </Text>
            ) : playgroundMessages.length === 0 ? (
              <Text as="p" variant="bodyMd" color="subdued" alignment="center">
                Type a prompt or pick a quick test below.
              </Text>
            ) : (
              <VerticalStack gap="3">
                {history.map((message, index) => (
                  <VerticalStack key={`h-${index}`} gap="2">
                    <div className="gw-pg-user-bubble">
                      <Text as="span" variant="bodyMd">{message.userPrompt}</Text>
                    </div>
                    {message.pending ? null : <VerdictCard message={message} />}
                  </VerticalStack>
                ))}
                {latest ? (
                  <VerticalStack gap="2">
                    <div className="gw-pg-user-bubble">
                      <Text as="span" variant="bodyMd">{latest.userPrompt}</Text>
                    </div>
                    {latest.pending ? (
                      <HorizontalStack gap="2" blockAlign="center">
                        <Spinner size="small" />
                        <Text as="span" variant="bodyMd" color="subdued">
                          Testing against guardrail policy…
                        </Text>
                      </HorizontalStack>
                    ) : (
                      <VerdictCard message={latest} />
                    )}
                  </VerticalStack>
                ) : null}
              </VerticalStack>
            )}
          </div>

          <VerticalStack gap="2">
            <Text as="p" variant="bodySm" color="subdued">Try a quick test</Text>
            <div className="gw-quick-tests">
            <VerticalStack gap="2">
              {examples.map((sample) => {
                const active = selectedPrompt === sample.payload
                  || playgroundInput === sample.payload;
                return (
                  <Tooltip key={sample.label} content={sample.payload} activatorWrapper="div" width="wide">
                    <Button
                      fullWidth
                      textAlign="left"
                      pressed={active}
                      disabled={!canTest || playgroundLoading}
                      onClick={() => {
                        if (!canTest || playgroundLoading) return;
                        handleSamplePayloadClick(sample.payload);
                      }}
                    >
                      {sample.payload}
                    </Button>
                  </Tooltip>
                );
              })}
            </VerticalStack>
            </div>
            <Box paddingBlockStart="2">
              <div className="gw-playground-input">
                <AgenticSearchInput
                  value={playgroundInput}
                  onChange={setPlaygroundInput}
                  onSubmit={handlePlaygroundTest}
                  placeholder="Type a prompt to test this policy…"
                  isStreaming={playgroundLoading}
                  disabled={!canTest}
                  hideHelper
                  inputWidth="100%"
                />
              </div>
            </Box>
          </VerticalStack>
    </div>
  );
}
