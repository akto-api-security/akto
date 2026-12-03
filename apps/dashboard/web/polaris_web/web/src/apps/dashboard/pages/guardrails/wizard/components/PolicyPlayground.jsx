import { useMemo } from 'react';
import { Box, Spinner } from '@shopify/polaris';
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
      <div className="gw-pg-verdict-top">
        <span className={`gw-pg-verdict-badge${blocked ? ' is-blocked' : ' is-allowed'}`}>
          {message.action || (blocked ? 'Blocked' : 'Allowed')}
        </span>
        {meta ? <span className="gw-pg-verdict-meta">{meta}</span> : null}
      </div>
      <div className="gw-pg-verdict-title">{verdictTitle(message)}</div>
      <div className="gw-pg-verdict-body">
        {blocked
          ? (message.message || message.reason || 'This request was blocked by the guardrail policy.')
          : (message.aiResponse || message.reason || 'This request passed all guardrail checks.')}
      </div>
    </div>
  );
}

export default function PolicyPlayground({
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
      <div className="gw-playground-header">
        <h2 className="gw-aside-heading">Playground</h2>
        {canTest ? (
          <span className="gw-playground-live">
            <span className="gw-playground-live-dot" />
            Live against draft
          </span>
        ) : null}
      </div>

      <div
        ref={playgroundScrollRef}
        className="gw-playground-stage"
      >
        {!canTest ? (
          <div className="gw-playground-empty">
            Turn on a protection to test this draft.
          </div>
        ) : playgroundMessages.length === 0 ? (
          <div className="gw-playground-empty">
            Type a prompt or pick a quick test below.
          </div>
        ) : (
          <div className="gw-playground-thread">
            {history.map((message, index) => (
              <div key={`h-${index}`} className="gw-playground-turn">
                <div className="gw-pg-user-bubble">{message.userPrompt}</div>
                {message.pending ? null : <VerdictCard message={message} />}
              </div>
            ))}
            {latest ? (
              <div className="gw-playground-turn">
                <div className="gw-pg-user-bubble">{latest.userPrompt}</div>
                {latest.pending ? (
                  <div className="gw-pg-pending">
                    <Spinner size="small" />
                    <span>Testing against guardrail policy…</span>
                  </div>
                ) : (
                  <VerdictCard message={latest} />
                )}
              </div>
            ) : null}
          </div>
        )}
      </div>

      <div className="gw-playground-footer">
        <div className="gw-playground-quick-label">Try a quick test</div>
        <div className="gw-playground-quick-list">
          {examples.map((sample) => {
            const active = selectedPrompt === sample.payload
              || playgroundInput === sample.payload;
            return (
              <button
                key={sample.label}
                type="button"
                className={`gw-playground-quick${active ? ' is-active' : ''}`}
                disabled={!canTest || playgroundLoading}
                onClick={() => {
                  if (!canTest || playgroundLoading) return;
                  handleSamplePayloadClick(sample.payload);
                }}
                title={sample.payload}
              >
                {sample.payload}
              </button>
            );
          })}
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
      </div>
    </div>
  );
}
